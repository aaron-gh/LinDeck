package io.github.aaron_gh.lindeck;

import android.content.Context;
import android.content.res.AssetManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;

/**
 * PulseAudio built for Android (Bionic), playing through AAudio. Programs in the distribution
 * connect to its socket, /run/lindeck/pulse.sock.
 */
final class PulseServer {
    private final Context context;
    private final Paths paths;
    private Process process;
    private volatile boolean wanted;
    /** module-pipe-source (Android audio input) is loaded. */
    private volatile boolean inputLoaded;

    PulseServer(Context context, Paths paths) {
        this.context = context;
        this.paths = paths;
    }

    synchronized void start() throws IOException {
        if (process != null && process.isAlive()) return;
        wanted = true;
        spawn();
        Thread watch = new Thread(this::watch, "pulseaudio watch");
        watch.setDaemon(true);
        watch.start();
    }

    /** Restarts PulseAudio if it exits while the session runs (e.g. the phantom process killer). */
    private void watch() {
        while (wanted) {
            Process p;
            synchronized (this) {
                p = process;
            }
            if (p == null) return;
            try {
                int status = p.waitFor();
                if (!wanted) return;
                Log.line("PulseAudio exited with status " + status + "; restarting");
                Thread.sleep(500);
                synchronized (this) {
                    if (wanted) spawn();
                }
            } catch (InterruptedException e) {
                return;
            } catch (IOException e) {
                Log.line("PulseAudio restart failed: " + e.getMessage());
                return;
            }
        }
    }

    private void spawn() throws IOException {
        File modules = new File(paths.pulse, "modules");
        copyAssetDir(context.getAssets(), "pulseaudio/modules", modules);
        File tmp = new File(paths.pulse, "tmp");
        tmp.mkdirs();
        paths.pulseSocket.delete();
        // module-pipe-source fails if its FIFO exists, as after PulseAudio was killed.
        paths.pulseInputFifo.delete();
        inputLoaded = AudioInput.enabled(context);
        String config = "load-module module-native-protocol-unix auth-anonymous=1 auth-cookie-enabled=false socket=\""
                + paths.pulseSocket.getAbsolutePath() + "\"\n"
                + "load-module module-aaudio-sink volume=1.0 performance_mode=1 low_latency=true\n";
        if (inputLoaded) {
            config += ".nofail\nload-module module-pipe-source " + AudioInput.moduleArgs(paths.pulseInputFifo) + "\n"
                    + "set-default-source " + AudioInput.SOURCE_NAME + "\n.fail\n";
        }
        Files.write(new File(paths.pulse, "default.pa").toPath(), config.getBytes(StandardCharsets.UTF_8));

        ProcessBuilder pb = new ProcessBuilder(paths.nativeLibDir + "/libpulseaudio.so",
                "--system=false", "--disable-shm=false", "--enable-memfd=true", "--fail=true", "-n", "--file=default.pa",
                "--daemonize=false", "--use-pid-file=false", "--exit-idle-time=-1",
                "--dl-search-path=" + modules.getAbsolutePath());
        pb.directory(paths.pulse);
        pb.redirectErrorStream(true);
        Map<String, String> env = pb.environment();
        env.put("LD_LIBRARY_PATH", "/system/lib64:" + paths.nativeLibDir + ":" + modules.getAbsolutePath());
        env.put("HOME", paths.pulse.getAbsolutePath());
        env.put("TMPDIR", tmp.getAbsolutePath());
        process = pb.start();
        Proot.pumpAsync(process, "pulseaudio: ");
        for (int i = 0; i < 50 && !paths.pulseSocket.exists() && process.isAlive(); i++) {
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (!process.isAlive()) throw new IOException("PulseAudio exited with status " + process.exitValue());
        Log.line("PulseAudio started");
    }

    synchronized boolean running() {
        return wanted && process != null && process.isAlive();
    }

    /** Loads or unloads the audio input source in the running server, with pactl in the distribution. */
    void setInputLoaded(Proot proot, boolean load) {
        if (load == inputLoaded || !running()) return;
        try {
            int status;
            if (load) {
                paths.pulseInputFifo.delete();
                status = proot.run(false, null, "pactl", "load-module", "module-pipe-source",
                        AudioInput.moduleArgs(paths.pulseInputFifo));
                if (status == 0) proot.run(false, null, "pactl", "set-default-source", AudioInput.SOURCE_NAME);
            } else {
                status = proot.run(false, null, "pactl", "unload-module", "module-pipe-source");
            }
            if (status == 0) inputLoaded = load;
            else Log.line("pactl exited with status " + status);
        } catch (IOException e) {
            Log.line("pactl failed: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    synchronized void stop() {
        wanted = false;
        if (process != null) {
            process.destroy();
            process = null;
        }
        paths.pulseSocket.delete();
        paths.pulseInputFifo.delete();
    }

    static void copyAssetDir(AssetManager assets, String dir, File out) throws IOException {
        out.mkdirs();
        String[] names = assets.list(dir);
        if (names == null) return;
        byte[] buf = new byte[1 << 16];
        for (String name : names) {
            if (name.equals("__pycache__")) continue;
            File target = new File(out, name);
            InputStream in;
            try {
                in = assets.open(dir + "/" + name);
            } catch (java.io.FileNotFoundException e) {
                // A folder (lindeckwm, the Python package of lindeck-wm).
                copyAssetDir(assets, dir + "/" + name, target);
                continue;
            }
            try (InputStream i = in; OutputStream os = new FileOutputStream(target)) {
                int n;
                while ((n = i.read(buf)) > 0) os.write(buf, 0, n);
            }
            target.setExecutable(true, true);
        }
    }
}
