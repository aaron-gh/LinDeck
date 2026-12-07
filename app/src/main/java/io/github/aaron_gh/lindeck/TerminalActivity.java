package io.github.aaron_gh.lindeck;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.materialswitch.MaterialSwitch;

import java.util.List;

/**
 * A root shell in the chosen distribution (Terminal) with its output as a list of lines. Enter runs
 * the command or sends the line to the running command; Up and Down go through the command history;
 * Ctrl+C interrupts and Ctrl+D in the empty field ends the command's input.
 * New output is read by the Android screen reader. Keyboard capture pauses while it is open.
 */
public class TerminalActivity extends AppCompatActivity implements Terminal.Listener {
    static volatile boolean showing;

    static final String PREF_READ_OUTPUT = "terminal_read_output";
    /** New output is read after this much time without more, or at the latest this long after the first. */
    private static final long READ_QUIET_MS = 300;
    private static final long READ_MAX_WAIT_MS = 1000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable read = this::readNewOutput;
    private Terminal terminal;
    private LogList output;
    private TextView status;
    private EditText field;
    private Button startEnd;
    private MaterialSwitch readOutput;
    private long unreadSince;
    /** Position in the command history while going through it, or -1. */
    private int historyIndex = -1;
    /** The text typed before going through the history. */
    private String draft = "";
    /** Starts a shell when the screen opens without one. */
    private boolean startShell;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(R.string.terminal);
        terminal = Terminal.get(this);
        int pad = Ui.dp(this, 16);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        status = new TextView(this);
        status.setPadding(pad, pad / 2, pad, pad / 2);
        root.addView(status);

        RecyclerView list = new RecyclerView(this);
        list.setClipToPadding(false);
        root.addView(list, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        output = new LogList(list, terminal::tail);

        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setPadding(pad, 0, pad, pad / 2);
        field = new EditText(this);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setImeOptions(EditorInfo.IME_ACTION_SEND | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        field.setTypeface(android.graphics.Typeface.MONOSPACE);
        field.setOnEditorActionListener((v, id, e) -> {
            if (id == EditorInfo.IME_ACTION_SEND) {
                submit();
                return true;
            }
            return false;
        });
        controls.addView(field);
        controls.addView(row(Ui.button(this, getString(R.string.terminal_interrupt), this::interrupt),
                Ui.button(this, getString(R.string.terminal_history), this::chooseFromHistory)));
        startEnd = Ui.button(this, getString(R.string.terminal_end), () -> {
            if (terminal.state() == Terminal.State.STOPPED) terminal.start();
            else terminal.end();
        });
        controls.addView(row(startEnd, Ui.button(this, getString(R.string.terminal_copy), this::copyOutput)));
        readOutput = new MaterialSwitch(this);
        readOutput.setText(R.string.terminal_read_output);
        readOutput.setMinHeight(Ui.dp(this, 48));
        readOutput.setChecked(Settings.prefs(this).getBoolean(PREF_READ_OUTPUT, true));
        readOutput.setOnCheckedChangeListener((b, on) -> Settings.prefs(this).edit().putBoolean(PREF_READ_OUTPUT, on).apply());
        controls.addView(readOutput);
        root.addView(controls);
        setContentView(root);

        startShell = savedInstanceState == null;
        field.requestFocus();
    }

    private LinearLayout row(Button a, Button b) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        lp.setMarginEnd(Ui.dp(this, 8));
        row.addView(a, lp);
        row.addView(b, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        return row;
    }

    @Override
    protected void onStart() {
        super.onStart();
        terminal.addListener(this);
        // Output from while the screen was closed is in the list, not read out.
        terminal.markRead();
        output.refresh();
        output.scrollToEnd();
        update();
        if (startShell) {
            startShell = false;
            if (terminal.state() == Terminal.State.STOPPED) terminal.start();
        }
    }

    @Override
    protected void onStop() {
        terminal.removeListener(this);
        main.removeCallbacks(read);
        unreadSince = 0;
        super.onStop();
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

    @Override
    public void onTerminalChanged() {
        output.refresh();
        update();
        long now = SystemClock.uptimeMillis();
        if (unreadSince == 0) unreadSince = now;
        main.removeCallbacks(read);
        main.postAtTime(read, Math.min(now + READ_QUIET_MS, unreadSince + READ_MAX_WAIT_MS));
    }

    private void readNewOutput() {
        unreadSince = 0;
        String text = terminal.takeUnread().strip();
        if (!text.isEmpty() && readOutput.isChecked()) InputController.get(this).announce(text);
    }

    private void update() {
        Terminal.State s = terminal.state();
        String text;
        switch (s) {
            case STARTING:
                text = getString(R.string.terminal_state_starting);
                break;
            case READY:
                text = getString(R.string.terminal_state_ready, terminal.cwd());
                break;
            case RUNNING:
                text = getString(R.string.terminal_state_running, terminal.runningCommand());
                break;
            case MORE:
                text = getString(R.string.terminal_state_more);
                break;
            default:
                text = getString(R.string.terminal_state_stopped);
        }
        if (!text.contentEquals(status.getText())) status.setText(text);
        field.setHint(s == Terminal.State.RUNNING ? R.string.terminal_input : R.string.terminal_command);
        startEnd.setText(s == Terminal.State.STOPPED ? R.string.terminal_start : R.string.terminal_end);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (field.hasFocus()) {
            int code = e.getKeyCode();
            boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
            if ((code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) && !e.isShiftPressed()) {
                if (down && e.getRepeatCount() == 0) submit();
                return true;
            }
            if ((code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) && e.hasNoModifiers()) {
                if (down) browseHistory(code == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1);
                return true;
            }
            if (code == KeyEvent.KEYCODE_C && e.isCtrlPressed() && field.getSelectionStart() == field.getSelectionEnd()) {
                if (down && e.getRepeatCount() == 0) interrupt();
                return true;
            }
            if (code == KeyEvent.KEYCODE_D && e.isCtrlPressed() && field.length() == 0 && terminal.onTerminal()) {
                if (down && e.getRepeatCount() == 0) terminal.endOfInput();
                return true;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    private void submit() {
        String text = field.getText().toString();
        historyIndex = -1;
        draft = "";
        field.setText("");
        terminal.send(text);
    }

    /** At the prompt, clears the field; while a command runs, interrupts it. */
    private void interrupt() {
        historyIndex = -1;
        field.setText("");
        Terminal.State s = terminal.state();
        if (s == Terminal.State.RUNNING || s == Terminal.State.MORE) terminal.interrupt();
    }

    private void browseHistory(int step) {
        List<String> history = terminal.history();
        if (history.isEmpty()) return;
        int i = (historyIndex < 0 ? history.size() : historyIndex) + step;
        if (i < 0) return;
        if (historyIndex < 0) {
            if (step > 0) return;
            draft = field.getText().toString();
        }
        if (i >= history.size()) {
            historyIndex = -1;
            setField(draft);
        } else {
            historyIndex = i;
            setField(history.get(i));
        }
    }

    private void chooseFromHistory() {
        List<String> history = terminal.history();
        if (history.isEmpty()) {
            Toast.makeText(this, R.string.terminal_history_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        String[] items = new String[history.size()];
        for (int i = 0; i < items.length; i++) items[i] = history.get(history.size() - 1 - i);
        Ui.choose(this, getString(R.string.terminal_history), items, which -> {
            historyIndex = -1;
            setField(items[which]);
            field.requestFocus();
        });
    }

    private void setField(String text) {
        field.setText(text);
        field.setSelection(text.length());
    }

    private void copyOutput() {
        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("LinDeck terminal", terminal.allText()));
        Toast.makeText(this, R.string.terminal_copied, Toast.LENGTH_SHORT).show();
    }
}
