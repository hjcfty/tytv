package com.cfty.tv.lx;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 落雪播放页（官方 PlayDetail 复刻）：大封面、歌名歌手、歌词滚动高亮、
 * 进度条、上一首/播放暂停/下一首、播放模式、收藏。
 * 界面程序化构建，不依赖壳子资源；播放状态走 LxPlayer，歌词/封面走 LxApi。
 *
 * 设置生效（settings.json 现读）：common.allowProgressBarSeek 关则进度条不可拖；
 * player.isShowLyricTranslation / player.isShowLyricRoma 控制歌词行下翻译/罗马音副行
 * （数据走 LxApi.lyricFull 三路歌词，按时间戳对齐合并）；
 * player.isS2t 将歌词简体转繁体（常用字映射表，非完整转换，见 toTraditional）。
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
    private Button commentButton;
    private Button downloadButton;

    // 评论对话框状态
    private AlertDialog commentDialog;
    private final List<LxComments.Comment> commentData = new ArrayList<>();
    private CommentAdapter commentAdapter;
    private TextView commentStatus;
    private Button commentMoreButton;
    private Button commentNewTab;
    private Button commentHotTab;
    private String commentKey = "";
    private int commentPage = 0;
    private boolean commentHot = false;
    private boolean commentLoading = false;
    private boolean commentHasMore = false;
    private boolean downloading = false;

    private LxSong currentSong;
    private String currentKey = "";
    /** 当前曲三路歌词原文缓存（lyricFull），翻译/罗马音/繁体开关变化时本地重渲染不重拉。 */
    private LxApi.Lyric lastLyric;
    private String lastLyricKey = "";
    /** 上次渲染歌词时的设置签名，onResume 比对变化才重渲染。 */
    private String lyricSettingSig = "";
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
        applyProgressSeekSetting();
        // 设置页改了翻译/罗马音/繁体开关回来：用缓存歌词本地重渲染
        if (lastLyric != null && !lyricSettingSignature().equals(lyricSettingSig)) {
            renderLyricFromCache();
        }
        if (modeButton != null && player != null) {
            modeIndex = player.mode();
            modeButton.setText(MODE_NAMES[modeIndex]);
        }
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
        if (commentDialog != null) {
            commentDialog.dismiss();
            commentDialog = null;
        }
        try {
            // 销毁时存一次进度兜底（isSavePlayTime 开时；音乐继续播后续暂停/切歌会覆盖更新）
            if (player != null) player.savePlayProgress();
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
                if (fromUser && allowProgressSeek()) positionView.setText(formatMs(progress));
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                // common.allowProgressBarSeek 关：不可拖（setEnabled(false) 之外再现读守卫）
                dragging = allowProgressSeek();
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                boolean wasDragging = dragging;
                dragging = false;
                if (!wasDragging || !allowProgressSeek()) return;
                try {
                    player.seekTo(bar.getProgress());
                } catch (Exception ignored) {
                }
            }
        });
        applyProgressSeekSetting();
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

        // 评论 / 下载
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER);
        commentButton = textButton("评论");
        commentButton.setTextSize(14);
        commentButton.setOnClickListener(v -> showComments());
        actions.addView(commentButton, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        downloadButton = textButton("下载");
        downloadButton.setTextSize(14);
        downloadButton.setOnClickListener(v -> downloadCurrent());
        actions.addView(downloadButton, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        root.addView(actions);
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
        updateDownloadButton(song);
        if (key.equals(currentKey)) return;
        currentKey = key;
        if (commentDialog != null && commentDialog.isShowing() && !key.equals(commentKey)) {
            commentDialog.dismiss();
        }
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
            LxApi.Lyric lyric = null;
            try {
                // 三路歌词：原文+翻译+罗马音（tx QRC 有翻译/罗马音，其它平台多只有原文）
                lyric = LxApi.lyricFull(song);
            } catch (Exception ignored) {
            }
            if (lyric == null || lyric.lyric == null || lyric.lyric.trim().isEmpty()) {
                try {
                    String text = LxApi.lyric(song);
                    if (text != null && !text.trim().isEmpty()) {
                        if (lyric == null) lyric = new LxApi.Lyric();
                        lyric.lyric = text;
                    }
                } catch (Exception ignored) {
                }
            }
            final LxApi.Lyric result = lyric;
            ui(() -> {
                if (!key.equals(currentKey)) return; // 已切歌，丢弃迟到歌词
                lastLyric = result;
                lastLyricKey = key;
                renderLyricFromCache();
            });
        }).start();
    }

    /** 占位歌词（加载中/暂无播放）：清掉三路缓存，只显示一行。 */
    private void setLyricText(String text) {
        if (!alive()) return;
        lastLyric = null;
        lastLyricKey = "";
        lyricLines.clear();
        lyricLines.add(new LyricLine(0, text == null || text.trim().isEmpty() ? "暂无歌词" : text.trim()));
        currentLyricIndex = -1;
        lyricAdapter.notifyDataSetChanged();
        lyricList.setSelection(0);
    }

    private String lyricSettingSignature() {
        return settingBoolean("player.isShowLyricTranslation", false) + "/"
                + settingBoolean("player.isShowLyricRoma", false) + "/"
                + settingBoolean("player.isS2t", false);
    }

    /**
     * 按当前设置把缓存的三路歌词渲染成行：原文为主行，翻译/罗马音（开关开且有数据）
     * 按时间戳对齐拼到该行副行；player.isS2t 开时原文与翻译做简转繁。
     */
    private void renderLyricFromCache() {
        if (!alive()) return;
        lyricSettingSig = lyricSettingSignature();
        boolean showTranslation = settingBoolean("player.isShowLyricTranslation", false);
        boolean showRoma = settingBoolean("player.isShowLyricRoma", false);
        boolean s2t = settingBoolean("player.isS2t", false);
        lyricLines.clear();
        if (lastLyric != null) {
            List<LyricLine> main = parseLrc(lastLyric.lyric);
            Map<Long, String> translations = showTranslation ? lyricMap(lastLyric.tlyric) : null;
            Map<Long, String> romas = showRoma ? lyricMap(lastLyric.rlyric) : null;
            for (LyricLine line : main) {
                String text = s2t ? toTraditional(line.text) : line.text;
                StringBuilder sub = new StringBuilder();
                String translation = subLineAt(translations, line.timeMs);
                if (translation != null && !translation.isEmpty()) {
                    sub.append(s2t ? toTraditional(translation) : translation);
                }
                String roma = subLineAt(romas, line.timeMs);
                if (roma != null && !roma.isEmpty()) {
                    if (sub.length() > 0) sub.append('\n');
                    sub.append(roma);
                }
                lyricLines.add(new LyricLine(line.timeMs, text, sub.toString()));
            }
        }
        if (lyricLines.isEmpty()) {
            lyricLines.add(new LyricLine(0, "暂无歌词"));
        }
        currentLyricIndex = -1;
        lyricAdapter.notifyDataSetChanged();
        lyricList.setSelection(0);
    }

    /** 副歌词（翻译/罗马音）按时间戳建表；同时间戳多行用换行拼。 */
    private static Map<Long, String> lyricMap(String lrc) {
        Map<Long, String> map = new HashMap<>();
        for (LyricLine line : parseLrc(lrc)) {
            if (line.text == null || line.text.trim().isEmpty()) continue;
            String existing = map.get(line.timeMs);
            map.put(line.timeMs, existing == null ? line.text : existing + "\n" + line.text);
        }
        return map;
    }

    /** 取副行：先精确时间戳，找不到再取 600ms 内最近的一条（翻译 LRC 时间戳常有小偏差）。 */
    private static String subLineAt(Map<Long, String> map, long timeMs) {
        if (map == null || map.isEmpty()) return null;
        String exact = map.get(timeMs);
        if (exact != null) return exact;
        String best = null;
        long bestDiff = 601;
        for (Map.Entry<Long, String> entry : map.entrySet()) {
            long diff = Math.abs(entry.getKey() - timeMs);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = entry.getValue();
            }
        }
        return best;
    }

    private boolean settingBoolean(String key, boolean def) {
        try {
            return store != null && store.getSettingBoolean(key, def);
        } catch (Exception e) {
            return def;
        }
    }

    /** common.allowProgressBarSeek（默认开）：关则播放页进度条不可拖（仍随播放进度走）。 */
    private boolean allowProgressSeek() {
        return settingBoolean("common.allowProgressBarSeek", true);
    }

    private void applyProgressSeekSetting() {
        if (seekBar != null) seekBar.setEnabled(allowProgressSeek());
    }

    // 简转繁常用字映射（成对：简繁简繁…）。非完整转换表：未收录字保持原样，
    // 一简对多繁（如 干/发/后）取歌词最常见义；官方用完整转换库，本实现为轻量近似。
    private static final String S2T_PAIRS =
            "爱愛乐樂听聽说說话話语語词詞诗詩梦夢泪淚伤傷离離别別远遠长長时時間間过過还還来來没沒为為这這个個们們么麼里裏后後国國风風云雲飞飛鸟鳥鱼魚马馬龙龍凤鳳见見现現发發头頭脸臉恋戀记記忆憶怀懷愿願护護拥擁牵牽电電雾霧岛島乡鄉镇鎮爷爺儿兒岁歲昼晝晓曉游遊读讀写寫画畫书書学學问問丽麗难難轻輕浅淺浓濃欢歡忧憂独獨单單双雙谁誰无無经經将將会會让讓给給从從对對与與万萬亿億两兩几幾开開关關门門灯燈声聲响響红紅绿綠蓝藍黄黃叶葉树樹兰蘭莲蓮烟煙运運缘緣祸禍节節车車机機视視频頻网網络絡线線结結终終点點却卻暂暫温溫凉涼热熱阳陽灵靈总總应應該該当當觉覺转轉寻尋觅覓飘飄扬揚随隨荡蕩松鬆简簡單單复複杂雜满滿圆圓团團庆慶历歷传傳边邊滩灘屿嶼桥橋庄莊麦麥丰豐认認識識习習题題试試验驗图圖钢鋼弹彈边邊";
    private static final Map<Character, Character> S2T_MAP = buildS2tMap();

    private static Map<Character, Character> buildS2tMap() {
        Map<Character, Character> map = new HashMap<>();
        for (int i = 0; i + 1 < S2T_PAIRS.length(); i += 2) {
            map.put(S2T_PAIRS.charAt(i), S2T_PAIRS.charAt(i + 1));
        }
        return map;
    }

    static String toTraditional(String text) {
        if (text == null || text.isEmpty()) return text == null ? "" : text;
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            Character converted = S2T_MAP.get(c);
            sb.append(converted == null ? c : converted.charValue());
        }
        return sb.toString();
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
        /** 副行（翻译/罗马音，可多行），空串表示无。 */
        final String subText;

        LyricLine(long timeMs, String text) {
            this(timeMs, text, "");
        }

        LyricLine(long timeMs, String text, String subText) {
            this.timeMs = timeMs;
            this.text = text;
            this.subText = subText == null ? "" : subText;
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
            LyricLine line = lyricLines.get(position);
            if (line.subText.isEmpty()) {
                view.setText(line.text);
            } else {
                // 主行 + 副行（翻译/罗马音，小一号灰字）
                SpannableString spannable = new SpannableString(line.text + "\n" + line.subText);
                int subStart = line.text.length() + 1;
                spannable.setSpan(new RelativeSizeSpan(0.8f), subStart, spannable.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                spannable.setSpan(new ForegroundColorSpan(LxActivity.TEXT_SUB), subStart,
                        spannable.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                view.setText(spannable);
            }
            view.setTextSize(current ? 17 : 15);
            view.setTypeface(current ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            view.setTextColor(current ? LxActivity.PRIMARY_DARK : LxActivity.TEXT_SUB);
            return view;
        }
    }


    // ------------------------------------------------------------------ 评论 / 下载

    private void showComments() {
        if (!alive()) return;
        if (currentSong == null) {
            toast("暂无播放歌曲");
            return;
        }
        if (LxDownload.isLocalSong(currentSong)) {
            toast("本地歌曲暂无评论");
            return;
        }
        final LxSong song = currentSong;
        commentKey = LxActivity.songKey(song);
        commentHot = false;
        commentPage = 0;
        commentHasMore = false;
        commentData.clear();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(8), dp(16), dp(8));

        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        commentNewTab = textButton("最新评论");
        commentNewTab.setOnClickListener(v -> switchCommentTab(song, false));
        tabs.addView(commentNewTab, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        commentHotTab = textButton("热门评论");
        commentHotTab.setOnClickListener(v -> switchCommentTab(song, true));
        tabs.addView(commentHotTab, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        root.addView(tabs);

        commentStatus = new TextView(this);
        commentStatus.setTextSize(13);
        commentStatus.setTextColor(LxActivity.TEXT_SUB);
        commentStatus.setGravity(Gravity.CENTER);
        commentStatus.setPadding(0, dp(8), 0, dp(8));
        root.addView(commentStatus);

        ListView list = new ListView(this);
        list.setDivider(new ColorDrawable(LxActivity.DIVIDER));
        list.setDividerHeight(1);
        commentAdapter = new CommentAdapter();
        list.setAdapter(commentAdapter);
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(420)));

        commentMoreButton = textButton("加载更多");
        commentMoreButton.setVisibility(View.GONE);
        commentMoreButton.setOnClickListener(v -> loadComments(song, commentPage + 1));
        root.addView(commentMoreButton);

        commentDialog = new AlertDialog.Builder(this)
                .setTitle(LxActivity.safe(song.name) + " · 评论")
                .setView(root)
                .setNegativeButton("关闭", null)
                .create();
        commentDialog.setOnDismissListener(d -> {
            if (commentDialog == d) commentDialog = null;
        });
        commentDialog.show();
        updateCommentTabs();
        loadComments(song, 1);
    }

    private void switchCommentTab(LxSong song, boolean hot) {
        if (commentHot == hot || commentLoading) return;
        commentHot = hot;
        commentPage = 0;
        commentHasMore = false;
        commentData.clear();
        if (commentAdapter != null) commentAdapter.notifyDataSetChanged();
        updateCommentTabs();
        loadComments(song, 1);
    }

    private void updateCommentTabs() {
        if (commentNewTab != null) {
            commentNewTab.setTextColor(commentHot ? LxActivity.TEXT_SUB : LxActivity.PRIMARY_DARK);
            commentNewTab.setTypeface(commentHot ? Typeface.DEFAULT : Typeface.DEFAULT_BOLD);
        }
        if (commentHotTab != null) {
            commentHotTab.setTextColor(commentHot ? LxActivity.PRIMARY_DARK : LxActivity.TEXT_SUB);
            commentHotTab.setTypeface(commentHot ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
    }

    private void loadComments(LxSong song, int page) {
        if (commentLoading || song == null) return;
        final String key = LxActivity.songKey(song);
        final boolean hot = commentHot;
        commentLoading = true;
        if (commentStatus != null) commentStatus.setText("评论加载中…");
        if (commentMoreButton != null) commentMoreButton.setVisibility(View.GONE);
        LxComments.load(song, page, 20, hot, new LxComments.Callback() {
            @Override
            public void onResult(LxComments.Page result) {
                ui(() -> {
                    commentLoading = false;
                    // 切歌/切 tab/对话框已关：丢弃迟到结果
                    if (!key.equals(commentKey) || hot != commentHot
                            || commentDialog == null || !commentDialog.isShowing()) return;
                    commentPage = result.page;
                    commentHasMore = result.hasMore();
                    if (page == 1) commentData.clear();
                    commentData.addAll(result.comments);
                    commentAdapter.notifyDataSetChanged();
                    if (commentData.isEmpty()) {
                        commentStatus.setText("暂无评论");
                    } else {
                        commentStatus.setText("共 " + result.total + " 条评论，已加载 " + commentData.size() + " 条");
                    }
                    commentMoreButton.setVisibility(commentHasMore ? View.VISIBLE : View.GONE);
                });
            }

            @Override
            public void onError(String message) {
                ui(() -> {
                    commentLoading = false;
                    if (!key.equals(commentKey) || hot != commentHot
                            || commentDialog == null || !commentDialog.isShowing()) return;
                    commentStatus.setText(message == null ? "获取评论失败" : message);
                    commentMoreButton.setVisibility(commentData.isEmpty() ? View.GONE : View.VISIBLE);
                });
            }
        });
    }

    private class CommentAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return commentData.size();
        }

        @Override
        public Object getItem(int position) {
            return commentData.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            CommentHolder holder;
            if (convertView != null && convertView.getTag() instanceof CommentHolder) {
                holder = (CommentHolder) convertView.getTag();
            } else {
                LinearLayout row = new LinearLayout(LxPlayActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setPadding(dp(4), dp(10), dp(4), dp(10));
                holder = new CommentHolder();
                holder.avatar = new ImageView(LxPlayActivity.this);
                holder.avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
                holder.avatar.setBackground(rounded(LxActivity.CHIP_BG, dp(18)));
                row.addView(holder.avatar, new LinearLayout.LayoutParams(dp(36), dp(36)));
                LinearLayout texts = new LinearLayout(LxPlayActivity.this);
                texts.setOrientation(LinearLayout.VERTICAL);
                texts.setPadding(dp(10), 0, 0, 0);
                holder.meta = new TextView(LxPlayActivity.this);
                holder.meta.setTextSize(12);
                holder.meta.setTextColor(LxActivity.TEXT_SUB);
                texts.addView(holder.meta);
                holder.content = new TextView(LxPlayActivity.this);
                holder.content.setTextSize(15);
                holder.content.setTextColor(LxActivity.TEXT_MAIN);
                holder.content.setPadding(0, dp(3), 0, 0);
                texts.addView(holder.content);
                holder.reply = new TextView(LxPlayActivity.this);
                holder.reply.setTextSize(13);
                holder.reply.setTextColor(LxActivity.TEXT_SUB);
                holder.reply.setBackground(rounded(LxActivity.CHIP_BG, dp(8)));
                holder.reply.setPadding(dp(8), dp(6), dp(8), dp(6));
                LinearLayout.LayoutParams replyLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                replyLp.topMargin = dp(6);
                texts.addView(holder.reply, replyLp);
                row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                row.setTag(holder);
                convertView = row;
            }
            LxComments.Comment comment = commentData.get(position);
            StringBuilder meta = new StringBuilder(LxActivity.safe(comment.user));
            if (comment.time != null && !comment.time.isEmpty()) meta.append("  ·  ").append(comment.time);
            if (comment.like > 0) meta.append("  ·  ♥ ").append(comment.like);
            holder.meta.setText(meta.toString());
            holder.content.setText(LxActivity.safe(comment.content));
            if (comment.reply == null || comment.reply.isEmpty()) {
                holder.reply.setVisibility(View.GONE);
            } else {
                holder.reply.setVisibility(View.VISIBLE);
                StringBuilder reply = new StringBuilder();
                for (LxComments.Comment r : comment.reply) {
                    if (reply.length() > 0) reply.append('\n');
                    reply.append(LxActivity.safe(r.user)).append("：").append(LxActivity.safe(r.content));
                }
                holder.reply.setText(reply.toString());
            }
            if (comment.avatar != null && comment.avatar.startsWith("http")) {
                Glide.with(getApplicationContext())
                        .load(comment.avatar)
                        .placeholder(new ColorDrawable(LxActivity.CHIP_BG))
                        .error(new ColorDrawable(LxActivity.CHIP_BG))
                        .circleCrop()
                        .into(holder.avatar);
            } else {
                Glide.with(getApplicationContext()).clear(holder.avatar);
                holder.avatar.setImageDrawable(new ColorDrawable(LxActivity.CHIP_BG));
            }
            return convertView;
        }
    }

    private static class CommentHolder {
        ImageView avatar;
        TextView meta;
        TextView content;
        TextView reply;
    }

    private void downloadCurrent() {
        if (!alive() || downloading) return;
        if (currentSong == null) {
            toast("暂无播放歌曲");
            return;
        }
        if (LxDownload.isLocalSong(currentSong)) {
            toast("本地歌曲无需下载");
            return;
        }
        final LxSong song = currentSong;
        final String key = LxActivity.songKey(song);
        final String quality = LxActivity.quality(store);
        LxDownload.Item existing = LxDownload.find(this, song, quality);
        if (existing != null) {
            toast("已下载：" + existing.fileName);
            updateDownloadButton(song);
            return;
        }
        downloading = true;
        downloadButton.setText("下载中…");
        LxDownload.Callback callback = new LxDownload.Callback() {
            @Override
            public void onProgress(LxSong s, long downloaded, long total, int percent) {
                ui(() -> {
                    if (!key.equals(currentKey) || downloadButton == null) return;
                    downloadButton.setText(percent >= 0 ? "下载中 " + percent + "%" : "下载中…");
                });
            }

            @Override
            public void onSuccess(LxDownload.Item item) {
                ui(() -> {
                    downloading = false;
                    toast("已下载：" + item.fileName);
                    if (key.equals(currentKey)) updateDownloadButton(song);
                });
            }

            @Override
            public void onError(LxSong s, String message) {
                ui(() -> {
                    downloading = false;
                    toast(message == null ? "下载失败" : message);
                    if (key.equals(currentKey)) updateDownloadButton(song);
                });
            }
        };
        // 正在播放这首且已有直链：复用免二次取链；否则走音源脚本取链下载
        String url = player == null ? null : player.currentUrl();
        LxSong playing = player == null ? null : player.currentSong();
        if (url != null && url.startsWith("http") && playing != null
                && key.equals(LxActivity.songKey(playing))) {
            LxDownload.downloadWithUrl(this, song, quality, url, callback);
        } else {
            LxDownload.download(this, song, quality, callback);
        }
    }

    private void updateDownloadButton(LxSong song) {
        if (!alive() || downloadButton == null) return;
        if (downloading) return;
        if (song == null) {
            downloadButton.setText("下载");
            return;
        }
        if (LxDownload.isLocalSong(song)) {
            downloadButton.setText("本地歌曲");
            return;
        }
        downloadButton.setText(LxDownload.isDownloaded(this, song, LxActivity.quality(store))
                ? "已下载" : "下载");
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
