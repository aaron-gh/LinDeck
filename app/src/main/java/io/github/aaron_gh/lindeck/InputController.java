package io.github.aaron_gh.lindeck;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityManager;

/**
 * Owns the key engine and runs actions from keys and gestures. Main thread only.
 */
final class InputController implements KeyEngine.Sink {
    private static InputController instance;

    private final Context context;
    final InputConfig config;
    final KeyEngine engine;
    private ToneGenerator tones;

    private InputController(Context c) {
        context = c.getApplicationContext();
        config = InputConfig.get(context);
        Settings.remaps(context);
        android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
        engine = new KeyEngine(this, config, new KeyEngine.Scheduler() {
            @Override
            public void post(Runnable r, long delayMs) {
                handler.postDelayed(r, delayMs);
            }

            @Override
            public void cancel(Runnable r) {
                handler.removeCallbacks(r);
            }

            @Override
            public long now() {
                return android.os.SystemClock.uptimeMillis();
            }
        });
        try {
            tones = new ToneGenerator(AudioManager.STREAM_ACCESSIBILITY, 70);
        } catch (RuntimeException e) {
            tones = null;
        }
    }

    static synchronized InputController get(Context c) {
        if (instance == null) instance = new InputController(c);
        return instance;
    }

    /** A gesture from the gesture pad. */
    void gesture(String id) {
        Profile p = config.active(Profile.Kind.GESTURE);
        Binding b = p == null ? null : p.gesture(id);
        if (b == null) return;
        Action a = b.action;
        if (a.type == Action.Type.NEXT_PROFILE || a.type == Action.Type.PREVIOUS_PROFILE || a.type == Action.Type.PROFILE
                || a.type == Action.Type.SPEAK_PROFILE) {
            runProfileAction(a, Profile.Kind.GESTURE);
        } else if (a.type == Action.Type.KEYS || a.type == Action.Type.TEXT || a.type == Action.Type.LATCH
                || a.type == Action.Type.ALT_LAYER) {
            if (KeyBridge.connected()) engine.runGesture(a);
            else announce(context.getString(R.string.no_session));
        } else {
            run(a);
        }
    }

    @Override
    public void press(int code) {
        KeyLog.line("  out press " + KeyLog.key(code));
        KeyBridge.send(true, code);
    }

    @Override
    public void release(int code) {
        KeyLog.line("  out release " + KeyLog.key(code));
        KeyBridge.send(false, code);
    }

    @Override
    public void text(String text) {
        KeyLog.line("  out text \"" + text + "\"");
        KeyBridge.sendText(text);
    }

    @Override
    public void run(Action a) {
        KeyLog.line("  action " + a.type);
        switch (a.type) {
            case CAPTURE: {
                boolean on = !Settings.captureEnabled(context);
                if (!on) engine.releaseAll();
                Settings.setCaptureEnabled(context, on);
                cue(on);
                announce(context.getString(on ? R.string.announce_capture_on : R.string.announce_capture_off));
                Log.line(on ? "Keyboard capture on" : "Keyboard capture off");
                if (on && !KeyBridge.connected()) Log.line("Keyboard capture: key injector not connected; keys go to Android");
                if (on) ClipboardSync.onCaptureOn(context);
                break;
            }
            case DIRECT_MODE: {
                engine.releaseAll();
                config.direct = !config.direct;
                config.save();
                Profile p = config.active(Profile.Kind.KEYBOARD);
                announce(config.direct ? context.getString(R.string.announce_direct)
                        : context.getString(R.string.announce_profile, p == null ? "" : p.name));
                break;
            }
            case TYPE_TEXT_DIALOG:
                context.startActivity(new Intent(context, TypeTextActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                break;
            case GESTURE_PAD:
                if (GesturePadActivity.showing != null) GesturePadActivity.showing.finish();
                else context.startActivity(new Intent(context, GesturePadActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                break;
            case NEXT_PROFILE:
            case PREVIOUS_PROFILE:
            case PROFILE:
            case SPEAK_PROFILE:
                runProfileAction(a, Profile.Kind.KEYBOARD);
                break;
            default:
                break;
        }
    }

    private void runProfileAction(Action a, Profile.Kind kind) {
        Profile p;
        switch (a.type) {
            case NEXT_PROFILE:
                engine.releaseAll();
                p = config.step(kind, 1);
                break;
            case PREVIOUS_PROFILE:
                engine.releaseAll();
                p = config.step(kind, -1);
                break;
            case PROFILE:
                p = config.profile(a.profileId);
                if (p != null && p != config.global) {
                    engine.releaseAll();
                    config.setActive(p);
                }
                break;
            default:
                p = config.active(kind);
        }
        if (p == null) return;
        if (p.kind == Profile.Kind.KEYBOARD && config.direct) {
            announce(context.getString(R.string.announce_profile_direct, p.name));
        } else {
            announce(p.name);
        }
    }

    @Override
    public char altChar(Object event) {
        if (!(event instanceof KeyEvent)) return 0;
        KeyEvent e = (KeyEvent) event;
        KeyCharacterMap map = e.getKeyCharacterMap();
        int c = map.get(e.getKeyCode(), KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON);
        if (c == 0 || (c & KeyCharacterMap.COMBINING_ACCENT) != 0) return 0;
        int base = map.get(e.getKeyCode(), 0);
        if (c == base) return 0;
        return (char) c;
    }

    @Override
    public boolean replayAndroid(int code) {
        AccessibilityService s = KeyForwardService.instance();
        if (s == null) return false;
        if (code == KeyCodes.SEND) {
            try {
                s.startActivity(new Intent(Intent.ACTION_CALL_BUTTON).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return true;
            } catch (android.content.ActivityNotFoundException e) {
                return false;
            }
        }
        int action = code == KeyCodes.BACK ? AccessibilityService.GLOBAL_ACTION_BACK
                : code == KeyCodes.HOMEPAGE ? AccessibilityService.GLOBAL_ACTION_HOME
                : code == KeyCodes.APPSELECT ? AccessibilityService.GLOBAL_ACTION_RECENTS : -1;
        return action >= 0 && s.performGlobalAction(action);
    }

    @Override
    public boolean captureActive() {
        return captureActive(context);
    }

    static boolean captureActive(Context c) {
        return Settings.captureEnabled(c) && KeyBridge.connected() && !TypeTextActivity.showing
                && !TerminalActivity.showing
                && (LinDeckApp.inFront() || Settings.captureInOtherApps(c));
    }

    @Override
    public boolean sessionConnected() {
        return KeyBridge.connected();
    }

    @Override
    public void cue(boolean on) {
        if (tones != null) tones.startTone(on ? ToneGenerator.TONE_PROP_BEEP2 : ToneGenerator.TONE_PROP_NACK, 120);
    }

    /** Speaks through the Android screen reader. */
    void announce(String text) {
        AccessibilityManager am = context.getSystemService(AccessibilityManager.class);
        if (am == null || !am.isEnabled()) return;
        AccessibilityEvent ev = new AccessibilityEvent(AccessibilityEvent.TYPE_ANNOUNCEMENT);
        ev.setPackageName(context.getPackageName());
        ev.setClassName(InputController.class.getName());
        ev.getText().add(text);
        am.sendAccessibilityEvent(ev);
    }
}
