package app.onepve.geely2022.utils;

import android.annotation.SuppressLint;
import android.content.Context;
import app.onepve.geely2022.MainActivity;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileFilter;
import java.util.ArrayList;
import java.util.List;
import app.onepve.geely2022.utils.StorageOps;

/**
 * 兔子时钟半自动向导管理器 (Co-Pilot HUD)
 * 负责后台打包伪装注入、前台半自动悬浮向导挂起与重启车机触发。
 * 全程 100% 纯文字与 0 Emoji，支持无死锁常驻悬浮向导。
 */
public class AutoPilotManager {

    private static final String TAG = "AutoPilotManager";
    private static AutoPilotManager instance;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private WindowManager windowManager;
    private View hudOverlayView;

    private Thread workerThread;
    private Runnable delayedCommitRunnable;
    private Runnable countdownRunnable;
    private volatile boolean isRunning = false;
    private volatile boolean isCancelled = false;

    public interface AutoPilotCallback {
        void onSuccess(String apkName);
        void onError(String error);
    }

    public static synchronized AutoPilotManager getInstance() {
        if (instance == null) {
            instance = new AutoPilotManager();
        }
        return instance;
    }

    private AutoPilotManager() {}

    public boolean isRunning() {
        return isRunning;
    }

    public static void ensureOverlayPermission(Context context) {
        if (context == null) return;
        // 遵循系统权限规范：悬浮窗权限由车主通过系统设置界面授权，不再后台静默调用 ADB
    }

    public synchronized void startAutoInject(final Context context, final File targetApk) {
        startAutoInject(context, targetApk, null);
    }

    public synchronized void startAutoInject(final Context context, final File targetApk, final AutoPilotCallback callback) {
        if (isRunning) {
            Toast.makeText(context, "半自动向导已在运行中...", Toast.LENGTH_SHORT).show();
            return;
        }

        if (targetApk == null || !targetApk.exists() || targetApk.length() == 0) {
            Toast.makeText(context, "未找到有效的 APK 安装包，请先下载！", Toast.LENGTH_SHORT).show();
            if (callback != null) callback.onError("未找到有效的 APK 安装包");
            return;
        }

        try {
            android.content.SharedPreferences prefs = context.getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
            boolean currentPref = prefs.getBoolean("autostart_enabled", false);
            prefs.edit()
                    .putBoolean("saved_user_autostart_pref", currentPref)
                    .putBoolean("temp_autostart_for_rabbit", true)
                    .apply();
        } catch (Exception ignored) {}

        isRunning = true;
        isCancelled = false;

        // 确保悬浮窗权限
        ensureOverlayPermission(context);

        // 启动后台线程执行注入与向导挂起
        workerThread = new Thread(new Runnable() {
            @Override
            public void run() {
                executeSemiAutoPipeline(context, targetApk, callback);
            }
        });
        workerThread.start();
    }

    /**
     * 供 MainActivity 的进度弹窗按钮调起：
     * 临时主题包已由 MainActivity 提前打包好（clock.rabbit.xtz.tmp），
     * 此方法只负责：调起主题中心 + 30秒后提交替换。
     */
    public synchronized void scheduleThemeCenterAndCommit(final Context context) {
        if (isRunning) {
            Toast.makeText(context, "半自动向导已在运行中...", Toast.LENGTH_SHORT).show();
            return;
        }
        isRunning = true;
        isCancelled = false;
        ensureOverlayPermission(context);

        final File stagedXtz = new File(
            android.os.Environment.getExternalStorageDirectory(), "XUI/theme/clock.rabbit.xtz.tmp");
        if (!stagedXtz.exists() || stagedXtz.length() < 10 * 1024) {
            isRunning = false;
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(context, "临时主题包不存在，请重新操作！", Toast.LENGTH_LONG).show();
                }
            });
            return;
        }

        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (isCancelled) { isRunning = false; return; }
                boolean opened = ThemePatcher.openRabbitThemeSetting(context);
                if (!opened) {
                    Toast.makeText(context, "【向导已启动】请在 30 秒内打开主题中心，进入【屏保时钟 ➔ 兔子时钟】等待...", Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(context, "【向导已启动】请在 30 秒内进入【屏保时钟 ➔ 兔子时钟】等待...", Toast.LENGTH_LONG).show();
                }

                delayedCommitRunnable = new Runnable() {
                    @Override
                    public void run() {
                        if (isCancelled) { isRunning = false; return; }
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                final boolean ok = ThemePatcher.commitStagedRabbitTheme(context, null, stagedXtz);
                                mainHandler.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        isRunning = false;
                                        if (ok) {
                                            Toast.makeText(context, "【注入就绪】请点击【应用】使兔子时钟主题生效！", Toast.LENGTH_LONG).show();
                                        } else {
                                            Toast.makeText(context, "主题替换失败，请重新打开一次车机主题界面即可恢复原厂时钟", Toast.LENGTH_LONG).show();
                                        }
                                    }
                                });
                            }
                        }).start();
                    }
                };
                mainHandler.postDelayed(delayedCommitRunnable, 30000);
            }
        });
    }

    public synchronized void cancel(Context context) {
        isCancelled = true;
        isRunning = false;
        if (workerThread != null) {
            workerThread.interrupt();
        }
        if (delayedCommitRunnable != null) {
            mainHandler.removeCallbacks(delayedCommitRunnable);
            delayedCommitRunnable = null;
        }
        if (countdownRunnable != null) {
            mainHandler.removeCallbacks(countdownRunnable);
            countdownRunnable = null;
        }
        // 【2026-12-07】原 hideHudOverlay() 调用已移除：
        //   该方法连同其重启按钮界面（showHudOverlay）在上一轮已整体删除，
        //   车主确认车机长按音量键可硬重启，助手不再提供重启相关操作。
        if (context != null) {
            try {
                android.content.SharedPreferences prefs = context.getSharedPreferences("rabbit_theme_prefs", Context.MODE_PRIVATE);
                prefs.edit().putBoolean("pending_install_after_reboot", false).apply();
            } catch (Exception ignored) {}

            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(context, "已退出半自动安装向导", Toast.LENGTH_SHORT).show();
                }
            });
        }
    }

    private void executeSemiAutoPipeline(final Context context, final File targetApk, final AutoPilotCallback callback) {
        try {
            // Step 1: 先在后台准备打包临时伪装文件，不立即覆盖目标，避开原厂主题管理器启动自愈覆写
            final File stagedXtz = ThemePatcher.buildRabbitThemeToTemp(context, targetApk);
            if (stagedXtz == null || !stagedXtz.exists()) {
                isRunning = false;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(context, "兔子时钟打包写入失败，请检查机身存储权限！", Toast.LENGTH_LONG).show();
                        if (callback != null) callback.onError("兔子时钟打包写入失败");
                    }
                });
                return;
            }

            if (isCancelled) {
                if (stagedXtz.exists()) stagedXtz.delete();
                isRunning = false;
                return;
            }

            // Step 2: 调起原厂主题中心，并给予车主 20 秒进入兔子时钟详情页的时间
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (isCancelled) {
                        if (stagedXtz.exists()) stagedXtz.delete();
                        isRunning = false;
                        return;
                    }

                    boolean opened = ThemePatcher.openRabbitThemeSetting(context);
                    if (!opened) {
                        Toast.makeText(context, "【向导已启动】请在 30 秒内打开主题中心，进入【屏保时钟 ➔ 兔子时钟】等待...", Toast.LENGTH_LONG).show();
                    } else {
                        Toast.makeText(context, "【向导已启动】已打开主题中心，请在 30 秒内点击【屏保时钟】进入【兔子时钟】等待...", Toast.LENGTH_LONG).show();
                    }

                    // 启动 30 秒延迟覆盖定时器
                    delayedCommitRunnable = new Runnable() {
                        @Override
                        public void run() {
                            if (isCancelled) {
                                if (stagedXtz.exists()) stagedXtz.delete();
                                isRunning = false;
                                return;
                            }

                            new Thread(new Runnable() {
                                @Override
                                public void run() {
                                    final boolean ok = ThemePatcher.commitStagedRabbitTheme(context, targetApk, stagedXtz);
                                    isRunning = false;
                                    mainHandler.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            if (ok) {
                                                Toast.makeText(context, "【注入就绪】兔子主题已成功覆盖！请立即点击屏幕下方的【应用】，应用后返回助手重启车机！", Toast.LENGTH_LONG).show();
                                                if (callback != null) {
                                                    callback.onSuccess(targetApk.getName());
                                                }
                                            } else {
                                                Toast.makeText(context, "兔子主题覆盖写入失败，请重新打开一次车机主题界面即可恢复原厂时钟", Toast.LENGTH_LONG).show();
                                                if (callback != null) {
                                                    callback.onError("覆盖失败");
                                                }
                                            }
                                        }
                                    });
                                }
                            }).start();
                        }
                    };
                    mainHandler.postDelayed(delayedCommitRunnable, 30000);
                }
            });

        } catch (Exception e) {
            Log.e(TAG, "SemiAuto pipeline error: " + e.getMessage(), e);
            isRunning = false;
            final String errMsg = e.getMessage();
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(context, "向导流程异常: " + errMsg, Toast.LENGTH_LONG).show();
                    if (callback != null) callback.onError("流程异常: " + errMsg);
                }
            });
        }
    }


    /**
     * 全盘广度扫描车机 APK 安装包：涵盖 Download 目录、子目录、机身根目录及外接 U 盘，不做应用类型过滤
     */
    public static List<File> scanDownloadedApks(Context context) {
        List<File> list = new ArrayList<>();
        try {
            List<File> searchDirs = new ArrayList<>();
            File sdcard = Environment.getExternalStorageDirectory();
            if (sdcard != null && sdcard.exists()) {
                searchDirs.add(sdcard); // 机身根目录 (/sdcard)
                searchDirs.add(new File(sdcard, "Download"));
                searchDirs.add(new File(sdcard, "Downloads"));
                searchDirs.add(new File(sdcard, "Download/00_车机应用"));
                searchDirs.add(new File(sdcard, "Download/!车机应用"));
                searchDirs.add(new File(sdcard, "Download/browser"));
                searchDirs.add(new File(sdcard, "Download/Browser"));
                searchDirs.add(new File(sdcard, "browser/download"));
                searchDirs.add(new File(sdcard, "Browser/Download"));
                searchDirs.add(new File(sdcard, "UCDownloads"));
            }

            File appDl = StorageOps.getAppDownloadDir();
            if (appDl != null && !searchDirs.contains(appDl)) {
                searchDirs.add(appDl);
            }

            if (context != null) {
                try {
                    File extFiles = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                    if (extFiles != null && extFiles.exists() && !searchDirs.contains(extFiles)) {
                        searchDirs.add(extFiles);
                    }
                } catch (Exception ignored) {}
            }

            // 扫描外置 U 盘路径 (/storage/xxx, /mnt/media_rw/xxx)
            try {
                File storageRoot = new File("/storage");
                if (storageRoot.exists() && storageRoot.isDirectory()) {
                    File[] mounts = storageRoot.listFiles();
                    if (mounts != null) {
                        for (File m : mounts) {
                            if (m.isDirectory() && !m.getName().equalsIgnoreCase("emulated") && !m.getName().equalsIgnoreCase("self")) {
                                searchDirs.add(m);
                                File uDl = new File(m, "Download");
                                if (uDl.exists()) searchDirs.add(uDl);
                            }
                        }
                    }
                }
                File mntRoot = new File("/mnt/media_rw");
                if (mntRoot.exists() && mntRoot.isDirectory()) {
                    File[] mounts = mntRoot.listFiles();
                    if (mounts != null) {
                        for (File m : mounts) {
                            if (m.isDirectory()) searchDirs.add(m);
                        }
                    }
                }
            } catch (Exception ignored) {}

            FileFilter apkFilter = new FileFilter() {
                @Override
                public boolean accept(File file) {
                    if (file == null || !file.isFile()) return false;
                    String name = file.getName().toLowerCase();
                    return name.endsWith(".apk");
                }
            };

            FileFilter dirFilter = new FileFilter() {
                @Override
                public boolean accept(File file) {
                    if (file == null || !file.isDirectory()) return false;
                    String name = file.getName();
                    return !name.startsWith(".") && !name.equalsIgnoreCase("Android");
                }
            };

            java.util.Set<String> scannedDirPaths = new java.util.HashSet<>();
            List<File> allDirsToScan = new ArrayList<>();
            for (File d : searchDirs) {
                if (d != null && d.exists() && d.isDirectory() && scannedDirPaths.add(d.getAbsolutePath())) {
                    allDirsToScan.add(d);
                    // 仅对 Download 目录探测一级子目录
                    if (d.getName().equalsIgnoreCase("Download") || d.getName().equalsIgnoreCase("Downloads")) {
                        File[] subs = d.listFiles(dirFilter);
                        if (subs != null) {
                            for (File s : subs) {
                                if (scannedDirPaths.add(s.getAbsolutePath())) {
                                    allDirsToScan.add(s);
                                }
                            }
                        }
                    }
                }
            }

            java.util.Set<String> addedNames = new java.util.HashSet<>();
            for (File d : allDirsToScan) {
                try {
                    File[] files = d.listFiles(apkFilter);
                    if (files != null) {
                        for (File f : files) {
                            // 只要是有效 APK (大于 1 KB 且未重复)，全量纳入备选
                            if (f.length() > 1024 && !addedNames.contains(f.getName())) {
                                list.add(f);
                                addedNames.add(f.getName());
                            }
                        }
                    }
                } catch (Exception ignored) {}
            }

            // 按最后修改时间倒序排列：刚下载/传进车机的文件排在最前面
            java.util.Collections.sort(list, new java.util.Comparator<File>() {
                @Override
                public int compare(File f1, File f2) {
                    return Long.compare(f2.lastModified(), f1.lastModified());
                }
            });

        } catch (Exception e) {
            Log.e(TAG, "scanDownloadedApks error: " + e.getMessage(), e);
        }
        return list;
    }

    public static List<File> scanDownloadedApks() {
        return scanDownloadedApks(null);
    }

    private static int dp2px(Context context, float dp) {
        float density = context.getResources().getDisplayMetrics().density;
        return (int) (dp * density + 0.5f);
    }
}
