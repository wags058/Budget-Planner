package org.budgetplanner.app;

import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.HashSet;
import java.util.concurrent.ExecutorService;

final class AppUpdates {
    static final int PICK_APK = 502, INSTALL_SETTINGS = 503;
    private static final String APK_PREF = "apk-uri";
    static final String INSTALL_SESSION = "update-install-session";
    static final String INSTALL_RESULT = "org.budgetplanner.app.INSTALL_RESULT";
    private final MainActivity activity;
    private final SharedPreferences prefs;
    private final ExecutorService io;
    private boolean busy;

    AppUpdates(MainActivity activity, SharedPreferences prefs, ExecutorService io) {
        this.activity = activity;
        this.prefs = prefs;
        this.io = io;
    }

    void check() {
        if (busy) return;
        String saved = prefs.getString(APK_PREF, null);
        Uri uri = saved == null ? null : Uri.parse(saved);
        if (DriveAccess.hasGrant(activity.getContentResolver(), uri, false)) inspect(uri, false);
        else new AlertDialog.Builder(activity).setTitle("Connect app updates")
                .setMessage("Choose Budget Planner.apk in your own Google Drive folder. Future taps of Update can install the latest signed version.")
                .setPositiveButton("Choose APK", (d,w) -> choose()).setNegativeButton("Later", null).show();
    }

    void choose() {
        try { DriveAccess.choose(activity, PICK_APK, false); }
        catch (Exception error) { activity.toast("File picker unavailable."); }
    }

    boolean result(int request, int result, Intent intent) {
        if (request == INSTALL_SETTINGS) {
            if (Build.VERSION.SDK_INT < 26 || activity.getPackageManager().canRequestPackageInstalls()) install();
            return true;
        }
        if (request != PICK_APK) return false;
        if (result != android.app.Activity.RESULT_OK || intent == null || intent.getData() == null) return true;
        Uri uri = intent.getData();
        if (!DriveAccess.isDriveUri(uri)) {
            activity.toast("Choose the APK inside Google Drive.");
            return true;
        }
        try { activity.getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION); }
        catch (SecurityException ignored) {}
        inspect(uri, DriveAccess.hasGrant(activity.getContentResolver(), uri, false));
        return true;
    }

    private void inspect(Uri uri, boolean remember) {
        if (busy) return;
        busy = true;
        activity.toast("Checking app version…");
        io.execute(() -> {
            File temp = null;
            try {
                temp = File.createTempFile("budget-update-", ".apk", activity.getCacheDir());
                try (InputStream input = activity.getContentResolver().openInputStream(uri);
                     FileOutputStream output = new FileOutputStream(temp)) {
                    if (input == null) throw new Exception("Drive APK unavailable.");
                    byte[] buffer = new byte[8192];
                    long total = 0;
                    int length;
                    while ((length = input.read(buffer)) != -1) {
                        total += length;
                        if (total > 80L * 1024 * 1024) throw new Exception("APK is too large.");
                        output.write(buffer, 0, length);
                    }
                }
                PackageInfo installed = installed();
                PackageInfo candidate = verified(temp, installed);
                if (remember) prefs.edit().putString(APK_PREF, uri.toString()).commit();
                if (code(candidate) <= code(installed)) {
                    finish(() -> activity.toast("Budget Planner is up to date."));
                    return;
                }
                File destination = UpdateFileProvider.updateFile(activity);
                if (destination.exists() && !destination.delete()) throw new Exception("Could not replace cached update.");
                if (!temp.renameTo(destination)) throw new Exception("Could not cache the verified update.");
                finish(() -> new AlertDialog.Builder(activity)
                        .setTitle("Budget Planner " + candidate.versionName + " available")
                        .setMessage("Install the verified update? Your linked budget and saved edits will be retained.")
                        .setPositiveButton("Install update", (d,w) -> install())
                        .setNegativeButton("Later", null).show());
            } catch (Exception error) {
                finish(() -> new AlertDialog.Builder(activity).setTitle("Update check failed")
                        .setMessage(String.valueOf(error.getMessage()))
                        .setPositiveButton("Choose APK again", (d,w) -> choose())
                        .setNegativeButton("Close", null).show());
            } finally { if (temp != null && temp.exists()) temp.delete(); }
        });
    }

    private void finish(Runnable action) {
        activity.runOnUiThread(() -> {
            busy = false;
            if (!activity.isFinishing() && !activity.isDestroyed()) action.run();
        });
    }

    private PackageInfo installed() throws Exception {
        return activity.getPackageManager().getPackageInfo(activity.getPackageName(), flags());
    }

    private int flags() {
        return Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
    }

    private PackageInfo verified(File file, PackageInfo installed) throws Exception {
        PackageInfo candidate = activity.getPackageManager().getPackageArchiveInfo(file.getAbsolutePath(), flags());
        if (candidate == null || !activity.getPackageName().equals(candidate.packageName))
            throw new Exception("The selected file is not Budget Planner.");
        Signature[] expected = signatures(installed), actual = signatures(candidate);
        if (expected == null || actual == null || expected.length == 0 ||
                !new HashSet<>(Arrays.asList(expected)).equals(new HashSet<>(Arrays.asList(actual))))
            throw new Exception("The selected update has a different signing certificate.");
        return candidate;
    }

    private Signature[] signatures(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ?
                (info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners()) : info.signatures;
    }

    private long code(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    private void install() {
        if (busy) return;
        if (Build.VERSION.SDK_INT >= 26 && !activity.getPackageManager().canRequestPackageInstalls()) {
            new AlertDialog.Builder(activity).setTitle("Allow Budget Planner updates")
                    .setMessage("Android requires permission to install the signed update from this app. Enable it, then return.")
                    .setPositiveButton("Open settings", (d,w) -> {
                        try { activity.startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + activity.getPackageName())), INSTALL_SETTINGS); }
                        catch (Exception e) { activity.toast("Installation settings unavailable."); }
                    }).setNegativeButton("Cancel", null).show();
            return;
        }
        busy = true;
        activity.toast("Preparing verified update…");
        io.execute(() -> {
            PackageInstaller installer = activity.getPackageManager().getPackageInstaller();
            int sessionId = -1;
            PendingIntent callback = null;
            try {
                File file = UpdateFileProvider.updateFile(activity);
                PackageInfo current = installed();
                PackageInfo candidate = verified(file, current);
                if (code(candidate) <= code(current)) throw new Exception("No newer update available.");

                // A new user-confirmed attempt replaces any unfinished session from this app.
                for (PackageInstaller.SessionInfo old : installer.getMySessions()) {
                    if (current.packageName.equals(old.getAppPackageName())) {
                        try { installer.abandonSession(old.getSessionId()); }
                        catch (IllegalStateException ignored) {}
                    }
                }
                PackageInstaller.SessionParams params =
                        new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                params.setAppPackageName(current.packageName);
                params.setSize(file.length());
                if (Build.VERSION.SDK_INT >= 31)
                    params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
                if (Build.VERSION.SDK_INT >= 33)
                    params.setPackageSource(PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE);
                sessionId = installer.createSession(params);
                if (!prefs.edit().putInt(INSTALL_SESSION, sessionId).commit())
                    throw new Exception("Could not record the installation session.");
                Intent result = new Intent(activity, UpdateResultActivity.class)
                        .setAction(INSTALL_RESULT)
                        .putExtra(PackageInstaller.EXTRA_SESSION_ID, sessionId);
                int pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT;
                if (Build.VERSION.SDK_INT >= 31) pendingFlags |= PendingIntent.FLAG_MUTABLE;
                callback = PendingIntent.getActivity(activity, sessionId, result, pendingFlags);
                try (PackageInstaller.Session session = installer.openSession(sessionId)) {
                    try (InputStream input = new FileInputStream(file);
                         OutputStream output = session.openWrite("base.apk", 0, file.length())) {
                        byte[] buffer = new byte[8192];
                        int length;
                        while ((length = input.read(buffer)) != -1) output.write(buffer, 0, length);
                        session.fsync(output);
                    }
                    session.commit(callback.getIntentSender());
                }
                finish(() -> activity.toast("Follow Android's install confirmation."));
            } catch (Exception error) {
                if (callback != null) callback.cancel();
                if (sessionId >= 0) {
                    try { installer.abandonSession(sessionId); } catch (Exception ignored) {}
                    if (prefs.getInt(INSTALL_SESSION, -1) == sessionId)
                        prefs.edit().remove(INSTALL_SESSION).commit();
                }
                finish(() -> new AlertDialog.Builder(activity).setTitle("Could not prepare update")
                        .setMessage(String.valueOf(error.getMessage()))
                        .setPositiveButton("Retry", (d,w) -> install()).setNegativeButton("Close", null).show());
            }
        });
    }
}
