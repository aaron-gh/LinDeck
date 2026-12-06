package io.github.aaron_gh.lindeck;

import android.content.Context;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.function.Consumer;

/** Small helpers for screens built in code. */
final class Ui {
    private Ui() {
    }

    static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(c, 16);
        l.setPadding(pad, pad, pad, pad);
        return l;
    }

    static ScrollView scroll(Context c, View child) {
        ScrollView s = new ScrollView(c);
        s.setFitsSystemWindows(true);
        s.addView(child);
        return s;
    }

    static TextView heading(Context c, CharSequence text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setAccessibilityHeading(true);
        t.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleMedium);
        t.setPadding(0, dp(c, 16), 0, dp(c, 4));
        return t;
    }

    static TextView text(Context c, CharSequence text) {
        TextView t = new TextView(c);
        t.setText(text);
        return t;
    }

    static Button button(Context c, CharSequence label, Runnable r) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(v -> r.run());
        return b;
    }

    static void ask(Context c, int title, String value, int inputType, Consumer<String> done) {
        EditText field = new EditText(c);
        field.setText(value);
        field.setInputType(inputType == 0 ? InputType.TYPE_CLASS_TEXT : inputType);
        field.setSelectAllOnFocus(true);
        int pad = dp(c, 20);
        LinearLayout box = new LinearLayout(c);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(field, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        new MaterialAlertDialogBuilder(c)
                .setTitle(title)
                .setView(box)
                .setPositiveButton(android.R.string.ok, (d, w) -> done.accept(field.getText().toString()))
                .setNegativeButton(R.string.cancel, null)
                .show();
        field.requestFocus();
    }

    static void choose(Context c, CharSequence title, String[] items, Consumer<Integer> done) {
        new MaterialAlertDialogBuilder(c)
                .setTitle(title)
                .setItems(items, (d, which) -> done.accept(which))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    static int dp(Context c, int dp) {
        return (int) (dp * c.getResources().getDisplayMetrics().density);
    }
}
