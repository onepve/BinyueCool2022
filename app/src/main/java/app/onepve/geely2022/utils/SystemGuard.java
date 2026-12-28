package app.onepve.geely2022.utils;

import android.content.Context;
import android.content.Intent;
import android.os.Environment;
import android.provider.Settings;


import java.io.File;

/**
 * 系统级开关操作：设置页跳转、安装白名单、主题防覆写锁。
 *
 * <p>由 SystemUtils 按职责拆分而来（2026-12-07）。本类只承载单一职责域，不保留跨域转发门面。
 */
public class SystemGuard {

    private static final String TAG = "SystemGuard";

    /** 兼容方法 */
    public static boolean isPlaceholderLockActive() {
        try {
            File themeDir = new File(Environment.getExternalStorageDirectory(), "XUI/theme");
            File lockFile = new File(themeDir, "clock.boat.xtz ");
            return lockFile.exists();
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean applyPlaceholderLock() {
        boolean ok = false;
        try {
            File themeDir = new File(Environment.getExternalStorageDirectory(), "XUI/theme");
            if (!themeDir.exists()) {
                themeDir.mkdirs();
            }
            File lockFile = new File(themeDir, "clock.boat.xtz ");
            if (!lockFile.exists()) {
                ok = lockFile.createNewFile();
            } else {
                ok = true;
            }
        } catch (Exception e) {
            // Fallback using shell touch
            try {
                PrivilegedExec.executeShell("mkdir -p '/sdcard/XUI/theme' && touch '/sdcard/XUI/theme/clock.boat.xtz '");
                File lockFile = new File(new File(Environment.getExternalStorageDirectory(), "XUI/theme"), "clock.boat.xtz ");
                ok = lockFile.exists();
            } catch (Exception ignored) {
            }
        }
        AppLogger.action("电源与系统", "写入占位防覆写锁文件", ok, "clock.boat.xtz (带空格)");
        return ok;
    }

    public static boolean removePlaceholderLock() {
        boolean deleted = false;
        try {
            File themeDir = new File(Environment.getExternalStorageDirectory(), "XUI/theme");
            File lockFile = new File(themeDir, "clock.boat.xtz ");
            if (lockFile.exists()) {
                deleted = lockFile.delete();
            } else {
                deleted = true;
            }
        } catch (Exception ignored) {
        }
        try {
            PrivilegedExec.executeShell("rm -f '/sdcard/XUI/theme/clock.boat.xtz '");
            File lockFile = new File(new File(Environment.getExternalStorageDirectory(), "XUI/theme"), "clock.boat.xtz ");
            if (!lockFile.exists()) {
                deleted = true;
            }
        } catch (Exception ignored) {
        }
        AppLogger.action("电源与系统", "清除占位防覆写锁文件", deleted, "clock.boat.xtz (解除拦截)");
        return deleted;
    }

    public static boolean openSystemSettings(Context context) {
        try {
            Intent intent = new Intent(Settings.ACTION_SETTINGS);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean openApplicationSettings(Context context) {
        try {
            Intent intent = new Intent(Settings.ACTION_APPLICATION_SETTINGS);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return true;
        } catch (Exception e) {
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_ALL_APPLICATIONS_SETTINGS);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(intent);
                return true;
            } catch (Exception ignored) {
                return false;
            }
        }
    }

    public static boolean openAccessibilitySettings(Context context) {
        try {
            Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 白名单属性缓存（车机性能铁律：顶栏每 2.5s 轮询，绝不每次都 spawn getprop 进程） */
    private static volatile Boolean whitelistCache = null;

    private static volatile long whitelistCacheAt = 0L;

    private static final long WHITELIST_TTL_MS = 3000L;

    /** 清除白名单缓存（放行/冻结白名单操作后立即调用，保证状态实时） */
    public static void clearWhitelistCache() {
        whitelistCache = null;
        whitelistCacheAt = 0L;
    }

    public static boolean isApkVerifyWhitelistEnabled() {
        long now = System.currentTimeMillis();
        Boolean cached = whitelistCache;
        if (cached != null && (now - whitelistCacheAt) < WHITELIST_TTL_MS) {
            return cached;
        }
        // 缓存过期时：先返回上一次结果并后台刷新，彻底杜绝 UI / JS 线程被 getprop 阻塞
        if (cached != null) {
            refreshWhitelistAsync();
            return cached;
        }
        boolean ok = readApkVerifyProp();
        whitelistCache = ok;
        whitelistCacheAt = now;
        return ok;
    }

    private static volatile boolean whitelistRefreshing = false;

    /** 后台刷新白名单缓存（非阻塞） */
    public static void refreshWhitelistAsync() {
        if (whitelistRefreshing) return;
        whitelistRefreshing = true;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    boolean ok = readApkVerifyProp();
                    whitelistCache = ok;
                    whitelistCacheAt = System.currentTimeMillis();
                } catch (Throwable ignored) {
                } finally {
                    whitelistRefreshing = false;
                }
            }
        }, "SysWhitelistRefresh");
        t.setDaemon(true);
        t.start();
    }

    /** 读取 sys.jsbd.apk_verify：优先反射 SystemProperties（零进程），失败才回退 getprop */
    private static boolean readApkVerifyProp() {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            try {
                java.lang.reflect.Method m = sp.getMethod("get", String.class, String.class);
                String v = (String) m.invoke(null, "sys.jsbd.apk_verify", "");
                if (v != null && !v.trim().isEmpty()) {
                    return "1".equals(v.trim());
                }
            } catch (Throwable ignored) {
            }
            try {
                java.lang.reflect.Method m2 = sp.getMethod("get", String.class);
                String v2 = (String) m2.invoke(null, "sys.jsbd.apk_verify");
                if (v2 != null && !v2.trim().isEmpty()) {
                    return "1".equals(v2.trim());
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
        try {
            String res = PrivilegedExec.executeShell("getprop sys.jsbd.apk_verify");
            return res != null && res.trim().equals("1");
        } catch (Exception e) {
            return false;
        }
    }

    /** 【2026-12-28】放行失败后的后台自动重试：最多 2 次、每次隔 4 秒，不用等到下次开机 */
    private static final int WHITELIST_RETRY_MAX = 2;
    private static final long WHITELIST_RETRY_DELAY_MS = 4000L;

    /** 四个白名单属性是否都已经是 1（反射直读，零进程；反射不可用时返回 false 照旧走 ADB） */
    private static boolean isWhitelistAllSet() {
        String[] keys = {
                "sys.jsbd.apk_verify", "persist.sys.jsbd.apk_verify",
                "sys.geely.apk_verify", "persist.sys.geely.apk_verify"
        };
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            java.lang.reflect.Method m = sp.getMethod("get", String.class, String.class);
            for (String key : keys) {
                Object v = m.invoke(null, key, "");
                if (v == null || !"1".equals(v.toString().trim())) {
                    return false;
                }
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean enableApkVerifyWhitelist(Context ctx) {
        return enableApkVerifyWhitelist(ctx, 0);
    }

    private static boolean enableApkVerifyWhitelist(Context ctx, int retryNo) {
        boolean ok = false;
        try {
            // 【2026-12-07 M13 修复】补上总开关前置检查。
            //   开机预热（MainActivity:385）、开机广播（BootReceiver:228）、主题安装
            //   （ThemePatcher:439）这三条自动路径都没有查总开关，会在车主已关闭 ADB 时
            //   仍然尝试写系统属性。此处与调用方的检查形成双保险。
            if (ctx == null || !PrivilegedExec.isAdbMasterSwitchEnabled(ctx)) {
                AppLogger.action("电源与系统", "放行系统安装校验", false,
                        "ADB 授权通道未开启，已拒绝执行（请到车机：应用生态 → 特权安装通道 → ADB 授权通道）");
                return false;
            }
            // 【2026-12-28 实车 1.0.137】已经放行就直接算成功，不再发 ADB 命令：
            //   每次开机唤醒、每次点开软件都会来"补刀"，白名单早就生效也照写一遍，
            //   一撞上 ADB 通道忙就多刷一条报错。属性本身就是真实状态，四个都是 1 就不用写。
            if (isWhitelistAllSet()) {
                clearWhitelistCache();
                return true;
            }
            // 【2026-12-07】改用严格版：ADB 总开关关闭时直接拒绝，不回落普通 shell。
            // 原实现 executePrivileged 在开关关闭时仍会以 app 权限跑 setprop，
            // 违反「关开关即拒绝」铁律。
            String r = PrivilegedExec.executePrivilegedStrict(ctx,
                    "setprop sys.jsbd.apk_verify 1 && setprop persist.sys.jsbd.apk_verify 1 && setprop sys.geely.apk_verify 1 && setprop persist.sys.geely.apk_verify 1");
            if (r == null) {
                // 【2026-12-24 实车 297449】原来一律说「通道没连上」，实测授权正常、
                //   只是这一条命令没拿到回执（连接被占用/串包）。改成如实说明，并提示会自动再试。
                // 【2026-12-28 实车 1.0.137】改成后台隔几秒自动再试，不再干等下次开机；
                //   第一次没拿到回执只记一条警告，重试用完才算失败。
                if (retryNo < WHITELIST_RETRY_MAX) {
                    scheduleWhitelistRetry(ctx, retryNo + 1);
                    AppLogger.w("电源与系统", "放行系统安装校验：这次没等到车机回执，已安排 "
                            + (WHITELIST_RETRY_DELAY_MS / 1000) + " 秒后自动再试（第 " + (retryNo + 1) + " 次）");
                    return false;
                }
                AppLogger.action("电源与系统", "放行系统安装校验", false,
                        "连续重试 " + WHITELIST_RETRY_MAX + " 次仍没拿到回执，下次开机会自动再试");
                return false;
            }
            // 【2026-12-07 M13 修复】原实现 clearWhitelistCache() 后立刻读回属性验证，
            //   但写属性的是 ADB shell 里的独立进程，setprop 返回只代表命令已执行，
            //   属性在车机侧可能还没落地 —— 读回旧值就会误报「写入受限」。
            //   现在先重试读取（最多 3 次、间隔 120ms），全部失败才判失败。
            clearWhitelistCache();
            for (int attempt = 0; attempt < 3; attempt++) {
                ok = isApkVerifyWhitelistEnabled();
                if (ok) break;
                try {
                    Thread.sleep(120L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
                clearWhitelistCache();
            }
        } catch (Exception e) {
            ok = false;
        }
        AppLogger.action("电源与系统", "放行系统安装校验 (sys.jsbd.apk_verify=1)", ok, ok ? "已放行生效" : "写入受限");
        return ok;
    }

    /** 【2026-12-28】后台延时重试放行：守护线程，不阻塞调用方，也不占存储 */
    private static void scheduleWhitelistRetry(final Context ctx, final int nextRetryNo) {
        final Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(WHITELIST_RETRY_DELAY_MS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
                enableApkVerifyWhitelist(appCtx, nextRetryNo);
            }
        }, "SysWhitelistRetry");
        t.setDaemon(true);
        t.start();
    }
}
