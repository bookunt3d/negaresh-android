package app.negaresh;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.InputMethod.AccessibilityInputConnection;
import android.os.Build;
import android.os.Bundle;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.SurroundingText;

final class DictationEditor {
    static final class Snapshot {
        final String text;
        final int offset, start, end;
        Snapshot(String text, int offset, int start, int end) {
            this.text = text;
            this.offset = offset;
            this.start = start;
            this.end = end;
        }
    }

    static Snapshot accessibilitySnapshot(AccessibilityNodeInfo field) {
        if (!canSetText(field)) return null;
        CharSequence value = field.getText();
        String text = value == null || Build.VERSION.SDK_INT >= 26 && field.isShowingHintText()
                ? "" : value.toString();
        int start = Math.min(field.getTextSelectionStart(), field.getTextSelectionEnd());
        int end = Math.max(field.getTextSelectionStart(), field.getTextSelectionEnd());
        if (text.isEmpty()) return new Snapshot("", 0, 0, 0);
        if (start < 0 || end > text.length() || end != text.length() && !canSetSelection(field)) return null;
        return new Snapshot(text, 0, start, end);
    }

    private static boolean canSetText(AccessibilityNodeInfo field) {
        return (field.getActions() & AccessibilityNodeInfo.ACTION_SET_TEXT) != 0;
    }

    private static boolean canSetSelection(AccessibilityNodeInfo field) {
        return (field.getActions() & AccessibilityNodeInfo.ACTION_SET_SELECTION) != 0;
    }

    static boolean replace(AccessibilityNodeInfo field, Snapshot state, int start, int end, String inserted) {
        int cursor = start + inserted.length();
        if (end < state.text.length() && !canSetSelection(field)) return false;
        String text = state.text.substring(0, start) + inserted + state.text.substring(end);
        if (field.getMaxTextLength() >= 0 && text.length() > field.getMaxTextLength()) return false;
        Bundle replacement = new Bundle();
        replacement.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, replacement)) return false;
        if (cursor == text.length() && !canSetSelection(field)) return true;
        Bundle selection = new Bundle();
        selection.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor);
        selection.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor);
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selection);
    }

    // Available since Android 13. This connection belongs to the accessibility service.
    // The user's selected keyboard continues to own its own input connection.
    static final class Direct {
        private final AccessibilityInputConnection connection;
        private Direct(AccessibilityInputConnection connection) { this.connection = connection; }

        static Direct forField(AccessibilityService service, AccessibilityNodeInfo field) {
            android.accessibilityservice.InputMethod input = service.getInputMethod();
            if (input == null || !input.getCurrentInputStarted()) return null;
            EditorInfo editor = input.getCurrentInputEditorInfo();
            if (editor == null || !field.getPackageName().equals(editor.packageName)
                    || !DictationService.safeInputType(editor.inputType)) return null;
            AccessibilityInputConnection connection = input.getCurrentInputConnection();
            return connection == null ? null : new Direct(connection);
        }

        Snapshot snapshot(int previewLength) {
            SurroundingText around = connection.getSurroundingText(Math.max(64, previewLength + 32), 64, 0);
            if (around == null) return null;
            String text = around.getText().toString();
            int start = Math.min(around.getSelectionStart(), around.getSelectionEnd());
            int end = Math.max(around.getSelectionStart(), around.getSelectionEnd());
            if (start < 0 || end > text.length()) return null;
            return new Snapshot(text, around.getOffset(), start, end);
        }

        boolean replace(Snapshot state, int start, int end, String inserted) {
            if (start == end && inserted.isEmpty()) return true;
            if (start != state.start || end != state.end) {
                if (state.offset >= 0) {
                    connection.setSelection(state.offset + start, state.offset + end);
                } else if (end == state.start && end == state.end) {
                    connection.deleteSurroundingText(end - start, 0);
                } else return false;
            }
            connection.commitText(inserted, 1, null);
            return true;
        }
    }
}
