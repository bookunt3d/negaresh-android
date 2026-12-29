package app.negaresh;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPInputStream;

final class Transcriber {
    private static final int BUFFER_SIZE = 128 * 1024;

    static {
        System.loadLibrary("negaresh");
    }

    interface Events {
        void phase(String message);
        void progress(double seconds, double duration);
        void append(String words);
    }

    private final Context context;

    Transcriber(Context context) {
        this.context = context.getApplicationContext();
    }

    boolean transcribe(Uri uri, String language, AtomicBoolean stopped, Events events)
            throws IOException {
        events.phase("در حال آماده‌سازی مدل آفلاین…");
        File model = extract("en-fa.tzf", stopped);
        File vad = extract("silero_vad.onnx", stopped);
        File lid = language.equals("auto") ? extract("tinylid.bin", stopped) : vad;
        if (stopped.get()) return false;

        File input = File.createTempFile("source-", ".audio", context.getCacheDir());
        try {
            events.phase("در حال خواندن فایل صوتی…");
            ContentResolver resolver = context.getContentResolver();
            try (InputStream stream = resolver.openInputStream(uri)) {
                if (stream == null) throw new IOException("Document unavailable");
                copy(stream, input, stopped);
            }
            if (stopped.get()) return false;

            events.phase("در حال تبدیل گفتار به متن…");
            return runNative(input.getAbsolutePath(), model.getAbsolutePath(), vad.getAbsolutePath(),
                    lid.getAbsolutePath(), language, new Callback(stopped, events)) == 0;
        } finally {
            input.delete();
        }
    }

    private File extract(String name, AtomicBoolean stopped) throws IOException {
        File directory = new File(context.getFilesDir(), "models-v1");
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("Could not create model directory");
        }
        File model = new File(directory, name);
        if (model.isFile() || stopped.get()) return model;
        File temporary = File.createTempFile("model-", ".partial", directory);
        try {
            try (InputStream compressed = context.getAssets().open(name + ".gz");
                 InputStream stream = new GZIPInputStream(compressed, BUFFER_SIZE)) {
                copy(stream, temporary, stopped);
            }
            if (!stopped.get() && !temporary.renameTo(model)) {
                throw new IOException("Could not install model");
            }
            return model;
        } finally {
            temporary.delete();
        }
    }

    private static void copy(InputStream input, File output, AtomicBoolean stopped) throws IOException {
        byte[] buffer = new byte[BUFFER_SIZE];
        try (FileOutputStream stream = new FileOutputStream(output)) {
            while (!stopped.get()) {
                int count = input.read(buffer);
                if (count < 0) break;
                stream.write(buffer, 0, count);
            }
        }
    }

    private static final class Callback {
        private final AtomicBoolean stopped;
        private final Events events;
        private boolean hasWords;

        Callback(AtomicBoolean stopped, Events events) {
            this.stopped = stopped;
            this.events = events;
        }

        public boolean isCancelled() {
            return stopped.get();
        }

        public void onProgress(double seconds, double duration) {
            events.progress(seconds, duration);
        }

        public void onWords(byte[] json) {
            try {
                JSONArray words = new JSONArray(new String(json, StandardCharsets.UTF_8));
                StringBuilder text = new StringBuilder();
                for (int i = 0; i < words.length(); ++i) {
                    JSONObject word = words.getJSONObject(i);
                    String value = word.getString("text");
                    if (value.isEmpty()) continue;
                    if (hasWords && !word.optBoolean("join")) text.append(' ');
                    text.append(value);
                    hasWords = true;
                }
                if (text.length() > 0) events.append(text.toString());
            } catch (JSONException error) {
                throw new IllegalStateException("Invalid transcription response", error);
            }
        }
    }

    private static native int runNative(String audio, String model, String vad, String lid,
                                        String language, Callback callback) throws IOException;
}
