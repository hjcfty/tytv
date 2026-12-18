package com.cfty.tv.app;

import android.text.TextUtils;

import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.api.loader.BaseLoader;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Style;
import com.fongmi.android.tv.utils.UrlUtil;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.utils.Path;
import com.github.catvod.utils.Util;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 天扬应用本地源临时站构造（应用页点开与重开恢复共用一条路）。
 *
 * <p>registry 里保存了抽源时的原站完整 JSON（siteConfig）与来源顶层环境（sourceEnv）。
 * 构造时先按原站 JSON 原样建 Site（indexs/searchable/quickSearch/changeable/categories/
 * header/timeout/style/ext/playUrl 等不硬改），再覆盖三样东西：
 * 内部 key（防不同接口同名打架）、用户改过的源名、命名空间与 spider 原站 key。
 * 下载版 jar 不从公共存储直接加载：复制到应用缓存 jar 目录并保留原 jar;md5 身份，
 * JarLoader 命中缓存校验后从缓存加载，与整接口直连同一条路。
 */
public final class LocalSiteFactory {

    private LocalSiteFactory() {
    }

    public static final class Prepared {
        public final Site site;
        /** 非空表示 jar 预加载失败原因，调用方应明确提示而不是进空白页。 */
        public final String error;

        Prepared(Site site, String error) {
            this.site = site;
            this.error = error == null ? "" : error;
        }
    }

    public static File localDir() {
        return new File(new File(Path.root(), "TV"), "TyLocalPy");
    }

    /** 来源分组标识：优先 registry 存的 sourceId，其次按入口地址哈希。 */
    public static String sourceId(JSONObject obj) {
        String stored = obj.optString("sourceId", "");
        if (!TextUtils.isEmpty(stored)) return stored;
        String jsonUrl = obj.optString("jsonUrl", "");
        if (!TextUtils.isEmpty(jsonUrl)) return "src-" + sha256(jsonUrl).substring(0, 16);
        return "local";
    }

    public static String namespace(JSONObject obj) {
        return "ty-local:" + sourceId(obj);
    }

    public static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(text.hashCode());
        }
    }

    /** 只构造 Site 并应用来源环境，不预加载 jar（重开恢复在配置加载线程里用）。 */
    public static Site build(JSONObject obj) {
        String type = obj.optString("type", "");
        String key = obj.optString("key", "");
        String name = obj.optString("name", "");
        JSONObject siteConfig = obj.optJSONObject("siteConfig");
        JSONObject sourceEnv = obj.optJSONObject("sourceEnv");
        String spider = sourceEnv == null ? "" : sourceEnv.optString("spider", "");
        String jar = obj.optString("jar", "");
        if (TextUtils.isEmpty(spider)) spider = jar;

        Site site;
        if (siteConfig != null) {
            try {
                site = Site.objectFrom(JsonParser.parseString(siteConfig.toString()), spider);
            } catch (Exception e) {
                site = new Site();
            }
            if (TextUtils.isEmpty(site.getApi()) && TextUtils.isEmpty(site.getName())) site = new Site();
        } else {
            site = new Site();
        }

        String url = obj.optString("url", "");
        String file = obj.optString("file", "");
        // 下载版 py/js/html 用本地文件，url 只记上游地址供手动刷新比对。
        if (obj.optInt("downloaded", 0) == 1 && !TextUtils.isEmpty(file)) url = "";
        String api = obj.optString("api", "");
        boolean hasExt = obj.has("ext");
        boolean hasPlayUrl = obj.has("playUrl");
        switch (type) {
            case "jar" -> {
                site.setType(3);
                if (!TextUtils.isEmpty(api)) site.setApi(api);
                if (hasExt) site.setExt(obj.optString("ext", ""));
                if (hasPlayUrl) site.setPlayUrl(obj.optString("playUrl", ""));
                site.setJar(TextUtils.isEmpty(jar) ? site.getJar() : jar);
            }
            case "caiji" -> {
                if (siteConfig == null || !siteConfig.has("type")) site.setType(1);
                if (!TextUtils.isEmpty(api)) site.setApi(api);
                if (hasExt) site.setExt(obj.optString("ext", ""));
                if (hasPlayUrl) site.setPlayUrl(obj.optString("playUrl", ""));
            }
            case "html" -> {
                site.setType(3);
                site.setApi("csp_Builtin");
                site.setHomePage(!TextUtils.isEmpty(url) ? url
                        : UrlUtil.convert("file://TV/TyLocalPy/" + key + "/" + file));
                site.setExt(obj.optString("ext", ""));
                site.setJar("");
            }
            default -> {
                // py / js：api 是脚本直链或本地文件服务地址，原站其它字段保留。
                site.setType(3);
                site.setApi(!TextUtils.isEmpty(url) ? url
                        : UrlUtil.convert("file://TV/TyLocalPy/" + key + "/" + file));
                if (hasExt) site.setExt(obj.optString("ext", ""));
                if (hasPlayUrl) site.setPlayUrl(obj.optString("playUrl", ""));
                site.setJar("");
                site.setHomePage("");
            }
        }
        if (site.getStyle() == null) site.setStyle(Style.rect());
        site.setKey(key);
        if (!TextUtils.isEmpty(name)) site.setName(name);
        site.setNamespace(namespace(obj));
        String spiderKey = obj.optString("siteKey", "");
        if (TextUtils.isEmpty(spiderKey) && siteConfig != null) spiderKey = siteConfig.optString("key", "");
        site.setSpiderKey(TextUtils.isEmpty(spiderKey) ? key : spiderKey);
        applyEnvironment(obj, site);
        return site;
    }

    /** 来源顶层环境按命名空间作用域应用，切回接口站自动失效，不污染当前点播配置。 */
    public static void applyEnvironment(JSONObject obj, Site site) {
        JSONObject sourceEnv = obj.optJSONObject("sourceEnv");
        JsonObject env = null;
        if (sourceEnv != null) {
            try {
                env = JsonParser.parseString(sourceEnv.toString()).getAsJsonObject();
            } catch (Exception ignored) {
            }
        }
        VodConfig.get().setLocalEnvironment(site.getNamespace(), env);
    }

    /**
     * 构造 + jar 预加载（与整接口直连先 parseJar 顶层 spider 的时机对齐）。
     * 必须在后台线程调用：在线 jar 会下载，下载版 jar 会复制到应用缓存。
     */
    public static Prepared prepare(JSONObject obj) {
        Site site = build(obj);
        if (!"jar".equals(obj.optString("type", ""))) return new Prepared(site, "");
        String jar = site.getJar();
        if (TextUtils.isEmpty(jar)) return new Prepared(site, "该源没有 jar 地址，请手动刷新或重新导入");
        try {
            if (obj.optInt("downloaded", 0) == 1) {
                String error = copyDownloadedJarToCache(obj, jar);
                if (!TextUtils.isEmpty(error)) return new Prepared(site, error);
            }
            BaseLoader.get().parseJar(jar, true);
            if (!BaseLoader.get().isJarLoaded(jar)) {
                String error = BaseLoader.get().jarError(jar);
                return new Prepared(site, TextUtils.isEmpty(error) ? "jar 加载失败，请手动刷新或重新下载该源" : error);
            }
            return new Prepared(site, "");
        } catch (Throwable e) {
            SpiderDebug.log("ty-local", "prepare jar error key=%s error=%s", site.getKey(), e.toString());
            return new Prepared(site, "jar 加载失败：" + e.getMessage());
        }
    }

    /**
     * 下载版 jar 在公共存储 TV/TyLocalPy/jars/ 只作备份；加载前复制到应用缓存
     * Path.jar(原 jar 地址) 并校验 md5，Site.jar 保持原「地址;md5;…」身份，
     * JarLoader 命中缓存校验后从缓存只读加载。共用 jar 缓存已对就不重复复制。
     */
    private static String copyDownloadedJarToCache(JSONObject obj, String jar) {
        String jarFile = obj.optString("jarFile", "");
        if (TextUtils.isEmpty(jarFile)) return "";
        File source = new File(new File(localDir(), "jars"), jarFile);
        if (!source.isFile()) return "本地 jar 文件丢失（" + jarFile + "），请重新下载导入该源";
        String[] texts = jar.split(";md5;");
        String address = texts[0].trim();
        String md5 = texts.length > 1 ? texts[1].trim() : "";
        File cache = Path.jar(address);
        try {
            if (!md5.isEmpty() && md5.length() == 32 && Util.equals(address, md5)) return "";
            if (!md5.isEmpty() && md5.length() == 32) {
                String actual = Util.md5(source);
                if (!md5.equalsIgnoreCase(actual)) {
                    return "本地 jar 与接口 md5 不一致，请手动刷新后重新下载该源";
                }
            }
            File dir = Path.jar();
            if (!dir.exists()) dir.mkdirs();
            if (cache.exists()) cache.setWritable(true);
            File temp = new File(dir, cache.getName() + ".part");
            try (FileInputStream in = new FileInputStream(source);
                 FileOutputStream out = new FileOutputStream(temp)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
            }
            if (cache.exists() && !cache.delete()) {
                temp.delete();
                return "jar 缓存文件被占用，请稍后重试";
            }
            if (!temp.renameTo(cache)) {
                Path.copy(temp, cache);
                temp.delete();
            }
            SpiderDebug.log("ty-local", "jar copied to cache file=%s size=%s", cache.getName(), cache.length());
            return "";
        } catch (Exception e) {
            SpiderDebug.log("ty-local", "jar copy error file=%s error=%s", jarFile, e.toString());
            return "jar 复制到缓存失败：" + e.getMessage();
        }
    }
}
