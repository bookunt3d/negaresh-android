package app.negaresh;

import android.content.Context;
import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.common.model.RemoteModelManager;
import com.google.mlkit.nl.translate.TranslateLanguage;
import com.google.mlkit.nl.translate.TranslateRemoteModel;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

final class TranslationModels {
    static final String PERSIAN = "fa";
    final List<String> languages;

    TranslationModels() {
        List<String> codes = new ArrayList<>(TranslateLanguage.getAllLanguages());
        codes.sort((a, b) -> label(a).compareTo(label(b)));
        if (codes.remove(PERSIAN)) codes.add(0, PERSIAN);
        languages = Collections.unmodifiableList(codes);
    }

    static String label(String code) {
        if ("en".equals(code)) return "انگلیسی";
        if (PERSIAN.equals(code)) return "فارسی";
        String name = Locale.forLanguageTag(code).getDisplayLanguage(Locale.forLanguageTag("fa"));
        return name.isEmpty() ? code : name;
    }

    static String language(String code) {
        return code == null ? null : TranslateLanguage.fromLanguageTag(code);
    }

    static Translator client(String source, String target) {
        return Translation.getClient(new TranslatorOptions.Builder()
                .setSourceLanguage(source).setTargetLanguage(target).build());
    }

    static DownloadConditions conditions(Context context) {
        return DictationSetup.preferences(context).getBoolean("translationWifi", false)
                ? new DownloadConditions.Builder().requireWifi().build() : new DownloadConditions.Builder().build();
    }

    static Task<Set<TranslateRemoteModel>> installed() {
        return RemoteModelManager.getInstance().getDownloadedModels(TranslateRemoteModel.class);
    }

    static Task<Void> download(Context context, String language) {
        return RemoteModelManager.getInstance().download(new TranslateRemoteModel.Builder(language).build(), conditions(context));
    }

    static Task<Void> delete(String language) {
        return RemoteModelManager.getInstance().deleteDownloadedModel(new TranslateRemoteModel.Builder(language).build());
    }

    static <T> T await(Task<T> task, AtomicBoolean cancelled) throws Exception {
        while (!cancelled.get()) {
            try { return Tasks.await(task, 300, TimeUnit.MILLISECONDS); }
            catch (TimeoutException ignored) { /* Recheck the cancellation signal. */ }
        }
        throw new IOException("Cancelled");
    }
}
