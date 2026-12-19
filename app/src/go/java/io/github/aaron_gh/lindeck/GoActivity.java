package io.github.aaron_gh.lindeck;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings.Secure;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;

import androidx.appcompat.app.AppCompatActivity;

/**
 * LinDeck Go's screen. Without the image: Download and Install (ArchImage). With it: Start or Stop
 * Desktop, Desktop View and Software, and Update System when a newer image is published (or Return to
 * the Previous System after an update). Below, what is missing for keys and for running with the
 * screen off: the accessibility service and the battery optimization exemption. Sessions use
 * LinDeck's defaults: LinDeck Classic (lindeck-wm, Settings.desktop), LINDA, keyboard capture on.
 *
 * The views are made again only when what the screen shows changes, not for each progress update,
 * so that the screen reader's focus stays where it is.
 */
public class GoActivity extends AppCompatActivity implements SessionService.StateListener, Jobs.Listener {
    private LinearLayout content;
    private Button installButton;
    private Button sessionButton;
    private Button updateButton;
    private Button rollbackButton;
    /** What the views show; they are made again when it changes. */
    private String shown = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        content = Ui.column(this);
        root.addView(Ui.scroll(this, content), new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        if (savedInstanceState == null
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        SessionService.addListener(this);
        Jobs.addListener(this);
        // Accessibility and battery settings changed in other screens.
        shown = "";
        refresh();
        Updater.checkAutomatically(this);
        ArchImage.check(this, false, () -> runOnUiThread(this::refresh));
    }

    @Override
    protected void onPause() {
        SessionService.removeListener(this);
        Jobs.removeListener(this);
        super.onPause();
    }

    @Override
    public void onState(SessionService.State state, String detail) {
        runOnUiThread(this::refresh);
    }

    @Override
    public void onJobsChanged() {
        runOnUiThread(this::refresh);
    }

    private void refresh() {
        boolean installed = new Paths(this, ArchImage.INSTALLATION).rootfsInstalled();
        SessionService.State state = SessionService.state();
        boolean service = serviceEnabled();
        boolean exempt = getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());
        ArchImage.Info update = installed ? ArchImage.updateFor(this) : null;
        boolean rollback = installed && ArchImage.rollbackAvailable(this);
        String now = installed + " " + state + " " + service + " " + exempt + " " + (update != null ? update.built : "-")
                + " " + rollback;
        if (!now.equals(shown)) {
            shown = now;
            build(installed, state, service, exempt, update, rollback);
        }
        boolean idle = state == SessionService.State.IDLE;
        if (installButton != null) {
            Jobs.button(installButton, SessionService.INSTALL_IMAGE_JOB, getString(R.string.go_install), idle);
        }
        if (updateButton != null) Jobs.button(updateButton, SessionService.UPDATE_IMAGE_JOB, getString(R.string.update_system), idle);
        if (rollbackButton != null) {
            Jobs.button(rollbackButton, SessionService.ROLLBACK_IMAGE_JOB, getString(R.string.rollback_system), idle);
        }
    }

    private void build(boolean installed, SessionService.State state, boolean service, boolean exempt,
            ArchImage.Info update, boolean rollback) {
        content.removeAllViews();
        installButton = null;
        sessionButton = null;
        updateButton = null;
        rollbackButton = null;
        if (!installed) {
            add(Ui.text(this, getString(R.string.go_install_text)));
            installButton = Ui.button(this, getString(R.string.go_install),
                    () -> SessionService.request(this, SessionService.ACTION_INSTALL_IMAGE));
            add(installButton);
        } else {
            // Sessions start in the image.
            if (Settings.distribution(this) != ArchImage.INSTALLATION) Settings.setDistribution(this, ArchImage.INSTALLATION);
            boolean running = state == SessionService.State.RUNNING;
            boolean idle = state == SessionService.State.IDLE;
            add(Ui.text(this, getString(running ? R.string.go_running : R.string.go_stopped)));
            sessionButton = Ui.button(this, getString(idle ? R.string.go_start : running ? R.string.go_stop : R.string.cancel_task), () -> {
                if (SessionService.state() == SessionService.State.IDLE) SessionService.request(this, SessionService.ACTION_START);
                else SessionService.send(this, SessionService.ACTION_STOP);
            });
            add(sessionButton);
            if (running) {
                add(Ui.text(this, getString(R.string.capture_hint,
                        KeyRecorder.captureShortcuts(this, InputController.get(this).config))));
                Paths paths = new Paths(this);
                add(Ui.button(this, getString(R.string.desktop_view), () -> startActivity(new Intent(this,
                        XServer.useXvnc(paths) || VirtualSeat.active() ? DesktopViewActivity.class
                                : com.termux.x11.MainActivity.class))));
            }
            add(Ui.button(this, getString(R.string.software), () -> startActivity(new Intent(this, SoftwareActivity.class))));
            if (update != null) {
                add(Ui.text(this, getString(R.string.update_system_text, update.built,
                        android.text.format.Formatter.formatShortFileSize(this, update.size))));
                updateButton = Ui.button(this, getString(R.string.update_system),
                        () -> SessionService.request(this, SessionService.ACTION_UPDATE_IMAGE));
                add(updateButton);
            }
            if (rollback) {
                add(Ui.text(this, getString(R.string.rollback_system_text)));
                rollbackButton = Ui.button(this, getString(R.string.rollback_system),
                        () -> SessionService.request(this, SessionService.ACTION_ROLLBACK_IMAGE));
                add(rollbackButton);
            }
        }
        if (!service) {
            add(Ui.text(this, getString(R.string.service_off)));
            add(Ui.button(this, getString(R.string.accessibility_settings),
                    () -> startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))));
        }
        if (!exempt) {
            add(Ui.text(this, getString(R.string.go_battery_off)));
            add(Ui.button(this, getString(R.string.battery), () -> startActivity(new Intent(
                    android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())))));
        }
        add(new JobsView(this));
        add(Ui.button(this, getString(R.string.user_guide), () -> startActivity(new Intent(this, UserGuideActivity.class))));
        add(Ui.button(this, getString(R.string.check_for_updates), () -> Updater.checkManually(this)));
    }

    private void add(View v) {
        content.addView(v);
    }

    private boolean serviceEnabled() {
        String enabled = Secure.getString(getContentResolver(), Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return enabled != null && enabled.contains(getPackageName() + "/");
    }
}
