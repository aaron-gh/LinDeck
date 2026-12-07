package io.github.aaron_gh.lindeck;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.DocumentsContract;
import android.provider.Settings.Secure;
import android.text.TextUtils;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.textfield.TextInputEditText;

public class MainActivity extends AppCompatActivity implements SessionService.StateListener, Log.Listener,
        Jobs.Listener {
    private static final int[] TABS = {R.string.tab_session, R.string.tab_settings, R.string.tab_input,
            R.string.tab_linux, R.string.tab_app, R.string.tab_log};
    private static final int[] PAGES = {R.id.page_session, R.id.page_settings, R.id.page_input,
            R.id.page_linux, R.id.page_app, R.id.page_log};
    private static final int LOG_TAB = 5;

    private TextView status;
    private TextView serviceState;
    private LogList log;
    private TabLayout tabs;
    private Button session;
    private Button restart;
    private Button install;
    private Button setup;
    private Button buildLinda;
    private Button runCommand;
    private Button cleanLinda;
    private Button removeDesktop;
    private Button removeDistribution;
    private Button checkUpdates;
    private MaterialSwitch capture;
    private MaterialSwitch captureOtherApps;
    private TextInputEditText command;
    private Paths paths;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        paths = new Paths(this);
        Log.open(paths.logs);

        status = findViewById(R.id.status);
        serviceState = findViewById(R.id.service_state);
        log = new LogList(findViewById(R.id.log));
        tabs = findViewById(R.id.tabs);
        for (int label : TABS) tabs.addTab(tabs.newTab().setText(label));
        int tab = savedInstanceState == null ? 0 : savedInstanceState.getInt("tab", 0);
        tabs.selectTab(tabs.getTabAt(tab));
        showPage(tab);
        tabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override
            public void onTabSelected(TabLayout.Tab t) {
                showPage(t.getPosition());
            }

            @Override
            public void onTabUnselected(TabLayout.Tab t) {
            }

            @Override
            public void onTabReselected(TabLayout.Tab t) {
            }
        });
        session = findViewById(R.id.session);
        restart = findViewById(R.id.restart);
        restart.setOnClickListener(v -> SessionService.request(this, SessionService.ACTION_RESTART));
        findViewById(R.id.user_guide).setOnClickListener(v -> startActivity(new Intent(this, UserGuideActivity.class)));
        findViewById(R.id.welcome).setOnClickListener(v -> startActivity(new Intent(this, WelcomeActivity.class)));
        ((TextView) findViewById(R.id.version)).setText(Updater.versionText(this));
        checkUpdates = findViewById(R.id.check_updates);
        checkUpdates.setOnClickListener(v -> Updater.checkManually(this));
        MaterialSwitch updateAuto = findViewById(R.id.update_auto);
        updateAuto.setChecked(Updater.autoCheck(this));
        updateAuto.setOnCheckedChangeListener((b, on) ->
                Settings.prefs(this).edit().putBoolean(Updater.PREF_AUTO_CHECK, on).apply());
        MaterialSwitch updateDev = findViewById(R.id.update_dev);
        updateDev.setChecked(Updater.devBuilds(this));
        updateDev.setOnCheckedChangeListener((b, on) ->
                Settings.prefs(this).edit().putBoolean(Updater.PREF_DEV_BUILDS, on).apply());
        removeDistribution = findViewById(R.id.remove_distribution);
        removeDistribution.setOnClickListener(v -> chooseDistributionToRemove());
        removeDesktop = findViewById(R.id.remove_desktop);
        removeDesktop.setOnClickListener(v -> chooseDesktopToRemove());
        cleanLinda = findViewById(R.id.clean_linda);
        cleanLinda.setOnClickListener(v -> new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setMessage(R.string.clean_linda_build_confirm)
                .setPositiveButton(R.string.remove, (d, w) -> SessionService.request(this, SessionService.ACTION_CLEAN_LINDA_BUILD))
                .setNegativeButton(R.string.cancel, null)
                .show());
        findViewById(R.id.desktop_view).setOnClickListener(v -> startActivity(new Intent(this, DesktopViewActivity.class)));
        install = findViewById(R.id.install);
        setup = findViewById(R.id.setup);
        buildLinda = findViewById(R.id.build_linda);
        runCommand = findViewById(R.id.run_command);
        capture = findViewById(R.id.capture);
        captureOtherApps = findViewById(R.id.capture_other_apps);
        command = findViewById(R.id.command);

        session.setOnClickListener(v -> {
            if (SessionService.state() == SessionService.State.IDLE) SessionService.request(this, SessionService.ACTION_START);
            else SessionService.send(this, SessionService.ACTION_STOP);
        });
        install.setOnClickListener(v -> SessionService.request(this, SessionService.ACTION_INSTALL));
        setup.setOnClickListener(v -> SessionService.request(this, SessionService.ACTION_SETUP));
        buildLinda.setOnClickListener(v -> SessionService.request(this, SessionService.ACTION_BUILD_LINDA));
        runCommand.setOnClickListener(v -> runCommand());
        command.setOnEditorActionListener((v, id, e) -> {
            if (id == EditorInfo.IME_ACTION_GO) {
                runCommand();
                return true;
            }
            return false;
        });
        findViewById(R.id.profiles).setOnClickListener(v -> startActivity(new Intent(this, InputProfilesActivity.class)));
        findViewById(R.id.gesture_pad).setOnClickListener(v -> startActivity(new Intent(this, GesturePadActivity.class)));
        findViewById(R.id.type_text).setOnClickListener(v -> startActivity(new Intent(this, TypeTextActivity.class)));
        findViewById(R.id.terminal).setOnClickListener(v -> startActivity(new Intent(this, TerminalActivity.class)));
        findViewById(R.id.software).setOnClickListener(v -> startActivity(new Intent(this, SoftwareActivity.class)));
        findViewById(R.id.audio_input).setOnClickListener(v -> startActivity(new Intent(this, AudioInputActivity.class)));
        findViewById(R.id.accessibility).setOnClickListener(v ->
                startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        findViewById(R.id.battery).setOnClickListener(v -> requestBatteryExemption());
        findViewById(R.id.open_linux_files).setOnClickListener(v -> openLinuxFiles());
        findViewById(R.id.storage_access).setOnClickListener(v -> startActivity(new Intent(
                android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:" + getPackageName()))));
        MaterialSwitch clipboardSync = findViewById(R.id.clipboard_sync);
        clipboardSync.setChecked(ClipboardSync.enabled(this));
        clipboardSync.setOnCheckedChangeListener((b, on) -> {
            Settings.prefs(this).edit().putBoolean("clipboard_sync", on).apply();
            if (!on) ClipboardSync.stop();
            else if (SessionService.state() == SessionService.State.RUNNING && !Settings.console(this)) {
                ClipboardSync.start(this, paths.vncSocket);
            }
        });
        findViewById(R.id.copy_log).setOnClickListener(v -> {
            getSystemService(ClipboardManager.class).setPrimaryClip(
                    ClipData.newPlainText("LinDeck log", TextUtils.join("\n", Log.snapshot())));
            Toast.makeText(this, R.string.log_copied, Toast.LENGTH_SHORT).show();
        });

        capture.setChecked(Settings.captureEnabled(this));
        capture.setOnCheckedChangeListener((b, on) -> {
            Settings.setCaptureEnabled(this, on);
            KeyForwardService.onCaptureChanged(on);
            InputController.get(this).engine.releaseAll();
        });
        captureOtherApps.setChecked(Settings.captureInOtherApps(this));
        captureOtherApps.setOnCheckedChangeListener((b, on) -> Settings.setCaptureInOtherApps(this, on));

        SharedPreferences prefs = Settings.prefs(this);
        RadioGroup type = findViewById(R.id.session_type);
        type.check(Settings.console(this) ? R.id.session_console : R.id.session_desktop);
        type.setOnCheckedChangeListener((g, id) -> prefs.edit().putString("session_type",
                id == R.id.session_console ? "console" : "desktop").apply());
        RadioGroup desktops = findViewById(R.id.desktop);
        String[] desktopNames = getResources().getStringArray(R.array.desktop_names);
        String current = Settings.desktop(this);
        for (int i = 0; i < Settings.DESKTOPS.length; i++) {
            android.widget.RadioButton b = new android.widget.RadioButton(this);
            b.setId(2000 + i);
            b.setText(desktopNames[i]);
            desktops.addView(b);
            if (Settings.DESKTOPS[i].equals(current)) desktops.check(b.getId());
        }
        desktops.setOnCheckedChangeListener((g, id) -> {
            if (id >= 2000) prefs.edit().putString("desktop", Settings.DESKTOPS[id - 2000]).apply();
        });
        RadioGroup distributions = findViewById(R.id.distribution);
        for (Distribution d : Distribution.values()) {
            android.widget.RadioButton b = new android.widget.RadioButton(this);
            b.setId(3000 + d.ordinal());
            b.setText(d.label);
            distributions.addView(b);
        }
        distributions.check(3000 + Settings.distribution(this).ordinal());
        distributions.setOnCheckedChangeListener((g, id) -> {
            if (id < 3000) return;
            Distribution d = Distribution.values()[id - 3000];
            if (d == Settings.distribution(this)) return;
            Settings.setDistribution(this, d);
            paths = new Paths(this);
            refreshChoices();
            onState(SessionService.state(), "");
        });
        RadioGroup sr = findViewById(R.id.screen_reader);
        String reader = Settings.screenReader(this);
        sr.check("orca".equals(reader) ? R.id.sr_orca : "none".equals(reader) ? R.id.sr_none : R.id.sr_linda);
        sr.setOnCheckedChangeListener((g, id) -> prefs.edit().putString("screen_reader",
                id == R.id.sr_orca ? "orca" : id == R.id.sr_none ? "none" : "linda").apply());
        bindText(findViewById(R.id.xkb_layout), "xkb_layout", Settings.xkbLayout(this));
        bindText(findViewById(R.id.geometry), "geometry", Settings.geometry(this));

        if (!prefs.getBoolean(WelcomeActivity.PREF_DONE, false) && savedInstanceState == null) {
            startActivity(new Intent(this, WelcomeActivity.class));
        } else if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("tab", tabs.getSelectedTabPosition());
    }

    private void showPage(int tab) {
        for (int i = 0; i < PAGES.length; i++) findViewById(PAGES[i]).setVisibility(i == tab ? View.VISIBLE : View.GONE);
        if (tab == LOG_TAB) log.scrollToEnd();
    }

    /** Shows the stored choices, which the welcome guide can change, and the chosen distribution's desktops. */
    private void refreshChoices() {
        Distribution distribution = Settings.distribution(this);
        if (paths.distribution != distribution) paths = new Paths(this);
        ((RadioGroup) findViewById(R.id.distribution)).check(3000 + distribution.ordinal());
        ((RadioGroup) findViewById(R.id.session_type)).check(Settings.console(this) ? R.id.session_console : R.id.session_desktop);
        RadioGroup desktops = findViewById(R.id.desktop);
        for (int i = 0; i < Settings.DESKTOPS.length; i++) {
            desktops.findViewById(2000 + i).setVisibility(distribution.hasDesktop(Settings.DESKTOPS[i]) ? android.view.View.VISIBLE
                    : android.view.View.GONE);
            if (Settings.DESKTOPS[i].equals(Settings.desktop(this))) desktops.check(2000 + i);
        }
        String reader = Settings.screenReader(this);
        ((RadioGroup) findViewById(R.id.screen_reader)).check("orca".equals(reader) ? R.id.sr_orca
                : "none".equals(reader) ? R.id.sr_none : R.id.sr_linda);
        updateControls();
    }

    private void bindText(TextInputEditText field, String key, String value) {
        field.setText(value);
        field.setOnFocusChangeListener((v, has) -> {
            if (!has) {
                String text = field.getText() == null ? "" : field.getText().toString().trim();
                // Empty restores the default.
                if (text.isEmpty()) Settings.prefs(this).edit().remove(key).apply();
                else Settings.prefs(this).edit().putString(key, text).apply();
            }
        });
    }

    /** Distributions with a folder in app storage, installed or partly installed. */
    private void chooseDistributionToRemove() {
        java.util.List<Distribution> present = new java.util.ArrayList<>();
        for (Distribution d : Distribution.values()) {
            if (new java.io.File(getFilesDir(), d.dir).exists()) present.add(d);
        }
        if (present.isEmpty()) {
            Toast.makeText(this, R.string.remove_distribution_none, Toast.LENGTH_SHORT).show();
            return;
        }
        String[] items = new String[present.size()];
        for (int i = 0; i < items.length; i++) items[i] = present.get(i).label;
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(R.string.remove_distribution)
                .setItems(items, (d, which) -> {
                    Distribution chosen = present.get(which);
                    new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                            .setMessage(getString(R.string.remove_distribution_confirm, chosen.label))
                            .setPositiveButton(R.string.remove, (d2, w) -> SessionService.request(this,
                                    new Intent(this, SessionService.class).setAction(SessionService.ACTION_REMOVE_DISTRIBUTION)
                                            .putExtra(SessionService.EXTRA_DISTRIBUTION, chosen.id)))
                            .setNegativeButton(R.string.cancel, null)
                            .show();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** Installed desktops other than the one chosen for sessions. */
    private void chooseDesktopToRemove() {
        String[] names = getResources().getStringArray(R.array.desktop_names);
        java.util.List<Integer> installed = new java.util.ArrayList<>();
        for (int i = 0; i < Settings.DESKTOPS.length; i++) {
            if (Settings.DESKTOPS[i].equals(Settings.desktop(this))) continue;
            if (new java.io.File(paths.rootfs, "usr/bin/" + Settings.DESKTOP_BINARIES[i]).exists()) installed.add(i);
        }
        if (installed.isEmpty()) {
            Toast.makeText(this, R.string.remove_desktop_none, Toast.LENGTH_SHORT).show();
            return;
        }
        String[] items = new String[installed.size()];
        for (int i = 0; i < items.length; i++) items[i] = names[installed.get(i)];
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(R.string.remove_desktop)
                .setItems(items, (d, which) -> {
                    int i = installed.get(which);
                    new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                            .setMessage(getString(R.string.remove_desktop_confirm, names[i]))
                            .setPositiveButton(R.string.remove, (d2, w) -> SessionService.request(this,
                                    new Intent(this, SessionService.class).setAction(SessionService.ACTION_REMOVE_DESKTOP)
                                            .putExtra(SessionService.EXTRA_DESKTOP, Settings.DESKTOPS[i])))
                            .setNegativeButton(R.string.cancel, null)
                            .show();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void runCommand() {
        String cmd = command.getText() == null ? "" : command.getText().toString().trim();
        if (cmd.isEmpty() || Jobs.active("command") != null) return;
        Log.line("# " + cmd);
        SessionService.request(this, new Intent(this, SessionService.class)
                .setAction(SessionService.ACTION_COMMAND).putExtra(SessionService.EXTRA_COMMAND, cmd));
    }

    /** The chosen distribution's home folder in Android's file manager (DocumentsUI). */
    private void openLinuxFiles() {
        String authority = LinuxFilesProvider.authority(this);
        String root = paths.distribution.id;
        Intent[] tries = {
                new Intent(Intent.ACTION_VIEW).setDataAndType(DocumentsContract.buildRootUri(authority, root),
                        DocumentsContract.Root.MIME_TYPE_ITEM),
                new Intent(Intent.ACTION_VIEW).setDataAndType(DocumentsContract.buildDocumentUri(authority, root + ":"),
                        DocumentsContract.Document.MIME_TYPE_DIR),
        };
        for (Intent i : tries) {
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            // Android's own file manager, rather than a chooser with other apps that take the type.
            for (android.content.pm.ResolveInfo r : getPackageManager().queryIntentActivities(i, 0)) {
                if (r.activityInfo.packageName.endsWith(".documentsui")) {
                    i.setClassName(r.activityInfo.packageName, r.activityInfo.name);
                    break;
                }
            }
            try {
                startActivity(i);
                return;
            } catch (android.content.ActivityNotFoundException ignored) {
            }
        }
        Toast.makeText(this, R.string.open_linux_files_failed, Toast.LENGTH_LONG).show();
    }

    private void requestBatteryExemption() {
        PowerManager pm = getSystemService(PowerManager.class);
        if (pm.isIgnoringBatteryOptimizations(getPackageName())) {
            startActivity(new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        } else {
            startActivity(new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        Log.addListener(this);
        log.refresh();
        Jobs.addListener(this);
        SessionService.addListener(this);
        capture.setChecked(Settings.captureEnabled(this));
        ((TextView) findViewById(R.id.capture_hint)).setText(getString(R.string.capture_hint,
                KeyRecorder.captureShortcuts(this, InputController.get(this).config)));
        refreshChoices();
        serviceState.setText(serviceEnabled() ? R.string.service_on : R.string.service_off);
        ((TextView) findViewById(R.id.storage_state)).setText(Proot.storageAccess() ? R.string.storage_on : R.string.storage_off);
        Updater.checkAutomatically(this);
    }

    @Override
    protected void onStop() {
        Log.removeListener(this);
        Jobs.removeListener(this);
        SessionService.removeListener(this);
        super.onStop();
    }

    private boolean serviceEnabled() {
        String enabled = Secure.getString(getContentResolver(), Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return enabled != null && enabled.contains(getPackageName() + "/");
    }

    @Override
    public void onState(SessionService.State state, String detail) {
        runOnUiThread(this::updateControls);
    }

    @Override
    public void onJobsChanged() {
        updateControls();
    }

    /**
     * The status line (the session's state; JobsView shows the tasks) and the buttons. A button
     * whose task runs shows the task and is disabled until it ends.
     */
    private void updateControls() {
        SessionService.State state = SessionService.state();
        boolean idle = state == SessionService.State.IDLE;
        boolean running = state == SessionService.State.RUNNING;
        boolean starting = Jobs.active("session") != null;
        String text;
        if (running) {
            text = getString(R.string.status_running);
        } else if (starting) {
            text = getString(R.string.status_starting);
        } else {
            String label = paths.distribution.label;
            text = getString(R.string.status_idle) + ". " + (paths.desktopInstalled() ? label + "."
                    : paths.rootfsInstalled() ? getString(R.string.status_desktop_not_installed, label)
                    : getString(R.string.status_not_installed, label));
        }
        if (!text.contentEquals(status.getText())) status.setText(text);
        session.setText(idle ? R.string.start_session : running ? R.string.stop_session : R.string.cancel_task);
        restart.setEnabled(running && !starting);
        RadioGroup distributions = findViewById(R.id.distribution);
        for (int i = 0; i < distributions.getChildCount(); i++) distributions.getChildAt(i).setEnabled(idle);
        boolean rootfs = paths.rootfsInstalled();
        Jobs.button(install, "install", getString(R.string.install, paths.distribution.label), idle);
        Jobs.button(setup, "setup", getString(R.string.run_setup), idle && rootfs);
        Jobs.button(buildLinda, "build-linda", getString(R.string.build_linda), idle && paths.desktopInstalled());
        Jobs.button(cleanLinda, "clean-linda", getString(R.string.clean_linda_build), rootfs);
        Jobs.button(removeDistribution, "remove-distribution", getString(R.string.remove_distribution), idle);
        Jobs.button(removeDesktop, "remove-desktop", getString(R.string.remove_desktop), rootfs);
        findViewById(R.id.open_linux_files).setEnabled(paths.desktopInstalled());
        Jobs.button(runCommand, "command", getString(R.string.run_command), !(state == SessionService.State.WORKING) && rootfs);
        Jobs.button(checkUpdates, "update-check", getString(R.string.check_for_updates), true);
    }

    @Override
    public void onLine(String line) {
        runOnUiThread(log::refresh);
    }
}
