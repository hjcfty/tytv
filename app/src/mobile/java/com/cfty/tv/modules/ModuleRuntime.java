package com.cfty.tv.modules;

import android.content.Context;
import android.content.Intent;

import com.fongmi.vodplus.module.CrawlerEngine;
import com.fongmi.vodplus.module.HostServices;
import com.fongmi.vodplus.module.ModuleEntry;
import com.fongmi.vodplus.module.ModuleEnvironment;
import com.fongmi.vodplus.module.ModuleSource;
import com.fongmi.vodplus.module.catalog.CatalogHost;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.*;
import java.util.concurrent.*;

/**
 * 第九十七刀模块运行时，第九十九刀完善：
 * Environment 隔离存储（ModuleContext）、registerSource 落站表、
 * supports 只声明真做完的能力，未接能力由 SDK 默认实现明确抛错/返回 false。
 */
final class ModuleRuntime {

    static final class Loaded {
        final ModuleEntry entry;
        final Env env;
        final ModuleRegistry.Item item;

        Loaded(ModuleEntry entry, Env env, ModuleRegistry.Item item) {
            this.entry = entry;
            this.env = env;
            this.item = item;
        }
    }

    private static final Map<String, Loaded> CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Object> LOCKS = new ConcurrentHashMap<>();
    /** 已发 onHostReady 的模块（id:digest），每进程一次，停用后清除。 */
    private static final Set<String> READY = ConcurrentHashMap.newKeySet();

    static ModuleEntry load(Context ctx, ModuleRegistry reg, ModuleRegistry.Item item) throws Exception {
        return loadFull(ctx, reg, item).entry;
    }

    static Loaded loadFull(Context ctx, ModuleRegistry reg, ModuleRegistry.Item item) throws Exception {
        String cacheKey = item.id + ":" + item.digest;
        Loaded loaded = CACHE.get(cacheKey);
        if (loaded != null) return loaded;
        // 引擎分发/页面/lifecycle 可能并发首次加载，同一模块只 attach 一次。
        synchronized (LOCKS.computeIfAbsent(cacheKey, k -> new Object())) {
            loaded = CACHE.get(cacheKey);
            if (loaded != null) return loaded;
            File archive = reg.archive(item);
            ModulePackage pack = new ModulePackage(archive);
            if (!pack.signer.equals(item.signer) || !pack.digest.equals(item.digest))
                throw new SecurityException("模块包与注册表不一致");
            File root = reg.root(item);
            // 第九十八刀：不只看 classes.dex，任一文件缺失（半成品）就重新解包覆盖修复。
            boolean complete = true;
            for (String path : pack.manifest.files.keySet())
                if (!new File(root, path).isFile()) { complete = false; break; }
            if (!complete) pack.extract(root);
            // DexClassLoader 加载前 archive 必须只读（较高 targetSdk 规则），兜底再标一次。
            archive.setReadOnly();
            ModuleClassLoader loader = new ModuleClassLoader(archive.getPath(),
                    ctx.getCodeCacheDir().getPath(),
                    new File(root, "lib/" + android.os.Build.SUPPORTED_ABIS[0]).getPath(),
                    ModuleEntry.class.getClassLoader(), pack.manifest.skin.bundled());
            ModuleEntry entry = (ModuleEntry) loader.loadClass(item.entry)
                    .getDeclaredConstructor().newInstance();
            Env env = new Env(ctx.getApplicationContext(), reg, item, root, archive);
            entry.attach(env);
            loaded = new Loaded(entry, env, item);
            CACHE.put(cacheKey, loaded);
            // 第一百零三刀：tabs() 声明落盘，导航/长按「应用」列表免再加载。
            ModuleHost103.captureTabs(reg, item, entry);
            return loaded;
        }
    }

    static Loaded loaded(String moduleId) {
        for (Loaded loaded : CACHE.values())
            if (loaded.item.id.equals(moduleId)) return loaded;
        return null;
    }

    static Collection<Loaded> loadedAll() {
        return new ArrayList<>(CACHE.values());
    }

    /** 停用/卸载/换版：清入口缓存与 ready 标记，引擎 Spider 由 ModuleEngines 清。 */
    static void evict(String id) {
        CACHE.keySet().removeIf(k -> k.startsWith(id + ":"));
        READY.removeIf(k -> k.startsWith(id + ":"));
        ModuleEngines.evictModule(id);
    }

    static boolean markReady(ModuleRegistry.Item item) {
        return READY.add(item.id + ":" + item.digest);
    }

    static void clearReady(String id) {
        READY.removeIf(k -> k.startsWith(id + ":"));
    }

    static final class Env implements ModuleEnvironment, HostServices {
        private final Context app;
        private final ModuleContext context;
        private final ModuleRegistry reg;
        private final ModuleRegistry.Item item;
        private final File root, archive;

        Env(Context c, ModuleRegistry r, ModuleRegistry.Item i, File root, File a) {
            app = c.getApplicationContext();
            reg = r;
            item = i;
            this.root = root;
            archive = a;
            context = new ModuleContext(app, reg, item.id);
        }

        public String moduleId() { return item.id; }
        public String abi() { return android.os.Build.SUPPORTED_ABIS[0]; }

        /** 隔离存储 Context：偏好/文件/缓存/数据库按模块分开（见 ModuleContext）。 */
        public Context context() { return context; }

        public File assetsDirectory() { return new File(root, "assets"); }
        public File nativeDirectory() { return new File(root, "lib/" + abi()); }
        public File dataDirectory() { return reg.data(item.id); }
        public File archive() { return archive; }
        public HostServices host() { return this; }

        /** 第一百零二刀：内容目录只读（见 ModuleCatalog），写操作与直播未接入。 */
        public CatalogHost catalog() { return new ModuleCatalog(); }

        /** 第一百零三刀：kind 含 proxy 才给代理宿主，其余明确抛错。 */
        public com.fongmi.vodplus.module.ProxyHost proxy() {
            if (!ModuleProxy.kindHasProxy(item))
                throw new UnsupportedOperationException("模块未声明 proxy 能力");
            return new ModuleProxy(app, item);
        }

        /** 第一百零三刀：kind 含 vpn 才给恢复入口，其余明确抛错。 */
        public com.fongmi.vodplus.module.VpnRestore vpn() {
            if (!ModuleVpnService.kindHasVpn(item))
                throw new UnsupportedOperationException("模块未声明 vpn 能力");
            return ModuleVpnService.restoreControl(app, item);
        }

        /** 第一百零三刀：页面容器取模块根目录（bundled 资源/图标）。 */
        File rootDir() { return root; }

        ModuleRegistry.Item item() { return item; }

        /**
         * 只声明真做完的：lifecycle（启停/安装/卸载/hostReady）、engine 分发、
         * page.toolbar、page.edgeToEdge、ui.themeColors，
         * 以及 catalog/history/favorites 只读（写操作与 catalog.live 未接，
         * 对应方法抛 UnsupportedOperationException，不声明 catalog.live）。
         * 第一百零三刀新增真实现：skin.exclusive（互斥+默认首页）、
         * ui.bundled（独立类加载器+moduleViewContext 资源）、navigation/home
         * （NavigationHost+默认首页）、vpn.restore（真 VpnService 恢复）、
         * proxy（ProxyHost，集成包未给能力名，宿主用 "proxy"，只覆盖
         * Env.request 不覆盖播放取流）。
         * tasks/network.events/slots/dialogs/config.module/content.music/
         * player.* 等未接，一律 false，不假装。
         */
        public boolean supports(String feature) {
            if (feature == null) return false;
            return switch (feature) {
                case "lifecycle", "engine", "page.toolbar", "page.edgeToEdge",
                        "ui.themeColors", "catalog", "history", "favorites",
                        "detail.slots", "detail.comment.actions",
                        "detail.recommendations", "content.handlers",
                        "skin.exclusive", "ui.bundled", "navigation", "home",
                        "vpn.restore", "proxy" -> true;
                default -> false;
            };
        }

        public void log(String id, String msg) {
            android.util.Log.i("TyModule", id + " " + msg);
        }

        public String request(String method, String url, Map<String, String> headers,
                              String body) throws Exception {
            // 第一百零三刀：代理模块 connected 后，宿主代模块的请求经
            // 127.0.0.1:port（excluded 域名直连）；播放/catalog 不走这里。
            HttpURLConnection c = (HttpURLConnection) ModuleProxy.open(new URL(url));
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestMethod(method == null ? "GET" : method);
            if (headers != null)
                for (Map.Entry<String, String> e : headers.entrySet())
                    c.setRequestProperty(e.getKey(), e.getValue());
            if (body != null) {
                c.setDoOutput(true);
                try (OutputStream o = c.getOutputStream()) {
                    o.write(body.getBytes("UTF-8"));
                }
            }
            int code = c.getResponseCode();
            InputStream stream = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String text = "";
            if (stream != null) {
                try (InputStream in = stream; ByteArrayOutputStream o = new ByteArrayOutputStream()) {
                    byte[] b = new byte[8192];
                    for (int n; (n = in.read(b)) >= 0; ) o.write(b, 0, n);
                    text = o.toString("UTF-8");
                }
            }
            if (code >= 400) throw new IOException("HTTP " + code + " " + text);
            return text;
        }

        public void registerSource(ModuleSource source) {
            if (source == null || !item.id.equals(source.moduleId))
                throw new IllegalArgumentException("只能注册本模块的站源");
            ModuleSources.register(app, source);
        }

        public void removeSource(String moduleId, String instanceId) {
            if (!item.id.equals(moduleId))
                throw new IllegalArgumentException("只能移除本模块的站源");
            ModuleSources.remove(app, moduleId, instanceId);
        }

        /** 打开本模块页面（独立 Activity 容器）；其他模块页面不代开。 */
        public void showModulePage(String moduleId, String route, String instanceId) {
            if (!item.id.equals(moduleId))
                throw new UnsupportedOperationException("只能打开本模块页面");
            ModuleRegistry.Item current = new ModuleRegistry(app).find(moduleId);
            if (current == null || !current.enabled)
                throw new IllegalStateException("模块未启用");
            Intent intent = new Intent(app, TyModulePageActivity.class);
            intent.putExtra("id", moduleId);
            intent.putExtra("route", route == null ? "" : route);
            intent.putExtra("instance", instanceId == null ? "" : instanceId);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            app.startActivity(intent);
        }
    }

    /** 引擎入口（未声明 engine kind 或 engine() 为空返回 null）。 */
    static CrawlerEngine engineOf(Loaded loaded) {
        if (loaded == null || !loaded.item.isEngine()) return null;
        try {
            return loaded.entry.engine();
        } catch (Throwable e) {
            android.util.Log.w("TyModule", loaded.item.id + " engine() failed", e);
            return null;
        }
    }
}
