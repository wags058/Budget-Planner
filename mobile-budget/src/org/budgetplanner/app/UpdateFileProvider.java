package org.budgetplanner.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/** Grants the system package installer temporary read access to a verified APK. */
public final class UpdateFileProvider extends ContentProvider {
    static File updateFile(Context context) {
        return new File(context.getCacheDir(), "budget-planner-update.apk");
    }

    @Override public boolean onCreate() {
        return true;
    }

    private boolean isUpdateUri(Uri uri) {
        return uri != null
                && (getContext().getPackageName() + ".updates").equals(uri.getAuthority())
                && "/update.apk".equals(uri.getPath());
    }

    @Override public String getType(Uri uri) {
        return isUpdateUri(uri) ? "application/vnd.android.package-archive" : null;
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection,
                                  String[] selectionArgs, String sortOrder) {
        if (!isUpdateUri(uri)) throw new IllegalArgumentException("Unknown update URI.");
        File file = updateFile(getContext());
        String[] columns = projection == null
                ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}
                : projection;
        MatrixCursor cursor = new MatrixCursor(columns, 1);
        if (file.isFile()) {
            Object[] row = new Object[columns.length];
            for (int i = 0; i < columns.length; i++) {
                if (OpenableColumns.DISPLAY_NAME.equals(columns[i])) row[i] = "Budget Planner.apk";
                if (OpenableColumns.SIZE.equals(columns[i])) row[i] = file.length();
            }
            cursor.addRow(row);
        }
        return cursor;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!isUpdateUri(uri) || !"r".equals(mode)) throw new FileNotFoundException("Unknown or read-only update URI.");
        return ParcelFileDescriptor.open(updateFile(getContext()), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Read only.");
    }

    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException("Read only.");
    }

    @Override public int delete(Uri uri, String selection, String[] args) {
        throw new UnsupportedOperationException("Read only.");
    }
}
