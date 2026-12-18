package com.fongmi.android.tv.api.loader;

import android.app.Application;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.content.res.Resources;
import android.os.Environment;

import java.io.File;
import java.io.FileWriter;

/**
 * 递给 jar Spider 的 Context 包装：部分 jar 作者按包名白名单检测壳子
 * （如潇洒 jar 写死 com.fongmi.android.tv / com.silent.android.webhtv / OK 壳子），
 * 本壳是三开 webhtv 的 fork，报祖籍包名 com.silent.android.webhtv 过白名单。
 * 只包装递给 jar 的这一份（单例，jar 存 Context 做身份比较也不乱），
 * 壳子内部包名、数据目录、安装更新都不受影响。
 *
 * <p>必须继承 {@link Application} 而不是普通 ContextWrapper：放牛娃 Guard jar 的
 * Init.init 把传入 Context 强转 Application 保存，DexNative 静态块再用它
 * getCacheDir 解压 native .so。递普通包装会在强转处抛 ClassCastException，
 * Init 失败后 context 为空，spider 构造时静态初始化连环抛
 * ExceptionInInitializerError，homeContent 返回 0 字（第六十七刀真机诊断实证）。
 * 继承 Application 后强转通过，包名仍报祖籍，cache/files 等目录委托真 Application。
 *
 * <p>伪装包名只能给 jar 的白名单检查看，绝不能递给系统服务：第六十八刀真机
 * 实证 Guard 初始化成功开始加载组件后，用本 Context 弹 Toast，Toast 读
 * getOpPackageName 向 NotificationManagerService 登记，系统校验包名归属抛
 * SecurityException: Package com.silent.android.webhtv is not owned by uid，
 * 直接崩壳。因此 getOpPackageName 返回真包名，getSystemService 等系统服务
 * 入口全部委托真 Application（管理器内部绑定的 Context 是真身，notify /
 * AppOps / Alarm / Job 等校验都走真包名），getPackageName 与
 * getApplicationInfo 按调用栈区分：系统框架代码来问给真值，jar 代码来问
 * 给祖籍值过白名单。
 */
public class SpiderContext extends Application {

    private static final String REPORT_PACKAGE = "com.silent.android.webhtv";
    private static volatile SpiderContext instance;
    private static volatile boolean guardInstalled;

    private final Application real;
    private final String realPackage;

    private SpiderContext(Application real) {
        this.real = real;
        this.realPackage = real.getPackageName();
        attachBaseContext(real);
        installCrashGuard(real);
    }

    public static Context wrap(Context base) {
        if (base instanceof SpiderContext) return base;
        SpiderContext local = instance;
        if (local == null) {
            synchronized (SpiderContext.class) {
                local = instance;
                if (local == null) {
                    Context app = base.getApplicationContext();
                    if (!(app instanceof Application)) return base;
                    instance = local = new SpiderContext((Application) app);
                }
            }
        }
        return local;
    }

    /**
     * 调用栈区分：跳过本类帧后看第一个调用者。系统框架（android.* 等）来问
     * 包名是去系统服务登记身份，必须给真值；jar 代码来问是白名单检查，给祖籍值。
     */
    private boolean systemCaller() {
        for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
            String cls = frame.getClassName();
            if (cls.equals(SpiderContext.class.getName()) || cls.equals(Thread.class.getName())) continue;
            return cls.startsWith("android.")
                    || cls.startsWith("com.android.")
                    || cls.startsWith("java.")
                    || cls.startsWith("javax.")
                    || cls.startsWith("libcore.")
                    || cls.startsWith("sun.")
                    || cls.startsWith("jdk.");
        }
        return false;
    }

    @Override
    public String getPackageName() {
        return systemCaller() ? realPackage : REPORT_PACKAGE;
    }

    /** Toast / AppOps 等系统登记身份读的是 op 包名，必须是真包名。 */
    @Override
    public String getOpPackageName() {
        return realPackage;
    }

    @Override
    public Context getApplicationContext() {
        return this;
    }

    @Override
    public Context getBaseContext() {
        return this;
    }

    @Override
    public ApplicationInfo getApplicationInfo() {
        if (systemCaller()) return real.getApplicationInfo();
        ApplicationInfo info = new ApplicationInfo(real.getApplicationInfo());
        info.packageName = REPORT_PACKAGE;
        return info;
    }

    // 系统服务管理器内部会拿绑定 Context 的包名去系统登记/校验，
    // 必须由真 Application 创建，notify/alarm/job/clipboard/window/appops 全走真身。
    @Override
    public Object getSystemService(String name) {
        return real.getSystemService(name);
    }

    @Override
    public <T> T getSystemService(Class<T> serviceClass) {
        return real.getSystemService(serviceClass);
    }

    @Override
    public ContentResolver getContentResolver() {
        return real.getContentResolver();
    }

    @Override
    public Resources getResources() {
        return real.getResources();
    }

    @Override
    public AssetManager getAssets() {
        return real.getAssets();
    }

    @Override
    public PackageManager getPackageManager() {
        return real.getPackageManager();
    }

    @Override
    public Context createPackageContext(String packageName, int flags) throws PackageManager.NameNotFoundException {
        if (REPORT_PACKAGE.equals(packageName)) return this;
        return real.createPackageContext(packageName, flags);
    }

    // 生命周期回调注册转发给真 Application：假 Application 自己存回调永远不会被系统触发，
    // jar 若在 Init 里注册 ActivityLifecycleCallbacks，转发后才能真收到。
    @Override
    public void registerActivityLifecycleCallbacks(ActivityLifecycleCallbacks callback) {
        real.registerActivityLifecycleCallbacks(callback);
    }

    @Override
    public void unregisterActivityLifecycleCallbacks(ActivityLifecycleCallbacks callback) {
        real.unregisterActivityLifecycleCallbacks(callback);
    }

    /**
     * 兜底：jar 线程因伪装包名被系统服务拒（SecurityException 且信息含祖籍包名
     * 与 not owned by uid）时只记录诊断、不崩壳；其余未捕获异常原样交给原处理器
     * （含壳子自己的崩溃页机制），不吞真崩溃。主线程同类异常靠上面的真包名
     * 路径预防，这里主要保后台线程。
     */
    private static void installCrashGuard(Application real) {
        if (guardInstalled) return;
        synchronized (SpiderContext.class) {
            if (guardInstalled) return;
            guardInstalled = true;
            Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
                if (isFakePackageSecurity(error)) {
                    writeDiagnostic(real, thread, error);
                    return;
                }
                if (previous != null) previous.uncaughtException(thread, error);
            });
        }
    }

    private static boolean isFakePackageSecurity(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof SecurityException) {
                String msg = t.getMessage();
                if (msg != null && msg.contains(REPORT_PACKAGE) && msg.contains("not owned by uid")) return true;
            }
        }
        return false;
    }

    private static void writeDiagnostic(Application real, Thread thread, Throwable error) {
        try {
            File dir = new File(Environment.getExternalStorageDirectory(), "TV/TyLocalPy");
            if (!dir.exists()) dir.mkdirs();
            try (FileWriter writer = new FileWriter(new File(dir, "last-jar-diagnostic.txt"), true)) {
                writer.write("\n[spider-context-guard] thread=" + thread.getName()
                        + " swallowed=" + error + "\n");
            }
        } catch (Throwable ignored) {
        }
    }
}
