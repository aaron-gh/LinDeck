package io.github.aaron_gh.lindeck;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;

/**
 * A trigger and its action. Key triggers: a key, how it is used (press, hold, double press) and the
 * keys that must be held with it. Gesture triggers: a gesture ID from {@link Gestures}.
 */
final class Binding {
    enum Kind { PRESS, HOLD, DOUBLE }

    /** Key binding: evdev code. 0 for gesture bindings. */
    final int key;
    final Kind kind;
    /** Keys held with it, sorted. */
    final int[] with;
    /** Gesture binding: gesture ID. Empty for key bindings. */
    final String gesture;
    final Action action;

    Binding(int key, Kind kind, int[] with, Action action) {
        this.key = key;
        this.kind = kind;
        int[] w = with == null ? new int[0] : with.clone();
        Arrays.sort(w);
        this.with = w;
        this.gesture = "";
        this.action = action;
    }

    Binding(String gesture, Action action) {
        this.key = 0;
        this.kind = Kind.PRESS;
        this.with = new int[0];
        this.gesture = gesture;
        this.action = action;
    }

    boolean isGesture() {
        return !gesture.isEmpty();
    }

    /** Same trigger: a profile holds one binding per trigger. */
    boolean sameTrigger(Binding o) {
        if (isGesture() || o.isGesture()) return gesture.equals(o.gesture);
        return key == o.key && kind == o.kind && Arrays.equals(with, o.with);
    }

    boolean withHeld(java.util.Set<Integer> held) {
        for (int w : with) if (!held.contains(w)) return false;
        return true;
    }

    String describeTrigger(Context c) {
        if (isGesture()) return Gestures.INSTANCE.label(gesture);
        StringBuilder sb = new StringBuilder();
        for (int w : with) sb.append(KeyCodes.name(w)).append('+');
        sb.append(KeyCodes.name(key));
        int kindLabel = kind == Kind.HOLD ? R.string.kind_hold_value : kind == Kind.DOUBLE ? R.string.kind_double_value
                : R.string.kind_press_value;
        return c.getString(kindLabel, sb.toString());
    }

    JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        if (isGesture()) {
            o.put("gesture", gesture);
        } else {
            o.put("key", key);
            o.put("kind", kind.name().toLowerCase(java.util.Locale.ROOT));
            if (with.length > 0) {
                JSONArray a = new JSONArray();
                for (int w : with) a.put(w);
                o.put("with", a);
            }
        }
        o.put("action", action.toJson());
        return o;
    }

    static Binding fromJson(JSONObject o) {
        Action action = Action.fromJson(o.optJSONObject("action") == null ? new JSONObject() : o.optJSONObject("action"));
        String gesture = o.optString("gesture", "");
        if (!gesture.isEmpty()) return new Binding(gesture, action);
        Kind kind;
        try {
            kind = Kind.valueOf(o.optString("kind", "press").toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            kind = Kind.PRESS;
        }
        JSONArray a = o.optJSONArray("with");
        int[] with = new int[a == null ? 0 : a.length()];
        for (int i = 0; i < with.length; i++) with[i] = a.optInt(i);
        return new Binding(o.optInt("key"), kind, with, action);
    }
}
