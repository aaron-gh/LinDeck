package io.github.aaron_gh.lindeck;

import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The distribution's packages (search, install, remove, update), package files, AppImages, x86_64 support (box64),
 * and the desktop's applications, which start in the running session.
 */
public class SoftwareActivity extends AppCompatActivity implements SessionService.SoftwareListener, Jobs.Listener {
    private final ExecutorService loader = Executors.newSingleThreadExecutor(r -> new Thread(r, "software loader"));
    private final List<Object> rows = new ArrayList<>();
    private Paths paths;
    private TextView status;
    private View loading;
    private Button searchButton;
    private TextInputEditText query;
    /** The keys of the package jobs that ran at the last update of the list. */
    private String activePackageJobs = "";
    private Adapter adapter;
    private String lastQuery = "";
    private int generation;

    private final ActivityResultLauncher<String[]> pickPackageFile =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::onPackageFilePicked);
    private final ActivityResultLauncher<String[]> pickAppImage =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::onAppImagePicked);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_software);
        setTitle(R.string.software);
        paths = new Paths(this);
        Log.open(paths.logs);
        status = findViewById(R.id.status);
        loading = findViewById(R.id.loading);
        query = findViewById(R.id.query);
        RecyclerView list = findViewById(R.id.list);
        list.setLayoutManager(new LinearLayoutManager(this));
        adapter = new Adapter();
        list.setAdapter(adapter);

        searchButton = findViewById(R.id.search);
        searchButton.setOnClickListener(v -> search());
        query.setOnEditorActionListener((v, id, e) -> {
            if (id == EditorInfo.IME_ACTION_SEARCH) {
                search();
                return true;
            }
            return false;
        });
        findViewById(R.id.update_all).setOnClickListener(v -> run("upgrade"));
        setUpAur();
        Installation distribution = paths.distribution;
        ((android.widget.Button) findViewById(R.id.install_deb)).setText(
                getString(R.string.software_install_file, distribution.packageExtension));
        findViewById(R.id.install_deb).setOnClickListener(v -> {
            if (Jobs.active(SessionService.softwareKey("install-file")) != null) return;
            String[] types = java.util.Arrays.copyOf(distribution.packageMimeTypes, distribution.packageMimeTypes.length + 1);
            types[types.length - 1] = "application/octet-stream";
            pickPackageFile.launch(types);
        });
        findViewById(R.id.install_appimage).setOnClickListener(v -> pickAppImage.launch(new String[]{"*/*"}));
        findViewById(R.id.install_x86).setOnClickListener(v -> run("x86-support"));
        findViewById(R.id.install_braille).setOnClickListener(v -> run("braille-support"));
        findViewById(R.id.install_windows).setOnClickListener(v -> run("windows-support"));
        findViewById(R.id.install_agm).setOnClickListener(v -> run("audiogame-manager"));
        findViewById(R.id.install_gpu).setOnClickListener(v -> run("gpu-support"));
        findViewById(R.id.install_steam).setOnClickListener(v -> run("steam-support"));
        showSupportButtons();
        updateButtons();

        if (!paths.rootfsInstalled()) {
            status.setText(getString(R.string.status_not_installed, paths.distribution.label));
            return;
        }
        reload();
    }

    @Override
    protected void onStart() {
        super.onStart();
        SessionService.addSoftwareListener(this);
        Jobs.addListener(this);
        onJobsChanged();
    }

    @Override
    protected void onStop() {
        SessionService.removeSoftwareListener(this);
        Jobs.removeListener(this);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        loader.shutdownNow();
        super.onDestroy();
    }

    /** Arch Linux ARM: the AUR switch; turning it on asks for confirmation after a warning. */
    private void setUpAur() {
        com.google.android.material.materialswitch.MaterialSwitch aur = findViewById(R.id.aur);
        if (paths.distribution.distribution != Distribution.ARCH) return;
        aur.setVisibility(View.VISIBLE);
        aur.setChecked(Settings.aurSearch(this));
        aur.setOnCheckedChangeListener((b, on) -> {
            if (on == Settings.aurSearch(this)) return;
            if (!on) {
                Settings.setAurSearch(this, false);
                if (!lastQuery.isEmpty()) reload();
                return;
            }
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.software_aur_warning_title)
                    .setMessage(R.string.software_aur_warning)
                    .setPositiveButton(R.string.software_aur, (d, w) -> {
                        Settings.setAurSearch(this, true);
                        if (!lastQuery.isEmpty()) reload();
                    })
                    .setNegativeButton(R.string.software_cancel, null)
                    .setOnDismissListener(d -> aur.setChecked(Settings.aurSearch(this)))
                    .show();
        });
    }

    private boolean aurOn() {
        return paths.distribution.distribution == Distribution.ARCH && Settings.aurSearch(this);
    }

    private void search() {
        lastQuery = query.getText() == null ? "" : query.getText().toString().trim();
        reload();
    }

    /** Loads the package section (search results or suggestions) and the application list. */
    private void reload() {
        if (!paths.rootfsInstalled()) return;
        int gen = ++generation;
        String q = lastQuery;
        boolean aur = aurOn() && !q.isEmpty();
        status.setText(q.isEmpty() ? getString(R.string.software_loading) : getString(R.string.software_searching, q));
        setLoading(true);
        loader.execute(() -> {
            try {
                List<SoftwareSupport.Package> packages = q.isEmpty()
                        ? SoftwareSupport.status(this, paths.distribution.suggested) : SoftwareSupport.search(this, q);
                List<SoftwareSupport.Package> aurPackages = new ArrayList<>();
                String aurError = null;
                if (aur) {
                    try {
                        // The repositories' packages of the same name come first.
                        java.util.Set<String> repo = new java.util.HashSet<>();
                        for (SoftwareSupport.Package p : packages) repo.add(p.name);
                        for (SoftwareSupport.Package p : SoftwareSupport.aurSearch(this, q)) {
                            if (!repo.contains(p.name)) aurPackages.add(p);
                        }
                    } catch (IOException e) {
                        aurError = e.getMessage();
                    }
                }
                List<SoftwareSupport.App> apps = SoftwareSupport.apps(this);
                String aurFailed = aurError;
                runOnUiThread(() -> {
                    if (gen != generation || isFinishing()) return;
                    setLoading(false);
                    show(q, packages, aur ? aurPackages : null, apps);
                    if (aurFailed != null) status.setText(getString(R.string.software_aur_failed, aurFailed));
                });
            } catch (IOException | InterruptedException e) {
                runOnUiThread(() -> {
                    if (gen != generation) return;
                    setLoading(false);
                    status.setText(getString(R.string.software_load_failed, e.getMessage()));
                });
            }
        });
    }

    private void setLoading(boolean on) {
        loading.setVisibility(on ? View.VISIBLE : View.GONE);
        searchButton.setEnabled(!on);
    }

    @Override
    public void onJobsChanged() {
        updateButtons();
        // Package rows show their job; the list is redrawn only when the running jobs change.
        StringBuilder keys = new StringBuilder();
        for (Jobs.Job j : Jobs.all()) {
            if (!j.finished() && j.key.startsWith("software:")) keys.append(j.key).append('\n');
        }
        if (!keys.toString().equals(activePackageJobs)) {
            activePackageJobs = keys.toString();
            adapter.notifyDataSetChanged();
        }
    }

    /** A button whose task runs shows the task and is disabled until it ends. */
    private void updateButtons() {
        Jobs.button(findViewById(R.id.update_all), SessionService.softwareKey("upgrade"),
                getString(R.string.software_update_all), true);
        Jobs.button(findViewById(R.id.install_deb), SessionService.softwareKey("install-file"),
                getString(R.string.software_install_file, paths.distribution.packageExtension), true);
        Jobs.button(findViewById(R.id.install_appimage), SessionService.softwareKey("appimage-install"),
                getString(R.string.software_install_appimage), true);
        Jobs.button(findViewById(R.id.install_x86), SessionService.softwareKey("x86-support"),
                getString(R.string.software_install_x86), true);
        Jobs.button(findViewById(R.id.install_braille), SessionService.softwareKey("braille-support"),
                getString(R.string.software_install_braille), true);
        Jobs.button(findViewById(R.id.install_windows), SessionService.softwareKey("windows-support"),
                getString(R.string.software_install_windows), true);
        Jobs.button(findViewById(R.id.install_agm), SessionService.softwareKey("audiogame-manager"),
                getString(R.string.software_install_agm), true);
        Jobs.button(findViewById(R.id.install_gpu), SessionService.softwareKey("gpu-support"),
                getString(R.string.software_install_gpu), true);
        Jobs.button(findViewById(R.id.install_steam), SessionService.softwareKey("steam-support"),
                getString(R.string.software_install_steam), true);
    }

    /** Each support button is shown until what it installs is installed. */
    private void showSupportButtons() {
        findViewById(R.id.install_x86).setVisibility(box64Installed() || !paths.distribution.hasX86Support()
                ? View.GONE : View.VISIBLE);
        findViewById(R.id.install_braille).setVisibility(Braille.installed(paths) ? View.GONE : View.VISIBLE);
        boolean windows = paths.distribution.hasWindowsSupport();
        findViewById(R.id.install_windows).setVisibility(windows && !installed("usr/bin/wine") ? View.VISIBLE : View.GONE);
        findViewById(R.id.install_agm).setVisibility(windows && !installed("opt/audiogame-manager/audiogame-manager.sh")
                ? View.VISIBLE : View.GONE);
        findViewById(R.id.install_gpu).setVisibility(paths.distribution.hasGpuSupport()
                && !installed("usr/local/lib/lindeck-turnip/libvulkan_freedreno.so") ? View.VISIBLE : View.GONE);
        findViewById(R.id.install_steam).setVisibility(paths.distribution.hasSteamSupport()
                && !installed("usr/local/bin/lindeck-steam") ? View.VISIBLE : View.GONE);
    }

    private boolean installed(String path) {
        return new File(paths.rootfs, path).isFile();
    }

    private boolean box64Installed() {
        return new File(paths.rootfs, Proot.BOX64.substring(1)).isFile();
    }

    /** [aurPackages]: the AUR's results, or null when the AUR isn't searched. */
    private void show(String q, List<SoftwareSupport.Package> packages, List<SoftwareSupport.Package> aurPackages,
                      List<SoftwareSupport.App> apps) {
        rows.clear();
        rows.add(getString(q.isEmpty() ? R.string.software_suggested : R.string.software_results));
        if (packages.isEmpty()) rows.add(new Empty(getString(R.string.software_no_results)));
        rows.addAll(packages);
        if (aurPackages != null) {
            rows.add(getString(R.string.software_aur_results));
            if (aurPackages.isEmpty()) rows.add(new Empty(getString(R.string.software_no_results)));
            rows.addAll(aurPackages);
        }
        rows.add(getString(R.string.software_apps));
        if (apps.isEmpty()) rows.add(new Empty(getString(R.string.software_no_apps)));
        rows.addAll(apps);
        adapter.notifyDataSetChanged();
        status.setText(getString(R.string.software_ready,
                packages.size() + (aurPackages != null ? aurPackages.size() : 0), apps.size()));
    }

    /** The running install or remove job of a package, or null. */
    private static Jobs.Job packageJob(SoftwareSupport.Package p) {
        Jobs.Job j = Jobs.active(SessionService.softwareKey(p.aur ? "aur-install" : "install", p.name));
        return j != null ? j : Jobs.active(SessionService.softwareKey("remove", p.name));
    }

    private void onPackage(SoftwareSupport.Package p) {
        if (packageJob(p) != null) return;
        MaterialAlertDialogBuilder b = new MaterialAlertDialogBuilder(this)
                .setTitle(p.name)
                .setMessage(p.aur && !p.installed ? p.description + "\n\n" + getString(R.string.software_aur_install_note)
                        : p.description)
                .setNegativeButton(R.string.software_cancel, null);
        if (p.installed) b.setPositiveButton(R.string.software_remove, (d, w) -> run("remove", p.name));
        else if (p.aur) b.setPositiveButton(R.string.software_install_aur, (d, w) -> run("aur-install", p.name));
        else b.setPositiveButton(R.string.software_install, (d, w) -> run("install", p.name));
        b.show();
    }

    /** Removes the package an application comes from, after confirmation. */
    private void removeApp(SoftwareSupport.App app) {
        status.setText(getString(R.string.software_finding_package, app.name));
        loader.execute(() -> {
            String pkg;
            try {
                pkg = SoftwareSupport.owner(this, app.desktopFile);
            } catch (IOException | InterruptedException e) {
                runOnUiThread(() -> status.setText(getString(R.string.software_load_failed, e.getMessage())));
                return;
            }
            runOnUiThread(() -> {
                if (isFinishing()) return;
                if (pkg == null) {
                    status.setText(getString(R.string.software_remove_app_no_package, app.name));
                    return;
                }
                status.setText("");
                new MaterialAlertDialogBuilder(this)
                        .setTitle(app.name)
                        .setMessage(getString(R.string.software_remove_app, app.name, pkg))
                        .setPositiveButton(R.string.software_remove, (d, w) -> run("remove", pkg))
                        .setNegativeButton(R.string.software_cancel, null)
                        .show();
            });
        });
    }

    /**
     * An accessibility action of the row (in the screen reader's actions menu) that runs r; also its
     * long press (double tap and hold). Replaces the row's earlier action, as rows are reused.
     */
    private static void rowAction(View v, CharSequence label, Runnable r) {
        int id = R.id.software_row_action;
        v.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.addAction(new android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(id, label));
            }

            @Override
            public boolean performAccessibilityAction(View host, int action, android.os.Bundle args) {
                if (action == id) {
                    r.run();
                    return true;
                }
                return super.performAccessibilityAction(host, action, args);
            }
        });
        v.setOnLongClickListener(x -> {
            r.run();
            return true;
        });
    }

    private static void clearRowAction(View v) {
        v.setAccessibilityDelegate(null);
        v.setOnLongClickListener(null);
        v.setLongClickable(false);
    }

    private void onApp(SoftwareSupport.App app) {
        if (SessionService.state() != SessionService.State.RUNNING) {
            status.setText(R.string.software_launch_failed);
            return;
        }
        status.setText(getString(R.string.software_launching, app.name));
        loader.execute(() -> {
            boolean ok = SoftwareSupport.launch(paths, app.desktopFile);
            if (!ok) runOnUiThread(() -> status.setText(R.string.software_launch_failed));
        });
    }

    private Intent softwareIntent(String op, String... args) {
        return new Intent(this, SessionService.class)
                .setAction(SessionService.ACTION_SOFTWARE)
                .putExtra(SessionService.EXTRA_SOFTWARE_OP, op)
                .putExtra(SessionService.EXTRA_SOFTWARE_ARGS, args);
    }

    private void run(String op, String... args) {
        if (Jobs.active(SessionService.softwareKey(op, args)) != null) return;
        SessionService.request(this, softwareIntent(op, args));
    }

    /** A job that starts here with copying a file, and continues in the session service. */
    private Jobs.Job copyJob(String op, String path) {
        Jobs.Job j = SessionService.newJob(this, softwareIntent(op, path));
        j.queued = false;
        Jobs.step(j, getString(R.string.job_step_copy));
        return j;
    }

    private void send(Jobs.Job j, String op, String path) {
        SessionService.send(this, softwareIntent(op, path).putExtra(SessionService.EXTRA_JOB, j.id));
    }

    @Override
    public void onSoftwareFinished(String op, String[] args, int exit) {
        runOnUiThread(() -> {
            showSupportButtons();
            reload();
        });
    }

    private void onPackageFilePicked(Uri uri) {
        if (uri == null) return;
        String extension = paths.distribution.packageExtension;
        String name = "lindeck-" + safeName(uri, "package." + extension);
        // pacman also takes .pkg.tar.xz and other compressions.
        boolean known = name.endsWith("." + extension)
                || (paths.distribution.distribution == Distribution.ARCH && name.matches(".*\\.pkg\\.tar(\\.[a-z0-9]+)?"));
        if (!known) name += "." + extension;
        String path = "/tmp/" + name;
        Jobs.Job job = copyJob("install-file", path);
        loader.execute(() -> {
            try {
                copy(uri, new File(paths.rootfs, path.substring(1)));
                runOnUiThread(() -> send(job, "install-file", path));
            } catch (IOException e) {
                Jobs.finish(job, false, getString(R.string.software_copy_failed, e.getMessage()));
            }
        });
    }

    private void onAppImagePicked(Uri uri) {
        if (uri == null) return;
        File dir = new File(paths.rootfs, "home/user/Applications");
        String name = safeName(uri, "application.AppImage");
        String path = "/home/user/Applications/" + name;
        Jobs.Job job = copyJob("appimage-install", path);
        loader.execute(() -> {
            File target = new File(dir, name);
            try {
                dir.mkdirs();
                copy(uri, target);
            } catch (IOException e) {
                Jobs.finish(job, false, getString(R.string.software_copy_failed, e.getMessage()));
                return;
            }
            int machine = SoftwareSupport.elfMachine(target);
            if (machine != SoftwareSupport.EM_AARCH64 && machine != SoftwareSupport.EM_X86_64) {
                target.delete();
                Jobs.finish(job, false, getString(machine == SoftwareSupport.EM_386
                        ? R.string.software_appimage_x86_32 : R.string.software_appimage_not_elf));
                return;
            }
            target.setExecutable(true, false);
            // Software operations run in order: box64 is installed before the AppImage runtime runs.
            boolean needsBox64 = machine == SoftwareSupport.EM_X86_64 && !box64Installed();
            runOnUiThread(() -> {
                if (needsBox64) run("x86-support");
                job.queued = true;
                send(job, "appimage-install", path);
            });
        });
    }

    private String safeName(Uri uri, String fallback) {
        String name = null;
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) name = c.getString(0);
        } catch (RuntimeException ignored) {
        }
        if (name == null || name.isEmpty()) name = fallback;
        return name.replaceAll("[^A-Za-z0-9._+-]", "_");
    }

    private void copy(Uri uri, File out) throws IOException {
        try (InputStream in = getContentResolver().openInputStream(uri); OutputStream os = new FileOutputStream(out)) {
            if (in == null) throw new IOException("No data");
            byte[] b = new byte[1 << 16];
            int n;
            while ((n = in.read(b)) > 0) os.write(b, 0, n);
        }
    }

    private static final class Empty {
        final String text;

        Empty(String text) {
            this.text = text;
        }
    }

    private static final int HEADING = 0, ENTRY = 1;

    private final class Adapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        @Override
        public int getItemViewType(int position) {
            return rows.get(position) instanceof String ? HEADING : ENTRY;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            LayoutInflater inf = LayoutInflater.from(parent.getContext());
            View v = inf.inflate(type == HEADING ? R.layout.item_software_heading : R.layout.item_software_entry,
                    parent, false);
            return new RecyclerView.ViewHolder(v) {
            };
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder h, int position) {
            Object row = rows.get(position);
            View v = h.itemView;
            if (row instanceof String) {
                ((TextView) v.findViewById(R.id.text)).setText((String) row);
                return;
            }
            TextView title = v.findViewById(R.id.title);
            TextView detail = v.findViewById(R.id.detail);
            v.setOnClickListener(null);
            v.setClickable(false);
            clearRowAction(v);
            if (row instanceof SoftwareSupport.Package) {
                SoftwareSupport.Package p = (SoftwareSupport.Package) row;
                Jobs.Job job = packageJob(p);
                String name = p.aur ? getString(R.string.software_row_aur, p.name) : p.name;
                title.setText(job != null ? getString(job.key.startsWith("software:remove:")
                        ? R.string.software_row_removing : R.string.software_row_installing, name)
                        : p.installed ? getString(R.string.software_row_installed, name) : name);
                detail.setText(p.description);
                v.setOnClickListener(x -> onPackage(p));
                if (job == null) {
                    rowAction(v, getString(p.installed ? R.string.software_remove
                            : p.aur ? R.string.software_install_aur : R.string.software_install), () -> onPackage(p));
                }
            } else if (row instanceof SoftwareSupport.App) {
                SoftwareSupport.App a = (SoftwareSupport.App) row;
                title.setText(a.name);
                detail.setText(a.comment);
                v.setOnClickListener(x -> onApp(a));
                rowAction(v, getString(R.string.software_remove), () -> removeApp(a));
            } else {
                title.setText(((Empty) row).text);
                detail.setText("");
            }
            detail.setVisibility(detail.getText().length() == 0 ? View.GONE : View.VISIBLE);
        }

        @Override
        public int getItemCount() {
            return rows.size();
        }
    }
}
