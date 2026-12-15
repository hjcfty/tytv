package com.cfty.tv.lx;

import android.Manifest;
import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.MediaStore;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 落雪本地音乐：扫描 MediaStore.Audio 本地歌曲转 LxSong（source="local"，与官方 local 源一致）。
 *
 * LxSong 字段约定：
 * - songmid：文件绝对路径（MediaStore DATA 列）；DATA 为空时为 content:// Uri 字符串。
 * - hash：content:// Uri 字符串（DATA 路径与 Uri 二选一兜底，播放时优先路径）。
 * - img：专辑封面 content://media/external/audio/albumart/<albumId>（可能无图，Glide 加载失败占位）。
 * - duration：秒。types 为空串。
 *
 * 目录扫描（changes25）：loadDirs 收 ACTION_OPEN_DOCUMENT_TREE 授权的 SAF
 * tree uri 列表，递归遍历子目录收音频，songmid/hash 均为 content:// Uri
 * 字符串（SAF 无真实路径），img 为空。时长 <60 秒一律过滤（MediaStore
 * 扫描同口径），闹钟/铃声/提示音等短音频不进列表，60 秒整保留。
 *
 * 播放：LxPlayer 的 MediaPlayer.setDataSource(String) 支持本地绝对路径，
 * play()/playList() 直接以路径 playSong。songmid 只有 content:// 时 setDataSource(String)
 * 播不了（需 setDataSource(Context, Uri) 重载，LxPlayer 他人负责，见集成需求）；
 * 队列切歌走 UrlProvider 时同样需短路：LxDownload.localPathFor(song) 已覆盖 local 源，
 * 但只认绝对路径，content:// 返回 null——SAF 目录歌曲在播放侧补 Uri
 * 支持前点播会报「本地文件不可用」，扫描/列表本身不受影响。
 *
 * 权限：Android 13+ READ_MEDIA_AUDIO，Android 12 及以下 READ_EXTERNAL_STORAGE。
 * 注意 AndroidManifest 需声明这两条（后者带 maxSdkVersion=32），当前清单未声明，
 * 他人负责补；未声明时 hasPermission 恒 false、requestPermission 直接被拒。
 */
public class LxLocalMusic {

    public interface Callback {
        void onResult(List<LxSong> songs);
        void onError(String message);
    }

    /** 请求本地音乐权限的 requestCode 建议值（调用方也可用自己的）。 */
    public static final int REQUEST_CODE = 1004;

    /** 最短时长（毫秒）：<60 秒过滤（闹钟/铃声/提示音），60 秒整保留。 */
    private static final long MIN_DURATION_MS = 60000;
    /** SAF 目录递归深度上限（授权根目录为第 0 层），防环/防爆。 */
    private static final int MAX_DIR_DEPTH = 6;
    /** SAF 目录扫描总文件上限（音频候选计数），防大目录卡死/爆内存。 */
    private static final int MAX_DIR_FILES = 5000;
    /** SAF 目录扫描总条目上限（含非音频与子目录），防超大目录树遍历失控。 */
    private static final int MAX_DIR_ENTRIES = 50000;
    /** SAF 目录扫描认的音频扩展名（mime 不是 audio/* 时靠扩展名兜底）。 */
    private static final Set<String> AUDIO_EXTS = new HashSet<>();
    static {
        Collections.addAll(AUDIO_EXTS,
                "mp3", "flac", "m4a", "aac", "ogg", "wav", "opus", "ape", "wma");
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "lx-local-music");
        t.setDaemon(true);
        return t;
    });

    private LxLocalMusic() {
    }

    // ================= 权限 =================

    /** 当前系统版本需要的本地音乐权限名。 */
    public static String requiredPermission() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                ? Manifest.permission.READ_MEDIA_AUDIO
                : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    public static boolean hasPermission(Context context) {
        if (context == null) return false;
        // Android 10 以下 READ_EXTERNAL_STORAGE 未授予时 MediaStore 只能看到本 app 文件，按无权限处理
        return context.checkSelfPermission(requiredPermission()) == PackageManager.PERMISSION_GRANTED;
    }

    /** 发起权限请求（结果在 Activity.onRequestPermissionsResult 里判断后重新 load）。 */
    public static void requestPermission(Activity activity) {
        requestPermission(activity, REQUEST_CODE);
    }

    public static void requestPermission(Activity activity, int requestCode) {
        if (activity == null || hasPermission(activity)) return;
        activity.requestPermissions(new String[]{requiredPermission()}, requestCode);
    }

    /** 是否应先向用户解释权限用途（被拒过且未勾选不再询问）。 */
    public static boolean shouldShowRationale(Activity activity) {
        return activity != null && !hasPermission(activity)
                && activity.shouldShowRequestPermissionRationale(requiredPermission());
    }

    // ================= 扫描 =================

    /** 异步扫描（主线程回调）。无权限时 onError，调用方先 requestPermission。 */
    public static void load(Context context, Callback callback) {
        load(context, 0, callback);
    }

    /** 异步扫描，limit>0 时最多返回 limit 首。 */
    public static void load(Context context, int limit, Callback callback) {
        if (callback == null) return;
        Context app = context == null ? null : context.getApplicationContext();
        WORKER.execute(() -> {
            try {
                List<LxSong> songs = scan(app, limit);
                MAIN.post(() -> callback.onResult(songs));
            } catch (Exception e) {
                String msg = e.getMessage() == null || e.getMessage().isEmpty()
                        ? "扫描本地音乐失败" : e.getMessage();
                MAIN.post(() -> callback.onError(msg));
            }
        });
    }

    /** 同步扫描全部本地音乐，必须在子线程调用；无权限抛 SecurityException。 */
    public static List<LxSong> scan(Context context) {
        return scan(context, 0);
    }

    public static List<LxSong> scan(Context context, int limit) {
        if (context == null) throw new IllegalArgumentException("context 为空");
        if (!hasPermission(context)) {
            throw new SecurityException("未授予本地音乐权限（" + requiredPermission() + "）");
        }
        Uri uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        String[] projection = {
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.ALBUM_ID,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.DATA,
                MediaStore.Audio.Media.SIZE,
        };
        // IS_MUSIC 过滤铃声/通知音等；时长 <60 秒一律过滤（changes25 老楚定版：
        // 闹钟/铃声/提示音等短音频不进本地列表），60 秒整保留
        String selection = MediaStore.Audio.Media.IS_MUSIC + " != 0 AND "
                + MediaStore.Audio.Media.DURATION + " >= " + MIN_DURATION_MS;
        String sortOrder = MediaStore.Audio.Media.TITLE + " COLLATE NOCASE ASC";
        List<LxSong> songs = new ArrayList<>();
        try (Cursor cursor = context.getContentResolver().query(uri, projection, selection, null, sortOrder)) {
            if (cursor == null) return songs;
            int idIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID);
            int titleIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE);
            int artistIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST);
            int albumIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM);
            int albumIdIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID);
            int durationIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION);
            int dataIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DATA);
            while (cursor.moveToNext()) {
                long id = cursor.getLong(idIdx);
                String title = text(cursor, titleIdx);
                String path = dataIdx >= 0 ? text(cursor, dataIdx) : "";
                Uri contentUri = ContentUris.withAppendedId(uri, id);
                if (title.isEmpty() && !path.isEmpty()) title = fileNameNoExt(path);
                if (title.isEmpty()) continue;
                LxSong song = new LxSong();
                song.name = title;
                String artist = text(cursor, artistIdx);
                song.singer = "<unknown>".equalsIgnoreCase(artist) ? "" : artist;
                song.albumName = text(cursor, albumIdx);
                long albumId = cursor.getLong(albumIdIdx);
                song.albumId = albumId > 0 ? String.valueOf(albumId) : "";
                song.source = "local";
                song.songmid = !path.isEmpty() ? path : contentUri.toString();
                song.hash = contentUri.toString();
                song.duration = (int) (cursor.getLong(durationIdx) / 1000);
                song.img = albumId > 0
                        ? "content://media/external/audio/albumart/" + albumId : "";
                song.types = "";
                songs.add(song);
                if (limit > 0 && songs.size() >= limit) break;
            }
        }
        return songs;
    }

    // ================= SAF 目录扫描 =================

    /**
     * 异步扫描用户授权的目录（ACTION_OPEN_DOCUMENT_TREE 的 tree uri 字符串列表），
     * 主线程回调。递归遍历子目录（深度上限 {@link #MAX_DIR_DEPTH}、音频文件
     * 上限 {@link #MAX_DIR_FILES} 防爆），只收音频文件（mime audio/* 或常见
     * 扩展名），MediaMetadataRetriever 读时长/标题/歌手/专辑，<60 秒过滤。
     * LxSong：source="local"，songmid/hash 为 content:// Uri 字符串（SAF 无
     * 真实路径），img 为空。单个目录无权限/失效、单个文件元数据读失败都
     * 跳过不整批失败；treeUris 为空回调空列表。结果按歌名不区分大小写排序，
     * 同一文件经多个授权目录重复出现时只留一份。
     * 注意播放：content:// 需播放侧 Uri 支持，见类注释。
     */
    public static void loadDirs(Context context, List<String> treeUris, Callback callback) {
        if (callback == null) return;
        Context app = context == null ? null : context.getApplicationContext();
        List<String> uris = treeUris == null
                ? Collections.<String>emptyList() : new ArrayList<>(treeUris);
        WORKER.execute(() -> {
            if (app == null) {
                MAIN.post(() -> callback.onError("context 为空"));
                return;
            }
            try {
                List<LxSong> songs = scanDirs(app, uris);
                MAIN.post(() -> callback.onResult(songs));
            } catch (Exception e) {
                String msg = e.getMessage() == null || e.getMessage().isEmpty()
                        ? "扫描目录失败" : e.getMessage();
                MAIN.post(() -> callback.onError(msg));
            }
        });
    }

    /** 同步扫描授权目录，必须在子线程调用；单目录失败跳过，不抛。 */
    private static List<LxSong> scanDirs(Context context, List<String> treeUris) {
        List<LxSong> songs = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int[] counters = new int[2]; // [0]=已检音频文件数 [1]=已遍历条目数
        ContentResolver resolver = context.getContentResolver();
        for (String treeUriText : treeUris) {
            if (counters[0] >= MAX_DIR_FILES || counters[1] >= MAX_DIR_ENTRIES) break;
            if (treeUriText == null || treeUriText.trim().isEmpty()) continue;
            try {
                Uri treeUri = Uri.parse(treeUriText.trim());
                String rootDocId = DocumentsContract.getTreeDocumentId(treeUri);
                collectDir(context, resolver, treeUri, rootDocId, 0, songs, seen, counters);
            } catch (Exception ignored) {
                // 目录无权限/授权失效/uri 非法：跳过该目录，其余继续
            }
        }
        Collections.sort(songs, (a, b) -> {
            int byName = safeText(a.name).compareToIgnoreCase(safeText(b.name));
            return byName != 0 ? byName
                    : safeText(a.singer).compareToIgnoreCase(safeText(b.singer));
        });
        return songs;
    }

    /** 递归收集一个目录（depth 为当前层，授权根为 0）下的音频文件。 */
    private static void collectDir(Context context, ContentResolver resolver, Uri treeUri,
                                   String parentDocId, int depth, List<LxSong> songs,
                                   Set<String> seen, int[] counters) {
        if (depth > MAX_DIR_DEPTH
                || counters[0] >= MAX_DIR_FILES || counters[1] >= MAX_DIR_ENTRIES) return;
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId);
        String[] projection = {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
        };
        // 先把本层条目读完关游标再递归，避免嵌套查询时多游标同开
        List<String[]> entries = new ArrayList<>();
        try (Cursor cursor = resolver.query(childrenUri, projection, null, null, null)) {
            if (cursor == null) return;
            int idIdx = cursor.getColumnIndexOrThrow(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID);
            int nameIdx = cursor.getColumnIndex(
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME);
            int mimeIdx = cursor.getColumnIndex(
                    DocumentsContract.Document.COLUMN_MIME_TYPE);
            while (cursor.moveToNext()) {
                if (++counters[1] > MAX_DIR_ENTRIES) break;
                String docId = text(cursor, idIdx);
                if (docId.isEmpty()) continue;
                entries.add(new String[]{docId, text(cursor, nameIdx), text(cursor, mimeIdx)});
            }
        } catch (Exception ignored) {
            return; // 本层无权限/失效：跳过整层
        }
        for (String[] entry : entries) {
            if (counters[0] >= MAX_DIR_FILES || counters[1] > MAX_DIR_ENTRIES) return;
            String docId = entry[0];
            String displayName = entry[1];
            String mime = entry[2];
            if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                collectDir(context, resolver, treeUri, docId, depth + 1, songs, seen, counters);
                continue;
            }
            if (!isAudioFile(displayName, mime)) continue;
            counters[0]++;
            Uri fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
            if (!seen.add(fileUri.toString())) continue;
            LxSong song = readDirSong(context, fileUri, displayName);
            if (song != null) songs.add(song);
        }
    }

    private static boolean isAudioFile(String displayName, String mime) {
        if (mime != null && mime.toLowerCase(Locale.US).startsWith("audio/")) return true;
        if (displayName == null) return false;
        int dot = displayName.lastIndexOf('.');
        if (dot < 0 || dot == displayName.length() - 1) return false;
        return AUDIO_EXTS.contains(
                displayName.substring(dot + 1).toLowerCase(Locale.US));
    }

    /** 读单个 SAF 音频文件的元数据转 LxSong；<60 秒/读失败返回 null 跳过。 */
    private static LxSong readDirSong(Context context, Uri fileUri, String displayName) {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(context, fileUri);
            long durationMs = parseLong(retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_DURATION));
            if (durationMs < MIN_DURATION_MS) return null;
            String title = safeText(retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_TITLE));
            if (title.isEmpty()) title = fileNameNoExt(displayName == null ? "" : displayName);
            if (title.isEmpty()) return null;
            LxSong song = new LxSong();
            song.name = title;
            String artist = safeText(retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_ARTIST));
            song.singer = "<unknown>".equalsIgnoreCase(artist) ? "" : artist;
            song.albumName = safeText(retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_ALBUM));
            song.albumId = "";
            song.source = "local";
            song.songmid = fileUri.toString();
            song.hash = fileUri.toString();
            song.duration = (int) (durationMs / 1000);
            song.img = "";
            song.types = "";
            return song;
        } catch (Exception ignored) {
            return null; // 单文件坏/无权限：跳过不整批失败
        } finally {
            try {
                retriever.release();
            } catch (Exception ignored) {
            }
        }
    }

    private static long parseLong(String value) {
        if (value == null) return 0;
        try {
            return Long.parseLong(value.trim());
        } catch (Exception ignored) {
            return 0;
        }
    }

    private static String safeText(String value) {
        return value == null ? "" : value.trim();
    }

    // ================= 本地播放 =================

    /** 本地歌曲可直放的路径（绝对路径），只有 content:// 时返回空串。 */
    public static String playablePath(LxSong song) {
        return LxDownload.localSongPath(song);
    }

    /** 播放一首本地歌曲（队列只含该曲）。无可直放路径返回 false。 */
    public static boolean play(Context context, LxSong song) {
        String path = playablePath(song);
        if (path.isEmpty() || !new File(path).isFile()) return false;
        LxPlayer.get(context).playSong(song, path);
        return true;
    }

    /** 以本地列表为队列播放第 index 首；切歌走 UrlProvider，需其短路 localPathFor（见类注释）。 */
    public static boolean playList(Context context, List<LxSong> songs, int index) {
        if (songs == null || index < 0 || index >= songs.size()) return false;
        String path = playablePath(songs.get(index));
        if (path.isEmpty() || !new File(path).isFile()) return false;
        LxPlayer player = LxPlayer.get(context);
        player.setQueue(new ArrayList<>(songs), index);
        player.playSong(songs.get(index), path);
        return true;
    }

    private static String text(Cursor cursor, int index) {
        if (index < 0) return "";
        String value = cursor.getString(index);
        return value == null ? "" : value.trim();
    }

    private static String fileNameNoExt(String path) {
        String name = new File(path).getName();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
