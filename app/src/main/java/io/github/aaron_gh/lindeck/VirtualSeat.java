package io.github.aaron_gh.lindeck;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * LinDeck's seat for Wayland desktops: a display, a keyboard and a pointer, on which the Wayland
 * compositors (GNOME Shell's Mutter, KWin, Sway) run as display servers, as on a PC.
 *
 * <ul>
 * <li>The display: liblindeck-hid.so (lindeck-drm.c) makes /dev/dri/card0 a DRM/KMS device described
 * by files/run/seat/dri/card0. Framebuffers (memfds) and page flips come to display.sock; Desktop View
 * shows the frame on the screen, and each page flip is completed at the display's refresh rate.
 * <li>The keyboard (/dev/input/event16) and pointer (event17): evdev devices (lindeck-evdev.c)
 * described in files/run/input, with their events from files/run/pads/eventN.sock. Keys come from
 * {@link KeyBridge}, the pointer from Desktop View. A grab (EVIOCGRAB) sends the keyboard's keys to
 * the grabbing descriptor alone, as the kernel does.
 * <li>The virtual keyboard (event18) of LINDA's key helper, linda-keyd: /dev/uinput connects to
 * files/run/pads/uinput.sock, and what keyd writes there comes from event18, which the compositor
 * has open from the start. keyd grabs the keyboard and passes on what LINDA doesn't keep.
 * <li>sysfs folders and udev data, from which libudev, libdrm and libinput know the devices:
 * files/run/seat, which proot shows in /sys/devices/lindeck, /sys/class/drm, /sys/class/input,
 * /sys/dev/char and /run/udev ({@link Proot}).
 * <li>GNOME Shell and KWin get the devices from lindeck-logind.py (desktops.sh).
 * </ul>
 * In gVisor installations, framebuffers are files in files/run/seat/buffers, named in the
 * message, since descriptors don't leave the sandbox; elsewhere they are memfds passed with it.
 */
final class VirtualSeat {
    static final int KEYBOARD = 16, POINTER = 17, VIRTUAL_KEYBOARD = 18;
    /** Linux's minor numbers of evdev devices: 64 + N. */
    private static final int EVDEV_MINOR = 64;
    private static final String[] DESKTOPS = {"sway", "plasma", "gnome-shell"};

    // Linux input event types and codes (linux/input-event-codes.h).
    private static final int EV_SYN = 0, EV_KEY = 1, EV_REL = 2, EV_ABS = 3, EV_LED = 0x11;
    private static final int BTN_LEFT = 0x110, BTN_RIGHT = 0x111, BTN_MIDDLE = 0x112, BTN_0 = 0x100;
    private static final int REL_WHEEL = 8, REL_HWHEEL = 6, REL_HWHEEL_HI_RES = 12, ABS_VOLUME = 0x20;
    /** Num, Caps and Scroll Lock, Compose, Kana. */
    private static final int[] LEDS = {0, 1, 2, 3, 4};
    private static final int LED_COMPOSE = 3;
    // lindeck-evdev.c's control messages.
    private static final int GRAB_MAGIC = 0x42415247, CREATE_MAGIC = 0x41455243, DESTROY_MAGIC = 0x54534544;

    // lindeck-drm.c's messages.
    private static final int MSG_BUFFER = 1, MSG_REMOVE = 2, MSG_SHOW = 3, MSG_DAMAGE = 4;
    private static final int SHOW_EVENT = 1;
    private static final int DRM_EVENT_FLIP_COMPLETE = 2, CRTC_ID = 41;
    private static final int XBGR8888 = 0x34324258, ABGR8888 = 0x34324241;

    /** Desktop View, while it shows the display. */
    interface Listener {
        void onFrame();
    }

    private static volatile boolean active;
    private static int width, height, refresh = 60;
    private static LocalSocket bindSocket;
    private static LocalServerSocket server;
    private static final List<Connection> connections = new CopyOnWriteArrayList<>();
    private static Device keyboard, pointer, virtualKeyboard;
    private static Uinput uinput;
    /** Framebuffers as files (gVisor installations); null for memfds. */
    private static File buffers;
    private static File inputDir;
    private static File description, renderDescription;
    private static File runDir;
    private static volatile Listener listener;

    /** The frame on the screen, for Desktop View: ARGB, width x height. */
    private static int[] pixels;
    private static Connection front;
    private static int frontFb;
    /** Frames shown, counted. */
    private static long shows;
    private static final java.util.concurrent.ScheduledExecutorService later =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "display copy");
                t.setDaemon(true);
                return t;
            });
    private static int pointerButtons;

    private VirtualSeat() {
    }

    /**
     * Whether the desktop runs on the seat (otherwise under LinDeck's X server): the Wayland
     * desktops, in every installation mode. With the Xvnc test switch, in a window on Xvnc.
     */
    static boolean supports(Paths paths, String desktop) {
        return java.util.Arrays.asList(DESKTOPS).contains(desktop) && !XServer.useXvnc(paths);
    }

    static boolean active() {
        return active;
    }

    static int width() {
        return width;
    }

    static int height() {
        return height;
    }

    // ---- sysfs and udev ----

    /** files/run/seat: the sysfs folders and udev data of the seat's devices. Before each proot start. */
    static void prepare(Paths paths) {
        File seat = new File(paths.run, "seat");
        if (new File(seat, "virtual-input/input" + VIRTUAL_KEYBOARD + "/capabilities/key").isFile()) return;
        try {
            File display = new File(seat, "devices/display");
            File card = new File(display, "drm/card0");
            write(new File(display, "uevent"), "DRIVER=lindeck\nOF_NAME=display\nOF_FULLNAME=/lindeck-display\n"
                    + "OF_COMPATIBLE_0=lindeck,display\nOF_COMPATIBLE_N=1\nMODALIAS=of:NdisplayT(null)Clindeck,display\n");
            link("../../../bus/platform", new File(display, "subsystem"));
            write(new File(card, "uevent"), "MAJOR=226\nMINOR=0\nDEVNAME=dri/card0\nDEVTYPE=drm_minor\n");
            write(new File(card, "dev"), "226:0\n");
            link("../../../../../class/drm", new File(card, "subsystem"));
            link("../..", new File(card, "device"));
            link("../../devices/lindeck/display/drm/card0", new File(seat, "class/drm/card0"));
            link("../../devices/lindeck/display/drm/card0", new File(seat, "dev/char/226:0"));
            write(new File(seat, "udev/data/c226:0"), "E:ID_SEAT=seat0\nE:ID_PATH=platform-lindeck-display\n"
                    + "G:seat\nG:uaccess\nG:master-of-seat\nQ:seat\nQ:uaccess\nQ:master-of-seat\nI:1000000\n");
            for (String tag : new String[]{"seat", "uaccess", "master-of-seat"}) write(new File(seat, "udev/tags/" + tag + "/c226:0"), "");
            inputDevice(seat, KEYBOARD, "devices/input", "lindeck", keyboardDescription(), "E:ID_INPUT_KEY=1\nE:ID_INPUT_KEYBOARD=1\n");
            inputDevice(seat, POINTER, "devices/input", "lindeck", pointerDescription(1920, 1080), "E:ID_INPUT_MOUSE=1\n");
            // As uinput's devices are: in /sys/devices/virtual/input, with no parent.
            inputDevice(seat, VIRTUAL_KEYBOARD, "virtual-input", "virtual", virtualKeyboardDescription(),
                    "E:ID_INPUT_KEY=1\nE:ID_INPUT_KEYBOARD=1\n");
            new File(seat, "dri").mkdirs();
            Os.chmod(seat.getAbsolutePath(), 0755);
        } catch (IOException | ErrnoException e) {
            Log.line("Seat: " + e.getMessage());
        }
    }

    /**
     * An input device's folders: inputN, with its name and capabilities (as linda-keyd reads them),
     * and eventN. [dir] is the folder in files/run/seat, [sys] where it is under /sys/devices.
     */
    /**
     * The display's render node, for Mesa (lindeck-drm.c: RENDER_MAJOR, above 255 for Zink), while
     * the installation can draw on the GPU: Turnip (gpu-setup.sh) and an Adreno GPU. Without them
     * Mesa draws with the processor, which it refuses on a device that looks like a GPU's.
     */
    private static void renderNode(Paths paths, boolean on) throws IOException, ErrnoException {
        File seat = new File(paths.run, "seat");
        File render = new File(seat, "devices/display/drm/renderD128");
        File[] links = {new File(seat, "class/drm/renderD128"), new File(seat, "dev/char/510:128")};
        File data = new File(seat, "udev/data/c510:128"), tag = new File(seat, "udev/tags/uaccess/c510:128");
        if (!on) {
            for (File f : links) f.delete();
            data.delete();
            tag.delete();
            RootfsInstaller.deleteTree(render);
            return;
        }
        write(new File(render, "uevent"), "MAJOR=510\nMINOR=128\nDEVNAME=dri/renderD128\nDEVTYPE=drm_minor\n");
        write(new File(render, "dev"), "510:128\n");
        link("../../../../../class/drm", new File(render, "subsystem"));
        link("../..", new File(render, "device"));
        for (File f : links) link("../../devices/lindeck/display/drm/renderD128", f);
        write(data, "E:ID_SEAT=seat0\nE:ID_PATH=platform-lindeck-display\nG:uaccess\nQ:uaccess\nI:1000000\n");
        write(tag, "");
    }

    private static boolean gpu(Paths paths) {
        File icds = new File(paths.rootfs, "usr/local/share/vulkan/icd.d");
        String[] turnip = icds.list((d, n) -> n.startsWith("lindeck_turnip_icd"));
        return new File("/dev/kgsl-3d0").exists() && turnip != null && turnip.length > 0;
    }

    private static void inputDevice(File seat, int n, String dir, String sys, String description, String properties)
            throws IOException, ErrnoException {
        int minor = EVDEV_MINOR + n;
        File input = new File(seat, dir + "/input" + n);
        File event = new File(input, "event" + n);
        String name = field(description, "NAME");
        write(new File(input, "uevent"), String.format(Locale.ROOT, "PRODUCT=6/4c44/%x/1\nNAME=\"%s\"\nPHYS=\"lindeck/input%d\"\n",
                n, name, n));
        write(new File(input, "name"), name + "\n");
        write(new File(input, "capabilities/ev"), bitmap(types(description)));
        write(new File(input, "capabilities/key"), bitmap(codes(field(description, "KEYS"))));
        write(new File(input, "capabilities/rel"), bitmap(codes(field(description, "REL"))));
        write(new File(input, "capabilities/abs"), bitmap(axes(field(description, "ABS"))));
        write(new File(input, "capabilities/led"), bitmap(codes(field(description, "LEDS"))));
        write(new File(input, "capabilities/msc"), "0\n");
        write(new File(input, "capabilities/sw"), "0\n");
        write(new File(input, "capabilities/ff"), "0\n");
        write(new File(input, "capabilities/snd"), "0\n");
        write(new File(input, "properties"), "0\n");
        link("../../../../../class/input", new File(input, "subsystem"));
        write(new File(event, "uevent"), String.format(Locale.ROOT, "MAJOR=13\nMINOR=%d\nDEVNAME=input/event%d\n", minor, n));
        write(new File(event, "dev"), "13:" + minor + "\n");
        link("../../../../../../class/input", new File(event, "subsystem"));
        link("..", new File(event, "device"));
        String target = "../../devices/" + sys + "/input/input" + n;
        link(target, new File(seat, "class/input/input" + n));
        link(target + "/event" + n, new File(seat, "class/input/event" + n));
        link(target + "/event" + n, new File(seat, "dev/char/13:" + minor));
        write(new File(seat, "udev/tags/seat/c13:" + minor), "");
        write(new File(seat, "udev/data/c13:" + minor), "E:ID_INPUT=1\n" + properties + "E:ID_SEAT=seat0\nG:seat\nQ:seat\nI:1000000\n");
    }

    private static String keyboardDescription() {
        StringBuilder keys = new StringBuilder();
        for (int k = 1; k <= 248; k++) keys.append(k).append(' ');
        return "NAME=LinDeck Keyboard\nBUS=6\nVENDOR=4c44\nPRODUCT=10\nVERSION=1\nKEYS=" + keys.toString().trim()
                + "\nLEDS=0 1 2 3 4\n";
    }

    private static String pointerDescription(int w, int h) {
        return String.format(Locale.ROOT, "NAME=LinDeck Pointer\nBUS=6\nVENDOR=4c44\nPRODUCT=11\nVERSION=1\n"
                + "KEYS=%d %d %d\nREL=%d %d\nABS=0:0:%d:0:0:12 1:0:%d:0:0:12\n", BTN_LEFT, BTN_RIGHT, BTN_MIDDLE,
                REL_HWHEEL, REL_WHEEL, w - 1, h - 1);
    }

    /** linda-keyd's virtual keyboard (virtual_bits in its evdev.rs): every key but buttons, BTN_0, AC Pan, Volume. */
    private static String virtualKeyboardDescription() {
        StringBuilder keys = new StringBuilder();
        for (int k = 1; k <= 0x2ff; k++) {
            if (k <= 0xff || (k >= 0x160 && k <= 0x21f) || (k >= 0x224 && k <= 0x2bf) || k >= 0x2e8) keys.append(k).append(' ');
        }
        keys.append(BTN_0);
        return "NAME=Linda virtual keyboard\nBUS=6\nVENDOR=4c44\nPRODUCT=12\nVERSION=1\nKEYS=" + keys
                + "\nREL=" + REL_HWHEEL + " " + REL_HWHEEL_HI_RES + "\nABS=" + ABS_VOLUME + ":0:100:0:0\nLEDS=0 1 2 3 4\n";
    }

    private static String field(String text, String key) {
        for (String line : text.split("\n")) if (line.startsWith(key + "=")) return line.substring(key.length() + 1);
        return "";
    }

    private static java.util.BitSet codes(String list) {
        java.util.BitSet b = new java.util.BitSet();
        for (String c : list.trim().split("\\s+")) if (!c.isEmpty()) b.set(Integer.parseInt(c));
        return b;
    }

    private static java.util.BitSet axes(String list) {
        java.util.BitSet b = new java.util.BitSet();
        for (String a : list.trim().split("\\s+")) if (!a.isEmpty()) b.set(Integer.parseInt(a.split(":")[0]));
        return b;
    }

    private static java.util.BitSet types(String description) {
        java.util.BitSet b = new java.util.BitSet();
        b.set(EV_SYN);
        if (!field(description, "KEYS").isEmpty()) b.set(EV_KEY);
        if (!field(description, "REL").isEmpty()) b.set(EV_REL);
        if (!field(description, "ABS").isEmpty()) b.set(EV_ABS);
        if (!field(description, "LEDS").isEmpty()) b.set(EV_LED);
        return b;
    }

    /** A bitmap as sysfs writes one: 64-bit words in hexadecimal, the highest first, without leading zero words. */
    private static String bitmap(java.util.BitSet b) {
        long[] words = b.toLongArray();
        if (words.length == 0) return "0\n";
        StringBuilder out = new StringBuilder(Long.toHexString(words[words.length - 1]));
        for (int i = words.length - 2; i >= 0; i--) out.append(' ').append(Long.toHexString(words[i]));
        return out.append('\n').toString();
    }

    private static void write(File f, String text) throws IOException {
        File dir = f.getParentFile();
        if (dir != null) dir.mkdirs();
        java.nio.file.Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    private static void link(String target, File f) throws ErrnoException {
        File dir = f.getParentFile();
        if (dir != null) dir.mkdirs();
        f.delete();
        Os.symlink(target, f.getAbsolutePath());
    }

    // ---- Start and stop ----

    static synchronized void start(Paths paths, String geometry) throws IOException {
        stop();
        prepare(paths);
        String[] size = geometry.split("x");
        width = Integer.parseInt(size[0].trim());
        height = Integer.parseInt(size[1].trim());
        pixels = new int[width * height];
        front = null;
        frontFb = 0;
        pointerButtons = 0;

        runDir = paths.run;
        inputDir = new File(paths.run, "input");
        File pads = new File(paths.run, "pads");
        inputDir.mkdirs();
        pads.mkdirs();
        keyboard = new Device(new File(pads, "event" + KEYBOARD + ".sock"), true);
        pointer = new Device(new File(pads, "event" + POINTER + ".sock"), false);
        virtualKeyboard = new Device(new File(pads, "event" + VIRTUAL_KEYBOARD + ".sock"), false) {
            @Override
            void written(Peer from, ByteBuffer m, int length) {
                Uinput u = uinput;
                if (u != null) u.light(java.util.Arrays.copyOf(m.array(), 24));
            }
        };
        uinput = new Uinput(new File(pads, "uinput.sock"));
        describe(KEYBOARD, keyboardDescription());
        describe(POINTER, pointerDescription(width, height));
        describe(VIRTUAL_KEYBOARD, virtualKeyboardDescription());
        write(new File(paths.run, "seat/uinput"), "SYSNAME=input" + VIRTUAL_KEYBOARD + "\n");

        // gVisor installations: framebuffers as files LinDeck maps.
        buffers = null;
        File bufferDir = new File(paths.run, "seat/buffers");
        RootfsInstaller.deleteTree(bufferDir);
        if (paths.distribution.mode == SandboxMode.GVISOR) {
            bufferDir.mkdirs();
            try {
                Os.chmod(bufferDir.getAbsolutePath(), 0777);
            } catch (ErrnoException ignored) {
            }
            buffers = bufferDir;
        }

        File socket = new File(paths.run, "display.sock");
        socket.delete();
        bindSocket = new LocalSocket(LocalSocket.SOCKET_SEQPACKET);
        bindSocket.bind(new LocalSocketAddress(socket.getAbsolutePath(), LocalSocketAddress.Namespace.FILESYSTEM));
        server = new LocalServerSocket(bindSocket.getFileDescriptor());
        try {
            Os.chmod(socket.getAbsolutePath(), 0666);
        } catch (ErrnoException ignored) {
        }
        Thread t = new Thread(VirtualSeat::accept, "display server");
        t.setDaemon(true);
        t.start();

        // The descriptions last: with them, /dev/dri/card0 and its render node are there.
        String text = String.format(Locale.ROOT, "WIDTH=%d\nHEIGHT=%d\nREFRESH=%d\n", width, height, refresh)
                + (buffers != null ? "BUFFERS=/run/lindeck/seat/buffers\n" : "");
        boolean gpu = gpu(paths);
        try {
            renderNode(paths, gpu);
        } catch (ErrnoException e) {
            throw new IOException(e.getMessage());
        }
        renderDescription = new File(paths.run, "seat/dri/renderD128");
        if (gpu) write(renderDescription, text);
        else renderDescription.delete();
        description = new File(paths.run, "seat/dri/card0");
        write(description, text);
        active = true;
        Log.line("Seat started: display " + width + "x" + height);
    }

    private static void describe(int n, String text) throws IOException {
        File f = new File(inputDir, "event" + n);
        File tmp = new File(inputDir, ".event" + n);
        write(tmp, text);
        if (!tmp.renameTo(f)) throw new IOException("Could not write " + f);
        f.setReadable(true, false);
    }

    static synchronized void stop() {
        if (!active && server == null) return;
        active = false;
        if (description != null) description.delete();
        if (renderDescription != null) renderDescription.delete();
        if (inputDir != null) {
            for (int n : new int[]{KEYBOARD, POINTER, VIRTUAL_KEYBOARD}) new File(inputDir, "event" + n).delete();
        }
        for (Device d : new Device[]{keyboard, pointer, virtualKeyboard}) if (d != null) d.close();
        if (uinput != null) uinput.close();
        keyboard = pointer = virtualKeyboard = null;
        uinput = null;
        try {
            if (bindSocket != null) Os.shutdown(bindSocket.getFileDescriptor(), OsConstants.SHUT_RDWR);
        } catch (ErrnoException ignored) {
        }
        for (Connection c : connections) c.close();
        connections.clear();
        try {
            if (server != null) server.close();
            if (bindSocket != null) bindSocket.close();
        } catch (IOException ignored) {
        }
        server = null;
        bindSocket = null;
        synchronized (VirtualSeat.class) {
            front = null;
        }
    }

    // ---- Input ----

    /** Whether a compositor has the keyboard open: keys are captured only then. */
    static boolean keyboardConnected() {
        Device k = keyboard;
        return active && k != null && k.connected();
    }

    static void key(boolean down, int code) {
        Device k = keyboard;
        if (k == null || code <= 0 || code > 0x2ff) return;
        k.send(events(EV_KEY, code, down ? 1 : 0));
        k.send(events(EV_SYN, 0, 0));
    }

    /** US keyboard keys: characters, then the keys that type them (shifted: ~). */
    private static final String UNSHIFTED = "1234567890-=qwertyuiop[]asdfghjkl;'`\\zxcvbnm,./ \n\t";
    private static final String SHIFTED = "!@#$%^&*()_+QWERTYUIOP{}ASDFGHJKL:\"~|ZXCVBNM<>?";
    private static final int[] CODES = {2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25,
            26, 27, 30, 31, 32, 33, 34, 35, 36, 37, 38, 39, 40, 41, 43, 44, 45, 46, 47, 48, 49, 50, 51, 52, 53, 57, 28, 15};
    private static final int KEY_LEFTSHIFT = 42;

    /**
     * Types text with the keys of a US keyboard layout (the compositor's layout decides the
     * characters). Characters without a key there are left out.
     */
    static void type(String text) {
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            int plain = UNSHIFTED.indexOf(ch), shifted = SHIFTED.indexOf(ch);
            if (plain >= 0) {
                key(true, CODES[plain]);
                key(false, CODES[plain]);
            } else if (shifted >= 0) {
                key(true, KEY_LEFTSHIFT);
                key(true, CODES[shifted]);
                key(false, CODES[shifted]);
                key(false, KEY_LEFTSHIFT);
            }
        }
    }

    /**
     * The pointer at (x, y) on the display, with the buttons of mask: 1 left, 2 middle, 4 right,
     * 8 wheel up, 16 wheel down (as VNC's).
     */
    static void pointer(int mask, int x, int y) {
        Device p = pointer;
        if (p == null) return;
        ByteBuffer b = ByteBuffer.allocate(24 * 8).order(ByteOrder.LITTLE_ENDIAN);
        event(b, EV_ABS, 0, Math.max(0, Math.min(width - 1, x)));
        event(b, EV_ABS, 1, Math.max(0, Math.min(height - 1, y)));
        int changed;
        synchronized (VirtualSeat.class) {
            changed = (mask ^ pointerButtons) & 7;
            pointerButtons = mask & 7;
        }
        if ((changed & 1) != 0) event(b, EV_KEY, BTN_LEFT, mask & 1);
        if ((changed & 2) != 0) event(b, EV_KEY, BTN_MIDDLE, (mask >> 1) & 1);
        if ((changed & 4) != 0) event(b, EV_KEY, BTN_RIGHT, (mask >> 2) & 1);
        if ((mask & 8) != 0) event(b, EV_REL, REL_WHEEL, 1);
        if ((mask & 16) != 0) event(b, EV_REL, REL_WHEEL, -1);
        event(b, EV_SYN, 0, 0);
        byte[] all = b.array();
        for (int i = 0; i < b.position(); i += 24) p.send(java.util.Arrays.copyOfRange(all, i, i + 24));
    }

    /** One event, a message. */
    private static byte[] events(int type, int code, int value) {
        ByteBuffer b = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        event(b, type, code, value);
        return b.array();
    }

    /** struct input_event on arm64: time (two longs, set by the reader), type, code, value. */
    private static void event(ByteBuffer b, int type, int code, int value) {
        b.putLong(0).putLong(0).putShort((short) type).putShort((short) code).putInt(value);
    }

    /**
     * An evdev device's socket: each connection is a descriptor of the device in Linux. Events go
     * to every connection, or to the one holding a grab; what connections write (lights, grabs)
     * comes to [onWrite].
     */
    private static class Device extends SeqServer {
        private final boolean grabbable;
        private volatile Peer grabber;
        /** The lights last written to the device, as bits of the LED codes. */
        volatile int leds;

        Device(File path, boolean grabbable) throws IOException {
            super(path);
            this.grabbable = grabbable;
        }

        void send(byte[] event) {
            Peer g = grabber;
            if (g != null) g.send(event);
            else for (Peer p : peers) p.send(event);
        }

        @Override
        void message(Peer from, ByteBuffer m, int length) {
            if (length == 8 && m.getInt(0) == GRAB_MAGIC) {
                if (!grabbable) return;
                synchronized (this) {
                    if (m.getInt(4) != 0 && grabber == null) grabber = from;
                    else if (m.getInt(4) == 0 && grabber == from) grabber = null;
                }
            } else if (length == 24 && m.getShort(16) == EV_LED) {
                int code = m.getShort(18);
                if (code >= 0 && code < 16) leds = m.getInt(20) != 0 ? leds | 1 << code : leds & ~(1 << code);
                written(from, m, length);
            }
        }

        /** A connection wrote an event (a light). */
        void written(Peer from, ByteBuffer m, int length) {
        }

        @Override
        void closed(Peer p) {
            synchronized (this) {
                if (grabber == p) grabber = null;
            }
        }
    }

    /**
     * /dev/uinput (linda-keyd, one at a time): UI_DEV_CREATE attaches it to the virtual keyboard,
     * whose events it then writes; it reads back the lights written to the virtual keyboard, its own
     * among them, as uinput passes them on. The compositor took the virtual keyboard up at its start,
     * and wrote its lights then: at UI_DEV_CREATE those lights are written again, as a compositor
     * writes them to a keyboard it takes up, which keyd waits for.
     */
    private static final class Uinput extends SeqServer {
        private volatile Peer attached;
        /** Keys the virtual keyboard holds down, released when keyd lets go. */
        private final java.util.BitSet down = new java.util.BitSet();

        Uinput(File path) throws IOException {
            super(path);
        }

        @Override
        void message(Peer from, ByteBuffer m, int length) {
            Device v = virtualKeyboard;
            if (v == null) return;
            if (length == 8) {
                int magic = m.getInt(0);
                if (magic == CREATE_MAGIC) {
                    attached = from;
                    new Thread(() -> {
                        try {
                            Thread.sleep(100);
                        } catch (InterruptedException ignored) {
                        }
                        Device d = virtualKeyboard;
                        if (attached != from || d == null) return;
                        int lights = d.leds & ~(1 << LED_COMPOSE);
                        for (int led : LEDS) from.send(events(EV_LED, led, (lights >> led) & 1));
                        from.send(events(EV_SYN, 0, 0));
                    }, "virtual keyboard lights").start();
                } else if (magic == DESTROY_MAGIC && attached == from) {
                    detach();
                }
                return;
            }
            if (length != 24 || attached != from) return;
            byte[] event = java.util.Arrays.copyOf(m.array(), 24);
            int type = m.getShort(16), code = m.getShort(18), value = m.getInt(20);
            if (type == EV_LED) {
                // The kernel hands uinput the lights it sets, its own writes among them.
                from.send(event);
            } else if (type == EV_KEY && code >= 0) {
                synchronized (down) {
                    if (value != 0) down.set(code);
                    else down.clear(code);
                }
            }
            v.send(event);
        }

        private void detach() {
            attached = null;
            Device v = virtualKeyboard;
            int[] keys;
            synchronized (down) {
                keys = down.stream().toArray();
                down.clear();
            }
            if (v == null || keys.length == 0) return;
            for (int k : keys) v.send(events(EV_KEY, k, 0));
            v.send(events(EV_SYN, 0, 0));
        }

        @Override
        void closed(Peer p) {
            if (attached == p) detach();
        }

        /** The compositor wrote a light to the virtual keyboard. */
        void light(byte[] event) {
            Peer a = attached;
            if (a != null) a.send(event);
        }
    }

    /** A SOCK_SEQPACKET server in the run folder, a thread for each connection. */
    private abstract static class SeqServer {
        /** Linux's values; OsConstants doesn't have these. */
        private static final int MSG_DONTWAIT = 0x40, MSG_NOSIGNAL = 0x4000;

        final class Peer {
            final LocalSocket socket;

            Peer(LocalSocket socket) {
                this.socket = socket;
            }

            /**
             * While the connection's queue is full (a gVisor sandbox's host sockets have short queues),
             * waits for room up to half a second: a key must not be lost. A reader that takes nothing
             * for that long loses the event.
             */
            void send(byte[] message) {
                FileDescriptor fd = socket.getFileDescriptor();
                for (int tries = 0; tries < 50; tries++) {
                    try {
                        Os.sendto(fd, message, 0, message.length, MSG_DONTWAIT | MSG_NOSIGNAL, (java.net.InetAddress) null, 0);
                        return;
                    } catch (ErrnoException e) {
                        if (e.errno != OsConstants.EAGAIN) {
                            drop(this);
                            return;
                        }
                    } catch (java.net.SocketException e) {
                        return;
                    }
                    try {
                        android.system.StructPollfd p = new android.system.StructPollfd();
                        p.fd = fd;
                        p.events = (short) OsConstants.POLLOUT;
                        Os.poll(new android.system.StructPollfd[]{p}, 10);
                    } catch (ErrnoException e) {
                        return;
                    }
                }
            }
        }

        private final File path;
        private final LocalSocket bindSocket;
        private final LocalServerSocket server;
        final List<Peer> peers = new CopyOnWriteArrayList<>();
        private volatile boolean open = true;

        SeqServer(File path) throws IOException {
            this.path = path;
            path.delete();
            bindSocket = new LocalSocket(LocalSocket.SOCKET_SEQPACKET);
            bindSocket.bind(new LocalSocketAddress(path.getAbsolutePath(), LocalSocketAddress.Namespace.FILESYSTEM));
            server = new LocalServerSocket(bindSocket.getFileDescriptor());
            try {
                Os.chmod(path.getAbsolutePath(), 0666);
            } catch (ErrnoException ignored) {
            }
            Thread t = new Thread(this::accept, "seat device " + path.getName());
            t.setDaemon(true);
            t.start();
        }

        abstract void message(Peer from, ByteBuffer m, int length);

        void closed(Peer p) {
        }

        boolean connected() {
            return !peers.isEmpty();
        }

        private void accept() {
            while (open) {
                LocalSocket s;
                try {
                    s = server.accept();
                } catch (IOException e) {
                    return;
                }
                Peer p = new Peer(s);
                peers.add(p);
                Thread t = new Thread(() -> read(p), "seat connection");
                t.setDaemon(true);
                t.start();
            }
        }

        private void read(Peer p) {
            byte[] buffer = new byte[64];
            ByteBuffer m = ByteBuffer.wrap(buffer).order(ByteOrder.LITTLE_ENDIAN);
            try {
                while (open) {
                    int n = Os.read(p.socket.getFileDescriptor(), buffer, 0, buffer.length);
                    if (n <= 0) break;
                    message(p, m, n);
                }
            } catch (ErrnoException | java.io.InterruptedIOException ignored) {
            }
            drop(p);
        }

        void drop(Peer p) {
            if (!peers.remove(p)) return;
            closed(p);
            try {
                Os.shutdown(p.socket.getFileDescriptor(), OsConstants.SHUT_RDWR);
            } catch (ErrnoException ignored) {
            }
            try {
                p.socket.close();
            } catch (IOException ignored) {
            }
        }

        void close() {
            open = false;
            try {
                Os.shutdown(bindSocket.getFileDescriptor(), OsConstants.SHUT_RDWR);
            } catch (ErrnoException ignored) {
            }
            for (Peer p : peers) drop(p);
            try {
                server.close();
                bindSocket.close();
            } catch (IOException ignored) {
            }
            path.delete();
        }
    }

    // ---- Display ----

    static void setListener(Listener l) {
        listener = l;
        if (l != null) {
            synchronized (VirtualSeat.class) {
                if (front != null) front.copy(frontFb);
            }
            l.onFrame();
        }
    }

    /** Copies the frame on the screen into bitmap (width x height). */
    static void draw(android.graphics.Bitmap bitmap) {
        synchronized (VirtualSeat.class) {
            if (pixels == null || bitmap.getWidth() != width || bitmap.getHeight() != height) return;
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height);
        }
    }

    private static void accept() {
        LocalServerSocket s = server;
        while (s != null) {
            LocalSocket socket;
            try {
                socket = s.accept();
            } catch (IOException e) {
                return;
            }
            Connection c = new Connection(socket);
            connections.add(c);
            Thread t = new Thread(c::run, "display connection");
            t.setDaemon(true);
            t.start();
        }
    }

    private static final class Fb {
        MappedByteBuffer buffer;
        int width, height, pitch, format;
    }

    /** A descriptor of /dev/dri/card0 in Linux: its framebuffers, and its page flips. */
    private static final class Connection {
        private final LocalSocket socket;
        private final Map<Integer, Fb> fbs = new HashMap<>();
        private long lastFlip;
        private int sequence;

        Connection(LocalSocket socket) {
            this.socket = socket;
        }

        void run() {
            byte[] message = new byte[160];
            try {
                InputStream in = socket.getInputStream();
                OutputStream out = socket.getOutputStream();
                while (true) {
                    int n = in.read(message);
                    if (n < 0) break;
                    FileDescriptor[] fds = socket.getAncillaryFileDescriptors();
                    if (n < 40) {
                        closeAll(fds);
                        continue;
                    }
                    ByteBuffer m = ByteBuffer.wrap(message, 0, n).order(ByteOrder.LITTLE_ENDIAN);
                    int type = m.getInt(0), fb = m.getInt(4);
                    if (type == MSG_BUFFER) {
                        buffer(fb, m, fds, new String(message, 40, n - 40, StandardCharsets.UTF_8));
                    } else {
                        closeAll(fds);
                        if (type == MSG_REMOVE) {
                            synchronized (VirtualSeat.class) {
                                fbs.remove(fb);
                            }
                        } else if (type == MSG_SHOW) {
                            show(fb);
                            if ((m.getInt(28) & SHOW_EVENT) != 0) flipComplete(out, m.getLong(32));
                        } else if (type == MSG_DAMAGE) {
                            synchronized (VirtualSeat.class) {
                                if (front == this && frontFb == fb) show(fb);
                            }
                        }
                    }
                }
            } catch (IOException ignored) {
            }
            close();
        }

        /** A framebuffer: its memfd, or in gVisor installations the file [name] in files/run/seat/buffers. */
        private void buffer(int id, ByteBuffer m, FileDescriptor[] fds, String name) throws IOException {
            boolean memfd = fds != null && fds.length > 0;
            if (!memfd && (buffers == null || name.isEmpty() || name.contains("/"))) return;
            Fb f = new Fb();
            f.width = m.getInt(8);
            f.height = m.getInt(12);
            f.pitch = m.getInt(16);
            f.format = m.getInt(20);
            int offset = m.getInt(24);
            try (FileInputStream in = memfd ? new FileInputStream(fds[0]) : new FileInputStream(new File(buffers, name));
                    FileChannel channel = in.getChannel()) {
                f.buffer = channel.map(FileChannel.MapMode.READ_ONLY, offset, (long) f.pitch * f.height);
            } finally {
                if (memfd) for (int i = 1; i < fds.length; i++) closeQuietly(fds[i]);
            }
            f.buffer.order(ByteOrder.LITTLE_ENDIAN);
            synchronized (VirtualSeat.class) {
                fbs.put(id, f);
            }
        }

        private void show(int fb) {
            long shown;
            synchronized (VirtualSeat.class) {
                front = this;
                frontFb = fb;
                shown = ++shows;
                snapshot(fb);
                if (listener == null) return;
                copy(fb);
            }
            Listener l = listener;
            if (l != null) l.onFrame();
            // A renderer may still be writing the framebuffer as it goes on the screen (Mesa's
            // llvmpipe): copied again shortly after, unless another frame came meanwhile.
            later.schedule(() -> {
                synchronized (VirtualSeat.class) {
                    if (shows != shown || front != this || listener == null) return;
                    copy(fb);
                }
                Listener again = listener;
                if (again != null) again.onFrame();
            }, 100, java.util.concurrent.TimeUnit.MILLISECONDS);
        }

        /**
         * Debug: files/run/seat-snapshot asks for the screen as files/run/test/seat.png, 200 ms after
         * the next frame (after the copies made again, as Desktop View shows it). Lock held.
         */
        private void snapshot(int fb) {
            File flag = runDir == null ? null : new File(runDir, "seat-snapshot");
            if (flag == null || !flag.exists() || !flag.delete()) return;
            later.schedule(() -> {
                android.graphics.Bitmap b;
                synchronized (VirtualSeat.class) {
                    int[] saved = pixels;
                    pixels = new int[width * height];
                    copy(front == this ? frontFb : fb);
                    b = android.graphics.Bitmap.createBitmap(pixels, width, height, android.graphics.Bitmap.Config.ARGB_8888);
                    pixels = saved;
                }
                File out = new File(runDir, "test/seat.png");
                out.getParentFile().mkdirs();
                try (java.io.FileOutputStream f = new java.io.FileOutputStream(out)) {
                    b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, f);
                } catch (IOException ignored) {
                }
            }, 200, java.util.concurrent.TimeUnit.MILLISECONDS);
        }

        /** The framebuffer into pixels; black for none. Lock held. */
        void copy(int fb) {
            Fb f = fbs.get(fb);
            int[] out = pixels;
            if (out == null) return;
            if (f == null) {
                java.util.Arrays.fill(out, 0xff000000);
                return;
            }
            int w = Math.min(width, f.width), h = Math.min(height, f.height);
            IntBuffer in = f.buffer.asIntBuffer();
            boolean swap = f.format == XBGR8888 || f.format == ABGR8888;
            for (int y = 0; y < h; y++) {
                in.position(y * (f.pitch / 4));
                int row = y * width;
                in.get(out, row, w);
                // XRGB8888 is ARGB as a little-endian int; the X byte is no alpha.
                if (swap) {
                    for (int i = row; i < row + w; i++) {
                        int v = out[i];
                        out[i] = 0xff000000 | (v & 0x00ff00) | ((v >> 16) & 0xff) | ((v & 0xff) << 16);
                    }
                } else {
                    for (int i = row; i < row + w; i++) out[i] |= 0xff000000;
                }
            }
        }

        /** A drm_event_vblank, one refresh period after the last. */
        private void flipComplete(OutputStream out, long userData) throws IOException {
            long period = 1_000_000_000L / refresh;
            long now = System.nanoTime();
            long due = lastFlip + period;
            if (due > now) {
                try {
                    Thread.sleep((due - now) / 1_000_000, (int) ((due - now) % 1_000_000));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                now = System.nanoTime();
            }
            lastFlip = now;
            // System.nanoTime is CLOCK_MONOTONIC on Android, the clock lindeck-drm.c reports.
            ByteBuffer e = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
            e.putInt(DRM_EVENT_FLIP_COMPLETE).putInt(32).putLong(userData)
                    .putInt((int) (now / 1_000_000_000L)).putInt((int) (now % 1_000_000_000L / 1000))
                    .putInt(++sequence).putInt(CRTC_ID);
            out.write(e.array());
        }

        void close() {
            connections.remove(this);
            synchronized (VirtualSeat.class) {
                fbs.clear();
                if (front == this) {
                    front = null;
                    if (pixels != null) java.util.Arrays.fill(pixels, 0xff000000);
                }
            }
            try {
                Os.shutdown(socket.getFileDescriptor(), OsConstants.SHUT_RDWR);
            } catch (ErrnoException ignored) {
            }
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }

        private static void closeAll(FileDescriptor[] fds) {
            if (fds != null) for (FileDescriptor fd : fds) closeQuietly(fd);
        }

        private static void closeQuietly(FileDescriptor fd) {
            try {
                Os.close(fd);
            } catch (ErrnoException ignored) {
            }
        }
    }
}
