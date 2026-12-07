package io.github.aaron_gh.lindeck;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Checks for, downloads and installs LinDeck updates from GitHub releases. */
final class Updater {
    static final String PREF_DEV_BUILDS = "update_dev_builds";
    static final String PREF_AUTO_CHECK = "update_auto_check";
    private static final String PREF_LAST_CHECK = "update_last_check";
    private static final String PREF_LAST_OFFERED = "update_last_offered";
    private static final long CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000;
    private static final String ACTION_STATUS = "io.github.aaron_gh.lindeck.UPDATE_STATUS";

    private static final ExecutorService executor = Executors.newSingleThreadExecutor();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static volatile boolean downloading;

    private Updater() {
    }

    static boolean devBuilds(Context c) {
        return Settings.prefs(c).getBoolean(PREF_DEV_BUILDS, false);
    }

    static boolean autoCheck(Context c) {
        return Settings.prefs(c).getBoolean(PREF_AUTO_CHECK, true);
    }

    /** "Version 0.1.0-dev, build 12". */
    static String versionText(Context c) {
        return c.getString(R.string.update_version, versionName(c), BuildConfig.BUILD_NUMBER);
    }

    static void checkManually(Activity activity) {
        if (Jobs.active("update-check") != null) return;
        check(activity, true);
    }

    /** Checks once a day while automatic checks are on; offers each build once. */
    static void checkAutomatically(Activity activity) {
        SharedPreferences prefs = Settings.prefs(activity);
        if (!autoCheck(activity)) return;
        if (System.currentTimeMillis() - prefs.getLong(PREF_LAST_CHECK, 0) < CHECK_INTERVAL_MS) return;
        check(activity, false);
    }

    private static void check(Activity activity, boolean manual) {
        Context app = activity.getApplicationContext();
        boolean dev = devBuilds(app);
        String agent = "LinDeck/" + versionName(app);
        Jobs.Job job = manual ? Jobs.add("update-check", app.getString(R.string.job_update_check), "") : null;
        executor.execute(() -> {
            if (job != null) Jobs.begin(job);
            UpdateChecker.UpdateInfo update;
            try {
                update = UpdateChecker.check(dev, agent);
            } catch (Exception e) {
                Log.line("Update check failed: " + e);
                Jobs.finish(job, false, app.getString(R.string.update_check_failed));
                return;
            }
            Jobs.finish(job, true, null);
            SharedPreferences prefs = Settings.prefs(app);
            prefs.edit().putLong(PREF_LAST_CHECK, System.currentTimeMillis()).apply();
            UpdateChecker.UpdateInfo found = update;
            main.post(() -> {
                if (found == null) {
                    if (manual) toast(app, R.string.update_up_to_date);
                } else if (manual || found.build > prefs.getInt(PREF_LAST_OFFERED, 0)) {
                    prefs.edit().putInt(PREF_LAST_OFFERED, found.build).apply();
                    if (!activity.isFinishing() && !activity.isDestroyed()) showDialog(activity, found);
                }
            });
        });
    }

    private static void showDialog(Activity activity, UpdateChecker.UpdateInfo update) {
        StringBuilder message = new StringBuilder();
        for (String line : update.changes) message.append(line).append('\n');
        if (SessionService.state() != SessionService.State.IDLE) {
            if (message.length() > 0) message.append('\n');
            message.append(activity.getString(R.string.update_ends_session));
        }
        new MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(R.string.update_available, update.name))
                .setMessage(message.toString().trim())
                .setPositiveButton(R.string.update_install, (d, w) -> install(activity, update))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private static void install(Activity activity, UpdateChecker.UpdateInfo update) {
        Context app = activity.getApplicationContext();
        if (!app.getPackageManager().canRequestPackageInstalls()) {
            toast(app, R.string.update_allow_install);
            activity.startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + app.getPackageName())));
            return;
        }
        if (downloading) {
            toast(app, R.string.update_already_downloading);
            return;
        }
        downloading = true;
        if (SessionService.state() != SessionService.State.IDLE) SessionService.send(app, SessionService.ACTION_STOP);
        Jobs.Job job = Jobs.add("update", app.getString(R.string.job_update_download, update.name), "");
        executor.execute(() -> {
            Jobs.begin(job);
            try {
                File apk = download(app, update, job);
                Jobs.finish(job, true, null);
                installApk(app, apk);
            } catch (WrongSignerException e) {
                Log.line("Update not installed: " + e.getMessage());
                Jobs.finish(job, false, app.getString(R.string.update_wrong_signer));
            } catch (Exception e) {
                Log.line("Update failed: " + e);
                Jobs.finish(job, false, app.getString(R.string.update_download_failed));
            } finally {
                downloading = false;
            }
        });
    }

    private static File download(Context c, UpdateChecker.UpdateInfo update, Jobs.Job job) throws IOException {
        File dir = new File(c.getCacheDir(), "update");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create " + dir);
        File apk = new File(dir, UpdateChecker.APK_NAME);
        String agent = "LinDeck/" + versionName(c);
        try {
            downloadOnce(update.downloadUrl, null, agent, apk, job);
        } catch (IOException e) {
            if (update.apiDownloadUrl == null) throw e;
            downloadOnce(update.apiDownloadUrl, "application/octet-stream", agent, apk, job);
        }
        return apk;
    }

    private static void downloadOnce(String url, String accept, String agent, File out, Jobs.Job job) throws IOException {
        HttpURLConnection conn = UpdateChecker.open(url, agent);
        try {
            if (accept != null) conn.setRequestProperty("Accept", accept);
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) throw new IOException("HTTP " + code + " for " + url);
            long size = conn.getContentLengthLong();
            try (InputStream in = conn.getInputStream(); OutputStream o = new FileOutputStream(out)) {
                byte[] b = new byte[1 << 16];
                long read = 0;
                int n;
                while ((n = in.read(b)) > 0) {
                    o.write(b, 0, n);
                    read += n;
                    if (size > 0) Jobs.within(job, (double) read / size);
                }
            }
        } finally {
            conn.disconnect();
        }
    }

    private static final class WrongSignerException extends IOException {
        WrongSignerException(String message) {
            super(message);
        }
    }

    private static void installApk(Context c, File apk) throws IOException {
        PackageManager pm = c.getPackageManager();
        PackageInfo info = pm.getPackageArchiveInfo(apk.getPath(), PackageManager.GET_SIGNING_CERTIFICATES);
        if (info == null) throw new IOException("The download is not an APK");
        if (!c.getPackageName().equals(info.packageName)) {
            throw new WrongSignerException("The APK is " + info.packageName);
        }
        Signature[] signers = info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners();
        if (signers == null || signers.length == 0) throw new WrongSignerException("The APK has no signer");
        for (Signature s : signers) {
            if (!pm.hasSigningCertificate(c.getPackageName(), s.toByteArray(), PackageManager.CERT_INPUT_RAW_X509)) {
                throw new WrongSignerException("The APK is signed with a different key");
            }
        }
        PackageInstaller installer = pm.getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(c.getPackageName());
        params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        int id = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(id)) {
            try (OutputStream out = session.openWrite(UpdateChecker.APK_NAME, 0, apk.length());
                 InputStream in = new java.io.FileInputStream(apk)) {
                in.transferTo(out);
                session.fsync(out);
            }
            Intent intent = new Intent(c, StatusReceiver.class).setAction(ACTION_STATUS);
            // The installer adds the status to the intent, so it must be mutable.
            PendingIntent status = PendingIntent.getBroadcast(c, id, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
            session.commit(status.getIntentSender());
        } catch (IOException | RuntimeException e) {
            installer.abandonSession(id);
            throw e;
        }
    }

    /** Receives the install session's status. */
    public static final class StatusReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            switch (status) {
                case PackageInstaller.STATUS_PENDING_USER_ACTION: {
                    Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class);
                    if (confirm == null) {
                        toast(context, R.string.update_install_failed);
                        return;
                    }
                    try {
                        context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    } catch (RuntimeException e) {
                        Log.line("Cannot open the install confirmation: " + e);
                        toast(context, R.string.update_install_failed);
                    }
                    break;
                }
                case PackageInstaller.STATUS_SUCCESS:
                    break;
                case PackageInstaller.STATUS_FAILURE_ABORTED:
                    toast(context, R.string.update_install_canceled);
                    break;
                default:
                    Log.line("Update install failed, status " + status + ": "
                            + intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
                    toast(context, R.string.update_install_failed);
            }
        }
    }

    private static String versionName(Context c) {
        try {
            String v = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
            return v == null ? "" : v;
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    private static void toast(Context c, int message) {
        Toast.makeText(c, message, Toast.LENGTH_LONG).show();
    }
}
