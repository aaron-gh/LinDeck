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
    // ACTION_INSTALL, ACTION_SETUP, ACTION_SESSION_SETUP and ACTION_REMOVE_DESKTOP apply to
    // EXTRA_DISTRIBUTION when given, otherwise to the chosen distribution.
    static final String ACTION_INSTALL = "install";
    static final String ACTION_SETUP = "setup";
    /** Arch Linux ARM and Gentoo: LinDeck's session with the desktop the user installed (session-setup.sh). */
    static final String ACTION_SESSION_SETUP = "session_setup";
    static final String ACTION_BUILD_LINDA = "build_linda";
    /** Downloads LINDA built for the distribution (install-linda.sh). */
    static final String ACTION_INSTALL_LINDA = "install_linda";
    /** Downloads and imports LinDeck's Arch Linux ARM image (ArchImage); only while the image isn't installed. */
    static final String ACTION_INSTALL_IMAGE = "install_image";
    static final String INSTALL_IMAGE_JOB = "install-image";
    /**
     * Update System: puts the latest image in place of the installed one (ArchImage.update), with the
     * user's files, and installs the user's packages again (image-packages.sh).
     */
    static final String ACTION_UPDATE_IMAGE = "update_image";
    static final String UPDATE_IMAGE_JOB = "update-image";
    /** Return to the Previous System after Update System (ArchImage.rollback). */
    static final String ACTION_ROLLBACK_IMAGE = "rollback_image";
    static final String ROLLBACK_IMAGE_JOB = "rollback-image";
    static final String ACTION_START = "start";
    static final String ACTION_STOP = "stop";
    /** Stops the session, waits for every process to end, and starts it again from a clean /tmp. */
    static final String ACTION_RESTART = "restart";
    /**
     * The exit status of session.sh with which the session starts again (lindeck-wm's Restart), which
     * also writes /tmp/lindeck-restart: proot does not always pass the status on.
     */
    static final int RESTART_STATUS = 3;
    /** image-settings.sh's version: installations from images with an earlier one run it again. */
    static final int IMAGE_SETTINGS_VERSION = 3;
    static final String ACTION_REMOVE_DESKTOP = "remove_desktop";
    static final String EXTRA_DESKTOP = "desktop";
    static final String ACTION_CLEAN_LINDA_BUILD = "clean_linda_build";
    /** Deletes the folder of EXTRA_DISTRIBUTION (Installation.id); only while no session runs. */
    static final String ACTION_REMOVE_DISTRIBUTION = "remove_distribution";
    static final String EXTRA_DISTRIBUTION = "distribution";
    /**
     * Writes EXTRA_DISTRIBUTION and its settings to the intent's data URI (InstallationArchive);
     * ACTION_IMPORT installs the archive at the data URI, with LinDeck's settings when
     * EXTRA_APP_SETTINGS is true (EXTRA_DISTRIBUTION: the archive's, for the job's title). Only while
     * no session runs. The URIs' persisted permissions are
     * released when the task ends.
     */
    static final String ACTION_EXPORT = "export";
    static final String ACTION_IMPORT = "import";
    static final String EXTRA_APP_SETTINGS = "app_settings";
    static final String IMPORT_JOB = "import";
    static final String ACTION_COMMAND = "command";
    static final String EXTRA_COMMAND = "command";
    /** Debug: press and release one evdev key code through the key bridge. */
    static final String ACTION_KEY = "key";
    /** Debug: types text through the key bridge; "\\n" becomes a new line. */
    static final String ACTION_TEXT = "text";
    /** Debug: runs EXTRA_COMMAND as the session user with the real UID (no fake IDs). */
    static final String ACTION_USER_COMMAND = "usercommand";
    /** Debug builds: runs EXTRA_COMMAND with Android's sh in the app process, outside proot. */
    static final String ACTION_HOST_COMMAND = "hostcommand";
    /** Debug: reads the Android clipboard for Linux, as when keyboard capture turns on. */
    static final String ACTION_CLIPBOARD = "clipboard";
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
    /** The Jobs.Job id of a task action, from {@link #request}. */
    static final String EXTRA_JOB = "job";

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
    private volatile Paths paths;
    private volatile Proot proot;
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
    /** The job of the WORKING state: a task, or the session starting. Stop cancels it. */
    private volatile Jobs.Job workingJob;
    private volatile Jobs.Job restartJob;
    private final Jobs.Listener jobsListener = this::updateNotification;
    private String notifiedText;
    private int notifiedProgress = -2;
    private long notifiedAt;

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

    /** Whether [f] is a readable file containing [text]. */
    private static boolean fileContains(java.io.File f, String text) {
        try {
            return new String(java.nio.file.Files.readAllBytes(f.toPath()), java.nio.charset.StandardCharsets.UTF_8)
                    .contains(text);
        } catch (IOException | RuntimeException e) {
            return false;
        }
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

    /** Sends a task action with a new job, which shows on its button and in JobsView from now on. */
    static Jobs.Job request(Context c, String action) {
        return request(c, new Intent(c, SessionService.class).setAction(action));
    }

    static Jobs.Job request(Context c, Intent intent) {
        Jobs.Job j = newJob(c, intent);
        if (j != null) intent.putExtra(EXTRA_JOB, j.id);
        send(c, intent);
        return j;
    }

    /** The job of a task action, or null for other actions. */
    static Jobs.Job newJob(Context c, Intent intent) {
        String action = intent.getAction();
        if (action == null) return null;
        Installation d = distribution(c, intent);
        String label = d.label;
        switch (action) {
            case ACTION_INSTALL:
                if (!d.distribution.managed()) {
                    return Jobs.add(installJobKey(d), c.getString(R.string.job_install_base, label),
                            c.getString(R.string.job_install_base_done, label));
                }
                return Jobs.add(installJobKey(d), c.getString(R.string.job_install, label), c.getString(R.string.job_install_done, label));
            case ACTION_SETUP:
                return Jobs.add(setupJobKey(d), c.getString(R.string.job_setup, label), c.getString(R.string.job_setup_done, label));
            case ACTION_SESSION_SETUP:
                return Jobs.add(setupJobKey(d), c.getString(R.string.job_session_setup, label),
                        c.getString(R.string.job_session_setup_done, label));
            case ACTION_BUILD_LINDA:
                return Jobs.add("build-linda", c.getString(R.string.job_build_linda), c.getString(R.string.job_build_linda_done));
            case ACTION_INSTALL_LINDA:
                return Jobs.add("install-linda", c.getString(R.string.job_install_linda), c.getString(R.string.job_install_linda_done));
            case ACTION_CLEAN_LINDA_BUILD:
                return Jobs.add("clean-linda", c.getString(R.string.job_clean_linda), c.getString(R.string.job_clean_linda_done));
            case ACTION_REMOVE_DESKTOP: {
                String name = desktopName(c, intent.getStringExtra(EXTRA_DESKTOP));
                return Jobs.add(removeDesktopJobKey(d), c.getString(R.string.job_remove_desktop, name),
                        c.getString(R.string.job_remove_desktop_done, name));
            }
            case ACTION_REMOVE_DISTRIBUTION: {
                String name = Installation.of(intent.getStringExtra(EXTRA_DISTRIBUTION)).label;
                return Jobs.add("remove-distribution", c.getString(R.string.job_remove_distribution, name),
                        c.getString(R.string.job_remove_distribution_done, name));
            }
            case ACTION_EXPORT:
                return Jobs.add(exportJobKey(d), c.getString(R.string.job_export, label), c.getString(R.string.job_export_done, label));
            case ACTION_INSTALL_IMAGE:
                return Jobs.add(INSTALL_IMAGE_JOB, c.getString(R.string.job_install_image),
                        c.getString(R.string.job_install_image_done));
            case ACTION_UPDATE_IMAGE:
                return Jobs.add(UPDATE_IMAGE_JOB, c.getString(R.string.job_update_image),
                        c.getString(R.string.job_update_image_done));
            case ACTION_ROLLBACK_IMAGE:
                return Jobs.add(ROLLBACK_IMAGE_JOB, c.getString(R.string.job_rollback_image),
                        c.getString(R.string.job_rollback_image_done));
            case ACTION_IMPORT:
                return Jobs.add(IMPORT_JOB, c.getString(R.string.job_import, label), c.getString(R.string.job_import_done, label));
            case ACTION_COMMAND:
                return Jobs.add("command", c.getString(R.string.job_command), c.getString(R.string.job_command_done));
            case ACTION_START:
                return Jobs.add("session", c.getString(R.string.job_start_session), "");
            case ACTION_RESTART:
                return Jobs.add("session", c.getString(R.string.job_restart_session), "");
            case ACTION_SOFTWARE: {
                String op = intent.getStringExtra(EXTRA_SOFTWARE_OP);
                String[] args = intent.getStringArrayExtra(EXTRA_SOFTWARE_ARGS);
                return op == null ? null : softwareJob(c, op, args != null ? args : new String[0]);
            }
            default:
                return null;
        }
    }

    /** EXTRA_DISTRIBUTION, or the chosen distribution. */
    static Installation distribution(Context c, Intent intent) {
        String id = intent.getStringExtra(EXTRA_DISTRIBUTION);
        return id != null ? Installation.of(id) : Settings.distribution(c);
    }

    static String installJobKey(Installation d) {
        if (d.isImage()) return INSTALL_IMAGE_JOB;
        return "install:" + d.id;
    }

    /** Installs d: its distribution's base system, or the image. */
    static Intent installIntent(Context c, Installation d) {
        return new Intent(c, SessionService.class).setAction(d.isImage() ? ACTION_INSTALL_IMAGE : ACTION_INSTALL)
                .putExtra(EXTRA_DISTRIBUTION, d.id);
    }

    static String setupJobKey(Installation d) {
        return "setup:" + d.id;
    }

    static String exportJobKey(Installation d) {
        return "export:" + d.id;
    }

    static String removeDesktopJobKey(Installation d) {
        return "remove-desktop:" + d.id;
    }

    /** The key of a software.py operation's job; install and remove are per package. */
    static String softwareKey(String op, String... args) {
        if ("install".equals(op) || "remove".equals(op) || "aur-install".equals(op)) {
            return "software:" + op + ":" + String.join(" ", args);
        }
        if ("install-deb".equals(op)) op = "install-file";
        return "software:" + op;
    }

    private static Jobs.Job softwareJob(Context c, String op, String[] args) {
        String what = String.join(" ", args);
        String key = softwareKey(op, args);
        switch (op) {
            case "install":
                return Jobs.add(key, c.getString(R.string.job_software_install, what), c.getString(R.string.job_software_install_done, what));
            case "aur-install":
                return Jobs.add(key, c.getString(R.string.job_software_aur_install, what),
                        c.getString(R.string.job_software_aur_install_done, what));
            case "remove":
                return Jobs.add(key, c.getString(R.string.job_software_remove, what), c.getString(R.string.job_software_remove_done, what));
            case "upgrade":
                return Jobs.add(key, c.getString(R.string.job_software_upgrade), c.getString(R.string.job_software_upgrade_done));
            case "x86-support":
                return Jobs.add(key, c.getString(R.string.job_software_x86), c.getString(R.string.job_software_x86_done));
            case "braille-support":
                return Jobs.add(key, c.getString(R.string.job_software_braille), c.getString(R.string.job_software_braille_done));
            case "windows-support":
                return Jobs.add(key, c.getString(R.string.job_software_windows), c.getString(R.string.job_software_windows_done));
            case "gpu-support":
                return Jobs.add(key, c.getString(R.string.job_software_gpu), c.getString(R.string.job_software_gpu_done));
            case "steam-support":
                return Jobs.add(key, c.getString(R.string.job_software_steam), c.getString(R.string.job_software_steam_done));
            case "audiogame-manager":
                return Jobs.add(key, c.getString(R.string.job_software_agm), c.getString(R.string.job_software_agm_done));
            default: {
                // install-file and appimage-install: a path; the Software screen's copies start with "lindeck-".
                String name = new File(what).getName();
                if (name.startsWith("lindeck-")) name = name.substring("lindeck-".length());
                return Jobs.add(key, c.getString(R.string.job_software_install, name), c.getString(R.string.job_software_install_done, name));
            }
        }
    }

    static String desktopName(Context c, String desktop) {
        String[] names = c.getResources().getStringArray(R.array.desktop_names);
        for (int i = 0; i < Settings.DESKTOPS.length; i++) {
            if (Settings.DESKTOPS[i].equals(desktop)) return names[i].replaceAll(" \\(.*\\)$", "");
        }
        return String.valueOf(desktop);
    }

    /** The number of steps a script in assets/distro declares with "steps N"; 0 when none. */
    private int scriptSteps(String name) {
        try (java.io.InputStream in = getAssets().open("distro/" + name)) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?m)^steps (\\d+)")
                    .matcher(new String(SoftwareSupport.readAll(in), java.nio.charset.StandardCharsets.UTF_8));
            return m.find() ? Integer.parseInt(m.group(1)) : 0;
        } catch (IOException | NumberFormatException e) {
            return 0;
        }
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
        Jobs.addListener(jobsListener);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground();
        if (state == State.IDLE && session == null) usePathsOfChosenDistribution();
        String action = intent != null ? intent.getAction() : null;
        if (action == null) action = "";
        Jobs.Job job = intent != null ? Jobs.get(intent.getIntExtra(EXTRA_JOB, 0)) : null;
        if (job == null && intent != null) job = newJob(this, intent);
        Jobs.Job j = job;
        switch (action) {
            case ACTION_STOP:
                restartPending = false;
                stopSession();
                return START_NOT_STICKY;
            case ACTION_REMOVE_DESKTOP: {
                String desktop = intent.getStringExtra(EXTRA_DESKTOP);
                if (desktop != null) taskBeside(j, forDistribution(intent,
                        () -> runRoot("/bin/bash", "/run/lindeck/distro/desktops.sh", "remove", desktop)));
                else Jobs.finish(j, false, null);
                break;
            }
            case ACTION_REMOVE_DISTRIBUTION: {
                String id = intent.getStringExtra(EXTRA_DISTRIBUTION);
                if (id != null) task(j, () -> {
                    int status = removeDistribution(Installation.of(id));
                    LinuxFilesProvider.notifyRootsChanged(this);
                    return status;
                });
                else Jobs.finish(j, false, null);
                break;
            }
            case ACTION_EXPORT: {
                android.net.Uri uri = intent.getData();
                Installation d = distribution(this, intent);
                if (uri != null) task(j, () -> {
                    try {
                        stopSandbox(d);
                        InstallationArchive.export(this, d, uri, Jobs.current());
                        return 0;
                    } finally {
                        releaseUri(uri);
                    }
                });
                else Jobs.finish(j, false, null);
                break;
            }
            case ACTION_IMPORT: {
                android.net.Uri uri = intent.getData();
                boolean appSettings = intent.getBooleanExtra(EXTRA_APP_SETTINGS, false);
                if (uri != null) task(j, () -> {
                    try {
                        return importInstallation(uri, appSettings);
                    } finally {
                        releaseUri(uri);
                    }
                });
                else Jobs.finish(j, false, null);
                break;
            }
            case ACTION_INSTALL_IMAGE:
                task(j, () -> {
                    try {
                        return installImage();
                    } finally {
                        LinuxFilesProvider.notifyRootsChanged(this);
                    }
                });
                break;
            case ACTION_UPDATE_IMAGE:
                task(j, forInstallation(ArchImage.INSTALLATION, () -> {
                    try {
                        return updateImage();
                    } finally {
                        LinuxFilesProvider.notifyRootsChanged(this);
                    }
                }));
                break;
            case ACTION_ROLLBACK_IMAGE:
                task(j, () -> {
                    try {
                        stopSandbox(ArchImage.INSTALLATION);
                        ArchImage.rollback(this);
                        return 0;
                    } finally {
                        LinuxFilesProvider.notifyRootsChanged(this);
                    }
                });
                break;
            case ACTION_CLEAN_LINDA_BUILD:
                if (refuseOnLinDeckOs(j)) break;
                taskBeside(j, () -> runRoot("/bin/bash", "/run/lindeck/distro/clean-linda-build.sh"));
                break;
            case ACTION_RESTART:
                if (session != null) {
                    restartJob = j;
                    if (j != null) {
                        j.queued = false;
                        Jobs.step(j, getString(R.string.job_step_stop));
                    }
                    restartPending = true;
                    stopSession();
                } else if (state == State.IDLE) {
                    setState(State.WORKING, getString(R.string.status_starting));
                    new Thread(() -> startSession(j), "session").start();
                } else {
                    Jobs.finish(j, false, getString(R.string.job_session_busy));
                }
                return START_NOT_STICKY;
            case ACTION_INSTALL:
                task(j, forDistribution(intent, () -> {
                    int status = install();
                    LinuxFilesProvider.notifyRootsChanged(this);
                    return status;
                }));
                break;
            case ACTION_SETUP:
                task(j, forDistribution(intent, this::setup));
                break;
            case ACTION_SESSION_SETUP:
                task(j, forDistribution(intent, () -> setup("/run/lindeck/distro/session-setup.sh")));
                break;
            case ACTION_BUILD_LINDA:
                if (refuseOnLinDeckOs(j)) break;
                // Builds compile in parallel: every CPU.
                task(j, () -> runRoot(false, "/bin/bash", "/run/lindeck/distro/build-linda.sh"));
                break;
            case ACTION_INSTALL_LINDA:
                if (refuseOnLinDeckOs(j)) break;
                task(j, () -> runRoot("/bin/bash", "/run/lindeck/distro/install-linda.sh"));
                break;
            case ACTION_COMMAND: {
                String cmd = intent.getStringExtra(EXTRA_COMMAND);
                if (cmd == null) Jobs.finish(j, false, null);
                // With EXTRA_DISTRIBUTION: in that installation, while no session runs.
                else if (intent.hasExtra(EXTRA_DISTRIBUTION)) task(j, forDistribution(intent, () -> runRoot("/bin/bash", "-lc", cmd)));
                else command(j, cmd);
                break;
            }
            case ACTION_HOST_COMMAND: {
                String cmd = intent.getStringExtra(EXTRA_COMMAND);
                if (cmd != null && BuildConfig.DEBUG) new Thread(() -> {
                    try {
                        ProcessBuilder pb = new ProcessBuilder("/system/bin/sh", "-c", cmd);
                        pb.environment().put("LIBDIR", paths.nativeLibDir);
                        pb.directory(getFilesDir());
                        Process p = pb.redirectErrorStream(true).start();
                        Proot.pump(p, "");
                        Log.line("Exit status " + p.waitFor());
                    } catch (Exception e) {
                        Log.line("Failed: " + e.getMessage());
                    }
                }, "host command").start();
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
            case ACTION_CLIPBOARD:
                ClipboardSync.onCaptureOn(this);
                break;
            case ACTION_SOFTWARE: {
                String op = intent.getStringExtra(EXTRA_SOFTWARE_OP);
                String[] args = intent.getStringArrayExtra(EXTRA_SOFTWARE_ARGS);
                if (op != null) software(j, op, args != null ? args : new String[0]);
                break;
            }
            case ACTION_LAUNCH: {
                String desktop = intent.getStringExtra(EXTRA_DESKTOP_FILE);
                if (desktop != null && !SoftwareSupport.launch(paths, desktop)) {
                    if (state == State.RUNNING && proot.gvisor != null) {
                        // The launcher's FIFO is in the sandbox's own /tmp: launch.sh writes to it there.
                        new Thread(() -> {
                            try {
                                proot.run(false, null, "/bin/bash", "/run/lindeck/distro/launch.sh", desktop);
                            } catch (Exception e) {
                                Log.line("Launch failed: " + e.getMessage());
                            }
                        }, "launch").start();
                    } else {
                        Log.line("No session launcher is running; start the session first.");
                    }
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
                    new Thread(() -> startSession(j), "session").start();
                } else {
                    Log.line("Busy: " + detail);
                    Jobs.finish(j, false, getString(R.string.job_session_busy));
                }
                break;
            default:
                if (state == State.IDLE) stopSelfIfIdle();
        }
        return START_NOT_STICKY;
    }

    /** After the Installation setting changed: setup, sessions and software use the chosen one. */
    private void usePathsOfChosenDistribution() {
        if (paths.distribution == Settings.distribution(this)) return;
        paths = new Paths(this);
        proot = new Proot(paths);
        Log.line("Installation: " + paths.distribution.label);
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

    /**
     * Runs [t] with the paths of the intent's distribution. Another distribution than the session's
     * only while no session runs.
     */
    private Task forDistribution(Intent intent, Task t) {
        return forInstallation(distribution(this, intent), t);
    }

    /** Runs [t] with the paths of installation d; another one than the session's only while no session runs. */
    private Task forInstallation(Installation d, Task t) {
        return () -> {
            if (d == paths.distribution) return t.run();
            if (state == State.RUNNING) {
                Log.line("Stop the session first.");
                return 1;
            }
            Paths saved = paths;
            Proot savedProot = proot;
            paths = new Paths(this, d);
            proot = new Proot(paths);
            try {
                return t.run();
            } finally {
                paths = saved;
                proot = savedProot;
            }
        };
    }

    /** A task's work; it succeeded when it returns 0. */
    interface Task {
        int run() throws Exception;
    }

    /** Runs a task's work as its job on the calling thread, and ends the job. */
    private static void runJob(Jobs.Job job, Task t) {
        if (job != null) {
            Jobs.begin(job);
            Log.line("== " + job.title);
        }
        boolean ok = false;
        try {
            ok = t.run() == 0;
        } catch (Exception e) {
            Log.line("Failed: " + e.getMessage());
        }
        Jobs.finish(job, ok, null);
    }

    /** As {@link #task}, and during a session beside it, without changing the session's state. */
    private void taskBeside(Jobs.Job job, Task t) {
        if (state != State.RUNNING) {
            task(job, t);
            return;
        }
        new Thread(() -> runJob(job, t), "task beside session").start();
    }

    private void task(Jobs.Job job, Task t) {
        worker.execute(() -> {
            if (state == State.RUNNING) {
                Log.line("Stop the session first.");
                if (job != null) Jobs.finish(job, false, getString(R.string.job_stop_session_first, job.title));
                return;
            }
            workingJob = job;
            setState(State.WORKING, job != null ? job.title : "");
            runJob(job, t);
            workingJob = null;
            setState(State.IDLE, "");
            stopSelfIfIdle();
        });
    }

    /** Runs a root command; during a session it runs beside it without changing the state. */
    private void command(Jobs.Job job, String cmd) {
        if (state != State.RUNNING) {
            task(job, () -> runRoot("/bin/bash", "-lc", cmd));
            return;
        }
        new Thread(() -> runJob(job, () -> {
            Map<String, String> env = new HashMap<>();
            env.put("DISPLAY", ":1");
            env.put("XAUTHORITY", "/home/user/.Xauthority");
            int status = proot.run(true, env, "/bin/bash", "-lc", cmd);
            Log.line("Exit status " + status);
            return status;
        }), "command").start();
    }

    /**
     * Runs a software.py operation. Without a session it runs as a task (WORKING state); during a
     * session it runs beside it, so packages can be installed while the desktop is in use.
     */
    private void software(Jobs.Job job, String op, String[] args) {
        String label = op + (args.length > 0 ? " " + String.join(" ", args) : "");
        Task t = () -> {
            int status = -1;
            try {
                SoftwareSupport.refreshScripts(this, paths);
                String[] argv = new String[args.length + 3];
                argv[0] = "/usr/bin/python3";
                argv[1] = SoftwareSupport.SCRIPT;
                argv[2] = op;
                System.arraycopy(args, 0, argv, 3, args.length);
                // AppImages extract into the user's home directory and run as the user; AUR packages
                // build as the user (makepkg refuses root) and install with sudo.
                boolean aur = "aur-install".equals(op);
                boolean asRoot = !"appimage-install".equals(op) && !aur;
                Log.line("== " + label);
                Process helper = aur && state != State.RUNNING ? startSudo() : null;
                try {
                    status = proot.run(asRoot, state != State.RUNNING, null, argv);
                } finally {
                    if (helper != null) helper.destroy();
                }
                Log.line("Exit status " + status);
                return status;
            } finally {
                for (SoftwareListener l : softwareListeners) l.onSoftwareFinished(op, args, status);
            }
        };
        if (state == State.RUNNING) {
            softwareWorker.execute(() -> runJob(job, t));
        } else {
            task(job, t);
        }
    }

    /** Downloads the distribution (step 1), then runs setup.sh (its steps follow). */
    private int install() throws Exception {
        Jobs.Job job = Jobs.current();
        if (!paths.rootfsInstalled()) {
            if (job != null) {
                Jobs.step(job, 1, 1 + scriptSteps("setup.sh"), getString(R.string.job_download, paths.distribution.label));
                job.stepOffset = 1;
            }
            new RootfsInstaller(paths, f -> Jobs.within(job, f)).install();
        } else {
            Log.line(paths.distribution.label + " is already extracted");
        }
        return paths.distribution.distribution.managed() ? setup() : setup("/run/lindeck/distro/base-setup.sh");
    }

    /** Deletes a distribution's folder: step 1 counts its files, step 2 deletes them. */
    private int removeDistribution(Installation d) {
        Jobs.Job job = Jobs.current();
        File dir = new File(getFilesDir(), d.dir);
        if (d == ArchImage.INSTALLATION) ArchImage.deleteRollback(this);
        if (!dir.exists()) return 0;
        // A partly removed distribution counts as not installed; Install removes the rest.
        new File(dir, ".lindeck-installed").delete();
        if (job != null) Jobs.step(job, 1, 2, getString(R.string.job_step_count_files));
        long total = RootfsInstaller.countTree(dir);
        if (job != null) Jobs.step(job, 2, 2, getString(R.string.job_step_delete_files));
        long[] done = {0};
        try {
            RootfsInstaller.deleteTree(dir, () -> {
                if (job != null && job.canceled) throw new java.util.concurrent.CancellationException();
                if (++done[0] % 200 == 0 && total > 0) Jobs.within(job, (double) done[0] / total);
            });
        } catch (java.util.concurrent.CancellationException e) {
            return 1;
        }
        if (dir.exists()) {
            Log.line("Some files of " + d.label + " could not be deleted: " + dir);
            return 1;
        }
        Log.line(d.label + " removed");
        return 0;
    }

    /**
     * Imports an archive of InstallationArchive. Its installation's sandbox stops first; the job's
     * message names the installation.
     */
    private int importInstallation(android.net.Uri uri, boolean appSettings) throws Exception {
        Jobs.Job job = Jobs.current();
        InstallationArchive.deleteLeftovers(this);
        InstallationArchive.Manifest m = InstallationArchive.readManifest(this, uri);
        stopSandbox(m.installation);
        InstallationArchive.Result r;
        try {
            r = InstallationArchive.importArchive(this, uri, appSettings, job);
        } catch (InstallationArchive.ShownException e) {
            Log.line("Failed: " + e.getMessage());
            Jobs.finish(job, false, e.getMessage());
            return 1;
        } finally {
            LinuxFilesProvider.notifyRootsChanged(this);
        }
        if (job != null) {
            job.doneText = getString(r.nixosRebuild ? R.string.job_import_done_nixos : R.string.job_import_done,
                    r.installation.label);
        }
        return 0;
    }

    private int installImage() throws Exception {
        Jobs.Job job = Jobs.current();
        Installation d = ArchImage.INSTALLATION;
        if (new Paths(this, d).rootfsInstalled()) {
            Jobs.finish(job, false, getString(R.string.image_installed_already, d.label));
            return 1;
        }
        InstallationArchive.deleteLeftovers(this);
        try {
            ArchImage.install(this, job);
        } catch (InstallationArchive.ShownException e) {
            Log.line("Failed: " + e.getMessage());
            Jobs.finish(job, false, e.getMessage());
            return 1;
        } catch (java.io.IOException e) {
            // The reason on the screen: LinDeck Go has no Log tab.
            Log.line("Failed: " + e.getMessage());
            Jobs.finish(job, false, getString(R.string.job_install_image_failed, e.getMessage()));
            return 1;
        }
        // Sessions start in the installed image.
        Settings.setDistribution(this, d);
        return 0;
    }

    /**
     * LINDA is a package of LinDeck OS, updated with the system: Build LINDA, Install LINDA and
     * Clean LINDA's Build would replace it. Returns true when the job was refused.
     */
    private boolean refuseOnLinDeckOs(Jobs.Job job) {
        if (!new Paths(this).lindeckOs()) return false;
        Log.line("LINDA comes with LinDeck OS and is updated with it (Update System)");
        Jobs.finish(job, false, getString(R.string.linda_with_lindeck_os));
        return true;
    }

    /**
     * Update System. The user's packages are recorded in the installed system, the image replaces it
     * (the home folders and the user's files carry over; the previous system is kept), and the user's
     * packages are installed again in the updated one.
     */
    private int updateImage() throws Exception {
        Jobs.Job job = Jobs.current();
        Installation d = ArchImage.INSTALLATION;
        if (!paths.rootfsInstalled()) {
            Jobs.finish(job, false, getString(R.string.job_update_image_not_installed, d.label));
            return 1;
        }
        InstallationArchive.deleteLeftovers(this);
        stopSandbox(d);
        if (job != null) Jobs.step(job, getString(R.string.job_step_record_packages));
        prepare();
        if (proot.run(true, null, "/bin/bash", "/run/lindeck/distro/image-packages.sh", "record") != 0) {
            Log.line("The installed packages could not be recorded: they are not installed again");
        }
        try {
            ArchImage.update(this, job);
        } catch (InstallationArchive.ShownException e) {
            Log.line("Failed: " + e.getMessage());
            Jobs.finish(job, false, e.getMessage());
            return 1;
        } catch (java.io.IOException e) {
            Log.line("Failed: " + e.getMessage());
            Jobs.finish(job, false, getString(R.string.job_update_image_failed, e.getMessage()));
            return 1;
        }
        // MATE, the desktop of earlier images, isn't in LinDeck OS: LinDeck Classic.
        if ("mate".equals(Settings.prefs(this).getString("desktop." + d.id, null))) {
            Settings.prefs(this).edit().remove("desktop." + d.id).apply();
        }
        if (job != null) Jobs.step(job, getString(R.string.job_step_reinstall_packages));
        String failed = reinstallPackages();
        if (job != null && !failed.isEmpty()) job.doneText = getString(R.string.job_update_image_done_failed, failed);
        return 0;
    }

    /**
     * Installs the user's packages again after Update System (image-packages.sh's lists), from the
     * repositories as root and from the AUR as the user. The lists are deleted once done; a missing
     * network leaves them for the next session start. Returns the packages that failed, or "".
     */
    private String reinstallPackages() throws Exception {
        File dir = new File(paths.rootfs, "var/lib/lindeck");
        File repo = new File(dir, "user-packages");
        File aur = new File(dir, "user-aur-packages");
        if (!repo.exists() && !aur.exists()) return "";
        prepare();
        // pacman's keyring of this phone first.
        if (new File(dir, "image-firstboot").exists()) {
            proot.run(true, null, "/bin/bash", "/run/lindeck/distro/image-firstboot.sh");
        }
        if (repo.exists()) proot.run(true, true, null, "/bin/bash", "/run/lindeck/distro/image-packages.sh", "reinstall");
        File failedList = new File(dir, "user-packages.failed");
        if (!repo.exists() && aur.exists()) {
            java.util.List<String> names = new java.util.ArrayList<>();
            for (String l : java.nio.file.Files.readAllLines(aur.toPath(), java.nio.charset.StandardCharsets.UTF_8)) {
                if (!l.trim().isEmpty()) names.add(l.trim());
            }
            if (!names.isEmpty()) {
                SoftwareSupport.refreshScripts(this, paths);
                String[] argv = new String[names.size() + 3];
                argv[0] = "/usr/bin/python3";
                argv[1] = SoftwareSupport.SCRIPT;
                argv[2] = "aur-install";
                for (int i = 0; i < names.size(); i++) argv[i + 3] = names.get(i);
                Process helper = startSudo();
                int status;
                try {
                    status = proot.run(false, true, null, argv);
                } finally {
                    if (helper != null) helper.destroy();
                }
                if (status != 0) {
                    java.nio.file.Files.write(failedList.toPath(), (String.join("\n", names) + "\n")
                                    .getBytes(java.nio.charset.StandardCharsets.UTF_8),
                            java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
                }
            }
            aur.delete();
        }
        if (repo.exists()) {
            Log.line("The packages are installed again at the next session start");
            return "";
        }
        if (!failedList.isFile()) return "";
        java.util.List<String> failed = new java.util.ArrayList<>();
        for (String l : java.nio.file.Files.readAllLines(failedList.toPath(), java.nio.charset.StandardCharsets.UTF_8)) {
            if (!l.trim().isEmpty() && !failed.contains(l.trim())) failed.add(l.trim());
        }
        failedList.delete();
        Log.line("Not installed again: " + String.join(", ", failed));
        return String.join(", ", failed);
    }

    /** Stops an installation's gVisor sandbox, whose files an export or import reads or replaces. */
    private void stopSandbox(Installation d) {
        GVisor g = GVisor.of(new Paths(this, d));
        if (g != null) g.stop();
    }

    private void releaseUri(android.net.Uri uri) {
        try {
            getContentResolver().releasePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (SecurityException ignored) {
            try {
                getContentResolver().releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (SecurityException ignored2) {
            }
        }
    }

    /** Desktop setup, or the base setup where LinDeck has no desktop setup (Gentoo). */
    private int setup() throws Exception {
        return setup(paths.distribution.distribution.desktopSetupAvailable()
                ? "/run/lindeck/distro/setup.sh" : "/run/lindeck/distro/base-setup.sh");
    }

    private int setup(String script) throws Exception {
        if (!paths.rootfsInstalled()) throw new IOException("Install " + paths.distribution.label + " first");
        int status = runScript(script);
        if (status == 0 && proot.gvisor != null) {
            // The user's ID is set now (prepare): owners, systemd units and services for the sandbox.
            prepare();
            status = runSandboxSetup();
        }
        return status;
    }

    /** Hybrid and gVisor installations: sandbox-setup.sh as root in the sandbox. */
    private int runSandboxSetup() throws Exception {
        int status = proot.run(true, null, "/bin/bash", "/run/lindeck/distro/sandbox-setup.sh",
                paths.distribution.mode.name().toLowerCase(java.util.Locale.ROOT));
        if (status != 0) Log.line("sandbox-setup.sh: exit status " + status);
        return status;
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
        // The app's IDs, which the user account has (NixOS: nixos-setup.sh puts them in its configuration).
        java.nio.file.Files.write(new File(paths.run, "app-ids").toPath(), (android.os.Process.myUid() + " "
                + android.system.Os.getgid() + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        if (paths.desktopInstalled()) proot.matchUserToAppUid();
        writePulseClientConfig();
        installSudoShim();
        SecurityKeys.install(paths);
    }

    /**
     * PulseAudio clients in the distribution: LinDeck's server, and audio through memfd shared memory
     * rather than socket messages, each of which passes through proot's tracer.
     */
    private void writePulseClientConfig() throws IOException {
        File dir = new File(paths.rootfs, "etc/pulse/client.conf.d");
        if (!dir.isDirectory()) return;
        // In a gVisor installation clients run in the sandbox, whose memory LinDeck's server can't map.
        String shm = paths.distribution.mode == SandboxMode.GVISOR ? "no" : "yes";
        String conf = "default-server = unix:/run/lindeck/pulse.sock\nautospawn = no\nenable-shm = " + shm
                + "\nenable-memfd = " + shm + "\n";
        File f = new File(dir, "lindeck.conf");
        java.nio.file.Files.write(f.toPath(), conf.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        f.setReadable(true, false);
    }

    /**
     * The session runs with the app's real UID, where setuid sudo cannot work: /usr/local/bin/sudo
     * (sudo-shim.py) runs commands through the root helper (rootd.py) instead.
     */
    private void installSudoShim() throws IOException {
        File bin = new File(paths.rootfs, "usr/local/bin");
        if (!bin.isDirectory()) return;
        File sudo = new File(bin, "sudo");
        if (paths.distribution.mode == SandboxMode.GVISOR) {
            // In the sandbox sudo itself works (set-user-ID root); the shim would hide it.
            sudo.delete();
            return;
        }
        java.nio.file.Files.copy(new File(paths.distroScripts, "sudo-shim.py").toPath(), sudo.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        sudo.setExecutable(true, false);
        sudo.setReadable(true, false);
    }

    /**
     * Outside a session: sudo for the user's commands (the shim, and a root helper until the returned
     * process is destroyed). Null in gVisor installations, where sudo itself works.
     */
    private Process startSudo() throws IOException, InterruptedException {
        installSudoShim();
        if (paths.distribution.mode == SandboxMode.GVISOR) return null;
        File socket = new File(paths.run, "root.sock");
        socket.delete();
        Process p = proot.command(true, null, "/usr/bin/python3", "/run/lindeck/distro/rootd.py").start();
        Proot.pumpAsync(p, "root helper: ");
        for (int i = 0; i < 100 && !socket.exists() && p.isAlive(); i++) Thread.sleep(100);
        return p;
    }

    private void startRootHelper() {
        try {
            rootHelper = proot.command(true, null, "/usr/bin/python3", "/run/lindeck/distro/rootd.py").start();
            Proot.pumpAsync(rootHelper, "root helper: ");
        } catch (IOException e) {
            Log.line("Root helper failed to start: " + e.getMessage());
        }
    }

    private void startSession(Jobs.Job job) {
        boolean restart = false;
        if (job != null) Jobs.begin(job);
        if (!paths.desktopInstalled()) {
            Log.line("Install the desktop first.");
            Jobs.finish(job, false, getString(R.string.job_session_not_installed, paths.distribution.label));
            setState(State.IDLE, "");
            stopSelfIfIdle();
            return;
        }
        workingJob = job;
        try {
            if (job != null) Jobs.step(job, getString(R.string.job_step_prepare));
            prepare();
            // Installs from before app-compat.sh, its bwrap replacement or MOZ_SHM_NO_SEALS existed: add them once.
            if (!fileContains(new java.io.File(paths.rootfs, "etc/profile.d/lindeck-apps.sh"), "MOZ_SHM_NO_SEALS")
                    || (paths.distribution.mode != SandboxMode.GVISOR
                            && !new java.io.File(paths.rootfs, "usr/local/bin/bwrap").isFile())) {
                proot.run(true, null, "/bin/bash", "/run/lindeck/distro/app-compat.sh");
            }
            // An installation from LinDeck's image: pacman's keyring and the machine ID of this phone.
            if (new java.io.File(paths.rootfs, "var/lib/lindeck/image-firstboot").exists()) {
                proot.run(true, null, "/bin/bash", "/run/lindeck/distro/image-firstboot.sh");
            }
            // After Update System without a network: the user's packages.
            if (paths.distribution == ArchImage.INSTALLATION
                    && (new File(paths.rootfs, "var/lib/lindeck/user-packages").exists()
                    || new File(paths.rootfs, "var/lib/lindeck/user-aur-packages").exists())) {
                if (job != null) Jobs.step(job, getString(R.string.job_step_reinstall_packages));
                reinstallPackages();
            }
            // An installation from an image built before its current settings (image-settings.sh:
            // LinDeck Classic and its programs, MATE removed): they are applied; the home folder stays.
            if (new java.io.File(paths.rootfs, "etc/lindeck-image.json").isFile()
                    && imageSettingsVersion() < IMAGE_SETTINGS_VERSION) {
                proot.run(true, null, "/bin/bash", "/run/lindeck/distro/image-settings.sh");
            }
            // LINDA builds from before the wrapper: put it in place, and keep it current.
            if (new java.io.File(paths.rootfs, "opt/linda/bin/linda").isFile()) {
                proot.run(true, null, "/bin/bash", "/run/lindeck/distro/wrap-linda.sh");
            }
            pulse.start();
            if (AudioInput.enabled(this)) audioInput.start();
            KeyBridge.start(paths.keySocket);
            Braille.start(this, paths);
            SecurityKeys.start(this, paths);
            Gamepads.start(this, paths);
            Map<String, String> env = new HashMap<>();
            env.put("LINDECK_SCREEN_READER", Settings.screenReader(this));
            env.put("LINDECK_XKB_LAYOUT", Settings.xkbLayout(this));
            env.put("LINDECK_GEOMETRY", Settings.geometry(this));
            String desktop = Settings.desktop(this);
            env.put("LINDECK_DESKTOP", desktop);
            if (Proot.storageAccess()) env.put("LINDECK_STORAGE", "/sdcard");
            boolean console = Settings.console(this);
            if (!console) installDesktopIfMissing(job, desktop);
            if (!console && "cthulhu".equals(Settings.screenReader(this)) && !paths.cthulhuInstalled()
                    && paths.distribution.distribution != Distribution.GENTOO
                    && paths.distribution.distribution != Distribution.NIXOS) {
                // On failure screenreader.sh starts Orca.
                Log.line("Installing Cthulhu");
                if (job != null) Jobs.step(job, getString(R.string.job_step_cthulhu));
                proot.run(true, true, null, "/bin/bash", "/run/lindeck/distro/cthulhu-setup.sh");
            }
            if (console && !paths.fenrirInstalled()) {
                Log.line("Installing Fenrir for console mode");
                if (job != null) Jobs.step(job, getString(R.string.job_step_fenrir));
                proot.run(true, true, null, "/bin/bash", "/run/lindeck/distro/fenrir-setup.sh");
            }
            if (job != null) Jobs.step(job, getString(console ? R.string.job_step_start_console : R.string.job_step_start));
            clearTemporaryFiles();
            if (proot.gvisor != null) {
                // systemd and the system services; in a hybrid installation, the bus the desktop uses.
                proot.gvisor.startForSession();
                runSandboxSetup();
                env.put("LINDECK_MODE", paths.distribution.mode.name().toLowerCase(java.util.Locale.ROOT));
            }
            // Wayland desktops run as display servers on LinDeck's seat; other desktops on LinDeck's X server.
            boolean seat = !console && VirtualSeat.supports(paths, desktop);
            if (seat) {
                VirtualSeat.start(paths, Settings.geometry(this));
                env.put("LINDECK_SEAT", "1");
            } else if (!console && !XServer.useXvnc(paths)) {
                XServer.start(this, paths);
                env.put("LINDECK_X_SERVER", "lorie");
            }
            Process p = proot.command(false, env, "/bin/bash",
                    console ? "/run/lindeck/distro/console.sh" : "/run/lindeck/distro/session.sh").start();
            session = p;
            startRootHelper();
            if (!console) {
                screenReader = new ScreenReaderRunner(proot, paths);
                screenReader.start(Settings.screenReader(this));
                if (XServer.useXvnc(paths)) ClipboardSync.start(this, paths.vncSocket);
                else ClipboardSync.startBridge(this, new File(paths.run, "clipboard.sock"));
            }
            acquireWakeLock();
            workingJob = null;
            Jobs.finish(job, true, null);
            setState(State.RUNNING, getString(R.string.status_running));
            deleteRollbackLater(p);
            Proot.pump(p, "");
            int status = p.waitFor();
            Log.line("Session exited with status " + status);
            File restartFile = new File(paths.rootfs, "tmp/lindeck-restart");
            restart = (status == RESTART_STATUS || restartFile.exists()) && !restartPending;
            restartFile.delete();
        } catch (Exception e) {
            Log.line("Session failed: " + e.getMessage());
        }
        workingJob = null;
        Jobs.finish(job, false, getString(R.string.job_session_failed));
        cleanUp();
        // Restart in the desktop's Shut Down (lindeck-wm): the session again.
        if (restart) send(this, ACTION_START);
    }

    /**
     * What a reboot clears: /tmp (also /dev/shm) with the session's runtime directory, X and ICE
     * sockets and locks, D-Bus and speech-dispatcher sockets; and LinDeck's own sockets in /run/lindeck.
     */
    /**
     * After Update System: the previous system is deleted once this session in the updated one has
     * run for ArchImage.ROLLBACK_KEEP_MS.
     */
    private void deleteRollbackLater(Process p) {
        if (paths.distribution != ArchImage.INSTALLATION || !ArchImage.rollbackDir(this).exists()) return;
        new Thread(() -> {
            try {
                Thread.sleep(ArchImage.ROLLBACK_KEEP_MS);
            } catch (InterruptedException e) {
                return;
            }
            if (session == p && p.isAlive()) ArchImage.deleteRollback(this);
        }, "delete previous system").start();
    }

    /** The version image-settings.sh wrote to /etc/lindeck/image-settings; 0 before it wrote one. */
    private int imageSettingsVersion() {
        try {
            String s = new String(java.nio.file.Files.readAllBytes(
                    new File(paths.rootfs, "etc/lindeck/image-settings").toPath()), java.nio.charset.StandardCharsets.UTF_8);
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private void installDesktopIfMissing(Jobs.Job job, String desktop) throws Exception {
        // Arch Linux ARM and Gentoo: the user installs desktops; desktop.sh starts an installed one.
        if (!paths.distribution.distribution.managed()) return;
        for (int i = 0; i < Settings.DESKTOPS.length; i++) {
            if (!Settings.DESKTOPS[i].equals(desktop)) continue;
            if (paths.programInstalled(Settings.DESKTOP_BINARIES[i])) return;
            if (job != null) Jobs.step(job, getString(R.string.job_step_desktop, desktopName(this, desktop)));
            setState(State.WORKING, getString(R.string.status_installing_desktop, desktop));
            Log.line("Installing desktop " + desktop);
            proot.run(true, true, null, "/bin/bash", "/run/lindeck/distro/desktops.sh", "install", desktop);
            setState(State.WORKING, getString(R.string.status_starting));
        }
    }

    private void clearTemporaryFiles() {
        File[] tmp = new File(paths.rootfs, "tmp").listFiles();
        if (tmp != null) {
            for (File f : tmp) {
                // The X socket folder stays: a running gVisor sandbox has it mounted (GVisor.spec).
                if (f.getName().equals(".X11-unix")) {
                    File[] sockets = f.listFiles();
                    if (sockets != null) for (File s : sockets) RootfsInstaller.deleteTree(s);
                } else {
                    RootfsInstaller.deleteTree(f);
                }
            }
        }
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
            Jobs.cancel(workingJob);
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
        if (proot.gvisor != null) proot.gvisor.stop();
        KeyBridge.stop();
        ClipboardSync.stop();
        Braille.stop();
        SecurityKeys.stop();
        Gamepads.stop();
        XServer.stop();
        VirtualSeat.stop();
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
            Jobs.Job job = restartJob;
            restartJob = null;
            new Thread(() -> startSession(job), "session").start();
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
            GVisor.stopAll();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
    }

    private void setState(State s, String d) {
        state = s;
        detail = d;
        if (s != State.IDLE) {
            notifiedText = null;
            new android.os.Handler(android.os.Looper.getMainLooper()).post(this::updateNotification);
        }
        for (StateListener l : listeners) l.onState(s, d);
    }

    /** The first running job, or null. */
    private static Jobs.Job runningJob() {
        for (Jobs.Job j : Jobs.all()) if (!j.finished() && !j.queued) return j;
        return null;
    }

    /** The notification shows the running job, its step and its progress; on the main thread. */
    private void updateNotification() {
        if (state == State.IDLE) return;
        Jobs.Job job = runningJob();
        String text = state == State.RUNNING ? getString(R.string.status_running) : detail;
        int progress = -2;
        if (job != null) {
            text = job.step.isEmpty() ? job.title : job.title + ": " + job.step;
            double f = job.fraction();
            progress = f < 0 ? -1 : (int) (f * 100);
        }
        long now = android.os.SystemClock.elapsedRealtime();
        boolean textChanged = !text.equals(notifiedText);
        if (!textChanged && (progress == notifiedProgress || now - notifiedAt < 1000)) return;
        notifiedText = text;
        notifiedProgress = progress;
        notifiedAt = now;
        Notification.Builder b = notificationBuilder(text);
        if (progress >= -1) b.setProgress(100, Math.max(progress, 0), progress == -1);
        getSystemService(NotificationManager.class).notify(NOTIFICATION, b.build());
    }

    private Notification notification(String text) {
        return notificationBuilder(text).build();
    }

    private Notification.Builder notificationBuilder(String text) {
        // The launcher entry: LinDeck's main screen, or LinDeck Go's.
        Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
        PendingIntent open = PendingIntent.getActivity(this, 0, launch != null ? launch : new Intent(this, MainActivity.class),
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
                .setOngoing(true);
    }

    @Override
    public void onDestroy() {
        Jobs.removeListener(jobsListener);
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
