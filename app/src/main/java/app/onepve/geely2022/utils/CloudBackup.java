package app.onepve.geely2022.utils;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.util.Base64;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 加油台账云备份（车主 2026-12-10 要求：车机恢复出厂后重装助手即可找回台账）。
 *
 * 安全设计（云端拿不到任何隐私）：
 *  1. 地址：完整车架号 + 固定盐 → SHA-256。车架号本身不上传，云端只见到一串哈希。
 *     读不到真实完整车架号时直接禁用云备份 —— 绝不用硬件码、芯片序列号之类的
 *     兜底值，否则两台不同车会算出同一个地址、互相覆盖备份。
 *  2. 加密钥匙：由车架号哈希直接派生（SHA-256），车机与网页下载页都能算出来，
 *     所以换车后从网页把台账解密下载、拷到新车导入即可。云端拿不到车架号原文。
 *  3. 口令：只当「下载门」，4～8 位。云端只存它的 SHA-256，不存明文；
 *     车机本地存一份，方便车主查看 / 重设。口令错 5 次云端锁 1 小时。
 */
public class CloudBackup {
    private static final String TAG = "FuelCloud";
    private static final String PREF = "fuel_cloud";

    private static final String ENDPOINT = "https://log.onepve.com";
    /** Cloudflare 防火墙会拦脚本默认标识，必须带浏览器 UA */
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    private static final String SALT = "onepve-fuel-cloud-v1";
    private static final int MIN_PASS_LEN = 4;
    private static final int MAX_PASS_LEN = 8;
    /** 当前备份格式；旧版（FUELBK1 / 口令派生钥匙）需要重新设一次口令升级 */
    private static final String FMT = "2";

    private static final byte[] MAGIC = "FUELBK2".getBytes(StandardCharsets.US_ASCII);
    private static final int IV_LEN = 12;
    private static final int GCM_TAG_BITS = 128;

    // ===================== 自动上传的节奏（车主 2026-12-10 要求） =====================
    // 手工校准台账要反复改好几次，改一次传一次会撞车：几条上传同时跑，云端可能停在旧版本。
    // 所以改成「改完先等着」+「下次点火再补传」：
    //   1. 每次改动只记一个「有改动待传」标记，不立刻上传；
    //   2. 距离最后一次改动满 IDLE_UPLOAD_MS 仍没再改，才自动上传一次；
    //   3. 点火时如果还有待传改动，且上次改动已过去 STARTUP_MIN_AGE_MS，立刻补传。
    /** 改完台账后静默这么久没再改，才自动上传 */
    private static final long IDLE_UPLOAD_MS = 30 * 60 * 1000L;
    /** 点火补传：上次改动距今超过这么久，才认定是「上一段行程改的」，点火时立即补传 */
    private static final long STARTUP_MIN_AGE_MS = 10 * 60 * 1000L;

    /** 同一时刻只允许一条上传在跑，杜绝并发互相覆盖 */
    private static final AtomicBoolean UPLOADING = new AtomicBoolean(false);
    /** 静默上传的延时任务（每次改动都重置计时） */
    private static final ScheduledExecutorService IDLE_EXECUTOR = Executors.newSingleThreadScheduledExecutor();
    private static ScheduledFuture<?> idleTask;

    /** 异步结果回调（调用方负责切回主线程通知前端） */
    public interface Callback {
        void onResult(String json);
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    // ===================== 地址与密钥 =====================

    /** 这台车在云端的地址（64 位十六进制）；读不到完整车架号返回空串 */
    public static String vehicleHash(Context ctx) {
        String vin = VehicleIdentity.getFullVin(ctx);
        if (vin.isEmpty()) return "";
        return sha256Hex(SALT + ":" + vin);
    }

    /** 加密钥匙：只看车架号哈希，网页下载页用同样的算法（SHA-256(SALT + ":enc:" + h)） */
    private static byte[] encKey(String hash) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update((SALT + ":enc:" + hash).getBytes(StandardCharsets.UTF_8));
        return md.digest();
    }

    private static boolean passOk(String pass) {
        return pass != null && pass.length() >= MIN_PASS_LEN && pass.length() <= MAX_PASS_LEN;
    }

    private static String passErrMsg() {
        return "备份口令要 " + MIN_PASS_LEN + "～" + MAX_PASS_LEN + " 位";
    }

    private static String sha256Hex(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format(Locale.US, "%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static byte[] encrypt(byte[] plain, byte[] ek) throws Exception {
        byte[] iv = new byte[IV_LEN];
        new SecureRandom().nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(ek, "AES"), new GCMParameterSpec(GCM_TAG_BITS, iv));
        byte[] ct = cipher.doFinal(plain);
        byte[] out = new byte[MAGIC.length + IV_LEN + ct.length];
        System.arraycopy(MAGIC, 0, out, 0, MAGIC.length);
        System.arraycopy(iv, 0, out, MAGIC.length, IV_LEN);
        System.arraycopy(ct, 0, out, MAGIC.length + IV_LEN, ct.length);
        return out;
    }

    private static byte[] decrypt(byte[] blob, byte[] ek) throws Exception {
        if (blob.length <= MAGIC.length + IV_LEN) throw new IllegalArgumentException("备份数据不完整");
        for (int i = 0; i < MAGIC.length; i++) {
            if (blob[i] != MAGIC[i]) throw new IllegalArgumentException("不是本助手的云备份");
        }
        byte[] iv = Arrays.copyOfRange(blob, MAGIC.length, MAGIC.length + IV_LEN);
        byte[] ct = Arrays.copyOfRange(blob, MAGIC.length + IV_LEN, blob.length);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(ek, "AES"), new GCMParameterSpec(GCM_TAG_BITS, iv));
        return cipher.doFinal(ct);
    }

    // ===================== 网络 =====================

    private static HttpURLConnection open(String path, String method) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(ENDPOINT + path).openConnection();
        conn.setRequestMethod(method);
        conn.setRequestProperty("User-Agent", UA);
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);
        return conn;
    }

    private static byte[] readAll(InputStream in) throws Exception {
        if (in == null) return new byte[0];
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    private static String appVersion(Context ctx) {
        try {
            return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        } catch (Throwable t) {
            return "";
        }
    }

    // ===================== 对外功能 =====================

    /** 本地状态（不联网，前端用来渲染开关与入口） */
    public static String localStatus(Context ctx) {
        JSONObject ret = new JSONObject();
        try {
            ret.put("ok", true);
            ret.put("vin_ok", !vehicleHash(ctx).isEmpty());
            ret.put("configured", !prefs(ctx).getString("auth", "").isEmpty());
            ret.put("enabled", prefs(ctx).getBoolean("enabled", false));
            ret.put("last_sync", prefs(ctx).getString("last_sync", ""));
            ret.put("pending", prefs(ctx).getBoolean("dirty", false));
            ret.put("has_pass", !prefs(ctx).getString("auth", "").isEmpty());
            // 旧版云备份（口令派生的钥匙）：需要重新设一次口令升级到新版
            ret.put("legacy", !prefs(ctx).getString("auth", "").isEmpty()
                    && !FMT.equals(prefs(ctx).getString("fmt", "")));
        } catch (Throwable t) {
            try { ret.put("ok", false); } catch (Throwable ignored) {}
        }
        return ret.toString();
    }

    /** 只查云端有没有备份（不泄露任何内容） */
    public static void check(Context ctx, Callback cb) {
        new Thread(() -> {
            JSONObject ret = new JSONObject();
            try {
                String h = vehicleHash(ctx);
                if (h.isEmpty()) {
                    ret.put("ok", false);
                    ret.put("code", "no_vin");
                    ret.put("msg", "这台车机读不到完整车架号，无法使用云备份");
                } else {
                    HttpURLConnection conn = open("/fuel/check?h=" + h, "GET");
                    int code = conn.getResponseCode();
                    String body = new String(readAll(code < 400 ? conn.getInputStream() : conn.getErrorStream()),
                            StandardCharsets.UTF_8);
                    JSONObject o = new JSONObject(body);
                    ret.put("ok", code == 200);
                    ret.put("exists", o.optBoolean("exists", false));
                    ret.put("updated_at", o.optString("updatedAt", ""));
                    ret.put("app_version", o.optString("appVersion", ""));
                    ret.put("size", o.optLong("size", 0));
                    ret.put("v", o.optString("v", "1"));
                    if (code != 200) ret.put("msg", "查询云端备份失败（" + code + "）");
                }
            } catch (Throwable t) {
                Log.w(TAG, "check 失败", t);
                try {
                    ret.put("ok", false);
                    ret.put("msg", "查询云端备份失败，请检查车机网络");
                } catch (Throwable ignored) {}
            }
            cb.onResult(ret.toString());
        }).start();
    }

    /**
     * 设置备份口令并立即做第一次上传。
     * 云端已有备份且凭证对不上时一律拒绝 —— 绝不覆盖别人（或自己另一台车）的数据。
     */
    public static void setup(Context ctx, String pass, Callback cb) {
        new Thread(() -> {
            JSONObject ret = new JSONObject();
            try {
                String h = vehicleHash(ctx);
                if (h.isEmpty()) {
                    ret.put("ok", false);
                    ret.put("code", "no_vin");
                    ret.put("msg", "这台车机读不到完整车架号，无法使用云备份");
                    cb.onResult(ret.toString());
                    return;
                }
                if (!passOk(pass)) {
                    ret.put("ok", false);
                    ret.put("msg", passErrMsg());
                    cb.onResult(ret.toString());
                    return;
                }

                String auth = pass;
                byte[] ek = encKey(h);

                // 云端已有新版备份时，必须是本机口令才允许覆盖；旧版（v=1）允许升级覆盖
                HttpURLConnection checkConn = open("/fuel/check?h=" + h, "GET");
                if (checkConn.getResponseCode() == 200) {
                    JSONObject o = new JSONObject(new String(readAll(checkConn.getInputStream()), StandardCharsets.UTF_8));
                    if (o.optBoolean("exists", false) && "2".equals(o.optString("v", "1"))) {
                        String localAuth = prefs(ctx).getString("auth", "");
                        if (localAuth.isEmpty() || !localAuth.equals(auth)) {
                            ret.put("ok", false);
                            ret.put("code", "cloud_taken");
                            ret.put("msg", "云端已经有一份备份，不是这个口令上传的。请用原来的口令恢复，不要覆盖它。");
                            cb.onResult(ret.toString());
                            return;
                        }
                    }
                }

                String json = FuelManager.buildBackupJson(ctx);
                if (json == null) {
                    ret.put("ok", false);
                    ret.put("msg", "读取本地台账失败，请稍后重试");
                    cb.onResult(ret.toString());
                    return;
                }
                byte[] blob = encrypt(json.getBytes(StandardCharsets.UTF_8), ek);
                int code = uploadSync(ctx, h, auth, blob);
                if (code != 200) {
                    ret.put("ok", false);
                    ret.put("msg", code == 401 ? "口令与云端已有的备份对不上"
                            : code == 429 ? "口令试错太频繁，已被锁定，请 1 小时后再试"
                            : "上传云端失败（" + code + "）");
                    cb.onResult(ret.toString());
                    return;
                }

                saveKeys(ctx, auth, ek, sha256Hex(json));
                clearDirty(ctx);
                ret.put("ok", true);
                ret.put("size", blob.length);
                ret.put("msg", "云备份已开启，台账已上传");
            } catch (Throwable t) {
                Log.w(TAG, "setup 失败", t);
                try {
                    ret.put("ok", false);
                    ret.put("msg", "开启云备份失败，请检查车机网络");
                } catch (Throwable ignored) {}
            }
            cb.onResult(ret.toString());
        }).start();
    }

    /** 用已保存的凭证立即上传一次（手动「立即备份」按钮） */
    public static void uploadNow(Context ctx, Callback cb) {
        new Thread(() -> {
            JSONObject ret = new JSONObject();
            if (!UPLOADING.compareAndSet(false, true)) {
                try {
                    ret.put("ok", false);
                    ret.put("msg", "正在上传中，请稍候再试");
                } catch (Throwable ignored) {}
                cb.onResult(ret.toString());
                return;
            }
            try {
                String auth = prefs(ctx).getString("auth", "");
                String h = vehicleHash(ctx);
                if (h.isEmpty()) {
                    ret.put("ok", false);
                    ret.put("code", "no_vin");
                    ret.put("msg", "这台车机读不到完整车架号，无法使用云备份");
                    cb.onResult(ret.toString());
                    return;
                }
                if (auth.isEmpty()) {
                    ret.put("ok", false);
                    ret.put("msg", "还没设置备份口令");
                    cb.onResult(ret.toString());
                    return;
                }
                String json = FuelManager.buildBackupJson(ctx);
                if (json == null) {
                    ret.put("ok", false);
                    ret.put("msg", "读取本地台账失败，请稍后重试");
                    cb.onResult(ret.toString());
                    return;
                }
                byte[] ek = encKey(h);
                byte[] blob = encrypt(json.getBytes(StandardCharsets.UTF_8), ek);
                int code = uploadSync(ctx, h, auth, blob);
                if (code == 200) {
                    saveKeys(ctx, auth, ek, sha256Hex(json));
                    clearDirty(ctx);
                    ret.put("ok", true);
                    ret.put("size", blob.length);
                    ret.put("msg", "已备份到云端");
                } else {
                    ret.put("ok", false);
                    ret.put("msg", code == 401 ? "口令与云端备份对不上，请重新设置口令"
                            : code == 429 ? "口令试错太频繁，已被锁定，请 1 小时后再试"
                            : "上传云端失败（" + code + "）");
                }
            } catch (Throwable t) {
                Log.w(TAG, "uploadNow 失败", t);
                try {
                    ret.put("ok", false);
                    ret.put("msg", "上传云端失败，请检查车机网络");
                } catch (Throwable ignored) {}
            } finally {
                UPLOADING.set(false);
            }
            cb.onResult(ret.toString());
        }).start();
    }

    /**
     * 从云端恢复（重装助手或换车机后使用）。
     * 恢复会覆盖本地台账，FuelManager 内部会先自动导出一份保险备份再替换。
     */
    public static void restore(Context ctx, String pass, Callback cb) {
        new Thread(() -> {
            JSONObject ret = new JSONObject();
            try {
                String h = vehicleHash(ctx);
                if (h.isEmpty()) {
                    ret.put("ok", false);
                    ret.put("code", "no_vin");
                    ret.put("msg", "这台车机读不到完整车架号，无法使用云备份");
                    cb.onResult(ret.toString());
                    return;
                }
                if (!passOk(pass)) {
                    ret.put("ok", false);
                    ret.put("msg", passErrMsg());
                    cb.onResult(ret.toString());
                    return;
                }

                String auth = pass;
                byte[] ek = encKey(h);

                HttpURLConnection conn = open("/fuel/download?h=" + h, "GET");
                conn.setRequestProperty("X-Auth", auth);
                int code = conn.getResponseCode();
                if (code == 401) {
                    ret.put("ok", false);
                    ret.put("msg", "备份口令不对，请重新输入");
                    cb.onResult(ret.toString());
                    return;
                }
                if (code == 429) {
                    ret.put("ok", false);
                    ret.put("msg", "口令试错太频繁，已被锁定，请 1 小时后再试");
                    cb.onResult(ret.toString());
                    return;
                }
                if (code == 404) {
                    ret.put("ok", false);
                    ret.put("msg", "云端没有这台车的备份");
                    cb.onResult(ret.toString());
                    return;
                }
                if (code != 200) {
                    ret.put("ok", false);
                    ret.put("msg", "下载云端备份失败（" + code + "）");
                    cb.onResult(ret.toString());
                    return;
                }

                byte[] blob = readAll(conn.getInputStream());
                String json;
                try {
                    json = new String(decrypt(blob, ek), StandardCharsets.UTF_8);
                } catch (Throwable t) {
                    Log.w(TAG, "解密失败", t);
                    ret.put("ok", false);
                    ret.put("msg", "备份口令不对，或云端数据已损坏");
                    cb.onResult(ret.toString());
                    return;
                }

                // 交给 FuelManager 走与本地导入完全一致的校验 + 保险备份 + 整体替换
                String result = FuelManager.restoreFromJson(ctx, json);
                JSONObject r = new JSONObject(result);
                if (r.optBoolean("ok", false)) {
                    saveKeys(ctx, auth, ek, sha256Hex(json));
                    clearDirty(ctx);
                    AppLogger.i("行程油耗", "台账已从云端恢复（" + r.optInt("records", 0) + " 笔）");
                }
                cb.onResult(result);
            } catch (Throwable t) {
                Log.w(TAG, "restore 失败", t);
                try {
                    ret.put("ok", false);
                    ret.put("msg", "从云端恢复失败，请检查车机网络");
                } catch (Throwable ignored) {}
                cb.onResult(ret.toString());
            }
        }).start();
    }

    /** 查看本机保存的备份口令（只给本机车主看，不联网） */
    public static String revealPassword(Context ctx) {
        JSONObject ret = new JSONObject();
        try {
            String pass = prefs(ctx).getString("auth", "");
            ret.put("ok", !pass.isEmpty());
            ret.put("pass", pass);
            if (pass.isEmpty()) ret.put("msg", "还没设置备份口令");
        } catch (Throwable t) {
            try { ret.put("ok", false); } catch (Throwable ignored) {}
        }
        return ret.toString();
    }

    /** 重设口令：只换下载门的口令，云端密文与内容一字不动 */
    public static void changePassword(Context ctx, String newPass, Callback cb) {
        new Thread(() -> {
            JSONObject ret = new JSONObject();
            try {
                String h = vehicleHash(ctx);
                if (h.isEmpty()) {
                    ret.put("ok", false);
                    ret.put("code", "no_vin");
                    ret.put("msg", "这台车机读不到完整车架号，无法使用云备份");
                    cb.onResult(ret.toString());
                    return;
                }
                if (!passOk(newPass)) {
                    ret.put("ok", false);
                    ret.put("msg", passErrMsg());
                    cb.onResult(ret.toString());
                    return;
                }
                String old = prefs(ctx).getString("auth", "");
                if (old.isEmpty()) {
                    ret.put("ok", false);
                    ret.put("msg", "还没设置备份口令");
                    cb.onResult(ret.toString());
                    return;
                }
                HttpURLConnection conn = open("/fuel/rekey?h=" + h, "POST");
                conn.setDoOutput(true);
                conn.setRequestProperty("X-Auth", old);
                conn.setRequestProperty("X-New-Auth", newPass);
                conn.getOutputStream().close();
                int code = conn.getResponseCode();
                readAll(code < 400 ? conn.getInputStream() : conn.getErrorStream());
                if (code == 200) {
                    prefs(ctx).edit().putString("auth", newPass).apply();
                    ret.put("ok", true);
                    ret.put("msg", "口令已重设");
                } else {
                    ret.put("ok", false);
                    ret.put("msg", code == 401 ? "云端没有这台车的备份，或口令已失效"
                            : code == 429 ? "口令试错太频繁，已被锁定，请 1 小时后再试"
                            : code == 404 ? "云端没有这台车的备份"
                            : "重设口令失败（" + code + "）");
                }
            } catch (Throwable t) {
                Log.w(TAG, "changePassword 失败", t);
                try {
                    ret.put("ok", false);
                    ret.put("msg", "重设口令失败，请检查车机网络");
                } catch (Throwable ignored) {}
            }
            cb.onResult(ret.toString());
        }).start();
    }

    /** 删除云端备份（车主自己选，本机配置一起清掉） */
    public static void deleteCloud(Context ctx, String pass, Callback cb) {
        new Thread(() -> {
            JSONObject ret = new JSONObject();
            try {
                String h = vehicleHash(ctx);
                if (h.isEmpty()) {
                    ret.put("ok", false);
                    ret.put("code", "no_vin");
                    ret.put("msg", "这台车机读不到完整车架号");
                    cb.onResult(ret.toString());
                    return;
                }
                String use = (pass == null || pass.isEmpty()) ? prefs(ctx).getString("auth", "") : pass;
                if (!passOk(use)) {
                    ret.put("ok", false);
                    ret.put("msg", "请输入 4～8 位备份口令再删除");
                    cb.onResult(ret.toString());
                    return;
                }
                HttpURLConnection conn = open("/fuel/delete?h=" + h, "POST");
                conn.setDoOutput(true);
                conn.setRequestProperty("X-Auth", use);
                conn.getOutputStream().close();
                int code = conn.getResponseCode();
                readAll(code < 400 ? conn.getInputStream() : conn.getErrorStream());
                if (code == 200) {
                    prefs(ctx).edit()
                            .remove("auth").remove("ek").remove("fingerprint")
                            .remove("dirty").remove("dirty_since").remove("fmt")
                            .putBoolean("enabled", false)
                            .apply();
                    synchronized (CloudBackup.class) {
                        if (idleTask != null) idleTask.cancel(false);
                        idleTask = null;
                    }
                    ret.put("ok", true);
                    ret.put("msg", "云端备份已删除");
                    AppLogger.i("行程油耗", "云端备份已删除（车主主动）");
                } else {
                    ret.put("ok", false);
                    ret.put("msg", code == 401 ? "备份口令不对，无法删除"
                            : code == 429 ? "口令试错太频繁，已被锁定，请 1 小时后再试"
                            : "删除云端备份失败（" + code + "）");
                }
            } catch (Throwable t) {
                Log.w(TAG, "deleteCloud 失败", t);
                try {
                    ret.put("ok", false);
                    ret.put("msg", "删除云端备份失败，请检查车机网络");
                } catch (Throwable ignored) {}
            }
            cb.onResult(ret.toString());
        }).start();
    }

    /** 关闭云备份（只停本机自动同步，云端已有的备份不动） */
    public static void disable(Context ctx) {
        prefs(ctx).edit()
                .putBoolean("enabled", false)
                .remove("dirty").remove("dirty_since")
                .apply();
        synchronized (CloudBackup.class) {
            if (idleTask != null) idleTask.cancel(false);
            idleTask = null;
        }
        AppLogger.i("行程油耗", "云备份已关闭（云端已有备份保留）");
    }

    /**
     * 台账有改动时调用（记账、改记录、删记录、导入备份之后）。
     * 只记一个「有改动待传」标记并重置延时计时，绝不立刻上传 ——
     * 手工校准要反复改好几次，改一次传一次会撞车。
     */
    public static void maybeSyncInBackground(Context ctx) {
        if (!prefs(ctx).getBoolean("enabled", false)) return;
        if (prefs(ctx).getString("auth", "").isEmpty()) return;
        Context app = ctx.getApplicationContext();
        prefs(app).edit()
                .putBoolean("dirty", true)
                .putLong("dirty_since", System.currentTimeMillis())
                .apply();
        scheduleIdleUpload(app);
    }

    /** 点火 / 助手启动时调用：还有待传改动就补传一次 */
    public static void onVehicleStart(Context ctx) {
        try {
            if (!prefs(ctx).getBoolean("enabled", false)) return;
            if (!prefs(ctx).getBoolean("dirty", false)) return;
            long since = prefs(ctx).getLong("dirty_since", 0L);
            long age = System.currentTimeMillis() - since;
            // 刚改完没多久（还在校准）就点火，先不凑热闹，交给延时任务
            if (age < STARTUP_MIN_AGE_MS) return;
            Context app = ctx.getApplicationContext();
            new Thread(() -> syncIfDirty(app, "点火补传")).start();
        } catch (Throwable t) {
            Log.w(TAG, "onVehicleStart 失败", t);
        }
    }

    /** 每次改动都重置静默计时：只有真的停下来不再改了，才会上传 */
    private static synchronized void scheduleIdleUpload(Context ctx) {
        try {
            if (idleTask != null) idleTask.cancel(false);
            idleTask = IDLE_EXECUTOR.schedule(
                    () -> syncIfDirty(ctx, "静默 " + (IDLE_UPLOAD_MS / 60000) + " 分钟"),
                    IDLE_UPLOAD_MS, TimeUnit.MILLISECONDS);
        } catch (Throwable t) {
            Log.w(TAG, "scheduleIdleUpload 失败", t);
        }
    }

    /**
     * 真正上传一次（自动与手动共用）。同一时刻只允许一条在跑。
     * 内容没变不上传；上传失败保留待传标记，等下一次点火或延时再试。
     */
    private static void syncIfDirty(Context ctx, String reason) {
        if (!UPLOADING.compareAndSet(false, true)) {
            AppLogger.diag("行程油耗", "云端上传已在进行，本次（" + reason + "）跳过");
            return;
        }
        try {
            if (!prefs(ctx).getBoolean("enabled", false)) return;
            if (!prefs(ctx).getBoolean("dirty", false)) return;
            String auth = prefs(ctx).getString("auth", "");
            if (auth.isEmpty()) return;
            String h = vehicleHash(ctx);
            if (h.isEmpty()) return;
            String json = FuelManager.buildBackupJson(ctx);
            if (json == null) return;
            String fp = sha256Hex(json);
            if (fp.equals(prefs(ctx).getString("fingerprint", ""))) {
                clearDirty(ctx);
                return;
            }
            byte[] ek = encKey(h);
            byte[] blob = encrypt(json.getBytes(StandardCharsets.UTF_8), ek);
            int code = uploadSync(ctx, h, auth, blob);
            if (code == 200) {
                saveKeys(ctx, auth, ek, fp);
                clearDirty(ctx);
                AppLogger.diag("行程油耗", "台账已自动同步到云端（" + reason + "，" + blob.length + " 字节）");
            } else {
                AppLogger.diag("行程油耗", "云端自动同步失败（" + code + "），改动仍保留待传，下次再试");
            }
        } catch (Throwable t) {
            Log.w(TAG, "syncIfDirty 失败", t);
        } finally {
            UPLOADING.set(false);
        }
    }

    private static void clearDirty(Context ctx) {
        prefs(ctx).edit().putBoolean("dirty", false).apply();
    }

    // ===================== 内部 =====================

    private static int uploadSync(Context ctx, String hash, String auth, byte[] blob) throws Exception {
        HttpURLConnection conn = open("/fuel/upload?h=" + hash, "POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/octet-stream");
        conn.setRequestProperty("X-Auth", auth);
        conn.setRequestProperty("X-App-Version", appVersion(ctx));
        OutputStream os = conn.getOutputStream();
        os.write(blob);
        os.flush();
        os.close();
        int code = conn.getResponseCode();
        readAll(code < 400 ? conn.getInputStream() : conn.getErrorStream());
        return code;
    }

    private static void saveKeys(Context ctx, String auth, byte[] ek, String fingerprint) {
        prefs(ctx).edit()
                .putString("auth", auth)
                .putString("ek", Base64.encodeToString(ek, Base64.NO_WRAP))
                .putString("fingerprint", fingerprint == null ? "" : fingerprint)
                .putString("last_sync", new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                        .format(new java.util.Date()))
                .putBoolean("enabled", true)
                .putString("fmt", FMT)
                .apply();
    }

}
