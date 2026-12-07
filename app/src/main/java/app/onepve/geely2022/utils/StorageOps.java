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
 * 下载目录、文件大小、存储清理与 APK 校验。
 *
 * <p>由 SystemUtils 按职责拆分而来（2026-12-07）。本类只承载单一职责域，不保留跨域转发门面。
 */
public class StorageOps {

    private static final String TAG = "StorageOps";

    /**
     * 获取工具箱下载目录：/sdcard/Download/
     * 保持系统原生 Download 目录，与 Android DocumentsUI 官方标准最稳契合，
     * 根治深层子目录导致的各类定制车机文件管理闪退与找不到路径问题。
     */
    public static String formatFileSize(long bytes) {
        if (bytes <= 0) return "0 B";
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.CHINA, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.CHINA, "%.2f MB", bytes / (1024.0 * 1024.0));
    }

    public static long getDirSizeBytes(File dir) {
        if (dir == null || !dir.exists()) return 0;
        if (dir.isFile()) return dir.length();
        long size = 0;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                size += (f.isFile() ? f.length() : getDirSizeBytes(f));
            }
        }
        return size;
    }

    public static class CleanDownloadResult {
        public int deletedFiles = 0;
        public long freedBytes = 0;
    }

    public static CleanDownloadResult cleanDownloadDirectory(int mode) {
        CleanDownloadResult result = new CleanDownloadResult();
        try {
            File downloadDir = getAppDownloadDir();
            if (downloadDir == null || !downloadDir.exists()) return result;
            File[] list = downloadDir.listFiles();
            if (list != null) {
                for (File file : list) {
                    String lower = file.getName().toLowerCase();
                    boolean isVoiceProtected = file.isDirectory() && (lower.contains("车载语音自定义") || lower.contains("语音") || lower.contains("voice") || lower.contains("audio") || lower.contains("sound"));
                    if (isVoiceProtected) {
                        // 语音素材专属保护白名单，清理下载目录时永久跳过，防止误删用户自定义音频源素材
                        continue;
                    }
                    if (mode == 1) {
                        result.freedBytes += (file.isFile() ? file.length() : getDirSizeBytes(file));
                        if (FileScan.deleteRecursiveBool(file)) result.deletedFiles++;
                    } else if (mode == 2) {
                        if (file.isDirectory()) {
                            File[] sub = file.listFiles();
                            if (sub == null || sub.length == 0) {
                                if (file.delete()) result.deletedFiles++;
                            } else {
                                if (lower.contains("voice") || lower.contains("audio") || lower.contains("sound") || lower.contains("语音")) {
                                    continue;
                                }
                                for (File sf : sub) {
                                    if (sf.isFile() && (sf.getName().endsWith(".apk") || sf.getName().endsWith(".zip") || sf.getName().endsWith(".tmp"))) {
                                        result.freedBytes += sf.length();
                                        if (sf.delete()) result.deletedFiles++;
                                    }
                                }
                            }
                        } else if (file.isFile()) {
                            result.freedBytes += file.length();
                            if (file.delete()) result.deletedFiles++;
                        }
                    } else if (mode == 3) {
                        if (file.isFile()) {
                            result.freedBytes += file.length();
                            if (file.delete()) result.deletedFiles++;
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        return result;
    }

    public static File getAppDownloadDir() {
        File dir = new File(Environment.getExternalStorageDirectory(), "Download");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    public static void ensureAppDirectories(Context context) {
        try {
            File dir = getAppDownloadDir();
            if (!dir.exists()) dir.mkdirs();
            File customPoolDir = new File(dir, "车载语音自定义");
            if (!customPoolDir.exists()) customPoolDir.mkdirs();

            // 自动平滑迁移历史旧目录 00_车机应用/ 下的文件到 Download/，老版本无缝过渡（纯 Java 极速迁移，不触碰 ADB）
            //
            // 【2026-12-07 修复】原实现完全不检查 renameTo 返回值，迁移循环结束后
            // 直接 FileScan.deleteRecursive(oldDedicatedDir)。renameTo 失败（跨分区、目标重名、
            // 权限不足）时源文件仍在旧目录，随即被递归删除——一次迁移失败即永久丢失
            // 车主 Download/00_车机应用/ 下的全量历史文件。
            // 现改为：逐项校验返回值，任何一项失败即保留旧目录，绝不删除。
            try {
                File oldDedicatedDir = new File(Environment.getExternalStorageDirectory(), "Download/00_车机应用");
                if (oldDedicatedDir.exists() && oldDedicatedDir.isDirectory()) {
                    boolean allMoved = true;
                    File[] oldFiles = oldDedicatedDir.listFiles();
                    if (oldFiles != null) {
                        for (File of : oldFiles) {
                            if (of.isDirectory() && "语音主题包".equals(of.getName())) {
                                // 历史遗留语音主题包迁移至 GeelyPilot/voices/ 物理隔离目录
                                File targetVoiceRoot = new File(Environment.getExternalStorageDirectory(), "GeelyPilot/voices");
                                if (!targetVoiceRoot.exists()) targetVoiceRoot.mkdirs();
                                File[] vfs = of.listFiles();
                                boolean voiceAllMoved = true;
                                if (vfs != null) {
                                    for (File vf : vfs) {
                                        File voiceTarget = new File(targetVoiceRoot, vf.getName());
                                        if (!voiceTarget.exists() && !vf.renameTo(voiceTarget)) {
                                            voiceAllMoved = false;
                                        }
                                    }
                                }
                                // 只有语音包整体搬空才删源目录
                                if (voiceAllMoved) {
                                    of.delete();
                                } else {
                                    allMoved = false;
                                    AppLogger.w("专车语音", "部分文件未能迁移，已保留旧目录：" + of.getAbsolutePath());
                                }
                            } else {
                                File target = new File(dir, of.getName());
                                if (target.exists()) {
                                    // 目标已存在：视为已迁移过，源文件不再重复搬运
                                    continue;
                                }
                                if (!of.renameTo(target)) {
                                    allMoved = false;
                                    AppLogger.w("屏保与主题", "迁移失败已保留源文件：" + of.getAbsolutePath());
                                }
                            }
                        }
                    }
                    // 全部搬空才允许删除旧目录
                    if (allMoved) {
                        FileScan.deleteRecursive(oldDedicatedDir);
                    } else {
                        AppLogger.w("屏保与主题", "存在未迁移文件，已保留旧目录，不执行删除");
                    }
                }
            } catch (Exception e) {
                AppLogger.w("屏保与主题", "迁移过程异常，已保留旧目录：" + e.getMessage());
            }

            if (context != null) {
                android.media.MediaScannerConnection.scanFile(context, new String[]{
                        dir.getAbsolutePath()
                }, null, null);
            }
        } catch (Exception ignored) {}
    }

    public static boolean openFileManager(Context context) {
        return openDocumentsUI(context);
    }

    public static boolean openDocumentsUI(Context context) {

        // Strategy 1: 标准原生 Action VIEW_DOWNLOADS (原生系统下载目录，官方标准最稳入口，绝不闪退)
        try {
            Intent intent = new Intent("android.intent.action.VIEW_DOWNLOADS");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return true;
        } catch (Exception ignored) {
        }

        // Strategy 2: LauncherActivity of DocumentsUI
        try {
            Intent intent = new Intent(Intent.ACTION_MAIN);
            intent.setComponent(new ComponentName("com.android.documentsui", "com.android.documentsui.LauncherActivity"));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return true;
        } catch (Exception ignored) {
        }

        // Strategy 3: View Storage Primary Root
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(Uri.parse("content://com.android.externalstorage.documents/root/primary"), "*/*");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return true;
        } catch (Exception ignored) {
        }

        // Strategy 4: Action OPEN_DOCUMENT with OPENABLE
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return true;
        } catch (Exception ignored) {
        }

        // Strategy 5: FilesActivity direct component
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setComponent(new ComponentName("com.android.documentsui", "com.android.documentsui.files.FilesActivity"));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return true;
        } catch (Exception ignored) {
        }

        // Strategy 5.5: 常见车载/第三方文件管理器探测启动
        String[] altFileManagers = {
            "com.cxinventor.file.extractor",
            "com.estrongs.android.pop",
            "bin.mt.plus",
            "com.ghisler.android.TotalCommander",
            "com.lonelycatgames.Xplore"
        };
        for (String pkg : altFileManagers) {
            try {
                Intent intent = context.getPackageManager().getLaunchIntentForPackage(pkg);
                if (intent != null) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    context.startActivity(intent);
                    return true;
                }
            } catch (Exception ignored) {}
        }

        // Strategy 6: Shell am start fallback
        // 【2026-12-07 修复假成功】原来无条件 return true 且吞掉异常：
        //   executeShell 走的是普通 shell（非 shell uid），am start 拉不起 DocumentsUI，
        //   失败也报成功 —— 调用方据此弹「已打开」，实际什么都没发生。
        // 现在：只有在确认真能起界面时才算成功。
        try {
            String r = PrivilegedExec.executeShell("am start -a android.intent.action.VIEW_DOWNLOADS");
            if (r != null && r.toLowerCase().contains("starting")) {
                return true;
            }
            r = PrivilegedExec.executeShell("am start -n com.android.documentsui/.files.FilesActivity");
            if (r != null && r.toLowerCase().contains("starting")) {
                return true;
            }
        } catch (Exception ignored) {
        }

        return false;
    }

    private static final java.util.Map<String, String> sMd5Cache = new java.util.concurrent.ConcurrentHashMap<>();

    public static String calculateMD5(File file) {
        if (file == null || !file.exists() || !file.isFile() || file.length() == 0) {
            return "";
        }
        try (java.io.InputStream is = new java.io.FileInputStream(file)) {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("MD5");
            byte[] buffer = new byte[16384];
            int read;
            while ((read = is.read(buffer)) > 0) {
                digest.update(buffer, 0, read);
            }
            byte[] md5sum = digest.digest();
            StringBuilder sb = new StringBuilder();
            for (byte b : md5sum) {
                sb.append(String.format("%02x", b & 0xff));
            }
            return sb.toString().toLowerCase(Locale.ROOT);
        } catch (Exception e) {
            Log.w(TAG, "calculateMD5 error: " + e.getMessage());
            return "";
        }
    }
}
