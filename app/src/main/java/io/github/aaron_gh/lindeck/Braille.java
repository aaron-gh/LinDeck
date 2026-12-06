package io.github.aaron_gh.lindeck;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import io.github.aaron_gh.sandfly.braille.IBrailleDisplayAccess;
import io.github.aaron_gh.sandfly.braille.IBrailleDisplayAccessClient;

/**
 * The braille display SandFly is connected to, for Linux (SandFly's docs/braille-display-access-api.md).
 * While keyboard capture is active, LinDeck takes the display from SandFly, and brailled.py runs
 * BRLTTY on it with the display's own driver and key tables; otherwise SandFly has it.
 *
 * <p>Main thread, except where noted.
 */
final class Braille {
    private static final String PACKAGE = "io.github.aaron_gh.sandfly";
    private static final String ACTION = "io.github.aaron_gh.sandfly.action.BRAILLE_DISPLAY_ACCESS";

    private enum State {
        /** SandFly has the display. */
        IDLE,
        /** Asked SandFly for the display. */
        TAKING,
        /** LinDeck has the display. */
        LENT,
        /** brailled.py is closing the device; then SandFly gets it back. */
        RETURNING
    }

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static Context context;
    private static BrailleBridge bridge;
    private static IBrailleDisplayAccess service;
    private static boolean bound;
    private static String display;
    private static State state = State.IDLE;

    private Braille() {
    }

    /** Whether BRLTTY and liblindeck-brl.so are installed in the distribution (braille-setup.sh). */
    static boolean installed(Paths paths) {
        return new File(paths.rootfs, "usr/local/bin/brltty").isFile()
                && new File(paths.rootfs, "usr/local/lib/lindeck/liblindeck-brl.so").isFile();
    }

    /** At session start: serves brailled.py and connects to SandFly. */
    static void start(Context c, Paths paths) {
        if (bridge != null || !installed(paths)) return;
        context = c.getApplicationContext();
        bridge = new BrailleBridge(paths.brailleSocket, bridgeListener);
        try {
            bridge.open();
        } catch (IOException e) {
            Log.line("Braille bridge failed: " + e.getMessage());
            bridge = null;
            return;
        }
        bind();
    }

    /** At session end. */
    static void stop() {
        main.post(() -> {
            if (service != null && state != State.IDLE) {
                try {
                    service.release(client);
                } catch (RemoteException ignored) {
                }
            }
            state = State.IDLE;
            if (service != null) {
                try {
                    service.unwatch(client);
                } catch (RemoteException ignored) {
                }
            }
            if (bound) {
                try {
                    context.unbindService(connection);
                } catch (IllegalArgumentException ignored) {
                }
            }
            bound = false;
            service = null;
            display = null;
            if (bridge != null) bridge.close();
            bridge = null;
        });
    }

    /** Takes or gives back the display as keyboard capture changes. Any thread. */
    static void update() {
        main.post(Braille::apply);
    }

    private static void bind() {
        Intent intent = new Intent(ACTION).setPackage(PACKAGE);
        if (context.getPackageManager().resolveService(intent, 0) == null) return;
        try {
            bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE);
        } catch (SecurityException e) {
            Log.line("Braille display: " + e.getMessage());
            bound = false;
        }
    }

    private static boolean wanted() {
        KeyForwardService s = KeyForwardService.instance();
        return s != null && InputController.captureActive(s) && display != null
                && bridge != null && bridge.connected();
    }

    private static void apply() {
        if (service == null) return;
        boolean want = wanted();
        try {
            switch (state) {
                case IDLE:
                    if (want) {
                        state = State.TAKING;
                        service.take(client);
                    }
                    break;
                case TAKING:
                    if (!want) {
                        state = State.IDLE;
                        service.release(client);
                    }
                    break;
                case LENT:
                    if (!want) giveBack();
                    break;
                case RETURNING:
                    break;
            }
        } catch (RemoteException e) {
            Log.line("Braille display: " + e);
        }
    }

    /** brailled.py closes the device, then SandFly gets the display. */
    private static void giveBack() {
        state = State.RETURNING;
        if (bridge != null && bridge.connected()) {
            bridge.send('S', new byte[0]);
        } else {
            returned();
        }
    }

    /** The device is closed: SandFly may open it. */
    private static void returned() {
        state = State.IDLE;
        if (service != null) {
            try {
                service.release(client);
            } catch (RemoteException ignored) {
            }
        }
        Log.line("Braille display: SandFly");
        apply();
    }

    private static final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = IBrailleDisplayAccess.Stub.asInterface(binder);
            state = State.IDLE;
            try {
                service.watch(client);
            } catch (RemoteException e) {
                Log.line("Braille display: " + e);
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            // SandFly took the display back when it stopped.
            service = null;
            display = null;
            if (state == State.LENT || state == State.TAKING) giveBack();
            else state = State.IDLE;
            if (bridge != null) bridge.send('N', new byte[0]);
        }

        @Override
        public void onBindingDied(ComponentName name) {
            onServiceDisconnected(name);
            try {
                context.unbindService(this);
            } catch (IllegalArgumentException ignored) {
            }
            bound = false;
            bind();
        }

        @Override
        public void onNullBinding(ComponentName name) {
            try {
                context.unbindService(this);
            } catch (IllegalArgumentException ignored) {
            }
            bound = false;
        }
    };

    /** SandFly's calls arrive on binder threads. */
    private static final IBrailleDisplayAccessClient.Stub client = new IBrailleDisplayAccessClient.Stub() {
        @Override
        public void onDisplay(String bus, boolean hid, String driver, String name, String address,
                int vendorId, int productId) {
            String json;
            try {
                json = new org.json.JSONObject()
                        .put("bus", bus).put("hid", hid).put("driver", driver).put("name", name)
                        .put("address", address == null ? "" : address)
                        .put("vendorId", vendorId).put("productId", productId).toString();
            } catch (org.json.JSONException e) {
                return;
            }
            main.post(() -> {
                boolean changed = !json.equals(display);
                display = json;
                if (bridge != null) bridge.send('D', json.getBytes(StandardCharsets.UTF_8));
                if (changed) Log.line("Braille display: " + name + " (" + driver + ")");
                apply();
            });
        }

        @Override
        public void onNoDisplay() {
            main.post(() -> {
                display = null;
                if (bridge != null) bridge.send('N', new byte[0]);
                apply();
            });
        }

        @Override
        public void onTaken(ParcelFileDescriptor usbDevice, byte[] hidDescriptor) {
            main.post(() -> {
                if (bridge == null || !bridge.connected()) {
                    close(usbDevice);
                    state = State.LENT;
                    giveBack();
                    return;
                }
                state = State.LENT;
                Log.line("Braille display: Linux");
                bridge.send('T', hidDescriptor == null ? new byte[0] : hidDescriptor, usbDevice);
                apply();
            });
        }

        @Override
        public void onReleased() {
            main.post(() -> {
                // SandFly took the display: the device closes, then LinDeck asks again when it may.
                if (state == State.LENT || state == State.TAKING) giveBack();
            });
        }

        @Override
        public void onData(byte[] data) {
            // In order, on SandFly's binder thread; the bridge's writer keeps the order.
            BrailleBridge b = bridge;
            if (b != null && data != null) b.send('d', data);
        }
    };

    private static final BrailleBridge.Listener bridgeListener = new BrailleBridge.Listener() {
        @Override
        public void onConnected() {
            main.post(() -> {
                Log.line("Braille daemon connected");
                if (display != null && bridge != null) {
                    bridge.send('D', display.getBytes(StandardCharsets.UTF_8));
                }
                apply();
            });
        }

        @Override
        public void onDisconnected() {
            main.post(() -> {
                Log.line("Braille daemon disconnected");
                // Without BRLTTY nothing holds the device.
                if (state == State.LENT || state == State.RETURNING) returned();
                else apply();
            });
        }

        @Override
        public void onFrame(char type, byte[] payload) {
            if (type == 'w') {
                // Data to the display, in order, from the bridge's reader thread.
                IBrailleDisplayAccess s = service;
                if (s != null) {
                    try {
                        s.write(client, payload);
                    } catch (RemoteException ignored) {
                    }
                }
            } else if (type == 'A') {
                main.post(() -> {
                    if (state == State.RETURNING) returned();
                });
            }
        }
    };

    private static void close(ParcelFileDescriptor fd) {
        if (fd == null) return;
        try {
            fd.close();
        } catch (IOException ignored) {
        }
    }
}
