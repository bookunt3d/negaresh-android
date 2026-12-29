package app.negaresh;

import android.accessibilityservice.AccessibilityService;
import android.app.PendingIntent;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.view.Display;
import android.widget.Toast;

public final class ScreenOcrTile extends TileService {
    static final String FRAME = "app.negaresh.OCR_FRAME";
    private static Bitmap pending;
    private static String ticket;
    private static long takenAt;
    private boolean taking;

    @Override public void onStartListening() {
        super.onStartListening();
        Tile tile = getQsTile();
        if (tile != null) {
            tile.setState(Build.VERSION.SDK_INT >= 31 ? Tile.STATE_INACTIVE : Tile.STATE_UNAVAILABLE);
            tile.updateTile();
        }
    }

    @Override public void onClick() {
        super.onClick();
        if (Build.VERSION.SDK_INT < 31 || isLocked() || taking) return;
        DictationService service = DictationService.active();
        if (service == null) {
            Intent guide = new Intent(this, OcrActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra("screenGuide", true);
            if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(
                    this, 65, guide, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
            else startActivityAndCollapse(guide);
            return;
        }
        if (!service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)) {
            toast("پنل تنظیمات سریع بسته نشد. دوباره تلاش کن.");
            return;
        }
        taking = true;
        new Handler(Looper.getMainLooper()).postDelayed(() -> capture(service), 470);
    }

    private void capture(DictationService service) {
        try {
            service.takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(),
                    new AccessibilityService.TakeScreenshotCallback() {
                @Override public void onSuccess(AccessibilityService.ScreenshotResult result) {
                    taking = false;
                    Bitmap software = null;
                    try (android.hardware.HardwareBuffer buffer = result.getHardwareBuffer()) {
                        Bitmap hardware = Bitmap.wrapHardwareBuffer(buffer, result.getColorSpace());
                        if (hardware != null) {
                            try { software = hardware.copy(Bitmap.Config.ARGB_8888, false); }
                            finally { hardware.recycle(); }
                        }
                    } catch (RuntimeException | OutOfMemoryError error) {
                        android.util.Log.w("NegareshOCR", "Cannot read screen capture", error);
                    }
                    if (software == null || isLocked()) {
                        if (software != null) software.recycle();
                        toast("خواندن این صفحه ممکن نبود.");
                        return;
                    }
                    if (pending != null) pending.recycle();
                    pending = software;
                    ticket = java.util.UUID.randomUUID().toString();
                    String issued = ticket;
                    takenAt = SystemClock.uptimeMillis();
                    new Handler(Looper.getMainLooper()).postDelayed(() -> {
                        if (issued.equals(ticket)) discard();
                    }, 15000);
                    try {
                        service.startActivity(new Intent(service, OcrActivity.class)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(FRAME, issued));
                    } catch (RuntimeException error) {
                        discard();
                        toast("باز کردن صفحهٔ نتیجه ممکن نبود.");
                    }
                }
                @Override public void onFailure(int error) {
                    taking = false;
                    toast("اندروید اجازهٔ گرفتن تصویر این صفحه را نداد.");
                }
            });
        } catch (RuntimeException error) {
            taking = false;
            toast("دسترسی گرفتن تصویر صفحه در دسترس نیست.");
        }
    }

    static Bitmap take(String requested) {
        if (requested == null || !requested.equals(ticket)) return null;
        if (SystemClock.uptimeMillis() - takenAt > 15000) {
            discard();
            return null;
        }
        Bitmap frame = pending;
        pending = null;
        ticket = null;
        return frame;
    }

    private static void discard() {
        if (pending != null) pending.recycle();
        pending = null;
        ticket = null;
    }

    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
}
