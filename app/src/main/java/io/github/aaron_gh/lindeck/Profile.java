package io.github.aaron_gh.lindeck;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** A named set of key or gesture bindings. */
final class Profile {
    enum Kind { KEYBOARD, GESTURE }

    /** What holding a letter key does in a keyboard profile. */
    enum HoldLetter { NONE, CAPITAL, ALT_LAYER }

    final String id;
    String name;
    final Kind kind;
    /** Keyboard profiles: Left Alt selects the phone keyboard's Alt layer instead of reaching the session. */
    boolean altLayer;
    HoldLetter holdLetter = HoldLetter.NONE;
    final List<Binding> bindings = new ArrayList<>();

    Profile(String id, String name, Kind kind) {
        this.id = id;
        this.name = name;
        this.kind = kind;
    }

    void put(Binding b) {
        for (int i = 0; i < bindings.size(); i++) {
            if (bindings.get(i).sameTrigger(b)) {
                bindings.set(i, b);
                return;
            }
        }
        bindings.add(b);
    }

    Binding gesture(String id) {
        for (Binding b : bindings) if (b.gesture.equals(id)) return b;
        return null;
    }

    JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("name", name);
        o.put("kind", kind.name().toLowerCase(java.util.Locale.ROOT));
        if (altLayer) o.put("altLayer", true);
        if (holdLetter != HoldLetter.NONE) o.put("holdLetter", holdLetter.name().toLowerCase(java.util.Locale.ROOT));
        JSONArray a = new JSONArray();
        for (Binding b : bindings) a.put(b.toJson());
        o.put("bindings", a);
        return o;
    }

    static Profile fromJson(JSONObject o) {
        Kind kind = "gesture".equals(o.optString("kind")) ? Kind.GESTURE : Kind.KEYBOARD;
        Profile p = new Profile(o.optString("id"), o.optString("name"), kind);
        p.altLayer = o.optBoolean("altLayer", false);
        try {
            p.holdLetter = HoldLetter.valueOf(o.optString("holdLetter", "none").toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
        }
        JSONArray a = o.optJSONArray("bindings");
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                JSONObject b = a.optJSONObject(i);
                if (b != null) p.bindings.add(Binding.fromJson(b));
            }
        }
        return p;
    }
}
