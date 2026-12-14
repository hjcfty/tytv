package com.cfty.tv.lx;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.resource.bitmap.RoundedCorners;
import com.bumptech.glide.request.RequestOptions;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 落雪播放页（官方 PlayDetail 复刻）：大封面、歌名歌手、歌词滚动高亮、
 * 进度条、上一首/播放暂停/下一首、播放模式、收藏。
 * 界面程序化构建，不依赖壳子资源；播放状态走 LxPlayer，歌词/封面走 LxApi。
 */
public class LxPlayActivity extends AppCompatActivity {

        // 与 LxPlayer.MODE_ORDER/RANDOM/SINGLE_LOOP/LIST_LOOP 一一对应
    private static final String[] MODE_NAMES = {"顺序播放", "随机播放", "单曲循环", "列表循环"};
    private static final Pattern LRC_TAG = Pattern.compile("\\[(\\d+):(\\d+)(?:\\.(\\d+))\\]");

    private LxPlayer player;
    private LxStore store;
    private LxPlayer.Listener playerListener;

    private ImageView cover;
    private TextView nameView;
    private TextView singerView;
    private ListView lyricList;
    private LyricAdapter lyricAdapter;
    private final List<LyricLine> lyricLines = new ArrayList<>();
    private int currentLyricIndex = -1;
    private SeekBar seekBar;
    private TextView positionView;
    private TextView durationView;
    private Button playButton;
    private Button modeButton;
    private Button favoriteButton;

    private LxSong currentSong;
    private String currentKey = "";
    private int modeIndex = 0;
    private boolean dragging = false;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            tick();
            handler.postDelayed(this, 500);
        }
    };

    public static void start(Activity activity) {
        activity.startActivity(new Intent(activity, LxPlayActivity.class));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new LxStore(this);
        player = LxPlayer.get(this);
        getWindow().setStatusBarColor(LxActivity.PRIMARY);
        setContentView(buildUi());
        playerListener = new LxPlayer.Listener() {
            @Override
            public void onSongChanged(LxSong song, int index) {
                ui(() -> showSong(song));
            }

            @Override
            public void onPlayState(boolean playing) {
                ui(() -> updatePlayButton(playing));
            }

            @Override
            public void onCompletion(LxSong song) {
            }

            @Override
            public void onError(String message) {
                ui(() -> toast(message));
            }
        };
        player.setListener(playerListener);
        showSong(player.currentSong());
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(ticker);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(ticker);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(ticker);
        try {
            if (player != null && playerListener != null) player.removeListener(playerListener);
            if (player != null) player.setListener(null);
        } catch (Exception ignored) {
        }
        playerListener = null;
        super.onDestroy();
    }

    // ------------------------------------------------------------------ UI

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);
        root.setPadding(dp(20), dp(8), dp(20), dp(16));

        // 顶栏：返回 + 标题
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        Button back = textButton("‹ 返回");
        back.setOnClickListener(v -> finish());
        bar.addView(back);
        TextView title = new TextView(this);
        title.setText("落雪音乐");
        title.setTextSize(16);
        title.setTextColor(LxActivity.PRIMARY_DARK);
        title.setGravity(Gravity.CENTER);
        bar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button spacer = textButton("‹ 返回");
        spacer.setVisibility(View.INVISIBLE);
        bar.addView(spacer);
        root.addView(bar);

        // 大封面
        cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackground(rounded(LxActivity.CHIP_BG, dp(12)));
        LinearLayout.LayoutParams coverLp = new LinearLayout.LayoutParams(dp(240), dp(240));
        coverLp.gravity = Gravity.CENTER_HORIZONTAL;
        coverLp.topMargin = dp(12);
        root.addView(cover, coverLp);

        // 歌名 / 歌手
        nameView = new TextView(this);
        nameView.setTextSize(20);
        nameView.setTypeface(Typeface.DEFAULT_BOLD);
        nameView.setTextColor(LxActivity.TEXT_MAIN);
        nameView.setGravity(Gravity.CENTER);
        nameView.setSingleLine(true);
        nameView.setEllipsize(TextUtils.TruncateAt.END);
        nameView.setPadding(0, dp(16), 0, 0);
        root.addView(nameView);
        singerView = new TextView(this);
        singerView.setTextSize(14);
        singerView.setTextColor(LxActivity.TEXT_SUB);
        singerView.setGravity(Gravity.CENTER);
        singerView.setSingleLine(true);
        singerView.setEllipsize(TextUtils.TruncateAt.END);
        singerView.setPadding(0, dp(4), 0, dp(8));
        root.addView(singerView);

        // 歌词
        lyricList = new ListView(this);
        lyricList.setDivider(null);
        lyricList.setSelector(new ColorDrawable(Color.TRANSPARENT));
        lyricList.setCacheColorHint(Color.TRANSPARENT);
        lyricList.setVerticalScrollBarEnabled(false);
        lyricAdapter = new LyricAdapter();
        lyricList.setAdapter(lyricAdapter);
        root.addView(lyricList, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        // 进度条
        LinearLayout progressRow = new LinearLayout(this);
        progressRow.setOrientation(LinearLayout.HORIZONTAL);
        progressRow.setGravity(Gravity.CENTER_VERTICAL);
        positionView = timeView("0:00");
        progressRow.addView(positionView);
        seekBar = new SeekBar(this);
        seekBar.setMax(1000);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser) positionView.setText(formatMs(progress));
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                dragging = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                dragging = false;
                try {
                    player.seekTo(bar.getProgress());
                } catch (Exception ignored) {
                }
            }
        });
        progressRow.addView(seekBar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        durationView = timeView("0:00");
        progressRow.addView(durationView);
        root.addView(progressRow);

        // 控制按钮：模式 / 上一首 / 播放暂停 / 下一首 / 收藏
        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        controls.setPadding(0, dp(8), 0, 0);
        modeIndex = player.mode();
        modeButton = textButton(MODE_NAMES[modeIndex]);
        modeButton.setTextSize(13);
        modeButton.setOnClickListener(v -> {
            try {
                modeIndex = player.cycleMode();
            } catch (Exception ignored) {
                modeIndex = player.mode();
            }
            modeButton.setText(MODE_NAMES[modeIndex]);
            toast(MODE_NAMES[modeIndex]);
        });
        controls.addView(modeButton, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button prev = textButton("◀◀");
        prev.setTextSize(20);
        prev.setOnClickListener(v -> {
            try {
                player.prev();
            } catch (Exception e) {
                toast("上一首失败");
            }
        });
        controls.addView(prev);
        playButton = new Button(this);
        playButton.setText("▶");
        playButton.setTextSize(22);
        playButton.setTextColor(Color.WHITE);
        playButton.setBackground(rounded(LxActivity.PRIMARY, dp(32)));
        playButton.setOnClickListener(v -> {
            try {
                player.toggle();
            } catch (Exception e) {
                toast("播放失败");
            }
            updatePlayButton(player.isPlaying());
        });
        LinearLayout.LayoutParams playLp = new LinearLayout.LayoutParams(dp(64), dp(64));
        playLp.leftMargin = dp(12);
        playLp.rightMargin = dp(12);
        controls.addView(playButton, playLp);
        Button next = textButton("▶▶");
        next.setTextSize(20);
        next.setOnClickListener(v -> {
            try {
                player.next();
            } catch (Exception e) {
                toast("下一首失败");
            }
        });
        controls.addView(next);
        favoriteButton = textButton("♡ 收藏");
        favoriteButton.setTextSize(14);
        favoriteButton.setOnClickListener(v -> {
            if (currentSong == null) return;
            boolean nowFavorite = LxActivity.toggleFavorite(store, currentSong);
            updateFavoriteButton(nowFavorite);
            toast(nowFavorite ? "已收藏" : "已取消收藏");
        });
        controls.addView(favoriteButton, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        root.addView(controls);
        return root;
    }

    private Button textButton(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextSize(15);
        button.setTextColor(LxActivity.PRIMARY_DARK);
        button.setBackgroundColor(Color.TRANSPARENT);
        button.setAllCaps(false);
        return button;
    }

    private TextView timeView(String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(12);
        view.setTextColor(LxActivity.TEXT_SUB);
        return view;
    }

    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(radius);
        return drawable;
    }

    // ------------------------------------------------------------------ 歌曲 / 歌词 / 封面

    private void showSong(LxSong song) {
        if (!alive()) return;
        currentSong = song;
        if (song == null) {
            currentKey = "";
            nameView.setText("暂无播放");
            singerView.setText("");
            setLyricText("");
            return;
        }
        String key = LxActivity.songKey(song);
        nameView.setText(LxActivity.safe(song.name));
        StringBuilder sub = new StringBuilder(LxActivity.safe(song.singer));
        if (song.albumName != null && !song.albumName.isEmpty()) {
            if (sub.length() > 0) sub.append(" · ");
            sub.append(song.albumName);
        }
        singerView.setText(sub.toString());
        updateFavoriteButton(LxActivity.isFavorite(store, song));
        updatePlayButton(player.isPlaying());
        if (key.equals(currentKey)) return;
        currentKey = key;
        loadCover(song);
        loadLyric(song, key);
    }

    private void loadCover(LxSong song) {
        if (!alive()) return;
        if (song.img != null && !song.img.isEmpty()) {
            glideCover(song.img);
            return;
        }
        glideCover(null);
        final String key = currentKey;
        new Thread(() -> {
            try {
                String pic = LxApi.pic(song);
                if (pic != null && !pic.isEmpty()) {
                    ui(() -> {
                        if (key.equals(currentKey)) glideCover(pic);
                    });
                }
            } catch (Exception ignored) {
            }
        }).start();
    }

    private void glideCover(String url) {
        if (!alive() || cover == null) return;
        if (url == null || url.isEmpty()) {
            Glide.with(getApplicationContext()).clear(cover);
            cover.setImageDrawable(new ColorDrawable(LxActivity.CHIP_BG));
            return;
        }
        Glide.with(getApplicationContext())
                .load(url)
                .placeholder(new ColorDrawable(LxActivity.CHIP_BG))
                .error(new ColorDrawable(LxActivity.CHIP_BG))
                .apply(RequestOptions.bitmapTransform(new RoundedCorners(dp(12))))
                .centerCrop()
                .into(cover);
    }

    private void loadLyric(LxSong song, String key) {
        if (!alive()) return;
        setLyricText("歌词加载中…");
        new Thread(() -> {
            String lyric = "";
            try {
                lyric = LxApi.lyric(song);
            } catch (Exception ignored) {
            }
            final String text = lyric == null ? "" : lyric;
            ui(() -> {
                if (key.equals(currentKey)) setLyricText(text);
            });
        }).start();
    }

    private void setLyricText(String lrc) {
        if (!alive()) return;
        lyricLines.clear();
        lyricLines.addAll(parseLrc(lrc));
        if (lyricLines.isEmpty()) {
            lyricLines.add(new LyricLine(0, lrc == null || lrc.trim().isEmpty() ? "暂无歌词" : lrc.trim()));
        }
        currentLyricIndex = -1;
        lyricAdapter.notifyDataSetChanged();
        lyricList.setSelection(0);
    }

    /** 解析 LRC：[mm:ss.xx]歌词，一行可带多个时间标签。 */
    static List<LyricLine> parseLrc(String lrc) {
        List<LyricLine> lines = new ArrayList<>();
        if (lrc == null || lrc.trim().isEmpty()) return lines;
        for (String raw : lrc.split("\\r?\\n")) {
            Matcher matcher = LRC_TAG.matcher(raw);
            List<Long> times = new ArrayList<>();
            int textStart = 0;
            while (matcher.find()) {
                long minute = Long.parseLong(matcher.group(1));
                long second = Long.parseLong(matcher.group(2));
                long millis = 0;
                String fraction = matcher.group(3);
                if (fraction != null && !fraction.isEmpty()) {
                    millis = Long.parseLong((fraction + "000").substring(0, 3));
                }
                times.add((minute * 60 + second) * 1000 + millis);
                textStart = matcher.end();
            }
            if (times.isEmpty()) continue;
            String text = raw.substring(textStart).trim();
            for (long time : times) lines.add(new LyricLine(time, text));
        }
        Collections.sort(lines, (a, b) -> Long.compare(a.timeMs, b.timeMs));
        return lines;
    }

    static class LyricLine {
        final long timeMs;
        final String text;

        LyricLine(long timeMs, String text) {
            this.timeMs = timeMs;
            this.text = text;
        }
    }

    private class LyricAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return lyricLines.size();
        }

        @Override
        public Object getItem(int position) {
            return lyricLines.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            TextView view;
            if (convertView instanceof TextView) {
                view = (TextView) convertView;
            } else {
                view = new TextView(LxPlayActivity.this);
                view.setGravity(Gravity.CENTER);
                view.setPadding(dp(8), dp(6), dp(8), dp(6));
            }
            boolean current = position == currentLyricIndex;
            view.setText(lyricLines.get(position).text);
            view.setTextSize(current ? 17 : 15);
            view.setTypeface(current ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            view.setTextColor(current ? LxActivity.PRIMARY_DARK : LxActivity.TEXT_SUB);
            return view;
        }
    }

    // ------------------------------------------------------------------ 进度同步

    /** 每 500ms 同步进度/歌词高亮/切歌（监听回调之外再兜底轮询）。 */
    private void tick() {
        if (!alive()) return;
        try {
            LxSong song = player.currentSong();
            if (song != null && !LxActivity.songKey(song).equals(currentKey)) showSong(song);
            long duration = player.getDuration();
            long position = player.getPosition();
            if (duration > 0) {
                seekBar.setMax((int) Math.min(duration, Integer.MAX_VALUE));
                if (!dragging) seekBar.setProgress((int) Math.min(position, Integer.MAX_VALUE));
                durationView.setText(formatMs(duration));
            }
            if (!dragging) positionView.setText(formatMs(position));
            updatePlayButton(player.isPlaying());
            updateLyricHighlight(position);
        } catch (Exception ignored) {
        }
    }

    private void updateLyricHighlight(long positionMs) {
        if (lyricLines.isEmpty()) return;
        int index = -1;
        for (int i = 0; i < lyricLines.size(); i++) {
            if (lyricLines.get(i).timeMs <= positionMs) index = i;
            else break;
        }
        if (index == currentLyricIndex) return;
        currentLyricIndex = index;
        lyricAdapter.notifyDataSetChanged();
        if (index >= 0) {
            int offset = lyricList.getHeight() / 3;
            lyricList.smoothScrollToPositionFromTop(index, offset);
        }
    }

    private void updatePlayButton(boolean playing) {
        if (!alive() || playButton == null) return;
        playButton.setText(playing ? "❚❚" : "▶");
    }

    private void updateFavoriteButton(boolean favorite) {
        if (!alive() || favoriteButton == null) return;
        favoriteButton.setText(favorite ? "♥ 已收藏" : "♡ 收藏");
        favoriteButton.setTextColor(favorite ? Color.rgb(220, 53, 69) : LxActivity.PRIMARY_DARK);
    }

    private static String formatMs(long ms) {
        if (ms < 0) ms = 0;
        long seconds = ms / 1000;
        return String.format("%d:%02d", seconds / 60, seconds % 60);
    }

    private void toast(String text) {
        if (!alive()) return;
        Toast.makeText(getApplicationContext(), text, Toast.LENGTH_SHORT).show();
    }

    private boolean alive() {
        return !isFinishing() && !isDestroyed();
    }

    /** 异步回调统一守卫：界面已销毁/正在关闭时丢弃 UI 更新，避免 Glide 等崩溃。 */
    private void ui(Runnable action) {
        if (action == null) return;
        runOnUiThread(() -> {
            if (alive()) action.run();
        });
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
