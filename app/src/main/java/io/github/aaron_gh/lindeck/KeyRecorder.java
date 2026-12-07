package io.github.aaron_gh.lindeck;

import android.app.Activity;
import android.view.KeyEvent;

import androidx.appcompat.app.AlertDialog;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.List;

/**
 * Records one key and the keys held with it, through LinDeck Keyboard when it runs (so Meta,
 * Alt+Tab and Back arrive too), otherwise through the dialog's key events.
 */
final class KeyRecorder {
    interface Result {
        void onKey(int key, int[] with);
    }

    private KeyRecorder() {
    }

    /** Shows the dialog; the caller clears {@link KeyForwardService#captureListener} in onPause. */
    static AlertDialog record(Activity activity, int message, Result result) {
        AlertDialog[] dialog = new AlertDialog[1];
        dialog[0] = new MaterialAlertDialogBuilder(activity)
                .setMessage(message)
                .setNegativeButton(R.string.cancel, null)
                .setOnDismissListener(d -> {
                    KeyForwardService.captureListener = null;
                    dialog[0] = null;
                })
                .show();
        AlertDialog shown = dialog[0];
        KeyForwardService.captureListener = (code, held) -> {
            if (dialog[0] != null) dialog[0].dismiss();
            result.onKey(code, held);
        };
        shown.setOnKeyListener((d, keyCode, event) -> {
            if (KeyForwardService.isRunning()) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                int code = KeyCodes.evdev(event);
                if (code != 0 && !KeyCodes.isModifier(code)) {
                    List<Integer> with = new ArrayList<>();
                    if (event.isCtrlPressed()) with.add(KeyCodes.LEFTCTRL);
                    if (event.isShiftPressed()) with.add(KeyCodes.LEFTSHIFT);
                    if (event.isAltPressed()) with.add(KeyCodes.LEFTALT);
                    if (event.isMetaPressed()) with.add(KeyCodes.LEFTMETA);
                    int[] w = new int[with.size()];
                    for (int i = 0; i < w.length; i++) w[i] = with.get(i);
                    shown.dismiss();
                    result.onKey(code, w);
                    return true;
                }
            }
            return false;
        });
        return shown;
    }

    /** The keyboard capture shortcuts, such as "Left Super+Grave or Right Super+Grave"; "" for none. */
    static String captureShortcuts(android.content.Context c, InputConfig config) {
        StringBuilder names = new StringBuilder();
        for (Binding b : config.captureShortcuts()) {
            if (names.length() > 0) names.append(c.getString(R.string.shortcut_separator));
            names.append(name(b.key, b.with));
        }
        return names.toString();
    }

    /** "Left Super+Grave". */
    static String name(int key, int[] with) {
        StringBuilder sb = new StringBuilder();
        for (int w : with) sb.append(KeyCodes.name(w)).append('+');
        return sb.append(KeyCodes.name(key)).toString();
    }
}
