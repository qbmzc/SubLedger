package com.subledger.mobile;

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

/**
 * Hands the camera app one file to write a photo into ({@code cache/capture/photo.jpg}), through a
 * {@code content://} URI with a temporary grant: the framework's stand-in for AndroidX's
 * FileProvider. Not exported; nothing else can reach it without the grant.
 */
public final class CaptureProvider extends ContentProvider {
    static final String AUTHORITY = "com.subledger.mobile.capture";
    private static final String NAME = "photo.jpg";

    static Uri uri() {
        return Uri.parse("content://" + AUTHORITY + "/" + NAME);
    }

    /** The photo file; deleted before each capture so a cancelled one leaves nothing behind. */
    static File file(Context context) {
        File folder = new File(context.getCacheDir(), "capture");
        folder.mkdirs();
        return new File(folder, NAME);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    private File target(Uri uri) throws FileNotFoundException {
        if (!NAME.equals(uri.getLastPathSegment()) || uri.getPathSegments().size() != 1) {
            throw new FileNotFoundException(uri.toString());
        }
        return file(getContext());
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        return ParcelFileDescriptor.open(target(uri), ParcelFileDescriptor.parseMode(mode));
    }

    @Override
    public String getType(Uri uri) {
        return "image/jpeg";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        File file;
        try {
            file = target(uri);
        } catch (FileNotFoundException ex) {
            return null;
        }
        String[] columns = projection != null ? projection : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        Object[] values = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(columns[i])) {
                values[i] = "拍照.jpg";
            } else if (OpenableColumns.SIZE.equals(columns[i])) {
                values[i] = file.length();
            }
        }
        MatrixCursor cursor = new MatrixCursor(columns, 1);
        cursor.addRow(values);
        return cursor;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }
}
