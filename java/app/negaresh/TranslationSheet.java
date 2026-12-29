package app.negaresh;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.text.InputType;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import com.google.mlkit.nl.translate.Translator;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

final class TranslationSheet {
    private static final int CHUNK = 2200;
    private static final java.util.Map<Activity, AlertDialog> OPEN = new java.util.WeakHashMap<>();

    static void dismiss(Activity activity) {
        AlertDialog previous = OPEN.remove(activity);
        if (previous != null) previous.dismiss();
    }
    private final Activity activity;
    private final String title;
    private final String input;
    private final List<Projects.Segment> segments;
    private final String initialSource;
    private final Consumer<String> replace;
    private final Runnable onDismiss;
    private final Ui ui;
    private final List<String> languages = new TranslationModels().languages;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private AlertDialog dialog;
    private Spinner source, target;
    private TextView status;
    private ProgressBar progress;
    private EditText output;
    private Button copy, share, save, replaceButton;
    private boolean busy;
    private String outputLanguage;
    private List<Projects.Segment> outputSegments = Collections.emptyList();

    static void show(Activity activity, CharSequence text, String language, String title) {
        show(activity, text, language, title, null, null);
    }

    static void show(Activity activity, CharSequence text, String language, String title,
                     Consumer<String> replace, Runnable onDismiss) {
        String body = text == null ? "" : text.toString().trim();
        if (body.isEmpty()) {
            Toast.makeText(activity, "متنی برای ترجمه وجود ندارد.", Toast.LENGTH_SHORT).show();
            if (onDismiss != null) onDismiss.run();
            return;
        }
        new TranslationSheet(activity, body, language, title, Collections.emptyList(), replace, onDismiss).open();
    }

    static void timed(Activity activity, Projects.Entry project) {
        List<Projects.Segment> copy = new ArrayList<>();
        for (Projects.Segment item : project.segments) {
            if (!item.text.trim().isEmpty()) copy.add(new Projects.Segment(item.text, item.start, item.end, item.speaker));
        }
        if (copy.isEmpty()) {
            Toast.makeText(activity, "بند زمان‌داری برای ترجمه وجود ندارد.", Toast.LENGTH_SHORT).show();
            return;
        }
        new TranslationSheet(activity, copy.get(0).text, project.language, project.title, copy, null, null).open();
    }

    private TranslationSheet(Activity activity, String input, String language, String title,
                             List<Projects.Segment> segments, Consumer<String> replace, Runnable onDismiss) {
        this.activity = activity;
        this.input = input;
        this.title = title;
        this.segments = segments;
        this.replace = replace;
        this.onDismiss = onDismiss;
        ui = new Ui(activity);
        String known = TranslationModels.language(language);
        initialSource = known == null ? guessSource(input) : known;
    }

    private void open() {
        dismiss(activity);
        LinearLayout page = ui.column();
        page.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        page.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(8));
        source = addLanguage(page, "زبان متن", initialSource);
        String defaultTarget = TranslationModels.PERSIAN.equals(initialSource) ? "en" : TranslationModels.PERSIAN;
        String preferred = DictationSetup.preferences(activity).getString("textTranslationTarget", defaultTarget);
        target = addLanguage(page, "زبان ترجمه", initialSource.equals(preferred) ? defaultTarget : preferred);
        status = ui.label(segments.isEmpty() ? "در صورت نیاز مدل زبان یک‌بار دریافت می‌شود."
                : "زمان‌بندی بندها در متن ذخیره‌شده حفظ می‌شود.", 13, ui.muted, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        page.addView(status);
        progress = new ProgressBar(activity);
        progress.setVisibility(View.GONE);
        page.addView(progress, new LinearLayout.LayoutParams(ui.dp(28), ui.dp(28)));

        output = ui.field("", "نتیجهٔ ترجمه", true);
        output.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        output.setMinLines(3);
        output.setMaxLines(8);
        output.setVisibility(View.GONE);
        page.addView(output);
        ui.gap(page, 8);

        LinearLayout actions = ui.row();
        copy = ui.button("کپی", false, this::copy);
        share = ui.button("اشتراک", false, this::share);
        save = ui.button("ذخیرهٔ متن", false, this::save);
        ui.cell(actions, copy);
        ui.cell(actions, share);
        ui.cell(actions, save);
        page.addView(actions);
        if (replace != null) {
            replaceButton = ui.button("جایگزینی متن انتخابی", true, () -> {
                if (!fitsIntent()) return;
                replace.accept(output.getText().toString());
                dialog.dismiss();
            });
            page.addView(replaceButton);
        }
        setActions(false);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(page);
        dialog = new AlertDialog.Builder(activity).setTitle("ترجمهٔ متن")
                .setView(scroll).setNegativeButton("بستن", null).setPositiveButton("ترجمه", null).create();
        dialog.setOnShowListener(which -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> run()));
        dialog.setOnDismissListener(which -> {
            if (OPEN.get(activity) == dialog) OPEN.remove(activity);
            cancelled.set(true);
            if (onDismiss != null) onDismiss.run();
        });
        dialog.show();
        OPEN.put(activity, dialog);
    }

    private Spinner addLanguage(LinearLayout page, String title, String selected) {
        page.addView(ui.label(title, 14, ui.ink, true));
        String[] names = new String[languages.size()];
        for (int i = 0; i < names.length; i++) names[i] = TranslationModels.label(languages.get(i));
        Spinner spinner = new Spinner(activity);
        ArrayAdapter<String> choices = new ArrayAdapter<>(activity, android.R.layout.simple_spinner_item, names);
        choices.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(choices);
        spinner.setSelection(Math.max(0, languages.indexOf(selected)));
        spinner.setContentDescription(title);
        page.addView(spinner);
        ui.gap(page, 8);
        return spinner;
    }

    private void run() {
        if (busy) return;
        String from = languages.get(source.getSelectedItemPosition());
        String to = languages.get(target.getSelectedItemPosition());
        if (from.equals(to)) {
            status.setText("زبان متن و زبان ترجمه باید متفاوت باشند.");
            return;
        }
        DictationSetup.preferences(activity).edit().putString("textTranslationTarget", to).apply();
        setBusy(true);
        setActions(false);
        status.setText("در حال آماده‌سازی مدل ترجمه…");
        new Thread(() -> {
            try (Translator translator = TranslationModels.client(from, to)) {
                TranslationModels.await(translator.downloadModelIfNeeded(TranslationModels.conditions(activity)), cancelled);
                activity.runOnUiThread(() -> {
                    if (dialog.isShowing()) status.setText("در حال ترجمه روی دستگاه…");
                });
                List<Projects.Segment> translated = new ArrayList<>();
                String text;
                if (segments.isEmpty()) {
                    text = translate(translator, input, cancelled);
                } else {
                    StringBuilder lines = new StringBuilder();
                    for (Projects.Segment item : segments) {
                        String line = translate(translator, item.text, cancelled);
                        translated.add(new Projects.Segment(line, item.start, item.end, item.speaker));
                        if (lines.length() > 0) lines.append('\n');
                        lines.append(line);
                    }
                    text = lines.toString();
                }
                activity.runOnUiThread(() -> {
                    if (!dialog.isShowing() || activity.isFinishing() || activity.isDestroyed()) return;
                    outputLanguage = to;
                    outputSegments = translated;
                    output.setText(text);
                    output.setVisibility(View.VISIBLE);
                    output.setEnabled(segments.isEmpty());
                    status.setText("ترجمه آماده است.");
                    setBusy(false);
                    setActions(!text.isEmpty());
                });
            } catch (Exception | LinkageError error) {
                if (cancelled.get()) return;
                android.util.Log.w("NegareshTranslate", "Translation failed", error);
                activity.runOnUiThread(() -> {
                    if (!dialog.isShowing() || activity.isFinishing() || activity.isDestroyed()) return;
                    status.setText("ترجمه انجام نشد. دانلود مدل و تنظیمات وای‌فای را بررسی کن.");
                    setBusy(false);
                    setActions(outputLanguage != null && output.length() > 0);
                });
            }
        }, "negaresh-text-translation").start();
    }

    static String translate(Translator translator, String text, AtomicBoolean stopped) throws Exception {
        StringBuilder result = new StringBuilder();
        int start = 0;
        while (start < text.length()) {
            if (stopped.get()) throw new IOException("Cancelled");
            if (Character.isWhitespace(text.charAt(start))) {
                result.append(text.charAt(start++));
                continue;
            }
            int newline = text.indexOf('\n', start);
            int lineEnd = newline < 0 ? text.length() : newline;
            int end = Math.min(lineEnd, start + CHUNK);
            if (end < lineEnd) {
                int word = end;
                while (word > start + CHUNK / 2 && !Character.isWhitespace(text.charAt(word))) word--;
                if (Character.isWhitespace(text.charAt(word))) end = word;
                else if (Character.isLowSurrogate(text.charAt(end))) end--;
            }
            while (end > start && Character.isWhitespace(text.charAt(end - 1))) end--;
            String translated = TranslationModels.await(translator.translate(text.substring(start, end)), stopped);
            result.append(translated.trim());
            start = end;
        }
        return result.toString();
    }

    private static String guessSource(String text) {
        int limit = Math.min(text.length(), 1500);
        int arabic = 0, latin = 0;
        for (int i = 0; i < limit;) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (!Character.isLetter(cp)) continue;
            Character.UnicodeScript script = Character.UnicodeScript.of(cp);
            if (script == Character.UnicodeScript.ARABIC) arabic++;
            if (script == Character.UnicodeScript.LATIN) latin++;
        }
        return arabic > latin ? TranslationModels.PERSIAN : "en";
    }

    private void setBusy(boolean value) {
        busy = value;
        source.setEnabled(!value);
        target.setEnabled(!value);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(!value);
        progress.setVisibility(value ? View.VISIBLE : View.GONE);
    }

    private void setActions(boolean enabled) {
        copy.setEnabled(enabled);
        share.setEnabled(enabled);
        save.setEnabled(enabled);
        if (replaceButton != null) replaceButton.setEnabled(enabled && output.length() < 100_000);
    }

    private void copy() {
        if (!fitsIntent()) return;
        activity.getSystemService(ClipboardManager.class).setPrimaryClip(
                ClipData.newPlainText("ترجمهٔ نگارش", output.getText().toString()));
        status.setText("متن ترجمه کپی شد.");
    }

    private boolean fitsIntent() {
        if (output.length() <= 100_000) return true;
        status.setText("برای متن بلند، ترجمه را ذخیره کن و از آن خروجی فایل بگیر.");
        return false;
    }

    private void share() {
        if (!fitsIntent()) return;
        Intent intent = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, output.getText().toString());
        activity.startActivity(Intent.createChooser(intent, "اشتراک ترجمه"));
    }

    private void save() {
        try {
            Projects.Entry entry = new Projects.Entry(UUID.randomUUID().toString(),
                    "ترجمهٔ " + (title == null || title.trim().isEmpty() ? "متن" : title));
            entry.language = outputLanguage;
            entry.state = "done";
            entry.keep = false;
            if (outputSegments.isEmpty()) entry.document = output.getText().toString();
            else entry.segments.addAll(outputSegments);
            new Projects(activity).save(entry);
            activity.startActivity(new Intent(activity, StudioActivity.class)
                    .putExtra(ConversionService.EXTRA_PROJECT, entry.id)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            dialog.dismiss();
        } catch (IOException error) {
            status.setText("ذخیرهٔ ترجمه انجام نشد.");
        }
    }
}
