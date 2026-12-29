package app.negaresh;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MainActivity extends Activity {
    static final String OPEN_RECORD = "app.negaresh.OPEN_RECORD";
    static final String START_LIVE = "app.negaresh.START_LIVE";
    private static final int MICROPHONE_PERMISSION = 13;
    private static final int MODE_FILE = 0;
    private static final int MODE_LIVE = 1;
    private static final int MODE_RECORD = 2;
    private int PAPER, WHITE, INK, MUTED, LINE, TEAL, MINT;
    private static volatile String activeMicrophoneId;
    static boolean currentMicrophone(String id) { return id.equals(activeMicrophoneId); }
    private static final int ERROR = 0xffa03926;
    private static final String[] LANGUAGE_CODES = {"auto", "fa", "en"};

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final StringBuilder transcript = new StringBuilder();
    private String tentative = "";
    private int inputMode = MODE_LIVE;
    private int pendingMicMode = MODE_FILE;
    private int languageIndex;
    private AtomicBoolean active;
    private AtomicBoolean microphoneStop;
    private android.app.Dialog caption;
    private TextView captionText;
    private FrameLayout menu;
    private TextView headerTitle;
    private TextView timer;
    private View meterRow;
    private long captureStarted;
    private boolean visible;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (microphoneStop == null || microphoneStop.get()) return;
            long seconds = (android.os.SystemClock.elapsedRealtime() - captureStarted) / 1000;
            timer.setText("●  " + String.format(Locale.forLanguageTag("fa"), "%02d:%02d", seconds / 60, seconds % 60));
            timer.postDelayed(this, 1000);
        }
    };
    private WaveMeter meter;
    private Projects projects;
    private Projects.Entry microphoneProject;
    private String recentProject;
    private double captureSeconds;
    private volatile double latestPeak;
    private volatile double latestRms;
    private String extendedLanguage;
    private Button startButton;
    private TextView status;
    private TextView output;
    private ProgressBar progress;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        projects = new Projects(this);
        Ui palette = new Ui(this);
        PAPER=palette.paper; WHITE=palette.panel; INK=palette.ink; MUTED=palette.muted;
        LINE=palette.line; TEAL=palette.accent; MINT=palette.tint;
        if (state == null && acceptIntent(getIntent())) return;
        inputMode = state == null
                ? (getIntent().getBooleanExtra(OPEN_RECORD, false) ? MODE_RECORD : MODE_LIVE)
                : state.getInt("mode", MODE_LIVE);
        recentProject = state == null ? null : state.getString("result");
        languageIndex = getPreferences(MODE_PRIVATE).getInt("language", 0);
        languageIndex = Math.max(0, Math.min(languageIndex, LANGUAGE_CODES.length - 1));
        buildScreen();
        if (recentProject != null) restoreTranscript();
        if (state == null && getPackageName().equals(getCallingPackage())
                && getIntent().getBooleanExtra(START_LIVE, false)) {
            startButton.post(() -> { if (!isFinishing() && active == null) toggleCapture(); });
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        acceptIntent(intent);
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        state.putInt("mode", inputMode);
        state.putString("result", recentProject);
        super.onSaveInstanceState(state);
    }

    private void restoreTranscript() {
        try {
            Projects.Entry project = projects.read(recentProject);
            transcript.setLength(0);
            transcript.append(project.transcript());
            if (transcript.length() > 0) renderTranscript();
            refreshControls();
        } catch (IOException | IllegalArgumentException ignored) {
            recentProject = null;
            refreshControls();
        }
    }

    private boolean acceptIntent(Intent intent) {
        String action = intent.getAction();
        if (!Intent.ACTION_MAIN.equals(action) && !Intent.ACTION_VIEW.equals(action) && !Intent.ACTION_SEND.equals(action)
                && !Intent.ACTION_SEND_MULTIPLE.equals(action)) return false;
        Intent studio = new Intent(intent).setClass(this, StudioActivity.class);
        try {
            startActivity(studio);
        } catch (RuntimeException error) {
            Log.w("Negaresh", "Unable to open shared audio", error);
            Toast.makeText(this, "باز کردن فایل اشتراکی ممکن نبود.", Toast.LENGTH_LONG).show();
        }
        finish();
        return true;
    }

    private void buildScreen() {
        Ui ui = new Ui(this);
        LinearLayout root = column();
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        root.setBackgroundColor(PAPER);
        root.setPadding(dp(18), dp(8), dp(18), 0);

        LinearLayout header = row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(headerButton(Symbol.Shape.BACK, "بازگشت", v -> finish()));
        headerTitle = label("", 23, INK, true);
        header.addView(headerTitle, new LinearLayout.LayoutParams(0, -2, 1));
        menu = headerButton(Symbol.Shape.MORE, "گزینه‌های ضبط", this::showCaptureMenu);
        header.addView(menu);
        root.addView(header);
        space(root, 9);

        LinearLayout activity = row();
        activity.setGravity(Gravity.CENTER_VERTICAL);
        timer = label("●  ۰۰:۰۰", 15, TEAL, true);
        timer.setTextDirection(View.TEXT_DIRECTION_LTR);
        activity.addView(timer, new LinearLayout.LayoutParams(dp(82), -2));
        meter = new WaveMeter(this, TEAL);
        activity.addView(meter, new LinearLayout.LayoutParams(0, dp(44), 1));
        meterRow = activity;
        root.addView(activity);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout page = column();
        page.setPadding(0, dp(12), 0, dp(16));
        scroll.addView(page, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        output = label("", 18, INK, false);
        output.setTextSize(getSharedPreferences("studio", MODE_PRIVATE).getInt("textSize", 18));
        output.setTextAlignment(View.TEXT_ALIGNMENT_TEXT_START);
        output.setTextIsSelectable(true);
        output.setLineSpacing(dp(6), 1.12f);
        page.addView(output);
        showOutputHint("پس از شروع ضبط، متن اینجا ظاهر می‌شود.");

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        progress.setProgressTintList(ColorStateList.valueOf(TEAL));
        progress.setIndeterminateTintList(ColorStateList.valueOf(TEAL));
        progress.setVisibility(View.GONE);
        root.addView(progress, new LinearLayout.LayoutParams(-1, dp(5)));
        status = label("", 13, MUTED, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setVisibility(View.GONE);
        root.addView(status);
        space(root, 8);
        startButton = button("شروع ضبط", true, this::toggleCapture);
        startButton.setTextSize(17);
        root.addView(startButton, new LinearLayout.LayoutParams(-1, dp(55)));
        space(root, 9);
        ui.systemBars(this, root);
        setContentView(root);
        refreshControls();
    }

    private FrameLayout headerButton(Symbol.Shape glyph, String label, View.OnClickListener action) {
        FrameLayout frame = new FrameLayout(this);
        frame.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
        frame.addView(new Symbol(this, glyph, INK), new FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER));
        frame.setContentDescription(label);
        frame.setFocusable(true);
        frame.setOnClickListener(action);
        return frame;
    }

    private void showCaptureMenu(View anchor) {
        android.widget.PopupMenu popup = new android.widget.PopupMenu(this, anchor);
        if (active == null) {
            popup.getMenu().add("زبان گفتار").setOnMenuItemClickListener(item -> { chooseCaptureLanguage(); return true; });
            popup.getMenu().add(inputMode == MODE_LIVE ? "تبدیل پس از پایان ضبط" : "ضبط زنده")
                    .setOnMenuItemClickListener(item -> {
                        inputMode = inputMode == MODE_LIVE ? MODE_RECORD : MODE_LIVE;
                        setStatus("", MUTED);
                        refreshControls();
                        return true;
                    });
            if (recentProject != null) popup.getMenu().add("باز کردن متن")
                    .setOnMenuItemClickListener(item -> { showRecentProject(); return true; });
        }
        if (microphoneStop != null && !microphoneStop.get()) popup.getMenu().add("ثبت نشانک")
                .setOnMenuItemClickListener(item -> { addMark(); return true; });
        if (transcript.length() > 0 || !tentative.isEmpty())
            popup.getMenu().add("ترجمهٔ متن").setOnMenuItemClickListener(item -> { translateCurrent(); return true; });
        if (inputMode == MODE_LIVE && (microphoneStop != null || transcript.length() > 0))
            popup.getMenu().add("نمایش تمام‌صفحه").setOnMenuItemClickListener(item -> { openCaption(); return true; });
        popup.show();
    }

    private void chooseCaptureLanguage() {
        try {
            String[] codes = new ModelPacks(this).languages();
            String[] names = new String[codes.length];
            int checked = 0;
            String current = extendedLanguage == null ? LANGUAGE_CODES[languageIndex] : extendedLanguage;
            for (int i = 0; i < names.length; i++) {
                names[i] = ModelPacks.languageName(codes[i]);
                if (codes[i].equals(current)) checked = i;
            }
            new android.app.AlertDialog.Builder(this).setTitle("زبان گفتار")
                    .setSingleChoiceItems(names, checked, (dialog, choice) -> {
                        extendedLanguage = choice < LANGUAGE_CODES.length ? null : codes[choice];
                        if (extendedLanguage == null) {
                            languageIndex = java.util.Arrays.asList(LANGUAGE_CODES).indexOf(codes[choice]);
                            if (languageIndex < 0) languageIndex = 0;
                            getPreferences(MODE_PRIVATE).edit().putInt("language", languageIndex).apply();
                        }
                        dialog.dismiss();
                    }).show();
        } catch (IOException error) { setStatus("فهرست زبان‌ها در دسترس نیست.", ERROR); }
    }

    private void toggleCapture() {
        if (active != null) {
            if (microphoneStop != null) microphoneStop.set(true);
            else active.set(true);
            startButton.setEnabled(false);
            setStatus("در حال نهایی‌کردن…",MUTED);
        } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED) {
            startTranscription(inputMode);
        } else {
            pendingMicMode=inputMode;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},MICROPHONE_PERMISSION);
        }
    }

    private void startTranscription(int mode) {
        if (active != null || mode == MODE_FILE) return;
        final String language = extendedLanguage == null ? LANGUAGE_CODES[languageIndex] : extendedLanguage;
        final AtomicBoolean cancelled = new AtomicBoolean();
        final AtomicBoolean endRecording = new AtomicBoolean();
        final Projects.Entry project;
        try {
            Projects.Entry newProject;

                newProject = projects.create(mode == MODE_LIVE ? "جلسهٔ زنده" : "ضبط میکروفون");
                newProject.language = language;
                android.content.SharedPreferences config = getSharedPreferences("studio", MODE_PRIVATE);
                newProject.keep = config.getBoolean("keep", true);
                newProject.glossary = config.getString("glossary", "");
                newProject.state = "running";
                projects.save(newProject);
            recentProject = newProject.id;
            project = newProject;
        } catch (IOException error) {
            setStatus("ساخت پروژهٔ میکروفون انجام نشد.", ERROR);
            return;
        }
        microphoneProject = project;
        if(project != null) activeMicrophoneId = project.id;
        captureSeconds = 0;
        active = cancelled;
        microphoneStop = endRecording;
        captureStarted = android.os.SystemClock.elapsedRealtime();
        timer.removeCallbacks(tick);
        tick.run();
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        transcript.setLength(0);
        tentative = "";
        setStatus("", MUTED);
        showOutputHint(mode == MODE_LIVE ? "در انتظار گفتار…" : "متن پس از پایان ضبط آماده می‌شود.");
        progress.setIndeterminate(true);
        progress.setVisibility(View.VISIBLE);
        refreshControls();

        worker.execute(() -> {
            try {
                Transcriber transcriber = new Transcriber(this);
                Transcriber.Events events = createEvents(cancelled, project);
                boolean completed = transcriber.transcribeMicrophone(mode == MODE_LIVE, language, project.glossary,
                        endRecording, cancelled, events, project.keep ? projects.audio(project.id) : null);
                runOnUiThread(() -> finishTranscription(cancelled, completed, null));
            } catch (IOException | RuntimeException | LinkageError error) {
                Log.e("Negaresh", "Transcription failed", error);
                String message = "خواندن یا تبدیل فایل ممکن نبود. فایل صوتی سالم دیگری انتخاب کنید.";
                if (error instanceof LinkageError) {
                    message = "موتور تبدیل روی این دستگاه بارگذاری نشد.";
                } else {
                    message = "ضبط یا تبدیل صدای میکروفون ممکن نبود.";
                }
                final String failure = message;
                runOnUiThread(() -> finishTranscription(cancelled, false, failure));
            }
        });
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request != MICROPHONE_PERMISSION) return;
        int mode = pendingMicMode;
        pendingMicMode = MODE_FILE;
        if (mode == MODE_FILE || active != null) return;
        if (grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) {
            inputMode = mode;
            startTranscription(mode);
        } else {
            setStatus("برای این حالت، دسترسی به میکروفون لازم است.", MUTED);
        }
    }

    private Transcriber.Events createEvents(AtomicBoolean job, Projects.Entry project) {
        return new Transcriber.Events() {
            @Override public void phase(String message) {
                runOnUiThread(() -> {
                    if (active == job && !job.get() && microphoneStop == null) {
                        setStatus(message, MUTED);
                    }
                });
            }

            private long lastProgress;
            @Override public void progress(double seconds, double duration) {
                long now = android.os.SystemClock.uptimeMillis();
                if (now - lastProgress < 160) return;
                lastProgress = now;
                runOnUiThread(() -> {
                    if (active != job || job.get()) return;
                    if (duration > 0) {
                        progress.setIndeterminate(false);
                        int amount = (int) Math.min(970, 1000 * seconds / duration);
                        progress.setProgress(amount);
                        setStatus("در حال تبدیل… " + String.format(Locale.forLanguageTag("fa"), "%d٪", amount / 10),
                                MUTED);
                    } else if (microphoneStop != null && !microphoneStop.get()) {
                        progress.setVisibility(View.GONE);
                        captureSeconds = seconds;
                        if (seconds > 4 && latestPeak > 0.995 && latestRms > 0.35) {
                            setStatus("صدا خیلی بلند است. کمی از میکروفون فاصله بگیر.", ERROR);
                        }
                    }
                });
            }

            @Override public void append(String words) {
                runOnUiThread(() -> {
                    if (active != job || job.get()) return;
                    boolean first = transcript.length() == 0;
                    transcript.append(words);
                    if (inputMode == MODE_LIVE) {
                        renderTranscript();
                    } else {
                        if (first) {
                            output.setTextColor(INK);
                            output.setText("");
                        }
                        output.append(words);
                    }
                });
            }

            @Override public void partial(String words) {
                runOnUiThread(() -> {
                    if (active != job || job.get()) return;
                    tentative = words;
                    renderTranscript();
                });
            }

            @Override public void segment(String words, double start, double end) {
                runOnUiThread(() -> {
                    if (active != job || job.get() || project == null || words.isEmpty()) return;
                    project.segments.add(new Projects.Segment(words, start, end, ""));
                    saveProject(project);
                });
            }

            @Override public void captured(short[] samples, int count) {
                double peak = 0, energy = 0;
                for (int i=0;i<count;i++) {
                    double value=samples[i]/32768.0;
                    peak=Math.max(peak,Math.abs(value)); energy+=value*value;
                }
                latestPeak=peak;
                latestRms=Math.sqrt(energy/Math.max(1,count));
                final double value=peak;
                runOnUiThread(() -> { if (active==job) meter.add(value); });
            }

            @Override public void recordingFinished() {
                runOnUiThread(() -> {
                    if (active != job || job.get()) return;
                    microphoneStop = null;
                    progress.setVisibility(View.VISIBLE);
                    progress.setIndeterminate(true);
                    refreshControls();
                });
            }
        };
    }

    private void renderTranscript() {
        if (transcript.length() == 0 && tentative.isEmpty()) {
            showOutputHint("در انتظار گفتار…");
            return;
        }
        output.setTextColor(INK);
        android.text.SpannableStringBuilder content = new android.text.SpannableStringBuilder(transcript);
        if (!tentative.isEmpty()) {
            int start = content.length();
            content.append(tentative);
            content.setSpan(new android.text.style.ForegroundColorSpan(MUTED), start, content.length(),
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        output.setText(content);
        if (captionText != null) {
            captionText.setText(content);
            if (captionText.getParent() instanceof ScrollView) {
                ScrollView view=(ScrollView)captionText.getParent();
                view.post(() -> view.fullScroll(View.FOCUS_DOWN));
            }
        }
    }

    private void finishTranscription(AtomicBoolean job, boolean completed, String error) {
        if (active != job || isDestroyed()) return;
        active = null;
        microphoneStop = null;
        tentative = "";
        getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (microphoneProject != null) {
            activeMicrophoneId = null;
            microphoneProject.state = job.get() ? "stopped" : error == null ? "done" : "error";
            saveProject(microphoneProject);
            microphoneProject = null;
        }
        progress.setVisibility(View.GONE);
        if (job.get()) {
            setStatus("پردازش متوقف شد.", MUTED);
        } else if (error != null) {
            setStatus(error, ERROR);
        } else if (completed && transcript.length() == 0) {
            setStatus("گفتاری پیدا نشد.", MUTED);
        } else if (completed) {
            setStatus("تبدیل کامل شد.", TEAL);
        }
        if (transcript.length() == 0) {
            showOutputHint("متنی برای نمایش وجود ندارد.");
            if (captionText != null) captionText.setText("گفتاری پیدا نشد.");
        }
        else renderTranscript();
        refreshControls();
        if (visible && completed && error == null && !job.get() && transcript.length() > 0) showRecentProject();
    }

    @Override protected void onStart() {
        super.onStart();
        visible = true;
    }

    @Override
    protected void onStop() {
        visible = false;
        if (microphoneStop != null && startButton != null && !microphoneStop.getAndSet(true)) {
            startButton.setEnabled(false);
            setStatus("در حال نهایی‌کردن…", MUTED);
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        TranslationSheet.dismiss(this);
        if (active != null) active.set(true);
        if (timer != null) timer.removeCallbacks(tick);
        if (caption != null) caption.dismiss();
        if (microphoneProject != null) {
            activeMicrophoneId = null;
            microphoneProject.state = "stopped";
            saveProject(microphoneProject);
        }
        worker.shutdown();
        super.onDestroy();
    }

    private void refreshControls() {
        boolean capturing = microphoneStop != null;
        boolean pendingStop = capturing && microphoneStop.get();
        headerTitle.setText(inputMode == MODE_LIVE ? "ضبط زنده" : "ضبط صدا");
        meterRow.setVisibility(capturing ? View.VISIBLE : View.GONE);
        menu.setVisibility(active == null || capturing ? View.VISIBLE : View.INVISIBLE);
        startButton.setEnabled(!pendingStop);
        startButton.setText(capturing ? "پایان ضبط" : active != null ? "توقف پردازش" : "شروع ضبط");
        styleButton(startButton, true, false);
    }

    private Button button(String text, boolean primary, Runnable action) {
        Button view = button(text, primary);
        view.setOnClickListener(button -> action.run());
        return view;
    }

    private void saveProject(Projects.Entry project) {
        try { projects.save(project); }
        catch (IOException error) { Log.w("Negaresh", "Could not save microphone project", error); }
    }

    private void addMark() {
        if (microphoneProject == null) return;
        microphoneProject.marks.add(captureSeconds);
        saveProject(microphoneProject);
        Toast.makeText(this, "نشانک ثبت شد", Toast.LENGTH_SHORT).show();
    }

    private void showRecentProject() {
        if (recentProject == null) return;
        startActivity(new Intent(this, StudioActivity.class).putExtra(ConversionService.EXTRA_PROJECT, recentProject)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        finish();
    }

    private void translateCurrent() {
        String language = extendedLanguage == null ? LANGUAGE_CODES[languageIndex] : extendedLanguage;
        TranslationSheet.show(this, transcript.toString() + tentative, language, "ضبط صدا");
    }

    private void openCaption() {
        caption = new android.app.Dialog(this, android.R.style.Theme_Material_NoActionBar);
        LinearLayout page = column();
        page.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        page.setBackgroundColor(0xff101916);
        page.setPadding(dp(20), dp(20), dp(20), dp(14));
        ScrollView scroll = new ScrollView(this);
        captionText = label(output.getText().toString(), 36, WHITE, true);
        captionText.setLineSpacing(dp(8), 1.12f);
        scroll.addView(captionText);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout tools = row();
        new Ui(this).cell(tools, button("بستن نمایش", false, () -> caption.dismiss()));
        new Ui(this).cell(tools, button("نشانک", false, this::addMark));
        new Ui(this).cell(tools, button("پایان", true, () -> {
            if (microphoneStop != null) {
                microphoneStop.set(true);
                startButton.setEnabled(false);
                setStatus("در حال نهایی‌کردن…", MUTED);
            }
            caption.dismiss();
        }));
        page.addView(button("ترجمهٔ متن", false, this::translateCurrent));
        page.addView(tools);
        caption.setContentView(page);
        caption.setOnDismissListener(dialog -> { captionText = null; caption = null; });
        caption.show();
        caption.getWindow().setLayout(-1, -1);
    }

    private static final class WaveMeter extends View {
        private final float[] peaks = new float[40];
        private final android.graphics.Paint paint = new android.graphics.Paint(3);
        private final int color;
        WaveMeter(android.content.Context context, int color) {
            super(context);
            this.color = color;
            setContentDescription("سطح صدای ورودی");
        }
        void add(double peak) {
            System.arraycopy(peaks,1,peaks,0,peaks.length-1);
            peaks[peaks.length-1]=(float)peak;
            invalidate();
        }
        @Override protected void onDraw(android.graphics.Canvas canvas) {
            paint.setColor(color);
            float spacing=(float)getWidth()/peaks.length;
            float middle=getHeight()/2f;
            paint.setStrokeWidth(Math.max(1,spacing*.46f));
            paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            for(int i=0;i<peaks.length;i++) {
                float half=Math.max(1,peaks[i]*middle*.85f);
                float x=spacing*(i+.5f);
                canvas.drawLine(x,middle-half,x,middle+half,paint);
            }
        }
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

    private TextView label(String text, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG_RTL);
        view.setTypeface(Ui.font(this, bold ? "SemiBold" : "Regular"));
        return view;
    }

    private Button button(String text, boolean primary) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setLetterSpacing(0);
        button.setTextSize(14);
        button.setTypeface(Ui.font(this, "Medium"));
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
