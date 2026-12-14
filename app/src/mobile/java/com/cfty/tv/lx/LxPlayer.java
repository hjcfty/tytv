package com.cfty.tv.lx;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 落雪播放器：单例 + MediaPlayer + 播放队列。
 *
 * 取链不在播放器内做（那是 LxScriptEngine 的事）：界面层把引擎接到 UrlProvider，
 * 播放器在切歌（手动 next/prev、自动下一首、随机、列表循环）时回调 provider 要 URL，
 * 拿到后内部 playSong。未设置 provider 时切歌只发 onSongChanged，由界面自行取链后调 playSong。
 *
 * 所有公开方法可在任意线程调用，内部统一切到主线程操作 MediaPlayer；
 * Listener 回调也在主线程。
 */
public class LxPlayer {

    public interface Listener {
        void onSongChanged(LxSong song, int index);
        void onPlayState(boolean playing);
        void onError(String message);
        /** 一首播完（已按播放模式决定下一步之前回调；顺序模式播到队尾也会回调且随后停止）。 */
        void onCompletion(LxSong song);
    }

    /** 取链回调：界面层用 LxScriptEngine.requestMusicUrl 实现。 */
    public interface UrlProvider {
        void fetch(LxSong song, UrlCallback callback);
    }

    public interface UrlCallback {
        void onUrl(String url);
        void onError(String message);
    }

    /** 顺序播放：播完队尾停止。 */
    public static final int MODE_ORDER = 0;
    /** 随机播放。 */
    public static final int MODE_RANDOM = 1;
    /** 单曲循环。 */
    public static final int MODE_SINGLE_LOOP = 2;
    /** 列表循环。 */
    public static final int MODE_LIST_LOOP = 3;

    private static final String TAG = "LxPlayer";
    private static volatile LxPlayer instance;

    private final Context context;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    /** setListener 注册的主监听（界面）；setListener(null) 只注销它，不影响 addListener 的服务监听。 */
    private volatile Listener primaryListener;
    private final Random random = new Random();
    /** 随机模式的播放历史，prev 时回退。 */
    private final List<Integer> history = new ArrayList<>();

    private MediaPlayer player;
    private List<LxSong> queue = new ArrayList<>();
    private int index = -1;
    private int mode = MODE_LIST_LOOP;
    private String currentUrl;
    private boolean prepared;
    private boolean playing;
    private boolean completed;
    /** 代次：每次切歌/新 URL 自增，迟到的 prepare/error 回调据此丢弃。 */
    private int generation;
    private UrlProvider urlProvider;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private boolean resumeOnFocusGain;

    private LxPlayer(Context context) {
        this.context = context.getApplicationContext();
    }

    public static LxPlayer get(Context context) {
        if (instance == null) {
            synchronized (LxPlayer.class) {
                if (instance == null) instance = new LxPlayer(context);
            }
        }
        return instance;
    }

    // ---------- 监听 / 取链 ----------

    /**
     * 设置主监听（界面用）：新主监听替换旧主监听；传 null 注销主监听。
     * addListener 注册的监听（如通知服务）不受 setListener(null) 影响。
     */
    public void setListener(Listener listener) {
        Listener old = primaryListener;
        if (old != null && old != listener) listeners.remove(old);
        primaryListener = listener;
        if (listener != null && !listeners.contains(listener)) listeners.add(listener);
    }

    public void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) listeners.add(listener);
    }

    public void removeListener(Listener listener) {
        if (listener == null) return;
        listeners.remove(listener);
        if (primaryListener == listener) primaryListener = null;
    }

    public void setUrlProvider(UrlProvider provider) {
        this.urlProvider = provider;
    }

    // ---------- 队列 ----------

    /** 设置队列与当前下标，不自动播放；随后调 playCurrent()/playSong() 开始。 */
    public void setQueue(List<LxSong> songs, int index) {
        runOnMain(() -> {
            queue = songs == null ? new ArrayList<>() : new ArrayList<>(songs);
            this.index = queue.isEmpty() ? -1 : clamp(index, 0, queue.size() - 1);
            history.clear();
            if (this.index >= 0) history.add(this.index);
            notifySongChanged();
        });
    }

    public List<LxSong> queue() {
        return new ArrayList<>(queue);
    }

    public int currentIndex() {
        return index;
    }

    public LxSong currentSong() {
        return index >= 0 && index < queue.size() ? queue.get(index) : null;
    }

    public String currentUrl() {
        return currentUrl;
    }

    // ---------- 播放控制 ----------

    /**
     * 播放指定歌曲的 URL。若 song 已在队列中则定位到它，否则队列重置为只含该曲。
     * 会启动前台通知服务 LxPlayService。
     */
    public void playSong(LxSong song, String url) {
        if (song == null || url == null || url.isEmpty()) {
            notifyError("播放地址为空");
            return;
        }
        runOnMain(() -> {
            int at = queue.indexOf(song);
            if (at >= 0) {
                index = at;
            } else {
                queue = new ArrayList<>();
                queue.add(song);
                index = 0;
                history.clear();
            }
            if (history.isEmpty() || history.get(history.size() - 1) != index) history.add(index);
            startUrl(song, url);
            notifySongChanged();
        });
    }

    /** 播放当前队列位置（经 UrlProvider 取链；无 provider 时只发 onSongChanged 等界面取链）。 */
    public void playCurrent() {
        runOnMain(() -> {
            LxSong song = currentSong();
            if (song == null) return;
            fetchAndPlay(song);
        });
    }

    public void toggle() {
        runOnMain(() -> {
            if (player != null && prepared && !completed) {
                if (playing) pauseInternal();
                else resumeInternal();
            } else if (currentSong() != null && currentUrl != null && completed) {
                // 播完后点播放：重播当前曲
                startUrl(currentSong(), currentUrl);
            } else if (currentSong() != null) {
                fetchAndPlay(currentSong());
            }
        });
    }

    public void play() {
        runOnMain(() -> {
            if (player != null && prepared && !completed && !playing) resumeInternal();
            else if (!playing) toggle();
        });
    }

    public void pause() {
        runOnMain(this::pauseInternal);
    }

    /** 下一首（手动：顺序/列表循环都回绕到队首；随机抽一首不同的）。 */
    public void next() {
        runOnMain(() -> step(true, false));
    }

    /** 上一首（随机模式按历史回退，其余回绕到队尾）。 */
    public void prev() {
        runOnMain(() -> step(false, false));
    }

    /** 停止播放并撤下通知服务，保留队列。 */
    public void stop() {
        runOnMain(() -> {
            generation++;
            releasePlayer();
            playing = false;
            prepared = false;
            completed = false;
            abandonFocus();
            LxPlayService.stop(context);
            notifyPlayState();
        });
    }

    /** 彻底释放（单例仍可再用，下次播放重建 MediaPlayer）。 */
    public void release() {
        stop();
    }

    // ---------- 模式 / 进度 ----------

    public int mode() {
        return mode;
    }

    public void setMode(int mode) {
        if (mode >= MODE_ORDER && mode <= MODE_LIST_LOOP) this.mode = mode;
    }

    /** 循环切换播放模式，返回新模式。顺序：列表循环 -> 随机 -> 单曲循环 -> 顺序 -> 列表循环。 */
    public int cycleMode() {
        switch (mode) {
            case MODE_LIST_LOOP: mode = MODE_RANDOM; break;
            case MODE_RANDOM: mode = MODE_SINGLE_LOOP; break;
            case MODE_SINGLE_LOOP: mode = MODE_ORDER; break;
            default: mode = MODE_LIST_LOOP; break;
        }
        return mode;
    }

    public boolean isPlaying() {
        return playing;
    }

    /** 当前进度毫秒，未准备好返回 0。 */
    public int getPosition() {
        try {
            return player != null && prepared ? player.getCurrentPosition() : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    /** 总时长毫秒，未准备好返回 0。 */
    public int getDuration() {
        try {
            return player != null && prepared ? Math.max(0, player.getDuration()) : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    public void seekTo(int positionMs) {
        runOnMain(() -> {
            if (player == null || !prepared) return;
            try {
                player.seekTo(Math.max(0, positionMs));
                if (completed && positionMs < getDuration()) completed = false;
            } catch (Exception e) {
                Log.w(TAG, "seek failed: " + e.getMessage());
            }
        });
    }

    // ---------- 内部 ----------

    private void step(boolean forward, boolean auto) {
        if (queue.isEmpty()) return;
        int target;
        if (mode == MODE_SINGLE_LOOP && auto) {
            target = index;
        } else if (mode == MODE_RANDOM) {
            if (forward) {
                target = randomIndex();
            } else if (history.size() > 1) {
                history.remove(history.size() - 1);
                target = history.get(history.size() - 1);
            } else {
                target = index;
            }
        } else if (forward) {
            if (index + 1 < queue.size()) {
                target = index + 1;
            } else if (mode == MODE_ORDER && auto) {
                // 顺序模式自动播到队尾：停止（onCompletion 已在调用前发出）
                playing = false;
                completed = true;
                notifyPlayState();
                return;
            } else {
                target = 0;
            }
        } else {
            target = index - 1 >= 0 ? index - 1 : queue.size() - 1;
        }
        index = target;
        if (mode != MODE_RANDOM || forward) {
            if (history.isEmpty() || history.get(history.size() - 1) != index) history.add(index);
        }
        LxSong song = currentSong();
        notifySongChanged();
        if (song == null) return;
        if (mode == MODE_SINGLE_LOOP && auto && currentUrl != null) {
            startUrl(song, currentUrl);
        } else {
            fetchAndPlay(song);
        }
    }

    private int randomIndex() {
        if (queue.size() <= 1) return index;
        int target;
        do {
            target = random.nextInt(queue.size());
        } while (target == index);
        return target;
    }

    private void fetchAndPlay(LxSong song) {
        UrlProvider provider = urlProvider;
        if (provider == null) {
            // 无取链回调：只通知切歌，等界面取链后调 playSong。
            notifySongChanged();
            return;
        }
        int gen = ++generation;
        provider.fetch(song, new UrlCallback() {
            @Override
            public void onUrl(String url) {
                runOnMain(() -> {
                    if (gen != generation) return; // 已切到别的歌
                    if (url == null || url.isEmpty()) {
                        notifyError("取链返回空地址：" + song.name);
                        return;
                    }
                    startUrl(song, url);
                });
            }

            @Override
            public void onError(String message) {
                runOnMain(() -> {
                    if (gen != generation) return;
                    notifyError(message == null ? "取链失败" : message);
                });
            }
        });
    }

    private void startUrl(LxSong song, String url) {
        int gen = ++generation;
        currentUrl = url;
        completed = false;
        prepared = false;
        releasePlayer();
        requestFocus();
        try {
            player = new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            player.setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK);
            player.setDataSource(url);
            player.setOnPreparedListener(mp -> {
                if (gen != generation) return;
                prepared = true;
                mp.start();
                playing = true;
                notifyPlayState();
            });
            player.setOnCompletionListener(mp -> {
                if (gen != generation) return;
                playing = false;
                completed = true;
                LxSong finished = currentSong();
                for (Listener l : listeners) l.onCompletion(finished);
                step(true, true);
            });
            player.setOnErrorListener((mp, what, extra) -> {
                if (gen != generation) return true;
                playing = false;
                prepared = false;
                notifyError("播放失败（" + what + "/" + extra + "）：" + song.name);
                notifyPlayState();
                return true;
            });
            player.prepareAsync();
            LxPlayService.start(context);
        } catch (Exception e) {
            playing = false;
            notifyError("播放失败：" + e.getMessage());
            notifyPlayState();
        }
    }

    private void pauseInternal() {
        if (player == null || !playing) return;
        try {
            player.pause();
        } catch (Exception ignored) {
        }
        playing = false;
        resumeOnFocusGain = false;
        notifyPlayState();
    }

    private void resumeInternal() {
        if (player == null || !prepared) return;
        requestFocus();
        try {
            player.start();
            playing = true;
            LxPlayService.start(context);
        } catch (Exception e) {
            notifyError("播放失败：" + e.getMessage());
        }
        notifyPlayState();
    }

    private void releasePlayer() {
        if (player == null) return;
        try {
            player.reset();
        } catch (Exception ignored) {
        }
        try {
            player.release();
        } catch (Exception ignored) {
        }
        player = null;
    }

    // ---------- 音频焦点 ----------

    private void requestFocus() {
        if (audioManager == null) {
            audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        }
        if (audioManager == null) return;
        AudioManager.OnAudioFocusChangeListener listener = change -> runOnMain(() -> {
            if (change == AudioManager.AUDIOFOCUS_LOSS
                    || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                if (playing) {
                    resumeOnFocusGain = change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT;
                    pauseInternal();
                    // pauseInternal 会清 resumeOnFocusGain，这里恢复
                    resumeOnFocusGain = change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT;
                }
            } else if (change == AudioManager.AUDIOFOCUS_GAIN && resumeOnFocusGain) {
                resumeOnFocusGain = false;
                resumeInternal();
            }
        });
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (focusRequest == null) {
                focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                .build())
                        .setOnAudioFocusChangeListener(listener, mainHandler)
                        .build();
            }
            audioManager.requestAudioFocus(focusRequest);
        } else {
            audioManager.requestAudioFocus(listener, AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN);
        }
    }

    private void abandonFocus() {
        if (audioManager == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focusRequest != null) {
            audioManager.abandonAudioFocusRequest(focusRequest);
        } else {
            audioManager.abandonAudioFocus(null);
        }
    }

    // ---------- 通知监听 ----------

    private void notifySongChanged() {
        LxSong song = currentSong();
        for (Listener l : listeners) l.onSongChanged(song, index);
    }

    private void notifyPlayState() {
        for (Listener l : listeners) l.onPlayState(playing);
    }

    private void notifyError(String message) {
        runOnMain(() -> {
            for (Listener l : listeners) l.onError(message);
        });
    }

    private void runOnMain(Runnable runnable) {
        if (Looper.myLooper() == Looper.getMainLooper()) runnable.run();
        else mainHandler.post(runnable);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
