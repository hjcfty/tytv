package com.fongmi.android.tv.api.loader;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.ApplicationInfo;

/**
 * 递给 jar Spider 的 Context 包装：部分 jar 作者按包名白名单检测壳子
 * （如潇洒 jar 写死 com.fongmi.android.tv / com.silent.android.webhtv / OK 壳子），
 * 本壳是三开 webhtv 的 fork，报祖籍包名 com.silent.android.webhtv 过白名单。
 * 只包装递给 jar 的这一份（单例，jar 存 Context 做身份比较也不乱），
 * 壳子内部包名、数据目录、安装更新都不受影响。
 */
public class SpiderContext extends ContextWrapper {

    private static final String REPORT_PACKAGE = "com.silent.android.webhtv";
    private static volatile SpiderContext instance;

    private SpiderContext(Context base) {
        super(base);
    }

    public static Context wrap(Context base) {
        if (base instanceof SpiderContext) return base;
        SpiderContext local = instance;
        if (local == null) {
            synchronized (SpiderContext.class) {
                local = instance;
                if (local == null) instance = local = new SpiderContext(base.getApplicationContext());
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
}
