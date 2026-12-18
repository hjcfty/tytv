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
import com.github.catvod.utils.Prefers;
import com.github.catvod.utils.Json;
import com.github.catvod.utils.Path;
import com.google.gson.JsonObject;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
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
    /** py 配置延迟清站：脚本执行成功并校验通过后才清旧站，失败旧配置原样保留。 */
    private volatile boolean clearBeforeParse;
    private volatile AlertDialog failoverDialog;
    /** 天扬应用抽源的来源顶层环境（按命名空间作用域，当前 home 是该本地源时才生效）。 */
    private volatile LocalEnv localEnv;
    /** headers/proxy/hosts 走 OkHttp 全局累加，按来源环境哈希去重只加一次。 */
    private final Set<String> appliedLocalEnvHashes = Collections.synchronizedSet(new HashSet<>());
    /** jar 抽源全环境：当前 config/sites/home 是来源整配置快照（transient，不落库）。 */
    private volatile boolean localSourceActive;
    private volatile String localSourceId = "";
    private volatile String localInternalKey = "";
    /** 全环境打开前的原用户接口，退出本地源/切回接口时恢复。 */
    private volatile Config userConfigBackup;
    private volatile String userHomeBackup = "";
    /** 重开恢复本地 jar 源：等当前接口 parse 完再切来源整配置，避免 initParse 覆盖来源解析。 */
    private volatile JSONObject pendingLocalRestore;
    /** 最近一次本地 jar 全环境预热摘要，供首页空白诊断文件引用。 */
    private volatile String localDiagnosticExtra = "";

    public String getLocalDiagnosticExtra() { return localDiagnosticExtra; }
    public void setLocalDiagnosticExtra(String extra) { localDiagnosticExtra = extra == null ? "" : extra; }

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

    public boolean isLocalSourceActive() {
        return localSourceActive;
    }

    /** 当前 home 是否天扬应用本地 jar 源（全环境或临时站），首页空白诊断只对它弹。 */
    public boolean isLocalJarHome(Site site) {
        if (site == null) return false;
        if (localSourceActive && home != null && site.getKey().equals(home.getKey())) return true;
        return site.getNamespace().startsWith("ty-local:") && site.getApi().startsWith("csp_");
    }

    /**
     * jar 抽源全环境激活：以来源整配置快照为当前 VodConfig，完整复刻直连接口
     * （config.url=来源入口、sites=来源全部站、home=原站 key、headers/rules/doh/parses
     * 全走 parseConfig 原路）。来源 Config 是 transient，不写库不写 config_0；
     * 原用户接口先备份，退出时恢复。必须在后台线程调用（清 loader + parseJar）。
     */
    public synchronized Site activateLocalSource(String sourceId, String entryUrl, JsonObject root,
                                                 String homeKey, String internalKey) throws Throwable {
        if (!localSourceActive) captureUserBackup(internalKey);
        // 同 md5 jar 已加载（刚直连过或上一个本地源）时保留 loader/spider：
        // 每打开一个本地源就清 loader 重建 DexClassLoader，native 组件状态会被重置，
        // 甚至与已加载 .so 的旧 classloader 冲突。只清其它 loader。
        String spider = root == null ? "" : Json.safeString(root, "spider");
        BaseLoader.get().clearExceptJar(spider, "ty-local-source");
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
        Config transientConfig = new Config().type(VOD).setTransientLocal(true);
        transientConfig.setId(-Math.max(1, Math.abs((sourceId == null ? "" : sourceId).hashCode())));
        transientConfig.setUrl(entryUrl == null ? "" : entryUrl);
        transientConfig.setHome(homeKey == null ? "" : homeKey);
        this.config = transientConfig;
        localSourceActive = true;
        localSourceId = sourceId == null ? "" : sourceId;
        localInternalKey = internalKey == null ? "" : internalKey;
        parseConfig(transientConfig, root);
        Site result = getSite(homeKey);
        if (!result.isEmpty()) setHome(transientConfig, result, false);
        SpiderDebug.log("ty-local", "activate full source sourceId=%s url=%s sites=%s home=%s internal=%s",
                localSourceId, transientConfig.getUrl(), getSites().size(), result.getKey(), localInternalKey);
        return result;
    }

    private void captureUserBackup(String internalKey) {
        Config current = getConfig();
        if (current != null && !current.isTransientLocal()) userConfigBackup = current;
        String candidate = "";
        if (home != null && home.getNamespace().isEmpty()) candidate = home.getKey();
        if (TextUtils.isEmpty(candidate) && userConfigBackup != null) candidate = userConfigBackup.getHome();
        // 旧版把本地内部 key 写进了接口 home：那不是原接口站，恢复时让接口自己选第一站。
        if (!TextUtils.isEmpty(candidate) && (candidate.equals(internalKey) || LocalSiteFactory.isLocalKey(candidate))) {
            candidate = Prefers.getString("ty_local_user_home", "");
            if (LocalSiteFactory.isLocalKey(candidate)) candidate = "";
        }
        userHomeBackup = candidate == null ? "" : candidate;
        if (userConfigBackup != null && !TextUtils.isEmpty(userConfigBackup.getUrl())) {
            Prefers.put("ty_local_user_config_url", userConfigBackup.getUrl());
        }
        if (!TextUtils.isEmpty(userHomeBackup)) Prefers.put("ty_local_user_home", userHomeBackup);
    }

    /** 退出全环境要恢复的原用户接口（home 已拨回原接口站）。 */
    public Config getUserConfigBackup() {
        Config backup = userConfigBackup;
        if (backup == null || backup.isTransientLocal()) backup = Config.vod();
        String homeKey = !TextUtils.isEmpty(userHomeBackup) ? userHomeBackup : Prefers.getString("ty_local_user_home", "");
        if (!TextUtils.isEmpty(homeKey) && !LocalSiteFactory.isLocalKey(homeKey)) backup.setHome(homeKey);
        else if (LocalSiteFactory.isLocalKey(backup.getHome())) backup.setHome("");
        return backup;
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
        // py 配置先执行后清站：脚本挂了旧站源还在，不把用户晾在空列表上。
        clearBeforeParse = config != null && PyConfig.isPyConfig(config.getUrl());
        if (!clearBeforeParse) clear(reason);
        config(config);
        super.load(callback);
    }

    @Override
    public void load(Callback callback) {
        abandonFailover();
        // 原地重载本来就不清站，py 执行失败时旧站源自然保留。
        clearBeforeParse = false;
        super.load(callback);
    }

    private void loadFailoverAttempt(Config config, Callback callback) {
        clearBeforeParse = config != null && PyConfig.isPyConfig(config.getUrl());
        if (!clearBeforeParse) clear("vod-config-failover");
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
        localSourceActive = false;
        localSourceId = "";
        localInternalKey = "";
        pendingLocalRestore = null;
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
        // 猫源填的是 bundle 地址（.js.md5），要先在本机把 Node 服务跑起来，再读它的 /config
        String url;
        String json;
        if (isOriginPrivateLoad() && !CatSource.isBundle(config.getUrl()) && isLocalConfig(config.getUrl())) {
            // 原源 worker 禁主 Server，file:// 不能经 Server 转 HTTP：直接在私有进程内只读原文件。
            java.io.File file;
            try { file = new java.io.File(java.net.URI.create(config.getUrl())); }
            catch (IllegalArgumentException legacy) { file = com.github.catvod.utils.Path.local(config.getUrl()); }
            if (!file.isFile()) throw new java.io.FileNotFoundException(config.getUrl());
            url = file.toURI().toString();
            json = com.github.catvod.utils.Path.read(file);
        } else {
            url = CatSource.isBundle(config.getUrl()) ? CatSource.serve(config.getUrl()) : UrlUtil.convert(config.getUrl());
            json = Decoder.getJson(url, TAG);
        }
        TmdbSourceCredentialIngress.Ingress ingress = TmdbSourceCredentialIngress.extractRootAndStrip(json);
        checkJson(config, CatSource.normalize(url, Json.parse(ingress.getSanitizedJson())));
        if (!isLoaded()) throw new Exception("VOD sites is empty");
        acceptSubscriptionCredential(ingress.getCandidateKey(), config);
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
        // 来源整配置快照不接管直播/壁纸配置，避免污染用户原接口的 lives/wallpaper 落库。
        if (!config.isTransientLocal()) {
            initLive(config, object);
            initWall(config, object);
        }
        initSite(config, object);
        initParse(config, object);
        WebHomeExtensionRegistry.get().setGlobalSources(object.get("webHomeExtensions"), config.getUrl());
        config.setLogo(Json.safeString(object, "logo"));
        config.setNotice(Json.safeString(object, "notice"));
        config.setDanmaku(Json.safeString(object, "danmaku"));
        // 重开停留本地 jar 源：当前接口已 parse 完，此时切来源整配置全环境，
        // 来源 parses/rules 等不会被当前接口的 initParse 覆盖回去。
        JSONObject pending = pendingLocalRestore;
        if (pending != null && !config.isTransientLocal()) {
            pendingLocalRestore = null;
            try {
                LocalSiteFactory.prepareFull(pending);
            } catch (Throwable e) {
                SpiderDebug.log("ty-local", "restore full source error error=%s", e.toString());
            }
        }
    }

    void onConfigFailure(Config config, Callback callback, Throwable error) {
        FailoverRound current = failoverRound;
        String message = Notify.getError(R.string.error_config_get, error);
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
        return TextUtils.isEmpty(message) ? Notify.getError(R.string.error_config_get, new Exception("Configuration get failed")) : message;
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
        Map<String, Site> items = Site.findAll().stream().collect(Collectors.toMap(Site::getKey, Function.identity()));
        getSites().forEach(site -> site.sync(items.get(site.getKey())));
        CustomCspSetting.Result custom = CustomCspSetting.inject(getSites());
        // 全环境 home 必须是抽源原站 key，不能被自定义 CSP 首页顶掉。
        Site home = !config.isTransientLocal() && !custom.home().isEmpty() ? custom.home() : getSites().stream().filter(item -> item.getKey().equals(config.getHome())).findFirst().orElse(null);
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
                if (!"jar".equals(type) && !"caiji".equals(type) && TextUtils.isEmpty(onlineUrl)
                        && !new File(new File(Path.root("TV/TyLocalPy"), key), file).isFile()) return null;
                if ("jar".equals(type) && LocalSiteFactory.hasSnapshot(obj)) {
                    // 先占位临时站让 initSite 走完，parseConfig 末尾再切来源整配置全环境。
                    pendingLocalRestore = obj;
                    return LocalSiteFactory.build(obj);
                }
                // 原站完整配置 + 来源环境 + 下载版 jar 复制缓存预加载，与点开同一条路；
                // 配置加载本就在后台线程，jar 预加载时机与整接口直连对齐。
                LocalSiteFactory.Prepared prepared = LocalSiteFactory.prepare(obj);
                if (!prepared.error.isEmpty()) {
                    SpiderDebug.log("ty-local", "restore local site jar error key=%s error=%s", key, prepared.error);
                }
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

    public Site getSite(String key) {
        // 全环境里站源表是来源原站：内部 key 查不到时回当前 home，下游历史/详情不串源。
        if (localSourceActive && !TextUtils.isEmpty(localInternalKey) && localInternalKey.equals(key) && home != null) return home;
        // 当前 home 是带命名空间的本地抽源时优先返回它：内部 key 即使与接口站同名，
        // 分类/详情/搜索/历史也不能串到接口站。站源列表仍不出现本地源。
        if (home != null && !home.getNamespace().isEmpty() && home.getKey().equals(key)) return home;
        Site exact = getSites().stream().filter(item -> item.getKey().equals(key)).findFirst().orElse(null);
        if (exact != null) return exact;
        if (home != null && home.getKey().equals(key)) return home;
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
