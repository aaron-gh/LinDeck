package io.github.aaron_gh.lindeck;

import android.os.Bundle;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;

import androidx.appcompat.app.AppCompatActivity;

/**
 * Text field typed with Android's keyboard layout, input methods and dictation; Send types the text
 * in the session. Keyboard capture pauses while it is open.
 */
public class TypeTextActivity extends AppCompatActivity {
    static volatile boolean showing;

    private EditText field;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(R.string.type_text);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        field = new EditText(this);
        field.setHint(R.string.type_text_hint);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        field.setImeOptions(EditorInfo.IME_ACTION_SEND);
        field.setOnEditorActionListener((v, id, ev) -> {
            if (id == EditorInfo.IME_ACTION_SEND) {
                send(false);
                return true;
            }
            return false;
        });
        root.addView(field);
        root.addView(button(R.string.send, () -> send(false)));
        root.addView(button(R.string.send_enter, () -> send(true)));
        root.addView(button(R.string.cancel, this::finish));
        setContentView(root);
        field.requestFocus();
    }

    private Button button(int label, Runnable r) {
        Button b = new Button(this);
        b.setText(label);
        b.setOnClickListener(v -> r.run());
        return b;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        // Enter on a hardware keyboard sends; Shift+Enter adds a line.
        if (event.getKeyCode() == KeyEvent.KEYCODE_ENTER && field.hasFocus() && !event.isShiftPressed()) {
            if (event.getAction() == KeyEvent.ACTION_UP) send(false);
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private void send(boolean enter) {
        String text = field.getText().toString();
        if (enter) text += "\n";
        if (!text.isEmpty()) {
            if (KeyBridge.connected()) KeyBridge.sendText(text);
            else InputController.get(this).announce(getString(R.string.no_session));
        }
        finish();
    }

    @Override
    protected void onResume() {
        super.onResume();
        showing = true;
        SandFlyKeys.update();
    }

    @Override
    protected void onPause() {
        showing = false;
        SandFlyKeys.update();
        super.onPause();
    }
}
