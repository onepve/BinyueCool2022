package app.onepve.geely2022.utils;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Environment;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import app.onepve.geely2022.utils.AppCatalog;
import app.onepve.geely2022.utils.PrivilegedExec;
import app.onepve.geely2022.utils.RuntimeEnv;
import app.onepve.geely2022.utils.SystemGuard;

public class ThemePatcher {

    private static final String DESCRIPTION_XML =
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<XUI-Theme>\n" +
            "    <title>兔子时钟</title>\n" +
            "    <providerName>吉利</providerName>\n" +
            "    <introduce>官方推荐</introduce>\n" +
            "    <price>0</price>\n" +
            "    <version>5</version>\n" +
            "    <uiVersion>1</uiVersion>\n" +
            "</XUI-Theme>";

    private static final String R2_PREVIEW_ZIP_URL = "https://dl.onepve.com/GeelyToolbox/preview1.zip";
    private static final String R2_PREVIEW_URL = "https://dl.onepve.com/GeelyToolbox/preview1.png";

    /** 单张预览图字节上限：实测 69KB，放到 2MB 足够；服务端返回超大文件一律判异常并放弃 */
    private static final long MAX_PREVIEW_BYTES = 2L * 1024 * 1024;
    /** description.xml 字节上限：正常只有几百字节，超出即判异常包 */
    private static final long MAX_DESCRIPTION_BYTES = 64L * 1024;
    /** PNG 文件头 8 字节签名 */
    private static final byte[] PNG_MAGIC = {
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };
    /** description.xml 必填字段：缺任何一个，车机主题中心都不认这个包 */
    private static final String[] REQUIRED_DESC_TAGS = {"title", "providerName", "version", "uiVersion"};
    /** 重启后状态查询兜底：宁可明说「没有待处理」，也不能给前端一个空对象让界面变成空白 */
    private static final String FALLBACK_POST_REBOOT_JSON = "{\"hasPendingReboot\":false}";
    /** 还原失败兜底：字段齐全，前端照常弹中文提示 */
    private static final String FALLBACK_RESTORE_FAIL_JSON =
            "{\"success\":false,\"freedBytes\":0,\"freedMb\":\"0.0\",\"lockRemoved\":false,\"message\":\"还原失败\"}";
    /** 静默清理失败兜底 */
    private static final String FALLBACK_SILENT_FAIL_JSON = "{\"success\":false}";
    /** 伪装状态查询兜底：字段齐全，界面不会因为读不到值而显示空白 */
    private static final String FALLBACK_DISGUISE_JSON =
            "{\"lockActive\":false,\"exists\":false,\"sizeBytes\":0,\"sizeStr\":\"0 MB\","
                    + "\"timeStr\":\"未伪装\",\"disguisedPkg\":\"官方原生屏保\"}";

    // 最小有效 1x1 占位 PNG (67 字节)，确保极端缺图时 zip 结构 100% 完备无异常
    private static final byte[] MINIMAL_PNG_BYTES = new byte[]{
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
            0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, (byte) 0xC4,
            (byte) 0x89, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x44, 0x41,
            0x54, 0x78, (byte) 0x9C, 0x63, 0x00, 0x01, 0x00, 0x00,
            0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, (byte) 0xB4, 0x00,
            0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, (byte) 0xAE,
            0x42, 0x60, (byte) 0x82
    };

    public static void prepareThemeAssetsAsync(final Context context) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    getOrExtractPreviewBytes(context);
                } catch (Exception e) {
                    // 预热失败不影响任何功能（打包时会重新取图），但必须留痕
                    AppLogger.w("屏保与主题", "启动预热预览图失败，不影响后续打包: " + e.getMessage());
                }
            }
        }).start();
    }

    /**
     * 带累计字节上限的拷贝：一旦超过上限立即停手，绝不让服务端返回的超大内容把车机存储写满。
     *
     * @return true=完整拷完且未超上限；false=已超上限（调用方必须丢弃已写出的文件）
     */
    private static boolean copyCapped(InputStream is, FileOutputStream fos, long capBytes) throws java.io.IOException {
        byte[] buf = new byte[64 * 1024];
        long total = 0;
        int r;
        while ((r = is.read(buf)) != -1) {
            total += r;
            if (total > capBytes) {
                return false;
            }
            fos.write(buf, 0, r);
        }
        return true;
    }

    /** 读文件头 8 字节比对 PNG 签名：长度够不代表内容是图，坏图打进主题包会让车机主题中心解析失败 */
    private static boolean hasPngMagic(File f) {
        if (f == null || !f.exists() || f.length() < PNG_MAGIC.length) {
            return false;
        }
        byte[] head = new byte[PNG_MAGIC.length];
        try (FileInputStream fis = new FileInputStream(f)) {
            int read = fis.read(head);
            if (read != head.length) return false;
        } catch (Exception e) {
            AppLogger.w("屏保与主题", "预览图魔数读取失败，按坏图处理: " + e.getMessage());
            return false;
        }
        for (int i = 0; i < PNG_MAGIC.length; i++) {
            if (head[i] != PNG_MAGIC[i]) return false;
        }
        return true;
    }

    public static byte[] getOrExtractPreviewBytes(Context context) {
        File pilotThemeDir = new File(Environment.getExternalStorageDirectory(), "BinyueCool2022/theme");
        if (!pilotThemeDir.exists()) {
            pilotThemeDir.mkdirs();
        }
        File cachedPreview = new File(pilotThemeDir, "preview1.png");

        // 改名前的旧缓存目录：只读回退，读到就顺手搬进新目录，之后不再看它
        if (!cachedPreview.exists()) {
            File legacyPreview = new File(new File(Environment.getExternalStorageDirectory(), "GeelyPilot/theme"), "preview1.png");
            if (legacyPreview.exists() && legacyPreview.length() > 0) {
                try {
                    java.io.FileInputStream lfis = new java.io.FileInputStream(legacyPreview);
                    java.io.FileOutputStream lfos = new java.io.FileOutputStream(cachedPreview);
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = lfis.read(buf)) > 0) {
                        lfos.write(buf, 0, n);
                    }
                    lfis.close();
                    lfos.close();
                } catch (Exception e) {
                    AppLogger.w("屏保与主题", "旧预览图缓存搬家失败，按无缓存处理: " + e.getMessage());
                }
            }
        }

        // 1. 优先读取持久缓存目录 /sdcard/BinyueCool2022/theme/preview1.png
        // 必须连魔数一起验：历史版本写进来的缓存可能是被截断的坏图，直接打包会让车机主题中心解析失败
        if (cachedPreview.exists() && cachedPreview.length() > 1024 && hasPngMagic(cachedPreview)) {
            try (FileInputStream fis = new FileInputStream(cachedPreview)) {
                byte[] data = new byte[(int) cachedPreview.length()];
                int read = fis.read(data);
                if (read == data.length) return data;
            } catch (Exception e) {
                AppLogger.w("屏保与主题", "本地缓存预览图读取失败，改走原厂包提取: " + e.getMessage());
            }
        }

        // 2. 从车机原厂出厂主题包 /sdcard/XUI/theme/clock.rabbit.xtz 中动态提取 (当其为原厂包而非伪装包时)
        File themeDir = new File(Environment.getExternalStorageDirectory(), "XUI/theme");
        File officialXtz = new File(themeDir, "clock.rabbit.xtz");
        if (officialXtz.exists() && officialXtz.length() > 1024 && officialXtz.length() < 10 * 1024 * 1024) {
            byte[] extracted = extractPreviewFromZip(officialXtz, cachedPreview);
            if (extracted != null) return extracted;
        }

        // 3. 检索系统原厂预置固件目录 (/system/etc/theme/ 或 /system/media/theme/ 等)
        String[] sysPaths = {
            "/system/etc/theme/clock.rabbit.xtz",
            "/system/media/theme/clock.rabbit.xtz",
            "/product/etc/theme/clock.rabbit.xtz",
            "/vendor/etc/theme/clock.rabbit.xtz"
        };
        for (String sp : sysPaths) {
            File sysFile = new File(sp);
            if (sysFile.exists() && sysFile.length() > 1024 && sysFile.length() < 10 * 1024 * 1024) {
                byte[] extracted = extractPreviewFromZip(sysFile, cachedPreview);
                if (extracted != null) return extracted;
            }
        }

        // 4. 从 Cloudflare R2 CDN 高速拉取 69KB 极限压缩包，并解压至本地持久缓存
        try {
            java.net.URL url = new java.net.URL(R2_PREVIEW_ZIP_URL);
            java.net.HttpURLConnection conn = (java.net.HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(6000);
            conn.setRequestProperty("User-Agent", RuntimeEnv.getAppUserAgent());
            long declaredZipLen = conn.getContentLengthLong();
            if (conn.getResponseCode() == 200 && (declaredZipLen <= 0 || declaredZipLen <= MAX_PREVIEW_BYTES)) {
                try (java.util.zip.ZipInputStream zis = new java.util.zip.ZipInputStream(conn.getInputStream())) {
                    java.util.zip.ZipEntry ze;
                    while ((ze = zis.getNextEntry()) != null) {
                        if (ze.getName().endsWith("preview1.png")) {
                            // 解压流必须限流：服务端塞一个超大条目就能把车机存储写满
                            try (FileOutputStream fos = new FileOutputStream(cachedPreview)) {
                                if (!copyCapped(zis, fos, MAX_PREVIEW_BYTES)) {
                                    AppLogger.action("屏保与主题", "R2 压缩包内预览图超上限，已丢弃", false, "上限 " + MAX_PREVIEW_BYTES + " 字节");
                                    cachedPreview.delete();
                                }
                            }
                            break;
                        }
                    }
                }
                // 写完必须验 PNG 魔数：长度够不代表内容是图，坏图打进主题包会让车机主题中心解析失败
                if (cachedPreview.exists() && cachedPreview.length() > 1024 && hasPngMagic(cachedPreview)) {
                    AppLogger.action("屏保与主题", "从 R2 云端高速拉取 69KB 压缩包并解压落盘", true, "解压后大小: " + cachedPreview.length() + " 字节");
                    try (FileInputStream fis = new FileInputStream(cachedPreview)) {
                        byte[] data = new byte[(int) cachedPreview.length()];
                        int read = fis.read(data);
                        if (read == data.length) return data;
                    } catch (Exception e) {
                        AppLogger.w("屏保与主题", "R2 压缩包预览图回读失败，改走备用链路: " + e.getMessage());
                    }
                }
            }
        } catch (Exception e) {
            AppLogger.action("屏保与主题", "R2 压缩包静默拉取跳过，尝试备用链路", false, e.getMessage());
        }

        // 备用：若压缩包链路异常，尝试拉取单图
        try {
            java.net.URL url = new java.net.URL(R2_PREVIEW_URL);
            java.net.HttpURLConnection conn = (java.net.HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(6000);
            conn.setRequestProperty("User-Agent", RuntimeEnv.getAppUserAgent());
            long declaredImgLen = conn.getContentLengthLong();
            if (conn.getResponseCode() == 200 && (declaredImgLen <= 0 || declaredImgLen <= MAX_PREVIEW_BYTES)) {
                boolean withinCap;
                try (InputStream is = conn.getInputStream();
                     FileOutputStream fos = new FileOutputStream(cachedPreview)) {
                    withinCap = copyCapped(is, fos, MAX_PREVIEW_BYTES);
                }
                if (!withinCap) {
                    AppLogger.action("屏保与主题", "R2 单图超上限，已丢弃", false, "上限 " + MAX_PREVIEW_BYTES + " 字节");
                    cachedPreview.delete();
                } else if (cachedPreview.exists() && cachedPreview.length() > 1024 && hasPngMagic(cachedPreview)) {
                    try (FileInputStream fis = new FileInputStream(cachedPreview)) {
                        byte[] data = new byte[(int) cachedPreview.length()];
                        int read = fis.read(data);
                        if (read == data.length) return data;
                    } catch (Exception e) {
                        AppLogger.w("屏保与主题", "R2 单图回读失败，改用兜底图: " + e.getMessage());
                    }
                }
            }
        } catch (Exception e) {
            AppLogger.w("屏保与主题", "R2 单图链路不可用，改用兜底图: " + e.getMessage());
        }

        // 5. 兜底最小有效 1x1 PNG，确保时钟包结构 100% 完备
        return MINIMAL_PNG_BYTES;
    }

    private static byte[] extractPreviewFromZip(File zipFile, File destFile) {
        try (java.util.zip.ZipFile zf = new java.util.zip.ZipFile(zipFile)) {
            ZipEntry entry = zf.getEntry("preview/preview1.png");
            if (entry != null) {
                boolean withinCap;
                try (InputStream is = zf.getInputStream(entry);
                     FileOutputStream fos = new FileOutputStream(destFile)) {
                    withinCap = copyCapped(is, fos, MAX_PREVIEW_BYTES);
                }
                if (!withinCap) {
                    AppLogger.action("屏保与主题", "主题包内预览图超上限，已丢弃", false, "来源: " + zipFile.getAbsolutePath());
                    destFile.delete();
                    return null;
                }
                if (destFile.exists() && destFile.length() > 0 && hasPngMagic(destFile)) {
                    AppLogger.action("屏保与主题", "成功从原车出厂主题提取 preview1.png 并持久化", true, "来源: " + zipFile.getAbsolutePath());
                    try (FileInputStream fis = new FileInputStream(destFile)) {
                        byte[] data = new byte[(int) destFile.length()];
                        int read = fis.read(data);
                        if (read == data.length) return data;
                    }
                }
            }
        } catch (Exception e) {
            // 多个候选来源逐个尝试，这里失败就换下一个来源，但必须留痕才能知道到底卡在哪一路
            AppLogger.w("屏保与主题", "从 " + zipFile.getAbsolutePath() + " 提取预览图失败: " + e.getMessage());
        }
        return null;
    }

    public static boolean packageToRabbitTheme(File sourceApk) {
        return packageToRabbitTheme(null, sourceApk);
    }

    public static boolean verifyRabbitThemeZip(File zipFile, long expectedApkSize) {
        if (zipFile == null || !zipFile.exists() || zipFile.length() < 1024) {
            return false;
        }
        try (ZipFile zf = new ZipFile(zipFile)) {
            ZipEntry descEntry = zf.getEntry("description.xml");
            if (descEntry == null || descEntry.getSize() == 0) {
                AppLogger.action("屏保与主题", "主题包校验未通过", false, "缺少 description.xml 或大小为0");
                return false;
            }
            // 只判存在远远不够：description.xml 缺字段时车机主题中心会直接拒绝这个包，
            // 而注入流程会先把原厂包删掉，车主看到的就是「主题中心里找不到兔子时钟」。
            if (!verifyDescriptionXml(zf, descEntry)) {
                return false;
            }
            ZipEntry apkEntry = zf.getEntry("xcscreensaver.apk");
            if (apkEntry == null) {
                AppLogger.action("屏保与主题", "主题包校验未通过", false, "缺少 xcscreensaver.apk");
                return false;
            }
            // 校验 APK 流与 CRC32，防止写入中断或截断导致车机解析死机
            // expectedApkSize<=0（调用方没传源 APK）时退回条目自身声明大小，绝不能整体跳过大小校验
            long wantSize = expectedApkSize > 0 ? expectedApkSize : apkEntry.getSize();
            try (InputStream is = zf.getInputStream(apkEntry)) {
                byte[] buf = new byte[16 * 1024];
                long totalRead = 0;
                int r;
                while ((r = is.read(buf)) != -1) {
                    totalRead += r;
                }
                if (totalRead <= 0) {
                    AppLogger.action("屏保与主题", "主题包校验未通过", false, "xcscreensaver.apk 读出来是空的");
                    return false;
                }
                if (wantSize > 0 && totalRead != wantSize) {
                    AppLogger.action("屏保与主题", "主题包校验未通过", false, "APK 流大小不匹配: 期望 " + wantSize + ", 实际 " + totalRead);
                    return false;
                }
            }
            return true;
        } catch (Exception e) {
            AppLogger.action("屏保与主题", "主题包完整性校验异常", false, e.getMessage());
            return false;
        }
    }

    /**
     * 解析 description.xml 正文，确认根节点与必填字段齐全。
     * 只判「文件存在且非空」等于没校验：字段缺失的包能通过校验，却会在车机主题中心里消失。
     */
    private static boolean verifyDescriptionXml(ZipFile zf, ZipEntry descEntry) {
        if (descEntry.getSize() > MAX_DESCRIPTION_BYTES) {
            AppLogger.action("屏保与主题", "主题包校验未通过", false, "description.xml 超上限: " + descEntry.getSize() + " 字节");
            return false;
        }
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        try (InputStream is = zf.getInputStream(descEntry)) {
            byte[] buf = new byte[4096];
            long total = 0;
            int r;
            while ((r = is.read(buf)) != -1) {
                total += r;
                if (total > MAX_DESCRIPTION_BYTES) {
                    AppLogger.action("屏保与主题", "主题包校验未通过", false, "description.xml 实际内容超上限");
                    return false;
                }
                bos.write(buf, 0, r);
            }
        } catch (Exception e) {
            AppLogger.action("屏保与主题", "主题包校验未通过", false, "description.xml 读取异常: " + e.getMessage());
            return false;
        }
        String xml = new String(bos.toByteArray(), StandardCharsets.UTF_8);
        if (!xml.contains("<XUI-Theme>")) {
            AppLogger.action("屏保与主题", "主题包校验未通过", false, "description.xml 缺少 XUI-Theme 根节点");
            return false;
        }
        for (String tag : REQUIRED_DESC_TAGS) {
            String open = "<" + tag + ">";
            String close = "</" + tag + ">";
            int start = xml.indexOf(open);
            int end = xml.indexOf(close);
            if (start < 0 || end < start + open.length()) {
                AppLogger.action("屏保与主题", "主题包校验未通过", false, "description.xml 缺少必填字段 " + tag);
                return false;
            }
        }
        return true;
    }

    public static File buildRabbitThemeToTemp(Context context, File sourceApk) {
        if (sourceApk == null || !sourceApk.exists()) {
            return null;
        }

        File themeDir = new File(Environment.getExternalStorageDirectory(), "XUI/theme");
        if (!themeDir.exists()) {
            themeDir.mkdirs();
        }

        File tempXtz = new File(themeDir, "clock.rabbit.xtz.tmp");
        if (tempXtz.exists()) {
            tempXtz.delete();
        }

        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(tempXtz))) {
            // 1. description.xml
            ZipEntry descEntry = new ZipEntry("description.xml");
            zos.putNextEntry(descEntry);
            zos.write(DESCRIPTION_XML.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();

            // 2. preview/ directory and preview1.png
            ZipEntry previewDir = new ZipEntry("preview/");
            zos.putNextEntry(previewDir);
            zos.closeEntry();

            byte[] previewBytes = getOrExtractPreviewBytes(context);
            if (previewBytes != null && previewBytes.length > 0) {
                ZipEntry previewFileEntry = new ZipEntry("preview/preview1.png");
                zos.putNextEntry(previewFileEntry);
                zos.write(previewBytes);
                zos.closeEntry();
            }

            // 3. wallpaper directories
            ZipEntry wpDir1 = new ZipEntry("wallpaper/");
            zos.putNextEntry(wpDir1);
            zos.closeEntry();
            ZipEntry wpDir2 = new ZipEntry("wallpaper/csd/");
            zos.putNextEntry(wpDir2);
            zos.closeEntry();
            ZipEntry wpDir3 = new ZipEntry("wallpaper/psd/");
            zos.putNextEntry(wpDir3);
            zos.closeEntry();

            // 4. xcscreensaver.apk (the disguised target APK)
            ZipEntry apkEntry = new ZipEntry("xcscreensaver.apk");
            zos.putNextEntry(apkEntry);
            byte[] buf = new byte[64 * 1024];
            int read;
            try (FileInputStream fis = new FileInputStream(sourceApk)) {
                while ((read = fis.read(buf)) != -1) {
                    zos.write(buf, 0, read);
                }
            }
            zos.closeEntry();

            zos.finish();
        } catch (Exception e) {
            AppLogger.action("屏保与主题", "打包临时伪装包异常", false, "异常: " + e.getMessage());
            if (tempXtz.exists()) {
                tempXtz.delete();
            }
            return null;
        }

        // 核心校验：打包完成后立即深度核验 ZIP 结构与内置 APK 完整性，防损坏导致车机死机
        if (!verifyRabbitThemeZip(tempXtz, sourceApk.length())) {
            AppLogger.action("屏保与主题", "临时伪装包校验未通过，已清除", false, tempXtz.getAbsolutePath());
            if (tempXtz.exists()) {
                tempXtz.delete();
            }
            return null;
        }

        return tempXtz;
    }

    public static boolean commitStagedRabbitTheme(Context context, File sourceApk, File stagedFile) {
        if (stagedFile == null || !stagedFile.exists()) {
            return false;
        }

        // 提交前校验临时包完整性
        if (!verifyRabbitThemeZip(stagedFile, sourceApk != null ? sourceApk.length() : -1)) {
            AppLogger.action("屏保与主题", "提交前临时包校验失败", false, stagedFile.getAbsolutePath());
            if (stagedFile.exists()) {
                stagedFile.delete();
            }
            return false;
        }

        // 1. Ensure placeholder lock is applied first
        SystemGuard.applyPlaceholderLock();

        File themeDir = new File(Environment.getExternalStorageDirectory(), "XUI/theme");
        if (!themeDir.exists()) {
            themeDir.mkdirs();
        }

        File targetXtz = new File(themeDir, "clock.rabbit.xtz");
        try {
            // 旧包直接删除覆盖，不做备份留底：车机打开主题界面时会自己重写这个主题文件，
            // 注入失败只要提示车主重新打开一次主题界面即可恢复，无需我们留底回滚。
            if (targetXtz.exists() && !targetXtz.delete()) {
                AppLogger.action("屏保与主题", "注入伪装包", false, "旧主题包删除失败，放弃注入");
                return false;
            }
            boolean renamed = stagedFile.renameTo(targetXtz);

            // Re-assert placeholder lock
            SystemGuard.applyPlaceholderLock();

            // 替换后严格回读核验：目标文件必须物理存在且通过完整性校验
            boolean verified = renamed && targetXtz.exists() && verifyRabbitThemeZip(targetXtz, sourceApk != null ? sourceApk.length() : -1);
            if (!verified) {
                AppLogger.action("屏保与主题", "注入伪装包回读校验失败", false, "renamed=" + renamed + ", targetExists=" + targetXtz.exists());
                if (targetXtz.exists()) {
                    targetXtz.delete();
                }
                // 旧包已被覆盖且不做留底：车机打开主题界面会自己重写这个主题文件，
                // 车主重新打开一次主题界面即可恢复原厂兔子时钟，无需我们回滚。
                AppLogger.action("屏保与主题", "注入失败，请车主重新打开一次主题界面即可恢复原厂时钟", false, "");
                return false;
            }

            if (renamed && context != null && sourceApk != null) {
                try {
                    android.content.SharedPreferences prefs = context.getSharedPreferences("rabbit_theme_prefs", Context.MODE_PRIVATE);
                    prefs.edit()
                            .putLong("last_injected_time", System.currentTimeMillis())
                            .putString("last_injected_filename", sourceApk.getName())
                            .putString("last_injected_path", sourceApk.getAbsolutePath())
                            .putBoolean("pending_install_after_reboot", true)
                            .apply();
                } catch (Exception e) {
                    // 这条偏好是开机自愈链路的开关：写不进去，重启后伪装包与防覆写锁就没人清，
                    // 锁会一直残留必须手动处理。注入本身已成功，所以只告警不中止。
                    AppLogger.w("屏保与主题", "注入成功但重启自愈标记写入失败，重启后需手动清理伪装包与锁: " + e.getMessage());
                }
            }

            if (renamed) {
                AppLogger.action("屏保与主题", "注入伪装包", true, "文件: " + (sourceApk != null ? sourceApk.getName() : "target") + ", 大小: " + String.format(java.util.Locale.CHINA, "%.1f MB", targetXtz.length() / (1024.0 * 1024.0)));
            } else {
                AppLogger.action("屏保与主题", "注入伪装包", false, "临时文件重命名失败");
            }

            return renamed;
        } catch (Exception e) {
            AppLogger.action("屏保与主题", "注入伪装包", false, "异常: " + e.getMessage());
            if (stagedFile.exists()) {
                stagedFile.delete();
            }
            // 不做留底回滚：车主重新打开一次车机主题界面即可恢复原厂时钟
            return false;
        }
    }

    public static boolean packageToRabbitTheme(Context context, File sourceApk) {
        if (sourceApk == null || !sourceApk.exists()) {
            return false;
        }
        File staged = buildRabbitThemeToTemp(context, sourceApk);
        if (staged == null || !staged.exists()) {
            return false;
        }
        return commitStagedRabbitTheme(context, sourceApk, staged);
    }

    public static boolean openRabbitThemeSetting(Context context) {
        if (context == null) return false;

        // 1. 首选：直接启动吉利【主题】主界面（包含我的主题、我的壁纸、屏保时钟）
        try {
            Intent intent = new Intent(Intent.ACTION_MAIN);
            intent.setComponent(new ComponentName("com.ecarx.thememanager", "com.ecarx.thememanager.main.MainActivity"));
            intent.addCategory(Intent.CATEGORY_LAUNCHER);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            context.startActivity(intent);
            AppLogger.action("屏保与主题", "拉起原厂主题中心", true, "Component: com.ecarx.thememanager");
            return true;
        } catch (Exception e) {
            // 三级降级：本级失败就试下一级，但必须留痕，否则前端弹指引时无从判断是哪一级断了
            AppLogger.w("屏保与主题", "组件直拉主题中心失败，改走启动入口降级: " + e.getMessage());
        }

        // 2. 次选：通过 PackageManager 获取主题应用启动入口
        try {
            Intent launch = context.getPackageManager().getLaunchIntentForPackage("com.ecarx.thememanager");
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(launch);
                return true;
            }
            AppLogger.w("屏保与主题", "主题应用未提供启动入口，改走原厂动作降级");
        } catch (Exception e) {
            AppLogger.w("屏保与主题", "启动入口拉起主题中心失败，改走原厂动作降级: " + e.getMessage());
        }

        // 3. 备选：通过原厂 Action 调起主题
        try {
            Intent intent = new Intent("com.ecarx.intent.action.theme");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return true;
        } catch (Exception e) {
            AppLogger.w("屏保与主题", "原厂动作拉起主题中心失败，交由前端弹手动指引: " + e.getMessage());
        }

        // 4. 原生调起失败时直接返回 false，前端统一弹出友好指引弹窗由车主手动点选，不再通过 ADB 强拉
        return false;
    }

    public static JSONObject checkRabbitPostRebootStatus(Context context) {
        JSONObject obj = new JSONObject();
        if (context == null) return obj;
        try {
            android.content.SharedPreferences prefs = context.getSharedPreferences("rabbit_theme_prefs", Context.MODE_PRIVATE);
            boolean pending = prefs.getBoolean("pending_install_after_reboot", false);

            if (pending) {
                // 1. Auto-enable whitelist if not enabled
                boolean isWhitelistEnabled = SystemGuard.isApkVerifyWhitelistEnabled();
                boolean whitelistAutoEnabled = false;
                if (!isWhitelistEnabled) {
                    SystemGuard.enableApkVerifyWhitelist(context);
                    whitelistAutoEnabled = true;
                }

                // 2. Check if app store is frozen/disabled
                boolean appstoreDisabled = (AppCatalog.getAppDetailedState(context, "com.ecarx.appstore") == AppCatalog.APP_STATE_DISABLED);

                obj.put("hasPendingReboot", true);
                obj.put("disguiseCleaned", true);
                obj.put("whitelistAutoEnabled", whitelistAutoEnabled);
                obj.put("appstoreDisabled", appstoreDisabled);
                obj.put("filename", prefs.getString("last_injected_filename", "高德地图.apk"));
                obj.put("injectedTime", prefs.getLong("last_injected_time", 0));
                return obj;
            } else {
                obj.put("hasPendingReboot", false);
            }
        } catch (Exception e) {
            AppLogger.w("屏保与主题", "重启后状态查询异常，返回兜底状态: " + e.getMessage());
            return parseFallback(FALLBACK_POST_REBOOT_JSON, obj);
        }
        return obj;
    }

    /**
     * 结果组装兜底：正常路径直接返回传入对象；
     * 只有连兜底字段都写不进去时才用固定 JSON 字符串解析，保证前端永远拿到字段齐全的对象而不是空对象。
     */
    private static JSONObject parseFallback(String fallbackJson, JSONObject obj) {
        try {
            return new JSONObject(fallbackJson);
        } catch (Exception e) {
            AppLogger.w("屏保与主题", "兜底结果解析异常，只能返回原始对象: " + e.getMessage());
            return obj;
        }
    }

    public static JSONObject restoreOfficialRabbitTheme(Context context) {
        JSONObject res = new JSONObject();
        long freedBytes = 0;
        try {
            File themeDir = new File(Environment.getExternalStorageDirectory(), "XUI/theme");
            File targetXtz = new File(themeDir, "clock.rabbit.xtz");
            if (targetXtz.exists()) {
                freedBytes += targetXtz.length();
                targetXtz.delete();
            }
            if (themeDir.exists() && themeDir.isDirectory()) {
                File[] files = themeDir.listFiles();
                if (files != null) {
                    for (File f : files) {
                        String name = f.getName();
                        if (name.startsWith("clock.rabbit.") && (name.endsWith(".tmp") || name.endsWith(".bak"))) {
                            freedBytes += f.length();
                            f.delete();
                        }
                    }
                }
            }
            PrivilegedExec.executeShell("rm -f '/sdcard/XUI/theme/clock.rabbit.xtz'");
            boolean lockRemoved = SystemGuard.removePlaceholderLock();

            if (context != null) {
                android.content.SharedPreferences prefs = context.getSharedPreferences("rabbit_theme_prefs", Context.MODE_PRIVATE);
                prefs.edit()
                        .putBoolean("pending_install_after_reboot", false)
                        .remove("last_injected_time")
                        .remove("last_injected_filename")
                        .remove("last_injected_path")
                        .apply();
            }

            res.put("success", true);
            res.put("freedBytes", freedBytes);
            res.put("freedMb", String.format(java.util.Locale.CHINA, "%.1f", freedBytes / (1024.0 * 1024.0)));
            res.put("lockRemoved", lockRemoved);
            res.put("message", "已清除伪装包与防覆写锁，恢复官方原版时钟，释放 " + String.format(java.util.Locale.CHINA, "%.1f MB", freedBytes / (1024.0 * 1024.0)));
            AppLogger.action("屏保与主题", "还原官方原版时钟", true, "释放: " + String.format(java.util.Locale.CHINA, "%.1f MB", freedBytes / (1024.0 * 1024.0)) + ", 锁已解除: " + lockRemoved);
        } catch (Exception e) {
            AppLogger.action("屏保与主题", "还原官方原版时钟", false, "异常: " + e.getMessage());
            try {
                res.put("success", false);
                res.put("freedBytes", 0);
                res.put("freedMb", "0.0");
                res.put("lockRemoved", false);
                res.put("message", "还原失败: " + e.getMessage());
                return res;
            } catch (Exception ex) {
                // 连失败结果都组装不出来时退回固定兜底字符串，绝不给前端一个空对象
                AppLogger.w("屏保与主题", "还原失败结果组装异常，改用兜底字符串: " + ex.getMessage());
                return parseFallback(FALLBACK_RESTORE_FAIL_JSON, res);
            }
        }
        return res;
    }

    public static JSONObject restoreDisguiseAndLockSilently(Context context) {
        JSONObject res = new JSONObject();
        long freedBytes = 0;
        try {
            File themeDir = new File(Environment.getExternalStorageDirectory(), "XUI/theme");
            File targetXtz = new File(themeDir, "clock.rabbit.xtz");
            if (targetXtz.exists()) {
                freedBytes += targetXtz.length();
                targetXtz.delete();
            }
            if (themeDir.exists() && themeDir.isDirectory()) {
                File[] files = themeDir.listFiles();
                if (files != null) {
                    for (File f : files) {
                        String name = f.getName();
                        if (name.startsWith("clock.rabbit.") && (name.endsWith(".tmp") || name.endsWith(".bak"))) {
                            freedBytes += f.length();
                            f.delete();
                        }
                    }
                }
            }
            PrivilegedExec.executeShell("rm -f '/sdcard/XUI/theme/clock.rabbit.xtz'");
            boolean lockRemoved = SystemGuard.removePlaceholderLock();

            res.put("success", true);
            res.put("freedBytes", freedBytes);
            res.put("lockRemoved", lockRemoved);
            if (freedBytes > 0 || lockRemoved) {
                AppLogger.action("电源与系统", "静默清除伪装与锁文件", true, "释放空间: " + String.format(java.util.Locale.CHINA, "%.1f MB", freedBytes / (1024.0 * 1024.0)) + ", 锁已解除: " + lockRemoved);
            }
        } catch (Exception e) {
            // 开机自愈静默执行，但不能真的静默：这里失败意味着伪装包与防覆写锁没人清，锁会一直残留
            AppLogger.w("电源与系统", "静默清除伪装与锁文件异常: " + e.getMessage());
            try {
                res.put("success", false);
                res.put("freedBytes", 0);
                res.put("lockRemoved", false);
                return res;
            } catch (Exception ex) {
                AppLogger.w("电源与系统", "清理失败结果组装异常，改用兜底字符串: " + ex.getMessage());
                return parseFallback(FALLBACK_SILENT_FAIL_JSON, res);
            }
        }
        return res;
    }

    public static JSONObject getRabbitDisguiseInfo(Context context) {
        JSONObject obj = new JSONObject();
        try {
            File themeDir = new File(Environment.getExternalStorageDirectory(), "XUI/theme");
            File targetXtz = new File(themeDir, "clock.rabbit.xtz");
            boolean lockActive = SystemGuard.isPlaceholderLockActive();
            obj.put("lockActive", lockActive);

            boolean hasDisguise = targetXtz.exists() && targetXtz.length() > 0;
            if (hasDisguise) {
                obj.put("exists", true);
                obj.put("sizeBytes", targetXtz.length());
                obj.put("sizeStr", String.format(java.util.Locale.CHINA, "%.1f MB", targetXtz.length() / (1024.0 * 1024.0)));
                long lastMod = targetXtz.lastModified();
                java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA);
                obj.put("timeStr", sdf.format(new java.util.Date(lastMod)));
                obj.put("disguisedPkg", "com.autonavi.amapauto");
            } else if (lockActive) {
                obj.put("exists", true);
                obj.put("sizeBytes", 0);
                obj.put("sizeStr", "0 MB (锁残留)");
                obj.put("timeStr", "防覆写锁存在");
                obj.put("disguisedPkg", "防覆写锁激活");
            } else {
                obj.put("exists", false);
                obj.put("sizeStr", "0 MB");
                obj.put("timeStr", "未伪装");
                obj.put("disguisedPkg", "官方原生屏保");
            }
        } catch (Exception e) {
            AppLogger.w("屏保与主题", "伪装状态查询异常，返回兜底状态: " + e.getMessage());
            try {
                obj.put("lockActive", false);
                obj.put("exists", false);
                obj.put("sizeBytes", 0);
                obj.put("sizeStr", "0 MB");
                obj.put("timeStr", "未伪装");
                obj.put("disguisedPkg", "官方原生屏保");
                return obj;
            } catch (Exception ex) {
                AppLogger.w("屏保与主题", "伪装状态兜底组装异常，改用兜底字符串: " + ex.getMessage());
                return parseFallback(FALLBACK_DISGUISE_JSON, obj);
            }
        }
        return obj;
    }
}
