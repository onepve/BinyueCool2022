package app.onepve.geely2022.utils;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import app.onepve.geely2022.utils.RuntimeEnv;
import app.onepve.geely2022.utils.StorageOps;

public class DownloadManager {

    private static final String TAG = "DownloadManager";

    public interface DownloadListener {
        void onProgress(String id, int progress, long downloadedBytes, long totalBytes, String speedStr);
        void onSuccess(String id, File savedFile);
        void onError(String id, String errorMsg);
        void onPaused(String id);
        void onCancelled(String id);
    }

    public static class DownloadTask {
        public final String id;
        public final String url;
        public final String filename;
        public final long expectedBytes;
        public volatile boolean isCancelled = false;
        public volatile boolean isPaused = false;
        public HttpURLConnection conn;
        public InputStream is;
        public FileOutputStream fos;

        public DownloadTask(String id, String url, String filename, long expectedBytes) {
            this.id = id;
            this.url = url;
            this.filename = filename;
            this.expectedBytes = expectedBytes;
        }
    }

    private static final Map<String, DownloadTask> activeTasks = new ConcurrentHashMap<>();
    private static final ExecutorService executor = Executors.newFixedThreadPool(3);
    private static final Handler mainHandler = new Handler(Looper.getMainLooper());

    

    public static void startDownload(final String taskId, final String fileUrl, final String customFileName, final DownloadListener listener) {
        startDownload(taskId, fileUrl, customFileName, 0, listener);
    }

    public static void startDownload(final String taskId, final String fileUrl, final String customFileName, final long expectedBytes, final DownloadListener listener) {
        final String id = (taskId != null && !taskId.isEmpty()) ? taskId : customFileName;

        // Cancel previous task with same ID if running
        cancelDownload(id);

        final DownloadTask task = new DownloadTask(id, fileUrl, customFileName, expectedBytes);
        activeTasks.put(id, task);

        executor.execute(new Runnable() {
            @Override
            public void run() {
                File tempFile = null;
                HttpURLConnection conn = null;
                InputStream is = null;
                FileOutputStream fos = null;
                try {
                    File downloadDir = StorageOps.getAppDownloadDir();

                    String fileName = sanitizeFileName(fileUrl, customFileName);

                    final File targetFile = new File(downloadDir, fileName);
                    // 每次下载用独占的临时文件名：同一个任务 id 被连点两次时，新线程不会删掉
                    // 老线程正在写的 .tmp，避免两个线程写同一个文件互相踩
                    final String tmpPrefix = fileName + ".tmp.";
                    String myTmpName = tmpPrefix + Math.abs(System.nanoTime());
                    tempFile = new File(downloadDir, myTmpName);

                    // 【2026-12-07 M12】规范路径复核：净化后的文件名必须确实落在 Download 目录内，
                    // 防住「文件名被换了个姿势绕过 getName()」的残余风险（符号链接、编码怪字等）。
                    if (!isInsideDir(downloadDir, targetFile) || !isInsideDir(downloadDir, tempFile)) {
                        activeTasks.remove(id);
                        notifyError(listener, id, "非法文件名，已拒绝下载");
                        return;
                    }

                    // 旧包留到新包校验通过再删（见 rename 前那一步），下载失败也不会把能用的旧包弄没
                    // 顺手清掉以前失败/被取消留下的同名临时件
                    File[] staleTmp = downloadDir.listFiles();
                    if (staleTmp != null) {
                        for (File f : staleTmp) {
                            String n = f.getName();
                            if (n.startsWith(tmpPrefix) && !n.equals(myTmpName)) {
                                f.delete();
                            }
                        }
                    }

                    String finalUrlStr = fileUrl;
                    if (finalUrlStr != null) {
                        String sep = finalUrlStr.contains("?") ? "&" : "?";
                        finalUrlStr = finalUrlStr + sep + "t=" + System.currentTimeMillis() + "&r=" + (int)(Math.random() * 100000);
                    }

                    URL url = new URL(finalUrlStr);
                    conn = (HttpURLConnection) url.openConnection();
                    task.conn = conn;
                    conn.setConnectTimeout(15000);
                    conn.setReadTimeout(30000);
                    conn.setUseCaches(false);
                    conn.setDefaultUseCaches(false);
                    conn.setRequestProperty("Accept-Encoding", "identity"); // 严禁透明 gzip，确保 Content-Length 100% 真实返回
                    conn.setRequestProperty("Cache-Control", "no-cache, no-store, must-revalidate");
                    conn.setRequestProperty("Pragma", "no-cache");
                    conn.setRequestProperty("Expires", "0");
                    conn.setRequestProperty("User-Agent", RuntimeEnv.getAppUserAgent());

                    int responseCode = conn.getResponseCode();
                    // 【2026-12-07 M13】本类从不发 Range 请求，206 的响应体只会是错乱文件，
                    // 原实现却把 HTTP_PARTIAL 当成功接受。只认 200。
                    if (responseCode != HttpURLConnection.HTTP_OK) {
                        activeTasks.remove(id);
                        notifyError(listener, id, "HTTP 响应错误: " + responseCode);
                        return;
                    }

                    long totalBytes = conn.getContentLengthLong();
                    if (totalBytes <= 0) {
                        try {
                            String clStr = conn.getHeaderField("Content-Length");
                            if (clStr != null && !clStr.isEmpty()) {
                                totalBytes = Long.parseLong(clStr.trim());
                            }
                        } catch (Exception ignored) {}
                    }
                    if (totalBytes <= 0 && task.expectedBytes > 0) {
                        totalBytes = task.expectedBytes;
                    }
                    is = conn.getInputStream();
                    task.is = is;
                    fos = new FileOutputStream(tempFile);
                    task.fos = fos;

                    byte[] buffer = new byte[64 * 1024];
                    long downloaded = 0;
                    int read;
                    long lastUpdateTime = System.currentTimeMillis();
                    long bytesSinceLastUpdate = 0;

                    while ((read = is.read(buffer)) != -1) {
                        if (task.isCancelled) {
                            activeTasks.remove(id);
                            if (tempFile.exists()) tempFile.delete();
                            notifyCancelled(listener, id);
                            return;
                        }

                        if (task.isPaused) {
                            activeTasks.remove(id);
                            // 【2026-12-07 M13】暂停分支原本不删 tempFile，只会在车机上留下一个
                            // 永远没人续传的孤儿 .tmp（pauseDownload 也没有恢复入口，重启只能从 0 开始）。
                            // 现在暂停即删临时文件，语义与「从头再下」一致。
                            if (tempFile.exists()) tempFile.delete();
                            notifyPaused(listener, id);
                            return;
                        }

                        fos.write(buffer, 0, read);
                        downloaded += read;
                        bytesSinceLastUpdate += read;

                        long now = System.currentTimeMillis();
                        if (now - lastUpdateTime >= 300) {
                            double speedKb = (bytesSinceLastUpdate / 1024.0) / ((now - lastUpdateTime) / 1000.0);
                            String speedStr = (speedKb > 1024)
                                    ? String.format(Locale.ROOT, "%.2f MB/s", speedKb / 1024.0)
                                    : String.format(Locale.ROOT, "%.0f KB/s", speedKb);

                            int progress = (totalBytes > 0) ? (int) (downloaded * 100 / totalBytes) : 0;
                            notifyProgress(listener, id, progress, downloaded, totalBytes, speedStr);

                            lastUpdateTime = now;
                            bytesSinceLastUpdate = 0;
                        }
                    }

                    fos.flush();

                    // 【2026-12-07 M11】原实现成功判定只看「文件非空」：流中途断开但正常结束时
                    // read 返回 -1，downloaded < totalBytes，仍会 renameTo 成正式 .apk 并报成功，
                    // 车主拿到的是残缺包。现在按 Content-Length 严格校验字节数，不齐就删临时文件报错。
                    if (totalBytes > 0 && downloaded != totalBytes) {
                        activeTasks.remove(id);
                        if (tempFile.exists()) tempFile.delete();
                        Log.w(TAG, "下载不完整: " + downloaded + "/" + totalBytes);
                        notifyError(listener, id, "下载不完整（已收到 " + downloaded + " / " + totalBytes + " 字节），请重试");
                        return;
                    }
                    if (downloaded <= 0) {
                        activeTasks.remove(id);
                        if (tempFile.exists()) tempFile.delete();
                        notifyError(listener, id, "下载内容为空，请检查链接是否有效");
                        return;
                    }

                    if (targetFile.exists()) {
                        targetFile.delete();
                    }
                    boolean ok = tempFile.renameTo(targetFile);
                    activeTasks.remove(id);
                    if (ok && targetFile.exists() && targetFile.length() == downloaded) {
                        notifySuccess(listener, id, targetFile);
                    } else {
                        if (tempFile.exists()) tempFile.delete();
                        notifyError(listener, id, "临时文件重命名失败");
                    }
                } catch (Exception e) {
                    activeTasks.remove(id);
                    if (task.isCancelled) {
                        if (tempFile != null && tempFile.exists()) tempFile.delete();
                        notifyCancelled(listener, id);
                    } else if (task.isPaused) {
                        if (tempFile != null && tempFile.exists()) tempFile.delete();
                        notifyPaused(listener, id);
                    } else {
                        Log.e(TAG, "Download error: " + e.getMessage());
                        notifyError(listener, id, e.getMessage());
                    }
                } finally {
                    // 【2026-12-07 M13】原实现在响应码非 200 时直接 return（conn 未 disconnect），
                    // 异常分支只删 tempFile 不关 fos / is / conn，反复失败会耗尽 fd。
                    // 现在无论走哪条出口，句柄与连接都在 finally 里统一收干净。
                    task.fos = null;
                    task.is = null;
                    task.conn = null;
                    closeQuietly(fos);
                    closeQuietly(is);
                    disconnectQuietly(conn);
                    activeTasks.remove(id);
                }
            }
        });
    }
    /**
     * 【2026-12-07 M12】净化下载文件名。
     * 原实现只判空和「是否含点」，没有 getName()、没有 .. 检查：
     * MainActivity 的 downloadApp(appId, downloadUrl, filename) 里 filename 是 WebView 传进来的任意字符串，
     * 传一个 "../../任意目录/x.mp3" 就能写到 Download 目录之外。
     * 现在：先剥掉全部目录部分，再拒收含控制字符/分隔符的名字，最后由调用方做规范路径复核。
     */
    private static String sanitizeFileName(String fileUrl, String customFileName) {
        String fileName = customFileName;
        if (fileName == null || fileName.isEmpty()) {
            fileName = fileUrl.substring(fileUrl.lastIndexOf('/') + 1);
            if (fileName.contains("?")) {
                fileName = fileName.substring(0, fileName.indexOf('?'));
            }
        }
        // 剥掉全部目录部分（含 .. 段），只剩文件名本身
        fileName = new File(fileName).getName();
        if (fileName.isEmpty() || ".".equals(fileName) || "..".equals(fileName)
                || fileName.indexOf('/') >= 0 || fileName.indexOf('\\') >= 0) {
            fileName = "";
        }
        for (int i = 0; i < fileName.length(); i++) {
            char c = fileName.charAt(i);
            if (c < 0x20 || c == 0x7f) {   // 控制字符（含 \r \n \0）
                fileName = "";
                break;
            }
        }
        if (fileName.isEmpty() || !fileName.contains(".")) {
            fileName = "app_" + System.currentTimeMillis() + ".apk";
        }
        return fileName;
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

    public static void pauseDownload(String id) {
        if (id == null) return;
        DownloadTask task = activeTasks.get(id);
        if (task != null) {
            task.isPaused = true;
        }
    }

    public static void cancelDownload(String id) {
        if (id == null) return;
        DownloadTask task = activeTasks.get(id);
        if (task != null) {
            task.isCancelled = true;
            try {
                if (task.conn != null) task.conn.disconnect();
            } catch (Exception ignored) {}
        }
    }

    private static void closeQuietly(AutoCloseable closeable) {
        if (closeable != null) {
            try { closeable.close(); } catch (Exception ignored) {}
        }
    }

    private static void disconnectQuietly(HttpURLConnection conn) {
        if (conn != null) {
            try { conn.disconnect(); } catch (Exception ignored) {}
        }
    }

    private static void notifyProgress(final DownloadListener listener, final String id, final int progress, final long downloaded, final long total, final String speed) {
        if (listener == null) return;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                listener.onProgress(id, progress, downloaded, total, speed);
            }
        });
    }

    private static void notifySuccess(final DownloadListener listener, final String id, final File file) {
        if (listener == null) return;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                listener.onSuccess(id, file);
            }
        });
    }

    private static void notifyError(final DownloadListener listener, final String id, final String errorMsg) {
        if (listener == null) return;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                listener.onError(id, errorMsg);
            }
        });
    }

    private static void notifyPaused(final DownloadListener listener, final String id) {
        if (listener == null) return;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                listener.onPaused(id);
            }
        });
    }

    private static void notifyCancelled(final DownloadListener listener, final String id) {
        if (listener == null) return;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                listener.onCancelled(id);
            }
        });
    }
}
