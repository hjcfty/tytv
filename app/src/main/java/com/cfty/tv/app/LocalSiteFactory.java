package com.cfty.tv.app;

import android.text.TextUtils;

import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Style;
import com.fongmi.android.tv.utils.UrlUtil;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.utils.Path;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.json.JSONArray;
import org.json.JSONObject;


import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 天扬应用本地源临时站构造（应用页点开与重开恢复共用一条路）。
 *
 * <p>registry 里保存了抽源时的原站完整 JSON（siteConfig）与来源顶层环境（sourceEnv）。
 * 构造时先按原站 JSON 原样建 Site（indexs/searchable/quickSearch/changeable/categories/
 * header/timeout/style/ext/playUrl 等不硬改），再覆盖三样东西：
 * 内部 key（防不同接口同名打架）、用户改过的源名、命名空间与 spider 原站 key。
 * 第七十刀起不再抽取/加载 jar 源：已导入 jar 源点开直接提示可删，不构造临时站。
 */
public final class LocalSiteFactory {

    private LocalSiteFactory() {
    }

    public static final class Prepared {
        public final Site site;
        /** 非空表示打开失败原因，调用方应明确提示而不是进空白页。 */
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

    /** registry 里是否有这个内部 key（判断旧版把本地 key 写进接口 home 的遗留）。 */
    public static boolean isLocalKey(String key) {
        if (TextUtils.isEmpty(key)) return false;
        try {
            String text = Path.read(new File(localDir(), "registry.json"));
            if (TextUtils.isEmpty(text)) return false;
            JSONArray array = new JSONArray(text);
            for (int i = 0; i < array.length(); i++) {
                JSONObject obj = array.optJSONObject(i);
                if (obj != null && key.equals(obj.optString("key"))) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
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

    /** 聚合搜索的本地站 registry 原始对象（点开结果时按 key 应用来源环境）。 */
    private static final Map<String, JSONObject> SEARCH_OBJECTS = new HashMap<>();

    /** 只构造 Site 并应用来源环境，不预加载 jar（重开恢复在配置加载线程里用）。 */
    public static Site build(JSONObject obj) {
        return build(obj, true);
    }

    private static Site build(JSONObject obj, boolean applyEnv) {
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
        if (applyEnv) applyEnvironment(obj, site);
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
     * 搜索范围「本地源」：读 registry 构造全部可搜本地临时站。
     * py/js/采集参与；html 是 csp_Builtin 网页站无搜索实现、jar 已不再加载，一并排除；
     * 抽源原站 searchable=0 尊重原配置不搜。构造时不逐个应用来源环境
     * （环境只对当前 home 生效，逐个应用会互相顶掉），点开某条结果时再按 key 应用。
     * 调用方须在后台线程（读清单文件）。
     */
    public static List<Site> searchableSites() {
        List<Site> out = new ArrayList<>();
        Map<String, JSONObject> objects = new HashMap<>();
        Set<String> seen = new HashSet<>();
        try {
            String text = Path.read(new File(localDir(), "registry.json"));
            if (TextUtils.isEmpty(text)) return out;
            JSONArray array = new JSONArray(text);
            for (int i = 0; i < array.length(); i++) {
                JSONObject obj = array.optJSONObject(i);
                if (obj == null) continue;
                String key = obj.optString("key", "");
                String type = obj.optString("type", "");
                if (TextUtils.isEmpty(key) || !seen.add(key)) continue;
                if ("html".equals(type) || "jar".equals(type)) continue;
                String file = obj.optString("file", "");
                String url = obj.optString("url", "");
                String api = obj.optString("api", "");
                if (TextUtils.isEmpty(file) && TextUtils.isEmpty(url) && TextUtils.isEmpty(api)) continue;
                if (!"caiji".equals(type) && TextUtils.isEmpty(url)
                        && !new File(new File(localDir(), key), file).isFile()) continue;
                Site site = build(obj, false);
                if (!site.isSearchable() || site.isEmpty()) continue;
                out.add(site);
                objects.put(key, obj);
            }
        } catch (Exception ignored) {
        }
        synchronized (SEARCH_OBJECTS) {
            SEARCH_OBJECTS.clear();
            SEARCH_OBJECTS.putAll(objects);
        }
        return out;
    }

    /** 点开本地聚合搜索结果前应用该源来源环境（与应用页点开同一条路）。 */
    public static void applySearchSiteEnvironment(Site site) {
        if (site == null) return;
        JSONObject obj;
        synchronized (SEARCH_OBJECTS) {
            obj = SEARCH_OBJECTS.get(site.getKey());
        }
        if (obj != null) applyEnvironment(obj, site);
    }

    /**
     * 构造临时站。jar 源第七十刀起不再加载：直接返回明确提示，
     * 调用方留在列表，用户可在「全部」里长按删除。
     */
    public static Prepared prepare(JSONObject obj) {
        if ("jar".equals(obj.optString("type", ""))) {
            return new Prepared(build(obj),
                    "jar 源已不再支持抽取和加载，这个源打不开了，可在列表里长按删除");
        }
        return new Prepared(build(obj), "");
    }
}
