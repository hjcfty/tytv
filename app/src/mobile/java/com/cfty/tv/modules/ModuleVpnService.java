package com.cfty.tv.modules;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.net.Network;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.widget.Toast;

import com.fongmi.android.tv.R;
import com.fongmi.vodplus.module.ModuleEntry;
import com.fongmi.vodplus.module.VpnControl;
import com.fongmi.vodplus.module.VpnHost;
import com.fongmi.vodplus.module.VpnRestore;
import com.fongmi.vodplus.module.VpnSession;

import java.net.DatagramSocket;
import java.net.Socket;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * 第一百零三刀：真 VpnService（manifest 以 BIND_VPN_SERVICE 保护注册，
 * 前台类型 systemExempted + FOREGROUND_SERVICE_SYSTEM_EXEMPTED 权限；
 * 壳子 targetSdk=28，Android 14 的类型强制只对 targetSdk 34+ 生效，
 * 运行时 API 34+ 仍按 systemExempted 传类型，低版本退普通前台服务）。
 *
 * 页面 host.vpn().start 先走 VpnService.prepare 系统授权，取消回调
 * false；授权后启动本服务，会话在专用后台线程 createVpn().start，
 * establish 登记 TUN 由宿主兜底关闭，protect 三重载直通系统，
 * status 更新前台通知，通知带「断开」按钮。同一宿主同时只有一个
 * VPN 会话，再次连接先关旧会话。停用/卸载模块、系统撤销
 * （onRevoke）都清理会话。VPN 任何异常只停 VPN 并提示/记日志，
 * 不碰播放链路。
 *
 * Env.vpn() 恢复（vpn.restore）：allowRestore 只在可见页面由用户
 * 操作时记录；只有实际 establish 成功后才记 lastSuccess（模块 id +
 * 发布者指纹）；restore 未授权返回 NOT_AUTHORIZED 不后台弹授权，
 * 已有会话返回 BUSY 不替换，停用/未允许/发布者变化返回 DISABLED。
 */
public final class ModuleVpnService extends VpnService {

    static final String ACTION_START = "com.cfty.tv.modules.VPN_START";
    static final String ACTION_STOP = "com.cfty.tv.modules.VPN_STOP";
    private static final String CHANNEL = "ty_module_vpn";
    private static final int NOTIFICATION_ID = 10301;

    private static volatile ModuleVpnService instance;
    private static volatile String ownerId;
    private static volatile String ownerName;
    private static volatile VpnSession session;
    private static volatile ParcelFileDescriptor tun;
    private static volatile boolean running;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "ty-module-vpn");
        thread.setDaemon(true);
        return thread;
    });
    private static volatile Thread startThread;

    // ---- 静态状态查询（页面/Env/启停卸载共用） ----

    static boolean kindHasVpn(ModuleRegistry.Item item) {
        if (item == null || item.kind == null) return false;
        for (String part : item.kind.split(",")) if ("vpn".equals(part.trim())) return true;
        return false;
    }

    static boolean isRunning(String moduleId) {
        return running && moduleId != null && moduleId.equals(ownerId);
    }

    static boolean anyRunning() {
        return running && ownerId != null;
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences("ty_module_vpn", Context.MODE_PRIVATE);
    }

    /** 停用/卸载/换版时调用：是本模块的会话就断开，不误伤别的模块。 */
    static void stopIfOwner(Context context, String moduleId) {
        if (moduleId == null || !moduleId.equals(ownerId)) return;
        ModuleVpnService service = instance;
        if (service != null) service.stopCurrent(true, "模块已停用或卸载");
        else clearState();
    }

    private static synchronized void clearState() {
        ParcelFileDescriptor fd = tun;
        tun = null;
        if (fd != null) try { fd.close(); } catch (Exception ignored) { }
        session = null;
        ownerId = null;
        ownerName = null;
        running = false;
    }

    // ---- 页面入口 VpnControl ----

    /**
     * 页面 VPN 操作。visible 由页面会话提供：allowRestore 只允许
     * 可见页面响应用户操作时调用（规范要求），不可见直接返回 false。
     */
    static VpnControl control(Activity activity, ModuleRegistry.Item item,
                              java.util.function.BooleanSupplier visible) {
        return new VpnControl() {
            @Override
            public void start(Bundle options, Consumer<Boolean> accepted) {
                // 第一百零六刀：页面已退出/销毁时不弹 Toast、不拉系统授权页。
                if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
                    if (accepted != null) accepted.accept(false);
                    return;
                }
                if (!kindHasVpn(item)) {
                    Toast.makeText(activity, "模块未声明 VPN 能力", Toast.LENGTH_SHORT).show();
                    if (accepted != null) accepted.accept(false);
                    return;
                }
                ModuleRegistry.Item current = new ModuleRegistry(activity).find(item.id);
                if (current == null || !current.enabled) {
                    Toast.makeText(activity, "模块未启用", Toast.LENGTH_SHORT).show();
                    if (accepted != null) accepted.accept(false);
                    return;
                }
                Intent prepare = VpnService.prepare(activity);
                if (prepare != null) {
                    // 系统授权页：结果经页面 onActivityResult 回到 onPrepareResult。
                    pendingPrepare = new PendingPrepare(item, options, accepted);
                    try {
                        activity.startActivityForResult(prepare, PREPARE_REQUEST);
                    } catch (Throwable e) {
                        pendingPrepare = null;
                        android.util.Log.w("TyModule", "vpn prepare failed", e);
                        if (accepted != null) accepted.accept(false);
                    }
                    return;
                }
                boolean ok = launch(activity, item, options);
                if (accepted != null) accepted.accept(ok);
            }

            @Override
            public boolean allowRestore(boolean allow) {
                if (!kindHasVpn(item) || visible == null || !visible.getAsBoolean())
                    return false;
                prefs(activity).edit().putBoolean("allow_" + item.id, allow).apply();
                return true;
            }

            @Override
            public void stop() {
                stopIfOwner(activity, item.id);
            }

            @Override
            public boolean isRunning() {
                return ModuleVpnService.isRunning(item.id);
            }
        };
    }

    static final int PREPARE_REQUEST = 10302;
    private static volatile PendingPrepare pendingPrepare;

    private record PendingPrepare(ModuleRegistry.Item item, Bundle options,
                                  Consumer<Boolean> accepted) { }

    /** 页面 onActivityResult 转发：授权取消回调 false，不启动服务。 */
    static boolean onPrepareResult(Activity activity, int requestCode, int resultCode) {
        if (requestCode != PREPARE_REQUEST) return false;
        PendingPrepare pending = pendingPrepare;
        pendingPrepare = null;
        if (pending == null) return true;
        boolean ok = resultCode == Activity.RESULT_OK
                && launch(activity, pending.item, pending.options);
        if (pending.accepted != null) pending.accepted.accept(ok);
        return true;
    }

    private static boolean launch(Context context, ModuleRegistry.Item item, Bundle options) {
        try {
            Intent intent = new Intent(context, ModuleVpnService.class);
            intent.setAction(ACTION_START);
            intent.putExtra("id", item.id);
            intent.putExtra("name", item.name);
            intent.putExtra("options", options == null ? new Bundle() : options);
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent);
            else context.startService(intent);
            return true;
        } catch (Throwable e) {
            android.util.Log.w("TyModule", "vpn launch failed", e);
            return false;
        }
    }

    // ---- Env 恢复入口 VpnRestore ----

    static VpnRestore restoreControl(Context context, ModuleRegistry.Item item) {
        Context app = context.getApplicationContext();
        return new VpnRestore() {
            @Override
            public boolean isAuthorized() {
                try {
                    return VpnService.prepare(app) == null;
                } catch (Throwable e) {
                    return false;
                }
            }

            @Override
            public boolean isRunning() {
                return ModuleVpnService.isRunning(item.id);
            }

            @Override
            public boolean isAllowed() {
                return allowed(app, item);
            }

            @Override
            public Result restore(Bundle options) {
                // 规范：sdk 12 + lifecycle + kind 含 vpn 才可无页面恢复。
                if (!kindHasVpn(item) || item.sdk < 12 || !item.lifecycle)
                    return Result.DISABLED;
                ModuleRegistry.Item current = new ModuleRegistry(app).find(item.id);
                if (current == null || !current.enabled || !allowed(app, current))
                    return Result.DISABLED;
                if (anyRunning()) return Result.BUSY;
                if (!isAuthorized()) return Result.NOT_AUTHORIZED;
                if (!isForeground(app)) return Result.NOT_FOREGROUND;
                return launch(app, current, options) ? Result.ACCEPTED : Result.UNAVAILABLE;
            }

            @Override
            public void stop() {
                stopIfOwner(app, item.id);
            }
        };
    }

    /** 显式许可 + 上次成功会话仍是同一模块同一发布者。 */
    private static boolean allowed(Context context, ModuleRegistry.Item item) {
        SharedPreferences prefs = prefs(context);
        return prefs.getBoolean("allow_" + item.id, false)
                && item.id.equals(prefs.getString("last_id", ""))
                && item.signer != null
                && item.signer.equals(prefs.getString("last_signer", ""));
    }

    private static boolean isForeground(Context context) {
        try {
            android.app.ActivityManager manager = (android.app.ActivityManager)
                    context.getSystemService(Context.ACTIVITY_SERVICE);
            if (manager == null) return false;
            java.util.List<android.app.ActivityManager.RunningAppProcessInfo> processes =
                    manager.getRunningAppProcesses();
            if (processes == null) return false;
            for (android.app.ActivityManager.RunningAppProcessInfo process : processes) {
                if (process.pid == android.os.Process.myPid())
                    return process.importance
                            <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    // ---- 服务本体 ----

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null && Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(new NotificationChannel(
                    CHANNEL, "模块 VPN", NotificationManager.IMPORTANCE_LOW));
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        // 系统以 android.net.VpnService 动作绑定时必须返回父类 binder。
        return super.onBind(intent);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopCurrent(true, "已断开");
            return START_NOT_STICKY;
        }
        String id = intent == null ? null : intent.getStringExtra("id");
        String name = intent == null ? null : intent.getStringExtra("name");
        Bundle options = intent == null ? null : intent.getBundleExtra("options");
        if (id == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        // 先进前台再做耗时初始化，满足 startForegroundService 时限。
        startForegroundCompat(name == null ? "模块 VPN" : name, "正在连接…");
        startSession(id, name == null ? id : name, options == null ? new Bundle() : options);
        return START_NOT_STICKY;
    }

    @Override
    public void onRevoke() {
        // 系统切换到其他 VPN 或撤销授权：清理会话并取消恢复意愿。
        stopCurrent(true, "VPN 授权已被系统撤销");
        super.onRevoke();
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }

    private void startSession(String id, String name, Bundle options) {
        WORKER.execute(() -> {
            // 再次连接先关旧会话（同一宿主同时只有一个 VPN）。
            closeSessionLocked(true);
            ModuleRegistry reg = new ModuleRegistry(this);
            ModuleRegistry.Item item = reg.find(id);
            if (item == null || !item.enabled || !kindHasVpn(item)) {
                fail("模块未启用或未声明 VPN 能力");
                return;
            }
            ownerId = id;
            ownerName = name;
            running = true;
            try {
                ModuleEntry entry = ModuleRuntime.load(this, reg, item);
                VpnSession created = entry.createVpn();
                if (created == null) throw new IllegalStateException("模块没有提供 VPN 会话");
                session = created;
                Host host = new Host(item);
                // start 独立线程：初始化阻塞时 close 仍能在 WORKER 上中断它。
                Thread thread = new Thread(() -> {
                    try {
                        created.start(host, options);
                    } catch (Throwable e) {
                        if (running && id.equals(ownerId))
                            fail("VPN 连接失败：" + messageOf(e));
                    }
                }, "ty-module-vpn-session");
                thread.setDaemon(true);
                startThread = thread;
                thread.start();
            } catch (Throwable e) {
                fail("VPN 启动失败：" + messageOf(e));
            }
        });
    }

    private static String messageOf(Throwable e) {
        String message = e.getMessage();
        return message == null || message.isEmpty() ? e.getClass().getSimpleName() : message;
    }

    /** 失败只停 VPN 并提示，不影响播放与宿主其他功能。 */
    private void fail(String message) {
        android.util.Log.w("TyModule", "vpn " + message);
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                Toast.makeText(this, message, Toast.LENGTH_LONG).show());
        stopCurrent(false, null);
    }

    /**
     * 停止当前会话：先关 TUN 并中断初始化，再在同一后台线程
     * onDisconnected（手动断开/撤销时）+ close，清理幂等。
     */
    private void stopCurrent(boolean notifyDisconnected, String toast) {
        String id = ownerId;
        if (notifyDisconnected && id != null)
            prefs(this).edit().putBoolean("allow_" + id, false).apply();
        WORKER.execute(() -> closeSessionLocked(notifyDisconnected));
        stopForeground(true);
        stopSelf();
        if (toast != null)
            Toast.makeText(this, toast, Toast.LENGTH_SHORT).show();
    }

    /** 在 WORKER 线程串行执行；start 阻塞时先中断它再 close。 */
    private void closeSessionLocked(boolean notifyDisconnected) {
        Thread thread = startThread;
        startThread = null;
        if (thread != null && thread.isAlive() && thread != Thread.currentThread())
            thread.interrupt();
        ParcelFileDescriptor fd = tun;
        tun = null;
        if (fd != null) try { fd.close(); } catch (Exception ignored) { }
        VpnSession current = session;
        session = null;
        ownerId = null;
        ownerName = null;
        running = false;
        if (current != null) {
            if (notifyDisconnected) {
                try { current.onDisconnected(); } catch (Throwable ignored) { }
            }
            try { current.close(); } catch (Throwable ignored) { }
        }
    }

    private void startForegroundCompat(String title, String text) {
        Notification notification = buildNotification(title, text);
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED);
            } else if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notification, 0);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
        } catch (Throwable e) {
            // 前台类型被系统拒绝时退普通前台通知，VPN 本身照常建立。
            android.util.Log.w("TyModule", "vpn startForeground fallback", e);
            try {
                startForeground(NOTIFICATION_ID, notification);
            } catch (Throwable ignored) {
            }
        }
    }

    private Notification buildNotification(String title, String text) {
        Intent open = new Intent(this, TyModuleActivity.class);
        PendingIntent content = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, ModuleVpnService.class).setAction(ACTION_STOP);
        PendingIntent stopPending = PendingIntent.getService(this, 1, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        return builder
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(content)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "断开", stopPending).build())
                .build();
    }

    private void updateStatus(String text) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null)
            manager.notify(NOTIFICATION_ID,
                    buildNotification(ownerName == null ? "模块 VPN" : ownerName, text));
    }

    /** 会话可用的系统能力；TUN 由宿主登记并兜底关闭。 */
    private final class Host implements VpnHost {
        private final ModuleRegistry.Item item;

        Host(ModuleRegistry.Item item) {
            this.item = item;
        }

        @Override
        public Builder builder() {
            return new Builder();
        }

        @Override
        public ParcelFileDescriptor establish(Builder builder) throws Exception {
            ParcelFileDescriptor fd = builder.establish();
            if (fd == null) throw new IllegalStateException("VPN 授权已失效，无法建立隧道");
            ParcelFileDescriptor old = tun;
            tun = fd;
            if (old != null && old != fd) try { old.close(); } catch (Exception ignored) { }
            // 实际建立 TUN 后才记 lastSuccess + 发布者，恢复以此为准。
            prefs(ModuleVpnService.this).edit()
                    .putString("last_id", item.id)
                    .putString("last_signer", item.signer == null ? "" : item.signer)
                    .apply();
            return fd;
        }

        @Override
        public boolean protect(int socket) {
            return ModuleVpnService.this.protect(socket);
        }

        @Override
        public boolean protect(Socket socket) {
            return ModuleVpnService.this.protect(socket);
        }

        @Override
        public boolean protect(DatagramSocket socket) {
            return ModuleVpnService.this.protect(socket);
        }

        @Override
        public boolean setUnderlyingNetworks(Network[] networks) {
            return ModuleVpnService.this.setUnderlyingNetworks(networks);
        }

        @Override
        public void status(String text) {
            if (text != null && !text.isEmpty()) updateStatus(text);
        }

        @Override
        public void stop() {
            stopCurrent(false, null);
        }
    }
}
