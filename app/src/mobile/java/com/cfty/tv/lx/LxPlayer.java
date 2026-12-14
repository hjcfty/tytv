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
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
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

    /** 定时关闭到时回调（主线程）。到时已自动暂停，界面只需刷新定时按钮状态。 */
    public interface SleepTimerListener {
        void onSleepTimerFinished();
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
    /** 不喜欢列表读写（切歌时现读，保证界面直接改 LxStore 也立即生效）。 */
    private LxStore store;
    /** 定时关闭截止时刻（elapsedRealtime 基准），0 表示未设置。 */
    private volatile long sleepDeadlineMs;
    /** 定时到时正赶上 prepare 中：先记下，prepared 后不自动开播。 */
    private boolean sleepPausePending;
    private SleepTimerListener sleepTimerListener;
    private final Runnable sleepTimerRunnable = () -> {
        sleepDeadlineMs = 0;
        if (player != null && prepared) {
            pauseInternal();
        } else if (player != null) {
            // 还在 prepare：prepared 回调里看到此标记就不 start
            sleepPausePending = true;
            playing = false;
            notifyPlayState();
        }
        SleepTimerListener listener = sleepTimerListener;
        if (listener != null) listener.onSleepTimerFinished();
    };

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

    /** 停止播放并撤下通知服务，保留队列；同时取消定时关闭。 */
    public void stop() {
        runOnMain(() -> {
            mainHandler.removeCallbacks(sleepTimerRunnable);
            sleepDeadlineMs = 0;
            sleepPausePending = false;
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

    // ---------- 定时关闭 ----------

    /**
     * 设置定时关闭：minutes 分钟后自动暂停（不退出、不清队列，点播放可继续）。
     * minutes <= 0 等同取消。重复调用以最后一次为准。
     */
    public void setSleepTimer(int minutes) {
        if (minutes <= 0) {
            cancelSleepTimer();
            return;
        }
        setSleepTimerMs(minutes * 60_000L);
    }

    /** 同 setSleepTimer，毫秒粒度（测试/自定义时长用）；<=0 取消。 */
    public void setSleepTimerMs(long delayMs) {
        runOnMain(() -> {
            mainHandler.removeCallbacks(sleepTimerRunnable);
            sleepPausePending = false;
            if (delayMs <= 0) {
                sleepDeadlineMs = 0;
                return;
            }
            sleepDeadlineMs = SystemClock.elapsedRealtime() + delayMs;
            mainHandler.postDelayed(sleepTimerRunnable, delayMs);
        });
    }

    public void cancelSleepTimer() {
        runOnMain(() -> {
            mainHandler.removeCallbacks(sleepTimerRunnable);
            sleepDeadlineMs = 0;
            sleepPausePending = false;
        });
    }

    public boolean isSleepTimerActive() {
        return sleepDeadlineMs > SystemClock.elapsedRealtime();
    }

    /** 定时关闭剩余毫秒，未设置/已到时返回 0。 */
    public long getSleepTimerRemainingMs() {
        long remaining = sleepDeadlineMs - SystemClock.elapsedRealtime();
        return Math.max(0, remaining);
    }

    public void setSleepTimerListener(SleepTimerListener listener) {
        this.sleepTimerListener = listener;
    }

    // ---------- 不喜欢 ----------

    private LxStore store() {
        if (store == null) store = new LxStore(context);
        return store;
    }

    public boolean isDisliked(LxSong song) {
        return store().isDisliked(song);
    }

    /**
     * 切换不喜欢状态，返回切换后是否已不喜欢。
     * 若当前正在播的正是这首且刚被标记不喜欢，立即切到下一首（同样跳过不喜欢）；
     * 队列全被不喜欢时停止播放。
     */
    public boolean toggleDislike(LxSong song) {
        boolean now = store().toggleDislike(song);
        if (now && song != null) {
            String id = LxStore.songId(song);
            runOnMain(() -> {
                LxSong current = currentSong();
                if (current != null && id.equals(LxStore.songId(current))) step(true, false);
            });
        }
        return now;
    }

    /** 设置/取消不喜欢（不自动切歌，需要切歌时界面自己调 next()）。 */
    public boolean setDisliked(LxSong song, boolean disliked) {
        return store().setDisliked(song, disliked);
    }

    // ---------- 内部 ----------

    /**
     * 切歌核心：按模式算目标下标，同时跳过不喜欢列表里的歌。
     * 防死循环：所有扫描最多绕队列一圈；全队列都不喜欢则停播并报错，
     * 只有当前曲没被不喜欢时目标就是当前曲（重播）。
     * 显式点歌 playSong/playCurrent 不走这里，用户点哪首播哪首，不受不喜欢影响。
     */
    private void step(boolean forward, boolean auto) {
        if (queue.isEmpty()) return;
        Set<String> disliked = store().loadDislikeIds();
        int target;
        if (mode == MODE_SINGLE_LOOP && auto && !isDislikedAt(index, disliked)) {
            target = index;
        } else if (mode == MODE_RANDOM && forward) {
            target = randomIndex(disliked);
            if (target < 0) {
                stopAllDisliked();
                return;
            }
        } else if (mode == MODE_RANDOM) {
            // 随机上一首：沿历史回退，跳过已被不喜欢的历史曲目
            target = -1;
            while (history.size() > 1) {
                history.remove(history.size() - 1);
                int candidate = history.get(history.size() - 1);
                if (!isDislikedAt(candidate, disliked)) {
                    target = candidate;
                    break;
                }
            }
            if (target < 0) {
                if (!isDislikedAt(index, disliked)) {
                    target = index;
                } else {
                    target = scanBackward(disliked);
                    if (target < 0) {
                        stopAllDisliked();
                        return;
                    }
                }
            }
        } else if (forward) {
            if (mode == MODE_ORDER && auto) {
                // 顺序模式自动下一首：只向后找，队尾之后（含全是不喜欢）就停止，不回绕
                target = -1;
                for (int i = index + 1; i < queue.size(); i++) {
                    if (!isDislikedAt(i, disliked)) {
                        target = i;
                        break;
                    }
                }
                if (target < 0) {
                    playing = false;
                    completed = true;
                    notifyPlayState();
                    return;
                }
            } else {
                target = scanForward(disliked);
                if (target < 0) {
                    stopAllDisliked();
                    return;
                }
            }
        } else {
            target = scanBackward(disliked);
            if (target < 0) {
                stopAllDisliked();
                return;
            }
        }
        index = target;
        if (mode != MODE_RANDOM || forward) {
            if (history.isEmpty() || history.get(history.size() - 1) != index) history.add(index);
        }
        LxSong song = currentSong();
        notifySongChanged();
        if (song == null) return;
        if (mode == MODE_SINGLE_LOOP && auto && target == index && currentUrl != null
                && !isDislikedAt(index, disliked)) {
            startUrl(song, currentUrl);
        } else {
            fetchAndPlay(song);
        }
    }

    private boolean isDislikedAt(int at, Set<String> disliked) {
        if (disliked.isEmpty() || at < 0 || at >= queue.size()) return false;
        String id = LxStore.songId(queue.get(at));
        return !id.isEmpty() && disliked.contains(id);
    }

    /** 从当前曲之后向前绕一圈找第一首没被不喜欢的（含当前曲本身最后兜底），全不喜欢返回 -1。 */
    private int scanForward(Set<String> disliked) {
        for (int step = 1; step <= queue.size(); step++) {
            int candidate = (index + step) % queue.size();
            if (!isDislikedAt(candidate, disliked)) return candidate;
        }
        return -1;
    }

    /** 从当前曲之前向后绕一圈找第一首没被不喜欢的（含当前曲本身最后兜底），全不喜欢返回 -1。 */
    private int scanBackward(Set<String> disliked) {
        for (int step = 1; step <= queue.size(); step++) {
            int candidate = (index - step + queue.size() * step) % queue.size();
            if (!isDislikedAt(candidate, disliked)) return candidate;
        }
        return -1;
    }

    /** 随机抽一首没被不喜欢且不同于当前曲的；只剩当前曲可播返回当前曲，全不喜欢返回 -1。 */
    private int randomIndex(Set<String> disliked) {
        List<Integer> candidates = new ArrayList<>();
        for (int i = 0; i < queue.size(); i++) {
            if (i != index && !isDislikedAt(i, disliked)) candidates.add(i);
        }
        if (!candidates.isEmpty()) return candidates.get(random.nextInt(candidates.size()));
        return isDislikedAt(index, disliked) ? -1 : index;
    }

    /** 队列全被不喜欢：停播（保留队列与当前下标，取消不喜欢后可继续播）。 */
    private void stopAllDisliked() {
        generation++;
        releasePlayer();
        playing = false;
        prepared = false;
        completed = false;
        notifyPlayState();
        notifyError("队列中的歌曲都在不喜欢列表中，已停止播放");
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
        sleepPausePending = false;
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
                if (sleepPausePending) {
                    // 定时关闭在 prepare 期间到时：备好但不自动开播
                    sleepPausePending = false;
                    playing = false;
                    notifyPlayState();
                    return;
                }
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
        sleepPausePending = false;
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
