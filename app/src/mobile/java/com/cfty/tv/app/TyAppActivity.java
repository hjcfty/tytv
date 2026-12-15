package com.cfty.tv.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.impl.Callback;
import com.fongmi.android.tv.setting.CustomCspSetting;
import com.github.catvod.utils.Path;
import com.github.catvod.utils.Util;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** 应用页：以后新功能都往这里加。首项本地源导入（py 分享/打开/粘贴）。 */
public class TyAppActivity extends Activity {

    private static final int REQ_PICK = 4201;
    private static final String PREFIX = "ty_py_";
    private LinearLayout listBox;

    public static void start(Context context) {
        context.startActivity(new Intent(context, TyAppActivity.class));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        handleIncoming(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncoming(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshList();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private GradientDrawable cardBg() {
        GradientDrawable d = new GradientDrawable();
        d.setColor(0xFF33333F);
        d.setCornerRadius(dp(14));
        return d;
    }

    private TextView text(String s, float size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private Button button(String s, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(s);
        b.setTextColor(Color.WHITE);
        b.setTextSize(15);
        b.setAllCaps(false);
        GradientDrawable d = new GradientDrawable();
        d.setColor(0xFFEC4141);
        d.setCornerRadius(dp(12));
        b.setBackground(d);
        b.setOnClickListener(click);
        return b;
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xFF23232E);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(36), dp(18), dp(28));
        scroll.addView(root);

        root.addView(text("应用", 26, Color.WHITE, true));
        TextView sub = text("本地源与后续功能都在这里", 13, 0xFFAAAAAA, false);
        sub.setPadding(0, dp(4), 0, dp(18));
        root.addView(sub);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(cardBg());
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        card.addView(text("本地源导入", 18, Color.WHITE, true));
        TextView tip = text("导入 .py 源文件后自动生成站点，点播列表里就能用；也可以从文件管理器分享 .py 到天扬影视。", 13, 0xFFBBBBBB, false);
        tip.setPadding(0, dp(6), 0, dp(14));
        card.addView(tip);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button pick = button("选择文件导入", v -> pickFile());
        Button paste = button("粘贴导入", v -> pasteDialog());
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, dp(48), 1);
        half.rightMargin = dp(6);
        row.addView(pick, half);
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0, dp(48), 1);
        half2.leftMargin = dp(6);
        row.addView(paste, half2);
        card.addView(row);
        root.addView(card);

        TextView head = text("已导入本地源", 16, Color.WHITE, true);
        head.setPadding(0, dp(22), 0, dp(10));
        root.addView(head);
        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(listBox);

        LinearLayout followCard = new LinearLayout(this);
        followCard.setOrientation(LinearLayout.VERTICAL);
        followCard.setBackground(cardBg());
        followCard.setPadding(dp(16), dp(16), dp(16), dp(16));
        LinearLayout.LayoutParams fcp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fcp.topMargin = dp(18);
        followCard.addView(text("追更", 18, Color.WHITE, true));
        TextView ftip = text("底栏五格已满，追更入口移到应用页。", 13, 0xFFBBBBBB, false);
        ftip.setPadding(0, dp(6), 0, dp(14));
        followCard.addView(ftip);
        followCard.addView(button("打开追更", v -> {
            try { startActivity(new Intent().setClassName(this, "com.fongmi.android.tv.ui.activity.FollowingActivity")); }
            catch (Exception e) { Toast.makeText(this, "追更未启用", Toast.LENGTH_SHORT).show(); }
        }), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        root.addView(followCard, fcp);

        TextView more = text("更多功能以后往这里加", 13, 0xFF888888, false);
        more.setGravity(Gravity.CENTER);
        more.setPadding(0, dp(24), 0, 0);
        root.addView(more);

        setContentView(scroll);
    }

    private void refreshList() {
        if (listBox == null) return;
        listBox.removeAllViews();
        List<CustomCspSetting.Item> items = importedItems();
        if (items.isEmpty()) {
            TextView empty = text("还没有导入本地源", 14, 0xFF999999, false);
            empty.setPadding(0, dp(8), 0, dp(8));
            listBox.addView(empty);
            return;
        }
        for (CustomCspSetting.Item item : items) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(cardBg());
            row.setPadding(dp(16), dp(12), dp(10), dp(12));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(10);
            TextView name = text(item.getName(), 16, Color.WHITE, false);
            row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            TextView use = text("使用", 14, 0xFFEC4141, true);
            use.setPadding(dp(10), dp(6), dp(10), dp(6));
            use.setOnClickListener(v -> useSite(item));
            row.addView(use);
            TextView del = text("删除", 14, 0xFFBBBBBB, false);
            del.setPadding(dp(10), dp(6), dp(10), dp(6));
            del.setOnClickListener(v -> confirmDelete(item));
            row.addView(del);
            row.setOnClickListener(v -> useSite(item));
            listBox.addView(row, lp);
        }
    }

    private List<CustomCspSetting.Item> importedItems() {
        List<CustomCspSetting.Item> out = new ArrayList<>();
        try {
            for (CustomCspSetting.Item item : CustomCspSetting.load().getItems()) {
                if (item != null && item.getId() != null && item.getId().startsWith(PREFIX)) out.add(item);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private void useSite(CustomCspSetting.Item item) {
        for (Site site : VodConfig.get().getSites()) {
            if (site.getKey().equals(item.getKey())) {
                VodConfig.get().setHome(site);
                toast("已切换到「" + item.getName() + "」，回点播即可使用");
                finish();
                return;
            }
        }
        toast("站点还没加载出来，稍等或重开点播再试");
        reloadConfig();
    }

    private void confirmDelete(CustomCspSetting.Item item) {
        new AlertDialog.Builder(this)
                .setTitle("删除本地源")
                .setMessage("删除「" + item.getName() + "」？站点和源文件一起删。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (d, w) -> deleteItem(item))
                .show();
    }

    private void deleteItem(CustomCspSetting.Item item) {
        new Thread(() -> {
            try {
                CustomCspSetting.Registry registry = CustomCspSetting.load();
                List<CustomCspSetting.Item> items = new ArrayList<>(registry.getItems());
                items.removeIf(i -> i != null && item.getId().equals(i.getId()));
                registry.setItems(items);
                CustomCspSetting.save(registry);
                reloadConfig();
                runOnUiThread(() -> {
                    toast("已删除「" + item.getName() + "」");
                    refreshList();
                });
            } catch (Exception e) {
                runOnUiThread(() -> toast("删除失败：" + e.getMessage()));
            }
        }).start();
    }

    private void pickFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(intent, REQ_PICK);
        } catch (Exception e) {
            toast("没有可用的文件选择器");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK || resultCode != RESULT_OK || data == null) return;
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (!uris.isEmpty()) readAndConfirm(uris);
    }

    private void handleIncoming(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> streams = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (streams != null && !streams.isEmpty()) readAndConfirm(streams);
        } else if (Intent.ACTION_SEND.equals(action)) {
            Uri stream = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (stream != null) {
                List<Uri> uris = new ArrayList<>();
                uris.add(stream);
                readAndConfirm(uris);
                return;
            }
            String text = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (!TextUtils.isEmpty(text)) confirmImport(single("分享导入", text));
        } else if (Intent.ACTION_VIEW.equals(action) && intent.getData() != null) {
            List<Uri> uris = new ArrayList<>();
            uris.add(intent.getData());
            readAndConfirm(uris);
        }
    }

    private static class Pending {
        String name;
        String code;
        Pending(String name, String code) { this.name = name; this.code = code; }
    }

    private List<Pending> single(String name, String code) {
        List<Pending> list = new ArrayList<>();
        list.add(new Pending(name, code));
        return list;
    }

    private void readAndConfirm(List<Uri> uris) {
        new Thread(() -> {
            List<Pending> pendings = new ArrayList<>();
            for (Uri uri : uris) {
                try {
                    String name = displayName(uri);
                    String code = readUri(uri);
                    if (!TextUtils.isEmpty(code)) pendings.add(new Pending(stripExt(name), code));
                } catch (Exception ignored) {
                }
            }
            runOnUiThread(() -> {
                if (pendings.isEmpty()) toast("没读到文件内容");
                else confirmImport(pendings);
            });
        }).start();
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
        return TextUtils.isEmpty(name) ? "本地源" : name;
    }

    private String readUri(Uri uri) throws Exception {
        try (InputStream in = getContentResolver().openInputStream(uri);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            if (in == null) return "";
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }

    private String stripExt(String name) {
        String n = name == null ? "本地源" : name.trim();
        int slash = Math.max(n.lastIndexOf('/'), n.lastIndexOf('\\'));
        if (slash >= 0) n = n.substring(slash + 1);
        if (n.toLowerCase().endsWith(".py")) n = n.substring(0, n.length() - 3);
        return n.isEmpty() ? "本地源" : n;
    }

    private void pasteDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(10), dp(20), 0);
        EditText nameInput = new EditText(this);
        nameInput.setHint("源名称，如：我的源");
        box.addView(nameInput);
        EditText codeInput = new EditText(this);
        codeInput.setHint("把 .py 源代码粘贴到这里");
        codeInput.setMinLines(8);
        codeInput.setGravity(Gravity.TOP);
        box.addView(codeInput);
        new AlertDialog.Builder(this)
                .setTitle("粘贴导入")
                .setView(box)
                .setNegativeButton("取消", null)
                .setPositiveButton("导入", (d, w) -> {
                    String code = codeInput.getText().toString();
                    if (TextUtils.isEmpty(code.trim())) {
                        toast("代码是空的");
                        return;
                    }
                    String name = nameInput.getText().toString().trim();
                    confirmImport(single(name.isEmpty() ? "粘贴源" : name, code));
                })
                .show();
    }

    private void confirmImport(List<Pending> pendings) {
        StringBuilder msg = new StringBuilder();
        for (Pending p : pendings) {
            msg.append("· ").append(p.name);
            if (!p.code.contains("class Spider")) msg.append("（警告：没发现 class Spider，可能不是影视源）");
            msg.append("\n");
        }
        msg.append("\n导入后自动生成站点，同名源会覆盖旧的。");
        new AlertDialog.Builder(this)
                .setTitle("导入本地源")
                .setMessage(msg.toString())
                .setNegativeButton("取消", null)
                .setPositiveButton("导入", (d, w) -> doImport(pendings))
                .show();
    }

    private void doImport(List<Pending> pendings) {
        new Thread(() -> {
            try {
                CustomCspSetting.Registry registry = CustomCspSetting.load();
                List<CustomCspSetting.Item> items = new ArrayList<>(registry.getItems());
                for (Pending p : pendings) {
                    String hash = Util.md5(p.name).substring(0, 12);
                    String id = PREFIX + hash;
                    String fileName = sanitize(p.name) + ".py";
                    File file = CustomCspSetting.file(id, fileName);
                    Path.write(file, p.code.getBytes(StandardCharsets.UTF_8));
                    items.removeIf(i -> i != null && id.equals(i.getId()));
                    CustomCspSetting.Item item = new CustomCspSetting.Item();
                    item.setId(id);
                    item.setName(p.name);
                    item.setType(3);
                    item.setApi(CustomCspSetting.localUrl(id, fileName));
                    item.setSearchable(1);
                    item.setQuickSearch(1);
                    item.setChangeable(1);
                    item.setKey(PREFIX + hash);
                    items.add(0, item);
                }
                registry.setEnabled(true);
                registry.setItems(items);
                CustomCspSetting.save(registry);
                reloadConfig();
                runOnUiThread(() -> {
                    toast("导入成功，回点播就能看到站点");
                    refreshList();
                });
            } catch (Exception e) {
                runOnUiThread(() -> toast("导入失败：" + e.getMessage()));
            }
        }).start();
    }

    private String sanitize(String name) {
        String s = name == null ? "source" : name.replaceAll("[^\\p{L}\\p{N}_\\-]", "_");
        return s.isEmpty() ? "source" : s;
    }

    private void reloadConfig() {
        try {
            VodConfig.get().clear("ty-py-import").config(VodConfig.get().getConfig()).load(new Callback() {
            });
        } catch (Exception ignored) {
        }
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }
}
