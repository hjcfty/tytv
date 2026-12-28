package com.cfty.tv.hiker;

import android.content.Context;
import android.os.Environment;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 海阔收藏/历史独立存储（第九十二刀）：TV/TyHiker/favorites.json 与
 * history.json，与规则、本地源、主壳收藏历史互不混排。条目按
 * 规则名+条目地址去重，最新在前；历史上限 200 条。
 */
public final class HkLibraryStore {

    private HkLibraryStore() {
    }

    public static final class Entry {
        public String ruleTitle = "";
        public String title = "";
        public String url = "";
        public String picUrl = "";
        public String desc = "";
        public long time;

        public String key() {
            return ruleTitle + "\n" + url;
        }
    }

    private static File dir(Context context) {
        File ext = new File(Environment.getExternalStorageDirectory(), "TV/TyHiker");
        if (!ext.isDirectory()) ext.mkdirs();
        if (ext.isDirectory()) return ext;
        File inner = new File(context.getFilesDir(), "TyHiker");
        if (!inner.isDirectory()) inner.mkdirs();
        return inner;
    }

    private static synchronized List<Entry> load(Context context, String name) {
        List<Entry> list = new ArrayList<>();
        File file = new File(dir(context), name);
        if (!file.isFile()) return list;
        try (InputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            JSONArray array = new JSONArray(new String(out.toByteArray(), StandardCharsets.UTF_8));
            for (int i = 0; i < array.length(); i++) {
                JSONObject obj = array.optJSONObject(i);
                if (obj == null) continue;
                Entry entry = new Entry();
                entry.ruleTitle = obj.optString("rule", "");
                entry.title = obj.optString("title", "");
                entry.url = obj.optString("url", "");
                entry.picUrl = obj.optString("pic", "");
                entry.desc = obj.optString("desc", "");
                entry.time = obj.optLong("time", 0);
                if (!entry.ruleTitle.isEmpty() && !entry.url.isEmpty()) list.add(entry);
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    private static synchronized void save(Context context, String name, List<Entry> list) {
        try {
            JSONArray array = new JSONArray();
            for (Entry entry : list) {
                JSONObject obj = new JSONObject();
                obj.put("rule", entry.ruleTitle);
                obj.put("title", entry.title);
                obj.put("url", entry.url);
                obj.put("pic", entry.picUrl);
                obj.put("desc", entry.desc);
                obj.put("time", entry.time);
                array.put(obj);
            }
            File file = new File(dir(context), name);
            File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
            try (OutputStream out = new FileOutputStream(tmp)) {
                out.write(array.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(file)) {
                try (OutputStream out = new FileOutputStream(file)) {
                    out.write(array.toString().getBytes(StandardCharsets.UTF_8));
                }
                tmp.delete();
            }
        } catch (Exception ignored) {
        }
    }

    private static Entry of(String ruleTitle, String title, String url, String picUrl, String desc) {
        Entry entry = new Entry();
        entry.ruleTitle = ruleTitle == null ? "" : ruleTitle;
        entry.title = title == null || title.isEmpty() ? entry.ruleTitle : title;
        entry.url = url == null ? "" : url;
        entry.picUrl = picUrl == null ? "" : picUrl;
        entry.desc = desc == null ? "" : desc;
        entry.time = System.currentTimeMillis();
        return entry;
    }

    public static List<Entry> favorites(Context context) {
        return load(context, "favorites.json");
    }

    public static List<Entry> history(Context context) {
        return load(context, "history.json");
    }

    public static boolean isFavorite(Context context, String ruleTitle, String url) {
        String key = (ruleTitle == null ? "" : ruleTitle) + "\n" + (url == null ? "" : url);
        for (Entry entry : favorites(context)) if (entry.key().equals(key)) return true;
        return false;
    }

    /** 收藏开关：已收藏则取消，未收藏则加入。返回操作后是否已收藏。 */
    public static synchronized boolean toggleFavorite(Context context, String ruleTitle,
                                                      String title, String url,
                                                      String picUrl, String desc) {
        List<Entry> list = favorites(context);
        Entry entry = of(ruleTitle, title, url, picUrl, desc);
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).key().equals(entry.key())) {
                list.remove(i);
                save(context, "favorites.json", list);
                return false;
            }
        }
        list.add(0, entry);
        save(context, "favorites.json", list);
        return true;
    }

    public static synchronized void addHistory(Context context, String ruleTitle,
                                               String title, String url,
                                               String picUrl, String desc) {
        if (url == null || url.isEmpty()) return;
        List<Entry> list = history(context);
        Entry entry = of(ruleTitle, title, url, picUrl, desc);
        list.removeIf(old -> old.key().equals(entry.key()));
        list.add(0, entry);
        while (list.size() > 200) list.remove(list.size() - 1);
        save(context, "history.json", list);
    }

    public static synchronized void remove(Context context, boolean favorite, Entry target) {
        String name = favorite ? "favorites.json" : "history.json";
        List<Entry> list = load(context, name);
        list.removeIf(old -> old.key().equals(target.key()));
        save(context, name, list);
    }

    public static synchronized void clear(Context context, boolean favorite) {
        save(context, favorite ? "favorites.json" : "history.json", new ArrayList<>());
    }
}
