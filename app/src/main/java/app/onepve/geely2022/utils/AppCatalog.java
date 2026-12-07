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
 * 已装应用枚举、分类与高频缓存。
 *
 * <p>由 SystemUtils 按职责拆分而来（2026-12-07）。本类只承载单一职责域，不保留跨域转发门面。
 */
public class AppCatalog {

    private static final String TAG = "AppCatalog";

    public static final int APP_STATE_NOT_INSTALLED = 0;

    public static final int APP_STATE_DISABLED = 1;

    public static final int APP_STATE_ENABLED = 2;

    /** 全量禁用包名集合缓存（仅由后台线程预热，热路径只读） */
    private static volatile java.util.Set<String> disabledPkgsCache = null;

    private static volatile long disabledPkgsCacheAt = 0L;

    private static final long DISABLED_PKGS_TTL_MS = 60_000L;

    private static volatile boolean disabledPkgsFetching = false;

    /** 后台预热「全量禁用包名」缓存；绝不阻塞任何调用线程 */
    public static void warmDisabledPackagesCache() {
        boolean stale = disabledPkgsCache == null
                || (System.currentTimeMillis() - disabledPkgsCacheAt) > DISABLED_PKGS_TTL_MS;
        if (!stale || disabledPkgsFetching) return;
        disabledPkgsFetching = true;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    java.util.Set<String> set = new java.util.HashSet<>();
                    String out = PrivilegedExec.executeShell("pm list packages -d");
                    if (out != null) {
                        for (String line : out.split("\n")) {
                            String s = line.trim();
                            if (s.startsWith("package:")) set.add(s.substring(8).trim());
                        }
                    }
                    disabledPkgsCache = set;
                    disabledPkgsCacheAt = System.currentTimeMillis();
                } catch (Throwable ignored) {
                } finally {
                    disabledPkgsFetching = false;
                }
            }
        }, "SysDisabledPkgsWarm");
        t.setDaemon(true);
        t.start();
    }

    /**
     * 单个应用的启用状态（性能铁律版：热路径 100% 零 shell）
     * 1. PackageManager 纯 API 秒判（用户停用 / 系统停用 / applicationInfo.enabled=false）
     * 2. 已缓存的全量禁用包名集合兜底（缓存缺失时只触发后台预热，本次直接返回，绝不阻塞）
     */
    public static int getAppDetailedState(Context ctx, String pkg) {
        if (ctx == null || pkg == null || pkg.isEmpty()) return APP_STATE_NOT_INSTALLED;
        try {
            PackageInfo pi;
            try {
                pi = ctx.getPackageManager().getPackageInfo(pkg, PackageManager.GET_UNINSTALLED_PACKAGES);
            } catch (PackageManager.NameNotFoundException e) {
                return APP_STATE_NOT_INSTALLED;
            }
            if (pi == null) return APP_STATE_NOT_INSTALLED;

            int setting = ctx.getPackageManager().getApplicationEnabledSetting(pkg);
            if (setting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                    || setting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
                    || setting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED) {
                return APP_STATE_DISABLED;
            }
            if (pi.applicationInfo != null && !pi.applicationInfo.enabled) return APP_STATE_DISABLED;

            java.util.Set<String> cached = disabledPkgsCache;
            if (cached != null && cached.contains(pkg)) return APP_STATE_DISABLED;

            warmDisabledPackagesCache();
            return APP_STATE_ENABLED;
        } catch (Throwable e) {
            return APP_STATE_NOT_INSTALLED;
        }
    }

    public static boolean isPackageInstalled(Context ctx, String pkg) {
        return getAppDetailedState(ctx, pkg) != APP_STATE_NOT_INSTALLED;
    }

    public static class DetailedAppInfo {
        public String packageName;
        public String appName;
        public boolean enabled;
        public boolean isSystemApp;

        public DetailedAppInfo(String packageName, String appName, boolean enabled, boolean isSystemApp) {
            this.packageName = packageName;
            this.appName = appName;
            this.enabled = enabled;
            this.isSystemApp = isSystemApp;
        }
    }

    /** 缓存：全部应用列表（30 秒 TTL） */
    private static volatile List<DetailedAppInfo> appsCache = null;

    private static volatile long appsCacheTime = 0;

    private static final long APPS_CACHE_TTL = 30_000L;

    /**
     * 快速版：一次 pm list packages -d 拿全部禁用列表，PackageManager 纯 API 判断状态
     * （不再逐包执行 shell，秒级返回）
     */
    public static List<DetailedAppInfo> getAllInstalledApps(Context context) {
        List<DetailedAppInfo> cached = appsCache;
        if (cached != null && System.currentTimeMillis() - appsCacheTime < APPS_CACHE_TTL) {
            return cached;
        }
        List<DetailedAppInfo> list = new ArrayList<>();
        if (context == null) return list;
        try {
            // 一次性获取所有禁用包名
            java.util.Set<String> disabledSet = new java.util.HashSet<>();
            String disabledOut = PrivilegedExec.executeShell("pm list packages -d");
            if (disabledOut != null && !disabledOut.trim().isEmpty()) {
                for (String line : disabledOut.split("\n")) {
                    String s = line.trim();
                    if (s.startsWith("package:")) {
                        disabledSet.add(s.substring("package:".length()).trim());
                    }
                }
            }

            PackageManager pm = context.getPackageManager();
            List<PackageInfo> installed = pm.getInstalledPackages(PackageManager.GET_UNINSTALLED_PACKAGES | PackageManager.GET_DISABLED_COMPONENTS);
            if (installed == null || installed.isEmpty()) {
                installed = pm.getInstalledPackages(0);
            }
            if (installed != null) {
                for (PackageInfo pi : installed) {
                    if (pi == null || pi.packageName == null) continue;
                    String pkg = pi.packageName;
                    String name = (pi.applicationInfo != null) ? pi.applicationInfo.loadLabel(pm).toString() : pkg;
                    boolean isSystem = (pi.applicationInfo != null && (pi.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0);
                    boolean enabled = isAppEnabled(pm, pkg, pi, disabledSet);
                    list.add(new DetailedAppInfo(pkg, name, enabled, isSystem));
                }
            }
            // 排序：系统应用优先？不排序，保持 PM 返回顺序（快）
            appsCache = list;
            appsCacheTime = System.currentTimeMillis();
        } catch (Exception ignored) {
        }
        return list;
    }

    /** 纯 API 判断启用状态（不执行 shell） */
    private static boolean isAppEnabled(PackageManager pm, String pkg, PackageInfo pi, java.util.Set<String> disabledSet) {
        try {
            if (disabledSet.contains(pkg)) return false;
            int setting = pm.getApplicationEnabledSetting(pkg);
            if (setting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                    || setting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
                    || setting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED) {
                return false;
            }
            if (pi.applicationInfo != null && !pi.applicationInfo.enabled) return false;
            return true;
        } catch (Exception e) {
            return true;
        }
    }

    /** 清除应用列表缓存（冻结/解冻后调用） */
    private static List<DetailedAppInfo> musicAppsCache = null;

    private static long musicAppsCacheTime = 0L;

    private static List<DetailedAppInfo> naviAppsCache = null;

    private static long naviAppsCacheTime = 0L;

    private static final long MUSIC_APPS_CACHE_TTL = 60_000L;

    public static void clearAppsCache() {
        appsCache = null;
        appsCacheTime = 0;
        disabledPkgsCache = null;
        disabledPkgsCacheAt = 0L;
        musicAppsCache = null;
        musicAppsCacheTime = 0L;
        naviAppsCache = null;
        naviAppsCacheTime = 0L;
    }

    /** 动态探测整车已安装的音乐与音频软件 (严禁误判系统框架与非音频应用) */
    public static List<DetailedAppInfo> getInstalledMusicApps(Context context) {
        if (musicAppsCache != null && (System.currentTimeMillis() - musicAppsCacheTime < MUSIC_APPS_CACHE_TTL)) {
            return musicAppsCache;
        }
        List<DetailedAppInfo> musicApps = new ArrayList<>();
        List<DetailedAppInfo> all = getAllInstalledApps(context);
        PackageManager pm = context.getPackageManager();

        // 1. 动态探测系统车规媒体服务 (MediaBrowserService)
        Set<String> mediaBrowserPkgs = new HashSet<>();
        try {
            Intent browserIntent = new Intent("android.media.browse.MediaBrowserService");
            List<ResolveInfo> services = pm.queryIntentServices(browserIntent, 0);
            if (services != null) {
                for (ResolveInfo ri : services) {
                    if (ri.serviceInfo != null && ri.serviceInfo.packageName != null) {
                        mediaBrowserPkgs.add(ri.serviceInfo.packageName.toLowerCase(Locale.ROOT));
                    }
                }
            }
        } catch (Throwable ignored) {}

        // 2. 动态探测物理按键与方控切歌广播 (MEDIA_BUTTON)
        Set<String> mediaButtonPkgs = new HashSet<>();
        try {
            Intent buttonIntent = new Intent(Intent.ACTION_MEDIA_BUTTON);
            List<ResolveInfo> receivers = pm.queryBroadcastReceivers(buttonIntent, 0);
            if (receivers != null) {
                for (ResolveInfo ri : receivers) {
                    if (ri.activityInfo != null && ri.activityInfo.packageName != null) {
                        mediaButtonPkgs.add(ri.activityInfo.packageName.toLowerCase(Locale.ROOT));
                    }
                }
            }
        } catch (Throwable ignored) {}

        String[] knownMusicPkgs = {
            "com.luna.music.car", "com.luna.music", "com.qishi.music",
            "com.tencent.qqmusiccar", "com.tencent.qqmusic",
            "com.netease.cloudmusic.car", "com.netease.cloudmusiccar", "com.netease.cloudmusic",
            "cn.kuwo.kwmusiccar", "cn.kuwo.player",
            "com.kugou.androidCar", "com.kugou.android", "com.kugou.player",
            "cn.toside.music.mobile", "com.ecarx.carmedia",
            "com.ximalaya.ting.android", "com.ximalaya.ting.androidcar",
            "com.edog.car", "remix.myplayer", "com.sds.android.ttpod",
            "com.kugou.viper"
        };
        for (DetailedAppInfo app : all) {
            if (!app.enabled) continue;
            String pkgLower = app.packageName.toLowerCase(Locale.ROOT).trim();
            // 核心安全防线：严禁将 Android 核心系统框架、设置、桌面、输入法误判为多媒体
            if ("android".equals(pkgLower) || pkgLower.startsWith("com.android.") ||
                pkgLower.startsWith("com.google.") || pkgLower.contains("launcher") ||
                pkgLower.contains("settings") || pkgLower.contains("inputmethod") ||
                pkgLower.contains("keyboard") || pkgLower.contains("systemui")) {
                continue;
            }

            // 过滤系统标记的游戏应用 (Android 8.0+ CATEGORY_GAME)
            try {
                ApplicationInfo ai = pm.getApplicationInfo(app.packageName, 0);
                if (ai != null && ai.category == ApplicationInfo.CATEGORY_GAME) {
                    continue;
                }
            } catch (Throwable ignored) {}

            boolean matched = false;

            // 准入规则 1: 注册了车规级 MediaBrowserService
            if (mediaBrowserPkgs.contains(pkgLower)) {
                matched = true;
            }

            // 准入规则 2: 知名音乐应用白名单
            if (!matched) {
                for (String kp : knownMusicPkgs) {
                    if (pkgLower.equals(kp) || pkgLower.startsWith(kp + ".")) {
                        matched = true;
                        break;
                    }
                }
            }

            // 准入规则 3: 注册了 MEDIA_BUTTON 物理切歌广播且具有明确音频特征
            if (!matched && mediaButtonPkgs.contains(pkgLower)) {
                String nameLower = app.appName.toLowerCase(Locale.ROOT).trim();
                if (nameLower.contains("音乐") || nameLower.contains("电台") || nameLower.contains("听书") ||
                    nameLower.contains("伴听") || nameLower.contains("洛雪") || nameLower.contains("网易云") ||
                    nameLower.contains("qq音乐") || nameLower.contains("汽水音乐") || nameLower.contains("酷狗") ||
                    nameLower.contains("酷我") || nameLower.contains("喜马拉雅") || nameLower.contains("player") ||
                    nameLower.contains("audio") || nameLower.contains("music")) {
                    matched = true;
                }
            }

            if (matched) {
                musicApps.add(app);
            }
        }
        musicAppsCache = musicApps;
        musicAppsCacheTime = System.currentTimeMillis();
        return musicApps;
    }

    /** 动态探测整车已安装的地图与导航软件 */
    public static List<DetailedAppInfo> getInstalledNaviApps(Context context) {
        if (naviAppsCache != null && (System.currentTimeMillis() - naviAppsCacheTime < MUSIC_APPS_CACHE_TTL)) {
            return naviAppsCache;
        }
        List<DetailedAppInfo> naviApps = new ArrayList<>();
        List<DetailedAppInfo> all = getAllInstalledApps(context);
        String[] knownNaviPkgs = {
            "com.autonavi.amapauto", "com.baidu.BaiduMap.auto", "com.tencent.map.auto",
            "com.autonavi.minimap", "com.baidu.BaiduMap", "com.tencent.map",
            "com.careland", "com.sogou.map.android.automobile"
        };
        for (DetailedAppInfo app : all) {
            if (!app.enabled) continue;
            boolean matched = false;
            String pkgLower = app.packageName.toLowerCase(Locale.ROOT);
            String nameLower = app.appName.toLowerCase(Locale.ROOT);
            for (String kp : knownNaviPkgs) {
                if (pkgLower.contains(kp) || kp.contains(pkgLower)) {
                    matched = true;
                    break;
                }
            }
            if (!matched) {
                if (nameLower.contains("地图") || nameLower.contains("导航") ||
                    nameLower.contains("map") || nameLower.contains("navi") || nameLower.contains("高德") || nameLower.contains("百度")) {
                    matched = true;
                }
            }
            if (matched) {
                naviApps.add(app);
            }
        }
        naviAppsCache = naviApps;
        naviAppsCacheTime = System.currentTimeMillis();
        return naviApps;
    }
}
