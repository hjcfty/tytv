package com.fongmi.android.tv.web;

import android.text.TextUtils;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.player.Source;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.utils.Json;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.common.net.HttpHeaders;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class WebHomeInlineVodStore {

    public static final String KEY = "webhome_inline";
    private static final String HLS_FORMAT = "application/x-mpegURL";

    private static final Map<String, Entry> ITEMS = new ConcurrentHashMap<>();
    // Inline playback uses a synthetic route key; keep the real site for site-level policies.
    private static final Map<String, Site> ORIGIN_SITES = new ConcurrentHashMap<>();
    private static final Map<String, HeaderSpec> URL_HEADERS = new ConcurrentHashMap<>();
    private static final Map<String, EpisodeSpec> URL_EPISODES = new ConcurrentHashMap<>();

    // 页面生成的 vod_id 可能自带 webhome_inline: 前缀（如 webhome_inline:<ts>）。
    // put 若按全串存、详情路由又剥前缀按裸 id 查，必 not found（82 刀真机实证）。
    // 全链统一归一化：存、查、返回都用裸 id。
    public static String normalizeId(String id) {
        if (id == null) return "";
        String value = id.trim();
        while (value.startsWith(KEY + ":")) value = value.substring(KEY.length() + 1).trim();
        return value;
    }

    public static String put(JsonObject payload) {
        return put(payload, null, null);
    }

    public static String put(JsonObject payload, Resolver resolver) {
        return put(payload, resolver, null);
    }

    static String put(JsonObject payload, Resolver resolver, Site originSite) {
        Vod vod = App.gson().fromJson(payload, Vod.class);
        if (vod == null) vod = new Vod();
        String id = normalizeId(first(vod.getId(), Json.safeString(payload, "vodId"), Json.safeString(payload, "id"), "webhome-" + UUID.randomUUID()));
        if (id.isEmpty()) id = "webhome-" + UUID.randomUUID();
        Map<String, String> headers = HeaderPolicy.withDefaultUa(HeaderPolicy.parse(payload.get("headers")));
        HeaderSpec headerSpec = new HeaderSpec(headers, "include".equals(Json.safeString(payload, "credentials")));
        List<EpisodeSpec> specs = parseEpisodes(payload.get("episodes"), headerSpec, resolver);
        // 后台解析更新防护：同一 id 后续 payload 可能只带已解析子集（甚至单集），
        // 直接覆盖会把整包选集缩成子集/01。已有更长选集时按集名合并更新、保留整包。
        Entry existing = ITEMS.get(id);
        if (existing != null && existing.episodes != null && existing.episodes.size() > specs.size() && !specs.isEmpty()) {
            List<EpisodeSpec> merged = new ArrayList<>(existing.episodes);
            for (EpisodeSpec spec : specs) {
                int at = -1;
                for (int i = 0; i < merged.size(); i++) if (merged.get(i).name.equals(spec.name)) { at = i; break; }
                if (at >= 0) merged.set(at, spec); else merged.add(spec);
            }
            specs = merged;
            SpiderDebug.log("webhome-inline", "put merge id=%s kept=%s", id, specs.size());
        }
        String playUrl = playUrl(specs);
        vod.setId(id);
        if (vod.getName().isEmpty() || vod.getName().startsWith("data:") || vod.getName().startsWith(KEY + ":"))
            vod.setName(first(Json.safeString(payload, "vodName"), Json.safeString(payload, "name"), Json.safeString(payload, "title"),
                    existing == null ? "" : Vod.objectFrom(existing.vod).getName(), id));
        if (vod.getPic().isEmpty()) vod.setPic(first(Json.safeString(payload, "vodPic"), Json.safeString(payload, "pic")));
        if (vod.getPlayFrom().isEmpty()) vod.setPlayFrom(first(Json.safeString(payload, "vodPlayFrom"), Json.safeString(payload, "playFrom"), "WebHome"));
        // episodes 是整包选集的权威来源：有 episodes 就以它拼的 playUrl 为准，
        // 不让 payload 里可能残留的 vod_play_url 顶掉多集列表。
        if (!TextUtils.isEmpty(playUrl)) vod.setPlayUrl(playUrl);
        // 显式合成线路选集（setVodFlags）：只写 vod_play_from/vod_play_url 时，
        // 播放页拿到的详情 flags 可能为空，线路/选集不显示、多集点不开。
        // 按 playFrom/playUrl 的 $$$ 分段逐条建 Flag，episodes 与 urls 一起落盘。
        vod.setFlags(specs.isEmpty() ? buildFlags(vod.getPlayFrom(), vod.getPlayUrl())
                : structuredFlags(vod.getPlayFrom(), vod.getPlayUrl(), specs));
        ITEMS.put(id, new Entry(App.gson().toJson(vod), headerSpec, resolver, specs, vod.getPlayFrom()));
        rememberOriginSite(id, originSite);
        return id;
    }

    /** fm.play 直链（data MPD / 带 format）合成单集 inline，避免走推送站丢片名与 format。 */
    public static String putDirect(String url, String title, String format, String pic) {
        JsonObject payload = new JsonObject();
        payload.addProperty("vod_id", "webhome-direct-" + Integer.toHexString(url.hashCode()));
        payload.addProperty("vod_name", TextUtils.isEmpty(title) || title.startsWith("data:") ? "WebHome" : title);
        payload.addProperty("vod_pic", pic == null ? "" : pic);
        payload.addProperty("vod_play_from", "WebHome");
        JsonObject episode = new JsonObject();
        episode.addProperty("name", "01");
        episode.addProperty("url", url);
        episode.addProperty("mediaUrl", url);
        episode.addProperty("format", inferFormat(url, format));
        JsonArray episodes = new JsonArray();
        episodes.add(episode);
        payload.add("episodes", episodes);
        return put(payload, null, null);
    }

    public static Result detailDirect(String url) {
        return detail(putDirect(url, "", "", ""));
    }

    static void rememberOriginSite(String id, Site site) {
        id = normalizeId(id);
        if (TextUtils.isEmpty(id)) return;
        if (site == null || TextUtils.isEmpty(site.getKey())) {
            ORIGIN_SITES.remove(id);
            return;
        }
        ORIGIN_SITES.put(id, Site.get(site.getKey(), site.getName()));
    }

    public static Site getOriginSite(String id) {
        Site site = ORIGIN_SITES.get(normalizeId(id));
        return site == null ? new Site() : Site.get(site.getKey(), site.getName());
    }

    public static boolean has(String id) {
        return id != null && ITEMS.containsKey(normalizeId(id));
    }

    public static String peekName(String id) {
        Entry entry = ITEMS.get(normalizeId(id));
        if (entry == null || TextUtils.isEmpty(entry.vod)) return "";
        return Vod.objectFrom(entry.vod).getName();
    }

    public static Result detail(String id) {
        String rawId = id;
        id = normalizeId(id);
        Entry entry = ITEMS.get(id);
        if (entry == null && rawId != null) entry = ITEMS.get(rawId.trim());
        if (entry == null || TextUtils.isEmpty(entry.vod)) {
            SpiderDebug.log("webhome-inline", "detail not found rawId=%s id=%s items=%s", rawId, id, ITEMS.size());
            return Result.error("WebHome inline VOD not found");
        }
        Vod vod = Vod.objectFrom(entry.vod);
        // 结构化选集为权威：整包 episodes 直接建 Flag，不走 name$url#name$url 拼串再拆。
        // 拼串拆分按括号深度找 #，集名截断留下未闭合《【时后面整串不再拆，
        // 199 集会塌成 4 集（真机实证）；集名含 #/$/空格同理受损。
        if (entry.episodes != null && !entry.episodes.isEmpty()) {
            vod.setFlags(structuredFlags(entry.flagName, vod.getPlayUrl(), entry.episodes));
        }
        // 兜底重建：flags 为空或选集为空但 playUrl 有内容时，按 playFrom/playUrl 重新合成，
        // 保证播放页线路选集一定显示、切集走 resolver 现解。
        boolean hasEpisodes = vod.getFlags().stream().anyMatch(flag -> !flag.getEpisodes().isEmpty());
        if (!hasEpisodes && !TextUtils.isEmpty(vod.getPlayUrl())) {
            vod.setFlags(buildFlags(vod.getPlayFrom(), vod.getPlayUrl()));
        }
        int episodes = vod.getFlags().stream().mapToInt(flag -> flag.getEpisodes().size()).sum();
        SpiderDebug.log("webhome-inline", "detail id=%s found=%s flags=%s episodes=%s", id, true, vod.getFlags().size(), episodes);
        return Result.vod(vod);
    }

    private static List<Flag> structuredFlags(String playFrom, String playUrl, List<EpisodeSpec> specs) {
        String name = TextUtils.isEmpty(playFrom) ? "WebHome" : playFrom.split("\\$\\$\\$")[0].trim();
        if (name.isEmpty()) name = "WebHome";
        Flag flag = Flag.create(name, playUrl == null ? "" : playUrl);
        List<Episode> episodes = new ArrayList<>();
        for (EpisodeSpec spec : specs) episodes.add(Episode.create(spec.name, spec.key));
        flag.setEpisodeList(episodes);
        List<Flag> flags = new ArrayList<>();
        flags.add(flag);
        return flags;
    }

    private static List<Flag> buildFlags(String playFrom, String playUrl) {
        List<Flag> flags = new ArrayList<>();
        if (TextUtils.isEmpty(playUrl)) return flags;
        String[] urls = playUrl.split("\\$\\$\\$");
        String[] froms = TextUtils.isEmpty(playFrom) ? new String[0] : playFrom.split("\\$\\$\\$");
        for (int i = 0; i < urls.length; i++) {
            if (TextUtils.isEmpty(urls[i])) continue;
            String name = i < froms.length && !TextUtils.isEmpty(froms[i].trim()) ? froms[i].trim() : "WebHome";
            flags.add(Flag.create(name, urls[i]));
        }
        return flags;
    }

    public static boolean shouldRefreshYoutubeEpisode(String key, String episodeUrl, int statusCode, boolean attempted) {
        if (!KEY.equals(key) || attempted || (statusCode != 403 && statusCode != 410)) return false;
        try {
            String host = URI.create(episodeUrl).getHost();
            if (host != null) host = host.toLowerCase(Locale.ROOT);
            return host != null && (host.equals("youtu.be") || host.equals("youtube.com") || host.endsWith(".youtube.com"));
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean invalidateResolvedEpisode(String id) {
        EpisodeSpec episodeSpec = URL_EPISODES.get(id);
        if (episodeSpec == null || episodeSpec.resolver == null || TextUtils.isEmpty(episodeSpec.mediaUrl)) return false;
        URL_HEADERS.remove(episodeSpec.mediaUrl);
        URL_EPISODES.put(id, new EpisodeSpec(episodeSpec.payload.deepCopy(), episodeSpec.headerSpec, episodeSpec.resolver, true, "", episodeSpec.format, episodeSpec.name, episodeSpec.key));
        SpiderDebug.log("webhome-inline", "invalidate resolved episode id=%s", id);
        return true;
    }

    public static Result player(String flag, String id) throws Exception {
        Entry entry = ITEMS.get(normalizeId(id));
        HeaderSpec headerSpec = URL_HEADERS.get(id);
        EpisodeSpec episodeSpec = URL_EPISODES.get(id);
        String url = id;
        String format = "";
        long start = System.currentTimeMillis();
        SpiderDebug.log("webhome-inline", "player start flag=%s id=%s entry=%s episode=%s", flag, id, entry != null, episodeSpec != null);
        if (episodeSpec != null) {
            ResolveResult resolved = resolve(entry, id, episodeSpec);
            url = resolved.url;
            format = resolved.format;
            headerSpec = resolved.headerSpec;
        }
        if (headerSpec == null && entry != null) headerSpec = entry.headerSpec;
        if (headerSpec == null) headerSpec = new HeaderSpec(new HashMap<>(), false);
        Result result = new Result();
        result.setUrl(url);
        result.setParse(0);
        result.setFlag(flag);
        result.setHeader(headers(url, headerSpec));
        format = inferFormat(url, format);
        if (!TextUtils.isEmpty(format)) result.setFormat(format);
        SpiderDebug.log("webhome-inline", "player resolved cost=%sms id=%s url=%s format=%s headers=%s", System.currentTimeMillis() - start, id, url, result.getFormat(), result.getHeader().keySet());
        result.setUrl(Source.get().fetch(result));
        SpiderDebug.log("webhome-inline", "player fetch ok cost=%sms id=%s url=%s", System.currentTimeMillis() - start, id, result.getUrl().v());
        return result;
    }

    private static Map<String, String> headers(String url, HeaderSpec headerSpec) {
        Map<String, String> result = HeaderPolicy.withDefaultUa(headerSpec.headers);
        boolean hasCookie = hasHeader(result, HttpHeaders.COOKIE);
        if (headerSpec.includeCookies && !hasCookie) {
            String cookie = CookieBridge.get(url);
            if (!TextUtils.isEmpty(cookie)) result.put("Cookie", cookie);
        }
        addBrowserCodeHeader(result);
        return result;
    }

    private static List<EpisodeSpec> parseEpisodes(JsonElement element, HeaderSpec defaultSpec, Resolver resolver) {
        List<EpisodeSpec> specs = new ArrayList<>();
        if (element == null || !element.isJsonArray()) return specs;
        JsonArray array = element.getAsJsonArray();
        // 每集一个合成键：分P各集共用同一 bvid 页面 url、合集 url 也可能重复，
        // 按 url 索引 resolver 会互相覆盖；合成键保证点哪集现解哪集，
        // 且播放页不会把页面 url 当直连/嗅探地址去拉。
        String token = UUID.randomUUID().toString().replace("-", "");
        for (int i = 0; i < array.size(); i++) {
            JsonElement child = array.get(i);
            JsonObject object = child != null && child.isJsonObject() ? child.getAsJsonObject() : new JsonObject();
            String mediaUrl = Json.safeString(object, "mediaUrl");
            String pageUrl = first(Json.safeString(object, "pageUrl"), Json.safeString(object, "href"));
            String rawUrl = child != null && child.isJsonPrimitive() ? child.getAsString() : Json.safeString(object, "url");
            String url = first(mediaUrl, pageUrl, rawUrl);
            if (TextUtils.isEmpty(url)) continue;
            HeaderSpec episodeHeaders = episodeHeaders(object, defaultSpec);
            boolean resolve = child != null && child.isJsonObject()
                    && (bool(object, "resolve") || (!TextUtils.isEmpty(pageUrl) && TextUtils.isEmpty(mediaUrl)));
            String format = inferFormat(url, Json.safeString(object, "format"));
            String name = first(Json.safeString(object, "name"), Json.safeString(object, "label"), Json.safeString(object, "title"), String.format("%02d", i + 1));
            String key = resolve && TextUtils.isEmpty(mediaUrl)
                    ? "webhome-inline://episode/" + token + "/" + i : url;
            EpisodeSpec spec = new EpisodeSpec(object.deepCopy(), episodeHeaders, resolver, resolve, mediaUrl, format, name, key);
            specs.add(spec);
            URL_HEADERS.put(key, episodeHeaders);
            URL_EPISODES.put(key, spec);
            if (!key.equals(url)) URL_EPISODES.put(url, spec);
            URL_HEADERS.put(url, episodeHeaders);
            if (!TextUtils.isEmpty(mediaUrl)) URL_HEADERS.put(mediaUrl, episodeHeaders);
        }
        return specs;
    }

    private static String playUrl(List<EpisodeSpec> specs) {
        StringBuilder builder = new StringBuilder();
        for (EpisodeSpec spec : specs) {
            if (builder.length() > 0) builder.append("#");
            builder.append(spec.name.replace("$", " ").replace("#", " ")).append("$").append(spec.key);
        }
        return builder.toString();
    }

    private static HeaderSpec episodeHeaders(JsonObject object, HeaderSpec defaultSpec) {
        Map<String, String> result = new HashMap<>(defaultSpec.headers);
        if (object != null && object.has("headers")) result.putAll(HeaderPolicy.parse(object.get("headers")));
        String referer = object == null ? "" : Json.safeString(object, "referer");
        if (!TextUtils.isEmpty(referer)) result.put(HttpHeaders.REFERER, referer);
        boolean includeCookies = defaultSpec.includeCookies || (object != null && "include".equals(Json.safeString(object, "credentials")));
        return new HeaderSpec(result, includeCookies);
    }

    private static ResolveResult resolve(Entry entry, String id, EpisodeSpec episodeSpec) throws Exception {
        if (!TextUtils.isEmpty(episodeSpec.mediaUrl)) {
            SpiderDebug.log("webhome-inline", "resolve cached id=%s url=%s", id, episodeSpec.mediaUrl);
            return new ResolveResult(episodeSpec.mediaUrl, episodeSpec.headerSpec, episodeSpec.format);
        }
        Resolver resolver = entry != null ? entry.resolver : episodeSpec.resolver;
        if (!episodeSpec.resolve || resolver == null) {
            String url = Json.safeString(episodeSpec.payload, "url");
            SpiderDebug.log("webhome-inline", "resolve direct id=%s url=%s resolve=%s resolver=%s", id, url, episodeSpec.resolve, resolver != null);
            return new ResolveResult(url, episodeSpec.headerSpec, episodeSpec.format);
        }
        long start = System.currentTimeMillis();
        SpiderDebug.log("webhome-inline", "resolve episode start id=%s page=%s", id, Json.safeString(episodeSpec.payload, "pageUrl"));
        JsonObject resolved = resolver.resolve(episodeSpec.payload.deepCopy());
        String url = Json.safeString(resolved, "url");
        if (TextUtils.isEmpty(url)) throw new IllegalStateException("WebHome inline episode resolve failed");
        HeaderSpec headerSpec = resolvedHeaders(resolved, episodeSpec.headerSpec);
        String format = first(Json.safeString(resolved, "format"), isHls(url) ? HLS_FORMAT : episodeSpec.format);
        URL_HEADERS.put(url, headerSpec);
        URL_EPISODES.put(id, new EpisodeSpec(episodeSpec.payload.deepCopy(), headerSpec, resolver, false, url, format, episodeSpec.name, episodeSpec.key));
        SpiderDebug.log("webhome-inline", "resolve episode ok cost=%sms id=%s url=%s", System.currentTimeMillis() - start, id, url);
        return new ResolveResult(url, headerSpec, format);
    }

    private static HeaderSpec resolvedHeaders(JsonObject resolved, HeaderSpec fallback) {
        Map<String, String> headers = new HashMap<>(fallback.headers);
        if (resolved != null && resolved.has("headers")) headers.putAll(HeaderPolicy.parse(resolved.get("headers")));
        String referer = resolved == null ? "" : Json.safeString(resolved, "referer");
        if (!TextUtils.isEmpty(referer)) headers.put(HttpHeaders.REFERER, referer);
        boolean includeCookies = fallback.includeCookies || (resolved != null && "include".equals(Json.safeString(resolved, "credentials")));
        return new HeaderSpec(headers, includeCookies);
    }

    private static void addBrowserCodeHeader(Map<String, String> headers) {
        if (hasHeader(headers, "browser-code")) return;
        String cookie = header(headers, HttpHeaders.COOKIE);
        if (TextUtils.isEmpty(cookie)) return;
        for (String part : cookie.split(";")) {
            String value = part.trim();
            if (!value.startsWith("browser-code=")) continue;
            headers.put("browser-code", value.substring("browser-code=".length()));
            return;
        }
    }

    private static boolean hasHeader(Map<String, String> headers, String name) {
        return headers.keySet().stream().anyMatch(name::equalsIgnoreCase);
    }

    private static String header(Map<String, String> headers, String name) {
        for (Map.Entry<String, String> entry : headers.entrySet()) if (name.equalsIgnoreCase(entry.getKey())) return entry.getValue();
        return "";
    }

    public static String inferFormat(String url, String format) {
        if (!TextUtils.isEmpty(format)) return format;
        if (url == null) return "";
        String value = url.trim().toLowerCase(Locale.ROOT);
        if (value.startsWith("data:application/dash+xml")) return "application/dash+xml";
        if (value.startsWith("data:application/x-mpegurl") || value.startsWith("data:application/vnd.apple.mpegurl")) return HLS_FORMAT;
        return isHls(url) ? HLS_FORMAT : "";
    }

    private static boolean isHls(String url) {
        String value = url == null ? "" : url.toLowerCase();
        return value.contains(".m3u8") || value.contains("/playlist/");
    }

    private static boolean bool(JsonObject object, String name) {
        try {
            return object != null && object.has(name) && object.get(name).getAsBoolean();
        } catch (Exception e) {
            return false;
        }
    }

    private static String first(String... values) {
        for (String value : values) if (!TextUtils.isEmpty(value)) return value.trim();
        return "";
    }

    public interface Resolver {
        JsonObject resolve(JsonObject payload) throws Exception;
    }

    private record Entry(String vod, HeaderSpec headerSpec, Resolver resolver, List<EpisodeSpec> episodes, String flagName) {
    }

    private record HeaderSpec(Map<String, String> headers, boolean includeCookies) {
    }

    private record EpisodeSpec(JsonObject payload, HeaderSpec headerSpec, Resolver resolver, boolean resolve, String mediaUrl, String format, String name, String key) {
    }

    private record ResolveResult(String url, HeaderSpec headerSpec, String format) {
    }
}
