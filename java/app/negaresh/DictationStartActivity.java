package app.negaresh;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowManager;
import java.lang.ref.WeakReference;

public final class DictationStartActivity extends Activity {
    private static WeakReference<DictationStartActivity> visible = new WeakReference<>(null);
    private final Handler main = new Handler(Looper.getMainLooper());
    private int ticket;
    private boolean requested;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ticket = getIntent().getIntExtra(DictationCapture.TICKET, -1);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        getWindow().setTitle("شروع تایپ صوتی");
        main.postDelayed(this::close, 3200);
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused || requested || isFinishing()) return;
        DictationService overlay = DictationService.active();
        if (overlay == null || overlay.session(ticket) == null) {
            close();
            return;
        }
        requested = true;
        visible = new WeakReference<>(this);
        try {
            startForegroundService(DictationCapture.request(this, ticket));
        } catch (RuntimeException error) {
            overlay.failed(ticket);
            close();
        }
    }

    static void captureStarted(int ticket) {
        DictationStartActivity activity = visible.get();
        if (activity != null && activity.ticket == ticket) activity.close();
    }

    private void close() {
        if (isFinishing()) return;
        finish();
        overridePendingTransition(0, 0);
    }

    @Override protected void onDestroy() {
        if (visible.get() == this) visible.clear();
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
