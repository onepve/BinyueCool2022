package app.onepve.geely2022.receivers;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import app.onepve.geely2022.MainActivity;
import app.onepve.geely2022.services.FloatingWindowService;
import app.onepve.geely2022.services.VehicleAutomationService;
import app.onepve.geely2022.utils.AppLogger;
import app.onepve.geely2022.utils.SystemUtils;
import app.onepve.geely2022.utils.ThemePatcher;

/**
 * 车机开机自启守护广播接收器
 * 1. 开机自动自愈：双管齐下清除兔子伪装包与防覆写锁，释放 280MB 空间并恢复原厂自愈
 * 2. 目标应用（高德）安装/更新完成广播时秒级静默清理与官方还原
 * 3. 开机自动放行 sys.jsbd.apk_verify=1 白名单
 * 4. 依据用户自启设置 / 兔子时钟注入后临时自启标志，自动拉起悬浮胶囊或主界面
 * 5. 辅助唤起 CarMedia (com.ecarx.carmedia) 方控服务，确保方向盘切歌 100% 就绪
 */
public class BootReceiver extends BroadcastReceiver {

    private static final String TAG = "BinyueCool2022_Boot";

    /** 用户存储是否已解锁（锁定引导阶段读到的是设备加密存储，偏好可能为空） */
    private static boolean isUserUnlocked(android.content.Context context) {
        try {
            android.os.UserManager um = (android.os.UserManager) context.getSystemService(android.content.Context.USER_SERVICE);
            return um == null || um.isUserUnlocked();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 解锁后补拉服务。
     *
     * <p>为什么要专门做这一步：车机冷启动会先派发 LOCKED_BOOT_COMPLETED，
     * 此刻用户存储仍处于加密锁定状态，普通偏好读到的是空值或默认值。
     * 服务内部大量依赖偏好判断开关，在锁定阶段硬拉只会启动即失败，
     * 车主看到的现象就是「开机不自启，必须手动点一次才有效」。</p>
     *
     * <p>做法：运行时监听解锁广播 + 每 5 秒轮询兜底，解锁瞬间把服务拉起来；
     * 最多等约 5 分钟即自行放弃监听，不留常驻负担。</p>
     */
    private static void scheduleStartAfterUnlock(final Context context) {
        try {
            final Context appCtx = context.getApplicationContext();
            final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
            final boolean[] started = {false};

            final Runnable launch = new Runnable() {
                @Override
                public void run() {
                    if (started[0]) return;
                    try {
                        appCtx.unregisterReceiver(sUnlockReceiver);
                    } catch (Throwable ignored) {}
                    sUnlockReceiver = null;
                    started[0] = true;
                    handler.removeCallbacksAndMessages(null);
                    AppLogger.i("开机守护", "用户存储已解锁，补拉常驻服务");
                    try {
                        VehicleAutomationService.syncState(appCtx);
                        AppLogger.i("系统启动", "启动取证 | 解锁补拉服务完成 | 开机已过 "
                                + (android.os.SystemClock.elapsedRealtime() / 1000) + "秒");
                    } catch (Throwable t) {
                        AppLogger.e("开机守护", "解锁补拉服务异常: " + t.getMessage());
                    }
                }
            };

            sUnlockReceiver = new android.content.BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent i) {
                    if (isUserUnlocked(c)) launch.run();
                }
            };
            android.content.IntentFilter filter = new android.content.IntentFilter();
            filter.addAction(Intent.ACTION_USER_UNLOCKED);
            filter.addAction(Intent.ACTION_USER_PRESENT);
            appCtx.registerReceiver(sUnlockReceiver, filter);

            final int[] ticks = {0};
            final Runnable poll = new Runnable() {
                @Override
                public void run() {
                    if (started[0]) return;
                    if (isUserUnlocked(appCtx)) { launch.run(); return; }
                    if (ticks[0]++ >= 60) {   // 约 5 分钟后放弃，不留常驻负担
                        try {
                            appCtx.unregisterReceiver(sUnlockReceiver);
                        } catch (Throwable ignored) {}
                        sUnlockReceiver = null;
                        started[0] = true;
                        AppLogger.w("开机守护", "等待解锁超时，放弃本次补拉（等下次唤醒广播再拉）");
                        return;
                    }
                    handler.postDelayed(this, 5000);
                }
            };
            handler.postDelayed(poll, 2000);
        } catch (Throwable t) {
            AppLogger.w("开机守护", "解锁补拉注册失败: " + t.getMessage());
        }
    }

    private static android.content.BroadcastReceiver sUnlockReceiver;

    @Override
    public void onReceive(final Context context, Intent intent) {
        if (context == null || intent == null) return;
        String action = intent.getAction();
        Log.i(TAG, "Received broadcast action: " + action);

        // 场景 A：本应用热更新覆盖完成 (ACTION_MY_PACKAGE_REPLACED)
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            AppLogger.i("更新守护", "检测到缤越COOL自身覆盖安装完成，秒级重启后台联动守护服务");
            try {
                VehicleAutomationService.syncState(context);
                Log.i(TAG, "VehicleAutomationService synced immediately on MY_PACKAGE_REPLACED");
            } catch (Exception e) {
                Log.w(TAG, "Failed to sync VehicleAutomationService on MY_PACKAGE_REPLACED: " + e.getMessage());
            }
            return;
        }

        // 场景 B：捕获第三方应用安装/更新广播（高德/专车导航安装完成瞬间，毫秒级自动清理与自愈还原）
        if (Intent.ACTION_PACKAGE_ADDED.equals(action) || Intent.ACTION_PACKAGE_REPLACED.equals(action)) {
            try {
                String pkg = intent.getData() != null ? intent.getData().getSchemeSpecificPart() : null;
                AppLogger.action("应用监听", "捕获应用安装/更新广播", true, "包名: " + pkg);
                if ("com.autonavi.amapauto".equals(pkg) || "com.baidu.BaiduMap.auto".equals(pkg)) {
                    Log.i(TAG, "Nav package installed/replaced: " + pkg + ", auto-healing rabbit theme immediately!");
                    AppLogger.action("安装自愈", "检测到目标专车导航安装完成，触发官方原版时钟还原", true, "目标包: " + pkg);
                    ThemePatcher.restoreOfficialRabbitTheme(context);
                } else if ("com.maxmpz.equalizer".equals(pkg)) {
                    AppLogger.i("应用监听", "检测到 Poweramp 均衡器安装完成");
                }
            } catch (Exception e) {
                Log.w(TAG, "Failed package install cleanup: " + e.getMessage());
                AppLogger.e("安装自愈", "处理安装广播异常: " + e.getMessage());
            }
            return;
        }

        // 场景 C：开机/点火/休眠恢复广播 (BOOT_COMPLETED / POWER_RESUME / QUICKBOOT)
        AppLogger.i("系统启动", "启动取证 | 收到开机/唤醒广播 | action=" + action
                + " | 开机已过 " + (android.os.SystemClock.elapsedRealtime() / 1000) + "秒");

        SharedPreferences bootPrefs = app.onepve.geely2022.utils.PrefUtils.getAppPreferences(context);
        boolean autostartEnabled = bootPrefs != null ? bootPrefs.getBoolean("autostart_enabled", true) : true;
        boolean tempAutostartForRabbit = bootPrefs != null ? bootPrefs.getBoolean("temp_autostart_for_rabbit", false) : false;
        // 引导阶段取证：锁定引导（Direct Boot）期读到的偏好可能与解锁后不是同一份存储，
        // 一旦这里读到 false 就永久不自启，车主会觉得「必须手点一次才有用」。
        // 所以把「哪份存储、读到什么」一并记进守护日志，下次冷启动失败可一眼定位。
        AppLogger.i("开机守护", "自启判定 | 存储=" + (bootPrefs == null ? "读取失败" : "已读到")
                + " | autostart_enabled=" + autostartEnabled
                + " | temp_autostart_for_rabbit=" + tempAutostartForRabbit
                + " | 用户已解锁=" + isUserUnlocked(context));
        if (!autostartEnabled && !tempAutostartForRabbit) {
            // 只有在用户存储已解锁、确实读到车主自己关闭时才放行不自启；
            // 锁屏引导阶段读到的 false 属于「还没解锁、读不到真实偏好」，不能当成车主主动关闭，
            // 否则车主每次冷启动都不会自启，只能手点一次，正是「必须手动点击才有效」的成因。
            if (!isUserUnlocked(context)) {
                AppLogger.i("开机守护", "用户存储尚未解锁，偏好未就绪，改在解锁后补拉服务");
                scheduleStartAfterUnlock(context);
                return;
            }
            AppLogger.i("开机守护", "车主已关闭开机自启动守护，车辆启动时不自动拉起工具箱后台服务");
            return;
        }

        // 引导阶段（未解锁）直接拉起服务会读到加密存储、拿不到真实偏好，
        // 服务自身多处依赖偏好，硬拉只会启动即失败，车主感知仍是「不开机自启」。
        // 因此未解锁一律推迟到解锁后再拉，服务在完整环境下一次到位。
        if (!isUserUnlocked(context)) {
            AppLogger.i("开机守护", "用户存储尚未解锁，推迟到解锁后拉起服务");
            scheduleStartAfterUnlock(context);
            return;
        }

        // 核心服务 0ms 秒级拉起常驻守护 (绝不延迟，防系统在 onReceive 结束前杀进程)
        try {
            VehicleAutomationService.syncState(context);
            AppLogger.i("系统启动", "启动取证 | 广播已派发拉起常驻服务 | 开机已过 "
                    + (android.os.SystemClock.elapsedRealtime() / 1000) + "秒");
            Log.i(TAG, "VehicleAutomationService synced immediately on boot/resume broadcast");
        } catch (Exception e) {
            Log.w(TAG, "Failed to sync VehicleAutomationService immediately: " + e.getMessage());
        }

        // 【启动提速 v1.8.33.22】开机自愈清理必须让路，绝不能挡在服务启动前面。
        //
        // 535940 实测：广播 18:36:24.463 已派发，服务 onCreate 到 18:36:29.089 才进，
        // 中间空了 4.6 秒。原因就是这段清理（遍历主题目录、删文件、执行 shell 命令）
        // 跑在主线程上，而服务 onCreate 排在同一条主线程后面 —— 车主点火后要白等这 4.6 秒，
        // 期间挂挡没有任何人听。清理本身是纯文件 IO，挪到后台线程一分不少地照做。
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    ThemePatcher.restoreDisguiseAndLockSilently(context);
                    Log.i(TAG, "Theme boot auto-heal executed: disguise and lock cleared");
                } catch (Exception e) {
                    Log.w(TAG, "Theme boot auto-heal error: " + e.getMessage());
                    AppLogger.e("开机守护", "开机自愈清理异常: " + e.getMessage());
                }
            }
        }, "Geely_BootThemeHealThread").start();

        // 后台静默启动模式：收到开机/迎宾广播后，立即在后台异步线程执行白名单注入（零延时，毫秒级单条属性写入，极轻量，不与前台争抢算力）
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    SharedPreferences prefs = app.onepve.geely2022.utils.PrefUtils.getAppPreferences(context);
                    boolean autostartEnabled = prefs.getBoolean("autostart_enabled", true);
                    boolean tempAutostartForRabbit = prefs.getBoolean("temp_autostart_for_rabbit", false);
                    boolean whitelistPermanentLock = prefs.getBoolean("whitelist_permanent_lock", false);
                    if (autostartEnabled || tempAutostartForRabbit || whitelistPermanentLock) {
                        SystemUtils.enableApkVerifyWhitelist(context);
                        Log.i(TAG, "Apk verify whitelist enabled instantly on background silent boot/wakeup");
                    }
                } catch (Throwable e) {
                    Log.w(TAG, "Failed to enable whitelist instantly on background boot: " + e.getMessage());
                }
            }
        }, "Geely_BootWhitelistThread").start();

        // 后台延时处理外设与悬浮窗（避开广播高峰期，保证迎宾语音零阻塞先行）
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    SharedPreferences prefs = app.onepve.geely2022.utils.PrefUtils.getAppPreferences(context);

                    // 1. 自动启动桌面悬浮小胶囊（独立遵循用户开关：只要开启了悬浮胶囊，开机/重启即自动挂载）
                    boolean floatingEnabled = prefs.getBoolean("floating_enabled", false);
                    if (floatingEnabled) {
                        try {
                            FloatingWindowService.ensureServiceStarted(context);
                            Log.i(TAG, "FloatingWindowService started on boot");
                        } catch (Exception e) {
                            Log.w(TAG, "Failed to start FloatingWindowService: " + e.getMessage());
                        }
                    }

                    // 同步并启动座舱自动化智能联动（若用户已开启对应开关）
                    try {
                        VehicleAutomationService.syncState(context);
                    } catch (Exception ignored) {
                    }

                    // 3. 如果属于兔子时钟一键注入后的重启：直接全屏拉起工具箱，呈现高德安装就绪弹窗！
                    if (prefs.getBoolean("temp_autostart_for_rabbit", false)) {
                        try {
                            Intent launchMain = new Intent(context, MainActivity.class);
                            launchMain.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                            context.startActivity(launchMain);
                            Log.i(TAG, "MainActivity launched for post-reboot rabbit installation");
                        } catch (Exception e) {
                            Log.w(TAG, "Failed to launch MainActivity on post-reboot: " + e.getMessage());
                        }
                    }

                    // 4. 辅助唤起已安装的方控助手 (CarMedia)
                    try {
                        PackageManager pm = context.getPackageManager();
                        Intent launchCarMedia = pm.getLaunchIntentForPackage("com.ecarx.carmedia");
                        if (launchCarMedia != null) {
                            launchCarMedia.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            Intent carMediaBoot = new Intent("android.intent.action.BOOT_COMPLETED");
                            carMediaBoot.setPackage("com.ecarx.carmedia");
                            context.sendBroadcast(carMediaBoot);
                            Log.i(TAG, "CarMedia boot broadcast sent");
                        }
                    } catch (Exception ignored) {
                    }

                } catch (Exception e) {
                    Log.e(TAG, "BootReceiver handling error: " + e.getMessage(), e);
                }
            }
        }, 4000);
    }
}
