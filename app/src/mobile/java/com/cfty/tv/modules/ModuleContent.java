package com.cfty.tv.modules;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.fongmi.android.tv.api.SiteApi;
import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.ui.activity.VideoActivity;
import com.fongmi.vodplus.module.ModuleEntry;
import com.fongmi.vodplus.module.ModulePage;
import com.fongmi.vodplus.module.content.ContentHost;
import com.fongmi.vodplus.module.content.MusicHost;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 第一百零二刀：模块内容处理器分发。
 *
 * <p>只做纯匹配与会话注入，不抢内置播放与落雪音乐：engine=music 的处理器、
 * 声明 video/music 类型的处理器一律跳过。命中后后台 loadFull、主线程
 * entry.onContentOpen(host)；返回页面则把会话放进静态 {@link #pendingContent}
 * 并打开 TyModulePageActivity（id/route/instance 传参，页面容器取走 pending
 * 后以该页面为根、PageHost.content() 返回会话，销毁时 entry.onContentClose）。
 * 返回 null 或抛错则回退原流程：模块已加载时 dispatch 同步返回 false 由调用方
 * 走原流程；尚未加载时 dispatch 已先行认领（返回 true），失败后内部经
 * openOriginal 以 startSkippingDispatch 回原流程，不再二次分发。
 */
public final class ModuleContent {

    private static final String TAG = "TyModule";

    /** 待注入页面容器的内容会话：页面、会话与入口一次交清，取走后置空。 */
    public static final class Pending {
        public final String moduleId;
        public final String route;
        public final String instance;
        public final ModulePage page;
        public final ContentHost content;
        public final ModuleEntry entry;

        Pending(String moduleId, String route, String instance,
                ModulePage page, ContentHost content, ModuleEntry entry) {
            this.moduleId = moduleId;
            this.route = route;
            this.instance = instance;
            this.page = page;
            this.content = content;
            this.entry = entry;
        }
    }

    public static volatile Pending pendingContent;

    /** 页面容器按模块取走待注入会话；不匹配不消费，避免串到别的模块页面。 */
    public static Pending takePendingContent(String moduleId) {
        Pending pending = pendingContent;
        if (pending == null || moduleId == null || !moduleId.equals(pending.moduleId)) return null;
        pendingContent = null;
        return pending;
    }

    /** dispatchUrl 只认的非视频文档后缀；视频/音频后缀一律不接。 */
    private static final Map<String, String> DOC_MIME = Map.ofEntries(
            Map.entry("pdf", "application/pdf"),
            Map.entry("epub", "application/epub+zip"),
            Map.entry("txt", "text/plain"),
            Map.entry("md", "text/markdown"),
            Map.entry("mobi", "application/x-mobipocket-ebook"),
            Map.entry("azw", "application/vnd.amazon.ebook"),
            Map.entry("azw3", "application/vnd.amazon.ebook"),
            Map.entry("fb2", "application/x-fictionbook+xml"),
            Map.entry("cbz", "application/vnd.comicbook+zip"),
            Map.entry("cbr", "application/vnd.comicbook-rar"),
            Map.entry("chm", "application/vnd.ms-htmlhelp"),
            Map.entry("djvu", "image/vnd.djvu"),
            Map.entry("xps", "application/oxps"),
            Map.entry("rtf", "application/rtf"),
            Map.entry("doc", "application/msword"),
            Map.entry("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
            Map.entry("odt", "application/vnd.oasis.opendocument.text"),
            Map.entry("ppt", "application/vnd.ms-powerpoint"),
            Map.entry("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
            Map.entry("xls", "application/vnd.ms-excel"),
            Map.entry("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"));

    /** 已解析处理器规则缓存：模块 id:digest:声明哈希，声明变了自然换键。 */
    private static final ConcurrentHashMap<String, List<ContentRule>> RULE_CACHE =
            new ConcurrentHashMap<>();

    private ModuleContent() {
    }

    /**
     * 站源条目分发。player 为 vod_player 声明（类型或 module:handler），
     * extra 为 vod_extra 透传字符串，mime 为 vod_mime。命中并认领返回 true。
     */
    public static boolean dispatch(Activity activity, String siteKey, String id, String name,
                                   String pic, String mark, String player, String extra,
                                   String mime) {
        return dispatchInternal(activity, siteKey, id, name, pic, mark, player, extra, mime, null);
    }

    /**
     * 直达链接分发：只认非视频文档后缀（pdf/epub/txt/mobi 等），
     * mp4/mkv/m3u8 等播放链接直接忽略，返回 false 走原推送播放。
     */
    public static boolean dispatchUrl(Activity activity, String url, String title) {
        if (activity == null || url == null || url.trim().isEmpty()) return false;
        String mime = DOC_MIME.get(extension(url));
        if (mime == null) return false;
        return dispatchInternal(activity, SiteApi.PUSH, url.trim(), title, "", "", "", "", mime, null);
    }

    /**
     * 目录卡片分发：item 为 catalog/openContent 的原始 JSON，
     * 认 site/id/title/poster 与 vod_id/vod_name/vod_pic/vod_remarks 两套字段名，
     * vod_player/vod_mime/vod_extra 原样透传进会话 item()。
     */
    public static boolean dispatchItem(Activity activity, JSONObject item) {
        if (activity == null || item == null) return false;
        String extra = "";
        Object rawExtra = item.opt("vod_extra");
        if (rawExtra instanceof JSONObject) extra = rawExtra.toString();
        else if (rawExtra != null) extra = item.optString("vod_extra");
        if (extra.isEmpty()) extra = item.optString("extra");
        return dispatchInternal(activity,
                first(item, "site", "siteKey", "site_key", "vod_site"),
                first(item, "id", "vod_id"),
                first(item, "title", "name", "vod_name"),
                first(item, "poster", "pic", "vod_pic"),
                first(item, "mark", "remarks", "remark", "vod_remarks"),
                first(item, "vod_player", "player"),
                extra,
                first(item, "vod_mime", "mime", "mimeType"),
                item);
    }

    private static boolean dispatchInternal(Activity activity, String siteKey, String id,
                                            String name, String pic, String mark, String player,
                                            String extra, String mime, JSONObject rawItem) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return false;
        String site = text(siteKey);
        String mediaId = text(id);
        if (mediaId.isEmpty()) return false;
        // 明确声明内置视频/音乐的条目不抢：播放归宿主，音乐归落雪。
        String playerKey = ContentRule.key(player);
        if (playerKey.equals("video") || playerKey.equals("music")) return false;

        ModuleRegistry reg = new ModuleRegistry(activity);
        List<ContentRule> rules = new ArrayList<>();
        for (ModuleRegistry.Item item : reg.items())
            if (item.enabled) rules.addAll(rulesOf(reg, item));
        if (rules.isEmpty()) return false;

        String labels = text(name) + " " + text(mark);
        if (rawItem != null) labels += " " + first(rawItem, "type_name", "typeName", "type");
        ContentRule rule = ContentRule.match(rules, text(player), labels, mediaId, text(mime));
        if (rule == null) return false;
        ModuleRegistry.Item item = reg.find(rule.module());
        if (item == null || !item.enabled) return false;

        Host host = new Host(activity, item.id, rule, site, mediaId, text(name), text(pic),
                text(mark), text(player), text(mime), text(extra), rawItem);

        // 模块已加载且在主线程：同步问 onContentOpen，null/抛错如实返回 false 回退。
        ModuleRuntime.Loaded loaded = ModuleRuntime.loaded(item.id);
        if (loaded != null && text(item.digest).equals(text(loaded.item.digest))
                && Looper.myLooper() == Looper.getMainLooper()) {
            try {
                ModulePage page = loaded.entry.onContentOpen(host);
                if (page == null) return false;
                openPage(activity, item, rule, host, loaded.entry, page);
                return true;
            } catch (Throwable e) {
                Log.w(TAG, item.id + " onContentOpen failed", e);
                return false;
            }
        }

        // 未加载：后台 loadFull 再回主线程 onContentOpen。dispatch 先认领返回 true，
        // 加载/打开失败在内部 openOriginal 回原流程（startSkippingDispatch 防递归）。
        new Thread(() -> {
            ModuleRuntime.Loaded full;
            try {
                full = ModuleRuntime.loadFull(activity, reg, item);
            } catch (Throwable e) {
                Log.w(TAG, item.id + " content load failed", e);
                host.openOriginal();
                return;
            }
            new Handler(Looper.getMainLooper()).post(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                try {
                    ModulePage page = full.entry.onContentOpen(host);
                    if (page == null) host.openOriginal();
                    else openPage(activity, item, rule, host, full.entry, page);
                } catch (Throwable e) {
                    Log.w(TAG, item.id + " onContentOpen failed", e);
                    host.openOriginal();
                }
            });
        }).start();
        return true;
    }

    private static void openPage(Activity activity, ModuleRegistry.Item item, ContentRule rule,
                                 Host host, ModuleEntry entry, ModulePage page) {
        pendingContent = new Pending(item.id, rule.route(), host.id(), page, host, entry);
        Intent intent = new Intent(activity, TyModulePageActivity.class);
        intent.putExtra("id", item.id);
        intent.putExtra("route", rule.route());
        intent.putExtra("instance", host.id());
        activity.startActivity(intent);
    }

    // ---- 处理器声明解析 ----

    /**
     * 读已启用模块的 handlers 声明：优先注册表 declarations（安装时写入），
     * 为空/损坏时兜底只读 archive 里 manifest.json 一条（不整包验哈希，
     * 真正执行前 loadFull 仍会整包校验，声明造假也过不了加载）。
     * engine=music 与声明 video/music 类型的处理器在此剔除，不参与匹配。
     */
    private static List<ContentRule> rulesOf(ModuleRegistry reg, ModuleRegistry.Item item) {
        String declarations = item.declarations == null ? "" : item.declarations;
        String cacheKey = item.id + ":" + item.digest + ":" + declarations.hashCode();
        List<ContentRule> cached = RULE_CACHE.get(cacheKey);
        if (cached != null) return cached;
        JSONArray handlers = null;
        if (!declarations.trim().isEmpty()) {
            try {
                handlers = new JSONObject(declarations).optJSONArray("handlers");
            } catch (Exception ignored) {
            }
        }
        if (handlers == null) handlers = archiveHandlers(reg, item);
        List<ContentRule> rules = parseHandlers(item.id, handlers);
        if (RULE_CACHE.size() > 64) RULE_CACHE.clear();
        RULE_CACHE.put(cacheKey, rules);
        return rules;
    }

    private static JSONArray archiveHandlers(ModuleRegistry reg, ModuleRegistry.Item item) {
        File archive = reg.archive(item);
        if (!archive.isFile()) return null;
        try (ZipFile zip = new ZipFile(archive)) {
            ZipEntry entry = zip.getEntry("manifest.json");
            if (entry == null) return null;
            try (InputStream in = zip.getInputStream(entry);
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int total = 0;
                for (int n; (n = in.read(buffer)) >= 0; ) {
                    total += n;
                    if (total > 1024 * 1024) return null;
                    out.write(buffer, 0, n);
                }
                return new JSONObject(out.toString("UTF-8")).optJSONArray("handlers");
            }
        } catch (Exception e) {
            Log.w(TAG, item.id + " read archive manifest failed", e);
            return null;
        }
    }

    /** 与 ModuleHandlers.parse 同口径的归一化；单条声明坏了只跳过该条。 */
    private static List<ContentRule> parseHandlers(String moduleId, JSONArray handlers) {
        List<ContentRule> out = new ArrayList<>();
        if (handlers == null) return out;
        for (int i = 0; i < handlers.length(); i++) {
            try {
                JSONObject declaration = handlers.getJSONObject(i);
                if ("music".equals(declaration.optString("engine", "custom"))) continue;
                String handlerId = declaration.getString("id").trim();
                if (handlerId.isEmpty()) continue;
                String route = declaration.optString("route", handlerId).trim();
                if (route.isEmpty()) route = handlerId;
                Set<String> types = values(declaration, "types");
                Set<String> tags = values(declaration, "tags");
                for (String tag : tags)
                    if (ContentRule.BUILTIN.contains(ContentRule.key(tag)))
                        types.add(ContentRule.key(tag));
                // 不抢内置播放/落雪：声明 video/music（含处理器 id 本身）整条跳过。
                if (types.contains("video") || types.contains("music")
                        || ContentRule.key(handlerId).equals("video")
                        || ContentRule.key(handlerId).equals("music")) continue;
                out.add(new ContentRule(moduleId, handlerId, route, types, tags,
                        values(declaration, "extensions"),
                        values(declaration, "mimeTypes"), false));
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    private static Set<String> values(JSONObject declaration, String field) throws Exception {
        Set<String> out = new HashSet<>();
        if (!declaration.has(field)) return out;
        JSONArray array = declaration.getJSONArray(field);
        for (int i = 0; i < array.length(); i++) {
            String value = array.getString(i).trim().toLowerCase(Locale.ROOT);
            if (field.equals("types")) value = ContentRule.key(value);
            if (field.equals("tags") && value.startsWith("[") && value.endsWith("]"))
                value = value.substring(1, value.length() - 1);
            if (field.equals("extensions") && value.startsWith(".")) value = value.substring(1);
            if (!value.isEmpty()) out.add(value);
        }
        return out;
    }

    // ---- 小工具 ----

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }

    private static String first(JSONObject item, String... keys) {
        for (String key : keys) {
            String value = item.optString(key).trim();
            if (!value.isEmpty() && !"null".equals(value)) return value;
        }
        return "";
    }

    private static String extension(String url) {
        String path = url.split("[?#]", 2)[0];
        int slash = path.lastIndexOf('/');
        int dot = path.lastIndexOf('.');
        if (dot <= slash || dot == path.length() - 1) return "";
        return path.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    // ---- 内容会话 ----

    private static final class Host implements ContentHost {
        private final WeakReference<Activity> activityRef;
        private final Context app;
        private final String moduleId;
        private final ContentRule rule;
        private final String site, id, title, poster, mark, player, mime;
        private final JSONObject itemJson;
        private final AtomicBoolean originalOpened = new AtomicBoolean(false);

        Host(Activity activity, String moduleId, ContentRule rule, String site, String id,
             String title, String poster, String mark, String player, String mime,
             String extra, JSONObject rawItem) {
            this.activityRef = new WeakReference<>(activity);
            this.app = activity.getApplicationContext();
            this.moduleId = moduleId;
            this.rule = rule;
            this.site = site;
            this.id = id;
            this.title = title;
            this.poster = poster;
            this.mark = mark;
            this.player = player;
            this.mime = mime;
            this.itemJson = buildItem(rawItem, extra);
        }

        /** 原始字段打底，vod_extra 解析后补缺，规范字段最后对齐（不覆盖原始值）。 */
        private JSONObject buildItem(JSONObject rawItem, String extra) {
            JSONObject item = new JSONObject();
            if (rawItem != null) {
                try {
                    item = new JSONObject(rawItem.toString());
                } catch (Exception ignored) {
                }
            }
            JSONObject extraJson = null;
            if (!extra.isEmpty()) {
                try {
                    extraJson = new JSONObject(extra);
                } catch (Exception ignored) {
                }
            }
            if (extraJson != null) {
                Iterator<String> keys = extraJson.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    if (!item.has(key)) {
                        try {
                            item.put(key, extraJson.opt(key));
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
            putIfAbsent(item, "site", site);
            putIfAbsent(item, "id", id);
            putIfAbsent(item, "title", title);
            putIfAbsent(item, "poster", poster);
            putIfAbsent(item, "vod_id", id);
            putIfAbsent(item, "vod_name", title);
            putIfAbsent(item, "vod_pic", poster);
            putIfAbsent(item, "vod_remarks", mark);
            putIfAbsent(item, "vod_player", player);
            putIfAbsent(item, "vod_mime", mime);
            try {
                if (extraJson != null) item.put("vod_extra", extraJson);
                else if (!extra.isEmpty() && !item.has("vod_extra")) item.put("vod_extra", extra);
            } catch (Exception ignored) {
            }
            return item;
        }

        private static void putIfAbsent(JSONObject item, String key, String value) {
            if (value == null || value.isEmpty()) return;
            String current = item.optString(key).trim();
            if (!current.isEmpty() && !"null".equals(current)) return;
            try {
                item.put(key, value);
            } catch (Exception ignored) {
            }
        }

        @Override public String handler() { return rule.id(); }
        @Override public String route() { return rule.route(); }

        @Override
        public String type() {
            if (!player.isEmpty() && player.indexOf(':') < 0) return ContentRule.key(player);
            for (String builtin : ContentRule.BUILTIN)
                if (!builtin.equals("video") && !builtin.equals("music")
                        && rule.types().contains(builtin)) return builtin;
            return rule.id();
        }

        @Override public String site() { return site; }
        @Override public String id() { return id; }
        @Override public String title() { return title; }
        @Override public String poster() { return poster; }

        @Override
        public JSONObject item() {
            try {
                return new JSONObject(itemJson.toString());
            } catch (Exception e) {
                return new JSONObject();
            }
        }

        /** 本刀不提供队列：空 items，模块按无队列处理。 */
        @Override
        public JSONObject queue(int offset, int limit) throws Exception {
            JSONObject out = new JSONObject();
            out.put("items", new JSONArray());
            out.put("offset", offset);
            out.put("limit", limit);
            out.put("total", 0);
            out.put("hasMore", false);
            return out;
        }

        /**
         * 宿主详情转 lines[{name,episodes[{name,url}]}]，name 为线路 flag，
         * 可直接回传 resolve。无站源（直达文档链接）时单线单集即链接本身。
         */
        @Override
        public JSONObject detail() throws Exception {
            JSONObject out = new JSONObject();
            out.put("site", site);
            out.put("id", id);
            out.put("title", title);
            out.put("poster", poster);
            out.put("remarks", mark);
            JSONArray lines = new JSONArray();
            if (site.isEmpty()) {
                JSONObject line = new JSONObject();
                line.put("name", "");
                JSONArray episodes = new JSONArray();
                JSONObject episode = new JSONObject();
                episode.put("name", title.isEmpty() ? id : title);
                episode.put("url", id);
                episodes.put(episode);
                line.put("episodes", episodes);
                lines.put(line);
                out.put("lines", lines);
                return out;
            }
            Result result = SiteApi.detailContent(site, id);
            Vod vod = result.getVod();
            vod.setFlags();
            if (!vod.getName().isEmpty()) out.put("title", vod.getName());
            if (!vod.getPic().isEmpty()) out.put("poster", vod.getPic());
            if (!vod.getRemarks().isEmpty()) out.put("remarks", vod.getRemarks());
            out.put("content", vod.getContent());
            out.put("year", vod.getYear());
            out.put("area", vod.getArea());
            out.put("director", vod.getDirector());
            out.put("actor", vod.getActor());
            out.put("type", vod.getTypeName());
            for (Flag flag : vod.getFlags()) {
                JSONObject line = new JSONObject();
                line.put("name", flag.getFlag());
                line.put("show", flag.getShow());
                JSONArray episodes = new JSONArray();
                for (Episode episode : flag.getEpisodes()) {
                    JSONObject item = new JSONObject();
                    item.put("name", episode.getName());
                    item.put("url", episode.getUrl());
                    episodes.put(item);
                }
                line.put("episodes", episodes);
                lines.put(line);
            }
            out.put("lines", lines);
            return out;
        }

        /** 宿主播放解析转 url/headers/parse/jx，url 已拼 playUrl 前缀。 */
        @Override
        public JSONObject resolve(String flag, String episode) throws Exception {
            String key = site.isEmpty() ? SiteApi.PUSH : site;
            Result result = SiteApi.playerContent(key,
                    flag == null ? "" : flag, episode == null ? "" : episode);
            JSONObject out = new JSONObject();
            out.put("url", result.getRealUrl());
            JSONObject headers = new JSONObject();
            for (Map.Entry<String, String> header : result.getHeader().entrySet())
                headers.put(header.getKey(), header.getValue());
            out.put("headers", headers);
            out.put("parse", result.getParse());
            out.put("jx", result.getJx());
            out.put("flag", result.getFlag().isEmpty() ? (flag == null ? "" : flag) : result.getFlag());
            out.put("format", result.getFormat() == null ? "" : result.getFormat());
            out.put("playUrl", result.getPlayUrl());
            return out;
        }

        private String progressKey() {
            return moduleId + "\n" + rule.id() + "\n" + site + "\n" + id;
        }

        @Override
        public long progress() {
            return app.getSharedPreferences("ty_module_content_progress", Context.MODE_PRIVATE)
                    .getLong(progressKey(), 0L);
        }

        @Override
        public void saveProgress(long position) {
            app.getSharedPreferences("ty_module_content_progress", Context.MODE_PRIVATE)
                    .edit().putLong(progressKey(), position).apply();
        }

        /** 音乐归落雪，本会话不提供音乐控制：inactive 实现，控制动作无操作。 */
        @Override
        public MusicHost music() {
            return INACTIVE_MUSIC;
        }

        /**
         * 回原生流程且本次不再匹配扩展：startSkippingDispatch 本身跳过分发，
         * AtomicBoolean 再防模块重复调用。主线程执行，可从任意线程调用。
         */
        @Override
        public void openOriginal() {
            if (!originalOpened.compareAndSet(false, true)) return;
            Runnable open = () -> {
                Activity activity = activityRef.get();
                if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
                VideoActivity.startSkippingDispatch(activity,
                        site.isEmpty() ? SiteApi.PUSH : site, id, title, poster, mark,
                        false, null, null, null);
            };
            if (Looper.myLooper() == Looper.getMainLooper()) open.run();
            else new Handler(Looper.getMainLooper()).post(open);
        }
    }

    private static final MusicHost INACTIVE_MUSIC = new MusicHost() {
        @Override public boolean active() { return false; }
        @Override public boolean playing() { return false; }
        @Override public String title() { return ""; }
        @Override public String artist() { return ""; }
        @Override public String artwork() { return ""; }
        @Override public int index() { return -1; }
        @Override public long position() { return 0L; }
        @Override public long duration() { return 0L; }
        @Override public void toggle() { }
        @Override public void previous() { }
        @Override public void next() { }
        @Override public void seek(long milliseconds) { }
        @Override public void select(int index) { }
        @Override public void stop() { }
    };
}
