package com.cfty.tv.lx;

import android.Manifest;
import android.app.Activity;
import android.content.ContentUris;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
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
 * 播放：LxPlayer 的 MediaPlayer.setDataSource(String) 支持本地绝对路径，
 * play()/playList() 直接以路径 playSong。songmid 只有 content:// 时 setDataSource(String)
 * 播不了（需 setDataSource(Context, Uri) 重载，LxPlayer 他人负责，见集成需求）；
 * 队列切歌走 UrlProvider 时同样需短路：LxDownload.localPathFor(song) 已覆盖 local 源。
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
        // IS_MUSIC 过滤铃声/通知音等；时长过滤掉极短的提示音
        String selection = MediaStore.Audio.Media.IS_MUSIC + " != 0 AND "
                + MediaStore.Audio.Media.DURATION + " > 10000";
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
