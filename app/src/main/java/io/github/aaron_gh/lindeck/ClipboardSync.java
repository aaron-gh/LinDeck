package io.github.aaron_gh.lindeck;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

/**
 * Text between the Android clipboard and the Linux clipboard (X CLIPBOARD selection). With LinDeck's
 * X server, through clipboard.py in the session, which connects to /run/lindeck/clipboard.sock
 * (messages both ways: a 4-byte big-endian length and UTF-8 text). With Xvnc, through a connection to
 * its VNC socket with the Extended Clipboard pseudo-encoding (UTF-8 text): Xvnc sends each Linux
 * copy; Android text is announced to Xvnc, which takes the X selection and asks for the text when a
 * Linux program pastes.
 *
 * Android lets an app read its clipboard only while one of its windows has input focus: Android text
 * goes to Linux when a LinDeck window gets focus and, while it has focus, at each copy.
 * {@link ClipboardActivity} takes focus briefly when keyboard capture turns on.
 */
final class ClipboardSync {
    private static final int ENC_EXTENDED_CLIPBOARD = 0xC0A1E5CE;
    private static final int TEXT = 1;
    private static final int CAPS = 1 << 24, REQUEST = 1 << 25, PEEK = 1 << 26, NOTIFY = 1 << 27, PROVIDE = 1 << 28;
    /** Largest text accepted from Linux and announced in the capabilities. */
    private static final int MAX_TEXT = 1 << 20;
    private static final String LABEL = "Linux";

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static Thread thread;
    private static volatile boolean running;
    private static volatile LocalSocket socket;
    private static volatile DataOutputStream out;
    private static volatile ClipboardManager clipboard;
    private static ClipboardManager.OnPrimaryClipChangedListener listener;
    /** Text Linux has from Android: provided when Xvnc asks for it. */
    private static volatile String androidText;
    /** The text last passed in either direction, so that it isn't passed back. */
    private static volatile String lastText;
    /** LinDeck's X server: clipboard.py's connection; null with Xvnc. */
    private static volatile LocalSocket bridge;
    private static volatile boolean bridgeMode;

    private ClipboardSync() {
    }

    static boolean enabled(Context c) {
        return Settings.prefs(c).getBoolean("clipboard_sync", true);
    }

    static boolean running() {
        return running;
    }

    /** For a desktop session: connects to Xvnc's socket once it is there, and again after it closes. */
    static synchronized void start(Context c, File vncSocket) {
        start(c, false, () -> loop(vncSocket));
    }

    /** For a session with LinDeck's X server: clipboard.py connects to this socket. */
    static synchronized void startBridge(Context c, File socketPath) {
        start(c, true, () -> serve(socketPath));
    }

    private static void start(Context c, boolean bridged, Runnable transport) {
        if (running || !enabled(c)) return;
        Context app = c.getApplicationContext();
        running = true;
        bridgeMode = bridged;
        lastText = null;
        androidText = null;
        thread = new Thread(transport, "clipboard");
        thread.setDaemon(true);
        thread.start();
        main.post(() -> {
            clipboard = app.getSystemService(ClipboardManager.class);
            // Called only while Android lets LinDeck read the clipboard.
            listener = () -> fromAndroid(app);
            clipboard.addPrimaryClipChangedListener(listener);
        });
    }

    static synchronized void stop() {
        running = false;
        closeSocket();
        if (thread != null) thread.interrupt();
        thread = null;
        main.post(() -> {
            if (clipboard != null && listener != null) clipboard.removePrimaryClipChangedListener(listener);
            listener = null;
        });
    }

    /** clipboard.py's connections, one at a time; each sends Linux copies and receives Android text. */
    private static void serve(File path) {
        path.delete();
        LocalSocket bind = new LocalSocket(LocalSocket.SOCKET_STREAM);
        try {
            bind.bind(new LocalSocketAddress(path.getAbsolutePath(), LocalSocketAddress.Namespace.FILESYSTEM));
            android.net.LocalServerSocket server = new android.net.LocalServerSocket(bind.getFileDescriptor());
            socket = bind;
            while (running) {
                LocalSocket s = server.accept();
                bridge = s;
                Log.line("Clipboard sync connected");
                if (androidText != null) sendBridge(androidText);
                try {
                    DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 1 << 14));
                    while (running) {
                        int length = in.readInt();
                        if (length < 0 || length > MAX_TEXT) throw new IOException("text over " + MAX_TEXT + " bytes");
                        byte[] b = new byte[length];
                        in.readFully(b);
                        fromLinux(new String(b, StandardCharsets.UTF_8));
                    }
                } catch (IOException e) {
                    if (running) Log.line("Clipboard sync: connection closed");
                } finally {
                    bridge = null;
                    try {
                        s.close();
                    } catch (IOException ignored) {
                    }
                }
            }
        } catch (IOException e) {
            if (running) Log.line("Clipboard sync: " + e.getMessage());
        } finally {
            path.delete();
        }
    }

    private static void sendBridge(String text) {
        LocalSocket s = bridge;
        if (s == null) return;
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        try {
            synchronized (ClipboardSync.class) {
                DataOutputStream o = new DataOutputStream(s.getOutputStream());
                o.writeInt(utf8.length);
                o.write(utf8);
                o.flush();
            }
        } catch (IOException e) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static void closeSocket() {
        LocalSocket b = bridge;
        if (b != null) {
            try {
                b.close();
            } catch (IOException ignored) {
            }
        }
        LocalSocket s = socket;
        if (s != null && bridgeMode) {
            try {
                // Unblocks accept(); closing a server socket made from a descriptor doesn't.
                android.system.Os.shutdown(s.getFileDescriptor(), android.system.OsConstants.SHUT_RDWR);
            } catch (android.system.ErrnoException ignored) {
            }
        }
        if (s == null) return;
        try {
            s.close();
        } catch (IOException ignored) {
        }
    }

    private static void loop(File path) {
        String lastError = null;
        while (running) {
            if (path.exists()) {
                try {
                    connect(path);
                    lastError = null;
                } catch (IOException e) {
                    String error = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                    if (running && !error.equals(lastError)) Log.line("Clipboard sync: " + error);
                    lastError = error;
                } finally {
                    synchronized (ClipboardSync.class) {
                        out = null;
                    }
                    closeSocket();
                    socket = null;
                }
            }
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private static void connect(File path) throws IOException {
        LocalSocket s = new LocalSocket(LocalSocket.SOCKET_STREAM);
        socket = s;
        s.connect(new LocalSocketAddress(path.getAbsolutePath(), LocalSocketAddress.Namespace.FILESYSTEM));
        DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 1 << 14));
        DataOutputStream o = new DataOutputStream(s.getOutputStream());
        RfbClient.handshake(in, o);
        // SetEncodings: Raw (no framebuffer updates are requested) and Extended Clipboard.
        o.writeByte(2);
        o.writeByte(0);
        o.writeShort(2);
        o.writeInt(0);
        o.writeInt(ENC_EXTENDED_CLIPBOARD);
        o.flush();
        synchronized (ClipboardSync.class) {
            out = o;
        }
        Log.line("Clipboard sync connected");
        while (running) {
            int type = in.readUnsignedByte();
            switch (type) {
                case 1: // SetColourMapEntries
                    RfbClient.skip(in, 3);
                    RfbClient.skip(in, in.readUnsignedShort() * 6L);
                    break;
                case 2: // Bell
                    break;
                case 3: { // ServerCutText
                    RfbClient.skip(in, 3);
                    int length = in.readInt();
                    if (length >= 0) {
                        // Without the extension: ISO 8859-1.
                        byte[] b = readLimited(in, length);
                        if (b != null) fromLinux(new String(b, StandardCharsets.ISO_8859_1));
                    } else {
                        byte[] b = readLimited(in, -(long) length);
                        if (b != null) extended(b);
                    }
                    break;
                }
                default:
                    throw new IOException("unexpected VNC message " + type);
            }
        }
    }

    /** The message's bytes, or null (skipped) when it is larger than {@link #MAX_TEXT} allows. */
    private static byte[] readLimited(DataInputStream in, long length) throws IOException {
        if (length > MAX_TEXT + 1024) {
            RfbClient.skip(in, length);
            Log.line("Clipboard sync: Linux text over " + MAX_TEXT + " bytes not copied");
            return null;
        }
        byte[] b = new byte[(int) length];
        in.readFully(b);
        return b;
    }

    private static void extended(byte[] message) throws IOException {
        if (message.length < 4) return;
        DataInputStream m = new DataInputStream(new ByteArrayInputStream(message));
        int flags = m.readInt();
        if ((flags & CAPS) != 0) {
            // The server's capabilities: reply with LinDeck's. Text only, up to MAX_TEXT unrequested.
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            DataOutputStream d = new DataOutputStream(b);
            d.writeInt(CAPS | REQUEST | PEEK | NOTIFY | PROVIDE | TEXT);
            d.writeInt(MAX_TEXT);
            send(b.toByteArray());
            // Android text from before this connection.
            if (androidText != null) sendFlags(NOTIFY | TEXT);
        } else if ((flags & REQUEST) != 0) {
            if ((flags & TEXT) != 0) provide();
        } else if ((flags & PEEK) != 0) {
            String text = androidText;
            sendFlags(NOTIFY | (text != null ? TEXT : 0));
        } else if ((flags & NOTIFY) != 0) {
            // Linux has new text: ask for it.
            if ((flags & TEXT) != 0) sendFlags(REQUEST | TEXT);
        } else if ((flags & PROVIDE) != 0) {
            if ((flags & TEXT) == 0) return;
            DataInputStream z = new DataInputStream(new InflaterInputStream(
                    new ByteArrayInputStream(message, 4, message.length - 4)));
            int length = z.readInt();
            if (length < 0 || length > MAX_TEXT + 1) {
                Log.line("Clipboard sync: Linux text over " + MAX_TEXT + " bytes not copied");
                return;
            }
            byte[] text = new byte[length];
            z.readFully(text);
            int end = length;
            while (end > 0 && text[end - 1] == 0) end--;
            fromLinux(new String(text, 0, end, StandardCharsets.UTF_8));
        }
    }

    private static void sendFlags(int flags) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        new DataOutputStream(b).writeInt(flags);
        send(b.toByteArray());
    }

    /** Provide: the Android text, zlib-compressed, as UTF-8 with CR LF line ends and a terminating NUL. */
    private static void provide() throws IOException {
        String text = androidText;
        if (text == null) {
            sendFlags(PROVIDE);
            return;
        }
        byte[] utf8 = (text.replace("\r\n", "\n").replace("\n", "\r\n") + "\0").getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(b);
        d.writeInt(PROVIDE | TEXT);
        DeflaterOutputStream z = new DeflaterOutputStream(b);
        DataOutputStream zd = new DataOutputStream(z);
        zd.writeInt(utf8.length);
        zd.write(utf8);
        zd.flush();
        z.finish();
        send(b.toByteArray());
    }

    /** ClientCutText with the Extended Clipboard format: the length is negative. */
    private static void send(byte[] payload) throws IOException {
        synchronized (ClipboardSync.class) {
            if (out == null) return;
            out.writeByte(6);
            out.write(new byte[3]);
            out.writeInt(-payload.length);
            out.write(payload);
            out.flush();
        }
    }

    private static void notifyLinux() {
        new Thread(() -> {
            if (bridgeMode) {
                String text = androidText;
                if (text != null) sendBridge(text);
                return;
            }
            try {
                sendFlags(NOTIFY | TEXT);
            } catch (IOException e) {
                closeSocket();
            }
        }, "clipboard notify").start();
    }

    private static void fromLinux(String text) {
        String t = text.replace("\r\n", "\n");
        if (t.isEmpty() || t.equals(lastText)) return;
        lastText = t;
        androidText = null;
        main.post(() -> {
            if (clipboard == null) return;
            clipboard.setPrimaryClip(ClipData.newPlainText(LABEL, t));
            Log.line("Clipboard sync: Linux to Android, " + t.length() + " characters");
        });
    }

    /**
     * Reads the Android clipboard, when Android allows it (a LinDeck window has input focus), and
     * gives Linux text that it hasn't had. On the main thread.
     */
    static void fromAndroid(Context c) {
        if (!running || clipboard == null) return;
        ClipData clip;
        try {
            clip = clipboard.getPrimaryClip();
        } catch (RuntimeException e) {
            return;
        }
        if (clip == null || clip.getItemCount() == 0) return;
        ClipDescription d = clip.getDescription();
        // Passwords and other text marked sensitive stay in Android.
        PersistableBundle extras = d.getExtras();
        if (extras != null && extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE)) return;
        CharSequence cs = clip.getItemAt(0).coerceToText(c);
        if (cs == null || cs.length() == 0) return;
        String text = cs.toString().replace("\r\n", "\n");
        if (text.equals(lastText)) return;
        lastText = text;
        androidText = text;
        Log.line("Clipboard sync: Android to Linux, " + text.length() + " characters");
        notifyLinux();
    }

    /** When keyboard capture turns on with another app in front: takes input focus briefly to read the clipboard. */
    static void onCaptureOn(Context c) {
        if (!running || (bridgeMode ? bridge == null : out == null)) return;
        if (LinDeckApp.inFront()) {
            main.post(() -> fromAndroid(c));
            return;
        }
        try {
            c.startActivity(new Intent(c, ClipboardActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_NO_ANIMATION | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS));
        } catch (RuntimeException e) {
            Log.line("Clipboard sync: " + e.getMessage());
        }
    }
}
