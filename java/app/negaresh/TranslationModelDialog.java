package app.negaresh;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.Toast;
import com.google.mlkit.nl.translate.TranslateRemoteModel;
import java.util.ArrayList;
import java.util.List;

final class TranslationModelDialog {
    static void show(Activity activity) {
        TranslationModels.installed().addOnCompleteListener(activity, task -> {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            TranslationModels models = new TranslationModels();
            List<String> installed = new ArrayList<>();
            if (task.isSuccessful()) for (TranslateRemoteModel model : task.getResult()) {
                installed.add(model.getLanguage());
            }
            new AlertDialog.Builder(activity).setTitle("مدل‌های ترجمه · Google ML Kit")
                    .setMessage(installed.isEmpty() ? "مدلی دریافت نشده است. هر مدل زبانی حدود ۳۰ مگابایت است."
                            : "مدل‌های دریافت‌شده\n" + android.text.TextUtils.join("، ", labels(installed)))
                    .setPositiveButton("دریافت مدل", (d, w) -> choose(activity, models.languages, false))
                    .setNeutralButton("حذف مدل", (d, w) -> {
                        if (installed.isEmpty()) toast(activity, "مدلی برای حذف وجود ندارد.");
                        else choose(activity, installed, true);
                    })
                    .setNegativeButton("بستن", null).show();
        });
    }

    private static void choose(Activity activity, List<String> languages, boolean remove) {
        new AlertDialog.Builder(activity).setTitle(remove ? "حذف مدل" : "دریافت مدل")
                .setItems(labels(languages), (dialog, index) -> {
                    String code = languages.get(index);
                    if (remove) new AlertDialog.Builder(activity)
                            .setMessage("مدل " + TranslationModels.label(code) + " از دستگاه حذف شود؟")
                            .setNegativeButton("انصراف", null)
                            .setPositiveButton("حذف", (confirmation, button) -> TranslationModels.delete(code)
                                    .addOnCompleteListener(activity, task -> toast(activity, task.isSuccessful()
                                            ? "مدل حذف شد." : "حذف مدل ممکن نبود."))).show();
                    else {
                        toast(activity, "در حال دریافت مدل " + TranslationModels.label(code) + "…");
                        TranslationModels.download(activity, code).addOnCompleteListener(activity,
                                task -> toast(activity, task.isSuccessful() ? "مدل برای استفادهٔ آفلاین آماده است."
                                        : "دریافت مدل ممکن نبود. اتصال اینترنت و تنظیمات دانلود را بررسی کن."));
                    }
                }).setNegativeButton("بازگشت", null).show();
    }

    private static String[] labels(List<String> codes) {
        String[] result = new String[codes.size()];
        for (int i = 0; i < result.length; i++) result[i] = TranslationModels.label(codes.get(i));
        return result;
    }

    private static void toast(Activity activity, String message) {
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show();
    }
}
