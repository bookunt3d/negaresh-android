package app.negaresh;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.View;
import android.widget.*;
import java.util.HashMap;
import java.util.Map;

final class Ui {
    private static final Map<String, Typeface> FONTS = new HashMap<>();
    final Context context;
    final int paper, panel, ink, muted, line, accent, tint;

    Ui(Context context) {
        this.context = context;
        boolean dark = context.getSharedPreferences("studio", Context.MODE_PRIVATE)
                .getBoolean("dark", false);
        paper = dark ? 0xff151e1d : 0xfff4f2ed;
        panel = dark ? 0xff202b29 : 0xfffdfcfa;
        ink = dark ? 0xfff0f6f3 : 0xff17342f;
        muted = dark ? 0xffb5c6bf : 0xff536861;
        line = dark ? 0xff40534d : 0xffdbe3dc;
        accent = dark ? 0xff8bd6b9 : 0xff126757;
        tint = dark ? 0xff304a42 : 0xffdeefe5;
    }

    static Typeface font(Context context, String weight) {
        synchronized (FONTS) {
            Typeface existing = FONTS.get(weight);
            if (existing != null) return existing;
            Typeface font = Typeface.createFromAsset(context.getAssets(), "fonts/Vazirmatn-" + weight + ".ttf");
            FONTS.put(weight, font);
            return font;
        }
    }

    int dp(int value) { return Math.round(value * context.getResources().getDisplayMetrics().density); }

    GradientDrawable background(int color, int border, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        if (border != 0) drawable.setStroke(dp(1), border);
        return drawable;
    }

    LinearLayout column() {
        LinearLayout view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    LinearLayout row() { return new LinearLayout(context); }

    LinearLayout card() {
        LinearLayout card = column();
        card.setPadding(dp(14), dp(13), dp(14), dp(13));
        card.setBackground(background(panel, line, 18));
        return card;
    }

    TextView label(String text, int size, int color, boolean strong) {
        TextView label = new TextView(context);
        label.setText(text);
        label.setTextSize(size);
        label.setTextColor(color);
        label.setTypeface(font(context, strong ? "SemiBold" : "Regular"));
        label.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG_RTL);
        return label;
    }

    Button button(String text, boolean primary, Runnable action) {
        Button button = new Button(context);
        button.setAllCaps(false);
        button.setText(text);
        button.setTextSize(14);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(dp(46));
        button.setMinimumHeight(dp(46));
        button.setPadding(dp(7), dp(5), dp(7), dp(5));
        button.setTypeface(font(context, "Medium"));
        button.setTextColor(primary ? (paper == 0xff151e1d ? 0xff142822 : 0xffffffff) : accent);
        button.setStateListAnimator(null);
        button.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x230f765b),
                background(primary ? accent : tint, 0, 10), null));
        button.setOnClickListener(view -> action.run());
        return button;
    }

    EditText field(String value, String hint, boolean multiline) {
        EditText input = new EditText(context);
        input.setTextColor(ink);
        input.setHintTextColor(muted);
        input.setTypeface(font(context, "Regular"));
        input.setTextSize(16);
        input.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG_RTL);
        input.setGravity(android.view.Gravity.TOP | android.view.Gravity.START);
        input.setInputType(InputType.TYPE_CLASS_TEXT | (multiline ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
        input.setBackground(background(panel, line, 11));
        input.setPadding(dp(10), dp(8), dp(10), dp(8));
        input.setMinHeight(dp(45));
        input.setHint(hint);
        input.setText(value);
        return input;
    }

    void gap(LinearLayout parent, int size) {
        parent.addView(new View(context), new LinearLayout.LayoutParams(1, dp(size)));
    }

    void cell(LinearLayout row, View child) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
        if (row.getChildCount() > 0) params.setMarginStart(dp(6));
        row.addView(child, params);
    }
}
