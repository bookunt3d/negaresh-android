package app.negaresh;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.effect.OverlayEffect;
import androidx.media3.transformer.Composition;
import androidx.media3.transformer.EditedMediaItem;
import androidx.media3.transformer.Effects;
import androidx.media3.transformer.ExportException;
import androidx.media3.transformer.ExportResult;
import androidx.media3.transformer.ProgressHolder;
import androidx.media3.transformer.Transformer;
import com.google.mlkit.nl.translate.Translator;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

@androidx.annotation.OptIn(markerClass = UnstableApi.class)
public final class VideoSubtitleService extends Service {
    static final String UPDATE = "app.negaresh.VIDEO_SUBTITLE_UPDATE";
    static final String STOP = "app.negaresh.VIDEO_SUBTITLE_STOP";
    static final String OPEN_TAB = "app.negaresh.VIDEO_SUBTITLE_TAB";
    static final String SOURCE = "sourceLanguage", TARGET = "targetLanguage", TITLE = "videoTitle";
    private static final String CHANNEL = "video_subtitles";
    private static final int NOTICE = 42;
    private static final String LABEL = "subtitleVideoName";

    static final class State {
        final boolean busy;
        final String message;
        final int progress;
        State(boolean busy, String message, int progress) {
            this.busy = busy;
            this.message = message;
            this.progress = progress;
        }
    }

    private static volatile State state = new State(false, "", -1);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Job running;
    private Transformer transformer;
    private final Runnable renderProgress = this::updateRenderProgress;

    private static final class Job {
        final Uri uri;
        final String source, target, title;
        final AtomicBoolean cancelled = new AtomicBoolean();
        File input, output;
        Job(Intent intent) {
            uri = intent.getData();
            source = intent.getStringExtra(SOURCE);
            target = intent.getStringExtra(TARGET);
            title = intent.getStringExtra(TITLE);
        }
    }

    static State state() { return state; }
    static File output(Context context) { return new File(context.getCacheDir(), "negaresh-subtitled.mp4"); }
    static String name(Context context) {
        return DictationSetup.preferences(context).getString(LABEL, "ویدیوی زیرنویس‌شده");
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) {
            if (running == null) stopSelf();
            else cancel();
            return START_NOT_STICKY;
        }
        if (running != null) return START_NOT_STICKY;
        try {
            Notification starting = notice("در حال آماده‌سازی ویدیو…", -1);
            if (Build.VERSION.SDK_INT >= 35) {
                startForeground(NOTICE, starting, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING);
            } else if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTICE, starting, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else startForeground(NOTICE, starting);
        } catch (RuntimeException error) {
            publish(false, "آغاز پردازش ویدیو ممکن نبود.", -1);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent == null || intent.getData() == null || intent.getStringExtra(SOURCE) == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        Job job = new Job(intent);
        running = job;
        publish(true, "در حال خواندن ویدیو…", -1);
        worker.execute(() -> prepare(job));
        return START_NOT_STICKY;
    }

    private void prepare(Job job) {
        try {
            job.input = File.createTempFile("video-source-", ".video", getCacheDir());
            try (InputStream source = getContentResolver().openInputStream(job.uri);
                 FileOutputStream destination = new FileOutputStream(job.input)) {
                if (source == null) throw new IOException("Missing video");
                byte[] buffer = new byte[128 * 1024];
                int size;
                while (!job.cancelled.get() && (size = source.read(buffer)) != -1) destination.write(buffer, 0, size);
            }
            if (job.cancelled.get()) { stopped(job); return; }
            android.media.MediaExtractor tracks = new android.media.MediaExtractor();
            boolean hasVideo = false;
            try {
                tracks.setDataSource(job.input.getAbsolutePath());
                for (int i = 0; i < tracks.getTrackCount(); i++) {
                    String mime = tracks.getTrackFormat(i).getString(android.media.MediaFormat.KEY_MIME);
                    hasVideo |= mime != null && mime.startsWith("video/");
                }
            } finally { tracks.release(); }
            if (!hasVideo) {
                main.post(() -> finish(job, "فایل انتخاب‌شده تصویر ویدیویی ندارد."));
                return;
            }

            List<Projects.Segment> captions = new ArrayList<>();
            String glossary = DictationSetup.preferences(this).getString("glossary", "");
            boolean converted = new Transcriber(this).transcribeFile(job.input, job.source, glossary, 0, 0, 0,
                    job.cancelled, new Transcriber.Events() {
                        private int previous = -1;
                        @Override public void phase(String message) { update(job, message, -1); }
                        @Override public void progress(double seconds, double duration) {
                            if (duration <= 0) return;
                            int value = (int) Math.min(100, seconds / duration * 100);
                            if (value != previous) {
                                previous = value;
                                update(job, "در حال ساخت زیرنویس از گفتار…", value);
                            }
                        }
                        @Override public void append(String words) {}
                        @Override public void partial(String words) {}
                        @Override public void recordingFinished() {}
                        @Override public void segment(String text, double start, double end) {
                            if (!text.trim().isEmpty() && end > start) captions.add(new Projects.Segment(text, start, end, ""));
                        }
                    });
            if (job.cancelled.get()) { stopped(job); return; }
            if (!converted) throw new IOException("Speech recognition unavailable");
            if (captions.isEmpty()) {
                main.post(() -> finish(job, "گفتاری برای زیرنویس پیدا نشد."));
                return;
            }
            captions.sort(Comparator.comparingDouble(segment -> segment.start));
            if (job.target != null && !job.source.equals(job.target)) {
                try { translate(job, captions); }
                catch (Exception error) {
                    if (job.cancelled.get()) { stopped(job); return; }
                    android.util.Log.w("NegareshVideo", "Subtitle translation failed", error);
                    main.post(() -> finish(job, "ترجمه انجام نشد. مدل‌های زبان و اینترنتِ دانلود اولیه را بررسی کن."));
                    return;
                }
            }
            if (job.cancelled.get()) { stopped(job); return; }
            main.post(() -> startRender(job, captions));
        } catch (IOException | RuntimeException | LinkageError error) {
            android.util.Log.w("NegareshVideo", "Subtitle preparation failed", error);
            if (job.cancelled.get()) stopped(job);
            else main.post(() -> finish(job, "خواندن ویدیو یا صدای آن ممکن نبود. فرمت فایل و فضای خالی را بررسی کن."));
        }
    }

    private void translate(Job job, List<Projects.Segment> captions) throws Exception {
        update(job, "در حال آماده‌سازی مدل ترجمه. دانلود اولیه به اینترنت نیاز دارد.", -1);
        try (Translator translator = TranslationModels.client(TranslationModels.language(job.source), job.target)) {
            TranslationModels.await(translator.downloadModelIfNeeded(TranslationModels.conditions(this)), job.cancelled);
            int previous = -1;
            for (int i = 0; i < captions.size(); i++) {
                Projects.Segment caption = captions.get(i);
                String translated = TranslationModels.await(translator.translate(caption.text), job.cancelled).trim();
                if (translated.isEmpty()) throw new IOException("Empty translation");
                caption.text = translated;
                int value = 100 * (i + 1) / captions.size();
                if (previous != value) {
                    update(job, "در حال ترجمهٔ زیرنویس…", value);
                    previous = value;
                }
            }
        }
    }

    private void startRender(Job job, List<Projects.Segment> captions) {
        if (running != job) { removeTemps(job); return; }
        if (job.cancelled.get()) { finish(job, "ساخت ویدیو متوقف شد."); return; }
        try {
            job.output = File.createTempFile("video-caption-", ".mp4", getCacheDir());
            // Transformer wants a new output path.
            if (!job.output.delete()) throw new IOException("Cannot prepare output");
            VideoCaptionOverlay overlay = new VideoCaptionOverlay(this, captions);
            OverlayEffect effect = new OverlayEffect(Collections.singletonList(overlay));
            EditedMediaItem video = new EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(job.input)))
                    .setEffects(new Effects(Collections.emptyList(), Collections.singletonList(effect))).build();
            transformer = new Transformer.Builder(this)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .addListener(new Transformer.Listener() {
                        @Override public void onCompleted(Composition composition, ExportResult result) {
                            if (running != job) return;
                            transformer = null;
                            if (job.cancelled.get()) {
                                finish(job, "ساخت ویدیو متوقف شد.");
                            } else if (job.output.length() == 0 || !job.output.renameTo(output(VideoSubtitleService.this))) {
                                finish(job, "ذخیرهٔ ویدیوی خروجی انجام نشد.");
                            } else {
                                DictationSetup.preferences(VideoSubtitleService.this).edit().putString(
                                        LABEL, job.title == null ? "ویدیوی زیرنویس‌شده" : job.title).apply();
                                finish(job, "ویدیوی زیرنویس‌شده آمادهٔ ذخیره است.");
                            }
                        }

                        @Override public void onError(Composition composition, ExportResult result, ExportException error) {
                            android.util.Log.w("NegareshVideo", "Video export failed", error);
                            if (running != job) return;
                            transformer = null;
                            finish(job, "ساخت MP4 ممکن نبود. کدک ویدیو، پشتیبانی دستگاه و فضای خالی را بررسی کن.");
                        }
                    }).build();
            transformer.start(video, job.output.getAbsolutePath());
            publish(true, "در حال چسباندن زیرنویس به تصویر…", 0);
            main.postDelayed(renderProgress, 600);
        } catch (IOException | RuntimeException error) {
            android.util.Log.w("NegareshVideo", "Unable to start export", error);
            if (transformer != null) transformer.cancel();
            transformer = null;
            finish(job, "آغاز ساخت MP4 ممکن نبود.");
        }
    }

    private void updateRenderProgress() {
        if (transformer == null) return;
        ProgressHolder holder = new ProgressHolder();
        int result = transformer.getProgress(holder);
        publish(true, "در حال چسباندن زیرنویس به تصویر…",
                result == Transformer.PROGRESS_STATE_AVAILABLE ? holder.progress : -1);
        main.postDelayed(renderProgress, 650);
    }

    private void cancel() {
        Job job = running;
        if (job == null || job.cancelled.getAndSet(true)) return;
        if (transformer != null) {
            transformer.cancel();
            transformer = null;
            finish(job, "ساخت ویدیو متوقف شد.");
        } else publish(true, "در حال توقف…", -1);
    }

    private void stopped(Job job) { main.post(() -> finish(job, "ساخت ویدیو متوقف شد.")); }

    private void update(Job job, String message, int progress) {
        main.post(() -> {
            if (job == running && !job.cancelled.get()) publish(true, message, progress);
        });
    }

    private void finish(Job job, String message) {
        if (running != job) { removeTemps(job); return; }
        main.removeCallbacks(renderProgress);
        running = null;
        removeTemps(job);
        publish(false, message, -1);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private static void removeTemps(Job job) {
        if (job.input != null) job.input.delete();
        if (job.output != null) job.output.delete();
    }

    private void publish(boolean busy, String message, int progress) {
        state = new State(busy, message, progress);
        if (busy) getSystemService(NotificationManager.class).notify(NOTICE, notice(message, progress));
        sendBroadcast(new Intent(UPDATE).setPackage(getPackageName()));
    }

    private Notification notice(String text, int progress) {
        Notification.Builder notice;
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel(CHANNEL, "ساخت زیرنویس ویدیو", NotificationManager.IMPORTANCE_LOW));
            notice = new Notification.Builder(this, CHANNEL);
        } else notice = new Notification.Builder(this);
        PendingIntent stop = PendingIntent.getService(this, 73, new Intent(this, VideoSubtitleService.class)
                .setAction(STOP), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent open = PendingIntent.getActivity(this, 74, new Intent(this, StudioActivity.class)
                .putExtra(OPEN_TAB, true).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return notice.setSmallIcon(R.drawable.ic_video_caption).setContentTitle("زیرنویس ویدیو")
                .setContentText(text).setOnlyAlertOnce(true).setOngoing(true).setContentIntent(open)
                .setProgress(100, Math.max(progress, 0), progress < 0)
                .addAction(new Notification.Action.Builder(null, "توقف", stop).build()).build();
    }

    @Override public void onDestroy() {
        main.removeCallbacks(renderProgress);
        if (running != null) {
            running.cancelled.set(true);
            if (transformer != null) {
                transformer.cancel();
                removeTemps(running);
            }
            running = null;
            publish(false, "ساخت ویدیو متوقف شد.", -1);
        }
        worker.shutdown();
        super.onDestroy();
    }
}
