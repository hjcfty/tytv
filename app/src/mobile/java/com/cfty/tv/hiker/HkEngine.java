package com.cfty.tv.hiker;

import android.content.Context;
import android.os.Environment;
import android.util.Base64;

import com.whl.quickjs.android.QuickJSLoader;
import com.whl.quickjs.wrapper.JSCallFunction;
import com.whl.quickjs.wrapper.QuickJSContext;

import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 海阔规则引擎（第九十一刀，自写实现，不搬海阔/OK 闭源类）：
 * 规则首页/分类/二级详情/搜索的 find_rule 选择器解析，以及 JS 运行时子集
 * （setResult/fetch/parseDom/parseDomForArray/pdfh/pdfa、$.require/$.toString、
 * $('').rule/lazyRule、getVar/putVar/getMyVar/putMyVar、getItem/setItem、
 * MY_URL/MY_PAGE/MY_RULE/input、toast/log/refreshPage、base64/md5 等）。
 *
 * JS 跑在仓内已有的 QuickJS 上，每次执行新建上下文、用完销毁（须在同一
 * 后台线程调用本类方法）；跨页状态靠 putVar/getMyVar（内存）与
 * getItem/setItem（落盘 TV/TyHiker/items.json）传递，与原版语义对齐。
 * 长尾 API（aes/rsa/动态 Java 字节码等）不在本刀，调用会得到明确错误。
 */
public final class HkEngine {

    private HkEngine() {
    }

    private static boolean isEmpty(String value) {
        return value == null || value.isEmpty();
    }

    public static final String MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";
    public static final String PC_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private static volatile boolean nativeLoaded;

    /** 渲染条目（setResult 数组元素 / 选择器解析结果统一形态）。 */
    public static final class Item {
        public String title = "";
        public String desc = "";
        public String url = "";
        public String picUrl = "";
        public String colType = "";
        public JSONObject extra;

        public boolean extraBool(String key) {
            return extra != null && extra.optBoolean(key, false);
        }
    }

    /** 一次规则执行的结果：条目列表，或 lazy 返回值（字符串/JSON），附带提示与刷新标记。 */
    public static final class Result {
        public final List<Item> items = new ArrayList<>();
        public final List<String> toasts = new ArrayList<>();
        public String lazyValue = "";
        public boolean refresh;
        public String error = "";
        public String fetchError = "";
    }

    // ---------- 跨页状态 ----------

    private static final Map<String, String> GLOBAL_VARS = new ConcurrentHashMap<>();
    private static final Map<String, Map<String, String>> MY_VARS = new ConcurrentHashMap<>();
    private static final Map<String, String> COOKIES = new ConcurrentHashMap<>();
    private static final Object ITEMS_LOCK = new Object();

    private static Map<String, String> myVars(String ruleTitle) {
        return MY_VARS.computeIfAbsent(ruleTitle, k -> new ConcurrentHashMap<>());
    }

    private static File itemsFile(Context context) {
        File ext = new File(Environment.getExternalStorageDirectory(), "TV/TyHiker");
        if (!ext.isDirectory()) ext.mkdirs();
        if (ext.isDirectory()) return new File(ext, "items.json");
        File inner = new File(context.getFilesDir(), "TyHiker");
        if (!inner.isDirectory()) inner.mkdirs();
        return new File(inner, "items.json");
    }

    private static JSONObject loadItems(Context context) {
        synchronized (ITEMS_LOCK) {
            File file = itemsFile(context);
            if (!file.isFile()) return new JSONObject();
            try (InputStream in = new FileInputStream(file)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                return new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
            } catch (Exception e) {
                return new JSONObject();
            }
        }
    }

    private static void saveItems(Context context, JSONObject all) {
        synchronized (ITEMS_LOCK) {
            try {
                File file = itemsFile(context);
                File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
                try (OutputStream out = new FileOutputStream(tmp)) {
                    out.write(all.toString().getBytes(StandardCharsets.UTF_8));
                }
                if (!tmp.renameTo(file)) {
                    try (OutputStream out = new FileOutputStream(file)) {
                        out.write(all.toString().getBytes(StandardCharsets.UTF_8));
                    }
                    tmp.delete();
                }
            } catch (Exception ignored) {
            }
        }
    }

    // ---------- 规则字段 ----------

    public static String field(HkRuleStore.Rule rule, String key) {
        return rule == null || rule.raw == null ? "" : rule.raw.optString(key, "").trim();
    }

    /** class_name/area_name 等 & 分隔字段拆分；空字段返回空表。 */
    public static List<String> splitAmp(String text) {
        List<String> list = new ArrayList<>();
        if (isEmpty(text)) return list;
        for (String part : text.split("&", -1)) list.add(part.trim());
        return list;
    }

    /** 首页/搜索地址模板替换：fyclass/fyarea/fysort/fyyear/fypage/**。 */
    public static String buildPageUrl(String template, String fyClass, String fyArea,
                                      String fySort, String fyYear, int page, String keyword) {
        String url = template == null ? "" : template;
        url = url.replace("fyclass", fyClass == null ? "" : fyClass);
        url = url.replace("fyarea", fyArea == null ? "" : fyArea);
        url = url.replace("fysort", fySort == null ? "" : fySort);
        url = url.replace("fyyear", fyYear == null ? "" : fyYear);
        url = url.replace("fypage", String.valueOf(Math.max(1, page)));
        if (keyword != null) {
            try {
                url = url.replace("**", java.net.URLEncoder.encode(keyword, "UTF-8"));
            } catch (Exception e) {
                url = url.replace("**", keyword);
            }
        }
        return url;
    }

    /** pages 子页表（原文可能是 JSON 字符串或数组）。 */
    public static List<JSONObject> pages(HkRuleStore.Rule rule) {
        List<JSONObject> list = new ArrayList<>();
        if (rule == null || rule.raw == null) return list;
        Object value = rule.raw.opt("pages");
        JSONArray array = null;
        if (value instanceof JSONArray) array = (JSONArray) value;
        else if (value instanceof String && !((String) value).trim().isEmpty()) {
            try {
                array = new JSONArray((String) value);
            } catch (Exception ignored) {
            }
        }
        if (array == null) return list;
        for (int i = 0; i < array.length(); i++) {
            JSONObject page = array.optJSONObject(i);
            if (page != null) list.add(page);
        }
        return list;
    }

    public static JSONObject findPage(HkRuleStore.Rule rule, String path) {
        if (path == null) return null;
        String want = path.trim();
        for (JSONObject page : pages(rule)) {
            if (want.equals(page.optString("path", "").trim())
                    || want.equals(page.optString("name", "").trim())) return page;
        }
        return null;
    }

    public static boolean isJsRule(String ruleText) {
        return ruleText != null && ruleText.trim().startsWith("js:");
    }

    private static String stripJs(String ruleText) {
        String text = ruleText == null ? "" : ruleText.trim();
        return text.startsWith("js:") ? text.substring(3) : text;
    }

    public static String uaOf(HkRuleStore.Rule rule) {
        String ua = field(rule, "ua").toLowerCase(Locale.ROOT);
        if (ua.contains("pc") || ua.contains("desktop")) return PC_UA;
        return MOBILE_UA;
    }

    public static boolean looksLikeVideo(String url) {
        if (isEmpty(url)) return false;
        String lower = url.replaceAll("#[^#]*#", "").toLowerCase(Locale.ROOT);
        int query = lower.indexOf('?');
        String path = query >= 0 ? lower.substring(0, query) : lower;
        return path.endsWith(".m3u8") || path.endsWith(".mp4") || path.endsWith(".mkv")
                || path.endsWith(".flv") || path.endsWith(".avi") || path.endsWith(".mov")
                || path.endsWith(".mp3") || path.endsWith(".aac") || lower.contains(".m3u8?");
    }

    // ---------- 执行入口（阻塞，须后台线程） ----------

    /** 首页：find_rule（js 或选择器），url 为已替换分类/页码的模板结果。 */
    public static Result home(Context context, HkRuleStore.Rule rule, String url, int page) {
        String findRule = field(rule, "find_rule");
        if (findRule.isEmpty()) {
            Result result = new Result();
            result.error = "这条规则没有 find_rule，无法打开首页";
            return result;
        }
        if (isJsRule(findRule)) {
            return runJs(context, rule, stripJs(findRule), url, page, "", true);
        }
        return runSelector(context, rule, url, findRule,
                isEmpty(rule.colType) ? "movie_3" : rule.colType);
    }

    /** 二级详情：detail_find_rule（js 或选择器），MY_URL 为条目地址。 */
    public static Result detail(Context context, HkRuleStore.Rule rule, String url, int page) {
        String detailRule = field(rule, "detail_find_rule");
        String colType = field(rule, "detail_col_type");
        if (colType.isEmpty()) colType = "movie_1";
        if (detailRule.isEmpty()) {
            Result result = new Result();
            result.error = "这条规则没有 detail_find_rule";
            return result;
        }
        if (isJsRule(detailRule)) {
            return runJs(context, rule, stripJs(detailRule), url, page, "", false);
        }
        return runSelector(context, rule, url, detailRule, colType);
    }

    /** 跨规则搜索预筛：与 search() 分支严格对齐，注定报错的规则不跑。 */
    public static boolean searchable(HkRuleStore.Rule rule) {
        if (!field(rule, "searchFind").isEmpty()) return true;
        String findRule = field(rule, "find_rule");
        return !field(rule, "search_url").isEmpty() && !findRule.isEmpty() && !isJsRule(findRule);
    }

    /** 规则内搜索：searchFind 优先，没有则 search_url 模板 + find_rule。 */
    public static Result search(Context context, HkRuleStore.Rule rule, String keyword, int page) {
        String searchFind = field(rule, "searchFind");
        String searchUrl = buildPageUrl(field(rule, "search_url"), "", "", "", "", page, keyword);
        if (!searchFind.isEmpty()) {
            if (isJsRule(searchFind)) {
                Result jsResult = runJs(context, rule, stripJs(searchFind),
                        searchUrl.isEmpty() ? field(rule, "url") : searchUrl, page, keyword, false);
                if (!jsResult.items.isEmpty() || searchUrl.isEmpty()) return jsResult;
                // JS 搜索返回空时兜底走 search_url + find_rule 选择器。
                String fallbackRule = field(rule, "find_rule");
                if (!fallbackRule.isEmpty() && !isJsRule(fallbackRule)) {
                    Result fallback = runSelector(context, rule, searchUrl, fallbackRule,
                            isEmpty(rule.colType) ? "movie_3" : rule.colType);
                    if (!fallback.items.isEmpty()) return fallback;
                }
                return jsResult;
            }
            return runSelector(context, rule, searchUrl, searchFind,
                    isEmpty(field(rule, "sdetail_col_type"))
                            ? "movie_1" : field(rule, "sdetail_col_type"));
        }
        String findRule = field(rule, "find_rule");
        if (!searchUrl.isEmpty() && !findRule.isEmpty() && !isJsRule(findRule)) {
            return runSelector(context, rule, searchUrl, findRule,
                    isEmpty(rule.colType) ? "movie_3" : rule.colType);
        }
        Result result = new Result();
        result.error = "这条规则没有搜索规则（searchFind/search_url）";
        return result;
    }

    /** pages 子页：按 path 找子页规则执行（js 或选择器）。 */
    public static Result page(Context context, HkRuleStore.Rule rule, String path, int page, String input) {
        JSONObject sub = findPage(rule, path);
        Result result = new Result();
        if (sub == null) {
            result.error = "没找到子页：" + path;
            return result;
        }
        String code = sub.optString("rule", "");
        String colType = sub.optString("col_type", "movie_3");
        if (isJsRule(code) || !looksLikeSelector(code)) {
            return runJs(context, rule, stripJs(code), "hiker://page/" + path, page,
                    input == null ? "" : input, false);
        }
        return runSelector(context, rule, field(rule, "url"), code, colType);
    }

    /** 直接执行一段 JS（条目 url 为 js:… 时）。 */
    public static Result js(Context context, HkRuleStore.Rule rule, String code,
                            String myUrl, int page, String input) {
        return runJs(context, rule, stripJs(code), myUrl, page, input == null ? "" : input, false);
    }

    /**
     * 执行条目 url 里编码的函数：$('').rule/lazyRule、$.toString 生成的
     * @tyrule=/@tylazy=/@tyinput= 形态，以及原版 url@rule=js:… 形态。
     */
    public static Result encoded(Context context, HkRuleStore.Rule rule, String url,
                                 int page, String input) {
        Result result = new Result();
        if (url == null) {
            result.error = "地址为空";
            return result;
        }
        int ruleAt = url.indexOf("@rule=");
        int lazyAt = url.indexOf("@lazyRule=");
        if (lazyAt >= 0 && (ruleAt < 0 || lazyAt < ruleAt)) ruleAt = lazyAt;
        if (ruleAt >= 0 && !url.contains("@tyrule=") && !url.contains("@tylazy=")) {
            String base = url.substring(0, ruleAt);
            String marker = url.startsWith("@lazyRule=", ruleAt) ? "@lazyRule=" : "@rule=";
            String code = url.substring(ruleAt + marker.length());
            return runJs(context, rule, stripJs(code),
                    base.isEmpty() ? "hiker://empty" : base, page,
                    input == null ? "" : input, false);
        }
        for (String marker : new String[]{"@tyrule=", "@tylazy=", "@tyinput="}) {
            int at = url.indexOf(marker);
            if (at < 0) continue;
            String base = url.substring(0, at);
            String payload = url.substring(at + marker.length());
            try {
                String json = new String(Base64.decode(payload, Base64.URL_SAFE),
                        StandardCharsets.UTF_8);
                JSONObject obj = new JSONObject(json);
                String fn = obj.optString("fn", "");
                JSONArray args = obj.optJSONArray("args");
                if (fn.isEmpty()) throw new Exception("编码函数为空");
                String argsJson = args == null ? "[]" : args.toString();
                String effectiveInput = input != null && !input.isEmpty() ? input : base;
                String code = "var __fn = (" + fn + ");"
                        + "var __args = JSON.parse(" + JSONObject.quote(argsJson) + ");"
                        + "if (__args.length === 0) __args = [input];"
                        + "return __fn.apply(null, __args);";
                return runJs(context, rule, code,
                        base.isEmpty() ? "hiker://empty" : base, page, effectiveInput, false);
            } catch (Exception e) {
                result.error = "条目函数解码失败：" + e.getMessage();
                return result;
            }
        }
        result.error = "不是可执行的条目地址";
        return result;
    }

    public static boolean isEncoded(String url) {
        return url != null && (url.contains("@tyrule=") || url.contains("@tylazy=")
                || url.contains("@tyinput=") || url.contains("@rule=")
                || url.contains("@lazyRule="));
    }

    private static boolean looksLikeSelector(String code) {
        String text = code == null ? "" : code.trim();
        return text.startsWith(".") || text.startsWith("#") || text.startsWith("body")
                || text.matches("^[a-zA-Z][\\w-]*(\\s|&&|;|\\.|#|:).*");
    }

    // ---------- 选择器 find_rule ----------

    /**
     * 非 JS 的 find_rule：列表选择器;标题;链接;图片;描述（后四段可省，
     * 缺省 a&&Text / a&&href / img&&src / 空）。抓页面后逐条解析。
     */
    private static Result runSelector(Context context, HkRuleStore.Rule rule, String url,
                                      String findRule, String colType) {
        Result result = new Result();
        if (isEmpty(url) || url.startsWith("hiker://")) {
            result.error = "选择器规则需要 http(s) 页面地址，当前地址：" + url;
            return result;
        }
        Execution exec = new Execution(context, rule, url);
        String html = exec.fetch(url, new JSONObject());
        if (html.isEmpty()) {
            result.error = exec.fetchError.isEmpty() ? "页面抓取为空" : exec.fetchError;
            return result;
        }
        String[] parts = findRule.split(";", -1);
        String listRule = parts[0].trim();
        String titleRule = parts.length > 1 && !parts[1].trim().isEmpty() ? parts[1].trim() : "a&&Text";
        String urlRule = parts.length > 2 && !parts[2].trim().isEmpty() ? parts[2].trim() : "a&&href";
        String picRule = parts.length > 3 && !parts[3].trim().isEmpty() ? parts[3].trim() : "img&&src";
        String descRule = parts.length > 4 ? parts[4].trim() : "";
        List<String> fragments = parseDomForArray(html, listRule, url);
        if (fragments.isEmpty()) {
            // 列表选择器没命中时把整页当一条，避免空白无解释。
            result.error = "列表选择器没匹配到内容：" + listRule;
            return result;
        }
        for (String fragment : fragments) {
            Item item = new Item();
            item.title = parseDom(fragment, titleRule, url).trim();
            item.url = parseDom(fragment, urlRule, url).trim();
            item.picUrl = parseDom(fragment, picRule, url).trim();
            item.desc = descRule.isEmpty() ? "" : parseDom(fragment, descRule, url).trim();
            item.colType = colType;
            if (item.title.isEmpty() && item.url.isEmpty()) continue;
            if (item.title.isEmpty()) item.title = item.url;
            result.items.add(item);
        }
        return result;
    }

    // ---------- parseDom 选择器（自写，语义对齐海阔 && 链） ----------

    private static final Pattern ATTR_OPTION =
            Pattern.compile("[A-Za-z][A-Za-z0-9_-]*(\\|\\|[A-Za-z][A-Za-z0-9_-]*)*");

    /** parseDom(html, rule)：&& 链末段 Text/Html/属性名取首个匹配，否则返回首个匹配 outerHtml。 */
    public static String parseDom(String html, String rule, String baseUrl) {
        if (html == null || rule == null || rule.trim().isEmpty()) return "";
        String text = rule.trim();
        if ("Text".equals(text) || "body&&Text".equals(text)) {
            return Jsoup.parse(html).text();
        }
        if ("Html".equals(text) || "body&&Html".equals(text)) {
            return Jsoup.parse(html).html();
        }
        String option = "";
        String selector = text;
        if (text.contains("&&")) {
            String[] segments = text.split("&&");
            String last = segments[segments.length - 1].trim();
            if ("Text".equals(last) || "Html".equals(last) || ATTR_OPTION.matcher(last).matches()) {
                option = last;
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < segments.length - 1; i++) {
                    if (sb.length() > 0) sb.append("&&");
                    sb.append(segments[i]);
                }
                selector = sb.toString();
            }
        }
        Elements elements = select(html, selector);
        if (elements.isEmpty()) return "";
        Element first = elements.first();
        if (first == null) return "";
        if (option.isEmpty()) return first.outerHtml();
        if ("Text".equals(option)) return first.text();
        if ("Html".equals(option)) return first.html();
        for (String attr : option.split("\\|\\|")) {
            String value = first.attr(attr.trim());
            if (value == null || value.isEmpty()) continue;
            if (attr.trim().equalsIgnoreCase("style") && value.contains("url(")) {
                Matcher m = Pattern.compile("url\\((.*?)\\)").matcher(value);
                if (m.find()) value = m.group(1).replaceAll("^['\"]|['\"]$", "");
            }
            return resolveUrl(baseUrl, value.trim());
        }
        return "";
    }

    /** parseDomForArray(html, rule)：返回全部匹配的 outerHtml（末段 Text 时返回文本表）。 */
    public static List<String> parseDomForArray(String html, String rule, String baseUrl) {
        List<String> list = new ArrayList<>();
        if (html == null || rule == null || rule.trim().isEmpty()) return list;
        String text = rule.trim();
        boolean wantText = text.endsWith("&&Text");
        String selector = wantText ? text.substring(0, text.length() - "&&Text".length()) : text;
        Elements elements = select(html, selector);
        for (Element element : elements) {
            list.add(wantText ? element.text() : element.outerHtml());
        }
        return list;
    }

    private static Elements select(String html, String selectorChain) {
        Document doc = Jsoup.parse(html == null ? "" : html);
        Elements current = new Elements(doc);
        for (String segment : selectorChain.split("&&")) {
            String css = segment.trim();
            if (css.isEmpty() || "body".equals(css)) continue;
            String[] excludes = css.split("--");
            css = excludes[0].trim();
            if (css.isEmpty()) continue;
            Elements next;
            try {
                next = current.select(css);
            } catch (Exception e) {
                return new Elements();
            }
            if (excludes.length > 1 && !next.isEmpty()) {
                next = next.clone();
                for (int i = 1; i < excludes.length; i++) {
                    try {
                        next.select(excludes[i].trim()).remove();
                    } catch (Exception ignored) {
                    }
                }
            }
            current = next;
            if (current.isEmpty()) break;
        }
        // current 首元素是 Document 本身时（选择器只有 body）返回 body 元素。
        if (current.size() == 1 && current.first() instanceof Document) {
            Elements body = new Elements();
            if (doc.body() != null) body.add(doc.body());
            return body;
        }
        return current;
    }

    public static String resolveUrl(String base, String child) {
        if (child == null) return "";
        String value = child.trim();
        if (value.isEmpty() || value.startsWith("http://") || value.startsWith("https://")
                || value.startsWith("hiker://") || value.startsWith("data:")
                || value.startsWith("magnet:") || value.startsWith("ftp:")) return value;
        if (isEmpty(base) || !base.startsWith("http")) return value;
        try {
            return new URI(base).resolve(value).toString();
        } catch (Exception e) {
            return value;
        }
    }

    // ---------- JS 运行时子集 ----------

    private static Result runJs(Context context, HkRuleStore.Rule rule, String code,
                                String myUrl, int page, String input, boolean runPreRule) {
        Result result = new Result();
        Execution exec = new Execution(context, rule, myUrl == null ? "" : myUrl);
        QuickJSContext ctx = null;
        try {
            ensureNative();
            ctx = QuickJSContext.create();
            final Execution execRef = exec;
            JSCallFunction bridge = args -> execRef.nativeCall(args);
            ctx.getGlobalObject().setProperty("__tyNative", bridge);
            ctx.evaluate("globalThis.MY_URL = " + JSONObject.quote(exec.myUrl) + ";"
                    + "globalThis.MY_PAGE = " + Math.max(1, page) + ";"
                    + "globalThis.MY_TICKET = '';"
                    + "globalThis.input = " + JSONObject.quote(input == null ? "" : input) + ";"
                    + "globalThis.MY_KEYWORD = " + JSONObject.quote(input == null ? "" : input) + ";"
                    + "globalThis.MY_RULE = JSON.parse("
                    + JSONObject.quote(rule.raw == null ? "{}" : rule.raw.toString()) + ");");
            ctx.evaluate(BOOTSTRAP);
            if (runPreRule) {
                String preRule = field(rule, "preRule");
                if (isJsRule(preRule) || (!preRule.isEmpty() && !looksLikeSelector(preRule))) {
                    try {
                        ctx.evaluate(wrap(stripJs(preRule)));
                    } catch (Throwable e) {
                        exec.toasts.add("preRule 执行失败：" + shortError(e));
                    }
                }
            }
            ctx.evaluate(wrap(code == null ? "" : code));
            Object readBack = ctx.evaluate(
                    "JSON.stringify({result: (globalThis.__tyResult === undefined ? null : globalThis.__tyResult),"
                            + " ret: (globalThis.__tyReturn === undefined ? null : globalThis.__tyReturn)})");
            String json = readBack == null ? "{}" : String.valueOf(readBack);
            JSONObject envelope = new JSONObject(json);
            JSONArray items = envelope.optJSONArray("result");
            if (items == null) items = envelope.optJSONArray("ret");
            if (items != null) {
                for (int i = 0; i < items.length(); i++) {
                    JSONObject obj = items.optJSONObject(i);
                    if (obj == null) continue;
                    Item item = itemFrom(obj, rule);
                    if (item != null) result.items.add(item);
                }
            } else {
                Object ret = envelope.opt("ret");
                if (ret == null || JSONObject.NULL.equals(ret)) ret = envelope.opt("result");
                if (ret != null && !JSONObject.NULL.equals(ret)) {
                    result.lazyValue = ret instanceof String ? (String) ret : ret.toString();
                }
            }
        } catch (Throwable e) {
            result.error = shortError(e);
        } finally {
            if (ctx != null) {
                try {
                    ctx.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
        result.toasts.addAll(exec.toasts);
        result.refresh = exec.refresh;
        result.fetchError = exec.fetchError;
        if (result.items.isEmpty() && result.lazyValue.isEmpty()
                && result.error.isEmpty() && !result.refresh) {
            result.error = exec.fetchError.isEmpty()
                    ? "规则执行完没有返回内容（setResult 为空）"
                    : "抓取失败：" + exec.fetchError;
        }
        return result;
    }

    private static String wrap(String code) {
        return "globalThis.__tyResult = null; globalThis.__tyReturn = undefined;"
                + "globalThis.__tyReturn = (function(){\n" + code + "\n})();";
    }

    private static Item itemFrom(JSONObject obj, HkRuleStore.Rule rule) {
        Item item = new Item();
        item.title = stringValue(obj.opt("title"));
        item.desc = stringValue(obj.opt("desc"));
        item.url = stringValue(obj.opt("url"));
        item.picUrl = firstNonEmpty(stringValue(obj.opt("pic_url")),
                stringValue(obj.opt("img")), stringValue(obj.opt("pic")),
                stringValue(obj.opt("image")));
        item.colType = stringValue(obj.opt("col_type"));
        if (item.colType.isEmpty()) {
            item.colType = isEmpty(rule.colType) ? "text_1" : rule.colType;
        }
        item.extra = obj.optJSONObject("extra");
        if (item.title.isEmpty() && item.url.isEmpty() && item.picUrl.isEmpty()
                && !"line".equals(item.colType) && !"line_blank".equals(item.colType)
                && !"blank_block".equals(item.colType)) return null;
        return item;
    }

    private static String stringValue(Object value) {
        if (value == null || JSONObject.NULL.equals(value)) return "";
        return String.valueOf(value).trim();
    }

    private static String firstNonEmpty(String... values) {
        for (String value : values) if (!isEmpty(value)) return value;
        return "";
    }

    private static String shortError(Throwable e) {
        String message = e.getMessage();
        if (isEmpty(message)) message = e.toString();
        message = message.trim();
        return message.length() > 500 ? message.substring(0, 500) + "…" : message;
    }

    private static synchronized void ensureNative() {
        if (nativeLoaded) return;
        QuickJSLoader.init();
        nativeLoaded = true;
    }

    /** 单次执行的宿主侧状态：fetch/变量/提示都记在这里。 */
    private static final class Execution {
        final Context context;
        final HkRuleStore.Rule rule;
        final String myUrl;
        final List<String> toasts = new ArrayList<>();
        boolean refresh;
        String fetchError = "";

        Execution(Context context, HkRuleStore.Rule rule, String myUrl) {
            this.context = context.getApplicationContext();
            this.rule = rule;
            this.myUrl = myUrl == null ? "" : myUrl;
        }

        String nativeCall(Object[] args) {
            try {
                String name = args != null && args.length > 0 ? String.valueOf(args[0]) : "";
                JSONArray params = new JSONArray(
                        args != null && args.length > 1 && args[1] != null
                                ? String.valueOf(args[1]) : "[]");
                Object value = dispatch(name, params);
                JSONObject envelope = new JSONObject();
                envelope.put("ok", true);
                envelope.put("value", value == null ? JSONObject.NULL : value);
                return envelope.toString();
            } catch (Throwable e) {
                try {
                    JSONObject envelope = new JSONObject();
                    envelope.put("ok", false);
                    envelope.put("error", shortError(e));
                    return envelope.toString();
                } catch (Exception ignored) {
                    return "{\"ok\":false,\"error\":\"native error\"}";
                }
            }
        }

        private Object dispatch(String name, JSONArray p) throws Exception {
            switch (name) {
                case "fetch": {
                    String url = p.optString(0, "");
                    JSONObject options = p.optJSONObject(1);
                    return fetch(url, options == null ? new JSONObject() : options);
                }
                case "batchFetch": {
                    JSONArray reqs = p.optJSONArray(0);
                    JSONArray out = new JSONArray();
                    if (reqs != null) {
                        int n = reqs.length();
                        String[] results = new String[n];
                        java.util.concurrent.ExecutorService pool =
                                java.util.concurrent.Executors.newFixedThreadPool(Math.min(8, Math.max(1, n)));
                        java.util.List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
                        for (int i = 0; i < n; i++) {
                            final int at = i;
                            JSONObject one = reqs.optJSONObject(i);
                            String oneUrl = one == null ? "" : one.optString("url", "");
                            JSONObject oneOptions = one == null ? null : one.optJSONObject("options");
                            futures.add(pool.submit(() -> {
                                results[at] = fetch(oneUrl,
                                        oneOptions == null ? new JSONObject() : oneOptions);
                                return null;
                            }));
                        }
                        for (java.util.concurrent.Future<?> f : futures) {
                            try { f.get(65, java.util.concurrent.TimeUnit.SECONDS); }
                            catch (Exception ignored) { }
                        }
                        pool.shutdownNow();
                        for (String r : results) out.put(r == null ? "" : r);
                    }
                    return out;
                }
                case "parseDom":
                    return parseDom(p.optString(0, ""), p.optString(1, ""), myUrl);
                case "parseDomForHtml":
                    return parseDom(p.optString(0, ""), p.optString(1, ""), myUrl);
                case "parseDomForArray": {
                    JSONArray array = new JSONArray();
                    for (String s : parseDomForArray(p.optString(0, ""), p.optString(1, ""), myUrl)) {
                        array.put(s);
                    }
                    return array;
                }
                case "pd":
                    return parseDom(p.optString(0, ""), p.optString(1, ""),
                            p.optString(2, myUrl));
                case "getVar": {
                    String v = GLOBAL_VARS.get(p.optString(0, ""));
                    return v == null ? p.optString(1, "") : v;
                }
                case "putVar":
                    GLOBAL_VARS.put(p.optString(0, ""), p.optString(1, ""));
                    return p.optString(1, "");
                case "clearVar":
                    GLOBAL_VARS.remove(p.optString(0, ""));
                    return "";
                case "getMyVar": {
                    String v = myVars(rule.title).get(p.optString(0, ""));
                    return v == null ? p.optString(1, "") : v;
                }
                case "putMyVar":
                    myVars(rule.title).put(p.optString(0, ""), p.optString(1, ""));
                    return p.optString(1, "");
                case "clearMyVar":
                    myVars(rule.title).remove(p.optString(0, ""));
                    return "";
                case "getItem": {
                    JSONObject all = loadItems(context);
                    JSONObject mine = all.optJSONObject(rule.title);
                    String v = mine == null ? null : mine.optString(p.optString(0, ""), null);
                    return v == null ? p.optString(1, "") : v;
                }
                case "setItem": {
                  synchronized (ITEMS_LOCK) {
                    JSONObject all = loadItems(context);
                    JSONObject mine = all.optJSONObject(rule.title);
                    if (mine == null) {
                        mine = new JSONObject();
                        all.put(rule.title, mine);
                    }
                    mine.put(p.optString(0, ""), p.optString(1, ""));
                    saveItems(context, all);
                  }
                    return p.optString(1, "");
                }
                case "clearItem": {
                  synchronized (ITEMS_LOCK) {
                    JSONObject all = loadItems(context);
                    JSONObject mine = all.optJSONObject(rule.title);
                    if (mine != null) {
                        mine.remove(p.optString(0, ""));
                        saveItems(context, all);
                    }
                  }
                    return "";
                }
                case "toast":
                    toasts.add(p.optString(0, ""));
                    return "";
                case "refreshPage":
                    refresh = true;
                    return "";
                case "pageRule": {
                    JSONObject sub = findPage(rule, p.optString(0, ""));
                    if (sub == null) throw new Exception("没找到子页：" + p.optString(0, ""));
                    return stripJs(sub.optString("rule", ""));
                }
                case "base64Encode":
                    return Base64.encodeToString(
                            p.optString(0, "").getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
                case "base64Decode": {
                    String compact = p.optString(0, "").replaceAll("\\s+", "")
                            .replace('-', '+').replace('_', '/');
                    while (compact.length() % 4 != 0) compact += "=";
                    return new String(Base64.decode(compact, Base64.DEFAULT),
                            StandardCharsets.UTF_8);
                }
                case "md5": {
                    MessageDigest digest = MessageDigest.getInstance("MD5");
                    byte[] hash = digest.digest(p.optString(0, "").getBytes(StandardCharsets.UTF_8));
                    StringBuilder sb = new StringBuilder();
                    for (byte b : hash) sb.append(String.format(Locale.ROOT, "%02x", b));
                    return sb.toString();
                }
                case "joinUrl":
                    return resolveUrl(p.optString(0, ""), p.optString(1, ""));
                case "getCookie": {
                    String host = hostOf(p.optString(0, ""));
                    String cookie = COOKIES.get(host);
                    return cookie == null ? "" : cookie;
                }
                case "setCookie":
                    COOKIES.put(hostOf(p.optString(0, "")), p.optString(1, ""));
                    return "";
                default:
                    throw new Exception("不支持的海阔 API：" + name + "（第九十三刀补长尾）");
            }
        }

        private String headerValue(JSONObject headers, String name) {
            Iterator<String> keys = headers.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                if (key.equalsIgnoreCase(name)) return headers.optString(key, "");
            }
            return "";
        }

        private String hostOf(String url) {
            try {
                String host = new URI(url).getHost();
                return host == null ? url : host;
            } catch (Exception e) {
                return url;
            }
        }

        /** fetch 子集：http(s) 同步请求、hiker://page 子页、hiker://empty 空串。失败返回空串并记因。 */
        String fetch(String url, JSONObject options) {
            String target = url == null ? "" : url.trim();
            if (target.isEmpty() || target.startsWith("hiker://empty")) return "";
            if (target.startsWith("hiker://page/")) {
                String path = target.substring("hiker://page/".length());
                int query = path.indexOf('?');
                if (query >= 0) path = path.substring(0, query);
                try {
                    path = URLDecoder.decode(path, "UTF-8");
                } catch (Exception ignored) {
                }
                JSONObject sub = findPage(rule, path);
                if (sub == null) {
                    fetchError = "没找到子页：" + path;
                    return "";
                }
                return sub.toString();
            }
            if (target.startsWith("hiker://")) return "";
            if (!target.startsWith("http://") && !target.startsWith("https://")) {
                target = resolveUrl(myUrl, target);
            }
            String method = options.optString("method", "GET").toUpperCase(Locale.ROOT);
            JSONObject headers = options.optJSONObject("headers");
            if (headers == null && options.opt("headers") instanceof String) {
                try {
                    headers = new JSONObject(options.optString("headers", ""));
                } catch (Exception ignored) {
                }
            }
            Object bodyValue = options.opt("body");
            byte[] body = null;
            String contentType = null;
            if (bodyValue != null && !JSONObject.NULL.equals(bodyValue)) {
                if (bodyValue instanceof JSONObject && headers != null
                        && headerValue(headers, "content-type")
                                .toLowerCase(Locale.ROOT).contains("form-urlencoded")) {
                    StringBuilder form = new StringBuilder();
                    Iterator<String> keys = ((JSONObject) bodyValue).keys();
                    while (keys.hasNext()) {
                        String key = keys.next();
                        if (form.length() > 0) form.append('&');
                        form.append(java.net.URLEncoder.encode(key, StandardCharsets.UTF_8))
                                .append('=')
                                .append(java.net.URLEncoder.encode(
                                        ((JSONObject) bodyValue).optString(key, ""),
                                        StandardCharsets.UTF_8));
                    }
                    body = form.toString().getBytes(StandardCharsets.UTF_8);
                } else if (bodyValue instanceof JSONObject || bodyValue instanceof JSONArray) {
                    body = bodyValue.toString().getBytes(StandardCharsets.UTF_8);
                    contentType = "application/json; charset=utf-8";
                } else {
                    body = String.valueOf(bodyValue).getBytes(StandardCharsets.UTF_8);
                }
                if ("GET".equals(method)) method = "POST";
            }
            int timeout = options.optInt("timeout", 15000);
            if (timeout <= 0) timeout = 15000;
            if (timeout > 60000) timeout = 60000;
            String charsetName = options.optString("charset", "");
            String current = target;
            String currentMethod = method;
            byte[] currentBody = body;
            for (int redirect = 0; redirect <= 5; redirect++) {
                HttpURLConnection conn = null;
                try {
                    conn = (HttpURLConnection) new URL(current).openConnection();
                    conn.setConnectTimeout(timeout);
                    conn.setReadTimeout(timeout);
                    conn.setInstanceFollowRedirects(false);
                    conn.setRequestMethod(currentMethod);
                    conn.setRequestProperty("User-Agent", uaOf(rule));
                    String cookie = COOKIES.get(hostOf(current));
                    if (!isEmpty(cookie)) conn.setRequestProperty("Cookie", cookie);
                    if (headers != null) {
                        Iterator<String> keys = headers.keys();
                        while (keys.hasNext()) {
                            String key = keys.next();
                            conn.setRequestProperty(key, headers.optString(key, ""));
                            if (key.equalsIgnoreCase("content-type")) contentType = null;
                        }
                    }
                    if (contentType != null && currentBody != null) {
                        conn.setRequestProperty("Content-Type", contentType);
                    }
                    if (currentBody != null) {
                        conn.setDoOutput(true);
                        conn.setRequestProperty("Content-Length",
                                String.valueOf(currentBody.length));
                        try (OutputStream out = conn.getOutputStream()) {
                            out.write(currentBody);
                        }
                    }
                    int code = conn.getResponseCode();
                    String setCookie = conn.getHeaderField("Set-Cookie");
                    if (!isEmpty(setCookie)) {
                        COOKIES.put(hostOf(current), setCookie.split(";")[0]);
                    }
                    if (code == 301 || code == 302 || code == 303
                            || code == 307 || code == 308) {
                        String location = conn.getHeaderField("Location");
                        if (isEmpty(location) || redirect == 5) {
                            fetchError = "重定向失败 HTTP " + code;
                            return "";
                        }
                        current = resolveUrl(current, location);
                        if (code == 303 || ((code == 301 || code == 302)
                                && !"GET".equals(currentMethod))) {
                            currentMethod = "GET";
                            currentBody = null;
                        }
                        continue;
                    }
                    InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
                    if (in == null) {
                        if (code >= 400) fetchError = "HTTP " + code + " " + current;
                        return "";
                    }
                    byte[] bytes;
                    try (InputStream stream = in) {
                        ByteArrayOutputStream out = new ByteArrayOutputStream();
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = stream.read(buf)) > 0) {
                            out.write(buf, 0, n);
                            if (out.size() > MAX_BYTES) throw new Exception("响应过大");
                        }
                        bytes = out.toByteArray();
                    }
                    if (code >= 400) fetchError = "HTTP " + code + " " + current;
                    Charset charset = StandardCharsets.UTF_8;
                    String wanted = !charsetName.isEmpty() ? charsetName
                            : charsetOf(conn.getContentType());
                    if (!isEmpty(wanted)) {
                        try {
                            charset = Charset.forName(wanted);
                        } catch (Exception ignored) {
                        }
                    }
                    return new String(bytes, charset);
                } catch (Exception e) {
                    fetchError = shortError(e) + "（" + current + "）";
                    return "";
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
            return "";
        }

        private String charsetOf(String contentType) {
            if (contentType == null) return "";
            Matcher m = Pattern.compile("(?i)charset=([\\w-]+)").matcher(contentType);
            return m.find() ? m.group(1) : "";
        }
    }

    /**
     * JS 引导层（自写）：把海阔常用全局 API 映射到宿主桥 __tyNative，
     * $.require/$.toString/$('').rule/lazyRule 在 JS 侧编码函数与参数。
     */
    private static final String BOOTSTRAP = """
            (function(){
              function call(name, args){
                var raw = globalThis.__tyNative(name, JSON.stringify(args || []));
                var env = JSON.parse(raw);
                if (!env.ok) throw new Error(env.error || ('native ' + name + ' failed'));
                return env.value;
              }
              function b64(text){
                var bytes = unescape(encodeURIComponent(text));
                var chars = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_';
                var out = '';
                for (var i = 0; i < bytes.length; i += 3) {
                  var a = bytes.charCodeAt(i);
                  var b = i + 1 < bytes.length ? bytes.charCodeAt(i + 1) : 0;
                  var c = i + 2 < bytes.length ? bytes.charCodeAt(i + 2) : 0;
                  out += chars.charAt(a >> 2);
                  out += chars.charAt(((a & 3) << 4) | (b >> 4));
                  if (i + 1 < bytes.length) out += chars.charAt(((b & 15) << 2) | (c >> 6));
                  if (i + 2 < bytes.length) out += chars.charAt(c & 63);
                }
                return out;
              }
              if (typeof globalThis.console === 'undefined') {
                globalThis.console = { log: function(){}, error: function(){},
                  warn: function(){}, info: function(){} };
              }
              if (typeof globalThis.setTimeout === 'undefined') {
                globalThis.setTimeout = function(fn){
                  if (typeof fn === 'function') { try { fn(); } catch(e){} }
                  return 0;
                };
                globalThis.clearTimeout = function(){};
              }
              if (typeof globalThis.URL === 'undefined') {
                globalThis.URL = function(url, base){
                  var href = String(url);
                  if (base && !/^[a-zA-Z][a-zA-Z0-9+.-]*:/.test(href)) {
                    href = call('joinUrl', [String(base), href]);
                  }
                  var m = href.match(/^([a-zA-Z][a-zA-Z0-9+.-]*:)\\/\\/([^\\/?#]*)([^?#]*)(\\?[^#]*)?(#.*)?$/);
                  this.href = href;
                  this.protocol = m ? m[1] : '';
                  this.host = m ? m[2] : '';
                  this.hostname = this.host.split(':')[0];
                  this.pathname = m && m[3] ? m[3] : '/';
                  this.search = m && m[4] ? m[4] : '';
                  this.hash = m && m[5] ? m[5] : '';
                  this.origin = this.protocol + '//' + this.host;
                  var search = this.search;
                  this.searchParams = { get: function(k){
                    var pairs = search.replace(/^\\?/, '').split('&');
                    for (var i = 0; i < pairs.length; i++) {
                      var kv = pairs[i].split('=');
                      if (decodeURIComponent(kv[0]) === k) {
                        return kv.length > 1 ? decodeURIComponent(kv.slice(1).join('=')) : '';
                      }
                    }
                    return null;
                  } };
                };
              }
              function encode(kind, base, fn, args){
                var payload = b64(JSON.stringify({fn: String(fn), args: args || []}));
                return (base ? String(base) : 'hiker://empty') + '@ty' + kind + '=' + payload;
              }
              globalThis.fetch = function(url, options){ return call('fetch', [String(url), options || {}]); };
              globalThis.request = globalThis.fetch;
              globalThis.batchFetch = function(reqs){ return call('batchFetch', [reqs || []]); };
              globalThis.getParam = function(k){
                var m = String(globalThis.MY_URL || '').match(new RegExp('[?&]' + k + '=([^&#]*)'));
                if (!m) return '';
                try { return decodeURIComponent(m[1]); } catch(e) { return m[1]; }
              };
              globalThis.post = function(url, body, options){
                var o = options || {}; o.method = 'POST'; o.body = body;
                return call('fetch', [String(url), o]);
              };
              globalThis.setResult = function(d){ globalThis.__tyResult = d; return d; };
              globalThis.setHomeResult = globalThis.setResult;
              globalThis.setSearchResult = globalThis.setResult;
              globalThis.parseDom = function(html, rule){ return call('parseDom', [String(html), String(rule)]); };
              globalThis.parseDomForHtml = function(html, rule){ return call('parseDomForHtml', [String(html), String(rule)]); };
              globalThis.parseDomForArray = function(html, rule){ return call('parseDomForArray', [String(html), String(rule)]); };
              globalThis.pdfh = globalThis.parseDom;
              globalThis.pdfa = globalThis.parseDomForArray;
              globalThis.pd = function(html, rule, url){ return call('pd', [String(html), String(rule), url ? String(url) : '']); };
              globalThis.getVar = function(k, d){ var v = call('getVar', [String(k), d === undefined ? '' : String(d)]); return v; };
              globalThis.putVar = function(k, v){ return call('putVar', [String(k), String(v)]); };
              globalThis.clearVar = function(k){ return call('clearVar', [String(k)]); };
              globalThis.getMyVar = function(k, d){ return call('getMyVar', [String(k), d === undefined ? '' : String(d)]); };
              globalThis.putMyVar = function(k, v){ return call('putMyVar', [String(k), String(v)]); };
              globalThis.clearMyVar = function(k){ return call('clearMyVar', [String(k)]); };
              globalThis.getItem = function(k, d){ return call('getItem', [String(k), d === undefined ? '' : String(d)]); };
              globalThis.setItem = function(k, v){ return call('setItem', [String(k), String(v)]); };
              globalThis.clearItem = function(k){ return call('clearItem', [String(k)]); };
              globalThis.toast = function(msg){ return call('toast', [String(msg)]); };
              globalThis.log = function(){ try { console.log(Array.prototype.slice.call(arguments).join(' ')); } catch(e){} };
              globalThis.refreshPage = function(){ return call('refreshPage', []); };
              globalThis.confirm = function(){ return false; };
              globalThis.base64Encode = function(s){ return call('base64Encode', [String(s)]); };
              globalThis.base64Decode = function(s){ return call('base64Decode', [String(s)]); };
              globalThis.md5 = function(s){ return call('md5', [String(s)]); };
              globalThis.urljoin = function(a, b){ return call('joinUrl', [String(a), String(b)]); };
              globalThis.buildUrl = globalThis.urljoin;
              globalThis.getCookie = function(url){ return call('getCookie', [String(url)]); };
              globalThis.setCookie = function(url, cookie){ return call('setCookie', [String(url), String(cookie)]); };
              globalThis.encodeUrl = function(s){ return encodeURIComponent(String(s)); };
              globalThis.isVideo = function(url){
                return /\\.(m3u8|mp4|mkv|flv|avi|mov|mp3|aac)(\\?|$)/i.test(String(url));
              };
              globalThis.getMobileUA = function(){ return '""" + MOBILE_UA + """
            '; };
              globalThis.getPCUA = function(){ return '""" + PC_UA + """
            '; };
              globalThis.getUa = globalThis.getMobileUA;
              var required = {};
              function requirePage(path){
                var key = String(path);
                if (required[key]) return required[key];
                var code = /^https?:\\/\\//.test(key)
                  ? globalThis.fetch(key, {})
                  : call('pageRule', [key.replace(/^hiker:\\/\\/page\\//, '')]);
                var prev = globalThis.$.exports;
                globalThis.$.exports = {};
                globalThis.exports = globalThis.$.exports;
                globalThis.module = { exports: globalThis.$.exports };
                var returned = (0, eval)(code);
                var exp = globalThis.$.exports;
                if (globalThis.module && globalThis.module.exports
                    && globalThis.module.exports !== exp
                    && Object.keys(globalThis.module.exports).length > 0) {
                  exp = globalThis.module.exports;
                } else if (returned && typeof returned === 'object'
                    && Object.keys(exp).length === 0) {
                  exp = returned;
                }
                globalThis.$.exports = prev;
                required[key] = exp;
                return exp;
              }
              function $(base){
                var obj = {};
                obj.rule = function(fn){ return encode('rule', base, fn, Array.prototype.slice.call(arguments, 1)); };
                obj.lazyRule = function(fn){ return encode('lazy', base, fn, Array.prototype.slice.call(arguments, 1)); };
                obj.input = function(fn){ return encode('input', base, fn, Array.prototype.slice.call(arguments, 1)); };
                obj.confirm = function(fn){ return encode('rule', base, fn, Array.prototype.slice.call(arguments, 1)); };
                return obj;
              }
              $.exports = {};
              $.require = requirePage;
              $.toString = function(fn){ return encode('rule', 'hiker://empty', fn, Array.prototype.slice.call(arguments, 1)); };
              globalThis.$ = $;
              globalThis.require = requirePage;
              globalThis.lazyRule = function(fn){ return encode('lazy', 'hiker://empty', fn, Array.prototype.slice.call(arguments, 1)); };
            })();
            """;
}
