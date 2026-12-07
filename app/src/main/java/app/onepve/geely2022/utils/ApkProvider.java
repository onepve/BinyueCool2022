package app.onepve.geely2022.utils;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.util.Log;
import java.io.File;
import java.io.FileNotFoundException;

public class ApkProvider extends ContentProvider {
    public static final String AUTHORITY = "app.onepve.geely2022.apk";
    public static final String DEFAULT_APK_NAME = "geelytoolbox_update.apk";
    private static final String TAG = "BinyueCool2022.ApkProvider";

    public static Uri buildApkUri(String fileName) {
        if (fileName == null || fileName.isEmpty()) {
            fileName = DEFAULT_APK_NAME;
        }
        // 文件名本身也要做 URI 编码：否则带 # ? % 或中文的文件名会把 URI 拆坏，openFile 取到错误的名字
        return Uri.parse("content://" + AUTHORITY + "/" + Uri.encode(fileName));
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        // 【2026-12-07 M16】本 Provider 只会被系统安装器读取，任何写模式一律拒绝，
        // 避免被当作「任意文件写入」的后门（配合 manifest 里 exported=false 双重保险）。
        if (mode != null && !"r".equals(mode)) {
            throw new FileNotFoundException("只读 Provider，拒绝写模式: " + mode);
        }
        String name = uri.getLastPathSegment();
        if (name == null || name.contains("..") || name.contains("/") || name.contains("\\")) {
            throw new FileNotFoundException("Invalid filename: " + name);
        }
        if (getContext() == null) {
            throw new FileNotFoundException("Context is null");
        }

        // 只允许下发 .apk：即使有人误传别的文件，也不会被当成可安装包投出去
        if (!name.toLowerCase(java.util.Locale.ROOT).endsWith(".apk")) {
            throw new FileNotFoundException("只提供 APK 文件: " + name);
        }

        // 先查内部缓存目录（安装流程把包拷到这里），再查应用私有外部目录
        File f = new File(getContext().getCacheDir(), name);
        if (!f.exists()) {
            File ext = getContext().getExternalFilesDir(null);
            if (ext != null) {
                File f2 = new File(ext, name);
                if (f2.exists()) {
                    f = f2;
                }
            }
        }

        if (!f.exists() || !f.isFile()) {
            Log.w(TAG, "apk file not found: " + f.getAbsolutePath());
            throw new FileNotFoundException("apk file not found: " + name);
        }

        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        return "application/vnd.android.package-archive";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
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
