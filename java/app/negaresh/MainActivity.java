package app.negaresh;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MainActivity extends Activity {
    private static final int PICK_AUDIO = 11;
    private static final int SAVE_TEXT = 12;
    private static final int PAPER = 0xfff5f4ef;
    private static final int WHITE = Color.WHITE;
    private static final int INK = 0xff172d2b;
    private static final int MUTED = 0xff506361;
    private static final int LINE = 0xffdbe4e0;
    private static final int TEAL = 0xff11675d;
    private static final int MINT = 0xffdef0e8;
    private static final int ERROR = 0xffa03926;
    private static final String[] LANGUAGE_CODES = {"auto", "fa", "en"};

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Button[] languageButtons = new Button[LANGUAGE_CODES.length];
    private final StringBuilder transcript = new StringBuilder();
    private Uri document;
    private String fileName = "";
    private String exportText;
    private int languageIndex;
    private AtomicBoolean active;
    private Button chooseButton;
    private Button startButton;
    private Button copyButton;
    private Button saveButton;
    private TextView fileLabel;
    private TextView status;
    private TextView output;
    private ProgressBar progress;
    private long progressUpdateMillis;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        languageIndex = getPreferences(MODE_PRIVATE).getInt("language", 0);
        languageIndex = Math.max(0, Math.min(languageIndex, LANGUAGE_CODES.length - 1));
        buildScreen();
        if (state == null) acceptIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        acceptIntent(intent);
    }

    private void acceptIntent(Intent intent) {
        Uri uri = null;
        if (Intent.ACTION_VIEW.equals(intent.getAction())) {
            uri = intent.getData();
        } else if (Intent.ACTION_SEND.equals(intent.getAction())) {
            if (Build.VERSION.SDK_INT >= 33) {
                uri = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
            } else {
                uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            }
        }
        if (uri != null && "content".equals(uri.getScheme()) && active == null) select(uri);
    }

    private void buildScreen() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(PAPER);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets edges = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(edges.left, edges.top, edges.right, edges.bottom);
            }
            return insets;
        });

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        root.addView(scroll, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout page = column();
        page.setPadding(dp(20), dp(22), dp(20), dp(26));
        scroll.addView(page, new ScrollView.LayoutParams(-1, -2));

        LinearLayout identity = row();
        identity.setGravity(Gravity.CENTER_VERTICAL);
        android.widget.ImageView mark = new android.widget.ImageView(this);
        mark.setImageResource(app.negaresh.R.drawable.ic_negaresh);
        mark.setBackground(round(TEAL, 14, 0));
        mark.setClipToOutline(true);
        identity.addView(mark, new LinearLayout.LayoutParams(dp(44), dp(44)));
        TextView title = label("نگارش", 27, INK, true);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(0, -2, 1);
        titleParams.setMarginStart(dp(11));
        identity.addView(title, titleParams);
        TextView offline = label("پردازش آفلاین", 12, TEAL, true);
        offline.setPadding(dp(12), dp(6), dp(12), dp(6));
        offline.setBackground(round(MINT, 18, 0));
        identity.addView(offline);
        page.addView(identity);
        space(page, 18);
        page.addView(label("تبدیل گفتار به متن", 29, INK, true));
        space(page, 5);
        page.addView(label("فارسی و انگلیسی، روی همین دستگاه", 15, MUTED, false));
        space(page, 21);

        LinearLayout inputCard = card();
        page.addView(inputCard);
        inputCard.addView(label("فایل صوتی", 17, INK, true));
        space(inputCard, 8);
        fileLabel = label("فایلی انتخاب نشده", 14, MUTED, false);
        fileLabel.setMaxLines(2);
        fileLabel.setEllipsize(TextUtils.TruncateAt.END);
        inputCard.addView(fileLabel);
        space(inputCard, 11);

        chooseButton = button("انتخاب فایل", false);
        chooseButton.setOnClickListener(view -> openAudioPicker());
        inputCard.addView(chooseButton, new LinearLayout.LayoutParams(-1, -2));
        space(inputCard, 17);
        inputCard.addView(label("زبان گفتار", 15, INK, true));
        space(inputCard, 6);
        LinearLayout modes = row();
        String[] labels = {"خودکار", "فارسی", "English"};
        for (int i = 0; i < labels.length; ++i) {
            final int index = i;
            Button option = button(labels[i], false);
            option.setOnClickListener(view -> {
                languageIndex = index;
                getPreferences(MODE_PRIVATE).edit().putInt("language", index).apply();
                refreshControls();
            });
            languageButtons[i] = option;
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
            if (i > 0) params.setMarginStart(dp(6));
            modes.addView(option, params);
        }
        inputCard.addView(modes);
        space(inputCard, 14);

        startButton = button("تبدیل به متن", true);
        startButton.setOnClickListener(view -> {
            if (active == null) {
                startTranscription();
            } else {
                active.set(true);
                startButton.setEnabled(false);
                setStatus("در حال توقف…", MUTED);
            }
        });
        inputCard.addView(startButton, new LinearLayout.LayoutParams(-1, -2));

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        progress.setProgressTintList(ColorStateList.valueOf(TEAL));
        progress.setIndeterminateTintList(ColorStateList.valueOf(TEAL));
        LinearLayout.LayoutParams progressParams = new LinearLayout.LayoutParams(-1, dp(8));
        progressParams.topMargin = dp(10);
        inputCard.addView(progress, progressParams);
        progress.setVisibility(View.GONE);
        status = label("", 13, MUTED, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setPadding(0, dp(8), 0, 0);
        status.setVisibility(View.GONE);
        inputCard.addView(status);
        space(page, 13);

        LinearLayout result = card();
        page.addView(result);
        result.addView(label("متن پیاده‌شده", 17, INK, true));
        space(result, 7);
        LinearLayout actions = row();
        copyButton = button("کپی متن", false);
        copyButton.setOnClickListener(view -> copyText());
        actions.addView(copyButton, new LinearLayout.LayoutParams(0, -2, 1));
        saveButton = button("ذخیرهٔ TXT", false);
        saveButton.setOnClickListener(view -> openSavePicker());
        LinearLayout.LayoutParams saveParams = new LinearLayout.LayoutParams(0, -2, 1);
        saveParams.setMarginStart(dp(7));
        actions.addView(saveButton, saveParams);
        result.addView(actions);
        space(result, 10);
        output = label("", 16, INK, false);
        output.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG_RTL);
        output.setTextAlignment(View.TEXT_ALIGNMENT_TEXT_START);
        output.setTextIsSelectable(true);
        output.setLineSpacing(dp(5), 1.08f);
        result.addView(output, new LinearLayout.LayoutParams(-1, -2));
        showOutputHint("متن فایل اینجا نمایش داده می‌شود.");

        setContentView(root);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().getInsetsController().setSystemBarsAppearance(
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS |
                            android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS |
                            android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
        }
        refreshControls();
    }

    private void openAudioPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*");
        startActivityForResult(intent, PICK_AUDIO);
    }

    private void select(Uri uri) {
        document = uri;
        fileName = "فایل صوتی";
        try (Cursor item = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (item != null && item.moveToFirst() && !item.isNull(0)) fileName = item.getString(0);
        } catch (RuntimeException error) {
            Log.w("Negaresh", "Document name unavailable", error);
        }
        fileLabel.setText(fileName);
        transcript.setLength(0);
        showOutputHint("متن فایل اینجا نمایش داده می‌شود.");
        setStatus("", MUTED);
        refreshControls();
    }

    private void startTranscription() {
        if (document == null || active != null) return;
        final Uri file = document;
        final String language = LANGUAGE_CODES[languageIndex];
        final AtomicBoolean stopped = new AtomicBoolean();
        active = stopped;
        transcript.setLength(0);
        showOutputHint("متن در طول پردازش اینجا نمایش داده می‌شود.");
        progressUpdateMillis = 0;
        progress.setIndeterminate(true);
        progress.setVisibility(View.VISIBLE);
        refreshControls();

        worker.execute(() -> {
            try {
                boolean completed = new Transcriber(this).transcribe(file, language, stopped,
                        createEvents(stopped));
                runOnUiThread(() -> finishTranscription(stopped, completed, null));
            } catch (IOException | RuntimeException | LinkageError error) {
                Log.e("Negaresh", "Transcription failed", error);
                String message = error instanceof LinkageError
                        ? "موتور تبدیل روی این دستگاه بارگذاری نشد."
                        : "خواندن یا تبدیل فایل ممکن نبود. فایل صوتی سالم دیگری انتخاب کنید.";
                runOnUiThread(() -> finishTranscription(stopped, false, message));
            }
        });
    }

    private Transcriber.Events createEvents(AtomicBoolean job) {
        return new Transcriber.Events() {
            @Override public void phase(String message) {
                runOnUiThread(() -> {
                    if (active == job && !job.get()) setStatus(message, MUTED);
                });
            }

            @Override public void progress(double seconds, double duration) {
                long now = android.os.SystemClock.uptimeMillis();
                if (now - progressUpdateMillis < 160) return;
                progressUpdateMillis = now;
                runOnUiThread(() -> {
                    if (active != job || job.get()) return;
                    if (duration > 0) {
                        progress.setIndeterminate(false);
                        int amount = (int) Math.min(970, 1000 * seconds / duration);
                        progress.setProgress(amount);
                        setStatus("در حال تبدیل… " + String.format(new Locale("fa"), "%d٪", amount / 10),
                                MUTED);
                    }
                });
            }

            @Override public void append(String words) {
                runOnUiThread(() -> {
                    if (active != job || job.get()) return;
                    if (transcript.length() == 0) {
                        output.setTextColor(INK);
                        output.setText("");
                    }
                    transcript.append(words);
                    output.append(words);
                });
            }
        };
    }

    private void finishTranscription(AtomicBoolean job, boolean completed, String error) {
        if (active != job || isDestroyed()) return;
        active = null;
        progress.setVisibility(View.GONE);
        if (job.get()) {
            setStatus("پردازش متوقف شد.", MUTED);
        } else if (error != null) {
            setStatus(error, ERROR);
        } else if (completed && transcript.length() == 0) {
            setStatus("گفتاری در این فایل پیدا نشد.", MUTED);
        } else if (completed) {
            setStatus("تبدیل کامل شد.", TEAL);
        }
        if (transcript.length() == 0) showOutputHint("متنی برای نمایش وجود ندارد.");
        refreshControls();
    }

    private void copyText() {
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        clipboard.setPrimaryClip(ClipData.newPlainText("نگارش", transcript.toString()));
        if (Build.VERSION.SDK_INT < 33) {
            Toast.makeText(this, "متن کپی شد.", Toast.LENGTH_SHORT).show();
        }
    }

    private void openSavePicker() {
        exportText = transcript.toString();
        String base = fileName.replaceFirst("\\.[^.]+$", "");
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TITLE, base + ".txt");
        startActivityForResult(intent, SAVE_TEXT);
    }

    private void writeText(Uri target, String text) {
        if (text == null) return;
        worker.execute(() -> {
            String message;
            try (OutputStream stream = getContentResolver().openOutputStream(target, "wt")) {
                if (stream == null) throw new IOException("Destination unavailable");
                stream.write(text.getBytes(StandardCharsets.UTF_8));
                message = "فایل متن ذخیره شد.";
            } catch (IOException | RuntimeException error) {
                Log.w("Negaresh", "Unable to save transcript", error);
                message = "ذخیرهٔ فایل ممکن نبود.";
            }
            final String toast = message;
            runOnUiThread(() -> Toast.makeText(this, toast, Toast.LENGTH_SHORT).show());
        });
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        Uri uri = result == RESULT_OK && data != null ? data.getData() : null;
        if (request == PICK_AUDIO && uri != null) select(uri);
        if (request == SAVE_TEXT) {
            if (uri != null) writeText(uri, exportText);
            exportText = null;
        }
    }

    @Override
    protected void onDestroy() {
        if (active != null) active.set(true);
        worker.shutdown();
        super.onDestroy();
    }

    private void refreshControls() {
        boolean busy = active != null;
        chooseButton.setEnabled(!busy);
        startButton.setEnabled(busy || document != null);
        startButton.setText(busy ? "توقف پردازش" : "تبدیل به متن");
        styleButton(startButton, true, false);
        for (int i = 0; i < languageButtons.length; ++i) {
            Button button = languageButtons[i];
            button.setEnabled(!busy);
            button.setSelected(i == languageIndex);
            styleButton(button, false, i == languageIndex);
        }
        boolean canExport = !busy && transcript.length() > 0;
        copyButton.setEnabled(canExport);
        saveButton.setEnabled(canExport);
    }

    private void setStatus(String message, int color) {
        status.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
        status.setTextColor(color);
        status.setText(message);
    }

    private void showOutputHint(String message) {
        output.setTextColor(MUTED);
        output.setText(message);
    }

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private LinearLayout row() {
        return new LinearLayout(this);
    }

    private LinearLayout card() {
        LinearLayout view = column();
        view.setPadding(dp(15), dp(13), dp(15), dp(14));
        view.setBackground(round(WHITE, 19, LINE));
        return view;
    }

    private TextView label(String text, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG_RTL);
        if (bold) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    private Button button(String text, boolean primary) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setLetterSpacing(0);
        button.setTextSize(14);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setMinimumWidth(0);
        button.setMinWidth(0);
        button.setMinimumHeight(dp(47));
        button.setMinHeight(dp(47));
        button.setPadding(dp(5), dp(5), dp(5), dp(5));
        button.setStateListAnimator(null);
        styleButton(button, primary, false);
        return button;
    }

    private void styleButton(Button button, boolean primary, boolean selected) {
        int foreground = primary ? WHITE : TEAL;
        int fill = primary ? TEAL : selected ? MINT : WHITE;
        int outline = primary || selected ? 0 : LINE;
        if (primary && !button.isEnabled()) {
            fill = LINE;
            foreground = MUTED;
        }
        int[][] states = {{-android.R.attr.state_enabled}, {}};
        button.setTextColor(new ColorStateList(states, new int[]{MUTED, foreground}));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x2511675d),
                round(fill, 11, outline), null));
    }

    private GradientDrawable round(int fill, int radius, int outline) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(radius));
        if (outline != 0) drawable.setStroke(dp(1), outline);
        return drawable;
    }

    private void space(LinearLayout parent, int size) {
        parent.addView(new View(this), new ViewGroup.LayoutParams(1, dp(size)));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
