package app.negaresh;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

public final class ProcessTranslationActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Intent request = getIntent();
        if (!Intent.ACTION_PROCESS_TEXT.equals(request.getAction())) {
            finish();
            return;
        }
        CharSequence text = request.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT);
        boolean readOnly = request.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true);
        TranslationSheet.show(this, text, null, "متن انتخابی", readOnly ? null : result -> {
            setResult(RESULT_OK, new Intent().putExtra(Intent.EXTRA_PROCESS_TEXT, result));
        }, this::finish);
    }
    @Override protected void onDestroy() {
        TranslationSheet.dismiss(this);
        super.onDestroy();
    }
}
