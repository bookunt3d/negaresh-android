package app.negaresh;

import android.accessibilityservice.AccessibilityService;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.util.concurrent.atomic.AtomicBoolean;

public final class DictationService extends AccessibilityService {
    private static final int SET_TEXT = AccessibilityNodeInfo.ACTION_SET_TEXT;
    private static final int SET_SELECTION = AccessibilityNodeInfo.ACTION_SET_SELECTION;
    private static final long SESSION_LIMIT_MS = 5 * 60_000;
    private static DictationService connected;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable refresh = this::refresh;
    private final Runnable clearCopy = this::clearFallback;
    private final Runnable timeOut = this::stop;
    private final SharedPreferences.OnSharedPreferenceChangeListener preferencesChanged = (prefs, key) -> {
        if (DictationSetup.ENABLED.equals(key)) schedule();
    };
    private final int overlayType = Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            : WindowManager.LayoutParams.TYPE_PHONE;
    private Context overlayContext;
    private WindowManager windows;
    private WindowManager.LayoutParams layout;
    private LinearLayout overlay;
    private Ui ui;
    private FrameLayout button;
    private Symbol micIcon;
    private Symbol stopIcon;
    private TextView preview;
    private TextView copy;
    private boolean shown;
    private boolean refreshQueued;
    private boolean left;
    private int positionY;
    private int offsetY;
    private int serial;
    private Session session;
    private String fallback = "";

    static final class Session {
        final int id;
        final AccessibilityNodeInfo target;
        final AtomicBoolean end = new AtomicBoolean();
        final AtomicBoolean cancelled = new AtomicBoolean();
        final StringBuilder recognized = new StringBuilder();
        boolean launching = true;
        boolean manualPaste;
        boolean inserted;
        Session(int id, AccessibilityNodeInfo target) {
            this.id = id;
            this.target = target;
        }
    }

    static DictationService active() { return connected; }

    @Override protected void onServiceConnected() {
        connected = this;
        overlayContext = this;
        if (Build.VERSION.SDK_INT >= 30) {
            Display display = getSystemService(android.hardware.display.DisplayManager.class)
                    .getDisplay(Display.DEFAULT_DISPLAY);
            if (display != null) overlayContext = createDisplayContext(display).createWindowContext(overlayType, null);
        }
        windows = overlayContext.getSystemService(WindowManager.class);
        DictationSetup.preferences(this).registerOnSharedPreferenceChangeListener(preferencesChanged);
        schedule();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        schedule();
    }

    @Override public void onInterrupt() { cancel(false); }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        schedule();
    }

    private boolean enabled() {
        return DictationSetup.preferences(this).getBoolean(DictationSetup.ENABLED, false)
                && DictationSetup.microphone(this) && Settings.canDrawOverlays(this);
    }

    private void schedule() {
        if (!refreshQueued) {
            refreshQueued = true;
            main.postDelayed(refresh, 90);
        }
    }

    private void refresh() {
        refreshQueued = false;
        if (!enabled()) {
            cancel(false);
            clearFallback();
            hide();
            return;
        }
        if (session != null && session.launching) return;
        AccessibilityNodeInfo editor = focusedEditor();
        if (session != null && !session.target.equals(editor)) {
            cancel(true);
        }
        if (editor == null) {
            hide();
        } else {
            show();
        }
        release(editor);
        if (session != null && !refreshQueued) {
            refreshQueued = true;
            main.postDelayed(refresh, 350);
        }
    }

    private AccessibilityNodeInfo focusedEditor() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        AccessibilityNodeInfo node = inputFocus(root);
        if (node == null) {
            for (AccessibilityWindowInfo window : getWindows()) {
                if (window.getType() == AccessibilityWindowInfo.TYPE_APPLICATION
                        && (window.isActive() || window.isFocused())) {
                    node = inputFocus(window.getRoot());
                    if (node != null) break;
                }
            }
        }
        if (node == null) return null;
        if (!safeEditor(node)) {
            release(node);
            return null;
        }
        return node;
    }

    private static AccessibilityNodeInfo inputFocus(AccessibilityNodeInfo root) {
        if (root == null) return null;
        AccessibilityNodeInfo focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        release(root);
        return focused;
    }

    private static boolean safeEditor(AccessibilityNodeInfo node) {
        if (!node.isFocused() || !node.isEditable() || !node.isEnabled() || !node.isVisibleToUser()
                || node.isPassword() || node.getPackageName() == null
                || Build.VERSION.SDK_INT >= 34 && node.isAccessibilityDataSensitive()) return false;
        String owner = node.getPackageName().toString();
        if (owner.equals("android") || owner.equals("com.android.systemui")
                || owner.startsWith("com.android.settings") || owner.contains("permissioncontroller")) return false;
        int type = node.getInputType();
        int variation = type & InputType.TYPE_MASK_VARIATION;
        int category = type & InputType.TYPE_MASK_CLASS;
        if (category == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) return false;
        return category != InputType.TYPE_CLASS_TEXT || variation != InputType.TYPE_TEXT_VARIATION_PASSWORD
                && variation != InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                && variation != InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD;
    }

    private static boolean supportsInsertion(AccessibilityNodeInfo node) {
        return (node.getActions() & SET_TEXT) != 0 && (node.getActions() & SET_SELECTION) != 0
                && node.getTextSelectionStart() >= 0 && node.getTextSelectionEnd() >= 0;
    }

    private void show() {
        if (overlay == null) createOverlay();
        place();
        if (shown) return;
        try {
            windows.addView(overlay, layout);
            shown = true;
        } catch (WindowManager.BadTokenException | SecurityException error) {
            // An overlay permission change may race with the window request.
        }
    }

    private void hide() {
        if (!shown) return;
        shown = false;
        if (overlay.isAttachedToWindow()) windows.removeViewImmediate(overlay);
    }

    private void createOverlay() {
        ui = new Ui(overlayContext);
        overlay = ui.row();
        overlay.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        overlay.setGravity(Gravity.CENTER_VERTICAL);
        overlay.setBackground(ui.background(0xff11655d, 0, 28));
        overlay.setElevation(ui.dp(4));
        button = new FrameLayout(overlayContext);
        micIcon = new Symbol(overlayContext, Symbol.Shape.MIC, 0xffffffff);
        stopIcon = new Symbol(overlayContext, Symbol.Shape.STOP, 0xffffffff);
        FrameLayout.LayoutParams icon = new FrameLayout.LayoutParams(ui.dp(32), ui.dp(32), Gravity.CENTER);
        button.addView(micIcon, icon);
        button.addView(stopIcon, new FrameLayout.LayoutParams(icon));
        button.setOnClickListener(view -> {
            if (session == null) begin();
            else stop();
        });
        button.setOnTouchListener(new Drag());
        overlay.addView(button, new LinearLayout.LayoutParams(ui.dp(52), ui.dp(52)));
        preview = ui.label("", 13, 0xffffffff, false);
        preview.setMaxLines(2);
        preview.setEllipsize(android.text.TextUtils.TruncateAt.END);
        overlay.addView(preview, new LinearLayout.LayoutParams(ui.dp(158), -2));
        copy = ui.label("کپی", 14, 0xffffffff, true);
        copy.setGravity(Gravity.CENTER);
        copy.setMinWidth(ui.dp(58));
        copy.setMinHeight(ui.dp(48));
        copy.setOnClickListener(v -> {
            if (fallback.isEmpty()) return;
            getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("نگارش", fallback));
            clearFallback();
            toast("متن کپی شد.");
        });
        overlay.addView(copy);
        layout = new WindowManager.LayoutParams(-2, -2, overlayType, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT);
        layout.gravity = Gravity.TOP | Gravity.LEFT;
        layout.flags |= WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
        positionY = -1;
        updateBubble("");
    }

    private void updateBubble(String words) {
        if (overlay == null) return;
        boolean listening = session != null;
        button.setContentDescription(listening ? "پایان تایپ صوتی" : "شروع تایپ صوتی");
        micIcon.setVisibility(listening ? View.GONE : View.VISIBLE);
        stopIcon.setVisibility(listening ? View.VISIBLE : View.GONE);
        preview.setVisibility(listening ? View.VISIBLE : View.GONE);
        preview.setText(words.isEmpty() ? "در حال شنیدن" : words);
        copy.setVisibility(!listening && !fallback.isEmpty() ? View.VISIBLE : View.GONE);
        place();
    }

    private Rect usableScreen() {
        Rect bounds = new Rect();
        if (Build.VERSION.SDK_INT >= 30) {
            android.view.WindowMetrics metrics = windows.getCurrentWindowMetrics();
            bounds.set(metrics.getBounds());
            android.graphics.Insets insets = metrics.getWindowInsets().getInsetsIgnoringVisibility(
                    android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
            bounds.inset(insets.left, insets.top, insets.right, insets.bottom);
        } else {
            android.util.DisplayMetrics metrics = new android.util.DisplayMetrics();
            windows.getDefaultDisplay().getMetrics(metrics);
            bounds.set(0, 0, metrics.widthPixels, metrics.heightPixels);
        }
        for (AccessibilityWindowInfo window : getWindows()) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;
            Rect keyboard = new Rect();
            window.getBoundsInScreen(keyboard);
            if (keyboard.top > bounds.top && keyboard.top < bounds.bottom) bounds.bottom = keyboard.top;
        }
        return bounds;
    }

    private void place() {
        if (layout == null) return;
        Rect bounds = usableScreen();
        int inset = ui.dp(9);
        int width = ui.dp(session != null ? 210 : fallback.isEmpty() ? 52 : 110);
        int maxY = Math.max(bounds.top + inset, bounds.bottom - ui.dp(62));
        int y = Math.max(bounds.top + inset, Math.min(maxY, positionY < 0 ? maxY - ui.dp(65) : positionY));
        // Overlay gravity is relative to the Android window area. The top inset also keeps
        // the bubble clear of the status bar on devices that include it in that area.
        int x = left ? bounds.left + inset : Math.max(bounds.left + inset, bounds.right - width - inset);
        if (layout.x == x && layout.y == y) return;
        layout.x = x;
        layout.y = y;
        if (shown) {
            try { windows.updateViewLayout(overlay, layout); }
            catch (IllegalArgumentException | SecurityException error) { hide(); }
        }
    }

    private final class Drag implements View.OnTouchListener {
        private float startX, startY;
        private boolean moved;

        @Override public boolean onTouch(View view, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    startX = event.getRawX();
                    startY = event.getRawY();
                    offsetY = layout.y;
                    moved = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (Math.hypot(event.getRawX() - startX, event.getRawY() - startY)
                            > ViewConfiguration.get(DictationService.this).getScaledTouchSlop()) moved = true;
                    if (moved) {
                        Rect bounds = usableScreen();
                        left = event.getRawX() < bounds.exactCenterX();
                        positionY = offsetY + Math.round(event.getRawY() - startY);
                        place();
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (!moved) view.performClick();
                    return true;
                default:
                    return true;
            }
        }
    }

    private void begin() {
        if (!enabled()) return;
        AccessibilityNodeInfo focused = focusedEditor();
        if (focused == null) return;
        clearFallback();
        session = new Session(++serial, focused);
        session.manualPaste = !supportsInsertion(focused);
        updateBubble("در حال شروع…");
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startActivity(new Intent(this, DictationStartActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                        .putExtra(DictationCapture.TICKET, session.id));
            } else {
                Intent capture = DictationCapture.request(this, session.id);
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(capture);
                else startService(capture);
            }
            main.postDelayed(timeOut, SESSION_LIMIT_MS);
            final int id = session.id;
            main.postDelayed(() -> {
                if (session != null && session.id == id && session.launching) failed(id);
            }, 5000);
        } catch (RuntimeException error) {
            failed(session.id);
        }
    }

    Session session(int ticket) {
        return session != null && session.id == ticket && !session.cancelled.get() ? session : null;
    }

    boolean acceptCapture(int ticket) {
        Session pending = session(ticket);
        if (pending == null || pending.end.get() || !enabled()) return false;
        AccessibilityNodeInfo focused = focusedEditor();
        boolean same = pending.target.equals(focused);
        release(focused);
        if (same) {
            pending.launching = false;
            updateBubble(pending.manualPaste ? "متن برای کپی آماده می‌شود" : "");
            schedule();
        }
        return same;
    }

    void partial(int ticket, String words) {
        if (session(ticket) != null && !session.end.get()) {
            updateBubble(words.trim());
        }
    }

    void append(int ticket, String words) {
        Session current = session(ticket);
        if (current == null) return;
        current.recognized.append(words);
        if (current.manualPaste) return;
        AccessibilityNodeInfo field = focusedEditor();
        try {
            if (!current.target.equals(field)) {
                cancel(true);
                return;
            }
            if (!supportsInsertion(field)) {
                current.manualPaste = true;
                return;
            }
            CharSequence old = field.getText();
            String before = old == null || Build.VERSION.SDK_INT >= 26 && field.isShowingHintText()
                    ? "" : old.toString();
            int start = Math.min(field.getTextSelectionStart(), field.getTextSelectionEnd());
            int end = Math.max(field.getTextSelectionStart(), field.getTextSelectionEnd());
            if (end > before.length()) {
                current.manualPaste = true;
                return;
            }
            String chunk = insertion(before, start, end, words);
            if (chunk.isEmpty()) return;
            String text = before.substring(0, start) + chunk + before.substring(end);
            Bundle replacement = new Bundle();
            replacement.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
            if (field.getMaxTextLength() >= 0 && text.length() > field.getMaxTextLength()
                    || !field.performAction(SET_TEXT, replacement)) {
                current.manualPaste = true;
                return;
            }
            current.inserted = true;
            int cursor = start + chunk.length();
            Bundle selection = new Bundle();
            selection.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor);
            selection.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor);
            if (!field.performAction(SET_SELECTION, selection)) {
                current.manualPaste = true;
                stop();
            }
        } finally {
            release(field);
        }
    }

    static String insertion(String before, int start, int end, String words) {
        String core = words.trim();
        if (core.isEmpty()) return "";
        boolean wordAtStart = Character.isLetterOrDigit(core.codePointAt(0));
        boolean wordAtEnd = Character.isLetterOrDigit(core.codePointBefore(core.length()));
        String prefix = start > 0 && wordAtStart && Character.isLetterOrDigit(before.codePointBefore(start)) ? " " : "";
        String suffix = end < before.length() && wordAtEnd && Character.isLetterOrDigit(before.codePointAt(end)) ? " " : "";
        return prefix + core + suffix;
    }

    void stop() {
        if (session == null) return;
        if (session.launching) {
            cancel(false);
        } else {
            session.end.set(true);
            updateBubble("در حال آماده‌کردن متن…");
        }
    }

    void complete(int ticket) {
        Session current = session(ticket);
        if (current == null) return;
        if (current.manualPaste) remember(current);
        if (current.recognized.length() == 0) toast("گفتاری پیدا نشد.");
        close(current);
    }

    void failed(int ticket) {
        if (session(ticket) == null) return;
        cancel(true);
        toast("ضبط شروع نشد یا قطع شد. کادر متن و مجوز میکروفون را بررسی کن.");
    }

    private void cancel(boolean keepText) {
        if (session == null) return;
        Session current = session;
        if (keepText && (!current.inserted || current.manualPaste)) remember(current);
        current.cancelled.set(true);
        current.end.set(true);
        close(current);
    }

    private void close(Session current) {
        session = null;
        release(current.target);
        main.removeCallbacks(timeOut);
        updateBubble("");
        schedule();
    }

    private void remember(Session current) {
        fallback = current.recognized.toString().trim();
        main.removeCallbacks(clearCopy);
        main.postDelayed(clearCopy, 30_000);
    }

    private void clearFallback() {
        fallback = "";
        main.removeCallbacks(clearCopy);
        updateBubble("");
    }

    private static void release(AccessibilityNodeInfo node) {
        if (node != null && Build.VERSION.SDK_INT < 33) node.recycle();
    }

    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }

    @Override public void onDestroy() {
        if (connected == this) connected = null;
        DictationSetup.preferences(this).unregisterOnSharedPreferenceChangeListener(preferencesChanged);
        cancel(false);
        fallback = "";
        main.removeCallbacksAndMessages(null);
        hide();
        super.onDestroy();
    }
}
