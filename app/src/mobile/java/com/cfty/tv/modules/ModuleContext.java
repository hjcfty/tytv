package com.cfty.tv.modules;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.database.DatabaseErrorHandler;
import android.database.sqlite.SQLiteDatabase;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.util.Map;
import java.util.Set;

/**
 * 第九十九刀：Environment 隔离存储。协议要求 environment.context() 的文件、缓存与
 * SharedPreferences 按模块隔离命名；第九十七刀直接给了宿主 Context，模块偏好会与
 * 宿主/其他模块串名。本类只重定向存储类入口，资源/主题/系统服务仍委托宿主，
 * 界面仍应用 PageHost.context()。模块是受信任同进程代码，这不是安全沙箱，
 * 只是命名隔离，模块主动拿宿主 Context 仍能访问宿主数据。
 */
final class ModuleContext extends ContextWrapper {

    /** 宿主自用偏好名，旧数据迁移时不把它们当模块数据复制。 */
    private static final Set<String> HOST_PREFS = Set.of("ty_app_theme", "ty_local");

    private final String moduleId;
    private final File dataDir;
    private final File cacheDir;

    ModuleContext(Context base, ModuleRegistry reg, String moduleId) {
        super(base.getApplicationContext());
        this.moduleId = moduleId;
        this.dataDir = reg.data(moduleId);
        this.cacheDir = reg.cache(moduleId);
    }

    static String prefsPrefix(String moduleId) {
        return "module_" + moduleId.replaceAll("[^A-Za-z0-9._-]", "_") + "_";
    }

    @Override
    public synchronized SharedPreferences getSharedPreferences(String name, int mode) {
        String safe = name == null ? "" : name;
        String isolated = prefsPrefix(moduleId) + safe;
        File prefsDir = new File(getBaseContext().getFilesDir().getParentFile(), "shared_prefs");
        boolean isolatedExists = new File(prefsDir, isolated + ".xml").isFile();
        SharedPreferences prefs = getBaseContext().getSharedPreferences(isolated, mode);
        if (!isolatedExists) migrateLegacy(safe, prefs, prefsDir);
        return prefs;
    }

    /**
     * 第九十七/九十八刀模块偏好写在宿主命名空间（如配置生成器的 localpack）。
     * 隔离后首次访问同名偏好时把旧值复制进来（不删旧文件），避免升级丢数据；
     * 宿主自用名与应用默认偏好不复制。复制后以隔离文件为准，旧文件不再读。
     */
    private void migrateLegacy(String name, SharedPreferences target, File prefsDir) {
        try {
            if (name.isEmpty() || HOST_PREFS.contains(name)) return;
            if (!new File(prefsDir, name + ".xml").isFile()) return;
            Map<String, ?> legacy = getBaseContext()
                    .getSharedPreferences(name, MODE_PRIVATE).getAll();
            if (legacy.isEmpty()) return;
            SharedPreferences.Editor editor = target.edit();
            for (Map.Entry<String, ?> e : legacy.entrySet()) {
                Object v = e.getValue();
                if (v instanceof String s) editor.putString(e.getKey(), s);
                else if (v instanceof Boolean b) editor.putBoolean(e.getKey(), b);
                else if (v instanceof Integer n) editor.putInt(e.getKey(), n);
                else if (v instanceof Long n) editor.putLong(e.getKey(), n);
                else if (v instanceof Float n) editor.putFloat(e.getKey(), n);
                else if (v instanceof Set<?> set) {
                    @SuppressWarnings("unchecked")
                    Set<String> strings = (Set<String>) set;
                    editor.putStringSet(e.getKey(), strings);
                }
            }
            editor.apply();
        } catch (Throwable ignored) {
            // 迁移失败不挡模块运行，隔离偏好从空开始。
        }
    }

    @Override
    public File getFilesDir() {
        File dir = new File(dataDir, "files");
        dir.mkdirs();
        return dir;
    }

    @Override
    public File getCacheDir() {
        cacheDir.mkdirs();
        return cacheDir;
    }

    @Override
    public File getCodeCacheDir() {
        File dir = new File(cacheDir, "code");
        dir.mkdirs();
        return dir;
    }

    @Override
    public File getDir(String name, int mode) {
        File dir = new File(dataDir, "app_" + sanitize(name));
        dir.mkdirs();
        return dir;
    }

    @Override
    public File getExternalFilesDir(String type) {
        File dir = new File(dataDir, "external" + (type == null ? "" : "/" + sanitize(type)));
        dir.mkdirs();
        return dir;
    }

    @Override
    public File[] getExternalFilesDirs(String type) {
        return new File[]{getExternalFilesDir(type)};
    }

    @Override
    public File getExternalCacheDir() {
        File dir = new File(cacheDir, "external");
        dir.mkdirs();
        return dir;
    }

    @Override
    public File[] getExternalCacheDirs() {
        return new File[]{getExternalCacheDir()};
    }

    @Override
    public FileInputStream openFileInput(String name) throws FileNotFoundException {
        return new FileInputStream(new File(getFilesDir(), sanitize(name)));
    }

    @Override
    public FileOutputStream openFileOutput(String name, int mode) throws FileNotFoundException {
        return new FileOutputStream(new File(getFilesDir(), sanitize(name)),
                (mode & MODE_APPEND) != 0);
    }

    @Override
    public boolean deleteFile(String name) {
        return new File(getFilesDir(), sanitize(name)).delete();
    }

    @Override
    public String[] fileList() {
        String[] names = getFilesDir().list();
        return names == null ? new String[0] : names;
    }

    @Override
    public File getDatabasePath(String name) {
        File dir = new File(dataDir, "databases");
        dir.mkdirs();
        return new File(dir, sanitize(name));
    }

    @Override
    public SQLiteDatabase openOrCreateDatabase(String name, int mode,
                                               SQLiteDatabase.CursorFactory factory) {
        return SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).getPath(), factory);
    }

    @Override
    public SQLiteDatabase openOrCreateDatabase(String name, int mode,
                                               SQLiteDatabase.CursorFactory factory,
                                               DatabaseErrorHandler errorHandler) {
        return SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).getPath(), factory, errorHandler);
    }

    @Override
    public boolean deleteDatabase(String name) {
        return SQLiteDatabase.deleteDatabase(getDatabasePath(name));
    }

    @Override
    public String[] databaseList() {
        File dir = new File(dataDir, "databases");
        String[] names = dir.list();
        return names == null ? new String[0] : names;
    }

    private static String sanitize(String name) {
        String value = name == null ? "" : name.replace('\\', '/');
        int slash = value.lastIndexOf('/');
        if (slash >= 0) value = value.substring(slash + 1);
        return value.isEmpty() || value.equals(".") || value.equals("..") ? "unnamed" : value;
    }
}
