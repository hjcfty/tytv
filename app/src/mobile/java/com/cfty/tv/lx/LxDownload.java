package com.cfty.tv.lx;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.ContentResolver;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.database.Cursor;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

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
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import okhttp3.Call;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 落雪下载：默认目录定版为存储根「天扬影视」下分工——歌曲进「音乐」
 * （/sdcard/天扬影视/音乐），备份与 downloads.json 索引等记录文件进
 * 「备份数据」（/sdcard/天扬影视/备份数据），根目录只留一个文件夹不乱。
 * SAF 选择目录同样按此分子夹（选择目录视为「天扬影视」基目录）。
 *
 * 目录选择（dir/dirPath 返回实际生效目录）：
 * 1. SAF 选择目录（下载/备份走 SAF 分支）；
 * 2. 否则默认 /sdcard/天扬影视/音乐；
 * 3. 无存储权限或目录不可写时回退旧目录 getExternalFilesDir/lx_downloads。
 * changes27：「修改目录」已删，旧自定义路径不再决定生效目录，
 * 只在 knownDirs 里保留扫描旧下载索引，歌曲不丢。
 * 「可用」= 有所有文件访问权限（见 hasAllFilesAccess）且目录可创建、可写。
 * 权限判定与壳子
 * Setting.hasFileAccess 对齐：API30+ 认 Environment.isExternalStorageManager()，
 * 另因壳子 targetSdk=28，API30+ 上 READ+WRITE_EXTERNAL_STORAGE 已授权的
 * legacy 路径同样可写根目录（壳子 PermissionUtil 正是走这条、从不跳 MANAGE
 * 设置页），一并认作有权限；API&lt;30 认 READ+WRITE 已授权。
 *
 * 索引兼容：readIndex 合并所有已知目录（生效/自定义/默认根/旧目录）的
 * downloads.json 并按 id 去重，条目 path 指向旧目录文件照常可播/可删，
 * 不搬动已下载文件；writeIndex 写生效目录并尽力同步其它已有索引，
 * 避免删后在旧索引里复活。生效目录首次无索引而合并结果非空时，
 * 读索引会顺手把合并结果落盘到生效目录（索引迁移）。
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
        public String path = "";        // 音频文件绝对路径，或 SAF 的 content:// uri
        public String uri = "";         // SAF 下载时的 content:// uri（与 path 同值，旧索引为空）
        public long size = 0;
        public int duration = 0;
        public long downloadTime = 0;

        public File file() {
            if (path == null || path.isEmpty() || path.startsWith("content://")) return null;
            return new File(path);
        }

        private transient Boolean existsCache;

        public boolean exists() {
            if (existsCache != null) return existsCache;
            boolean result = computeExists();
            existsCache = result;
            return result;
        }

        private boolean computeExists() {
            String target = uri != null && !uri.isEmpty() ? uri : path;
            if (target != null && target.startsWith("content://")) {
                Context context = appContext;
                if (context == null) return true; // 尚无 Context 可查，先按存在处理
                try (Cursor cursor = context.getContentResolver().query(Uri.parse(target),
                        new String[]{OpenableColumns.SIZE}, null, null, null)) {
                    return cursor != null && cursor.moveToFirst();
                } catch (Exception e) {
                    return false;
                }
            }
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
    /** 定版基目录名（存储根目录下）：/sdcard/天扬影视，下分音乐/备份数据。 */
    private static final String ROOT_DIR_NAME = "天扬影视";
    private static final String MUSIC_DIR_NAME = "音乐";
    private static final String BACKUP_DIR_NAME = "备份数据";
    /** 旧默认目录名（changes32 前）：/sdcard/天扬影视音乐，只读合并旧索引/旧歌。 */
    private static final String OLD_ROOT_DIR_NAME = "天扬影视音乐";
    private static final String INDEX_NAME = "downloads.json";
    /** 旧自定义目录持久化键（只读扫描旧索引用，独立 SharedPreferences，不随 WebDAV 同步）。 */
    private static final String PREFS_NAME = "lx_download";
    private static final String KEY_CUSTOM_DIR = "custom_dir";
    /** SAF 选择目录的 tree uri（独立 SharedPreferences，不随 WebDAV 同步）。 */
    private static final String KEY_SAF_TREE_URI = "saf_tree_uri";
    /** requestAllFilesAccess 在 API&lt;30 走运行时权限时的 requestCode。 */
    public static final int REQUEST_CODE_ALL_FILES = 0x4C58;
    /** 最近一次带 Context 调用缓存的 applicationContext，供无参 hasAllFilesAccess 查 legacy 权限。 */
    private static volatile Context appContext;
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

    // ================= 目录 / 权限 =================

    /**
     * 实际生效的下载目录：/sdcard/天扬影视/音乐
     * （有所有文件访问权限且可写时）&gt; 回退旧目录 getExternalFilesDir/lx_downloads。
     * SAF 选择目录生效时下载走 SAF「音乐」子夹，不经此目录。
     */
    public static File dir(Context context) {
        cacheContext(context);
        File music = defaultMusicDir();
        if (isUsableDir(context, music)) return music;
        return legacyDir(context);
    }

    /** 备份/索引目录：/sdcard/天扬影视/备份数据，无权限回退旧 app 目录。 */
    public static File backupDir(Context context) {
        cacheContext(context);
        File backup = defaultBackupDir();
        if (isUsableDir(context, backup)) return backup;
        return legacyDir(context);
    }

    /** 备份目录展示路径（SAF 时为选择目录/备份数据）。 */
    public static String backupDirDisplay(Context context) {
        if (isSafActive(context)) {
            String display = safDisplayPath(context);
            return (display.isEmpty() ? String.valueOf(safTreeUri(context)) : display)
                    + "/" + BACKUP_DIR_NAME;
        }
        return backupDir(context).getAbsolutePath();
    }

    /** 实际生效下载目录的绝对路径（无权限回退时返回回退目录路径，供设置页展示）。 */
    public static String dirPath(Context context) {
        return dir(context).getAbsolutePath();
    }

    /** 生效目录是否为非回退目录（SAF/默认根目录）；false 表示正回退旧 app 目录。 */
    public static boolean isRootDirActive(Context context) {
        if (isSafActive(context)) return true;
        return !dir(context).getAbsolutePath().equals(legacyDir(context).getAbsolutePath());
    }

    // ================= SAF 选择目录 =================
    // 生效顺序：SAF 选择目录 > 默认根目录 > 应用目录回退。
    // dir()/dirPath() 仍返回文件目录（临时文件/索引兜底），SAF 生效时
    // 下载与备份导出走 writeTextToDownloadDir/doDownload 的 SAF 分支。

    /** 保存 SAF tree uri（调用方须先 takePersistableUriPermission）；传 null/空清除。 */
    public static void setSafTreeUri(Context context, String uri) {
        if (context == null) return;
        cacheContext(context);
        SharedPreferences.Editor editor = prefs(context).edit();
        if (uri == null || uri.trim().isEmpty()) editor.remove(KEY_SAF_TREE_URI);
        else editor.putString(KEY_SAF_TREE_URI, uri.trim());
        editor.apply();
    }

    /** 已保存的 SAF tree uri，未设置/格式不对返回 null（不代表权限仍有效）。 */
    public static Uri safTreeUri(Context context) {
        if (context == null) return null;
        cacheContext(context);
        String value = prefs(context).getString(KEY_SAF_TREE_URI, "");
        if (value == null || value.isEmpty()) return null;
        try {
            Uri uri = Uri.parse(value);
            return DocumentsContract.isTreeUri(uri) ? uri : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** SAF 目录是否实际生效：已保存且持久化写权限仍在（被系统回收则回退文件目录顺序）。 */
    public static boolean isSafActive(Context context) {
        Uri tree = safTreeUri(context);
        if (tree == null) return false;
        try {
            for (UriPermission permission
                    : context.getContentResolver().getPersistedUriPermissions()) {
                if (permission.isWritePermission() && tree.equals(permission.getUri())) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    /** SAF 目录可读路径（primary 卷转 /sdcard/...，其它卷给相对路径），无 SAF 返回空串。 */
    public static String safDisplayPath(Context context) {
        Uri tree = safTreeUri(context);
        if (tree == null) return "";
        try {
            String docId = DocumentsContract.getTreeDocumentId(tree);
            int colon = docId.indexOf(':');
            if (colon >= 0) {
                String volume = docId.substring(0, colon);
                String rel = docId.substring(colon + 1);
                if ("primary".equalsIgnoreCase(volume)) {
                    return rel.isEmpty() ? "/sdcard" : "/sdcard/" + rel;
                }
                return rel.isEmpty() ? volume : volume + "/" + rel;
            }
            return docId;
        } catch (Exception e) {
            return tree.toString();
        }
    }

    /** 设置页展示的实际生效下载目录：SAF 时为选择目录/音乐，否则文件目录绝对路径。 */
    public static String effectiveDirDisplay(Context context) {
        if (isSafActive(context)) {
            String display = safDisplayPath(context);
            return (display.isEmpty() ? String.valueOf(safTreeUri(context)) : display)
                    + "/" + MUSIC_DIR_NAME;
        }
        return dirPath(context);
    }

    /**
     * 把备份文本写入备份目录（天扬影视/备份数据；SAF 时选择目录/备份数据子夹）
     * 新建/覆盖同名文档。返回展示用完整路径，失败抛异常由调用方回退。
     */
    public static String writeTextToBackupDir(Context context, String fileName, String text)
            throws Exception {
        cacheContext(context);
        byte[] bytes = (text == null ? "" : text).getBytes(StandardCharsets.UTF_8);
        if (isSafActive(context)) {
            Uri doc = safCreateOrReplaceIn(context, safSubdir(context, BACKUP_DIR_NAME, true),
                    fileName, "application/json");
            try (OutputStream out = context.getContentResolver().openOutputStream(doc, "wt")) {
                if (out == null) throw new Exception("打不开目标文件");
                out.write(bytes);
                out.flush();
            }
            return backupDirDisplay(context) + "/" + fileName;
        }
        File folder = backupDir(context);
        if (!folder.exists()) folder.mkdirs();
        File target = new File(folder, fileName);
        try (OutputStream out = new FileOutputStream(target)) {
            out.write(bytes);
            out.flush();
        }
        return target.getAbsolutePath();
    }

    /**
     * 从备份目录读文本，与 writeTextToBackupDir 对称：SAF 生效时读选择目录
     * 「备份数据」子夹（子夹建失败时导出曾回退写选择目录根，读时根目录同名
     * 文件也认）；否则读 backupDir（天扬影视/备份数据，无权限回退应用目录，
     * 回退目录没有时定版路径有文件也认，兼容其它设备/爱听导出的备份）。
     * 文件不存在返回 null（调用方提示后回退手动选文件），读失败抛异常。
     */
    public static String readTextFromBackupDir(Context context, String fileName)
            throws Exception {
        cacheContext(context);
        if (isSafActive(context)) {
            Uri backup = safSubdir(context, BACKUP_DIR_NAME, false);
            Uri doc = backup == null ? null : safFindChildIn(context, backup, fileName);
            if (doc == null) doc = safFindChild(context, fileName);
            if (doc == null) return null;
            try (InputStream in = context.getContentResolver().openInputStream(doc)) {
                if (in == null) throw new Exception("打不开备份文件");
                return new String(readAllBytes(in), StandardCharsets.UTF_8);
            }
        }
        File target = new File(backupDir(context), fileName);
        if (!target.isFile()) {
            File fixed = new File(defaultBackupDir(), fileName);
            if (fixed.isFile()) target = fixed;
            else return null;
        }
        try (InputStream in = new FileInputStream(target)) {
            return new String(readAllBytes(in), StandardCharsets.UTF_8);
        }
    }

    private static byte[] readAllBytes(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) >= 0) out.write(buffer, 0, n);
        return out.toByteArray();
    }

    /** SAF 基目录（选择目录本身）文档 uri。 */
    private static Uri safRootDoc(Context context) {
        Uri tree = safTreeUri(context);
        if (tree == null) return null;
        return DocumentsContract.buildDocumentUriUsingTree(
                tree, DocumentsContract.getTreeDocumentId(tree));
    }

    /** SAF 子夹 uri（音乐/备份数据）；create 时不存在则建目录，失败返回基目录兜底。 */
    private static Uri safSubdir(Context context, String name, boolean create) {
        Uri root = safRootDoc(context);
        if (root == null) return null;
        Uri existing = safFindChildIn(context, root, name);
        if (existing != null) return existing;
        if (!create) return null;
        try {
            Uri created = DocumentsContract.createDocument(context.getContentResolver(),
                    root, DocumentsContract.Document.MIME_TYPE_DIR, name);
            if (created != null) return created;
        } catch (Exception ignored) {
        }
        return root;
    }

    /** SAF 目录下按显示名找子文档 uri，没有返回 null。 */
    private static Uri safFindChild(Context context, String name) {
        return safFindChildIn(context, safRootDoc(context), name);
    }

    private static Uri safFindChildIn(Context context, Uri parent, String name) {
        Uri tree = safTreeUri(context);
        if (tree == null || parent == null) return null;
        try {
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(
                    tree, DocumentsContract.getDocumentId(parent));
            try (Cursor cursor = context.getContentResolver().query(children,
                    new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                            DocumentsContract.Document.COLUMN_DISPLAY_NAME},
                    null, null, null)) {
                if (cursor == null) return null;
                while (cursor.moveToNext()) {
                    if (name.equals(cursor.getString(1))) {
                        return DocumentsContract.buildDocumentUriUsingTree(
                                tree, cursor.getString(0));
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** SAF 指定目录下新建文档（同名已存在则复用，调用方以 "wt" 覆盖写）。 */
    private static Uri safCreateOrReplaceIn(Context context, Uri parent, String name, String mime)
            throws Exception {
        if (parent == null) throw new Exception("在选择目录创建文件失败");
        Uri existing = safFindChildIn(context, parent, name);
        if (existing != null) return existing;
        Uri created = DocumentsContract.createDocument(
                context.getContentResolver(), parent, mime, name);
        if (created == null) throw new Exception("在选择目录创建文件失败");
        return created;
    }

    private static String mimeOfExt(String ext) {
        if (".flac".equals(ext)) return "audio/flac";
        if (".m4a".equals(ext)) return "audio/mp4";
        if (".aac".equals(ext)) return "audio/aac";
        if (".ogg".equals(ext)) return "audio/ogg";
        if (".wav".equals(ext)) return "audio/wav";
        return "audio/mpeg";
    }

    private static String safDisplayName(Context context, Uri doc, String fallback) {
        try (Cursor cursor = context.getContentResolver().query(doc,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                String name = cursor.getString(0);
                if (name != null && !name.isEmpty()) return name;
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }

    /**
     * 是否有所有文件访问权限：API30+ 为 Environment.isExternalStorageManager()，
     * 或壳子 targetSdk=28 的 legacy 路径（READ+WRITE 已授权，与壳子
     * Setting.hasFileAccess 一致）；API&lt;30 为 READ+WRITE 已授权。
     * 无参版靠此前带 Context 调用（dir/dirPath/customDir 等）缓存的
     * applicationContext 查 legacy 权限；从未带 Context 调用过且非
     * isExternalStorageManager 时返回 false（调用方先调 dirPath 即可）。
     */
    public static boolean hasAllFilesAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                && Environment.isExternalStorageManager()) return true;
        Context context = appContext;
        return context != null && hasLegacyAccess(context);
    }

    /**
     * 申请所有文件访问权限：API30+ 跳系统「所有文件访问权限」设置页
     * （本应用页优先，无此页的 ROM 回退总列表页，再失败回退运行时权限）；
     * API&lt;30 直接申请 READ+WRITE 运行时权限（requestCode=REQUEST_CODE_ALL_FILES）。
     * 已有权限时不做任何事。授权结果无回调，调用方在 onResume 里用
     * hasAllFilesAccess()/isRootDirActive() 复查即可。
     */
    public static void requestAllFilesAccess(Activity activity) {
        if (activity == null) return;
        cacheContext(activity);
        if (hasAllFilesAccess()) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + activity.getPackageName()));
                activity.startActivity(intent);
                return;
            } catch (Exception ignored) {
            }
            try {
                activity.startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                return;
            } catch (Exception ignored) {
            }
        }
        try {
            activity.requestPermissions(new String[]{
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                    Manifest.permission.READ_EXTERNAL_STORAGE}, REQUEST_CODE_ALL_FILES);
        } catch (Exception ignored) {
        }
    }

    /** 旧「修改目录」的自定义路径（只读）：仅供 knownDirs 扫描旧下载索引，不再决定生效目录。 */
    public static String customDir(Context context) {
        if (context == null) return "";
        cacheContext(context);
        String value = prefs(context).getString(KEY_CUSTOM_DIR, "");
        return value == null ? "" : value;
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static void cacheContext(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        appContext = app == null ? context : app;
    }

    /** legacy 存储权限：READ+WRITE 已授权，且（API&lt;30 或壳子 targetSdk&lt;30 的 legacy 模型）。 */
    private static boolean hasLegacyAccess(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                && context.getApplicationInfo().targetSdkVersion >= Build.VERSION_CODES.R) return false;
        return context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                        == PackageManager.PERMISSION_GRANTED
                && context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        == PackageManager.PERMISSION_GRANTED;
    }

    private static boolean hasAllFilesAccess(Context context) {
        cacheContext(context);
        return hasAllFilesAccess();
    }

    /** 定版歌曲目录 /sdcard/天扬影视/音乐（不创建，创建在 isUsableDir 探活时）。 */
    private static File defaultMusicDir() {
        return new File(new File(Environment.getExternalStorageDirectory(), ROOT_DIR_NAME),
                MUSIC_DIR_NAME);
    }

    /** 定版备份目录 /sdcard/天扬影视/备份数据。 */
    private static File defaultBackupDir() {
        return new File(new File(Environment.getExternalStorageDirectory(), ROOT_DIR_NAME),
                BACKUP_DIR_NAME);
    }

    /** 旧默认目录 /sdcard/天扬影视音乐（只读合并）。 */
    private static File oldRootDir() {
        return new File(Environment.getExternalStorageDirectory(), OLD_ROOT_DIR_NAME);
    }

    /** 旧下载目录（回退）：外部 filesDir/lx_downloads，不可用时内部 filesDir/lx_downloads。 */
    private static File legacyDir(Context context) {
        File base = context.getExternalFilesDir(null);
        if (base == null) base = context.getFilesDir();
        File dir = new File(base, DIR_NAME);
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private static File customDirFile(Context context) {
        String path = customDir(context);
        if (path.isEmpty() || !path.startsWith("/")) return null;
        return new File(path);
    }

    /** 目录是否可作下载目录：app 私有目录免权限，其余需所有文件访问权限；且能创建、可写。 */
    private static boolean isUsableDir(Context context, File candidate) {
        if (candidate == null) return false;
        if (!isAppPrivateDir(context, candidate) && !hasAllFilesAccess(context)) return false;
        if (!candidate.exists()) candidate.mkdirs();
        return candidate.isDirectory() && candidate.canWrite();
    }

    private static boolean isAppPrivateDir(Context context, File candidate) {
        String path = candidate.getAbsolutePath();
        File external = context.getExternalFilesDir(null);
        if (external != null && isUnder(path, external.getAbsolutePath())) return true;
        return isUnder(path, context.getFilesDir().getAbsolutePath());
    }

    private static boolean isUnder(String path, String base) {
        return path.equals(base) || path.startsWith(base + "/");
    }

    /**
     * 所有可能存有 downloads.json 的目录（新备份目录在前，按绝对路径去重）：
     * 天扬影视/备份数据（新索引家）&gt; 天扬影视/音乐 &gt; 旧自定义 &gt;
     * 旧根目录天扬影视音乐 &gt; 旧 app 目录。旧索引全合并，旧歌不丢。
     */
    private static List<File> knownDirs(Context context) {
        Map<String, File> dirs = new LinkedHashMap<>();
        File backup = backupDir(context);
        dirs.put(backup.getAbsolutePath(), backup);
        File music = dir(context);
        dirs.put(music.getAbsolutePath(), music);
        File custom = customDirFile(context);
        if (custom != null) dirs.put(custom.getAbsolutePath(), custom);
        File oldRoot = oldRootDir();
        dirs.put(oldRoot.getAbsolutePath(), oldRoot);
        File legacy = legacyDir(context);
        dirs.put(legacy.getAbsolutePath(), legacy);
        return new ArrayList<>(dirs.values());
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

    /** 本地歌曲可直放地址：绝对路径或 SAF 目录的 content://（LxPlayer 走 Uri 重载播）。 */
    public static String localSongPath(LxSong song) {
        if (song == null) return "";
        String mid = safe(song.songmid);
        if (mid.startsWith("/") || mid.startsWith("content://")) return mid;
        String hash = safe(song.hash);
        if (hash.startsWith("/") || hash.startsWith("content://")) return hash;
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
                    String target = item.uri != null && !item.uri.isEmpty() ? item.uri : item.path;
                    if (target != null && target.startsWith("content://")) {
                        try {
                            DocumentsContract.deleteDocument(
                                    context.getContentResolver(), Uri.parse(target));
                        } catch (Exception e) {
                            try {
                                context.getContentResolver().delete(Uri.parse(target), null, null);
                            } catch (Exception ignored) {
                            }
                        }
                    } else {
                        File f = item.file();
                        if (f != null && f.exists()) f.delete();
                    }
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
        // SAF 生效时先落应用目录临时文件，下载完再拷贝进选择目录（断点/失败不留残文件）
        final boolean saf = isSafActive(context);
        File dir = saf ? legacyDir(context) : dir(context);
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
                String fileName = saf ? uniqueSafFileName(context, song, quality, ext)
                        : uniqueFileName(dir, song, quality, ext);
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
                String savedPath = target.getAbsolutePath();
                String savedUri = "";
                long savedSize = target.length();
                if (saf) {
                    // 拷贝进 SAF 选择目录，索引 path/uri 记 content uri 供本地播放
                    Uri doc = safCreateOrReplaceIn(context,
                            safSubdir(context, MUSIC_DIR_NAME, true), fileName, mimeOfExt(ext));
                    try (InputStream in = new FileInputStream(target);
                         OutputStream out = context.getContentResolver().openOutputStream(doc, "wt")) {
                        if (out == null) throw new Exception("下载失败（写入选择目录失败）");
                        byte[] buffer = new byte[64 * 1024];
                        int n;
                        while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                        out.flush();
                    }
                    fileName = safDisplayName(context, doc, fileName);
                    savedUri = doc.toString();
                    savedPath = savedUri;
                    target.delete();
                }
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
                item.path = savedPath;
                item.uri = savedUri;
                item.size = savedSize;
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

    /**
     * 合并所有已知目录的 downloads.json（生效/自定义/默认根/旧目录），按 id 去重：
     * 文件存在的条目优先，其次 downloadTime 新的优先；结果按 downloadTime 倒序
     * （新下载在前，与旧行为一致）。旧目录条目 path 不变，照常可播/可删。
     * 生效目录尚无索引而合并结果非空时顺手落盘（索引迁移到新目录）。
     */
    private static List<Item> readIndex(Context context) {
        List<File> dirs = knownDirs(context);
        Map<String, Item> byId = new LinkedHashMap<>();
        List<Item> noId = new ArrayList<>();
        List<List<Item>> sources = new ArrayList<>();
        for (File dir : dirs) sources.add(parseIndexFile(new File(dir, INDEX_NAME), dirs));
        if (isSafActive(context)) sources.add(parseSafIndex(context, dirs));
        for (List<Item> source : sources) {
            for (Item item : source) {
                if (item.id == null || item.id.isEmpty()) {
                    noId.add(item);
                    continue;
                }
                Item old = byId.get(item.id);
                if (old == null
                        || (!old.exists() && item.exists())
                        || (old.exists() == item.exists() && item.downloadTime > old.downloadTime)) {
                    byId.put(item.id, item);
                }
            }
        }
        List<Item> items = new ArrayList<>(byId.values());
        items.addAll(noId);
        Collections.sort(items, (a, b) -> Long.compare(b.downloadTime, a.downloadTime));
        File effectiveIndex = new File(dirs.get(0), INDEX_NAME);
        if (!items.isEmpty() && !effectiveIndex.isFile()) writeIndexTo(dirs.get(0), items);
        if (!items.isEmpty() && isSafActive(context)) {
            Uri backup = safSubdir(context, BACKUP_DIR_NAME, false);
            if (backup == null || safFindChildIn(context, backup, INDEX_NAME) == null) {
                writeSafIndex(context, items);
            }
        }
        return items;
    }

    /** 解析单个 downloads.json；路径失效时按文件名在各已知目录重定位。读不到返回空表。 */
    private static List<Item> parseIndexFile(File index, List<File> dirs) {
        List<Item> items = new ArrayList<>();
        if (!index.isFile()) return items;
        try (InputStream in = new FileInputStream(index)) {
            byte[] buf = new byte[(int) index.length()];
            int off = 0;
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n < 0) break;
                off += n;
            }
            return parseIndexJson(new String(buf, 0, off, StandardCharsets.UTF_8), dirs);
        } catch (Exception ignored) {
            return items;
        }
    }

    /** 解析 SAF downloads.json：备份数据子夹（新）+ 选择目录根（旧）两份合并。 */
    private static List<Item> parseSafIndex(Context context, List<File> dirs) {
        List<Item> all = new ArrayList<>();
        Uri backup = safSubdir(context, BACKUP_DIR_NAME, false);
        if (backup != null) all.addAll(parseSafIndexDoc(context,
                safFindChildIn(context, backup, INDEX_NAME), dirs));
        all.addAll(parseSafIndexDoc(context, safFindChild(context, INDEX_NAME), dirs));
        return all;
    }

    private static List<Item> parseSafIndexDoc(Context context, Uri doc, List<File> dirs) {
        if (doc == null) return new ArrayList<>();
        try (InputStream in = context.getContentResolver().openInputStream(doc)) {
            if (in == null) return new ArrayList<>();
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
            return parseIndexJson(new String(out.toByteArray(), StandardCharsets.UTF_8), dirs);
        } catch (Exception ignored) {
            return new ArrayList<>();
        }
    }

    private static List<Item> parseIndexJson(String json, List<File> dirs) {
        List<Item> items = new ArrayList<>();
        try {
            JsonElement el = JsonParser.parseString(json);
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
                item.uri = str(o, "uri");
                if (item.uri.isEmpty() && item.path.startsWith("content://")) item.uri = item.path;
                // 路径失效（换机/目录变化）时按文件名在各已知目录重定位（SAF 条目不重定位）
                if (!item.exists() && !item.fileName.isEmpty()
                        && !item.path.startsWith("content://")) {
                    for (File dir : dirs) {
                        File relocated = new File(dir, item.fileName);
                        if (relocated.isFile()) {
                            item.path = relocated.getAbsolutePath();
                            item.existsCache = null; // 路径已重定位，作废 exists 缓存
                            break;
                        }
                    }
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

    /**
     * 写索引：生效目录必写；其它已知目录若已有索引则尽力同步同一份，
     * 避免删除/更新后旧索引里的条目在权限恢复时复活（写不了静默跳过）。
     */
    private static void writeIndex(Context context, List<Item> items) {
        List<File> dirs = knownDirs(context);
        writeIndexTo(dirs.get(0), items);
        for (int i = 1; i < dirs.size(); i++) {
            if (new File(dirs.get(i), INDEX_NAME).isFile()) writeIndexTo(dirs.get(i), items);
        }
        if (isSafActive(context)) writeSafIndex(context, items);
    }

    /**
     * 索引写进 SAF「备份数据」子夹 downloads.json（失败静默，文件目录索引兜底）；
     * 选择目录根若有旧索引同步同一份，防删除后旧条目复活。
     */
    private static void writeSafIndex(Context context, List<Item> items) {
        try {
            writeSafIndexTo(context, safSubdir(context, BACKUP_DIR_NAME, true), items);
            if (safFindChild(context, INDEX_NAME) != null) {
                writeSafIndexTo(context, safRootDoc(context), items);
            }
        } catch (Exception ignored) {
        }
    }

    private static void writeSafIndexTo(Context context, Uri parent, List<Item> items)
            throws Exception {
        Uri doc = safCreateOrReplaceIn(context, parent, INDEX_NAME, "application/json");
        try (OutputStream out = context.getContentResolver().openOutputStream(doc, "wt")) {
            if (out == null) return;
            out.write(indexJson(items).getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
    }

    private static String indexJson(List<Item> items) {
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
            o.addProperty("uri", item.uri == null ? "" : item.uri);
            o.addProperty("size", item.size);
            o.addProperty("duration", item.duration);
            o.addProperty("downloadTime", item.downloadTime);
            arr.add(o);
        }
        return arr.toString();
    }

    private static void writeIndexTo(File dir, List<Item> items) {
        String json = indexJson(items);
        if (!dir.exists()) dir.mkdirs();
        File index = new File(dir, INDEX_NAME);
        File tmp = new File(dir, INDEX_NAME + ".tmp");
        try (OutputStream out = new FileOutputStream(tmp)) {
            out.write(json.getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (Exception e) {
            return;
        }
        if (!tmp.renameTo(index)) {
            try (OutputStream out = new FileOutputStream(index)) {
                out.write(json.getBytes(StandardCharsets.UTF_8));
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

    private static String uniqueSafFileName(Context context, LxSong song, String quality, String ext) {
        String base = sanitize(safe(song.singer).isEmpty()
                ? safe(song.name) : song.singer + " - " + song.name);
        if (base.isEmpty()) base = "lx_song";
        String name = base + " [" + quality + "]" + ext;
        int suffix = 1;
        Uri musicDir = safSubdir(context, MUSIC_DIR_NAME, false);
        while (musicDir != null && safFindChildIn(context, musicDir, name) != null) {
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
