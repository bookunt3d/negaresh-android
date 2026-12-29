package app.negaresh;

import android.content.Context;
import android.net.Uri;
import android.util.AtomicFile;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;

final class Projects {
    static final long MAX_AUDIO = 2L * 1024 * 1024 * 1024;
    static final Object LOCK = new Object();

    static final class Segment {
        String text;
        final double start;
        final double end;
        String speaker;
        Segment(String text, double start, double end, String speaker) {
            if (!Double.isFinite(start) || !Double.isFinite(end) || start < 0 || end < start) {
                throw new IllegalArgumentException("Invalid segment range");
            }
            this.text = text;
            this.start = start;
            this.end = end;
            this.speaker = speaker;
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("text",text).put("start",start).put("end",end).put("speaker",speaker);
        }
    }

    static final class Entry {
        final String id;
        String title;
        String state = "new";
        String detail = "";
        String document;
        int progress = -1;
        String language = "auto";
        String glossary = "";
        String origin = "";
        boolean keep = true;
        boolean stereo;
        double trimStart;
        double trimEnd;
        long updated;
        final List<Segment> segments = new ArrayList<>();
        final List<Double> marks = new ArrayList<>();

        Entry(String id, String title) { this.id = id; this.title = title; }

        JSONObject json() throws JSONException {
            JSONArray parts = new JSONArray();
            for (Segment part : segments) parts.put(part.json());
            JSONArray pins = new JSONArray();
            for (double mark : marks) pins.put(mark);
            return new JSONObject().put("schema", 1).put("id", id).put("title", title)
                    .put("state", state).put("detail", detail).put("progress", progress)
                    .put("language", language).put("glossary", glossary)
                    .put("origin", origin).put("keep", keep).put("stereo", stereo)
                    .put("trimStart", trimStart).put("trimEnd", trimEnd)
                    .put("updated", updated).put("segments", parts).put("marks", pins)
                    .put("document", document);
        }

        static Entry parse(String id, JSONObject value) throws JSONException {
            Entry entry = new Entry(id, value.getString("title"));
            entry.state = value.optString("state", "done");
            entry.detail = value.optString("detail");
            if (!value.isNull("document")) entry.document = value.getString("document");
            entry.progress = Math.max(-1, Math.min(100, value.optInt("progress", -1)));
            entry.language = value.optString("language", "auto");
            entry.glossary = value.optString("glossary");
            entry.origin = value.optString("origin");
            entry.keep = value.optBoolean("keep", true);
            entry.stereo = value.optBoolean("stereo");
            entry.trimStart = value.optDouble("trimStart", 0);
            entry.trimEnd = value.optDouble("trimEnd", 0);
            entry.updated = value.optLong("updated");
            JSONArray parts = value.getJSONArray("segments");
            for (int i = 0; i < parts.length(); i++) {
                JSONObject part = parts.getJSONObject(i);
                entry.segments.add(new Segment(part.getString("text"), part.getDouble("start"),
                        part.getDouble("end"), part.optString("speaker")));
            }
            JSONArray pins = value.optJSONArray("marks");
            if (pins != null) {
                for (int i = 0; i < pins.length(); i++) {
                    double pin = pins.getDouble(i);
                    if (Double.isFinite(pin) && pin >= 0) entry.marks.add(pin);
                }
            }
            return entry;
        }

        String transcript() {
            if (document != null) return document;
            StringBuilder text = new StringBuilder();
            String speaker = "";
            for (Segment segment : segments) {
                if (segment.text.isEmpty()) continue;
                if (text.length() > 0) text.append(speaker.equals(segment.speaker) ? " " : "\n\n");
                if (!segment.speaker.isEmpty() && (text.length() == 0 || !speaker.equals(segment.speaker))) {
                    text.append(segment.speaker).append(" — ");
                }
                text.append(segment.text);
                speaker = segment.speaker;
            }
            return text.toString();
        }
    }

    private final File home;
    private final Context context;

    Projects(Context context) {
        this.context = context.getApplicationContext();
        home = new File(this.context.getFilesDir(), "projects-v1");
    }

    private static void checkId(String id) {
        if (!id.matches("[a-f0-9-]{36}")) throw new IllegalArgumentException("Invalid project identifier");
    }

    private File directory(String id) {
        checkId(id);
        return new File(home, id);
    }

    File audio(String id) { return new File(directory(id), "audio"); }

    Entry create(String title) throws IOException {
        Entry entry = new Entry(UUID.randomUUID().toString(), title);
        save(entry);
        return entry;
    }

    void save(Entry entry) throws IOException {
        synchronized (LOCK) {
            File directory = directory(entry.id);
            if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("No project directory");
            entry.updated = System.currentTimeMillis();
            AtomicFile target = new AtomicFile(new File(directory, "project.json"));
            FileOutputStream sink = target.startWrite();
            try {
                sink.write(entry.json().toString().getBytes(StandardCharsets.UTF_8));
                target.finishWrite(sink);
            } catch (IOException | JSONException error) {
                target.failWrite(sink);
                throw new IOException(error);
            }
        }
    }

    Entry read(String id) throws IOException {
        synchronized (LOCK) {
            AtomicFile source = new AtomicFile(new File(directory(id), "project.json"));
            try {
                return Entry.parse(id, new JSONObject(new String(source.readFully(), StandardCharsets.UTF_8)));
            } catch (JSONException | IllegalArgumentException error) {
                throw new IOException("Invalid project", error);
            }
        }
    }

    List<Entry> all() {
        List<Entry> result = new ArrayList<>();
        String[] names = home.list();
        if (names == null) return result;
        for (String id : names) {
            if (!id.matches("[a-f0-9-]{36}")) continue;
            try { result.add(read(id)); } catch (IOException ignored) { }
        }
        result.sort((a,b) -> Long.compare(b.updated, a.updated));
        return result;
    }

    void remove(String id) throws IOException {
        synchronized (LOCK) {
            File directory = directory(id);
            File[] files = directory.listFiles();
            if (files != null) for (File file : files) if (!file.delete()) throw new IOException("Could not delete");
            if (directory.exists() && !directory.delete()) throw new IOException("Could not delete project");
        }
    }

    void ingest(Entry entry, java.util.concurrent.atomic.AtomicBoolean cancelled) throws IOException {
        File target = audio(entry.id);
        if (target.isFile()) return;
        if (entry.origin.isEmpty()) throw new IOException("Audio is unavailable");
        File partial = new File(directory(entry.id), "input.partial");
        try {
            try (InputStream input = context.getContentResolver().openInputStream(Uri.parse(entry.origin));
                 OutputStream output = new FileOutputStream(partial)) {
                if (input == null) throw new IOException("Unable to read input");
                byte[] buffer = new byte[65536];
                long total = 0;
                while (!cancelled.get()) {
                    int count = input.read(buffer);
                    if (count < 0) break;
                    total += count;
                    if (total > MAX_AUDIO) throw new IOException("Audio exceeds storage limit");
                    output.write(buffer, 0, count);
                }
                if (cancelled.get()) throw new InterruptedIOException("Cancelled");
            }
            if (!partial.renameTo(target)) throw new IOException("Unable to save input");
        } finally {
            partial.delete();
        }
    }

    void pack(Entry entry, OutputStream stream) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(stream)) {
            JSONObject portable = entry.json().put("origin", "").put("state", "done").put("detail", "").put("progress", -1);
            zip.putNextEntry(new ZipEntry("project.json"));
            zip.write(portable.toString().getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            File audio = audio(entry.id);
            if (audio.isFile()) {
                zip.putNextEntry(new ZipEntry("audio"));
                try (InputStream input = new FileInputStream(audio)) { ModelPacks.copy(input, zip, MAX_AUDIO); }
                zip.closeEntry();
            }
        } catch (JSONException error) {
            throw new IOException(error);
        }
    }

    Entry unpack(InputStream stream) throws IOException {
        if (stream == null) throw new IOException("No archive");
        Entry draft = create("پروژهٔ واردشده");
        boolean complete = false;
        try (ZipInputStream zip = new ZipInputStream(stream)) {
            JSONObject manifest = null;
            boolean hasAudio = false;
            ZipEntry part;
            while ((part = zip.getNextEntry()) != null) {
                switch (part.getName()) {
                    case "project.json":
                        if (manifest != null) throw new IOException("Duplicate manifest");
                        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                        ModelPacks.copy(zip, bytes, 16 * 1024 * 1024);
                        manifest = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
                        break;
                    case "audio":
                        if (hasAudio) throw new IOException("Duplicate audio");
                        try (OutputStream output = new FileOutputStream(audio(draft.id))) {
                            ModelPacks.copy(zip, output, MAX_AUDIO);
                        }
                        hasAudio = true;
                        break;
                    default:
                        throw new IOException("Unrecognized archive entry");
                }
                zip.closeEntry();
            }
            if (manifest == null || manifest.optInt("schema") != 1) throw new IOException("Unknown project format");
            Entry imported = Entry.parse(draft.id, manifest);
            imported.state = "done";
            imported.detail = "";
            imported.progress = -1;
            imported.origin = "";
            imported.keep = hasAudio;
            save(imported);
            complete = true;
            return imported;
        } catch (JSONException | IllegalArgumentException error) {
            throw new IOException("Malformed project", error);
        } finally {
            if (!complete) remove(draft.id);
        }
    }
}
