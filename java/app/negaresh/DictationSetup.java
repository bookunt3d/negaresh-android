package app.negaresh;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

public final class DictationSetup extends Activity {
    static final String ENABLED = "floatingDictation";
    static final String INTRO_SEEN = "dictationIntroSeen";
    private static final int MICROPHONE = 21;
    private EditText sample;
    private boolean testing;

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("studio", MODE_PRIVATE);
    }

    static boolean microphone(Context context) {
        return context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean accessibility(Context context) {
        String enabled = Settings.Secure.getString(context.getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (enabled == null) return false;
        ComponentName component = new ComponentName(context, DictationService.class);
        for (String value : enabled.split(":")) {
            if (component.equals(ComponentName.unflattenFromString(value))) return true;
        }
        return false;
    }

    @Override protected void onResume() {
        super.onResume();
        render();
    }

    private void render() {
        boolean mic = microphone(this);
        boolean overlay = Settings.canDrawOverlays(this);
        boolean accessibility = accessibility(this);
        boolean ready = mic && overlay && accessibility;
        if (testing && ready && sample != null) return;
        Ui ui = new Ui(this);
        LinearLayout root = ui.column();
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        root.setBackgroundColor(ui.paper);
        root.setPadding(ui.dp(22), ui.dp(12), ui.dp(22), ui.dp(12));
        TextView brand = ui.label("نگارش", 23, ui.ink, true);
        root.addView(brand);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout body = ui.column();
        body.setGravity(Gravity.CENTER_VERTICAL);
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        if (testing && ready) {
            body.addView(ui.label("امتحان تایپ صوتی", 27, ui.ink, true));
            ui.gap(body, 8);
            body.addView(ui.label("کادر را لمس کن، دکمهٔ شناور را بزن و چند کلمه بگو.", 15, ui.muted, false));
            ui.gap(body, 20);
            sample = ui.field("", "اینجا امتحان کن", true);
            sample.setMinLines(2);
            body.addView(sample);
            root.addView(ui.button("رفتن به خانه", true, this::finish));
        } else {
            testing = false;
            sample = null;
            body.addView(ui.label("راه‌اندازی تایپ صوتی", 27, ui.ink, true));
            ui.gap(body, 10);
            body.addView(ui.label("صدا روی همین دستگاه پردازش می‌شود. برای نوشتن در برنامه‌های دیگر، این دسترسی‌ها را فعال کن.", 15, ui.muted, false));
            ui.gap(body, 18);
            permissionRow(ui, body, "میکروفون", "برای شنیدن صدای تو پس از لمس دکمه", mic);
            permissionRow(ui, body, "نمایش دکمهٔ شناور", "برای نمایش میکروفون روی برنامه‌های دیگر", overlay);
            permissionRow(ui, body, "دسترسی‌پذیری", "برای درج متن در کادر فعال. در تنظیمات، «تایپ صوتی نگارش» را فعال کن.", accessibility);
            if (!accessibility && mic && overlay && android.os.Build.VERSION.SDK_INT >= 33) {
                body.addView(ui.label("اگر اندروید این گزینه را محدود کرده، از منوی اطلاعات برنامه گزینهٔ «اجازهٔ تنظیمات محدود» را بررسی کن.", 13, ui.muted, false));
            }
            String next = !mic ? "درخواست مجوز میکروفون" : !overlay ? "باز کردن تنظیمات نمایش"
                    : !accessibility ? "باز کردن تنظیمات دسترسی‌پذیری" : "فعال‌سازی و امتحان";
            root.addView(ui.button(next, true, () -> {
                if (!mic) requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, MICROPHONE);
                else if (!overlay) openSettings(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
                else if (!accessibility) openSettings(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                else {
                    preferences(this).edit().putBoolean(ENABLED, true).apply();
                    testing = true;
                    render();
                }
            }));
            if (!mic && preferences(this).getBoolean("micDenied", false)) {
                root.addView(ui.button("تنظیمات برنامه", false, () -> openSettings(
                        new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())))));
            }
            ui.gap(root, 8);
            root.addView(ui.button(ready ? "بازگشت" : "بعداً", false, this::finish));
        }
        ui.systemBars(this, root);
        root.setFocusableInTouchMode(true);
        root.requestFocus();
        setContentView(root);
    }

    private void permissionRow(Ui ui, LinearLayout body, String name, String detail, boolean granted) {
        LinearLayout card = ui.card();
        card.addView(ui.label(name + (granted ? "  ✓" : ""), 16, ui.ink, true));
        card.addView(ui.label(detail, 13, ui.muted, false));
        body.addView(card);
        ui.gap(body, 8);
    }

    private void openSettings(Intent intent) {
        try { startActivity(intent); }
        catch (RuntimeException error) {
            Toast.makeText(this, "این صفحه را از تنظیمات اندروید باز کن.", Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("testing", testing);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        testing = state != null && state.getBoolean("testing");
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == MICROPHONE) {
            preferences(this).edit().putBoolean("micDenied", !microphone(this)).apply();
            render();
        }
    }
}
