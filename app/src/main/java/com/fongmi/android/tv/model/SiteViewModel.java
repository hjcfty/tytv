package com.fongmi.android.tv.model;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.api.SiteApi;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.exception.ExtractException;
import com.fongmi.android.tv.player.Source;
import com.fongmi.android.tv.player.karaoke.KaraokeResult;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.setting.SiteBlockSetting;
import com.fongmi.android.tv.setting.SiteHealthStore;
import com.fongmi.android.tv.utils.Task;
import com.google.common.util.concurrent.FluentFuture;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.ListeningExecutorService;
import com.google.common.util.concurrent.MoreExecutors;

import java.util.EnumMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

public class SiteViewModel extends ViewModel {

    private final MutableLiveData<Result> result;
    private final MutableLiveData<Result> player;
    private final MutableLiveData<Result> search;
    private final MutableLiveData<SearchProgress> searchProgress;
    private final MutableLiveData<Result> action;

    private final Map<TaskType, ListenableFuture<?>> futures;
    private final Map<TaskType, AtomicInteger> taskIds;
    private final List<Future<?>> searchFuture;
    private final ListeningExecutorService playerExecutor;
    private final ListeningExecutorService isolatedPlayerExecutor;
    private final AtomicInteger searchEpoch;
    private final Object searchLock;
    private final Object isolatedPlayerLock;
    private final AtomicInteger isolatedPlayerId;
    private ListeningExecutorService searchExecutor;
    // 快速换源守卫（摘上游 #682）：播放取流按 owner 绑定提取器，旧 owner 的迟到
    // 结果在 Source.fetch 返回后即作废；activePlayerResultId 标记当前已发布结果。
    private final Object playerLifecycleLock = new Object();
    private final AtomicLong activePlayerSourceOwner = new AtomicLong(0L);
    private final AtomicLong boundPlayerSourceOwner = new AtomicLong(0L);
    private volatile int activePlayerResultId;
    private ListenableFuture<Result> isolatedPlayerFuture;
    private KaraokeResult karaokeResult;
    private int karaokeResultAction;
    /**
     * onCleared() 会用 shutdownNow() 终止两个串行执行器。此后任何 submit 都会抛
     * RejectedExecutionException，并顺着宿主（播放页、阅读器）的调用栈冒出去打崩 App。
     * 清理后的提交一律降级为「本次请求作废」：调用方拿到取消结果或直接不发请求，
     * 宿主不再需要为 ViewModel 的生命周期兜异常。
     */
    private volatile boolean cleared;

    public SiteViewModel() {
        result = new MutableLiveData<>();
        player = new MutableLiveData<>();
        search = new MutableLiveData<>();
        searchProgress = new MutableLiveData<>();
        action = new MutableLiveData<>();
        searchEpoch = new AtomicInteger(0);
        searchFuture = new CopyOnWriteArrayList<>();
        searchLock = new Object();
        // Player spiders can share a loopback proxy and may ignore interruption.
        // Keep resolutions serial so a canceled source fully exits before the next starts.
        playerExecutor = MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor());
        // The queue resolver must not share the foreground PLAYER slot: a late next-item
        // result must never replace or cancel the item the user explicitly selected.
        isolatedPlayerExecutor = MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor());
        isolatedPlayerLock = new Object();
        isolatedPlayerId = new AtomicInteger(0);
        futures = new EnumMap<>(TaskType.class);
        taskIds = new EnumMap<>(TaskType.class);
        for (TaskType type : TaskType.values()) taskIds.put(type, new AtomicInteger(0));
    }

    public LiveData<Result> getResult() {
        return result;
    }

    public LiveData<Result> getPlayer() {
        return player;
    }

    public LiveData<Result> getSearch() {
        return search;
    }

    public LiveData<SearchProgress> getSearchProgress() {
        return searchProgress;
    }

    public LiveData<Result> getAction() {
        return action;
    }

    public KaraokeResult getKaraokeResult() {
        return karaokeResult;
    }

    public int getKaraokeResultAction() {
        return karaokeResultAction;
    }

    public void setKaraokeResult(KaraokeResult result, int action) {
        karaokeResult = result;
        karaokeResultAction = action;
    }

    public void clearKaraokeResult() {
        karaokeResult = null;
        karaokeResultAction = 0;
    }

    public SiteViewModel init() {
        search.setValue(null);
        searchProgress.setValue(null);
        result.setValue(null);
        player.setValue(null);
        action.setValue(null);
        return this;
    }

    public void homeContent() {
        // 先捕获当前 home 再提交，排队期间 home 被换掉也不会加载错源。
        com.fongmi.android.tv.bean.Site home = VodConfig.get().getHome();
        execute(TaskType.RESULT, result, () -> SiteApi.homeContent(home));
    }

    public void categoryContent(String key, String tid, String page, boolean filter, HashMap<String, String> extend) {
        execute(TaskType.RESULT, result, () -> SiteApi.categoryContent(key, tid, page, filter, extend));
    }

    public void action(String key, String act) {
        execute(TaskType.ACTION, action, () -> SiteApi.action(key, act));
    }

    public void detailContent(String key, String id) {
        detailContent(key, id, false);
    }

    public void detailContent(String key, String id, boolean refresh) {
        execute(TaskType.RESULT, result, () -> SiteApi.detailContent(key, id, refresh));
    }

    public void playerContent(String key, String flag, String id) {
        execute(TaskType.PLAYER, player, () -> SiteApi.playerContent(key, flag, id));
    }

    /** 按指定内核取播放地址：取址要按内核区分线路，所以内核必须显式传入而不是读全局默认。 */
    public void playerContent(String key, String flag, String id, int playerType) {
        execute(TaskType.PLAYER, player, () -> SiteApi.playerContent(key, flag, id, playerType));
    }

    /**
     * 换条目时使旧取流请求失效；LiveData 消费方只接受下一次请求或空值。
     */
    public void cancelPlayerContent() {
        // 只作废待发结果，不停提取器：正在播的流（如迅雷）要等新结果发布才换，
        // 换线路不自动播放时旧流还要继续播。停提取器走 stopPlayer()。
        taskIds.get(TaskType.PLAYER).incrementAndGet();
        activePlayerResultId = 0;
        ListenableFuture<?> future = futures.get(TaskType.PLAYER);
        if (future != null) future.cancel(true);
        player.setValue(null);
        futures.remove(TaskType.PLAYER);
    }

    public int getCurrentTaskIdForResult() {
        return Objects.requireNonNull(taskIds.get(TaskType.RESULT)).get();
    }

    public int getCurrentPlayerTaskId() {
        return Objects.requireNonNull(taskIds.get(TaskType.PLAYER)).get();
    }

    /** 当前任务已发布的结果；任务已换代时返回 null，迟到旧结果不得再被消费。 */
    public Result getActivePlayerValue() {
        int currentId = getCurrentPlayerTaskId();
        return activePlayerResultId != 0 && activePlayerResultId == currentId ? player.getValue() : null;
    }

    /** 详情请求作废：快速切源/切集时旧详情迟到结果不串新页面。 */
    public void cancelDetailContent() {
        Objects.requireNonNull(taskIds.get(TaskType.RESULT)).incrementAndGet();
        ListenableFuture<?> future = futures.remove(TaskType.RESULT);
        if (future != null) future.cancel(true);
    }

    /** 离开当前条目（切到另一部）时连提取器一起停，旧取流不再占用串行队列。 */
    public void stopPlayer() {
        long pendingOwner;
        long boundOwner;
        synchronized (playerLifecycleLock) {
            pendingOwner = activePlayerSourceOwner.getAndSet(0L);
            boundOwner = boundPlayerSourceOwner.getAndSet(0L);
        }
        cancelPlayerContent();
        if (boundOwner > 0 || pendingOwner > 0) {
            Task.execute(() -> {
                if (boundOwner > 0) Source.get().stopIfOwner(boundOwner);
                if (pendingOwner > 0 && pendingOwner != boundOwner) Source.get().stopIfOwner(pendingOwner);
            });
        }
    }

    private Callable<Result> ownedPlayerTask(int currentId, Callable<Result> callable) {
        long sourceOwner = Source.get().nextOwner();
        activePlayerSourceOwner.set(sourceOwner);
        Source.get().activateOwner(sourceOwner);
        return () -> {
            synchronized (playerLifecycleLock) {
                if (getCurrentPlayerTaskId() != currentId || activePlayerSourceOwner.get() != sourceOwner) {
                    throw new CancellationException("Playback task superseded");
                }
                Source.get().bindOwner(sourceOwner);
                boundPlayerSourceOwner.set(sourceOwner);
            }
            try {
                return callable.call();
            } finally {
                Source.get().clearOwnerBinding();
            }
        };
    }

    /**
     * Resolves one future episode without touching the foreground PLAYER LiveData/future.
     *
     * <p>There is deliberately only one isolated request at a time.  Spider implementations
     * may share a loopback proxy and may not stop immediately on interruption, so a dedicated
     * serial executor gives cancellation a safe boundary without allowing it to interfere with
     * the user's current selection.</p>
     */
    public ListenableFuture<Result> playerContentIsolated(
            String key,
            String flag,
            String id,
            int playerType,
            Consumer<Result> onSuccess,
            Consumer<Throwable> onError) {
        if (cleared) return cancelledFuture();
        int requestId = isolatedPlayerId.incrementAndGet();
        cancelIsolatedFuture();
        FluentFuture<Result> future;
        try {
            future = FluentFuture.from(isolatedPlayerExecutor.submit(
                    () -> SiteApi.playerContentIsolated(key, flag, id, playerType)))
                    .withTimeout(Constant.TIMEOUT_VOD, TimeUnit.MILLISECONDS, Task.scheduler());
        } catch (RejectedExecutionException e) {
            // 与 onCleared() 的竞态窗口：执行器已终止，本次请求作废即可。
            return cancelledFuture();
        }
        synchronized (isolatedPlayerLock) {
            isolatedPlayerFuture = future;
        }
        future.addCallback(Task.callback(
                value -> App.post(() -> {
                    if (!isCurrentIsolatedRequest(requestId, future)) return;
                    if (onSuccess != null) onSuccess.accept(value);
                    clearIsolatedFuture(requestId, future);
                }),
                error -> {
                    if (error instanceof CancellationException) return;
                    App.post(() -> {
                        if (!isCurrentIsolatedRequest(requestId, future)) return;
                        if (onError != null) onError.accept(error);
                        clearIsolatedFuture(requestId, future);
                    });
                }
        ), MoreExecutors.directExecutor());
        return future;
    }

    /** 已取消的占位 future：让「ViewModel 已清理」与「请求已作废」在调用方看来是同一件事。 */
    private ListenableFuture<Result> cancelledFuture() {
        return Futures.immediateCancelledFuture();
    }

    /** Cancels only the outstanding next-item resolver, leaving the foreground PLAYER request intact. */
    public void cancelPlayerContentIsolated() {
        isolatedPlayerId.incrementAndGet();
        cancelIsolatedFuture();
    }

    private void cancelIsolatedFuture() {
        ListenableFuture<Result> future;
        synchronized (isolatedPlayerLock) {
            future = isolatedPlayerFuture;
            isolatedPlayerFuture = null;
        }
        if (future != null) future.cancel(true);
    }

    private boolean isCurrentIsolatedRequest(int requestId, ListenableFuture<Result> future) {
        synchronized (isolatedPlayerLock) {
            return isolatedPlayerId.get() == requestId && isolatedPlayerFuture == future;
        }
    }

    private void clearIsolatedFuture(int requestId, ListenableFuture<Result> future) {
        synchronized (isolatedPlayerLock) {
            if (isolatedPlayerId.get() == requestId && isolatedPlayerFuture == future) isolatedPlayerFuture = null;
        }
    }

    public void searchContent(Site site, String keyword, boolean quick, String page) {
        long start = System.currentTimeMillis();
        execute(TaskType.RESULT, result, SearchTask.create(site, keyword, quick, page),
                result -> SiteHealthStore.recordSearch(site, true, result.getList().size(), System.currentTimeMillis() - start, ""),
                error -> SiteHealthStore.recordSearch(site, false, 0, System.currentTimeMillis() - start, error.getMessage()));
    }

    public void searchContent(List<Site> sites, String keyword, boolean quick) {
        synchronized (searchLock) {
            // 清理后不再新建搜索执行器：否则会为已死的 ViewModel 起一批无人接收的搜索。
            if (cleared) return;
            int epoch = stopSearchLocked();
            List<Site> tasks = new ArrayList<>();
            for (Site site : sites) {
                if (quick && !site.isQuickSearch()) continue;
                tasks.add(site);
            }
            int total = tasks.size();
            AtomicInteger completed = new AtomicInteger();
            searchProgress.postValue(SearchProgress.start(total));
            // A site spider may ignore interruption after its timeout. Isolate every
            // generation so an uncooperative old worker cannot starve the next search;
            // shutdownNow() remains best-effort because the JVM cannot forcibly stop it.
            ListeningExecutorService executor = searchExecutor = Task.newSearchExecutor(Setting.getSearchThread());
            for (Site site : tasks) {
                long start = System.currentTimeMillis();
                FluentFuture<Result> future = FluentFuture.from(executor.submit(SearchTask.create(site, keyword, quick))).withTimeout(Constant.TIMEOUT_SEARCH, TimeUnit.MILLISECONDS, Task.scheduler());
                searchFuture.add(future);
                future.addCallback(Task.callback(
                        result -> {
                            if (searchEpoch.get() != epoch) return;
                            SiteHealthStore.recordSearch(site, true, result.getList().size(), System.currentTimeMillis() - start, "");
                            postSearchResult(epoch, result);
                            postSearchProgress(epoch, completed, total);
                        },
                        error -> {
                            if (searchEpoch.get() != epoch) return;
                            if (error instanceof CancellationException) return;
                            SiteHealthStore.recordSearch(site, false, 0, System.currentTimeMillis() - start, error.getMessage());
                            postSearchProgress(epoch, completed, total);
                            error.printStackTrace();
                        }
                ), MoreExecutors.directExecutor());
            }
        }
    }

    private void postSearchResult(int epoch, Result result) {
        App.post(() -> {
            if (searchEpoch.get() == epoch) search.setValue(result);
        });
    }

    private void postSearchProgress(int epoch, AtomicInteger completed, int total) {
        if (searchEpoch.get() != epoch) return;
        searchProgress.postValue(SearchProgress.of(completed.incrementAndGet(), total));
    }

    private void execute(TaskType type, MutableLiveData<Result> liveData, Callable<Result> callable) {
        execute(type, liveData, callable, null, null);
    }

    private void execute(TaskType type, MutableLiveData<Result> liveData, Callable<Result> callable, Consumer<Result> onSuccess, Consumer<Throwable> onError) {
        if (cleared) return;
        AtomicInteger taskId = Objects.requireNonNull(taskIds.get(type));
        int currentId = taskId.incrementAndGet();
        ListenableFuture<?> old = futures.get(type);
        if (old != null) old.cancel(true);
        ListeningExecutorService executor = type == TaskType.PLAYER ? playerExecutor : Task.executor();
        Callable<Result> task = type == TaskType.PLAYER ? ownedPlayerTask(currentId, callable) : callable;
        FluentFuture<Result> future;
        try {
            future = FluentFuture.from(executor.submit(task)).withTimeout(Constant.TIMEOUT_VOD, TimeUnit.MILLISECONDS, Task.scheduler());
        } catch (RejectedExecutionException e) {
            // 与 onCleared() 的竞态窗口：执行器已终止，本次请求作废即可。
            return;
        }
        futures.put(type, future);
        future.addCallback(Task.callback(
                result -> {
                    if (taskId.get() != currentId) return;
                    if (type != TaskType.PLAYER && onSuccess != null) onSuccess.accept(result);
                    // 主线程投递时再校验一代：回调通过校验后、投递执行前快速换源，
                    // 旧结果（首页/分类/详情/播放）不得再串进新页面。
                    App.post(() -> {
                        if (taskId.get() != currentId) return;
                        if (type == TaskType.PLAYER) {
                            if (onSuccess != null) onSuccess.accept(result);
                            activePlayerResultId = currentId;
                        }
                        liveData.setValue(result);
                    });
                },
                error -> {
                    if (taskId.get() != currentId) return;
                    if (error instanceof CancellationException) return;
                    Result failure = error instanceof ExtractException ? Result.error(error.getMessage()) : Result.empty();
                    if (type != TaskType.PLAYER && onError != null) onError.accept(error);
                    App.post(() -> {
                        if (taskId.get() != currentId) return;
                        if (type == TaskType.PLAYER) {
                            if (onError != null) onError.accept(error);
                            activePlayerResultId = currentId;
                        }
                        liveData.setValue(failure);
                    });
                    error.printStackTrace();
                }
        ), MoreExecutors.directExecutor());
    }

    public int stopSearch() {
        synchronized (searchLock) {
            return stopSearchLocked();
        }
    }

    private int stopSearchLocked() {
        int epoch = searchEpoch.incrementAndGet();
        searchFuture.forEach(future -> future.cancel(true));
        searchFuture.clear();
        if (searchExecutor != null) {
            searchExecutor.shutdownNow();
            searchExecutor = null;
        }
        return epoch;
    }

    @Override
    protected void onCleared() {
        super.onCleared();
        // 必须先置位再关池：反过来会留下「池已终止但 cleared=false」的窗口。
        cleared = true;
        stopSearch();
        stopPlayer();
        futures.values().forEach(future -> future.cancel(true));
        cancelPlayerContentIsolated();
        playerExecutor.shutdownNow();
        isolatedPlayerExecutor.shutdownNow();
    }

    private enum TaskType {RESULT, PLAYER, ACTION}
}
