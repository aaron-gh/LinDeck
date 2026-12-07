package io.github.aaron_gh.lindeck;

import android.app.Activity;
import android.os.Bundle;

/**
 * No content: takes input focus for a moment, which Android requires to read the clipboard, gives the
 * clipboard to {@link ClipboardSync} and finishes. Started when keyboard capture turns on.
 */
public class ClipboardActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().getDecorView().setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        // Without focus (another window keeps it): finishes anyway.
        getWindow().getDecorView().postDelayed(this::close, 1000);
    }

    @Override
    protected void onPause() {
        super.onPause();
        close();
    }

    private void close() {
        if (isFinishing()) return;
        finish();
        overridePendingTransition(0, 0);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus) return;
        ClipboardSync.fromAndroid(this);
        close();
    }
}
