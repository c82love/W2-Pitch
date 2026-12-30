package com.w2.pitch;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Hands the downloaded update file to the system installer, and test-recording zips
 * (content://com.w2.pitch.apk/export/NAME.zip) to the share sheet. Read only, and only
 * with the permission the app grants for one share.
 */
public final class ApkProvider extends ContentProvider {

    static final String AUTHORITY = "com.w2.pitch.apk";
    static final Uri URI = Uri.parse("content://" + AUTHORITY + "/update.apk");
    static final String MIME = "application/vnd.android.package-archive";

    static File file(android.content.Context c) {
        return new File(new File(c.getCacheDir(), "updates"), "update.apk");
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    static File exportDir(android.content.Context c) {
        return new File(c.getCacheDir(), "export");
    }

    static Uri exportUri(File zip) {
        return Uri.parse("content://" + AUTHORITY + "/export/" + zip.getName());
    }

    /** The file this address stands for: only update.apk or a zip made in the export folder. */
    private File fileFor(Uri uri) throws FileNotFoundException {
        java.util.List<String> seg = uri.getPathSegments();
        if (seg.size() == 2 && "export".equals(seg.get(0))) {
            String name = seg.get(1);
            if (!name.matches("[A-Za-z0-9._-]+\\.zip") || name.contains("..")) throw new FileNotFoundException();
            return new File(exportDir(getContext()), name);
        }
        return file(getContext());
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File f = fileFor(uri);
        if (!f.exists()) throw new FileNotFoundException();
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        File f;
        try {
            f = fileFor(uri);
        } catch (FileNotFoundException e) {
            return null;
        }
        boolean zip = f.getName().endsWith(".zip");
        MatrixCursor c = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        c.addRow(new Object[]{zip ? f.getName() : "W2-Ballpark-update.apk", f.length()});
        return c;
    }

    @Override
    public String getType(Uri uri) {
        return uri.getPath() != null && uri.getPath().endsWith(".zip") ? "application/zip" : MIME;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
