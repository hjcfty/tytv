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

import org.json.JSONArray;
import org.json.JSONObject;

import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderNull;

import java.io.File;
import java.net.IDN;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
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
        /** true 表示已按来源整配置复刻直连环境（VodConfig 已切到来源配置）。 */
        public final boolean fullEnv;

        Prepared(Site site, String error) {
            this(site, error, false);
        }

        Prepared(Site site, String error, boolean fullEnv) {
            this.site = site;
            this.error = error == null ? "" : error;
            this.fullEnv = fullEnv;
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

    // ---------- 来源整配置快照（按 sourceId 一份，不每源重复存 97 站） ----------

    public static File snapshotFile(String sourceId) {
        String safe = sourceId == null ? "local" : sourceId.replaceAll("[^A-Za-z0-9._-]", "_");
        return new File(new File(localDir(), "sources"), safe + ".json");
    }

    public static boolean hasSnapshot(JSONObject obj) {
        return loadSnapshot(obj) != null;
    }

    /** 保存来源整配置快照（导入/手动刷新解析时调用），原子写。root 须已拼好相对路径。 */
    public static void saveSnapshot(String sourceId, String entryUrl, String baseUrl, JSONObject root) {
        if (TextUtils.isEmpty(sourceId) || root == null || root.optJSONArray("sites") == null) return;
        try {
            JSONObject wrapper = new JSONObject();
            wrapper.put("version", 1);
            wrapper.put("sourceId", sourceId);
            wrapper.put("entryUrl", entryUrl == null ? "" : entryUrl);
            wrapper.put("baseUrl", baseUrl == null ? "" : baseUrl);
            wrapper.put("updatedAt", System.currentTimeMillis());
            wrapper.put("config", new JSONObject(root.toString()));
            File file = snapshotFile(sourceId);
            File dir = file.getParentFile();
            if (dir != null && !dir.exists()) dir.mkdirs();
            File temp = new File(dir, file.getName() + ".part");
            try (OutputStreamWriter writer = new OutputStreamWriter(new FileOutputStream(temp), StandardCharsets.UTF_8)) {
                writer.write(wrapper.toString());
            }
            if (file.exists() && !file.delete()) {
                temp.delete();
                return;
            }
            if (!temp.renameTo(file)) {
                Path.copy(temp, file);
                temp.delete();
            }
            SpiderDebug.log("ty-local", "source snapshot saved sourceId=%s sites=%s",
                    sourceId, root.optJSONArray("sites").length());
        } catch (Exception e) {
            SpiderDebug.log("ty-local", "source snapshot save error sourceId=%s error=%s", sourceId, e.toString());
        }
    }

    public static JSONObject loadSnapshot(JSONObject obj) {
        try {
            File file = snapshotFile(sourceId(obj));
            if (!file.isFile()) return null;
            String text = Path.read(file);
            if (TextUtils.isEmpty(text)) return null;
            JSONObject wrapper = new JSONObject(text);
            JSONObject config = wrapper.optJSONObject("config");
            if (config == null || config.optJSONArray("sites") == null) return null;
            return wrapper;
        } catch (Exception e) {
            SpiderDebug.log("ty-local", "source snapshot load error error=%s", e.toString());
            return null;
        }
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
        // jar 抽源有来源整配置快照时走全环境：Guard 类 jar 可能校验当前配置域名、
        // 站源表与 home 原 key，临时站挂在用户接口下会被静默拒成空白（第六十五刀真机实证）。
        if ("jar".equals(obj.optString("type", "")) && hasSnapshot(obj)) return prepareFull(obj);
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
     * jar 抽源全环境打开：以来源整配置快照为当前 VodConfig 环境、home 设原站 key，
     * 完整复刻把来源接口填进点播接口直连的路径。原用户接口由 VodConfig 备份，
     * 切回接口/打开非 jar 本地源时恢复，不写接口列表、不顶掉 config_0。
     * 必须在后台线程调用。
     */
    public static Prepared prepareFull(JSONObject obj) {
        JSONObject snapshot = loadSnapshot(obj);
        if (snapshot == null) return new Prepared(build(obj), "来源整配置快照缺失，请手动刷新一次补全", false);
        JSONObject root = snapshot.optJSONObject("config");
        String entryUrl = obj.optString("jsonUrl", "");
        if (TextUtils.isEmpty(entryUrl)) entryUrl = snapshot.optString("entryUrl", "");
        if (TextUtils.isEmpty(entryUrl)) entryUrl = snapshot.optString("baseUrl", "");
        // registry 里存的是 punycode 入口；直连时用户填的是中文域名，Guard 若校验
        // 当前配置域名，punycode 与中文域名可能对不上。还原成中文域名再作 config.url。
        entryUrl = unicodeHost(entryUrl);
        String homeKey = obj.optString("siteKey", "");
        JSONObject siteConfig = obj.optJSONObject("siteConfig");
        if (TextUtils.isEmpty(homeKey) && siteConfig != null) homeKey = siteConfig.optString("key", "");
        if (TextUtils.isEmpty(homeKey)) homeKey = obj.optString("key", "");
        String jar = obj.optString("jar", "");
        if (TextUtils.isEmpty(jar) && siteConfig != null) jar = siteConfig.optString("jar", "");
        if (TextUtils.isEmpty(jar)) jar = root.optString("spider", "");
        try {
            if (obj.optInt("downloaded", 0) == 1 && !TextUtils.isEmpty(jar)) {
                String error = copyDownloadedJarToCache(obj, jar);
                if (!TextUtils.isEmpty(error)) return new Prepared(build(obj), error, false);
            }
            JSONObject effectiveRoot = new JSONObject(root.toString());
            // 下载版全环境仍用本地已下载 jar 身份（已复制缓存），不因快照 spider 更新偷偷在线下载新 jar；
            // 上游有更新仍靠手动刷新标「有更新」+重新下载覆盖。
            if (obj.optInt("downloaded", 0) == 1 && !TextUtils.isEmpty(jar)) effectiveRoot.put("spider", jar);
            JsonObject config = JsonParser.parseString(effectiveRoot.toString()).getAsJsonObject();
            Site home = VodConfig.get().activateLocalSource(sourceId(obj), entryUrl, config, homeKey, obj.optString("key", ""));
            if (home == null || home.isEmpty()) {
                return new Prepared(build(obj), "来源配置里找不到原站「" + homeKey + "」，请手动刷新一次", false);
            }
            String siteJar = TextUtils.isEmpty(home.getJar()) ? jar : home.getJar();
            if (!TextUtils.isEmpty(siteJar)) {
                BaseLoader.get().parseJar(siteJar, true);
                if (!BaseLoader.get().isJarLoaded(siteJar)) {
                    String error = BaseLoader.get().jarError(siteJar);
                    return new Prepared(home, TextUtils.isEmpty(error) ? "jar 加载失败，请手动刷新或重新下载该源" : error, true);
                }
            }
            SpiderDebug.log("ty-local", "full env ready sourceId=%s home=%s sites=%s configUrl=%s",
                    sourceId(obj), home.getKey(), VodConfig.get().getSites().size(), VodConfig.getUrl());
            preheatComponent(home);
            return new Prepared(home, "", true);
        } catch (Throwable e) {
            SpiderDebug.log("ty-local", "prepare full error key=%s error=%s", obj.optString("key", ""), e.toString());
            return new Prepared(build(obj), "来源整配置加载失败：" + e.getMessage(), false);
        }
    }

    /** punycode 域名还原中文域名（直连入口原样），解析失败原样返回。 */
    static String unicodeHost(String url) {
        if (TextUtils.isEmpty(url)) return url == null ? "" : url;
        try {
            URI uri = new URI(url.trim());
            String host = uri.getHost();
            if (host == null || !host.contains("xn--")) return url;
            String unicode = IDN.toUnicode(host, IDN.ALLOW_UNASSIGNED);
            // 不能用多参 URI 构造器拼中文 host：它会对非 ASCII host 抛
            // URISyntaxException，被 catch 后原样返回 punycode（67 刀真机实证未还原）。
            // 直接字符串替换 authority 里的 host 段，其余部分原样保留。
            String trimmed = url.trim();
            int schemeEnd = trimmed.indexOf("://");
            if (schemeEnd < 0) return url;
            int hostStart = schemeEnd + 3;
            int at = trimmed.indexOf('@', hostStart);
            if (at >= 0) hostStart = at + 1;
            if (!trimmed.regionMatches(true, hostStart, host, 0, host.length())) return url;
            return trimmed.substring(0, hostStart) + unicode + trimmed.substring(hostStart + host.length());
        } catch (Exception e) {
            return url;
        }
    }

    /**
     * 组件预热：直连时默认 home 是站表第一个站（放牛娃是 indexs=1 的 Douban，
     * ext 指向配置 txt），用户先在它上面停留，Guard 组件在那时下载/解密/加载完，
     * 再点闪电等站才有内容。本地抽源直接打开目标站跳过了这一步，目标站 ext 为空、
     * homeContent 直接返回 0 字。打开目标站前先按直连顺序预热：indexs 站、
     * 配置中心站、站表第一站，逐个 init + homeContent，占位/空就退避重试，
     * 总时长封顶，不把打开拖成无底洞。预热失败不拦打开，摘要写进诊断。
     */
    private static void preheatComponent(Site target) {
        long start = System.currentTimeMillis();
        StringBuilder summary = new StringBuilder();
        try {
            Map<String, Site> picks = new LinkedHashMap<>();
            List<Site> sites = VodConfig.get().getSites();
            for (Site site : sites) if (site.getIndexs() > 0 && picks.size() < 2) picks.put(site.getKey(), site);
            for (Site site : sites) {
                String mark = (site.getKey() + " " + site.getName() + " " + site.getApi()).toLowerCase();
                if (mark.contains("config") || mark.contains("配置中心")) { picks.put(site.getKey(), site); break; }
            }
            if (!sites.isEmpty()) picks.put(sites.get(0).getKey(), sites.get(0));
            picks.remove(target.getKey());
            if (picks.isEmpty()) {
                VodConfig.get().setLocalDiagnosticExtra("preheat: none (target is first/indexs site)");
                return;
            }
            long[] delays = {1500, 3000, 5000};
            for (Site site : picks.values()) {
                if (site.getType() != 3 || !site.getApi().startsWith("csp_")) continue;
                String home = "", video = "";
                int attempts = 0;
                for (int attempt = 0; ; attempt++) {
                    attempts = attempt + 1;
                    Spider spider = site.recent().spider();
                    if (spider == null || spider instanceof SpiderNull) {
                        home = ""; video = "";
                        String jarError = BaseLoader.get().jarError(site.getJar());
                        if (!jarError.isEmpty()) {
                            summary.append(site.getKey()).append("Error=")
                                    .append(jarError.substring(0, Math.min(300, jarError.length())))
                                    .append(" ");
                        }
                        break;
                    }
                    try { home = spider.homeContent(true); } catch (Throwable e) { home = ""; }
                    try { video = spider.homeVideoContent(); } catch (Throwable e) { video = ""; }
                    boolean placeholder = containsPlaceholder(home) || containsPlaceholder(video);
                    boolean empty = (home == null || home.isEmpty()) && (video == null || video.isEmpty());
                    if (!placeholder && !empty) break;
                    if (attempt >= delays.length || System.currentTimeMillis() - start > 15000) break;
                    Thread.sleep(delays[attempt]);
                }
                summary.append(site.getKey()).append("(attempts=").append(attempts)
                        .append(",home=").append(home == null ? 0 : home.length())
                        .append(",video=").append(video == null ? 0 : video.length()).append(") ");
                SpiderDebug.log("ty-local", "preheat site=%s attempts=%s home=%s video=%s cost=%sms",
                        site.getKey(), attempts, home == null ? 0 : home.length(),
                        video == null ? 0 : video.length(), System.currentTimeMillis() - start);
                if (System.currentTimeMillis() - start > 15000) break;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            summary.append("interrupted ");
        } catch (Throwable e) {
            summary.append("error=").append(e.getClass().getSimpleName()).append(":").append(e.getMessage()).append(" ");
        }
        VodConfig.get().setLocalDiagnosticExtra("preheat: " + summary.toString().trim()
                + " costMs=" + (System.currentTimeMillis() - start));
    }

    private static boolean containsPlaceholder(String text) {
        if (text == null) return false;
        return text.contains("爬虫组件加载中") || text.contains("请稍后手动刷新")
                || text.contains("手动刷新当前源") || text.contains("组件加载中");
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
