package app.negaresh;

import android.content.ContentResolver;
import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPInputStream;

final class Transcriber {
    private static final int SAMPLE_RATE = 16000;
    private static final int BUFFER_SIZE = 128 * 1024;

    static {
        System.loadLibrary("negaresh");
    }

    interface Events {
        void phase(String message);
        void progress(double seconds, double duration);
        void append(String words);
        void partial(String words);
        void recordingFinished();
        default void segment(String words, double start, double end) {}
        default void captured(short[] samples, int count) {}
    }

    private final Context context;

    Transcriber(Context context) {
        this.context = context.getApplicationContext();
    }

    boolean transcribe(Uri uri, String language, AtomicBoolean stopped, Events events)
            throws IOException {
        File input = File.createTempFile("source-", ".audio", context.getCacheDir());
        try {
            events.phase("در حال خواندن فایل صوتی…");
            ContentResolver resolver = context.getContentResolver();
            try (InputStream stream = resolver.openInputStream(uri)) {
                if (stream == null) throw new IOException("Document unavailable");
                copy(stream, input, stopped);
            }
            if (stopped.get()) return false;

            return transcribeFile(input, language, "", 0, 0, 0, stopped, events);
        } finally {
            input.delete();
        }
    }

    boolean transcribeMicrophone(boolean live, String language, AtomicBoolean endRecording,
                                 AtomicBoolean cancelled, Events events) throws IOException {
        return transcribeMicrophone(live, language, "", endRecording, cancelled, events, null);
    }

    boolean transcribeMicrophone(boolean live, String language, String glossary, AtomicBoolean endRecording,
                                 AtomicBoolean cancelled, Events events, File retained) throws IOException {
        try (Microphone microphone = new Microphone(endRecording, cancelled, events, live)) {
            if (live && retained == null) return run(null, language, glossary, 0, 0, 0, cancelled, events, microphone);
            if (live) {
                try (RandomAccessFile recording = newWav(retained)) {
                    microphone.output = recording;
                    try {
                        return run(null, language, glossary, 0, 0, 0, cancelled, events, microphone);
                    } finally {
                        writeWavHeader(recording, microphone.samples * Short.BYTES);
                    }
                }
            }

            File audio = retained == null ? File.createTempFile("recording-", ".wav", context.getCacheDir()) : retained;
            try {
                long samples = recordWav(audio, microphone);
                events.recordingFinished();
                if (cancelled.get() || samples == 0) return !cancelled.get();
                return transcribeFile(audio, language, glossary, 0, 0, 0, cancelled, events);
            } finally {
                if (retained == null) audio.delete();
            }
        }
    }

    boolean transcribeFile(File input, String language, String glossary, double start, double end,
                           int channel, AtomicBoolean cancelled, Events events) throws IOException {
        return run(input, language, glossary, start, end, channel, cancelled, events, null);
    }

    private boolean run(File input, String language, String glossary, double start, double end,
                        int channel, AtomicBoolean cancelled, Events events, Microphone microphone) throws IOException {
        events.phase("در حال آماده‌سازی مدل آفلاین…");
        File model = extract("en-fa.tzf", cancelled);
        File vad = extract("silero_vad.onnx", cancelled);
        File lid = language.equals("auto") ? extract("tinylid.bin", cancelled) : vad;
        if (cancelled.get()) return false;
        if (microphone == null) events.phase("در حال تبدیل گفتار به متن…");
        ModelPacks.Selection selection = new ModelPacks(context).selection();
        return runNative(input == null ? "" : input.getAbsolutePath(), model.getAbsolutePath(),
                vad.getAbsolutePath(), lid.getAbsolutePath(), language, glossary, selection.candidates,
                selection.paths, start, end, channel, microphone != null,
                new Callback(cancelled, events, microphone)) == 0;
    }

    private static long recordWav(File path, Microphone microphone) throws IOException {
        short[] samples = new short[1600];
        try (RandomAccessFile file = newWav(path)) {
            microphone.output = file;
            try {
                while (microphone.read(samples) > 0) { }
            } finally {
                writeWavHeader(file, microphone.samples * Short.BYTES);
            }
        }
        return microphone.samples;
    }

    private static RandomAccessFile newWav(File path) throws IOException {
        RandomAccessFile file = new RandomAccessFile(path, "rw");
        try {
            file.setLength(44);
            file.seek(44);
            return file;
        } catch (IOException error) {
            file.close();
            throw error;
        }
    }

    private static void writeWavHeader(RandomAccessFile file, long size) throws IOException {
        ByteBuffer header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        header.put(new byte[]{'R', 'I', 'F', 'F'}).putInt((int) (36 + size));
        header.put(new byte[]{'W', 'A', 'V', 'E', 'f', 'm', 't', ' '}).putInt(16);
        header.putShort((short) 1).putShort((short) 1);
        header.putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * Short.BYTES);
        header.putShort((short) Short.BYTES).putShort((short) 16);
        header.put(new byte[]{'d', 'a', 't', 'a'}).putInt((int) size);
        file.seek(0);
        file.write(header.array());
    }

    private static final class Microphone implements AutoCloseable {
        private final AtomicBoolean stop;
        private final AtomicBoolean cancelled;
        private final Events events;
        private final boolean live;
        private AudioRecord recorder;
        private long samples;
        private RandomAccessFile output;
        private final ByteBuffer pcm = ByteBuffer.allocate(3200).order(ByteOrder.LITTLE_ENDIAN);

        Microphone(AtomicBoolean stop, AtomicBoolean cancelled, Events events, boolean live) {
            this.stop = stop;
            this.cancelled = cancelled;
            this.events = events;
            this.live = live;
        }

        int read(short[] buffer) throws IOException {
            if (stop.get() || cancelled.get()) {
                close();
                return 0;
            }
            if (recorder == null) {
                int input = AudioFormat.CHANNEL_IN_MONO;
                int format = AudioFormat.ENCODING_PCM_16BIT;
                int minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, input, format);
                if (minimum <= 0) throw new IOException("16 kHz microphone audio unavailable");
                recorder = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
                        input, format, Math.max(minimum, SAMPLE_RATE * Short.BYTES * 2));
                if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
                    throw new IOException("Microphone unavailable");
                }
                recorder.startRecording();
                if (recorder.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                    throw new IOException("Microphone did not start");
                }
                events.phase(live ? "در حال شنیدن… صحبت کنید." : "در حال ضبط… صحبت کنید.");
            }
            int count = 0;
            while (count < buffer.length && !stop.get() && !cancelled.get()) {
                int received = recorder.read(buffer, count, buffer.length - count,
                        AudioRecord.READ_NON_BLOCKING);
                if (received < 0) throw new IOException("Microphone read failed: " + received);
                if (received == 0) android.os.SystemClock.sleep(15);
                count += received;
            }
            if (count == 0) {
                close();
                return 0;
            }
            if (output != null) {
                if ((samples + count) * Short.BYTES > 0xffffffffL - 36) {
                    throw new IOException("Recording exceeds WAV size");
                }
                pcm.clear();
                for (int i = 0; i < count; i++) pcm.putShort(buffer[i]);
                output.write(pcm.array(), 0, pcm.position());
            }
            events.captured(buffer, count);
            long before = samples / SAMPLE_RATE;
            samples += count;
            if (samples / SAMPLE_RATE > before) events.progress(samples / SAMPLE_RATE, 0);
            return count;
        }

        @Override public void close() {
            if (recorder == null) return;
            try {
                if (recorder.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) recorder.stop();
            } finally {
                recorder.release();
                recorder = null;
            }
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
            try (InputStream compressed = context.getAssets().open(name + ".gzip");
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
        private final Microphone microphone;
        private boolean hasWords;

        Callback(AtomicBoolean stopped, Events events, Microphone microphone) {
            this.stopped = stopped;
            this.events = events;
            this.microphone = microphone;
        }

        public boolean isCancelled() {
            return stopped.get();
        }

        public void onProgress(double seconds, double duration) {
            events.progress(seconds, duration);
        }

        public int readSamples(short[] samples) throws IOException {
            return microphone.read(samples);
        }

        public void onWords(byte[] json, double offset) {
            try {
                JSONArray response = new JSONArray(new String(json, StandardCharsets.UTF_8));
                if (microphone == null) {
                    commit(response, offset);
                    return;
                }
                for (int i = 0; i < response.length(); ++i) {
                    JSONObject event = response.getJSONObject(i);
                    switch (event.getString("type")) {
                        case "commit":
                            events.partial("");
                            commit(event.getJSONArray("words"), offset);
                            break;
                        case "partial":
                            StringBuilder preview = new StringBuilder();
                            appendWords(preview, event.getJSONArray("open"), hasWords);
                            appendWords(preview, event.getJSONArray("tail"), hasWords);
                            events.partial(preview.toString());
                            break;
                        default:
                            break;
                    }
                }
            } catch (JSONException error) {
                throw new IllegalStateException("Invalid transcription response", error);
            }
        }

        private void commit(JSONArray words, double offset) throws JSONException {
            StringBuilder text = new StringBuilder();
            appendWords(text, words, hasWords);
            if (text.length() > 0) {
                hasWords = true;
                events.append(text.toString());
                StringBuilder part = new StringBuilder();
                double start = 0, end = 0;
                for (int i = 0; i < words.length(); i++) {
                    JSONObject word = words.getJSONObject(i);
                    String value = word.getString("text");
                    if (value.trim().isEmpty()) continue;
                    double time = word.getDouble("start") + offset;
                    if (part.length() > 0 && (time - end > 0.8 || time - start > 8 || part.length() > 175)) {
                        events.segment(part.toString(), start, end);
                        part.setLength(0);
                    }
                    if (part.length() == 0) start = time;
                    if (part.length() > 0 && !word.optBoolean("join")) part.append(' ');
                    part.append(value);
                    end = Math.max(start, word.getDouble("end") + offset);
                    if (value.endsWith(".") || value.endsWith("؟") || value.endsWith("?") || value.endsWith("!")) {
                        events.segment(part.toString(), start, end);
                        part.setLength(0);
                    }
                }
                if (part.length() > 0) events.segment(part.toString(), start, end);
            }
        }

        private static void appendWords(StringBuilder text, JSONArray words, boolean preceding)
                throws JSONException {
            for (int i = 0; i < words.length(); ++i) {
                JSONObject word = words.getJSONObject(i);
                String value = word.getString("text");
                if (value.isEmpty()) continue;
                if ((preceding || text.length() > 0) && !word.optBoolean("join")) text.append(' ');
                text.append(value);
            }
        }
    }

    static float[] inspect(File audio) throws IOException { return inspectNative(audio.getAbsolutePath()); }

    private static native float[] inspectNative(String audio) throws IOException;

    private static native int runNative(String audio, String model, String vad, String lid,
                                        String language, String glossary, String candidates, String packs,
                                        double start, double end, int channel, boolean live,
                                        Callback callback) throws IOException;
}
