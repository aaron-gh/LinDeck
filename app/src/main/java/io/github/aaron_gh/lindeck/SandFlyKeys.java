package io.github.aaron_gh.lindeck;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;

import io.github.aaron_gh.sandfly.keyboardinput.IKeyboardInput;

/**
 * SandFly keyboard input API client (docs/keyboard-input-api.md in SandFly). While keyboard capture
 * is active, requests every key from SandFly, also while LinDeck isn't in front when Keyboard Capture
 * in Other Apps is on; otherwise requests no keys. Without SandFly, or with a SandFly version
 * without the API, does nothing.
 */
final class SandFlyKeys {
    private static final String PACKAGE = "io.github.aaron_gh.sandfly";
    private static final String ACTION = "io.github.aaron_gh.sandfly.action.KEYBOARD_INPUT";
    /** Identifies LinDeck's process to SandFly; SandFly drops the request when the process ends. */
    private static final Binder CLIENT = new Binder();
    private static final Handler main = new Handler(Looper.getMainLooper());

    private static Context bindContext;
    private static IKeyboardInput service;
    /** Last state sent to the connected service; null: nothing sent since it connected. */
    private static Boolean sent;
    private static boolean sentBackground;

    private static final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = IKeyboardInput.Stub.asInterface(binder);
            sent = null;
            apply();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            service = null;
            sent = null;
        }

        @Override
        public void onBindingDied(ComponentName name) {
            unbind();
            apply();
        }

        @Override
        public void onNullBinding(ComponentName name) {
            unbind();
        }
    };

    private SandFlyKeys() {
    }

    /** Sends the current capture state to SandFly. Any thread. */
    static void update() {
        main.post(SandFlyKeys::apply);
    }

    private static void apply() {
        KeyForwardService s = KeyForwardService.instance();
        boolean want = s != null && InputController.captureActive(s);
        if (service == null) {
            if (want && bindContext == null) bind(s.getApplicationContext());
            return;
        }
        boolean background = want && Settings.captureInOtherApps(s);
        if (sent != null && sent == want && sentBackground == background) return;
        try {
            if (want) service.requestAllKeys(CLIENT, background);
            else service.stop(CLIENT);
            sent = want;
            sentBackground = background;
            Log.line(want ? "SandFly: keyboard input to LinDeck" : "SandFly: keyboard input released");
        } catch (RemoteException | RuntimeException e) {
            Log.line("SandFly keyboard input: " + e);
        }
    }

    private static void bind(Context c) {
        Intent intent = new Intent(ACTION).setPackage(PACKAGE);
        boolean ok;
        try {
            ok = c.bindService(intent, connection, Context.BIND_AUTO_CREATE);
        } catch (SecurityException e) {
            Log.line("SandFly keyboard input: " + e.getMessage());
            ok = false;
        }
        if (ok) {
            bindContext = c;
        } else {
            try {
                c.unbindService(connection);
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    private static void unbind() {
        service = null;
        sent = null;
        if (bindContext == null) return;
        try {
            bindContext.unbindService(connection);
        } catch (IllegalArgumentException ignored) {
        }
        bindContext = null;
    }
}
