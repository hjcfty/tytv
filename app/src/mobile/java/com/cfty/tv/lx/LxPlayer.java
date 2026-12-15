package com.cfty.tv.lx;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.media.PlaybackParams;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
 *
 * 设置生效（settings.json 扁平键，全部现读 LxStore，改设置无需重启播放器）：
 * player.isSavePlayTime 记住进度（暂停/切歌/停止时存 player.savedSong+player.savedPosition，
 * 再次播放同一首时 seek 回去）；player.isAutoCleanPlayedList 随机已播集合清理；
 * player.isHandleAudioFocus 关则不请求/不响应音频焦点；
 * player.togglePlayMethod 播放模式持久化；player.timeoutExit 定时关闭分钟数持久化；
 * player.startupAutoPlay 配合 restoreLastQueue() 恢复上次队列（player.lastQueue/lastIndex/lastSong）；
 * dislike.rules 不喜欢规则文本与 dislike id 列表并存，切歌一并跳过；
 * player.cacheSize / player.isEnableAudioOffload 仅存键读取（MediaPlayer 无对应能力，见 startUrl 注释）。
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

    // settings.json 键（官方扁平键名；savedSong/savedPosition/lastQueue 等为本实现自定键）
    public static final String KEY_SAVE_PLAY_TIME = "player.isSavePlayTime";
    public static final String KEY_SAVED_SONG = "player.savedSong";
    public static final String KEY_SAVED_POSITION = "player.savedPosition";
    public static final String KEY_AUTO_CLEAN_PLAYED = "player.isAutoCleanPlayedList";
    public static final String KEY_HANDLE_AUDIO_FOCUS = "player.isHandleAudioFocus";
    public static final String KEY_TOGGLE_PLAY_METHOD = "player.togglePlayMethod";
    public static final String KEY_TIMEOUT_EXIT = "player.timeoutExit";
    public static final String KEY_STARTUP_AUTO_PLAY = "player.startupAutoPlay";
    public static final String KEY_LAST_QUEUE = "player.lastQueue";
    public static final String KEY_LAST_INDEX = "player.lastIndex";
    public static final String KEY_LAST_SONG = "player.lastSong";
    public static final String KEY_CACHE_SIZE = "player.cacheSize";
    public static final String KEY_AUDIO_OFFLOAD = "player.isEnableAudioOffload";
    /** 播放速度（官方同键，0.6~2.0，默认 1）。 */
    public static final String KEY_PLAYBACK_RATE = "player.playbackRate";
    public static final String KEY_DISLIKE_RULES = "dislike.rules";
    /** lastQueue 最多持久化的歌曲数，防超大歌单把 settings.json 撑爆。 */
    private static final int MAX_PERSIST_QUEUE = 1000;
    private static volatile LxPlayer instance;

    private final Context context;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    /** setListener 注册的主监听（界面）；setListener(null) 只注销它，不影响 addListener 的服务监听。 */
    private volatile Listener primaryListener;
    private final Random random = new Random();
    /** 随机模式的播放历史，prev 时回退。 */
    private final List<Integer> history = new ArrayList<>();
    /**
     * 随机模式已播集合（songId，id 为空时用 "idx:下标"）：随机抽歌时排除已播，
     * 全部播过一轮后自动清空重抽。点同列表歌曲时是否清空由
     * player.isAutoCleanPlayedList 决定（见 setQueue），换列表则总是清空（同官方）。
     */
    private final Set<String> playedIds = new HashSet<>();
    /** 下一次 startUrl 不做记住进度 seek（单曲循环重播/播完点重播/正在播时重点击同一首）。 */
    private boolean suppressRestoreOnce;
    /** 上次已持久化队列的签名（歌曲 id 序列哈希），相同则只更新下标不重写整个队列 JSON。 */
    private String lastPersistedQueueSig;

    private MediaPlayer player;
    private List<LxSong> queue = new ArrayList<>();
    private int index = -1;
    private int mode = MODE_LIST_LOOP;
    private String currentUrl;
    private boolean prepared;
    private boolean playing;
    private boolean completed;
    /** 当前播放速度（构造时读 player.playbackRate，切歌/恢复时重新应用）。 */
    private float playbackRate = 1f;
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
        // 播放模式持久化：启动时按 player.togglePlayMethod 恢复（无键/非法值保持列表循环）
        mode = settingToMode(store().getSettingString(KEY_TOGGLE_PLAY_METHOD, ""), MODE_LIST_LOOP);
        playbackRate = clampRate((float) store().getSettingDouble(KEY_PLAYBACK_RATE, 1.0));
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

    /**
     * 设置队列与当前下标，不自动播放；随后调 playCurrent()/playSong() 开始。
     * 随机已播集合清理（官方语义）：换了列表（歌曲 id 序列不同）总是清空已播；
     * 点的是与当前播放列表相同的列表时，仅当 player.isAutoCleanPlayedList 开启才清空，
     * 关闭则保留已播（已播歌曲不重新参与随机）。
     */
    public void setQueue(List<LxSong> songs, int index) {
        runOnMain(() -> {
            List<LxSong> next = songs == null ? new ArrayList<>() : new ArrayList<>(songs);
            boolean sameList = queueSignature(queue).equals(queueSignature(next)) && !next.isEmpty();
            if (!sameList || settingBoolean(KEY_AUTO_CLEAN_PLAYED, false)) playedIds.clear();
            queue = next;
            this.index = queue.isEmpty() ? -1 : clamp(index, 0, queue.size() - 1);
            history.clear();
            if (this.index >= 0) history.add(this.index);
            persistLastQueue();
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
            LxSong current = currentSong();
            boolean sameSong = current != null
                    && LxStore.songId(song).equals(LxStore.songId(current))
                    && !LxStore.songId(song).isEmpty();
            if (sameSong && playing) {
                // 正在播时重点击同一首 = 从头重播，不做记住进度 seek
                suppressRestoreOnce = true;
            } else if (!sameSong) {
                savePlayProgressInternal(); // 切歌前存上一首进度（isSavePlayTime 开时）
            }
            int at = queue.indexOf(song);
            if (at >= 0) {
                index = at;
            } else {
                queue = new ArrayList<>();
                queue.add(song);
                index = 0;
                history.clear();
                playedIds.clear(); // 队列被重置为单曲，视为换列表
            }
            if (history.isEmpty() || history.get(history.size() - 1) != index) history.add(index);
            persistLastQueue();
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
                // 播完后点播放：重播当前曲（从头，不做记住进度 seek）
                suppressRestoreOnce = true;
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

    /**
     * 停止播放并撤下通知服务，保留队列；同时取消正在计时的定时关闭
     * （只取消计时，不清除 player.timeoutExit 记住的分钟数，显式取消走 cancelSleepTimer）。
     * 销毁前存一次播放进度（isSavePlayTime 开时）。
     */
    public void stop() {
        runOnMain(() -> {
            savePlayProgressInternal();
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

    /** 当前播放模式（现读 player.togglePlayMethod，设置页改了也立即跟随）。 */
    public int mode() {
        refreshModeFromSetting();
        return mode;
    }

    public void setMode(int mode) {
        if (mode < MODE_ORDER || mode > MODE_LIST_LOOP) return;
        this.mode = mode;
        store().putSetting(KEY_TOGGLE_PLAY_METHOD, modeToSetting(mode));
    }

    /** 循环切换播放模式，返回新模式。顺序：列表循环 -> 随机 -> 单曲循环 -> 顺序 -> 列表循环。切换即持久化。 */
    public int cycleMode() {
        refreshModeFromSetting();
        switch (mode) {
            case MODE_LIST_LOOP: mode = MODE_RANDOM; break;
            case MODE_RANDOM: mode = MODE_SINGLE_LOOP; break;
            case MODE_SINGLE_LOOP: mode = MODE_ORDER; break;
            default: mode = MODE_LIST_LOOP; break;
        }
        store().putSetting(KEY_TOGGLE_PLAY_METHOD, modeToSetting(mode));
        return mode;
    }

    /** MODE_* -> 官方 player.togglePlayMethod 字符串。 */
    public static String modeToSetting(int mode) {
        switch (mode) {
            case MODE_RANDOM: return "random";
            case MODE_SINGLE_LOOP: return "singleLoop";
            case MODE_ORDER: return "order";
            case MODE_LIST_LOOP:
            default: return "listLoop";
        }
    }

    /** 官方 player.togglePlayMethod 字符串 -> MODE_*；非法/空返回 fallback（官方 'none' 禁用模式本壳无对应，按顺序播放处理）。 */
    public static int settingToMode(String value, int fallback) {
        if (value == null) return fallback;
        switch (value.trim()) {
            case "random": return MODE_RANDOM;
            case "singleLoop": return MODE_SINGLE_LOOP;
            case "order":
            case "none": return MODE_ORDER;
            case "listLoop": return MODE_LIST_LOOP;
            default: return fallback;
        }
    }

    private void refreshModeFromSetting() {
        String value = store().getSettingString(KEY_TOGGLE_PLAY_METHOD, "");
        if (value != null && !value.trim().isEmpty()) mode = settingToMode(value, mode);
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

    // ---------- 播放速度 ----------

    /** 当前播放速度（0.6~2.0）。 */
    public float playbackRate() {
        return playbackRate;
    }

    /**
     * 设置播放速度并持久化（官方 player.playbackRate，范围 0.6~2.0）。
     * 正在播放时立即应用到 MediaPlayer（PlaybackParams 保音调）；
     * 暂停/未准备时只记值，恢复播放与切歌 prepared 后自动应用——
     * 暂停态直接 setPlaybackParams 在部分 ROM 会误触发起播，故不在暂停时下发。
     */
    public void setPlaybackRate(float rate) {
        playbackRate = clampRate(rate);
        store().putSetting(KEY_PLAYBACK_RATE, (double) playbackRate);
        runOnMain(() -> {
            if (playing) applyPlaybackRate();
        });
    }

    private static float clampRate(float rate) {
        if (Float.isNaN(rate) || rate <= 0f) return 1f;
        return Math.max(0.6f, Math.min(2.0f, rate));
    }

    /** 把 playbackRate 下发到当前 MediaPlayer（须 prepared 且在播放/刚 start 后调用）。 */
    private void applyPlaybackRate() {
        if (player == null || !prepared) return;
        try {
            PlaybackParams params = new PlaybackParams();
            params.setSpeed(playbackRate);
            params.setPitch(1f);
            player.setPlaybackParams(params);
        } catch (Exception e) {
            Log.w(TAG, "setPlaybackParams failed: " + e.getMessage());
        }
    }

    // ---------- 定时关闭 ----------

    /**
     * 设置定时关闭：minutes 分钟后自动暂停（不退出、不清队列，点播放可继续）。
     * minutes <= 0 等同取消。重复调用以最后一次为准。
     * 分钟数持久化到 player.timeoutExit（官方同键，字符串分钟数，空=关）；
     * 到时暂停后不清该键（官方记住上次设定值），显式 cancelSleepTimer 才清。
     */
    public void setSleepTimer(int minutes) {
        if (minutes <= 0) {
            cancelSleepTimer();
            return;
        }
        store().putSetting(KEY_TIMEOUT_EXIT, String.valueOf(minutes));
        setSleepTimerMs(minutes * 60_000L);
    }

    /** player.timeoutExit 记住的定时关闭分钟数，未设置/非法返回 0。供设置页回填显示。 */
    public int sleepTimerMinutesSetting() {
        try {
            String value = store().getSettingString(KEY_TIMEOUT_EXIT, "");
            return value == null || value.trim().isEmpty() ? 0 : Math.max(0, Integer.parseInt(value.trim()));
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * 按 player.timeoutExit 记住的分钟数重新启动定时关闭，成功返回 true。
     * 官方只记住设定值、启动不自动开始计时，故本方法不自动调用；
     * 界面若要「重启后恢复定时」可在进入落雪时显式调用。
     */
    public boolean restoreSleepTimer() {
        int minutes = sleepTimerMinutesSetting();
        if (minutes <= 0) return false;
        setSleepTimer(minutes);
        return true;
    }

    /** 同 setSleepTimer，毫秒粒度（测试/自定义时长用）；<=0 只取消计时。不写 player.timeoutExit（分钟粒度键）。 */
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

    /** 显式取消定时关闭：取消计时并清除 player.timeoutExit（写空串，官方关状态）。 */
    public void cancelSleepTimer() {
        store().putSetting(KEY_TIMEOUT_EXIT, "");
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

    /**
     * 是否命中 dislike.rules 不喜欢规则（文本，一行一条：歌名@歌手 / 歌名 / @歌手；
     * 歌名或歌手名中本身含 @ 时规则里写 #，匹配时歌曲名里的 @ 也先换成 # 再比，
     * 大小写不敏感、忽略首尾空白，与官方 dislikeManage 一致）。
     */
    public boolean isDislikeRuleMatched(LxSong song) {
        return song != null && DislikeFilter.load(store()).matchesRule(song);
    }

    /** 切歌时是否会跳过这首：dislike id 列表或 dislike.rules 任一命中。 */
    public boolean isSkippedByDislike(LxSong song) {
        return song != null && DislikeFilter.load(store()).isSkipped(song);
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
        refreshModeFromSetting();
        int fromIndex = index;
        // 切歌前存当前曲进度；自动播完切歌时 completed=true，save 内部会跳过（不存队尾位置）
        savePlayProgressInternal();
        DislikeFilter disliked = DislikeFilter.load(store());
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
        persistLastQueue();
        LxSong song = currentSong();
        notifySongChanged();
        if (song == null) return;
        // 目标就是当前曲（队列只剩它可播/随机历史回退到它）：从头播，不 seek 回刚存的进度
        if (target == fromIndex) suppressRestoreOnce = true;
        if (mode == MODE_SINGLE_LOOP && auto && target == index && currentUrl != null
                && !isDislikedAt(index, disliked)) {
            suppressRestoreOnce = true; // 单曲循环从头重播，不 seek 回记住的进度
            startUrl(song, currentUrl);
        } else {
            fetchAndPlay(song);
        }
    }

    private boolean isDislikedAt(int at, DislikeFilter disliked) {
        return at >= 0 && at < queue.size() && disliked.isSkipped(queue.get(at));
    }

    /** 从当前曲之后向前绕一圈找第一首没被不喜欢的（含当前曲本身最后兜底），全不喜欢返回 -1。 */
    private int scanForward(DislikeFilter disliked) {
        for (int step = 1; step <= queue.size(); step++) {
            int candidate = (index + step) % queue.size();
            if (!isDislikedAt(candidate, disliked)) return candidate;
        }
        return -1;
    }

    /** 从当前曲之前向后绕一圈找第一首没被不喜欢的（含当前曲本身最后兜底），全不喜欢返回 -1。 */
    private int scanBackward(DislikeFilter disliked) {
        for (int step = 1; step <= queue.size(); step++) {
            int candidate = (index - step + queue.size() * step) % queue.size();
            if (!isDislikedAt(candidate, disliked)) return candidate;
        }
        return -1;
    }

    /**
     * 随机抽一首没被不喜欢、不同于当前曲、且本轮还没播过的（playedIds）；
     * 全部播过一轮则清空已播集合重新抽（当前曲仍排除）；
     * 只剩当前曲可播返回当前曲，全不喜欢返回 -1。
     */
    private int randomIndex(DislikeFilter disliked) {
        List<Integer> candidates = randomCandidates(disliked, true);
        if (candidates.isEmpty()) {
            candidates = randomCandidates(disliked, false);
            if (!candidates.isEmpty()) {
                playedIds.clear();
                LxSong current = currentSong();
                if (current != null) playedIds.add(playedKey(current, index));
            }
        }
        if (!candidates.isEmpty()) return candidates.get(random.nextInt(candidates.size()));
        return isDislikedAt(index, disliked) ? -1 : index;
    }

    private List<Integer> randomCandidates(DislikeFilter disliked, boolean excludePlayed) {
        List<Integer> candidates = new ArrayList<>();
        for (int i = 0; i < queue.size(); i++) {
            if (i == index || isDislikedAt(i, disliked)) continue;
            if (excludePlayed && playedIds.contains(playedKey(queue.get(i), i))) continue;
            candidates.add(i);
        }
        return candidates;
    }

    private static String playedKey(LxSong song, int at) {
        String id = LxStore.songId(song);
        return id.isEmpty() ? "idx:" + at : id;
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
        playedIds.add(playedKey(song, index));
        // player.cacheSize / player.isEnableAudioOffload：现读存键，但 MediaPlayer 没有
        // 磁盘缓存（ExoPlayer SimpleCache）与音频卸载（ExoPlayer AudioOffload）对应 API，
        // 直链流式播放无法应用；仅记录日志，换 Exo 内核时再接。读取入口见 cacheSizeMb()/isAudioOffloadEnabled()。
        Log.d(TAG, "cacheSize=" + cacheSizeMb() + "MiB audioOffload=" + isAudioOffloadEnabled()
                + " (MediaPlayer 不支持，仅存键)");
        // 记住播放进度：同歌且有存档位置则 prepared 后 seek（单曲循环/重播已由 suppressRestoreOnce 排除）
        final int restoreMs = suppressRestoreOnce ? 0 : savedPositionFor(song);
        suppressRestoreOnce = false;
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
            // SAF 目录本地歌是 content://，setDataSource(String) 不支持该 scheme，走 Uri 重载
            if (url.startsWith("content://")) player.setDataSource(context, Uri.parse(url));
            else player.setDataSource(url);
            player.setOnPreparedListener(mp -> {
                if (gen != generation) return;
                prepared = true;
                if (restoreMs > 0) {
                    try {
                        int duration = mp.getDuration();
                        if (duration <= 0 || restoreMs < duration - 1000) mp.seekTo(restoreMs);
                    } catch (Exception ignored) {
                    }
                }
                if (sleepPausePending) {
                    // 定时关闭在 prepare 期间到时：备好但不自动开播
                    sleepPausePending = false;
                    playing = false;
                    notifyPlayState();
                    return;
                }
                mp.start();
                playing = true;
                applyPlaybackRate();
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
        savePlayProgressInternal(); // 暂停时存进度（须在 pause 前取位置，isSavePlayTime 开时）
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
            applyPlaybackRate();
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
        // player.isHandleAudioFocus 关：不请求音频焦点（其它应用出声时不自动暂停），
        // 并放弃此前可能已持有的焦点；回调里也现读该键，播放中关掉立即不再响应。
        if (!settingBoolean(KEY_HANDLE_AUDIO_FOCUS, true)) {
            abandonFocus();
            resumeOnFocusGain = false;
            return;
        }
        if (audioManager == null) {
            audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        }
        if (audioManager == null) return;
        AudioManager.OnAudioFocusChangeListener listener = change -> runOnMain(() -> {
            if (!settingBoolean(KEY_HANDLE_AUDIO_FOCUS, true)) return;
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

    // ---------- 设置：记住进度 / 恢复队列 / 缓存与卸载存键 ----------

    private boolean settingBoolean(String key, boolean def) {
        try {
            return store().getSettingBoolean(key, def);
        } catch (Exception e) {
            return def;
        }
    }

    /**
     * 立即保存当前播放进度（player.isSavePlayTime 开时才真正写）：
     * player.savedSong=songId、player.savedPosition=毫秒。
     * 暂停/切歌/停止内部已自动调用；界面/服务销毁时也可显式调用兜底。
     */
    public void savePlayProgress() {
        runOnMain(this::savePlayProgressInternal);
    }

    private void savePlayProgressInternal() {
        try {
            if (!settingBoolean(KEY_SAVE_PLAY_TIME, false)) return;
            LxSong song = currentSong();
            if (song == null || player == null || !prepared || completed) return;
            String id = LxStore.songId(song);
            if (id.isEmpty()) return;
            int position = getPosition();
            int duration = getDuration();
            if (position <= 0) return;
            if (duration > 0 && position >= duration - 1000) return; // 已近播完，不存队尾位置
            store().putSetting(KEY_SAVED_SONG, id);
            store().putSetting(KEY_SAVED_POSITION, (long) position);
        } catch (Exception ignored) {
        }
    }

    /** 这首歌记住的进度毫秒；未开 isSavePlayTime / 不是存档那首 / 无存档返回 0。 */
    private int savedPositionFor(LxSong song) {
        try {
            if (song == null || !settingBoolean(KEY_SAVE_PLAY_TIME, false)) return 0;
            String id = LxStore.songId(song);
            if (id.isEmpty() || !id.equals(store().getSettingString(KEY_SAVED_SONG, ""))) return 0;
            long position = store().getSettingLong(KEY_SAVED_POSITION, 0);
            return position > 0 ? (int) Math.min(position, Integer.MAX_VALUE) : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * 恢复上次播放队列（player.lastQueue/lastIndex），是否自动开播按
     * player.startupAutoPlay 设置。供 LxActivity 进入落雪时调用一次：
     * 须在 setUrlProvider 之后调用（自动开播要经 provider 取链），主线程调用。
     * 已有队列（正在播/已恢复）或无存档时返回 false 不动现状；
     * 恢复成功返回 true（autoPlay 关时只摆好队列与当前曲，不出声，点播放继续，
     * 且 isSavePlayTime 开时同歌会 seek 回记住的进度）。
     */
    public boolean restoreLastQueue() {
        return restoreLastQueue(settingBoolean(KEY_STARTUP_AUTO_PLAY, false));
    }

    /** 同 restoreLastQueue()，autoPlay 由调用方决定。 */
    public boolean restoreLastQueue(boolean autoPlay) {
        if (!queue.isEmpty()) return false;
        List<LxSong> songs = new ArrayList<>();
        int at = 0;
        try {
            String json = store().getSettingString(KEY_LAST_QUEUE, "");
            if (json == null || json.trim().isEmpty()) return false;
            JsonElement root = JsonParser.parseString(json);
            if (!root.isJsonArray()) return false;
            for (JsonElement el : root.getAsJsonArray()) {
                if (el.isJsonObject()) songs.add(songFromJson(el.getAsJsonObject()));
            }
            at = store().getSettingInt(KEY_LAST_INDEX, 0);
        } catch (Exception e) {
            return false;
        }
        if (songs.isEmpty()) return false;
        final int target = clamp(at, 0, songs.size() - 1);
        runOnMain(() -> {
            if (!queue.isEmpty()) return; // 与上面的检查之间已被点歌填充，不覆盖
            setQueue(songs, target); // 内部已 notifySongChanged，界面可据此显示恢复的当前曲
            if (autoPlay) playCurrent();
        });
        return true;
    }

    /** 队列/下标变化时持久化上次队列：player.lastQueue(JSON 数组字符串)+lastIndex+lastSong(songId)。 */
    private void persistLastQueue() {
        try {
            if (queue.isEmpty() || index < 0 || index >= MAX_PERSIST_QUEUE) return;
            String sig = queueSignature(queue);
            LxSong current = currentSong();
            if (!sig.equals(lastPersistedQueueSig)) {
                JsonArray arr = new JsonArray();
                int limit = Math.min(queue.size(), MAX_PERSIST_QUEUE);
                for (int i = 0; i < limit; i++) arr.add(songToJson(queue.get(i)));
                store().putSetting(KEY_LAST_QUEUE, arr.toString());
                lastPersistedQueueSig = sig;
            }
            store().putSetting(KEY_LAST_INDEX, (long) index);
            store().putSetting(KEY_LAST_SONG, current == null ? "" : LxStore.songId(current));
        } catch (Exception ignored) {
        }
    }

    private static String queueSignature(List<LxSong> songs) {
        if (songs == null || songs.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (LxSong song : songs) sb.append(LxStore.songId(song)).append(';');
        return songs.size() + ":" + sb.toString().hashCode();
    }

    // 歌曲 JSON 字段与 LxActivity.songToJson 同约定（name/singer/.../hashes），lastQueue 自包含读写
    private static JsonObject songToJson(LxSong song) {
        JsonObject obj = new JsonObject();
        obj.addProperty("name", safe(song.name));
        obj.addProperty("singer", safe(song.singer));
        obj.addProperty("albumName", safe(song.albumName));
        obj.addProperty("albumId", safe(song.albumId));
        obj.addProperty("source", safe(song.source));
        obj.addProperty("songmid", safe(song.songmid));
        obj.addProperty("hash", safe(song.hash));
        obj.addProperty("duration", song.duration);
        obj.addProperty("img", safe(song.img));
        obj.addProperty("types", safe(song.types));
        if (song.hashes != null && !song.hashes.isEmpty()) {
            JsonObject hashes = new JsonObject();
            for (Map.Entry<String, String> entry : song.hashes.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    hashes.addProperty(entry.getKey(), entry.getValue());
                }
            }
            obj.add("hashes", hashes);
        }
        return obj;
    }

    private static LxSong songFromJson(JsonObject obj) {
        LxSong song = new LxSong();
        song.name = jsonStr(obj, "name");
        song.singer = jsonStr(obj, "singer");
        song.albumName = jsonStr(obj, "albumName");
        song.albumId = jsonStr(obj, "albumId");
        song.source = jsonStr(obj, "source");
        song.songmid = jsonStr(obj, "songmid");
        song.hash = jsonStr(obj, "hash");
        song.img = jsonStr(obj, "img");
        song.types = jsonStr(obj, "types");
        try {
            if (obj.has("hashes") && obj.get("hashes").isJsonObject()) {
                JsonObject hashes = obj.getAsJsonObject("hashes");
                for (String key : hashes.keySet()) song.putHash(key, jsonStr(hashes, key));
            }
        } catch (Exception ignored) {
        }
        try {
            if (obj.has("duration")) song.duration = obj.get("duration").getAsInt();
        } catch (Exception ignored) {
        }
        return song;
    }

    private static String jsonStr(JsonObject obj, String key) {
        try {
            return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : "";
        } catch (Exception e) {
            return "";
        }
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    /**
     * player.cacheSize 最大缓存 MiB（官方字符串键，默认 '1024'；空/0/负数/非数字=0 禁用缓存）。
     * MediaPlayer 无磁盘缓存 API，此值目前仅存键读取、不实际限缓存，见 startUrl 注释。
     */
    public int cacheSizeMb() {
        try {
            String value = store().getSettingString(KEY_CACHE_SIZE, "1024");
            if (value == null || value.trim().isEmpty()) return 0;
            long mb = Long.parseLong(value.trim());
            if (mb <= 0) return 0;
            return (int) Math.min(mb, Integer.MAX_VALUE);
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * player.isEnableAudioOffload 是否启用音频卸载（默认 false）。
     * MediaPlayer 无音频卸载 API，此值目前仅存键读取，见 startUrl 注释。
     */
    public boolean isAudioOffloadEnabled() {
        return settingBoolean(KEY_AUDIO_OFFLOAD, false);
    }

    /**
     * 不喜欢过滤器：dislike id 集合 + dislike.rules 规则（歌名@歌手/歌名/@歌手）合并判断。
     * 规则解析与官方 dislikeManage 一致：按行拆、首个 @ 分歌名/歌手、名字中 @ 写 #、
     * 归一化为小写去首尾空白后精确匹配（非模糊/子串）。
     */
    private static class DislikeFilter {
        private final Set<String> ids;
        private final Set<String> nameAndSinger = new HashSet<>(); // "歌名@歌手"
        private final Set<String> musicNames = new HashSet<>();    // 仅歌名
        private final Set<String> singerNames = new HashSet<>();   // 仅歌手

        private DislikeFilter(Set<String> ids) {
            this.ids = ids;
        }

        static DislikeFilter load(LxStore store) {
            DislikeFilter filter = new DislikeFilter(store.loadDislikeIds());
            try {
                String rules = store.getSettingString(KEY_DISLIKE_RULES, "");
                if (rules != null) {
                    for (String line : rules.split("\r?\n")) {
                        if (line == null || line.trim().isEmpty()) continue;
                        int at = line.indexOf('@');
                        String name = at < 0 ? line : line.substring(0, at);
                        String singer = at < 0 ? "" : line.substring(at + 1);
                        name = normalize(name);
                        singer = normalize(singer);
                        if (!name.isEmpty() && !singer.isEmpty()) {
                            filter.nameAndSinger.add(name + "@" + singer);
                        } else if (!name.isEmpty()) {
                            filter.musicNames.add(name);
                        } else if (!singer.isEmpty()) {
                            filter.singerNames.add(singer);
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            return filter;
        }

        boolean matchesRule(LxSong song) {
            if (musicNames.isEmpty() && singerNames.isEmpty() && nameAndSinger.isEmpty()) return false;
            String name = normalize(song.name);
            String singer = normalize(song.singer);
            return musicNames.contains(name)
                    || singerNames.contains(singer)
                    || nameAndSinger.contains(name + "@" + singer);
        }

        boolean isSkipped(LxSong song) {
            String id = LxStore.songId(song);
            if (!id.isEmpty() && ids.contains(id)) return true;
            return matchesRule(song);
        }

        /** 归一化：名字中的 @ 换成 #（与规则写法对齐）、小写、去首尾空白。 */
        private static String normalize(String value) {
            return value == null ? "" : value.replace('@', '#').trim().toLowerCase(Locale.ROOT);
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
