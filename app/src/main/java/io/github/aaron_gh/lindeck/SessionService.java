package io.github.aaron_gh.lindeck;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import android.os.PowerManager;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Foreground service that installs the distribution and runs the Linux session: PulseAudio, the key
 * bridge and proot running session.sh.
 */
public class SessionService extends Service {
    static final String ACTION_INSTALL = "install";
    static final String ACTION_SETUP = "setup";
    static final String ACTION_BUILD_LINDA = "build_linda";
    static final String ACTION_START = "start";
    static final String ACTION_STOP = "stop";
    /** Stops the session, waits for every process to end, and starts it again from a clean /tmp. */
    static final String ACTION_RESTART = "restart";
    static final String ACTION_REMOVE_DESKTOP = "remove_desktop";
    static final String EXTRA_DESKTOP = "desktop";
    static final String ACTION_CLEAN_LINDA_BUILD = "clean_linda_build";
    static final String ACTION_COMMAND = "command";
    static final String EXTRA_COMMAND = "command";
    /** Debug: press and release one evdev key code through the key bridge. */
    static final String ACTION_KEY = "key";
    /** Debug: types text through the key bridge; "\\n" becomes a new line. */
    static final String ACTION_TEXT = "text";
    /** Debug: runs EXTRA_COMMAND as the session user with the real UID (no fake IDs). */
    static final String ACTION_USER_COMMAND = "usercommand";
    static final String EXTRA_TEXT = "text";
    static final String EXTRA_KEY = "key";

    // Software screen. ACTION_SOFTWARE runs software.py: EXTRA_SOFTWARE_OP is install, remove,
    // upgrade, install-deb or appimage-install; EXTRA_SOFTWARE_ARGS holds package names or one
    // path in the distribution. ACTION_LAUNCH starts EXTRA_DESKTOP_FILE in the running session.
    static final String ACTION_SOFTWARE = "software";
    static final String EXTRA_SOFTWARE_OP = "op";
    static final String EXTRA_SOFTWARE_ARGS = "args";
    static final String ACTION_LAUNCH = "launch";
    static final String EXTRA_DESKTOP_FILE = "desktop_file";
    /** Applies changed audio input settings to the running session. */
    static final String ACTION_AUDIO_INPUT = "audio_input";

    interface SoftwareListener {
        void onSoftwareFinished(String op, String[] args, int status);
    }

    private static final List<SoftwareListener> softwareListeners = new CopyOnWriteArrayList<>();
    /** Package operations run one at a time: package managers hold a lock. */
    private final ExecutorService softwareWorker = Executors.newSingleThreadExecutor(r -> new Thread(r, "software"));

    enum State { IDLE, WORKING, RUNNING }

    interface StateListener {
        void onState(State state, String detail);
    }

    private static final List<StateListener> listeners = new CopyOnWriteArrayList<>();
    private static volatile State state = State.IDLE;
    private static volatile String detail = "";

    private static final String CHANNEL = "session";
    private static final int NOTIFICATION = 1;

    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "session worker"));
    private Paths paths;
    private Proot proot;
    private PulseServer pulse;
    private AudioInput audioInput;
    private final Object audioInputLock = new Object();
    private volatile Process session;
    private volatile boolean restartPending;
    /** The stop's process killer: a restart waits for it, or its last SIGKILL would end the new session. */
    private volatile Thread killer;
    private ScreenReaderRunner screenReader;
    private Process rootHelper;
    private PowerManager.WakeLock wakeLock;

    static void addListener(StateListener l) {
        listeners.add(l);
        l.onState(state, detail);
    }

    static void removeListener(StateListener l) {
        listeners.remove(l);
    }

    static void addSoftwareListener(SoftwareListener l) {
        softwareListeners.add(l);
    }

    static void removeSoftwareListener(SoftwareListener l) {
        softwareListeners.remove(l);
    }

    static State state() {
        return state;
    }

    static void send(Context c, String action) {
        send(c, new Intent(c, SessionService.class).setAction(action));
    }

    static void send(Context c, Intent intent) {
        c.startForegroundService(intent);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        paths = new Paths(this);
        Log.open(paths.logs);
        proot = new Proot(paths);
        pulse = new PulseServer(this, paths);
        audioInput = new AudioInput(this, paths.pulseInputFifo);
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, getString(R.string.channel_session),
                NotificationManager.IMPORTANCE_LOW));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground();
        if (state == State.IDLE && session == null) usePathsOfChosenDistribution();
        String action = intent != null ? intent.getAction() : null;
        if (action == null) action = "";
        switch (action) {
            case ACTION_STOP:
                restartPending = false;
                stopSession();
                return START_NOT_STICKY;
            case ACTION_REMOVE_DESKTOP: {
                String desktop = intent.getStringExtra(EXTRA_DESKTOP);
                if (desktop != null) taskBeside(getString(R.string.status_removing_desktop, desktop),
                        () -> runRoot("/bin/bash", "/run/lindeck/distro/desktops.sh", "remove", desktop));
                break;
            }
            case ACTION_CLEAN_LINDA_BUILD:
                taskBeside(getString(R.string.status_cleaning_linda), () -> runRoot("/bin/bash", "/run/lindeck/distro/clean-linda-build.sh"));
                break;
            case ACTION_RESTART:
                if (session != null) {
                    restartPending = true;
                    stopSession();
                } else if (state == State.IDLE) {
                    setState(State.WORKING, getString(R.string.status_starting));
                    new Thread(this::startSession, "session").start();
                }
                return START_NOT_STICKY;
            case ACTION_INSTALL:
                task(getString(R.string.status_installing, paths.distribution.label), this::install);
                break;
            case ACTION_SETUP:
                task(getString(R.string.status_setup), this::setup);
                break;
            case ACTION_BUILD_LINDA:
                // Builds compile in parallel: every CPU.
                task(getString(R.string.status_building_linda), () -> runRoot(false, "/bin/bash", "/run/lindeck/distro/build-linda.sh"));
                break;
            case ACTION_COMMAND: {
                String cmd = intent.getStringExtra(EXTRA_COMMAND);
                if (cmd != null) command(cmd);
                break;
            }
            case ACTION_USER_COMMAND: {
                String cmd = intent.getStringExtra(EXTRA_COMMAND);
                if (cmd != null) new Thread(() -> {
                    try {
                        Process p = proot.command(false, false, null, "/bin/bash", "-c", cmd).start();
                        Proot.pump(p, "");
                        Log.line("Exit status " + p.waitFor());
                    } catch (Exception e) {
                        Log.line("Failed: " + e.getMessage());
                    }
                }, "user command").start();
                break;
            }
            case ACTION_TEXT: {
                String text = intent.getStringExtra(EXTRA_TEXT);
                if (text != null && KeyBridge.connected()) {
                    KeyBridge.sendText(text.replace("\\n", "\n"));
                    Log.line("Sent text");
                }
                break;
            }
            case ACTION_KEY: {
                int key = intent.getIntExtra(EXTRA_KEY, 0);
                if (key > 0 && KeyBridge.connected()) {
                    KeyBridge.send(true, key);
                    KeyBridge.send(false, key);
                    Log.line("Sent key " + key);
                }
                break;
            }
            case ACTION_SOFTWARE: {
                String op = intent.getStringExtra(EXTRA_SOFTWARE_OP);
                String[] args = intent.getStringArrayExtra(EXTRA_SOFTWARE_ARGS);
                if (op != null) software(op, args != null ? args : new String[0]);
                break;
            }
            case ACTION_LAUNCH: {
                String desktop = intent.getStringExtra(EXTRA_DESKTOP_FILE);
                if (desktop != null && !SoftwareSupport.launch(paths, desktop)) {
                    Log.line("No session launcher is running; start the session first.");
                }
                if (state == State.IDLE) stopSelfIfIdle();
                break;
            }
            case ACTION_AUDIO_INPUT:
                if (state == State.IDLE) stopSelfIfIdle();
                else new Thread(this::applyAudioInput, "audio input settings").start();
                break;
            case ACTION_START:
                if (state == State.IDLE) {
                    setState(State.WORKING, getString(R.string.status_starting));
                    new Thread(this::startSession, "session").start();
                }
                else Log.line("Busy: " + detail);
                break;
            default:
                if (state == State.IDLE) stopSelfIfIdle();
        }
        return START_NOT_STICKY;
    }

    /** After the Distribution setting changed: setup, sessions and software use the chosen one. */
    private void usePathsOfChosenDistribution() {
        if (paths.distribution == Settings.distribution(this)) return;
        paths = new Paths(this);
        proot = new Proot(paths);
        Log.line("Distribution: " + paths.distribution.label);
    }

    /**
     * The microphone type lets the service record while LinDeck is in the background. Android allows
     * it only with RECORD_AUDIO, and from the background only for a service already of that type.
     */
    private void startForeground() {
        Notification n = notification(state == State.IDLE ? getString(R.string.status_idle) : detail);
        int types = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
        if (AudioInput.enabled(this)) types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
        try {
            startForeground(NOTIFICATION, n, types);
        } catch (RuntimeException e) {
            if (types == ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) throw e;
            Log.line("Audio input not available in the background: " + e.getMessage());
            startForeground(NOTIFICATION, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        }
    }

    private void applyAudioInput() {
        synchronized (audioInputLock) {
            if (!pulse.running()) return;
            boolean on = AudioInput.enabled(this);
            if (on) {
                pulse.setInputLoaded(proot, true);
                audioInput.restart();
            } else {
                audioInput.stop();
                pulse.setInputLoaded(proot, false);
            }
        }
    }

    interface Task {
        void run() throws Exception;
    }

    /** As {@link #task}, and during a session beside it, without changing the session's state. */
    private void taskBeside(String label, Task t) {
        if (state != State.RUNNING) {
            task(label, t);
            return;
        }
        new Thread(() -> {
            Log.line(label);
            try {
                t.run();
            } catch (Exception e) {
                Log.line("Failed: " + e.getMessage());
            }
        }, "task beside session").start();
    }

    private void task(String label, Task t) {
        worker.execute(() -> {
            if (state == State.RUNNING) {
                Log.line("Stop the session first.");
                return;
            }
            setState(State.WORKING, label);
            try {
                t.run();
            } catch (Exception e) {
                Log.line("Failed: " + e.getMessage());
            }
            setState(State.IDLE, "");
            stopSelfIfIdle();
        });
    }

    /** Runs a root command; during a session it runs beside it without changing the state. */
    private void command(String cmd) {
        if (state != State.RUNNING) {
            task(getString(R.string.status_command), () -> runRoot("/bin/bash", "-lc", cmd));
            return;
        }
        new Thread(() -> {
            try {
                Map<String, String> env = new HashMap<>();
                env.put("DISPLAY", ":1");
                env.put("XAUTHORITY", "/home/user/.Xauthority");
                int status = proot.run(true, env, "/bin/bash", "-lc", cmd);
                Log.line("Exit status " + status);
            } catch (Exception e) {
                Log.line("Failed: " + e.getMessage());
            }
        }, "command").start();
    }

    /**
     * Runs a software.py operation. Without a session it runs as a task (WORKING state); during a
     * session it runs beside it, so packages can be installed while the desktop is in use.
     */
    private void software(String op, String[] args) {
        String label = getString(R.string.status_software, op + (args.length > 0 ? " " + String.join(" ", args) : ""));
        Task t = () -> {
            int status = -1;
            try {
                SoftwareSupport.refreshScripts(this, paths);
                String[] argv = new String[args.length + 3];
                argv[0] = "/usr/bin/python3";
                argv[1] = SoftwareSupport.SCRIPT;
                argv[2] = op;
                System.arraycopy(args, 0, argv, 3, args.length);
                // AppImages extract into the user's home directory and run as the user.
                boolean asRoot = !"appimage-install".equals(op);
                Log.line("== " + label);
                status = proot.run(asRoot, state != State.RUNNING, null, argv);
                Log.line("Exit status " + status);
            } finally {
                for (SoftwareListener l : softwareListeners) l.onSoftwareFinished(op, args, status);
            }
        };
        if (state == State.RUNNING) {
            softwareWorker.execute(() -> {
                try {
                    t.run();
                } catch (Exception e) {
                    Log.line("Failed: " + e.getMessage());
                }
            });
        } else {
            task(label, t);
        }
    }

    private void install() throws Exception {
        if (!paths.rootfsInstalled()) {
            new RootfsInstaller(paths).install();
        } else {
            Log.line(paths.distribution.label + " is already extracted");
        }
        setup();
    }

    private void setup() throws Exception {
        if (!paths.rootfsInstalled()) throw new IOException("Install " + paths.distribution.label + " first");
        if (runScript("/run/lindeck/distro/setup.sh") != 0) throw new IOException("setup.sh failed");
    }

    private int runScript(String script) throws Exception {
        return runRoot("/bin/bash", script);
    }

    /** Package installs and other one-at-a-time work: on the fast CPUs, unless a session uses them. */
    private int runRoot(String... argv) throws Exception {
        return runRoot(state != State.RUNNING, argv);
    }

    private int runRoot(boolean fastCpus, String... argv) throws Exception {
        prepare();
        int status = proot.run(true, fastCpus, null, argv);
        Log.line("Exit status " + status);
        return status;
    }

    /** Refreshes the scripts in /run/lindeck/distro and the fake /proc files. */
    private void prepare() throws IOException {
        PulseServer.copyAssetDir(getAssets(), "distro", paths.distroScripts);
        FakeProc.write(paths.fakeProc);
        if (paths.desktopInstalled()) proot.matchUserToAppUid();
        writePulseClientConfig();
        installSudoShim();
    }

    /**
     * PulseAudio clients in the distribution: LinDeck's server, and audio through memfd shared memory
     * rather than socket messages, each of which passes through proot's tracer.
     */
    private void writePulseClientConfig() throws IOException {
        File dir = new File(paths.rootfs, "etc/pulse/client.conf.d");
        if (!dir.isDirectory()) return;
        String conf = "default-server = unix:/run/lindeck/pulse.sock\nautospawn = no\nenable-shm = yes\nenable-memfd = yes\n";
        java.nio.file.Files.write(new File(dir, "lindeck.conf").toPath(), conf.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /**
     * The session runs with the app's real UID, where setuid sudo cannot work: /usr/local/bin/sudo
     * (sudo-shim.py) runs commands through the root helper (rootd.py) instead.
     */
    private void installSudoShim() throws IOException {
        File bin = new File(paths.rootfs, "usr/local/bin");
        if (!bin.isDirectory()) return;
        File sudo = new File(bin, "sudo");
        java.nio.file.Files.copy(new File(paths.distroScripts, "sudo-shim.py").toPath(), sudo.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        sudo.setExecutable(true, false);
    }

    private void startRootHelper() {
        try {
            rootHelper = proot.command(true, null, "/usr/bin/python3", "/run/lindeck/distro/rootd.py").start();
            Proot.pumpAsync(rootHelper, "root helper: ");
        } catch (IOException e) {
            Log.line("Root helper failed to start: " + e.getMessage());
        }
    }

    private void startSession() {
        if (!paths.desktopInstalled()) {
            Log.line("Install the desktop first.");
            stopSelfIfIdle();
            return;
        }
        try {
            prepare();
            // Installs from before app-compat.sh or its bwrap replacement existed: add them once.
            if (!new java.io.File(paths.rootfs, "etc/profile.d/lindeck-apps.sh").isFile()
                    || !new java.io.File(paths.rootfs, "usr/local/bin/bwrap").isFile()) {
                proot.run(true, null, "/bin/bash", "/run/lindeck/distro/app-compat.sh");
            }
            // LINDA builds from before the wrapper: put it in place, and keep it current.
            if (new java.io.File(paths.rootfs, "opt/linda/bin/linda").isFile()) {
                proot.run(true, null, "/bin/bash", "/run/lindeck/distro/wrap-linda.sh");
            }
            pulse.start();
            if (AudioInput.enabled(this)) audioInput.start();
            KeyBridge.start(paths.keySocket);
            Braille.start(this, paths);
            Map<String, String> env = new HashMap<>();
            env.put("LINDECK_SCREEN_READER", Settings.screenReader(this));
            env.put("LINDECK_XKB_LAYOUT", Settings.xkbLayout(this));
            env.put("LINDECK_GEOMETRY", Settings.geometry(this));
            String desktop = Settings.desktop(this);
            env.put("LINDECK_DESKTOP", desktop);
            boolean console = Settings.console(this);
            if (!console) installDesktopIfMissing(desktop);
            if (console && !new File(paths.rootfs, "usr/bin/fenrir").exists()
                    && !new File(paths.rootfs, "usr/local/bin/fenrir").exists()) {
                Log.line("Installing Fenrir for console mode");
                proot.run(true, true, null, "/bin/bash", "/run/lindeck/distro/fenrir-setup.sh");
            }
            clearTemporaryFiles();
            Process p = proot.command(false, env, "/bin/bash",
                    console ? "/run/lindeck/distro/console.sh" : "/run/lindeck/distro/session.sh").start();
            session = p;
            startRootHelper();
            if (!console) {
                screenReader = new ScreenReaderRunner(proot, paths);
                screenReader.start(Settings.screenReader(this));
            }
            acquireWakeLock();
            setState(State.RUNNING, getString(R.string.status_running));
            Proot.pump(p, "");
            int status = p.waitFor();
            Log.line("Session exited with status " + status);
        } catch (Exception e) {
            Log.line("Session failed: " + e.getMessage());
        }
        cleanUp();
    }

    /**
     * What a reboot clears: /tmp (also /dev/shm) with the session's runtime directory, X and ICE
     * sockets and locks, D-Bus and speech-dispatcher sockets; and LinDeck's own sockets in /run/lindeck.
     */
    private void installDesktopIfMissing(String desktop) throws Exception {
        for (int i = 0; i < Settings.DESKTOPS.length; i++) {
            if (!Settings.DESKTOPS[i].equals(desktop)) continue;
            if (new File(paths.rootfs, "usr/bin/" + Settings.DESKTOP_BINARIES[i]).exists()) return;
            setState(State.WORKING, getString(R.string.status_installing_desktop, desktop));
            Log.line("Installing desktop " + desktop);
            proot.run(true, true, null, "/bin/bash", "/run/lindeck/distro/desktops.sh", "install", desktop);
            setState(State.WORKING, getString(R.string.status_starting));
        }
    }

    private void clearTemporaryFiles() {
        File[] tmp = new File(paths.rootfs, "tmp").listFiles();
        if (tmp != null) for (File f : tmp) RootfsInstaller.deleteTree(f);
        for (String name : new String[]{"root.sock", "vnc.sock", "control", "audio-onsets.log", "key-timing.log"}) {
            new File(paths.run, name).delete();
        }
    }

    private void stopSession() {
        Process p = session;
        if (p != null) {
            Log.line("Stopping session");
            audioInput.stop();
            pulse.stop();
            killer = new Thread(ProcessKiller::killAll, "stop session");
            killer.start();
        } else if (state == State.WORKING) {
            Log.line("Cancelling: " + detail);
            new Thread(ProcessKiller::killAll, "cancel task").start();
        } else {
            stopSelfIfIdle();
        }
    }

    private void cleanUp() {
        session = null;
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> InputController.get(this).engine.releaseAll());
        if (screenReader != null) {
            screenReader.stop();
            screenReader = null;
        }
        if (rootHelper != null) {
            rootHelper.destroy();
            rootHelper = null;
        }
        KeyBridge.stop();
        Braille.stop();
        audioInput.stop();
        pulse.stop();
        releaseWakeLock();
        Thread k = killer;
        if (k != null) {
            try {
                k.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            killer = null;
        }
        if (restartPending) {
            restartPending = false;
            Log.line("Restarting session");
            setState(State.WORKING, getString(R.string.status_starting));
            new Thread(this::startSession, "session").start();
            return;
        }
        setState(State.IDLE, "");
        stopSelfIfIdle();
    }

    private void acquireWakeLock() {
        PowerManager pm = getSystemService(PowerManager.class);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LinDeck:session");
        wakeLock.acquire();
    }

    private void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        wakeLock = null;
    }

    private void stopSelfIfIdle() {
        if (state == State.IDLE) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
    }

    private void setState(State s, String d) {
        state = s;
        detail = d;
        if (s != State.IDLE) {
            getSystemService(NotificationManager.class).notify(NOTIFICATION, notification(d));
        }
        for (StateListener l : listeners) l.onState(s, d);
    }

    private Notification notification(String text) {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, SessionService.class).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(text)
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, getString(R.string.stop_session), stop).build())
                .addAction(new Notification.Action.Builder(null, getString(R.string.restart_session),
                        PendingIntent.getService(this, 2, new Intent(this, SessionService.class).setAction(ACTION_RESTART),
                                PendingIntent.FLAG_IMMUTABLE)).build())
                .setOngoing(true)
                .build();
    }

    @Override
    public void onDestroy() {
        if (session != null || state == State.WORKING) ProcessKiller.killAll();
        worker.shutdownNow();
        softwareWorker.shutdownNow();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
