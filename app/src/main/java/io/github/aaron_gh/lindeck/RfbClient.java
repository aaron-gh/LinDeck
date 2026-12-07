package io.github.aaron_gh.lindeck;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Minimal RFB 3.8 client for Xvnc's Unix socket in LinDeck's private storage: no authentication
 * (the socket is private), 32-bit pixels, Raw, CopyRect and DesktopSize encodings, pointer events.
 * Keys go to the session through LinDeck Keyboard, not through this connection.
 */
final class RfbClient {
    interface Listener {
        void onResize(int width, int height);

        /** The framebuffer changed; pixels are in {@link #pixels} (ARGB). */
        void onUpdate();

        void onClosed(String reason);
    }

    private static final int ENC_RAW = 0, ENC_COPY_RECT = 1, ENC_DESKTOP_SIZE = -223;

    private final File path;
    private final Listener listener;
    private LocalSocket socket;
    private DataInputStream in;
    private DataOutputStream out;
    private volatile boolean running;
    volatile int width, height;
    /** ARGB pixels, width * height; read and written under this object's lock. */
    int[] pixels = new int[0];
    private byte[] row = new byte[0];

    RfbClient(File path, Listener listener) {
        this.path = path;
        this.listener = listener;
    }

    void start() {
        running = true;
        Thread t = new Thread(this::run, "rfb");
        t.setDaemon(true);
        t.start();
    }

    void stop() {
        running = false;
        try {
            if (socket != null) socket.close();
        } catch (IOException ignored) {
        }
    }

    /** RFB button mask: 1 left, 2 middle, 4 right, 8 wheel up, 16 wheel down. */
    synchronized void pointer(int mask, int x, int y) {
        if (out == null) return;
        try {
            out.writeByte(5);
            out.writeByte(mask);
            out.writeShort(Math.max(0, Math.min(width - 1, x)));
            out.writeShort(Math.max(0, Math.min(height - 1, y)));
            out.flush();
        } catch (IOException e) {
            stop();
        }
    }

    private void run() {
        String reason = "closed";
        try {
            socket = new LocalSocket(LocalSocket.SOCKET_STREAM);
            socket.connect(new LocalSocketAddress(path.getAbsolutePath(), LocalSocketAddress.Namespace.FILESYSTEM));
            in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 1 << 16));
            DataOutputStream o = new DataOutputStream(socket.getOutputStream());
            handshake(o);
            synchronized (this) {
                out = o;
            }
            requestUpdate(false);
            while (running) readMessage();
        } catch (IOException e) {
            reason = e.getMessage() == null ? "closed" : e.getMessage();
        }
        running = false;
        listener.onClosed(reason);
    }

    private void handshake(DataOutputStream o) throws IOException {
        int[] size = handshake(in, o);
        resize(size[0], size[1]);
        // 32 bpp, depth 24, little endian, true colour, 0x00RRGGBB.
        o.write(new byte[]{0, 0, 0, 0, 32, 24, 0, 1, 0, (byte) 255, 0, (byte) 255, 0, (byte) 255, 16, 8, 0, 0, 0, 0});
        o.writeByte(2);
        o.writeByte(0);
        o.writeShort(3);
        o.writeInt(ENC_COPY_RECT);
        o.writeInt(ENC_RAW);
        o.writeInt(ENC_DESKTOP_SIZE);
        o.flush();
    }

    /**
     * RFB 3.8 to ServerInit, with no authentication and a shared session, so that other connections
     * stay open. Returns the framebuffer width and height.
     */
    static int[] handshake(DataInputStream in, DataOutputStream o) throws IOException {
        byte[] version = new byte[12];
        in.readFully(version);
        o.write("RFB 003.008\n".getBytes(StandardCharsets.US_ASCII));
        o.flush();
        int types = in.readUnsignedByte();
        if (types == 0) throw new IOException(readReason(in));
        boolean none = false;
        for (int i = 0; i < types; i++) if (in.readUnsignedByte() == 1) none = true;
        if (!none) throw new IOException("the VNC server requires authentication");
        o.writeByte(1);
        o.flush();
        if (in.readInt() != 0) throw new IOException(readReason(in));
        o.writeByte(1); // shared
        o.flush();
        int w = in.readUnsignedShort(), h = in.readUnsignedShort();
        skip(in, 16);
        byte[] name = new byte[in.readInt()];
        in.readFully(name);
        return new int[]{w, h};
    }

    /** Skips [n] bytes; DataInputStream.skipBytes may skip fewer. */
    static void skip(DataInputStream in, long n) throws IOException {
        while (n > 0) {
            int skipped = in.skipBytes((int) Math.min(n, Integer.MAX_VALUE));
            if (skipped <= 0) {
                in.readByte();
                skipped = 1;
            }
            n -= skipped;
        }
    }

    private static String readReason(DataInputStream in) throws IOException {
        byte[] r = new byte[in.readInt()];
        in.readFully(r);
        return new String(r, StandardCharsets.UTF_8);
    }

    private synchronized void requestUpdate(boolean incremental) throws IOException {
        out.writeByte(3);
        out.writeByte(incremental ? 1 : 0);
        out.writeShort(0);
        out.writeShort(0);
        out.writeShort(width);
        out.writeShort(height);
        out.flush();
    }

    private void readMessage() throws IOException {
        int type = in.readUnsignedByte();
        switch (type) {
            case 0: {
                skip(in, 1);
                int rects = in.readUnsignedShort();
                for (int i = 0; i < rects; i++) readRect();
                listener.onUpdate();
                requestUpdate(true);
                break;
            }
            case 1:
                skip(in, 3);
                skip(in, in.readUnsignedShort() * 6);
                break;
            case 2:
                break;
            case 3:
                // ServerCutText: the clipboard goes through ClipboardSync's connection.
                skip(in, 3);
                skip(in, Math.abs((long) in.readInt()));
                break;
            default:
                throw new IOException("unknown VNC message " + type);
        }
    }

    private void readRect() throws IOException {
        int x = in.readUnsignedShort(), y = in.readUnsignedShort();
        int w = in.readUnsignedShort(), h = in.readUnsignedShort();
        int enc = in.readInt();
        if (enc == ENC_RAW) {
            if (row.length < w * 4) row = new byte[w * 4];
            for (int r = 0; r < h; r++) {
                in.readFully(row, 0, w * 4);
                synchronized (this) {
                    int base = (y + r) * width + x;
                    if (y + r >= height) continue;
                    for (int c = 0, b = 0; c < w && x + c < width; c++, b += 4) {
                        pixels[base + c] = 0xFF000000 | ((row[b + 2] & 0xFF) << 16) | ((row[b + 1] & 0xFF) << 8)
                                | (row[b] & 0xFF);
                    }
                }
            }
        } else if (enc == ENC_COPY_RECT) {
            int sx = in.readUnsignedShort(), sy = in.readUnsignedShort();
            synchronized (this) {
                int[] tmp = new int[w * h];
                for (int r = 0; r < h; r++) System.arraycopy(pixels, (sy + r) * width + sx, tmp, r * w, w);
                for (int r = 0; r < h; r++) System.arraycopy(tmp, r * w, pixels, (y + r) * width + x, w);
            }
        } else if (enc == ENC_DESKTOP_SIZE) {
            resize(w, h);
        } else {
            throw new IOException("unexpected VNC encoding " + enc);
        }
    }

    private void resize(int w, int h) {
        synchronized (this) {
            width = w;
            height = h;
            pixels = new int[w * h];
        }
        listener.onResize(w, h);
    }
}
