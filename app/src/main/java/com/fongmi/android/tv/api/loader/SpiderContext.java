package com.fongmi.android.tv.api.loader;

import android.app.Application;
import android.content.Context;
import android.content.pm.ApplicationInfo;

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
 */
public class SpiderContext extends Application {

    private static final String REPORT_PACKAGE = "com.silent.android.webhtv";
    private static volatile SpiderContext instance;

    private final Application real;

    private SpiderContext(Application real) {
        this.real = real;
        attachBaseContext(real);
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

    @Override
    public String getPackageName() {
        return REPORT_PACKAGE;
    }

    @Override
    public String getOpPackageName() {
        return REPORT_PACKAGE;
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
        ApplicationInfo info = new ApplicationInfo(super.getApplicationInfo());
        info.packageName = REPORT_PACKAGE;
        return info;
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
}
