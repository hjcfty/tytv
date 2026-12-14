package com.cfty.tv.lx;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;

import androidx.core.app.NotificationCompat;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 落雪前台播放服务：通知栏控制 + MediaSession（耳机线控/锁屏/系统媒体控件）。
 * 壳子 app 已依赖 androidx.media 1.8.0（app/build.gradle implementation libs.media），
 * 故用 MediaSessionCompat + NotificationCompat.MediaStyle。
 *
 * Manifest 需求（由集成方添加）：
 *   <service android:name="com.cfty.tv.lx.LxPlayService"
 *       android:exported="false"
 *       android:foregroundServiceType="mediaPlayback"
 *       android:stopWithTask="false" />
 * 权限 FOREGROUND_SERVICE / FOREGROUND_SERVICE_MEDIA_PLAYBACK / POST_NOTIFICATIONS
 * 壳子主 Manifest 已声明，无需重复添加。
 *
 * 设置生效（settings.json 现读）：player.isShowNotificationImage 关则通知与
 * MediaSession 都不带封面、也不下载封面；player.isShowBluetoothLyric 开则
 * MediaSession metadata 标题推当前歌词行（歌手位显示「歌名 - 歌手」），
 * 车机/蓝牙设备据此显示歌词；player.isShowBluetoothFullLyric 开则在此基础上
 * 把完整 LRC 文本塞进 metadata 的 DISPLAY_DESCRIPTION 与自定义键
 * com.cfty.tv.lx.LYRIC（需设备支持，官方同为把整段歌词交给播放器 metadata）。
 * 通知栏标题始终是歌名，不随蓝牙歌词变。
 */
public class LxPlayService extends Service implements LxPlayer.Listener {

    public static final String ACTION_PLAY_PAUSE = "com.cfty.tv.lx.action.PLAY_PAUSE";
    public static final String ACTION_NEXT = "com.cfty.tv.lx.action.NEXT";
    public static final String ACTION_PREV = "com.cfty.tv.lx.action.PREV";
    public static final String ACTION_STOP = "com.cfty.tv.lx.action.STOP";
    public static final String ACTION_UPDATE = "com.cfty.tv.lx.action.UPDATE";

    private static final String CHANNEL_ID = "lx_playback";
    private static final int NOTIFICATION_ID = 0x4C58; // "LX"

    /** 完整蓝牙歌词在 MediaSession metadata 中的自定义键（值为整段 LRC 文本）。 */
    public static final String METADATA_KEY_LYRIC = "com.cfty.tv.lx.LYRIC";

    private LxPlayer player;
    private LxStore store;
    private MediaSessionCompat session;
    private volatile boolean destroyed;
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "lx-cover");
        t.setDaemon(true);
        return t;
    });
    private Bitmap cover;
    private String coverUrl;
    private String coverLoadingUrl;

    // 蓝牙歌词：当前曲歌词行 + 原始 LRC + 当前行，每秒轮询播放位置推进
    private final ExecutorService lyricIo = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "lx-bt-lyric");
        t.setDaemon(true);
        return t;
    });
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private List<LxPlayActivity.LyricLine> lyricLines = new ArrayList<>();
    private String lyricRawText = "";
    private String lyricSongKey = "";
    private String lyricLoadingKey = "";
    private String currentLyricLine = "";
    private final Runnable lyricPoll = new Runnable() {
        @Override
        public void run() {
            if (destroyed) return;
            pollBluetoothLyric();
            mainHandler.postDelayed(this, 1000);
        }
    };

    /** 启动前台服务（播放开始时由 LxPlayer 调用；重复启动只刷新通知）。 */
    public static void start(Context context) {
        Intent intent = new Intent(context, LxPlayService.class).setAction(ACTION_UPDATE);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (Exception ignored) {
            // 后台启动前台服务被系统拒绝时静默：播放本身不受影响，只是没有通知栏。
        }
    }

    public static void stop(Context context) {
        try {
            context.stopService(new Intent(context, LxPlayService.class));
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        player = LxPlayer.get(this);
        store = new LxStore(this);
        createChannel();
        session = new MediaSessionCompat(this, "LxPlayService");
        session.setCallback(new MediaSessionCompat.Callback() {
            @Override public void onPlay() { player.play(); }
            @Override public void onPause() { player.pause(); }
            @Override public void onSkipToNext() { player.next(); }
            @Override public void onSkipToPrevious() { player.prev(); }
            @Override public void onSeekTo(long pos) { player.seekTo((int) pos); }
            @Override public void onStop() { player.stop(); }
        });
        session.setActive(true);
        player.addListener(this);
        // 必须尽快 startForeground，否则系统杀服务并抛 ForegroundServiceDidNotStartInTimeException。
        startForegroundCompat(buildNotification());
        updateSession();
        loadBluetoothLyric(player.currentSong());
        mainHandler.postDelayed(lyricPoll, 1000);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (action != null) {
            switch (action) {
                case ACTION_PLAY_PAUSE: player.toggle(); break;
                case ACTION_NEXT: player.next(); break;
                case ACTION_PREV: player.prev(); break;
                case ACTION_STOP:
                    player.stop(); // 内部会 stop 本服务
                    break;
                default:
                    break;
            }
        }
        if (!ACTION_STOP.equals(action)) {
            startForegroundCompat(buildNotification());
            updateSession();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        mainHandler.removeCallbacks(lyricPoll);
        // 销毁时存一次播放进度兜底（player.isSavePlayTime 开时才真正写）
        if (player != null) player.savePlayProgress();
        if (player != null) player.removeListener(this);
        if (session != null) {
            session.setActive(false);
            session.release();
            session = null;
        }
        io.shutdownNow();
        lyricIo.shutdownNow();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ---------- LxPlayer.Listener ----------

    @Override
    public void onSongChanged(LxSong song, int index) {
        loadCover(song);
        loadBluetoothLyric(song);
        refresh();
    }

    @Override
    public void onPlayState(boolean playing) {
        refresh();
    }

    @Override
    public void onError(String message) {
        refresh();
    }

    @Override
    public void onCompletion(LxSong song) {
        // 切歌会触发 onSongChanged；顺序模式队尾停止时靠 onPlayState 刷新。
    }

    private void refresh() {
        if (destroyed) return;
        // 通知封面开关刚打开而封面还没下：补下（loadCover 内部有开关与防重入守卫）
        if (cover == null && player != null) loadCover(player.currentSong());
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (manager != null) manager.notify(NOTIFICATION_ID, buildNotification());
        updateSession();
    }

    private boolean settingBoolean(String key, boolean def) {
        try {
            return store != null && store.getSettingBoolean(key, def);
        } catch (Exception e) {
            return def;
        }
    }

    private boolean showNotificationImage() {
        return settingBoolean("player.isShowNotificationImage", true);
    }

    private boolean showBluetoothLyric() {
        return settingBoolean("player.isShowBluetoothLyric", false)
                || settingBoolean("player.isShowBluetoothFullLyric", false);
    }

    // ---------- 通知 ----------

    private void createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (manager == null || manager.getNotificationChannel(CHANNEL_ID) != null) return;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "落雪音乐播放", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("落雪音乐播放控制");
        channel.setShowBadge(false);
        manager.createNotificationChannel(channel);
    }

    private void startForegroundCompat(Notification notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private Notification buildNotification() {
        LxSong song = player == null ? null : player.currentSong();
        boolean playing = player != null && player.isPlaying();
        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_headset)
                .setContentTitle(song == null || song.name == null ? "落雪音乐" : song.name)
                .setContentText(song == null || song.singer == null ? "" : song.singer)
                .setSubText(song == null || song.albumName == null ? null : song.albumName)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setOngoing(playing)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setContentIntent(contentIntent())
                .setDeleteIntent(actionIntent(ACTION_STOP, 4))
                .addAction(android.R.drawable.ic_media_previous, "上一首", actionIntent(ACTION_PREV, 1))
                .addAction(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                        playing ? "暂停" : "播放", actionIntent(ACTION_PLAY_PAUSE, 2))
                .addAction(android.R.drawable.ic_media_next, "下一首", actionIntent(ACTION_NEXT, 3))
                .setStyle(new androidx.media.app.NotificationCompat.MediaStyle()
                        .setMediaSession(session == null ? null : session.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2));
        if (cover != null && showNotificationImage()) builder.setLargeIcon(cover);
        return builder.build();
    }

    private PendingIntent actionIntent(String action, int requestCode) {
        Intent intent = new Intent(this, LxPlayService.class).setAction(action);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getService(this, requestCode, intent, flags);
    }

    /** 点通知回落雪界面；LxActivity 不存在（未集成界面层）时回应用启动页。 */
    private PendingIntent contentIntent() {
        Intent intent;
        try {
            Class<?> activity = Class.forName("com.cfty.tv.lx.LxActivity");
            intent = new Intent(this, activity);
        } catch (ClassNotFoundException e) {
            intent = getPackageManager().getLaunchIntentForPackage(getPackageName());
            if (intent == null) intent = new Intent();
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getActivity(this, 0, intent, flags);
    }

    // ---------- MediaSession 状态 ----------

    private void updateSession() {
        if (session == null || player == null || destroyed) return;
        LxSong song = player.currentSong();
        String name = song == null || song.name == null ? "落雪音乐" : song.name;
        String singer = song == null || song.singer == null ? "" : song.singer;
        boolean bluetoothLyric = showBluetoothLyric();
        boolean bluetoothFullLyric = settingBoolean("player.isShowBluetoothFullLyric", false);
        // 蓝牙歌词：标题推当前歌词行（无当前行时回退歌名），歌手位拼「歌名 - 歌手」防丢歌曲信息
        String title = bluetoothLyric && currentLyricLine != null && !currentLyricLine.isEmpty()
                ? currentLyricLine : name;
        String artist = bluetoothLyric && !singer.isEmpty() ? name + " - " + singer : singer;
        MediaMetadataCompat.Builder metadata = new MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
                .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, title)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, artist)
                .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, artist)
                .putString(MediaMetadataCompat.METADATA_KEY_ALBUM,
                        song == null || song.albumName == null ? "" : song.albumName)
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, player.getDuration());
        if (bluetoothFullLyric && lyricRawText != null && !lyricRawText.isEmpty()
                && song != null && LxStore.songId(song).equals(lyricSongKey)) {
            // 完整蓝牙歌词：整段 LRC 交给 metadata（设备支持才显示，官方同理）
            metadata.putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_DESCRIPTION, lyricRawText);
            metadata.putText(METADATA_KEY_LYRIC, lyricRawText);
        }
        if (cover != null && showNotificationImage()) {
            metadata.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, cover);
        }
        session.setMetadata(metadata.build());

        long actions = PlaybackStateCompat.ACTION_PLAY
                | PlaybackStateCompat.ACTION_PAUSE
                | PlaybackStateCompat.ACTION_PLAY_PAUSE
                | PlaybackStateCompat.ACTION_SKIP_TO_NEXT
                | PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
                | PlaybackStateCompat.ACTION_SEEK_TO
                | PlaybackStateCompat.ACTION_STOP;
        session.setPlaybackState(new PlaybackStateCompat.Builder()
                .setActions(actions)
                .setState(player.isPlaying()
                                ? PlaybackStateCompat.STATE_PLAYING
                                : PlaybackStateCompat.STATE_PAUSED,
                        player.getPosition(), player.isPlaying() ? 1f : 0f)
                .build());
    }

    /** 封面图异步加载；player.isShowNotificationImage 关时不下载并清掉已有封面。失败静默无图。 */
    private void loadCover(LxSong song) {
        if (!showNotificationImage()) {
            cover = null;
            coverUrl = null;
            return;
        }
        String url = song == null ? null : song.img;
        if (url == null || url.isEmpty()) {
            cover = null;
            coverUrl = null;
            return;
        }
        if (url.equals(coverUrl) && cover != null) return;
        if (url.equals(coverLoadingUrl)) return;
        coverUrl = url;
        coverLoadingUrl = url;
        String target = url;
        io.execute(() -> {
            Bitmap bitmap = null;
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(target).openConnection();
                connection.setConnectTimeout(5000);
                connection.setReadTimeout(5000);
                try (InputStream in = connection.getInputStream()) {
                    bitmap = BitmapFactory.decodeStream(in);
                }
            } catch (Exception ignored) {
            } finally {
                if (connection != null) connection.disconnect();
            }
            if (target.equals(coverLoadingUrl)) coverLoadingUrl = null;
            if (bitmap != null && target.equals(coverUrl) && !destroyed) {
                cover = bitmap;
                // refresh 须在主线程发通知/更新 session
                mainHandler.post(this::refresh);
            }
        });
    }

    // ---------- 蓝牙歌词 ----------

    /**
     * 切歌/服务启动时按需拉当前曲歌词（蓝牙歌词任一开关开时才拉，关时不产生请求）。
     * 异步守卫：结果回来时已切歌/服务已销毁则丢弃。
     */
    private void loadBluetoothLyric(LxSong song) {
        if (song == null) {
            lyricLines = new ArrayList<>();
            lyricRawText = "";
            lyricSongKey = "";
            currentLyricLine = "";
            return;
        }
        String key = LxStore.songId(song);
        if (!key.equals(lyricSongKey)) {
            lyricLines = new ArrayList<>();
            lyricRawText = "";
            lyricSongKey = key;
            currentLyricLine = "";
        }
        if (!showBluetoothLyric()) return;
        if (!lyricLines.isEmpty() || key.equals(lyricLoadingKey)) return;
        lyricLoadingKey = key;
        lyricIo.execute(() -> {
            String text = "";
            try {
                text = LxApi.lyric(song);
            } catch (Exception ignored) {
            }
            final String result = text == null ? "" : text;
            mainHandler.post(() -> {
                if (key.equals(lyricLoadingKey)) lyricLoadingKey = "";
                if (destroyed || !key.equals(lyricSongKey)) return; // 已切歌/已销毁，丢弃迟到歌词
                lyricRawText = result;
                lyricLines = LxPlayActivity.parseLrc(result);
                currentLyricLine = lyricLineAt(player == null ? 0 : player.getPosition());
                updateSession();
            });
        });
    }

    /** 每秒轮询：蓝牙歌词开且当前行变化时只更新 MediaSession metadata（不刷通知）。 */
    private void pollBluetoothLyric() {
        if (player == null || !showBluetoothLyric()) return;
        LxSong song = player.currentSong();
        if (song == null) return;
        if (!LxStore.songId(song).equals(lyricSongKey) || lyricLines.isEmpty()) {
            // 设置中途打开/歌词还没拉到：补拉（内部防重入）
            loadBluetoothLyric(song);
            return;
        }
        String line = lyricLineAt(player.getPosition());
        if (!line.equals(currentLyricLine)) {
            currentLyricLine = line;
            updateSession();
        }
    }

    private String lyricLineAt(long positionMs) {
        String line = "";
        for (LxPlayActivity.LyricLine item : lyricLines) {
            if (item.timeMs <= positionMs) line = item.text == null ? "" : item.text;
            else break;
        }
        return line;
    }
}
