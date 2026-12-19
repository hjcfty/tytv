package com.cfty.tv.app;

import android.content.Context;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 第七十三刀：外部导入一次性令牌存储。
 * 打开方式/分享的原始单只进中转页，内容先复制到应用私有暂存区，
 * 应用页只认令牌：pending 未决可恢复、decided 已决永不复活。
 */
final class TyImportTokenStore {

    static final String EXTRA_TOKEN = "ty_import_token";
    static final String EXTRA_ERROR = "ty_import_error";
    private static final long DECIDED_KEEP_MS = 7L * 24 * 3600 * 1000;
    private static final long PENDING_KEEP_MS = 30L * 24 * 3600 * 1000;
    private static final long DEDUPE_MS = 5_000;

    static class Item {
        String name;
        String path;
    }

    static class Record {
        String id;
        String state;
        long created;
        String kind;
        String text;
        String error;
        List<Item> items = new ArrayList<>();
    }

    private static File dir(Context context) {
        File dir = new File(context.getFilesDir(), "ty_import_tokens");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    static File stagingDir(Context context, String id) {
        File dir = new File(dir(context), id);
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /** 同一张外部单短时重复投递到中转页时复用已有令牌，不生成第二个待处理导入。 */
    static synchronized String recentByFingerprint(Context context, String fingerprint) {
        if (TextUtils.isEmpty(fingerprint)) return null;
        cleanup(context);
        File[] files = dir(context).listFiles((d, name) -> name.endsWith(".json"));
        if (files == null) return null;
        long now = System.currentTimeMillis();
        for (File file : files) {
            try {
                JSONObject obj = new JSONObject(read(file));
                if (fingerprint.equals(obj.optString("fingerprint"))
                        && now - obj.optLong("created") < DEDUPE_MS) {
                    return obj.optString("id");
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    static synchronized void save(Context context, Record record, String fingerprint) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("id", record.id);
            obj.put("state", record.state);
            obj.put("created", record.created);
            obj.put("kind", record.kind == null ? "" : record.kind);
            obj.put("text", record.text == null ? "" : record.text);
            obj.put("error", record.error == null ? "" : record.error);
            obj.put("fingerprint", fingerprint == null ? "" : fingerprint);
            JSONArray array = new JSONArray();
            for (Item item : record.items) {
                JSONObject o = new JSONObject();
                o.put("name", item.name);
                o.put("path", item.path);
                array.put(o);
            }
            obj.put("items", array);
            write(new File(dir(context), record.id + ".json"), obj.toString());
        } catch (Exception ignored) {
        }
    }

    static synchronized Record load(Context context, String id) {
        if (TextUtils.isEmpty(id)) return null;
        try {
            File file = new File(dir(context), id + ".json");
            if (!file.isFile()) return null;
            JSONObject obj = new JSONObject(read(file));
            Record record = new Record();
            record.id = obj.optString("id");
            record.state = obj.optString("state");
            record.created = obj.optLong("created");
            record.kind = obj.optString("kind");
            record.text = obj.optString("text");
            record.error = obj.optString("error");
            JSONArray array = obj.optJSONArray("items");
            if (array != null) {
                for (int i = 0; i < array.length(); i++) {
                    JSONObject o = array.optJSONObject(i);
                    if (o == null) continue;
                    Item item = new Item();
                    item.name = o.optString("name");
                    item.path = o.optString("path");
                    record.items.add(item);
                }
            }
            return record;
        } catch (Exception e) {
            return null;
        }
    }

    static synchronized boolean isPending(Context context, String id) {
        if (TextUtils.isEmpty(id)) return true;
        Record record = load(context, id);
        return record != null && "pending".equals(record.state);
    }

    /** 保存/取消/打开已有源时先标已决再关窗：已决令牌系统怎么重投都不复活。 */
    static synchronized void markDecided(Context context, String id) {
        if (TextUtils.isEmpty(id)) return;
        Record record = load(context, id);
        if (record == null || "decided".equals(record.state)) return;
        record.state = "decided";
        String fingerprint = "";
        try {
            fingerprint = new JSONObject(read(new File(dir(context), id + ".json"))).optString("fingerprint");
        } catch (Exception ignored) {
        }
        save(context, record, fingerprint);
    }

    /** 最新一条未决令牌：未决时进程被杀，回来恢复同一令牌弹窗不静默丢。 */
    static synchronized Record latestPending(Context context) {
        cleanup(context);
        File[] files = dir(context).listFiles((d, name) -> name.endsWith(".json"));
        if (files == null) return null;
        Record best = null;
        for (File file : files) {
            String id = file.getName().replace(".json", "");
            Record record = load(context, id);
            if (record != null && "pending".equals(record.state)
                    && (best == null || record.created > best.created)) best = record;
        }
        return best;
    }

    static synchronized void cleanup(Context context) {
        File[] files = dir(context).listFiles((d, name) -> name.endsWith(".json"));
        if (files == null) return;
        long now = System.currentTimeMillis();
        for (File file : files) {
            try {
                JSONObject obj = new JSONObject(read(file));
                long age = now - obj.optLong("created");
                boolean decided = "decided".equals(obj.optString("state"));
                if ((decided && age > DECIDED_KEEP_MS) || (!decided && age > PENDING_KEEP_MS)) {
                    String id = obj.optString("id");
                    file.delete();
                    deleteRecursive(new File(dir(context), id));
                }
            } catch (Exception ignored) {
            }
        }
    }

    private static void deleteRecursive(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteRecursive(child);
        file.delete();
    }

    private static String read(File file) throws Exception {
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] data = new byte[(int) file.length()];
            int off = 0;
            int n;
            while (off < data.length && (n = in.read(data, off, data.length - off)) > 0) off += n;
            return new String(data, 0, off, StandardCharsets.UTF_8);
        }
    }

    private static void write(File file, String text) throws Exception {
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
        if (!tmp.renameTo(file)) {
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }
            tmp.delete();
        }
    }
}
