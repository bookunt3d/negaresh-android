package app.negaresh;

import android.app.Activity;
import android.app.StatusBarManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class OcrActivity extends Activity {
    private static final int OPEN = 41;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private Ui ui;
    private LinearLayout root;
    private TextView status;
    private EditText result;
    private ProgressBar progress;
    private Button copy, save, translate, stop, crop;
    private Bitmap screenshot;
    private ScreenRegion region;
    private Job current;
    private String title = "متن تصویر";
    private int sequence;

    private final class Job {
        final AtomicBoolean cancelled = new AtomicBoolean();
        final boolean screen;
        final StringBuilder text = new StringBuilder();
        OcrDocuments.Pages pages;
        File frame;
        OcrEngine engine;
        boolean ready, opened, rendering;
        int page, count, token;
        final Runnable timeout = () -> fail(this, "موتور OCR پاسخ نداد. WebView اندروید را بررسی کن.");
        Job(boolean screen) { this.screen = screen; }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        screenshot = ScreenOcrTile.take(getIntent().getStringExtra(ScreenOcrTile.FRAME));
        build();
        Uri uri = getIntent().getData();
        if (Intent.ACTION_SEND.equals(getIntent().getAction())) uri = getIntent().getParcelableExtra(Intent.EXTRA_STREAM);
        if (screenshot != null) {
            title = "متن صفحه";
            screenRead(new Rect(0, 0, screenshot.getWidth(), screenshot.getHeight()));
        } else if (uri != null && "content".equals(uri.getScheme())) {
            open(uri);
        } else if (Build.VERSION.SDK_INT >= 31 && getIntent().getBooleanExtra("screenGuide", false)) {
            root.post(this::screenHelp);
        }
    }

    private void build() {
        ui = new Ui(this);
        root = ui.column();
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        root.setBackgroundColor(ui.paper);
        root.setPadding(ui.dp(18), ui.dp(10), ui.dp(18), ui.dp(9));
        root.setFocusableInTouchMode(true);
        root.requestFocus();
        LinearLayout header = ui.row();
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        header.addView(ui.button("بازگشت", false, this::finish));
        TextView name = ui.label(screenshot == null ? "خواندن عکس و PDF" : "متن روی صفحه", 23, ui.ink, true);
        LinearLayout.LayoutParams heading = new LinearLayout.LayoutParams(0, -2, 1);
        heading.setMarginStart(ui.dp(12));
        header.addView(name, heading);
        root.addView(header);
        ui.gap(root, 8);
        if (screenshot == null) {
            LinearLayout sources = ui.row();
            ui.cell(sources, ui.button("انتخاب عکس یا PDF", true, this::pick));
            if (Build.VERSION.SDK_INT >= 31) {
                ui.cell(sources, ui.button("میان‌بر متن صفحه", false, this::screenHelp));
            }
            root.addView(sources);
        } else {
            region = new ScreenRegion(screenshot);
            root.addView(region, new LinearLayout.LayoutParams(-1, ui.dp(220)));
            crop = ui.button("خواندن محدودهٔ انتخابی", false, () -> screenRead(region.bounds()));
            crop.setEnabled(false);
            root.addView(crop);
        }
        ui.gap(root, 8);
        status = ui.label(screenshot == null ? "عکس یا PDF را برای خواندن آفلاین انتخاب کن."
                : "برای انتخاب بخشی از صفحه، روی تصویر بکش.", 14, ui.muted, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(status);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setVisibility(View.GONE);
        root.addView(progress, new LinearLayout.LayoutParams(-1, ui.dp(8)));
        stop = ui.button("توقف خواندن", false, () -> finishJob("خواندن متوقف شد."));
        stop.setVisibility(View.GONE);
        root.addView(stop);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        result = ui.field("", "متن استخراج‌شده اینجا نمایش داده می‌شود.", true);
        result.setTextSize(18);
        result.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        result.setLineSpacing(ui.dp(6), 1.08f);
        scroll.addView(result, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout actions = ui.row();
        copy = ui.button("کپی متن", true, () -> {
            getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("نگارش", result.getText()));
            toast("متن کپی شد.");
        });
        save = ui.button("ذخیرهٔ متن", false, this::save);
        translate = ui.button("ترجمه", false, () ->
                TranslationSheet.show(this, result.getText(), null, title));
        copy.setEnabled(false);
        save.setEnabled(false);
        translate.setEnabled(false);
        result.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                translate.setEnabled(current == null && value.length() > 0);
            }
            @Override public void afterTextChanged(android.text.Editable value) {}
        });
        ui.cell(actions, copy);
        ui.cell(actions, translate);
        ui.cell(actions, save);
        root.addView(actions);
        ui.systemBars(this, root);
        setContentView(root);
    }

    private void pick() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "application/pdf"});
        try { startActivityForResult(intent, OPEN); }
        catch (RuntimeException error) { toast("فایل‌خوان اندروید در دسترس نیست."); }
    }

    @Override protected void onActivityResult(int request, int code, Intent data) {
        super.onActivityResult(request, code, data);
        if (request == OPEN && code == RESULT_OK && data != null && data.getData() != null
                && "content".equals(data.getData().getScheme())) open(data.getData());
    }

    private void open(Uri uri) {
        start(false, cancellation -> OcrDocuments.open(this, uri, cancellation));
        Job job = current;
        if (job == null) return;
        io.execute(() -> {
            String label = "متن تصویر یا PDF";
            try (android.database.Cursor row = getContentResolver().query(uri,
                    new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (row != null && row.moveToFirst() && row.getString(0) != null) label = row.getString(0);
            } catch (RuntimeException ignored) {}
            final String value = label;
            main.post(() -> { if (current == job) title = value; });
        });
    }

    private void screenRead(Rect bounds) {
        Bitmap frame = screenshot;
        start(true, cancellation -> new OcrDocuments.Pages() {
            @Override public int count() { return 1; }
            @Override public Bitmap render(int index) { return OcrDocuments.crop(frame, bounds); }
        });
    }

    private interface OpenPages {
        OcrDocuments.Pages open(AtomicBoolean cancelled) throws IOException;
    }

    private void start(boolean screen, OpenPages source) {
        finishJob(null);
        Job job = new Job(screen);
        current = job;
        result.setText("");
        result.setEnabled(false);
        copy.setEnabled(false);
        save.setEnabled(false);
        translate.setEnabled(false);
        status.setText("در حال آماده‌سازی OCR آفلاین…");
        progress.setIndeterminate(true);
        progress.setVisibility(View.VISIBLE);
        stop.setVisibility(View.VISIBLE);
        try {
            job.engine = new OcrEngine(this, new OcrEngine.Listener() {
                @Override public void ready() {
                    if (current != job) return;
                    job.ready = true;
                    next(job);
                }
                @Override public void result(int token, String text) {
                    if (current != job || job.token != token) return;
                    if (!text.isEmpty()) {
                        if (job.text.length() > 0) job.text.append("\n\n");
                        job.text.append(text);
                    }
                    job.rendering = false;
                    job.page++;
                    next(job);
                }
                @Override public void error() {
                    fail(job, "اجرای OCR ممکن نبود. WebView اندروید را به‌روز کن و دوباره تلاش کن.");
                }
            });
            root.addView(job.engine.view(), new LinearLayout.LayoutParams(1, 1));
            job.engine.start();
        } catch (RuntimeException error) {
            fail(job, "WebView برای اجرای OCR در دسترس نیست.");
            return;
        }
        main.postDelayed(job.timeout, 120000);
        io.execute(() -> {
            try {
                if (job.cancelled.get()) return;
                job.pages = source.open(job.cancelled);
                int count = job.pages.count();
                main.post(() -> {
                    if (current != job) return;
                    job.count = count;
                    job.opened = true;
                    next(job);
                });
            } catch (IOException | RuntimeException error) {
                android.util.Log.w("NegareshOCR", "Cannot open document", error);
                main.post(() -> fail(job, error instanceof SecurityException
                        ? "فایل رمزگذاری شده است یا اجازهٔ خواندنش داده نشد." : "باز کردن عکس یا PDF ممکن نبود."));
            }
        });
    }

    private void next(Job job) {
        if (!job.opened || !job.ready || job.rendering) return;
        main.removeCallbacks(job.timeout);
        if (job.page >= job.count) {
            finishJob(job.text.length() == 0 ? "متنی در این محدوده پیدا نشد." : "خواندن متن کامل شد.");
            return;
        }
        job.rendering = true;
        int index = job.page;
        int token = ++sequence;
        job.token = token;
        progress.setIndeterminate(false);
        progress.setMax(job.count);
        progress.setProgress(index);
        status.setText(job.count == 1 ? "در حال خواندن متن…" : "در حال خواندن صفحهٔ "
                + (index + 1) + " از " + job.count + "…");
        if (job.text.length() > 0) result.setText(job.text.toString());
        main.postDelayed(job.timeout, 120000);
        io.execute(() -> {
            if (job.cancelled.get()) return;
            Bitmap frame = null;
            try {
                frame = job.pages.render(index);
                byte[] bytes;
                if (job.screen) {
                    // Screen content is transient and never written to the page cache.
                    ByteArrayOutputStream output = new ByteArrayOutputStream();
                    encode(frame, output);
                    bytes = output.toByteArray();
                } else {
                    if (job.frame != null) job.frame.delete();
                    job.frame = File.createTempFile("ocr-page-", ".png", getCacheDir());
                    try (FileOutputStream output = new FileOutputStream(job.frame)) {
                        encode(frame, output);
                    }
                    bytes = null;
                }
                File rendered = job.frame;
                main.post(() -> {
                    if (current == job) job.engine.recognize(rendered, bytes, token, job.screen);
                });
            } catch (IOException | RuntimeException | OutOfMemoryError error) {
                android.util.Log.w("NegareshOCR", "Cannot render page", error);
                main.post(() -> fail(job, "خواندن تصویر این صفحه ممکن نبود."));
            } finally {
                if (frame != null) frame.recycle();
            }
        });
    }

    private static void encode(Bitmap frame, java.io.OutputStream output) throws IOException {
        if (!frame.compress(Bitmap.CompressFormat.PNG, 100, output)) throw new IOException("PNG encoding failed");
    }

    private void fail(Job job, String message) {
        if (current == job) finishJob(message);
    }

    private void finishJob(String message) {
        Job job = current;
        if (job == null) return;
        current = null;
        job.cancelled.set(true);
        main.removeCallbacks(job.timeout);
        if (job.engine != null) job.engine.close();
        io.execute(() -> {
            try { if (job.pages != null) job.pages.close(); }
            finally { if (job.frame != null) job.frame.delete(); }
        });
        if (message == null) return;
        result.setText(job.text.toString());
        result.setEnabled(true);
        copy.setEnabled(job.text.length() > 0);
        save.setEnabled(job.text.length() > 0);
        progress.setVisibility(View.GONE);
        stop.setVisibility(View.GONE);
        status.setText(message + (region == null ? "" : " برای خواندن بخشی از صفحه روی تصویر بکش."));
    }

    private void save() {
        String text = result.getText().toString().trim();
        if (text.isEmpty()) return;
        try {
            Projects projects = new Projects(this);
            Projects.Entry entry = new Projects.Entry(java.util.UUID.randomUUID().toString(), title);
            entry.document = text;
            entry.state = "done";
            entry.keep = false;
            projects.save(entry);
            startActivity(new Intent(this, StudioActivity.class).putExtra(ConversionService.EXTRA_PROJECT, entry.id)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            finish();
        } catch (IOException error) {
            toast("ذخیرهٔ متن انجام نشد.");
        }
    }

    private void screenHelp() {
        android.app.AlertDialog.Builder guide = new android.app.AlertDialog.Builder(this)
                .setTitle("استخراج متن صفحه")
                .setMessage("از تنظیمات سریع اندروید، کاشی «متن صفحه» را بزن. نگارش همان لحظه از صفحه عکس می‌گیرد و متن را روی دستگاه استخراج می‌کند. پس از باز شدن نتیجه می‌توانی محدوده را هم انتخاب کنی.")
                .setNegativeButton("بستن", null);
        if (!DictationSetup.accessibility(this)) guide.setNeutralButton("فعال‌سازی دسترسی‌پذیری", (dialog, which) ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        if (Build.VERSION.SDK_INT >= 33) {
            guide.setPositiveButton("افزودن کاشی", (dialog, which) -> {
                try {
                    StatusBarManager manager = getSystemService(StatusBarManager.class);
                    manager.requestAddTileService(new ComponentName(this, ScreenOcrTile.class), "متن صفحه",
                            Icon.createWithResource(this, R.drawable.ic_screen_ocr), getMainExecutor(), result -> {});
                } catch (RuntimeException error) {
                    toast("کاشی را از بخش ویرایش تنظیمات سریع اضافه کن.");
                }
            });
        } else {
            guide.setPositiveButton("باشه", null);
            guide.setMessage("در بخش ویرایش تنظیمات سریع اندروید، کاشی «متن صفحه» را اضافه کن. وقتی صفحهٔ موردنظر باز است، کاشی را بزن تا نگارش متن آن را استخراج کند.");
        }
        guide.show();
    }

    private void toast(String text) { Toast.makeText(this, text, Toast.LENGTH_SHORT).show(); }

    @Override protected void onDestroy() {
        TranslationSheet.dismiss(this);
        finishJob(null);
        io.shutdown();
        super.onDestroy();
    }

    private final class ScreenRegion extends View {
        private final Bitmap bitmap;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final RectF image = new RectF(), selection = new RectF();
        private float fromX, fromY;

        ScreenRegion(Bitmap bitmap) {
            super(OcrActivity.this);
            this.bitmap = bitmap;
            setContentDescription("تصویر صفحه، برای انتخاب محدوده روی تصویر بکش");
        }

        @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
            float scale = Math.min((float) w / bitmap.getWidth(), (float) h / bitmap.getHeight());
            float width = bitmap.getWidth() * scale, height = bitmap.getHeight() * scale;
            image.set((w - width) / 2, (h - height) / 2, (w + width) / 2, (h + height) / 2);
            selection.setEmpty();
            if (crop != null) crop.setEnabled(false);
        }

        @Override protected void onDraw(Canvas canvas) {
            paint.setStyle(Paint.Style.FILL);
            canvas.drawBitmap(bitmap, null, image, paint);
            if (!selection.isEmpty()) {
                paint.setColor(0x5511655d);
                canvas.drawRect(selection, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(ui.dp(2));
                paint.setColor(0xff44e8ba);
                canvas.drawRect(selection, paint);
            }
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            float x = Math.max(image.left, Math.min(event.getX(), image.right));
            float y = Math.max(image.top, Math.min(event.getY(), image.bottom));
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    fromX = x;
                    fromY = y;
                    return true;
                case MotionEvent.ACTION_MOVE:
                case MotionEvent.ACTION_UP:
                    selection.set(Math.min(fromX, x), Math.min(fromY, y), Math.max(fromX, x), Math.max(fromY, y));
                    crop.setEnabled(selection.width() > ui.dp(6) && selection.height() > ui.dp(6));
                    invalidate();
                    if (event.getActionMasked() == MotionEvent.ACTION_UP) performClick();
                    return true;
                default: return super.onTouchEvent(event);
            }
        }

        @Override public boolean performClick() { return super.performClick(); }

        Rect bounds() {
            return new Rect(
                    Math.round((selection.left - image.left) * bitmap.getWidth() / image.width()),
                    Math.round((selection.top - image.top) * bitmap.getHeight() / image.height()),
                    Math.round((selection.right - image.left) * bitmap.getWidth() / image.width()),
                    Math.round((selection.bottom - image.top) * bitmap.getHeight() / image.height()));
        }
    }
}
