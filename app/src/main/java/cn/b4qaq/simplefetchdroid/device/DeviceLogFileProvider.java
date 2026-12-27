package cn.b4qaq.simplefetchdroid.device;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * 只读分享已拉取的设备日志（纯 Android Framework，不依赖 androidx.core）。
 * URI 形如 content://<包名>.device_logs/<文件名>；仅允许 filesDir/device_logs 下的直接子文件。
 */
public final class DeviceLogFileProvider extends ContentProvider {

    public static Uri uriFor(File file) {
        return new Uri.Builder()
                .scheme("content")
                .authority("cn.b4qaq.simplefetchdroid.device_logs")
                .path(file.getName())
                .build();
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String name = uri.getLastPathSegment();
        if (name == null || name.isEmpty() || name.contains("/") || name.contains("\\")
                || name.contains("..")) {
            throw new FileNotFoundException("非法文件名");
        }
        File dir = new File(getContext().getFilesDir(), "device_logs");
        File f = new File(dir, name);
        if (!f.isFile()) throw new FileNotFoundException(name);
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    public static String getTypeFor(String name) {
        if (name == null) return "application/octet-stream";
        String lower = name.toLowerCase(java.util.Locale.US);
        if (lower.endsWith(".tar.gz") || lower.endsWith(".tgz") || lower.endsWith(".gz")) return "application/gzip";
        if (lower.endsWith(".zip")) return "application/zip";
        if (lower.endsWith(".log") || lower.endsWith(".txt")) return "text/plain";
        return "application/octet-stream";
    }

    @Override
    public String getType(Uri uri) {
        return getTypeFor(uri.getLastPathSegment());
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { return 0; }
}
