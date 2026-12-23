package org.budgetplanner.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.os.Bundle;
import android.widget.Toast;

/** Receives the system's status for the app's own verified APK installation session. */
public final class UpdateResultActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        Intent result = getIntent();
        if (result == null || !AppUpdates.INSTALL_RESULT.equals(result.getAction()) ||
                !result.hasExtra(PackageInstaller.EXTRA_STATUS)) {
            finish();
            return;
        }

        SharedPreferences prefs = getSharedPreferences("budget-planner", MODE_PRIVATE);
        int sessionId = result.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
        if (sessionId < 0 || sessionId != prefs.getInt(AppUpdates.INSTALL_SESSION, -1)) {
            finish();
            return;
        }

        int status = result.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirmation = Build.VERSION.SDK_INT >= 33 ?
                    result.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class) :
                    (Intent) result.getParcelableExtra(Intent.EXTRA_INTENT);
            try {
                if (confirmation == null) throw new IllegalStateException("Android did not provide an install confirmation.");
                startActivity(confirmation);
                finish();
            } catch (Exception error) {
                showFailure("Could not open Android's install confirmation.\n" + error.getMessage());
            }
            return;
        }

        prefs.edit().remove(AppUpdates.INSTALL_SESSION).commit();
        if (status == PackageInstaller.STATUS_SUCCESS) {
            UpdateFileProvider.updateFile(this).delete();
            Toast.makeText(this, "Budget Planner updated.", Toast.LENGTH_SHORT).show();
            startActivity(new Intent(this, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            finish();
            return;
        }

        StringBuilder detail = new StringBuilder(explanation(status));
        String message = result.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        if (message != null && !message.isEmpty()) detail.append("\n\nAndroid: ").append(message);
        String blockingPackage = result.getStringExtra(PackageInstaller.EXTRA_OTHER_PACKAGE_NAME);
        if (blockingPackage != null && !blockingPackage.isEmpty())
            detail.append("\n\nRelated package: ").append(blockingPackage);
        detail.append("\n\nYou can tap Update to retry after resolving the issue.");
        showFailure(detail.toString());
    }

    private String explanation(int status) {
        switch (status) {
            case PackageInstaller.STATUS_FAILURE_BLOCKED:
                return "Android's security verification or device policy blocked the update.";
            case PackageInstaller.STATUS_FAILURE_ABORTED:
                return "The Android installation was canceled or aborted.";
            case PackageInstaller.STATUS_FAILURE_CONFLICT:
                return "Android detected a conflict with an installed package.";
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE:
                return "Android reported that the APK is incompatible with this device.";
            case PackageInstaller.STATUS_FAILURE_INVALID:
                return "Android rejected the package as invalid.";
            case PackageInstaller.STATUS_FAILURE_STORAGE:
                return "Android reported an installation storage problem.";
            case PackageInstaller.STATUS_FAILURE_TIMEOUT:
                return "Android's installation request timed out.";
            default:
                return "Android could not complete the installation (status " + status + ").";
        }
    }

    private void showFailure(String detail) {
        new AlertDialog.Builder(this).setTitle("Update not installed").setMessage(detail)
                .setPositiveButton("Back to Budget Planner", (dialog, which) -> finish())
                .setOnCancelListener(dialog -> finish()).show();
    }
}
