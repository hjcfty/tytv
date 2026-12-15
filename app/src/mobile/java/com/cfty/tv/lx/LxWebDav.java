package com.cfty.tv.lx;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.SSLException;

import okhttp3.Credentials;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 落雪 WebDAV 云同步（默认坚果云）：把 LxStore.exportSyncBackup() 的全量备份 JSON
 * 上传/下载到云端固定文件 tytv-lx-backup.json，下载后走 LxStore.importBackup()。
 *
 * 配置（服务器地址/账号/应用密码/自动同步开关/上次同步基线）单独存
 * filesDir/lx/webdav.json。本地全量备份含账号密码（changes34 老楚定版，
 * 换机导入即恢复）；云端同步文件不含——新机须先填账号才能拉云端，
 * 带密码无用，还可能把本机新密码冲回旧的。
 * 密码为应用私有目录明文存储（与多数 WebDAV 客户端一致），请用坚果云
 * 「第三方应用密码」而非登录密码。
 *
 * 同步策略 sync()：先 PROPFIND（不支持时退 HEAD）取云端 Last-Modified，
 * 与上次同步基线（云端时间 + 本地数据 mtime）比对——
 * 只有本地变了→上传；只有云端变了→下载导入；两边都变了→onConflict 回调，
 * 由 UI 提示用户选 upload()（以本地为准）或 download()（以云端为准）；
 * 首次同步无基线时，云端比本地新→onConflict，本地不旧于云端→上传，
 * 云端无文件→直接上传。upload()/download() 为强制方向，不做比对。
 *
 * 自动同步（changes33）：启动时 syncIfAuto 拉取比对；本地数据（歌单/收藏/
 * 音源/设置全量）一有变更，经 LxStore 变更监听延时合并后自动 sync()
 * 上传（冲突静默等手动处理）。同步内容即 exportSyncBackup 全量，不含下载的
 * 歌曲文件本身，也不含本机 WebDAV 账号密码。
 *
 * 全部网络操作在单线程后台队列串行执行（多次调用排队，不并发打架），
 * Callback 统一切回主线程回调，回调里可直接更新 UI；本类自身不碰任何 UI。
 * 错误信息均为中文，可直接 Toast/弹窗展示。
 */
public class LxWebDav {

    /** 坚果云 WebDAV 默认地址。 */
    public static final String DEFAULT_URL = "https://dav.jianguoyun.com/dav/";
    /** 云端备份文件名（固定，位于配置的 WebDAV 目录下）。 */
    public static final String BACKUP_FILE_NAME = "tytv-lx-backup.json";
    /** 本机配置文件名（LxStore 目录下；账号进本地全量备份，不进云端同步文件）。 */
    public static final String CONFIG_FILE = "webdav.json";

    /** 时间比对容差：服务器 Last-Modified 只有秒级精度，2 秒内视为同一时刻。 */
    private static final long TIME_TOLERANCE_MS = 2000;

    public interface Callback {
        /** 成功，message 为中文说明（如「已上传到云端」），可直接展示。 */
        void onSuccess(String message);

        /** 失败，message 为中文原因，可直接展示。 */
        void onError(String message);

        /**
         * 云端与本地都有更新（或首次同步云端较新），需要用户抉择：
         * 选本地调 upload()，选云端调 download()。默认实现转 onError 提示，
         * 不关心冲突的调用方可以不覆写。
         */
        default void onConflict(long cloudModified, long localModified) {
            onError("云端备份与本地数据都有更新，请选择以哪边为准");
        }
    }

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "lx-webdav");
        thread.setDaemon(true);
        return thread;
    });
    private static final Object CONFIG_LOCK = new Object();
    private static final MediaType JSON_TYPE = MediaType.parse("application/json; charset=utf-8");
    private static final MediaType XML_TYPE = MediaType.parse("application/xml; charset=utf-8");
    private static final Pattern LAST_MODIFIED_PATTERN = Pattern.compile(
            "<[^>]*getlastmodified[^>]*>([^<]+)</[^>]*getlastmodified\\s*>",
            Pattern.CASE_INSENSITIVE);

    /** 本地变更后延时多久自动上传：合并连续操作（连点收藏/改设置只传一次）。 */
    private static final long AUTO_UPLOAD_DELAY_MS = 8000;
    /** 连续变更最长等待：再怎么连改，60 秒内必传一次，不无限推迟。 */
    private static final long AUTO_UPLOAD_MAX_WAIT_MS = 60000;

    private final LxStore store;
    private final Runnable autoUploadTask = () -> {
        autoUploadFirstAt = 0;
        syncIfAuto(null);
    };
    private long autoUploadFirstAt;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final OkHttpClient http = new OkHttpClient.Builder()
            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .writeTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .build();

    public LxWebDav(Context context) {
        this.store = new LxStore(context);
    }

    public LxWebDav(LxStore store) {
        this.store = store;
        // 本地全量数据一变就排延时自动上传（开关关/未配置时排了也白排，
        // 到点 syncIfAuto 自行返回；瞬态落盘已在 LxStore 侧过滤）。
        LxStore.setDataChangeListener(this::scheduleAutoUpload);
    }

    /**
     * 本地变更延时合并上传：每次变更把计时推到 8 秒后，连续操作只传一次；
     * 但从第一次变更起最长等 60 秒，防一直改一直不传。静默执行，
     * 冲突/失败不打扰（下次启动或手动同步再处理）。
     */
    private void scheduleAutoUpload() {
        mainHandler.post(() -> {
            long now = System.currentTimeMillis();
            if (autoUploadFirstAt == 0) autoUploadFirstAt = now;
            mainHandler.removeCallbacks(autoUploadTask);
            long delay = AUTO_UPLOAD_DELAY_MS;
            long waited = now - autoUploadFirstAt;
            if (waited + delay > AUTO_UPLOAD_MAX_WAIT_MS) {
                delay = Math.max(0, AUTO_UPLOAD_MAX_WAIT_MS - waited);
            }
            mainHandler.postDelayed(autoUploadTask, delay);
        });
    }

    // ---------- 配置 ----------

    private JsonObject loadConfig() {
        synchronized (CONFIG_LOCK) {
            try {
                JsonElement el = JsonParser.parseString(store.read(CONFIG_FILE, "{}"));
                return el.isJsonObject() ? el.getAsJsonObject() : new JsonObject();
            } catch (Exception e) {
                return new JsonObject();
            }
        }
    }

    private boolean saveConfig(JsonObject config) {
        synchronized (CONFIG_LOCK) {
            return store.write(CONFIG_FILE, config.toString());
        }
    }

    private String configString(String key, String def) {
        JsonObject config = loadConfig();
        try {
            if (config.has(key) && !config.get(key).isJsonNull()) {
                String value = config.get(key).getAsString();
                if (value != null && !value.trim().isEmpty()) return value;
            }
        } catch (Exception ignored) {
        }
        return def;
    }

    private long configLong(String key) {
        JsonObject config = loadConfig();
        try {
            if (config.has(key) && !config.get(key).isJsonNull()) return config.get(key).getAsLong();
        } catch (Exception ignored) {
        }
        return 0;
    }

    private void putConfig(String key, String value) {
        synchronized (CONFIG_LOCK) {
            JsonObject config = loadConfig();
            if (value == null) config.remove(key);
            else config.addProperty(key, value);
            saveConfig(config);
        }
    }

    /** WebDAV 目录地址，未设置返回坚果云默认地址。 */
    public String getUrl() {
        return configString("url", DEFAULT_URL);
    }

    public void setUrl(String url) {
        putConfig("url", url == null ? null : url.trim());
    }

    public String getUsername() {
        return configString("username", "");
    }

    public void setUsername(String username) {
        putConfig("username", username == null ? null : username.trim());
    }

    /** 应用密码（坚果云第三方应用密码），未设置返回空串。 */
    public String getPassword() {
        return configString("password", "");
    }

    public void setPassword(String password) {
        putConfig("password", password);
    }

    /** 一次保存地址+账号+密码（设置页保存按钮用），空地址回退默认坚果云。 */
    public void saveAccount(String url, String username, String password) {
        synchronized (CONFIG_LOCK) {
            JsonObject config = loadConfig();
            config.addProperty("url",
                    url == null || url.trim().isEmpty() ? DEFAULT_URL : url.trim());
            config.addProperty("username", username == null ? "" : username.trim());
            config.addProperty("password", password == null ? "" : password);
            saveConfig(config);
        }
    }

    /** 账号密码是否已填（地址有默认值，不在此判断）。 */
    public boolean isConfigured() {
        return !getUsername().isEmpty() && !getPassword().isEmpty();
    }

    public boolean isAutoSync() {
        JsonObject config = loadConfig();
        try {
            return config.has("autoSync") && config.get("autoSync").getAsBoolean();
        } catch (Exception e) {
            return false;
        }
    }

    public void setAutoSync(boolean autoSync) {
        synchronized (CONFIG_LOCK) {
            JsonObject config = loadConfig();
            config.addProperty("autoSync", autoSync);
            saveConfig(config);
        }
    }

    /** 上次成功同步（上传/下载）的本机时间毫秒，从未同步返回 0，供 UI 展示。 */
    public long getLastSyncAt() {
        return configLong("lastSyncAt");
    }

    /** 上次同步时云端备份的 Last-Modified 毫秒，从未同步返回 0。 */
    public long getLastCloudModified() {
        return configLong("lastCloudModified");
    }

    // ---------- 对外操作（异步，主线程回调） ----------

    /** 测试连接：PROPFIND 配置的目录，验证地址与账号密码。 */
    public void testConnection(Callback callback) {
        run(callback, config -> {
            try (Response resp = execute(propfindRequest(directoryUrl(config), config))) {
                if (resp.isSuccessful() || resp.code() == 207) {
                    return "连接成功，账号验证通过";
                }
                throw new DavException(httpError(resp.code(), "连接"));
            }
        });
    }

    /** 强制上传：本地全量备份覆盖云端文件。 */
    public void upload(Callback callback) {
        run(callback, config -> {
            doUpload(config);
            return "已上传到云端";
        });
    }

    /** 强制下载：云端备份覆盖本地（导入后调用方应刷新歌单/音源/主题等界面状态）。 */
    public void download(Callback callback) {
        run(callback, config -> {
            doDownload(config);
            return "已从云端恢复备份";
        });
    }

    /** 智能同步：按云端/本地修改时间决定上传、下载、已是最新或冲突回调。 */
    public void sync(Callback callback) {
        run(callback, config -> {
            long cloudModified = cloudModified(config);
            long localModified = store.lastModified();
            if (cloudModified < 0) {
                // 云端尚无备份文件
                doUpload(config);
                return "云端尚无备份，已上传本地数据";
            }
            long baseCloud = configLong("lastCloudModified");
            long baseLocal = configLong("lastLocalModified");
            if (baseCloud <= 0) {
                // 首次同步、无基线：云端明显较新时不擅自覆盖本地，交用户抉择
                if (cloudModified > localModified + TIME_TOLERANCE_MS) {
                    throw new ConflictException(cloudModified, localModified);
                }
                doUpload(config);
                return "已上传到云端";
            }
            boolean cloudChanged = cloudModified > baseCloud + TIME_TOLERANCE_MS;
            boolean localChanged = localModified > baseLocal + TIME_TOLERANCE_MS;
            if (cloudChanged && localChanged) {
                throw new ConflictException(cloudModified, localModified);
            }
            if (cloudChanged) {
                doDownload(config);
                return "云端有更新，已同步到本地";
            }
            if (localChanged) {
                doUpload(config);
                return "本地有更新，已上传到云端";
            }
            return "已是最新，无需同步";
        });
    }

    /**
     * 自动同步入口（进落雪/数据变更后调用）：开关关或未配置账号时直接返回 false 不做事；
     * 否则执行 sync() 并返回 true。callback 可为 null（静默同步，冲突时也不打扰用户，
     * 等下次手动同步再处理）。
     */
    public boolean syncIfAuto(Callback callback) {
        if (!isAutoSync() || !isConfigured()) return false;
        sync(callback);
        return true;
    }

    // ---------- 同步实现（后台线程） ----------

    private interface Task {
        String run(JsonObject config) throws Exception;
    }

    private static class DavException extends Exception {
        DavException(String message) {
            super(message);
        }
    }

    private static class ConflictException extends Exception {
        final long cloudModified;
        final long localModified;

        ConflictException(long cloudModified, long localModified) {
            this.cloudModified = cloudModified;
            this.localModified = localModified;
        }
    }

    private void run(Callback callback, Task task) {
        EXECUTOR.execute(() -> {
            try {
                JsonObject config = loadConfig();
                String url = configString("url", DEFAULT_URL);
                if (!url.startsWith("http://") && !url.startsWith("https://")) {
                    throw new DavException("WebDAV 地址不正确，请填写以 https:// 开头的完整地址");
                }
                if (configString("username", "").isEmpty()
                        || configString("password", "").isEmpty()) {
                    throw new DavException("请先填写 WebDAV 账号和应用密码");
                }
                String message = task.run(config);
                postSuccess(callback, message);
            } catch (ConflictException e) {
                postConflict(callback, e.cloudModified, e.localModified);
            } catch (DavException e) {
                postError(callback, e.getMessage());
            } catch (UnknownHostException e) {
                postError(callback, "网络连接失败，请检查网络后重试");
            } catch (SocketTimeoutException e) {
                postError(callback, "连接服务器超时，请稍后重试");
            } catch (SSLException e) {
                postError(callback, "安全连接失败，请检查服务器地址是否为 https");
            } catch (IOException e) {
                postError(callback, "网络请求失败：" + safeMessage(e));
            } catch (Exception e) {
                postError(callback, "同步失败：" + safeMessage(e));
            }
        });
    }

    private void doUpload(JsonObject config) throws Exception {
        long localModified = store.lastModified();
        String backup = store.exportSyncBackup();
        Request request = requestBuilder(fileUrl(config), config)
                .put(RequestBody.create(backup, JSON_TYPE))
                .build();
        long cloudModified;
        try (Response resp = execute(request)) {
            if (!resp.isSuccessful()) throw new DavException(httpError(resp.code(), "上传"));
            cloudModified = parseHttpDate(resp.header("Date"));
        }
        // 以服务器实际记录的修改时间为基线；取不到才退回响应 Date / 本机时间
        long actual = -1;
        try {
            actual = cloudModified(config);
        } catch (Exception ignored) {
        }
        if (actual > 0) cloudModified = actual;
        if (cloudModified <= 0) cloudModified = System.currentTimeMillis();
        recordSyncBaseline(cloudModified, localModified);
    }

    private void doDownload(JsonObject config) throws Exception {
        Request request = requestBuilder(fileUrl(config), config).get().build();
        String backup;
        long cloudModified;
        try (Response resp = execute(request)) {
            if (resp.code() == 404) throw new DavException("云端尚无备份文件，请先上传一次");
            if (!resp.isSuccessful()) throw new DavException(httpError(resp.code(), "下载"));
            ResponseBody body = resp.body();
            backup = body == null ? "" : body.string();
            cloudModified = parseHttpDate(resp.header("Last-Modified"));
        }
        if (backup.trim().isEmpty()) throw new DavException("云端备份文件为空，未覆盖本地数据");
        // 云端下载导入不算本地变更：抑制变更通知，免得刚下载完又触发自动上传
        boolean imported;
        LxStore.beginSuppressDataChange();
        try {
            imported = store.importBackup(backup);
        } finally {
            LxStore.endSuppressDataChange();
        }
        if (!imported) {
            throw new DavException("云端备份格式不正确，未覆盖本地数据");
        }
        if (cloudModified <= 0) {
            try {
                cloudModified = cloudModified(config);
            } catch (Exception ignored) {
            }
        }
        if (cloudModified <= 0) cloudModified = System.currentTimeMillis();
        // 导入刚写过本地文件，以导入后的本地 mtime 为基线，避免下次误判本地有更新
        recordSyncBaseline(cloudModified, store.lastModified());
    }

    /**
     * 云端备份文件的 Last-Modified 毫秒；云端无此文件返回 -1，
     * 服务器不给时间返回 0。PROPFIND 优先，405/501 时退 HEAD。
     */
    private long cloudModified(JsonObject config) throws Exception {
        try (Response resp = execute(propfindRequest(fileUrl(config), config))) {
            if (resp.code() == 404) return -1;
            if (resp.isSuccessful() || resp.code() == 207) {
                ResponseBody body = resp.body();
                String xml = body == null ? "" : body.string();
                Matcher matcher = LAST_MODIFIED_PATTERN.matcher(xml);
                if (matcher.find()) {
                    long time = parseHttpDate(matcher.group(1).trim());
                    if (time > 0) return time;
                }
                return parseHttpDate(resp.header("Last-Modified"));
            }
            if (resp.code() != 405 && resp.code() != 501) {
                throw new DavException(httpError(resp.code(), "查询云端备份"));
            }
        }
        Request head = requestBuilder(fileUrl(config), config).head().build();
        try (Response resp = execute(head)) {
            if (resp.code() == 404) return -1;
            if (!resp.isSuccessful()) throw new DavException(httpError(resp.code(), "查询云端备份"));
            return parseHttpDate(resp.header("Last-Modified"));
        }
    }

    private void recordSyncBaseline(long cloudModified, long localModified) {
        synchronized (CONFIG_LOCK) {
            JsonObject config = loadConfig();
            config.addProperty("lastSyncAt", System.currentTimeMillis());
            config.addProperty("lastCloudModified", cloudModified);
            config.addProperty("lastLocalModified", localModified);
            saveConfig(config);
        }
    }

    // ---------- 请求拼装 ----------

    /** 配置地址规范化为目录 URL（以 / 结尾）；若用户直接填了 .json 文件地址，取其目录。 */
    private String directoryUrl(JsonObject config) {
        String url = configString("url", DEFAULT_URL).trim();
        if (url.toLowerCase(Locale.ROOT).endsWith(".json")) {
            int slash = url.lastIndexOf('/');
            if (slash > 0) url = url.substring(0, slash + 1);
        }
        if (!url.endsWith("/")) url += "/";
        return url;
    }

    /** 云端备份文件完整 URL；配置本身就是 .json 地址时原样使用。 */
    private String fileUrl(JsonObject config) {
        String url = configString("url", DEFAULT_URL).trim();
        if (url.toLowerCase(Locale.ROOT).endsWith(".json")) return url;
        return directoryUrl(config) + BACKUP_FILE_NAME;
    }

    private Request.Builder requestBuilder(String url, JsonObject config) {
        String credential = Credentials.basic(
                configString("username", ""), configString("password", ""));
        return new Request.Builder()
                .url(url)
                .header("Authorization", credential)
                .header("User-Agent", "tytv-lx-webdav");
    }

    private Request propfindRequest(String url, JsonObject config) {
        String xml = "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                + "<propfind xmlns=\"DAV:\"><prop><getlastmodified/></prop></propfind>";
        return requestBuilder(url, config)
                .header("Depth", "0")
                .method("PROPFIND", RequestBody.create(xml, XML_TYPE))
                .build();
    }

    private Response execute(Request request) throws IOException {
        return http.newCall(request).execute();
    }

    // ---------- 工具 ----------

    private static String httpError(int code, String action) {
        switch (code) {
            case 401:
                return action + "失败：账号或应用密码不正确（坚果云请用第三方应用密码）";
            case 403:
                return action + "失败：没有访问权限，请检查账号权限与目录地址";
            case 404:
                return action + "失败：服务器上找不到该目录，请检查 WebDAV 地址";
            case 405:
            case 501:
                return action + "失败：该服务器不支持 WebDAV";
            case 507:
                return action + "失败：云端空间不足";
            default:
                if (code >= 500) return action + "失败：服务器错误（" + code + "），请稍后重试";
                return action + "失败：服务器返回 " + code;
        }
    }

    /** 解析 RFC 1123（HTTP 头）与 ISO 8601（部分服务器 PROPFIND）两种时间格式，失败返回 0。 */
    static long parseHttpDate(String text) {
        if (text == null || text.trim().isEmpty()) return 0;
        String value = text.trim();
        String[] patterns = {
                "EEE, dd MMM yyyy HH:mm:ss zzz",
                "EEEE, dd-MMM-yy HH:mm:ss zzz",
                "EEE MMM d HH:mm:ss yyyy",
                "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
                "yyyy-MM-dd'T'HH:mm:ss'Z'",
                "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
                "yyyy-MM-dd'T'HH:mm:ssXXX",
        };
        for (String pattern : patterns) {
            try {
                SimpleDateFormat format = new SimpleDateFormat(pattern, Locale.US);
                format.setTimeZone(TimeZone.getTimeZone("GMT"));
                Date date = format.parse(value);
                if (date != null) return date.getTime();
            } catch (ParseException ignored) {
            }
        }
        return 0;
    }

    private static String safeMessage(Exception e) {
        String message = e.getMessage();
        return message == null || message.trim().isEmpty()
                ? e.getClass().getSimpleName() : message;
    }

    private void postSuccess(Callback callback, String message) {
        if (callback == null) return;
        mainHandler.post(() -> callback.onSuccess(message));
    }

    private void postError(Callback callback, String message) {
        if (callback == null) return;
        mainHandler.post(() -> callback.onError(message));
    }

    private void postConflict(Callback callback, long cloudModified, long localModified) {
        if (callback == null) return;
        mainHandler.post(() -> callback.onConflict(cloudModified, localModified));
    }
}
