package io.github.aaron_gh.lindeck;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.DocumentsContract;
import android.provider.Settings.Secure;
import android.text.TextUtils;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CompoundButton;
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
            R.string.tab_linux, R.string.tab_distributions, R.string.tab_app, R.string.tab_log};
    private static final int[] PAGES = {R.id.page_session, R.id.page_settings, R.id.page_input,
            R.id.page_linux, R.id.page_distributions, R.id.page_app, R.id.page_log};
    private static final int LOG_TAB = 6;

    private TextView status;
    private TextView serviceState;
    private LogList log;
    private TabLayout tabs;
    private Button session;
    private Button restart;
    private Button buildLinda;
    private Button installLinda;
    private Button runCommand;
    private Button cleanLinda;
    /** Install buttons in the Distributions tab. */
    private final java.util.Map<Installation, Button> installButtons = new java.util.LinkedHashMap<>();
    /** What the distribution lists were built for: the installed and present distributions. */
    private String distributionsBuilt = "";
    private Button importButton;
    private Button imageButton;
    /** Update System and Return to the Previous System for the image's installation (ArchImage). */
    private Button updateButton;
    private Button rollbackButton;
    /** The import started here; with LinDeck's settings, the screen is built again when it succeeds. */
    private Jobs.Job importJob;
    private boolean importWithSettings;
    private final androidx.activity.result.ActivityResultLauncher<String[]> pickImport = registerForActivityResult(
            new androidx.activity.result.contract.ActivityResultContracts.OpenDocument(), this::onImportPicked);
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
        cleanLinda = findViewById(R.id.clean_linda);
        cleanLinda.setOnClickListener(v -> new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setMessage(R.string.clean_linda_build_confirm)
                .setPositiveButton(R.string.remove, (d, w) -> SessionService.request(this, SessionService.ACTION_CLEAN_LINDA_BUILD))
                .setNegativeButton(R.string.cancel, null)
                .show());
        Button touch = findViewById(R.id.desktop_view_touch);
        touch.setOnClickListener(v -> {
            String[] modes = {"VIEW", "TOUCHPAD", "DIRECT"};
            int i = java.util.Arrays.asList(modes).indexOf(Settings.viewMode(this));
            Settings.setViewMode(this, modes[(i + 1) % modes.length]);
            XServer.applyTouchMode(this);
            showViewMode(touch);
        });
        showViewMode(touch);
        // With LinDeck's X server, its own display activity; with Xvnc or LinDeck's seat (Wayland
        // desktops), LinDeck's view.
        findViewById(R.id.desktop_view).setOnClickListener(v -> startActivity(new Intent(this,
                XServer.useXvnc(paths) || VirtualSeat.active() ? DesktopViewActivity.class
                        : com.termux.x11.MainActivity.class)));
        buildLinda = findViewById(R.id.build_linda);
        installLinda = findViewById(R.id.install_linda);
        runCommand = findViewById(R.id.run_command);
        capture = findViewById(R.id.capture);
        captureOtherApps = findViewById(R.id.capture_other_apps);
        command = findViewById(R.id.command);

        session.setOnClickListener(v -> {
            if (SessionService.state() == SessionService.State.IDLE) SessionService.request(this, SessionService.ACTION_START);
            else SessionService.send(this, SessionService.ACTION_STOP);
        });
        buildLinda.setOnClickListener(v -> SessionService.request(this, SessionService.ACTION_BUILD_LINDA));
        installLinda.setOnClickListener(v -> SessionService.request(this, SessionService.ACTION_INSTALL_LINDA));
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
        findViewById(R.id.software).setOnClickListener(v -> {
            if (!paths.distribution.distribution.softwareSupported()) {
                new androidx.appcompat.app.AlertDialog.Builder(this).setMessage(
                                paths.distribution.distribution == Distribution.NIXOS ? R.string.software_nixos
                                        : R.string.software_unmanaged)
                        .setPositiveButton(android.R.string.ok, null).show();
                return;
            }
            startActivity(new Intent(this, SoftwareActivity.class));
        });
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
                if (XServer.useXvnc(paths)) ClipboardSync.start(this, paths.vncSocket);
                else ClipboardSync.startBridge(this, new java.io.File(paths.run, "clipboard.sock"));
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
        CompoundButton gamepads = findViewById(R.id.gamepads);
        gamepads.setChecked(Settings.gamepads(this));
        gamepads.setOnCheckedChangeListener((b, on) -> Settings.setGamepads(this, on));

        ((RadioGroup) findViewById(R.id.session_distribution)).setOnCheckedChangeListener((g, id) -> {
            View b = g.findViewById(id);
            if (b == null || !(b.getTag() instanceof Installation)) return;
            Installation d = (Installation) b.getTag();
            if (d == Settings.distribution(this)) return;
            Settings.setDistribution(this, d);
            paths = new Paths(this);
            refreshChoices();
        });
        bindText(findViewById(R.id.xkb_layout), "xkb_layout", Settings.xkbLayout(this));
        bindText(findViewById(R.id.geometry), "geometry", Settings.geometry(this));

        if (!Settings.prefs(this).getBoolean(WelcomeActivity.PREF_DONE, false) && savedInstanceState == null) {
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

    /**
     * Shows the installed distributions in the Session tab's choice, which appears with more than one,
     * and in the Distributions tab. The welcome guide can change the choice.
     */
    private void refreshChoices() {
        if (SessionService.state() == SessionService.State.IDLE) Settings.chooseInstalledDistribution(this);
        Installation chosen = Settings.distribution(this);
        if (paths.distribution != chosen) paths = new Paths(this);
        java.util.List<Installation> installed = Settings.installedDistributions(this);
        StringBuilder now = new StringBuilder(chosen.id);
        for (Installation d : Installation.values()) {
            now.append(' ').append(installed.contains(d) ? 'i' : new java.io.File(getFilesDir(), d.dir).exists() ? 'p' : '-');
        }
        ArchImage.Info update = ArchImage.updateFor(this);
        now.append(' ').append(update != null ? update.built : "-").append(' ').append(ArchImage.rollbackAvailable(this));
        if (!now.toString().equals(distributionsBuilt)) {
            distributionsBuilt = now.toString();
            buildSessionDistributions(installed, chosen);
            buildDistributions(installed, chosen);
        }
        updateControls();
    }

    private void buildSessionDistributions(java.util.List<Installation> installed, Installation chosen) {
        RadioGroup group = findViewById(R.id.session_distribution);
        group.removeAllViews();
        for (Installation d : installed) {
            android.widget.RadioButton b = new android.widget.RadioButton(this);
            b.setId(View.generateViewId());
            b.setText(d.label);
            b.setTag(d);
            group.addView(b);
            if (d == chosen) group.check(b.getId());
        }
        findViewById(R.id.session_distribution_box).setVisibility(installed.size() > 1 ? View.VISIBLE : View.GONE);
    }

    private void buildDistributions(java.util.List<Installation> installed, Installation chosen) {
        android.widget.LinearLayout list = findViewById(R.id.distributions);
        list.removeAllViews();
        installButtons.clear();
        list.addView(Ui.text(this, getString(R.string.distributions_hint)));
        list.addView(Ui.text(this, getString(R.string.distributions_modes)));
        imageButton = null;
        if (!installed.contains(ArchImage.INSTALLATION)) {
            list.addView(Ui.heading(this, getString(R.string.image_heading)));
            list.addView(Ui.text(this, getString(R.string.image_text)));
            imageButton = Ui.button(this, getString(R.string.install_image),
                    () -> SessionService.request(this, SessionService.ACTION_INSTALL_IMAGE));
            list.addView(imageButton);
            addPartlyInstalled(list, ArchImage.INSTALLATION);
        }
        importButton = Ui.button(this, getString(R.string.import_installation), () -> pickImport.launch(new String[]{"*/*"}));
        list.addView(importButton);
        if (!installed.isEmpty()) list.addView(Ui.heading(this, getString(R.string.distributions_installed)));
        for (Installation d : installed) {
            String label = installed.size() > 1 && d == chosen ? getString(R.string.distribution_in_use, d.label) : d.label;
            list.addView(Ui.button(this, label, () -> openDistribution(d)));
        }
        updateButton = null;
        rollbackButton = null;
        ArchImage.Info update = ArchImage.updateFor(this);
        if (update != null || ArchImage.rollbackAvailable(this)) {
            list.addView(Ui.heading(this, getString(R.string.image_heading)));
        }
        if (update != null) {
            list.addView(Ui.text(this, getString(R.string.update_system_text, update.built,
                    android.text.format.Formatter.formatShortFileSize(this, update.size))));
            updateButton = Ui.button(this, getString(R.string.update_system),
                    () -> SessionService.request(this, SessionService.ACTION_UPDATE_IMAGE));
            list.addView(updateButton);
        }
        if (ArchImage.rollbackAvailable(this)) {
            list.addView(Ui.text(this, getString(R.string.rollback_system_text)));
            rollbackButton = Ui.button(this, getString(R.string.rollback_system),
                    () -> SessionService.request(this, SessionService.ACTION_ROLLBACK_IMAGE));
            list.addView(rollbackButton);
        }
        if (installed.size() == Installation.values().size()) return;
        list.addView(Ui.heading(this, getString(R.string.distributions_not_installed)));
        Distribution heading = null;
        for (Installation d : Installation.values()) {
            // The image has its own button, above.
            if (installed.contains(d) || d.isImage()) continue;
            if (d.distribution != heading) {
                heading = d.distribution;
                list.addView(Ui.heading(this, heading.label));
            }
            Button install = Ui.button(this, d.installLabel(this), () ->
                    SessionService.request(this, SessionService.installIntent(this, d)));
            installButtons.put(d, install);
            list.addView(install);
            addPartlyInstalled(list, d);
        }
    }

    /** The button to a distribution's page, where the files of a stopped installation can be removed. */
    private void addPartlyInstalled(android.widget.LinearLayout list, Installation d) {
        if (!new java.io.File(getFilesDir(), d.dir).exists()) return;
        list.addView(Ui.button(this, getString(R.string.distribution_partly_installed, d.label), () -> openDistribution(d)));
    }

    /** An export chosen in Android's file picker: its manifest is read, then the import confirmed. */
    private void onImportPicked(Uri uri) {
        if (uri == null) return;
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException ignored) {
            // Providers without persisted permissions: the intent's grant lasts while the service runs.
        }
        new Thread(() -> {
            InstallationArchive.Manifest m = null;
            String error = null;
            try {
                m = InstallationArchive.readManifest(this, uri);
            } catch (InstallationArchive.NewerFormatException e) {
                error = getString(R.string.import_newer);
            } catch (InstallationArchive.NotAnArchiveException e) {
                error = getString(R.string.import_not_archive);
            } catch (java.io.IOException | RuntimeException e) {
                error = getString(R.string.import_read_failed, e.getMessage());
            }
            InstallationArchive.Manifest manifest = m;
            String message = error;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (manifest == null) {
                    releaseImportUri(uri);
                    new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                            .setTitle(R.string.import_installation)
                            .setMessage(message)
                            .setPositiveButton(R.string.close, null)
                            .show();
                } else {
                    confirmImport(uri, manifest);
                }
            });
        }, "import manifest").start();
    }

    private void confirmImport(Uri uri, InstallationArchive.Manifest m) {
        Installation d = m.installation;
        String created = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT)
                .format(new java.util.Date(m.created()));
        String text = getString(R.string.import_confirm, d.label, created, m.appVersion(),
                android.text.format.Formatter.formatShortFileSize(this, m.bytes));
        if (new java.io.File(getFilesDir(), d.dir).exists()) text += "\n\n" + getString(R.string.import_confirm_replace, d.label);
        android.widget.LinearLayout box = Ui.column(this);
        box.addView(Ui.text(this, text));
        android.widget.CheckBox appSettings = new android.widget.CheckBox(this);
        appSettings.setText(R.string.import_app_settings);
        if (m.hasAppSettings()) box.addView(appSettings);
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(R.string.import_installation)
                .setView(Ui.scroll(this, box))
                .setPositiveButton(R.string.import_button, (dialog, w) -> {
                    importWithSettings = appSettings.isChecked();
                    importJob = SessionService.request(this, new Intent(this, SessionService.class)
                            .setAction(SessionService.ACTION_IMPORT)
                            .setData(uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            .putExtra(SessionService.EXTRA_DISTRIBUTION, d.id)
                            .putExtra(SessionService.EXTRA_APP_SETTINGS, importWithSettings));
                })
                .setNegativeButton(R.string.cancel, (dialog, w) -> releaseImportUri(uri))
                .setOnCancelListener(dialog -> releaseImportUri(uri))
                .show();
    }

    private void releaseImportUri(Uri uri) {
        try {
            getContentResolver().releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException ignored) {
        }
    }

    private void openDistribution(Installation d) {
        startActivity(new Intent(this, DistributionActivity.class).putExtra(DistributionActivity.EXTRA_ID, d.id));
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
        ArchImage.check(this, false, () -> runOnUiThread(this::refreshChoices));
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
        runOnUiThread(this::refreshChoices);
    }

    @Override
    public void onJobsChanged() {
        if (importJob != null && importJob.finished()) {
            boolean rebuild = importWithSettings && !importJob.failed;
            importJob = null;
            if (rebuild) {
                recreate();
                return;
            }
        }
        refreshChoices();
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
                    : paths.rootfsInstalled() && !paths.distribution.distribution.managed()
                    ? getString(paths.distribution.distribution.desktopSetupAvailable()
                            ? R.string.status_base : R.string.status_unmanaged, label)
                    : paths.rootfsInstalled() ? getString(R.string.status_desktop_not_installed, label)
                    : Settings.installedDistributions(this).isEmpty() ? getString(R.string.status_no_distribution)
                    : getString(R.string.status_not_installed, label));
        }
        if (!text.contentEquals(status.getText())) status.setText(text);
        session.setText(idle ? R.string.start_session : running ? R.string.stop_session : R.string.cancel_task);
        restart.setEnabled(running && !starting);
        RadioGroup distributions = findViewById(R.id.session_distribution);
        for (int i = 0; i < distributions.getChildCount(); i++) distributions.getChildAt(i).setEnabled(idle);
        boolean rootfs = paths.rootfsInstalled();
        for (java.util.Map.Entry<Installation, Button> e : installButtons.entrySet()) {
            Jobs.button(e.getValue(), SessionService.installJobKey(e.getKey()), e.getKey().installLabel(this), idle);
        }
        if (imageButton != null) Jobs.button(imageButton, SessionService.INSTALL_IMAGE_JOB, getString(R.string.install_image), idle);
        if (updateButton != null) Jobs.button(updateButton, SessionService.UPDATE_IMAGE_JOB, getString(R.string.update_system), idle);
        if (rollbackButton != null) {
            Jobs.button(rollbackButton, SessionService.ROLLBACK_IMAGE_JOB, getString(R.string.rollback_system), idle);
        }
        if (importButton != null) Jobs.button(importButton, SessionService.IMPORT_JOB, getString(R.string.import_installation), idle);
        boolean prebuilt = paths.distribution.distribution.prebuiltLinda();
        // LinDeck OS: LINDA is a package of the system.
        boolean lindeckOs = paths.lindeckOs();
        installLinda.setVisibility(prebuilt && !lindeckOs ? View.VISIBLE : View.GONE);
        buildLinda.setVisibility(lindeckOs ? View.GONE : View.VISIBLE);
        cleanLinda.setVisibility(lindeckOs ? View.GONE : View.VISIBLE);
        Jobs.button(installLinda, "install-linda", getString(R.string.install_linda), idle && paths.desktopInstalled());
        // build-linda.sh installs the build packages with the package manager: not on Gentoo.
        Jobs.button(buildLinda, "build-linda", getString(R.string.build_linda),
                idle && paths.desktopInstalled() && paths.distribution.distribution.lindaBuildSupported());
        Jobs.button(cleanLinda, "clean-linda", getString(R.string.clean_linda_build), rootfs);
        findViewById(R.id.open_linux_files).setEnabled(paths.desktopInstalled());
        Jobs.button(runCommand, "command", getString(R.string.run_command), !(state == SessionService.State.WORKING) && rootfs);
        Jobs.button(checkUpdates, "update-check", getString(R.string.check_for_updates), true);
    }

    @Override
    public void onLine(String line) {
        runOnUiThread(log::refresh);
    }

    /** Desktop View's touch mode; with Xvnc, Desktop View has its own button for it. */
    private void showViewMode(Button touch) {
        String mode = Settings.viewMode(this);
        int label = "TOUCHPAD".equals(mode) ? R.string.view_mode_touchpad : "DIRECT".equals(mode)
                ? R.string.view_mode_direct : R.string.view_mode_view;
        touch.setText(getString(R.string.desktop_view_touch, getString(label)));
        touch.setVisibility(XServer.useXvnc(paths) ? View.GONE : View.VISIBLE);
    }
}
