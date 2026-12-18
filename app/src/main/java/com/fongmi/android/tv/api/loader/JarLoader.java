package com.fongmi.android.tv.api.loader;

import android.content.Context;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.utils.Download;
import com.fongmi.android.tv.utils.UrlUtil;
import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.crawler.SpiderNull;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Path;
import com.github.catvod.utils.Util;

import org.json.JSONObject;

import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import dalvik.system.DexClassLoader;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

public class JarLoader {

    private static final int SPIDER_INIT_ATTEMPTS = 2;

    /**
     * On translated runtimes (x86 emulator executing arm64 native code) ART's
     * {@code UnloadNativeLibraries()} calls into the binary translator and can
     * SIGSEGV from {@code HeapTaskDaemon}. Dropping a replaced
     * {@code DexClassLoader} therefore crashed the app on every interface
     * reload. Retiring the loader keeps it strongly reachable for the process
     * lifetime on those devices only, which skips the unsafe unload path.
     */
    private static final List<DexClassLoader> RETAINED_ON_TRANSLATED_RUNTIME = new ArrayList<>();

    private final ConcurrentHashMap<String, DexClassLoader> loaders;
    private final ConcurrentHashMap<String, Method> methods;
    private final ConcurrentHashMap<String, Spider> spiders;
    private final ConcurrentHashMap<String, Object> locks;
    private final ConcurrentHashMap<String, String> errors;
    private final ConcurrentHashMap<String, String> loaderInfo;
    private final ConcurrentHashMap<String, Integer> recoveries;
    private volatile String recent;

    public JarLoader() {
        loaders = new ConcurrentHashMap<>();
        methods = new ConcurrentHashMap<>();
        spiders = new ConcurrentHashMap<>();
        locks = new ConcurrentHashMap<>();
        errors = new ConcurrentHashMap<>();
        loaderInfo = new ConcurrentHashMap<>();
        recoveries = new ConcurrentHashMap<>();
    }

    /** loader 身份/创建时间/Init 结果，供诊断文件判断同进程污染。 */
    public String diagnosticOf(String jar) {
        if (jar == null || jar.isEmpty()) return "";
        String key = Util.md5(jar);
        DexClassLoader loader = loaders.get(key);
        return "loader=" + (loader == null ? "null" : Integer.toHexString(System.identityHashCode(loader)))
                + " " + loaderInfo.getOrDefault(key, "createdAt=? init=?")
                + " recoveries=" + recoveries.getOrDefault(key, 0)
                + " thread=" + Thread.currentThread().getName();
    }

    /** 最近一次 jar 加载失败原因（按 jar 字段 md5），供本地源点开时明确提示，不静默空白。 */
    public String errorOf(String jar) {
        if (jar == null || jar.isEmpty()) return "jar 地址为空";
        String error = errors.get(Util.md5(jar));
        return error == null ? "" : error;
    }

    public boolean isLoaded(String jar) {
        return jar != null && !jar.isEmpty() && loaders.containsKey(Util.md5(jar));
    }

    public void clear() {
        SpiderDebug.log("jar-loader", "clear loaders=%s spiders=%s methods=%s", loaders.size(), spiders.size(), methods.size());
        try {
            SpiderCleanup.destroy("jar-loader", spiders);
        } finally {
            retireLoaders();
            loaders.clear();
            methods.clear();
            spiders.clear();
            locks.clear();
            errors.clear();
            loaderInfo.clear();
            recoveries.clear();
            recent = null;
        }
    }

    /** 清理其它 jar，只保留指定 jar 的 loader/spider：同 md5 组件已加载时不重建 DexClassLoader，
     * 避免 native .so 已被旧 classloader 加载、新 loader 再 Init 时组件状态被重置/冲突。 */
    public void clearExcept(String keepJar) {
        String keep = keepJar == null || keepJar.isEmpty() ? "" : Util.md5(keepJar);
        if (keep.isEmpty() || !loaders.containsKey(keep)) { clear(); return; }
        SpiderDebug.log("jar-loader", "clearExcept keep=%s loaders=%s spiders=%s", keep, loaders.size(), spiders.size());
        java.util.Map<String, Spider> drop = new java.util.HashMap<>();
        spiders.forEach((k, v) -> { if (!k.startsWith(keep)) drop.put(k, v); });
        try { SpiderCleanup.destroy("jar-loader", drop); } finally {
            loaders.keySet().removeIf(k -> !k.equals(keep));
            methods.keySet().removeIf(k -> !k.equals(keep));
            spiders.keySet().removeIf(k -> !k.startsWith(keep));
            locks.keySet().removeIf(k -> !k.equals(keep) && !k.startsWith("spider:" + keep));
            errors.keySet().removeIf(k -> !k.equals(keep));
            loaderInfo.keySet().removeIf(k -> !k.equals(keep));
            recent = keep;
        }
    }

    /** 丢弃某个站的 spider 实例（不销毁 jar loader）：组件未就绪时 init 的实例可能把空状态
     * 缓存住，首页重试前重建实例再 init 一次。 */
    public void evictSpider(String namespace, String key, String jar) {
        String spKey = Util.md5(jar) + BaseLoader.slot(namespace, key);
        Spider removed = spiders.remove(spKey);
        if (removed != null) {
            try { removed.destroy(); } catch (Throwable ignored) {}
            SpiderDebug.log("jar-loader", "evict spider site=%s", key);
        }
    }

    private void retireLoaders() {
        if (loaders.isEmpty()) return;
        if (!NativeBridgeGuard.isTranslatedRuntime()) return;
        synchronized (RETAINED_ON_TRANSLATED_RUNTIME) {
            RETAINED_ON_TRANSLATED_RUNTIME.addAll(loaders.values());
            SpiderDebug.log("jar-loader", "retained translated loaders count=%s total=%s",
                    loaders.size(), RETAINED_ON_TRANSLATED_RUNTIME.size());
        }
    }

    public void setRecent(String recent) {
        this.recent = recent;
        SpiderDebug.log("jar-loader", "recent=%s", recent);
    }

    public java.util.Set<String> activeKeys() {
        return java.util.Set.copyOf(loaders.keySet());
    }

    private void load(String key, File file) {
        long start = System.currentTimeMillis();
        if (Thread.currentThread().isInterrupted()) {
            SpiderDebug.log("jar-loader", "load skip interrupted key=%s", key);
            return;
        }
        if (!Path.exists(file)) {
            errors.put(key, "jar 文件不存在或下载失败：" + file.getName());
            SpiderDebug.log("jar-loader", "load skip missing key=%s file=%s", key, file);
            return;
        }
        if (!file.setReadOnly()) {
            errors.put(key, "jar 文件无法设为只读：" + file.getAbsolutePath());
            SpiderDebug.log("jar-loader", "load skip readonly failed key=%s file=%s size=%s", key, file.getAbsolutePath(), file.length());
            return;
        }
        String cachePath = Path.jar().getAbsolutePath();
        SpiderDebug.log("jar-loader", "load start key=%s file=%s size=%s cache=%s", key, file.getAbsolutePath(), file.length(), cachePath);
        DexClassLoader loader = new CspDexClassLoader(file.getAbsolutePath(), cachePath, cachePath, App.get().getClassLoader());
        String initError = invokeInit(key, loader);
        invokeNetworkCompat(key, loader);
        invokeProxy(key, loader);
        loaders.put(key, loader);
        loaderInfo.put(key, "createdAt=" + new java.util.Date(start)
                + " init=" + (initError.isEmpty() ? "ok" : "failed"));
        // Init 失败不等于 dex 没加载：保留原因供首页空白诊断，不再被 load 成功清掉。
        if (initError.isEmpty()) errors.remove(key);
        else errors.put(key, initError);
        SpiderDebug.log("jar-loader", "load done key=%s cost=%sms", key, System.currentTimeMillis() - start);
    }

    private void invokeNetworkCompat(String key, DexClassLoader loader) {
        try {
            Class<?> clz = loader.loadClass("com.github.catvod.parser.merge.j0.b");
            Method method = clz.getMethod("b", okhttp3.OkHttpClient.class);
            OkHttpClient client = OkHttp.client().newBuilder().addInterceptor(chain -> {
                Request request = chain.request();
                boolean iframe = request.url().host().endsWith("youtube.com") && request.url().encodedPath().contains("iframe_api");
                long start = System.currentTimeMillis();
                try {
                    Response response = chain.proceed(request);
                    if (iframe) SpiderDebug.log("youtube-iframe", "response code=%s final=%s type=%s encoding=%s length=%s cost=%sms", response.code(), response.request().url(), response.header("Content-Type"), response.header("Content-Encoding"), response.header("Content-Length"), System.currentTimeMillis() - start);
                    return response;
                } catch (Throwable e) {
                    if (iframe) SpiderDebug.log("youtube-iframe", "failed url=%s cost=%sms error=%s", request.url(), System.currentTimeMillis() - start, error(e));
                    throw e;
                }
            }).build();
            Class<?> environment = loader.loadClass("com.github.catvod.parser.merge.j0.c");
            environment.getConstructor(okhttp3.OkHttpClient.class).newInstance(client);
            SpiderDebug.log("jar-loader", "network client injected key=%s", key);
            try {
                Class<?> provider = loader.loadClass("com.github.catvod.parser.merge.P1.P");
                Object fetcher = provider.getMethod("b").invoke(null);
                Object response = clz.getMethod("a", String.class).invoke(fetcher, "https://www.youtube.com/iframe_api");
                String body = (String) response.getClass().getMethod("a").invoke(response);
                SpiderDebug.log("youtube-iframe", "probe success chars=%s", body == null ? -1 : body.length());
            } catch (Throwable e) {
                Throwable cause = e;
                while (cause.getCause() != null) cause = cause.getCause();
                SpiderDebug.log("youtube-iframe", "probe failed error=%s", cause.getClass().getName() + ":" + cause.getMessage());
                SpiderDebug.log("youtube-iframe", cause);
            }
        } catch (ClassNotFoundException | NoSuchMethodException ignored) {
            // Optional compatibility hook used only by jars which expose it.
        } catch (Throwable e) {
            SpiderDebug.log("jar-loader", "network client inject failed key=%s error=%s", key, error(e));
        }
    }

    private String invokeInit(String key, DexClassLoader loader) {
        long start = System.currentTimeMillis();
        try {
            SpiderDebug.log("jar-loader", "jar init start key=%s", key);
            Class<?> clz = loader.loadClass("com.github.catvod.spider.Init");
            Method method = clz.getMethod("init", Context.class);
            try {
                method.invoke(clz, SpiderContext.wrap(App.get()));
            } catch (Throwable e) {
                // 个别 jar 的 Init 对 Context 类型/身份挑剔（强转 Application 等）：
                // 包装失败就用真 Application 重试一次，别让 Init 失败连环拖死 spider 静态初始化。
                if (!hasCause(e, ClassCastException.class)) throw e;
                SpiderDebug.log("jar-loader", "jar init retry real context key=%s error=%s", key, error(e));
                method.invoke(clz, App.get());
            }
            SpiderDebug.log("jar-loader", "jar init done key=%s cost=%sms", key, System.currentTimeMillis() - start);
            return "";
        } catch (Throwable e) {
            SpiderDebug.log("jar-loader", "jar init error key=%s cost=%sms error=%s", key, System.currentTimeMillis() - start, error(e));
            SpiderDebug.log("jar-loader", e);
            e.printStackTrace();
            return "jar Init 失败：" + errorDetail(e);
        }
    }

    private static boolean hasCause(Throwable e, Class<?> type) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (type.isInstance(cause)) return true;
        }
        return false;
    }

    /** 静态初始化失败状态会被 classloader 缓存：同 loader 再构造永远 NoClassDefFound。 */
    private static boolean isClassInitFailure(Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof ExceptionInInitializerError) return true;
            if (cause instanceof NoClassDefFoundError
                    && String.valueOf(cause.getMessage()).contains("Could not initialize class")) return true;
        }
        return false;
    }

    /**
     * 丢弃已污染的 loader（类静态初始化失败被缓存），下一次 getSpider 重试时
     * parseJar 建新 DexClassLoader 重新 Init。Guard 的 DexNative 静态块把 .so
     * 解压到 cache 随机文件名再 System.load，新 loader 不会撞旧 .so 路径。
     * 每 jar 每进程封顶恢复 3 次，防坏 jar 无限重建。
     */
    private boolean recoverLoader(String jaKey) {
        int count = recoveries.merge(jaKey, 1, Integer::sum);
        if (count > 3) return false;
        SpiderDebug.log("jar-loader", "recover polluted loader key=%s count=%s", jaKey, count);
        java.util.Map<String, Spider> drop = new java.util.HashMap<>();
        spiders.forEach((k, v) -> { if (k.startsWith(jaKey)) drop.put(k, v); });
        try { SpiderCleanup.destroy("jar-loader", drop); } catch (Throwable ignored) {}
        loaders.remove(jaKey);
        methods.remove(jaKey);
        spiders.keySet().removeIf(k -> k.startsWith(jaKey));
        loaderInfo.remove(jaKey);
        return true;
    }

    private void invokeProxy(String key, DexClassLoader loader) {
        long start = System.currentTimeMillis();
        try {
            Class<?> clz = loader.loadClass("com.github.catvod.spider.Proxy");
            Method method = clz.getMethod("proxy", Map.class);
            methods.put(key, method);
            SpiderDebug.log("jar-loader", "proxy method ready key=%s cost=%sms", key, System.currentTimeMillis() - start);
        } catch (Throwable e) {
            SpiderDebug.log("jar-loader", "proxy method missing key=%s cost=%sms error=%s", key, System.currentTimeMillis() - start, error(e));
            e.printStackTrace();
        }
    }

    public void parseJar(String key, String jar) {
        // 配置加载预加载顶层 spider 也走这里：DexClassLoader 构造等异常在此兜住，
        // 不让坏 jar 把接口加载带崩（getSpider 路径原有 catch 之外再加一层）。
        try {
            parseJarInternal(key, jar);
        } catch (Throwable e) {
            errors.put(key, "jar 加载异常：" + error(e));
            SpiderDebug.log("jar-loader", "parse jar error key=%s error=%s", key, error(e));
            e.printStackTrace();
        }
    }

    private void parseJarInternal(String key, String jar) {
        if (loaders.containsKey(key)) return;
        if (jar.startsWith("assets")) jar = UrlUtil.convert(jar);
        Object lock = locks.computeIfAbsent(key, k -> new Object());
        synchronized (lock) {
            if (loaders.containsKey(key)) return;
            String[] texts = jar.split(";md5;");
            String md5 = texts.length > 1 ? texts[1].trim() : "";
            if (md5.startsWith("http")) md5 = OkHttp.string(md5).trim();
            jar = texts[0];
            SpiderDebug.log("jar-loader", "parse start key=%s source=%s md5=%s", key, source(jar), !md5.isEmpty());
            if (!md5.isEmpty() && Util.equals(jar, md5)) {
                load(key, Path.jar(jar));
            } else if (jar.startsWith("http")) {
                load(key, Download.create(jar, Path.jar(jar)).get());
            } else if (jar.startsWith("file")) {
                load(key, Path.local(jar));
            }
        }
    }

    public DexClassLoader dex(String jar) {
        try {
            String jaKey = Util.md5(jar);
            parseJar(jaKey, jar);
            return loaders.get(jaKey);
        } catch (Throwable e) {
            e.printStackTrace();
            return null;
        }
    }

    public Spider getSpider(String key, String api, String ext, String jar) {
        return getSpider("", key, api, ext, jar);
    }

    /**
     * 按 (命名空间, jar, siteKey) 取 spider：桥接解析非激活配置时不能写进激活配置的槽位。
     * 空命名空间等于原来的行为（jar md5 + siteKey），loaders 仍只按 jar md5 建键。
     */
    public Spider getSpider(String namespace, String key, String api, String ext, String jar) {
        String jaKey = Util.md5(jar);
        String spKey = jaKey + BaseLoader.slot(namespace, key);
        return getOrCreateSpider(spKey, () -> {
            long start = System.currentTimeMillis();
            try {
                if (Thread.currentThread().isInterrupted()) {
                    SpiderDebug.log("jar-loader", "spider init skip interrupted site=%s api=%s jar=%s", key, api, jaKey);
                    return new SpiderNull();
                }
                SpiderDebug.log("jar-loader", "spider init start site=%s api=%s jar=%s ext=%s", key, api, jaKey, ext == null ? 0 : ext.length());
                parseJar(jaKey, jar);
                DexClassLoader loader = loaders.get(jaKey);
                if (loader == null) {
                    errors.putIfAbsent(jaKey, "jar 未能加载（下载失败或文件损坏）");
                    SpiderDebug.log("jar-loader", "spider init skip loader missing site=%s api=%s jar=%s cost=%sms", key, api, jaKey, System.currentTimeMillis() - start);
                    return new SpiderNull();
                }
                Spider spider = (Spider) loader.loadClass("com.github.catvod.spider." + api.split("csp_")[1]).newInstance();
                spider.siteKey = key;
                spider.init(SpiderContext.wrap(App.get()), ext);
                SpiderDebug.log("jar-loader", "spider init done site=%s api=%s jar=%s class=%s cost=%sms", key, api, jaKey, spider.getClass().getName(), System.currentTimeMillis() - start);
                return spider;
            } catch (Throwable e) {
                if (isInterrupted(e)) Thread.currentThread().interrupt();
                errors.put(jaKey, "spider 初始化失败：" + errorDetail(e));
                // 静态初始化失败被 loader 缓存：丢弃污染 loader，getOrCreateSpider 的
                // 第二次尝试会 parseJar 建新 DexClassLoader 重新 Init，不依赖用户杀进程。
                if (isClassInitFailure(e)) recoverLoader(jaKey);
                SpiderDebug.log("jar-loader", "spider init error site=%s api=%s jar=%s cost=%sms error=%s", key, api, jaKey, System.currentTimeMillis() - start, error(e));
                SpiderDebug.log("jar-loader", e);
                e.printStackTrace();
                return new SpiderNull();
            }
        });
    }

    Spider getOrCreateSpider(String key, Supplier<Spider> factory) {
        // A canceled request must stop immediately; a transient initialization failure
        // gets one retry and SpiderNull is never cached across requests.
        if (Thread.currentThread().isInterrupted()) return new SpiderNull();
        Spider cached = spiders.get(key);
        if (cached != null) return cached;
        Object lock = locks.computeIfAbsent("spider:" + key, ignored -> new Object());
        synchronized (lock) {
            if (Thread.currentThread().isInterrupted()) return new SpiderNull();
            cached = spiders.get(key);
            if (cached != null) return cached;
            Spider created = null;
            for (int attempt = 1; attempt <= SPIDER_INIT_ATTEMPTS; attempt++) {
                if (Thread.currentThread().isInterrupted()) break;
                created = factory.get();
                if (created != null && !(created instanceof SpiderNull)) {
                    spiders.put(key, created);
                    if (!Thread.currentThread().isInterrupted()) return created;
                    SpiderDebug.log("jar-loader", "spider init completed after cancel key=%s", key);
                    return new SpiderNull();
                }
                if (Thread.currentThread().isInterrupted() || attempt == SPIDER_INIT_ATTEMPTS) break;
                SpiderDebug.log("jar-loader", "spider init retry key=%s attempt=%s", key, attempt + 1);
            }
            return created == null ? new SpiderNull() : created;
        }
    }

    private static boolean isInterrupted(Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof InterruptedException || cause instanceof CancellationException) return true;
        }
        return false;
    }

    private String source(String jar) {
        if (jar.startsWith("http")) return "http:" + Util.md5(jar);
        if (jar.startsWith("file")) return "file:" + jar.length();
        return jar;
    }

    private String error(Throwable e) {
        Throwable cause = e.getCause() == null ? e : e.getCause();
        return cause.getClass().getSimpleName() + ":" + cause.getMessage();
    }

    /** 完整 cause 链 + 根因 stack 前 8 行，写诊断文件供定位，不再只剩最外层类名。 */
    private String errorDetail(Throwable e) {
        StringBuilder sb = new StringBuilder();
        Throwable root = e;
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (sb.length() > 0) sb.append(" <- ");
            sb.append(cause.getClass().getName()).append(":").append(cause.getMessage());
            root = cause;
            if (cause.getCause() == cause) break;
        }
        StackTraceElement[] stack = root.getStackTrace();
        for (int i = 0; i < Math.min(8, stack.length); i++) {
            sb.append("\n  at ").append(stack[i]);
        }
        for (Throwable suppressed : root.getSuppressed()) {
            sb.append("\n  suppressed: ").append(suppressed.getClass().getName())
                    .append(":").append(suppressed.getMessage());
        }
        return sb.toString();
    }

    private DexClassLoader requireRecentLoader() {
        DexClassLoader loader = loaders.get(recent);
        if (loader == null) throw new IllegalStateException("No jar loaded for recent key: " + recent);
        return loader;
    }

    public JSONObject jsonExt(String key, LinkedHashMap<String, String> jxs, String url) throws Throwable {
        Class<?> clz = requireRecentLoader().loadClass("com.github.catvod.parser.Json" + key);
        Method method = clz.getMethod("parse", LinkedHashMap.class, String.class);
        return (JSONObject) method.invoke(null, jxs, url);
    }

    public JSONObject jsonExtMix(String flag, String key, String name, LinkedHashMap<String, HashMap<String, String>> jxs, String url) throws Throwable {
        Class<?> clz = requireRecentLoader().loadClass("com.github.catvod.parser.Mix" + key);
        Method method = clz.getMethod("parse", LinkedHashMap.class, String.class, String.class, String.class);
        return (JSONObject) method.invoke(null, jxs, name, flag, url);
    }

    public Object[] proxy(Map<String, String> params) throws Exception {
        Method method = recent != null ? methods.get(recent) : null;
        Object[] result = proxyInvoke(method, params);
        if (result != null) return result;
        return tryOthers(params);
    }

    private Object[] tryOthers(Map<String, String> p) {
        return methods.entrySet().stream().filter(e -> !e.getKey().equals(recent)).map(e -> proxyInvoke(e.getValue(), p)).filter(Objects::nonNull).findFirst().orElse(null);
    }

    private Object[] proxyInvoke(Method method, Map<String, String> params) {
        try {
            return method == null ? null : (Object[]) method.invoke(null, params);
        } catch (Throwable e) {
            e.printStackTrace();
            return null;
        }
    }
}
