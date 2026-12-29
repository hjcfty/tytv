package com.cfty.tv.modules;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.core.graphics.PathParser;

import com.fongmi.android.tv.ui.activity.SearchActivity;
import com.fongmi.android.tv.utils.ImgUtil;
import com.fongmi.vodplus.module.MediaCard;
import com.fongmi.vodplus.module.PageWidgets;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;
import java.util.function.IntConsumer;

/**
 * 第九十九刀：PageHost.widgets() 真实现。配色跟随天扬应用红白/黑色主题，
 * 不复制点播页布局代码。分类栏为横滑标签，选中天扬红。
 * 第一百零二刀：recommendations 横滑卡片（图/标题/remarks），
 * 点击按片名走宿主搜索，空列表返回 null。
 */
final class ModuleWidgets implements PageWidgets {

    static final int RED = 0xFFEC4141;

    final Context ctx;
    final boolean light;
    final int bg, card, fg, fg2, chip, stroke;

    ModuleWidgets(Context ctx) {
        this.ctx = ctx;
        light = ctx.getSharedPreferences("ty_app_theme", 0).getBoolean("light", true);
        if (light) {
            bg = 0xFFF7F7F9; card = Color.WHITE; fg = 0xFF222222;
            fg2 = 0xFF777777; chip = 0xFFF0F0F2; stroke = 0xFFE3E3E8;
        } else {
            bg = 0xFF23232E; card = 0xFF33333F; fg = Color.WHITE;
            fg2 = 0xFFAAAAAA; chip = 0xFF3D3D4A; stroke = 0xFF444452;
        }
    }

    int dp(int value) {
        return (int) (value * ctx.getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 第一百零五刀：与模块页统一——去默认阴影、按圆角裁剪，
     *  图片/徽标等内容不再以方角压出圆角背景。999 按胶囊半高裁。 */
    void smooth(android.view.View view, int radiusDp) {
        if (view == null) return;
        view.setElevation(0);
        view.setStateListAnimator(null);
        view.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(android.view.View v, android.graphics.Outline outline) {
                int r = radiusDp >= 999 ? v.getHeight() / 2 : dp(radiusDp);
                outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), r);
            }
        });
        view.setClipToOutline(true);
    }

    GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        d.setStroke(dp(1), stroke);
        return d;
    }

    @Override
    public TextView text(String value, Text style) {
        TextView view = new TextView(ctx);
        view.setText(value == null ? "" : value);
        switch (style == null ? Text.BODY : style) {
            case TITLE -> { view.setTextSize(22); view.setTypeface(null, android.graphics.Typeface.BOLD); view.setTextColor(fg); }
            case HEADING -> { view.setTextSize(17); view.setTypeface(null, android.graphics.Typeface.BOLD); view.setTextColor(fg); }
            case SECONDARY -> { view.setTextSize(14); view.setTextColor(fg2); }
            case CAPTION -> { view.setTextSize(12); view.setTextColor(fg2); }
            default -> { view.setTextSize(15); view.setTextColor(fg); }
        }
        return view;
    }

    @Override
    public TextView chip(String value, Runnable click) {
        TextView view = text(value, Text.BODY);
        view.setTextSize(14);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(14), dp(8), dp(14), dp(8));
        view.setBackground(rounded(chip, 999)); smooth(view, 999);
        view.setSingleLine(true);
        if (click != null) view.setOnClickListener(v -> click.run());
        return view;
    }

    @Override
    public ImageView icon(Icon icon, String description, Runnable click) {
        ImageView view = new ImageView(ctx);
        int res = switch (icon == null ? Icon.FORWARD : icon) {
            case SEARCH -> android.R.drawable.ic_menu_search;
            case SETTINGS -> android.R.drawable.ic_menu_preferences;
            case REFRESH -> android.R.drawable.ic_menu_rotate;
            case BACK -> android.R.drawable.ic_media_previous;
            case FORWARD -> android.R.drawable.ic_media_next;
        };
        view.setImageResource(res);
        view.setColorFilter(fg);
        view.setContentDescription(description);
        int size = dp(40);
        view.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        view.setPadding(dp(8), dp(8), dp(8), dp(8));
        if (click != null) view.setOnClickListener(v -> click.run());
        return view;
    }

    @Override
    public EditText search(String hint) {
        EditText view = new EditText(ctx);
        view.setHint(hint == null ? "" : hint);
        view.setHintTextColor(fg2);
        view.setTextColor(fg);
        view.setTextSize(15);
        view.setSingleLine(true);
        view.setPadding(dp(16), dp(12), dp(16), dp(12));
        view.setBackground(rounded(card, 999)); smooth(view, 999);
        return view;
    }

    @Override
    public void surface(View view) {
        if (view != null) view.setBackground(rounded(card, 14)); smooth(view, 14);
    }

    @Override
    public Drawable vector(String path, int sizeDp) {
        try {
            android.graphics.Path parsed = PathParser.createPathFromPathData(path);
            Drawable drawable = new Drawable() {
                @Override
                public void draw(android.graphics.Canvas canvas) {
                    android.graphics.Paint paint = new android.graphics.Paint(
                            android.graphics.Paint.ANTI_ALIAS_FLAG);
                    paint.setColor(fg);
                    float scale = Math.min(getBounds().width(), getBounds().height()) / 24f;
                    canvas.save();
                    canvas.translate(getBounds().left, getBounds().top);
                    canvas.scale(scale, scale);
                    canvas.drawPath(parsed, paint);
                    canvas.restore();
                }

                @Override public void setAlpha(int alpha) { }
                @Override public void setColorFilter(android.graphics.ColorFilter cf) { }
                @Override public int getOpacity() {
                    return android.graphics.PixelFormat.TRANSLUCENT;
                }
            };
            int size = dp(Math.max(1, sizeDp));
            drawable.setBounds(0, 0, size, size);
            return drawable;
        } catch (Throwable e) {
            return null;
        }
    }

    @Override
    public View categories(List<String> labels, int current, IntConsumer selected) {
        HorizontalScrollView scroll = new HorizontalScrollView(ctx);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(4), dp(6), dp(4), dp(6));
        if (labels != null) {
            for (int i = 0; i < labels.size(); i++) {
                int index = i;
                TextView item = chip(labels.get(i),
                        selected == null ? null : () -> selected.accept(index));
                if (i == current) {
                    item.setBackground(rounded(RED, 999)); smooth(item, 999);
                    item.setTextColor(Color.WHITE);
                }
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                lp.rightMargin = dp(8);
                row.addView(item, lp);
            }
        }
        scroll.addView(row);
        return scroll;
    }

    /**
     * 第一百零二刀：详情推荐横滑卡片。cards 每项取 title/poster/remarks
     * （兼容 name/pic/remark 等别名），无标题的卡跳过；一张可用卡都没有
     * 返回 null 让调用方隐藏整区。点击按片名启动宿主搜索
     * （SearchActivity.start(Activity, String)），站外 id 不参与取址。
     */
    @Override
    public View recommendations(JSONArray cards) {
        if (cards == null || cards.length() == 0) return null;
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(4), dp(6), dp(4), dp(6));
        for (int i = 0; i < cards.length(); i++) {
            JSONObject card = cards.optJSONObject(i);
            if (card == null) continue;
            String title = first(card, "title", "name", "vod_name");
            if (title.isEmpty()) continue;
            String poster = first(card, "poster", "pic", "vod_pic");
            String remarks = first(card, "remarks", "remark", "vod_remarks");
            View item = recommendationCard(title, poster, remarks);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(104), -2);
            lp.rightMargin = dp(10);
            row.addView(item, lp);
        }
        if (row.getChildCount() == 0) return null;
        HorizontalScrollView scroll = new HorizontalScrollView(ctx);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(row);
        return scroll;
    }

    private View recommendationCard(String title, String poster, String remarks) {
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(rounded(card, 12)); smooth(root, 12);
        ImageView image = new ImageView(ctx);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setBackground(rounded(chip, 12)); smooth(image, 12);
        root.addView(image, new LinearLayout.LayoutParams(-1, dp(140)));
        if (!poster.isEmpty()) ImgUtil.load("", poster, image);
        TextView titleView = text(title, Text.BODY);
        titleView.setTextSize(14);
        titleView.setMaxLines(2);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setPadding(dp(8), dp(6), dp(8), 0);
        root.addView(titleView, new LinearLayout.LayoutParams(-1, -2));
        TextView remarksView = text(remarks, Text.CAPTION);
        remarksView.setSingleLine(true);
        remarksView.setEllipsize(TextUtils.TruncateAt.END);
        remarksView.setPadding(dp(8), dp(2), dp(8), dp(8));
        remarksView.setVisibility(remarks.isEmpty() ? View.GONE : View.VISIBLE);
        root.addView(remarksView, new LinearLayout.LayoutParams(-1, -2));
        root.setOnClickListener(v -> {
            if (ctx instanceof Activity activity) SearchActivity.start(activity, title);
        });
        return root;
    }

    private static String first(JSONObject object, String... keys) {
        for (String key : keys) {
            String value = object.optString(key).trim();
            if (!value.isEmpty() && !"null".equals(value)) return value;
        }
        return "";
    }

    @Override
    public void mediaSurface(View view) {
        if (view != null) view.setBackground(rounded(chip, 12)); smooth(view, 12);
    }

    @Override
    public void floatingAction(TextView action) {
        if (action == null) return;
        action.setBackground(rounded(RED, 999)); smooth(action, 999);
        action.setTextColor(Color.WHITE);
        action.setPadding(dp(18), dp(12), dp(18), dp(12));
    }

    @Override
    public MediaCard mediaCard(int widthDp, int imageHeightDp) {
        return new Card(widthDp, imageHeightDp);
    }

    private final class Card implements MediaCard {
        private final LinearLayout root;
        private final ImageView image;
        private final TextView title;
        private final TextView badge;
        private final ProgressBar progress;

        Card(int widthDp, int imageHeightDp) {
            root = new LinearLayout(ctx);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackground(rounded(card, 12)); smooth(root, 12);
            root.setLayoutParams(new LinearLayout.LayoutParams(
                    dp(Math.max(72, widthDp)), -2));
            FrameLayout frame = new FrameLayout(ctx);
            image = new ImageView(ctx);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            frame.addView(image, new FrameLayout.LayoutParams(-1, dp(Math.max(72, imageHeightDp))));
            badge = text("", Text.CAPTION);
            badge.setTextColor(Color.WHITE);
            badge.setBackground(rounded(0xAA000000, 6)); smooth(badge, 6);
            badge.setPadding(dp(6), dp(2), dp(6), dp(2));
            FrameLayout.LayoutParams badgeLp = new FrameLayout.LayoutParams(-2, -2);
            badgeLp.gravity = Gravity.TOP | Gravity.END;
            badgeLp.setMargins(dp(6), dp(6), dp(6), dp(6));
            frame.addView(badge, badgeLp);
            root.addView(frame);
            progress = new ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal);
            progress.setMax(100);
            root.addView(progress, new LinearLayout.LayoutParams(-1, dp(3)));
            title = text("", Text.BODY);
            title.setTextSize(14);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setPadding(dp(8), dp(6), dp(8), dp(8));
            root.addView(title);
        }

        @Override
        public View view() { return root; }

        @Override
        public void bind(String titleText, String imageUrl, String badgeText,
                         int progressPercent, Runnable click) {
            title.setText(titleText == null ? "" : titleText);
            badge.setText(badgeText == null ? "" : badgeText);
            badge.setVisibility(TextUtils.isEmpty(badgeText) ? View.GONE : View.VISIBLE);
            progress.setProgress(Math.max(0, Math.min(100, progressPercent)));
            progress.setVisibility(progressPercent > 0 ? View.VISIBLE : View.GONE);
            if (!TextUtils.isEmpty(imageUrl)) ImgUtil.load("", imageUrl, image);
            else image.setImageDrawable(null);
            root.setOnClickListener(click == null ? null : v -> click.run());
        }

        @Override
        public void recycle() {
            image.setImageDrawable(null);
            root.setOnClickListener(null);
        }
    }
}
