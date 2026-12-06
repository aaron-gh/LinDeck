package io.github.aaron_gh.lindeck;

import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** Keyboard mode, timings, and the keyboard, gesture and global profiles. */
public class InputProfilesActivity extends AppCompatActivity implements InputConfig.Listener {
    private InputConfig config;
    private LinearLayout root;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(R.string.input_profiles);
        config = InputController.get(this).config;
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
        super.onPause();
    }

    @Override
    public void onInputConfigChanged() {
        runOnUiThread(this::build);
    }

    private void build() {
        root.removeAllViews();
        root.addView(Ui.heading(this, getString(R.string.keyboard_mode)));
        RadioGroup mode = new RadioGroup(this);
        RadioButton direct = new RadioButton(this);
        direct.setId(android.view.View.generateViewId());
        direct.setText(R.string.mode_direct);
        RadioButton profiles = new RadioButton(this);
        profiles.setId(android.view.View.generateViewId());
        profiles.setText(R.string.mode_profiles);
        mode.addView(direct);
        mode.addView(profiles);
        mode.check(config.direct ? direct.getId() : profiles.getId());
        mode.setOnCheckedChangeListener((g, id) -> {
            boolean d = id == direct.getId();
            if (d != config.direct) {
                InputController.get(this).engine.releaseAll();
                config.direct = d;
                config.save();
            }
        });
        root.addView(mode);
        root.addView(Ui.text(this, getString(R.string.mode_hint)));

        root.addView(Ui.heading(this, getString(R.string.keyboard_profiles)));
        for (Profile p : config.profiles(Profile.Kind.KEYBOARD)) root.addView(profileButton(p));
        root.addView(Ui.button(this, getString(R.string.add_keyboard_profile), () -> add(Profile.Kind.KEYBOARD)));

        root.addView(Ui.heading(this, getString(R.string.gesture_profiles)));
        for (Profile p : config.profiles(Profile.Kind.GESTURE)) root.addView(profileButton(p));
        root.addView(Ui.button(this, getString(R.string.add_gesture_profile), () -> add(Profile.Kind.GESTURE)));
        root.addView(Ui.button(this, getString(R.string.open_gesture_pad),
                () -> startActivity(new Intent(this, GesturePadActivity.class))));

        root.addView(Ui.heading(this, getString(R.string.global_bindings)));
        root.addView(Ui.text(this, getString(R.string.global_hint)));
        root.addView(Ui.button(this, getString(R.string.edit_global_bindings), () -> edit(config.global)));

        root.addView(Ui.heading(this, getString(R.string.timing)));
        root.addView(Ui.button(this, getString(R.string.hold_time_value, config.holdMs), () ->
                Ui.ask(this, R.string.hold_time, String.valueOf(config.holdMs), InputType.TYPE_CLASS_NUMBER, v -> {
                    config.holdMs = clamp(v, 150, 2000, config.holdMs);
                    config.save();
                })));
        root.addView(Ui.button(this, getString(R.string.double_time_value, config.doubleMs), () ->
                Ui.ask(this, R.string.double_time, String.valueOf(config.doubleMs), InputType.TYPE_CLASS_NUMBER, v -> {
                    config.doubleMs = clamp(v, 100, 1000, config.doubleMs);
                    config.save();
                })));

        root.addView(Ui.heading(this, getString(R.string.key_remapping)));
        root.addView(Ui.text(this, getString(R.string.remap_hint)));
        root.addView(Ui.button(this, getString(R.string.key_remapping), () -> startActivity(new Intent(this, RemapActivity.class))));

        root.addView(Ui.button(this, getString(R.string.restore_profiles), () -> new MaterialAlertDialogBuilder(this)
                .setMessage(R.string.restore_profiles_confirm)
                .setPositiveButton(R.string.restore, (d, w) -> {
                    InputController.get(this).engine.releaseAll();
                    config.defaults();
                })
                .setNegativeButton(R.string.cancel, null)
                .show()));
    }

    private android.widget.Button profileButton(Profile p) {
        boolean active = config.active(p.kind) == p;
        String label = active ? getString(R.string.profile_active, p.name) : p.name;
        return Ui.button(this, label, () -> edit(p));
    }

    private void add(Profile.Kind kind) {
        Ui.ask(this, R.string.profile_name, "", 0, name -> {
            String n = name.trim();
            if (n.isEmpty()) return;
            edit(config.add(n, kind));
        });
    }

    private void edit(Profile p) {
        startActivity(new Intent(this, ProfileEditActivity.class).putExtra(ProfileEditActivity.EXTRA_ID, p.id));
    }

    private static int clamp(String v, int min, int max, int fallback) {
        try {
            return Math.max(min, Math.min(max, Integer.parseInt(v.trim())));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
