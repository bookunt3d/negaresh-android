package app.negaresh;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import java.io.IOException;
import com.google.mlkit.nl.translate.Translator;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class DictationCapture extends Service {
    static final String TICKET = "ticket";
    private static final String STOP = "app.negaresh.STOP_DICTATION";
    private static final String CHANNEL = "floating_dictation";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService translationWorker = Executors.newSingleThreadExecutor();
    private DictationService owner;
    private DictationService.Session running;

    static Intent request(Context context, int ticket) {
        return new Intent(context, DictationCapture.class).putExtra(TICKET, ticket);
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (STOP.equals(intent.getAction())) {
            if (owner != null && running != null && intent.getIntExtra(TICKET, -1) == running.id) owner.stop();
            return START_NOT_STICKY;
        }
        int ticket = intent.getIntExtra(TICKET, -1);
        DictationService overlay = DictationService.active();
        if (running != null) {
            if (overlay != null && running.id != ticket) overlay.failed(ticket);
            return START_NOT_STICKY;
        }
        DictationService.Session request = overlay == null ? null : overlay.session(ticket);
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(27, notification(ticket), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            } else startForeground(27, notification(ticket));
        } catch (RuntimeException error) {
            if (overlay != null) overlay.failed(ticket);
            DictationStartActivity.captureStarted(ticket);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (request == null) {
            DictationStartActivity.captureStarted(ticket);
            stopSelf();
            return START_NOT_STICKY;
        }
        owner = overlay;
        running = request;
        DictationStartActivity.captureStarted(ticket);
        awaitEditor(SystemClock.uptimeMillis() + 2800);
        return START_NOT_STICKY;
    }

    private void awaitEditor(long deadline) {
        DictationService.Session request = running;
        if (request.cancelled.get()) {
            stopSelf();
        } else if (owner.acceptCapture(request.id)) {
            worker.execute(() -> recognize(request));
        } else if (SystemClock.uptimeMillis() < deadline) {
            main.postDelayed(() -> awaitEditor(deadline), 120);
        } else {
            owner.failed(request.id);
            stopSelf();
        }
    }

    private void recognize(DictationService.Session session) {
        if (session.translation != null) {
            recognizeTranslated(session);
            return;
        }
        try {
            record(session, "auto", words -> main.post(() -> owner.append(session.id, words)), true);
            main.post(() -> { owner.complete(session.id); stopSelf(); });
        } catch (IOException | RuntimeException | LinkageError error) {
            main.post(() -> { owner.failed(session.id); stopSelf(); });
        }
    }

    private void recognizeTranslated(DictationService.Session session) {
        Translator translator = null;
        boolean handedOff = false;
        AtomicBoolean finished = new AtomicBoolean();
        ArrayBlockingQueue<String> phrases = new ArrayBlockingQueue<>(64);
        try {
            FloatingTranslation pair = session.translation;
            translator = TranslationModels.client(pair.source, pair.target);
            TranslationModels.await(translator.downloadModelIfNeeded(TranslationModels.conditions(this)), session.cancelled);
            if (session.cancelled.get()) { main.post(this::stopSelf); return; }
            Translator ready = translator;
            translationWorker.execute(() -> deliverTranslations(session, ready, phrases, finished));
            handedOff = true;
            session.preparing = false;
            main.post(() -> owner.translationReady(session.id));
            record(session, pair.speech, words -> {
                if (!session.cancelled.get() && !phrases.offer(words)) {
                    throw new IllegalStateException("Translation queue is full");
                }
            }, false);
        } catch (Exception | LinkageError error) {
            main.post(() -> { owner.translationFailed(session.id); stopSelf(); });
        } finally {
            finished.set(true);
            if (!handedOff && translator != null) translator.close();
        }
    }

    private void deliverTranslations(DictationService.Session session, Translator translator,
                                     ArrayBlockingQueue<String> phrases, AtomicBoolean finished) {
        try (Translator client = translator) {
            while (!session.cancelled.get() && (!finished.get() || !phrases.isEmpty())) {
                String phrase = phrases.poll(150, TimeUnit.MILLISECONDS);
                if (phrase == null || phrase.trim().isEmpty()) continue;
                String text = TranslationModels.await(client.translate(phrase.trim()), session.cancelled);
                if (!text.trim().isEmpty()) main.post(() -> owner.append(session.id, text));
            }
            main.post(() -> { owner.complete(session.id); stopSelf(); });
        } catch (Exception | LinkageError error) {
            main.post(() -> { owner.translationFailed(session.id); stopSelf(); });
        }
    }

    private void record(DictationService.Session session, String speech,
                        java.util.function.Consumer<String> commit, boolean preview) throws IOException {
        new Transcriber(this).transcribeMicrophone(true, speech, session.end, session.cancelled, new Transcriber.Events() {
            @Override public void phase(String text) {}
            @Override public void progress(double seconds, double duration) {}
            @Override public void append(String words) { commit.accept(words); }
            @Override public void partial(String words) {
                if (preview) main.post(() -> owner.partial(session.id, words));
            }
            @Override public void recordingFinished() {}
        });
    }

    private Notification notification(int ticket) {
        Notification.Builder notice;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(CHANNEL, "تایپ صوتی", NotificationManager.IMPORTANCE_LOW);
            getSystemService(NotificationManager.class).createNotificationChannel(channel);
            notice = new Notification.Builder(this, CHANNEL);
        } else notice = new Notification.Builder(this);
        PendingIntent stop = PendingIntent.getService(this, ticket,
                request(this, ticket).setAction(STOP), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return notice.setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("تایپ صوتی نگارش").setContentText("میکروفون برای تایپ صوتی فعال است.")
                .setOngoing(true).addAction(new Notification.Action.Builder(null, "پایان ضبط", stop).build()).build();
    }

    @Override public void onDestroy() {
        if (running != null) {
            if (owner.session(running.id) != null) owner.failed(running.id);
            running.cancelled.set(true);
            running.end.set(true);
        }
        main.removeCallbacksAndMessages(null);
        worker.shutdownNow();
        translationWorker.shutdown();
        super.onDestroy();
    }
}
