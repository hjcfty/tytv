package com.cfty.tv.hiker;

import android.content.Context;
import android.os.Environment;
import android.text.TextUtils;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 海阔小程序规则芯（第九十刀）：规则模型、独立存储、四种导入的取数与解析。
 *
 * 只做规则的导入/保存/列表数据，不执行规则 JS（渲染与运行时第九十一刀起）。
 * 存储独立在 TV/TyHiker/（与本地源 TV/TyLocalPy 分开，互不污染）：
 * rules.json 存规则原文数组，subscriptions.json 存订阅地址数组。
 * 规则原文整段保留，字段不裁剪，后续引擎直接吃原文。
 */
public final class HkRuleStore {

    private static final String DIR = "TV/TyHiker";
    private static final int MAX_BYTES = 5 * 1024 * 1024;
    private static final Pattern CLOUD = Pattern.compile("云(10|[1-9])oooole/?(\\S+)");
    private static final Pattern KEY_OK = Pattern.compile("[A-Za-z0-9_\\-./@]+");

    private HkRuleStore() {
    }

    /** 一条海阔规则（列表展示字段 + 原文）。 */
    public static final class Rule {
        public String title = "";
        public String author = "";
        public String version = "";
        public String group = "";
        public String icon = "";
        public String url = "";
        public String colType = "";
        public String type = "";
        public JSONObject raw;

        static Rule from(JSONObject o) {
            Rule r = new Rule();
            r.raw = o;
            r.title = o.optString("title", "").trim();
            r.author = o.optString("author", "").trim();
            r.version = String.valueOf(o.opt("version") == null ? "" : o.opt("version")).trim();
            r.group = o.optString("group", "").trim();
            r.icon = o.optString("icon", "").trim();
            r.url = o.optString("url", "").trim();
            r.colType = o.optString("col_type", "").trim();
            r.type = o.optString("type", "").trim();
            return r;
        }

        public boolean valid() {
            return !title.isEmpty() && raw != null
                    && (raw.has("find_rule") || raw.has("col_type") || raw.has("url"));
        }
    }

    public static final class ImportResult {
        public final List<Rule> added = new ArrayList<>();
        public final List<Rule> updated = new ArrayList<>();
        public int skipped;
    }

    // ---------- 存储 ----------

    private static File dir(Context context) {
        File ext = new File(Environment.getExternalStorageDirectory(), DIR);
        if (ext.isDirectory() || ext.mkdirs()) return ext;
        File inner = new File(context.getFilesDir(), "TyHiker");
        if (!inner.isDirectory()) inner.mkdirs();
        return inner;
    }

    private static String readFile(File file) {
        if (file == null || !file.isFile()) return "";
        try (InputStream in = new FileInputStream(file)) {
            return new String(readAll(in, MAX_BYTES), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private static void writeFile(File file, String text) throws Exception {
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
        if (!tmp.renameTo(file)) {
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }
            tmp.delete();
        }
    }

    public static synchronized List<Rule> loadRules(Context context) {
        List<Rule> rules = new ArrayList<>();
        String text = readFile(new File(dir(context), "rules.json"));
        if (TextUtils.isEmpty(text)) return rules;
        try {
            JSONArray array = new JSONArray(text);
            for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.optJSONObject(i);
                if (o == null) continue;
                Rule r = Rule.from(o);
                if (r.valid()) rules.add(r);
            }
        } catch (Exception ignored) {
        }
        return rules;
    }

    private static synchronized void saveRules(Context context, List<Rule> rules) throws Exception {
        JSONArray array = new JSONArray();
        for (Rule r : rules) array.put(r.raw);
        writeFile(new File(dir(context), "rules.json"), array.toString());
    }

    /** 导入一批规则：同名按版本更新（新版本或同版本覆盖原文），新名追加。 */
    public static synchronized ImportResult importRules(Context context, List<Rule> incoming) throws Exception {
        ImportResult result = new ImportResult();
        List<Rule> rules = loadRules(context);
        Map<String, Integer> index = new LinkedHashMap<>();
        for (int i = 0; i < rules.size(); i++) index.put(rules.get(i).title, i);
        for (Rule rule : incoming) {
            if (rule == null || !rule.valid()) {
                result.skipped++;
                continue;
            }
            Integer at = index.get(rule.title);
            if (at == null) {
                index.put(rule.title, rules.size());
                rules.add(rule);
                result.added.add(rule);
            } else {
                rules.set(at, rule);
                result.updated.add(rule);
            }
        }
        saveRules(context, rules);
        return result;
    }

    public static synchronized boolean deleteRule(Context context, String title) {
        List<Rule> rules = loadRules(context);
        boolean removed = rules.removeIf(r -> r.title.equals(title));
        if (removed) {
            try {
                saveRules(context, rules);
            } catch (Exception e) {
                return false;
            }
        }
        return removed;
    }

    // ---------- 订阅 ----------

    public static synchronized List<String> loadSubscriptions(Context context) {
        List<String> list = new ArrayList<>();
        String text = readFile(new File(dir(context), "subscriptions.json"));
        if (TextUtils.isEmpty(text)) return list;
        try {
            JSONArray array = new JSONArray(text);
            for (int i = 0; i < array.length(); i++) {
                String s = array.optString(i, "").trim();
                if (!s.isEmpty() && !list.contains(s)) list.add(s);
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public static synchronized void saveSubscriptions(Context context, List<String> list) throws Exception {
        JSONArray array = new JSONArray();
        for (String s : list) array.put(s);
        writeFile(new File(dir(context), "subscriptions.json"), array.toString());
    }

    // ---------- 规则文本解析 ----------

    /**
     * 解析一段导入文本为规则列表，兼容原版四种形态：
     * 明文口令头（海阔视界规则分享…￥home_rule￥JSON）、单规则 JSON、
     * 规则 JSON 数组、base64 包装。解析不出返回空表。
     */
    public static List<Rule> parseRules(String text) {
        List<Rule> rules = new ArrayList<>();
        if (TextUtils.isEmpty(text)) return rules;
        String body = text.trim();
        int homeRule = body.indexOf("home_rule");
        if (homeRule >= 0) {
            int jsonAt = body.indexOf('{', homeRule);
            int arrayAt = body.indexOf('[', homeRule);
            int at = jsonAt < 0 ? arrayAt : (arrayAt < 0 ? jsonAt : Math.min(jsonAt, arrayAt));
            if (at >= 0) body = body.substring(at).trim();
        }
        collect(body, rules, 0);
        return rules;
    }

    private static void collect(String body, List<Rule> rules, int depth) {
        if (body == null || depth > 2) return;
        String text = body.trim();
        if (text.isEmpty()) return;
        try {
            if (text.startsWith("[")) {
                JSONArray array = new JSONArray(text);
                for (int i = 0; i < array.length(); i++) {
                    Object item = array.opt(i);
                    if (item instanceof JSONObject) {
                        Rule r = Rule.from((JSONObject) item);
                        if (r.valid()) rules.add(r);
                    } else if (item instanceof String) {
                        collect((String) item, rules, depth + 1);
                    }
                }
                return;
            }
            if (text.startsWith("{")) {
                JSONObject o = new JSONObject(text);
                Rule r = Rule.from(o);
                if (r.valid()) {
                    rules.add(r);
                    return;
                }
                // 订阅/合集包装：找常见容器字段里的规则数组。
                for (String key : new String[]{"rules", "data", "list", "home_rule", "items"}) {
                    Object v = o.opt(key);
                    if (v instanceof JSONArray) collect(v.toString(), rules, depth + 1);
                    else if (v instanceof String) collect((String) v, rules, depth + 1);
                }
                return;
            }
        } catch (Exception ignored) {
        }
        // base64 包装（云口令正文即此形态）。
        String decoded = tryBase64(text);
        if (!decoded.isEmpty() && !decoded.equals(text)) collect(decoded, rules, depth + 1);
    }

    private static String tryBase64(String text) {
        String compact = text.replaceAll("\\s+", "").replace('-', '+').replace('_', '/');
        if (compact.length() < 16 || !compact.matches("[A-Za-z0-9+/=]+")) return "";
        while (compact.length() % 4 != 0) compact += "=";
        try {
            return new String(Base64.decode(compact, Base64.DEFAULT), StandardCharsets.UTF_8).trim();
        } catch (Exception e) {
            return "";
        }
    }

    // ---------- 云口令取数 ----------

    /** 文本里是否含云口令（粘贴导入自动识别用）。 */
    public static boolean hasCloudPassword(String text) {
        return text != null && CLOUD.matcher(text).find();
    }

    /**
     * 按云口令取规则文本（阻塞，须后台线程）。
     * 通道与原版一致：云1 pastebin、云2/apidb textdb（官方通用）、
     * 云5 cmd.im、云6 pasteme、云7 note.ms、云9 txtpad、云10 hastebin。
     */
    public static String fetchCloud(String text) throws Exception {
        Matcher m = CLOUD.matcher(text == null ? "" : text);
        if (!m.find()) throw new Exception("没找到云口令");
        String channel = m.group(1);
        String rest = m.group(2).trim();
        // 口令后常跟说明文字，按空白截断已由正则 \S+ 保证；尾部标点剥掉。
        rest = rest.replaceAll("[，。；、）)]+$", "");
        if (!KEY_OK.matcher(rest).matches() || rest.contains("..")) {
            throw new Exception("云口令格式不对");
        }
        switch (channel) {
            case "1": {
                String id = rest.startsWith("raw/") ? rest.substring(4) : rest;
                return httpGet("https://pastebin.com/raw/" + firstSegment(id));
            }
            case "2": {
                if (rest.startsWith("apidb/")) {
                    String key = firstSegment(rest.substring("apidb/".length()));
                    String body = httpGet("https://textdb.online/" + key);
                    String decoded = tryBase64(body);
                    return decoded.isEmpty() ? body : decoded;
                }
                throw new Exception("云2 旧通道已停服，请让分享者换云2/apidb 口令");
            }
            case "5": {
                String html = httpGet("https://cmd.im/" + firstSegment(rest));
                return extractBetween(html, "test_box", "</div>");
            }
            case "6": {
                String path = rest;
                int at = path.indexOf('@');
                if (at >= 0) path = path.substring(0, at);
                String[] parts = path.split("/");
                String id = parts[parts.length - 1];
                return httpGet("https://pasteme.tyrantg.com/api/getContent/" + id);
            }
            case "7": {
                String html = httpGet("https://note.ms/" + firstSegment(rest));
                String body = extractBetween(html, "<textarea", "</textarea>");
                if (body.isEmpty()) {
                    html = httpGet("https://note.ms/" + rest + "/x/y");
                    body = extractBetween(html, "<textarea", "</textarea>");
                }
                return unescapeHtml(body);
            }
            case "9":
                return httpGet("https://txtpad.cn/" + firstSegment(rest));
            case "10": {
                String html = httpGet("https://hastebin.com/" + rest);
                String body = extractBetween(html, "<code", "</code>");
                return unescapeHtml(body.isEmpty() ? html : body);
            }
            default:
                throw new Exception("云" + channel + " 通道不支持");
        }
    }

    /** 批量云口令：文本里多条口令逐条取数，拼成规则数组文本；单条失败跳过计数。 */
    public static String fetchCloudAll(String text) throws Exception {
        Matcher m = CLOUD.matcher(text == null ? "" : text);
        List<String> passwords = new ArrayList<>();
        while (m.find()) passwords.add(m.group(0));
        if (passwords.isEmpty()) throw new Exception("没找到云口令");
        if (passwords.size() == 1) return fetchCloud(passwords.get(0));
        JSONArray array = new JSONArray();
        int failed = 0;
        for (String password : passwords) {
            try {
                for (Rule rule : parseRules(fetchCloud(password))) array.put(rule.raw);
            } catch (Exception e) {
                failed++;
            }
        }
        if (array.length() == 0) throw new Exception("批量口令全部取数失败（" + failed + " 条）");
        return array.toString();
    }

    /** 订阅地址取数（阻塞）：返回文本交给 parseRules，兼容规则数组/合集包装/云口令行。 */
    public static String fetchSubscription(String url) throws Exception {
        String trimmed = url == null ? "" : url.trim();
        if (hasCloudPassword(trimmed)) return fetchCloud(trimmed);
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            throw new Exception("订阅地址须是 http(s) 链接或云口令");
        }
        return httpGet(trimmed);
    }

    private static String firstSegment(String s) {
        int slash = s.indexOf('/');
        return slash < 0 ? s : s.substring(0, slash);
    }

    private static String extractBetween(String html, String startMark, String endMark) {
        if (html == null) return "";
        int start = html.indexOf(startMark);
        if (start < 0) return "";
        int gt = html.indexOf('>', start);
        if (gt < 0) return "";
        int end = html.indexOf(endMark, gt);
        if (end < 0) return "";
        return html.substring(gt + 1, end).trim();
    }

    private static String unescapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'")
                .replace("&amp;", "&").trim();
    }

    private static String httpGet(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(20000);
        conn.setRequestProperty("User-Agent", "Mozilla/5.0");
        conn.setInstanceFollowRedirects(true);
        int code = conn.getResponseCode();
        if (code != 200) throw new Exception("请求失败 HTTP " + code);
        try (InputStream in = conn.getInputStream()) {
            return new String(readAll(in, MAX_BYTES), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }

    private static byte[] readAll(InputStream in, int limit) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > limit) throw new Exception("内容过大，已中止");
        }
        return out.toByteArray();
    }
}
