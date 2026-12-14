package com.cfty.tv.lx;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.github.catvod.net.OkHttp;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import okhttp3.Call;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 落雪下载：歌曲下载到 app 外部文件目录 lx_downloads（getExternalFilesDir 下，
 * 免存储权限，卸载随 app 删除），索引 downloads.json 与音频文件同目录。
 *
 * 取链走现有方式：LxScriptEngine.requestMusicUrl（音源脚本）。
 * - download(context, song, quality, callback)：内部新建引擎取链，取到 URL 后销毁引擎再下载。
 * - download(context, song, quality, engine, callback)：复用调用方引擎（不销毁）。
 * - downloadWithUrl(...)：已有播放 URL 时直接下载（如播放页复用 LxPlayer.currentUrl()，免二次取链）。
 * 回调统一切主线程；进度 percent 未知总大小时为 -1。
 *
 * 本地播放：LxPlayer 内部 MediaPlayer.setDataSource(String) 原生支持本地文件绝对路径，
 * play()/playList() 构造 LxSong（source 保留原平台、songmid 保留原 id 以便评论/收藏对应）
 * 并以文件路径调 playSong 即可播。注意队列切到下一首时 LxPlayer 会走 UrlProvider 取链，
 * UrlProvider（LxActivity 设置，他人负责）需先短路本地：localPathFor(song) 非空时
 * 直接 callback.onUrl(path)，否则下一首会重新走音源脚本取链（甚至失败）。
 */
public class LxDownload {

    /** 一条已下载记录（downloads.json 索引项）。 */
    public static class Item {
        public String id = "";          // source|songmid|hash|quality
        public String name = "";
        public String singer = "";
        public String albumName = "";
        public String source = "";
        public String songmid = "";
        public String hash = "";
        public String img = "";
        public String quality = "";
        public String fileName = "";
        public String path = "";        // 音频文件绝对路径
        public long size = 0;
        public int duration = 0;
        public long downloadTime = 0;

        public File file() {
            return path == null || path.isEmpty() ? null : new File(path);
        }

        public boolean exists() {
            File f = file();
            return f != null && f.isFile() && f.length() > 0;
        }

        /** 转可播放 LxSong：保留原平台/id，本地路径由 play 时以 path 传给 LxPlayer。 */
        public LxSong toSong() {
            LxSong song = new LxSong();
            song.name = name;
            song.singer = singer;
            song.albumName = albumName;
            song.albumId = "";
            song.source = source;
            song.songmid = songmid;
            song.hash = hash;
            song.duration = duration;
            song.img = img;
            song.types = quality;
            return song;
        }
    }

    public interface Callback {
        /** percent 0~100，未知总大小为 -1。 */
        void onProgress(LxSong song, long downloaded, long total, int percent);
        void onSuccess(Item item);
        void onError(LxSong song, String message);
    }

    private static final String DIR_NAME = "lx_downloads";
    private static final String INDEX_NAME = "downloads.json";
    private static final String UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORKER = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "lx-download");
        t.setDaemon(true);
        return t;
    });
    /** 索引读写锁（list/delete/下载完成写索引共用）。 */
    private static final Object INDEX_LOCK = new Object();
    /** 正在下载的 key -> Call（去重 + 取消）。 */
    private static final Map<String, Call> DOWNLOADING = new ConcurrentHashMap<>();

    private LxDownload() {
    }

    // ================= 目录 / 索引 =================

    /** 下载目录：外部 filesDir/lx_downloads，不可用时回退内部 filesDir/lx_downloads。 */
    public static File dir(Context context) {
        File base = context.getExternalFilesDir(null);
        if (base == null) base = context.getFilesDir();
        File dir = new File(base, DIR_NAME);
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    /** 已下载列表（新下载在前，文件已不存在的记录会被过滤掉）。文件 IO 轻量，可主线程调用。 */
    public static List<Item> list(Context context) {
        synchronized (INDEX_LOCK) {
            List<Item> items = readIndex(context);
            List<Item> alive = new ArrayList<>();
            for (Item item : items) if (item.exists()) alive.add(item);
            return alive;
        }
    }

    /** 按歌曲+音质查已下载记录，没有返回 null。quality 为空则任意音质命中第一条。 */
    public static Item find(Context context, LxSong song, String quality) {
        if (song == null) return null;
        for (Item item : list(context)) {
            if (!safe(song.source).equals(item.source)) continue;
            if (!safe(song.songmid).equals(item.songmid)) continue;
            if (!safe(song.hash).equals(item.hash)) continue;
            if (quality != null && !quality.isEmpty() && !quality.equals(item.quality)) continue;
            return item;
        }
        return null;
    }

    public static boolean isDownloaded(Context context, LxSong song, String quality) {
        return find(context, song, quality) != null;
    }

    /**
     * 本地文件路径（任意音质优先高音质），没有返回 null。
     * 供 UrlProvider 短路：非空时直接 callback.onUrl(path) 免取链播本地文件。
     */
    public static String localPathFor(Context context, LxSong song) {
        if (song == null) return null;
        if (isLocalSong(song)) {
            String path = localSongPath(song);
            return path.isEmpty() ? null : path;
        }
        Item best = null;
        for (String quality : new String[]{"flac24bit", "flac", "320k", "128k"}) {
            best = find(context, song, quality);
            if (best != null) break;
        }
        if (best == null) best = find(context, song, null);
        return best == null ? null : best.path;
    }

    /** 是否本地歌曲（source=local，见 LxLocalMusic / 官方 local 源）。 */
    public static boolean isLocalSong(LxSong song) {
        return song != null && "local".equals(song.source);
    }

    /** 本地歌曲的文件路径：songmid 为绝对路径时返回它，content:// 时返回空（需 Uri 播放，见报告）。 */
    public static String localSongPath(LxSong song) {
        if (song == null) return "";
        String mid = safe(song.songmid);
        if (mid.startsWith("/")) return mid;
        String hash = safe(song.hash);
        if (hash.startsWith("/")) return hash;
        return "";
    }

    /** 删除一条下载（文件 + 索引），成功返回 true。 */
    public static boolean delete(Context context, Item item) {
        if (item == null) return false;
        return deleteById(context, item.id);
    }

    public static boolean deleteById(Context context, String id) {
        if (id == null || id.isEmpty()) return false;
        synchronized (INDEX_LOCK) {
            List<Item> items = readIndex(context);
            List<Item> next = new ArrayList<>();
            boolean removed = false;
            for (Item item : items) {
                if (id.equals(item.id)) {
                    removed = true;
                    File f = item.file();
                    if (f != null && f.exists()) f.delete();
                } else {
                    next.add(item);
                }
            }
            if (removed) writeIndex(context, next);
            return removed;
        }
    }

    // ================= 下载 =================

    /** 下载当前歌曲：内部新建 LxScriptEngine 取链（取到后销毁），quality 如 320k/flac。 */
    public static void download(Context context, LxSong song, String quality, Callback callback) {
        if (callback == null) return;
        if (!checkSong(song, callback)) return;
        Item existing = find(context, song, quality);
        if (existing != null) {
            MAIN.post(() -> callback.onSuccess(existing));
            return;
        }
        LxScriptEngine engine = new LxScriptEngine(context.getApplicationContext());
        engine.requestMusicUrl(song, quality, new LxScriptEngine.Callback() {
            @Override
            public void onResult(String url) {
                engine.destroy();
                downloadWithUrl(context, song, quality, url, callback);
            }

            @Override
            public void onError(String message) {
                engine.destroy();
                MAIN.post(() -> callback.onError(song, message == null ? "取链失败" : message));
            }
        });
    }

    /** 下载并复用调用方引擎取链（引擎不销毁，归调用方管）。 */
    public static void download(Context context, LxSong song, String quality,
                                LxScriptEngine engine, Callback callback) {
        if (callback == null) return;
        if (!checkSong(song, callback)) return;
        if (engine == null) {
            download(context, song, quality, callback);
            return;
        }
        Item existing = find(context, song, quality);
        if (existing != null) {
            MAIN.post(() -> callback.onSuccess(existing));
            return;
        }
        engine.requestMusicUrl(song, quality, new LxScriptEngine.Callback() {
            @Override
            public void onResult(String url) {
                downloadWithUrl(context, song, quality, url, callback);
            }

            @Override
            public void onError(String message) {
                MAIN.post(() -> callback.onError(song, message == null ? "取链失败" : message));
            }
        });
    }

    /** 已有直链时直接下载（如播放中复用 LxPlayer.currentUrl()）。 */
    public static void downloadWithUrl(Context context, LxSong song, String quality,
                                       String url, Callback callback) {
        if (callback == null) return;
        if (!checkSong(song, callback)) return;
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) {
            MAIN.post(() -> callback.onError(song, "下载地址无效"));
            return;
        }
        String q = quality == null || quality.isEmpty() ? "320k" : quality;
        Item existing = find(context, song, q);
        if (existing != null) {
            MAIN.post(() -> callback.onSuccess(existing));
            return;
        }
        String key = keyOf(song, q);
        if (DOWNLOADING.containsKey(key)) {
            MAIN.post(() -> callback.onError(song, "正在下载中"));
            return;
        }
        Context app = context.getApplicationContext();
        WORKER.execute(() -> doDownload(app, song, q, key, url, callback));
    }

    /** 取消正在进行的下载，成功发起取消返回 true（回调 onError「已取消」）。 */
    public static boolean cancel(LxSong song, String quality) {
        if (song == null) return false;
        Call call = DOWNLOADING.get(keyOf(song, quality == null || quality.isEmpty() ? "320k" : quality));
        if (call == null) return false;
        call.cancel();
        return true;
    }

    public static boolean isDownloading(LxSong song, String quality) {
        return song != null && DOWNLOADING.containsKey(
                keyOf(song, quality == null || quality.isEmpty() ? "320k" : quality));
    }

    private static boolean checkSong(LxSong song, Callback callback) {
        if (song == null) {
            MAIN.post(() -> callback.onError(null, "暂无歌曲"));
            return false;
        }
        if (isLocalSong(song)) {
            MAIN.post(() -> callback.onError(song, "本地歌曲无需下载"));
            return false;
        }
        return true;
    }

    private static void doDownload(Context context, LxSong song, String quality, String key,
                                   String url, Callback callback) {
        File dir = dir(context);
        File part = null;
        try {
            Map<String, String> headers = new HashMap<>();
            headers.put("User-Agent", UA);
            Call call = OkHttp.newCall(url, headers);
            DOWNLOADING.put(key, call);
            try (Response resp = call.execute()) {
                if (!resp.isSuccessful() || resp.body() == null) {
                    throw new Exception("下载失败（HTTP " + resp.code() + "）");
                }
                ResponseBody body = resp.body();
                long total = body.contentLength();
                String ext = extensionOf(url, body.contentType() == null ? "" : body.contentType().toString(), quality);
                String fileName = uniqueFileName(dir, song, quality, ext);
                part = new File(dir, fileName + ".part");
                long downloaded = 0;
                int lastPercent = -2;
                long lastPost = 0;
                try (InputStream in = body.byteStream(); OutputStream out = new FileOutputStream(part)) {
                    byte[] buffer = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buffer)) > 0) {
                        out.write(buffer, 0, n);
                        downloaded += n;
                        int percent = total > 0 ? (int) Math.min(100, downloaded * 100 / total) : -1;
                        long now = System.currentTimeMillis();
                        if (percent != lastPercent && now - lastPost >= 200) {
                            lastPercent = percent;
                            lastPost = now;
                            final long d = downloaded;
                            final int p = percent;
                            MAIN.post(() -> callback.onProgress(song, d, total, p));
                        }
                    }
                    out.flush();
                }
                if (downloaded <= 0) throw new Exception("下载失败（文件为空）");
                File target = new File(dir, fileName);
                if (!part.renameTo(target)) throw new Exception("下载失败（保存文件失败）");
                part = null;
                Item item = new Item();
                item.id = key;
                item.name = safe(song.name);
                item.singer = safe(song.singer);
                item.albumName = safe(song.albumName);
                item.source = safe(song.source);
                item.songmid = safe(song.songmid);
                item.hash = safe(song.hash);
                item.img = safe(song.img);
                item.quality = quality;
                item.fileName = fileName;
                item.path = target.getAbsolutePath();
                item.size = target.length();
                item.duration = song.duration;
                item.downloadTime = System.currentTimeMillis();
                synchronized (INDEX_LOCK) {
                    List<Item> items = readIndex(context);
                    List<Item> next = new ArrayList<>();
                    next.add(item);
                    for (Item old : items) if (!key.equals(old.id)) next.add(old);
                    writeIndex(context, next);
                }
                MAIN.post(() -> {
                    callback.onProgress(song, item.size, item.size, 100);
                    callback.onSuccess(item);
                });
            }
        } catch (Exception e) {
            if (part != null && part.exists()) part.delete();
            String msg = e.getMessage() == null ? "" : e.getMessage();
            if (msg.contains("Canceled") || msg.contains("cancel")) msg = "已取消下载";
            else if (msg.isEmpty()) msg = "下载失败";
            final String error = msg;
            MAIN.post(() -> callback.onError(song, error));
        } finally {
            DOWNLOADING.remove(key);
        }
    }

    // ================= 本地播放 =================

    /** 播放一条已下载歌曲（队列只含该曲）。文件不存在返回 false。 */
    public static boolean play(Context context, Item item) {
        if (item == null || !item.exists()) return false;
        LxPlayer.get(context).playSong(item.toSong(), item.path);
        return true;
    }

    /** 以下载列表为队列播放第 index 首；切歌走 UrlProvider，需其短路 localPathFor（见类注释）。 */
    public static boolean playList(Context context, List<Item> items, int index) {
        if (items == null || index < 0 || index >= items.size()) return false;
        Item target = items.get(index);
        if (!target.exists()) return false;
        List<LxSong> queue = new ArrayList<>();
        for (Item item : items) queue.add(item.toSong());
        LxPlayer player = LxPlayer.get(context);
        player.setQueue(queue, index);
        player.playSong(queue.get(index), target.path);
        return true;
    }

    // ================= 索引 / 文件名工具 =================

    private static String keyOf(LxSong song, String quality) {
        return safe(song.source) + "|" + safe(song.songmid) + "|" + safe(song.hash) + "|" + safe(quality);
    }

    private static List<Item> readIndex(Context context) {
        List<Item> items = new ArrayList<>();
        File index = new File(dir(context), INDEX_NAME);
        if (!index.isFile()) return items;
        try (InputStream in = new FileInputStream(index)) {
            byte[] buf = new byte[(int) index.length()];
            int off = 0;
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n < 0) break;
                off += n;
            }
            JsonElement el = JsonParser.parseString(new String(buf, 0, off, StandardCharsets.UTF_8));
            if (el == null || !el.isJsonArray()) return items;
            for (JsonElement itemEl : el.getAsJsonArray()) {
                if (itemEl == null || !itemEl.isJsonObject()) continue;
                JsonObject o = itemEl.getAsJsonObject();
                Item item = new Item();
                item.id = str(o, "id");
                item.name = str(o, "name");
                item.singer = str(o, "singer");
                item.albumName = str(o, "albumName");
                item.source = str(o, "source");
                item.songmid = str(o, "songmid");
                item.hash = str(o, "hash");
                item.img = str(o, "img");
                item.quality = str(o, "quality");
                item.fileName = str(o, "fileName");
                item.path = str(o, "path");
                // 路径失效（换机/目录变化）时按文件名在当前目录重定位
                if (!item.exists() && !item.fileName.isEmpty()) {
                    File relocated = new File(dir(context), item.fileName);
                    if (relocated.isFile()) item.path = relocated.getAbsolutePath();
                }
                item.size = lng(o, "size");
                item.duration = (int) lng(o, "duration");
                item.downloadTime = lng(o, "downloadTime");
                items.add(item);
            }
        } catch (Exception ignored) {
        }
        return items;
    }

    private static void writeIndex(Context context, List<Item> items) {
        JsonArray arr = new JsonArray();
        for (Item item : items) {
            JsonObject o = new JsonObject();
            o.addProperty("id", item.id);
            o.addProperty("name", item.name);
            o.addProperty("singer", item.singer);
            o.addProperty("albumName", item.albumName);
            o.addProperty("source", item.source);
            o.addProperty("songmid", item.songmid);
            o.addProperty("hash", item.hash);
            o.addProperty("img", item.img);
            o.addProperty("quality", item.quality);
            o.addProperty("fileName", item.fileName);
            o.addProperty("path", item.path);
            o.addProperty("size", item.size);
            o.addProperty("duration", item.duration);
            o.addProperty("downloadTime", item.downloadTime);
            arr.add(o);
        }
        File index = new File(dir(context), INDEX_NAME);
        File tmp = new File(dir(context), INDEX_NAME + ".tmp");
        try (OutputStream out = new FileOutputStream(tmp)) {
            out.write(arr.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (Exception e) {
            return;
        }
        if (!tmp.renameTo(index)) {
            try (OutputStream out = new FileOutputStream(index)) {
                out.write(arr.toString().getBytes(StandardCharsets.UTF_8));
            } catch (Exception ignored) {
            }
            tmp.delete();
        }
    }

    private static String uniqueFileName(File dir, LxSong song, String quality, String ext) {
        String base = sanitize(safe(song.singer).isEmpty()
                ? safe(song.name) : song.singer + " - " + song.name);
        if (base.isEmpty()) base = "lx_song";
        String name = base + " [" + quality + "]" + ext;
        int suffix = 1;
        while (new File(dir, name).exists() || new File(dir, name + ".part").exists()) {
            suffix++;
            name = base + " [" + quality + "] (" + suffix + ")" + ext;
        }
        return name;
    }

    private static String sanitize(String text) {
        String cleaned = safe(text).replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", "_").trim();
        while (cleaned.startsWith(".")) cleaned = cleaned.substring(1).trim();
        if (cleaned.length() > 120) cleaned = cleaned.substring(0, 120).trim();
        return cleaned;
    }

    private static String extensionOf(String url, String contentType, String quality) {
        String path = url == null ? "" : url;
        int query = path.indexOf('?');
        if (query >= 0) path = path.substring(0, query);
        String lower = path.toLowerCase();
        for (String ext : new String[]{".flac", ".mp3", ".m4a", ".aac", ".ogg", ".wav", ".ape"}) {
            if (lower.endsWith(ext)) return ext;
        }
        String type = contentType == null ? "" : contentType.toLowerCase();
        if (type.contains("flac")) return ".flac";
        if (type.contains("mp4") || type.contains("m4a")) return ".m4a";
        if (type.contains("aac")) return ".aac";
        if (type.contains("ogg")) return ".ogg";
        if (type.contains("wav")) return ".wav";
        return quality != null && quality.startsWith("flac") ? ".flac" : ".mp3";
    }

    private static String safe(String text) {
        return text == null ? "" : text;
    }

    private static String str(JsonObject parent, String key) {
        if (parent == null || !parent.has(key) || parent.get(key).isJsonNull()) return "";
        JsonElement el = parent.get(key);
        return el.isJsonPrimitive() ? el.getAsString() : "";
    }

    private static long lng(JsonObject parent, String key) {
        try {
            return (long) Double.parseDouble(str(parent, key));
        } catch (Exception e) {
            return 0;
        }
    }
}
