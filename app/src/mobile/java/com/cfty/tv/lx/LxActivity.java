package com.cfty.tv.lx;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import java.util.ArrayList;
import java.util.List;

/**
 * 落雪主页（天扬影视音乐模块，独立包 com.cfty.tv.lx）。
 * 骨架版：搜索框 + 五平台切换 + 结果列表。酷我/酷狗搜索已通，
 * QQ/网易/咪咕下一刀；播放待音源脚本执行层接通。
 * 界面程序化构建，不依赖壳子资源，避免与上游资源冲突。
 */
public class LxActivity extends AppCompatActivity {

    private EditText input;
    private ProgressBar progress;
    private TextView status;
    private ListView listView;
    private ArrayAdapter<String> adapter;
    private final List<LxSong> songs = new ArrayList<>();
    private final List<Button> sourceButtons = new ArrayList<>();
    private String source = "kw";
    private LxScriptEngine engine;

    public static void start(Activity activity) {
        activity.startActivity(new Intent(activity, LxActivity.class));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        engine = new LxScriptEngine(this);
        setContentView(buildUi());
        updateSourceButtons();
        int count = engine.scriptNames().size();
        status.setText(count > 0 ? "已导入音源 " + count + " 个" : "未导入音源脚本（播放需要 LX 音源）");
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(12);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("落雪音乐");
        title.setTextSize(22);
        title.setTextColor(Color.rgb(255, 89, 1));
        root.addView(title);

        LinearLayout searchRow = new LinearLayout(this);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        input = new EditText(this);
        input.setHint("搜索歌曲 / 歌手");
        input.setSingleLine(true);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                doSearch();
                return true;
            }
            return false;
        });
        searchRow.addView(input, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        Button search = new Button(this);
        search.setText("搜索");
        search.setOnClickListener(v -> doSearch());
        searchRow.addView(search);
        root.addView(searchRow);

        LinearLayout sourceRow = new LinearLayout(this);
        sourceRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < LxSearch.SOURCES.length; i++) {
            final String src = LxSearch.SOURCES[i];
            Button btn = new Button(this);
            btn.setText(LxSearch.SOURCE_NAMES[i]);
            btn.setTextSize(13);
            btn.setOnClickListener(v -> {
                source = src;
                updateSourceButtons();
                if (!LxSearch.isSupported(src)) status.setText(LxSearch.SOURCE_NAMES[indexOf(src)] + "搜索下一刀移植，先用酷我/酷狗");
            });
            sourceButtons.add(btn);
            sourceRow.addView(btn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        }
        root.addView(sourceRow);

        progress = new ProgressBar(this);
        progress.setVisibility(View.GONE);
        LinearLayout progressRow = new LinearLayout(this);
        progressRow.setGravity(Gravity.CENTER);
        progressRow.addView(progress);
        root.addView(progressRow);

        status = new TextView(this);
        status.setTextSize(13);
        root.addView(status);

        listView = new ListView(this);
        adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<>());
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= songs.size()) return;
            LxSong song = songs.get(position);
            engine.requestMusicUrl(song, "320k", new LxScriptEngine.Callback() {
                @Override
                public void onResult(String url) {
                    Toast.makeText(LxActivity.this, url, Toast.LENGTH_LONG).show();
                }

                @Override
                public void onError(String message) {
                    Toast.makeText(LxActivity.this, song.name + "：" + message, Toast.LENGTH_LONG).show();
                }
            });
        });
        root.addView(listView, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        return root;
    }

    private void doSearch() {
        String keyword = input.getText().toString().trim();
        if (keyword.isEmpty()) {
            Toast.makeText(this, "先输入关键词", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!LxSearch.isSupported(source)) {
            status.setText("该平台搜索下一刀移植，先用酷我/酷狗");
            return;
        }
        progress.setVisibility(View.VISIBLE);
        status.setText("搜索中…");
        new Thread(() -> {
            try {
                List<LxSong> result = LxSearch.search(source, keyword, 1, 30);
                runOnUiThread(() -> {
                    progress.setVisibility(View.GONE);
                    songs.clear();
                    songs.addAll(result);
                    adapter.clear();
                    for (LxSong song : result) adapter.add(song.toString());
                    adapter.notifyDataSetChanged();
                    status.setText("共 " + result.size() + " 首");
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    progress.setVisibility(View.GONE);
                    status.setText("搜索失败：" + e.getMessage());
                });
            }
        }).start();
    }

    private void updateSourceButtons() {
        for (int i = 0; i < sourceButtons.size(); i++) {
            boolean selected = LxSearch.SOURCES[i].equals(source);
            sourceButtons.get(i).setTextColor(selected ? Color.rgb(255, 89, 1) : Color.GRAY);
        }
    }

    private int indexOf(String src) {
        for (int i = 0; i < LxSearch.SOURCES.length; i++) if (LxSearch.SOURCES[i].equals(src)) return i;
        return 0;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
