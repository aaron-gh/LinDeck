package io.github.aaron_gh.lindeck;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Turns hardware key events into session keys, text and actions.
 *
 * Direct mode: every key goes to the session as it is, with remaps. Profile mode: the active
 * keyboard profile's bindings apply. A key with only a press binding acts at once. A key with a hold
 * or double press binding waits: released before the hold time, it is a tap (its press binding, or
 * the key itself); held past it, the hold binding runs; pressed again within the double press time,
 * the double press binding runs. Another key pressed meanwhile settles the waiting key as a tap
 * first, so typing keeps its order. Keys without bindings go to the session at once. The global
 * bindings apply in both modes. While capture is off, only global bindings that switch capture
 * apply; other keys, Back and Home included, go to Android. Without a session, every key goes to
 * Android.
 *
 * A key other than a modifier that a binding names as held with another key (such as Home in
 * Home+J) waits as well: another key pressed meanwhile with a binding for the combination uses it
 * as held, and it does nothing of its own; released alone, it is a tap. For a typing key, such as
 * Space, the order of the releases decides: the other key released first is the combination, as is
 * holding both for the hold time; the typing key released first, or a third key pressed, is typing,
 * as when rolling from Space to the next letter. A typing key that typed while held doesn't count as
 * held for combinations until it is released.
 *
 * A key whose press binding is a modifier (LATCH) waits too: released alone, it applies the
 * modifier to the next key; held while other keys are pressed, the modifier is down in the session
 * for all of them until the key is released.
 *
 * In a profile with the Alt layer, Left Alt with a key that has no Alt symbol (Space, Enter, the
 * arrow keys, a bound key's keys) sends Alt with the key: held for as long as Left Alt is.
 *
 * Runs on the main thread.
 */
final class KeyEngine {
    interface Sink {
        void press(int code);

        void release(int code);

        void text(String text);

        /** Runs an action that is not keys, text or a latch. */
        void run(Action action);

        /** The character the phone keyboard's layout gives the key with Alt, or 0. [event]: from {@link #onKey}. */
        char altChar(Object event);

        /** Android's own action for a short press of Back, Home, App Switch or Call. */
        boolean replayAndroid(int code);

        boolean captureActive();

        /** Whether a session receives keys. Without one, no binding applies, the capture switch included. */
        boolean sessionConnected();

        /** A short sound for state changes (latches, Alt lock). */
        void cue(boolean on);
    }

    /** Runs delayed work on the engine's thread. */
    interface Scheduler {
        void post(Runnable r, long delayMs);

        void cancel(Runnable r);
    }

    private static final Runnable SWALLOW = () -> { };

    private final Sink sink;
    private final InputConfig config;
    private final Scheduler handler;

    /** Keys physically down, in press order. */
    private final LinkedHashSet<Integer> held = new LinkedHashSet<>();
    /** What each held key's release does. A key absent here was left to Android. */
    private final Map<Integer, Runnable> onRelease = new HashMap<>();
    /** Session key codes down through this engine, with how many holders each has. */
    private final Map<Integer, Integer> down = new LinkedHashMap<>();
    /** Latched modifiers: true when locked, false for the next key only. */
    private final LinkedHashMap<Integer, Boolean> latches = new LinkedHashMap<>();
    /** Keys down through toggle actions. */
    private final Set<Integer> toggled = new LinkedHashSet<>();
    /** Keys held that typed as a tap: they don't count as held for combinations. */
    private final Set<Integer> spent = new LinkedHashSet<>();

    private Pending pending;
    /** A typing key held with a key bound with it, until a release or the hold time decides. */
    private Chord chord;
    private boolean altHeld;
    private boolean altUsed;
    private int altState; // 0 off, 1 next key, 2 locked
    /** Alt is down in the session for keys pressed while Left Alt is held. */
    private boolean altDown;

    private static final class Pending {
        int code;
        Object event;
        Binding press;
        Binding hold;
        Binding dbl;
        boolean replay;
        boolean released;
        Runnable timer;
    }

    private static final class Chord {
        /** The typing key held, such as Space. */
        Pending with;
        int key;
        Object event;
        Runnable timer;
    }

    KeyEngine(Sink sink, InputConfig config, Scheduler scheduler) {
        this.sink = sink;
        this.config = config;
        this.handler = scheduler;
    }

    /** Keys held now other than [code], for binding editors. */
    int[] heldExcept(int code) {
        List<Integer> out = new ArrayList<>();
        for (int k : held) if (k != code) out.add(k);
        int[] a = new int[out.size()];
        for (int i = 0; i < a.length; i++) a[i] = out.get(i);
        return a;
    }

    /**
     * A key event. [event] is passed back to {@link Sink#altChar}. Returns true when the event is
     * consumed, false when Android should handle it.
     */
    boolean onKey(boolean isDown, int repeatCount, int code, Object event) {
        if (isDown) {
            if (repeatCount > 0) {
                return onRelease.containsKey(code) || (pending != null && pending.code == code)
                        || (chord != null && (chord.key == code || chord.with.code == code));
            }
            return down(code, event);
        }
        return up(code);
    }

    private boolean down(int code, Object e) {
        // A third key: the two before it were typing.
        if (chord != null) chordTyped();
        if (pending != null) {
            Pending p = pending;
            if (p.code == code && p.released && p.dbl != null) {
                cancel(p);
                pending = null;
                held.add(code);
                if (p.replay && !sink.captureActive()) {
                    onRelease.put(code, SWALLOW);
                    runOutsideSession(p.dbl.action);
                } else {
                    trigger(code, p.dbl, true);
                }
                return true;
            }
            if (!p.released && p.code != code && !KeyCodes.isAndroidKey(p.code)
                    && boundWith(code, p.code, keyboardProfile())) {
                // A typing key held with a key bound with it: a release or the hold time decides.
                cancel(p);
                pending = null;
                held.add(code);
                Chord c = new Chord();
                c.with = p;
                c.key = code;
                c.event = e;
                c.timer = () -> {
                    if (chord == c) chordHeld(true);
                };
                chord = c;
                handler.post(c.timer, config.holdMs);
                return true;
            }
            if (!p.released && p.code != code && boundWith(code, p.code, keyboardProfile())) {
                // The waiting key is held for a combination: it doesn't act on its own.
                cancel(p);
                pending = null;
                onRelease.put(p.code, SWALLOW);
            } else if (!p.released && p.code != code && sink.captureActive() && isModifierBinding(p.press)) {
                // A modifier key held while another key is pressed: its modifier is down until it
                // is released.
                cancel(p);
                pending = null;
                int modifier = p.press.action.keys[0];
                pressKey(modifier);
                onRelease.put(p.code, () -> releaseKey(modifier));
            } else {
                settle(true);
                if (held.contains(p.code)) spent.add(p.code);
            }
        }
        held.add(code);
        boolean capture = sink.captureActive();
        if (!capture && !sink.sessionConnected()) return false;
        Profile profile = keyboardProfile();

        Binding press = find(config.global, code, Binding.Kind.PRESS, !capture);
        Binding hold = find(config.global, code, Binding.Kind.HOLD, !capture);
        Binding dbl = find(config.global, code, Binding.Kind.DOUBLE, !capture);
        if (profile != null) {
            if (press == null) press = find(profile, code, Binding.Kind.PRESS, false);
            if (hold == null) hold = find(profile, code, Binding.Kind.HOLD, false);
            if (dbl == null) dbl = find(profile, code, Binding.Kind.DOUBLE, false);
            if (hold == null && KeyCodes.isLetter(code) && heldExcept(code).length == 0) hold = letterHold(profile, code, e);
        }
        boolean own = press != null || hold != null || dbl != null;

        if (!capture) {
            boolean replay = KeyCodes.isReplayable(code);
            // Held for a global combination: only a key whose tap can still be carried out.
            boolean withKey = (replay || own) && isWithKey(code, null);
            if (press == null && !(replay && (hold != null || dbl != null)) && !withKey) {
                return false;
            }
            if (hold == null && dbl == null && !withKey) {
                onRelease.put(code, SWALLOW);
                runOutsideSession(press.action);
                return true;
            }
            startPending(code, e, press, hold, dbl, true);
            return true;
        }

        boolean withKey = isWithKey(code, profile);
        boolean android = KeyCodes.isAndroidKey(code) && !Settings.remapped(code);
        if (!own && !withKey) {
            if (android) {
                return false;
            }
            if (profile != null && profile.altLayer && code == KeyCodes.LEFTALT) {
                altHeld = true;
                altUsed = false;
                onRelease.put(code, this::altReleased);
                return true;
            }
            type(code, e, true);
            return true;
        }
        if (hold == null && dbl == null && !withKey && !isModifierBinding(press)) {
            trigger(code, press, true);
            return true;
        }
        startPending(code, e, press, hold, dbl, android);
        return true;
    }

    /** A binding that makes its key a modifier key. */
    private static boolean isModifierBinding(Binding b) {
        return b != null && b.action.type == Action.Type.LATCH && b.action.keys.length > 0;
    }

    /** The chord's keys are the combination: its key runs its binding, and the typing key is used. */
    private void chordHeld(boolean stillHeld) {
        Chord c = chord;
        chord = null;
        handler.cancel(c.timer);
        onRelease.put(c.with.code, SWALLOW);
        Binding b = find(config.global, c.key, Binding.Kind.PRESS, false);
        if (b == null) b = find(keyboardProfile(), c.key, Binding.Kind.PRESS, false);
        if (b != null) trigger(c.key, b, stillHeld);
        else if (stillHeld) onRelease.put(c.key, SWALLOW);
    }

    /** The chord's keys were typing: the typing key taps, then its key acts as pressed alone. */
    private void chordTyped() {
        Chord c = chord;
        chord = null;
        handler.cancel(c.timer);
        boolean withHeld = held.contains(c.with.code);
        tap(c.with, withHeld);
        if (withHeld) spent.add(c.with.code);
        held.remove(c.key);
        down(c.key, c.event);
    }

    /** Keys held that count for combinations. */
    private Set<Integer> heldForBindings() {
        if (spent.isEmpty()) return held;
        Set<Integer> out = new LinkedHashSet<>(held);
        out.removeAll(spent);
        return out;
    }

    /** The active keyboard profile while capture is on in profile mode, else null. */
    private Profile keyboardProfile() {
        return sink.captureActive() && !config.direct ? config.active(Profile.Kind.KEYBOARD) : null;
    }

    /**
     * Whether a binding holds [code] with another key, so that its press waits to see whether it is
     * used that way. Modifiers go to the session at once instead and are let go for the action.
     */
    private boolean isWithKey(int code, Profile profile) {
        if (KeyCodes.isModifier(code)) return false;
        boolean captureOnly = !sink.captureActive();
        for (Profile p : new Profile[]{config.global, profile}) {
            if (p == null) continue;
            for (Binding b : p.bindings) {
                if (b.isGesture() || captureOnly && b.action.type != Action.Type.CAPTURE) continue;
                for (int w : b.with) if (w == code) return true;
            }
        }
        return false;
    }

    /** Whether [code] has a binding with [with] held, whose held keys are all down. */
    private boolean boundWith(int code, int with, Profile profile) {
        boolean captureOnly = !sink.captureActive();
        for (Profile p : new Profile[]{config.global, profile}) {
            if (p == null) continue;
            for (Binding b : p.bindings) {
                if (b.isGesture() || b.key != code || !b.withHeld(heldForBindings())) continue;
                if (captureOnly && b.action.type != Action.Type.CAPTURE) continue;
                for (int w : b.with) if (w == with) return true;
            }
        }
        return false;
    }

    private boolean up(int code) {
        if (chord != null && (code == chord.key || code == chord.with.code)) {
            held.remove(code);
            if (code == chord.key) chordHeld(false);
            else chordTyped();
            return true;
        }
        held.remove(code);
        spent.remove(code);
        Pending p = pending;
        if (p != null && p.code == code && !p.released) {
            handler.cancel(p.timer);
            if (p.dbl != null) {
                p.released = true;
                p.timer = () -> {
                    if (pending == p) settle(false);
                };
                handler.post(p.timer, config.doubleMs);
            } else {
                pending = null;
                tap(p, false);
            }
            return true;
        }
        Runnable r = onRelease.remove(code);
        if (r == null) return false;
        r.run();
        return true;
    }

    private void startPending(int code, Object e, Binding press, Binding hold, Binding dbl, boolean replay) {
        Pending p = new Pending();
        p.code = code;
        p.event = e;
        p.press = press;
        p.hold = hold;
        p.dbl = dbl;
        p.replay = replay;
        pending = p;
        if (hold != null) {
            p.timer = () -> {
                if (pending != p || p.released) return;
                pending = null;
                if (!sink.captureActive()) {
                    onRelease.put(p.code, SWALLOW);
                    runOutsideSession(p.hold.action);
                } else {
                    trigger(p.code, p.hold, held.contains(p.code));
                }
            };
            handler.post(p.timer, config.holdMs);
        }
    }

    /** Settles the waiting key as a tap. [stillHeld]: it is still down (another key interrupted it). */
    private void settle(boolean interrupted) {
        Pending p = pending;
        if (p == null) return;
        pending = null;
        cancel(p);
        tap(p, interrupted && !p.released && held.contains(p.code));
    }

    private void tap(Pending p, boolean stillHeld) {
        if (!sink.captureActive()) {
            if (p.press != null) runOutsideSession(p.press.action);
            else if (p.replay) sink.replayAndroid(p.code);
            if (stillHeld) onRelease.put(p.code, SWALLOW);
            return;
        }
        if (p.press != null) {
            trigger(p.code, p.press, stillHeld);
        } else if (p.replay && KeyCodes.isAndroidKey(p.code)) {
            sink.replayAndroid(p.code);
            if (stillHeld) onRelease.put(p.code, SWALLOW);
        } else {
            type(p.code, p.event, stillHeld);
        }
    }

    private void cancel(Pending p) {
        if (p.timer != null) handler.cancel(p.timer);
    }

    /**
     * The most specific binding for a key and kind whose other keys are held. [captureOnly]: only
     * bindings that switch keyboard capture.
     */
    private Binding find(Profile profile, int code, Binding.Kind kind, boolean captureOnly) {
        if (profile == null) return null;
        Binding best = null;
        for (Binding b : profile.bindings) {
            if (b.isGesture() || b.key != code || b.kind != kind || !b.withHeld(heldForBindings())) continue;
            if (captureOnly && b.action.type != Action.Type.CAPTURE) continue;
            if (best == null || b.with.length > best.with.length) best = b;
        }
        return best;
    }

    private Binding letterHold(Profile profile, int code, Object e) {
        switch (profile.holdLetter) {
            case CAPITAL:
                return new Binding(code, Binding.Kind.HOLD, null, Action.keys(Action.Hold.TAP, KeyCodes.LEFTSHIFT, code));
            case ALT_LAYER: {
                char c = sink.altChar(e);
                return c == 0 ? null : new Binding(code, Binding.Kind.HOLD, null, Action.text(String.valueOf(c)));
            }
            default:
                return null;
        }
    }

    /** A key without a binding: its Alt layer character, or the key (remapped, with latches). */
    private void type(int code, Object e, boolean stillHeld) {
        Profile profile = keyboardProfile();
        boolean alt = altActive(profile) && !KeyCodes.isModifier(code);
        if (alt) {
            char c = sink.altChar(e);
            if (isSymbol(c)) {
                altUsed = true;
                if (altState == 1) altState = 0;
                sink.text(String.valueOf(c));
                if (stillHeld) onRelease.put(code, SWALLOW);
                return;
            }
        }
        int target = Settings.remapTarget(code);
        if (target <= 0) {
            if (stillHeld) onRelease.put(code, SWALLOW);
            return;
        }
        int[] keys = {target};
        sendKeys(code, alt ? withAlt(keys) : keys, stillHeld, new int[0]);
    }

    /** Whether Left Alt of the Alt layer applies to the next key. */
    private boolean altActive(Profile profile) {
        return profile != null && profile.altLayer && (altHeld || altState != 0);
    }

    /** A character the keyboard prints: not a control character or a private use one. */
    private static boolean isSymbol(char c) {
        return c != 0 && !Character.isISOControl(c) && Character.getType(c) != Character.PRIVATE_USE;
    }

    /**
     * [keys] with Alt, for a key pressed with Left Alt of the Alt layer: Alt goes down in the
     * session until Left Alt is released, or, pressed once before the key, is added to the keys.
     */
    private int[] withAlt(int[] keys) {
        altUsed = true;
        if (altHeld) {
            if (!altDown) {
                altDown = true;
                pressKey(KeyCodes.LEFTALT);
            }
            return keys;
        }
        if (altState == 1) altState = 0;
        int[] out = new int[keys.length + 1];
        out[0] = KeyCodes.LEFTALT;
        System.arraycopy(keys, 0, out, 1, keys.length);
        return out;
    }

    /** Runs a binding triggered by key [code]. */
    private void trigger(int code, Binding b, boolean stillHeld) {
        Action a = b.action;
        // Keys held with the trigger are let go in the session for the action, then put back.
        int[] lift = b.with;
        switch (a.type) {
            case KEYS:
                if (a.hold == Action.Hold.TOGGLE) {
                    toggle(a.keys);
                    if (stillHeld) onRelease.put(code, SWALLOW);
                } else {
                    int[] keys = altActive(keyboardProfile()) ? withAlt(a.keys) : a.keys;
                    sendKeys(code, keys, stillHeld && a.hold == Action.Hold.WHILE_HELD, lift);
                    if (stillHeld && a.hold == Action.Hold.TAP) onRelease.put(code, SWALLOW);
                }
                return;
            case TEXT:
                liftAround(lift, () -> sink.text(a.text));
                break;
            case LATCH:
                if (a.keys.length > 0) latch(a.keys[0]);
                break;
            case ALT_LAYER:
                altState = altState == 0 ? 1 : altState == 1 ? 2 : 0;
                sink.cue(altState != 0);
                break;
            default:
                if (a.type == Action.Type.CAPTURE || a.type == Action.Type.DIRECT_MODE) {
                    if (stillHeld) onRelease.put(code, SWALLOW);
                    sink.run(a);
                    return;
                }
                sink.run(a);
                break;
        }
        if (stillHeld) onRelease.put(code, SWALLOW);
    }

    /** A gesture's action: keys are tapped. */
    void runGesture(Action a) {
        settle(false);
        switch (a.type) {
            case KEYS:
                if (a.hold == Action.Hold.TOGGLE) toggle(a.keys);
                else sendKeys(-1, a.keys, false, new int[0]);
                break;
            case TEXT:
                sink.text(a.text);
                break;
            case LATCH:
                if (a.keys.length > 0) latch(a.keys[0]);
                break;
            case ALT_LAYER:
                altState = altState == 0 ? 1 : altState == 1 ? 2 : 0;
                sink.cue(altState != 0);
                break;
            default:
                sink.run(a);
        }
    }

    private void runOutsideSession(Action a) {
        if (a.type == Action.Type.KEYS || a.type == Action.Type.TEXT || a.type == Action.Type.LATCH
                || a.type == Action.Type.ALT_LAYER) {
            return;
        }
        sink.run(a);
    }

    private void altReleased() {
        altHeld = false;
        if (altDown) {
            altDown = false;
            releaseKey(KeyCodes.LEFTALT);
        }
        if (!altUsed) {
            altState = altState == 0 ? 1 : altState == 1 ? 2 : 0;
            sink.cue(altState != 0);
        }
    }

    private void latch(int key) {
        Boolean state = latches.get(key);
        if (state == null) {
            latches.put(key, false);
            sink.cue(true);
        } else if (!state) {
            latches.put(key, true);
            sink.cue(true);
        } else {
            latches.remove(key);
            sink.cue(false);
        }
    }

    /**
     * Presses [keys] (after any latched modifiers) in the session. Held: released when [code] is
     * released; otherwise tapped.
     */
    private void sendKeys(int code, int[] keys, boolean stillHeld, int[] lift) {
        List<Integer> mods = new ArrayList<>();
        for (Map.Entry<Integer, Boolean> m : latches.entrySet()) {
            boolean listed = false;
            for (int k : keys) if (k == m.getKey()) listed = true;
            if (!listed) mods.add(m.getKey());
        }
        boolean allModifiers = true;
        for (int k : keys) if (!KeyCodes.isModifier(k)) allModifiers = false;
        if (!allModifiers) latches.values().removeIf(locked -> !locked);

        List<Integer> sequence = new ArrayList<>(mods);
        for (int k : keys) sequence.add(k);
        List<Integer> lifted = new ArrayList<>();
        for (int w : lift) {
            int t = Settings.remapTarget(w);
            if (t > 0 && down.getOrDefault(t, 0) > 0 && !sequence.contains(t)) {
                sink.release(t);
                lifted.add(t);
            }
        }
        for (int k : sequence) pressKey(k);
        Runnable release = () -> {
            for (int i = sequence.size() - 1; i >= 0; i--) releaseKey(sequence.get(i));
            for (int t : lifted) if (down.getOrDefault(t, 0) > 0) sink.press(t);
        };
        if (stillHeld && code >= 0) onRelease.put(code, release);
        else release.run();
    }

    private void liftAround(int[] lift, Runnable r) {
        List<Integer> lifted = new ArrayList<>();
        for (int w : lift) {
            int t = Settings.remapTarget(w);
            if (t > 0 && down.getOrDefault(t, 0) > 0) {
                sink.release(t);
                lifted.add(t);
            }
        }
        r.run();
        for (int t : lifted) sink.press(t);
    }

    private void toggle(int[] keys) {
        if (keys.length == 0) return;
        if (toggled.contains(keys[0])) {
            toggled.remove(keys[0]);
            for (int i = keys.length - 1; i >= 0; i--) releaseKey(keys[i]);
            sink.cue(false);
        } else {
            toggled.add(keys[0]);
            for (int k : keys) pressKey(k);
            sink.cue(true);
        }
    }

    private void pressKey(int k) {
        int n = down.getOrDefault(k, 0);
        down.put(k, n + 1);
        if (n == 0) sink.press(k);
    }

    private void releaseKey(int k) {
        int n = down.getOrDefault(k, 0);
        if (n <= 1) {
            down.remove(k);
            if (n == 1) sink.release(k);
        } else {
            down.put(k, n - 1);
        }
    }

    /** Lets go of every session key; physical releases that follow are dropped. Clears latches. */
    void releaseAll() {
        if (pending != null) {
            cancel(pending);
            pending = null;
        }
        if (chord != null) {
            handler.cancel(chord.timer);
            for (int k : new int[]{chord.key, chord.with.code}) if (held.contains(k)) onRelease.put(k, SWALLOW);
            chord = null;
        }
        for (Integer k : new ArrayList<>(onRelease.keySet())) onRelease.put(k, SWALLOW);
        for (int k : down.keySet()) sink.release(k);
        down.clear();
        toggled.clear();
        latches.clear();
        spent.clear();
        altState = 0;
        altHeld = false;
        altDown = false;
    }

}
