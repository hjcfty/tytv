package com.fongmi.android.tv.api.config;

import android.text.TextUtils;

import androidx.appcompat.app.AlertDialog;

import com.cfty.tv.app.LocalSiteFactory;
import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.CatSource;
import com.fongmi.android.tv.api.CspWarmup;
import com.fongmi.android.tv.api.Decoder;
import com.fongmi.android.tv.api.TmdbSourceCredentialIngress;
import com.fongmi.android.tv.api.loader.BaseLoader;
import com.fongmi.android.tv.api.loader.ModuleBridge;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.bean.Depot;
import com.fongmi.android.tv.bean.GroupRule;
import com.fongmi.android.tv.bean.HlsAdRule;
import com.fongmi.android.tv.bean.Parse;
import com.fongmi.android.tv.bean.Rule;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.TmdbConfig;
import com.fongmi.android.tv.event.ConfigEvent;
import com.fongmi.android.tv.event.RefreshEvent;
import com.fongmi.android.tv.impl.Callback;
import com.fongmi.android.tv.setting.CustomCspSetting;
import com.fongmi.android.tv.setting.InterfaceFailoverPolicy;
import com.fongmi.android.tv.setting.InterfaceFailoverState;
import com.fongmi.android.tv.setting.InterfaceOrderStore;
import com.fongmi.android.tv.setting.GroupRuleConfig;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.theme.WebHtvAlertDialogBuilder;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.UrlUtil;
import com.fongmi.android.tv.web.ext.WebHomeExtensionRegistry;
import com.github.catvod.bean.Doh;
import com.github.catvod.bean.Header;
import com.github.catvod.bean.Proxy;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.utils.Json;
import com.github.catvod.utils.Path;
import com.google.gson.JsonObject;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

public class VodConfig extends BaseConfig {

    private static final String TAG = VodConfig.class.getSimpleName();

    private Site home;
    private String wall;
    private Parse parse;
    private List<Doh> doh;
    private List<Rule> rules;
    private List<HlsAdRule> hlsRules;
    private List<Site> sites;
    private List<String> ads;
    private List<String> flags;
    private List<Parse> parses;
    private volatile FailoverRound failoverRound;
    /** 延迟清站：新配置拉取并校验通过后才清旧站，失败旧配置原样保留（py/json 同路）。 */
    private volatile boolean clearBeforeParse;
    /** 上次成功解析的配置地址与文本：重拉内容没变就不清站重解析，页面无感。 */
    private volatile String lastLoadedUrl = "";
    private volatile String lastLoadedJson = "";
    private volatile AlertDialog failoverDialog;
    /** 天扬应用抽源的来源顶层环境（按命名空间作用域，当前 home 是该本地源时才生效）。 */
    private volatile LocalEnv localEnv;
    /** 本地源聚合搜索的临时站（按 key 找回供详情/播放，不进接口站源表）。 */
    private volatile Map<String, Site> localSearchSites = Collections.emptyMap();
    /** headers/proxy/hosts 走 OkHttp 全局累加，按来源环境哈希去重只加一次。 */
    private final Set<String> appliedLocalEnvHashes = Collections.synchronizedSet(new HashSet<>());

    private static final class LocalEnv {
        String namespace = "";
        List<Rule> rules;
        List<HlsAdRule> hlsRules;
        List<Doh> doh;
        List<String> flags;
        List<String> ads;
        List<Parse> parses;
        Parse parse;
    }

    /**
     * 应用抽源来源接口的顶层环境。rules/doh/parses/ads/flags 只在当前 home 是该命名空间
     * 本地源时由 getter 返回，切回接口站自动失效，不改当前点播配置本身；
     * headers/proxy/hosts 是 OkHttp 全局累加（host 作用域），按环境哈希去重只加一次。
     * 调用方须在后台线程（fetchArray 可能拉远程数组）。
     */
    public void setLocalEnvironment(String namespace, JsonObject env) {
        if (TextUtils.isEmpty(namespace) || env == null || env.size() == 0) {
            localEnv = null;
            return;
        }
        LocalEnv local = new LocalEnv();
        local.namespace = namespace;
        if (env.has("rules")) local.rules = Rule.arrayFrom(fetchArray(env, "rules"));
        if (env.has("hlsRules")) local.hlsRules = HlsAdRule.arrayFrom(fetchArray(env, "hlsRules"));
        if (env.has("doh")) local.doh = Doh.arrayFrom(fetchArray(env, "doh"));
        if (env.has("flags")) local.flags = Json.safeListString(env, "flags");
        if (env.has("ads")) local.ads = Json.safeListString(env, "ads");
        if (env.has("parses")) {
            local.parses = Json.safeListElement(env, "parses").stream().map(Parse::objectFrom).distinct().collect(Collectors.toCollection(ArrayList::new));
            if (!local.parses.isEmpty()) local.parses.add(0, Parse.god());
            local.parse = local.parses.isEmpty() ? null : local.parses.get(0);
        }
        String hash = namespace + "|" + env.toString().hashCode();
        if (appliedLocalEnvHashes.add(hash)) {
            if (env.has("headers")) setHeaders(Header.arrayFrom(fetchArray(env, "headers")));
            if (env.has("proxy")) setProxy(Proxy.arrayFrom(fetchArray(env, "proxy")));
            if (env.has("hosts")) setHosts(Json.safeListString(env, "hosts"));
        }
        localEnv = local;
        RuleConfig.get().invalidate();
        HlsRuleConfig.invalidate();
        SpiderDebug.log("ty-local", "local env applied namespace=%s rules=%s doh=%s parses=%s ads=%s",
                namespace, local.rules == null ? -1 : local.rules.size(),
                local.doh == null ? -1 : local.doh.size(),
                local.parses == null ? -1 : local.parses.size(),
                local.ads == null ? -1 : local.ads.size());
    }

    private LocalEnv activeLocalEnv() {
        LocalEnv local = localEnv;
        if (local == null || home == null) return null;
        return local.namespace.equals(home.getNamespace()) ? local : null;
    }

    public static VodConfig get() {
        return Loader.INSTANCE;
    }

    public static int getCid() {
        return get().getConfig().getId();
    }

    public static String getUrl() {
        return get().getConfig().getUrl();
    }

    public static String getDesc() {
        return get().getConfig().getDesc();
    }

    public static int getHomeIndex() {
        return get().getSites().indexOf(get().getHome());
    }

    public static boolean hasParse() {
        return !get().getParses().isEmpty();
    }

    public static void load(Config config, Callback callback) {
        get().startNewLoad(config, callback, "vod-config-load");
    }

    public static void selectConfig(Config config, Callback callback) {
        if (config == null) return;
        get().startNewLoad(config, callback, "vod-config-select");
    }

    public static void cancelFailover() {
        get().stopFailover();
    }

    private void startNewLoad(Config config, Callback callback, String reason) {
        abandonFailover();
        // 先拉后清：新配置校验通过才清旧站，拉失败旧站源照常用，不晾空列表。
        clearBeforeParse = true;
        config(config);
        super.load(callback);
    }

    @Override
    public void load(Callback callback) {
        abandonFailover();
        clearBeforeParse = true;
        super.load(callback);
    }

    private void loadFailoverAttempt(Config config, Callback callback) {
        clearBeforeParse = true;
        config(config);
        super.load(callback);
    }

    public VodConfig init() {
        return config(Config.vod());
    }

    public VodConfig config(Config config) {
        if (config != null) SubscriptionTmdbCredentialStore.beginSubscription(config.getId(), config.getUrl(), "vod-config");
        this.config = config;
        return this;
    }

    public VodConfig clear() {
        return clear("vod-config-clear");
    }

    public VodConfig clear(String reason) {
        ads = null;
        doh = null;
        home = null;
        wall = null;
        parse = null;
        sites = null;
        flags = null;
        rules = null;
        hlsRules = null;
        parses = null;
        localEnv = null;
        WebHomeExtensionRegistry.get().setGlobalSources(null, "");
        BaseLoader.get().clear(reason);
        RuleConfig.get().invalidate();
        HlsRuleConfig.invalidate();
        GroupRuleConfig.setInterfaceRules(List.of());
        return this;
    }

    @Override
    protected String getTag() {
        return TAG;
    }

    @Override
    protected Config defaultConfig() {
        return Config.vod();
    }

    @Override
    protected void postEvent() {
        if (failoverRound != null) return;
        super.postEvent();
        ConfigEvent.vod();
    }

    @Override
    protected void load(Config config) throws Throwable {
        if (PyConfig.isPyConfig(config.getUrl())) {
            loadPyConfig(config);
            return;
        }
        clearBeforeParse = false;
        boolean cat = CatSource.isBundle(config.getUrl());
        boolean local = isLocalConfig(config.getUrl());
        boolean cacheable = !cat && !local && !isOriginPrivateLoad();
        // 冷启动先用缓存进页面，后台拉新无感替换；已有站源时不碰缓存，旧配置本身就是兜底。
        boolean cacheUsed = cacheable && getSites().isEmpty() && applyCache(config);
        String url;
        String json;
        try {
            if (isOriginPrivateLoad() && !cat && local) {
                // 原源 worker 禁主 Server，file:// 不能经 Server 转 HTTP：直接在私有进程内只读原文件。
                java.io.File file;
                try { file = new java.io.File(java.net.URI.create(config.getUrl())); }
                catch (IllegalArgumentException legacy) { file = com.github.catvod.utils.Path.local(config.getUrl()); }
                if (!file.isFile()) throw new java.io.FileNotFoundException(config.getUrl());
                url = file.toURI().toString();
                json = com.github.catvod.utils.Path.read(file);
            } else {
                url = cat ? CatSource.serve(config.getUrl()) : UrlUtil.convert(config.getUrl());
                json = Decoder.getJson(url, TAG);
            }
        } catch (Throwable e) {
            // 拉失败但缓存已顶上：页面能用，只轻提示，不走失败/故障切换。
            if (cacheUsed && !getSites().isEmpty()) {
                App.post(() -> Notify.show(R.string.config_cache_used));
                return;
            }
            throw e;
        }
        TmdbSourceCredentialIngress.Ingress ingress = TmdbSourceCredentialIngress.extractRootAndStrip(json);
        String sanitized = ingress.getSanitizedJson();
        JsonObject object;
        try {
            object = CatSource.normalize(url, Json.parse(sanitized));
            validateObject(object);
        } catch (Throwable parseFailure) {
            // 第九十九刀：现有解析能处理的一律不问引擎；解析/校验失败才给模块引擎
            // normalizeConfig 一次机会，引擎不接管或结果仍无效就抛原错误，旧站保留。
            String normalized = ModuleBridge.normalizeConfig(sanitized, url);
            if (normalized == null) throw parseFailure;
            object = CatSource.normalize(url, Json.parse(normalized));
            validateObject(object);
            sanitized = normalized;
        }
        // 内容与上次解析的一模一样：不清站、不重解析（本地源 home 也不被顶掉）。
        if (hasSites(object) && !getSites().isEmpty() && config.getUrl().equals(lastLoadedUrl) && sanitized.equals(lastLoadedJson)) {
            if (cacheable && hasSites(object)) ConfigCache.write(VOD, config.getUrl(), sanitized);
            acceptSubscriptionCredential(ingress.getCandidateKey(), config);
            return;
        }
        // 仓库地址（urls）不清站：子配置加载成功时自己延迟清站，失败旧站保留。
        if (!object.has("urls")) {
            clear("vod-config-json");
            BaseLoader.get().awaitClear();
        }
        checkJson(config, object);
        if (!isLoaded()) throw new Exception("VOD sites is empty");
        lastLoadedUrl = config.getUrl();
        lastLoadedJson = sanitized;
        if (cacheable && hasSites(object)) ConfigCache.write(VOD, config.getUrl(), sanitized);
        acceptSubscriptionCredential(ingress.getCandidateKey(), config);
        ModuleBridge.hostReady();
    }

    private static boolean hasSites(JsonObject object) {
        return object.has("sites") && object.get("sites").isJsonArray() && !object.getAsJsonArray("sites").isEmpty();
    }

    /** 清旧站之前先校验形态：msg、无 sites 又非仓库地址的配置直接失败，旧站源保留。 */
    private static void validateObject(JsonObject object) throws Exception {
        if (object.has("msg")) throw new Exception(object.get("msg").getAsString());
        if (!object.has("urls") && !hasSites(object)) throw new Exception("VOD sites is empty");
    }

    /** 用落盘缓存先把站源建起来并通知首页刷新；缓存坏了清掉残局按无缓存处理。 */
    private boolean applyCache(Config config) {
        String cached = ConfigCache.read(VOD, config.getUrl());
        if (TextUtils.isEmpty(cached)) return false;
        try {
            JsonObject object = Json.parse(cached).getAsJsonObject();
            if (!hasSites(object)) return false;
            checkJson(config, object);
            if (!isLoaded()) {
                clear("vod-config-cache-empty");
                return false;
            }
            lastLoadedUrl = config.getUrl();
            lastLoadedJson = cached;
            App.post(RefreshEvent::home);
            return true;
        } catch (Throwable e) {
            clear("vod-config-cache-bad");
            return false;
        }
    }

    /**
     * py 配置：先执行脚本拿到 JSON 并校验形态，全部通过后才清旧站进现有解析。
     * 任一步失败都抛给既有失败路径（提示/故障切换），旧站源与 loader 原样保留、不闪退。
     */
    private void loadPyConfig(Config config) throws Throwable {
        try {
            PyConfig.Result result = PyConfig.execute(config.getUrl(), isOriginPrivateLoad(), TAG);
            TmdbSourceCredentialIngress.Ingress ingress = TmdbSourceCredentialIngress.extractRootAndStrip(result.json());
            JsonObject object = CatSource.normalize(result.baseUrl(), Json.parse(ingress.getSanitizedJson()));
            if (object.has("msg")) throw new Exception(object.get("msg").getAsString());
            boolean depot = object.has("urls");
            boolean hasSites = object.has("sites") && object.get("sites").isJsonArray() && !object.getAsJsonArray("sites").isEmpty();
            if (!depot && !hasSites) throw new Exception("py 配置没有 sites: " + config.getUrl());
            if (clearBeforeParse) {
                clear("vod-config-py");
                clearBeforeParse = false;
                // clear 是异步队列：等它跑完再 parseJar/建站，避免清掉刚加载的新 jar。
                BaseLoader.get().awaitClear();
            }
            checkJson(config, object);
            if (!isLoaded()) throw new Exception("VOD sites is empty");
            acceptSubscriptionCredential(ingress.getCandidateKey(), config);
            ModuleBridge.hostReady();
        } catch (Throwable e) {
            clearBeforeParse = false;
            throw e;
        }
    }

    public void loadOriginConfig(Config origin) throws Throwable {
        if (!com.fongmi.android.tv.playback.origin.OriginSessionBootstrap.isWorker()
                || com.fongmi.android.tv.playback.origin.OriginSessionBootstrap.storage() == null) {
            throw new IllegalStateException("ISOLATION_ERROR: private origin context required");
        }
        setOriginPrivateLoad(true);
        config(origin);
        beforeLoad();
        load(origin);
    }

    private static boolean isLocalConfig(String value) {
        if (TextUtils.isEmpty(value)) return false;
        String trimmed = value.trim();
        if (trimmed.startsWith("file:")) return true;
        return !trimmed.contains("://");
    }

    private static void acceptSubscriptionCredential(String candidateApiKey, Config config) {
        if (candidateApiKey == null || candidateApiKey.isEmpty() || config == null) {
            SpiderDebug.log("tmdb-credential", "config-candidate skip candidate=%s config=%s", candidateApiKey != null && !candidateApiKey.isEmpty(), config != null);
            return;
        }
        boolean userReady = TmdbConfig.objectFrom(Setting.getTmdbConfig()).isReady();
        SubscriptionTmdbCredentialStore.Scope scope = SubscriptionTmdbCredentialStore.currentScope();
        boolean urlMatch = scope.isAvailable() && scope.getConfigUrl().equals(normalizeConfigUrl(config.getUrl()));
        SpiderDebug.log("tmdb-credential", "config-candidate present=true userReady=%s scopeAvailable=%s scopeId=%d configId=%d urlMatch=%s",
                userReady, scope.isAvailable(), scope.getConfigId(), config.getId(), urlMatch);
        if (userReady) {
            SubscriptionTmdbCredentialStore.discardCredential();
            return;
        }
        if (!scope.isAvailable() || scope.getConfigId() != config.getId() || !scope.getConfigUrl().equals(normalizeConfigUrl(config.getUrl()))) return;
        if (TmdbConfig.objectFrom(Setting.getTmdbConfig()).isReady()) {
            SubscriptionTmdbCredentialStore.discardCredential();
            return;
        }
        boolean accepted = SubscriptionTmdbCredentialStore.accept(candidateApiKey, scope.getConfigId(), scope.getConfigUrl(),
                scope.getEpoch(), "subscription-config", config.getUrl());
        SpiderDebug.log("tmdb-credential", "config-candidate accept=%s epoch=%d", accepted, scope.getEpoch());
    }

    private static String normalizeConfigUrl(String value) {
        String normalized = value == null ? "" : value.trim();
        while (normalized.endsWith("/")) normalized = normalized.substring(0, normalized.length() - 1);
        return normalized;
    }

    @Override
    protected boolean isLoaded() {
        return !getSites().isEmpty();
    }

    /** 原源 worker 专用：私有加载模式，禁主 Server／失败切换／主进程副作用。 */
    public static void setOriginPrivateLoad(boolean enabled) {
        BaseConfig.setOriginPrivateLoad(enabled);
    }

    public static boolean isOriginPrivateLoad() {
        return BaseConfig.isOriginPrivateLoad();
    }

    @Override
    protected void beforeLoad() {
        CspWarmup.reset();
    }

    @Override
    protected void onLoadSuccess() {
        if (isOriginPrivateLoad()) return;
        CspWarmup.schedule("vod-config-loaded");
        InterfaceAdRuleLearningService.schedule(getConfig().getDesc(), getConfig().getUrl(), getAds(), getRules());
    }

    private void checkJson(Config config, JsonObject object) throws Throwable {
        if (object.has("msg")) {
            throw new Exception(object.get("msg").getAsString());
        } else if (object.has("urls")) {
            parseDepot(config, object);
        } else {
            parseConfig(config, object);
        }
    }

    private void parseDepot(Config config, JsonObject object) throws Throwable {
        List<Depot> items = Depot.arrayFrom(object.getAsJsonArray("urls").toString());
        List<Config> configs = new ArrayList<>();
        for (Depot item : items) configs.add(Config.find(item, VOD));
        if (configs.isEmpty()) throw new Exception("Depot urls is empty");
        load(this.config = configs.get(0));
        Config.delete(config.getUrl());
    }

    private void parseConfig(Config config, JsonObject object) {
        CustomCspSetting.inject(object);
        initList(object);
        initLive(config, object);
        initWall(config, object);
        initSite(config, object);
        initParse(config, object);
        WebHomeExtensionRegistry.get().setGlobalSources(object.get("webHomeExtensions"), config.getUrl());
        config.setLogo(Json.safeString(object, "logo"));
        config.setNotice(Json.safeString(object, "notice"));
        config.setDanmaku(Json.safeString(object, "danmaku"));
    }

    void onConfigFailure(Config config, Callback callback, Throwable error) {
        FailoverRound current = failoverRound;
        String message = configErrorMessage(error);
        // 原源私有加载绝不接管当前配置的失败切换：加载失败就是 CONFIG_LOAD_FAILED。
        if (isOriginPrivateLoad()) {
            App.post(() -> callback.error(message));
            return;
        }
        if (current != null && callback == current.attemptCallback) {
            current.lastError = message;
            App.post(() -> onAttemptFailure(current));
            return;
        }

        int mode = Setting.getInterfaceFailoverMode();
        if (!InterfaceFailoverPolicy.shouldFailover(mode)) {
            App.post(() -> callback.error(message));
            return;
        }

        String originUrl = config.getUrl();
        List<String> addresses = config.getUrls();
        int limit = InterfaceFailoverPolicy.fallbackLimit(addresses.size());
        List<Config> remaining = new ArrayList<>();
        for (String address : addresses) {
            if (remaining.size() >= limit || TextUtils.equals(address, originUrl)) continue;
            remaining.add(copyWithUrl(config, address));
        }
        if (remaining.isEmpty()) {
            App.post(() -> callback.error(message));
            return;
        }

        FailoverRound round = new FailoverRound(config, config.getDesc(), remaining, callback, message,
                new InterfaceFailoverState(mode, originUrl, urls(remaining)));
        failoverRound = round;
        if (InterfaceFailoverPolicy.isConfirm(mode)) {
            App.post(() -> showConfirmDialog(round));
        } else {
            App.post(this::startNextAttempt);
        }
    }

    private void onAttemptFailure(FailoverRound round) {
        if (failoverRound != round) return;
        int mode = Setting.getInterfaceFailoverMode();
        if (!InterfaceFailoverPolicy.shouldFailover(mode) || !round.state.shouldContinueAfterFailure()) {
            finishFailure(round, round.lastError);
            return;
        }
        startNextAttempt();
    }

    private void startNextAttempt() {
        FailoverRound round = failoverRound;
        if (round == null) return;
        if (!InterfaceFailoverPolicy.shouldFailover(Setting.getInterfaceFailoverMode())) {
            finishFailure(round, round.lastError);
            return;
        }
        String nextUrl = round.state.nextAutomatic();
        if (nextUrl == null) {
            finishFailure(round, round.lastError);
            return;
        }
        Config next = findCandidate(round.candidates, nextUrl);
        if (next == null) {
            finishFailure(round, round.lastError);
            return;
        }
        Notify.show(ResUtil.getString(R.string.interface_failover_next, next.getDesc()));
        round.attemptCallback = new Callback() {
            @Override
            public void success() {
                if (round.attemptCallback != this) return;
                finishSuccess(round);
            }

            @Override
            public void error(String msg) {
                if (round.attemptCallback != this) return;
                round.lastError = msg;
                App.post(() -> {
                    if (round.attemptCallback == this) onAttemptFailure(round);
                });
            }
        };
        loadFailoverAttempt(next, round.attemptCallback);
    }

    private void startSelectedAttempt(FailoverRound round, int index) {
        if (failoverRound != round || index < 0 || index >= round.candidates.size()) return;
        if (!InterfaceFailoverPolicy.shouldFailover(Setting.getInterfaceFailoverMode())) {
            finishFailure(round, round.lastError);
            return;
        }
        Config selected = round.candidates.get(index);
        String selectedUrl = round.state.select(index);
        if (selectedUrl == null) {
            finishFailure(round, round.lastError);
            return;
        }
        Notify.show(ResUtil.getString(R.string.interface_failover_next, selected.getDesc()));
        round.attemptCallback = new Callback() {
            @Override
            public void success() {
                if (round.attemptCallback != this) return;
                finishSuccess(round);
            }

            @Override
            public void error(String msg) {
                if (round.attemptCallback != this) return;
                round.lastError = msg;
                App.post(() -> {
                    if (round.attemptCallback == this) onAttemptFailure(round);
                });
            }
        };
        loadFailoverAttempt(selected, round.attemptCallback);
    }

    private void showConfirmDialog(FailoverRound round) {
        if (failoverRound != round) return;
        android.app.Activity activity = App.activity();
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            finishFailure(round, round.lastError);
            return;
        }
        CharSequence[] labels = new CharSequence[round.candidates.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = round.candidates.get(i).getDesc();
        final int[] selected = {0};
        AlertDialog dialog = new WebHtvAlertDialogBuilder(activity)
                .setTitle(R.string.interface_failover_title)
                .setMessage(ResUtil.getString(R.string.interface_failover_message, round.originDesc))
                .setSingleChoiceItems(labels, 0, (dialog1, which) -> selected[0] = which)
                .setPositiveButton(R.string.interface_failover_switch, (dialog1, which) -> startSelectedAttempt(round, selected[0]))
                .setNegativeButton(R.string.dialog_cancel, (dialog1, which) -> cancelFailover(round))
                .create();
        failoverDialog = dialog;
        dialog.setOnCancelListener(dialog1 -> cancelFailover(round));
        dialog.setOnDismissListener(dialog1 -> {
            if (failoverDialog == dialog) failoverDialog = null;
        });
        dialog.show();
    }

    private void cancelFailover(FailoverRound round) {
        if (failoverRound != round) return;
        cancelRound(round);
        Notify.show(R.string.interface_failover_cancelled);
    }

    private void stopFailover() {
        FailoverRound round = failoverRound;
        if (round == null) return;
        round.state.cancel();
        boolean loading = round.attemptCallback != null;
        if (loading) cancelLoad(true);
        failoverRound = null;
        AlertDialog dialog = failoverDialog;
        failoverDialog = null;
        if (dialog != null) dialog.dismiss();
        round.callback.error(errorMessage(round.lastError));
    }

    private void cancelRound(FailoverRound round) {
        if (failoverRound != round) return;
        round.state.cancel();
        if (round.attemptCallback != null) cancelLoad(true);
        failoverRound = null;
        AlertDialog dialog = failoverDialog;
        failoverDialog = null;
        if (dialog != null) dialog.dismiss();
        round.callback.error(errorMessage(round.lastError));
    }

    private void finishSuccess(FailoverRound round) {
        if (failoverRound != round) return;
        Config loaded = getConfig();
        if (loaded != null && round.origin != null && loaded.getId() == round.origin.getId()) {
            round.origin.url(loaded.getUrl()).update();
            config(round.origin);
        }
        failoverRound = null;
        super.postEvent();
        ConfigEvent.vod();
        round.callback.success();
    }

    private void finishFailure(FailoverRound round, String message) {
        if (failoverRound != round) return;
        failoverRound = null;
        super.postEvent();
        ConfigEvent.vod();
        round.callback.error(errorMessage(message));
    }

    private String errorMessage(String message) {
        return TextUtils.isEmpty(message) ? ResUtil.getString(R.string.error_config_get) : message;
    }

    private void abandonFailover() {
        if (failoverRound != null) {
            failoverRound.state.cancel();
            cancelLoad(false);
        }
        failoverRound = null;
        AlertDialog dialog = failoverDialog;
        failoverDialog = null;
        if (dialog != null) App.post(dialog::dismiss);
    }

    private List<String> urls(List<Config> configs) {
        List<String> urls = new ArrayList<>();
        for (Config config : configs) urls.add(config.getUrl());
        return urls;
    }

    private Config findCandidate(List<Config> configs, String url) {
        for (Config config : configs) if (TextUtils.equals(config.getUrl(), url)) return config;
        return null;
    }

    private Config copyWithUrl(Config source, String url) {
        Config copy = Config.objectFrom(source.toString());
        copy.setUrl(url);
        return copy;
    }

    private static final class FailoverRound {

        private final String originDesc;
        private final Config origin;
        private final List<Config> candidates;
        private final Callback callback;
        private final InterfaceFailoverState state;
        private String lastError;
        private Callback attemptCallback;

        private FailoverRound(Config origin, String originDesc, List<Config> candidates, Callback callback, String lastError,
                              InterfaceFailoverState state) {
            this.originDesc = originDesc;
            this.origin = origin;
            this.candidates = candidates;
            this.callback = callback;
            this.lastError = lastError;
            this.state = state;
        }
    }

    private void initList(JsonObject object) {
        setHeaders(Header.arrayFrom(fetchArray(object, "headers")));
        setProxy(Proxy.arrayFrom(fetchArray(object, "proxy")));
        setRules(Rule.arrayFrom(fetchArray(object, "rules")));
        setHlsRules(HlsAdRule.arrayFrom(fetchArray(object, "hlsRules")));
        setGroupRules(GroupRule.arrayFrom(fetchArray(object, "groupRules")));
        setDoh(Doh.arrayFrom(fetchArray(object, "doh")));
        setFlags(Json.safeListString(object, "flags"));
        setHosts(Json.safeListString(object, "hosts"));
        setAds(Json.safeListString(object, "ads"));
    }

    private void initLive(Config config, JsonObject object) {
        // Some TVBox configs use [{}] for no live sources. Do not trigger live sync for placeholders.
        if (object.has("lives") && object.get("lives").isJsonArray()) {
            object.getAsJsonArray("lives").asList().removeIf(item -> item.isJsonObject() && item.getAsJsonObject().isEmpty());
        }
        if (Json.isEmpty(object, "lives")) return;
        Config temp = Config.find(config, LIVE).save();
        boolean sync = LiveConfig.get().needSync(config.getUrl());
        if (sync) LiveConfig.get().config(temp.update()).parse(object);
    }

    private void initWall(Config config, JsonObject object) {
        if (Json.isEmpty(object, "wallpaper")) return;
        this.wall = Json.safeString(object, "wallpaper");
        Config temp = Config.find(wall, config.getName(), WALL).save();
        boolean sync = WallConfig.get().needSync(wall);
        if (sync) WallConfig.get().config(temp.update());
    }

    private void initSite(Config config, JsonObject object) {
        String spider = Json.safeString(object, "spider");
        BaseLoader.get().parseJar(spider, true);
        setSites(Json.safeListElement(object, "sites").stream().map(e -> Site.objectFrom(e, spider)).distinct().collect(Collectors.toCollection(ArrayList::new)));
        // 第九十九刀：模块注册站源追加在接口站之后（接口站优先、同 key 接口站赢），
        // 只读持久化清单不加载模块代码；home 选择在追加之后，上次停在模块站能恢复。
        appendModuleSites();
        Map<String, Site> items = Site.findAll().stream().collect(Collectors.toMap(Site::getKey, Function.identity()));
        getSites().forEach(site -> site.sync(items.get(site.getKey())));
        CustomCspSetting.Result custom = CustomCspSetting.inject(getSites());
        Site home = !custom.home().isEmpty() ? custom.home() : getSites().stream().filter(item -> item.getKey().equals(config.getHome())).findFirst().orElse(null);
        // 上次用的是应用页本地源（py/js/html）时 config.home 存的是本地 key，
        // 接口站源表里查不到：按本地清单重建临时站停留原源，否则退出重开跳回第一个接口站。
        if (home == null) home = localSite(config.getHome());
        if (home == null) home = getSites().isEmpty() ? new Site() : getSites().get(0);
        setHome(config, home, false);
    }

    private void initParse(Config config, JsonObject object) {
        setParses(Json.safeListElement(object, "parses").stream().map(Parse::objectFrom).distinct().collect(Collectors.toCollection(ArrayList::new)));
        // home 是本地抽源时 getParses 返回来源环境 parses，不能拿它覆盖接口配置的解析选择。
        List<Parse> own = parses == null ? Collections.emptyList() : parses;
        setParse(config, own.isEmpty() ? new Parse() : own.stream().filter(item -> item.getName().equals(config.getParse())).findFirst().orElse(own.get(0)), false);
    }

    public List<Site> getSites() {
        return sites == null ? Collections.emptyList() : sites;
    }

    private void setSites(List<Site> sites) {
        this.sites = sites;
    }

    /** 模块站追加到站表尾部；与已有站同 key 时已有站优先，模块站跳过。 */
    private void appendModuleSites() {
        List<Site> module = ModuleBridge.moduleSites();
        if (module.isEmpty() || sites == null) return;
        Set<String> keys = sites.stream().map(Site::getKey).collect(Collectors.toSet());
        for (Site site : module) if (keys.add(site.getKey())) sites.add(site);
    }

    /**
     * 第九十九刀：模块注册/移除/启停/卸载后同步站表。整表替换引用，
     * 正在迭代旧表的搜索/分类不受影响；home 是被移除的模块站时回退第一个站。
     * 站表尚未加载（配置未解析）时不做事，initSite 时会追加。
     */
    public synchronized void syncModuleSites() {
        if (sites == null || sites.isEmpty()) return;
        List<Site> next = sites.stream()
                .filter(site -> !site.getKey().startsWith("module:"))
                .collect(Collectors.toCollection(ArrayList::new));
        Set<String> keys = next.stream().map(Site::getKey).collect(Collectors.toSet());
        for (Site site : ModuleBridge.moduleSites()) if (keys.add(site.getKey())) next.add(site);
        sites = next;
        if (home != null && home.getKey().startsWith("module:")) {
            Site current = next.stream().filter(site -> site.getKey().equals(home.getKey()))
                    .findFirst().orElse(null);
            if (current != null) {
                home = current;
                home.setSelected(true);
            } else if (!next.isEmpty()) {
                setHome(getConfig(), next.get(0), false);
            }
        }
    }

    /** 按 TV/TyLocalPy/registry.json 重建本地源临时站（与应用页点行同一工厂），找不到返回 null。 */
    private Site localSite(String key) {
        if (TextUtils.isEmpty(key)) return null;
        try {
            String text = Path.read(new File(Path.root("TV/TyLocalPy"), "registry.json"));
            if (TextUtils.isEmpty(text)) return null;
            JSONArray array = new JSONArray(text);
            for (int i = 0; i < array.length(); i++) {
                JSONObject obj = array.optJSONObject(i);
                if (obj == null || !key.equals(obj.optString("key"))) continue;
                String file = obj.optString("file");
                String onlineUrl = obj.optString("url");
                String api = obj.optString("api");
                if (TextUtils.isEmpty(file) && TextUtils.isEmpty(onlineUrl) && TextUtils.isEmpty(api)) return null;
                String type = obj.optString("type");
                // 第七十刀起不再抽取/加载 jar 源：旧已导入 jar 源重开不恢复，
                // 回退接口站源；它仍在应用页「全部」里可见可删。
                if ("jar".equals(type)) return null;
                if (!"caiji".equals(type) && TextUtils.isEmpty(onlineUrl)
                        && !new File(new File(Path.root("TV/TyLocalPy"), key), file).isFile()) return null;
                // 原站完整配置 + 来源环境，与应用页点开同一条路。
                LocalSiteFactory.Prepared prepared = LocalSiteFactory.prepare(obj);
                return prepared.site;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    public List<Parse> getParses() {
        LocalEnv local = activeLocalEnv();
        if (local != null && local.parses != null) return local.parses;
        return parses == null ? Collections.emptyList() : parses;
    }

    private void setParses(List<Parse> parses) {
        if (!parses.isEmpty()) parses.add(0, Parse.god());
        this.parses = parses;
    }

    public List<Doh> getDoh() {
        List<Doh> items = Doh.get(App.get());
        LocalEnv local = activeLocalEnv();
        List<Doh> source = local != null && local.doh != null ? local.doh : doh;
        if (source == null) return items;
        items.removeAll(source);
        items.addAll(source);
        return items;
    }

    private void setDoh(List<Doh> doh) {
        this.doh = doh;
    }

    public List<Rule> getRules() {
        LocalEnv local = activeLocalEnv();
        if (local != null && local.rules != null) return local.rules;
        return rules == null ? Collections.emptyList() : rules;
    }

    public List<HlsAdRule> getHlsRules() {
        LocalEnv local = activeLocalEnv();
        if (local != null && local.hlsRules != null) return local.hlsRules;
        return hlsRules == null ? Collections.emptyList() : hlsRules;
    }

    private void setHlsRules(List<HlsAdRule> rules) {
        this.hlsRules = rules;
        HlsRuleConfig.invalidate();
    }

    private void setGroupRules(List<GroupRule> rules) {
        GroupRuleConfig.setInterfaceRules(rules);
    }

    private void setRules(List<Rule> rules) {
        this.rules = rules;
        RuleConfig.get().invalidate();
    }

    public List<Parse> getParses(int type) {
        return getParses().stream().filter(item -> item.getType() == type).toList();
    }

    public List<Parse> getParses(int type, String flag) {
        List<Parse> items = getParses(type);
        List<Parse> filter = items.stream().filter(item -> item.getExt().getFlag().contains(flag)).toList();
        return filter.isEmpty() ? items : filter;
    }

    public List<String> getFlags() {
        LocalEnv local = activeLocalEnv();
        if (local != null && local.flags != null) return local.flags;
        return flags == null ? Collections.emptyList() : flags;
    }

    private void setFlags(List<String> flags) {
        this.flags = flags;
    }

    public List<String> getAds() {
        LocalEnv local = activeLocalEnv();
        if (local != null && local.ads != null) return local.ads;
        return ads == null ? Collections.emptyList() : ads;
    }

    private void setAds(List<String> ads) {
        this.ads = ads;
        RuleConfig.get().invalidate();
    }

    public Parse getParse() {
        LocalEnv local = activeLocalEnv();
        if (local != null && local.parses != null && !local.parses.isEmpty()) {
            return local.parse == null ? local.parses.get(0) : local.parse;
        }
        return parse == null ? new Parse() : parse;
    }

    public void setParse(Parse parse) {
        LocalEnv local = activeLocalEnv();
        if (local != null && local.parses != null && local.parses.contains(parse)) {
            local.parse = parse;
            local.parses.forEach(item -> item.setSelected(parse));
            return;
        }
        setParse(getConfig(), parse, true);
    }

    public Site getHome() {
        return home == null ? new Site() : home;
    }

    public void setHome(Site site) {
        setHome(getConfig(), site, true);
        RefreshEvent.home();
    }

    public String getWall() {
        return TextUtils.isEmpty(wall) ? "" : wall;
    }

    public Parse getParse(String name) {
        return getParses().stream().filter(item -> item.getName().equals(name)).findFirst().orElse(new Parse());
    }

    /** 注册本地聚合搜索临时站；传空表清除（切回接口范围时防同 key 串站）。 */
    public void setLocalSearchSites(List<Site> sites) {
        if (sites == null || sites.isEmpty()) {
            localSearchSites = Collections.emptyMap();
            return;
        }
        Map<String, Site> map = new HashMap<>();
        for (Site site : sites) map.put(site.getKey(), site);
        localSearchSites = map;
    }

    public Site getSite(String key) {
        // 当前 home 是带命名空间的本地抽源时优先返回它：内部 key 即使与接口站同名，
        // 分类/详情/搜索/历史也不能串到接口站。站源列表仍不出现本地源。
        if (home != null && !home.getNamespace().isEmpty() && home.getKey().equals(key)) return home;
        Site local = localSearchSites.get(key);
        if (local != null) return local;
        Site exact = getSites().stream().filter(item -> item.getKey().equals(key)).findFirst().orElse(null);
        if (exact != null) return exact;
        if (home != null && home.getKey().equals(key)) return home;
        // 第九十九刀：模块站不在当前站表时（配置未加载/刚注册）按持久化清单兜底，
        // 历史/详情按 module: 键也能找到站；接口站同 key 已在上面优先命中。
        if (key != null && key.startsWith("module:")) {
            Site module = ModuleBridge.moduleSite(key);
            if (module != null) return module;
        }
        // History identities intentionally normalize source keys to lowercase. Preserve
        // compatibility with saved routes when a current configuration changes only key case.
        return getSites().stream().filter(item -> item.getKey().equalsIgnoreCase(key)).findFirst().orElse(new Site());
    }

    private void setParse(Config config, Parse parse, boolean save) {
        this.parse = parse;
        this.parse.setSelected(true);
        config.setParse(parse.getName());
        getParses().forEach(item -> item.setSelected(parse));
        if (save) config.save();
    }

    private void setHome(Config config, Site site, boolean save) {
        home = site;
        home.setSelected(true);
        config.setHome(home.getKey());
        if (save) config.save();
        getSites().forEach(item -> item.setSelected(home));
    }

    private static class Loader {
        static volatile VodConfig INSTANCE = new VodConfig();
    }
}
