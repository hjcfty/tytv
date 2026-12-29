package com.cfty.tv.modules;

import android.content.Context;
import android.content.SharedPreferences;

import com.fongmi.vodplus.module.ProxyHost;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.net.URLConnection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 第一百零三刀：ProxyHost 真实现（SDK 8，kind 含 proxy 的模块才拿到）。
 *
 * 影响面隔离：connected 后只有宿主代模块发出的请求走 127.0.0.1:port
 * HTTP 代理，即 ModuleRuntime.Env.request（host().request）。catalog 走
 * 宿主 SiteApi 与播放共用同一条取流链，为不伤播放/本地源/音乐，
 * catalog、播放取流、全局 OkHttp 一律不改、不走此代理，scopes() 里
 * 如实标 direct。excluded 域名直连；disconnected、停用或卸载模块
 * 立即恢复直连。集成包 references 未给 proxy 的 supports 名称，
 * 宿主用 "proxy" 声明（见 CHANGES103）。
 */
final class ModuleProxy implements ProxyHost {

    private static volatile String ownerId;
    private static volatile int connectedPort;
    private static volatile boolean vpnMode;
    private static volatile Set<String> connectedExcluded = new HashSet<>();

    private final Context app;
    private final ModuleRegistry.Item item;

    ModuleProxy(Context context, ModuleRegistry.Item item) {
        this.app = context.getApplicationContext();
        this.item = item;
    }

    private SharedPreferences prefs() {
        return app.getSharedPreferences("ty_module_proxy", Context.MODE_PRIVATE);
    }

    static boolean kindHasProxy(ModuleRegistry.Item item) {
        if (item == null || item.kind == null) return false;
        for (String part : item.kind.split(",")) if ("proxy".equals(part.trim())) return true;
        return false;
    }

    /** 停用/卸载/换版时调用：本模块的代理立即失效，请求恢复直连。 */
    static synchronized void clearIfOwner(String moduleId) {
        if (moduleId != null && moduleId.equals(ownerId)) {
            ownerId = null;
            connectedPort = 0;
            vpnMode = false;
            connectedExcluded = new HashSet<>();
        }
    }

    static boolean isConnected() {
        return ownerId != null && connectedPort > 0;
    }

    /**
     * Env.request 专用连接：代理已连接且目标域名不在 excluded 里时
     * 经 127.0.0.1:port，否则直连。代理连不上时异常原样抛给模块，
     * 不静默改直连（避免绕过模块预期的出口）。
     */
    static URLConnection open(URL url) throws Exception {
        String owner = ownerId;
        int port = connectedPort;
        if (owner == null || port <= 0 || isExcluded(url.getHost(), connectedExcluded))
            return url.openConnection();
        Proxy proxy = new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", port));
        return url.openConnection(proxy);
    }

    private static boolean isExcluded(String host, Set<String> excluded) {
        if (host == null || excluded == null) return false;
        String target = host.toLowerCase();
        for (String raw : excluded) {
            if (raw == null) continue;
            String key = raw.trim().toLowerCase();
            if (key.startsWith("*.")) key = key.substring(2);
            if (key.isEmpty()) continue;
            if (target.equals(key) || target.endsWith("." + key)) return true;
        }
        return false;
    }

    @Override
    public int port() {
        if (item.id.equals(ownerId) && connectedPort > 0) return connectedPort;
        return prefs().getInt("port_" + item.id, DEFAULT_PORT);
    }

    @Override
    public boolean enabled() {
        return item.id.equals(ownerId) && connectedPort > 0;
    }

    /** 如实描述生效范围：只有模块请求走代理，其余链路直连。 */
    @Override
    public Map<String, String> scopes() {
        Map<String, String> scopes = new HashMap<>();
        scopes.put("module.request", enabled() ? "proxy" : "direct");
        scopes.put("catalog", "direct");
        scopes.put("playback", "direct");
        scopes.put("resumeInternal",
                String.valueOf(prefs().getBoolean("resume_" + item.id, false)));
        scopes.put("vpn", String.valueOf(item.id.equals(ownerId) && vpnMode));
        return scopes;
    }

    @Override
    public Set<String> excluded() {
        return new LinkedHashSet<>(prefs().getStringSet("excluded_" + item.id, new HashSet<>()));
    }

    /** 设置直连域名集合（替换旧集合）；已连接时立即生效。 */
    @Override
    public synchronized void exclude(Set<String> keys) {
        Set<String> clean = new LinkedHashSet<>();
        if (keys != null) for (String key : keys)
            if (key != null && !key.trim().isEmpty()) clean.add(key.trim());
        prefs().edit().putStringSet("excluded_" + item.id, clean).apply();
        if (item.id.equals(ownerId)) connectedExcluded = new HashSet<>(clean);
    }

    @Override
    public void resumeInternal(boolean enabled) {
        prefs().edit().putBoolean("resume_" + item.id, enabled).apply();
    }

    /** 内核确认可用后接入；同一宿主同时只有一个模块代理生效，后到者接管。 */
    @Override
    public synchronized void connected(int port, boolean vpn) {
        if (port < 1 || port > 65535)
            throw new IllegalArgumentException("代理端口无效：" + port);
        ownerId = item.id;
        connectedPort = port;
        vpnMode = vpn;
        connectedExcluded = new HashSet<>(excluded());
        prefs().edit().putInt("port_" + item.id, port).apply();
        android.util.Log.i("TyModule", item.id + " proxy connected 127.0.0.1:" + port
                + (vpn ? " (vpn)" : ""));
    }

    @Override
    public synchronized void disconnected() {
        clearIfOwner(item.id);
        android.util.Log.i("TyModule", item.id + " proxy disconnected");
    }
}
