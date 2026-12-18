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
 * ADB 授权通道总开关与特权命令执行。ADB 总开关关闭时一律 fail-closed，绝不回落普通 shell。
 *
 * <p>由 SystemUtils 按职责拆分而来（2026-12-07）。本类只承载单一职责域，不保留跨域转发门面。
 */
public class PrivilegedExec {

    private static final String TAG = "PrivilegedExec";

    public static final String KEY_ADB_MASTER_SWITCH = "adb_master_switch";

    public static boolean isAdbMasterSwitchEnabled(Context ctx) {
        if (ctx == null) return true;
        try {
            android.content.SharedPreferences sp = ctx.getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
            return sp.getBoolean(KEY_ADB_MASTER_SWITCH, true);
        } catch (Throwable t) {
            return true;
        }
    }

    /**
     * 写入 ADB 总开关。
     *
     * 【2026-12-07 M14 修复】
     *  - 原实现用 apply() 异步落盘且 catch 全吞：磁盘满 / SP 损坏时内存里开关变了，
     *    重启后却回退到旧值 —— 车主以为关掉了 ADB 通道，重启后它又是开的。
     *  - 现在改用 commit() 同步落盘并按返回值判定：没写成功就不关连接、不改状态，返回 false。
     *
     * @return true 表示已成功落盘并生效
     */
    public static boolean setAdbMasterSwitchEnabled(Context ctx, boolean enabled) {
        if (ctx == null) return false;
        boolean committed;
        try {
            android.content.SharedPreferences sp = ctx.getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
            committed = sp.edit().putBoolean(KEY_ADB_MASTER_SWITCH, enabled).commit();
        } catch (Throwable t) {
            AppLogger.w("电源与系统", "ADB 总开关写入失败，保持原状态: " + t.getMessage());
            return false;
        }
        if (!committed) {
            AppLogger.w("电源与系统", "ADB 总开关未能落盘（存储已满或配置损坏），保持原状态");
            return false;
        }
        if (!enabled) {
            // 只有真的写成功才断连接：否则内存/连接状态与磁盘不一致，重启后开关会「复活」
            AdbClient.closeAllConnections();
        }
        AppLogger.i("电源与系统", "ADB 总开关已" + (enabled ? "打开" : "关闭"));
        return true;
    }

    public static class OpResult {
        public final boolean success;
        public final String message;
        public final String rawOutput;

        public OpResult(boolean success, String message, String rawOutput) {
            this.success = success;
            this.message = message != null ? message : "";
            this.rawOutput = rawOutput != null ? rawOutput : "";
        }
    }

    public static String executePrivileged(Context ctx, String cmd) {
        // 1. Try Localhost ADB TCP (uid 2000 shell privileged access)
        // ⚠️ 用「带缓存」的端口探测：旧实现每次都要对 127.0.0.1/localhost/车机IP 各做一次 1 秒探测，
        //    在 ADB 未开启的车机上等于每次调用先白等 3 秒 —— 常驻服务 3 秒一次轮询时直接卡死主链路。
        try {
            if (isAdbMasterSwitchEnabled(ctx) && AdbClient.isAdbPortOpenCached()) {
                AdbClient.AdbResult adbRes = AdbClient.execute(ctx, cmd);
                if (adbRes != null && adbRes.success && adbRes.output != null) {
                    return adbRes.output;
                }
            }
        } catch (Exception ignored) {
        }

        // 2. 普通 shell 执行兜底
        // ⚠️ 本软件不申请、不使用 root（su）权限：所有功能要么走常规 API，要么走本地 ADB
        //    （uid 2000 shell 特权通道）。历史上此处曾有 su 备用通道，会在无 ADB 的已 root
        //    车机上触发 root 授权弹窗，已按「零 root 申请」要求彻底移除。
        return executeShell(cmd);
    }

    /**
     * 【2026-12-07 新增】严格版特权执行：ADB 总开关关闭时直接拒绝，绝不回落普通 shell。
     *
     * 铁律：ADB 总开关控制「助手及其命令是否可通过 ADB 操作车机」。开关关闭时必须拒绝，
     * 而不是悄悄降级成 app 权限执行（executePrivileged 的旧行为）。
     *
     * 仅用于必须特权的写入类操作（如 setprop 放行安装校验）。
     * 读取类（dumpsys 探测）与车机侧本地开关仍走 executePrivileged，避免误伤既有功能。
     *
     * @return 命令输出；ADB 总开关关闭或执行失败时返回 null（调用方必须按失败处理）
     */
    public static String executePrivilegedStrict(Context ctx, String cmd) {
        // 【2026-12-07】ctx 为空时 isAdbMasterSwitchEnabled 会 fail-open 返回 true，
        // 等于绕过总开关直接执行。严格版必须拒绝：拿不到上下文就无法确认开关状态。
        if (ctx == null) {
            AppLogger.w("电源与系统", "缺少上下文，无法确认 ADB 授权通道状态，已拒绝执行");
            return null;
        }
        if (!isAdbMasterSwitchEnabled(ctx)) {
            AppLogger.w("电源与系统", "ADB 授权通道已关闭，已拒绝执行（不回落普通 shell）");
            return null;
        }
        try {
            if (!AdbClient.isAdbPortOpenCached()) {
                AppLogger.w("电源与系统", "ADB 端口未开放，已拒绝执行");
                return null;
            }
            AdbClient.AdbResult adbRes = AdbClient.execute(ctx, cmd);
            if (adbRes != null && adbRes.success && adbRes.output != null) {
                return adbRes.output;
            }
            // 【2026-12-07 实车日志 791364 修正】原实现在这里直接 return null，调用方只能打一句
            // 「ADB 通道未连通或执行失败」，排查时完全看不出是端口不通、连接超时还是命令被拒。
            // 实测 19:19:13 成功、19:19:18 失败（间隔 5 秒、端口探测通过），失败发生在命令收发层，
            // 最可能是单条 TCP 连接被界面启动与 EAS 桥接同步等调用方串行争用。
            // 现把 AdbResult 里的真实错误原因一并记录，下次抓包可直接定位。
            String why = (adbRes == null) ? "结果为空"
                    : (adbRes.error != null && !adbRes.error.isEmpty() ? adbRes.error : "success=false");
            int code = (adbRes == null) ? -1 : adbRes.exitCode;
            AppLogger.w("电源与系统", "ADB 命令未成功执行: " + why + " | 退出码=" + code);
        } catch (Exception e) {
            AppLogger.w("电源与系统", "ADB 执行异常: " + e.getMessage());
        }
        return null;
    }

    /**
     * 带硬超时的进程执行（返回 null 表示超时 / 失败，绝不阻塞调用线程超过 timeoutMs）
     */
    public static String execProcess(String arg0, String arg1, String arg2, long timeoutMs) {
        final java.util.concurrent.atomic.AtomicReference<String> out = new java.util.concurrent.atomic.AtomicReference<>(null);
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                Process p = null;
                try {
                    java.util.List<String> cmdList = new java.util.ArrayList<>();
                    if (arg0 != null) cmdList.add(arg0);
                    if (arg1 != null) cmdList.add(arg1);
                    if (arg2 != null) cmdList.add(arg2);
                    p = Runtime.getRuntime().exec(cmdList.toArray(new String[0]));
                    final Process proc = p;

                    // 【2026-12-07 M4 修复】原实现完全不读 stderr：子进程把 64KB 管道缓冲写满后
                    //   就会阻塞，而主线程正卡在 stdout 的 readLine() 上，于是永久死锁。
                    //   现在另开一个守护线程把 stderr 抽干。
                    Thread drain = new Thread(new Runnable() {
                        @Override
                        public void run() {
                            try (BufferedReader err = new BufferedReader(new InputStreamReader(proc.getErrorStream()), 1024)) {
                                while (err.readLine() != null) {
                                    // 只消费不保存，避免内存增长
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }, "SysExecStderrDrain");
                    drain.setDaemon(true);
                    drain.start();

                    StringBuilder sb = new StringBuilder();
                    // 【2026-12-07 M4 修复】原实现 reader 从不 close，只能等线程结束被 GC 回收。
                    try (BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream()), 1024)) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            sb.append(line).append("\n");
                            if (sb.length() > 65536) break;
                        }
                    }
                    if (!p.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                        // 【2026-12-07 M4 修复】原实现只 destroy()，进程可能不响应；
                        //   且不 waitFor 会留下僵尸进程。
                        p.destroyForcibly();
                        p.waitFor(500, java.util.concurrent.TimeUnit.MILLISECONDS);
                        return;
                    }
                    // 【2026-12-07 M4 修复】原判定是 exitValue()==0 || sb.length()>0，
                    //   退出码非 0 只要有任意 stdout 就当成功，调用方无法区分失败。
                    if (p.exitValue() == 0) {
                        out.set(sb.toString());
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (p != null) {
                        try {
                            p.destroyForcibly();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        }, "SysExecTimeout");
        t.setDaemon(true);
        t.start();
        try {
            t.join(timeoutMs + 200L);
        } catch (InterruptedException ignored) {
        }
        return out.get();
    }

    /**
     * 带硬超时的特权命令执行（专供常驻轮询线程使用，超时 / 执行失败返回 null）
     * 用于 dumpsys 等可能因权限/ADB 未开启而长时间无响应的读取，确保轮询 tick 永不卡死。
     *
     * 【2026-12-07 M5 配套】原实现初值为 ""，失败时调用方拿到的是空串而不是「失败」信号。
     *   executeShell 修复后失败返回 null，这里必须如实透传 null，
     *   否则 NetworkPolicyManager 里 `res == null || res.contains("Error")` 的热点兜底
     *   （原依赖 executeShell 拼出的 "Error: xxx" 文本）就再也触发不了。
     */
    public static String executeWithTimeout(Context ctx, String cmd, long timeoutMs) {
        final java.util.concurrent.atomic.AtomicReference<String> out = new java.util.concurrent.atomic.AtomicReference<>(null);
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String r = executePrivileged(ctx, cmd);
                    if (r != null) out.set(r);
                } catch (Throwable ignored) {
                }
            }
        }, "SysPrivTimeout");
        t.setDaemon(true);
        t.start();
        try {
            t.join(timeoutMs);
        } catch (InterruptedException ignored) {
        }
        return out.get();
    }

    /**
     * 普通 shell 执行（本应用沙盒权限，无特权）。
     *
     * 【2026-12-07 M5 修复】
     *  - 原实现不消费 stderr：子进程把 64KB 管道缓冲写满后阻塞，主线程卡在 readLine() 上永久死锁；
     *  - reader 从不 close，只能等 GC 回收；
     *  - waitFor() 无超时，进程挂住就永久卡死调用线程；
     *  - 异常时把 "Error: xxx" 拼进返回值，上层 getSystemProp 会把它当成属性值返回。
     *
     * 现在：stderr 由守护线程抽干、reader 用 try-with-resources 关闭、waitFor 带硬超时，
     * 启动失败返回 null（调用方的非空判断即可挡住），不再把错误文本混进返回值。
     */
    public static String executeShell(String cmd) {
        Process process = null;
        try {
            process = Runtime.getRuntime().exec(new String[]{"sh", "-c", cmd});
            final Process proc = process;

            Thread drain = new Thread(new Runnable() {
                @Override
                public void run() {
                    try (BufferedReader err = new BufferedReader(new InputStreamReader(proc.getErrorStream()), 1024)) {
                        while (err.readLine() != null) {
                            // 只消费不保存，避免内存增长
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }, "SysShellStderrDrain");
            drain.setDaemon(true);
            drain.start();

            // 读 stdout 必须放在独立线程里：直接在调用线程 readLine 时，
            // 命令只要不退出就永远等不到 EOF，后面那句 waitFor(超时) 根本没机会执行。
            final StringBuilder sb = new StringBuilder();
            Thread readerThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    try (BufferedReader reader = new BufferedReader(new InputStreamReader(proc.getInputStream()), 1024)) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            synchronized (sb) {
                                sb.append(line).append("\n");
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }, "SysShellStdoutReader");
            readerThread.setDaemon(true);
            readerThread.start();

            try {
                readerThread.join(SHELL_TIMEOUT_MS);
            } catch (InterruptedException ignored) {
            }
            if (readerThread.isAlive()) {
                process.destroyForcibly();
                AppLogger.w("电源与系统", "普通命令执行超时，已强制结束");
                return null;
            }
            if (!process.waitFor(500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                return null;
            }
            synchronized (sb) {
                return sb.toString().trim();
            }
        } catch (Exception e) {
            AppLogger.w("电源与系统", "普通命令执行失败: " + e.getMessage());
            return null;
        } finally {
            if (process != null) {
                try {
                    process.destroyForcibly();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 普通 shell 命令硬超时：车机上挂死的命令必须能被强制回收，不能拖死调用线程 */
    private static final long SHELL_TIMEOUT_MS = 15_000L;

    /**
     * 强特权执行通道：必须且只能走 uid 2000 本地 ADB 特权管道！
     * 坚决严禁降级回退到无权限的普通 shell，支持自动重试确保高可靠执行。
     */
    public static String executeStrictPrivileged(Context ctx, String cmd, int maxRetries) {
        if (cmd == null || cmd.trim().isEmpty()) return null;
        if (!isAdbMasterSwitchEnabled(ctx)) return null;
        for (int i = 0; i < maxRetries; i++) {
            try {
                if (AdbClient.isAdbPortOpenCached()) {
                    AdbClient.AdbResult adbRes = AdbClient.execute(ctx, cmd);
                    if (adbRes != null && adbRes.success && adbRes.output != null) {
                        return adbRes.output;
                    }
                }
            } catch (Exception ignored) {}
            if (i < maxRetries - 1) {
                try {
                    Thread.sleep(150);
                } catch (InterruptedException ignored) {}
            }
        }
        return null;
    }

    public static boolean installApk(Context context, File apkFile) {
        if (context == null || apkFile == null || !apkFile.exists()) return false;
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(Uri.fromFile(apkFile), "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            context.startActivity(intent);
            return true;
        } catch (Exception e) {
            Log.e(TAG, "installApk error: " + e.getMessage());
            return false;
        }
    }

    /**
     * 安全直调安装器：通过 ApkProvider (ContentProvider) 暴露 URI，完全规避 FileUriExposedException，
     * 避免污染 /data/system 目录与 settings 作用域，直调系统原生 PackageInstaller。
     */
    public static boolean installApkViaProvider(Context context, File apkFile) {
        if (context == null || apkFile == null || !apkFile.exists()) return false;
        try {
            File cacheDir = context.getCacheDir();
            File cacheTarget = new File(cacheDir, apkFile.getName());
            if (!cacheTarget.getAbsolutePath().equals(apkFile.getAbsolutePath())) {
                FileScan.copyFile(apkFile, cacheTarget);
            }
            Uri contentUri = ApkProvider.buildApkUri(apkFile.getName());
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(contentUri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            context.startActivity(intent);
            return true;
        } catch (Exception e) {
            Log.e(TAG, "installApkViaProvider error: " + e.getMessage());
            return installApk(context, apkFile);
        }
    }
}
