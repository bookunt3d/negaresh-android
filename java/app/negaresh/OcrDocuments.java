package app.negaresh;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.pdf.PdfRenderer;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

final class OcrDocuments {
    private static final int LONG_EDGE = 2400;
    private static final long MAX_PDF_BYTES = 512L * 1024 * 1024;

    interface Pages extends AutoCloseable {
        int count();
        Bitmap render(int page) throws IOException;
        @Override default void close() {}
    }

    static Pages open(Context context, Uri uri, AtomicBoolean cancelled) throws IOException {
        ContentResolver resolver = context.getContentResolver();
        if (isPdf(resolver, uri)) {
            ParcelFileDescriptor descriptor = resolver.openFileDescriptor(uri, "r");
            if (descriptor == null) throw new IOException("Missing PDF");
            try {
                return new PdfPages(new PdfRenderer(descriptor), null);
            } catch (IllegalArgumentException notSeekable) {
                descriptor.close();
                return cachedPdf(context, uri, cancelled);
            } catch (IOException | RuntimeException error) {
                descriptor.close();
                throw error;
            }
        }
        return new Pages() {
            @Override public int count() { return 1; }
            @Override public Bitmap render(int page) throws IOException { return photo(resolver, uri); }
        };
    }

    private static boolean isPdf(ContentResolver resolver, Uri uri) throws IOException {
        if ("application/pdf".equals(resolver.getType(uri))) return true;
        try (InputStream stream = input(resolver, uri)) {
            byte[] prefix = new byte[1024];
            int total = 0;
            int size;
            while (total < prefix.length && (size = stream.read(prefix, total, prefix.length - total)) > 0) total += size;
            return new String(prefix, 0, total, StandardCharsets.ISO_8859_1).contains("%PDF-");
        }
    }

    private static InputStream input(ContentResolver resolver, Uri uri) throws IOException {
        InputStream stream = resolver.openInputStream(uri);
        if (stream == null) throw new IOException("Missing input");
        return stream;
    }

    private static Pages cachedPdf(Context context, Uri uri, AtomicBoolean cancelled) throws IOException {
        File cache = File.createTempFile("ocr-document-", ".pdf", context.getCacheDir());
        ParcelFileDescriptor descriptor = null;
        boolean ready = false;
        try {
            try (InputStream input = input(context.getContentResolver(), uri);
                 FileOutputStream output = new FileOutputStream(cache)) {
                byte[] buffer = new byte[65536];
                int size;
                long total = 0;
                while ((size = input.read(buffer)) != -1) {
                    if (cancelled.get()) throw new IOException("Cancelled");
                    if ((total += size) > MAX_PDF_BYTES) throw new IOException("PDF too large for cache");
                    output.write(buffer, 0, size);
                }
            }
            descriptor = ParcelFileDescriptor.open(cache, ParcelFileDescriptor.MODE_READ_ONLY);
            PdfPages pages = new PdfPages(new PdfRenderer(descriptor), cache);
            ready = true;
            return pages;
        } finally {
            if (!ready) {
                if (descriptor != null) descriptor.close();
                cache.delete();
            }
        }
    }

    private static final class PdfPages implements Pages {
        final PdfRenderer renderer;
        final File cache;
        PdfPages(PdfRenderer renderer, File cache) {
            this.renderer = renderer;
            this.cache = cache;
        }
        @Override public int count() { return renderer.getPageCount(); }
        @Override public Bitmap render(int index) {
            try (PdfRenderer.Page page = renderer.openPage(index)) {
                int w = page.getWidth(), h = page.getHeight();
                float scale = (float) LONG_EDGE / Math.max(w, h);
                Bitmap frame = Bitmap.createBitmap(Math.max(1, Math.round(w * scale)),
                        Math.max(1, Math.round(h * scale)), Bitmap.Config.ARGB_8888);
                try {
                    frame.eraseColor(android.graphics.Color.WHITE);
                    page.render(frame, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    return frame;
                } catch (RuntimeException error) {
                    frame.recycle();
                    throw error;
                }
            }
        }
        @Override public void close() {
            try { renderer.close(); }
            finally { if (cache != null) cache.delete(); }
        }
    }

    private static Bitmap photo(ContentResolver resolver, Uri uri) throws IOException {
        if (Build.VERSION.SDK_INT >= 28) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri), (decoder, info, source) -> {
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                float scale = Math.min(1, (float) LONG_EDGE / Math.max(w, h));
                decoder.setTargetSize(Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)));
            });
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (InputStream stream = input(resolver, uri)) {
            BitmapFactory.decodeStream(stream, null, options);
        }
        if (options.outWidth <= 0 || options.outHeight <= 0) throw new IOException("Unsupported image");
        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > LONG_EDGE * 1.4) {
            options.inSampleSize *= 2;
        }
        Bitmap bitmap;
        try (InputStream stream = input(resolver, uri)) {
            bitmap = BitmapFactory.decodeStream(stream, null, options);
        }
        if (bitmap == null) throw new IOException("Unable to decode image");
        int orientation = ExifInterface.ORIENTATION_NORMAL;
        try (InputStream stream = input(resolver, uri)) {
            orientation = new ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
        } catch (IOException ignored) {
            // Formats without an EXIF block render in their decoded orientation.
        }
        Matrix matrix = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: matrix.setScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_180: matrix.setRotate(180); break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL: matrix.setScale(1, -1); break;
            case ExifInterface.ORIENTATION_TRANSPOSE: matrix.setRotate(90); matrix.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_90: matrix.setRotate(90); break;
            case ExifInterface.ORIENTATION_TRANSVERSE: matrix.setRotate(-90); matrix.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_270: matrix.setRotate(-90); break;
            default: return bitmap;
        }
        Bitmap upright = Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(), bitmap.getHeight(), matrix, true);
        if (upright != bitmap) bitmap.recycle();
        return upright;
    }

    static Bitmap crop(Bitmap screen, Rect region) {
        float scale = Math.min(1, (float) LONG_EDGE / Math.max(region.width(), region.height()));
        Bitmap frame = Bitmap.createBitmap(Math.max(1, Math.round(region.width() * scale)),
                Math.max(1, Math.round(region.height() * scale)), Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(frame);
        canvas.drawColor(android.graphics.Color.WHITE);
        canvas.drawBitmap(screen, region, new Rect(0, 0, frame.getWidth(), frame.getHeight()),
                new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG));
        return frame;
    }
}
