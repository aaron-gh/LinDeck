package io.github.aaron_gh.lindeck;

import android.Manifest;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.StatFs;
import android.provider.Settings.Secure;
import android.text.format.Formatter;
import android.view.InputDevice;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

/**
 * First-start guide: what LinDeck is, what it needs, and the first setup, one page at a time.
 * Opened at the first start of the app and from the App tab.
 */
public class WelcomeActivity extends AppCompatActivity implements SessionService.StateListener, Jobs.Listener {
    static final String PREF_DONE = "welcome_done";
    private static final int PAGES = 10;
    private static final int INSTALL_PAGE = 8;

    private int page;
    private LinearLayout content;
    private TextView title;
    private TextView position;
    private Button back;
    private Button next;
    private Paths paths;
    private SharedPreferences prefs;
    /** The install page's buttons, which show their task while it runs. */
    private Button installButton;
    private Button buildButton;
    private Button imageButton;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        paths = new Paths(this);
        prefs = Settings.prefs(this);
        // Opens automatically once; Welcome Guide in the App tab opens it again.
        prefs.edit().putBoolean(PREF_DONE, true).apply();
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        int pad = Ui.dp(this, 16);
        root.setPadding(pad, pad, pad, pad);
        title = new TextView(this);
        title.setAccessibilityHeading(true);
        title.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_HeadlineSmall);
        position = new TextView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        LinearLayout buttons = new LinearLayout(this);
        back = button(R.string.welcome_back, () -> show(page - 1));
        Button skip = button(R.string.welcome_skip, this::done);
        next = button(R.string.welcome_next, () -> {
            if (page == PAGES - 1) done();
            else show(page + 1);
        });
        buttons.addView(back, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        buttons.addView(skip, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        buttons.addView(next, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        root.addView(title);
        root.addView(position);
        root.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        root.addView(buttons);
        setContentView(root);
        show(savedInstanceState == null ? 0 : savedInstanceState.getInt("page", 0));
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("page", page);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Settings changed in other screens (accessibility, battery) show their new state.
        show(page);
        SessionService.addListener(this);
        Jobs.addListener(this);
    }

    @Override
    protected void onPause() {
        KeyForwardService.captureListener = null;
        SessionService.removeListener(this);
        Jobs.removeListener(this);
        super.onPause();
    }

    private void done() {
        finish();
    }

    private void show(int p) {
        boolean moved = p != page;
        page = Math.max(0, Math.min(PAGES - 1, p));
        content.removeAllViews();
        installButton = null;
        buildButton = null;
        back.setEnabled(page > 0);
        next.setText(page == PAGES - 1 ? R.string.welcome_finish : R.string.welcome_next);
        position.setText(getString(R.string.welcome_page, page + 1, PAGES));
        switch (page) {
            case 0: page(R.string.welcome_1_title, R.string.welcome_1_text); break;
            case 1: needs(); break;
            case 2: permissions(); break;
            case 3: childProcesses(); break;
            case 4: keyboardService(); break;
            case 5: captureShortcut(); break;
            case 6: session(); break;
            case 7: keyboardMode(); break;
            case INSTALL_PAGE: install(); break;
            default: finishPage(); break;
        }
        content.setAccessibilityPaneTitle(title.getText());
        if (moved) {
            title.post(() -> title.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null));
        }
    }

    private void page(int titleRes, int textRes) {
        title.setText(titleRes);
        text(getString(textRes));
    }

    private TextView text(CharSequence s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge);
        t.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
        content.addView(t);
        return t;
    }

    private Button button(int label, Runnable r) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(v -> r.run());
        return b;
    }

    private Button action(int label, Runnable r) {
        Button b = button(label, r);
        content.addView(b);
        return b;
    }

    private Button action(CharSequence label, Runnable r) {
        Button b = button(R.string.welcome_next, r);
        b.setText(label);
        content.addView(b);
        return b;
    }

    private void needs() {
        page(R.string.welcome_2_title, R.string.welcome_2_text);
        StatFs fs = new StatFs(getFilesDir().getAbsolutePath());
        text(getString(R.string.welcome_storage, Formatter.formatShortFileSize(this, fs.getAvailableBytes())));
    }

    private void permissions() {
        page(R.string.welcome_3_title, R.string.welcome_3_text);
        boolean notify = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        text(getString(notify ? R.string.welcome_notifications_on : R.string.welcome_notifications_off));
        if (!notify) action(R.string.welcome_allow_notifications,
                () -> requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1));
        boolean exempt = getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());
        text(getString(exempt ? R.string.welcome_battery_on : R.string.welcome_battery_off));
        if (!exempt) action(R.string.battery, () -> startActivity(new Intent(
                android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:" + getPackageName()))));
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        show(page);
    }

    private void childProcesses() {
        page(R.string.welcome_4_title, R.string.welcome_4_text);
        String value = null;
        try {
            value = android.provider.Settings.Global.getString(getContentResolver(),
                    "settings_enable_monitor_phantom_procs");
        } catch (RuntimeException ignored) {
            // Not readable for this app on some versions.
        }
        // Android 12L and later have the flag, which is on until set.
        if (value == null && android.os.Build.VERSION.SDK_INT >= 32) value = "true";
        text(getString("false".equals(value) ? R.string.welcome_phantom_off
                : "true".equals(value) ? R.string.welcome_phantom_on : R.string.welcome_phantom_unknown));
        action(R.string.welcome_open_developer_options, () -> {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
            } catch (RuntimeException e) {
                startActivity(new Intent(android.provider.Settings.ACTION_DEVICE_INFO_SETTINGS));
            }
        });
        action(R.string.user_guide, () -> startActivity(new Intent(this, UserGuideActivity.class)
                .putExtra(UserGuideActivity.EXTRA_SECTION, "setup-child-processes")));
    }

    private void keyboardService() {
        page(R.string.welcome_5_title, R.string.welcome_5_text);
        String enabled = Secure.getString(getContentResolver(), Secure.ENABLED_ACCESSIBILITY_SERVICES);
        boolean on = enabled != null && enabled.contains(getPackageName() + "/");
        text(getString(on ? R.string.service_on : R.string.service_off));
        action(R.string.accessibility_settings,
                () -> startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        action(R.string.user_guide, () -> startActivity(new Intent(this, UserGuideActivity.class)
                .putExtra(UserGuideActivity.EXTRA_SECTION, "setup-sandfly")));
    }

    private void captureShortcut() {
        page(R.string.welcome_capture_title, R.string.welcome_capture_text);
        if (!KeyForwardService.isRunning()) text(getString(R.string.welcome_capture_service_off));
        InputConfig config = InputController.get(this).config;
        TextView status = text(captureShortcutStatus(config));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        action(R.string.record_capture_shortcut, () -> KeyRecorder.record(this, R.string.press_capture_shortcut,
                (key, with) -> {
                    config.setCaptureShortcut(key, with);
                    Log.line("Keyboard capture shortcut: " + KeyRecorder.name(key, with));
                    status.setText(captureShortcutStatus(config));
                }));
        action(R.string.default_capture_shortcut, () -> {
            config.resetCaptureShortcut();
            status.setText(captureShortcutStatus(config));
        });
    }

    private String captureShortcutStatus(InputConfig config) {
        String names = KeyRecorder.captureShortcuts(this, config);
        return names.isEmpty() ? getString(R.string.capture_shortcut_none)
                : getString(R.string.capture_shortcut_status, names);
    }

    private void session() {
        page(R.string.welcome_6_title, R.string.welcome_6_text);
        content.addView(Ui.heading(this, getString(R.string.session_type)));
        RadioGroup type = new RadioGroup(this);
        RadioButton desktop = radio(type, R.string.session_desktop);
        RadioButton console = radio(type, R.string.session_console);
        type.check(Settings.console(this) ? console.getId() : desktop.getId());
        type.setOnCheckedChangeListener((g, id) -> Settings.setForAll(this, "session_type",
                id == console.getId() ? "console" : "desktop"));
        content.addView(type);

        content.addView(Ui.heading(this, getString(R.string.desktop)));
        RadioGroup desktops = new RadioGroup(this);
        String[] names = getResources().getStringArray(R.array.desktop_names);
        for (int i = 0; i < Settings.DESKTOPS.length; i++) {
            RadioButton b = radio(desktops, 0);
            b.setText(names[i]);
            b.setTag(Settings.DESKTOPS[i]);
            if (Settings.DESKTOPS[i].equals(Settings.desktop(this))) desktops.check(b.getId());
        }
        desktops.setOnCheckedChangeListener((g, id) ->
                Settings.setForAll(this, "desktop", (String) g.findViewById(id).getTag()));
        content.addView(desktops);

        content.addView(Ui.heading(this, getString(R.string.screen_reader)));
        RadioGroup reader = new RadioGroup(this);
        RadioButton linda = radio(reader, R.string.sr_linda);
        RadioButton orca = radio(reader, R.string.sr_orca);
        RadioButton cthulhu = radio(reader, R.string.sr_cthulhu);
        RadioButton none = radio(reader, R.string.sr_none);
        String current = Settings.screenReader(this);
        reader.check("orca".equals(current) ? orca.getId() : "cthulhu".equals(current) ? cthulhu.getId()
                : "none".equals(current) ? none.getId() : linda.getId());
        reader.setOnCheckedChangeListener((g, id) -> Settings.setForAll(this, "screen_reader",
                id == orca.getId() ? "orca" : id == cthulhu.getId() ? "cthulhu" : id == none.getId() ? "none" : "linda"));
        content.addView(reader);
    }

    private RadioButton radio(RadioGroup group, int label) {
        RadioButton b = new RadioButton(this);
        b.setId(View.generateViewId());
        if (label != 0) b.setText(label);
        group.addView(b);
        return b;
    }

    /** Whether the phone has a built-in alphabetic keyboard, such as the Zinwa Q25's. */
    private static boolean hasBuiltInKeyboard() {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d != null && !d.isVirtual() && !d.isExternal()
                    && d.getKeyboardType() == InputDevice.KEYBOARD_TYPE_ALPHABETIC) {
                return true;
            }
        }
        return false;
    }

    private void keyboardMode() {
        page(R.string.welcome_7_title, R.string.welcome_7_text);
        InputConfig config = InputController.get(this).config;
        if (hasBuiltInKeyboard() && !prefs.getBoolean("welcome_keyboard_set", false)) {
            config.direct = false;
            config.activeKeyboard = StockProfiles.KEYBOARD_PHONE;
            config.save();
            prefs.edit().putBoolean("welcome_keyboard_set", true).apply();
        }
        if (hasBuiltInKeyboard()) text(getString(R.string.welcome_7_builtin));
        RadioGroup mode = new RadioGroup(this);
        RadioButton direct = radio(mode, R.string.mode_direct);
        RadioButton profile = radio(mode, R.string.mode_profiles);
        mode.check(config.direct ? direct.getId() : profile.getId());
        mode.setOnCheckedChangeListener((g, id) -> {
            config.direct = id == direct.getId();
            config.save();
        });
        content.addView(mode);
        action(R.string.input_profiles, () -> startActivity(new Intent(this, InputProfilesActivity.class)));
    }

    private void install() {
        page(R.string.welcome_8_title, R.string.welcome_8_text);
        // LinDeck's Arch Linux ARM image, while it isn't installed.
        imageButton = null;
        if (!new Paths(this, ArchImage.INSTALLATION).rootfsInstalled()) {
            content.addView(Ui.heading(this, getString(R.string.image_heading)));
            text(getString(R.string.image_text));
            imageButton = action(R.string.install_image, () -> SessionService.request(this, SessionService.ACTION_INSTALL_IMAGE));
            content.addView(Ui.heading(this, getString(R.string.other_installations)));
        }
        // The installation: a distribution and a mode.
        Installation chosen = Settings.distribution(this);
        boolean idle = SessionService.state() == SessionService.State.IDLE;
        RadioGroup distributions = new RadioGroup(this);
        for (Distribution d : Distribution.values()) {
            RadioButton b = new RadioButton(this);
            b.setId(View.generateViewId());
            b.setText(d.label);
            b.setTag(d);
            b.setEnabled(idle);
            distributions.addView(b);
            // The image isn't one of these: with it chosen none is checked, so that Arch Linux ARM can be.
            if (d == chosen.distribution && !chosen.isImage()) distributions.check(b.getId());
        }
        content.addView(distributions);
        text(getString(R.string.welcome_mode));
        RadioGroup modes = new RadioGroup(this);
        for (SandboxMode m : SandboxMode.values()) {
            RadioButton b = new RadioButton(this);
            b.setId(View.generateViewId());
            b.setText(getString(m == SandboxMode.PROOT ? R.string.mode_proot
                    : m == SandboxMode.HYBRID ? R.string.mode_hybrid : R.string.mode_gvisor));
            b.setTag(m);
            b.setEnabled(idle && chosen.distribution.supports(m));
            modes.addView(b);
            if (m == chosen.mode) modes.check(b.getId());
        }
        content.addView(modes);
        RadioGroup.OnCheckedChangeListener choose = (g, id) -> {
            if (distributions.getCheckedRadioButtonId() == -1) return;
            Distribution d = (Distribution) distributions.findViewById(distributions.getCheckedRadioButtonId()).getTag();
            SandboxMode m = (SandboxMode) modes.findViewById(modes.getCheckedRadioButtonId()).getTag();
            Installation i = Installation.of(d, m);
            if (i == Settings.distribution(this)) return;
            Settings.setDistribution(this, i);
            paths = new Paths(this);
            show(page);
        };
        distributions.setOnCheckedChangeListener(choose);
        modes.setOnCheckedChangeListener(choose);
        String label = paths.distribution.label;
        if (paths.desktopInstalled()) {
            text(getString(R.string.welcome_distribution_installed, label));
        } else if (!paths.distribution.distribution.managed() && paths.rootfsInstalled()) {
            text(getString(R.string.job_install_base_done, label));
        } else if (!paths.distribution.isImage()) {
            installButton = action(paths.distribution.installLabel(this), () ->
                    SessionService.request(this, SessionService.installIntent(this, paths.distribution)));
        }
        if (paths.lindaInstalled()) {
            text(getString(R.string.welcome_linda_built));
        } else if (!Settings.console(this) && "linda".equals(Settings.screenReader(this))) {
            buildButton = paths.distribution.distribution.prebuiltLinda()
                    ? action(R.string.install_linda, () -> SessionService.request(this, SessionService.ACTION_INSTALL_LINDA))
                    : action(R.string.build_linda, () -> SessionService.request(this, SessionService.ACTION_BUILD_LINDA));
        }
        content.addView(new JobsView(this));
        updateInstallButtons();
    }

    private void updateInstallButtons() {
        boolean idle = SessionService.state() == SessionService.State.IDLE;
        if (imageButton != null) {
            Jobs.button(imageButton, SessionService.INSTALL_IMAGE_JOB, getString(R.string.install_image), idle);
        }
        if (installButton != null) {
            Jobs.button(installButton, SessionService.installJobKey(paths.distribution),
                    paths.distribution.installLabel(this), idle);
        }
        if (buildButton != null) {
            boolean prebuilt = paths.distribution.distribution.prebuiltLinda();
            Jobs.button(buildButton, prebuilt ? "install-linda" : "build-linda",
                    getString(prebuilt ? R.string.install_linda : R.string.build_linda), idle && paths.desktopInstalled());
        }
    }

    @Override
    public void onJobsChanged() {
        updateInstallButtons();
    }

    @Override
    public void onState(SessionService.State state, String detail) {
        runOnUiThread(() -> {
            // After a task: the page shows what is installed now.
            if (page == INSTALL_PAGE && state == SessionService.State.IDLE && imageButton != null
                    && Jobs.active(SessionService.INSTALL_IMAGE_JOB) == null && new Paths(this, ArchImage.INSTALLATION).rootfsInstalled()) {
                // The image is installed and chosen for sessions.
                paths = new Paths(this);
                show(page);
            } else if (page == INSTALL_PAGE && state == SessionService.State.IDLE && Jobs.active(SessionService.installJobKey(paths.distribution)) == null
                    && Jobs.active("build-linda") == null && Jobs.active("install-linda") == null && (installButton != null && paths.desktopInstalled()
                    || buildButton != null && paths.lindaInstalled())) {
                show(page);
            } else {
                updateInstallButtons();
            }
        });
    }

    private void finishPage() {
        page(R.string.welcome_9_title, R.string.welcome_9_text);
        action(R.string.user_guide, () -> startActivity(new Intent(this, UserGuideActivity.class)));
    }
}
