package app.onepve.geely2022.utils;

import android.content.Context;
import android.util.Base64;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;

import javax.crypto.Cipher;
import app.onepve.geely2022.utils.PrivilegedExec;
import app.onepve.geely2022.utils.RuntimeEnv;

/**
 * Full-featured pure-Java ADB TCP Client with RSA-2048 authentication
 * Connects to localhost adbd daemon (127.0.0.1:5555) with UID 2000 shell privileges.
 */
public class AdbClient {
    private static final String TAG = "AdbClient";
    private static final int ADB_PORT = 5555;
    private static final int TIMEOUT_MS = 5000;
    // 【2026-12-28 实车 1.0.137】握手/鉴权阶段单独放宽到 10 秒：
    //   车机 adbd 读 /data/misc/adb/adb_keys 实测要 2 秒、还常走两轮 AUTH，
    //   重连时撞上开机/界面启动负载就会超过 5 秒，报 Read timed out。
    //   握手成功后立刻切回 TIMEOUT_MS，命令本身不放松。
    private static final int HANDSHAKE_TIMEOUT_MS = 10000;

    // ADB Protocol Command Constants
    private static final int A_CNXN = 0x4e584e43; // "CNXN"
    private static final int A_AUTH = 0x48545541; // "AUTH"
    private static final int A_OPEN = 0x4e45504f; // "OPEN"
    private static final int A_OKAY = 0x59414b4f; // "OKAY"
    private static final int A_CLSE = 0x45534c43; // "CLSE"
    private static final int A_WRTE = 0x45545257; // "WRTE"

    private static final int ADB_AUTH_TOKEN = 1;
    private static final int ADB_AUTH_SIGNATURE = 2;
    private static final int ADB_AUTH_RSAPUBLICKEY = 3;

    private static final int A_VERSION = 0x01000000;
    private static final int MAX_PAYLOAD = 4096;

    // 【2026-12-07 M6/M7】协议与输出硬上限
    /** 单个 ADB 数据包允许解析的上限；超过即「读完并丢弃」，绝不把未消费的字节留在流里 */
    private static final int MAX_MESSAGE_PAYLOAD = 64 * 1024;
    /** 声明长度超过此值视为协议头损坏，直接断开重连（避免被假长度拖进无底洞） */
    private static final int MAX_DRAIN_PAYLOAD = 8 * 1024 * 1024;
    /** 单条命令输出累计上限，防止 logcat -d / dumpsys 之类大输出把进程撑到 OOM */
    private static final int MAX_OUTPUT_BYTES = 8 * 1024 * 1024;
    /** 流式监听单行上限：无换行的超长行必须强制切分，否则行缓冲无限增长 */
    private static final int MAX_LINE_BYTES = 64 * 1024;
    /** 命令尾部追加的退出码标记：ADB shell 协议在 CLSE 时不给退出码，只能自己回显 */
    private static final String EXIT_MARKER = "__GP_ADB_EXIT__";
    /** 流式会话等待「握手 + 鉴权 + OPEN」完成的硬超时 */
    private static final long STREAM_READY_TIMEOUT_MS = 5000L;

    // ASN.1 SHA-1 DigestInfo header (15 bytes)
    private static final byte[] SHA1_DIGEST_INFO = {
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
    };

    public static class AdbResult {
        public final boolean success;
        public final String output;
        public final String error;
        /** 【2026-12-07 S3】命令真实退出码；-1 表示未取到（传输层失败 / 开关拦截等） */
        public final int exitCode;

        public AdbResult(boolean success, String output, String error) {
            this(success, output, error, -1);
        }

        public AdbResult(boolean success, String output, String error, int exitCode) {
            this.success = success;
            this.output = output != null ? output : "";
            this.error = error != null ? error : "";
            this.exitCode = exitCode;
        }
    }

    private static class AdbMessage {
        public int command;
        public int arg0;
        public int arg1;
        public int dataLength;
        public int dataCheck;
        public int magic;
        public byte[] data;
        /** 【2026-12-07 M6】payload 超过单包上限、已读完并丢弃（流保持同步，但内容丢失） */
    }

    public static boolean isAdbPortOpen() {
        return isAdbPortOpen(null);
    }

    /** ADB 端口探测结果缓存（15 秒 TTL）：热路径（常驻服务 3 秒轮询）绝不反复做 3 次 1 秒探测 */
    private static volatile boolean probeCachedResult = false;
    private static volatile long probeCachedAt = 0L;
    private static final long PROBE_CACHE_TTL_MS = 15_000L;

    /** 带缓存的端口探测（供 executePrivileged 等高频调用使用） */
    public static boolean isAdbPortOpenCached() {
        long now = System.currentTimeMillis();
        if (probeCachedResult && (now - probeCachedAt) < PROBE_CACHE_TTL_MS) {
            return true;
        }
        boolean r = isAdbPortOpen(null);
        probeCachedResult = r;
        probeCachedAt = r ? now : 0L;
        return r;
    }

    /** 立即失效探测缓存（ADB 授权状态变化后调用） */
    public static void clearProbeCache() {
        probeCachedAt = 0L;
        probeCachedResult = false;
    }

    public static void closeAllConnections() {
        // 【2026-12-07 M15 修复】原实现只关普通命令通道（sConnectionHolder），
        //   完全不管 executeStream 建出来的独立 socket —— 车主关掉 ADB 总开关后，
        //   正在跑的 `getevent -l` 按键监听仍然活着，继续往 WebView 推事件，总开关形同虚设。
        AdbStreamSession[] streams;
        synchronized (sStreamSessions) {
            streams = sStreamSessions.toArray(new AdbStreamSession[0]);
            sStreamSessions.clear();
        }
        for (AdbStreamSession session : streams) {
            try {
                session.stop();
            } catch (Exception ignored) {
            }
        }
        synchronized (sConnLock) {
            if (sConnectionHolder != null) {
                sConnectionHolder.close();
                sConnectionHolder = null;
            }
            clearProbeCache();
        }
    }

    /** ADB 探测/连接候选地址：先本机回环，再车机自身 IP（不是 127.0.0.1 时）。 */
    private static java.util.List<String> buildHostCandidates() {
        java.util.List<String> hosts = new java.util.ArrayList<>();
        hosts.add("127.0.0.1");
        String carIp = RuntimeEnv.getCarIpAddress();
        if (carIp != null && !carIp.trim().isEmpty() && !"127.0.0.1".equals(carIp.trim())) {
            hosts.add(carIp.trim());
        }
        return hosts;
    }

    public static boolean isAdbPortOpen(Context context) {
        if (context != null && !PrivilegedExec.isAdbMasterSwitchEnabled(context)) {
            probeCachedResult = false;
            probeCachedAt = 0L;
            return false;
        }
        java.util.List<String> hosts = buildHostCandidates();

        for (String host : hosts) {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(host, ADB_PORT), 1000);
                probeCachedResult = true;
                probeCachedAt = System.currentTimeMillis();
                return true;
            } catch (Exception ignored) {
            }
        }
        probeCachedResult = false;
        probeCachedAt = 0L;
        return false;
    }

    public static JSONObject probeAdbStatus(Context context) {
        JSONObject res = new JSONObject();
        try {
            if (context != null && !PrivilegedExec.isAdbMasterSwitchEnabled(context)) {
                res.put("ready", false);
                res.put("status", "disabled");
                res.put("title", "ADB 特权已停用");
                res.put("details", "ADB 总开关已关闭 (防弹窗保护中)");
                res.put("privilege", "已关闭");
                return res;
            }
            boolean portOpen = isAdbPortOpen(context);
            AdbResult adbRes = execute(context, "id");
            if (adbRes != null && adbRes.success && (adbRes.output.contains("uid=") || adbRes.output.contains("shell") || adbRes.output.contains("root"))) {
                boolean isRoot = adbRes.output.contains("uid=0");
                res.put("ready", true);
                res.put("status", "ready");
                res.put("title", "ADB 已就绪");
                res.put("details", isRoot ? "已直连车机 127.0.0.1:5555 (系统 Root 权限)" : "已直连车机 127.0.0.1:5555 (车机特权 UID 2000)");
                res.put("privilege", isRoot ? "ROOT 特权" : "Shell 2000 特权");
                return res;
            }

            // 仅在真实获取 ROOT (uid=0) 时兼容本地 Shell，普通应用沙盒 (app_xxx) 绝不冒充 ADB 就绪
            String shRes = PrivilegedExec.executeShell("id");
            if (shRes != null && shRes.contains("uid=0")) {
                res.put("ready", true);
                res.put("status", "root_shell");
                res.put("title", "ROOT 特权已就绪");
                res.put("details", "本地 Root 环境就绪 (" + shRes.trim() + ")");
                res.put("privilege", "ROOT 特权");
                return res;
            }

            // 仅在真实执行通 ADB 或 Shell ROOT 时才标为 ready
            res.put("ready", false);
            res.put("status", portOpen ? "port_open" : "offline");
            res.put("title", portOpen ? "ADB 端口已开放" : "ADB 未就绪");
            res.put("details", portOpen ? "5555 端口响应中 (未授权/受限模式)" : "端口未开放或未授权");
            res.put("privilege", "受限模式");
        } catch (Exception e) {
            try {
                res.put("ready", false);
                res.put("title", "ADB 探测异常");
                res.put("details", e.getMessage());
            } catch (Exception ignored) {}
        }
        return res;
    }

    /**
     * 常驻 ADB TCP 长连接复用器 (Persistent Connection Pool)
     * 避免每次执行命令重复计算耗时的 2048 位 RSA 密码学签名，
     * 将指令下发与应用冻结耗时从 1~2 秒压降至 20~50 毫秒 (极速秒级响应)。
     */
    private static class AdbConnectionHolder {
        Socket socket;
        OutputStream out;
        InputStream in;
        int nextLocalId = 1;

        boolean isHealthy() {
            return socket != null && socket.isConnected() && !socket.isClosed() 
                    && !socket.isInputShutdown() && !socket.isOutputShutdown();
        }

        void close() {
            if (socket != null) {
                try {
                    socket.close();
                } catch (Exception ignored) {}
            }
            socket = null;
            out = null;
            in = null;
        }
    }

    private static AdbConnectionHolder sConnectionHolder = null;
    private static final Object sConnLock = new Object();

    private static AdbConnectionHolder getOrCreateConnection(Context context) throws Exception {
        if (context != null && !PrivilegedExec.isAdbMasterSwitchEnabled(context)) {
            throw new Exception("ADB 总开关已关闭");
        }
        if (sConnectionHolder != null && sConnectionHolder.isHealthy()) {
            return sConnectionHolder;
        }

        if (sConnectionHolder != null) {
            sConnectionHolder.close();
            sConnectionHolder = null;
        }

        Socket socket = null;
        java.util.List<String> hosts = buildHostCandidates();

        Exception lastConnectEx = null;
        for (String host : hosts) {
            try {
                socket = new Socket();
                socket.setTcpNoDelay(true);
                socket.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
                socket.connect(new InetSocketAddress(host, ADB_PORT), 1200);
                break;
            } catch (Exception e) {
                lastConnectEx = e;
                socket = null;
            }
        }

        if (socket == null) {
            throw new Exception("ADB 端口未开放 (5555 连接失败: " + (lastConnectEx != null ? lastConnectEx.getMessage() : "超时") + ")");
        }

        OutputStream out = socket.getOutputStream();
        InputStream in = socket.getInputStream();

        // 【2026-12-28 实车 1.0.137】握手/鉴权阶段单独用 10 秒宽松超时，并把超时原因写清楚：
        //   车机 adbd 读 /data/misc/adb/adb_keys 实测要 2 秒、还常走两轮 AUTH，
        //   重连时撞上开机/界面启动负载就会超过原来的 5 秒，报 Read timed out。
        try {
            // 1. Send CNXN Handshake
            byte[] cnxnPayload = "host::\0".getBytes(StandardCharsets.UTF_8);
            sendPacket(out, A_CNXN, A_VERSION, MAX_PAYLOAD, cnxnPayload);

            // 2. Read Response (CNXN or AUTH)
            AdbMessage resp = readMessage(in);
            if (resp == null) {
                throw new Exception("车机 ADB 守护进程无响应");
            }

            // Handle AUTH Challenge
            if (resp.command == A_AUTH && resp.arg0 == ADB_AUTH_TOKEN) {
                KeyPair keyPair = getOrCreateAdbKeyPair(context);
                if (keyPair == null) {
                    throw new Exception("无法生成 ADB RSA 密钥对");
                }

                // 2a. Sign token with RSA private key
                byte[] token = resp.data;
                byte[] signature = signToken(keyPair.getPrivate(), token);
                if (signature != null) {
                    sendPacket(out, A_AUTH, ADB_AUTH_SIGNATURE, 0, signature);
                    resp = readMessage(in);
                }

                // 2b. If adbd still requires public key registration
                if (resp != null && resp.command == A_AUTH && resp.arg0 == ADB_AUTH_TOKEN) {
                    byte[] pubKeyPayload = formatAdbPublicKey((RSAPublicKey) keyPair.getPublic());
                    sendPacket(out, A_AUTH, ADB_AUTH_RSAPUBLICKEY, 0, pubKeyPayload);
                    resp = readMessage(in);
                }
            }

            if (resp == null || resp.command != A_CNXN) {
                String cmdHex = (resp != null) ? "0x" + Integer.toHexString(resp.command) : "NULL";
                throw new Exception("ADB 鉴权未通过 (" + cmdHex + ")");
            }
        } catch (java.net.SocketTimeoutException te) {
            try { socket.close(); } catch (Exception ignored) {}
            throw new Exception("ADB 鉴权超时（车机 10 秒内没回应，可能正忙）");
        } catch (Exception e) {
            // 握手没走完就把半开连接关掉，避免残留
            try { socket.close(); } catch (Exception ignored) {}
            throw e;
        }
        // 握手完成后切回命令回执超时（5 秒），命令本身不放松
        socket.setSoTimeout(TIMEOUT_MS);

        AdbConnectionHolder holder = new AdbConnectionHolder();
        holder.socket = socket;
        holder.out = out;
        holder.in = in;
        sConnectionHolder = holder;
        return holder;
    }

    public static AdbResult execute(Context context, String command) {
        if (context != null && !PrivilegedExec.isAdbMasterSwitchEnabled(context)) {
            return new AdbResult(false, "", "ADB 总开关已关闭");
        }
        // 前置熔断保护：若当前无就绪连接且 5555 端口未开放，0ms 立即短路跳过，杜绝超时等待
        if (sConnectionHolder == null || !sConnectionHolder.isHealthy()) {
            if (!isAdbPortOpenCached()) {
                return new AdbResult(false, "", "ADB 端口未开放 (5555)");
            }
        }
        // 【2026-12-07 M8 部分修复】原实现把「整条命令 + 100ms 退避 + 重试」全部锁在 sConnLock 内，
        //   前台应用探测（1500ms）、屏保（3000ms）、网络策略（600ms）等高频轮询方全部排在这一把锁上，
        //   任一命令卡到 TIMEOUT_MS=5000 就把其他调用方一起拖死。
        //   现在把重试前的退避 sleep 移出锁：锁只包住「建立/切换连接 + 单次命令收发」。
        //   ⚠️ 仍未做完全并发：单条 TCP 连接上多路 stream 需要按 localId 分流调度，
        //      属于协议层改造，本次不动，避免引入主链路不可用的风险。
        Exception firstError;
        synchronized (sConnLock) {
            try {
                AdbResult first = executeInternal(context, command);
                // 【2026-12-24 实车 297449】命令没拿到退出标记（error 带「未取得命令退出码」）时，
                //   说明这条复用连接上混进了上一条超时命令的残包，再拿它发命令只会一直错。
                //   以前这种失败不抛异常、直接返回失败 → 「放行系统安装校验」明明授权正常却报失败。
                //   这里按异常同路处理：作废连接、退避后重连再跑一次。
                if (first.success || !first.error.contains("未取得命令退出码")) {
                    return first;
                }
                firstError = new Exception(first.error);
                if (sConnectionHolder != null) {
                    sConnectionHolder.close();
                    sConnectionHolder = null;
                }
            } catch (Exception e) {
                firstError = e;
                // 如果当前复用通道因超时或休眠断开，标记作废，等下重连
                if (sConnectionHolder != null) {
                    sConnectionHolder.close();
                    sConnectionHolder = null;
                }
            }
        }
        // 退避必须在锁外：否则睡 100ms 期间所有其他调用方都排着队白等
        try {
            Thread.sleep(100);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new AdbResult(false, "", "ADB 执行被中断: " + firstError.getMessage());
        }
        synchronized (sConnLock) {
            try {
                return executeInternal(context, command);
            } catch (Exception retryEx) {
                Log.e(TAG, "ADB execution error after retry: " + retryEx.getMessage(), retryEx);
                return new AdbResult(false, "", retryEx.getMessage());
            }
        }
    }

    private static AdbResult executeInternal(Context context, String command) throws Exception {
        AdbConnectionHolder holder = getOrCreateConnection(context);
        int localId = ++holder.nextLocalId;

        String cleanCmd = command != null ? command.trim() : "";
        if (cleanCmd.startsWith("adb shell ")) {
            cleanCmd = cleanCmd.substring("adb shell ".length()).trim();
        } else if (cleanCmd.startsWith("adb ")) {
            cleanCmd = cleanCmd.substring("adb ".length()).trim();
        }
        // 【2026-12-07 S3 修复】ADB 的 `shell:` 协议在 CLSE 时不给退出码，原实现因此
        //   无条件 return success=true ——「命令不存在 / 权限拒绝 / 参数错误」全都报成功，
        //   错误文本只是混在 output 里，上层（Wi-Fi/蓝牙/热点切换、桌面卡片编辑）据此
        //   提示「已执行」但状态根本没变。
        //   现在在命令尾部追加一行回显真实退出码，收到 CLSE 后解析出来，
        //   success 只在 exitCode == 0 时为 true；标记行本身从 output 里剔除，
        //   因此 probeAdbStatus 靠 output.contains("uid=") 的判定不受影响。
        String shellCmd = "shell:" + cleanCmd + "\n" + "echo \"" + EXIT_MARKER + "$?\"\0";
        byte[] openPayload = shellCmd.getBytes(StandardCharsets.UTF_8);
        sendPacket(holder.out, A_OPEN, localId, 0, openPayload);

        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        int remoteId = 0;
        boolean truncated = false;

        while (true) {
            AdbMessage msg;
            try {
                msg = readMessage(holder.in);
            } catch (java.net.SocketTimeoutException te) {
                // 【2026-12-28】区分阶段：命令回执超时（不是鉴权超时），方便下次一眼定位
                throw new Exception("ADB 命令回执超时（5 秒内没等到车机回应）");
            }
            if (msg == null) {
                throw new Exception("ADB 会话意外中断 (EOF)");
            }

            if (msg.command == A_OKAY) {
                remoteId = msg.arg0;
            } else if (msg.command == A_WRTE) {
                if (msg.data != null && msg.data.length > 0) {
                    // 【2026-12-07 M7 修复】输出累计硬上限，防止 logcat -d / dumpsys
                    //   这类大输出把 ByteArrayOutputStream 撑到 OOM。超限后停止累积，
                    //   但仍继续把后续包 ACK 掉，保证协议流不失步。
                    if (outputStream.size() < MAX_OUTPUT_BYTES) {
                        int room = MAX_OUTPUT_BYTES - outputStream.size();
                        int n = Math.min(room, msg.data.length);
                        outputStream.write(msg.data, 0, n);
                        if (n < msg.data.length) {
                            truncated = true;
                        }
                    } else {
                        truncated = true;
                    }
                }
                sendPacket(holder.out, A_OKAY, localId, remoteId, new byte[0]);
            } else if (msg.command == A_CLSE) {
                sendPacket(holder.out, A_CLSE, localId, remoteId, new byte[0]);
                break;
            }
        }

        String raw = outputStream.toString("UTF-8").trim();
        int exitCode = -1;
        String output = raw;
        int markerAt = raw.lastIndexOf(EXIT_MARKER);
        if (markerAt >= 0) {
            output = raw.substring(0, markerAt).trim();
            String tail = raw.substring(markerAt + EXIT_MARKER.length()).trim();
            try {
                exitCode = Integer.parseInt(tail);
            } catch (NumberFormatException e) {
                // 回显被截断或混入杂字符：拿不到退出码就不能报成功。
                exitCode = -1;
            }
        }

        boolean success = exitCode == 0;
        String error = "";
        if (!success) {
            error = exitCode < 0 ? "未取得命令退出码 (输出被截断或回显异常)" : "命令退出码 " + exitCode;
        }
        if (truncated) {
            error = error.isEmpty() ? "输出超过 " + (MAX_OUTPUT_BYTES / (1024 * 1024)) + " MB 上限，已截断"
                    : error + "；输出超过上限，已截断";
        }
        return new AdbResult(success, output, error, exitCode);
    }

    public interface AdbStreamCallback {
        void onLine(String line);
        void onComplete(boolean success, String error);
    }

    public static class AdbStreamSession {
        private final Socket socket;
        private volatile boolean stopped = false;
        /** 【2026-12-07 S4】握手 + 鉴权 + shell 通道建立完成信号 */
        private final java.util.concurrent.CountDownLatch readyLatch = new java.util.concurrent.CountDownLatch(1);
        /** 【2026-12-07 S4】onComplete 只允许触发一次，避免「超时分支」与「后台线程」重复通知前端 */
        private final java.util.concurrent.atomic.AtomicBoolean completed =
                new java.util.concurrent.atomic.AtomicBoolean(false);

        public AdbStreamSession(Socket socket) {
            this.socket = socket;
        }

        public void stop() {
            stopped = true;
            if (socket != null) {
                try {
                    socket.close();
                } catch (Exception ignored) {}
            }
            // 唤醒仍在等待握手结果的 executeStream，避免它白等到超时
            readyLatch.countDown();
        }

        public boolean isStopped() {
            return stopped;
        }

        /** 后台线程在 shell 通道真正建立（收到首个 OKAY）时调用 */
        void markReady() {
            readyLatch.countDown();
        }

        /** 等待握手 + 鉴权完成；返回 true 表示通道已建立，可以放心告诉调用方「监听已开启」 */
        boolean awaitReady(long timeoutMs) {
            try {
                return readyLatch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }

        /** 统一收口 onComplete：主动 stop 的会话不再回调，且保证只回调一次 */
        void finish(AdbStreamCallback callback, boolean success, String error) {
            if (callback == null || stopped) return;
            if (!completed.compareAndSet(false, true)) return;
            callback.onComplete(success, error != null ? error : "");
        }
    }

    /** 【2026-12-07 M15】所有存活的流式会话登记簿：closeAllConnections 必须把它们一并关掉 */
    private static final java.util.Set<AdbStreamSession> sStreamSessions =
            java.util.Collections.synchronizedSet(new java.util.HashSet<AdbStreamSession>());

    public static AdbStreamSession executeStream(Context context, String command, AdbStreamCallback callback) {
        if (context != null && !PrivilegedExec.isAdbMasterSwitchEnabled(context)) {
            if (callback != null) {
                callback.onComplete(false, "ADB 总开关已关闭");
            }
            return null;
        }
        Socket socket = null;
        try {
            java.util.List<String> hosts = buildHostCandidates();

            Exception lastConnectEx = null;
            for (String host : hosts) {
                try {
                    socket = new Socket();
                    socket.setTcpNoDelay(true);
                    socket.setSoTimeout(0); // 流式监听无需超时自动断开
                    socket.connect(new InetSocketAddress(host, ADB_PORT), 1200);
                    break;
                } catch (Exception e) {
                    lastConnectEx = e;
                    socket = null;
                }
            }

            if (socket == null) {
                if (callback != null) {
                    callback.onComplete(false, "ADB 端口未开放 (5555 连接失败: " + (lastConnectEx != null ? lastConnectEx.getMessage() : "超时") + ")");
                }
                return null;
            }

            final Socket finalSocket = socket;
            final AdbStreamSession session = new AdbStreamSession(finalSocket);
            sStreamSessions.add(session);

            Thread streamThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        OutputStream out = finalSocket.getOutputStream();
                        InputStream in = finalSocket.getInputStream();

                        // 1. Send CNXN Handshake
                        byte[] cnxnPayload = "host::\0".getBytes(StandardCharsets.UTF_8);
                        sendPacket(out, A_CNXN, A_VERSION, MAX_PAYLOAD, cnxnPayload);

                        // 2. Read Response (CNXN or AUTH)
                        AdbMessage resp = readMessage(in);
                        if (resp == null) {
                            session.finish(callback, false, "车机 ADB 守护进程无响应");
                            return;
                        }

                        if (resp.command == A_AUTH && resp.arg0 == ADB_AUTH_TOKEN) {
                            KeyPair keyPair = getOrCreateAdbKeyPair(context);
                            if (keyPair == null) {
                                session.finish(callback, false, "无法生成 ADB RSA 密钥对");
                                return;
                            }
                            byte[] token = resp.data;
                            byte[] signature = signToken(keyPair.getPrivate(), token);
                            if (signature != null) {
                                sendPacket(out, A_AUTH, ADB_AUTH_SIGNATURE, 0, signature);
                                resp = readMessage(in);
                            }
                            if (resp != null && resp.command == A_AUTH && resp.arg0 == ADB_AUTH_TOKEN) {
                                byte[] pubKeyPayload = formatAdbPublicKey((RSAPublicKey) keyPair.getPublic());
                                sendPacket(out, A_AUTH, ADB_AUTH_RSAPUBLICKEY, 0, pubKeyPayload);
                                resp = readMessage(in);
                            }
                        }

                        if (resp == null || resp.command != A_CNXN) {
                            String cmdHex = (resp != null) ? "0x" + Integer.toHexString(resp.command) : "NULL";
                            session.finish(callback, false, "ADB 鉴权未通过 (" + cmdHex + ")");
                            return;
                        }

                        // 3. Send OPEN command for shell
                        int localId = 1;
                        String shellCmd = "shell:" + command + "\0";
                        byte[] openPayload = shellCmd.getBytes(StandardCharsets.UTF_8);
                        sendPacket(out, A_OPEN, localId, 0, openPayload);

                        // 4. Read Response Loop
                        int remoteId = 0;
                        boolean channelOpened = false;
                        ByteArrayOutputStream lineBuf = new ByteArrayOutputStream();

                        while (!session.isStopped()) {
                            AdbMessage msg = readMessage(in);
                            if (msg == null) break;

                            if (msg.command == A_OKAY) {
                                remoteId = msg.arg0;
                                if (!channelOpened) {
                                    // 【2026-12-07 S4】adbd 已接受 shell 服务，通道真正建立
                                    channelOpened = true;
                                    session.markReady();
                                }
                            } else if (msg.command == A_WRTE) {
                                if (msg.data != null && msg.data.length > 0) {
                                    for (byte b : msg.data) {
                                        if (b == '\n') {
                                            String line = lineBuf.toString("UTF-8").trim();
                                            lineBuf.reset();
                                            if (!line.isEmpty() && callback != null && !session.isStopped()) {
                                                callback.onLine(line);
                                            }
                                        } else if (b != '\r') {
                                            lineBuf.write(b);
                                            // 【2026-12-07 M7 修复】无换行的超长行必须强制切分，
                                            //   否则 lineBuf 无限增长直到 OOM（dumpsys 二进制段、getevent 长行）。
                                            if (lineBuf.size() >= MAX_LINE_BYTES) {
                                                String chunk = lineBuf.toString("UTF-8").trim();
                                                lineBuf.reset();
                                                if (!chunk.isEmpty() && callback != null && !session.isStopped()) {
                                                    callback.onLine(chunk);
                                                }
                                            }
                                        }
                                    }
                                }
                                sendPacket(out, A_OKAY, localId, remoteId, new byte[0]);
                            } else if (msg.command == A_CLSE) {
                                sendPacket(out, A_CLSE, localId, remoteId, new byte[0]);
                                if (!channelOpened) {
                                    // shell 服务被 adbd 直接拒绝（命令不存在 / 权限不足），从未建立过通道
                                    session.finish(callback, false, "ADB 已拒绝执行该监听命令");
                                }
                                break;
                            }
                        }

                        if (lineBuf.size() > 0 && callback != null && !session.isStopped()) {
                            String remaining = lineBuf.toString("UTF-8").trim();
                            if (!remaining.isEmpty()) {
                                callback.onLine(remaining);
                            }
                        }

                        session.finish(callback, true, "");
                    } catch (Exception e) {
                        if (!session.isStopped()) {
                            Log.e(TAG, "ADB stream error: " + e.getMessage(), e);
                            session.finish(callback, false, e.getMessage());
                        }
                    } finally {
                        session.stop();
                        sStreamSessions.remove(session);
                    }
                }
            }, "AdbStreamThread");
            // 【2026-12-07 S4 修复】原实现未设 daemon：进程退出时该线程会挂住 JVM，
            //   与本文件其他后台线程（PrivilegedExec 等处）统一设 daemon 的做法不一致。
            streamThread.setDaemon(true);
            streamThread.start();

            // 【2026-12-07 S4 修复】原实现在握手/鉴权完成前就 return session，
            //   调用方（MainActivity.startKeyEventCapture）用 session != null 判成功 →
            //   UI 立刻显示「监听中」，但鉴权失败要等后台线程才通知，按键事件一条都不会来。
            //   现在等通道真正建立后再返回，失败一律返回 null。
            if (!session.awaitReady(STREAM_READY_TIMEOUT_MS)) {
                session.finish(callback, false, "ADB 握手或鉴权超时，监听未启动");
                session.stop();
                sStreamSessions.remove(session);
                return null;
            }
            if (session.isStopped()) {
                sStreamSessions.remove(session);
                return null;
            }

            return session;
        } catch (Exception e) {
            Log.e(TAG, "ADB executeStream error: " + e.getMessage(), e);
            if (callback != null) {
                callback.onComplete(false, e.getMessage());
            }
            if (socket != null) {
                try {
                    socket.close();
                } catch (Exception ignored) {}
            }
            return null;
        }
    }

    private static void sendPacket(OutputStream out, int cmd, int arg0, int arg1, byte[] data) throws Exception {
        int length = (data != null) ? data.length : 0;
        int check = 0;
        if (data != null) {
            for (byte b : data) {
                check += (b & 0xFF);
            }
        }
        int magic = cmd ^ 0xFFFFFFFF;

        ByteBuffer header = ByteBuffer.allocate(24);
        header.order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(cmd);
        header.putInt(arg0);
        header.putInt(arg1);
        header.putInt(length);
        header.putInt(check);
        header.putInt(magic);

        out.write(header.array());
        if (data != null && data.length > 0) {
            out.write(data);
        }
        out.flush();
    }

    private static AdbMessage readMessage(InputStream in) throws Exception {
        byte[] headerBuf = readExact(in, 24);
        if (headerBuf == null) return null;

        ByteBuffer header = ByteBuffer.wrap(headerBuf);
        header.order(ByteOrder.LITTLE_ENDIAN);

        AdbMessage msg = new AdbMessage();
        msg.command = header.getInt();
        msg.arg0 = header.getInt();
        msg.arg1 = header.getInt();
        msg.dataLength = header.getInt();
        msg.dataCheck = header.getInt();
        msg.magic = header.getInt();

        // 【2026-12-07 M6 修复】协议头必须校验。原实现把 dataCheck / magic 读出来就丢，
        //   且 dataLength 超过 64KB 时直接返回空 data —— 声明的 payload 字节全部留在
        //   socket 缓冲区里，下一次 readMessage 会把这堆数据当 24 字节头解析，整个协议流错位、
        //   后续所有命令返回垃圾直到重连。
        if (msg.magic != (msg.command ^ 0xFFFFFFFF)) {
            throw new Exception("ADB 协议头校验失败 (magic 与 command 不匹配: 0x"
                    + Integer.toHexString(msg.command) + ")");
        }
        if (msg.dataLength < 0 || msg.dataLength > MAX_DRAIN_PAYLOAD) {
            // 长度离谱（负数或天量）说明流已经错乱，无法安全跳过，直接断开让上层重连。
            throw new Exception("ADB 协议头长度异常 (" + msg.dataLength + " 字节)");
        }

        if (msg.dataLength == 0) {
            msg.data = new byte[0];
            return msg;
        }

        if (msg.dataLength <= MAX_MESSAGE_PAYLOAD) {
            byte[] data = readExact(in, msg.dataLength);
            if (data == null) {
                throw new Exception("ADB 数据包读取中断 (EOF)");
            }
            // dataCheck 只对 payload 求和；不一致说明包已损坏。
            // 【2026-12-07 决策】这里只记警告不抛异常：magic 校验已经能可靠抓住「流错位」，
            //   而校验和各家 adbd 实现口径不一（部分固件恒发 0），一旦误判会让整条 ADB
            //   通道在车机上彻底不可用。宁可记日志也不牺牲可用性。
            int check = 0;
            for (byte b : data) {
                check += (b & 0xFF);
            }
            if (check != msg.dataCheck) {
                Log.w(TAG, "ADB 数据包校验和不匹配 (声明 " + msg.dataCheck + " / 实际 " + check + ")，已按现状接收");
            }
            msg.data = data;
            return msg;
        }

        // 超长 payload：必须把声明的字节数全部读走并丢弃，保持流同步，否则后续全部错位。
        discardExactly(in, msg.dataLength);
        msg.data = new byte[0];
        return msg;
    }

    /** 读满并丢弃 length 字节（保持协议流同步，防止超长 payload 让后续解析错位） */
    private static void discardExactly(InputStream in, int length) throws Exception {
        byte[] sink = new byte[8192];
        int remaining = length;
        while (remaining > 0) {
            int want = Math.min(sink.length, remaining);
            int read = in.read(sink, 0, want);
            if (read == -1) {
                throw new Exception("ADB 超长数据包丢弃中途断开 (剩余 " + remaining + " 字节)");
            }
            remaining -= read;
        }
    }

    private static byte[] readExact(InputStream in, int length) throws Exception {
        if (length < 0) {
            throw new Exception("读取长度非法: " + length);
        }
        byte[] buffer = new byte[length];
        int totalRead = 0;
        while (totalRead < length) {
            int read = in.read(buffer, totalRead, length - totalRead);
            if (read == -1) {
                if (totalRead == 0) return null;
                throw new Exception("Unexpected EOF while reading " + length + " bytes (got " + totalRead + ")");
            }
            totalRead += read;
        }
        return buffer;
    }

    // ==================== ADB Key & Crypto Helpers ====================

    private static KeyPair getOrCreateAdbKeyPair(Context context) {
        try {
            File keyFile = new File(context.getFilesDir(), "adbkey");
            if (keyFile.exists() && keyFile.length() > 0) {
                byte[] encKey = new byte[(int) keyFile.length()];
                try (FileInputStream fis = new FileInputStream(keyFile)) {
                    fis.read(encKey);
                }
                PKCS8EncodedKeySpec spec = new PKCS8EncodedKeySpec(encKey);
                KeyFactory kf = KeyFactory.getInstance("RSA");
                PrivateKey privKey = kf.generatePrivate(spec);
                if (privKey instanceof RSAPrivateCrtKey) {
                    RSAPrivateCrtKey crt = (RSAPrivateCrtKey) privKey;
                    RSAPublicKeySpec pubSpec = new RSAPublicKeySpec(crt.getModulus(), crt.getPublicExponent());
                    RSAPublicKey pubKey = (RSAPublicKey) kf.generatePublic(pubSpec);
                    return new KeyPair(pubKey, privKey);
                }
            }

            // Generate new RSA 2048 key
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
            kpg.initialize(2048);
            KeyPair kp = kpg.generateKeyPair();

            try (FileOutputStream fos = new FileOutputStream(keyFile)) {
                fos.write(kp.getPrivate().getEncoded());
            }
            // 【2026-12-07 加固】ADB 私钥明文落盘后必须收窄权限：仅本应用属主可读写。
            //   原实现用默认权限创建文件，同机其他应用若能读到 filesDir 派生路径，
            //   就等于拿到「以本应用身份连车机 ADB」的凭据。失败不影响主流程。
            try {
                keyFile.setReadable(false, false); // 先清掉所有其他人的读权限
                keyFile.setReadable(true, true);   // 仅属主可读
                keyFile.setWritable(false, false);
                keyFile.setWritable(true, true);   // 仅属主可写
            } catch (Throwable ignored) {}
            return kp;
        } catch (Exception e) {
            Log.e(TAG, "Failed to load/generate ADB key: " + e.getMessage(), e);
            return null;
        }
    }

    private static byte[] signToken(PrivateKey privateKey, byte[] token) {
        try {
            byte[] digestInfo = new byte[SHA1_DIGEST_INFO.length + token.length];
            System.arraycopy(SHA1_DIGEST_INFO, 0, digestInfo, 0, SHA1_DIGEST_INFO.length);
            System.arraycopy(token, 0, digestInfo, SHA1_DIGEST_INFO.length, token.length);

            Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
            cipher.init(Cipher.ENCRYPT_MODE, privateKey);
            return cipher.doFinal(digestInfo);
        } catch (Exception e) {
            Log.e(TAG, "Failed to sign token: " + e.getMessage(), e);
            return null;
        }
    }

    private static byte[] formatAdbPublicKey(RSAPublicKey publicKey) {
        try {
            BigInteger n = publicKey.getModulus();
            BigInteger e = publicKey.getPublicExponent();

            int wordCount = 64; // 2048 / 32 = 64 words
            BigInteger r32 = BigInteger.ONE.shiftLeft(32);

            BigInteger n0 = n.remainder(r32);
            BigInteger n0inv = r32.subtract(n0.modInverse(r32)).remainder(r32);

            int[] nWords = new int[wordCount];
            BigInteger tempN = n;
            for (int i = 0; i < wordCount; i++) {
                nWords[i] = tempN.remainder(r32).intValue();
                tempN = tempN.shiftRight(32);
            }

            BigInteger rr = BigInteger.ONE.shiftLeft(4096).mod(n);
            int[] rrWords = new int[wordCount];
            BigInteger tempRr = rr;
            for (int i = 0; i < wordCount; i++) {
                rrWords[i] = tempRr.remainder(r32).intValue();
                tempRr = tempRr.shiftRight(32);
            }

            ByteBuffer buf = ByteBuffer.allocate(4 + 4 + wordCount * 4 + wordCount * 4 + 4);
            buf.order(ByteOrder.LITTLE_ENDIAN);
            buf.putInt(wordCount);
            buf.putInt(n0inv.intValue());
            for (int w : nWords) buf.putInt(w);
            for (int w : rrWords) buf.putInt(w);
            buf.putInt(e.intValue());

            String b64 = Base64.encodeToString(buf.array(), Base64.NO_WRAP);
            String fullKeyStr = b64 + " onepve@geely\0";
            return fullKeyStr.getBytes(StandardCharsets.UTF_8);
        } catch (Exception ex) {
            Log.e(TAG, "Failed to format ADB pubkey: " + ex.getMessage(), ex);
            return new byte[0];
        }
    }
}
