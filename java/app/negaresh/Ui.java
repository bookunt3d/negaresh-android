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
    final boolean dark;

    Ui(Context context) {
        this.context = context;
        dark = context.getSharedPreferences("studio", Context.MODE_PRIVATE)
                .getBoolean("dark", false);
        paper = dark ? 0xff142223 : 0xfffaf9f6;
        panel = dark ? 0xff1b2c2d : 0xfffffefa;
        ink = dark ? 0xfff0f6f3 : 0xff192929;
        muted = dark ? 0xffb5c6bf : 0xff536861;
        line = dark ? 0xff40534d : 0xffdde3de;
        accent = dark ? 0xff8bd6b9 : 0xff11655d;
        tint = dark ? 0xff304a42 : 0xffe1f0e9;
    }

    static Typeface font(Context context, String weight) {
        synchronized (FONTS) {
            Typeface existing = FONTS.get(weight);
            if (existing != null) return existing;
            Typeface font;
            try {
                font = Typeface.createFromAsset(context.getAssets(), "fonts/Vazirmatn-" + weight + ".ttf");
            } catch (RuntimeException error) {
                android.util.Log.w("Negaresh", "Bundled font unavailable", error);
                font = Typeface.create("sans-serif", "Regular".equals(weight) ? Typeface.NORMAL : Typeface.BOLD);
            }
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
        button.setTextColor(primary ? (paper == 0xff142223 ? 0xff142822 : 0xffffffff) : accent);
        button.setStateListAnimator(null);
        button.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x230f765b),
                background(primary ? accent : paper, primary ? 0 : line, 13), null));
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

    TextView action(String text, int color, int fill, Runnable run) {
        TextView view = label(text, 14, color, true);
        view.setGravity(android.view.Gravity.CENTER);
        view.setMinHeight(dp(48));
        view.setPadding(dp(10), dp(8), dp(10), dp(8));
        view.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x260d5b46), background(fill, 0, 13), null));
        view.setFocusable(true);
        view.setOnClickListener(v -> run.run());
        return view;
    }

    View tab(String name, Symbol.Shape icon, boolean active, Runnable run) {
        LinearLayout tab = column();
        tab.setGravity(android.view.Gravity.CENTER);
        tab.setPadding(dp(4), dp(6), dp(4), dp(6));
        tab.setMinimumHeight(dp(62));
        Symbol glyph = new Symbol(context, icon, active ? accent : muted);
        glyph.setBackground(background(active ? tint : panel, 0, 13));
        tab.addView(glyph, new LinearLayout.LayoutParams(dp(45), dp(27)));
        TextView caption = label(name, 11, active ? accent : muted, active);
        caption.setGravity(android.view.Gravity.CENTER);
        tab.addView(caption);
        tab.setContentDescription(name);
        tab.setSelected(active);
        tab.setFocusable(true);
        tab.setOnClickListener(view -> run.run());
        tab.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x200f6047), background(panel, 0, 15), null));
        return tab;
    }

    void systemBars(android.app.Activity activity, View root) {
        android.view.Window window = activity.getWindow();
        window.setStatusBarColor(paper);
        window.setNavigationBarColor(paper);
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
            final int start = root.getPaddingLeft(), top = root.getPaddingTop();
            final int end = root.getPaddingRight(), bottom = root.getPaddingBottom();
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets edge = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                        | android.view.WindowInsets.Type.displayCutout());
                int keyboard = insets.getInsets(android.view.WindowInsets.Type.ime()).bottom;
                view.setPadding(start + edge.left, top + edge.top, end + edge.right,
                        bottom + Math.max(edge.bottom, keyboard));
                return insets;
            });
            root.post(() -> {
                android.view.WindowInsetsController controller = window.getInsetsController();
                if (controller != null) {
                    int flags = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    controller.setSystemBarsAppearance(dark ? 0 : flags, flags);
                }
                root.requestApplyInsets();
            });
        } else {
            int flags = android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (android.os.Build.VERSION.SDK_INT >= 26) flags |= android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            window.getDecorView().setSystemUiVisibility(dark ? 0 : flags);
        }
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
