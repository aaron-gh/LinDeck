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
import android.widget.TextView;
import android.widget.Toast;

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
public class SoftwareActivity extends AppCompatActivity implements SessionService.SoftwareListener {
    private final ExecutorService loader = Executors.newSingleThreadExecutor(r -> new Thread(r, "software loader"));
    private final List<Object> rows = new ArrayList<>();
    private Paths paths;
    private TextView status;
    private TextInputEditText query;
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
        query = findViewById(R.id.query);
        RecyclerView list = findViewById(R.id.list);
        list.setLayoutManager(new LinearLayoutManager(this));
        adapter = new Adapter();
        list.setAdapter(adapter);

        findViewById(R.id.search).setOnClickListener(v -> search());
        query.setOnEditorActionListener((v, id, e) -> {
            if (id == EditorInfo.IME_ACTION_SEARCH) {
                search();
                return true;
            }
            return false;
        });
        findViewById(R.id.update_all).setOnClickListener(v -> run("upgrade"));
        Distribution distribution = paths.distribution;
        ((android.widget.Button) findViewById(R.id.install_deb)).setText(
                getString(R.string.software_install_file, distribution.packageExtension));
        findViewById(R.id.install_deb).setOnClickListener(v -> {
            String[] types = java.util.Arrays.copyOf(distribution.packageMimeTypes, distribution.packageMimeTypes.length + 1);
            types[types.length - 1] = "application/octet-stream";
            pickPackageFile.launch(types);
        });
        findViewById(R.id.install_appimage).setOnClickListener(v -> pickAppImage.launch(new String[]{"*/*"}));
        findViewById(R.id.install_x86).setOnClickListener(v -> run("x86-support"));
        findViewById(R.id.install_braille).setOnClickListener(v -> run("braille-support"));
        showSupportButtons();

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
    }

    @Override
    protected void onStop() {
        SessionService.removeSoftwareListener(this);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        loader.shutdownNow();
        super.onDestroy();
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
        status.setText(q.isEmpty() ? getString(R.string.software_loading) : getString(R.string.software_searching, q));
        loader.execute(() -> {
            try {
                List<SoftwareSupport.Package> packages = q.isEmpty()
                        ? SoftwareSupport.status(this, paths.distribution.suggested) : SoftwareSupport.search(this, q);
                List<SoftwareSupport.App> apps = SoftwareSupport.apps(this);
                runOnUiThread(() -> {
                    if (gen != generation || isFinishing()) return;
                    show(q, packages, apps);
                });
            } catch (IOException | InterruptedException e) {
                runOnUiThread(() -> status.setText(getString(R.string.software_load_failed, e.getMessage())));
            }
        });
    }

    /** Each support button is shown until what it installs is installed. */
    private void showSupportButtons() {
        findViewById(R.id.install_x86).setVisibility(box64Installed() || !paths.distribution.hasX86Support()
                ? View.GONE : View.VISIBLE);
        findViewById(R.id.install_braille).setVisibility(Braille.installed(paths) ? View.GONE : View.VISIBLE);
    }

    private boolean box64Installed() {
        return new File(paths.rootfs, Proot.BOX64.substring(1)).isFile();
    }

    private void show(String q, List<SoftwareSupport.Package> packages, List<SoftwareSupport.App> apps) {
        rows.clear();
        rows.add(getString(q.isEmpty() ? R.string.software_suggested : R.string.software_results));
        if (packages.isEmpty()) rows.add(new Empty(getString(R.string.software_no_results)));
        rows.addAll(packages);
        rows.add(getString(R.string.software_apps));
        if (apps.isEmpty()) rows.add(new Empty(getString(R.string.software_no_apps)));
        rows.addAll(apps);
        adapter.notifyDataSetChanged();
        status.setText(getString(R.string.software_ready, packages.size(), apps.size()));
    }

    private void onPackage(SoftwareSupport.Package p) {
        MaterialAlertDialogBuilder b = new MaterialAlertDialogBuilder(this)
                .setTitle(p.name)
                .setMessage(p.description)
                .setNegativeButton(R.string.software_cancel, null);
        if (p.installed) b.setPositiveButton(R.string.software_remove, (d, w) -> run("remove", p.name));
        else b.setPositiveButton(R.string.software_install, (d, w) -> run("install", p.name));
        b.show();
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

    private void run(String op, String... args) {
        status.setText(getString(R.string.software_started, op, String.join(" ", args)));
        SessionService.send(this, new Intent(this, SessionService.class)
                .setAction(SessionService.ACTION_SOFTWARE)
                .putExtra(SessionService.EXTRA_SOFTWARE_OP, op)
                .putExtra(SessionService.EXTRA_SOFTWARE_ARGS, args));
    }

    @Override
    public void onSoftwareFinished(String op, String[] args, int exit) {
        runOnUiThread(() -> {
            String what = String.join(" ", args);
            if (op.equals("install-file") || op.equals("appimage-install")) what = new File(what).getName();
            status.setText(exit == 0 ? getString(R.string.software_finished, op, what)
                    : getString(R.string.software_failed, op, what, exit));
            showSupportButtons();
            reload();
        });
    }

    private void onPackageFilePicked(Uri uri) {
        if (uri == null) return;
        File tmp = new File(paths.rootfs, "tmp");
        String extension = paths.distribution.packageExtension;
        String name = "lindeck-" + safeName(uri, "package." + extension);
        // pacman also takes .pkg.tar.xz and other compressions.
        boolean known = name.endsWith("." + extension)
                || (paths.distribution == Distribution.ARCH && name.matches(".*\\.pkg\\.tar(\\.[a-z0-9]+)?"));
        if (!known) name += "." + extension;
        String finalName = name;
        loader.execute(() -> {
            try {
                copy(uri, new File(tmp, finalName));
                runOnUiThread(() -> run("install-file", "/tmp/" + finalName));
            } catch (IOException e) {
                runOnUiThread(() -> status.setText(getString(R.string.software_copy_failed, e.getMessage())));
            }
        });
    }

    private void onAppImagePicked(Uri uri) {
        if (uri == null) return;
        File dir = new File(paths.rootfs, "home/user/Applications");
        String name = safeName(uri, "application.AppImage");
        loader.execute(() -> {
            File target = new File(dir, name);
            try {
                dir.mkdirs();
                copy(uri, target);
            } catch (IOException e) {
                runOnUiThread(() -> status.setText(getString(R.string.software_copy_failed, e.getMessage())));
                return;
            }
            int machine = SoftwareSupport.elfMachine(target);
            if (machine != SoftwareSupport.EM_AARCH64 && machine != SoftwareSupport.EM_X86_64) {
                target.delete();
                runOnUiThread(() -> status.setText(machine == SoftwareSupport.EM_386
                        ? R.string.software_appimage_x86_32 : R.string.software_appimage_not_elf));
                return;
            }
            target.setExecutable(true, false);
            // Software operations run in order: box64 is installed before the AppImage runtime runs.
            boolean needsBox64 = machine == SoftwareSupport.EM_X86_64 && !box64Installed();
            runOnUiThread(() -> {
                if (needsBox64) run("x86-support");
                run("appimage-install", "/home/user/Applications/" + name);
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
            if (row instanceof SoftwareSupport.Package) {
                SoftwareSupport.Package p = (SoftwareSupport.Package) row;
                title.setText(p.installed ? getString(R.string.software_row_installed, p.name) : p.name);
                detail.setText(p.description);
                v.setOnClickListener(x -> onPackage(p));
            } else if (row instanceof SoftwareSupport.App) {
                SoftwareSupport.App a = (SoftwareSupport.App) row;
                title.setText(a.name);
                detail.setText(a.comment);
                v.setOnClickListener(x -> onApp(a));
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
