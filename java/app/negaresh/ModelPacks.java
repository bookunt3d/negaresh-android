package app.negaresh;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.zip.GZIPInputStream;

final class ModelPacks {
    static final class Pack {
        final String id;
        final String[] codes;
        final long bytes;
        final String digest;

        Pack(JSONObject item) throws JSONException {
            id = item.getString("id");
            bytes = item.getLong("bytes");
            digest = item.getString("sha256");
            JSONArray langs = item.getJSONArray("codes");
            codes = new String[langs.length()];
            for (int i = 0; i < codes.length; i++) codes[i] = langs.getString(i);
        }

        String title() {
            StringJoiner title = new StringJoiner(" · ");
            for (String code : codes) title.add(languageName(code));
            return title.toString();
        }
    }

    static final class Selection {
        final String candidates;
        final String paths;
        Selection(String candidates, String paths) {
            this.candidates = candidates;
            this.paths = paths;
        }
    }

    private static final String DOWNLOAD = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/"
            + "fd84d0d9d53869464859e521b7e783ddae89f056/models/";
    private final Context context;
    private final File directory;

    ModelPacks(Context context) {
        this.context = context.getApplicationContext();
        directory = new File(this.context.getFilesDir(), "language-packs");
    }

    List<Pack> catalog() throws IOException {
        try (InputStream stream = context.getAssets().open("language-packs.json")) {
            ByteArrayOutputStream memory = new ByteArrayOutputStream();
            copy(stream, memory, 65536);
            JSONArray all = new JSONArray(new String(memory.toByteArray(), StandardCharsets.UTF_8));
            List<Pack> packs = new ArrayList<>();
            for (int i = 0; i < all.length(); i++) packs.add(new Pack(all.getJSONObject(i)));
            return packs;
        } catch (JSONException error) {
            throw new IOException("Invalid language catalog", error);
        }
    }

    File file(Pack pack) { return new File(directory, pack.id + ".tzf"); }
    boolean installed(Pack pack) { return file(pack).isFile(); }

    boolean autoEnabled(String code) {
        return context.getSharedPreferences("packs", Context.MODE_PRIVATE).getBoolean(code, false);
    }

    void setAuto(String code, boolean enabled) {
        context.getSharedPreferences("packs", Context.MODE_PRIVATE).edit().putBoolean(code, enabled).apply();
    }

    String[] languages() throws IOException {
        Set<String> choices = new LinkedHashSet<>(Arrays.asList("auto", "fa", "en"));
        for (Pack pack : catalog()) if (installed(pack)) choices.addAll(Arrays.asList(pack.codes));
        return choices.toArray(new String[0]);
    }

    Selection selection() throws IOException {
        Set<String> seen = new HashSet<>(Arrays.asList("fa", "en"));
        StringJoiner candidates = new StringJoiner(",").add("fa").add("en");
        StringBuilder paths = new StringBuilder();
        for (Pack pack : catalog()) {
            if (!installed(pack)) continue;
            for (String code : pack.codes) {
                if (!seen.add(code)) continue;
                if (autoEnabled(code)) candidates.add(code);
                paths.append(code).append('=').append(file(pack).getAbsolutePath()).append('\n');
            }
        }
        return new Selection(candidates.toString(), paths.toString());
    }

    void download(Pack pack) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(DOWNLOAD + pack.id + ".tzf.gz")
                .openConnection();
        connection.setConnectTimeout(20000);
        connection.setReadTimeout(30000);
        try {
            if (connection.getResponseCode() != 200) throw new IOException("Download unavailable");
            try (InputStream stream = connection.getInputStream()) { install(pack, stream); }
        } finally {
            connection.disconnect();
        }
    }

    void install(Pack pack, InputStream data) throws IOException {
        if (data == null) throw new IOException("Model unavailable");
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("No model directory");
        File compressed = File.createTempFile("model-", ".gz", directory);
        File raw = File.createTempFile("model-", ".partial", directory);
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            try (FileOutputStream output = new FileOutputStream(compressed);
                 java.security.DigestInputStream stream = new java.security.DigestInputStream(data, sha)) {
                if (copy(stream, output, pack.bytes) != pack.bytes) {
                    throw new IOException("Incorrect model length");
                }
            }
            StringBuilder digest = new StringBuilder();
            for (byte b : sha.digest()) digest.append(String.format(Locale.ROOT, "%02x", b & 255));
            if (!pack.digest.equals(digest.toString())) throw new IOException("Incorrect model checksum");
            try (InputStream stream = new GZIPInputStream(new FileInputStream(compressed));
                 OutputStream output = new FileOutputStream(raw)) {
                copy(stream, output, 128L * 1024 * 1024);
            }
            if (!raw.renameTo(file(pack))) throw new IOException("Could not save model");
        } catch (NoSuchAlgorithmException error) {
            throw new IOException(error);
        } finally {
            compressed.delete();
            raw.delete();
        }
    }

    static long copy(InputStream input, OutputStream output, long limit) throws IOException {
        byte[] buffer = new byte[65536];
        long total = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > limit) throw new IOException("Input exceeds expected size");
            output.write(buffer, 0, read);
        }
        return total;
    }

    static String languageName(String code) {
        switch (code) {
            case "auto": return "خودکار";
            case "fa": return "فارسی";
            case "en": return "English";
            case "ku-Sorani": return "کوردیی سۆرانی";
            case "ku-Kurmanji": return "Kurmancî";
            default:
                Locale language = Locale.forLanguageTag(code);
                return language.getDisplayName(language);
        }
    }
}
