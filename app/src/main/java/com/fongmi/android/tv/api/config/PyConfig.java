package com.fongmi.android.tv.api.config;

import android.net.Uri;
import android.text.TextUtils;

import com.fongmi.android.tv.api.Decoder;
import com.fongmi.android.tv.server.Server;
import com.fongmi.android.tv.utils.UrlUtil;
import com.fongmi.chaquo.Loader;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Json;
import com.github.catvod.utils.Path;
import com.github.catvod.utils.Util;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import okhttp3.Response;

/**
 * 点播接口 py 配置（pyconfig）：配置地址直接指向本地/在线 .py 脚本，
 * 脚本动态生成配置 JSON 后喂现有解析链（Decoder 相对路径拼接、CatSource 规范化、
 * VodConfig.parseConfig），与普通 json 接口走同一条路。
 *
 * <p>地址形态都认：
 * <ul>
 *   <li>在线：{@code https://example.com/dir/config.py}（可带 query），
 *       下载到缓存执行，配置里相对路径按网址所在目录拼；</li>
 *   <li>完整绝对路径：{@code /storage/emulated/0/自动加载/影视.py}；</li>
 *   <li>相对存储根的简写：{@code 自动加载/影视.py}、{@code /自动加载/影视.py}；</li>
 *   <li>{@code file://} 形态：{@code file://自动加载/影视.py}（简写）、
 *       {@code file:///storage/emulated/0/自动加载/影视.py}（绝对）。</li>
 * </ul>
 * 本地脚本按真实路径执行（__file__、同目录 import、扫描同目录文件夹都成立，
 * 自动加载包原样可跑），配置里 {@code ./jar/...} 等相对路径按脚本所在文件夹拼，
 * 拼法与本地 json 配置一致：转成本地服务器 /file/ 地址，jar/py/js/ext 都能拉。
 *
 * <p>执行失败一律抛异常走既有配置失败路径（提示/接口故障切换），不闪退；
 * 调用方在执行成功前不清旧站源，失败时旧配置原样保留。
 */
final class PyConfig {

    private static final String TAG = "pyconfig";
    private static final Pattern SCHEME = Pattern.compile("^[a-zA-Z][a-zA-Z0-9+.-]*:");
    private static final String[] FILE_EXTS = {".jar", ".py", ".js", ".json", ".html", ".htm", ".txt", ".m3u"};

    /** 配置脚本的串行锁：sys.path 注入是进程级状态，两个 py 配置不并发执行。 */
    private static final Object EXEC_LOCK = new Object();

    private PyConfig() {
    }

    /** json 为已拼好相对路径的配置文本；baseUrl 供 CatSource.normalize 补基址。 */
    record Result(String json, String baseUrl) {
    }

    static boolean isPyConfig(String address) {
        if (TextUtils.isEmpty(address)) return false;
        String value = address.trim();
        int cut = value.length();
        for (char mark : new char[]{'?', '#', ';'}) {
            int index = value.indexOf(mark);
            if (index >= 0) cut = Math.min(cut, index);
        }
        return value.substring(0, cut).toLowerCase(Locale.ROOT).endsWith(".py");
    }

    /**
     * 执行 py 配置并返回拼好相对路径的 JSON。
     *
     * @param privateLoad 原源 worker 私有加载：禁主 Server，本地相对路径拼 file:// 地址
     */
    static Result execute(String address, boolean privateLoad, String tag) throws Exception {
        String value = address == null ? "" : address.trim();
        String lower = value.toLowerCase(Locale.ROOT);
        Result raw = lower.startsWith("http://") || lower.startsWith("https://")
                ? executeOnline(value, tag)
                : executeLocal(value, privateLoad);
        String json = Decoder.fixRelative(raw.baseUrl(), raw.json());
        return new Result(rebaseBareRelative(json, raw.baseUrl(), value), raw.baseUrl());
    }

    private static Result executeLocal(String address, boolean privateLoad) throws Exception {
        File file = resolveLocalFile(address);
        String json = runScript(file);
        return new Result(json, localBaseUrl(file, privateLoad));
    }

    private static Result executeOnline(String address, String tag) throws Exception {
        String url = UrlUtil.convert(address);
        String source;
        String finalUrl;
        try (Response response = OkHttp.newCall(url, tag).execute()) {
            if (!response.isSuccessful()) throw new IOException("py 配置下载失败 HTTP " + response.code() + ": " + address);
            source = response.body() == null ? "" : response.body().string();
            // 重定向后的最终地址才是相对路径的基准目录，与 Decoder.getJson 同规矩。
            finalUrl = response.request().url().toString();
        }
        if (TextUtils.isEmpty(source.trim())) throw new IOException("py 配置下载内容为空: " + address);
        File cache = writeCache(address, source);
        return new Result(runScript(cache), finalUrl);
    }

    private static String runScript(File file) throws Exception {
        synchronized (EXEC_LOCK) {
            try {
                String json = Loader.executeConfigFile(file.getAbsolutePath());
                if (TextUtils.isEmpty(json) || TextUtils.isEmpty(json.trim())) {
                    throw new IllegalStateException("py 配置脚本返回为空: " + file.getName());
                }
                return json;
            } catch (Throwable e) {
                SpiderDebug.log(TAG, e);
                e.printStackTrace();
                throw new Exception("py 配置执行失败（" + file.getName() + "）: " + rootMessage(e), e);
            }
        }
    }

    /** PyException 的 message 带整段 traceback，只取最后一行给用户看。 */
    private static String rootMessage(Throwable error) {
        String message = error.getMessage();
        if (TextUtils.isEmpty(message)) return error.getClass().getSimpleName();
        String last = "";
        for (String line : message.split("\n")) if (!line.trim().isEmpty()) last = line.trim();
        return last.length() > 300 ? last.substring(0, 300) : last;
    }

    /**
     * 本地地址解析：完整绝对路径、相对存储根简写、file:// 三种都认。
     * 候选逐个试存在性，第一个真实文件胜出——简写与绝对同名时按系统目录优先绝对、
     * 其余优先存储根简写（{@code /自动加载/影视.py} 指的是存储根下的自动加载）。
     */
    static File resolveLocalFile(String address) throws IOException {
        String value = address.trim().replace('\\', '/');
        int cut = value.length();
        for (char mark : new char[]{'?', '#'}) {
            int index = value.indexOf(mark);
            if (index >= 0) cut = Math.min(cut, index);
        }
        value = value.substring(0, cut);
        if (value.toLowerCase(Locale.ROOT).startsWith("file:")) {
            value = value.substring("file:".length());
            if (value.startsWith("//")) value = value.substring(2);
            value = Uri.decode(value);
        }
        File root = Path.root();
        Set<File> candidates = new LinkedHashSet<>();
        if (value.startsWith("/")) {
            String stripped = value.replaceFirst("^/+", "");
            boolean system = value.startsWith(root.getAbsolutePath() + "/")
                    || value.startsWith("/storage/") || value.startsWith("/sdcard/")
                    || value.startsWith("/data/") || value.startsWith("/mnt/");
            if (system) {
                candidates.add(new File(value));
                candidates.add(new File(root, stripped));
            } else {
                candidates.add(new File(root, stripped));
                candidates.add(new File(value));
            }
        } else {
            String relative = value;
            while (relative.startsWith("./")) relative = relative.substring(2);
            candidates.add(new File(root, relative));
            candidates.add(new File("/" + relative));
        }
        for (File candidate : candidates) {
            if (candidate.isFile()) return candidate.getCanonicalFile();
        }
        StringBuilder tried = new StringBuilder();
        for (File candidate : candidates) {
            if (tried.length() > 0) tried.append("、");
            tried.append(candidate.getAbsolutePath());
        }
        throw new FileNotFoundException("py 配置文件不存在: " + address + "（已试 " + tried + "）");
    }

    /**
     * 本地相对路径基准：与本地 json 配置同一拼法——file:// 简写经 UrlUtil.convert
     * 转本地服务器 /file/ 地址，Decoder.fixRelative 再把 ./ 拼到脚本所在文件夹。
     */
    private static String localBaseUrl(File file, boolean privateLoad) throws IOException {
        if (privateLoad) return file.toURI().toString();
        Server.get().start();
        String path = file.getAbsolutePath();
        String rootPath = Path.root().getCanonicalFile().getAbsolutePath();
        String relative = path.startsWith(rootPath + "/") ? path.substring(rootPath.length() + 1) : path.replaceFirst("^/+", "");
        String encoded = relative.replace(" ", "%20").replace("#", "%23").replace("?", "%3F");
        return UrlUtil.convert("file://" + encoded);
    }

    private static File writeCache(String address, String source) throws IOException {
        File dir = Path.cache("pyconfig");
        if (!dir.exists()) dir.mkdirs();
        File target = new File(dir, Util.md5(address) + ".py");
        File temp = new File(dir, target.getName() + ".tmp");
        try (FileOutputStream output = new FileOutputStream(temp)) {
            output.write(source.getBytes(StandardCharsets.UTF_8));
        }
        if (!temp.renameTo(target)) {
            Path.write(target, source.getBytes(StandardCharsets.UTF_8));
            temp.delete();
        }
        return target;
    }

    /**
     * {@code ./}、{@code ../} 已由 Decoder.fixRelative 全局拼好；这里只补不带 ./ 的
     * 裸相对路径（如 {@code jar/vox.jar}），且只动明确是路径的字段，
     * ext 这类可能装令牌的字符串仅在以已知文件后缀结尾时才拼。
     * 顺带校验返回确是 JSON 对象/数组，坏了在这里报清楚而不是下游抛解析错。
     */
    private static String rebaseBareRelative(String json, String baseUrl, String address) throws Exception {
        JsonElement root;
        try {
            root = Json.parse(json);
        } catch (Throwable e) {
            throw new Exception("py 配置返回的不是 JSON（" + address + "）: " + rootMessage(e), e);
        }
        if (root == null || (!root.isJsonObject() && !root.isJsonArray())) {
            throw new Exception("py 配置返回的不是 JSON 对象/数组: " + address);
        }
        if (!root.isJsonObject()) return json;
        JsonObject object = root.getAsJsonObject();
        rebaseField(object, "spider", baseUrl, true);
        rebaseField(object, "wallpaper", baseUrl, true);
        for (JsonElement element : objectList(object, "sites")) {
            if (!element.isJsonObject()) continue;
            JsonObject site = element.getAsJsonObject();
            rebaseField(site, "jar", baseUrl, true);
            rebaseField(site, "homePage", baseUrl, true);
            // type 3 的 api 是脚本/jar 类路径；采集站 api 是接口地址，不动。
            if ("3".equals(Json.safeString(site, "type"))) rebaseField(site, "api", baseUrl, true);
            rebaseField(site, "ext", baseUrl, false);
            JsonElement ext = site.get("ext");
            if (ext != null && ext.isJsonObject()) {
                for (String key : ext.getAsJsonObject().keySet()) rebaseField(ext.getAsJsonObject(), key, baseUrl, false);
            }
        }
        for (String key : new String[]{"lives", "parses"}) {
            for (JsonElement element : objectList(object, key)) {
                if (element.isJsonObject()) rebaseField(element.getAsJsonObject(), "url", baseUrl, false);
            }
        }
        return object.toString();
    }

    /** sites/lives/parses 形态不合规时返回空表，形态问题留给下游解析报错，不在这里拦。 */
    private static java.util.List<JsonElement> objectList(JsonObject object, String key) {
        JsonElement element = object.get(key);
        if (element == null || !element.isJsonArray()) return java.util.Collections.emptyList();
        java.util.List<JsonElement> result = new java.util.ArrayList<>();
        for (JsonElement item : element.getAsJsonArray()) if (item.isJsonObject()) result.add(item);
        return result;
    }

    private static void rebaseField(JsonObject object, String key, String baseUrl, boolean pathField) {
        JsonElement element = object.get(key);
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) return;
        String value = element.getAsString().trim();
        if (!isBareRelative(value, pathField)) return;
        object.addProperty(key, UrlUtil.resolve(baseUrl, value));
    }

    private static boolean isBareRelative(String value, boolean pathField) {
        if (value.isEmpty() || value.startsWith("/") || value.startsWith(".") || value.startsWith("csp_")) return false;
        if (SCHEME.matcher(value).find() || value.contains(" ") || value.startsWith("{") || value.startsWith("[")) return false;
        if (!value.contains("/")) return false;
        if (pathField) return true;
        String lower = value.toLowerCase(Locale.ROOT);
        for (String ext : FILE_EXTS) if (lower.endsWith(ext)) return true;
        return false;
    }
}
