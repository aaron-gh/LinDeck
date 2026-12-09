package io.github.aaron_gh.lindeck;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * USB security keys (FIDO, CTAPHID) in Linux while a session runs. LinDeck claims each key's FIDO
 * HID interface from Android and passes its reports to Linux programs, which see a hidraw device
 * through liblindeck-hid.so (native/hid/lindeck-hid.c), preloaded into every program.
 *
 * <p>Files in /run/lindeck/hid ({@link Paths#hid}):
 * <ul>
 * <li>class/hidrawN: the hidraw device's folder in devices/, relative to hid/.
 * <li>devices/: a sysfs-like tree. The USB device's folder holds the FIDO interface's, which holds the
 * HID device's (with report_descriptor), which holds hidraw/hidrawN. Each has a uevent file of
 * KEY=value lines, with SUBSYSTEM and DEVTYPE, and attribute files.
 * <li>hidrawN.sock: SOCK_SEQPACKET, a message per report, as hidraw reads and writes reports: an
 * output report begins with its report ID, 0 if the device doesn't number its reports.
 * <li>events.sock: SOCK_SEQPACKET, "add hidrawN FOLDER" and "remove hidrawN FOLDER" for udev monitors.
 * </ul>
 *
 * <p>Android asks the user for each key: "Open LinDeck" when a key of a known maker is connected
 * ({@link UsbAttachActivity}, res/xml/usb_security_keys.xml), which can be kept for the key, or an
 * access request while a session runs.
 */
final class SecurityKeys {
    private static final String ACTION_PERMISSION = "io.github.aaron_gh.lindeck.USB_PERMISSION";
    /** Linux numbers its hidraw devices below 64 (HIDRAW_MAX_DEVICES). */
    private static final int FIRST_NODE = 64;
    private static final int FIDO_USAGE_PAGE = 0xF1D0;
    /** How long LinDeck leaves Android's "Open LinDeck" question before asking for access itself. */
    private static final long REQUEST_DELAY_MS = 8000;

    /** One thread for all state; each key adds threads for its reports. */
    private static final ScheduledExecutorService worker =
            Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "security keys"));
    private static Context context;
    private static UsbManager usb;
    private static File dir;
    private static Server events;
    private static boolean running;
    private static BroadcastReceiver receiver;
    /** By UsbDevice.getDeviceName(). */
    private static final Map<String, Key> keys = new HashMap<>();
    /** Devices asked for, refused or not FIDO devices, until they are disconnected. */
    private static final Set<String> asked = new HashSet<>();
    private static final Set<String> skipped = new HashSet<>();
    private static int hidSequence;

    private SecurityKeys() {
    }

    /** liblindeck-hid.so in the distribution, for /etc/ld.so.preload and NixOS's /etc/ld-nix.so.preload. */
    static final String PRELOAD = "/run/lindeck/lib/liblindeck-hid.so";

    /**
     * Before each Linux command (SessionService.prepare): liblindeck-hid.so and liblindeck-udev.so
     * from the scripts to /run/lindeck/lib, and liblindeck-hid.so in /etc/ld.so.preload (on NixOS,
     * LinDeck's module puts it in /etc/ld-nix.so.preload). Not under /usr: snaps see the system's
     * /etc and /run, but their own /usr.
     */
    static void install(Paths paths) throws IOException {
        // Every Linux user loads the library: system services in the gVisor sandbox too.
        chmod(paths.run, 0711);
        File lib = new File(paths.run, "lib");
        if (lib.mkdir() || lib.isDirectory()) chmod(lib, 0755);
        for (String name : new String[]{"liblindeck-hid.so", "liblindeck-udev.so"}) {
            byte[] data = java.nio.file.Files.readAllBytes(new File(paths.distroScripts, name).toPath());
            File target = new File(lib, name);
            if (target.isFile() && java.util.Arrays.equals(data, java.nio.file.Files.readAllBytes(target.toPath()))) continue;
            // Programs have the library mapped: a new file replaces it.
            File tmp = new File(lib, "." + name + ".tmp");
            java.nio.file.Files.write(tmp.toPath(), data);
            chmod(tmp, 0644);
            if (!tmp.renameTo(target)) throw new IOException("Could not replace " + target);
        }
        File etc = new File(paths.rootfs, "etc");
        if (!etc.isDirectory() || paths.distribution.distribution == Distribution.NIXOS) return;
        File preload = new File(etc, "ld.so.preload");
        String text = preload.isFile()
                ? new String(java.nio.file.Files.readAllBytes(preload.toPath()), StandardCharsets.UTF_8) : "";
        StringBuilder out = new StringBuilder();
        for (String l : text.split("\n")) {
            // Another path of the library (an earlier LinDeck's) goes.
            if (!l.isEmpty() && !l.trim().endsWith("/liblindeck-hid.so")) out.append(l).append('\n');
        }
        out.append(PRELOAD).append('\n');
        if (out.toString().equals(text)) return;
        File tmp = new File(etc, ".ld.so.preload.tmp");
        java.nio.file.Files.write(tmp.toPath(), out.toString().getBytes(StandardCharsets.UTF_8));
        chmod(tmp, 0644);
        if (!tmp.renameTo(preload)) throw new IOException("Could not write " + preload);
    }

    /** Makes dir and the folders above it up to root, readable by every Linux user. */
    private static void mkdirs(File dir, File root) {
        if (dir.isDirectory() || dir.equals(root)) return;
        mkdirs(dir.getParentFile(), root);
        if (dir.mkdir()) chmod(dir, 0755);
    }

    private static void chmod(File f, int mode) {
        try {
            Os.chmod(f.getAbsolutePath(), mode);
        } catch (ErrnoException ignored) {
        }
    }

    /** At session start. */
    static void start(Context c, Paths paths) {
        Context app = c.getApplicationContext();
        worker.execute(() -> {
            if (running) return;
            context = app;
            usb = app.getSystemService(UsbManager.class);
            if (usb == null) return;
            dir = paths.hid;
            deleteTree(dir);
            mkdirs(new File(dir, "class"), dir.getParentFile());
            mkdirs(new File(dir, "devices"), dir.getParentFile());
            try {
                events = new Server(new File(dir, "events.sock"), null);
            } catch (IOException e) {
                Log.line("Security keys: " + e.getMessage());
                return;
            }
            running = true;
            receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    @SuppressWarnings("deprecation") // getParcelableExtra(String, Class): Android 13
                    UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                    if (device == null) return;
                    String action = intent.getAction();
                    if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
                        worker.execute(() -> attached(device, true));
                    } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                        worker.execute(() -> detached(device));
                    } else if (ACTION_PERMISSION.equals(action)) {
                        boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                        worker.execute(() -> {
                            if (granted) {
                                attached(device, false);
                            } else {
                                skipped.add(device.getDeviceName());
                            }
                        });
                    }
                }
            };
            IntentFilter filter = new IntentFilter();
            filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
            filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
            filter.addAction(ACTION_PERMISSION);
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
            for (UsbDevice device : usb.getDeviceList().values()) attached(device, false);
        });
    }

    /** At session end. */
    static void stop() {
        worker.execute(() -> {
            if (!running) return;
            running = false;
            try {
                context.unregisterReceiver(receiver);
            } catch (IllegalArgumentException ignored) {
            }
            receiver = null;
            for (Key key : keys.values()) key.close();
            keys.clear();
            asked.clear();
            skipped.clear();
            events.close();
            events = null;
            deleteTree(dir);
        });
    }

    /** "Open LinDeck" for a connected key ({@link UsbAttachActivity}): Android has given access. */
    static void opened(UsbDevice device) {
        worker.execute(() -> {
            if (running) attached(device, false);
        });
    }

    /**
     * A device is connected, or LinDeck may use it. [connectedNow]: it was connected just now
     * (otherwise it was connected before the session or Android gave access). Android may still start
     * UsbAttachActivity for a key of a known maker, with access, so LinDeck waits before asking.
     */
    private static void attached(UsbDevice device, boolean connectedNow) {
        if (!running) return;
        String name = device.getDeviceName();
        if (keys.containsKey(name) || skipped.contains(name)) return;
        List<UsbInterface> interfaces = candidates(device);
        if (interfaces.isEmpty()) return;
        if (!usb.hasPermission(device)) {
            if (asked.contains(name)) return;
            // A device from another maker is asked for when it is connected, not at each session
            // start: it may be a game controller or a braille display.
            if (!connectedNow && !knownMaker(device)) return;
            if (connectedNow && knownMaker(device)) {
                worker.schedule(() -> {
                    if (running && usb.getDeviceList().containsKey(name)) attached(device, false);
                }, REQUEST_DELAY_MS, TimeUnit.MILLISECONDS);
                return;
            }
            asked.add(name);
            Intent intent = new Intent(ACTION_PERMISSION).setPackage(context.getPackageName());
            PendingIntent pi = PendingIntent.getBroadcast(context, 0, intent,
                    PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Log.line("Security key: asking for access to " + label(device));
            usb.requestPermission(device, pi);
            return;
        }
        Key key = new Key(device, interfaces);
        try {
            if (!key.open()) {
                skipped.add(name);
                return;
            }
        } catch (IOException e) {
            Log.line("Security key " + label(device) + ": " + e.getMessage());
            key.close();
            skipped.add(name);
            return;
        }
        keys.put(name, key);
        Log.line("Security key: " + label(device) + " (/dev/hidraw" + key.node + ")");
    }

    private static void detached(UsbDevice device) {
        String name = device.getDeviceName();
        asked.remove(name);
        skipped.remove(name);
        Key key = keys.remove(name);
        if (key != null) {
            key.close();
            Log.line("Security key disconnected: " + label(device));
        }
    }

    private static String label(UsbDevice device) {
        String product = device.getProductName();
        return product != null && !product.isEmpty() ? product
                : String.format(Locale.ROOT, "%04x:%04x", device.getVendorId(), device.getProductId());
    }

    /**
     * The interfaces that may be FIDO interfaces: HID, not a boot keyboard or mouse, with a 64-byte
     * interrupt IN endpoint (CTAPHID's report size). Of a device from another maker than those in
     * {@link #MAKERS}, also a 64-byte interrupt OUT endpoint and no other endpoint, as CTAPHID
     * devices have: LinDeck asks Android for access to it.
     */
    private static List<UsbInterface> candidates(UsbDevice device) {
        List<UsbInterface> list = new java.util.ArrayList<>();
        boolean known = knownMaker(device);
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface intf = device.getInterface(i);
            if (intf.getInterfaceClass() != UsbConstants.USB_CLASS_HID || intf.getInterfaceSubclass() != 0
                    || intf.getAlternateSetting() != 0) continue;
            UsbEndpoint in = endpoint(intf, UsbConstants.USB_DIR_IN);
            if (in == null || in.getMaxPacketSize() != 64) continue;
            UsbEndpoint out = endpoint(intf, UsbConstants.USB_DIR_OUT);
            if (known || (out != null && out.getMaxPacketSize() == 64 && intf.getEndpointCount() == 2)) list.add(intf);
        }
        return list;
    }

    private static UsbEndpoint endpoint(UsbInterface intf, int direction) {
        for (int i = 0; i < intf.getEndpointCount(); i++) {
            UsbEndpoint e = intf.getEndpoint(i);
            if (e.getType() == UsbConstants.USB_ENDPOINT_XFER_INT && e.getDirection() == direction) return e;
        }
        return null;
    }

    /** Security key makers (res/xml/usb_security_keys.xml): vendor IDs, or vendor and product IDs. */
    private static final int[][] MAKERS = {
        {0x1050}, // Yubico
        {0x096e}, // Feitian
        {0x20a0}, // Nitrokey
        {0x1ea8}, // Excelsecu (Thetis)
        {0x2ccf}, // Hypersecu (HyperFIDO)
        {0x311f}, // TrustKey
        {0x32a3}, // GoTrust
        {0x349e}, // Token2
        {0x2c97}, // Ledger
        {0x18d1, 0x5026}, {0x18d1, 0x9470}, // Google Titan
        {0x0483, 0xa2ca}, {0x1209, 0x5070}, {0x1209, 0xbeee}, // SoloKeys
        {0x1209, 0x53c1}, {0x534c, 0x0001}, // Trezor
        {0x1d50, 0x60fc}, // OnlyKey
        {0x047d, 0x8055}, // Kensington VeriMark
    };

    private static boolean knownMaker(UsbDevice device) {
        for (int[] m : MAKERS) {
            if (m[0] == device.getVendorId() && (m.length == 1 || m[1] == device.getProductId())) return true;
        }
        return false;
    }

    /** Whether a HID report descriptor has the FIDO usage page. */
    static boolean isFido(byte[] descriptor) {
        boolean[] found = {false};
        walk(descriptor, (prefix, value) -> {
            if ((prefix & 0xFC) == 0x04 && value == FIDO_USAGE_PAGE) found[0] = true;
        });
        return found[0];
    }

    /** Whether a HID report descriptor numbers its reports (has Report ID items). */
    static boolean numbered(byte[] descriptor) {
        boolean[] found = {false};
        walk(descriptor, (prefix, value) -> {
            if ((prefix & 0xFC) == 0x84) found[0] = true;
        });
        return found[0];
    }

    private interface Item {
        void on(int prefix, long value);
    }

    /** The short items of a HID report descriptor. */
    private static void walk(byte[] d, Item item) {
        int i = 0;
        while (i < d.length) {
            int prefix = d[i] & 0xFF;
            if (prefix == 0xFE) {
                // Long item: data size, tag, data.
                if (i + 1 >= d.length) return;
                i += 3 + (d[i + 1] & 0xFF);
                continue;
            }
            int size = prefix & 3;
            if (size == 3) size = 4;
            if (i + size >= d.length) return;
            long value = 0;
            for (int k = 0; k < size; k++) value |= (long) (d[i + 1 + k] & 0xFF) << (8 * k);
            item.on(prefix, value);
            i += 1 + size;
        }
    }

    /** The length of the interface's report descriptor, from its HID descriptor. */
    private static int descriptorLength(UsbDeviceConnection connection, int number) {
        byte[] raw = connection.getRawDescriptors();
        if (raw == null) return -1;
        boolean ours = false;
        for (int i = 0; i + 1 < raw.length; ) {
            int length = raw[i] & 0xFF;
            int type = raw[i + 1] & 0xFF;
            if (length < 2 || i + length > raw.length) break;
            if (type == 4 && length >= 4) {
                ours = (raw[i + 2] & 0xFF) == number && (raw[i + 3] & 0xFF) == 0;
            } else if (type == 0x21 && ours && length >= 9) {
                int count = raw[i + 5] & 0xFF;
                for (int k = 0; k < count && i + 8 + 3 * k < i + length; k++) {
                    int at = i + 6 + 3 * k;
                    if ((raw[at] & 0xFF) == 0x22) return (raw[at + 1] & 0xFF) | ((raw[at + 2] & 0xFF) << 8);
                }
            }
            i += length;
        }
        return -1;
    }

    /** GET_DESCRIPTOR (report) with the interface or device as recipient; null if refused. */
    private static byte[] readDescriptor(UsbDeviceConnection connection, int number, int length, int recipient) {
        byte[] buffer = new byte[length > 0 ? length : 4096];
        int n = connection.controlTransfer(UsbConstants.USB_DIR_IN | recipient, 0x06, 0x2200, number,
                buffer, buffer.length, 1000);
        return n > 0 ? java.util.Arrays.copyOf(buffer, n) : null;
    }

    /** A connected key passed to Linux. */
    private static final class Key {
        final UsbDevice device;
        final List<UsbInterface> interfaces;
        /** The FIDO interface. */
        UsbInterface intf;
        UsbDeviceConnection connection;
        UsbEndpoint in;
        UsbEndpoint out;
        boolean claimed;
        boolean numbered;
        int node = -1;
        String folder;
        Server server;
        Thread reader;
        volatile boolean running;
        final Object writeLock = new Object();

        Key(UsbDevice device, List<UsbInterface> interfaces) {
            this.device = device;
            this.interfaces = interfaces;
        }

        /** False when the device isn't a FIDO device or can't be opened. */
        boolean open() throws IOException {
            connection = usb.openDevice(device);
            if (connection == null) throw new IOException("Android didn't open the device");
            byte[] descriptor = null;
            for (UsbInterface candidate : interfaces) {
                descriptor = fidoDescriptor(candidate);
                if (descriptor != null) {
                    intf = candidate;
                    break;
                }
            }
            if (descriptor == null) {
                close();
                return false;
            }
            if (!claimed && !(claimed = connection.claimInterface(intf, true))) {
                throw new IOException("Android didn't give LinDeck the device's interface");
            }
            numbered = numbered(descriptor);
            in = endpoint(intf, UsbConstants.USB_DIR_IN);
            out = endpoint(intf, UsbConstants.USB_DIR_OUT);
            for (node = FIRST_NODE; new File(dir, "class/hidraw" + node).exists(); node++) {
            }
            writeTree(descriptor);
            running = true;
            server = new Server(new File(dir, "hidraw" + node + ".sock"), this::write);
            reader = new Thread(this::read, "security key " + node);
            reader.setDaemon(true);
            reader.start();
            // Linux reads the class file first: it appears complete, after the device's folders.
            File tmp = new File(dir, "class/.hidraw" + node);
            writeFile(tmp, folder + "\n");
            if (!tmp.renameTo(new File(dir, "class/hidraw" + node))) throw new IOException("Could not write " + tmp);
            events.sendAll(("add hidraw" + node + " " + folder).getBytes(StandardCharsets.UTF_8));
            return true;
        }

        /**
         * The interface's report descriptor if it has the FIDO usage page. An interface request
         * needs the interface, which Android's HID driver usually has. A request to the device, which
         * many devices answer, leaves every driver in place: a braille display that SandFly uses is a
         * HID device too. Otherwise, for a key of a known maker, LinDeck takes the interface from its
         * driver. Android doesn't give a driver back its interface, so an interface that isn't the
         * FIDO interface stays without one until the device is connected again.
         */
        private byte[] fidoDescriptor(UsbInterface candidate) {
            int number = candidate.getId();
            int length = descriptorLength(connection, number);
            byte[] descriptor = readDescriptor(connection, number, length, 0x01);
            if (descriptor == null) descriptor = readDescriptor(connection, number, length, 0x00);
            if (descriptor == null && connection.claimInterface(candidate, knownMaker(device))) {
                claimed = true;
                descriptor = readDescriptor(connection, number, length, 0x01);
            }
            if (descriptor != null && isFido(descriptor)) return descriptor;
            if (descriptor == null) Log.line("Security key: " + label(device) + " didn't give its report descriptor");
            // Also an interface that the interface request took, which had no driver.
            connection.releaseInterface(candidate);
            claimed = false;
            return null;
        }

        private void writeTree(byte[] descriptor) throws IOException {
            String[] busDev = device.getDeviceName().replaceAll("^.*/(\\d+)/(\\d+)$", "$1 $2").split(" ");
            int bus = busDev.length == 2 ? Integer.parseInt(busDev[0]) : 1;
            int dev = busDev.length == 2 ? Integer.parseInt(busDev[1]) : device.getDeviceId();
            int vid = device.getVendorId();
            int pid = device.getProductId();
            String manufacturer = clean(device.getManufacturerName());
            String product = clean(device.getProductName());
            String serial = "";
            try {
                serial = clean(device.getSerialNumber());
            } catch (SecurityException ignored) {
            }
            String name = !manufacturer.isEmpty() ? manufacturer + (product.isEmpty() ? "" : " " + product)
                    : !product.isEmpty() ? product : String.format(Locale.ROOT, "HID %04x:%04x", vid, pid);
            int number = intf.getId();
            String usbName = bus + "-" + dev;
            String usbFolder = "devices/usb" + usbName;
            String intfFolder = usbFolder + "/" + usbName + ":1." + number;
            String hidFolder = intfFolder + String.format(Locale.ROOT, "/0003:%04X:%04X.%04X", vid, pid, ++hidSequence);
            folder = hidFolder + "/hidraw/hidraw" + node;
            String productId = String.format(Locale.ROOT, "%x/%x/0", vid, pid);

            File usbDir = new File(dir, usbFolder);
            mkdirs(usbDir, dir);
            writeFile(new File(usbDir, "uevent"), "SUBSYSTEM=usb\nDEVTYPE=usb_device\nPRODUCT=" + productId
                    + String.format(Locale.ROOT, "\nBUSNUM=%03d\nDEVNUM=%03d\n", bus, dev));
            writeFile(new File(usbDir, "idVendor"), String.format(Locale.ROOT, "%04x\n", vid));
            writeFile(new File(usbDir, "idProduct"), String.format(Locale.ROOT, "%04x\n", pid));
            writeFile(new File(usbDir, "manufacturer"), manufacturer + "\n");
            writeFile(new File(usbDir, "product"), product + "\n");
            writeFile(new File(usbDir, "serial"), serial + "\n");
            writeFile(new File(usbDir, "busnum"), bus + "\n");
            writeFile(new File(usbDir, "devnum"), dev + "\n");

            File intfDir = new File(dir, intfFolder);
            mkdirs(intfDir, dir);
            writeFile(new File(intfDir, "uevent"), String.format(Locale.ROOT,
                    "SUBSYSTEM=usb\nDEVTYPE=usb_interface\nPRODUCT=%s\nINTERFACE=3/0/%d\n", productId,
                    intf.getInterfaceProtocol()));
            writeFile(new File(intfDir, "bInterfaceNumber"), String.format(Locale.ROOT, "%02x\n", number));
            writeFile(new File(intfDir, "bInterfaceClass"), "03\n");

            File hidDir = new File(dir, hidFolder);
            mkdirs(hidDir, dir);
            writeFile(new File(hidDir, "uevent"), String.format(Locale.ROOT,
                    "SUBSYSTEM=hid\nDRIVER=hid-generic\nHID_ID=0003:%08X:%08X\nHID_NAME=%s\n"
                            + "HID_PHYS=usb-lindeck-%d.%d/input%d\nHID_UNIQ=%s\nMODALIAS=hid:b0003g0001v%08Xp%08X\n",
                    vid, pid, name, bus, dev, number, serial, vid, pid));
            File rd = new File(hidDir, "report_descriptor");
            java.nio.file.Files.write(rd.toPath(), descriptor);
            chmod(rd, 0644);

            File rawDir = new File(dir, folder);
            mkdirs(rawDir, dir);
            writeFile(new File(rawDir, "uevent"), "SUBSYSTEM=hidraw\nDEVNAME=hidraw" + node + "\n");
            try {
                Os.symlink("../..", new File(rawDir, "device").getAbsolutePath());
            } catch (ErrnoException e) {
                throw new IOException(e);
            }
        }

        /** Input reports to every connection. */
        private void read() {
            byte[] buffer = new byte[Math.max(64, in.getMaxPacketSize())];
            UsbDeviceConnection c = connection;
            while (running) {
                long start = System.nanoTime();
                int n = c.bulkTransfer(in, buffer, buffer.length, 1000);
                if (n > 0) {
                    server.sendAll(java.util.Arrays.copyOf(buffer, n));
                } else if (n < 0 && System.nanoTime() - start < 50_000_000L) {
                    // Not a timeout: the device is going; Android reports its removal.
                    try {
                        Thread.sleep(100);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }
        }

        /** An output report from Linux, as written to hidraw. */
        private void write(byte[] report) {
            if (report.length == 0 || !running) return;
            int id = report[0] & 0xFF;
            int offset = numbered ? 0 : 1;
            int length = report.length - offset;
            synchronized (writeLock) {
                UsbDeviceConnection c = connection;
                if (c == null) return;
                if (out != null) {
                    c.bulkTransfer(out, report, offset, length, 1000);
                } else {
                    byte[] data = java.util.Arrays.copyOfRange(report, offset, report.length);
                    // SET_REPORT (output) on the interface.
                    c.controlTransfer(0x21, 0x09, 0x0200 | (numbered ? id : 0), intf.getId(), data,
                            data.length, 1000);
                }
            }
        }

        void close() {
            running = false;
            if (folder != null && events != null) {
                events.sendAll(("remove hidraw" + node + " " + folder).getBytes(StandardCharsets.UTF_8));
            }
            if (server != null) server.close();
            if (node >= 0) {
                new File(dir, "class/hidraw" + node).delete();
                if (folder != null) deleteTree(new File(dir, folder.substring(0, folder.indexOf('/', "devices/".length()))));
            }
            Thread r = reader;
            if (r != null) {
                try {
                    r.join(1500);
                } catch (InterruptedException ignored) {
                }
            }
            synchronized (writeLock) {
                if (connection != null) {
                    if (claimed && intf != null) connection.releaseInterface(intf);
                    connection.close();
                    connection = null;
                }
            }
        }
    }

    private static String clean(String s) {
        return s == null ? "" : s.replaceAll("[\\x00-\\x1f]", " ").trim();
    }

    private static void writeFile(File f, String text) throws IOException {
        java.nio.file.Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
        chmod(f, 0644);
    }

    private static void deleteTree(File f) {
        if (f == null) return;
        if (f.isDirectory() && !java.nio.file.Files.isSymbolicLink(f.toPath())) {
            File[] children = f.listFiles();
            if (children != null) for (File c : children) deleteTree(c);
        }
        f.delete();
    }

    /**
     * A SOCK_SEQPACKET server in the run folder. Messages from connections go to [receiver], if any;
     * {@link #sendAll} sends a message to every connection without waiting for slow ones.
     */
    static final class Server {
        interface Receiver {
            void receive(byte[] message);
        }

        /** Linux's values; OsConstants doesn't have these. */
        private static final int MSG_DONTWAIT = 0x40;
        private static final int MSG_NOSIGNAL = 0x4000;

        private final File path;
        private final Receiver receiver;
        private final LocalSocket bindSocket;
        private final LocalServerSocket server;
        private final List<LocalSocket> clients = new CopyOnWriteArrayList<>();
        private volatile boolean open = true;

        Server(File path, Receiver receiver) throws IOException {
            this.path = path;
            this.receiver = receiver;
            path.delete();
            bindSocket = new LocalSocket(LocalSocket.SOCKET_SEQPACKET);
            try {
                bindSocket.bind(new LocalSocketAddress(path.getAbsolutePath(), LocalSocketAddress.Namespace.FILESYSTEM));
                server = new LocalServerSocket(bindSocket.getFileDescriptor());
            } catch (IOException e) {
                closeQuietly(bindSocket);
                throw e;
            }
            chmod(path, 0666);
            Thread t = new Thread(this::accept, "security key server");
            t.setDaemon(true);
            t.start();
        }

        private void accept() {
            while (open) {
                LocalSocket s;
                try {
                    s = server.accept();
                } catch (IOException e) {
                    return;
                }
                synchronized (clients) {
                    if (!open) {
                        closeQuietly(s);
                        return;
                    }
                    clients.add(s);
                }
                Thread t = new Thread(() -> read(s), "security key connection");
                t.setDaemon(true);
                t.start();
            }
        }

        private void read(LocalSocket s) {
            FileDescriptor fd = s.getFileDescriptor();
            byte[] buffer = new byte[4096];
            try {
                while (open) {
                    int n = Os.read(fd, buffer, 0, buffer.length);
                    if (n <= 0) break;
                    if (receiver != null) receiver.receive(java.util.Arrays.copyOf(buffer, n));
                }
            } catch (ErrnoException | java.io.InterruptedIOException ignored) {
            }
            clients.remove(s);
            closeQuietly(s);
        }

        void sendAll(byte[] message) {
            for (LocalSocket s : clients) {
                try {
                    Os.sendto(s.getFileDescriptor(), message, 0, message.length,
                            MSG_DONTWAIT | MSG_NOSIGNAL, (java.net.InetAddress) null, 0);
                } catch (ErrnoException e) {
                    // A full queue drops the report, as a slow hidraw reader's queue does.
                    if (e.errno != OsConstants.EAGAIN) {
                        clients.remove(s);
                        closeQuietly(s);
                    }
                } catch (java.net.SocketException ignored) {
                }
            }
        }

        void close() {
            synchronized (clients) {
                open = false;
            }
            try {
                // Unblocks accept(); closing a server socket made from a descriptor does not.
                Os.shutdown(bindSocket.getFileDescriptor(), OsConstants.SHUT_RDWR);
            } catch (ErrnoException ignored) {
            }
            synchronized (clients) {
                for (LocalSocket s : clients) closeQuietly(s);
                clients.clear();
            }
            try {
                server.close();
            } catch (IOException ignored) {
            }
            closeQuietly(bindSocket);
            path.delete();
        }

        private static void closeQuietly(LocalSocket s) {
            try {
                Os.shutdown(s.getFileDescriptor(), OsConstants.SHUT_RDWR);
            } catch (ErrnoException ignored) {
            }
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }
}
