package io.github.aaron_gh.lindeck;

import android.os.Bundle;
import android.view.KeyEvent;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** One profile: name, options and bindings. */
public class ProfileEditActivity extends AppCompatActivity implements InputConfig.Listener {
    static final String EXTRA_ID = "id";

    /** Modifiers offered for key actions and latches. */
    private static final int[] MODIFIERS = {KeyCodes.LEFTCTRL, KeyCodes.LEFTSHIFT, KeyCodes.LEFTALT, KeyCodes.RIGHTALT,
            KeyCodes.LEFTMETA, KeyCodes.INSERT, KeyCodes.CAPSLOCK};

    private InputConfig config;
    private Profile profile;
    private LinearLayout root;
    private AlertDialog recordDialog;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        config = InputController.get(this).config;
        profile = config.profile(getIntent().getStringExtra(EXTRA_ID));
        if (profile == null) {
            finish();
            return;
        }
        root = Ui.column(this);
        setContentView(Ui.scroll(this, root));
    }

    @Override
    protected void onResume() {
        super.onResume();
        InputConfig.addListener(this);
        build();
    }

    @Override
    protected void onPause() {
        InputConfig.removeListener(this);
        KeyForwardService.captureListener = null;
        super.onPause();
    }

    @Override
    public void onInputConfigChanged() {
        runOnUiThread(() -> {
            if (config.profile(profile.id) == null) finish();
            else build();
        });
    }

    private boolean isGlobal() {
        return profile == config.global;
    }

    private void build() {
        setTitle(isGlobal() ? getString(R.string.global_bindings) : profile.name);
        root.removeAllViews();
        if (!isGlobal()) {
            boolean active = config.active(profile.kind) == profile;
            root.addView(Ui.text(this, getString(active ? R.string.profile_is_active : R.string.profile_not_active)));
            if (!active) root.addView(Ui.button(this, getString(R.string.make_active), () -> {
                InputController.get(this).engine.releaseAll();
                config.setActive(profile);
            }));
            root.addView(Ui.button(this, getString(R.string.rename), () -> Ui.ask(this, R.string.profile_name, profile.name, 0, n -> {
                if (!n.trim().isEmpty()) {
                    profile.name = n.trim();
                    config.save();
                }
            })));
            root.addView(Ui.button(this, getString(R.string.copy_profile), () ->
                    Ui.ask(this, R.string.profile_name, getString(R.string.copy_of, profile.name), 0, n -> {
                        if (!n.trim().isEmpty()) {
                            Profile copy = config.copy(profile, n.trim());
                            startActivity(getIntent().putExtra(EXTRA_ID, copy.id));
                            finish();
                        }
                    })));
            root.addView(Ui.button(this, getString(R.string.delete_profile), this::confirmDelete));
        }

        if (profile.kind == Profile.Kind.KEYBOARD && !isGlobal()) {
            root.addView(Ui.heading(this, getString(R.string.profile_options)));
            MaterialSwitch alt = new MaterialSwitch(this);
            alt.setText(R.string.alt_layer_option);
            alt.setChecked(profile.altLayer);
            alt.setOnCheckedChangeListener((CompoundButton b, boolean on) -> {
                profile.altLayer = on;
                config.save();
            });
            root.addView(alt);
            root.addView(Ui.text(this, getString(R.string.alt_layer_hint)));
            root.addView(Ui.text(this, getString(R.string.hold_letter)));
            RadioGroup hold = new RadioGroup(this);
            int[] labels = {R.string.hold_letter_none, R.string.hold_letter_capital, R.string.hold_letter_alt};
            Profile.HoldLetter[] values = Profile.HoldLetter.values();
            for (int i = 0; i < values.length; i++) {
                RadioButton r = new RadioButton(this);
                r.setId(1000 + i);
                r.setText(labels[i]);
                hold.addView(r);
            }
            hold.check(1000 + profile.holdLetter.ordinal());
            hold.setOnCheckedChangeListener((g, id) -> {
                profile.holdLetter = values[id - 1000];
                config.save();
            });
            root.addView(hold);
        }

        root.addView(Ui.heading(this, getString(R.string.bindings)));
        root.addView(Ui.button(this, getString(R.string.add_binding), this::addBinding));
        if (profile.bindings.isEmpty()) root.addView(Ui.text(this, getString(R.string.no_bindings)));
        for (Binding b : new ArrayList<>(profile.bindings)) {
            String label = getString(R.string.binding_row, b.describeTrigger(this), b.action.describe(this, config));
            root.addView(Ui.button(this, label, () -> bindingMenu(b)));
        }
    }

    private void confirmDelete() {
        if (config.profiles(profile.kind).size() <= 1) {
            new MaterialAlertDialogBuilder(this).setMessage(R.string.last_profile).setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setMessage(getString(R.string.delete_profile_confirm, profile.name))
                .setPositiveButton(R.string.remove, (d, w) -> config.delete(profile))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void bindingMenu(Binding b) {
        String[] items = {getString(R.string.change_action), getString(R.string.remove)};
        Ui.choose(this, b.describeTrigger(this), items, which -> {
            if (which == 0) {
                chooseAction(b.isGesture(), a -> {
                    profile.put(b.isGesture() ? new Binding(b.gesture, a) : new Binding(b.key, b.kind, b.with, a));
                    config.save();
                });
            } else {
                profile.bindings.remove(b);
                config.save();
            }
        });
    }

    private void addBinding() {
        if (profile.kind == Profile.Kind.GESTURE) {
            chooseGesture(g -> chooseAction(true, a -> {
                profile.put(new Binding(g, a));
                config.save();
            }));
            return;
        }
        recordKey((key, with) -> {
            String[] kinds = {getString(R.string.kind_press), getString(R.string.kind_hold), getString(R.string.kind_double)};
            Ui.choose(this, keyName(key, with), kinds, k -> {
                Binding.Kind kind = Binding.Kind.values()[k];
                chooseAction(false, a -> {
                    profile.put(new Binding(key, kind, with, a));
                    config.save();
                });
            });
        });
    }

    interface KeyResult {
        void onKey(int key, int[] with);
    }

    /** Waits for a key, through LinDeck Keyboard when it runs (so Meta, Alt+Tab and Back arrive too). */
    private void recordKey(KeyResult result) {
        recordDialog = new MaterialAlertDialogBuilder(this)
                .setMessage(R.string.press_binding_key)
                .setNegativeButton(R.string.cancel, null)
                .setOnDismissListener(d -> {
                    KeyForwardService.captureListener = null;
                    recordDialog = null;
                })
                .show();
        KeyForwardService.captureListener = (code, held) -> {
            if (recordDialog != null) recordDialog.dismiss();
            result.onKey(code, held);
        };
        recordDialog.setOnKeyListener((d, keyCode, event) -> {
            if (KeyForwardService.isRunning()) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                int code = KeyCodes.evdev(event);
                if (code != 0 && !KeyCodes.isModifier(code)) {
                    List<Integer> with = new ArrayList<>();
                    if (event.isCtrlPressed()) with.add(KeyCodes.LEFTCTRL);
                    if (event.isShiftPressed()) with.add(KeyCodes.LEFTSHIFT);
                    if (event.isAltPressed()) with.add(KeyCodes.LEFTALT);
                    if (event.isMetaPressed()) with.add(KeyCodes.LEFTMETA);
                    int[] w = new int[with.size()];
                    for (int i = 0; i < w.length; i++) w[i] = with.get(i);
                    recordDialog.dismiss();
                    result.onKey(code, w);
                    return true;
                }
            }
            return false;
        });
    }

    private void chooseGesture(Consumer<String> done) {
        List<Gestures.Group> groups = Gestures.INSTANCE.getCatalog();
        String[] titles = new String[groups.size()];
        for (int i = 0; i < titles.length; i++) titles[i] = groups.get(i).getTitle();
        Ui.choose(this, getString(R.string.choose_gesture), titles, gi -> {
            List<String> ids = groups.get(gi).getGestures();
            String[] names = new String[ids.size()];
            for (int i = 0; i < names.length; i++) {
                Binding existing = profile.gesture(ids.get(i));
                names[i] = existing == null ? Gestures.INSTANCE.label(ids.get(i))
                        : getString(R.string.binding_row, Gestures.INSTANCE.label(ids.get(i)), existing.action.describe(this, config));
            }
            Ui.choose(this, titles[gi], names, i -> done.accept(ids.get(i)));
        });
    }

    private void chooseAction(boolean gesture, Consumer<Action> done) {
        Action.Type[] types = Action.Type.values();
        List<Action.Type> offered = new ArrayList<>();
        for (Action.Type t : types) {
            if (gesture && (t == Action.Type.GESTURE_PAD)) continue;
            offered.add(t);
        }
        String[] names = new String[offered.size()];
        for (int i = 0; i < names.length; i++) names[i] = getString(Action.label(offered.get(i)));
        Ui.choose(this, getString(R.string.choose_action), names, i -> {
            Action.Type t = offered.get(i);
            switch (t) {
                case KEYS:
                    chooseKeys(gesture, done);
                    break;
                case TEXT:
                    Ui.ask(this, R.string.action_text, "", 0, text -> {
                        if (!text.isEmpty()) done.accept(Action.text(text));
                    });
                    break;
                case LATCH: {
                    String[] mods = new String[MODIFIERS.length];
                    for (int m = 0; m < mods.length; m++) mods[m] = KeyCodes.name(MODIFIERS[m]);
                    Ui.choose(this, getString(R.string.action_latch), mods, m -> done.accept(Action.latch(MODIFIERS[m])));
                    break;
                }
                case PROFILE: {
                    Profile.Kind kind = gesture ? Profile.Kind.GESTURE : Profile.Kind.KEYBOARD;
                    List<Profile> list = config.profiles(kind);
                    String[] pn = new String[list.size()];
                    for (int p = 0; p < pn.length; p++) pn[p] = list.get(p).name;
                    Ui.choose(this, getString(R.string.action_profile), pn, p -> done.accept(Action.profile(list.get(p).id)));
                    break;
                }
                default:
                    done.accept(Action.of(t));
            }
        });
    }

    /** A key from the list, then modifiers, then how it is held. */
    private void chooseKeys(boolean gesture, Consumer<Action> done) {
        List<Integer> codes = new ArrayList<>();
        for (int c : KeyCodes.COMMON_TARGETS) if (c != 0) codes.add(c);
        for (int c : KeyCodes.allCodes()) if (!codes.contains(c)) codes.add(c);
        String[] names = new String[codes.size()];
        for (int i = 0; i < names.length; i++) names[i] = KeyCodes.name(codes.get(i));
        Ui.choose(this, getString(R.string.choose_key), names, ki -> {
            int key = codes.get(ki);
            boolean[] checked = new boolean[MODIFIERS.length];
            String[] mods = new String[MODIFIERS.length];
            for (int m = 0; m < mods.length; m++) mods[m] = KeyCodes.name(MODIFIERS[m]);
            new MaterialAlertDialogBuilder(this)
                    .setTitle(getString(R.string.choose_modifiers, KeyCodes.name(key)))
                    .setMultiChoiceItems(mods, checked, (d, w, on) -> checked[w] = on)
                    .setPositiveButton(android.R.string.ok, (d, w) -> {
                        List<Integer> seq = new ArrayList<>();
                        for (int m = 0; m < MODIFIERS.length; m++) if (checked[m] && MODIFIERS[m] != key) seq.add(MODIFIERS[m]);
                        seq.add(key);
                        int[] keys = new int[seq.size()];
                        for (int k = 0; k < keys.length; k++) keys[k] = seq.get(k);
                        String[] holds = {getString(R.string.hold_while_held), getString(R.string.hold_tap), getString(R.string.hold_toggle)};
                        Ui.choose(this, getString(R.string.choose_hold), holds, h -> {
                            Action.Hold hold = h == 0 ? Action.Hold.WHILE_HELD : h == 1 ? Action.Hold.TAP : Action.Hold.TOGGLE;
                            if (gesture && hold == Action.Hold.WHILE_HELD) hold = Action.Hold.TAP;
                            done.accept(Action.keys(hold, keys));
                        });
                    })
                    .setNegativeButton(R.string.cancel, null)
                    .show();
        });
    }

    private static String keyName(int key, int[] with) {
        StringBuilder sb = new StringBuilder();
        for (int w : with) sb.append(KeyCodes.name(w)).append('+');
        return sb.append(KeyCodes.name(key)).toString();
    }
}
