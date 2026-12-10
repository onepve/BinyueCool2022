package app.onepve.geely2022;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.bluetooth.BluetoothAdapter;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiInfo;
import app.onepve.geely2022.utils.FrameLearningRecorder;
import app.onepve.geely2022.utils.EasMediaBridge;
import app.onepve.geely2022.utils.NetworkPolicyManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ImageView;
import android.widget.Toast;

import app.onepve.geely2022.hal.AndroidCarClient;
import app.onepve.geely2022.hal.HwKeyInputChannel;
import app.onepve.geely2022.hal.IVehiclePlatform;
import app.onepve.geely2022.hal.VehiclePlatformFactory;
import app.onepve.geely2022.server.WebServer;
import app.onepve.geely2022.services.FloatingWindowService;
import app.onepve.geely2022.services.VehicleAutomationService;
import app.onepve.geely2022.utils.AdbClient;
import app.onepve.geely2022.utils.AppLogger;
import app.onepve.geely2022.utils.AutoPilotManager;
import app.onepve.geely2022.utils.DownloadManager;
import app.onepve.geely2022.utils.ForegroundAppDetector;
import app.onepve.geely2022.utils.IdleScreensaverManager;
import app.onepve.geely2022.utils.VehicleConfigHelper;
import app.onepve.geely2022.utils.AppFilterUtils;
import app.onepve.geely2022.utils.LogArchive.OnUploadProgressListener;
import app.onepve.geely2022.utils.LogArchive.LogDumpProgressListener;
import app.onepve.geely2022.utils.ThemePatcher;
import app.onepve.geely2022.utils.VehicleVoicePlayer;
import app.onepve.geely2022.utils.PrefUtils;
import app.onepve.geely2022.utils.SteeringWheelKeyManager;
import app.onepve.geely2022.utils.FuelManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import app.onepve.geely2022.utils.AppCatalog;
import app.onepve.geely2022.utils.FileScan;
import app.onepve.geely2022.utils.LogArchive;
import app.onepve.geely2022.utils.PrivilegedExec;
import app.onepve.geely2022.utils.RuntimeEnv;
import app.onepve.geely2022.utils.StorageOps;
import app.onepve.geely2022.utils.SystemGuard;
import app.onepve.geely2022.utils.VehicleIdentity;

public class MainActivity extends Activity implements WebServer.WebServerCallback {

    public static volatile boolean isForeground = false;
    public static WeakReference<MainActivity> currentActivity;

    public static void minimizeCurrent() {
        if (currentActivity != null) {
            final MainActivity activity = currentActivity.get();
            if (activity != null && !activity.isFinishing()) {
                activity.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        activity.moveTaskToBack(true);
                    }
                });
            }
        }
    }

    public static void requestDeviceInfoPush() {
        if (currentActivity != null) {
            MainActivity activity = currentActivity.get();
            if (activity != null && !activity.isFinishing()) {
                activity.pushDeviceInfoToWeb();
            }
        }
    }

    public static void requestFuelDataRefresh() {
        if (currentActivity != null) {
            MainActivity activity = currentActivity.get();
            if (activity != null && !activity.isFinishing()) {
                activity.notifyFuelDataChanged();
            }
        }
    }

    private static final String TAG = "MainActivity";
    private static final int REQ_CODE_STORAGE = 1001;
    private static final int REQ_CODE_SELECT_APK = 2001;
    private static final int REQ_CODE_SELECT_VOICE = 2002;
    private static final int REQ_CODE_EXPORT_THEME = 2003;
    private String currentSelectingVoiceKey = null;

    private WebView webView;
    private View splashView;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    // 【2026-12-07 加 volatile】该字段在后台线程(954/1448/1692/2600)写、主线程读，
    //   非 volatile 时主线程可能一直读到旧值（可见性问题），导致界面白名单状态与实际不符。
    private volatile boolean isWhitelistEnabled = false;
    private Runnable pendingShowPillRunnable = null;

    private final Runnable statusTicker = new Runnable() {
        @Override
        public void run() {
            pushDeviceInfoToWeb();
            mainHandler.postDelayed(this, 30000);
        }
    };

    private String pendingExportOutputName;
    private String pendingExportStagedPath;

    private final BroadcastReceiver networkChangeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            pushNetworkStatusToWeb();
            pushNetworkDeviceStatusToWeb();
        }
    };

    // 【2026-12-07】快传服务绑定 IP 变化广播：网络切换后 WebServer 会重绑到新 IP，
    //   这里立即把新 IP 推给界面，车主无需手动刷新即可看到正确的访问地址。
    private final BroadcastReceiver webServerBoundIpReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            pushNetworkStatusToWeb();
        }
    };

    private final BroadcastReceiver volumeChangeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if ("android.media.VOLUME_CHANGED_ACTION".equals(intent.getAction())) {
                try {
                    int streamType = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1);
                    if (streamType == android.media.AudioManager.STREAM_MUSIC || streamType == -1) {
                        int newVol = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1);
                        if (newVol < 0) {
                            android.media.AudioManager am = (android.media.AudioManager) getSystemService(Context.AUDIO_SERVICE);
                            if (am != null) newVol = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
                        }
                        if (newVol >= 0 && webView != null) {
                            final int finalVol = newVol;
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    webView.evaluateJavascript("if(window.onSystemVolumeChanged){window.onSystemVolumeChanged(" + finalVol + ");}", null);
                                }
                            });
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }
    };

    public void pushNetworkStatusToWeb() {
        if (webView == null) return;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    RuntimeEnv.NetStatus net = RuntimeEnv.getNetworkStatus();
                    JSONObject obj = net.toJson();
                    // 【2026-12-07】NetStatus.ip 初值已改为 null（原先恒为 127.0.0.1 会误导车主），
                    //   这里统一兜底成空串，避免前端拿到 null。
                    String ip = net.ip == null ? "" : net.ip;
                    obj.put("ip", ip);
                    obj.put("car_ip", ip);
                    obj.put("net_type", net.typeName);
                    obj.put("is_wifi", net.isWifiOrLan);
                    obj.put("is_cellular", net.isCellular);
                    // 【2026-12-07】快传服务实际绑定到的 IP：WebServer 现在只绑局域网 IP，
                    //   未连热点时不绑定（不降级绑全网卡）。界面应据此提示车主。
                    try {
                        WebServer ws = WebServer.getSharedInstance();
                        String bound = ws == null ? null : ws.getBoundIp();
                        obj.put("web_bound_ip", bound == null ? "" : bound);
                        obj.put("web_bound_port", 8888);
                    } catch (Exception ignored) {}
                    if (webView != null) {
                        webView.evaluateJavascript("if(window.onNetworkChanged) window.onNetworkChanged(" + obj.toString() + ");", null);
                    }
                } catch (Exception ignored) {}
            }
        });
    }

    public void notifyFuelDataChanged() {
        if (webView == null) return;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    if (webView != null) {
                        webView.evaluateJavascript("if(window.onFuelDataChanged) window.onFuelDataChanged();", null);
                    }
                } catch (Exception ignored) {}
            }
        });
    }

    public void pushNetworkDeviceStatusToWeb() {
        if (webView == null) return;
        NETWORK_WORKER.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final JSONObject obj = NetworkPolicyManager.getFullStatusJson(MainActivity.this);
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (webView != null) {
                                webView.evaluateJavascript("if(window.onNetworkDeviceStatusChanged) window.onNetworkDeviceStatusChanged(" + obj.toString() + ");", null);
                            }
                        }
                    });
                } catch (Exception ignored) {}
            }
        });
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        currentActivity = new WeakReference<>(this);
        AppLogger.init(this);
        // 1) 进程被拉起 → onCreate 入口之间耗掉的时间：dex 加载、类校验、资源预加载都在这里。
        //    之前只有「界面启动完成」一个总耗时，无法区分「进程加载慢」与「onCreate 慢」。
        try {
            long procStart = android.os.Process.getStartElapsedRealtime();
            // 【保留】有诊断价值：区分「进程加载慢」与「onCreate 慢」
            AppLogger.summary("电源与系统", "界面进程已就绪 | 进程启动到 onCreate 耗时 "
                    + (SystemClock.elapsedRealtime() - procStart) + "ms");
        } catch (Throwable t) {
            AppLogger.summary("电源与系统", "界面进程已就绪 | 取进程启动时间失败: " + t.getMessage());
        }
        // 2) 谁把界面拉起来的：点火后本应只在后台跑服务，界面被拉起必须查清来源。
        try {
            Intent srcIntent = getIntent();
            String act = srcIntent != null ? String.valueOf(srcIntent.getAction()) : "null";
            StringBuilder extras = new StringBuilder();
            if (srcIntent != null && srcIntent.getExtras() != null) {
                for (String k : srcIntent.getExtras().keySet()) extras.append(k).append(',');
            }
            String ref = "null";
            try { ref = String.valueOf(getReferrer()); } catch (Throwable ignored) {}
        } catch (Throwable t) {
            AppLogger.summary("电源与系统", "界面被拉起 | 取启动来源失败: " + t.getMessage());
        }
        // 启动分段计时：车主反馈「开机后要等很久界面才出来」，但旧日志只有「界面启动完成」
        // 一个总耗时，无法判断卡在哪一段。这里按段打点，每段都带累计毫秒，
        // 下次取日志即可一眼看出是车标切换 / WebView 初始化 / 权限与广播注册哪一段慢。
        final long bootT0 = SystemClock.elapsedRealtime();
        PrefUtils.sanitizeDoorPreferences(getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE));
        hideSystemUI();
        setContentView(R.layout.activity_main);
        splashView = findViewById(R.id.splash_view);
        AppLogger.i("电源与系统", "段1 布局与启动层就绪: " + (SystemClock.elapsedRealtime() - bootT0) + "ms");

        long tSplash = SystemClock.elapsedRealtime();
        if (splashView != null) splashView.setVisibility(android.view.View.VISIBLE);
        AppLogger.i("电源与系统", "段2 启动画面与主题应用: " + (SystemClock.elapsedRealtime() - tSplash) + "ms（累计 "
                + (SystemClock.elapsedRealtime() - bootT0) + "ms）");

        long t2 = SystemClock.elapsedRealtime();
        initWebView();
        AppLogger.i("电源与系统", "段3 WebView 初始化与首屏装载: " + (SystemClock.elapsedRealtime() - t2) + "ms（累计 "
                + (SystemClock.elapsedRealtime() - bootT0) + "ms）");

        long t3 = SystemClock.elapsedRealtime();
        checkAndRequestStoragePermission();
        try {
            IntentFilter netFilter = new IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION);
            netFilter.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION);
            netFilter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
            netFilter.addAction("android.net.wifi.WIFI_AP_STATE_CHANGED");
            netFilter.addAction("android.net.conn.TETHER_STATE_CHANGED");
            registerReceiver(networkChangeReceiver, netFilter);
        } catch (Exception ignored) {}
        try {
            // 【2026-12-07】快传服务绑定 IP 变化（WebServer 重绑后广播）
            registerReceiver(webServerBoundIpReceiver,
                    new IntentFilter("app.onepve.geely2022.ACTION_WEB_SERVER_BOUND_IP"));
        } catch (Exception ignored) {}
        try {
            registerReceiver(volumeChangeReceiver, new IntentFilter("android.media.VOLUME_CHANGED_ACTION"));
        } catch (Exception ignored) {}
        try {
            IntentFilter pkgFilter = new IntentFilter();
            pkgFilter.addAction(Intent.ACTION_PACKAGE_ADDED);
            pkgFilter.addAction(Intent.ACTION_PACKAGE_REMOVED);
            pkgFilter.addAction(Intent.ACTION_PACKAGE_REPLACED);
            pkgFilter.addDataScheme("package");
            registerReceiver(packageChangeReceiver, pkgFilter);
        } catch (Exception ignored) {}
        AppLogger.i("电源与系统", "段4 权限与广播注册: " + (SystemClock.elapsedRealtime() - t3) + "ms（累计 "
                + (SystemClock.elapsedRealtime() - bootT0) + "ms）");

        // 【v1.8.33】界面被打开 = 用户在车机前面，不会同时换挡/听迎宾播报，
        // 所以这里可以直接同步语音资产，不必等空闲。（后台冷启动那条路才等空闲）
        // 放后台线程，绝不占主线程；版本没变时 syncBuiltinAssets 会秒退。
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    VehicleVoicePlayer.getInstance(MainActivity.this).onUiOpenSyncVoice();
                } catch (Throwable ignored) {}
            }
        }, 800L);

        // 【v1.8.33.11】ADB 受限提醒：总开关是开的，但端口实际连不上 → 10 秒长胶囊指路。
        // 判据严格用三条件同时成立，避免误报：
        //   ① 界面在前台（后台冷启动时车主根本看不到，弹了纯属白弹）
        //   ② 总开关为开（用户没主动关，说明他以为 ADB 是能用的）
        //   ③ 端口探测不通（真的连不上）
        // 探测放后台线程（要连 socket，绝不能上主线程），结果回来再通知 UI。
        // 本次打开界面期间只提示一次，不反复骚扰。
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                checkAdbRestrictedAndHint();
            }
        }, 4000L);

        // 兜底安全防线：冷启动后最长 2.5 秒无论前端是否通知，均平滑解除启动层
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                hideSplashView();
            }
        }, 2500);

        // 前后台两条线路完全解耦：
        // 1. 后台静默预热：界面画好后立即移入后台，白名单等核心注入由 BootReceiver 后台线程 0ms 秒级先行完成，此处仅做轻量设备信息推送（500ms）；
        // 2. 用户主动点开前台：等待 500ms 首帧渲染完成后，后台异步线程立即无条件补刀复核白名单并推送状态。
        long warmupDelayMs = 500L;

        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            // 预热「全量禁用包名」缓存（后台一次 pm list packages -d，之后热路径零 shell）
                            AppCatalog.warmDisabledPackagesCache();
                            // 点击打开助手进入前台后，后台异步无条件补刀执行一次白名单注入（幂等操作，双重保险）
                            SystemGuard.enableApkVerifyWhitelist(MainActivity.this);
                        } catch (Exception ignored) {
                        }
                        pushDeviceInfoToWeb();
                    }
                }, "MainActivity_WarmupThread").start();
            }
        }, warmupDelayMs);

        getWindow().getDecorView().setOnSystemUiVisibilityChangeListener(new View.OnSystemUiVisibilityChangeListener() {
            @Override
            public void onSystemUiVisibilityChange(int visibility) {
                if ((visibility & View.SYSTEM_UI_FLAG_FULLSCREEN) == 0) {
                    mainHandler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            hideSystemUI();
                        }
                    }, 800);
                }
            }
        });

        // 1. 前台接管快传服务回调（服务已在后台常驻监听 8888，此处幂等，仅更新回调指向当前界面）
        try {
            WebServer.startShared(this, this);
        } catch (Exception ignored) {
        }

        // 2. 根据用户设置启动后台悬浮小胶囊守护（默认 false 不显示）
        try {
            android.content.SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
            boolean floatingEnabled = prefs.getBoolean("floating_enabled", false);
            if (floatingEnabled) {
                FloatingWindowService.ensureServiceStarted(this);
            }
        } catch (Exception ignored) {
        }

        // 3. 根据用户设置启动座舱自动化联动守护（默认全关，按需启动）
        try {
            VehicleAutomationService.syncState(this);
        } catch (Exception ignored) {
        }
    }

    private void initWebView() {
        webView = findViewById(R.id.webview);
        if (webView == null) return;

        // 报文学习：把 WebView 注入点交给录制器，它才能在字节变化时把数值推给页面。
        // 用接口注入而不是让录制器直接持有 MainActivity，保证录制器可在纯 JVM 单测。
        app.onepve.geely2022.utils.FrameLearningRecorder.installEmitter(js -> {
            try {
                if (webView != null) {
                    webView.evaluateJavascript(js, null);
                }
            } catch (Throwable ignored) {}
        });

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setAllowFileAccessFromFileURLs(true);
        settings.setAllowUniversalAccessFromFileURLs(true);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setDefaultTextEncodingName("UTF-8");
        settings.setUserAgentString(settings.getUserAgentString() + " Geely2022");

        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        webView.setBackgroundColor(0xFF0A0D14);
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                pushDeviceInfoToWeb();
                if (getIntent() != null && getIntent().hasExtra("eval_js")) {
                    mainHandler.postDelayed(() -> callJs(getIntent().getStringExtra("eval_js")), 300);
                }
            }
        });

        webView.setWebChromeClient(new WebChromeClient());
        webView.addJavascriptInterface(new ToolboxBridge(this), "ToolboxBridge");
        webView.loadUrl("file:///android_asset/toolbox_ui.html");
    }

    private void hideSplashView() {
        if (splashView != null && splashView.getVisibility() == View.VISIBLE) {
            splashView.animate()
                    .alpha(0f)
                    .setDuration(220)
                    .withEndAction(new Runnable() {
                        @Override
                        public void run() {
                            if (splashView != null) {
                                splashView.setVisibility(View.GONE);
                            }
                        }
                    })
                    .start();
        }
    }

    public void fetchCloudAppsAsync(final boolean showToast) {
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    java.net.URL url = new java.net.URL("https://dl.onepve.com/GeelyToolbox/apps.json?t=" + System.currentTimeMillis());
                    java.net.HttpURLConnection conn = (java.net.HttpURLConnection) url.openConnection();
                    conn.setConnectTimeout(6000);
                    conn.setReadTimeout(6000);
                    conn.setRequestProperty("User-Agent", RuntimeEnv.getAppUserAgent());
                    final int respCode = conn.getResponseCode();
                    if (respCode == 200) {
                        java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.InputStreamReader(conn.getInputStream()));
                        StringBuilder sb = new StringBuilder();
                        String line;
                        while ((line = reader.readLine()) != null) sb.append(line);
                        reader.close();
                        final String jsonContent = sb.toString();

                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                if (webView != null) {
                                    webView.evaluateJavascript("if(window.applyCloudAppsJson) window.applyCloudAppsJson(" + JSONObject.quote(jsonContent) + "); if(window.onCloudAppsRefreshComplete) window.onCloudAppsRefreshComplete(true, 'ok');", null);
                                }
                                if (showToast) {
                                    Toast.makeText(MainActivity.this, "车载软件列表已刷新至最新", Toast.LENGTH_SHORT).show();
                                }
                            }
                        });
                    } else {
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                if (webView != null) {
                                    webView.evaluateJavascript("if(window.onCloudAppsRefreshComplete) window.onCloudAppsRefreshComplete(false, 'HTTP " + respCode + "');", null);
                                }
                                if (showToast) {
                                    Toast.makeText(MainActivity.this, "无法连接云端软件源", Toast.LENGTH_SHORT).show();
                                }
                            }
                        });
                    }
                } catch (final Exception e) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (webView != null) {
                                webView.evaluateJavascript("if(window.onCloudAppsRefreshComplete) window.onCloudAppsRefreshComplete(false, '" + e.getMessage().replace("'", "\\'") + "');", null);
                            }
                            if (showToast) {
                                Toast.makeText(MainActivity.this, "刷新云端软件失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                            }
                        }
                    });
                }
            }
        });
        worker.setPriority(Thread.MIN_PRIORITY);
        worker.start();
    }

    public void callJs(final String script) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (webView != null) {
                    webView.evaluateJavascript(script, null);
                }
            }
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        hideSystemUI();
        if (intent != null && intent.hasExtra("eval_js")) {
            callJs(intent.getStringExtra("eval_js"));
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 启动取证：界面真正可见的时刻（onCreate 完成 ≠ 用户看到画面）
        // 【2026-12-07 C 步】改走 eventOnce：实测同一事件被记 4 次占 4 行零新信息，
        // 现在 60 秒内只写一次，重复只更新计数。
        try {
            AppLogger.eventOnce("电源与系统", "界面onResume可见", "启动取证 | 界面 onResume 可见 | 进程已运行 "
                    + (SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime()) + "ms");
        } catch (Throwable ignored) {}
        isForeground = true;
        FloatingWindowService.isMainActivityInForeground = true;
        currentActivity = new WeakReference<>(this);
        hideSystemUI();
        // 前台恢复防抖：延后 600ms 执行状态轮询，避开 Window 渲染与 WebView Surface 重建高峰，消除切回前台的掉帧迟钝感
        mainHandler.removeCallbacks(statusTicker);
        mainHandler.postDelayed(statusTicker, 600);

        // 取消任何待弹出的悬浮窗延迟任务
        if (pendingShowPillRunnable != null) {
            mainHandler.removeCallbacks(pendingShowPillRunnable);
            pendingShowPillRunnable = null;
        }

        // 前台自适应：当控制台处于前台大屏展示时，隐藏悬浮小胶囊，彻底杜绝悬浮窗遮挡顶栏与页面内闪烁
        try {
            Intent hidePill = new Intent(this, FloatingWindowService.class);
            hidePill.setAction(FloatingWindowService.ACTION_HIDE);
            startService(hidePill);
        } catch (Exception ignored) {}
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            hideSystemUI();
        }
    }

    private void hideSystemUI() {
        try {
            // 消除顶部状态栏黑边（使内容顶格显示到 y=0），同时保留左侧原车系统控制栏（不设置 HIDE_NAVIGATION）
            getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN, WindowManager.LayoutParams.FLAG_FULLSCREEN);
            View decorView = getWindow().getDecorView();
            int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_FULLSCREEN;
            decorView.setSystemUiVisibility(flags);
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        // 关键修复：离开前台时解除前台锁，允许后台悬浮服务在需要时挂载胶囊
        FloatingWindowService.isMainActivityInForeground = false;
        mainHandler.removeCallbacks(statusTicker);
    }

    @Override
    protected void onStop() {
        super.onStop();
        isForeground = false;
        FloatingWindowService.isMainActivityInForeground = false;

        // 核心防干扰门禁：绝不在 onStop 瞬间立即挂载悬浮窗！
        // 当用户在车机最左侧呼出原厂菜单时，MainActivity 会短暂触发 onStop。
        // 若立即 addView，顶层 Overlay 窗口会打断原厂系统抽屉导致菜单被顶掉退回为返回键！
        // 增加 1200ms 防抖延时：只有真正退回桌面或切换到外部全屏 App 稳定后，才平滑唤起悬浮胶囊！
        if (pendingShowPillRunnable != null) {
            mainHandler.removeCallbacks(pendingShowPillRunnable);
        }
        pendingShowPillRunnable = new Runnable() {
            // 2026-09-18 用户实测：呼出车机自带菜单浏览数秒后被弹回 = 本防抖到期时菜单仍在最前台，
            // addView 顶层 Overlay 直接把菜单顶掉。修法：挂载前先判定前台归属——
            // ① 原厂系统界面（SystemUI / 非桌面的 ecarx 组件）在前台 → 不挂载，1.5s 后重查（带总量上限）；
            // ② 桌面在前台 → 首次到点先二次确认（下一拍仍为桌面才挂），防菜单收起瞬间的假"桌面"误判；
            // ③ 第三方应用 / 检测不到（无使用情况权限且 dumpsys 熔断）→ 维持旧行为直接挂载。
            private int attempts = 0;
            private boolean homeConfirmPending = false;

            private void repost() {
                attempts++;
                if (attempts <= 10) {
                    mainHandler.postDelayed(this, 1500);
                } else {
                    AppLogger.i("电源与系统", "连续多拍检测到系统界面在前台，本轮放弃自动挂载，等待下次回到前台再触发");
                }
            }

            @Override
            public void run() {
                try {
                    if (isForeground) {
                        return; // 回到工具箱自身前台：不需要胶囊
                    }
                    android.content.SharedPreferences sp = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                    if (!sp.getBoolean("floating_enabled", false)) {
                        return;
                    }
                    String fg = ForegroundAppDetector.getForegroundPackage(MainActivity.this);
                    boolean isHome = !android.text.TextUtils.isEmpty(fg)
                            && ForegroundAppDetector.isHomePackage(MainActivity.this, fg);
                    boolean isSelf = getPackageName().equals(fg);
                    // isSelf：熄屏/浅待机时使用统计常返回「最后使用的自己」——若真在前台则 isForeground 必为 true，
                    // 走不到这里；故视为不可见读数，等待重查，杜绝往锁屏/未知界面上挂胶囊（2026-09-18 模拟器实测发现）
                    boolean isSystemUi = "com.android.systemui".equals(fg);
                    boolean isEcarxNonHome = fg != null && fg.startsWith("com.ecarx.") && !isHome;
                    if (isSelf || isSystemUi || isEcarxNonHome) {
                        // 原厂菜单/抽屉/系统面板仍在最前台：绝不 addView 顶菜单，稍后重查
                        repost();
                        return;
                    }
                    if (isHome && !homeConfirmPending) {
                        // 首拍到桌面：多等一拍确认菜单不是恰好收在中转态
                        homeConfirmPending = true;
                        repost();
                        return;
                    }
                    Intent showPill = new Intent(MainActivity.this, FloatingWindowService.class);
                    showPill.setAction(FloatingWindowService.ACTION_SHOW);
                    startService(showPill);
                    AppLogger.i("电源与系统", "已稳定处于外部桌面或第三方应用，平滑挂载悬浮小胶囊");
                } catch (Exception ignored) {}
            }
        };
        mainHandler.postDelayed(pendingShowPillRunnable, 1200);
    }

    private final BroadcastReceiver packageChangeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent != null && intent.getData() != null) {
                String pkg = intent.getData().getSchemeSpecificPart();
                if ("com.maxmpz.equalizer".equals(pkg)) {
                    AppLogger.i("电源与系统", "检测到 Poweramp 均衡器安装");
                }
            }
            if (webView != null) {
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (webView != null) {
                            webView.evaluateJavascript("if(window.onPackageChanged) window.onPackageChanged();", null);
                        }
                    }
                });
            }
        }
    };

    @Override
    public void onBackPressed() {
        try {
            AppLogger.i("电源与系统", "按返回键安全退回桌面，避免任务栈回弹原厂多媒体");
            moveTaskToBack(true);
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            home.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(home);
        } catch (Throwable t) {
            super.onBackPressed();
        }
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        try {
            int currentNightMode = newConfig.uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
            final boolean isNight = currentNightMode == android.content.res.Configuration.UI_MODE_NIGHT_YES;
            AppLogger.i("电源与系统", "昼夜模式平滑切换: isNight=" + isNight + "，无感刷新无需重启 Activity");
            if (webView != null) {
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (webView != null) {
                            webView.evaluateJavascript("if(window.onSystemNightModeChanged) window.onSystemNightModeChanged(" + isNight + ");", null);
                        }
                    }
                });
            }
        } catch (Throwable t) {
            AppLogger.e("电源与系统", "onConfigurationChanged 异常", t);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try {
            unregisterReceiver(networkChangeReceiver);
        } catch (Exception ignored) {}
        try {
            // 【2026-12-07】与注册处对应，避免重复注册异常
            unregisterReceiver(webServerBoundIpReceiver);
        } catch (Exception ignored) {}
        try {
            unregisterReceiver(volumeChangeReceiver);
        } catch (Exception ignored) {}
        try {
            unregisterReceiver(packageChangeReceiver);
        } catch (Exception ignored) {}
        // v1.8.33.24: 快传服务已改为进程级常驻（VehicleAutomationService 开机拉起），
        // 退出界面不再关闭 8888 端口 —— 根除「助手退后台手机就连不上快传」的问题
    }

    public void showToast(final String msg) {
        showToast(msg, "info");
    }

    public void showToast(final String msg, final String kind) {
        showToast(msg, kind, 0);
    }

    /**
     * @param durationMs 前端胶囊停留时长；传 0 表示用前端默认 2200ms。
     *                   长指引类文案（ADB 受限后怎么恢复）传 10000，让车主来得及看完。
     */
    public void showToast(final String msg, final String kind, final int durationMs) {
        if (isFinishing()) return;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (webView != null) {
                    try {
                        String k = (kind != null) ? kind : "info";
                        String tail = (durationMs > 0) ? ("," + durationMs) : "";
                        String script = "if(window.showToast){window.showToast(" + org.json.JSONObject.quote(msg) + ",'" + k + "'" + tail + ");}";
                        webView.evaluateJavascript(script, null);
                        return;
                    } catch (Exception ignored) {}
                }
                Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
            }
        });
    }

    /**
     * ADB 受限提醒（v1.8.33.11）
     *
     * 场景：车主在工程模式里明明把「无线 ADB」打开了，abdb 也显示在跑，
     *      但第三方连 5555 端口根本连不上（今天实测就是这种）。
     *      以前这种状态下点冻结/卸载/重启一律「点了没反应」，车主完全不知道为什么。
     *
     * 判据（必须两条同时成立，缺一不报，绝不误报）：
     *   ① ADB 总开关 = 开 → 车主以为能用；若他自己关了，那就是主动关的，不该提醒。
     *   ② 5555 端口探测失败 → 真的连不上。
     *
     * 提示：10 秒长胶囊，指路「进工程模式 → 关掉无线 ADB → 再重新打开」。
     * 次数：本次打开界面只提示一次（adbRestrictedHinted 内存标记），关掉界面再开才会再提示。
     * 线程：探测要连 socket，必须放后台；回到 UI 线程再弹胶囊。
     */
    private boolean adbRestrictedHinted = false;

    private void checkAdbRestrictedAndHint() {
        if (adbRestrictedHinted) return;
        if (!isForeground) return;                                // 后台冷启动不提醒，只有车主真打开界面才弹
        if (!PrivilegedExec.isAdbMasterSwitchEnabled(this)) return;  // 自己关的，不提醒
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean open;
                try {
                    open = AdbClient.isAdbPortOpen();
                } catch (Throwable t) {
                    open = false;
                }
                if (open) return;  // 正常，什么也不做
                AppLogger.w("电源与系统", "ADB 受限：总开关为开但 5555 端口探测不通，已提示车主重置无线 ADB");
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || adbRestrictedHinted) return;
                        adbRestrictedHinted = true;
                        showToast("ADB 连不上：请进工程模式，把「无线 ADB」关掉再重新打开，然后回来自动恢复", "warn", 10000);
                    }
                });
            }
        }, "AdbRestrictedProbe").start();
    }

    private void pushRabbitProgress(final org.json.JSONObject data) {
        if (isFinishing() || webView == null) return;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    webView.evaluateJavascript(
                        "if(window.updateRabbitProgress){window.updateRabbitProgress(" + data.toString() + ");}", null);
                } catch (Exception ignored) {}
            }
        });
    }

    private void checkAndRequestStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{
                        Manifest.permission.WRITE_EXTERNAL_STORAGE,
                        Manifest.permission.READ_EXTERNAL_STORAGE
                }, REQ_CODE_STORAGE);
            } else {
                notifyNativePermissionReady();
            }
        } else {
            notifyNativePermissionReady();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_CODE_STORAGE) {
            notifyNativePermissionReady();
        }
    }

    private void notifyNativePermissionReady() {
        if (webView != null) {
            webView.post(() -> {
                webView.evaluateJavascript("window.dispatchEvent(new CustomEvent('native-permission-ready'));", null);
            });
        }
    }

    /** 顶栏设备信息推送线程（绝不在主线程做 getprop / 包状态查询，否则整机 UI 卡死数秒） */
    private static final java.util.concurrent.ExecutorService DEVICE_INFO_EXECUTOR =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    /** 车载网络外设专属异步队列（严格隔离 JSBridge 线程与 UI 主线程，防止底层网络 Shell 阻塞界面） */
    private static final java.util.concurrent.ExecutorService NETWORK_WORKER =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private volatile boolean deviceInfoPushing = false;
    /** 屏幕参数进程级缓存：软件每次启动只真实采集一次，之后推送复用（2026-09-18 定案，修复「屏幕采集」日志无限刷屏） */
    private org.json.JSONObject screenInfoCache = null;

    /**
     * 真实屏幕参数采集（wm size/density + DisplayMetrics 真实值，消灭写死魔数）。
     * 加锁保证「采集 + 落日志」全局恰好一次：首次调用真实执行并记一条「屏幕采集」日志，
     * 之后所有调用方（pushDeviceInfoToWeb / getDeviceInfo）直接复用缓存，不再刷日志。
     */
    private org.json.JSONObject ensureScreenInfoOnce(String ver) {
        synchronized (this) {
            if (screenInfoCache == null) {
                org.json.JSONObject fresh = collectScreenInfo();
                if (fresh != null) {
                    screenInfoCache = fresh;
                    try {
                        AppLogger.i("电源与系统", "启动首次采集 wm: " + fresh.optString("screen_wm")
                            + " | 实测: " + fresh.optString("screen_real_size")
                            + " | density: " + fresh.optString("screen_density")
                            + " | appBounds: " + fresh.optString("screen_app_bounds")
                            + " | version: " + ver);
                    } catch (Exception ignored) {}
                }
            }
            return screenInfoCache;
        }
    }

    /** 只做一次真实采集（shell + Display 查询），不落日志；失败返回 null 由调用方下次重试 */
    private org.json.JSONObject collectScreenInfo() {
        try {
            org.json.JSONObject s = new org.json.JSONObject();
            String wmSize = PrivilegedExec.executeShell("wm size");
            String wmDensity = PrivilegedExec.executeShell("wm density");
            android.graphics.Point realSize = new android.graphics.Point();
            android.view.Display d = ((android.view.WindowManager) getSystemService(android.content.Context.WINDOW_SERVICE)).getDefaultDisplay();
            d.getRealSize(realSize);
            android.graphics.Rect appBounds = new android.graphics.Rect();
            d.getRectSize(appBounds);
            android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
            d.getRealMetrics(dm);
            String sizeStr = "未知";
            if (wmSize != null) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)x(\\d+)").matcher(wmSize);
                if (m.find()) sizeStr = m.group(1) + "x" + m.group(2);
            }
            s.put("screen_size", sizeStr);
            s.put("screen_real_size", realSize.x + "x" + realSize.y);
            s.put("screen_density", dm.densityDpi + " dpi");
            s.put("screen_density_dpi", dm.densityDpi);
            s.put("screen_app_bounds", appBounds.width() + "x" + appBounds.height());
            s.put("screen_wm", (wmSize == null ? "" : wmSize.trim()) + (wmDensity == null ? "" : " | " + wmDensity.trim()));
            return s;
        } catch (Exception e) {
            return null;
        }
    }

    public void pushDeviceInfoToWeb() {
        if (webView == null) return;
        if (deviceInfoPushing) return; // 避免重复排队堆积
        deviceInfoPushing = true;

        DEVICE_INFO_EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                final String script;
                try {
                    RuntimeEnv.NetStatus net = RuntimeEnv.getNetworkStatus();
                    JSONObject obj = new JSONObject();
                    obj.put("ip", net.ip);
                    obj.put("net", net.toJson());
                    obj.put("dynamicCode", RuntimeEnv.calculateDynamicCode());
                    android.content.SharedPreferences prefsLock = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                    boolean whitelistPermanentLock = prefsLock.getBoolean("whitelist_permanent_lock", false);
                    isWhitelistEnabled = whitelistPermanentLock || SystemGuard.isApkVerifyWhitelistEnabled();
                    obj.put("whitelist", isWhitelistEnabled);
                    obj.put("whitelist_permanent_lock", whitelistPermanentLock);
                    String currentVer = "1.3.8";
                    try {
                        currentVer = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
                    } catch (Exception ignored) {}
                    obj.put("version", currentVer);
                    // 【2026-12-07 已删除】battery_volt 字段
                    //   原这里读 ACTION_BATTERY_CHANGED 的系统电池电压（车机主板电池，非整车 12V 蓄电池，
                    //   数值恒为假数据来源），且前端电瓶功能已整体移除，无人再读。
                    boolean isMediaFrozen = (AppCatalog.getAppDetailedState(MainActivity.this, "com.ecarx.multimedia") == AppCatalog.APP_STATE_DISABLED) ||
                                           (AppCatalog.getAppDetailedState(MainActivity.this, "com.ecarx.xcmedia") == AppCatalog.APP_STATE_DISABLED);
                    obj.put("rabbit", ThemePatcher.getRabbitDisguiseInfo(MainActivity.this));
                    obj.put("rabbitPostReboot", ThemePatcher.checkRabbitPostRebootStatus(MainActivity.this));
                    android.content.SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                    obj.put("autostart", prefs.getBoolean("autostart_enabled", true));
                    obj.put("floating_enabled", prefs.getBoolean("floating_enabled", false));
                    obj.put("adb_master_switch", prefs.getBoolean(PrivilegedExec.KEY_ADB_MASTER_SWITCH, true));
                    obj.put("floating_display_mode", prefs.getString("floating_display_mode", "name"));
                    obj.put("rabbit_safe_mode", prefs.getBoolean("rabbit_safe_mode_enabled", true));
                    obj.put("expert_rabbit_enabled", prefs.getBoolean("expert_rabbit_theme_enabled", false));
                    obj.put("has_system_settings", AppCatalog.isPackageInstalled(MainActivity.this, "com.android.settings"));
                    obj.put("is_car_device", isCarDevice(MainActivity.this));
                    try {
                        app.onepve.geely2022.hal.IVehiclePlatform currentPlat = VehiclePlatformFactory.getPlatform(MainActivity.this);
                        if (currentPlat != null) {
                            obj.put("platform_code", currentPlat.getPlatformCode());
                            obj.put("platform_name", currentPlat.getPlatformName());
                            obj.put("fuel_capacity", currentPlat.getDefaultFuelCapacityLiters());
                        }
                    } catch (Throwable ignored) {}
                    obj.put("trim_name", VehicleIdentity.getVehicleTrimName(MainActivity.this));
                    obj.put("custom_vehicle_trim", prefs.getString("custom_vehicle_trim", ""));
                    obj.put("fuel_percent", VehicleAutomationService.currentFuelPercent);
                    obj.put("fuel_liters", (double) VehicleAutomationService.currentFuelLiters);
                    obj.put("logPath", AppLogger.getLogFilePath());
                    obj.put("logSize", AppLogger.getLogFileSizeStr());
                    // 真实屏幕参数：每次启动只采一次，之后复用缓存（修「屏幕采集」日志无限刷屏）
                    org.json.JSONObject scr = ensureScreenInfoOnce(currentVer);
                    if (scr != null) {
                        obj.put("screen_size", scr.optString("screen_size"));
                        obj.put("screen_real_size", scr.optString("screen_real_size"));
                        obj.put("screen_density", scr.optString("screen_density"));
                        obj.put("screen_density_dpi", scr.optInt("screen_density_dpi"));
                        obj.put("screen_app_bounds", scr.optString("screen_app_bounds"));
                        obj.put("screen_wm", scr.optString("screen_wm"));
                    }
                    script = "if(window.updateDeviceInfo){window.updateDeviceInfo('" + obj.toString() + "');}";
                } catch (Exception e) {
                    deviceInfoPushing = false;
                    return;
                }
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        deviceInfoPushing = false;
                        try {
                            if (webView != null) {
                                webView.evaluateJavascript(script, null);
                            }
                        } catch (Exception ignored) {}
                    }
                });
            }
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_CODE_SELECT_APK && resultCode == RESULT_OK && data != null) {
            Uri uri = data.getData();
            if (uri != null) {
                handleSelectedApkForRabbit(uri);
            }
        } else if (requestCode == REQ_CODE_EXPORT_THEME && resultCode == RESULT_OK && data != null) {
            Uri uri = data.getData();
            if (uri != null) {
                handleSelectedApkForExport(uri);
            }
        } else if (requestCode == REQ_CODE_SELECT_VOICE && resultCode == RESULT_OK && data != null) {
            Uri uri = data.getData();
            if (uri != null && currentSelectingVoiceKey != null) {
                handleSelectedVoiceAudio(uri, currentSelectingVoiceKey);
            }
        }
    }

    private void handleSelectedVoiceAudio(final Uri uri, final String voiceKey) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    File voiceDir = new File(getFilesDir(), "custom_voices");
                    if (!voiceDir.exists()) voiceDir.mkdirs();
                    File dest = new File(voiceDir, voiceKey);
                    InputStream is = getContentResolver().openInputStream(uri);
                    if (is != null) {
                        FileOutputStream fos = new FileOutputStream(dest);
                        byte[] buf = new byte[32 * 1024];
                        int r;
                        while ((r = is.read(buf)) != -1) {
                            fos.write(buf, 0, r);
                        }
                        is.close();
                        fos.close();
                    }

                    android.content.SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                    prefs.edit().putString("custom_voice_" + voiceKey, dest.getAbsolutePath()).apply();

                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(MainActivity.this, "自定义语音已成功替换！", Toast.LENGTH_SHORT).show();
                            if (webView != null) {
                                webView.loadUrl("javascript:refreshVehicleAutoUI()");
                            }
                        }
                    });
                } catch (final Exception e) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(MainActivity.this, "读取自定义语音失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            }
        }).start();
    }

    private void handleSelectedApkForRabbit(final Uri uri) {
        // 打开进度弹窗（inject 模式）
        try {
            org.json.JSONObject init = new org.json.JSONObject();
            init.put("show", true);
            init.put("mode", "inject");
            init.put("step", 0);
            init.put("progress", 0);
            init.put("stepMsg", "正在读取安装包...");
            init.put("done", false);
            init.put("error", false);
            init.put("showNaming", false);
            init.put("showOverwrite", false);
            init.put("themeCenterLaunched", false);
            pushRabbitProgress(init);
        } catch (Exception ignored) {}

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    // Step 1: 读取 APK
                    updateRabbitStep(1, 10, "正在读取安装包...");
                    File tempApk = new File(getCacheDir(), "selected_inject.apk");
                    InputStream is = getContentResolver().openInputStream(uri);
                    FileOutputStream fos = new FileOutputStream(tempApk);
                    byte[] buf = new byte[64 * 1024];
                    int read;
                    if (is != null) {
                        while ((read = is.read(buf)) != -1) {
                            fos.write(buf, 0, read);
                        }
                        is.close();
                    }
                    fos.close();

                    // Step 2: 安全校验
                    updateRabbitStep(2, 30, "正在执行核心系统防砖安全校验...");
                    final String pkgName;
                    String detectedPkg = null;
                    try {
                        PackageManager pm = getPackageManager();
                        PackageInfo pi = pm.getPackageArchiveInfo(tempApk.getAbsolutePath(), 0);
                        if (pi != null && pi.packageName != null) {
                            detectedPkg = pi.packageName;
                        }
                    } catch (Exception ignored) {}
                    pkgName = detectedPkg;
                    if (pkgName != null && (isDangerousSystemPackage(pkgName) || isProtectedCriticalPackage(pkgName))) {
                        updateRabbitError("【安全拦截】该 APK 为系统核心组件，禁止注入！");
                        return;
                    }

                    // Step 3: 伪装打包
                    updateRabbitStep(3, 55, "正在伪装打包成兔子时钟主题...");
                    // 直接构建临时主题（不走 AutoPilotManager，由本方法控制节奏）
                    final File stagedXtz = ThemePatcher.buildRabbitThemeToTemp(MainActivity.this, tempApk);
                    if (stagedXtz == null || !stagedXtz.exists()) {
                        updateRabbitError("主题包打包失败，请检查机身存储权限！");
                        return;
                    }

                    // Step 4: 完整性校验
                    updateRabbitStep(4, 85, "正在校验主题包完整性...");
                    if (!ThemePatcher.verifyRabbitThemeZip(stagedXtz, tempApk.length())) {
                        stagedXtz.delete();
                        updateRabbitError("主题包完整性校验失败，已自动清理，请重试！");
                        return;
                    }

                    // 完成：等用户点击「前往主题中心」
                    updateRabbitDone("inject", null);

                } catch (final Exception e) {
                    updateRabbitError("处理所选文件失败: " + e.getMessage());
                }
            }
        }).start();
    }

    private void updateRabbitStep(int step, int progress, String msg) {
        try {
            org.json.JSONObject d = new org.json.JSONObject();
            d.put("step", step);
            d.put("progress", progress);
            d.put("stepMsg", msg);
            pushRabbitProgress(d);
        } catch (Exception ignored) {}
    }

    private void updateRabbitDone(String mode, String outputName) {
        try {
            org.json.JSONObject d = new org.json.JSONObject();
            d.put("step", 4);
            d.put("progress", 100);
            d.put("stepMsg", "全部完成！");
            d.put("done", true);
            if (outputName != null) d.put("outputName", outputName);
            pushRabbitProgress(d);
        } catch (Exception ignored) {}
    }

    private void updateRabbitError(String msg) {
        try {
            org.json.JSONObject d = new org.json.JSONObject();
            d.put("error", true);
            d.put("errorMsg", msg);
            d.put("stepMsg", "操作失败");
            pushRabbitProgress(d);
        } catch (Exception ignored) {}
    }

    private void handleSelectedApkForExport(final Uri uri) {
        // 先打开进度弹窗（export 模式，显示命名配置）
        try {
            org.json.JSONObject init = new org.json.JSONObject();
            init.put("show", true);
            init.put("mode", "export");
            init.put("step", 0);
            init.put("progress", 0);
            init.put("stepMsg", "正在读取安装包...");
            init.put("done", false);
            init.put("error", false);
            init.put("showNaming", false);
            init.put("showOverwrite", false);
            init.put("apkLabel", "");
            init.put("apkPkg", "");
            init.put("nameMode", "standard");
            init.put("nameLang", "cn");
            init.put("outputName", "clock.rabbit.xtz");
            pushRabbitProgress(init);
        } catch (Exception ignored) {}

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    // Step 1: 读取 APK
                    updateRabbitStep(1, 10, "正在读取安装包...");
                    File tempApk = new File(getCacheDir(), "export_source.apk");
                    InputStream is = getContentResolver().openInputStream(uri);
                    FileOutputStream fos = new FileOutputStream(tempApk);
                    byte[] buf = new byte[64 * 1024];
                    int read;
                    if (is != null) {
                        while ((read = is.read(buf)) != -1) {
                            fos.write(buf, 0, read);
                        }
                        is.close();
                    }
                    fos.close();

                    // Step 2: 安全校验 + 解析应用信息
                    updateRabbitStep(2, 30, "正在解析应用信息...");
                    String label = "";
                    String pkg = "";
                    try {
                        PackageManager pm = getPackageManager();
                        PackageInfo pi = pm.getPackageArchiveInfo(tempApk.getAbsolutePath(), 0);
                        if (pi != null && pi.packageName != null) {
                            pkg = pi.packageName;
                            if (isDangerousSystemPackage(pkg) || isProtectedCriticalPackage(pkg)) {
                                updateRabbitError("【安全拦截】该 APK 为系统核心组件，禁止打包！");
                                return;
                            }
                            // 读取中文标签
                            if (pi.applicationInfo != null) {
                                pi.applicationInfo.sourceDir = tempApk.getAbsolutePath();
                                pi.applicationInfo.publicSourceDir = tempApk.getAbsolutePath();
                                CharSequence cs = pi.applicationInfo.loadLabel(pm);
                                if (cs != null) label = cs.toString();
                            }
                        }
                    } catch (Exception ignored) {}

                    // 推送应用信息到前端，展示命名配置面板
                    try {
                        org.json.JSONObject info = new org.json.JSONObject();
                        info.put("apkLabel", label);
                        info.put("apkPkg", pkg);
                        info.put("showNaming", true);
                        info.put("stepMsg", "请选择输出文件名格式");
                        pushRabbitProgress(info);
                    } catch (Exception ignored) {}

                    // 暂存 tempApk 路径，等 confirmRabbitExport 回调继续
                    pendingExportStagedPath = tempApk.getAbsolutePath();

                } catch (final Exception e) {
                    updateRabbitError("处理所选文件失败: " + e.getMessage());
                }
            }
        }).start();
    }

    private void finishExport(File stagedXtz, File outXtz) {
        boolean moved = stagedXtz.renameTo(outXtz);
        if (!moved) {
            try (java.io.FileInputStream fin = new java.io.FileInputStream(stagedXtz);
                 java.io.FileOutputStream fout = new java.io.FileOutputStream(outXtz)) {
                byte[] cbuf = new byte[64 * 1024];
                int cr;
                while ((cr = fin.read(cbuf)) != -1) {
                    fout.write(cbuf, 0, cr);
                }
            } catch (Exception e) {
                updateRabbitError("写入下载目录失败：" + e.getMessage());
                return;
            }
            stagedXtz.delete();
            moved = outXtz.exists() && outXtz.length() > 0;
        }
        if (moved) {
            updateRabbitDone("export", outXtz.getName());
        } else {
            updateRabbitError("主题包写入下载目录失败，请检查存储权限！");
        }
    }

    // WebServer Callbacks
    @Override
    public void onUrlPushed(String url, String fileName) {}
    @Override
    public void onFileUploaded(final File file) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (file.getName().toLowerCase().endsWith(".zip")) {
                    new Thread(new Runnable() {
                        @Override
                        public void run() {
                            if (VehicleVoicePlayer.isVoicePackZip(file)) {
                                String fName = file.getName();
                                int dot = fName.lastIndexOf('.');
                                final String themeName = (dot > 0) ? fName.substring(0, dot) : fName;
                                final int count = VehicleVoicePlayer.extractVoiceZip(file, themeName);
                                mainHandler.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (count > 0) {
                                            Toast.makeText(MainActivity.this, "🎉 成功导入语音包【" + themeName + "】(" + count + "个音频)，已就绪！", Toast.LENGTH_LONG).show();
                                            callJs("if(window.refreshVoiceThemes) window.refreshVoiceThemes();");
                                        }
                                        // count == 0：不是语音包，通用到达提示由悬浮横幅负责，这里不再重复弹
                                    }
                                });
                            } else {
                                // 普通 zip 不是语音包：到达提示由悬浮横幅统一负责，避免连弹两条
                            }
                        }
                    }).start();
                } else if (file.getName().toLowerCase().endsWith(".apk")) {
                    // 通用「已收到」提示已由 UploadNoticeOverlay 悬浮横幅统一负责（前台/后台都能看到），
                    // 这里只补一条安装包专属指引，避免同一批文件连弹两次重复提示。
                    Toast.makeText(MainActivity.this, "安装包已存到 Download，可去「车载原生文件管理」点选安装", Toast.LENGTH_LONG).show();
                }
            }
        });
    }
    @Override
    public void onActionRequested(final String action) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if ("open_files".equals(action)) {
                    // 【2026-12-07 手机端文件管理无响应修复】
                    // 原来：不管成败一律弹「已通过手机端远程打开车机文件管理」，
                    //       且 App 在后台时 Intent 发出去了界面也起不来（Android 9+ 限制后台起界面）。
                    // 现在：先把 App 拉到前台，再开文件管理，并按真实结果提示。
                    bringAppToFront();
                    boolean ok = StorageOps.openFileManager(MainActivity.this);
                    if (ok) {
                        Toast.makeText(MainActivity.this, "已通过手机端远程打开车机文件管理", Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(MainActivity.this, "未找到可用的文件管理入口，请在车机端打开", Toast.LENGTH_LONG).show();
                    }
                } else if ("open_settings".equals(action)) {
                    if (SystemGuard.openSystemSettings(MainActivity.this)) {
                        Toast.makeText(MainActivity.this, "已调起安卓原生系统设置", Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(MainActivity.this, "调起安卓原生设置失败", Toast.LENGTH_SHORT).show();
                    }
                } else if ("open_apps".equals(action)) {
                    if (SystemGuard.openApplicationSettings(MainActivity.this)) {
                        Toast.makeText(MainActivity.this, "已调起应用管理列表", Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(MainActivity.this, "调起应用管理列表失败", Toast.LENGTH_SHORT).show();
                    }
                } else if ("open_accessibility".equals(action)) {
                    if (SystemGuard.openAccessibilitySettings(MainActivity.this)) {
                        Toast.makeText(MainActivity.this, "已调起无障碍辅助设置", Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(MainActivity.this, "调起无障碍辅助设置失败", Toast.LENGTH_SHORT).show();
                    }
                } else if ("edit_desktop_widget".equals(action)) {
                    // 【2026-12-07 ADB 总开关接入】总开关关闭时只提示，不执行。
                    // 原实现 AdbClient 被拦后 adbRes 为 null，代码会掉进 executeShell 裸跑，
                    // 等于绕过总闸 —— 总开关形同虚设。现在先查开关，且删掉裸跑兜底。
                    if (!PrivilegedExec.isAdbMasterSwitchEnabled(MainActivity.this)) {
                        Toast.makeText(MainActivity.this, "ADB 授权通道已关闭\n请到车机：应用生态 → 特权安装通道 → ADB 授权通道，打开后再试", Toast.LENGTH_LONG).show();
                        return;
                    }
                    new Thread(new Runnable() {
                        @Override
                        public void run() {
                            String cmd = "am start -n ecarx.launcher3/ecarx.launcher3.widget.WidgetEditActivity";
                            AdbClient.AdbResult adbRes = AdbClient.execute(MainActivity.this, cmd);
                            final boolean ok = adbRes != null && adbRes.success;
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (ok) {
                                        Toast.makeText(MainActivity.this, "已调起车机桌面卡片编辑界面", Toast.LENGTH_SHORT).show();
                                    } else {
                                        Toast.makeText(MainActivity.this, "调起桌面卡片编辑失败，请确认 ADB 通道可用", Toast.LENGTH_LONG).show();
                                    }
                                }
                            });
                        }
                    }).start();
                } else if ("open_key_capture".equals(action)) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (webView != null) {
                                webView.evaluateJavascript("if(window.openDeepToolsModal) window.openDeepToolsModal();", null);
                            }
                        }
                    });
                } else if ("open_qr_code".equals(action)) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (webView != null) {
                                webView.evaluateJavascript("if(window.openQrCodeModal) window.openQrCodeModal();", null);
                            }
                        }
                    });
                } else if ("enable_whitelist".equals(action)) {
                    // 【2026-12-07 ADB 总开关接入】原实现不查开关，失败时只说「请核对状态」，
                    // 让人误以为执行过了。现在开关关闭直接说明原因。
                    if (!PrivilegedExec.isAdbMasterSwitchEnabled(MainActivity.this)) {
                        Toast.makeText(MainActivity.this, "ADB 授权通道已关闭\n请到车机：应用生态 → 特权安装通道 → ADB 授权通道，打开后再试", Toast.LENGTH_LONG).show();
                        return;
                    }
                    new Thread(new Runnable() {
                        @Override
                        public void run() {
                            boolean ok = SystemGuard.enableApkVerifyWhitelist(MainActivity.this);
                            isWhitelistEnabled = ok;
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (ok) {
                                        Toast.makeText(MainActivity.this, "车机安装白名单已成功放行 (sys.jsbd.apk_verify = 1) (๑•̀ㅂ•́)و", Toast.LENGTH_LONG).show();
                                    } else {
                                        Toast.makeText(MainActivity.this, "白名单放行未成功，请确认 ADB 通道可用后重试", Toast.LENGTH_LONG).show();
                                    }
                                    pushDeviceInfoToWeb();
                                }
                            });
                        }
                    }).start();
                }
            }
        });
    }

    /**
     * 把 App 自身拉到前台。
     * 【2026-12-07 新增】手机端远程操作走后台 HTTP 触发，Android 9+ 限制后台启动界面，
     * 直接 startActivity 会「发出去了但界面起不来」——必须先把自身拉到前台。
     */
    private void bringAppToFront() {
        try {
            Intent intent = new Intent(this, MainActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(intent);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onAdbCommandPushed(final String command, final boolean autoExec) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                // 二次校验总闸：即便 HTTP 侧被旁路，执行前仍以车机本地开关为准
                if (!PrivilegedExec.isAdbMasterSwitchEnabled(MainActivity.this)) {
                    Toast.makeText(MainActivity.this, "ADB 授权通道已关闭，指令未执行", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (autoExec) {
                    new Thread(new Runnable() {
                        @Override
                        public void run() {
                            String cmd = command != null ? command.trim() : "";
                            if (cmd.startsWith("adb shell ")) {
                                cmd = cmd.substring("adb shell ".length()).trim();
                            } else if (cmd.startsWith("adb ")) {
                                cmd = cmd.substring("adb ".length()).trim();
                            }
                            if (!cmd.isEmpty()) {
                                try {
                                    PrivilegedExec.executeStrictPrivileged(MainActivity.this, cmd, 2);
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                    }).start();
                }
                AppLogger.action("电源与系统", "收到手机推送的终端指令", true, autoExec ? "已自动执行" : "未开启自动执行");
                String tip = autoExec ? "已执行手机推送的指令" : "已收到指令，但未开启自动执行";
                Toast.makeText(MainActivity.this, tip, Toast.LENGTH_SHORT).show();
            }
        });
    }

    // JSBridge
    /**
     * 前端唯一桥接入口：{@code window.ToolboxBridge[method](...args)}。
     *
     * <p>120 个桥接方法按功能域分成 15 个分区，每区以醒目分隔线开头，
     * 便于定位与后续按域拆分。方法名是前端契约，改名必须同步前端。
     *
     * <p>分区目录：
     *
     *   界面基础     5 个方法   72 行
     *   日志与诊断    9 个方法  118 行
     *   主题与屏保   12 个方法  240 行
     *   悬浮窗      2 个方法   48 行
     *   设备与网络    9 个方法  195 行
     *   蓝牙与音频    5 个方法   50 行
     *   专车语音    13 个方法  413 行
     *   油耗      18 个方法  142 行
     *   更新与安装   16 个方法  301 行
     *   白名单与授权   4 个方法   70 行
     *   存储与文件    3 个方法  108 行
     *   应用清单     4 个方法   55 行
     *   车身联动     6 个方法  109 行
     *   方控与学习   10 个方法  195 行
     *   导航启动     4 个方法   44 行
     */
    public class ToolboxBridge {

        // ==========================================================================
        // 界面基础（5 个方法，72 行）
        // 启动遮罩、拨号盘、轻提示、退出。
        // ==========================================================================

        @JavascriptInterface
        public void dismissSplash() {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    hideSplashView();
                }
            });
        }
        @JavascriptInterface
        public void openDialer() {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        Intent intent = new Intent(Intent.ACTION_DIAL);
                        intent.setData(Uri.parse("tel:"));
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        context.startActivity(intent);
                    } catch (Exception e) {
                        Toast.makeText(context, "调起拨号盘失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                }
            });
        }
        @JavascriptInterface
        public void exitApp() {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        AppLogger.i("电源与系统", "车主点击退出，安全停止后台服务并彻底杀死自身进程");

                        // 1. 显式停止所有后台守护服务
                        try {
                            stopService(new Intent(MainActivity.this, VehicleAutomationService.class));
                        } catch (Throwable ignored) {}
                        try {
                            stopService(new Intent(MainActivity.this, FloatingWindowService.class));
                        } catch (Throwable ignored) {}

                        // 2. 彻底结束当前 Activity 并移出前台
                        finishAffinity();

                        // 3. 延后 200ms 彻底连根拔起杀死进程，释放所有句柄与内存
                        mainHandler.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    android.os.Process.killProcess(android.os.Process.myPid());
                                    System.exit(0);
                                } catch (Throwable ignored) {}
                            }
                        }, 200L);
                    } catch (Throwable t) {
                        try {
                            finish();
                            android.os.Process.killProcess(android.os.Process.myPid());
                            System.exit(0);
                        } catch (Throwable ignored) {}
                    }
                }
            });
        }
        @JavascriptInterface
        public void showToast(final String msg) {
            MainActivity.this.showToast(msg, "info");
        }
        @JavascriptInterface
        public void showToast(final String msg, final String kind) {
            MainActivity.this.showToast(msg, kind);
        }

        // ==========================================================================
        // 日志与诊断（9 个方法，118 行）
        // 运行日志读取、模块开关、诊断日志导出与上传。
        // ==========================================================================

        @JavascriptInterface
        public String getRecentLogs(int lines) {
            return AppLogger.readRecentLogs(lines <= 0 ? 300 : lines);
        }
        @JavascriptInterface
        public boolean clearRunLog() {
            return AppLogger.clearLog();
        }
        @JavascriptInterface
        public String getLogInfo() {
            return safeCall("{\"path\":\"/sdcard/Download/geely2022.log\",\"size\":\"0 KB\"}", () -> {
                JSONObject obj = new JSONObject();
                obj.put("path", AppLogger.getLogFilePath());
                obj.put("size", AppLogger.getLogFileSizeStr());
                return obj.toString();
            });
        }
        @JavascriptInterface
        public String getLogModuleSwitches() {
            return AppLogger.getAllModuleSwitchesJson();
        }
        @JavascriptInterface
        public boolean setLogModuleSwitch(String module, boolean enabled) {
            AppLogger.setModuleEnabled(module, enabled);
            return true;
        }
        @JavascriptInterface
        public String getDiagnosticLogMetadata() {
            JSONObject res = LogArchive.getExistingDiagnosticLog(MainActivity.this);
            return res != null ? res.toString() : "{\"exists\":false}";
        }
        @JavascriptInterface
        public String dumpFullSystemLogcat() {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    final JSONObject res = LogArchive.dumpFullSystemLogcat(MainActivity.this, new LogDumpProgressListener() {
                        @Override
                        public void onProgress(final int percent, final String message) {
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (webView != null) {
                                        String js = String.format(java.util.Locale.US,
                                            "if (window.onLogDumpProgress) window.onLogDumpProgress(%d, '%s');",
                                            percent, message.replace("'", "\\'"));
                                        webView.evaluateJavascript(js, null);
                                    }
                                }
                            });
                        }
                    });
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            boolean ok = res.optBoolean("success", false);
                            String msg = res.optString("message", "日志打包完成");
                            showToast(ok ? ("✓ " + msg) : ("❌ " + msg));
                            if (webView != null) {
                                webView.evaluateJavascript("if (window.onLogcatDumpFinished) window.onLogcatDumpFinished(" + res.toString() + ");", null);
                            }
                        }
                    });
                }
            }, "AsyncLogcatDump").start();
            return "{\"success\":true,\"message\":\"已启动后台采集\"}";
        }
        @JavascriptInterface
        public String uploadDiagnosticLog(final String filePath) {
            return uploadDiagnosticLog(filePath, null);
        }
        @JavascriptInterface
        public String uploadDiagnosticLog(final String filePath, final String customCode) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    final JSONObject res = LogArchive.uploadDiagnosticLog(MainActivity.this, filePath, customCode, new OnUploadProgressListener() {
                        @Override
                        public void onProgress(final int percent, final long uploadedBytes, final long totalBytes, final String statusText) {
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (webView != null) {
                                        long upKb = uploadedBytes / 1024;
                                        long totKb = totalBytes / 1024;
                                        String js = String.format(java.util.Locale.US,
                                                "if (window.onLogUploadProgress) window.onLogUploadProgress(%d, %d, %d, '%s');",
                                                percent, upKb, totKb, statusText.replace("'", "\\'"));
                                        webView.evaluateJavascript(js, null);
                                    }
                                }
                            });
                        }
                    });
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            boolean ok = res.optBoolean("success", false);
                            String code = res.optString("code", "");
                            boolean isWeak = res.optBoolean("isWeakNetworkConfirmed", false);
                            if (ok) {
                                if (isWeak) {
                                    showToast("✓ 日志数据已送达云端，识别码: " + code);
                                } else {
                                    showToast("✓ 日志上传成功，识别码: " + code);
                                }
                            } else {
                                showToast("❌ 日志上传受阻: " + res.optString("message", ""));
                            }
                            if (webView != null) {
                                webView.evaluateJavascript("if (window.onLogUploadFinished) window.onLogUploadFinished(" + res.toString() + ");", null);
                            }
                        }
                    });
                }
            }, "AsyncLogUpload").start();
            return "{\"success\":true,\"message\":\"已发起后台上传\"}";
        }

        // ==========================================================================
        // 主题与屏保（12 个方法，240 行）
        // 主题生成与导出、屏保配置、屏幕使用情况授权入口。
        // ==========================================================================

        /**
         * 前端主题切换时同步当前主题强调色至原生侧（供桌面小组件等原生组件动态着色）
         */
        @JavascriptInterface
        public void syncTheme(final String accentHex) {
            safeRun(new BridgeTask() {
                @Override
                public void run() {
                    app.onepve.geely2022.utils.ThemeColorHelper.setAccentColor(context, accentHex);
                }
            });
        }
        @JavascriptInterface
        public void prepareThemeAssets() {
            ThemePatcher.prepareThemeAssetsAsync(MainActivity.this);
        }
        @JavascriptInterface
        public void selectApkInject() {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                        intent.setType("*/*");
                        intent.addCategory(Intent.CATEGORY_OPENABLE);
                        startActivityForResult(Intent.createChooser(intent, "选择要注入的高德或应用 APK"), REQ_CODE_SELECT_APK);
                    } catch (Exception e) {
                        Toast.makeText(context, "打开文件选择器失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                }
            });
        }
        @JavascriptInterface
        public void generateRabbitThemeOnly() {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                        intent.setType("*/*");
                        intent.addCategory(Intent.CATEGORY_OPENABLE);
                        startActivityForResult(Intent.createChooser(intent, "选择要打包成主题包的 APK"), REQ_CODE_EXPORT_THEME);
                    } catch (Exception e) {
                        Toast.makeText(context, "打开文件选择器失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                }
            });
        }
        @JavascriptInterface
        public void confirmRabbitExport(final String outputName) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        File tempApk = new File(pendingExportStagedPath != null ? pendingExportStagedPath : "");
                        if (!tempApk.exists()) {
                            updateRabbitError("安装包缓存已失效，请重新选择！");
                            return;
                        }
                        pendingExportOutputName = outputName;

                        // Step 3: 打包
                        updateRabbitStep(3, 55, "正在伪装打包成兔子时钟主题...");
                        File stagedXtz = ThemePatcher.buildRabbitThemeToTemp(MainActivity.this, tempApk);
                        if (stagedXtz == null || !stagedXtz.exists()) {
                            updateRabbitError("主题包打包失败，请检查机身存储权限！");
                            return;
                        }

                        // Step 4: 校验
                        updateRabbitStep(4, 85, "正在校验主题包完整性...");
                        if (!ThemePatcher.verifyRabbitThemeZip(stagedXtz, tempApk.length())) {
                            stagedXtz.delete();
                            updateRabbitError("主题包完整性校验失败，已自动清理，请重试！");
                            return;
                        }

                        // 检查目标文件是否已存在
                        File downloadDir = new File(android.os.Environment.getExternalStorageDirectory(), "Download");
                        if (!downloadDir.exists()) downloadDir.mkdirs();
                        File outXtz = new File(downloadDir, outputName);
                        if (outXtz.exists()) {
                            // 推送覆盖确认到前端
                            try {
                                org.json.JSONObject d = new org.json.JSONObject();
                                d.put("showOverwrite", true);
                                d.put("outputName", outputName);
                                pushRabbitProgress(d);
                            } catch (Exception ignored) {}
                            // 暂存 stagedXtz 路径，等 confirmRabbitExportOverwrite 回调
                            pendingExportStagedPath = stagedXtz.getAbsolutePath();
                            return;
                        }

                        // 无冲突，直接写入
                        finishExport(stagedXtz, outXtz);

                    } catch (Exception e) {
                        updateRabbitError("导出失败：" + e.getMessage());
                    }
                }
            }).start();
        }
        @JavascriptInterface
        public void confirmRabbitExportOverwrite() {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        File stagedXtz = new File(pendingExportStagedPath != null ? pendingExportStagedPath : "");
                        if (!stagedXtz.exists()) {
                            updateRabbitError("临时主题包已失效，请重新操作！");
                            return;
                        }
                        File downloadDir = new File(android.os.Environment.getExternalStorageDirectory(), "Download");
                        File outXtz = new File(downloadDir, pendingExportOutputName != null ? pendingExportOutputName : "clock.rabbit.xtz");
                        if (outXtz.exists()) outXtz.delete();
                        finishExport(stagedXtz, outXtz);
                    } catch (Exception e) {
                        updateRabbitError("覆盖导出失败：" + e.getMessage());
                    }
                }
            }).start();
        }
        @JavascriptInterface
        public void launchThemeCenterForRabbit() {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    // 调起主题中心并启动 30 秒延迟替换
                    AutoPilotManager.getInstance().scheduleThemeCenterAndCommit(MainActivity.this);
                }
            });
        }
        /**
         * 读取闲置自动屏保配置与运行状态。
         * 返回 JSON：enabled / seconds / minSeconds / maxSeconds / home_only /
         *            usage_access / foreground / channel / idle_ms / service_running
         */
        @JavascriptInterface
        public String getScreensaverConfig() {
            return safeCall("{}", () -> {
                JSONObject obj = new JSONObject();
                obj.put("enabled", IdleScreensaverManager.isEnabled(context));
                obj.put("seconds", IdleScreensaverManager.getSeconds(context));
                obj.put("minSeconds", IdleScreensaverManager.MIN_SECONDS);
                obj.put("maxSeconds", IdleScreensaverManager.MAX_SECONDS);
                obj.put("home_only", IdleScreensaverManager.isHomeOnly(context));
                obj.put("policy", IdleScreensaverManager.getPolicy(context));
                obj.put("usage_access", ForegroundAppDetector.isUsageAccessGranted(context));
                obj.put("foreground", ForegroundAppDetector.describe(context));
                obj.put("channel", IdleScreensaverManager.getChannelState());
                obj.put("idle_ms", IdleScreensaverManager.getLastIdleMs());
                obj.put("channel_a_ready", IdleScreensaverManager.isChannelAReady());
                obj.put("idle_raw", IdleScreensaverManager.getLastRawValue());
                obj.put("fail_reason", IdleScreensaverManager.getLastFailReason());
                obj.put("service_running", VehicleAutomationService.isRunning);
                obj.put("screensaver_pkg", ForegroundAppDetector.PKG_SCREENSAVER);
                return obj.toString();
            });
        }
        /**
         * 保存闲置自动屏保配置（支持局部更新，只传需要改的字段）。
         * 入参 JSON 例：{"enabled":true} / {"seconds":25} / {"home_only":false}
         */
        @JavascriptInterface
        public boolean setScreensaverConfig(String json) {
            try {
                JSONObject obj = new JSONObject(json == null ? "{}" : json);
                Boolean enabled = obj.has("enabled") ? obj.getBoolean("enabled") : null;
                Integer seconds = obj.has("seconds") ? obj.getInt("seconds") : null;
                Boolean homeOnly = obj.has("home_only") ? obj.getBoolean("home_only") : null;
                String policy = obj.has("policy") ? obj.getString("policy") : null;

                boolean ok = IdleScreensaverManager.saveConfig(context, enabled, seconds, homeOnly, policy);

                // 立即生效：同步拉起/停止常驻服务，并按其最新配置重启计时器
                VehicleAutomationService.syncState(context);
                if (enabled != null && !enabled) {
                    IdleScreensaverManager.stop();
                }
                AppLogger.action("电源与系统", "闲置自动屏保配置已保存", ok,
                        "enabled=" + enabled + " seconds=" + seconds + " home_only=" + homeOnly);
                return ok;
            } catch (Throwable e) {
                AppLogger.action("电源与系统", "闲置自动屏保配置保存失败", false, String.valueOf(e.getMessage()));
                return false;
            }
        }
        /** 跳转系统「使用情况访问」授权页（主页面判定所需，授权一次永久有效） */
        @JavascriptInterface
        public void openUsageAccessSettings() {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        ForegroundAppDetector.openUsageAccessSettings(context);
                        AppLogger.action("电源与系统", "跳转使用情况访问授权页", true, "ACTION_USAGE_ACCESS_SETTINGS");
                    } catch (Throwable e) {
                        AppLogger.action("电源与系统", "跳转使用情况访问授权页失败", false, String.valueOf(e.getMessage()));
                    }
                }
            });
        }
        /** 立即触发一次原厂屏保（供调试与验证使用），返回可读结果字符串 */
        @JavascriptInterface
        public String triggerScreenSaverNow() {
            try {
                return IdleScreensaverManager.triggerNow(context);
            } catch (Throwable e) {
                return "[FAIL] " + e.getClass().getSimpleName() + ": " + e.getMessage();
            }
        }
        @JavascriptInterface
        public boolean isNightMode() {
            try {
                // 1. 优先通过 UiModeManager 获取当前系统的暗黑夜间状态
                android.app.UiModeManager uiModeManager = (android.app.UiModeManager) getSystemService(Context.UI_MODE_SERVICE);
                if (uiModeManager != null) {
                    int mode = uiModeManager.getNightMode();
                    if (mode == android.app.UiModeManager.MODE_NIGHT_YES) {
                        return true;
                    } else if (mode == android.app.UiModeManager.MODE_NIGHT_NO) {
                        return false;
                    }
                }
                // 2. 读取当前 Activity Configuration 的夜间模式标志
                int nightModeFlags = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
                if (nightModeFlags == Configuration.UI_MODE_NIGHT_YES) {
                    return true;
                } else if (nightModeFlags == Configuration.UI_MODE_NIGHT_NO) {
                    return false;
                }
                // 3. 读取 ApplicationContext 的 Configuration 进行双重比对
                int appNightFlags = getApplicationContext().getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
                return appNightFlags == Configuration.UI_MODE_NIGHT_YES;
            } catch (Exception e) {
                return false;
            }
        }

        // ==========================================================================
        // 悬浮窗（2 个方法，48 行）
        // 悬浮窗开关与显示模式。
        // ==========================================================================

        @JavascriptInterface
        public boolean toggleFloatingWindow(final boolean enable) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        android.content.SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                        prefs.edit().putBoolean("floating_enabled", enable).apply();
                        if (enable) {
                            FloatingWindowService.ensureServiceStarted(MainActivity.this);
                            showToast(" 全局悬浮小胶囊已开启 (๑•̀ㅂ•́)و");
                        } else {
                            if (FloatingWindowService.isRunning) {
                                Intent floatIntent = new Intent(MainActivity.this, FloatingWindowService.class);
                                floatIntent.setAction(FloatingWindowService.ACTION_HIDE);
                                stopService(floatIntent);
                            }
                            showToast("全局悬浮小胶囊已关闭");
                        }
                        pushDeviceInfoToWeb();
                    } catch (Exception e) {
                        showToast("设置失败: " + e.getMessage());
                    }
                }
            });
            return true;
        }
        @JavascriptInterface
        public boolean setFloatingDisplayMode(final String mode) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        android.content.SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                        prefs.edit().putString("floating_display_mode", mode).apply();
                        boolean floatingEnabled = prefs.getBoolean("floating_enabled", false);
                        if (floatingEnabled && FloatingWindowService.isRunning) {
                            FloatingWindowService.ensureServiceStarted(MainActivity.this);
                        }
                        showToast("悬浮胶囊显示内容已切换");
                        pushDeviceInfoToWeb();
                    } catch (Exception e) {
                        showToast("切换失败: " + e.getMessage());
                    }
                }
            });
            return true;
        }

        // ==========================================================================
        // 设备与网络（9 个方法，195 行）
        // 设备信息、联网状态、无线与热点开关。
        // ==========================================================================

        @JavascriptInterface
        public String getDeviceInfo() {
            try {
                RuntimeEnv.NetStatus net = RuntimeEnv.getNetworkStatus();
                JSONObject obj = net.toJson();
                obj.put("ip", net.ip);
                obj.put("car_ip", net.ip);
                obj.put("net_type", net.typeName);
                obj.put("is_wifi", net.isWifiOrLan);
                obj.put("is_cellular", net.isCellular);
                obj.put("dynamicCode", RuntimeEnv.calculateDynamicCode());
                android.content.SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                boolean whitelistPermanentLock = prefs.getBoolean("whitelist_permanent_lock", false);
                obj.put("whitelist", whitelistPermanentLock || SystemGuard.isApkVerifyWhitelistEnabled());
                obj.put("whitelist_permanent_lock", whitelistPermanentLock);
                String ver = "1.4.1";
                try {
                    ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
                } catch (Exception ignored) {}
                obj.put("version", ver);
                try {
                    app.onepve.geely2022.hal.IVehiclePlatform currentPlat = VehiclePlatformFactory.getPlatform(MainActivity.this);
                    if (currentPlat != null) {
                        obj.put("platform_code", currentPlat.getPlatformCode());
                        obj.put("platform_name", currentPlat.getPlatformName());
                        obj.put("fuel_capacity", currentPlat.getDefaultFuelCapacityLiters());
                    }
                } catch (Throwable ignored) {}
                obj.put("trim_name", VehicleIdentity.getVehicleTrimName(MainActivity.this));
                obj.put("custom_vehicle_trim", prefs.getString("custom_vehicle_trim", ""));
                // 真实屏幕参数：每次启动只采一次，之后复用缓存（与 pushDeviceInfoToWeb 同步）
                org.json.JSONObject scr = ensureScreenInfoOnce(ver);
                if (scr != null) {
                    obj.put("screen_size", scr.optString("screen_size"));
                    obj.put("screen_real_size", scr.optString("screen_real_size"));
                    obj.put("screen_density", scr.optString("screen_density"));
                    obj.put("screen_density_dpi", scr.optInt("screen_density_dpi"));
                    obj.put("screen_app_bounds", scr.optString("screen_app_bounds"));
                    obj.put("screen_wm", scr.optString("screen_wm"));
                }
                boolean isBeta = ver.toLowerCase().contains("beta");
                obj.put("is_beta", isBeta);
                obj.put("autostart", prefs.getBoolean("autostart_enabled", true));
                obj.put("floating_enabled", prefs.getBoolean("floating_enabled", false));
                obj.put("adb_master_switch", prefs.getBoolean(PrivilegedExec.KEY_ADB_MASTER_SWITCH, true));
                obj.put("floating_display_mode", prefs.getString("floating_display_mode", "name"));
                obj.put("expert_rabbit_enabled", prefs.getBoolean("expert_rabbit_theme_enabled", false));
                // 【2026-12-07 已删除】real_battery_volt / battery_volt 字段
                //   前端电瓶功能（弹窗 + 顶栏胶囊 + 悬浮窗模式）已整体移除，无人再读这两个字段。
                //   后台电压采集与判定也已整体移除：实车日志证实电压法判断点火/熄火不可靠
                //   （冷启动掉到 9V 以下、熄火浮充可保持 13V 以上），现改由钥匙位 + 车速判定。
                obj.put("door_fl", VehicleAutomationService.currentDoorFL);
                obj.put("door_fr", VehicleAutomationService.currentDoorFR);
                obj.put("door_rl", VehicleAutomationService.currentDoorRL);
                obj.put("door_rr", VehicleAutomationService.currentDoorRR);
                obj.put("door_trunk", VehicleAutomationService.currentTrunk);
                return obj.toString();
            } catch (Exception e) {
                return "{}";
            }
        }
        @JavascriptInterface
        public String getNetworkDeviceStatus() {
            return safeCall("{}", () -> NetworkPolicyManager.getFullStatusJson(MainActivity.this).toString());
        }
        @JavascriptInterface
        public boolean setNetworkBootPolicy(final String type, final int policy) {
            NETWORK_WORKER.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        NetworkPolicyManager.setPolicy(MainActivity.this, type, policy);
                        pushNetworkDeviceStatusToWeb();
                    } catch (Throwable ignored) {}
                }
            });
            return true;
        }
        @JavascriptInterface
        public boolean setNetworkDeviceDirect(final String type, final boolean enable) {
            NETWORK_WORKER.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        if ("wifi".equalsIgnoreCase(type)) {
                            NetworkPolicyManager.setWifiEnabled(MainActivity.this, enable);
                        } else if ("hotspot".equalsIgnoreCase(type)) {
                            NetworkPolicyManager.setHotspotEnabled(MainActivity.this, enable);
                        } else if ("bluetooth".equalsIgnoreCase(type) || "bt".equalsIgnoreCase(type)) {
                            NetworkPolicyManager.setBluetoothEnabled(MainActivity.this, enable);
                        }
                        pushNetworkDeviceStatusToWeb();
                    } catch (Throwable ignored) {}
                }
            });
            return true;
        }
        @JavascriptInterface
        public String getConnectivityStatus() {
            JSONObject res = new JSONObject();
            try {
                BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
                boolean btEnabled = (ba != null && ba.isEnabled());
                res.put("bluetooth_enabled", btEnabled);
                boolean btConnected = false;
                String btDeviceName = "未连接设备";
                if (btEnabled && ba != null) {
                    try {
                        int a2dpState = ba.getProfileConnectionState(11); // 11=A2DP_SINK
                        btConnected = (a2dpState == 2);
                        // 性能铁律：getBondedDevices() 是昂贵的蓝牙 binder IPC（车机慢栈上可达数百毫秒），
                        // 而 getConnectivityStatus 由前端每 4 秒同步调用一次、且 JS 线程会被它整段阻塞。
                        // 仅在真的处于已连接态时才去取设备名；未连接（绝大多数时候）直接跳过这次整表 IPC。
                        if (btConnected) {
                            java.util.Set<android.bluetooth.BluetoothDevice> bonded = ba.getBondedDevices();
                            if (bonded != null) {
                                for (android.bluetooth.BluetoothDevice dev : bonded) {
                                    btDeviceName = dev.getName();
                                    break;
                                }
                            }
                        }
                    } catch (Exception ignored) {}
                }
                res.put("bluetooth_connected", btConnected);
                res.put("bluetooth_device_name", btConnected ? (btDeviceName != null ? btDeviceName : "手机蓝牙") : "未连接设备");

                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                boolean wifiEnabled = (wm != null && wm.isWifiEnabled());
                res.put("wifi_enabled", wifiEnabled);
                String wifiSsid = "未连接热点";
                boolean wifiConnected = false;
                if (wifiEnabled && wm != null) {
                    WifiInfo info = wm.getConnectionInfo();
                    if (info != null && info.getNetworkId() != -1) {
                        String s = info.getSSID();
                        if (s != null && !s.isEmpty() && !"<unknown ssid>".equals(s)) {
                            wifiSsid = s.replace("\"", "");
                            wifiConnected = true;
                        }
                    }
                }
                res.put("wifi_connected", wifiConnected);
                res.put("wifi_ssid", wifiSsid);
                RuntimeEnv.NetStatus net = RuntimeEnv.getNetworkStatus();
                res.put("car_ip", (net != null && net.ip != null) ? net.ip : "127.0.0.1");
                res.put("eas_channel_active", EasMediaBridge.getInstance(MainActivity.this).isBluetoothChannelActive());
            } catch (Exception e) {
                try { res.put("error", e.getMessage()); } catch (Exception ignored) {}
            }
            return res.toString();
        }
        @JavascriptInterface
        public boolean isWifiEnabled() {
            return NetworkPolicyManager.isWifiEnabled(MainActivity.this);
        }
        @JavascriptInterface
        public boolean toggleWifi(boolean enable) {
            boolean ok = NetworkPolicyManager.setWifiEnabled(MainActivity.this, enable);
            showToast(enable ? "正在开启车机 Wi-Fi..." : "已关闭车机 Wi-Fi");
            return ok;
        }
        @JavascriptInterface
        public void openWifiSettings() {
            openSystemSettingsPage("android.settings.WIFI_SETTINGS");
        }
        @JavascriptInterface
        public void openHotspotSettings() {
            // 修复：原厂亿咖通 (ecarx.settings) 无原生 TETHER_SETTINGS
            // 实车日志明确证实原厂设置启动组件为：ecarx.settings/ecarx.settings.setting.CarSettingActivity (标准 LAUNCHER 导出组件)
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        Intent intent = getPackageManager().getLaunchIntentForPackage("ecarx.settings");
                        if (intent == null) {
                            intent = new Intent(Intent.ACTION_MAIN);
                            intent.addCategory(Intent.CATEGORY_LAUNCHER);
                            intent.setComponent(new ComponentName("ecarx.settings", "ecarx.settings.setting.CarSettingActivity"));
                        }
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                        MainActivity.this.startActivity(intent);
                        AppLogger.i("电源与系统", "已直接拉起原厂整车设置 ecarx.settings.setting.CarSettingActivity");
                    } catch (Exception e) {
                        AppLogger.w("电源与系统", "直接拉起原厂设置失败，转 ADB 兜底: " + e.getMessage());
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                AdbClient.execute(MainActivity.this, "am start -n ecarx.settings/ecarx.settings.setting.CarSettingActivity");
                            }
                        }, "hotspot-settings-adb").start();
                    }
                }
            });
        }

        // ==========================================================================
        // 蓝牙与音频（5 个方法，50 行）
        // 蓝牙开关、音频通道激活与试听、原厂多媒体状态查询。
        // ==========================================================================

        @JavascriptInterface
        public void toggleBluetooth(boolean enable) {
            BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
            if (ba != null) {
                if (enable) ba.enable();
                else ba.disable();
                showToast(enable ? "正在开启车机蓝牙..." : "已关闭车机蓝牙");
            } else {
                AdbClient.execute(MainActivity.this, "svc bluetooth " + (enable ? "enable" : "disable"));
                showToast(enable ? "已下发指令开启蓝牙" : "已下发指令关闭蓝牙");
            }
        }
        @JavascriptInterface
        public void openBluetoothSettings() {
            openSystemSettingsPage("android.settings.BLUETOOTH_SETTINGS");
        }
        @JavascriptInterface
        public String forceActivateBluetoothChannel() {
            EasMediaBridge.getInstance(MainActivity.this).activateBluetoothChannelExplicit();
            showToast("已强制选通 2 号蓝牙物理声道");
            return "{\"success\":true}";
        }
        @JavascriptInterface
        public void testBluetoothAudio() {
            VehicleVoicePlayer player = VehicleVoicePlayer.getInstance(MainActivity.this);
            if (player != null) {
                player.play("gear_d.mp3", "蓝牙音频通道测试");
                showToast("正在通过当前音频通道播放测试样音...");
            }
        }
        /**
         * 原厂多媒体（com.ecarx.multimedia）当前状态，供方控档位按钮点击时按需查询一次。
         * 性能与权限边界：纯 Android 标准 API（PackageManager 启用状态 + ActivityManager 进程表），
         * 全程零 ADB、零 shell，未开启 ADB 的车辆同样准确；不做任何持续监听或轮询。
         * 返回："installed" 未冻结 / "frozen" 已被停用或冻结 / "absent" 未安装
         */
        @JavascriptInterface
        public String getMultimediaState() {
            return safeCall("absent", () -> {
                String pkg = "com.ecarx.multimedia";
                int state = AppCatalog.getAppDetailedState(MainActivity.this, pkg);
                if (state == AppCatalog.APP_STATE_NOT_INSTALLED) {
                    return "absent";
                }
                if (state == AppCatalog.APP_STATE_DISABLED) {
                    return "frozen";
                }
                return "installed";
            });
        }

        // ==========================================================================
        // 专车语音（13 个方法，413 行）
        // 自定义语音导入、语音主题管理、试听与恢复原厂语音。
        // ==========================================================================

        @JavascriptInterface
        public void resetCustomVoice(final String voiceKey) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        String cleanKey = voiceKey != null ? voiceKey.trim().replaceAll("[^a-zA-Z0-9_]", "") : "";
                        SharedPreferences prefs = PrefUtils.getAppPreferences(MainActivity.this);
                        prefs.edit()
                                .remove("custom_voice_" + cleanKey)
                                .remove("custom_voice_" + cleanKey + ".mp3")
                                .remove("custom_voice_name_" + cleanKey)
                                .apply();
                        if ("door_fl".equals(cleanKey) || "door_open".equals(cleanKey)) {
                            prefs.edit()
                                    .remove("custom_voice_door_fl")
                                    .remove("custom_voice_door_fl.mp3")
                                    .remove("custom_voice_door_open")
                                    .remove("custom_voice_door_open.mp3")
                                    .remove("custom_voice_name_door_fl")
                                    .remove("custom_voice_name_door_open")
                                    .apply();
                        }
                        // 物理删除 /sdcard/GeelyPilot/voices/custom/ 下的实体文件，杜绝孤儿垃圾
                        File customDir = new File("/sdcard/GeelyPilot/voices/custom");
                        File customFile = new File(customDir, cleanKey + ".mp3");
                        if (customFile.exists()) {
                            customFile.delete();
                        }
                        if ("door_fl".equals(cleanKey) || "door_open".equals(cleanKey)) {
                            File fl = new File(customDir, "door_fl.mp3");
                            File open = new File(customDir, "door_open.mp3");
                            if (fl.exists()) fl.delete();
                            if (open.exists()) open.delete();
                        }
                        // 兼容清理旧历史目录
                        File voiceDir = new File(getFilesDir(), "custom_voices");
                        File dest = new File(voiceDir, cleanKey);
                        if (dest.exists()) dest.delete();

                        Toast.makeText(MainActivity.this, "已恢复出厂原声并释放存储", Toast.LENGTH_SHORT).show();
                        if (webView != null) {
                            webView.loadUrl("javascript:refreshVehicleAutoUI()");
                        }
                    } catch (Exception ignored) {}
                }
            });
        }
        @JavascriptInterface
        public boolean clearAllCustomVoices() {
            try {
                File customDir = new File("/sdcard/GeelyPilot/voices/custom");
                if (customDir.exists() && customDir.isDirectory()) {
                    File[] files = customDir.listFiles();
                    if (files != null) {
                        for (File f : files) {
                            if (f.isFile()) {
                                f.delete();
                            }
                        }
                    }
                }
                SharedPreferences prefs = PrefUtils.getAppPreferences(MainActivity.this);
                SharedPreferences.Editor editor = prefs.edit();
                for (String k : prefs.getAll().keySet()) {
                    if (k.startsWith("custom_voice_")) {
                        editor.remove(k);
                    }
                }
                editor.apply();
                mainHandler.post(() -> {
                    Toast.makeText(MainActivity.this, "已清空所有自定义音频并恢复官方原声", Toast.LENGTH_SHORT).show();
                    if (webView != null) {
                        webView.loadUrl("javascript:refreshVehicleAutoUI()");
                    }
                });
                return true;
            } catch (Exception e) {
                return false;
            }
        }
        // ═══ 每声效独立声道/增益（音量增益专题定案：单项接管，0=不接管） ═══
        // 契约：voice_item_channel_<key>（music/nav/notification，缺省=music）、voice_item_offset_<key>（-15~15，缺省=0=不接管）
        // 语义：offset≠0 → 单项完全接管（音量=当前流音量+N，倒车防衰减补偿与70%地板停用）；offset=0 → 完全跟随原厂行为
        @JavascriptInterface
        public boolean setVoiceItemChannel(final String key, final String channel) {
            mainHandler.post(() -> {
                try {
                    if (key == null || key.isEmpty()) return;
                    String v = "notification".equals(channel) ? "notification" : ("nav".equals(channel) ? "nav" : "music");
                    getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE)
                            .edit().putString("voice_item_channel_" + key, v).apply();
                    AppLogger.i("音频与蓝牙", "声道[" + key + "] -> " + v);
                } catch (Exception e) {
                    AppLogger.e("音频与蓝牙", "声道更新失败: " + e.getMessage());
                }
            });
            return true;
        }
        @JavascriptInterface
        public void playCustomAudioPath(final String filePath) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    VehicleVoicePlayer.getInstance(MainActivity.this).playCustomFile(filePath);
                }
            });
        }
        @JavascriptInterface
        public String getVoiceThemesJson() {
            return VehicleVoicePlayer.listInstalledThemesJson(MainActivity.this);
        }
        @JavascriptInterface
        public boolean setActiveVoiceTheme(final String themeName) {
            boolean success = VehicleVoicePlayer.setActiveTheme(MainActivity.this, themeName);
            if (success) {
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (themeName != null && !themeName.trim().isEmpty()) {
                            showToast("已整套启用语音包【" + themeName + "】");
                            VehicleVoicePlayer.getInstance(MainActivity.this).play("gear_d.mp3", "已启用语音主题 " + themeName);
                        } else {
                            showToast("已恢复出厂默认 (晓晓温婉知性原声)");
                            VehicleVoicePlayer.getInstance(MainActivity.this).play("gear_d.mp3", "已恢复出厂默认语音");
                        }
                    }
                });
            }
            return success;
        }
        @JavascriptInterface
        public boolean deleteVoiceTheme(final String themeName) {
            boolean success = VehicleVoicePlayer.deleteTheme(MainActivity.this, themeName);
            if (success) {
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        showToast("已删除语音包【" + themeName + "】");
                    }
                });
            }
            return success;
        }
        @JavascriptInterface
public void importVoiceZipFromDownload(final String fileName) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    File downloadDir = StorageOps.getAppDownloadDir();
                    File zipFile = new File(downloadDir, fileName);
                    if (!zipFile.exists()) {
                        File poolZip = new File(new File(downloadDir, "车载语音自定义"), fileName);
                        if (poolZip.exists()) {
                            zipFile = poolZip;
                        }
                    }
                    if (!zipFile.exists()) {
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                showToast("未找到压缩包: " + fileName);
                            }
                        });
                        return;
                    }
                    String fName = zipFile.getName();
                    int dot = fName.lastIndexOf('.');
                    final String themeName = (dot > 0) ? fName.substring(0, dot) : fName;
                    final int count = VehicleVoicePlayer.extractVoiceZip(zipFile, themeName);
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (count > 0) {
                                showToast("成功导入语音包【" + themeName + "】共 " + count + " 个音频！");
                                callJs("if(window.refreshVoiceThemes) window.refreshVoiceThemes();");
                            } else {
                                showToast("解压失败或未找到有效音频文件");
                            }
                        }
                    });
                }
            }).start();
        }
        @JavascriptInterface
        public int forceRestoreFactoryVoice() {
            final int count = VehicleVoicePlayer.forceRestoreFactoryVoice(MainActivity.this);
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (count >= 0) {
                        showToast("已强制重装官方原声，共更新 " + count + " 个音频文件");
                        VehicleVoicePlayer.getInstance(MainActivity.this).play("gear_d.mp3", "官方原声已强制重装完成");
                    } else {
                        showToast("原声重装失败，请稍后重试");
                    }
                    callJs("if(window.refreshVoiceThemes) window.refreshVoiceThemes();");
                }
            });
            return count;
        }
        @JavascriptInterface
        public String scanVoiceZipsInDownload() {
            return safeCall("[]", () -> {
                File downloadDir = StorageOps.getAppDownloadDir();
                File[] files = downloadDir.listFiles();
                JSONArray arr = new JSONArray();
                java.util.HashSet<String> seen = new java.util.HashSet<>();
                if (files != null) {
                    for (File f : files) {
                        if (f.isFile() && f.getName().toLowerCase().endsWith(".zip")) {
                            if (VehicleVoicePlayer.isVoicePackZip(f)) {
                                JSONObject obj = new JSONObject();
                                obj.put("name", f.getName());
                                obj.put("size", StorageOps.formatFileSize(f.length()));
                                obj.put("time", new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(new Date(f.lastModified())));
                                arr.put(obj);
                                seen.add(f.getName());
                            }
                        }
                    }
                }
                File poolDir = new File(downloadDir, "车载语音自定义");
                if (poolDir.exists()) {
                    File[] poolFiles = poolDir.listFiles();
                    if (poolFiles != null) {
                        for (File f : poolFiles) {
                            if (f.isFile() && f.getName().toLowerCase().endsWith(".zip") && !seen.contains(f.getName())) {
                                if (VehicleVoicePlayer.isVoicePackZip(f)) {
                                    JSONObject obj = new JSONObject();
                                    obj.put("name", f.getName());
                                    obj.put("size", StorageOps.formatFileSize(f.length()));
                                    obj.put("time", new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(new Date(f.lastModified())));
                                    arr.put(obj);
                                }
                            }
                        }
                    }
                }
                return arr.toString();
            });
        }
        @JavascriptInterface
        public String scanAudioFilesInDownload() {
            return safeCall("[]", () -> {
                File downloadDir = StorageOps.getAppDownloadDir();
                File poolDir = new File(downloadDir, "车载语音自定义");
                if (!poolDir.exists()) poolDir.mkdirs();

                JSONArray arr = new JSONArray();
                java.util.HashSet<String> seenNames = new java.util.HashSet<>();

                // 1. 优先扫描专属受保护目录 /sdcard/Download/车载语音自定义/
                File[] poolFiles = poolDir.listFiles();
                if (poolFiles != null) {
                    for (File f : poolFiles) {
                        if (f.isFile()) {
                            String nameLower = f.getName().toLowerCase();
                            if (nameLower.endsWith(".mp3") || nameLower.endsWith(".wav") || nameLower.endsWith(".ogg")) {
                                JSONObject obj = new JSONObject();
                                obj.put("name", f.getName());
                                obj.put("path", f.getAbsolutePath());
                                obj.put("dir", "车载语音自定义");
                                obj.put("size", StorageOps.formatFileSize(f.length()));
                                obj.put("time", new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(new Date(f.lastModified())));
                                arr.put(obj);
                                seenNames.add(f.getName());
                            }
                        }
                    }
                }

                // 2. 兼容扫描 /sdcard/Download/ 根目录
                File[] rootFiles = downloadDir.listFiles();
                if (rootFiles != null) {
                    for (File f : rootFiles) {
                        if (f.isFile() && !seenNames.contains(f.getName())) {
                            String nameLower = f.getName().toLowerCase();
                            if (nameLower.endsWith(".mp3") || nameLower.endsWith(".wav") || nameLower.endsWith(".ogg")) {
                                JSONObject obj = new JSONObject();
                                obj.put("name", f.getName());
                                obj.put("path", f.getAbsolutePath());
                                obj.put("dir", "Download");
                                obj.put("size", StorageOps.formatFileSize(f.length()));
                                obj.put("time", new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(new Date(f.lastModified())));
                                arr.put(obj);
                            }
                        }
                    }
                }
                return arr.toString();
            });
        }
        @JavascriptInterface
        public String importCustomVoiceFile(final String itemKey, final String downloadFileName) {
            return safeCall("{\"success\":false,\"error\":\"unknown\"}", () -> {
                if (itemKey == null || itemKey.trim().isEmpty() || downloadFileName == null || downloadFileName.trim().isEmpty()) {
                    return "{\"success\":false,\"error\":\"参数为空\"}";
                }
                String cleanKey = itemKey.trim().replaceAll("[^a-zA-Z0-9_]", "");
                if (downloadFileName.contains("..") || downloadFileName.contains("/") || downloadFileName.contains("\\")) {
                    return "{\"success\":false,\"error\":\"非法文件名\"}";
                }
                File poolDir = new File(StorageOps.getAppDownloadDir(), "车载语音自定义");
                File src = new File(poolDir, downloadFileName);
                if (!src.exists() || !src.isFile() || src.length() == 0) {
                    src = new File(StorageOps.getAppDownloadDir(), downloadFileName);
                }
                if (!src.exists() || !src.isFile() || src.length() == 0) {
                    return "{\"success\":false,\"error\":\"源音频文件不存在\"}";
                }
                File customDir = new File("/sdcard/GeelyPilot/voices/custom");
                if (!customDir.exists()) {
                    customDir.mkdirs();
                }
                File dest = new File(customDir, cleanKey + ".mp3");
                boolean copied = FileScan.copyFile(src, dest);
                if (!copied) {
                    return "{\"success\":false,\"error\":\"文件复制失败\"}";
                }
                SharedPreferences prefs = PrefUtils.getAppPreferences(MainActivity.this);
                prefs.edit()
                        .putString("custom_voice_" + cleanKey, dest.getAbsolutePath())
                        .putString("custom_voice_" + cleanKey + ".mp3", dest.getAbsolutePath())
                        .putString("custom_voice_name_" + cleanKey, downloadFileName)
                        .apply();
                if ("door_fl".equals(cleanKey)) {
                    prefs.edit()
                            .putString("custom_voice_door_open", dest.getAbsolutePath())
                            .putString("custom_voice_door_open.mp3", dest.getAbsolutePath())
                            .putString("custom_voice_name_door_open", downloadFileName)
                            .apply();
                } else if ("door_open".equals(cleanKey)) {
                    prefs.edit()
                            .putString("custom_voice_door_fl", dest.getAbsolutePath())
                            .putString("custom_voice_door_fl.mp3", dest.getAbsolutePath())
                            .putString("custom_voice_name_door_fl", downloadFileName)
                            .apply();
                }
                JSONObject res = new JSONObject();
                res.put("success", true);
                res.put("path", dest.getAbsolutePath());
                res.put("originalName", downloadFileName);
                return res.toString();
            });
        }
        @JavascriptInterface
        public void testVehicleVoice(final String type) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    android.content.SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                    VehicleVoicePlayer player = VehicleVoicePlayer.getInstance(MainActivity.this);
                    if ("door_open".equals(type)) {
                        player.play("door_open.mp3", "车门已打开");
                    } else if ("door_close".equals(type)) {
                        player.play("door_close.mp3", "车门已关好");
                    } else if ("door".equals(type) || "door_fl".equals(type) || "door_fl_enter".equals(type)) {
                        player.play("door_fl.mp3", "车主您好，欢迎回来");
                    } else if ("door_fl_close".equals(type) || "door_fl_leave".equals(type) || "door_fl_ready".equals(type) || "door_fl_exit".equals(type)) {
                        player.play("door_fl_close.mp3", "主驾车门已关闭");
                    } else if ("door_fr".equals(type) || "door_fr_enter".equals(type)) {
                        player.play("door_fr.mp3", "欢迎乘车");
                    } else if ("door_fr_close".equals(type) || "door_fr_ready".equals(type) || "door_fr_leave".equals(type) || "door_fr_exit".equals(type)) {
                        player.play("door_fr_close.mp3", "副驾车门已关好");
                    } else if ("door_rl".equals(type)) {
                        player.play("door_rl.mp3", "左后车门已打开，请注意车外环境");
                    } else if ("door_rl_close".equals(type)) {
                        player.play("door_rl_close.mp3", "左后车门已关好");
                    } else if ("door_rr".equals(type)) {
                        player.play("door_rr.mp3", "右后车门已打开，请注意车外环境");
                    } else if ("door_rr_close".equals(type)) {
                        player.play("door_rr_close.mp3", "右后车门已关好");
                    } else if ("door_rear".equals(type)) {
                        player.play("door_rl.mp3", "后车门已打开，请注意车外环境");
                    } else if ("trunk_open".equals(type)) {
                        player.play("trunk_open.mp3", "后备箱已打开");
                    } else if ("trunk_close".equals(type)) {
                        player.play("trunk_close.mp3", "后备箱已关闭");
                    } else if ("gear_d".equals(type)) {
                        player.play("gear_d.mp3", "前进挡");
                    } else if ("gear_r".equals(type)) {
                        player.play("gear_r.mp3", "倒车挡");
                    } else if ("gear_p".equals(type)) {
                        player.play("gear_p.mp3", "已驻车");
                    } else if ("gear_n".equals(type)) {
                        player.play("gear_n.mp3", "空挡");
                    } else if ("gear_s".equals(type)) {
                        player.play("gear_s.mp3", "运动挡");
                    } else if ("hood_open".equals(type)) {
                        player.play("hood_open.mp3", "引擎盖已打开");
                    } else if ("hood_close".equals(type)) {
                        player.play("hood_close.mp3", "引擎盖已关闭");
                    } else if ("mode_smart".equals(type)) {
                        player.play("mode_smart.mp3", "智能");
                    } else if ("mode_comfort".equals(type)) {
                        player.play("mode_comfort.mp3", "舒适");
                    } else if ("mode_eco".equals(type)) {
                        player.play("mode_eco.mp3", "经济");
                    } else if ("mode_sport".equals(type)) {
                        player.play("mode_sport.mp3", "运动");
                    } else if ("seatbelt".equals(type)) {
                        player.play("door_fr_close.mp3", "副驾已就坐，请系好安全带");
                    } else {
                        // v1.8.32.15：原来这里兜底播 mode_smart.mp3「智能」，
                        // 导致新增了 hood_open/hood_close 却忘了加分支时，
                        // 点试听会莫名其妙听到"智能"两个字，极难排查。
                        // 现在改为不播 + 留日志，缺分支就立刻暴露，绝不静默顶替。
                        AppLogger.diag("专车语音", "未识别的试听类型: " + type + "（未播放任何音频）");
                    }
                }
            });
        }

        // ==========================================================================
        // 油耗（18 个方法，142 行）
        // 加油记录、车牌、备份导入导出、油价省份收藏。
        // ==========================================================================

        @JavascriptInterface
        public String getFuelData() {
            return safeCall("{\"config\":{},\"records\":[],\"stats\":{}}", () -> FuelManager.getFullDataJson(MainActivity.this));
        }
        @JavascriptInterface
        public boolean saveFuelConfig(String configJson) {
            try {
                if (configJson == null || configJson.trim().isEmpty()) return false;
                return FuelManager.saveConfig(MainActivity.this, new JSONObject(configJson));
            } catch (Exception e) {
                Log.w(TAG, "saveFuelConfig error", e);
                return false;
            }
        }
        @JavascriptInterface
        public void logUiTiming(String label, String detail) {
            // 【点击打点】前端量出的「点击→弹窗出现→首帧→画面稳定」耗时。
            // 走「电源与系统」这个开机常驻模块，保证开关全关也能落进助手日志，
            // 排查「点完要等一下才弹出」时直接读数字，不用再靠猜。
            try {
                String name = label == null ? "弹窗" : label.trim();
                String body = detail == null ? "" : detail.trim();
                AppLogger.i("电源与系统", "界面打点【" + name + "】" + body);
            } catch (Exception e) {
                Log.w(TAG, "logUiTiming error", e);
            }
        }
        @JavascriptInterface
        public boolean addFuelRecord(String recordJson) {
            try {
                if (recordJson == null || recordJson.trim().isEmpty()) return false;
                return FuelManager.addRecord(MainActivity.this, new JSONObject(recordJson));
            } catch (Exception e) {
                Log.w(TAG, "addFuelRecord error", e);
                return false;
            }
        }
        @JavascriptInterface
        public boolean updateFuelRecord(String recordJson) {
            try {
                if (recordJson == null || recordJson.trim().isEmpty()) return false;
                return FuelManager.updateRecord(MainActivity.this, new JSONObject(recordJson));
            } catch (Exception e) {
                Log.w(TAG, "updateFuelRecord error", e);
                return false;
            }
        }
        @JavascriptInterface
        public boolean deleteFuelRecord(String recordId) {
            try {
                if (recordId == null || recordId.trim().isEmpty()) return false;
                long id = Long.parseLong(recordId);
                return FuelManager.deleteRecord(MainActivity.this, id);
            } catch (Exception e) {
                Log.w(TAG, "deleteFuelRecord error", e);
                return false;
            }
        }
        @JavascriptInterface
        public boolean clearFuelRecords() {
            return FuelManager.clearRecords(MainActivity.this);
        }
        @JavascriptInterface
        public boolean clearMonthlyRecords(String month) {
            return FuelManager.clearMonthlyRecords(MainActivity.this, month);
        }
        @JavascriptInterface
        public boolean clearYearlyArchive(String year) {
            return FuelManager.clearYearlyArchive(MainActivity.this, year);
        }
        @JavascriptInterface
        public boolean saveMonthlyAdjustment(String month, double totalPaid, double totalLiters) {
            return FuelManager.saveMonthlyAdjustment(MainActivity.this, month, totalPaid, totalLiters);
        }
        // ═══ 加油台账导出 / 导入（车主 2026-11-11 要求，替代已移除的批量清空）═══
        // 设计取向：明文 JSON 落 /sdcard/Download/，用户自己能用记事本/Excel 看，
        // 也能手机快传、U 盘拷走长期保存；不加密封存，数据里本就无车牌/手机号。
        @JavascriptInterface
        public String exportFuelBackup() {
            return safeCall("{\"ok\":false,\"msg\":\"导出失败\"}",
                    () -> FuelManager.exportBackup(MainActivity.this));
        }
        @JavascriptInterface
        public String scanFuelBackups() {
            return safeCall("{\"ok\":false,\"list\":[]}",
                    () -> FuelManager.scanBackups());
        }
        @JavascriptInterface
        public String importFuelBackup(String fileName) {
            return safeCall("{\"ok\":false,\"msg\":\"导入失败\"}",
                    () -> FuelManager.importBackup(MainActivity.this, fileName));
        }
        @JavascriptInterface
        public String getOilFavProvinces() {
            try {
                android.content.SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                if (!prefs.contains("geely_oil_fav_provinces")) {
                    String defaultFavs = "[\"北京\"]";
                    prefs.edit().putString("geely_oil_fav_provinces", defaultFavs).apply();
                    return defaultFavs;
                }
                return prefs.getString("geely_oil_fav_provinces", "[\"北京\"]");
            } catch (Exception e) {
                return "[\"北京\"]";
            }
        }
        @JavascriptInterface
        public void setOilFavProvinces(final String favsJson) {
            if (favsJson == null || favsJson.trim().isEmpty()) return;
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        android.content.SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                        prefs.edit().putString("geely_oil_fav_provinces", favsJson).apply();
                    } catch (Exception ignored) {}
                }
            });
        }
        @JavascriptInterface
        public String getOilSelectedProvince() {
            try {
                android.content.SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                return prefs.getString("geely_oil_selected_province", "北京");
            } catch (Exception e) {
                return "北京";
            }
        }
        @JavascriptInterface
        public void setOilSelectedProvince(final String province) {
            if (province == null || province.trim().isEmpty()) return;
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        android.content.SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                        prefs.edit().putString("geely_oil_selected_province", province).apply();
                    } catch (Exception ignored) {}
                }
            });
        }

        // ==========================================================================
        // 更新与安装（16 个方法，301 行）
        // 更新检查、助手自更新、应用下载与安装。
        // ==========================================================================

        @JavascriptInterface
        public void forceCheckUpdate(final boolean isBetaChannel) {
            checkUpdateInternal(false, isBetaChannel, true);
        }
        @JavascriptInterface
        public void forceCheckUpdate() {
            checkUpdateInternal(false, false, true);
        }
        @JavascriptInterface
        public void checkBetaUpdate() {
            checkUpdateInternal(false, true, false);
        }
        @JavascriptInterface
        public void checkUpdate() {
            checkUpdateInternal(false, false, false);
        }
        @JavascriptInterface
        public void checkUpdateSilently() {
            checkUpdateInternal(true, false, false);
        }
        @JavascriptInterface
        public void checkUpdateSilently(final boolean isBetaChannel) {
            checkUpdateInternal(true, isBetaChannel, false);
        }
        @JavascriptInterface
        public void startToolboxSelfUpdate(final String downloadUrl, final String rawVer) {
            startToolboxSelfUpdate(downloadUrl, rawVer, "");
        }
        @JavascriptInterface
        public void startToolboxSelfUpdate(final String downloadUrl, final String rawVer, final String expectedMd5) {
            // 2026-09-16 统一固定文件名：下载走 .tmp 临时文件，完成后 rename 原子覆盖，
            // 不再按版本号命名导致 Download 目录堆积历史安装包。rawVer 仅为兼容旧 Web 端签名保留。
            final String apkFileName = "BinyueCool2022.apk";
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    // 一次性自清历史版本号命名的残留安装包（BinyueCool2022_v*.apk；兼容清理改名前 Geely2022_v*/*_*）
                    try {
                        java.io.File dlDir = StorageOps.getAppDownloadDir();
                        java.io.File[] olds = dlDir == null ? null : dlDir.listFiles();
                        if (olds != null) {
                            for (java.io.File f : olds) {
                                String n = f.getName();
                                if (f.isFile() && n.endsWith(".apk")
                                        && (n.startsWith("BinyueCool2022_v") || n.startsWith("BinyueCool2022_")
                                            || n.startsWith("Geely2022_v") || n.startsWith("Geely2022_"))) {
                                    f.delete();
                                }
                            }
                        }
                    } catch (Throwable ignored) {}
                    showToast("开始全速下载工具箱新版本...");
                    DownloadManager.startDownload("toolbox_update", downloadUrl, apkFileName, new DownloadManager.DownloadListener() {
                        private int lastReportedProgress = -1;

                        @Override
                        public void onProgress(String id, final int progress, long downloadedBytes, long totalBytes, final String speedStr) {
                            if (progress != lastReportedProgress) {
                                lastReportedProgress = progress;
                                mainHandler.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        String script = "if(window.updateToolboxSelfProgress){window.updateToolboxSelfProgress(" + progress + ",'" + speedStr + "');}";
                                        webView.evaluateJavascript(script, null);
                                    }
                                });
                            }
                        }

                        @Override
                        public void onSuccess(String id, final File savedFile) {
                            // 后台线程进行 MD5 校验与 I/O 缓冲沉淀，防止下载过快导致系统底层句柄冲突或残包调起失败
                            new Thread(new Runnable() {
                                @Override
                                public void run() {
                                    try {
                                        if (expectedMd5 != null && !expectedMd5.trim().isEmpty()) {
                                            String fileMd5 = StorageOps.calculateMD5(savedFile);
                                            if (fileMd5 != null && !fileMd5.equalsIgnoreCase(expectedMd5.trim())) {
                                                AppLogger.e("电源与系统", "MD5 校验不匹配! 期望=" + expectedMd5 + ", 实际=" + fileMd5);
                                                mainHandler.post(new Runnable() {
                                                    @Override
                                                    public void run() {
                                                        String detailMsg = "安装包校验失败 (MD5不匹配: 期望 " + expectedMd5.substring(0, Math.min(8, expectedMd5.length())) + "... 实际 " + fileMd5.substring(0, Math.min(8, fileMd5.length())) + "...)，请重试";
                                                        String script = "if(window.updateToolboxSelfError){window.updateToolboxSelfError('" + detailMsg + "');}";
                                                        webView.evaluateJavascript(script, null);
                                                        showToast("安装包校验失败，文件不匹配");
                                                    }
                                                });
                                                return;
                                            }
                                        }
                                        mainHandler.post(new Runnable() {
                                            @Override
                                            public void run() {
                                                String script = "if(window.updateToolboxSelfVerifying){window.updateToolboxSelfVerifying();}";
                                                webView.evaluateJavascript(script, null);
                                            }
                                        });

                                        // 强制 1.2 秒平滑沉淀延迟，让磁盘完全同步并给用户完整的视觉反馈
                                        Thread.sleep(1200);

                                        mainHandler.post(new Runnable() {
                                            @Override
                                            public void run() {
                                                String script = "if(window.updateToolboxSelfDone){window.updateToolboxSelfDone();}";
                                                webView.evaluateJavascript(script, null);
                                                showToast("安装包准备就绪，正在调起系统安装通道...");
                                                PrivilegedExec.installApkViaProvider(MainActivity.this, savedFile);
                                            }
                                        });
                                    } catch (Throwable t) {
                                        AppLogger.e("电源与系统", "安装包处理异常: " + t.getMessage());
                                    }
                                }
                            }).start();
                        }

                        @Override
                        public void onError(String id, final String errorMsg) {
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    String script = "if(window.updateToolboxSelfError){window.updateToolboxSelfError('" + errorMsg + "');}";
                                    webView.evaluateJavascript(script, null);
                                    showToast("下载更新包失败: " + errorMsg);
                                }
                            });
                        }

                        @Override
                        public void onPaused(String id) {}

                        @Override
                        public void onCancelled(String id) {}
                    });
                }
            });
        }
        @JavascriptInterface
        public boolean launchSavedToolboxApk() {
            try {
                java.io.File dlDir = StorageOps.getAppDownloadDir();
                java.io.File apkFile = new java.io.File(dlDir, "BinyueCool2022.apk");
                if (apkFile.exists() && apkFile.length() > 0) {
                    showToast("正在重新调起系统安装通道...");
                    return PrivilegedExec.installApkViaProvider(MainActivity.this, apkFile);
                }
            } catch (Throwable ignored) {}
            showToast("未检测到本地安装包，请重新下载");
            return false;
        }
        @JavascriptInterface
        public void downloadApp(final String appId, final String downloadUrl, final String filename) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(context, "开始下载: " + (filename != null ? filename : appId), Toast.LENGTH_SHORT).show();
                    DownloadManager.startDownload(appId, downloadUrl, filename, new DownloadManager.DownloadListener() {
                        @Override
                        public void onProgress(String id, final int progress, long downloadedBytes, long totalBytes, final String speedStr) {
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (webView != null) {
                                        webView.evaluateJavascript("if(window.updateDownloadProgress) window.updateDownloadProgress('" + appId + "', " + progress + ", '" + speedStr + "');", null);
                                    }
                                }
                            });
                        }

                        @Override
                        public void onSuccess(String id, final File savedFile) {
                            try {
                                VehicleVoicePlayer voicePlayer = VehicleVoicePlayer.getInstance(MainActivity.this);
                                if (voicePlayer != null) {
                                    voicePlayer.play("download_complete.mp3", "应用下载完成", VehicleVoicePlayer.PRIORITY_P3_ADVISORY);
                                }
                            } catch (Exception ignored) {}
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (webView != null) {
                                        webView.evaluateJavascript("if(window.updateDownloadSuccess) window.updateDownloadSuccess('" + appId + "', '" + savedFile.getName() + "');", null);
                                    }
                                    if (!id.startsWith("amap") && !id.contains("firmware") && !id.contains("rescue")) {
                                        boolean hasSettings = AppCatalog.isPackageInstalled(MainActivity.this, "com.android.settings");
                                        if (hasSettings) {
                                            Toast.makeText(context, "下载完成，正在调起系统安装器...", Toast.LENGTH_SHORT).show();
                                            PrivilegedExec.installApkViaProvider(MainActivity.this, savedFile);
                                        } else {
                                            Toast.makeText(context, "下载完成: " + savedFile.getName() + "，请通过任务管理或文件管理安装", Toast.LENGTH_LONG).show();
                                            if (webView != null) {
                                                webView.evaluateJavascript("if(window.openManualInstallModalById) window.openManualInstallModalById('" + appId + "');", null);
                                            }
                                        }
                                    } else {
                                        Toast.makeText(context, "下载完成: " + savedFile.getName() + "\n已保存在 Download 目录", Toast.LENGTH_LONG).show();
                                    }
                                }
                            });
                        }

                        @Override
                        public void onError(String id, final String errorMsg) {
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (webView != null) {
                                        webView.evaluateJavascript("if(window.updateDownloadError) window.updateDownloadError('" + appId + "', '" + errorMsg.replace("'", "\\'") + "');", null);
                                    }
                                    Toast.makeText(context, "下载失败: " + errorMsg, Toast.LENGTH_LONG).show();
                                }
                            });
                        }

                        @Override
                        public void onPaused(String id) {
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (webView != null) {
                                        webView.evaluateJavascript("if(window.updateDownloadPaused) window.updateDownloadPaused('" + appId + "');", null);
                                    }
                                    Toast.makeText(context, "已暂停下载", Toast.LENGTH_SHORT).show();
                                }
                            });
                        }

                        @Override
                        public void onCancelled(String id) {
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (webView != null) {
                                        webView.evaluateJavascript("if(window.updateDownloadCancelled) window.updateDownloadCancelled('" + appId + "');", null);
                                    }
                                    Toast.makeText(context, "已取消下载", Toast.LENGTH_SHORT).show();
                                }
                            });
                        }
                    });
                }
            });
        }
        @JavascriptInterface
        public void refreshCloudApps() {
            fetchCloudAppsAsync(false);
        }
        @JavascriptInterface
        public void refreshCloudAppsManual() {
            fetchCloudAppsAsync(true);
        }
        @JavascriptInterface
        public void pauseDownload(final String appId) {
            DownloadManager.pauseDownload(appId);
        }
        @JavascriptInterface
        public void cancelDownload(final String appId) {
            DownloadManager.cancelDownload(appId);
        }
        @JavascriptInterface
        public void installDownloadedApk(final String filename) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    File downloadDir = new File(Environment.getExternalStorageDirectory(), "Download");
                    final File apkFile = new File(downloadDir, filename);
                    if (!apkFile.exists() || apkFile.length() == 0) {
                        Toast.makeText(context, "文件不存在，请先下载: " + filename, Toast.LENGTH_SHORT).show();
                        return;
                    }

                    // 直装走系统安装器，签名不匹配时系统自己会拒绝，不会把车机装死；
                    // 真正致命的只有卡兔子主题注入（会绕开签名校验覆盖系统组件），那条路径的拦截保留在注入/导出流程里。
                    // 直装前置自动确保白名单开启，并调起安全安装器
                    new Thread(new Runnable() {
                        @Override
                        public void run() {
                            SystemGuard.enableApkVerifyWhitelist(context);
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    boolean launched = PrivilegedExec.installApkViaProvider(MainActivity.this, apkFile);
                                    AppLogger.action("电源与系统", "调起系统安装器: " + filename, launched, launched ? "已调起系统安装界面" : "调起失败，需手动安装");
                                    if (!launched) {
                                        Toast.makeText(context, "调起系统安装器失败，请前往【原生文件管理】手动点击安装", Toast.LENGTH_LONG).show();
                                    }
                                }
                            });
                        }
                    }).start();
                }
            });
        }
        @JavascriptInterface
        public boolean isPackageInstalled(String pkg) {
            if (pkg == null || pkg.isEmpty()) return false;
            return AppCatalog.isPackageInstalled(context, pkg);
        }

        // ==========================================================================
        // 白名单与授权（4 个方法，70 行）
        // 安装白名单、授权通道总开关、自启开关。
        // ==========================================================================

        @JavascriptInterface
        public boolean setAutostartEnabled(boolean enabled) {
            android.content.SharedPreferences prefs = context.getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
            prefs.edit().putBoolean("autostart_enabled", enabled).apply();
            pushDeviceInfoToWeb();
            return enabled;
        }
        @JavascriptInterface
        public boolean setWhitelistPermanentLock(final boolean enabled) {
            android.content.SharedPreferences prefs = context.getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
            prefs.edit().putBoolean("whitelist_permanent_lock", enabled).apply();
            if (enabled) {
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        SystemGuard.enableApkVerifyWhitelist(context);
                        isWhitelistEnabled = true;
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                pushDeviceInfoToWeb();
                            }
                        });
                    }
                }).start();
            } else {
                pushDeviceInfoToWeb();
            }
            return enabled;
        }
        @JavascriptInterface
        public void enableWhitelistOnly() {
            // 白名单只放行不关闭：本车必须常开，故此处不再提供反向关闭能力
            if (!PrivilegedExec.isAdbMasterSwitchEnabled(context)) {
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        showToast("ADB 总开关已关闭，该功能无法使用");
                    }
                });
                return;
            }
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    new Thread(new Runnable() {
                        @Override
                        public void run() {
                            SystemGuard.enableApkVerifyWhitelist(context);
                            isWhitelistEnabled = true;
                            showToast("车机安装白名单已放行 (sys.jsbd.apk_verify = 1)");
                            pushDeviceInfoToWeb();
                        }
                    }).start();
                }
            });
        }
        @JavascriptInterface
        public void setAdbMasterSwitchEnabled(final boolean enabled) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    PrivilegedExec.setAdbMasterSwitchEnabled(context, enabled);
                    pushDeviceInfoToWeb();
                    if (webView != null) {
                        webView.evaluateJavascript("if(window.onAdbMasterSwitchChanged) window.onAdbMasterSwitchChanged(" + enabled + ");", null);
                    }
                }
            });
        }

        // ==========================================================================
        // 存储与文件（3 个方法，108 行）
        // 文件管理器、下载目录统计与清理。
        // ==========================================================================

        @JavascriptInterface
        public void openFileManager() {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    boolean ok = StorageOps.openDocumentsUI(context);
                    if (!ok) {
                        Toast.makeText(context, "未检测到原生文件管理入口", Toast.LENGTH_SHORT).show();
                    }
                }
            });
        }
        @JavascriptInterface
        public String getDownloadDirStats() {
            return safeCall("{\"count\":0,\"size_mb\":\"0.00\",\"path\":\"/sdcard/Download/\"}", () -> {
                File downloadDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                if (downloadDir == null || !downloadDir.exists()) {
                    return "{\"count\":0,\"size_mb\":\"0.00\",\"path\":\"/sdcard/Download/\"}";
                }
                File[] files = downloadDir.listFiles();
                int count = 0;
                long totalBytes = 0;
                if (files != null) {
                    for (File f : files) {
                        count++;
                        if (f.isFile()) {
                            totalBytes += f.length();
                        } else if (f.isDirectory()) {
                            totalBytes += getDirSizeBytes(f);
                        }
                    }
                }
                double mb = (double) totalBytes / (1024 * 1024);
                return String.format(Locale.US, "{\"count\":%d,\"size_mb\":\"%.2f\",\"path\":\"/sdcard/Download/\"}", count, mb);
            });
        }
        @JavascriptInterface
        public void cleanDownloadDirectory(final int mode) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        File downloadDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                        if (downloadDir == null || !downloadDir.exists()) {
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    Toast.makeText(context, "下载目录为空，无需清理", Toast.LENGTH_SHORT).show();
                                }
                            });
                            return;
                        }

                        int deletedFiles = 0;
                        long freedBytes = 0;
                        File[] list = downloadDir.listFiles();
                        if (list != null) {
                            for (File file : list) {
                                if (mode == 1) {
                                    // 模式 1：彻底全量清空
                                    freedBytes += (file.isFile() ? file.length() : getDirSizeBytes(file));
                                    if (deleteRecursiveInternal(file)) deletedFiles++;
                                } else if (mode == 2) {
                                    // 模式 2：智能安全清理 (避开非空目录与音频素材)
                                    if (file.isDirectory()) {
                                        File[] sub = file.listFiles();
                                        if (sub == null || sub.length == 0) {
                                            if (file.delete()) deletedFiles++;
                                        } else {
                                            String lower = file.getName().toLowerCase();
                                            if (lower.contains("voice") || lower.contains("audio") || lower.contains("sound")) {
                                                continue; // 保护
                                            }
                                            for (File sf : sub) {
                                                if (sf.isFile() && (sf.getName().endsWith(".apk") || sf.getName().endsWith(".zip") || sf.getName().endsWith(".tmp"))) {
                                                    freedBytes += sf.length();
                                                    if (sf.delete()) deletedFiles++;
                                                }
                                            }
                                        }
                                    } else if (file.isFile()) {
                                        freedBytes += file.length();
                                        if (file.delete()) deletedFiles++;
                                    }
                                } else if (mode == 3) {
                                    // 模式 3：仅清理散落普通文件 (保留全部文件夹)
                                    if (file.isFile()) {
                                        freedBytes += file.length();
                                        if (file.delete()) deletedFiles++;
                                    }
                                }
                            }
                        }

                        final int finalDeleted = deletedFiles;
                        final double freedMb = (double) freedBytes / (1024 * 1024);
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                Toast.makeText(context, String.format(Locale.CHINA, "清理完成！共清除 %d 项，释放 %.1f MB 存储空间", finalDeleted, freedMb), Toast.LENGTH_LONG).show();
                            }
                        });
                    } catch (Exception e) {
                        Log.e(TAG, "Failed to clean download directory: " + e.getMessage());
                    }
                }
            }).start();
        }

        // ==========================================================================
        // 应用清单（4 个方法，55 行）
        // 已装应用枚举与分类，供应用选择弹窗使用。
        // ==========================================================================

        @JavascriptInterface
        public boolean refreshInstalledApps() {
            AppCatalog.clearAppsCache();
            AppLogger.i("电源与系统", "手动清除已装应用缓存，触发全仓重新扫描");
            return true;
        }
        @JavascriptInterface
        public String getInstalledMusicAppsJson() {
            return safeCall("[]", () -> {
                return appsToJson(AppCatalog.getInstalledMusicApps(MainActivity.this));
            });
        }
        @JavascriptInterface
        public String getInstalledNaviAppsJson() {
            return safeCall("[]", () -> {
                return appsToJson(AppCatalog.getInstalledNaviApps(MainActivity.this));
            });
        }
        @JavascriptInterface
        public String getInstalledLaunchableApps() {
            JSONArray arr = new JSONArray();
            try {
                PackageManager pm = context.getPackageManager();
                Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
                mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
                List<ResolveInfo> activities = pm.queryIntentActivities(mainIntent, 0);
                Set<String> seenPkgs = new HashSet<>();
                if (activities != null) {
                    for (ResolveInfo ri : activities) {
                        if (ri.activityInfo == null || ri.activityInfo.packageName == null) continue;
                        String pkg = ri.activityInfo.packageName;
                        if (seenPkgs.contains(pkg)) continue;
                        seenPkgs.add(pkg);
                        // 2026-09-18 用户要求：方控「自定义打开应用」需能选择缤越COOL本体，
                        // 不再过滤自身包名（此前自排除导致「用户已安装」列表看不到自己）

                        JSONObject item = new JSONObject();
                        item.put("pkg", pkg);
                        String label = ri.loadLabel(pm) != null ? ri.loadLabel(pm).toString() : pkg;
                        item.put("name", label);
                        try {
                            PackageInfo pi = pm.getPackageInfo(pkg, 0);
                            item.put("version", pi.versionName != null ? pi.versionName : "");
                            boolean isSys = (pi.applicationInfo != null && (pi.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0);
                            item.put("isSystem", isSys);
                        } catch (Exception ignored) {
                            item.put("version", "");
                            item.put("isSystem", false);
                        }
                        arr.put(item);
                    }
                }
            } catch (Exception ignored) {}
            return arr.toString();
        }

        // ==========================================================================
        // 车身联动（6 个方法，109 行）
        // 车身自动化设置读写。
        // ==========================================================================

        @JavascriptInterface
        public String getVehicleAutomationSettings() {
            return safeCall("{}", () -> VehicleConfigHelper.getVehicleAutomationSettingsJson(MainActivity.this));
        }
        @JavascriptInterface
        public boolean setVehicleAutomationIntSetting(final String key, final int value) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        android.content.SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                        prefs.edit().putInt(key, value).apply();
                        VehicleAutomationService.syncState(MainActivity.this);
                        AppLogger.i("电源与系统", "更新数值设置: " + key + " -> " + value);
                    } catch (Exception e) {
                        AppLogger.e("电源与系统", "更新设置失败: " + e.getMessage());
                    }
                }
            });
            return true;
        }
        @JavascriptInterface
        public boolean setVehicleAutomationSetting(final String key, final boolean enabled) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        android.content.SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                        prefs.edit().remove(key).putBoolean(key, enabled).apply();
                        VehicleAutomationService.syncState(MainActivity.this);
                        if ("wheel_master_switch".equals(key)) {
                            new SteeringWheelKeyManager(MainActivity.this).refreshRuntimeCache();
                        }
                        AppLogger.i("电源与系统", "更新设置项: " + key + " -> " + enabled);
                    } catch (Exception e) {
                        AppLogger.e("电源与系统", "更新设置失败: " + e.getMessage());
                    }
                }
            });
            return true;
        }
        @JavascriptInterface
        public boolean setVehicleAutomationSetting(final String key, final String value) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        android.content.SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                        if ("true".equalsIgnoreCase(value) || "false".equalsIgnoreCase(value)) {
                            prefs.edit().remove(key).putBoolean(key, Boolean.parseBoolean(value)).apply();
                        } else {
                            prefs.edit().remove(key).putString(key, value).apply();
                        }
                        VehicleAutomationService.syncState(MainActivity.this);
                        AppLogger.i("电源与系统", "更新字符串设置项: " + key + " -> " + value);
                    } catch (Exception e) {
                        AppLogger.e("电源与系统", "更新字符串设置失败: " + e.getMessage());
                    }
                }
            });
            return true;
        }
        @JavascriptInterface
        public boolean setVehicleAutomationStringSetting(final String key, final String value) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        android.content.SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                        prefs.edit().putString(key, value).apply();
                        VehicleAutomationService.syncState(MainActivity.this);
                        AppLogger.i("电源与系统", "更新字符串设置项: " + key + " -> " + value);
                    } catch (Exception e) {
                        AppLogger.e("电源与系统", "更新字符串设置失败: " + e.getMessage());
                    }
                }
            });
            return true;
        }
        @JavascriptInterface
        public boolean setSetting(final String key, final String value) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        android.content.SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                        if ("true".equalsIgnoreCase(value) || "false".equalsIgnoreCase(value)) {
                            prefs.edit().putBoolean(key, Boolean.parseBoolean(value)).apply();
                        } else {
                            prefs.edit().putString(key, value).apply();
                        }
                        if ("autostart".equals(key)) {
                            setAutostartEnabled(Boolean.parseBoolean(value));
                        } else if ("floating_pill".equals(key)) {
                            toggleFloatingWindow(Boolean.parseBoolean(value));
                        } else if ("floating_mode".equals(key)) {
                            setFloatingDisplayMode(value);
                        } else if ("expert_rabbit".equals(key)) {
                            android.content.SharedPreferences expertPrefs = MainActivity.this.getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                            expertPrefs.edit().putBoolean("expert_rabbit_theme_enabled", Boolean.parseBoolean(value)).apply();
                            pushDeviceInfoToWeb();
                        } else if ("adb_master_switch".equals(key) || PrivilegedExec.KEY_ADB_MASTER_SWITCH.equals(key)) {
                            setAdbMasterSwitchEnabled(Boolean.parseBoolean(value));
                        }
                    } catch (Exception ignored) {}
                }
            });
            return true;
        }

        // ==========================================================================
        // 方控与学习（10 个方法，195 行）
        // 方控按键绑定、手势动作、按键捕获、底盘与方控信号学习。
        // ==========================================================================

        @JavascriptInterface
        public boolean startKeyEventCapture() {
            if (!PrivilegedExec.isAdbMasterSwitchEnabled(context)) {
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        showToast("ADB 总开关已关闭，该功能无法使用");
                    }
                });
                return false;
            }
            try {
                stopKeyEventCapture();
                keyEventCaptureSession = AdbClient.executeStream(context, "getevent -l", new AdbClient.AdbStreamCallback() {
                    @Override
                    public void onLine(final String line) {
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                if (webView != null) {
                                    webView.evaluateJavascript("if(window.onKeyEventCaptured) window.onKeyEventCaptured(" + JSONObject.quote(line) + ");", null);
                                }
                            }
                        });
                    }

                    @Override
                    public void onComplete(final boolean success, final String error) {
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                if (webView != null) {
                                    webView.evaluateJavascript("if(window.onKeyEventCaptureCompleted) window.onKeyEventCaptureCompleted(" + success + ", " + JSONObject.quote(error != null ? error : "") + ");", null);
                                }
                            }
                        });
                    }
                });
                return keyEventCaptureSession != null;
            } catch (Exception e) {
                Log.e("Geely2022", "startKeyEventCapture error: " + e.getMessage(), e);
                return false;
            }
        }
        @JavascriptInterface
        public boolean stopKeyEventCapture() {
            try {
                if (keyEventCaptureSession != null) {
                    keyEventCaptureSession.stop();
                    keyEventCaptureSession = null;
                }
                return true;
            } catch (Exception e) {
                Log.e("Geely2022", "stopKeyEventCapture error: " + e.getMessage(), e);
                return false;
            }
        }
        @JavascriptInterface
        public boolean setWheelControlStringSetting(final String key, final String value) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        android.content.SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                        prefs.edit().putString(key, value).apply();
                        VehicleAutomationService.syncState(MainActivity.this);
                        AppLogger.i("方控按键", "更新字符设置: " + key + " -> " + value);
                    } catch (Exception e) {
                        AppLogger.e("方控按键", "更新失败: " + e.getMessage());
                    }
                }
            });
            return true;
        }
        @JavascriptInterface
        public boolean setWheelGestureAction(final String key, final String gesture, final String action) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        android.content.SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                        String prefKey = "wheel_action_" + key + "_" + gesture;
                        prefs.edit().putString(prefKey, action).apply();
                        if ("single".equals(gesture)) {
                            prefs.edit().putString("wheel_action_" + key, action).apply();
                        }
                        VehicleAutomationService.syncState(MainActivity.this);
                        AppLogger.i("方控按键", "设置按键手势: " + key + " [" + gesture + "] -> " + action);
                        pushDeviceInfoToWeb();
                    } catch (Exception e) {
                        AppLogger.e("方控按键", "设置手势失败: " + e.getMessage());
                    }
                }
            });
            return true;
        }
        @JavascriptInterface
        public boolean startWheelKeyLearning() {
            try {
                // 1. 先武装服务端 logcat 通道的录制回调（缤越 COOL 已实证该通道稳定可用）
                boolean svcOk = SteeringWheelKeyManager.startKeyLearning(keyCode -> {
                    notifyWheelKeyLearned(keyCode);
                    return;
                });
                if (!svcOk) {
                    // 方控后台服务未运行时拒绝学习，避免车主白按
                    return false;
                }

                // 2. HW_KEY_INPUT 车规属性通道（米小江同款）：CarService 直推键码，
                //    免 logcat 子进程。注册失败自动静默回退纯 logcat 通道，不打扰用户。
                try {
                    AndroidCarClient carClient = AndroidCarClient.getInstance();
                    Object cpm = carClient.getCarPropertyManagerRef();
                    if (cpm != null) {
                        if (hwKeyInputChannel == null) {
                            hwKeyInputChannel = new HwKeyInputChannel();
                        }
                        if (hwKeyInputChannel.register(cpm, MainActivity.this)) {
                            hwKeyInputChannel.setListener((code, isDown) -> {
                                if (isDown) {
                                    // 只认物理按下沿；与 logcat 通道互斥由单回调捕获即清空机制保证
                                    SteeringWheelKeyManager.stopKeyLearning();
                                    hwKeyInputChannelLastCode = code;
                                    notifyWheelKeyLearned(code);
                                }
                            }, true);
                            AppLogger.i("方控按键", "HW_KEY_INPUT 车规属性通道注册成功");
                        } else {
                            AppLogger.i("方控按键", "HW_KEY_INPUT 通道不可用，回退纯 logcat 抓取");
                        }
                    }
                } catch (Throwable t) {
                    AppLogger.w("方控按键", "HW_KEY_INPUT 注册异常(不影响学习): " + t.getMessage());
                }
                return true;
            } catch (Throwable t) {
                AppLogger.e("方控按键", "开启学习失败: " + t.getMessage());
                return false;
            }
        }
        @JavascriptInterface
        public boolean stopWheelKeyLearning() {
            try {
                SteeringWheelKeyManager.stopKeyLearning();
                releaseHwKeyInputChannel();
            } catch (Throwable ignored) {}
            return true;
        }
        @JavascriptInterface
        public boolean startFrameLearning() {
            try {
                FrameLearningRecorder.setActive(true);
                AppLogger.diag("方控按键", "车主打开了报文学习界面");
                // 立刻推一次全量快照，让界面不用等下一次变化就有内容
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            if (webView != null) {
                                String js = "if(window.onFrameLearningUpdate) window.onFrameLearningUpdate("
                                        + FrameLearningRecorder.snapshot().toString() + ");";
                                webView.evaluateJavascript(js, null);
                            }
                        } catch (Throwable ignored) {}
                    }
                });
                return true;
            } catch (Throwable e) {
                return false;
            }
        }
        @JavascriptInterface
        public boolean stopFrameLearning() {
            try {
                FrameLearningRecorder.setActive(false);
                return true;
            } catch (Throwable e) {
                return false;
            }
        }
        @JavascriptInterface
        public String getFrameLearningSnapshot() {
            try {
                return FrameLearningRecorder.snapshot().toString();
            } catch (Throwable e) {
                return "{}";
            }
        }
        @JavascriptInterface
        public void clearFrameLearning() {
            try {
                FrameLearningRecorder.clear();
            } catch (Throwable ignored) {}
        }

        // ==========================================================================
        // 导航启动（4 个方法，44 行）
        // 启动导航与上次导航记忆。
        // ==========================================================================

        @JavascriptInterface
        public String getStartupNav() {
            try {
                android.content.SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                return prefs.getString("geely_startup_nav", "link");
            } catch (Exception e) {
                return "link";
            }
        }
        @JavascriptInterface
        public void setStartupNav(final String nav) {
            if (nav == null || nav.trim().isEmpty()) return;
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        android.content.SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                        prefs.edit().putString("geely_startup_nav", nav.trim()).apply();
                    } catch (Exception ignored) {}
                }
            });
        }
        @JavascriptInterface
        public String getLastActiveNav() {
            try {
                android.content.SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                return prefs.getString("geely_last_active_nav", "link");
            } catch (Exception e) {
                return "link";
            }
        }
        @JavascriptInterface
        public void setLastActiveNav(final String nav) {
            if (nav == null || nav.trim().isEmpty()) return;
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        android.content.SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                        prefs.edit().putString("geely_last_active_nav", nav.trim()).apply();
                    } catch (Exception ignored) {}
                }
            });
        }

        private final Context context;
        // HW_KEY_INPUT 学习通道（仅按键学习录制期间存在，学习结束立即注销）
        private HwKeyInputChannel hwKeyInputChannel;
        // 仅供日志排查用的最近捕获键码
        private volatile int hwKeyInputChannelLastCode = 0;
        public ToolboxBridge(Context context) {
            this.context = context;
        }
        // ============================================================================
        // safeCall / safeRun — @JavascriptInterface 方法统一安全包装。
        // 收敛全类几十处雷同的样板 try/catch：String 型方法失败时回退字面量并记日志；
        // void 型方法静默吞异常（保持既有「尽力而为、不打扰」语义）。
        // 仅包裹整方法体的单一 try/catch 场景；带自定义 catch 逻辑的方法保持原样。
        // ============================================================================
        private interface BridgeAction { String run() throws Exception; }
        private interface BridgeTask { void run() throws Exception; }
        private String safeCall(String fallback, BridgeAction action) {
            try {
                return action.run();
            } catch (Exception e) {
                Log.w(TAG, "ToolboxBridge 调用失败，返回兜底: " + fallback, e);
                return fallback;
            }
        }
        private void safeRun(BridgeTask task) {
            try {
                task.run();
            } catch (Exception ignored) {}
        }
        // 【2026-12-07 已删除】saveTerminalLog
        //   前端与 Java 内部均无人调用的死接口，且硬编码 /sdcard/Download 路径、
        //   无存储权限时静默失败。日志导出已由 dumpFullSystemLogcat 承担。
        // 【2026-12-07 已删除】setVehicleTrim
        //   前端与 Java 内部均无人调用的死接口（车型配置已由 VehicleConfigHelper 统一负责）。
        // ==================== 闲置自动屏保（主页面闲置 N 秒后自动进入原厂屏保） ====================
        private void checkUpdateInternal(final boolean silent) {
            checkUpdateInternal(silent, false, false);
        }
        private void checkUpdateInternal(final boolean silent, final boolean isBetaChannel) {
            checkUpdateInternal(silent, isBetaChannel, false);
        }
        private void checkUpdateInternal(final boolean silent, final boolean isBetaChannel, final boolean forceShow) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        String endpoint = isBetaChannel
                                ? "https://dl.onepve.com/BinyueCool2022/version-beta.json?t=" + System.currentTimeMillis()
                                : "https://dl.onepve.com/BinyueCool2022/version.json?t=" + System.currentTimeMillis();
                        java.net.URL url = new java.net.URL(endpoint);
                        java.net.HttpURLConnection conn = (java.net.HttpURLConnection) url.openConnection();
                        conn.setConnectTimeout(6000);
                        conn.setReadTimeout(6000);
                        conn.setRequestProperty("User-Agent", RuntimeEnv.getAppUserAgent());
                        if (conn.getResponseCode() == 200) {
                            java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.InputStreamReader(conn.getInputStream()));
                            StringBuilder sb = new StringBuilder();
                            String line;
                            while ((line = reader.readLine()) != null) sb.append(line);
                            reader.close();
                            final JSONObject json = new JSONObject(sb.toString());
                            json.put("is_beta", isBetaChannel);
                            final String remoteVer = json.optString("version", "1.0.0");
                            final int remoteCode = json.optInt("version_code", 7000);
                            int currentCode = 7000;
                            try {
                                currentCode = getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
                            } catch (Exception ignored) {}
                            final boolean hasNew = remoteCode > currentCode;
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (hasNew || forceShow) {
                                        // 唤起车载精致 H5 更新弹窗 (强制模式下即使同版本也弹窗供重新下载)
                                        String script = "if(window.showToolboxUpdateModal){window.showToolboxUpdateModal(" + json.toString() + ");}";
                                        webView.evaluateJavascript(script, null);
                                    } else if (!silent) {
                                        String channelName = isBetaChannel ? "测试通道" : "正式通道";
                                        showToast(channelName + "当前已是最新版本 v" + remoteVer + " (๑•̀ㅂ•́)و");
                                    }
                                }
                            });
                        } else if (!silent) {
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    showToast("无法连接更新服务器，请检查车机网络");
                                }
                            });
                        }
                    } catch (Exception e) {
                        if (!silent) {
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    showToast("检查更新失败: " + e.getMessage());
                                }
                            });
                        }
                    }
                }
            }).start();
        }
        private long getDirSizeBytes(File dir) {
            long size = 0;
            File[] files = dir.listFiles();
            if (files != null) {
                for (File f : files) {
                    if (f.isFile()) size += f.length();
                    else if (f.isDirectory()) size += getDirSizeBytes(f);
                }
            }
            return size;
        }
        private boolean deleteRecursiveInternal(File fileOrDirectory) {
            if (fileOrDirectory.isDirectory()) {
                File[] children = fileOrDirectory.listFiles();
                if (children != null) {
                    for (File child : children) {
                        deleteRecursiveInternal(child);
                    }
                }
            }
            return fileOrDirectory.delete();
        }
        // ============ 原厂系统设置页启动（蓝牙 / Wi-Fi） ============
        // 车主实测缺陷：「点一下要等好久才出现窗口，而且冒出来还是两个，还得自己挑一个」。
        //   ① 卡顿根因：此前走 AdbClient.execute("am start -a ...")。纯 Java ADB 客户端要先
        //      建 TCP 连接、跑 RSA 握手、再等 shell 命令执行完毕才返回，整段全压在 WebView 的
        //      JS 线程上，点击后界面直接冻结数秒（车机上更明显）。
        //   ② 两个窗口根因：action 不带 component。车机上多个 Activity 都声明了同一 action，
        //      系统于是弹出「选择应用」让车主自己挑，等于点一次要确认两回。
        // 修法：改为 UI 线程直接 startActivity（立刻返回，绝不阻塞 JS 线程），并先用
        //       PackageManager 把候选收敛为唯一的原厂设置组件显式指定；重复点击靠
        //       SINGLE_TOP + 防抖复用同一窗口，杜绝叠出第二个。
        private static final long SETTINGS_LAUNCH_DEBOUNCE_MS = 900L;
        private long settingsLaunchLastAt = 0L;
        private String settingsLaunchLastAction = "";
        private void openSystemSettingsPage(final String action) {
            final long now = System.currentTimeMillis();
            if (action.equals(settingsLaunchLastAction)
                    && (now - settingsLaunchLastAt) < SETTINGS_LAUNCH_DEBOUNCE_MS) {
                return; // 连点防抖：同一入口 900ms 内只认一次
            }
            settingsLaunchLastAction = action;
            settingsLaunchLastAt = now;
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        Intent intent = new Intent(action);
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                | Intent.FLAG_ACTIVITY_SINGLE_TOP
                                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                        ResolveInfo pick = resolvePreferredSettingsHandler(intent);
                        if (pick != null && pick.activityInfo != null) {
                            intent.setComponent(new ComponentName(
                                    pick.activityInfo.packageName, pick.activityInfo.name));
                        }
                        MainActivity.this.startActivity(intent);
                    } catch (Exception e) {
                        AppLogger.w("电源与系统", "直接拉起设置页失败，转 ADB 兜底: " + e.getMessage());
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                AdbClient.execute(MainActivity.this, "am start -a " + action);
                            }
                        }, "settings-adb-fallback").start();
                    }
                }
            });
        }
        /** 把「打开系统设置」的候选 Activity 收敛为唯一一个原厂设置组件。
         *  不收敛时，多个应用都声明同一 action，系统会弹「选择应用」让车主自己挑。 */
        private ResolveInfo resolvePreferredSettingsHandler(Intent intent) {
            try {
                List<ResolveInfo> list = getPackageManager().queryIntentActivities(intent, 0);
                if (list == null || list.isEmpty()) return null;
                if (list.size() == 1) return list.get(0);
                String[] preferPackages = {"com.android.settings", "com.ecarx.settings", "com.ecarx.xctsettings"};
                for (String pkg : preferPackages) {
                    for (ResolveInfo ri : list) {
                        if (ri.activityInfo != null && pkg.equals(ri.activityInfo.packageName)) return ri;
                    }
                }
                String self = getPackageName();
                for (ResolveInfo ri : list) {
                    if (ri.activityInfo != null && !self.equals(ri.activityInfo.packageName)) return ri;
                }
                return list.get(0);
            } catch (Exception e) {
                return null;
            }
        }
        private AdbClient.AdbStreamSession keyEventCaptureSession = null;
                // 【2026-12-07 已删除】openWidgetEdit
        //   前端与 Java 内部均无人调用的死接口，且内部仍带 executeShell 裸跑兜底
        //   （会在 ADB 总开关关闭时绕过门禁）。手机端「编辑桌面卡片」走的是
        //   edit_desktop_widget 分支，那个已加总开关检查并删掉了裸跑兜底。
        /** DetailedAppInfo 列表 → JSON 数组（供各 getInstalled*AppsJson 共用，消除样板克隆） */
        private static String appsToJson(List<AppCatalog.DetailedAppInfo> apps) {
            try {
                org.json.JSONArray arr = new org.json.JSONArray();
                for (AppCatalog.DetailedAppInfo a : apps) {
                    org.json.JSONObject o = new org.json.JSONObject();
                    o.put("packageName", a.packageName);
                    o.put("appName", a.appName);
                    o.put("enabled", a.enabled);
                    o.put("isSystem", a.isSystemApp);
                    arr.put(o);
                }
                return arr.toString();
            } catch (Exception e) {
                return "[]";
            }
        }
        // 【2026-12-07 已删除】isPackageFrozen / getPackageDetailedState
        //   这两个 @JavascriptInterface 前端与 Java 内部均无人调用（纯死接口），
        //   且与 isPackageInstalled 功能重叠。SystemUtils 侧实现保留，供内部使用。
        // ═══ 方控按键学习 (借鉴米小江 CarMedia 1.6.8 按键录制) ═══
        // JS 调 startWheelKeyLearning() 开启录制弹窗流程；原生双通道 (logcat 服务线程 + HW_KEY_INPUT
        // 车规属性回调) 同时待命，谁先捕获第一个物理按键谁消费。捕获后通过 window.onWheelKeyLearned
        // 回调 JS 展示识别结果，并写入 wheel_learned_key_code 配置供车型适配参考。
        // ═══ HAL / CAN 报文学习观察 (v1.8.32.13) ═══
        // 与方控学习的本质区别：方控是「按一下 → 得一个键码」的一次性捕获；
        // 报文学习是「边操作 → 边看数值」的持续观察，所以不设倒计时，也不自动结束，
        // 车主什么时候看够了自己关。
        //
        // 数据来源是车辆服务里解析 91 02 01 的那段代码，打开开关后才会往这里推，
        // 关掉立刻停，不占 CPU、不吃内存。
        private void notifyWheelKeyLearned(final int keyCode) {
            // 学习结束第一时间释放 HW_KEY_INPUT 注册（RAII：录制态短生命周期，用毕即注销）
            releaseHwKeyInputChannel();
            // 记录学习到的键码，供前端展示与后续新车型适配参考
            try {
                getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE)
                        .edit().putInt("wheel_learned_key_code", keyCode).apply();
            } catch (Throwable ignored) {}
            AppLogger.i("方控按键", "已学习按键键码: " + keyCode);
            try {
                org.json.JSONObject obj = new org.json.JSONObject();
                obj.put("keyCode", keyCode);
                final String js = "if(window.onWheelKeyLearned) window.onWheelKeyLearned(" + obj.toString() + ");";
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            if (webView != null) {
                                webView.evaluateJavascript(js, null);
                            }
                        } catch (Throwable ignored) {}
                    }
                });
            } catch (Throwable ignored) {}
        }
        private void releaseHwKeyInputChannel() {
            try {
                if (hwKeyInputChannel != null) {
                    hwKeyInputChannel.unregister();
                    hwKeyInputChannel = null;
                }
            } catch (Throwable ignored) {}
        }
    }
    public static boolean isCarDevice(Context context) {
        return AppFilterUtils.isCarDevice(context);
    }
    public static boolean isNavigationApp(String pkg, String filename) {
        return AppFilterUtils.isNavigationApp(pkg, filename);
    }
    public static boolean isProtectedCriticalPackage(String pkg) {
        return AppFilterUtils.isProtectedCriticalPackage(pkg);
    }
    public static boolean isDangerousSystemPackage(String pkg) {
        return AppFilterUtils.isDangerousSystemPackage(pkg);
    }
}
