package io.github.aaron_gh.lindeck;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** What a key or gesture binding does. Stored as JSON. */
final class Action {
    enum Type {
        /** Presses the keys in order and releases them in reverse. */
        KEYS,
        /** Types the text. */
        TEXT,
        /**
         * A modifier key: pressed alone, the next key is sent with this modifier (a second use locks
         * it, a third ends it); held, the modifier is down for the keys pressed meanwhile.
         */
        LATCH,
        /** The next key types its character from the phone keyboard's Alt layer. */
        ALT_LAYER,
        PROFILE,
        NEXT_PROFILE,
        PREVIOUS_PROFILE,
        /** Switches between direct keyboard input and profiles. */
        DIRECT_MODE,
        /** Switches keyboard capture between the session and Android. */
        CAPTURE,
        TYPE_TEXT_DIALOG,
        GESTURE_PAD,
        SPEAK_PROFILE,
        /** Does nothing: the key or gesture is ignored. */
        NONE
    }

    /** How KEYS actions hold their keys. */
    enum Hold {
        /** Down while the key or touch that triggered them is held; a tap if that has ended. */
        WHILE_HELD,
        /** Pressed and released at once. */
        TAP,
        /** Down until the binding runs again. */
        TOGGLE
    }

    final Type type;
    final int[] keys;
    final Hold hold;
    final String text;
    final String profileId;

    private Action(Type type, int[] keys, Hold hold, String text, String profileId) {
        this.type = type;
        this.keys = keys == null ? new int[0] : keys;
        this.hold = hold == null ? Hold.WHILE_HELD : hold;
        this.text = text == null ? "" : text;
        this.profileId = profileId == null ? "" : profileId;
    }

    static Action keys(Hold hold, int... keys) {
        return new Action(Type.KEYS, keys, hold, null, null);
    }

    static Action keys(int... keys) {
        return keys(Hold.WHILE_HELD, keys);
    }

    static Action text(String text) {
        return new Action(Type.TEXT, null, null, text, null);
    }

    static Action latch(int key) {
        return new Action(Type.LATCH, new int[]{key}, null, null, null);
    }

    static Action profile(String id) {
        return new Action(Type.PROFILE, null, null, null, id);
    }

    static Action of(Type type) {
        return new Action(type, null, null, null, null);
    }

    JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("type", type.name().toLowerCase(java.util.Locale.ROOT));
        if (keys.length > 0) {
            JSONArray a = new JSONArray();
            for (int k : keys) a.put(k);
            o.put("keys", a);
        }
        if (type == Type.KEYS) o.put("hold", hold.name().toLowerCase(java.util.Locale.ROOT));
        if (!text.isEmpty()) o.put("text", text);
        if (!profileId.isEmpty()) o.put("profile", profileId);
        return o;
    }

    static Action fromJson(JSONObject o) {
        Type type;
        try {
            type = Type.valueOf(o.optString("type", "none").toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            type = Type.NONE;
        }
        JSONArray a = o.optJSONArray("keys");
        int[] keys = new int[a == null ? 0 : a.length()];
        for (int i = 0; i < keys.length; i++) keys[i] = a.optInt(i);
        Hold hold;
        try {
            hold = Hold.valueOf(o.optString("hold", "while_held").toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            hold = Hold.WHILE_HELD;
        }
        return new Action(type, keys, hold, o.optString("text", ""), o.optString("profile", ""));
    }

    /** A short description, such as "Control+C" or "Type text: hello". */
    String describe(Context c, InputConfig config) {
        switch (type) {
            case KEYS: {
                StringBuilder sb = new StringBuilder();
                for (int k : keys) {
                    if (sb.length() > 0) sb.append('+');
                    sb.append(KeyCodes.name(k));
                }
                if (hold == Hold.TAP) sb.append(c.getString(R.string.hold_tap_suffix));
                if (hold == Hold.TOGGLE) sb.append(c.getString(R.string.hold_toggle_suffix));
                return sb.toString();
            }
            case TEXT:
                return c.getString(R.string.action_text_value, text);
            case LATCH:
                return c.getString(R.string.action_latch_value, KeyCodes.name(keys.length > 0 ? keys[0] : 0));
            case PROFILE: {
                Profile p = config.profile(profileId);
                return c.getString(R.string.action_profile_value, p == null ? profileId : p.name);
            }
            default:
                return c.getString(label(type));
        }
    }

    static int label(Type type) {
        switch (type) {
            case KEYS: return R.string.action_keys;
            case TEXT: return R.string.action_text;
            case LATCH: return R.string.action_latch;
            case ALT_LAYER: return R.string.action_alt_layer;
            case PROFILE: return R.string.action_profile;
            case NEXT_PROFILE: return R.string.action_next_profile;
            case PREVIOUS_PROFILE: return R.string.action_previous_profile;
            case DIRECT_MODE: return R.string.action_direct_mode;
            case CAPTURE: return R.string.action_capture;
            case TYPE_TEXT_DIALOG: return R.string.action_type_text_dialog;
            case GESTURE_PAD: return R.string.action_gesture_pad;
            case SPEAK_PROFILE: return R.string.action_speak_profile;
            default: return R.string.action_none;
        }
    }
}
