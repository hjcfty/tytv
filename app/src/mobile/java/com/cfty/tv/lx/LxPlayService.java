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
import android.os.IBinder;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;

import androidx.core.app.NotificationCompat;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.net.HttpURLConnection;
import java.net.URL;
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
 */
public class LxPlayService extends Service implements LxPlayer.Listener {

    public static final String ACTION_PLAY_PAUSE = "com.cfty.tv.lx.action.PLAY_PAUSE";
    public static final String ACTION_NEXT = "com.cfty.tv.lx.action.NEXT";
    public static final String ACTION_PREV = "com.cfty.tv.lx.action.PREV";
    public static final String ACTION_STOP = "com.cfty.tv.lx.action.STOP";
    public static final String ACTION_UPDATE = "com.cfty.tv.lx.action.UPDATE";

    private static final String CHANNEL_ID = "lx_playback";
    private static final int NOTIFICATION_ID = 0x4C58; // "LX"

    private LxPlayer player;
    private MediaSessionCompat session;
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "lx-cover");
        t.setDaemon(true);
        return t;
    });
    private Bitmap cover;
    private String coverUrl;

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
        if (player != null) player.removeListener(this);
        if (session != null) {
            session.setActive(false);
            session.release();
            session = null;
        }
        io.shutdownNow();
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
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (manager != null) manager.notify(NOTIFICATION_ID, buildNotification());
        updateSession();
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
        if (cover != null) builder.setLargeIcon(cover);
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
        if (session == null || player == null) return;
        LxSong song = player.currentSong();
        MediaMetadataCompat.Builder metadata = new MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE,
                        song == null || song.name == null ? "落雪音乐" : song.name)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST,
                        song == null || song.singer == null ? "" : song.singer)
                .putString(MediaMetadataCompat.METADATA_KEY_ALBUM,
                        song == null || song.albumName == null ? "" : song.albumName)
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, player.getDuration());
        if (cover != null) metadata.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, cover);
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

    /** 封面图异步加载（LxSong.img 反射读取，兼容旧版无此字段）；失败静默无图。 */
    private void loadCover(LxSong song) {
        String url = null;
        if (song != null) {
            try {
                Field field = song.getClass().getField("img");
                Object value = field.get(song);
                if (value != null) url = String.valueOf(value);
            } catch (Exception ignored) {
            }
        }
        if (url == null || url.isEmpty()) {
            cover = null;
            coverUrl = null;
            return;
        }
        if (url.equals(coverUrl) && cover != null) return;
        coverUrl = url;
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
            if (bitmap != null && target.equals(coverUrl)) {
                cover = bitmap;
                refresh();
            }
        });
    }
}
