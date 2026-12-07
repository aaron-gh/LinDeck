package io.github.aaron_gh.lindeck;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The Terminal screen's shell: an interactive root bash in the chosen distribution on a
 * pseudo-terminal (terminal-pty.py), or reading a pipe when the distribution has no Python
 * (terminal-rc.sh). Its output is kept as lines; the last line can be open (no line
 * end yet), such as the prompt or a question. The shell runs until it exits or is ended, also while
 * the screen is closed. Stopping a session doesn't end it (ProcessKiller leaves {@link #processTree}).
 */
final class Terminal {
    enum State { STOPPED, STARTING, READY, RUNNING, MORE }

    interface Listener {
        /** On the main thread. */
        void onTerminalChanged();
    }

    private static final int KEEP = 2000;
    private static final int HISTORY = 500;
    private static final char MARKER = '\u001e';
    private static Terminal instance;

    private final Context app;
    private final File historyFile;
    private final List<String> history = new ArrayList<>();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> new Thread(r, "terminal input"));

    private final ArrayDeque<String> lines = new ArrayDeque<>();
    /** Parallel to lines: true for lines with typed input, which are not read out. */
    private final ArrayDeque<Boolean> inputLines = new ArrayDeque<>();
    /** The open last line. */
    private final StringBuilder open = new StringBuilder();
    /** Sequence number of the open line: the number of lines completed. */
    private long count;
    /** Read out up to this line and character. */
    private long readSeq;
    private int readOffset;

    private State state = State.STOPPED;
    private String cwd = "";
    private String running = "";
    private boolean commandSent;
    private Process process;
    private volatile int shellPid;
    /** The shell runs on a terminal: Ctrl+C and Ctrl+D are sent as characters. */
    private volatile boolean tty;
    /** The line last sent, with its line end, while output can still be its echo; or null. */
    private String echo;
    /** Characters of echo matched so far; held back until it is clear whether they are the echo. */
    private int echoMatched;
    /** Input typed before the shell started. */
    private final StringBuilder pending = new StringBuilder();
    private boolean notifyPosted;

    // Output parser state.
    private StringBuilder marker;
    private boolean pendingCr;
    /** 0: none; 1: after ESC; 2: in CSI; 3: in OSC; 4: skip one character. */
    private int escape;

    private Terminal(Context c) {
        app = c.getApplicationContext();
        Log.open(new Paths(app).logs);
        historyFile = new File(app.getFilesDir(), "terminal-history");
        try {
            if (historyFile.isFile()) history.addAll(Files.readAllLines(historyFile.toPath(), StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    static synchronized Terminal get(Context c) {
        if (instance == null) instance = new Terminal(c);
        return instance;
    }

    void addListener(Listener l) {
        listeners.add(l);
    }

    void removeListener(Listener l) {
        listeners.remove(l);
    }

    synchronized State state() {
        return state;
    }

    synchronized String cwd() {
        return cwd;
    }

    synchronized String runningCommand() {
        return running;
    }

    /** The lines, with the open line last if it has text. */
    synchronized Log.Tail tail() {
        List<String> out = new ArrayList<>(lines);
        if (open.length() > 0) out.add(open.toString());
        return new Log.Tail(count - lines.size(), out);
    }

    synchronized String allText() {
        StringBuilder b = new StringBuilder(String.join("\n", lines));
        if (open.length() > 0) b.append(b.length() > 0 ? "\n" : "").append(open);
        return b.toString();
    }

    /** Commands entered at the prompt, oldest first. */
    synchronized List<String> history() {
        return new ArrayList<>(history);
    }

    /** Output not read out yet, without typed input; marks it read. */
    synchronized String takeUnread() {
        StringBuilder b = new StringBuilder();
        long seq = count - lines.size();
        java.util.Iterator<Boolean> input = inputLines.iterator();
        for (String line : lines) {
            boolean typed = input.next();
            if (seq >= readSeq && !typed) {
                b.append(seq == readSeq ? line.substring(Math.min(readOffset, line.length())) : line).append('\n');
            }
            seq++;
        }
        if (open.length() > 0) b.append(count == readSeq ? open.substring(Math.min(readOffset, open.length())) : open);
        markRead();
        return b.toString();
    }

    synchronized void markRead() {
        readSeq = count;
        readOffset = open.length();
    }

    void start() {
        Paths paths = new Paths(app);
        synchronized (this) {
            if (state != State.STOPPED) return;
            if (!paths.rootfsInstalled()) {
                addLine(app.getString(R.string.terminal_not_installed, paths.distribution.label), false);
                changed();
                return;
            }
            state = State.STARTING;
            addLine(app.getString(R.string.terminal_started, paths.distribution.label), false);
            changed();
        }
        new Thread(() -> run(paths), "terminal").start();
    }

    private void run(Paths paths) {
        Process p;
        try {
            PulseServer.copyAssetDir(app.getAssets(), "distro", paths.distroScripts);
            FakeProc.write(paths.fakeProc);
            Map<String, String> env = new HashMap<>();
            if (SessionService.state() == SessionService.State.RUNNING) {
                env.put("DISPLAY", ":1");
                env.put("XAUTHORITY", "/home/user/.Xauthority");
            }
            String[] shell = {"/bin/bash", "--noediting", "--rcfile", "/run/lindeck/distro/terminal-rc.sh", "-i"};
            if (hasPython(paths)) {
                String[] argv = new String[shell.length + 2];
                argv[0] = "/usr/bin/python3";
                argv[1] = "/run/lindeck/distro/terminal-pty.py";
                System.arraycopy(shell, 0, argv, 2, shell.length);
                shell = argv;
            }
            p = new Proot(paths).command(true, env, shell).start();
        } catch (IOException e) {
            synchronized (this) {
                addLine(app.getString(R.string.terminal_start_failed, e.getMessage()), false);
                state = State.STOPPED;
                pending.setLength(0);
                changed();
            }
            return;
        }
        synchronized (this) {
            process = p;
            if (pending.length() > 0) write(pending.toString());
            pending.setLength(0);
            changed();
        }
        Log.line("Terminal: shell started");
        char[] buf = new char[8192];
        try (InputStreamReader r = new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8)) {
            int n;
            while ((n = r.read(buf)) > 0) {
                synchronized (this) {
                    feed(buf, n);
                    changed();
                }
            }
        } catch (IOException ignored) {
        }
        int status;
        try {
            status = p.waitFor();
        } catch (InterruptedException e) {
            status = -1;
        }
        Log.line("Terminal: shell exited with status " + status);
        synchronized (this) {
            if (open.length() > 0) addLine(open.toString(), false);
            open.setLength(0);
            addLine(app.getString(R.string.terminal_exited, status), false);
            process = null;
            shellPid = 0;
            tty = false;
            echo = null;
            echoMatched = 0;
            state = State.STOPPED;
            running = "";
            marker = null;
            pendingCr = false;
            escape = 0;
            changed();
        }
    }

    /**
     * Sends a line to the shell: a command at the prompt, or input for the running command. It is
     * added to the open line, such as the prompt, as a terminal shows it. Without a shell, starts one
     * and sends the line to it once it runs.
     */
    synchronized void send(String text) {
        if (state == State.STOPPED) {
            start();
            if (state == State.STOPPED) return;
        }
        boolean command = state == State.READY || state == State.STARTING;
        if (command && !text.isBlank()) {
            if (history.isEmpty() || !history.get(history.size() - 1).equals(text)) {
                history.add(text);
                while (history.size() > HISTORY) history.remove(0);
                saveHistory();
            }
        }
        if (state == State.READY && !text.isBlank()) {
            state = State.RUNNING;
            running = text;
            commandSent = true;
        } else if (state == State.MORE) {
            state = State.RUNNING;
            commandSent = true;
        }
        String line = open + text;
        open.setLength(0);
        addLine(line, true);
        // Programs that read lines with readline write them again.
        echo = text.isEmpty() ? null : text + "\n";
        echoMatched = 0;
        if (process != null) write(text + "\n");
        else pending.append(text).append('\n');
        changed();
    }

    /**
     * Ctrl+C. Without a terminal, sends SIGINT to the shell and the processes it started, as a
     * terminal does to the foreground process group: the command and the rest of its command line end.
     */
    void interrupt() {
        if (tty) {
            synchronized (this) {
                write("\u0003");
            }
            return;
        }
        int pid = shellPid;
        if (pid == 0) return;
        List<Integer> pids = descendants(pid);
        pids.add(pid);
        for (int child : pids) {
            try {
                Os.kill(child, OsConstants.SIGINT);
            } catch (ErrnoException ignored) {
            }
        }
    }

    /** Ctrl+D: on a terminal, ends the input of the running command. */
    void endOfInput() {
        if (!tty) return;
        synchronized (this) {
            write("\u0004");
        }
    }

    synchronized boolean onTerminal() {
        return tty;
    }

    /** /usr/bin/python3, often a link to a path that only exists in the distribution. */
    private static boolean hasPython(Paths paths) {
        return Files.exists(new File(paths.rootfs, "usr/bin/python3").toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS);
    }

    /** Ends the shell and the processes it started. */
    void end() {
        Process p;
        int pid;
        synchronized (this) {
            p = process;
            pid = shellPid;
        }
        if (p == null) return;
        if (pid != 0) {
            for (int child : descendants(pid)) {
                try {
                    Os.kill(child, OsConstants.SIGKILL);
                } catch (ErrnoException ignored) {
                }
            }
        }
        p.destroy();
    }

    /**
     * The shell's processes: what the shell started, the shell, and its parents up to LinDeck (the
     * terminal helper and proot), for ProcessKiller to leave running.
     */
    static Set<Integer> processTree() {
        Terminal t;
        synchronized (Terminal.class) {
            t = instance;
        }
        int pid = t == null ? 0 : t.shellPid;
        if (pid == 0) return Collections.emptySet();
        Map<Integer, Integer> parents = parents();
        Set<Integer> out = new HashSet<>(descendants(pid, parents));
        out.add(pid);
        int me = android.os.Process.myPid();
        Integer parent = parents.get(pid);
        while (parent != null && parent > 1 && parent != me && out.add(parent)) parent = parents.get(parent);
        return out;
    }

    private void write(String text) {
        Process p = process;
        if (p == null) return;
        OutputStream out = p.getOutputStream();
        writer.execute(() -> {
            try {
                out.write(text.getBytes(StandardCharsets.UTF_8));
                out.flush();
            } catch (IOException ignored) {
            }
        });
    }

    private void saveHistory() {
        List<String> copy = new ArrayList<>(history);
        writer.execute(() -> {
            try {
                Files.write(historyFile.toPath(), copy, StandardCharsets.UTF_8);
            } catch (IOException ignored) {
            }
        });
    }

    private void addLine(String text, boolean input) {
        lines.addLast(text);
        inputLines.addLast(input);
        count++;
        while (lines.size() > KEEP) {
            lines.removeFirst();
            inputLines.removeFirst();
        }
    }

    private void completeOpen() {
        String text = open.toString();
        open.setLength(0);
        // bash -i without a terminal reports that it has no job control.
        if (shellPid == 0 && (text.startsWith("bash: cannot set terminal process group")
                || text.startsWith("bash: no job control in this shell"))) {
            return;
        }
        addLine(text, false);
    }

    private void feed(char[] buf, int n) {
        for (int i = 0; i < n; i++) {
            char c = buf[i];
            if (echo != null) {
                // A terminal ends lines with \r\n.
                if (c == '\r' && echo.charAt(echoMatched) == '\n') continue;
                if (c == echo.charAt(echoMatched)) {
                    if (++echoMatched == echo.length()) echo = null;
                    continue;
                }
                String held = echo.substring(0, echoMatched);
                echo = null;
                feed(held.toCharArray(), held.length());
            }
            if (marker != null) {
                if (c == '\r') continue;
                if (c == '\n') {
                    String m = marker.toString();
                    marker = null;
                    onMarker(m);
                } else {
                    marker.append(c);
                }
                continue;
            }
            if (escape != 0) {
                escape(c);
                continue;
            }
            if (pendingCr) {
                pendingCr = false;
                // A carriage return without a line end: the line is written again (progress).
                if (c != '\n') {
                    open.setLength(0);
                    if (readSeq == count) readOffset = 0;
                }
            }
            switch (c) {
                case MARKER:
                    if (open.length() > 0) completeOpen();
                    marker = new StringBuilder();
                    break;
                case '\n':
                    completeOpen();
                    break;
                case '\r':
                    pendingCr = true;
                    break;
                case '\u001b':
                    escape = 1;
                    break;
                case '\b':
                    if (open.length() > 0) open.setLength(open.length() - 1);
                    break;
                case '\t':
                    open.append(c);
                    break;
                default:
                    if (c >= ' ' && c != '\u007f') open.append(c);
            }
        }
    }

    /** Leaves out escape sequences: CSI, OSC and two- or three-character sequences. */
    private void escape(char c) {
        switch (escape) {
            case 1:
                escape = c == '[' ? 2 : c == ']' ? 3 : "()*+#%".indexOf(c) >= 0 ? 4 : 0;
                break;
            case 2:
                if (c >= '@' && c <= '~') escape = 0;
                break;
            case 3:
                if (c == '\u0007') escape = 0;
                else if (c == '\u001b') escape = 4;
                break;
            default:
                escape = 0;
        }
    }

    private void onMarker(String m) {
        if (m.startsWith("pid ")) {
            try {
                String[] parts = m.split(" ");
                shellPid = Integer.parseInt(parts[1]);
                tty = parts.length > 2 && parts[2].equals("tty");
            } catch (NumberFormatException ignored) {
            }
        } else if (m.startsWith("prompt ")) {
            String[] parts = m.split(" ", 3);
            if (commandSent && parts.length > 1 && !"0".equals(parts[1])) {
                addLine(app.getString(R.string.terminal_exit_status, parts[1]), false);
            }
            commandSent = false;
            cwd = parts.length > 2 ? parts[2] : "";
            state = State.READY;
            running = "";
            open.append(cwd).append("# ");
        } else if (m.equals("more")) {
            state = State.MORE;
            open.append("> ");
        }
    }

    /** Tells listeners once per main loop turn. Holds the lock. */
    private void changed() {
        if (notifyPosted) return;
        notifyPosted = true;
        main.post(() -> {
            synchronized (this) {
                notifyPosted = false;
            }
            for (Listener l : listeners) l.onTerminalChanged();
        });
    }

    private static Map<Integer, Integer> parents() {
        Map<Integer, Integer> parents = new HashMap<>();
        File[] entries = new File("/proc").listFiles();
        if (entries == null) return parents;
        for (File f : entries) {
            int pid;
            try {
                pid = Integer.parseInt(f.getName());
            } catch (NumberFormatException e) {
                continue;
            }
            try {
                String stat = new String(Files.readAllBytes(new File(f, "stat").toPath()), StandardCharsets.UTF_8);
                // pid (comm) state ppid ...; comm can hold spaces and parentheses.
                String[] rest = stat.substring(stat.lastIndexOf(')') + 2).split(" ");
                parents.put(pid, Integer.parseInt(rest[1]));
            } catch (IOException | RuntimeException ignored) {
            }
        }
        return parents;
    }

    private static List<Integer> descendants(int pid) {
        return descendants(pid, parents());
    }

    private static List<Integer> descendants(int pid, Map<Integer, Integer> parents) {
        List<Integer> out = new ArrayList<>();
        ArrayDeque<Integer> todo = new ArrayDeque<>();
        todo.add(pid);
        while (!todo.isEmpty()) {
            int p = todo.removeFirst();
            for (Map.Entry<Integer, Integer> e : parents.entrySet()) {
                if (e.getValue() == p) {
                    out.add(e.getKey());
                    todo.add(e.getKey());
                }
            }
        }
        return out;
    }
}
