package com.cfty.tv.app;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 第七十三刀：外部导入无界面中转页。
 * 打开方式/分享的原始单只到这里：内容先复制到应用私有暂存区，
 * 生成一次性令牌后只把令牌交给应用页，立刻 finish 不留任务痕迹。
 * 任务原始启动单从此是普通内部页，系统重投不会再触发导入弹窗。
 */
public class TyImportActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent intent = getIntent();
        if (intent == null) {
            finish();
            return;
        }
        // 第二道保险：从最近任务拉回的旧单直接忽略，不再处理。
        if ((intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) {
            finish();
            return;
        }
        String action = intent.getAction();
        Uri data = intent.getData();
        String text = intent.getStringExtra(Intent.EXTRA_TEXT);
        List<Uri> uris = collectUris(intent);
        String fingerprint = fingerprint(action, data, uris, text);
        String existing = TyImportTokenStore.recentByFingerprint(this, fingerprint);
        if (existing != null) {
            openApp(existing, null);
            finish();
            return;
        }
        new Thread(() -> {
            TyImportTokenStore.Record record = new TyImportTokenStore.Record();
            record.id = TyImportTokenStore.newId();
            record.state = "pending";
            record.created = System.currentTimeMillis();
            List<String> errors = new ArrayList<>();
            if (!uris.isEmpty()) {
                record.kind = "files";
                File staging = TyImportTokenStore.stagingDir(this, record.id);
                int index = 0;
                for (Uri uri : uris) {
                    index++;
                    String name = displayName(uri);
                    File target = new File(staging, index + "_" + safeName(name));
                    try {
                        copyUri(uri, target);
                        TyImportTokenStore.Item item = new TyImportTokenStore.Item();
                        item.name = name;
                        item.path = target.getAbsolutePath();
                        record.items.add(item);
                    } catch (Exception e) {
                        errors.add(name + "：" + (e.getMessage() == null ? "读不到文件" : e.getMessage()));
                    }
                }
            } else if (Intent.ACTION_VIEW.equals(action) && data != null) {
                record.kind = "files";
                String name = displayName(data);
                File target = new File(TyImportTokenStore.stagingDir(this, record.id), "1_" + safeName(name));
                try {
                    copyUri(data, target);
                    TyImportTokenStore.Item item = new TyImportTokenStore.Item();
                    item.name = name;
                    item.path = target.getAbsolutePath();
                    record.items.add(item);
                } catch (Exception e) {
                    errors.add(name + "：" + (e.getMessage() == null ? "读不到文件" : e.getMessage()));
                }
            } else if (!TextUtils.isEmpty(text)) {
                record.kind = "text";
                record.text = text;
            }
            if (record.items.isEmpty() && TextUtils.isEmpty(record.text)) {
                String msg = errors.isEmpty() ? "没读到要导入的内容" : "导入失败：" + join(errors);
                runOnUiThread(() -> {
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                    finish();
                });
                return;
            }
            if (!errors.isEmpty()) record.error = "部分文件读不到：" + join(errors);
            TyImportTokenStore.save(this, record, fingerprint);
            String id = record.id;
            String error = record.error;
            runOnUiThread(() -> {
                openApp(id, error);
                finish();
            });
        }).start();
    }

    private void openApp(String tokenId, String error) {
        Intent target = new Intent(this, TyAppActivity.class);
        target.putExtra(TyImportTokenStore.EXTRA_TOKEN, tokenId);
        if (!TextUtils.isEmpty(error)) target.putExtra(TyImportTokenStore.EXTRA_ERROR, error);
        target.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(target);
    }

    /** EXTRA_STREAM 单/多 + ClipData 两路收集去重，有些应用多文件只放 ClipData。 */
    private List<Uri> collectUris(Intent intent) {
        Set<String> seen = new LinkedHashSet<>();
        List<Uri> out = new ArrayList<>();
        try {
            Object stream = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (stream instanceof Uri) addUri(out, seen, (Uri) stream);
        } catch (Exception ignored) {
        }
        try {
            ArrayList<Uri> streams = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (streams != null) for (Uri uri : streams) addUri(out, seen, uri);
        } catch (Exception ignored) {
        }
        if (intent.getClipData() != null) {
            for (int i = 0; i < intent.getClipData().getItemCount(); i++) {
                addUri(out, seen, intent.getClipData().getItemAt(i).getUri());
            }
        }
        return out;
    }

    private void addUri(List<Uri> out, Set<String> seen, Uri uri) {
        if (uri == null) return;
        if (seen.add(uri.toString())) out.add(uri);
    }

    private void copyUri(Uri uri, File target) throws Exception {
        try (InputStream in = getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(target)) {
            if (in == null) throw new Exception("文件授权失效或文件不存在");
            byte[] buf = new byte[8192];
            int n;
            long total = 0;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                total += n;
                if (total > 50L * 1024 * 1024) throw new Exception("文件超过 50MB，不像源文件");
            }
            if (total == 0) throw new Exception("文件是空的");
        }
    }

    private String displayName(Uri uri) {
        String name = null;
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) name = cursor.getString(idx);
            }
        } catch (Exception ignored) {
        }
        if (TextUtils.isEmpty(name)) name = uri.getLastPathSegment();
        if (!TextUtils.isEmpty(name)) {
            int slash = name.lastIndexOf('/');
            if (slash >= 0) name = name.substring(slash + 1);
            name = Uri.decode(name);
        }
        return TextUtils.isEmpty(name) ? "本地源.py" : name;
    }

    private String safeName(String name) {
        String safe = name == null ? "source.py" : name.replaceAll("[\\\\/:*?\"<>|]", "_");
        return safe.isEmpty() ? "source.py" : safe;
    }

    private String join(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            if (sb.length() > 0) sb.append("；");
            sb.append(s);
        }
        return sb.toString();
    }

    private String fingerprint(String action, Uri data, List<Uri> uris, String text) {
        StringBuilder raw = new StringBuilder();
        raw.append(action).append('|').append(data).append('|');
        for (Uri uri : uris) raw.append(uri).append(';');
        raw.append('|').append(text == null ? "" : text);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(raw.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format(Locale.ROOT, "%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return raw.toString();
        }
    }
}
