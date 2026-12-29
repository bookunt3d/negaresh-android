package app.negaresh;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.Toast;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

final class FloatingTranslation {
    private static final String ENABLED = "floatTranslate";
    private static final String SOURCE = "floatTranslateSource";
    private static final String TARGET = "floatTranslateTarget";

    final String speech;
    final String source;
    final String target;

    private FloatingTranslation(String speech, String source, String target) {
        this.speech = speech;
        this.source = source;
        this.target = target;
    }

    static boolean preference(String key) { return ENABLED.equals(key) || SOURCE.equals(key) || TARGET.equals(key); }

    static FloatingTranslation read(Context context) {
        SharedPreferences prefs = DictationSetup.preferences(context);
        if (!prefs.getBoolean(ENABLED, false)) return null;
        String speech = prefs.getString(SOURCE, "en");
        String source = TranslationModels.language(speech);
        String target = TranslationModels.language(prefs.getString(TARGET, TranslationModels.PERSIAN));
        if (source == null || target == null || source.equals(target)) return null;
        return new FloatingTranslation(speech, source, target);
    }

    static void settings(Activity activity) {
        Ui ui = new Ui(activity);
        SharedPreferences prefs = DictationSetup.preferences(activity);
        List<String> speech = new ArrayList<>();
        try {
            for (String code : new ModelPacks(activity).languages()) {
                if (TranslationModels.language(code) != null) speech.add(code);
            }
        } catch (IOException error) {
            speech.add("en");
            speech.add("fa");
        }
        List<String> targets = new TranslationModels().languages;
        LinearLayout page = ui.column();
        page.setLayoutDirection(android.view.View.LAYOUT_DIRECTION_RTL);
        page.setPadding(ui.dp(18), ui.dp(8), ui.dp(18), ui.dp(8));
        CheckBox enabled = new CheckBox(activity);
        enabled.setText("درج ترجمه با دکمهٔ شناور");
        enabled.setTypeface(Ui.font(activity, "Regular"));
        enabled.setChecked(prefs.getBoolean(ENABLED, false));
        page.addView(enabled);
        page.addView(ui.label("زبان گفتار", 14, ui.ink, true));
        Spinner from = addSpinner(activity, page, speech, prefs.getString(SOURCE, "en"));
        page.addView(ui.label("زبان متن مقصد", 14, ui.ink, true));
        Spinner to = addSpinner(activity, page, targets, prefs.getString(TARGET, TranslationModels.PERSIAN));
        page.addView(ui.label("مدل لازم در اولین استفاده دریافت می‌شود. در این حالت دکمهٔ شناور بنفش می‌شود.",
                13, ui.muted, false));

        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle("ترجمه در تایپ شناور")
                .setView(page).setNegativeButton("انصراف", null).setPositiveButton("ذخیره", null).create();
        dialog.setOnShowListener(which -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String spoken = speech.get(from.getSelectedItemPosition());
            String target = targets.get(to.getSelectedItemPosition());
            if (enabled.isChecked() && target.equals(TranslationModels.language(spoken))) {
                Toast.makeText(activity, "زبان گفتار و زبان ترجمه باید متفاوت باشند.", Toast.LENGTH_SHORT).show();
                return;
            }
            prefs.edit().putBoolean(ENABLED, enabled.isChecked()).putString(SOURCE, spoken)
                    .putString(TARGET, target).apply();
            dialog.dismiss();
        }));
        dialog.show();
    }

    private static Spinner addSpinner(Activity activity, LinearLayout page, List<String> codes, String value) {
        String[] names = new String[codes.size()];
        for (int i = 0; i < names.length; i++) names[i] = TranslationModels.label(codes.get(i));
        Spinner spinner = new Spinner(activity);
        ArrayAdapter<String> options = new ArrayAdapter<>(activity, android.R.layout.simple_spinner_item, names);
        options.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(options);
        spinner.setSelection(Math.max(0, codes.indexOf(value)));
        page.addView(spinner);
        return spinner;
    }
}
