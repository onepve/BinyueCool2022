package app.onepve.geely2022.server;

import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.widget.Toast;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import app.onepve.geely2022.utils.UploadNoticeOverlay;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.json.JSONArray;
import org.json.JSONObject;
import app.onepve.geely2022.utils.AppLogger;
import app.onepve.geely2022.utils.PrivilegedExec;
import app.onepve.geely2022.utils.RuntimeEnv;
import app.onepve.geely2022.utils.StorageOps;

public class WebServer {

    private static final String TAG = "GeelyWebServer";
    /** 归入 9 大规范日志域中的「电源与系统」（常驻域），保证绑定过程进 guard.log 不被环形缓冲冲掉 */
    private static final String MODULE = "电源与系统";

    public interface WebServerCallback {
        void onUrlPushed(String url, String fileName);
        void onFileUploaded(File file);
        void onActionRequested(String action);
        void onAdbCommandPushed(String command, boolean autoExec);
    }

    private static final int PORT = 8888;

    // 【2026-12-07】请求体上限，防 Content-Length 伪造导致车机 OOM
    private static final int MAX_BODY_BYTES = 16 * 1024 * 1024;

    // 【2026-12-07 L1】单连接 socket 读超时 + 固定线程池有界队列。
    // 原实现每连接裸起一个线程且全文无 setSoTimeout：攻击者开几百个连接、
    // 每人只发 1 个字节就挂住，线程全部卡死在头部单字节读上，后续连接全挂。
    private static final int SOCKET_TIMEOUT_MS = 15000;
    private static final int MAX_WORKER_THREADS = 8;
    private static final int MAX_PENDING_CONNECTIONS = 32;
    private final ExecutorService clientPool = new ThreadPoolExecutor(
            MAX_WORKER_THREADS, MAX_WORKER_THREADS, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<Runnable>(MAX_PENDING_CONNECTIONS),
            new ThreadPoolExecutor.AbortPolicy());

    // 【2026-12-07 M5】上传会话表：车机不再直接写正式文件名，全程写 .part 临时文件，
    // 只有收到「最后一片」才改名成正式文件；中途全失败则删临时文件，
    // 车机 Download 里永远不会留下带空洞的残缺包。
    // key = 目标目录绝对路径 + "|" + 逻辑文件名（首片定名后由服务端记账）
    private static final ConcurrentHashMap<String, UploadSession> uploadSessions = new ConcurrentHashMap<>();

    /** 一个上传会话：已确定的临时文件与逻辑文件名 */
    private static final class UploadSession {
        final File partFile;       // 实际落盘位置（xxx.apk.part）
        final String logicalName;  // 传完后要改成的正式文件名
        final String requestedName; // 客户端首片报上来的原始文件名（后续分片改用 savedName）
        final File dir;
        final long createdAt;

        UploadSession(File dir, File partFile, String logicalName, String requestedName) {
            this.dir = dir;
            this.partFile = partFile;
            this.logicalName = logicalName;
            this.requestedName = requestedName;
            this.createdAt = System.currentTimeMillis();
        }
    }

    /** 会话超时：超过该时长没有新分片，就判定上传已中止，清掉残留临时文件 */
    private static final long UPLOAD_SESSION_TTL_MS = 10 * 60 * 1000L;
    /** 会话表硬上限，防止未鉴权端点把内存撑爆 */
    private static final int MAX_UPLOAD_SESSIONS = 64;

    private final Context context;
    // callback 可被前台宿主（界面/服务）热替换；volatile 保证跨线程可见，
    // 实际调用均经 mainHandler.post 切主线程执行
    private volatile WebServerCallback callback;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private ServerSocket serverSocket;
    private volatile boolean isRunning = false;

    // 【2026-12-07】当前绑定到的局域网 IP，供界面显示与日志排查
    private volatile String boundIp;

    // 【2026-12-07】网络变化监听：Wi-Fi 切换/热点断开时自动重绑
    private ConnectivityManager.NetworkCallback networkCallback;
    private final Handler rebindHandler = new Handler(Looper.getMainLooper());
    private Runnable pendingRebind;

    // 【2026-12-07】轮询等待可被网络变化立即唤醒，避免连上热点后干等整 3 秒才重绑
    private final Object rebindLock = new Object();
    private volatile boolean rebindSignal = false;

    /**
     * v1.8.33.24: 快传服务全局单例化，生命周期随进程常驻。
     * 旧实现绑定 MainActivity.onCreate/onDestroy —— 助手一退后台 8888 端口即关闭，
     * 车主感知为「打开助手界面 WiFi 才能连上」。现改为：
     *   - VehicleAutomationService.onCreate 开机即拉起监听（幂等）；
     *   - MainActivity.onCreate 前台接管回调（幂等，仅更新 callback）；
     *   - 退出界面不再 stop，进程存活期间端口始终监听。
     */
    private static volatile WebServer sSharedInstance;
    private static final Object sSharedLock = new Object();

    public static void startShared(Context context, WebServerCallback callback) {
        if (context == null) return;
        synchronized (sSharedLock) {
            WebServer s = sSharedInstance;
            if (s == null) {
                s = new WebServer(context.getApplicationContext(), callback);
                sSharedInstance = s;
                s.start();
                AppLogger.i(MODULE, "快传服务进程已启动（端口 " + PORT + "，随进程常驻）");
            } else if (callback != null) {
                // 已在监听中，仅把回调换成当前前台的宿主（界面/服务），不重启端口
                s.attachCallback(callback);
            }
        }
    }

    private void attachCallback(WebServerCallback callback) {
        if (callback == null) return;
        this.callback = callback;
    }

    /** 当前共享实例；未启动时返回 null */
    public static WebServer getSharedInstance() {
        return sSharedInstance;
    }

    private WebServer(Context context, WebServerCallback callback) {
        this.context = context.getApplicationContext();
        this.callback = callback;
    }

    public synchronized void start() {
        if (isRunning) return;
        isRunning = true;
        registerNetworkCallback();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    bindAndServe();
                } finally {
                    isRunning = false;
                }
            }
        }, "GeelyWebServer").start();
    }

    /**
     * 【2026-12-07 重写】绑定局域网 IP 并服务。
     *
     * 原实现 new ServerSocket(PORT) 绑定 0.0.0.0，会把 8888 端口同时暴露在
     * 车联网 TBox 内部网卡与蜂窝网络上，违反「严禁外网暴露端口」。
     * 现只绑定 RuntimeEnv.pickBindableLanIp() 返回的局域网 IP。
     *
     * 车主确认：只有「车机连手机热点」或「手机连车机热点」时才允许绑定；
     * 一个局域网 IP 都挑不到时绝不降级绑全网卡——宁可不服务，也不外泄。
     */
    private void bindAndServe() {
        // 【2026-12-09 实车日志 398233/849288 车主反馈】原先每 3 秒重试都打一条 warn，
        // 实测间隔稳定 3005~3055ms，两份日志各刷了 30 条与 24 条，全是无关紧要的重复内容，
        // 把换挡、模式、语音仲裁这些真正要查的行淹掉了。
        // 现改为「状态变化时才记」：首次记一条，之后只有从有 IP 变成无 IP（或反过来）才再记。
        boolean loggedNoIp = false;
        while (isRunning) {
            String ip = RuntimeEnv.pickBindableLanIp();
            if (ip == null) {
                boundIp = null;
                if (!loggedNoIp) {
                    loggedNoIp = true;
                    AppLogger.w(MODULE, "未检测到可用局域网 IP，暂不绑定端口（不降级绑全网卡）");
                }
                awaitRebindOrTimeout(3000);
                continue;   // 继续轮询，等车主连上热点
            }
            loggedNoIp = false;   // 拿到 IP 了，下次再落空时重新记一条
            ServerSocket socket = null;
            try {
                socket = new ServerSocket();
                // 【2026-12-07】必须开端口复用：热点断开重连后车机常拿到同一个 IP，
                // 此时旧 socket 虽已关闭但内核仍持有 TIME_WAIT，不开复用会绑定失败，
                // 车主表现为「重连后手机访问 8888 被拒」。
                socket.setReuseAddress(true);
                socket.bind(new java.net.InetSocketAddress(InetAddress.getByName(ip), PORT), 50);
                serverSocket = socket;
                boundIp = ip;
                AppLogger.i(MODULE, "已绑定 " + ip + ":" + PORT + "（仅局域网，不暴露外网）");
                notifyBoundIpChanged();
                while (isRunning && !socket.isClosed()) {
                    try {
                        Socket client = socket.accept();
                        handleClient(client);
                    } catch (Exception e) {
                        if (!isRunning || socket.isClosed()) break;
                    }
                }
            } catch (Exception e) {
                boundIp = null;
                AppLogger.w(MODULE, "绑定 " + ip + ":" + PORT + " 失败: " + e.getMessage());
                awaitRebindOrTimeout(3000);
            } finally {
                closeQuietly(socket);
                if (serverSocket == socket) serverSocket = null;
            }
        }
        boundIp = null;
    }

    /**
     * 【2026-12-07】等待网络变化唤醒，或超时后自行重试。
     * 旧实现直接 Thread.sleep(3000)：车机连上热点后若注册回调失败或 socket 尚为 null，
     * 轮询要干等整 3 秒才重挑 IP；实测表现为「车机已连热点、手机访问 8888 被拒」。
     * 现改为可被 scheduleRebind 立即唤醒，最长等待降为 1.5 秒。
     */
    private void awaitRebindOrTimeout(long ms) {
        synchronized (rebindLock) {
            rebindSignal = false;
            long deadline = System.currentTimeMillis() + ms;
            while (!rebindSignal && isRunning && System.currentTimeMillis() < deadline) {
                try { rebindLock.wait(200); } catch (InterruptedException ignored) { break; }
            }
            rebindSignal = false;
        }
    }

    private void signalRebind() {
        synchronized (rebindLock) {
            rebindSignal = true;
            rebindLock.notifyAll();
        }
    }

    private void closeQuietly(ServerSocket s) {
        if (s == null) return;
        try { s.close(); } catch (Exception ignored) {}
    }

    /** 当前绑定到的局域网 IP；未绑定时返回 null */
    public String getBoundIp() {
        return boundIp;
    }

    /**
     * 【2026-12-07】实测端口是否真的在监听。
     * 界面此前只显示网卡 IP，车机连上热点但服务未绑定时车主拿到一个连不上的地址，
     * 表现为手机访问 ERR_CONNECTION_REFUSED 却无从判断原因。现改为真实探测本机回环。
     */
    public boolean isPortReallyListening() {
        if (boundIp == null) return false;
        try (Socket probe = new Socket()) {
            probe.connect(new java.net.InetSocketAddress(boundIp, PORT), 600);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 【2026-12-07】网络变化时自动重绑。
     * 车机从家里 Wi-Fi 切到手机热点后，旧 IP 失效，必须重新挑 IP 重建监听，
     * 否则手机访问不到助手。
     */
    private void registerNetworkCallback() {
        if (networkCallback != null) return;
        try {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return;
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    scheduleRebind(false);
                }

                @Override
                public void onLost(Network network) {
                    // 【2026-12-07】断开必须强制拆掉旧 socket：热点重连后车机常拿到同一个 IP，
                    // 若只比对「IP 是否变化」，同 IP 会被当成无需重绑，旧 socket 实际已失效，
                    // 车主表现为「第一次能访问，断开重连后手机访问 8888 被拒」。
                    scheduleRebind(true);
                }

                @Override
                public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                    scheduleRebind(false);
                }
            };
            cm.registerDefaultNetworkCallback(networkCallback);
        } catch (Exception e) {
            AppLogger.w(MODULE, "注册网络监听失败，改为轮询: " + e.getMessage());
            networkCallback = null;
        }
    }

    /**
     * 300ms 去抖：网络抖动时 onLost/onAvailable 会连发多次，避免反复重建端口。
     *
     * @param force 网络已断开时传 true：不管重连后 IP 是否变化都拆掉旧 socket 重新绑定。
     */
    private void scheduleRebind(final boolean force) {
        if (!isRunning) return;
        rebindHandler.post(new Runnable() {
            @Override
            public void run() {
                if (pendingRebind != null) rebindHandler.removeCallbacks(pendingRebind);
                pendingRebind = new Runnable() {
                    @Override
                    public void run() {
                        if (!isRunning) return;
                        String newIp = RuntimeEnv.pickBindableLanIp();
                        if (newIp == null) {
                            boundIp = null;
                            AppLogger.w(MODULE, "网络变化后无可用局域网 IP");
                            closeCurrentSocket();
                        } else if (force || !newIp.equals(boundIp)) {
                            AppLogger.i(MODULE, "网络变化 " + boundIp + " -> " + newIp
                                    + (force ? "（网络曾断开，强制重建监听）" : "，重建监听"));
                            closeCurrentSocket();   // 唤醒 accept 循环，由 bindAndServe 重新挑 IP
                        }
                        // 无论是否已绑定都要唤醒：socket 尚为 null 时 closeCurrentSocket 无效，
                        // 旧实现会卡在 sleep(3000) 上，车主表现为「已连热点但 8888 被拒」
                        signalRebind();
                    }
                };
                rebindHandler.postDelayed(pendingRebind, 300);
            }
        });
    }

    private synchronized void closeCurrentSocket() {
        if (serverSocket != null) closeQuietly(serverSocket);
    }

    /** 绑定 IP 变化后通知界面刷新显示的车机 IP */
    private void notifyBoundIpChanged() {
        try {
            Intent intent = new Intent("app.onepve.geely2022.ACTION_WEB_SERVER_BOUND_IP");
            intent.putExtra("ip", boundIp == null ? "" : boundIp);
            intent.putExtra("port", PORT);
            intent.setPackage(context.getPackageName());
            context.sendBroadcast(intent);
        } catch (Exception ignored) {}
    }

    // 【2026-12-07 L3】stop() 及其配套的 unregisterNetworkCallback() 已删除。
    // 理由：全工程 grep 确认零调用者（VehicleAutomationService 与 MainActivity 都只调 startShared），
    // 且原实现即使被调用也修不好 —— 它不清 sSharedInstance，startShared 会拿到已 stop 的实例
    // （isRunning=false 但 sSharedInstance != null），走「仅换 callback」分支，端口永远起不来。
    // 服务设计即「进程存活期间端口始终监听」，不需要停止入口；真要停进程直接退出即可。
    // 另：删掉后 rebindHandler / pendingRebind 仍由 scheduleRebind 使用，保留。

    private void handleClient(final Socket socket) {
        try {
            clientPool.execute(new Runnable() {
                @Override
                public void run() {
                    // 【2026-12-07 L2】socket 全程 try-with-resources：原实现 socket.close()
                    // 裸写在末尾，中间任何异常都会走到 catch(Exception ignored){} 把连接泄漏掉。
                    try (Socket client = socket) {
                        // 【2026-12-07 L1】慢连接只发 1 字节就挂住的攻击，靠读超时兜底。
                        client.setSoTimeout(SOCKET_TIMEOUT_MS);
                        serveClient(client);
                    } catch (Exception ignored) {
                    }
                }
            });
        } catch (Exception rejected) {
            // 线程池队列满（并发连接已打满 8 个工作线程），直接关连接，不无限排队
            try { socket.close(); } catch (Exception ignored) {}
        }
    }

    private void serveClient(Socket socket) throws IOException {
        InputStream in = socket.getInputStream();
        OutputStream out = socket.getOutputStream();

        // Read request line and headers
        ByteArrayOutputStream headerBuf = new ByteArrayOutputStream();
        int b;
        int consecutiveNewlines = 0;
        while ((b = in.read()) != -1) {
            headerBuf.write(b);
            if (b == '\n') {
                consecutiveNewlines++;
                if (consecutiveNewlines == 2 || (headerBuf.size() >= 4 && headerBuf.toString().endsWith("\r\n\r\n"))) {
                    break;
                }
            } else if (b != '\r') {
                consecutiveNewlines = 0;
            }
        }

        String headerStr = headerBuf.toString(StandardCharsets.UTF_8.name());
        // 【2026-12-07 L5】原实现只按 "\r\n" 切，纯 LF 换行的客户端会拿到 lines.length==1，
        // 所有 header 丢失 → contentLength=0 → POST body 被当空读，服务端仍回 success:true。
        String[] lines = headerStr.split("\r?\n");
        if (lines.length == 0 || lines[0].isEmpty()) {
            return;
        }

        String[] reqParts = lines[0].split(" ");
        String method = reqParts[0];
        String fullPath = reqParts.length > 1 ? reqParts[1] : "/";
        String path = fullPath;
        String queryString = "";
        int qIdx = fullPath.indexOf('?');
        if (qIdx != -1) {
            path = fullPath.substring(0, qIdx);
            queryString = fullPath.substring(qIdx + 1);
        }

        Map<String, String> headers = new HashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int idx = lines[i].indexOf(":");
            if (idx > 0) {
                headers.put(lines[i].substring(0, idx).trim().toLowerCase(), lines[i].substring(idx + 1).trim());
            }
        }

        int contentLength = 0;
        if (headers.containsKey("content-length")) {
            try {
                contentLength = Integer.parseInt(headers.get("content-length"));
            } catch (Exception ignored) {
                contentLength = 0;
            }
            // 【2026-12-07】原实现无上限校验，readExactBytes 会按该长度直接 new byte[length]。
            // 单条 Content-Length: 2147483647 即可让车机 OOM 崩溃（拒绝服务）。
            // 手机端分片上传最大 8MB（mobile_web.html:654-655），上限取 16MB 留足余量。
            if (contentLength < 0 || contentLength > MAX_BODY_BYTES) {
                Log.w(TAG, "【快传服务】拒绝超限 Content-Length: " + contentLength);
                sendJsonResponse(out, "{\"success\":false,\"message\":\"请求体超过上限 16MB\"}");
                return;
            }
        }

        if ("OPTIONS".equalsIgnoreCase(method)) {
            handleOptions(out);
        } else if ("/api/status".equals(path) && "GET".equalsIgnoreCase(method)) {
            handleApiStatus(out);
        } else if ("/api/list_downloads".equals(path) && "GET".equalsIgnoreCase(method)) {
            handleApiListDownloads(out);
        } else if ("/api/download".equals(path) && "GET".equalsIgnoreCase(method)) {
            // 【2026-12-07 M2】原实现 path.startsWith("/api/download")，/api/downloadXXX
            // 这类瞎编的路径也会进文件下载分支。改为精确匹配，参数统一走 parseQueryParams。
            handleApiDownloadFile(queryString, out);
        } else if ("/api/push_url".equals(path) && "POST".equalsIgnoreCase(method)) {
            handleApiPushUrl(in, contentLength, out);
        } else if ("/api/upload_chunk".equals(path) && "POST".equalsIgnoreCase(method)) {
            handleApiUploadChunk(in, contentLength, headers, queryString, out);
        } else if ("/api/clean_download".equals(path) && "POST".equalsIgnoreCase(method)) {
            handleApiCleanDownload(in, contentLength, out);
        } else if ("/api/action".equals(path) && "POST".equalsIgnoreCase(method)) {
            handleApiAction(in, contentLength, out);
        } else if ("/api/push_cmd".equals(path) && "POST".equalsIgnoreCase(method)) {
            handleApiPushCmd(in, contentLength, out);
        } else if ("/api/voice_template".equals(path) && "GET".equalsIgnoreCase(method)) {
            handleApiVoiceTemplate(out);
        } else if ("/api/voice_readme".equals(path) && "GET".equalsIgnoreCase(method)) {
            handleApiVoiceReadme(out);
        } else if (path.startsWith("/api/")) {
            // 【2026-12-07 修复静默吞请求】原实现把一切未匹配请求都丢给
            //   handleWebPage，也就是任何打错的 API 路径都会拿到一整页 HTML（200）。
            //   表现：前端以为调通了，实际一行逻辑都没走；排查时看到 HTML 误判链路正常。
            //   现在：/api/ 前缀未命中一律返回 404，页面路径才走 handleWebPage。
            //   路径本身是外部可控的，回显进 JSON 前必须转义，否则带个引号就能把响应体搞坏。
            String notFound;
            try {
                JSONObject jo = new JSONObject();
                jo.put("ok", false);
                jo.put("error", "接口不存在: " + path);
                notFound = jo.toString();
            } catch (Exception e) {
                notFound = "{\"ok\":false,\"error\":\"接口不存在\"}";
            }
            sendJsonResponse(out, notFound);
        } else {
            handleWebPage(out);
        }

        out.flush();
    }

    private void handleWebPage(OutputStream out) throws IOException {
        String html = getWebHtml();
        byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
        String header = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: text/html; charset=UTF-8\r\n" +
                "Content-Length: " + bytes.length + "\r\n" +
                "Connection: close\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
    }

    private void handleApiStatus(OutputStream out) throws IOException {
        app.onepve.geely2022.hal.IVehiclePlatform platform = app.onepve.geely2022.hal.VehiclePlatformFactory.getPlatform(context);
        String pCode = platform != null ? platform.getPlatformCode() : "COOL";
        String pName = platform != null ? platform.getPlatformName() : "吉利缤越 COOL";

        // 【2026-12-07 S2】原实现把 RuntimeEnv.calculateDynamicCode()（车机工程模式动态暗码，
        // 形如 #*XXXXXX）明文放进对外 JSON。任何能访问 8888 的人都能读到，拿去进工程模式
        // 开无线 ADB。暗码只保留在车机本地界面（悬浮窗/主界面）展示，对外接口一律不再吐出。
        // 【2026-12-07 精简】mem / storage / lock 三个字段经核实手机页零消费（只读 platform_code），
        // 全部移除：少暴露一份车机运行状态，也少读一次 /proc/meminfo。
        String json = String.format("{\"platform_code\":\"%s\",\"platform_name\":\"%s\",\"status\":\"ok\"}",
                pCode, pName);

        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        String header = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: application/json; charset=UTF-8\r\n" +
                "Content-Length: " + bytes.length + "\r\n" +
                "Connection: close\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
    }

    private void handleApiListDownloads(OutputStream out) throws IOException {
        File downloadDir = StorageOps.getAppDownloadDir();
        JSONArray array = new JSONArray();
        if (downloadDir.exists() && downloadDir.isDirectory()) {
            File[] files = downloadDir.listFiles();
            if (files != null) {
                Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
                SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA);
                for (File f : files) {
                    if (f.isFile()) {
                        JSONObject obj = new JSONObject();
                        try {
                            obj.put("name", f.getName());
                            obj.put("isDir", false);
                            obj.put("size", f.length());
                            obj.put("sizeFormatted", formatFileSize(f.length()));
                            obj.put("time", f.lastModified());
                            obj.put("timeFormatted", sdf.format(new Date(f.lastModified())));
                            array.put(obj);
                        } catch (Exception ignored) {
                        }
                    } else if (f.isDirectory()) {
                        // 手机端选文件夹传上来之后，这里要把文件夹也列出来，
                        // 车主才知道「文件夹本身」确实传到了车机，而不是只有散落文件。
                        JSONObject obj = new JSONObject();
                        try {
                            int[] acc = new int[]{0};
                            long[] bytes = new long[]{0};
                            countDirTree(f, acc, bytes, 0);
                            obj.put("name", f.getName());
                            obj.put("isDir", true);
                            obj.put("fileCount", acc[0]);
                            obj.put("size", bytes[0]);
                            obj.put("sizeFormatted", formatFileSize(bytes[0]));
                            obj.put("time", f.lastModified());
                            obj.put("timeFormatted", sdf.format(new Date(f.lastModified())));
                            array.put(obj);
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
        }

        JSONObject root = new JSONObject();
        try {
            root.put("status", "ok");
            root.put("files", array);
        } catch (Exception ignored) {
        }

        byte[] bytes = root.toString().getBytes(StandardCharsets.UTF_8);
        String header = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: application/json; charset=UTF-8\r\n" +
                "Content-Length: " + bytes.length + "\r\n" +
                "Connection: close\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
    }

    private void handleApiDownloadFile(String queryString, OutputStream out) throws IOException {
        // 【2026-12-07 M2】原实现 path.indexOf("?file=") 是首个匹配而非参数解析：
        //   /api/download?file=a.apk&x=1 会把文件名解析成 "a.apk&x=1"；
        //   且 startsWith("/api/download") 让 /api/downloadXXX 也进这个分支。
        // 现统一走 parseQueryParams（已会 URLDecoder.decode 一次），路径由路由层精确匹配。
        Map<String, String> params = parseQueryParams(queryString);
        String fileName = params.get("file");
        if (fileName == null) fileName = "";

        // 【2026-12-07 M6】文件名未过滤 CR/LF 时，先传一个名字里带 \r\nX-Evil: 1 的文件，
        // 再请求下载它，就能往响应里注入任意头（HTTP 响应头拆分）。
        // 这里直接拒收带控制字符的文件名，不给它拼进响应头的机会。
        if (!isSafeFileName(fileName)) {
            sendJsonResponse(out, "{\"status\":\"error\",\"message\":\"非法文件名\"}");
            return;
        }

        File downloadDir = StorageOps.getAppDownloadDir();
        File targetFile = new File(downloadDir, fileName);
        // 规范路径复核：必须确实落在 Download 目录之内（防符号链接/编码绕过）
        if (!isInsideDir(downloadDir, targetFile) || !targetFile.exists() || !targetFile.isFile()) {
            sendJsonResponse(out, "{\"status\":\"error\",\"message\":\"文件不存在\"}");
            return;
        }

        long fileLen = targetFile.length();
        // 【2026-12-07 M6】Content-Disposition 里的 filename 只保留安全字符，
        // 中文等非 ASCII 走 filename*=UTF-8''（RFC 5987），不再出现裸控制字符。
        String asciiName = sanitizeHeaderFileName(targetFile.getName());
        String encodedName = URLEncoder.encode(targetFile.getName(), "UTF-8").replace("+", "%20");
        String header = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: application/octet-stream\r\n" +
                "Content-Length: " + fileLen + "\r\n" +
                "Content-Disposition: attachment; filename=\"" + asciiName + "\"; filename*=UTF-8''" + encodedName + "\r\n" +
                "Connection: close\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.UTF_8));

        try (FileInputStream fis = new FileInputStream(targetFile)) {
            byte[] buffer = new byte[65536];
            int read;
            while ((read = fis.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
        }
    }

    /**
     * 【2026-12-07 M6】判断文件名是否可安全用于下载响应头。
     * 只接受「纯文件名」：不能含目录分隔符、不能是 . / .. 、不能带任何控制字符（含 CR/LF）。
     */
    private static boolean isSafeFileName(String name) {
        if (name == null || name.isEmpty()) return false;
        if (".".equals(name) || "..".equals(name)) return false;
        if (name.indexOf('/') >= 0 || name.indexOf('\\') >= 0) return false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 0x20 || c == 0x7f) return false;   // 控制字符，含 \r \n \0
        }
        return true;
    }

    /** 【2026-12-07 M6】把文件名压成可安全拼进响应头的形式：控制字符与引号/反斜杠一律换下划线 */
    private static String sanitizeHeaderFileName(String name) {
        if (name == null || name.isEmpty()) return "download";
        StringBuilder sb = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 0x20 || c == 0x7f || c == '"' || c == '\\') {
                sb.append('_');
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** 规范路径复核：child 必须确实落在 dir 之内（防 .. 穿越与符号链接绕过） */
    private static boolean isInsideDir(File dir, File child) {
        try {
            String base = dir.getCanonicalPath();
            String path = child.getCanonicalPath();
            return path.startsWith(base + File.separator);
        } catch (Exception e) {
            return false;
        }
    }

    private static String formatFileSize(long size) {
        if (size <= 0) return "0 B";
        if (size < 1024) return size + " B";
        if (size < 1024 * 1024) return String.format(Locale.CHINA, "%.1f KB", size / 1024.0);
        if (size < 1024 * 1024 * 1024) return String.format(Locale.CHINA, "%.1f MB", size / (1024.0 * 1024.0));
        return String.format(Locale.CHINA, "%.2f GB", size / (1024.0 * 1024.0 * 1024.0));
    }

    private void handleApiPushUrl(InputStream in, int length, OutputStream out) throws IOException {
        byte[] body = readExactBytes(in, length);
        String bodyStr = new String(body, StandardCharsets.UTF_8);

        String pushUrl = "";
        String fileName = "";
        if (bodyStr.startsWith("{")) {
            // simple json parse
            pushUrl = extractJsonValue(bodyStr, "url");
            fileName = extractJsonValue(bodyStr, "name");
        } else {
            // form-urlencoded
            String[] pairs = bodyStr.split("&");
            for (String pair : pairs) {
                String[] kv = pair.split("=");
                if (kv.length == 2) {
                    String k = URLDecoder.decode(kv[0], "UTF-8");
                    String v = URLDecoder.decode(kv[1], "UTF-8");
                    if ("url".equals(k)) pushUrl = v;
                    if ("name".equals(k)) fileName = v;
                }
            }
        }

        final String finalUrl = pushUrl;
        final String finalName = fileName;
        if (!finalUrl.isEmpty()) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (callback != null) {
                        callback.onUrlPushed(finalUrl, finalName);
                    }
                }
            });
            sendJsonResponse(out, "{\"success\":true,\"message\":\"已向车机推送下载任务\"}");
        } else {
            // 【2026-12-07 修复假成功】原实现无论 url 是否解析出来都回 success:true，
            //   手机端看到「已推送」但车机根本没收到任何下载任务（多半是参数名写错或空提交）。
            //   现在如实报错，让调用方立刻能看出问题。
            sendJsonResponse(out, "{\"success\":false,\"message\":\"未解析到下载地址，请确认参数名为 url\"}");
        }
    }

    /**
     * 去掉手机浏览器/微信下载重名时追加的序号后缀：xxx.apk.1 -> xxx.apk。
     * 仅处理「.apk + 点 + 1~3 位数字」这一种形态（含扩展名大小写混写），
     * 其他扩展名（a.zip.1 等）一律不动，避免误伤车友本来就有意为之的文件名。
     */
    private static String stripApkSequenceSuffix(String name) {
        if (name == null || name.isEmpty()) return name;
        return name.replaceAll("(?i)^(.+\\.apk)\\.[0-9]{1,3}$", "$1");
    }

    /**
     * 把「主题包/图片/a.jpg」这类相对路径解析成 Download 下的安全子目录。
     *
     * 防穿越铁律（手机端传什么都可能）：
     *   · 逐段检查，出现「..」「.」「空段」「含冒号或反斜杠」的段直接整段丢弃；
     *   · 全部段都非法就返回 null，调用方退回 Download 根目录，绝不写到别处；
     *   · 最后用规范路径再确认一次仍在 baseDir 之内。
     */
    private File resolveSafeSubDir(File baseDir, String relPath) {
        if (baseDir == null || relPath == null) return null;
        String normalized = relPath.replace('\\', '/');
        String[] rawSegs = normalized.split("/");
        java.util.List<String> safeSegs = new java.util.ArrayList<>();
        for (String seg : rawSegs) {
            if (seg == null) continue;
            String s = seg.trim();
            if (s.isEmpty() || ".".equals(s) || "..".equals(s)) continue;
            if (s.indexOf(':') >= 0) continue;            // 盘符 / 协议前缀
            if (s.indexOf('\u0000') >= 0) continue;
            safeSegs.add(s);
        }
        // 最后一段是文件名，目录部分只用前面的段
        if (safeSegs.size() <= 1) return null;
        safeSegs.remove(safeSegs.size() - 1);

        File dir = baseDir;
        for (String seg : safeSegs) {
            dir = new File(dir, seg);
        }
        try {
            String basePath = baseDir.getCanonicalPath();
            String dirPath = dir.getCanonicalPath();
            if (!dirPath.equals(basePath) && !dirPath.startsWith(basePath + File.separator)) {
                Log.w(TAG, "拒绝越界目录: " + relPath);
                return null;
            }
        } catch (Exception e) {
            return null;
        }
        return dir;
    }

    /** 统计一个目录树里的文件个数与总字节数（限 6 层，防异常深目录拖慢列表） */
    private void countDirTree(File dir, int[] countAcc, long[] sizeAcc, int depth) {
        if (dir == null || depth > 6) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File c : children) {
            if (c.isFile()) {
                countAcc[0]++;
                sizeAcc[0] += c.length();
            } else if (c.isDirectory()) {
                countDirTree(c, countAcc, sizeAcc, depth + 1);
            }
        }
    }

    /**
     * 【2026-12-07】OPTIONS 预检响应。
     * 原实现返回 Access-Control-Allow-Origin: *，允许同网段任意网页跨域调用
     * /api/push_cmd 拿到车机 shell（零交互 CSRF）。现已删除全部 CORS 头：
     * 手机页与车机界面都用相对路径（同源）访问，不需要跨域。
     */
    private void handleOptions(OutputStream out) throws IOException {
        String header = "HTTP/1.1 204 No Content\r\n" +
                "Content-Length: 0\r\n" +
                "Connection: close\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.UTF_8));
    }

    private Map<String, String> parseQueryParams(String query) {
        Map<String, String> map = new HashMap<>();
        if (query == null || query.isEmpty()) return map;
        String[] pairs = query.split("&");
        for (String pair : pairs) {
            int idx = pair.indexOf("=");
            if (idx > 0) {
                String k = pair.substring(0, idx).trim();
                String v = pair.substring(idx + 1).trim();
                try {
                    v = URLDecoder.decode(v, "UTF-8");
                } catch (Exception ignored) {}
                map.put(k, v);
            }
        }
        return map;
    }

    private void handleApiUploadChunk(InputStream in, int length, Map<String, String> headers, String queryString, OutputStream out) throws IOException {
        Map<String, String> queryParams = parseQueryParams(queryString);

        String fileName = headers.get("x-file-name");
        if (fileName == null || fileName.isEmpty()) {
            fileName = queryParams.get("fileName");
        }
        if (fileName != null && !fileName.isEmpty()) {
            try {
                fileName = URLDecoder.decode(fileName, "UTF-8");
            } catch (Exception ignored) {}
        } else {
            fileName = "upload_" + System.currentTimeMillis();
        }

        // 仅保留文件名本身，严防路径穿越
        fileName = new File(fileName).getName();

        // 手机端下载的 APK 常被浏览器/微信自动补序号（xxx.apk.1 / xxx.apk.2），
        // 传到车机后后缀不再是 .apk，安装器和点装都不认。上传时统一把尾部序号去掉。
        fileName = stripApkSequenceSuffix(fileName);

        long chunkOffset = 0;
        String offsetStr = headers.get("x-chunk-offset");
        if (offsetStr == null || offsetStr.isEmpty()) {
            offsetStr = queryParams.get("chunkOffset");
        }
        if (offsetStr != null) {
            try {
                chunkOffset = Long.parseLong(offsetStr);
            } catch (Exception ignored) {}
        }

        String lastChunkStr = headers.get("x-last-chunk");
        if (lastChunkStr == null || lastChunkStr.isEmpty()) {
            lastChunkStr = queryParams.get("lastChunk");
        }
        boolean isLastChunk = "true".equalsIgnoreCase(lastChunkStr);

        File downloadDir = StorageOps.getAppDownloadDir();
        String targetSubDir = headers.get("x-target-dir");
        if (targetSubDir == null || targetSubDir.isEmpty()) {
            targetSubDir = queryParams.get("targetDir");
        }
        if ("custom_voice".equalsIgnoreCase(targetSubDir)) {
            downloadDir = new File(downloadDir, "车载语音自定义");
        }

        // 选文件夹上传：前端会带上 webkitRelativePath（形如「主题包/图片/a.jpg」）。
        // 逐段清洗后把子目录建出来，实现「连文件夹本身一起传、保持原目录格式」。
        // 安全铁律：任一段出现 .. / 空段 / 绝对路径前缀一律丢弃整段，绝不越出 Download。
        String relPath = headers.get("x-rel-path");
        if (relPath == null || relPath.isEmpty()) {
            relPath = queryParams.get("relPath");
        }
        if (relPath != null && !relPath.isEmpty()) {
            try {
                relPath = URLDecoder.decode(relPath, "UTF-8");
            } catch (Exception ignored) {}
            File relDir = resolveSafeSubDir(downloadDir, relPath);
            if (relDir != null) {
                fileName = new File(fileName).getName();
                downloadDir = relDir;
            }
        }

        if (!downloadDir.exists()) downloadDir.mkdirs();

        // 【2026-12-07 M3】原实现完全信任客户端的 x-name-resolved 开关：
        //   声明 nameResolved=true 就能跳过同名检测，直接 new RandomAccessFile(targetFile,"rw")
        //   覆盖车主即将安装的同名 APK / 语音包；chunkOffset 也由客户端任意指定，可在文件内任意位置写。
        // 现改为服务端会话表：写入目标只可能是本服务自己新建的 .part 临时文件，
        // 永远碰不到任何已存在的正式文件；偏移量必须严格等于 .part 当前长度（只允许顺序追加）。
        sweepExpiredUploadSessions();

        UploadSession session = findUploadSession(downloadDir, fileName);
        if (session == null) {
            if (chunkOffset != 0) {
                // 后续分片必须命中首片建立的会话，否则一律拒绝（不给「任意文件任意偏移写」留口子）
                sendJsonResponse(out, "{\"success\":false,\"error\":\"no_upload_session\",\"message\":\"上传会话不存在，请从首片重新上传\"}");
                return;
            }
            session = openUploadSession(downloadDir, fileName);
            if (session == null) {
                sendJsonResponse(out, "{\"success\":false,\"error\":\"upload_busy\",\"message\":\"车机上传通道繁忙，请稍后重试\"}");
                return;
            }
        }

        final File partFile = session.partFile;
        final String logicalName = session.logicalName;

        // 首片（含首片重试）一律从空文件开始写，保证「同 offset 重发同一片」是幂等的；
        // 后续分片的 offset 必须严格等于 .part 当前长度（只允许顺序追加，既防跳着写留空洞，
        // 也防往回覆盖已有内容）。
        long expectedOffset = (chunkOffset == 0) ? 0 : partFile.length();
        if (chunkOffset != expectedOffset) {
            sendJsonResponse(out, "{\"success\":false,\"error\":\"bad_offset\",\"expected\":" + expectedOffset + ",\"got\":" + chunkOffset + "}");
            return;
        }

        // 【2026-12-07 L2】RandomAccessFile 改 try-with-resources：原实现 raf.close() 裸写在中间，
        // in.read 抛异常时句柄直接泄漏。
        int totalWritten = 0;
        try (RandomAccessFile raf = new RandomAccessFile(partFile, "rw")) {
            if (chunkOffset == 0) raf.setLength(0);
            raf.seek(chunkOffset);

            byte[] buf = new byte[32 * 1024];
            int remaining = length;
            while (remaining > 0) {
                int toRead = Math.min(buf.length, remaining);
                int read = in.read(buf, 0, toRead);
                if (read == -1) break;
                raf.write(buf, 0, read);
                remaining -= read;
                totalWritten += read;
            }

            if (totalWritten < length) {
                // 本片没传完：把这半片截掉，保证客户端重试同一 offset 时不会把脏数据留在文件里
                raf.setLength(chunkOffset);
                String errResp = "{\"success\":false,\"error\":\"incomplete_data\",\"written\":" + totalWritten + ",\"expected\":" + length + "}";
                sendJsonResponse(out, errResp);
                return;
            }
        }

        File finishedFile = null;
        if (isLastChunk) {
            // 【2026-12-07 M5】只有收到最后一片才把 .part 改名成正式文件。
            // 之前任何时刻中断（3 次重试全失败、车主关页面、网络断），Download 里留下的都只是
            // 带 .part 后缀的临时文件，既不会出现在文件列表里，也不会被车主当成完整包点装。
            finishedFile = finalizeUpload(partFile, logicalName);
            if (finishedFile == null) {
                sendJsonResponse(out, "{\"success\":false,\"error\":\"finalize_failed\",\"message\":\"车机写入正式文件失败\"}");
                return;
            }
            removeUploadSession(session);

            // 车机端提示：窗口级悬浮横幅，助手界面在前台/后台都能弹（多选连传按顺序累计）
            try {
                UploadNoticeOverlay.notifyUploaded(context, finishedFile);
            } catch (Throwable t) {
                Log.w(TAG, "快传提示横幅调用失败: " + t.getMessage());
            }
            final File uploaded = finishedFile;
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (callback != null) {
                        callback.onFileUploaded(uploaded);
                    }
                }
            });
        }

        // 响应体用 JSONObject 生成：文件名/文件夹名可能带引号、反斜杠，手拼 JSON 会直接坏掉
        String resp;
        try {
            JSONObject jo = new JSONObject();
            jo.put("success", true);
            jo.put("offset", chunkOffset + length);
            jo.put("done", isLastChunk);
            jo.put("savedName", logicalName);
            resp = jo.toString();
        } catch (Exception e) {
            resp = "{\"success\":true,\"offset\":" + (chunkOffset + length) + ",\"done\":" + isLastChunk + "}";
        }
        sendJsonResponse(out, resp);
    }

    // ──────────────────────────────────────────────────────────────────────────
    // 上传会话（临时文件 + 唯一命名），见 handleApiUploadChunk 的 M3/M4/M5 说明
    // ──────────────────────────────────────────────────────────────────────────

    private static String sessionKey(File dir, String name) {
        return dir.getAbsolutePath() + "|" + name;
    }

    private static UploadSession findUploadSession(File dir, String name) {
        return uploadSessions.get(sessionKey(dir, name));
    }

    /**
     * 【2026-12-07 M4】开一个上传会话。
     * 原实现 getUniqueFileName 是 check-then-act（先 file.exists() 再返回名字，无锁）：
     * 两个并发首片都看到「不存在」→ 选同一个名字 → 两个 RandomAccessFile 交替 seek/write → 文件损坏。
     * 现改为用 File.createNewFile() 原子占位：抢不到就换下一个序号，绝不撞名。
     * 同时绝不覆盖已存在的正式文件（正式名存在就跳过，finalize 时会再复核一次）。
     */
    private UploadSession openUploadSession(File dir, String requestedName) {
        if (uploadSessions.size() >= MAX_UPLOAD_SESSIONS) {
            Log.w(TAG, "【快传服务】上传会话数已达上限 " + MAX_UPLOAD_SESSIONS + "，拒绝新会话");
            return null;
        }
        String base = requestedName;
        String ext = "";
        int dot = requestedName.lastIndexOf('.');
        if (dot > 0) {
            base = requestedName.substring(0, dot);
            ext = requestedName.substring(dot);
        }
        for (int idx = 0; idx < 1000; idx++) {
            String candidate = (idx == 0) ? requestedName : (base + "_" + idx + ext);
            // 不覆盖任何已存在的正式文件
            if (new File(dir, candidate).exists()) continue;
            File part = new File(dir, candidate + ".part");
            try {
                if (!part.createNewFile()) continue;   // 已被并发会话抢占，换下一个序号
            } catch (IOException e) {
                Log.w(TAG, "【快传服务】创建上传临时文件失败: " + e.getMessage());
                return null;
            }
            UploadSession session = new UploadSession(dir, part, candidate, requestedName);
            // 首片客户端发的是原始名，后续分片发的是服务端返回的 savedName，两个 key 都登记
            uploadSessions.put(sessionKey(dir, candidate), session);
            uploadSessions.put(sessionKey(dir, requestedName), session);
            return session;
        }
        return null;
    }

    private static void removeUploadSession(UploadSession session) {
        if (session == null) return;
        uploadSessions.remove(sessionKey(session.dir, session.logicalName));
        uploadSessions.remove(sessionKey(session.dir, session.requestedName));
    }

    /**
     * 【2026-12-07 M5】把 .part 落成正式文件。
     * 正式名若已被占用（例如车主此刻正好下完一个同名包），换下一个序号重试，绝不覆盖。
     */
    private static File finalizeUpload(File partFile, String logicalName) {
        File dir = partFile.getParentFile();
        String base = logicalName;
        String ext = "";
        int dot = logicalName.lastIndexOf('.');
        if (dot > 0) {
            base = logicalName.substring(0, dot);
            ext = logicalName.substring(dot);
        }
        for (int idx = 0; idx < 1000; idx++) {
            String candidate = (idx == 0) ? logicalName : (base + "_" + idx + ext);
            File target = new File(dir, candidate);
            if (target.exists()) continue;
            if (partFile.renameTo(target)) return target;
        }
        return null;
    }

    /**
     * 【2026-12-07 M5】清理超时会话：上传中途彻底失败（前端 3 次重试全挂 / 车主关页面）时，
     * 车机上只剩一个 .part 残留。这里按 TTL 清掉，保证 Download 里不会越攒越多垃圾。
     */
    private static void sweepExpiredUploadSessions() {
        long now = System.currentTimeMillis();
        java.util.Set<UploadSession> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<UploadSession, Boolean>());
        java.util.Iterator<Map.Entry<String, UploadSession>> it = uploadSessions.entrySet().iterator();
        while (it.hasNext()) {
            UploadSession s = it.next().getValue();
            if (!seen.add(s)) continue;
            if (now - s.createdAt > UPLOAD_SESSION_TTL_MS) {
                it.remove();
                if (s.partFile.exists() && !s.partFile.delete()) {
                    Log.w(TAG, "【快传服务】上传残留临时文件删除失败: " + s.partFile.getName());
                }
            }
        }
    }

    // 【2026-12-07 M9】/api/get_tts 与 /api/save_tts 已整条删除。
    // 理由：grep 全工程（assets/、web/、java）确认零调用者 —— 手机端页面与车机界面都不调这两个端点，
    // 自定义台词本身走的是车机本地设置（toolbox_ui.html + PrefUtils），不经过 8888 端口。
    // 而这两个端点未鉴权、客户端可控 key 数量、可无限膨胀 SharedPreferences XML，
    // 属于纯粹的攻击面。车主要求「保持代码无冗余」，故直接删掉，不加白名单续命。

    private void handleApiVoiceTemplate(OutputStream out) throws IOException {
        try {
            InputStream in = context.getAssets().open("voice_template.zip");
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            in.close();
            byte[] bytes = baos.toByteArray();
            String header = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: application/zip\r\n" +
                    "Content-Disposition: attachment; filename=\"voice_template.zip\"\r\n" +
                    "Content-Length: " + bytes.length + "\r\n" +
                    "Connection: close\r\n\r\n";
            out.write(header.getBytes(StandardCharsets.UTF_8));
            out.write(bytes);
        } catch (Exception e) {
            sendJsonResponse(out, "{\"error\":\"" + e.getMessage() + "\"}");
        }
    }

    private void handleApiVoiceReadme(OutputStream out) throws IOException {
        try {
            InputStream in = context.getAssets().open("voice_readme.txt");
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            in.close();
            byte[] bytes = baos.toByteArray();
            String header = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: text/plain; charset=UTF-8\r\n" +
                    "Content-Length: " + bytes.length + "\r\n" +
                    "Connection: close\r\n\r\n";
            out.write(header.getBytes(StandardCharsets.UTF_8));
            out.write(bytes);
        } catch (Exception e) {
            sendJsonResponse(out, "{\"error\":\"" + e.getMessage() + "\"}");
        }
    }

    private void handleApiCleanDownload(InputStream in, int length, OutputStream out) throws IOException {
        byte[] body = readExactBytes(in, length);
        String bodyStr = new String(body, java.nio.charset.StandardCharsets.UTF_8);
        int mode = 2; // 默认智能安全清理
        try {
            String modeStr = extractJsonValue(bodyStr, "mode");
            if (modeStr != null && !modeStr.isEmpty()) {
                mode = Integer.parseInt(modeStr.trim());
            }
        } catch (Exception ignored) {}

        final int finalMode = mode;
        final StorageOps.CleanDownloadResult res = StorageOps.cleanDownloadDirectory(finalMode);
        final double freedMb = (double) res.freedBytes / (1024 * 1024);
        final String freedMbStr = String.format(Locale.CHINA, "%.1f", freedMb);

        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (context != null) {
                    Toast.makeText(context, String.format(Locale.CHINA, "手机端远程清理完成！共清除 %d 项，释放 %s MB 存储空间", res.deletedFiles, freedMbStr), Toast.LENGTH_LONG).show();
                }
            }
        });

        String resp = String.format(Locale.CHINA, "{\"success\":true,\"deleted\":%d,\"freed_mb\":\"%s\"}", res.deletedFiles, freedMbStr);
        sendJsonResponse(out, resp);
    }

    private void handleApiAction(InputStream in, int length, OutputStream out) throws IOException {
        byte[] body = readExactBytes(in, length);
        String bodyStr = new String(body, StandardCharsets.UTF_8);
        final String action = extractJsonValue(bodyStr, "action");

        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (callback != null) {
                    callback.onActionRequested(action);
                }
            }
        });

        sendJsonResponse(out, "{\"success\":true,\"action\":\"" + action + "\"}");
    }

    private void handleApiPushCmd(InputStream in, int length, OutputStream out) throws IOException {
        byte[] body = readExactBytes(in, length);
        String bodyStr = new String(body, StandardCharsets.UTF_8);

        String cmd = "";
        boolean autoExec = false;
        if (bodyStr.startsWith("{")) {
            cmd = extractJsonValue(bodyStr, "cmd");
            String autoStr = extractJsonValue(bodyStr, "auto_exec");
            if ("true".equalsIgnoreCase(autoStr)) {
                autoExec = true;
            }
        } else {
            String[] pairs = bodyStr.split("&");
            for (String pair : pairs) {
                String[] kv = pair.split("=");
                if (kv.length == 2) {
                    String k = URLDecoder.decode(kv[0], "UTF-8");
                    String v = URLDecoder.decode(kv[1], "UTF-8");
                    if ("cmd".equals(k)) cmd = v;
                    if ("auto_exec".equals(k) && "true".equalsIgnoreCase(v)) autoExec = true;
                }
            }
        }

        final String finalCmd = cmd.trim();
        final boolean finalAutoExec = autoExec;

        // ADB 授权通道总闸：未开启时一律拒绝下发（手机端快捷指令与白名单放行共用同一开关）
        if (!PrivilegedExec.isAdbMasterSwitchEnabled(context)) {
            String deny = "{\"success\":false,\"message\":\"ADB 授权通道已关闭，指令未下发\"}";
            sendJsonResponse(out, deny);
            return;
        }

        if (!finalCmd.isEmpty()) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (callback != null) {
                        callback.onAdbCommandPushed(finalCmd, finalAutoExec);
                    }
                }
            });
        }

        String msg = finalAutoExec ? "指令已推送至车机并正在自动执行" : "指令已推送至车机屏幕，请在车机大屏核对后点击执行";
        String resp = "{\"success\":true,\"message\":\"" + msg + "\"}";
        sendJsonResponse(out, resp);
    }


    private void sendJsonResponse(OutputStream out, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        String header = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: application/json; charset=UTF-8\r\n" +
                "Content-Length: " + bytes.length + "\r\n" +
                "Connection: close\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
    }

    private byte[] readExactBytes(InputStream in, int length) throws IOException {
        byte[] data = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = in.read(data, offset, length - offset);
            if (read == -1) break;
            offset += read;
        }
        return data;
    }

    /**
     * 【2026-12-07 修复】提取 JSON 字段值，同时支持字符串、布尔、数字三种类型。
     *
     * 原实现硬编码 "key":" 模式，只认字符串值。手机端实际发送的是：
     *   {"cmd":"...","auto_exec":true}   ← 布尔  → 原实现返回 ""，误判为「未开启自动执行」
     *   {"mode":2}                       ← 数字  → 原实现返回 ""，清理三档全部退化为默认档
     * 导致手机端提示「已自动执行」而车机实际未执行、清理档位与用户选择不符。
     *
     * 现按 JSON 语法取裸值（true/false/数字），遇到字符串才取引号内内容。
     *
     * @return 字段值；字段不存在时返回 ""（保持调用方既有判空逻辑不变）
     */
    private String extractJsonValue(String json, String key) {
        if (json == null || key == null) return "";
        String keyPattern = "\"" + key + "\"";
        int idx = json.indexOf(keyPattern);
        if (idx == -1) return "";
        int pos = idx + keyPattern.length();
        // 跳过空白与冒号
        while (pos < json.length() && (json.charAt(pos) == ' ' || json.charAt(pos) == '\t'
                || json.charAt(pos) == '\r' || json.charAt(pos) == '\n' || json.charAt(pos) == ':')) {
            pos++;
        }
        if (pos >= json.length()) return "";
        char c = json.charAt(pos);
        if (c == '"') {
            // 字符串值：取引号内内容
            int end = json.indexOf('"', pos + 1);
            if (end != -1) return json.substring(pos + 1, end);
            return "";
        }
        if (c == '{' || c == '[') return "";   // 复合值不展开
        // 裸值：数字 / true / false / null
        int end = pos;
        while (end < json.length()) {
            char e = json.charAt(end);
            if (e == ',' || e == '}' || e == ']' || e == ' ' || e == '\t'
                    || e == '\r' || e == '\n') break;
            end++;
        }
        String raw = json.substring(pos, end).trim();
        return "null".equals(raw) ? "" : raw;
    }

    private String getWebHtml() {
        try (InputStream in = context.getAssets().open("mobile_web.html");
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int len;
            while ((len = in.read(buf)) != -1) {
                out.write(buf, 0, len);
            }
            String html = out.toString(StandardCharsets.UTF_8.name());
            // 注入车型平台元数据
            app.onepve.geely2022.hal.IVehiclePlatform platform = app.onepve.geely2022.hal.VehiclePlatformFactory.getPlatform(context);
            String pCode = platform != null ? platform.getPlatformCode() : "COOL";
            String pName = platform != null ? platform.getPlatformName() : "吉利缤越 COOL";

            // 【2026-12-07 M10】平台名 replace 进 mobile_web.html 的 JS 字符串字面量。
            // 只要含 " 或 \ 或 </script>，就能跳出字符串字面量形成 XSS，或把脚本语法搞坏导致白屏。
            // 注入前一律按 JS 字符串字面量转义。
            html = html.replace("__PLATFORM_CODE__", escapeJsStringLiteral(pCode))
                       .replace("__PLATFORM_NAME__", escapeJsStringLiteral(pName));
            return html;
        } catch (Exception e) {
            Log.w(TAG, "Failed to load mobile_web.html from assets: " + e.getMessage());
            return "<!DOCTYPE html><html><body><h3>吉利车机无线快传</h3><p>资源加载异常，请重启应用重试。</p></body></html>";
        }
    }

    /**
     * 【2026-12-07 M10】把任意字符串转成可安全嵌进 HTML 内联脚本「双引号字符串字面量」的内容。
     * 占位符在 mobile_web.html 里已经自带两侧双引号，所以这里返回的是不带外层引号的转义后内容：
     *   · JSON 层面：反斜杠、双引号、控制字符由 JSONObject.quote 转义；
     *   · HTML 层面：小于号、大于号、与号换成 Unicode 转义写法，否则字符串里的 script 结束标签会提前闭合脚本标签。
     */
    private static String escapeJsStringLiteral(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String quoted = JSONObject.quote(raw);
        String inner = quoted.substring(1, quoted.length() - 1);
        return inner.replace("<", "\\u003c")
                    .replace(">", "\\u003e")
                    .replace("&", "\\u0026");
    }
}
