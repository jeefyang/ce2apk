package com.ce2apk.patcher.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

import com.ce2apk.patcher.VersionHistory;

/**
 * 在线更新：查询 GitHub 最新 Release 并直接下载 Release 里的 Patcher APK。
 *
 * - 仓库：jeefyang/ce2apk（public，无需 token；GitHub API 匿名限额 60 次/小时）
 * - 版本号比较复用 {@link VersionHistory#compareVersions(String, String)}
 */
public final class UpdateChecker {

    /** GitHub 最新 Release API。 */
    public static final String LATEST_RELEASE_API =
            "https://api.github.com/repos/jeefyang/ce2apk/releases/latest";

    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 20000;
    private static final int MAX_REDIRECTS = 5;

    private UpdateChecker() {}

    /** 一次检查的结果。 */
    public static final class ReleaseInfo {
        public final String version;      // 去掉前缀 v 的版本号，如 0.8.0
        public final String tagName;      // 如 v0.8.0
        public final String title;        // Release 标题
        public final String notes;        // Release 说明（body）
        public final String apkName;      // 资产文件名，如 CE2APK-Patcher-v0.8.0.apk
        public final String apkUrl;       // 资产的 browser_download_url
        public final long apkSize;
        public final String htmlUrl;      // Release 页面
        public final String publishedAt;
        public final boolean updateAvailable;

        ReleaseInfo(String version, String tagName, String title, String notes,
                    String apkName, String apkUrl, long apkSize, String htmlUrl,
                    String publishedAt, boolean updateAvailable) {
            this.version = version;
            this.tagName = tagName;
            this.title = title == null ? "" : title;
            this.notes = notes == null ? "" : notes;
            this.apkName = apkName == null ? "" : apkName;
            this.apkUrl = apkUrl == null ? "" : apkUrl;
            this.apkSize = apkSize;
            this.htmlUrl = htmlUrl == null ? "" : htmlUrl;
            this.publishedAt = publishedAt == null ? "" : publishedAt;
            this.updateAvailable = updateAvailable;
        }
    }

    /** 下载进度回调（-1 表示总大小未知）。 */
    public interface ProgressListener {
        void onProgress(long bytesRead, long totalBytes);
    }

    /**
     * 查询 GitHub 最新 Release，并与当前安装版本比较。
     *
     * @param currentVersion 当前安装包 versionName（如 0.7.0）
     * @throws IOException 网络/HTTP/JSON 解析失败（消息可直接显示给用户）
     */
    public static ReleaseInfo fetchLatest(String currentVersion) throws IOException {
        String body = httpGet(LATEST_RELEASE_API, currentVersion);
        try {
            JSONObject root = new JSONObject(body);
            String tagName = root.optString("tag_name", "");
            String version = stripLeadingV(tagName);
            if (version.isEmpty()) {
                throw new IOException("GitHub Release 缺少 tag_name");
            }
            String title = root.optString("name", "");
            String notes = root.optString("body", "");
            String htmlUrl = root.optString("html_url", "");
            String publishedAt = root.optString("published_at", "");

            String apkName = "";
            String apkUrl = "";
            long apkSize = 0L;
            JSONArray assets = root.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.optJSONObject(i);
                    if (a == null) continue;
                    String name = a.optString("name", "");
                    if (name.startsWith("CE2APK-Patcher") && name.endsWith(".apk")) {
                        apkName = name;
                        apkUrl = a.optString("browser_download_url", "");
                        apkSize = a.optLong("size", 0L);
                        break;
                    }
                }
            }

            boolean newer = isNewer(version, currentVersion);
            return new ReleaseInfo(version, tagName, title, notes, apkName, apkUrl, apkSize,
                    htmlUrl, publishedAt, newer);
        } catch (IOException e) {
            throw e;
        } catch (Throwable t) {
            throw new IOException("解析 GitHub Release 失败：" + t.getMessage(), t);
        }
    }

    /** GitHub 最新版本是否比当前版本新。 */
    public static boolean isNewer(String remoteVersion, String currentVersion) {
        if (remoteVersion == null || remoteVersion.trim().isEmpty()) {
            return false;
        }
        if (currentVersion == null || currentVersion.trim().isEmpty()) {
            return true;
        }
        return VersionHistory.compareVersions(remoteVersion, currentVersion) > 0;
    }

    /**
     * 把 Release 里的 Patcher APK 下载到 dest（先写 dest.part 再改名，失败不留半截文件）。
     */
    public static void downloadApk(ReleaseInfo info, File dest, ProgressListener listener) throws IOException {
        if (info == null || info.apkUrl.isEmpty()) {
            throw new IOException("该 Release 没有 Patcher APK 资产");
        }
        File parent = dest.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        File part = new File(dest.getAbsolutePath() + ".part");
        if (part.exists()) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
        }

        HttpURLConnection conn = openWithRedirects(info.apkUrl, "CE2APK-Patcher-Download", "application/octet-stream");
        try {
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException("下载失败：HTTP " + code);
            }
            long total = conn.getContentLengthLong();
            if (total <= 0) {
                total = info.apkSize;
            }
            long read = 0L;
            byte[] buf = new byte[16384];
            try (InputStream in = conn.getInputStream();
                 FileOutputStream out = new FileOutputStream(part)) {
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    read += n;
                    if (listener != null) {
                        listener.onProgress(read, total);
                    }
                }
                out.flush();
            }
            if (read <= 0) {
                throw new IOException("下载内容为空");
            }
            if (dest.exists()) {
                //noinspection ResultOfMethodCallIgnored
                dest.delete();
            }
            if (!part.renameTo(dest)) {
                throw new IOException("无法写入目标文件：" + dest.getAbsolutePath());
            }
        } finally {
            conn.disconnect();
            if (part.exists() && !dest.exists()) {
                //noinspection ResultOfMethodCallIgnored
                part.delete();
            }
        }
    }

    private static String httpGet(String urlStr, String currentVersion) throws IOException {
        HttpURLConnection conn = openWithRedirects(urlStr, "CE2APK-Patcher/" + currentVersion, "application/vnd.github+json");
        try {
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                String err = readErrorBody(conn);
                if (code == 403 || code == 429) {
                    throw new IOException("GitHub API 限流或拒绝访问（HTTP " + code + "）" + err);
                }
                if (code == 404) {
                    throw new IOException("仓库还没有 Release（HTTP 404）");
                }
                throw new IOException("GitHub API 返回 HTTP " + code + err);
            }
            return readAll(conn.getInputStream());
        } finally {
            conn.disconnect();
        }
    }

    private static HttpURLConnection openWithRedirects(String urlStr, String userAgent, String accept) throws IOException {
        String current = urlStr;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", userAgent);
            if (accept != null) {
                conn.setRequestProperty("Accept", accept);
            }
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307 || code == 308) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null || location.isEmpty()) {
                    throw new IOException("重定向缺少 Location（HTTP " + code + "）");
                }
                if (location.startsWith("/")) {
                    URL base = new URL(current);
                    location = base.getProtocol() + "://" + base.getHost() + location;
                }
                current = location;
                continue;
            }
            return conn;
        }
        throw new IOException("重定向次数过多");
    }

    private static String readAll(InputStream in) throws IOException {
        try (InputStream is = in) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String readErrorBody(HttpURLConnection conn) {
        try (InputStream es = conn.getErrorStream()) {
            if (es == null) return "";
            String s = readAll(es);
            if (s.length() > 200) s = s.substring(0, 200);
            s = s.replace('\n', ' ').trim();
            return s.isEmpty() ? "" : "：" + s;
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static String stripLeadingV(String tag) {
        if (tag == null) return "";
        String s = tag.trim();
        if (s.startsWith("v") || s.startsWith("V")) {
            s = s.substring(1);
        }
        return s.trim();
    }
}
