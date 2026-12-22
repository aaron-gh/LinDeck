package io.github.aaron_gh.lindeck;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * One distribution: install it, or set its session type, desktop and screen reader, run its desktop
 * setup, remove one of its desktops, export it, or remove it.
 */
public class DistributionActivity extends AppCompatActivity implements SessionService.StateListener, Jobs.Listener {
    static final String EXTRA_ID = "distribution";

    private Installation distribution;
    private Paths paths;
    private LinearLayout root;
    private Button install;
    private Button setup;
    private Button sessionSetup;
    private Button removeDesktop;
    private Button export;
    private Button remove;
    private final ActivityResultLauncher<String> createExport = registerForActivityResult(
            new ActivityResultContracts.CreateDocument(InstallationArchive.MIME), this::onExportTarget);
    /** What the page was built for: installed, desktop set up, folder present. */
    private String built = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        distribution = Installation.of(getIntent().getStringExtra(EXTRA_ID));
        paths = new Paths(this, distribution);
        setTitle(distribution.label);
        root = Ui.column(this);
        setContentView(Ui.scroll(this, root));
    }

    @Override
    protected void onStart() {
        super.onStart();
        built = "";
        Jobs.addListener(this);
        SessionService.addListener(this);
    }

    @Override
    protected void onStop() {
        Jobs.removeListener(this);
        SessionService.removeListener(this);
        super.onStop();
    }

    @Override
    public void onState(SessionService.State state, String detail) {
        runOnUiThread(this::update);
    }

    @Override
    public void onJobsChanged() {
        update();
    }

    private boolean present() {
        return new File(getFilesDir(), distribution.dir).exists();
    }

    /** Builds the page when what is installed has changed, and sets the buttons' states. */
    private void update() {
        boolean installed = paths.rootfsInstalled();
        String now = installed + " " + paths.desktopInstalled() + " " + present();
        if (!now.equals(built)) {
            built = now;
            build();
        }
        boolean idle = SessionService.state() == SessionService.State.IDLE;
        String label = distribution.label;
        if (install != null) Jobs.button(install, SessionService.installJobKey(distribution), distribution.installLabel(this), idle);
        if (setup != null) {
            Jobs.button(setup, SessionService.setupJobKey(distribution), getString(
                    distribution.distribution.managed() ? R.string.run_setup : R.string.install_lindeck_desktop), idle);
        }
        if (sessionSetup != null) {
            Jobs.button(sessionSetup, SessionService.setupJobKey(distribution), getString(R.string.set_up_session), idle);
        }
        if (removeDesktop != null) {
            Jobs.button(removeDesktop, SessionService.removeDesktopJobKey(distribution), getString(R.string.remove_desktop), true);
        }
        if (export != null) {
            Jobs.button(export, SessionService.exportJobKey(distribution), getString(R.string.export_installation, label), idle);
        }
        if (remove != null) {
            Jobs.button(remove, "remove-distribution", getString(R.string.remove_this_distribution, label), idle);
        }
    }

    private void build() {
        root.removeAllViews();
        install = setup = sessionSetup = removeDesktop = export = remove = null;
        boolean installed = paths.rootfsInstalled();
        int status = !installed ? (present() ? R.string.distribution_status_partial : R.string.distribution_status_none)
                : paths.desktopInstalled() ? R.string.distribution_status_ready : R.string.distribution_status_no_desktop;
        String text = getString(status);
        if (installed && !distribution.distribution.managed() && !paths.desktopInstalled()) {
            text = getString(distribution.distribution.desktopSetupAvailable() ? R.string.status_base
                    : R.string.status_unmanaged, distribution.label);
        }
        if (installed && Settings.distribution(this) == distribution) text += " " + getString(R.string.distribution_status_session);
        root.addView(Ui.text(this, text));

        if (!installed) {
            install = Ui.button(this, distribution.installLabel(this), () ->
                    SessionService.request(this, SessionService.installIntent(this, distribution)));
            root.addView(install);
        } else if (distribution.distribution.managed()) {
            settings();
            root.addView(Ui.heading(this, getString(R.string.distribution_maintenance)));
            setup = Ui.button(this, getString(R.string.run_setup), () ->
                    SessionService.request(this, intent(SessionService.ACTION_SETUP)));
            root.addView(setup);
            removeDesktop = Ui.button(this, getString(R.string.remove_desktop), this::chooseDesktopToRemove);
            root.addView(removeDesktop);
        } else {
            // Arch Linux ARM and Gentoo: LinDeck's session with the user's own desktop, or (Arch
            // Linux ARM) LinDeck's desktop.
            if (paths.desktopInstalled()) settings();
            root.addView(Ui.heading(this, getString(R.string.distribution_maintenance)));
            sessionSetup = Ui.button(this, getString(R.string.set_up_session), () ->
                    SessionService.request(this, intent(SessionService.ACTION_SESSION_SETUP)));
            root.addView(sessionSetup);
            if (distribution.distribution.desktopSetupAvailable()) {
                setup = Ui.button(this, getString(R.string.install_lindeck_desktop), () ->
                        SessionService.request(this, intent(SessionService.ACTION_SETUP)));
                root.addView(setup);
            }
        }
        if (installed) {
            export = Ui.button(this, getString(R.string.export_installation, distribution.label), () ->
                    createExport.launch(InstallationArchive.fileName(distribution, System.currentTimeMillis())));
            root.addView(export);
        }
        if (present()) {
            remove = Ui.button(this, getString(R.string.remove_this_distribution, distribution.label), this::confirmRemove);
            root.addView(remove);
        }
    }

    /** The archive's file, chosen in Android's file picker. */
    private void onExportTarget(Uri uri) {
        if (uri == null) return;
        int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        try {
            getContentResolver().takePersistableUriPermission(uri, flags);
        } catch (SecurityException ignored) {
            // Providers without persisted permissions: the intent's grant lasts while the service runs.
        }
        SessionService.request(this, intent(SessionService.ACTION_EXPORT).setData(uri).addFlags(flags));
    }

    private Intent intent(String action) {
        return new Intent(this, SessionService.class).setAction(action)
                .putExtra(SessionService.EXTRA_DISTRIBUTION, distribution.id);
    }

    /** Session type, desktop and screen reader of this distribution's sessions. */
    private void settings() {
        root.addView(Ui.heading(this, getString(R.string.session_type)));
        RadioGroup type = new RadioGroup(this);
        RadioButton desktop = radio(type, getString(R.string.session_desktop));
        RadioButton console = radio(type, getString(R.string.session_console));
        type.check(Settings.console(this, distribution) ? console.getId() : desktop.getId());
        type.setOnCheckedChangeListener((g, id) -> Settings.setPerDistribution(this, "session_type", distribution,
                id == console.getId() ? "console" : "desktop"));
        root.addView(type);

        root.addView(Ui.heading(this, getString(R.string.desktop)));
        RadioGroup desktops = new RadioGroup(this);
        String[] names = getResources().getStringArray(R.array.desktop_names);
        String current = Settings.desktop(this, distribution);
        boolean managed = distribution.distribution.managed();
        for (int i = 0; i < Settings.DESKTOPS.length; i++) {
            if (!distribution.hasDesktop(Settings.DESKTOPS[i])) continue;
            // Arch Linux ARM, Gentoo and NixOS: the desktops that are installed (LinDeck installs none itself).
            if (!managed && !paths.programInstalled(Settings.DESKTOP_BINARIES[i])) continue;
            RadioButton b = radio(desktops, names[i]);
            b.setTag(Settings.DESKTOPS[i]);
            if (Settings.DESKTOPS[i].equals(current)) desktops.check(b.getId());
        }
        if (new File(paths.rootfs, "home/user/.xsession").isFile()) {
            RadioButton b = radio(desktops, getString(R.string.desktop_custom));
            b.setTag(Settings.CUSTOM_DESKTOP);
            if (Settings.CUSTOM_DESKTOP.equals(current)) desktops.check(b.getId());
        }
        desktops.setOnCheckedChangeListener((g, id) -> Settings.setPerDistribution(this, "desktop", distribution,
                (String) g.findViewById(id).getTag()));
        root.addView(desktops);

        root.addView(Ui.heading(this, getString(R.string.screen_reader)));
        RadioGroup reader = new RadioGroup(this);
        RadioButton linda = radio(reader, getString(R.string.sr_linda));
        RadioButton orca = radio(reader, getString(R.string.sr_orca));
        RadioButton cthulhu = radio(reader, getString(R.string.sr_cthulhu));
        RadioButton none = radio(reader, getString(R.string.sr_none));
        String sr = Settings.screenReader(this, distribution);
        reader.check("orca".equals(sr) ? orca.getId() : "cthulhu".equals(sr) ? cthulhu.getId()
                : "none".equals(sr) ? none.getId() : linda.getId());
        reader.setOnCheckedChangeListener((g, id) -> Settings.setPerDistribution(this, "screen_reader", distribution,
                id == orca.getId() ? "orca" : id == cthulhu.getId() ? "cthulhu" : id == none.getId() ? "none" : "linda"));
        root.addView(reader);
    }

    private RadioButton radio(RadioGroup group, String label) {
        RadioButton b = new RadioButton(this);
        b.setId(View.generateViewId());
        b.setText(label);
        group.addView(b);
        return b;
    }

    /** Installed desktops other than the one this distribution's sessions use. */
    private void chooseDesktopToRemove() {
        String[] names = getResources().getStringArray(R.array.desktop_names);
        List<Integer> installed = new ArrayList<>();
        for (int i = 0; i < Settings.DESKTOPS.length; i++) {
            if (Settings.DESKTOPS[i].equals(Settings.desktop(this, distribution))) continue;
            if (paths.programInstalled(Settings.DESKTOP_BINARIES[i])) installed.add(i);
        }
        if (installed.isEmpty()) {
            Toast.makeText(this, R.string.remove_desktop_none, Toast.LENGTH_SHORT).show();
            return;
        }
        String[] items = new String[installed.size()];
        for (int i = 0; i < items.length; i++) items[i] = names[installed.get(i)];
        Ui.choose(this, getString(R.string.remove_desktop), items, which -> {
            int i = installed.get(which);
            new MaterialAlertDialogBuilder(this)
                    .setMessage(getString(R.string.remove_desktop_confirm, names[i]))
                    .setPositiveButton(R.string.remove, (d, w) -> SessionService.request(this,
                            intent(SessionService.ACTION_REMOVE_DESKTOP).putExtra(SessionService.EXTRA_DESKTOP, Settings.DESKTOPS[i])))
                    .setNegativeButton(R.string.cancel, null)
                    .show();
        });
    }

    private void confirmRemove() {
        new MaterialAlertDialogBuilder(this)
                .setMessage(getString(R.string.remove_distribution_confirm, distribution.label))
                .setPositiveButton(R.string.remove, (d, w) -> SessionService.request(this,
                        intent(SessionService.ACTION_REMOVE_DISTRIBUTION)))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }
}
