package app.onepve.geely2022.utils;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Environment;
import android.os.StatFs;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 纯文件与文本扫描工具。无业务状态，供各功能域共用，避免跨域循环依赖。
 *
 * <p>由 SystemUtils 按职责拆分而来（2026-12-07）。本类只承载单一职责域，不保留跨域转发门面。
 */
public class FileScan {

    private static final String TAG = "FileScan";

    public static boolean deleteRecursiveBool(File fileOrDirectory) {
        if (fileOrDirectory.isDirectory()) {
            File[] children = fileOrDirectory.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursiveBool(child);
                }
            }
        }
        return fileOrDirectory.delete();
    }

    /** 统计文件里命中任一关键词的行数（一行多词只计 1 次）。 */
    public static int countKeywordLines(File file, String[] keywords) {
        if (file == null || !file.exists() || keywords == null || keywords.length == 0) return 0;
        int count = 0;
        try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.FileReader(file))) {
            String line;
            while ((line = reader.readLine()) != null) {
                for (String k : keywords) {
                    if (line.contains(k)) { count++; break; }
                }
            }
        } catch (Exception ignored) {
        }
        return count;
    }

    public static int countLines(File file) {
        if (file == null || !file.exists()) return 0;
        int count = 0;
        try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.FileReader(file))) {
            while (reader.readLine() != null) count++;
        } catch (Exception ignored) {}
        return count;
    }

    public static int countMatches(File file, String... needles) {
        if (file == null || !file.exists()) return 0;
        int count = 0;
        try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.FileReader(file))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String lower = line.toLowerCase();
                boolean match = true;
                for (String n : needles) {
                    if (n != null && !lower.contains(n.toLowerCase())) {
                        match = false;
                        break;
                    }
                }
                if (match) count++;
            }
        } catch (Exception ignored) {}
        return count;
    }

    public static int countAvailableMatches(File file, String needle) {
        if (file == null || !file.exists() || needle == null) return 0;
        int count = 0;
        String lowerNeedle = needle.toLowerCase();
        try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.FileReader(file))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String lower = line.toLowerCase();
                if (lower.contains(lowerNeedle) && !lower.contains("notavailable") && !lower.contains("status(notavailable)")) {
                    count++;
                }
            }
        } catch (Exception ignored) {}
        return count;
    }

    public static void deleteRecursive(File fileOrDirectory) {
        if (fileOrDirectory.isDirectory()) {
            File[] children = fileOrDirectory.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursive(child);
                }
            }
        }
        fileOrDirectory.delete();
    }

    public static boolean copyFile(File src, File dst) {
        if (src == null || dst == null || !src.exists()) return false;
        try (java.io.InputStream in = new java.io.FileInputStream(src);
             java.io.OutputStream out = new java.io.FileOutputStream(dst)) {
            byte[] buf = new byte[32 * 1024];
            int len;
            while ((len = in.read(buf)) > 0) {
                out.write(buf, 0, len);
            }
            return true;
        } catch (Exception e) {
            Log.e(TAG, "copyFile failed: " + e.getMessage());
            return false;
        }
    }
}
