package app.negaresh;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextDirectionHeuristics;
import android.text.TextPaint;
import androidx.media3.common.util.Size;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.effect.BitmapOverlay;
import androidx.media3.effect.OverlaySettings;
import java.util.List;

@UnstableApi
final class VideoCaptionOverlay extends BitmapOverlay {
    private final Typeface face;
    private final List<Projects.Segment> captions;
    private final Bitmap transparent = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
    private final OverlaySettings settings = new OverlaySettings.Builder()
            .setOverlayFrameAnchor(0f, -1f).setBackgroundFrameAnchor(0f, -.86f).build();
    private int width = 720, height = 720;
    private int previous = -1;
    private Bitmap current;

    VideoCaptionOverlay(Context context, List<Projects.Segment> captions) {
        face = Ui.font(context, "SemiBold");
        this.captions = captions;
    }

    @Override public void configure(Size frame) {
        width = frame.getWidth();
        height = frame.getHeight();
        previous = -1;
        current = null;
    }

    @Override public OverlaySettings getOverlaySettings(long timeUs) { return settings; }

    @Override public Bitmap getBitmap(long timeUs) {
        double seconds = timeUs / 1_000_000d;
        int position = captionAt(captions, seconds);
        if (position < 0) return transparent;
        if (position != previous) {
            current = draw(captions.get(position).text);
            previous = position;
        }
        return current;
    }

    static int captionAt(List<Projects.Segment> captions, double time) {
        int low = 0, high = captions.size();
        while (low < high) {
            int mid = (low + high) / 2;
            if (captions.get(mid).start <= time) low = mid + 1;
            else high = mid;
        }
        return low == 0 || time >= captions.get(low - 1).end ? -1 : low - 1;
    }

    private Bitmap draw(String text) {
        int maxWidth = Math.max(1, Math.round(width * .9f));
        TextPaint glyphs = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        glyphs.setTypeface(face);
        glyphs.setColor(Color.WHITE);
        glyphs.setTextSize(Math.max(10, Math.min(width, height) * .049f));
        int padding = Math.max(3, Math.round(glyphs.getTextSize() * .35f));
        int lineWidth = Math.max(1, maxWidth - padding * 2);
        StaticLayout layout = makeLayout(text, glyphs, lineWidth);
        int maxHeight = Math.max(1, height / 2);
        while (layout.getHeight() > maxHeight && glyphs.getTextSize() > 8) {
            glyphs.setTextSize(glyphs.getTextSize() * .84f);
            layout = makeLayout(text, glyphs, lineWidth);
        }
        Bitmap overlay = Bitmap.createBitmap(maxWidth, layout.getHeight() + padding * 2,
                Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(overlay);
        Paint background = new Paint(Paint.ANTI_ALIAS_FLAG);
        background.setColor(0xcc101418);
        float longest = 0;
        for (int line = 0; line < layout.getLineCount(); line++) longest = Math.max(longest, layout.getLineWidth(line));
        float edge = Math.max(0, (lineWidth - longest) / 2);
        canvas.drawRoundRect(edge, 0, maxWidth - edge, overlay.getHeight(), padding, padding, background);
        canvas.translate(padding, padding);
        layout.draw(canvas);
        return overlay;
    }

    private static StaticLayout makeLayout(String text, TextPaint font, int width) {
        return StaticLayout.Builder.obtain(text, 0, text.length(), font, width)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_RTL)
                .setIncludePad(true).build();
    }
}
