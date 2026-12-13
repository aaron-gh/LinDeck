package io.github.aaron_gh.lindeck;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Keyboard and gesture profiles, the global bindings, the keyboard mode and timings. Stored in
 * files/input.json. Read and changed on the main thread.
 */
final class InputConfig {
    static final String GLOBAL_ID = "global";
    private static final String FILE = "input.json";

    interface Listener {
        void onInputConfigChanged();
    }

    private static InputConfig instance;
    private static final List<Listener> listeners = new CopyOnWriteArrayList<>();

    final List<Profile> profiles = new ArrayList<>();
    Profile global;
    String activeKeyboard = "";
    String activeGesture = "";
    /** True: keys go to the session as they are (with remaps); false: the active keyboard profile applies. */
    boolean direct = true;
    int holdMs = 400;
    int doubleMs = 300;
    /** Which stock profiles this configuration has: see {@link #addNewStock}. */
    int stockVersion;
    static final int STOCK_VERSION = 6;

    private File file;

    static synchronized InputConfig get(Context c) {
        if (instance == null) {
            instance = new InputConfig();
            instance.file = new File(c.getFilesDir(), FILE);
            if (!instance.load()) instance.defaults();
            else instance.addNewStock();
        }
        return instance;
    }

    static void addListener(Listener l) {
        listeners.add(l);
    }

    static void removeListener(Listener l) {
        listeners.remove(l);
    }

    Profile profile(String id) {
        if (GLOBAL_ID.equals(id)) return global;
        for (Profile p : profiles) if (p.id.equals(id)) return p;
        return null;
    }

    List<Profile> profiles(Profile.Kind kind) {
        List<Profile> out = new ArrayList<>();
        for (Profile p : profiles) if (p.kind == kind) out.add(p);
        return out;
    }

    Profile active(Profile.Kind kind) {
        List<Profile> list = profiles(kind);
        String id = kind == Profile.Kind.KEYBOARD ? activeKeyboard : activeGesture;
        for (Profile p : list) if (p.id.equals(id)) return p;
        return list.isEmpty() ? null : list.get(0);
    }

    void setActive(Profile p) {
        if (p.kind == Profile.Kind.KEYBOARD) activeKeyboard = p.id;
        else activeGesture = p.id;
        save();
    }

    /** Moves the active profile of a kind by one place, wrapping. Returns the new active profile. */
    Profile step(Profile.Kind kind, int by) {
        List<Profile> list = profiles(kind);
        if (list.isEmpty()) return null;
        int i = list.indexOf(active(kind));
        Profile next = list.get(Math.floorMod(i + by, list.size()));
        setActive(next);
        return next;
    }

    Profile add(String name, Profile.Kind kind) {
        int n = 1;
        while (profile("p" + n) != null) n++;
        Profile p = new Profile("p" + n, name, kind);
        if (kind == Profile.Kind.GESTURE) StockProfiles.addProfileGestures(p);
        profiles.add(p);
        save();
        return p;
    }

    Profile copy(Profile source, String name) {
        Profile p = add(name, source.kind);
        p.bindings.clear();
        p.bindings.addAll(source.bindings);
        p.altLayer = source.altLayer;
        p.holdLetter = source.holdLetter;
        profiles.remove(p);
        profiles.add(profiles.indexOf(source) + 1, p);
        save();
        return p;
    }

    /** Removes a profile unless it is the last of its kind. */
    boolean delete(Profile p) {
        if (p == global || profiles(p.kind).size() <= 1) return false;
        profiles.remove(p);
        for (Profile other : profiles) other.bindings.removeIf(b -> b.action.type == Action.Type.PROFILE && b.action.profileId.equals(p.id));
        global.bindings.removeIf(b -> b.action.type == Action.Type.PROFILE && b.action.profileId.equals(p.id));
        save();
        return true;
    }

    void save() {
        if (file == null) {
            for (Listener l : listeners) l.onInputConfigChanged();
            return;
        }
        try {
            JSONObject o = new JSONObject();
            o.put("version", 1);
            o.put("stockVersion", stockVersion);
            o.put("direct", direct);
            o.put("holdMs", holdMs);
            o.put("doubleMs", doubleMs);
            o.put("activeKeyboard", activeKeyboard);
            o.put("activeGesture", activeGesture);
            o.put("global", global.toJson());
            JSONArray a = new JSONArray();
            for (Profile p : profiles) a.put(p.toJson());
            o.put("profiles", a);
            File tmp = new File(file.getPath() + ".tmp");
            Files.write(tmp.toPath(), o.toString(1).getBytes(StandardCharsets.UTF_8));
            if (!tmp.renameTo(file)) throw new IOException("rename failed");
        } catch (JSONException | IOException e) {
            Log.line("Saving input profiles failed: " + e.getMessage());
        }
        for (Listener l : listeners) l.onInputConfigChanged();
    }

    private boolean load() {
        if (!file.isFile()) return false;
        try {
            JSONObject o = new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
            direct = o.optBoolean("direct", true);
            holdMs = o.optInt("holdMs", 400);
            doubleMs = o.optInt("doubleMs", 300);
            stockVersion = o.optInt("stockVersion", 1);
            activeKeyboard = o.optString("activeKeyboard");
            activeGesture = o.optString("activeGesture");
            JSONObject g = o.optJSONObject("global");
            global = g != null ? Profile.fromJson(g) : new Profile(GLOBAL_ID, "Global", Profile.Kind.KEYBOARD);
            JSONArray a = o.optJSONArray("profiles");
            if (a != null) for (int i = 0; i < a.length(); i++) profiles.add(Profile.fromJson(a.getJSONObject(i)));
            if (profiles(Profile.Kind.KEYBOARD).isEmpty() || profiles(Profile.Kind.GESTURE).isEmpty()) return false;
            return true;
        } catch (JSONException | IOException e) {
            Log.line("Reading input profiles failed: " + e.getMessage());
            profiles.clear();
            return false;
        }
    }

    /** Reads the file again after an import replaced it (main thread). */
    void reload() {
        profiles.clear();
        if (!load()) defaults();
        else addNewStock();
        for (Listener l : listeners) l.onInputConfigChanged();
    }

    /** Restores the built-in profiles. */
    void defaults() {
        profiles.clear();
        global = new Profile(GLOBAL_ID, "Global", Profile.Kind.KEYBOARD);
        for (Binding b : StockProfiles.globalBindings()) global.put(b);
        profiles.addAll(StockProfiles.all());
        activeKeyboard = "p1";
        activeGesture = "p3";
        direct = true;
        stockVersion = STOCK_VERSION;
        save();
    }

    /** The global key bindings that switch keyboard capture when pressed; Back held is not one. */
    List<Binding> captureShortcuts() {
        List<Binding> out = new ArrayList<>();
        for (Binding b : global.bindings) {
            if (!b.isGesture() && b.kind == Binding.Kind.PRESS && b.action.type == Action.Type.CAPTURE) out.add(b);
        }
        return out;
    }

    /** Makes [key] pressed with [with] held the only keyboard capture shortcut. Back held stays. */
    void setCaptureShortcut(int key, int[] with) {
        global.bindings.removeAll(captureShortcuts());
        global.put(new Binding(key, Binding.Kind.PRESS, with, Action.of(Action.Type.CAPTURE)));
        save();
    }

    /** Restores the default keyboard capture shortcut, Meta+Grave. */
    void resetCaptureShortcut() {
        global.bindings.removeAll(captureShortcuts());
        for (Binding b : StockProfiles.captureShortcut()) global.put(b);
        save();
    }

    /**
     * Adds the stock profiles and global bindings that came after this configuration was made.
     * Profiles and bindings the user has are left as they are.
     */
    void addNewStockForTest() {
        addNewStock();
    }

    private void addNewStock() {
        if (stockVersion >= STOCK_VERSION) return;
        // Version 6: Fenrir 2026's key layout in the console profile, unless the user changed it.
        Profile console = profile("stock-speakup");
        if (stockVersion < 6 && console != null) {
            try {
                String old = Profile.fromJson(StockProfiles.speakup().toJson()).toJson().toString();
                if (old.equals(console.toJson().toString())) {
                    profiles.set(profiles.indexOf(console), StockProfiles.fenrir());
                }
            } catch (org.json.JSONException ignored) {
                // Left as it is.
            }
        }
        for (Profile p : StockProfiles.all()) {
            if (profile(p.id) == null) profiles.add(p);
        }
        for (Binding b : StockProfiles.globalBindings()) {
            boolean taken = false;
            for (Binding existing : global.bindings) if (existing.sameTrigger(b)) taken = true;
            if (!taken) global.put(b);
        }
        stockVersion = STOCK_VERSION;
        save();
    }

}
