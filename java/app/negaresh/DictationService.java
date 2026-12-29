package app.negaresh;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Build;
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
import android.widget.Toast;
import java.util.concurrent.atomic.AtomicBoolean;

public final class DictationService extends AccessibilityService {
    private static DictationService connected;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable refresh = this::refresh;
    private final SharedPreferences.OnSharedPreferenceChangeListener preferencesChanged = (prefs, key) -> {
        if (DictationSetup.ENABLED.equals(key)) schedule();
        if (FloatingTranslation.preference(key)) updateBubble();
    };
    private final int overlayType = Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            : WindowManager.LayoutParams.TYPE_PHONE;
    private Context overlayContext;
    private WindowManager windows;
    private WindowManager.LayoutParams layout;
    private Ui ui;
    private FrameLayout button;
    private Symbol micIcon;
    private boolean shown;
    private boolean refreshQueued;
    private boolean left;
    private int positionY;
    private int offsetY;
    private int serial;
    private Session session;

    static final class Session {
        final int id;
        final AccessibilityNodeInfo target;
        final FloatingTranslation translation;
        volatile boolean preparing;
        final AtomicBoolean end = new AtomicBoolean();
        final AtomicBoolean cancelled = new AtomicBoolean();
        boolean launching = true;
        boolean direct;
        long editorRestoredAt;
        boolean wroteText;
        String preview = "";
        int previewEnd = -1;
        String beforePreview = "";
        String afterPreview = "";
        Session(int id, AccessibilityNodeInfo target, FloatingTranslation translation) {
            this.id = id;
            this.target = target;
            this.translation = translation;
            preparing = translation != null;
        }
    }

    @Override public android.accessibilityservice.InputMethod onCreateInputMethod() {
        return new android.accessibilityservice.InputMethod(this);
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

    @Override public void onInterrupt() { cancel(); }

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
            cancel();
            hide();
            return;
        }
        if (session != null && session.launching) return;
        AccessibilityNodeInfo editor = focusedEditor();
        if (session != null && !session.target.equals(editor)) {
            cancel();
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
        return safeInputType(node.getInputType());
    }

    static boolean safeInputType(int type) {
        int variation = type & InputType.TYPE_MASK_VARIATION;
        int category = type & InputType.TYPE_MASK_CLASS;
        if (category == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) return false;
        return category != InputType.TYPE_CLASS_TEXT || variation != InputType.TYPE_TEXT_VARIATION_PASSWORD
                && variation != InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                && variation != InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD;
    }

    private void show() {
        if (button == null) createOverlay();
        place();
        if (shown) return;
        try {
            windows.addView(button, layout);
            shown = true;
        } catch (WindowManager.BadTokenException | SecurityException error) {
            // The permission can change before Android attaches the window.
        }
    }

    private void hide() {
        if (!shown) return;
        shown = false;
        if (button.isAttachedToWindow()) windows.removeViewImmediate(button);
    }

    private void createOverlay() {
        ui = new Ui(overlayContext);
        button = new FrameLayout(overlayContext);
        button.setElevation(ui.dp(5));
        button.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        button.setFocusable(true);
        micIcon = new Symbol(overlayContext, Symbol.Shape.DICTATION_MIC, 0xffffffff);
        button.addView(micIcon, new FrameLayout.LayoutParams(ui.dp(32), ui.dp(32), Gravity.CENTER));
        button.setOnClickListener(view -> {
            if (session == null) begin();
            else stop();
        });
        button.setOnTouchListener(new Drag());
        layout = new WindowManager.LayoutParams(ui.dp(52), ui.dp(52), overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT);
        layout.gravity = Gravity.TOP | Gravity.LEFT;
        positionY = -1;
        updateBubble();
    }

    private void updateBubble() {
        if (button == null) return;
        boolean listening = session != null;
        boolean finishing = listening && session.end.get();
        boolean translating = listening ? session.translation != null : FloatingTranslation.read(this) != null;
        boolean preparing = listening && session.preparing && !session.launching;
        button.setContentDescription(preparing ? "در حال آماده‌سازی ترجمه، لمس برای توقف"
                : finishing ? "در حال پایان تایپ صوتی" : listening ? "پایان تایپ صوتی"
                : translating ? "شروع تایپ و ترجمهٔ صوتی" : "شروع تایپ صوتی");
        int color = finishing ? 0xff495853 : preparing ? 0xff514083
                : listening ? 0xffa42c40 : translating ? 0xff514083 : 0xff145c52;
        android.graphics.drawable.GradientDrawable circle = ui.background(color, 0, 26);
        if (listening) circle.setStroke(ui.dp(2), finishing ? 0xffc1ccc7 : 0xffffbdc7);
        button.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x33ffffff), circle, null));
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
        int width = layout.width;
        int maxY = Math.max(bounds.top + inset, bounds.bottom - ui.dp(62));
        int y = Math.max(bounds.top + inset, Math.min(maxY, positionY < 0 ? maxY - ui.dp(65) : positionY));
        // Overlay gravity is relative to the Android window area. The top inset also keeps
        // the bubble clear of the status bar on devices that include it in that area.
        int x = left ? bounds.left + inset : Math.max(bounds.left + inset, bounds.right - width - inset);
        if (layout.x == x && layout.y == y) return;
        layout.x = x;
        layout.y = y;
        if (shown) {
            try { windows.updateViewLayout(button, layout); }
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
        session = new Session(++serial, focused, FloatingTranslation.read(this));
        updateBubble();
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
        try {
            if (!pending.target.equals(focused)) return false;
            DictationEditor.Direct direct = Build.VERSION.SDK_INT >= 33
                    ? DictationEditor.Direct.forField(this, focused) : null;
            pending.direct = direct != null && direct.snapshot(0) != null;
            if (!pending.direct) {
                // Allow the keyboard connection to resume after the permission bootstrap closes.
                if (Build.VERSION.SDK_INT >= 33) {
                    long now = android.os.SystemClock.uptimeMillis();
                    if (pending.editorRestoredAt == 0) pending.editorRestoredAt = now;
                    if (now - pending.editorRestoredAt < 450) return false;
                }
                if (DictationEditor.accessibilitySnapshot(focused) == null) {
                    unsupported();
                    return false;
                }
            }
            pending.launching = false;
            updateBubble();
            schedule();
            return true;
        } finally {
            release(focused);
        }
    }

    void partial(int ticket, String words) {
        Session current = session(ticket);
        if (current != null && !current.end.get() && !words.trim().isEmpty()) write(current, words, true);
    }

    void append(int ticket, String words) {
        Session current = session(ticket);
        if (current != null) write(current, words, false);
    }

    private void write(Session current, String words, boolean provisional) {
        AccessibilityNodeInfo field = focusedEditor();
        try {
            if (!current.target.equals(field)) {
                cancel();
                return;
            }
            if (Build.VERSION.SDK_INT < 33 || !current.direct) {
                field.refresh();
                if (!safeEditor(field)) {
                    cancel();
                    return;
                }
            }
            DictationEditor.Direct direct = Build.VERSION.SDK_INT >= 33 && current.direct
                    ? DictationEditor.Direct.forField(this, field) : null;
            DictationEditor.Snapshot state = current.direct
                    ? direct == null ? null : direct.snapshot(current.preview.length())
                    : DictationEditor.accessibilitySnapshot(field);
            if (state == null) {
                unsupported();
                return;
            }
            int start = state.start;
            int end = state.end;
            if (!current.preview.isEmpty()) {
                end = state.start;
                start = end - current.preview.length();
                boolean moved = current.previewEnd >= 0 && state.offset >= 0
                        && current.previewEnd != state.offset + end;
                // An editor can supply surrounding text without its absolute offset.
                // Check both neighbors as well as the draft before rewriting at the cursor.
                if (moved || start < current.beforePreview.length() || end != state.end
                        || !state.text.regionMatches(start - current.beforePreview.length(), current.beforePreview,
                                0, current.beforePreview.length())
                        || !state.text.startsWith(current.preview, start)
                        || !state.text.startsWith(current.afterPreview, end)) {
                    cancel();
                    return;
                }
            }
            String text = insertion(state.text, start, end, words);
            if (text.isEmpty() && current.preview.isEmpty()) return;
            if (!text.equals(current.preview) || current.preview.isEmpty()) {
                boolean inserted = direct == null ? DictationEditor.replace(field, state, start, end, text)
                        : direct.replace(state, start, end, text);
                if (!inserted) {
                    unsupported();
                    return;
                }
            }
            current.preview = provisional ? text : "";
            current.previewEnd = state.offset < 0 ? -1 : state.offset + start + text.length();
            if (provisional) {
                current.beforePreview = state.text.substring(Math.max(0, start - 24), start);
                current.afterPreview = state.text.substring(end, Math.min(state.text.length(), end + 24));
            }
            current.wroteText |= !text.isEmpty();
        } finally {
            release(field);
        }
    }

    private void unsupported() {
        cancel();
        toast("این کادر از درج مستقیم تایپ صوتی پشتیبانی نمی‌کند.");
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
        if (session.launching || session.preparing) cancel();
        else {
            session.end.set(true);
            updateBubble();
        }
    }

    void complete(int ticket) {
        Session current = session(ticket);
        if (current == null) return;
        if (!current.wroteText) toast("گفتاری پیدا نشد.");
        close(current);
    }

    void failed(int ticket) {
        if (session(ticket) == null) return;
        cancel();
        toast("تایپ صوتی شروع نشد یا قطع شد. کادر متن و مجوز میکروفون را بررسی کن.");
    }

    void translationReady(int ticket) {
        if (session(ticket) != null) updateBubble();
    }

    void translationFailed(int ticket) {
        if (session(ticket) == null) return;
        cancel();
        toast("ترجمهٔ شناور انجام نشد. مدل زبان و اتصال دانلود را بررسی کن.");
    }

    private void cancel() {
        if (session == null) return;
        Session current = session;
        current.cancelled.set(true);
        current.end.set(true);
        close(current);
    }

    private void close(Session current) {
        session = null;
        release(current.target);
        updateBubble();
        schedule();
    }

    private static void release(AccessibilityNodeInfo node) {
        if (node != null && Build.VERSION.SDK_INT < 33) node.recycle();
    }

    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }

    @Override public void onDestroy() {
        if (connected == this) connected = null;
        DictationSetup.preferences(this).unregisterOnSharedPreferenceChangeListener(preferencesChanged);
        cancel();
        main.removeCallbacksAndMessages(null);
        hide();
        super.onDestroy();
    }
}
