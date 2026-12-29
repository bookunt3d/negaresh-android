package app.negaresh;

import android.app.*;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class ConversionService extends Service {
    static final String ACTION_UPDATE = "app.negaresh.PROJECT_UPDATE";
    static final String ACTION_STOP = "app.negaresh.STOP_PROJECT";
    static final String EXTRA_PROJECT = "project";
    static final String CHANNEL = "transcriptions";
    static final int NOTIFICATION = 201;
    private static final java.util.Set<String> SCHEDULED = java.util.concurrent.ConcurrentHashMap.newKeySet();
    static void reserve(String id) { SCHEDULED.add(id); }
    static void release(String id) { SCHEDULED.remove(id); }
    static boolean scheduled(String id) { return SCHEDULED.contains(id); }

    private final Map<String, AtomicBoolean> pending = new LinkedHashMap<>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) return START_NOT_STICKY;
        String id = intent.getStringExtra(EXTRA_PROJECT);
        if (id == null || !id.matches("[a-f0-9-]{36}")) return START_NOT_STICKY;
        if (ACTION_STOP.equals(intent.getAction())) {
            AtomicBoolean cancelled = pending.get(id);
            if (cancelled != null) {
                cancelled.set(true);
                update(id, "در حال توقف پردازش…", -1);
            }
            return START_NOT_STICKY;
        }
        if (pending.containsKey(id)) return START_NOT_STICKY;
        try {
            Notification notification = notification(id, "در صف تبدیل", 0, 0);
            if (Build.VERSION.SDK_INT >= 35) {
                startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING);
            } else if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIFICATION, notification);
            }
        } catch (RuntimeException error) {
            Log.w("Negaresh", "Unable to start foreground audio processing", error);
            release(id);
            markUnavailable(id, "اندروید اجازهٔ آغاز پردازش پس‌زمینه را نداد. از داخل برنامه دوباره تلاش کن.");
            if (pending.isEmpty()) stopSelf(startId);
            return START_NOT_STICKY;
        }
        AtomicBoolean cancelled = new AtomicBoolean();
        reserve(id);
        pending.put(id, cancelled);
        worker.execute(() -> {
            try { convert(id, cancelled); }
            finally {
                new android.os.Handler(getMainLooper()).post(() -> {
                    pending.remove(id);
                    release(id);
                    if (pending.isEmpty()) {
                        stopForeground(STOP_FOREGROUND_REMOVE);
                        stopSelf();
                    }
                });
            }
        });
        return START_NOT_STICKY;
    }

    private Notification notification(String id, String message, int progress, int maximum) {
        NotificationManager alerts = getSystemService(NotificationManager.class);
        Notification.Builder notification;
        if (Build.VERSION.SDK_INT >= 26) {
            alerts.createNotificationChannel(new NotificationChannel(CHANNEL, "تبدیل فایل‌های نگارش",
                    NotificationManager.IMPORTANCE_LOW));
            notification = new Notification.Builder(this, CHANNEL);
        } else {
            notification = new Notification.Builder(this);
        }
        Intent show = new Intent(this, StudioActivity.class).putExtra(EXTRA_PROJECT, id)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        Intent stop = new Intent(this, ConversionService.class).setAction(ACTION_STOP).putExtra(EXTRA_PROJECT, id);
        int request = id.hashCode();
        int pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        return notification.setSmallIcon(app.negaresh.R.drawable.ic_negaresh)
                .setContentTitle("نگارش").setContentText(message).setOngoing(true)
                .setOnlyAlertOnce(true).setProgress(maximum, progress, maximum == 0)
                .setContentIntent(PendingIntent.getActivity(this, request, show, pendingFlags))
                .addAction(new Notification.Action.Builder(null, "توقف",
                        PendingIntent.getService(this, request, stop, pendingFlags)).build()).build();
    }

    private void update(String id, String message, int percent) {
        try {
            getSystemService(NotificationManager.class).notify(NOTIFICATION,
                    notification(id, message, Math.max(0, percent), percent < 0 ? 0 : 100));
        } catch (RuntimeException error) {
            Log.w("Negaresh", "Unable to update conversion notification", error);
        }
    }

    private void markUnavailable(String id, String detail) {
        try {
            Projects projects = new Projects(this);
            Projects.Entry entry = projects.read(id);
            entry.state = "error";
            entry.detail = detail;
            entry.progress = -1;
            projects.save(entry);
        } catch (java.io.IOException error) {
            Log.w("Negaresh", "Unable to record conversion failure", error);
        }
        broadcast(id);
    }

    private void broadcast(String id) {
        sendBroadcast(new Intent(ACTION_UPDATE).setPackage(getPackageName()).putExtra(EXTRA_PROJECT, id));
    }

    private void convert(String id, AtomicBoolean cancelled) {
        Projects projects = new Projects(this);
        try {
            Projects.Entry entry = projects.read(id);
            if (cancelled.get()) {
                entry.state = "stopped";
                entry.detail = "";
                entry.progress = -1;
                projects.save(entry);
                return;
            }
            entry.state = "running";
            entry.detail = "در حال خواندن فایل…";
            entry.progress = -1;
            projects.save(entry);
            broadcast(id);
            update(id, "در حال خواندن «" + entry.title + "»", -1);
            projects.ingest(entry, cancelled);
            Transcriber transcriber = new Transcriber(this);
            final boolean[] first = {true};
            final long[] saved = {0};
            final int[] pass = {0};
            Transcriber.Events events = new Transcriber.Events() {
                @Override public void phase(String message) {
                    entry.detail = message;
                    entry.progress = -1;
                    checkpoint(true);
                    update(id, message, -1);
                }

                private void checkpoint(boolean immediate) {
                    long now = android.os.SystemClock.uptimeMillis();
                    if (!immediate && now - saved[0] <= 1500) return;
                    try {
                        projects.save(entry);
                        saved[0] = now;
                        broadcast(id);
                    } catch (java.io.IOException error) {
                        throw new IllegalStateException("Could not save transcript", error);
                    }
                }
                @Override public void progress(double seconds, double duration) {
                    if (duration <= 0) return;
                    int percent = (int) Math.min(99, seconds * (entry.stereo ? 50 : 100) / duration);
                    if (pass[0] == 2) percent += 50;
                    entry.detail = "در حال تبدیل گفتار…";
                    entry.progress = Math.min(99, percent);
                    checkpoint(false);
                    update(id, "در حال تبدیل «" + entry.title + "»", entry.progress);
                }
                @Override public void append(String words) {}
                @Override public void partial(String words) {}
                @Override public void recordingFinished() {}
                @Override public void segment(String words, double start, double end) {
                    if (words.isEmpty()) return;
                    boolean firstSegment = first[0];
                    if (firstSegment) {
                        first[0] = false;
                        entry.segments.clear();
                    }
                    String speaker = pass[0] == 0 ? "" : "گویندهٔ " + (pass[0] == 1 ? "۱" : "۲");
                    entry.segments.add(new Projects.Segment(words, start, end, speaker));
                    checkpoint(firstSegment);
                }
            };

            try {
                pass[0] = entry.stereo ? 1 : 0;
                transcriber.transcribeFile(projects.audio(id), entry.language, entry.glossary,
                        entry.trimStart, entry.trimEnd, pass[0], cancelled, events);
                if (entry.stereo && !cancelled.get()) {
                    pass[0] = 2;
                    transcriber.transcribeFile(projects.audio(id), entry.language, entry.glossary,
                            entry.trimStart, entry.trimEnd, pass[0], cancelled, events);
                }
                if (first[0] && !cancelled.get()) entry.segments.clear();
                entry.state = cancelled.get() ? "stopped" : "done";
                entry.detail = "";
                entry.progress = cancelled.get() ? -1 : 100;
            } catch (Exception | LinkageError error) {
                Log.w("Negaresh", "Project failed", error);
                entry.state = cancelled.get() ? "stopped" : "error";
                entry.detail = cancelled.get() ? "" : errorHint(error, entry.stereo);
                entry.progress = -1;
            }
            entry.segments.sort((a,b) -> Double.compare(a.start, b.start));
            if (!entry.keep && entry.state.equals("done")) {
                projects.audio(id).delete();
                entry.origin = "";
            }
            projects.save(entry);
        } catch (Exception error) {
            Log.w("Negaresh", "Unable to process project", error);
            try {
                Projects.Entry entry = projects.read(id);
                entry.state = cancelled.get() ? "stopped" : "error";
                entry.detail = cancelled.get() ? "" : errorHint(error, entry.stereo);
                entry.progress = -1;
                projects.save(entry);
            } catch (java.io.IOException ignored) { }
        } finally {
            broadcast(id);
        }
    }

    private static String errorHint(Throwable error, boolean stereo) {
        String message = String.valueOf(error.getMessage());
        if (error instanceof SecurityException || message.contains("Unable to read input")
                || message.contains("Audio is unavailable") || message.contains("Permission Denial")) {
            return "دسترسی به فایل از دست رفته است. فایل را دوباره از بخش «باز کردن فایل» انتخاب کن.";
        }
        if (stereo && (message.contains("Stereo") || message.contains("channel"))) {
            return "این فایل دو کانال قابل‌استفاده ندارد. گزینهٔ گوینده‌های چپ و راست را خاموش کن.";
        }
        if (message.contains("space") || message.contains("save") || message.contains("directory")) {
            return "ذخیره انجام نشد. فضای آزاد دستگاه را بررسی کن.";
        }
        return "خواندن یا تبدیل این فایل انجام نشد. فرمت، بازه و زبان پروژه را بررسی کن.";
    }

    @Override public void onTimeout(int startId, int foregroundServiceType) {
        for (AtomicBoolean job : pending.values()) job.set(true);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onDestroy() {
        for (AtomicBoolean job : pending.values()) job.set(true);
        worker.shutdown();
        super.onDestroy();
    }
}
