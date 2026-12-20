package io.github.aaron_gh.lindeck;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Unix socket server in LinDeck's private run directory (/run/lindeck/keys.sock in the distribution).
 * keyinject.py connects and receives 4-byte records: u8 action (1 press, 0 release), u8 0, u16 LE
 * evdev code; and text records (see {@link #sendText}). One client at a time; a new connection replaces the old one.
 */
final class KeyBridge {
    private static KeyBridge instance;

    private final File path;
    private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> new Thread(r, "key writer"));
    private LocalServerSocket server;
    private LocalSocket bindSocket;
    private volatile LocalSocket client;
    private volatile boolean running;

    private KeyBridge(File path) {
        this.path = path;
    }

    static synchronized KeyBridge start(File path) throws IOException {
        if (instance == null) {
            instance = new KeyBridge(path);
            instance.open();
        }
        return instance;
    }

    static synchronized void stop() {
        if (instance != null) {
            instance.close();
            instance = null;
        }
    }

    /**
     * True while the injector in the session is connected, or on LinDeck's seat (Wayland desktops)
     * while the compositor has the keyboard open; keys are captured only then.
     */
    static boolean connected() {
        if (VirtualSeat.active()) return VirtualSeat.keyboardConnected();
        KeyBridge b = instance;
        return b != null && b.client != null;
    }

    static void send(boolean down, int evdev) {
        if (VirtualSeat.active()) {
            KeyLog.line("  bridge: to the virtual seat");
            VirtualSeat.key(down, evdev);
            return;
        }
        KeyBridge b = instance;
        if (b == null) return;
        byte[] rec = {(byte) (down ? 1 : 0), 0, (byte) (evdev & 0xFF), (byte) ((evdev >> 8) & 0xFF)};
        b.writer.execute(() -> b.write(rec));
    }

    /** Types text in the session: record 2, u8 0, u16 LE byte length, UTF-8 bytes (at most 65535). */
    static void sendText(String text) {
        if (VirtualSeat.active()) {
            VirtualSeat.type(text);
            return;
        }
        KeyBridge b = instance;
        if (b == null || text.isEmpty()) return;
        byte[] utf8 = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        int n = Math.min(utf8.length, 0xFFFF);
        byte[] rec = new byte[4 + n];
        rec[0] = 2;
        rec[2] = (byte) (n & 0xFF);
        rec[3] = (byte) ((n >> 8) & 0xFF);
        System.arraycopy(utf8, 0, rec, 4, n);
        b.writer.execute(() -> b.write(rec));
    }

    private void open() throws IOException {
        path.getParentFile().mkdirs();
        path.delete();
        bindSocket = new LocalSocket(LocalSocket.SOCKET_STREAM);
        bindSocket.bind(new LocalSocketAddress(path.getAbsolutePath(), LocalSocketAddress.Namespace.FILESYSTEM));
        server = new LocalServerSocket(bindSocket.getFileDescriptor());
        running = true;
        Thread t = new Thread(this::acceptLoop, "key bridge");
        t.setDaemon(true);
        t.start();
    }

    private void acceptLoop() {
        while (running) {
            try {
                LocalSocket s = server.accept();
                LocalSocket old = client;
                client = s;
                if (old != null) closeQuietly(old);
                Log.line("Key injector connected");
                SandFlyKeys.update();
                // Detect disconnection: the injector sends nothing, so read returns -1 on close.
                Thread watch = new Thread(() -> {
                    try {
                        while (s.getInputStream().read() >= 0) {
                            // ignore
                        }
                    } catch (IOException ignored) {
                    }
                    if (client == s) {
                        client = null;
                        Log.line("Key injector disconnected");
                        SandFlyKeys.update();
                    }
                }, "key bridge watch");
                watch.setDaemon(true);
                watch.start();
            } catch (IOException e) {
                if (running) Log.line("Key bridge: " + e.getMessage());
                return;
            }
        }
    }

    private void write(byte[] rec) {
        LocalSocket s = client;
        if (s == null) {
            KeyLog.line("  bridge: no injector connected, record dropped");
            return;
        }
        try {
            OutputStream os = s.getOutputStream();
            os.write(rec);
            os.flush();
        } catch (IOException e) {
            KeyLog.line("  bridge: write failed: " + e.getMessage());
            if (client == s) {
                client = null;
                SandFlyKeys.update();
            }
            closeQuietly(s);
        }
    }

    private void close() {
        running = false;
        try {
            // Unblocks accept(); closing a server socket made from a descriptor does not.
            android.system.Os.shutdown(bindSocket.getFileDescriptor(), android.system.OsConstants.SHUT_RDWR);
        } catch (android.system.ErrnoException ignored) {
        }
        LocalSocket c = client;
        client = null;
        if (c != null) closeQuietly(c);
        SandFlyKeys.update();
        try {
            server.close();
        } catch (IOException ignored) {
        }
        closeQuietly(bindSocket);
        path.delete();
        writer.shutdown();
    }

    private static void closeQuietly(LocalSocket s) {
        try {
            s.close();
        } catch (IOException ignored) {
        }
    }
}
