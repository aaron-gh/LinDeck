package io.github.aaron_gh.lindeck;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Unix socket server in LinDeck's run directory (/run/lindeck/braille.sock in the distribution) for
 * brailled.py, which runs BRLTTY on the braille display SandFly lends. One client at a time.
 *
 * <p>Frames: u8 type, u32 big-endian length, payload. To brailled.py: D display (JSON), N no
 * display, T taken (payload: HID report descriptor; over USB, with the usbfs file descriptor), S give
 * the display back, d data from the display. From brailled.py: w data to the display, A the device
 * is closed after S.
 */
final class BrailleBridge {
    interface Listener {
        void onConnected();

        void onDisconnected();

        void onFrame(char type, byte[] payload);
    }

    private final File path;
    private final Listener listener;
    private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> new Thread(r, "braille writer"));
    private LocalServerSocket server;
    private LocalSocket bindSocket;
    private volatile LocalSocket client;
    private volatile boolean running;

    BrailleBridge(File path, Listener listener) {
        this.path = path;
        this.listener = listener;
    }

    boolean connected() {
        return client != null;
    }

    void open() throws IOException {
        path.getParentFile().mkdirs();
        path.delete();
        bindSocket = new LocalSocket(LocalSocket.SOCKET_STREAM);
        bindSocket.bind(new LocalSocketAddress(path.getAbsolutePath(), LocalSocketAddress.Namespace.FILESYSTEM));
        server = new LocalServerSocket(bindSocket.getFileDescriptor());
        running = true;
        Thread t = new Thread(this::acceptLoop, "braille bridge");
        t.setDaemon(true);
        t.start();
    }

    void close() {
        running = false;
        try {
            // Unblocks accept(); closing a server socket made from a descriptor does not.
            android.system.Os.shutdown(bindSocket.getFileDescriptor(), android.system.OsConstants.SHUT_RDWR);
        } catch (android.system.ErrnoException ignored) {
        }
        LocalSocket c = client;
        client = null;
        if (c != null) closeQuietly(c);
        try {
            server.close();
        } catch (IOException ignored) {
        }
        closeQuietly(bindSocket);
        path.delete();
        writer.shutdown();
    }

    /** Sends a frame; [fd], if not null, goes with it and is closed once sent. Any thread. */
    void send(char type, byte[] payload, android.os.ParcelFileDescriptor fd) {
        byte[] frame = new byte[5 + payload.length];
        frame[0] = (byte) type;
        frame[1] = (byte) (payload.length >>> 24);
        frame[2] = (byte) (payload.length >>> 16);
        frame[3] = (byte) (payload.length >>> 8);
        frame[4] = (byte) payload.length;
        System.arraycopy(payload, 0, frame, 5, payload.length);
        try {
            writer.execute(() -> write(frame, fd));
        } catch (java.util.concurrent.RejectedExecutionException e) {
            closeQuietly(fd);
        }
    }

    void send(char type, byte[] payload) {
        send(type, payload, null);
    }

    private void write(byte[] frame, android.os.ParcelFileDescriptor fd) {
        LocalSocket s = client;
        try {
            if (s == null) return;
            if (fd != null) s.setFileDescriptorsForSend(new FileDescriptor[]{fd.getFileDescriptor()});
            OutputStream os = s.getOutputStream();
            os.write(frame);
            os.flush();
            if (fd != null) s.setFileDescriptorsForSend(null);
        } catch (IOException e) {
            if (client == s) client = null;
            if (s != null) closeQuietly(s);
        } finally {
            closeQuietly(fd);
        }
    }

    private void acceptLoop() {
        while (running) {
            LocalSocket s;
            try {
                s = server.accept();
            } catch (IOException e) {
                if (running) Log.line("Braille bridge: " + e.getMessage());
                return;
            }
            LocalSocket old = client;
            client = s;
            if (old != null) closeQuietly(old);
            listener.onConnected();
            Thread reader = new Thread(() -> read(s), "braille bridge read");
            reader.setDaemon(true);
            reader.start();
        }
    }

    private void read(LocalSocket s) {
        try {
            DataInputStream in = new DataInputStream(s.getInputStream());
            while (true) {
                int type = in.readUnsignedByte();
                int length = in.readInt();
                if (length < 0 || length > 1 << 20) break;
                byte[] payload = new byte[length];
                in.readFully(payload);
                listener.onFrame((char) type, payload);
            }
        } catch (IOException ignored) {
        }
        if (client == s) {
            client = null;
            listener.onDisconnected();
        }
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (IOException ignored) {
        }
    }
}
