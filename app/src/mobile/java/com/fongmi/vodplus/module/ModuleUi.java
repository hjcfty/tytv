/* 常用原生控件工厂，默认控件跟随宿主 Material 主题。 */
package com.fongmi.vodplus.module;

import android.content.Context;
import android.text.InputType;
import android.widget.Button;
import android.widget.LinearLayout;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

public final class ModuleUi {
    private ModuleUi() {}

    public static int dp(Context context, int value) {
        return Math.round(context.getResources().getDisplayMetrics().density * value);
    }

    public static LinearLayout column(Context context) {
        LinearLayout view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(context, 16);
        view.setPadding(padding, padding, padding, padding);
        return view;
    }

    public static Button button(Context context, String title, Runnable action) {
        MaterialButton button =
                new MaterialButton(
                        context,
                        null,
                        com.google.android.material.R.attr.materialButtonOutlinedStyle);
        button.setText(title);
        button.setAllCaps(false);
        button.setTag("theme:surface");
        button.setMinHeight(dp(context, 52));
        button.setOnClickListener(view -> action.run());
        return button;
    }

    /** 主操作交由宿主按页面或面板背景配色。 */
    public static Button primary(Context context, String title, Runnable action) {
        MaterialButton button = new MaterialButton(context);
        button.setText(title);
        button.setAllCaps(false);
        button.setMinHeight(dp(context, 52));
        button.setTag("theme:action_primary");
        button.setOnClickListener(view -> action.run());
        return button;
    }

    public static android.widget.RadioButton radio(Context context, String title) {
        var radio = new com.google.android.material.radiobutton.MaterialRadioButton(context);
        radio.setText(title);
        radio.setTag("theme:control_row");
        radio.setMinHeight(dp(context, 50));
        return radio;
    }

    /** 紧凑面板的标题和底部文字操作使用宿主 Material 字体与颜色。 */
    public static android.widget.TextView panelTitle(Context context, String title) {
        android.widget.TextView text = new android.widget.TextView(context);
        text.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleLarge);
        text.setText(title);
        androidx.core.view.ViewCompat.setAccessibilityHeading(text, true);
        return text;
    }

    public static Button textButton(Context context, String title, Runnable action) {
        MaterialButton button = new MaterialButton(context, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        button.setText(title);
        button.setAllCaps(false);
        button.setTag("theme:text_action");
        button.setOnClickListener(v -> action.run());
        return button;
    }

    /** 原生 Material 3 标签栏，选中指示器、字色和滚动由宿主主题控制。 */
    public static android.view.View tabs(Context context, String[] titles, int current,
                                         java.util.function.IntConsumer selected) {
        var tabs = new com.google.android.material.tabs.TabLayout(context);
        tabs.setTabMode(com.google.android.material.tabs.TabLayout.MODE_SCROLLABLE);
        tabs.setTabGravity(com.google.android.material.tabs.TabLayout.GRAVITY_CENTER);
        for (int i = 0; i < titles.length; i++) tabs.addTab(tabs.newTab().setText(titles[i]), i == current);
        tabs.addOnTabSelectedListener(new com.google.android.material.tabs.TabLayout.OnTabSelectedListener() {
            public void onTabSelected(com.google.android.material.tabs.TabLayout.Tab tab) { selected.accept(tab.getPosition()); }
            public void onTabUnselected(com.google.android.material.tabs.TabLayout.Tab tab) {}
            public void onTabReselected(com.google.android.material.tabs.TabLayout.Tab tab) { selected.accept(tab.getPosition()); }
        });
        return tabs;
    }

    /** 面板卡片复用 MaterialCardView 默认形状和主题。 */
    public static android.view.View card(Context context, android.view.View content, Runnable click) {
        var card = new com.google.android.material.card.MaterialCardView(context);
        card.addView(content, -1, -2);
        if (click != null) card.setOnClickListener(v -> click.run());
        return card;
    }

    public static android.widget.TextView label(Context context, CharSequence text, PageWidgets.Text role) {
        var label = new com.google.android.material.textview.MaterialTextView(context);
        int style = switch (role) {
            case TITLE -> com.google.android.material.R.style.TextAppearance_Material3_TitleLarge;
            case HEADING -> com.google.android.material.R.style.TextAppearance_Material3_TitleMedium;
            case SECONDARY, CAPTION -> com.google.android.material.R.style.TextAppearance_Material3_BodySmall;
            default -> com.google.android.material.R.style.TextAppearance_Material3_BodyMedium;
        };
        label.setTextAppearance(style);
        int color = role == PageWidgets.Text.SECONDARY || role == PageWidgets.Text.CAPTION
                ? com.google.android.material.R.attr.colorOnSurfaceVariant : com.google.android.material.R.attr.colorOnSurface;
        label.setTextColor(com.google.android.material.color.MaterialColors.getColor(context, color, "ModuleUi"));
        label.setText(text);
        return label;
    }

    public static android.view.View assistChip(Context context, String title) {
        var chip = new com.google.android.material.chip.Chip(context);
        chip.setText(title);
        chip.setCheckable(false);
        chip.setClickable(false);
        return chip;
    }

    public static Input input(Context context, String label, String text, boolean secret) {
        return new Input(context, label, text, secret);
    }

    public static final class Input {
        public final LinearLayout view;
        public final android.widget.EditText editor;

        private Input(Context context, String label, String text, boolean secret) {
            TextInputLayout outline =
                    new TextInputLayout(
                            context,
                            null,
                            com.google.android.material.R.attr.textInputOutlinedStyle);
            view = outline;
            outline.setHint(label);
            editor = new TextInputEditText(view.getContext());
            editor.setSingleLine(true);
            editor.setInputType(
                    InputType.TYPE_CLASS_TEXT
                            | (secret
                                    ? InputType.TYPE_TEXT_VARIATION_PASSWORD
                                    : InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS));
            editor.setText(text);
            view.addView(editor, new LinearLayout.LayoutParams(-1, -2));
            if (secret) outline.setEndIconMode(TextInputLayout.END_ICON_PASSWORD_TOGGLE);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
            params.topMargin = dp(context, 12);
            view.setLayoutParams(params);
        }

        public String text() {
            return editor.getText() == null ? "" : editor.getText().toString();
        }
    }
}
