package dev.miums.verifier.provider;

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
 * Private read-only ContentProvider serving exported Markdown report files
 * strictly from files/exports/ for Android share intents.
 */
public final class ExportProvider extends ContentProvider {

    public static final String AUTHORITY = "dev.miums.verifier.export";
    public static final String EXPORT_DIR = "exports";
    public static final String MIME_MARKDOWN = "text/markdown";

    @Override
    public boolean onCreate() {
        return true;
    }

    private File resolveSafeFile(Uri uri) throws FileNotFoundException {
        Context ctx = getContext();
        if (ctx == null || uri == null) {
            throw new FileNotFoundException("invalid uri");
        }
        String name = uri.getLastPathSegment();
        if (name == null || name.isEmpty()
                || name.contains("/") || name.contains("\\") || name.contains("..")
                || !name.endsWith(".md")) {
            throw new FileNotFoundException("invalid export filename");
        }
        File dir = new File(ctx.getFilesDir(), EXPORT_DIR);
        File target = new File(dir, name);
        try {
            String dirCanon = dir.getCanonicalPath() + File.separator;
            String targetCanon = target.getCanonicalPath();
            if (!targetCanon.startsWith(dirCanon)) {
                throw new FileNotFoundException("path traversal rejected");
            }
        } catch (FileNotFoundException e) {
            throw e;
        } catch (Throwable t) {
            throw new FileNotFoundException("canonical path check failed");
        }
        if (!target.isFile()) {
            throw new FileNotFoundException("file not found: " + name);
        }
        return target;
    }

    @Override
    public String getType(Uri uri) {
        return MIME_MARKDOWN;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        File file;
        try {
            file = resolveSafeFile(uri);
        } catch (FileNotFoundException e) {
            return null;
        }
        String[] cols = projection != null && projection.length > 0
                ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor cursor = new MatrixCursor(cols, 1);
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) {
                row[i] = file.getName();
            } else if (OpenableColumns.SIZE.equals(cols[i])) {
                row[i] = file.length();
            } else {
                row[i] = null;
            }
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (mode != null && !mode.equals("r")) {
            throw new SecurityException("read-only provider");
        }
        File file = resolveSafeFile(uri);
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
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
