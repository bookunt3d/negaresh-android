package app.negaresh;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.graphics.Typeface;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.Uri;
import android.os.*;
import android.provider.OpenableColumns;
import android.text.*;
import android.view.View;
import android.view.WindowInsets;
import android.widget.*;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

public final class StudioActivity extends Activity {
    static final String PICK_FILES = "app.negaresh.PICK_FILES";
    private static final int FILES=31, LOAD=32, SAVE=33, PACK=34, LIVE=35, VIDEO_PICK=36, VIDEO_SAVE=37;
    private final Handler uiThread = new Handler(Looper.getMainLooper());
    private final ExecutorService tasks = Executors.newSingleThreadExecutor();
    private Projects projects;
    private ModelPacks packs;
    private Ui ui;
    private LinearLayout root;
    private LinearLayout content;
    private ScrollView bodyScroll;
    private TextView conversionPhase;
    private ProgressBar conversionProgress;
    private TextView liveDocument;
    private boolean timing;
    private boolean stopRequested;
    private Projects.Entry entry;
    private int tab;
    private boolean dirty;
    private boolean changesListening;
    private String filter = "";
    private String projectFilter = "";
    private String preset = "عمومی";
    private ModelPacks.Pack importing;
    private int exportFormat;
    private Projects.Entry exportEntry;
    private MediaPlayer player;
    private SeekBar seek;
    private Button play;
    private TextView position;
    private boolean playerReady;
    private boolean seeking;
    private double loopStart;
    private double loopEnd;
    private float speed = 1;
    private int textSize = 18;
    private int settingsBack = 3;
    private String settingsOpen;
    private Uri videoUri;
    private String videoName = "";
    private String videoSource = "auto";
    private String videoTarget = TranslationModels.PERSIAN;
    private boolean videoTranslate;
    private Button videoPicker, videoStart, videoStop, videoOutput;
    private ProgressBar videoProgress;
    private TextView videoStatus;

    private final Runnable saveTask = this::persist;
    private final BroadcastReceiver projectUpdates = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (VideoSubtitleService.UPDATE.equals(intent.getAction())) {
                refreshVideo();
                return;
            }
            String changed = intent.getStringExtra(ConversionService.EXTRA_PROJECT);
            if (tab == 0) refreshLibrary();
            if (tab == 3) refreshRecent();
            if (tab == 1 && entry != null && entry.id.equals(changed) && isBusy(entry)) refreshConversion();
        }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        projects = new Projects(this);
        packs = new ModelPacks(this);
        textSize = preferences().getInt("textSize", 18);
        IntentFilter updates = new IntentFilter(ConversionService.ACTION_UPDATE);
        updates.addAction(VideoSubtitleService.UPDATE);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(projectUpdates, updates, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(projectUpdates, updates);
        changesListening = true;
        reconcile();
        if (saved != null) {
            videoUri = saved.getParcelable("videoUri");
            videoName = saved.getString("videoName", "");
            videoSource = saved.getString("videoSource", "auto");
            videoTarget = saved.getString("videoTarget", TranslationModels.PERSIAN);
            videoTranslate = saved.getBoolean("videoTranslate");
            settingsBack = saved.getInt("settingsBack", 3);
            settingsOpen = saved.getString("settingsOpen");
        }
        if (saved != null && saved.getString("project") != null) {
            timing = saved.getBoolean("timing");
            showProject(saved.getString("project"));
        }
        else if (saved != null && saved.getInt("tab") == 0) showLibrary();
        else if (saved != null && saved.getInt("tab") == 2) { tab = 2; showSettings(); }
        else if (saved != null && saved.getInt("tab") == 4) showVideo();
        else showHome();
        if (saved == null) {
            handle(getIntent());
            if (Intent.ACTION_MAIN.equals(getIntent().getAction())
                    && !preferences().getBoolean(DictationSetup.INTRO_SEEN, false)) {
                preferences().edit().putBoolean(DictationSetup.INTRO_SEEN, true).apply();
                openDictationSetup();
            }
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        persist();
        state.putInt("tab", tab);
        state.putBoolean("timing", timing);
        state.putParcelable("videoUri", videoUri);
        state.putString("videoName", videoName);
        state.putString("videoSource", videoSource);
        state.putString("videoTarget", videoTarget);
        state.putBoolean("videoTranslate", videoTranslate);
        state.putInt("settingsBack", settingsBack);
        state.putString("settingsOpen", settingsOpen);
        if (entry != null) state.putString("project", entry.id);
        if (importing != null) state.putString("pack", importing.id);
        if (exportEntry != null) {
            state.putString("exportProject", exportEntry.id);
            state.putInt("format", exportFormat);
        }
        super.onSaveInstanceState(state);
    }

    @Override protected void onRestoreInstanceState(Bundle state) {
        super.onRestoreInstanceState(state);
        try {
            if (state.getString("exportProject") != null) {
                exportEntry=projects.read(state.getString("exportProject"));
                exportFormat=state.getInt("format");
            }
            String pack=state.getString("pack");
            if (pack != null) for (ModelPacks.Pack item : packs.catalog()) if (item.id.equals(pack)) importing=item;
        } catch (IOException ignored) { }
    }

    @Override protected void onResume() {
        super.onResume();
        if (tab == 3 && recent != null) refreshRecent();
        if (tab == 2) showSettings();
        if (tab == 4) refreshVideo();
        if (tab == 0 && list != null) refreshLibrary();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handle(intent);
    }

    private void handle(Intent intent) {
        String project = intent.getStringExtra(ConversionService.EXTRA_PROJECT);
        if (intent.getBooleanExtra(VideoSubtitleService.OPEN_TAB, false)) {
            showVideo();
        } else if (intent.getBooleanExtra("settings",false)) {
            showSettings();
        } else if (project != null) {
            showProject(project);
        } else if (PICK_FILES.equals(intent.getAction())) {
            chooseFiles();
        } else if (Intent.ACTION_SEND.equals(intent.getAction()) ||
                Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction()) || Intent.ACTION_VIEW.equals(intent.getAction())) {
            try {
                List<Uri> files = collect(intent);
                if (!files.isEmpty()) intake(files);
                else toast("فایل صوتی یا ویدیویی در دسترس نیست.");
            } catch (RuntimeException error) {
                android.util.Log.w("Negaresh", "Invalid shared file", error);
                toast("فایل اشتراکی خوانده نشد. آن را در برنامه باز کن.");
            }
        }
    }

    private android.content.SharedPreferences preferences() {
        return getSharedPreferences("studio", MODE_PRIVATE);
    }

    private void frame(String title, String subtitle) {
        ui = new Ui(this);
        root = ui.column();
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        root.setBackgroundColor(ui.paper);
        root.setPadding(ui.dp(18), ui.dp(7), ui.dp(18), 0);

        LinearLayout header = ui.row();
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        header.setMinimumHeight(ui.dp(64));
        if (tab == 1) header.addView(iconButton(Symbol.Shape.BACK,
                timing ? "بازگشت به متن" : "بازگشت به متن‌ها", this::onBackPressed));
        if (tab == 2) header.addView(iconButton(Symbol.Shape.BACK, "بازگشت", this::onBackPressed));
        LinearLayout heading = ui.column();
        TextView name = ui.label(title, tab == 3 ? 23 : 21, ui.ink, true);
        name.setMaxLines(1);
        name.setEllipsize(TextUtils.TruncateAt.END);
        heading.addView(name);
        if (!subtitle.isEmpty()) heading.addView(ui.label(subtitle,12,ui.muted,false));
        header.addView(heading,new LinearLayout.LayoutParams(0,-2,1));
        if (tab != 2) header.addView(iconButton(Symbol.Shape.SETTINGS, "تنظیمات", this::showSettings));
        if (tab == 1 && !isBusy(entry)) header.addView(iconButton(Symbol.Shape.MORE, "گزینه‌های متن", this::projectOptions));
        root.addView(header);
        ui.gap(root, 11);

        ScrollView scroll = new ScrollView(this);
        bodyScroll = scroll;
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        content = ui.column();
        content.setPadding(0, 0, 0, ui.dp(18));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        if (tab != 1) {
            divider(root);
            LinearLayout navigation = ui.row();
            ui.cell(navigation, ui.tab("خانه", Symbol.Shape.HOME, tab == 3, this::showHome));
            ui.cell(navigation, ui.tab("متن‌ها", Symbol.Shape.DOCUMENT, tab == 0, this::showLibrary));
            ui.cell(navigation, ui.tab("زیرنویس ویدیو", Symbol.Shape.VIDEO, tab == 4, this::showVideo));
            root.addView(navigation);
            ui.gap(root, 5);
        }
        ui.systemBars(this, root);
        setContentView(root);
    }

    private LinearLayout recent;

    private View iconButton(Symbol.Shape shape, String label, Runnable action) {
        android.widget.FrameLayout touch = new android.widget.FrameLayout(this);
        touch.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));
        touch.addView(new Symbol(this, shape, ui.ink),
                new android.widget.FrameLayout.LayoutParams(ui.dp(28), ui.dp(28), android.view.Gravity.CENTER));
        touch.setContentDescription(label);
        touch.setFocusable(true);
        touch.setOnClickListener(view -> action.run());
        return touch;
    }

    private void divider(LinearLayout parent) {
        View line = new View(this);
        line.setBackgroundColor(ui.line);
        parent.addView(line, new LinearLayout.LayoutParams(-1, ui.dp(1)));
    }

    private void openDictationSetup() { startActivity(new Intent(this, DictationSetup.class)); }

    private void openMicrophone() {
        persist();
        startActivityForResult(new Intent(this, MainActivity.class).putExtra(MainActivity.START_LIVE, true), LIVE);
    }

    private void showHome() {
        persist();
        releasePlayer();
        entry = null;
        tab = 3;
        timing = false;
        frame("نگارش", "");
        ui.gap(content, 21);
        content.addView(ui.label("تبدیل صدا به متن", 28, ui.ink, true));
        ui.gap(content, 18);
        Button record = ui.button("شروع ضبط", true, this::openMicrophone);
        record.setTextSize(17);
        content.addView(record, new LinearLayout.LayoutParams(-1, ui.dp(60)));
        ui.gap(content, 9);
        Button file = ui.button("انتخاب فایل صوتی", false, this::chooseFiles);
        file.setTextSize(16);
        content.addView(file, new LinearLayout.LayoutParams(-1, ui.dp(56)));
        ui.gap(content, 8);
        Button ocr = ui.button("خواندن عکس و PDF", false, () -> startActivity(new Intent(this, OcrActivity.class)));
        ocr.setTextSize(16);
        content.addView(ocr, new LinearLayout.LayoutParams(-1, ui.dp(56)));
        ui.gap(content, 30);
        divider(content);
        ui.gap(content, 15);
        content.addView(ui.label("متن‌های اخیر", 18, ui.ink, true));
        ui.gap(content, 7);
        recent = ui.column();
        content.addView(recent);
        refreshRecent();
    }

    private void refreshRecent() {
        if (tab != 3 || recent == null) return;
        recent.removeAllViews();
        List<Projects.Entry> entries = projects.all();
        if (entries.isEmpty()) {
            recent.addView(ui.label("هنوز متنی ذخیره نشده است.", 14, ui.muted, false));
            return;
        }
        for (int i = 0; i < Math.min(3, entries.size()); i++) {
            Projects.Entry project = entries.get(i);
            LinearLayout row = ui.row();
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(ui.dp(60));
            Symbol symbol = new Symbol(this, Symbol.Shape.DOCUMENT, ui.accent);
            symbol.setBackground(ui.background(ui.tint, 0, 10));
            row.addView(symbol, new LinearLayout.LayoutParams(ui.dp(34), ui.dp(34)));
            TextView title = ui.label(project.title, 16, ui.ink, true);
            title.setMaxLines(2);
            LinearLayout.LayoutParams fill = new LinearLayout.LayoutParams(0, -2, 1);
            fill.setMarginStart(ui.dp(12));
            row.addView(title, fill);
            if (!"done".equals(project.state)) row.addView(ui.label(state(project.state),12,ui.muted,false));
            row.setFocusable(true);
            row.setOnClickListener(v -> showProject(project.id));
            recent.addView(row);
            divider(recent);
        }
    }

    private LinearLayout list;

    private void showLibrary() {
        persist();
        releasePlayer();
        entry = null;
        tab = 0;
        timing = false;
        frame("کتابخانهٔ نگارش", "پروژه‌ها و متن‌ها روی همین دستگاه");
        LinearLayout controls = ui.row();
        ui.cell(controls, ui.button("افزودن فایل", true, this::chooseFiles));
        ui.cell(controls, ui.button("وارد کردن پروژه", false, () -> pick(LOAD, "*/*", false)));
        content.addView(controls);
        ui.gap(content, 12);
        EditText query = ui.field(filter, "جست‌وجو در عنوان و متن پروژه‌ها", false);
        content.addView(query);
        ui.gap(content, 12);
        list = ui.column();
        content.addView(list);
        listen(query, value -> { filter = value; refreshLibrary(); });
        refreshLibrary();
    }

    private void refreshLibrary() {
        if (tab != 0 || list == null) return;
        list.removeAllViews();
        String needle = filter.trim().toLowerCase(Locale.ROOT);
        for (Projects.Entry item : projects.all()) {
            if (!(item.title + "\n" + item.transcript()).toLowerCase(Locale.ROOT).contains(needle)) continue;
            LinearLayout card = ui.card();
            card.addView(ui.label(item.title, 17, ui.ink, true));
            String info = state(item.state) + " · " + ModelPacks.languageName(item.language)
                    + " · " + item.segments.size() + " بند";
            card.addView(ui.label(info, 13, ui.muted, false));
            if (!item.segments.isEmpty()) {
                TextView preview = ui.label(item.segments.get(0).text, 14, ui.ink, false);
                preview.setMaxLines(2);
                preview.setEllipsize(TextUtils.TruncateAt.END);
                card.addView(preview);
            }
            card.setClickable(true);
            card.setFocusable(true);
            card.setOnClickListener(view -> showProject(item.id));
            list.addView(card);
            ui.gap(list, 9);
        }
        if (list.getChildCount() == 0) list.addView(ui.label(needle.isEmpty()
                ? "هنوز پروژه‌ای نداری. یک فایل باز کن یا از میکروفون شروع کن."
                : "پروژه‌ای با این عبارت پیدا نشد.", 15, ui.muted, false));
    }

    private static boolean isBusy(Projects.Entry value) {
        return "queued".equals(value.state) || "running".equals(value.state);
    }

    private static String state(String value) {
        switch (value) {
            case "queued": return "در صف";
            case "running": return "در حال پردازش";
            case "stopped": return "متوقف‌شده";
            case "error": return "تبدیل انجام نشد";
            case "done": return "آماده";
            default: return "پیش‌نویس";
        }
    }

    private void chooseFiles() { pick(FILES, "*/*", true); }

    private void pick(int request, String type, boolean multiple) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(type).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple);
        startActivityForResult(intent, request);
    }

    private List<Uri> collect(Intent data) {
        List<Uri> result = new ArrayList<>();
        ClipData clips = data.getClipData();
        if (clips != null) {
            for (int i = 0; i < clips.getItemCount(); i++) {
                Uri uri = clips.getItemAt(i).getUri();
                if (uri != null && "content".equals(uri.getScheme())) result.add(uri);
            }
        }
        Uri single = data.getData();
        if (single == null && Intent.ACTION_SEND.equals(data.getAction())) single = data.getParcelableExtra(Intent.EXTRA_STREAM);
        if (single != null && "content".equals(single.getScheme()) && !result.contains(single)) result.add(single);
        if (result.isEmpty() && Intent.ACTION_SEND_MULTIPLE.equals(data.getAction())) {
            ArrayList<Uri> streams = data.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (streams != null) for (Uri uri : streams) {
                if (uri != null && "content".equals(uri.getScheme()) && !result.contains(uri)) result.add(uri);
            }
        }
        return result;
    }

    private String displayName(Uri uri) {
        try (android.database.Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getString(0);
        } catch (RuntimeException ignored) { }
        return "فایل صوتی";
    }

    private void intake(List<Uri> files) {
        try {
            String[] codes = packs.languages();
            String[] names = new String[codes.length];
            for (int i=0; i<codes.length; i++) names[i]=ModelPacks.languageName(codes[i]);
            LinearLayout form = dialogForm();
            Spinner language = new Spinner(this);
            language.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, names));
            String active = preferences().getString("presetLanguage", "auto");
            for (int i=0;i<codes.length;i++) if (codes[i].equals(active)) language.setSelection(i);
            form.addView(ui.label("زبان گفتار",14,ui.muted,true));
            form.addView(language);
            EditText glossary = ui.field(preferences().getString("glossary", ""), "اسم‌ها و واژه‌های مهم", true);
            form.addView(glossary);
            CheckBox keep = checkbox("صدا برای بازبینی نگه داشته شود", preferences().getBoolean("keep", true));
            CheckBox stereo = checkbox("دو گوینده روی کانال‌های جداگانهٔ چپ و راست", false);
            form.addView(keep);
            form.addView(stereo);
            EditText from = numeric("", "شروع بازه، ثانیه");
            EditText until = numeric("", "پایان بازه، ثانیه");
            if (files.size() == 1) {
                form.addView(from);
                form.addView(until);
                addSourcePreview(form, files.get(0));
            }
            new AlertDialog.Builder(this).setTitle("تبدیل " + files.size() + " فایل").setView(scrollForm(form))
                    .setNegativeButton("انصراف", null).setPositiveButton("افزودن به صف", (dialog, button) -> {
                        try {
                            double start = seconds(from);
                            double end = seconds(until);
                            if (end > 0 && end <= start) throw new IllegalArgumentException("range");
                            for (Uri audio : files) {
                                try { getContentResolver().takePersistableUriPermission(audio,
                                        Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (SecurityException ignored) { }
                                Projects.Entry project = projects.create(displayName(audio));
                                project.origin = audio.toString();
                                project.language = codes[language.getSelectedItemPosition()];
                                project.glossary = glossary.getText().toString();
                                project.keep = keep.isChecked();
                                project.stereo = stereo.isChecked();
                                project.trimStart = start;
                                project.trimEnd = end;
                                enqueue(project);
                            }
                            showLibrary();
                            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 35);
                            }
                        } catch (IOException | RuntimeException error) { toast("افزودن فایل به صف انجام نشد."); }
                    }).show();
        } catch (IOException error) { toast("فهرست زبان‌ها آماده نیست."); }
    }

    private void addSourcePreview(LinearLayout form, Uri uri) {
        form.addView(ui.button("بررسی و پیش‌شنیدن صدا", false, () -> {
            ProgressDialog pending = ProgressDialog.show(this, "بررسی صدا",
                    "در حال خواندن موج صوتی…", true, false);
            tasks.execute(() -> {
                File source = null;
                try {
                    source = File.createTempFile("preview-", ".audio", getCacheDir());
                    try (InputStream in = getContentResolver().openInputStream(uri);
                         OutputStream out = new FileOutputStream(source)) {
                        if (in == null) throw new IOException("Audio unavailable");
                        ModelPacks.copy(in, out, Projects.MAX_AUDIO);
                    }
                    float[] waveform = Transcriber.inspect(source);
                    runOnUiThread(() -> {
                        if (isDestroyed()) return;
                        pending.dismiss();
                        showWave(uri,waveform);
                    });
                } catch (IOException | RuntimeException | LinkageError error) {
                    runOnUiThread(() -> {
                        if (!isDestroyed()) { pending.dismiss(); toast("بررسی این فایل ممکن نبود."); }
                    });
                } finally {
                    if (source != null) source.delete();
                }
            });
        }));
    }

    private void showWave(Uri uri, float[] analysis) {
        LinearLayout form = dialogForm();
        form.addView(ui.label("مدت بررسی‌شده " + stamp(analysis[0]), 15, ui.ink, true));
        View wave = new View(this) {
            final android.graphics.Paint paint = new android.graphics.Paint(3);
            @Override protected void onDraw(android.graphics.Canvas canvas) {
                paint.setColor(ui.accent);
                float step=(float)getWidth()/(analysis.length-4), center=getHeight()/2f;
                paint.setStrokeWidth(Math.max(1,step*.55f));
                for(int i=4;i<analysis.length;i++){
                    float height=Math.max(1,Math.min(1,analysis[i])*center);
                    float x=(i-4+.5f)*step;
                    canvas.drawLine(x,center-height,x,center+height,paint);
                }
            }
        };
        wave.setContentDescription("شکل موج شدت صدا");
        form.addView(wave,new LinearLayout.LayoutParams(-1,ui.dp(90)));
        if (analysis[2] > .003) form.addView(ui.label("بخش‌هایی از صدا اشباع شده‌اند.",14,ui.muted,false));
        if (analysis[3] < .012) form.addView(ui.label("سطح میانگین صدا ضعیف است.",14,ui.muted,false));
        MediaPlayer sample = MediaPlayer.create(this,uri);
        if (sample != null) {
            form.addView(ui.button("پخش نمونه",false,()->{
                if(sample.isPlaying())sample.pause(); else sample.start();
            }));
        }
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("موج و کیفیت صدا").setView(form)
                .setPositiveButton("بستن",null).create();
        if(sample!=null)dialog.setOnDismissListener(x->sample.release());
        dialog.show();
    }

    private void reconcile() {
        for (Projects.Entry project : projects.all()) {
            if (isBusy(project) && !ConversionService.scheduled(project.id)
                    && !MainActivity.currentMicrophone(project.id)) {
                project.state = "stopped";
                try { projects.save(project); } catch (IOException ignored) { }
            }
        }
        refreshLibrary();
    }

    private void enqueue(Projects.Entry project) throws IOException {
        project.state = "queued";
        project.detail = "";
        project.progress = -1;
        projects.save(project);
        Intent service = new Intent(this, ConversionService.class)
                .putExtra(ConversionService.EXTRA_PROJECT, project.id);
        ConversionService.reserve(project.id);
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(service);
            else startService(service);
        } catch (RuntimeException failure) {
            ConversionService.release(project.id);
            project.state="stopped";
            project.detail="آغاز پردازش ممکن نبود. دوباره از داخل برنامه تلاش کن.";
            projects.save(project);
            throw failure;
        }
    }

    private void showProject(String id) {
        persist();
        if (entry == null || !entry.id.equals(id)) {
            projectFilter = "";
            if (tab == 1 || entry != null) timing = false;
        }
        try { entry = projects.read(id); }
        catch (IOException | IllegalArgumentException error) { showLibrary(); toast("پروژه در دسترس نیست."); return; }
        releasePlayer();
        tab = 1;
        stopRequested = false;
        conversionPhase = null;
        conversionProgress = null;
        frame(timing ? "بازبینی زمان‌دار" : entry.title, "");
        liveDocument = null;
        Projects.Entry project = entry;
        if (isBusy(project)) {
            LinearLayout progressCard=ui.card();
            TextView phase=ui.label(project.detail.isEmpty() ? state(project.state) : project.detail,
                    16, ui.ink, true);
            conversionPhase = phase;
            progressCard.addView(phase);
            ProgressBar progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
            conversionProgress = progress;
            progress.setIndeterminate(project.progress < 0);
            progress.setMax(100);
            if (project.progress >= 0) progress.setProgress(project.progress);
            progressCard.addView(progress,new LinearLayout.LayoutParams(-1,ui.dp(12)));
            ui.gap(progressCard,6);
            progressCard.addView(ui.button("توقف پردازش", false, () -> {
                try {
                    startService(new Intent(this, ConversionService.class).setAction(ConversionService.ACTION_STOP)
                            .putExtra(ConversionService.EXTRA_PROJECT, project.id));
                    stopRequested = true;
                    phase.setText("در حال توقف…");
                } catch (RuntimeException error) { toast("فرمان توقف ارسال نشد."); }
            }));
            content.addView(progressCard);
        } else {
            if ("error".equals(project.state) || "stopped".equals(project.state)) {
                LinearLayout notice=ui.card();
                notice.addView(ui.label(project.detail.isEmpty()
                        ? "پردازش متوقف شد. متن ذخیره‌شده پایین صفحه در دسترس است."
                        : project.detail,14,ui.ink,false));
                notice.addView(ui.button("تنظیمات و تلاش دوباره",true,()->retry(project)));
                content.addView(notice);
                ui.gap(content,8);
            }
        }
        ui.gap(content, 8);
        if (!timing || isBusy(project)) {
            showDocument(project);
            return;
        }
        if (project.document != null) {
            content.addView(ui.label("ویرایش‌های متن پیوسته جداگانه ذخیره می‌شوند. برای اصلاح زیرنویس، متن هر بند را اینجا ویرایش کن.",
                    13, ui.muted, false));
            ui.gap(content, 9);
        }
        if (projects.audio(id).isFile() && !isBusy(project)) addPlayer(project);
        if (!project.marks.isEmpty()) {
            ui.gap(content, 8);
            content.addView(ui.button("نشانک‌ها · " + project.marks.size(), false, () -> listMarks(project)));
        }
        ui.gap(content, 8);
        EditText query = ui.field(projectFilter, "جست‌وجو در این متن", false);
        content.addView(query);
        ui.gap(content, 8);
        LinearLayout segments = ui.column();
        content.addView(segments);
        listen(query, value -> { projectFilter = value; renderSegments(segments); });
        renderSegments(segments);
    }

    private void showDocument(Projects.Entry project) {
        if (isBusy(project)) {
            liveDocument = ui.label(project.transcript(), textSize, ui.ink, false);
            liveDocument.setLineSpacing(ui.dp(5), 1.12f);
            content.addView(liveDocument);
            content.addView(ui.button("ترجمهٔ متن موجود", false, () ->
                    TranslationSheet.show(this, liveDocument.getText(), project.language, project.title)));
            return;
        }
        EditText document = ui.field(project.transcript(), "متنی برای نمایش وجود ندارد.", true);
        document.setTextSize(textSize);
        document.setLineSpacing(ui.dp(6), 1.12f);
        document.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        document.setPadding(0, ui.dp(8), 0, ui.dp(20));
        document.setHorizontallyScrolling(false);
        document.setMinLines(4);
        root.setFocusableInTouchMode(true);
        root.requestFocus();
        content.addView(document, new LinearLayout.LayoutParams(-1, -2));
        listen(document, value -> { project.document = value; changed(); });

        divider(root);
        ui.gap(root, 9);
        LinearLayout dock = ui.row();
        ui.cell(dock, ui.button("کپی متن", true, () -> clipboard(project.transcript())));
        ui.cell(dock, ui.button("ترجمه", false, () ->
                TranslationSheet.show(this, project.transcript(), project.language, project.title)));
        ui.cell(dock, ui.button("اشتراک‌گذاری", false, () -> share(project)));
        root.addView(dock);
        ui.gap(root, 8);
    }

    private void share(Projects.Entry project) {
        persist();
        String text = project.transcript();
        if (text.isEmpty()) {
            toast("متن خالی است.");
        } else if (text.length() > 100_000) {
            toast("برای اشتراک متن بلند، یک فایل خروجی بگیر.");
            chooseExport();
        } else {
            Intent share = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text);
            startActivity(Intent.createChooser(share, "اشتراک‌گذاری متن"));
        }
    }

    private void toggleTiming() {
        if (entry == null) return;
        timing = !timing;
        showProject(entry.id);
    }

    private void refreshConversion() {
        try {
            Projects.Entry update = projects.read(entry.id);
            int scroll = bodyScroll.getScrollY();
            if (!isBusy(update)) {
                showProject(update.id);
                bodyScroll.post(() -> bodyScroll.scrollTo(0, scroll));
                return;
            }
            entry = update;
            if (conversionPhase != null && !stopRequested) conversionPhase.setText(
                    update.detail.isEmpty() ? state(update.state) : update.detail);
            if (conversionProgress != null) {
                boolean indeterminate = update.progress < 0;
                if (conversionProgress.isIndeterminate() != indeterminate) {
                    conversionProgress.setIndeterminate(indeterminate);
                }
                if (!indeterminate) conversionProgress.setProgress(update.progress);
            }
            if (liveDocument != null) {
                String text = update.transcript();
                if (!text.contentEquals(liveDocument.getText())) liveDocument.setText(text);
            }
        } catch (IOException error) {
            android.util.Log.w("Negaresh", "Unable to refresh conversion", error);
        }
    }

    private void renderSegments(LinearLayout container) {
        Projects.Entry project = entry;
        container.removeAllViews();
        String needle = projectFilter.trim().toLowerCase(Locale.ROOT);
        for (Projects.Segment segment : project.segments) {
            if (!(segment.text + segment.speaker).toLowerCase(Locale.ROOT).contains(needle)) continue;
            LinearLayout card = ui.card();
            LinearLayout strip = ui.row();
            ui.cell(strip, ui.button(stamp(segment.start), false, () -> playAt(segment.start, 0)));
            if (!isBusy(project)) {
                ui.cell(strip, ui.button(segment.speaker.isEmpty() ? "گوینده" : segment.speaker,
                        false, () -> speaker(segment, card)));
                ui.cell(strip, ui.button("بازبینی", false, () -> segmentOptions(segment)));
            }
            card.addView(strip);
            if (isBusy(project)) {
                card.addView(ui.label(segment.text, textSize, ui.ink, false));
            } else {
                EditText edit = ui.field(segment.text, "متن بند", true);
                edit.setTextSize(textSize);
                edit.setLineSpacing(ui.dp(4), 1.1f);
                card.addView(edit);
                listen(edit, value -> { segment.text = value; changed(); });
            }
            container.addView(card);
            ui.gap(container, 8);
        }
        if (container.getChildCount() == 0) {
            container.addView(ui.label(needle.isEmpty() ? "هنوز متنی برای نمایش وجود ندارد."
                    : "بندی با این عبارت پیدا نشد.", 15, ui.muted, false));
        }
    }

    private void addPlayer(Projects.Entry project) {
        LinearLayout playerCard = ui.card();
        LinearLayout row = ui.row();
        ui.cell(row, ui.button("۵ ثانیه عقب", false, () -> {
            usePlayer(ready -> ready.seekTo(Math.max(0, ready.getCurrentPosition()-5000)));
        }));
        play = ui.button("پخش", true, this::togglePlayer);
        ui.cell(row, play);
        ui.cell(row, ui.button("سرعت", false, this::chooseSpeed));
        playerCard.addView(ui.label("پخش و بازبینی",15,ui.ink,true));
        ui.gap(playerCard,6);
        playerCard.addView(row);
        seek = new SeekBar(this);
        seek.setMax(1000);
        position = ui.label("۰:۰۰", 13, ui.muted, false);
        playerCard.addView(seek);
        playerCard.addView(position);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar,int p,boolean fromUser) {
                if (fromUser) usePlayer(ready -> position.setText(stamp(ready.getDuration()*p/1000000.0)));
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { seeking=true; }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                seeking=false;
                if (playerReady) {
                    loopEnd=0;
                    usePlayer(ready -> ready.seekTo((int)(ready.getDuration() * (bar.getProgress()/1000.0))));
                }
            }
        });
        content.addView(playerCard);
        try {
            MediaPlayer preview = new MediaPlayer();
            player = preview;
            preview.setDataSource(projects.audio(project.id).getAbsolutePath());
            preview.setOnPreparedListener(result -> {
                if (player != result) return;
                playerReady = true;
                uiThread.post(tick);
            });
            preview.setOnCompletionListener(result -> { if (play != null) play.setText("پخش"); });
            preview.setOnErrorListener((result, why, detail) -> {
                toast("پیش‌شنیدن این فرمت روی دستگاه ممکن نیست.");
                releasePlayer();
                return true;
            });
            preview.prepareAsync();
        } catch (IOException | RuntimeException error) { releasePlayer(); }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!playerReady || player == null) return;
            usePlayer(ready -> {
                int duration=ready.getDuration(), time=ready.getCurrentPosition();
                if (loopEnd > 0 && ready.isPlaying() && time >= loopEnd*1000) ready.seekTo((int)(loopStart*1000));
                if (duration > 0 && !seeking) seek.setProgress((int)(1000.0*time/duration));
                if (!seeking) position.setText(stamp(time/1000.0) + " / " + stamp(duration/1000.0));
                uiThread.postDelayed(this,250);
            });
        }
    };

    private void usePlayer(Consumer<MediaPlayer> action) {
        MediaPlayer ready=player;
        if (!playerReady || ready==null) return;
        try { action.accept(ready); }
        catch (RuntimeException error) {
            android.util.Log.w("Negaresh", "Playback unavailable", error);
            releasePlayer();
            if (play!=null) play.setText("صدا در دسترس نیست");
            toast("پخش این فایل روی دستگاه ممکن نبود.");
        }
    }

    private void playAt(double at, double repeatTo) {
        if (!playerReady) { toast("صدا برای پخش در دسترس نیست."); return; }
        loopStart=at;
        loopEnd=repeatTo;
        usePlayer(ready -> {
            ready.seekTo((int)(at*1000));
            ready.start();
            play.setText("مکث");
        });
        applySpeed();
    }

    private void applySpeed() {
        if (!playerReady || player == null || speed == 1f) return;
        try { player.setPlaybackParams(new PlaybackParams().setSpeed(speed)); }
        catch (RuntimeException error) {
            speed=1f;
            toast("تغییر سرعت برای این فایل در دسترس نیست.");
        }
    }

    private void togglePlayer() {
        if (!playerReady) { toast("صدا در دسترس نیست."); return; }
        usePlayer(ready -> {
            if (ready.isPlaying()) {
                ready.pause();
                play.setText("پخش");
            } else playAt(ready.getCurrentPosition()/1000.0,0);
        });
    }

    private void chooseSpeed() {
        String[] names = {"۰٫۶۵×","۰٫۸×","۱×","۱٫۲۵×","۱٫۵×"};
        float[] values = {.65f,.8f,1,1.25f,1.5f};
        new AlertDialog.Builder(this).setTitle("سرعت پخش").setItems(names,(dialog,choice)->{
            speed = values[choice];
            usePlayer(ready -> {
                if (ready.isPlaying()) {
                    try { ready.setPlaybackParams(new PlaybackParams().setSpeed(speed)); }
                    catch (RuntimeException error) { speed=1f; toast("تغییر سرعت در دسترس نیست."); }
                }
            });
        }).show();
    }

    private void releasePlayer() {
        uiThread.removeCallbacks(tick);
        playerReady = false;
        loopEnd = 0;
        if (player != null) {
            player.release();
            player = null;
        }
    }

    private void listMarks(Projects.Entry project) {
        String[] times = new String[project.marks.size()];
        for (int i=0;i<times.length;i++) times[i]=stamp(project.marks.get(i));
        new AlertDialog.Builder(this).setTitle("نشانک‌ها").setItems(times,
                (dialog, choice) -> playAt(project.marks.get(choice), 0)).show();
    }

    private void speaker(Projects.Segment segment, LinearLayout card) {
        EditText text = ui.field(segment.speaker, "نام یا برچسب گوینده", false);
        new AlertDialog.Builder(this).setTitle("گویندهٔ این بند").setView(wrap(text))
                .setNegativeButton("انصراف", null).setPositiveButton("ذخیره", (d,b)->{
                    segment.speaker=text.getText().toString().trim();
                    ((Button)((LinearLayout)card.getChildAt(0)).getChildAt(1)).setText(
                            segment.speaker.isEmpty() ? "گوینده" : segment.speaker);
                    changed();
                }).show();
    }

    private void segmentOptions(Projects.Segment segment) {
        String[] actions={"پخش تکراری این بند","تبدیل دوبارهٔ این بازه","اصلاح نویسه‌های فارسی","ترجمهٔ این بند"};
        new AlertDialog.Builder(this).setTitle("بازبینی بند").setItems(actions,(dialog,choice)->{
            if (choice==0) playAt(segment.start, Math.max(segment.end,segment.start+.5));
            else if (choice==1) redo(segment);
            else if (choice==3) TranslationSheet.show(this, segment.text, entry.language, entry.title);
            else {
                String text = segment.text;
                String corrected = text.replace('ي','ی').replace('ك','ک')
                        .replaceAll("(^|\\s)(نمی|می) +(?=[\\p{IsArabic}])", "$1$2‌")
                        .replaceAll("[ \\t]+([،؛؟])", "$1");
                compare(segment, corrected, "پیش‌نمایش اصلاح");
            }
        }).show();
    }

    private void redo(Projects.Segment segment) {
        Projects.Entry project=entry;
        if (!projects.audio(project.id).isFile()) { toast("برای تبدیل دوباره به صدای پروژه نیاز است."); return; }
        chooseLanguage(code -> {
            StringBuilder alternative = new StringBuilder();
            AtomicBoolean stop = new AtomicBoolean();
            ProgressDialog busy = ProgressDialog.show(this, "تبدیل دوباره", "در حال پردازش همین بازه…", true, true,
                    dialog -> stop.set(true));
            tasks.execute(() -> {
                try {
                    Transcriber.Events events = new TextEvents() {
                        @Override public void append(String words) { alternative.append(words); }
                    };
                    int channel = project.stereo && segment.speaker.equals("گویندهٔ ۱") ? 1
                            : project.stereo && segment.speaker.equals("گویندهٔ ۲") ? 2 : 0;
                    new Transcriber(this).transcribeFile(projects.audio(project.id), code, project.glossary,
                            segment.start, Math.max(segment.start+.4,segment.end), channel, stop, events);
                    runOnUiThread(() -> {
                        if (isDestroyed()) return;
                        busy.dismiss();
                        if (stop.get() || entry != project) return;
                        if (alternative.length()==0) toast("در این بازه گفتاری پیدا نشد.");
                        else compare(segment, alternative.toString(), "مقایسهٔ نتیجه");
                    });
                } catch (Exception | LinkageError error) {
                    runOnUiThread(() -> { if (!isDestroyed()) { busy.dismiss(); toast("تبدیل دوباره انجام نشد."); } });
                }
            });
        });
    }

    private void compare(Projects.Segment segment, String alternative, String title) {
        String previous = segment.text;
        if (previous.equals(alternative)) { toast("متن تغییری نکرد."); return; }
        new AlertDialog.Builder(this).setTitle(title)
                .setMessage("متن فعلی\n" + previous + "\n\nمتن پیشنهادی\n" + alternative)
                .setNegativeButton("حفظ متن فعلی", null).setPositiveButton("جایگزینی", (dialog, item)->{
                    segment.text=alternative;
                    changed();
                    String id=entry.id;
                    persist();
                    showProject(id);
                    new AlertDialog.Builder(this).setMessage("جایگزینی ذخیره شد.")
                            .setNegativeButton("برگرداندن متن قبلی", (d,b)->{
                                try {
                                    Projects.Entry restored=projects.read(id);
                                    for (Projects.Segment part : restored.segments) {
                                        if (part.start==segment.start && part.end==segment.end
                                                && part.text.equals(alternative)) { part.text=previous; break; }
                                    }
                                    projects.save(restored);
                                    showProject(id);
                                } catch (IOException error) { toast("برگرداندن انجام نشد."); }
                            }).setPositiveButton("تمام",null).show();
                }).show();
    }

    private void meetingNotes() {
        LinearLayout form = dialogForm();
        StringBuilder copy = new StringBuilder();
        for (Projects.Segment item : entry.segments) {
            String text = item.text.toLowerCase(Locale.ROOT);
            if (!text.matches("(?s).*(تصمیم|قرار شد|پیگیری|موظف|اقدام|تا فردا|باید|action item|we agreed|follow up|we need to|deadline|assigned).*")) continue;
            Button note = ui.button(stamp(item.start) + "  " + item.text, false,
                    () -> { if (notesDialog != null) notesDialog.dismiss(); playAt(item.start,0); });
            note.setMaxLines(4);
            form.addView(note);
            ui.gap(form, 6);
            copy.append(stamp(item.start)).append(" ").append(item.text).append('\n');
        }
        if (copy.length() == 0) form.addView(ui.label("عبارت مشخصی برای تصمیم یا اقدام پیدا نشد.",15,ui.muted,false));
        ScrollView scroller = new ScrollView(this);
        scroller.addView(form);
        Projects.Entry project = entry;
        AlertDialog.Builder notes = new AlertDialog.Builder(this).setTitle("بندهای پیشنهادی جلسه").setView(scroller)
                .setNegativeButton("بستن",null)
                .setPositiveButton("کپی", (d,b)->clipboard(copy.toString()));
        if (copy.length() > 0) notes.setNeutralButton("ترجمه", (d,b) ->
                TranslationSheet.show(this, copy.toString(), project.language, project.title));
        notesDialog = notes.show();
    }

    private AlertDialog notesDialog;

    private void projectOptions() {
        Projects.Entry project = entry;
        String[] options = {timing ? "متن پیوسته" : "بازبینی زمان‌دار و پخش صدا", "خروجی فایل و زیرنویس",
                "یادداشت جلسه", "تغییر عنوان", "تبدیل دوبارهٔ کل فایل", "حذف صدا", "حذف پروژه",
                timing ? "ترجمه با حفظ زمان‌بندی" : "ترجمهٔ متن"};
        new AlertDialog.Builder(this).setTitle("گزینه‌های متن").setItems(options,(dialog,choice)->{
            if (choice == 0) toggleTiming();
            else if (choice == 1) chooseExport();
            else if (choice == 2) meetingNotes();
            else if (choice==3) {
                EditText title=ui.field(project.title,"عنوان",false);
                new AlertDialog.Builder(this).setTitle("عنوان پروژه").setView(wrap(title))
                        .setPositiveButton("ذخیره",(d,b)->{
                            project.title=title.getText().toString().trim();
                            if(project.title.isEmpty())project.title="بی‌عنوان";
                            changed(); showProject(project.id);
                        }).setNegativeButton("انصراف",null).show();
            } else if (choice==4) retry(project);
            else if (choice==7) {
                if (timing) TranslationSheet.timed(this, project);
                else TranslationSheet.show(this, project.transcript(), project.language, project.title);
            } else confirmDeletion(project, choice==6);
        }).show();
    }

    private void retry(Projects.Entry project) {
        if (!projects.audio(project.id).isFile() && project.origin.isEmpty()) {
            toast("صدای پروژه در دسترس نیست.");
            return;
        }
        try {
            String[] codes=packs.languages();
            String[] names=new String[codes.length];
            int selected=0;
            for(int i=0;i<codes.length;i++){
                names[i]=ModelPacks.languageName(codes[i]);
                if(codes[i].equals(project.language))selected=i;
            }
            LinearLayout form=dialogForm();
            Spinner language=new Spinner(this);
            language.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,names));
            language.setSelection(selected);
            form.addView(ui.label("زبان گفتار",14,ui.muted,true));
            form.addView(language);
            CheckBox stereo=checkbox("دو گوینده روی کانال‌های چپ و راست",project.stereo);
            form.addView(stereo);
            EditText from=numeric(project.trimStart==0?"":Double.toString(project.trimStart),"شروع بازه، ثانیه");
            EditText to=numeric(project.trimEnd==0?"":Double.toString(project.trimEnd),"پایان بازه، ثانیه");
            form.addView(from);
            form.addView(to);
            if (!project.segments.isEmpty()) form.addView(ui.label(
                    project.document == null ? "اولین بند جدید جایگزین متن قبلی می‌شود."
                            : "تبدیل دوباره بندهای زمان‌دار را جایگزین می‌کند. متن پیوستهٔ ویرایش‌شده حفظ می‌شود.",
                    13,ui.muted,false));
            AlertDialog dialog=new AlertDialog.Builder(this).setTitle("تلاش دوباره")
                    .setView(scrollForm(form)).setNegativeButton("انصراف",null).setPositiveButton("تبدیل",null).create();
            dialog.setOnShowListener(x -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                try {
                    double start=seconds(from), end=seconds(to);
                    if (end>0 && end<=start) { to.setError("پایان باید بعد از شروع باشد."); return; }
                    project.language=codes[language.getSelectedItemPosition()];
                    project.trimStart=start;
                    project.trimEnd=end;
                    project.stereo=stereo.isChecked();
                    enqueue(project);
                    dialog.dismiss();
                    showProject(project.id);
                } catch (IOException | RuntimeException error) { toast("پروژه به صف اضافه نشد."); }
            }));
            dialog.show();
        } catch (IOException error) { toast("فهرست زبان‌ها در دسترس نیست."); }
    }

    private void confirmDeletion(Projects.Entry project, boolean entire) {
        new AlertDialog.Builder(this).setTitle(entire ? "حذف پروژه" : "حذف صدای پروژه")
                .setMessage(entire ? "صدا، متن و ویرایش‌های این پروژه پاک می‌شوند."
                        : "متن می‌ماند و پیش‌شنیدن و تبدیل دوبارهٔ این فایل در دسترس نخواهد بود.")
                .setNegativeButton("انصراف",null).setPositiveButton("حذف",(d,b)->{
                    try {
                        releasePlayer();
                        if (entire) {
                            dirty=false;
                            projects.remove(project.id);
                            showLibrary();
                        } else {
                            File audio=projects.audio(project.id);
                            if (audio.exists() && !audio.delete()) throw new IOException("Unable to delete audio");
                            project.keep=false; project.origin="";
                            changed(); showProject(project.id);
                        }
                    } catch (IOException error) { toast("حذف انجام نشد."); }
                }).show();
    }

    private void chooseExport() {
        if (entry == null) return;
        String active=preferences().getString("preset","عمومی");
        int suggested=active.equals("ویدیو")?3:active.equals("جلسه")?1:0;
        new AlertDialog.Builder(this).setTitle("قالب خروجی").setSingleChoiceItems(Export.TYPES,suggested,(dialog,choice)->{
            dialog.dismiss();
            persist();
            exportFormat=choice;
            exportEntry=entry;
            String title=entry.title.replaceAll("[/\\\\:*?\"<>|]","-");
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(Export.MIME[choice]).putExtra(Intent.EXTRA_TITLE,title+"."+Export.EXTENSIONS[choice]), SAVE);
        }).show();
    }

    private void showVideo() {
        persist();
        releasePlayer();
        entry = null;
        tab = 4;
        frame("زیرنویس ویدیو", "");
        LinearLayout form = ui.card();
        TextView input = ui.label(videoUri == null ? "یک ویدیو انتخاب کن" : videoName, 17, ui.ink, true);
        input.setMaxLines(2);
        form.addView(input);
        ui.gap(form, 6);
        videoPicker = ui.button("انتخاب ویدیو", false, () -> {
            try { pick(VIDEO_PICK, "video/*", false); }
            catch (RuntimeException error) { toast("فایل‌خوان اندروید در دسترس نیست."); }
        });
        form.addView(videoPicker);
        ui.gap(form, 14);
        form.addView(ui.label("متن زیرنویس", 15, ui.ink, true));
        LinearLayout modes = ui.row();
        ui.cell(modes, ui.button("زبان اصلی", !videoTranslate, () -> setVideoMode(false)));
        ui.cell(modes, ui.button("ترجمه", videoTranslate, () -> setVideoMode(true)));
        form.addView(modes);
        ui.gap(form, 8);
        form.addView(ui.button("زبان گفتار · " + ModelPacks.languageName(videoSource), false, this::chooseVideoSource));
        if (videoTranslate) {
            ui.gap(form, 5);
            form.addView(ui.button("زبان زیرنویس · " + TranslationModels.label(videoTarget), false, () ->
                    chooseTranslationLanguage("زبان زیرنویس", videoTarget, code -> {
                        videoTarget = code;
                        showVideo();
                    })));
        }
        content.addView(form);
        ui.gap(content, 12);
        videoStart = ui.button("ساخت ویدیوی زیرنویس‌شده", true, this::startVideo);
        content.addView(videoStart);
        if (videoTranslate) {
            ui.gap(content, 5);
            content.addView(ui.label("مدل ترجمه در صورت نیاز یک‌بار دانلود می‌شود.", 12, ui.muted, false));
        }
        ui.gap(content, 10);
        videoStatus = ui.label("", 14, ui.ink, false);
        videoStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(videoStatus);
        videoProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        content.addView(videoProgress, new LinearLayout.LayoutParams(-1, ui.dp(8)));
        videoStop = ui.button("توقف ساخت", false, () -> startService(
                new Intent(this, VideoSubtitleService.class).setAction(VideoSubtitleService.STOP)));
        content.addView(videoStop);
        ui.gap(content, 6);
        videoOutput = ui.button("ذخیرهٔ آخرین ویدیوی آماده · MP4", true, this::saveVideoPicker);
        content.addView(videoOutput);
        refreshVideo();
    }

    private void setVideoMode(boolean translate) {
        if (VideoSubtitleService.state().busy) return;
        videoTranslate = translate;
        if (translate && TranslationModels.language(videoSource) == null) videoSource = "en";
        showVideo();
    }

    private void chooseVideoSource() {
        if (VideoSubtitleService.state().busy) return;
        try {
            List<String> choices = new ArrayList<>();
            for (String code : packs.languages()) {
                if (!videoTranslate || TranslationModels.language(code) != null) choices.add(code);
            }
            String[] labels = new String[choices.size()];
            for (int i = 0; i < labels.length; i++) labels[i] = ModelPacks.languageName(choices.get(i));
            new AlertDialog.Builder(this).setTitle("زبان گفتار").setSingleChoiceItems(labels,
                    choices.indexOf(videoSource), (dialog, option) -> {
                        dialog.dismiss();
                        videoSource = choices.get(option);
                        showVideo();
                    }).show();
        } catch (IOException error) { toast("فهرست مدل‌های گفتار در دسترس نیست."); }
    }

    private void chooseTranslationLanguage(String title, String current, Consumer<String> select) {
        if (tab == 4 && VideoSubtitleService.state().busy) return;
        List<String> codes = new TranslationModels().languages;
        String[] names = new String[codes.size()];
        for (int i = 0; i < names.length; i++) names[i] = TranslationModels.label(codes.get(i));
        new AlertDialog.Builder(this).setTitle(title).setSingleChoiceItems(names, codes.indexOf(current),
                (dialog, option) -> {
                    dialog.dismiss();
                    select.accept(codes.get(option));
                }).show();
    }

    private void refreshVideo() {
        if (tab != 4 || videoStatus == null) return;
        VideoSubtitleService.State state = VideoSubtitleService.state();
        videoStatus.setText(state.message);
        videoStatus.setVisibility(state.message.isEmpty() ? View.GONE : View.VISIBLE);
        videoProgress.setVisibility(state.busy ? View.VISIBLE : View.GONE);
        videoProgress.setIndeterminate(state.progress < 0);
        if (state.progress >= 0) videoProgress.setProgress(state.progress);
        videoStart.setEnabled(videoUri != null && !state.busy);
        videoPicker.setEnabled(!state.busy);
        videoStop.setVisibility(state.busy ? View.VISIBLE : View.GONE);
        videoOutput.setVisibility(!state.busy && VideoSubtitleService.output(this).isFile() ? View.VISIBLE : View.GONE);
    }

    private void startVideo() {
        if (videoUri == null || VideoSubtitleService.state().busy) return;
        if (videoTranslate && videoTarget.equals(TranslationModels.language(videoSource))) {
            toast("زبان ترجمه را متفاوت از زبان گفتار انتخاب کن.");
            return;
        }
        Intent job = new Intent(this, VideoSubtitleService.class).setData(videoUri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .putExtra(VideoSubtitleService.SOURCE, videoSource).putExtra(VideoSubtitleService.TITLE, videoName);
        if (videoTranslate) job.putExtra(VideoSubtitleService.TARGET, videoTarget);
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(job);
            else startService(job);
            videoStart.setEnabled(false);
        } catch (RuntimeException error) {
            toast("آغاز ساخت ویدیو ممکن نبود.");
        }
    }

    private void saveVideoPicker() {
        String name = VideoSubtitleService.name(this)
                .replace('\\', '-').replaceAll("[/:*?\"<>|]", "-").replaceFirst("\\.[^.]+$", "");
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("video/mp4").putExtra(Intent.EXTRA_TITLE, name + "-زیرنویس.mp4");
        try { startActivityForResult(intent, VIDEO_SAVE); }
        catch (RuntimeException error) { toast("انتخاب مقصد ذخیره ممکن نبود."); }
    }

    private void saveVideo(Uri destination) {
        tasks.execute(() -> {
            try (InputStream input = new FileInputStream(VideoSubtitleService.output(this));
                 OutputStream output = getContentResolver().openOutputStream(destination, "wt")) {
                if (output == null) throw new IOException("Missing destination");
                ModelPacks.copy(input, output, Long.MAX_VALUE);
                runOnUiThread(() -> toast("ویدیو ذخیره شد."));
            } catch (IOException | RuntimeException error) {
                runOnUiThread(() -> toast("ذخیرهٔ ویدیو انجام نشد."));
            }
        });
    }

    private void showSettings() {
        if (tab != 2) settingsBack = tab;
        persist();
        releasePlayer();
        tab = 2;
        entry = null;
        frame("تنظیمات", "");

        LinearLayout sound = settingsGroup("مدل صدا");
        sound.addView(ui.label("TinyASR · فارسی و انگلیسی داخل برنامه", 14, ui.muted, false));
        CheckBox keep = checkbox("نگهداری صدا به‌صورت پیش‌فرض", preferences().getBoolean("keep", true));
        keep.setOnCheckedChangeListener((button, checked) -> preferences().edit().putBoolean("keep", checked).apply());
        sound.addView(keep);
        sound.addView(ui.button("قالب و واژه‌نامه", false, this::templates));
        ui.gap(sound, 8);
        EditText search = ui.field("", "جست‌وجوی بستهٔ مدل گفتار", false);
        sound.addView(search);
        ui.gap(sound, 7);
        LinearLayout available = ui.column();
        sound.addView(available);
        listen(search, value -> renderPacks(available, value));
        renderPacks(available, "");

        LinearLayout ocr = settingsGroup("مدل OCR");
        ocr.addView(ui.label("مدل خط‌خوان K8، تشخیص خط و بازخوانی اعداد داخل APK آماده‌اند.",
                14, ui.muted, false));
        ui.gap(ocr, 7);
        ocr.addView(ui.button("خواندن عکس و PDF", false,
                () -> startActivity(new Intent(this, OcrActivity.class))));

        LinearLayout translation = settingsGroup("مدل ترجمه");
        translation.addView(ui.label("Google ML Kit · ترجمهٔ آفلاین پس از دریافت مدل زبان", 14, ui.muted, false));
        CheckBox wifi = checkbox("دریافت مدل ترجمه فقط با وای‌فای", preferences().getBoolean("translationWifi", false));
        wifi.setOnCheckedChangeListener((button, checked) -> preferences().edit().putBoolean("translationWifi", checked).apply());
        translation.addView(wifi);
        translation.addView(ui.button("مدیریت مدل‌های ترجمه", false, () -> TranslationModelDialog.show(this)));
        ui.gap(translation, 5);
        translation.addView(ui.button("ترجمه در تایپ شناور", false, () -> FloatingTranslation.settings(this)));

        LinearLayout appearance = settingsGroup("ظاهر و دسترسی");
        CheckBox dark = checkbox("ظاهر تیره", preferences().getBoolean("dark", false));
        dark.setOnCheckedChangeListener((button, checked) -> {
            preferences().edit().putBoolean("dark", checked).apply();
            showSettings();
        });
        appearance.addView(dark);
        appearance.addView(ui.button("اندازهٔ متن · " + textSize, false, this::chooseTextSize));
        boolean enabled = preferences().getBoolean(DictationSetup.ENABLED, false);
        boolean ready = DictationSetup.microphone(this) && DictationSetup.accessibility(this)
                && android.provider.Settings.canDrawOverlays(this);
        if (enabled && ready) {
            CheckBox bubble = checkbox("دکمهٔ شناور فعال است", true);
            bubble.setOnCheckedChangeListener((button, checked) -> {
                preferences().edit().putBoolean(DictationSetup.ENABLED, checked).apply();
                showSettings();
            });
            appearance.addView(bubble);
        }
        ui.gap(appearance, 7);
        appearance.addView(ui.button(enabled && ready ? "آزمایش و دسترسی‌ها" : "راه‌اندازی دکمهٔ شناور",
                false, this::openDictationSetup));
    }

    private LinearLayout settingsGroup(String name) {
        LinearLayout box = ui.card();
        LinearLayout body = ui.column();
        body.setVisibility(name.equals(settingsOpen) ? View.VISIBLE : View.GONE);
        Button heading = ui.button(name + (name.equals(settingsOpen) ? "  ▾" : "  ‹"), false, () -> {
            settingsOpen = name.equals(settingsOpen) ? null : name;
            showSettings();
        });
        heading.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
        heading.setPadding(ui.dp(12), 0, ui.dp(12), 0);
        heading.setTextSize(17);
        box.addView(heading);
        box.addView(body);
        content.addView(box);
        ui.gap(content, 10);
        return body;
    }

    private void chooseTextSize() {
        int[] sizes={16,18,20,22,24,28};
        String[] names={"۱۶","۱۸","۲۰","۲۲","۲۴","۲۸"};
        new AlertDialog.Builder(this).setTitle("اندازهٔ متن پیاده‌شده").setItems(names,(d,i)->{
            textSize=sizes[i];preferences().edit().putInt("textSize",textSize).apply();showSettings();
        }).show();
    }

    private void templates() {
        String[] templates={"عمومی","مصاحبه","جلسه","ویدیو"};
        new AlertDialog.Builder(this).setTitle("قالب کار").setItems(templates,(dialog,index)->{
            preset=templates[index];
            LinearLayout form=dialogForm();
            EditText words=ui.field(preferences().getString("words-"+preset,""),"اسم‌ها و اصطلاحات، هر مورد یک خط",true);
            form.addView(words);
            String[] codes;
            try { codes=packs.languages(); }
            catch(IOException error) { toast("فهرست زبان‌ها در دسترس نیست."); return; }
            String[] names=new String[codes.length];
            for(int i=0;i<codes.length;i++)names[i]=ModelPacks.languageName(codes[i]);
            Spinner language=new Spinner(this);
            language.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,names));
            String saved=preferences().getString("lang-"+preset,"auto");
            for(int i=0;i<codes.length;i++)if(codes[i].equals(saved))language.setSelection(i);
            form.addView(ui.label("زبان پیش‌فرض",14,ui.muted,true));
            form.addView(language);
            CheckBox keep=checkbox("صدا برای بازبینی نگه داشته شود",preferences().getBoolean("keep-"+preset,true));
            form.addView(keep);
            new AlertDialog.Builder(this).setTitle(preset+" · تنظیمات پروژه").setView(form)
                    .setNegativeButton("انصراف",null).setPositiveButton("ذخیره و فعال‌سازی",(d,b)->{
                        String text=words.getText().toString(), code=codes[language.getSelectedItemPosition()];
                        preferences().edit().putString("words-"+preset,text).putString("lang-"+preset,code)
                                .putBoolean("keep-"+preset,keep.isChecked()).putString("glossary",text)
                                .putBoolean("keep",keep.isChecked()).putString("presetLanguage",code)
                                .putString("preset",preset).apply();
                        toast("قالب فعال شد.");
                    }).show();
        }).show();
    }

    private void renderPacks(LinearLayout list,String query) {
        list.removeAllViews();
        try {
            for (ModelPacks.Pack pack : packs.catalog()) {
                if (!(pack.id+" "+pack.title()).toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT).trim())) continue;
                LinearLayout card=ui.card();
                card.addView(ui.label(pack.title(),16,ui.ink,true));
                boolean installed=packs.installed(pack);
                card.addView(ui.label(installed ? "نصب شده" : String.format(Locale.ROOT,"%.1f MB",pack.bytes/1048576.0),
                        13,ui.muted,false));
                card.addView(ui.button(installed?"مدیریت بسته":"نصب بسته",false,()->managePack(pack)));
                list.addView(card);
                ui.gap(list,8);
            }
        } catch (IOException error) { toast("فهرست مدل‌ها در دسترس نیست."); }
    }

    private void managePack(ModelPacks.Pack pack) {
        if (packs.installed(pack)) {
            String[] labels=new String[pack.codes.length];
            boolean[] states=new boolean[pack.codes.length];
            for(int i=0;i<labels.length;i++){
                labels[i]=ModelPacks.languageName(pack.codes[i]);
                states[i]=packs.autoEnabled(pack.codes[i]);
            }
            new AlertDialog.Builder(this).setTitle("فعال در تشخیص خودکار")
                    .setMultiChoiceItems(labels,states,(d,i,value)->states[i]=value)
                    .setPositiveButton("ذخیره",(d,b)->{
                        for(int i=0;i<states.length;i++) packs.setAuto(pack.codes[i],states[i]);
                    }).setNegativeButton("انصراف",null).setNeutralButton("حذف بسته",(d,b)->
                            new AlertDialog.Builder(this).setMessage("بستهٔ زبان حذف شود؟")
                                    .setNegativeButton("انصراف",null)
                                    .setPositiveButton("حذف",(x,y)->{ if(!packs.file(pack).delete())
                                        toast("حذف انجام نشد."); showSettings(); }).show()).show();
        } else {
            new AlertDialog.Builder(this).setTitle(pack.title()).setItems(
                    new String[]{"دانلود مدل رسمی","وارد کردن فایل مدل .tzf.gz"},(d,i)->{
                if(i==0) installPack(pack,null);
                else { importing=pack;pick(PACK,"*/*",false); }
            }).show();
        }
    }

    private void installPack(ModelPacks.Pack pack,Uri uri) {
        ProgressDialog dialog=ProgressDialog.show(this,"نصب بسته", "در حال دریافت و بررسی مدل…",true,false);
        tasks.execute(()->{
            boolean success;
            try {
                if(uri==null)packs.download(pack);
                else try(InputStream input=getContentResolver().openInputStream(uri)){packs.install(pack,input);}
                success=true;
            } catch(IOException | RuntimeException error){success=false;}
            final boolean result=success;
            runOnUiThread(()->{
                if(isDestroyed())return;
                dialog.dismiss();
                toast(result?"بسته نصب شد.":"مدل دریافت نشد یا با بستهٔ رسمی مطابقت نداشت.");
                if(result)showSettings();
            });
        });
    }

    private void chooseLanguage(Consumer<String> action) {
        try {
            String[] codes=packs.languages();
            String[] names=new String[codes.length];
            for(int i=0;i<codes.length;i++) names[i]=ModelPacks.languageName(codes[i]);
            new AlertDialog.Builder(this).setTitle("زبان گفتار").setItems(names,(d,i)->action.accept(codes[i])).show();
        } catch(IOException error){toast("فهرست زبان‌ها در دسترس نیست.");}
    }

    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if(result!=RESULT_OK || data==null)return;
        Uri uri=data.getData();
        if (request == VIDEO_PICK && uri != null && "content".equals(uri.getScheme())) {
            videoUri = uri;
            videoName = displayName(uri);
            try {
                getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (SecurityException ignored) {}
            showVideo();
            return;
        }
        if (request == VIDEO_SAVE && uri != null) {
            saveVideo(uri);
            return;
        }
        if(request==FILES){ List<Uri> files=collect(data);if(!files.isEmpty())intake(files); }
        if(request==PACK && uri!=null && importing!=null){installPack(importing,uri);importing=null;}
        if(request==LOAD && uri!=null){
            tasks.execute(()->{
                try(InputStream stream=getContentResolver().openInputStream(uri)){
                    Projects.Entry project=projects.unpack(stream);
                    runOnUiThread(()->{if(!isDestroyed())showProject(project.id);});
                }catch(IOException | RuntimeException error){runOnUiThread(()->toast("وارد کردن پروژه انجام نشد."));}
            });
        }
        if(request==SAVE && uri!=null && exportEntry!=null){
            Projects.Entry project=exportEntry;
            int format=exportFormat;
            exportEntry=null;
            Typeface face=Ui.font(this,"Regular");
            tasks.execute(()->{
                try(OutputStream output=getContentResolver().openOutputStream(uri,"wt")){
                    if(output==null)throw new IOException("Destination unavailable");
                    Export.write(projects,project,output,format,face);
                    runOnUiThread(()->toast("خروجی ذخیره شد."));
                }catch(IOException | RuntimeException error){runOnUiThread(()->toast("ذخیرهٔ خروجی انجام نشد."));}
            });
        }
    }

    private void changed() {
        dirty=true;
        uiThread.removeCallbacks(saveTask);
        uiThread.postDelayed(saveTask,400);
    }

    private void persist() {
        uiThread.removeCallbacks(saveTask);
        if (!dirty || entry==null) return;
        try { projects.save(entry); dirty=false; }
        catch(IOException error){toast("ذخیرهٔ تغییرات انجام نشد.");}
    }

    @Override public void onBackPressed() {
        if (tab == 1 && timing) toggleTiming();
        else if (tab == 1) showLibrary();
        else if (tab == 2 && settingsBack == 4) showVideo();
        else if (tab == 2 && (settingsBack == 0 || settingsBack == 1)) showLibrary();
        else if(tab!=3) showHome();
        else super.onBackPressed();
    }

    @Override protected void onStop() {
        persist();
        usePlayer(ready -> {
            if (ready.isPlaying()) { ready.pause(); play.setText("پخش"); }
        });
        super.onStop();
    }

    @Override protected void onDestroy() {
        TranslationSheet.dismiss(this);
        if(changesListening)unregisterReceiver(projectUpdates);
        persist();
        releasePlayer();
        tasks.shutdown();
        super.onDestroy();
    }

    private void toast(String text){if(!isDestroyed())Toast.makeText(this,text,Toast.LENGTH_SHORT).show();}

    private void clipboard(String text) {
        getSystemService(android.content.ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("نگارش",text));
        if(Build.VERSION.SDK_INT<33)toast("متن کپی شد.");
    }

    private ScrollView scrollForm(LinearLayout content) {
        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        return scroll;
    }

    private LinearLayout wrap(View view){LinearLayout box=dialogForm();box.addView(view);return box;}

    private LinearLayout dialogForm() {
        LinearLayout form=ui.column();
        form.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        form.setPadding(ui.dp(16),ui.dp(8),ui.dp(16),ui.dp(8));
        return form;
    }

    private CheckBox checkbox(String label,boolean checked) {
        CheckBox option=new CheckBox(this);
        option.setText(label);option.setTextColor(ui.ink);option.setTypeface(Ui.font(this,"Regular"));
        option.setChecked(checked);return option;
    }

    private EditText numeric(String value,String hint) {
        EditText input=ui.field(value,hint,false);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        return input;
    }

    private static double seconds(EditText input) {
        String raw=input.getText().toString().trim().replace('٫','.');
        if(raw.isEmpty())return 0;
        StringBuilder latin=new StringBuilder();
        for(int i=0;i<raw.length();i++) {
            int digit=Character.digit(raw.charAt(i),10);
            if(digit>=0)latin.append(digit);
            else latin.append(raw.charAt(i));
        }
        double value=Double.parseDouble(latin.toString());
        if(!Double.isFinite(value) || value<0 || value>604800)throw new IllegalArgumentException("Invalid time");
        return value;
    }

    private static String stamp(double seconds) {
        long time=(long)Math.max(0,seconds);
        return String.format(Locale.ROOT,"%02d:%02d",time/60,time%60);
    }

    private static void listen(EditText input,Consumer<String> action) {
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text,int start,int count,int after){}
            @Override public void onTextChanged(CharSequence text,int start,int before,int count){action.accept(text.toString());}
            @Override public void afterTextChanged(Editable value){}
        });
    }

    static class TextEvents implements Transcriber.Events {
        @Override public void phase(String text){}
        @Override public void progress(double seconds,double duration){}
        @Override public void append(String text){}
        @Override public void partial(String text){}
        @Override public void recordingFinished(){}
    }
}
