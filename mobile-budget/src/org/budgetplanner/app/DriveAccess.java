package org.budgetplanner.app;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

final class DriveAccess {
    static boolean isDriveUri(Uri uri) {
        if (uri == null || !"content".equals(uri.getScheme())) return false;
        String authority = uri.getAuthority();
        if (authority == null) return false;
        int profile = authority.indexOf('@');
        if (profile >= 0) authority = authority.substring(profile + 1);
        return authority.equals("com.google.android.apps.docs") ||
                authority.startsWith("com.google.android.apps.docs.");
    }

    static boolean hasGrant(ContentResolver resolver, Uri uri, boolean writable) {
        if (!isDriveUri(uri)) return false;
        for (UriPermission permission : resolver.getPersistedUriPermissions()) {
            if (permission.getUri().equals(uri) && permission.isReadPermission() &&
                    (!writable || permission.isWritePermission())) return true;
        }
        return false;
    }

    static void choose(Activity activity, int request, boolean writable) {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION |
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION |
                        (writable ? Intent.FLAG_GRANT_WRITE_URI_PERMISSION : 0));
        activity.startActivityForResult(pick, request);
    }

    static String fileName(ContentResolver resolver, Uri uri) throws IOException {
        try (Cursor cursor = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (cursor == null || !cursor.moveToFirst()) throw new IOException("Drive file unavailable.");
            return cursor.getString(0);
        }
    }

    static JSONObject readBudget(ContentResolver resolver, Uri uri) throws Exception {
        try (InputStream input = resolver.openInputStream(uri)) {
            if (input == null) throw new IOException("Drive file unavailable.");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (bytes.size() + count > 4 * 1024 * 1024) throw new IOException("Budget file is too large.");
                bytes.write(buffer, 0, count);
            }
            return BudgetData.parse(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
        }
    }

    static void writeBudget(ContentResolver resolver, Uri uri, JSONObject data) throws Exception {
        byte[] bytes = BudgetData.pretty(data).getBytes(StandardCharsets.UTF_8);
        try (OutputStream output = resolver.openOutputStream(uri, "wt")) {
            if (output == null) throw new IOException("Drive did not provide a writable file.");
            output.write(bytes);
            output.flush();
        }
    }
}
