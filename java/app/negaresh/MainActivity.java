package app.negaresh;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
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
    static final String OPEN_RECORD = "app.negaresh.OPEN_RECORD";
    private static final int SAVE_TEXT = 12;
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
    private final Button[] sourceButtons = new Button[2];
    private final Button[] languageButtons = new Button[LANGUAGE_CODES.length];
    private final StringBuilder transcript = new StringBuilder();
    private String exportText;
    private String transcriptName;
    private String tentative = "";
    private int inputMode = MODE_LIVE;
    private int pendingMicMode = MODE_FILE;
    private int languageIndex;
    private AtomicBoolean active;
    private AtomicBoolean microphoneStop;
    private TextView liveLanguageHint;
    private Button openProject;
    private Button extendedLanguageButton;
    private Button markButton;
    private Button captionButton;
    private android.app.Dialog caption;
    private TextView captionText;
    private View microphoneTools;
    private WaveMeter meter;
    private Projects projects;
    private Projects.Entry microphoneProject;
    private String recentProject;
    private double captureSeconds;
    private volatile double latestPeak;
    private volatile double latestRms;
    private String extendedLanguage;
    private Button startButton;
    private TextView captureTitle;
    private TextView captureHint;
    private View idleWave;
    private LinearLayout resultActions;
    private Button copyButton;
    private Button saveButton;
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
        exportText = state == null ? null : state.getString("pendingExport");
        languageIndex = getPreferences(MODE_PRIVATE).getInt("language", 0);
        languageIndex = Math.max(0, Math.min(languageIndex, LANGUAGE_CODES.length - 1));
        buildScreen();
        if (recentProject != null) restoreTranscript();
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
        if (exportText != null && exportText.length() <= 12000) state.putString("pendingExport", exportText);
        super.onSaveInstanceState(state);
    }

    private void restoreTranscript() {
        try {
            Projects.Entry project = projects.read(recentProject);
            transcript.setLength(0);
            transcript.append(project.transcript());
            transcriptName = project.title;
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
        Button back = button("بازگشت", false, this::finish);
        header.addView(back, new LinearLayout.LayoutParams(dp(76), -2));
        TextView headerTitle = label("میکروفون", 23, INK, true);
        LinearLayout.LayoutParams headerFill = new LinearLayout.LayoutParams(0,-2,1);
        headerFill.setMarginStart(dp(12));
        header.addView(headerTitle, headerFill);
        openProject = button("باز کردن پروژه", false, this::showRecentProject);
        header.addView(openProject);
        root.addView(header);
        space(root, 12);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout page = column();
        page.setPadding(0, 0, 0, dp(16));
        scroll.addView(page, new ScrollView.LayoutParams(-1,-2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout sources = row();
        String[] titles = {"حالت زنده", "ضبط و تبدیل"};
        for(int i=0;i<titles.length;i++){
            final int mode=i+1;
            sourceButtons[i]=button(titles[i],false,()->{
                inputMode=mode;
                setStatus("",MUTED);
                refreshControls();
            });
            ui.cell(sources,sourceButtons[i]);
        }
        page.addView(sources);
        space(page,10);

        LinearLayout hero=column();
        android.graphics.drawable.GradientDrawable gradient=new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TR_BL,new int[]{0xff102b2a,0xff225949});
        gradient.setCornerRadius(dp(21));
        hero.setBackground(gradient);
        hero.setPadding(dp(15),dp(14),dp(15),dp(14));
        captureTitle=label("",22,0xfff4fff4,true);
        hero.addView(captureTitle);
        captureHint=label("",13,0xffd1ecdd,false);
        hero.addView(captureHint);
        Symbol idleWave = new Symbol(this,Symbol.Shape.LIVE_WAVE,0xff83d9b1);
        this.idleWave=idleWave;
        hero.addView(idleWave,new LinearLayout.LayoutParams(-1,dp(54)));
        meter=new WaveMeter(this);
        hero.addView(meter,new LinearLayout.LayoutParams(-1,dp(54)));
        page.addView(hero);
        space(page,12);

        LinearLayout languages = card();
        languages.addView(label("زبان گفتار",15,INK,true));
        space(languages,5);
        LinearLayout options=row();
        String[] labels={"خودکار","فارسی","English"};
        for(int i=0;i<labels.length;i++){
            final int index=i;
            languageButtons[i]=button(labels[i],false,()->{
                languageIndex=index;
                extendedLanguage=null;
                getPreferences(MODE_PRIVATE).edit().putInt("language",index).apply();
                refreshControls();
            });
            ui.cell(options,languageButtons[i]);
        }
        languages.addView(options);
        extendedLanguageButton=button("زبان‌های نصب‌شدهٔ دیگر",false,this::chooseExtendedLanguage);
        space(languages,5);
        languages.addView(extendedLanguageButton);
        liveLanguageHint=label("تشخیص خودکار بعد از مکث طولانی، زبان را بازبینی می‌کند.",12,MUTED,false);
        languages.addView(liveLanguageHint);
        page.addView(languages);
        space(page,12);

        LinearLayout result=card();
        result.addView(label("متن گفتار",17,INK,true));
        output=label("",16,INK,false);
        output.setTextSize(getSharedPreferences("studio",MODE_PRIVATE).getInt("textSize",18));
        output.setTextAlignment(View.TEXT_ALIGNMENT_TEXT_START);
        output.setTextIsSelectable(true);
        output.setLineSpacing(dp(5),1.08f);
        result.addView(output);
        showOutputHint("بعد از شروع، متن اینجا ظاهر می‌شود.");
        space(result,7);
        resultActions=row();
        copyButton=button("کپی متن",false,this::copyText);
        saveButton=button("ذخیرهٔ TXT",false,this::openSavePicker);
        ui.cell(resultActions,copyButton);
        ui.cell(resultActions,saveButton);
        result.addView(resultActions);
        page.addView(result);

        LinearLayout dock=card();
        progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        progress.setProgressTintList(ColorStateList.valueOf(TEAL));
        progress.setIndeterminateTintList(ColorStateList.valueOf(TEAL));
        progress.setVisibility(View.GONE);
        dock.addView(progress,new LinearLayout.LayoutParams(-1,dp(7)));
        status=label("",13,MUTED,false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setVisibility(View.GONE);
        dock.addView(status);
        LinearLayout utilities=row();
        markButton=button("نشانک",false,this::addMark);
        captionButton=button("زیرنویس تمام‌صفحه",false,this::openCaption);
        ui.cell(utilities,markButton);
        ui.cell(utilities,captionButton);
        microphoneTools=utilities;
        dock.addView(utilities);
        startButton=button("شروع حالت زنده",true,this::toggleCapture);
        dock.addView(startButton,new LinearLayout.LayoutParams(-1,-2));
        root.addView(dock);
        space(root,7);
        ui.systemBars(this,root);
        setContentView(root);
        refreshControls();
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
        if (endRecording != null) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        transcriptName = "نگارش-میکروفون";
        transcript.setLength(0);
        tentative = "";
        showOutputHint("متن در طول پردازش اینجا نمایش داده می‌شود.");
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
                    if (active == job && !job.get()
                            && (microphoneStop == null || !microphoneStop.get())) {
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
                        setStatus("در حال تبدیل… " + String.format(new Locale("fa"), "%d٪", amount / 10),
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
        String base = transcriptName.replaceFirst("\\.[^.]+$", "");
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
        if (request == SAVE_TEXT) {
            if (uri != null) writeText(uri, exportText);
            exportText = null;
        }
    }

    @Override
    protected void onStop() {
        if (microphoneStop != null && startButton != null && !microphoneStop.getAndSet(true)) {
            startButton.setEnabled(false);
            setStatus("در حال نهایی‌کردن…", MUTED);
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (active != null) active.set(true);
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
        boolean busy = active != null;
        boolean live = inputMode == MODE_LIVE;
        liveLanguageHint.setVisibility(live && languageIndex == 0 && extendedLanguage == null ? View.VISIBLE : View.GONE);
        for (int i = 0; i < sourceButtons.length; ++i) {
            Button button = sourceButtons[i];
            button.setEnabled(!busy);
            button.setSelected(i+1 == inputMode);
            styleButton(button, false, button.isSelected());
        }
        openProject.setVisibility(recentProject != null && !busy ? View.VISIBLE : View.GONE);
        extendedLanguageButton.setEnabled(!busy);
        extendedLanguageButton.setText(extendedLanguage == null ? "زبان‌های نصب‌شدهٔ دیگر"
                : ModelPacks.languageName(extendedLanguage));
        boolean capturing = microphoneStop != null;
        boolean hasText = transcript.length() > 0;
        microphoneTools.setVisibility(capturing || live && hasText ? View.VISIBLE : View.GONE);
        meter.setVisibility(capturing ? View.VISIBLE : View.GONE);
        idleWave.setVisibility(capturing ? View.GONE : View.VISIBLE);
        captureTitle.setText(live ? "گفتار زنده" : "ضبط با میکروفون");
        captureHint.setText(live ? "هنگام صحبت، متن را روی صفحه ببین." : "پس از پایان ضبط، متن آماده می‌شود.");
        markButton.setVisibility(capturing ? View.VISIBLE : View.GONE);
        markButton.setEnabled(capturing && !microphoneStop.get());
        captionButton.setVisibility(live ? View.VISIBLE : View.GONE);
        captionButton.setEnabled(capturing || hasText);
        startButton.setEnabled(!capturing || !microphoneStop.get());
        if (capturing) startButton.setText(live ? "پایان حالت زنده" : "پایان ضبط و تبدیل");
        else if (busy) startButton.setText("توقف پردازش");
        else startButton.setText(live ? "شروع حالت زنده" : "شروع ضبط");
        styleButton(startButton, true, false);
        for (int i=0;i<languageButtons.length;i++) {
            Button button=languageButtons[i];
            button.setEnabled(!busy);
            button.setSelected(i==languageIndex && extendedLanguage==null);
            styleButton(button,false,button.isSelected());
        }
        copyButton.setEnabled(!busy && hasText);
        saveButton.setEnabled(!busy && hasText);
        resultActions.setVisibility(!busy && hasText ? View.VISIBLE : View.GONE);
    }

    private Button button(String text, boolean primary, Runnable action) {
        Button view = button(text, primary);
        view.setOnClickListener(button -> action.run());
        return view;
    }

    private void chooseExtendedLanguage() {
        try {
            String[] codes = new ModelPacks(this).languages();
            if (codes.length <= 3) {
                startActivity(new Intent(this, StudioActivity.class).putExtra("settings", true));
                return;
            }
            String[] additional = java.util.Arrays.copyOfRange(codes, 3, codes.length);
            String[] labels = new String[additional.length];
            for (int i=0;i<labels.length;i++) labels[i] = ModelPacks.languageName(additional[i]);
            new android.app.AlertDialog.Builder(this).setTitle("زبان‌های نصب‌شده").setItems(labels,(d,i)->{
                extendedLanguage=additional[i];
                refreshControls();
            }).show();
        } catch (IOException error) { setStatus("فهرست زبان‌ها در دسترس نیست.", ERROR); }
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
        if (recentProject != null) startActivity(new Intent(this, StudioActivity.class)
                .putExtra(ConversionService.EXTRA_PROJECT, recentProject)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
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
        page.addView(tools);
        caption.setContentView(page);
        caption.setOnDismissListener(dialog -> { captionText = null; caption = null; });
        caption.show();
        caption.getWindow().setLayout(-1, -1);
    }

    private static final class WaveMeter extends View {
        private final float[] peaks = new float[40];
        private final android.graphics.Paint paint = new android.graphics.Paint(3);
        WaveMeter(android.content.Context context) {
            super(context);
            setContentDescription("سطح صدای ورودی");
        }
        void add(double peak) {
            System.arraycopy(peaks,1,peaks,0,peaks.length-1);
            peaks[peaks.length-1]=(float)peak;
            invalidate();
        }
        @Override protected void onDraw(android.graphics.Canvas canvas) {
            paint.setColor(0xff9adebc);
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
