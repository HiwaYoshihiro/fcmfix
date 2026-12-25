package com.kooritea.fcmfix;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.core.content.FileProvider;

import com.kooritea.fcmfix.util.UpdateLogic;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

final class UpdateChecker {
    private static final String TAG = "fcmfix-updater";
    private static final String RELEASES_API_URL = "https://api.github.com/repos/HiwaYoshihiro/fcmfix/releases/latest";
    private static final String RELEASES_PAGE_URL = "https://github.com/HiwaYoshihiro/fcmfix/releases/latest";
    private static final String UPDATE_CACHE_SUBDIR = "updates";
    private static final String UPDATE_APK_FILENAME = "fcmfix-update.apk";
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 30_000;
    private static final int MAX_REDIRECTS = 5;
    private static final int MAX_JSON_BYTES = 1024 * 1024;
    private static final long MAX_APK_BYTES = 50L * 1024L * 1024L;
    private static final int MAX_NOTES_CHARS = 500;

    private final Activity activity;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean inFlight = new AtomicBoolean(false);
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final AtomicLong requestSeq = new AtomicLong(0);
    private volatile boolean destroyed = false;

    private AlertDialog activeDialog;
    private File pendingInstallFile;

    UpdateChecker(Activity activity) {
        this.activity = activity;
    }

    void checkForUpdates() {
        if (destroyed || !inFlight.compareAndSet(false, true)) {
            return;
        }
        cancelled.set(false);
        long reqId = requestSeq.incrementAndGet();
        String currentVersion = getCurrentVersionName();
        showProgressDialog(
                reqId,
                activity.getString(R.string.update_checking_title),
                activity.getString(R.string.update_checking_message),
                true
        );

        executor.execute(() -> {
            try {
                ReleaseInfo release = fetchLatestRelease(currentVersion);
                if (isInactive(reqId)) {
                    finishIfCurrent(reqId);
                    return;
                }
                runOnUiIfCurrent(reqId, () -> {
                    dismissActiveDialog();
                    finishIfCurrent(reqId);
                    if (!UpdateLogic.isNewerVersion(currentVersion, release.tagName)) {
                        showUpToDateDialog(currentVersion);
                    } else {
                        showUpdateAvailableDialog(currentVersion, release);
                    }
                });
            } catch (UpdateException e) {
                if (isInactive(reqId)) {
                    finishIfCurrent(reqId);
                    return;
                }
                Log.w(TAG, "Update check failed: " + e.getMessage());
                runOnUiIfCurrent(reqId, () -> {
                    dismissActiveDialog();
                    finishIfCurrent(reqId);
                    showErrorDialog(e.getMessage(), RELEASES_PAGE_URL);
                });
            } catch (Throwable e) {
                if (isInactive(reqId)) {
                    finishIfCurrent(reqId);
                    return;
                }
                Log.w(TAG, "Update check error", e);
                runOnUiIfCurrent(reqId, () -> {
                    dismissActiveDialog();
                    finishIfCurrent(reqId);
                    showErrorDialog(
                            activity.getString(R.string.update_error_generic, safeMessage(e)),
                            RELEASES_PAGE_URL
                    );
                });
            }
        });
    }

    void onResume() {
        if (pendingInstallFile == null || destroyed) {
            return;
        }
        File file = pendingInstallFile;
        pendingInstallFile = null;
        if (file.isFile() && canRequestPackageInstalls()) {
            launchInstaller(file, RELEASES_PAGE_URL);
        }
    }

    void onDestroy() {
        destroyed = true;
        cancelled.set(true);
        requestSeq.incrementAndGet();
        inFlight.set(false);
        dismissActiveDialog();
        executor.shutdownNow();
    }

    private void startDownload(ReleaseInfo release) {
        if (destroyed || !inFlight.compareAndSet(false, true)) {
            return;
        }
        cancelled.set(false);
        long reqId = requestSeq.incrementAndGet();
        ProgressViews progressViews = showProgressDialog(
                reqId,
                activity.getString(R.string.update_downloading_title, release.tagName),
                "0 B",
                release.apkSizeBytes <= 0
        );

        executor.execute(() -> {
            File partFile = null;
            try {
                File updatesDir = new File(activity.getCacheDir(), UPDATE_CACHE_SUBDIR);
                if (!updatesDir.exists() && !updatesDir.mkdirs()) {
                    throw new IOException("Cannot create cache dir");
                }
                clearDirectory(updatesDir);
                partFile = new File(updatesDir, UPDATE_APK_FILENAME + ".part");
                File finalFile = new File(updatesDir, UPDATE_APK_FILENAME);

                DownloadResult result = downloadWithRedirects(reqId, release, partFile, progressViews);
                if (isInactive(reqId)) {
                    deleteQuietly(partFile);
                    finishIfCurrent(reqId);
                    return;
                }

                runOnUiIfCurrent(reqId, () -> {
                    if (progressViews != null) {
                        progressViews.progressBar.setIndeterminate(true);
                        progressViews.statusView.setText(R.string.update_verifying_message);
                    }
                });

                if (release.apkSha256Hex != null && !UpdateLogic.matchesSha256(release.apkSha256Hex, result.sha256Hex)) {
                    deleteQuietly(partFile);
                    throw new UpdateException(activity.getString(R.string.update_error_sha256));
                }

                if (finalFile.exists() && !finalFile.delete()) {
                    deleteQuietly(partFile);
                    throw new IOException("Cannot replace old update file");
                }
                if (!partFile.renameTo(finalFile)) {
                    deleteQuietly(partFile);
                    throw new IOException("Cannot finalize update file");
                }
                partFile = null;

                runOnUiIfCurrent(reqId, () -> {
                    dismissActiveDialog();
                    finishIfCurrent(reqId);
                    promptOrLaunchInstall(finalFile, release.htmlUrl);
                });
            } catch (UpdateException e) {
                deleteQuietly(partFile);
                if (isInactive(reqId)) {
                    finishIfCurrent(reqId);
                    return;
                }
                runOnUiIfCurrent(reqId, () -> {
                    dismissActiveDialog();
                    finishIfCurrent(reqId);
                    showErrorDialog(e.getMessage(), release.htmlUrl);
                });
            } catch (Throwable e) {
                deleteQuietly(partFile);
                if (isInactive(reqId)) {
                    finishIfCurrent(reqId);
                    return;
                }
                Log.w(TAG, "Download failed", e);
                runOnUiIfCurrent(reqId, () -> {
                    dismissActiveDialog();
                    finishIfCurrent(reqId);
                    showErrorDialog(
                            activity.getString(R.string.update_error_generic, safeMessage(e)),
                            release.htmlUrl
                    );
                });
            }
        });
    }

    private ReleaseInfo fetchLatestRelease(String currentVersion) throws Exception {
        HttpURLConnection conn = openValidatedConnection(
                RELEASES_API_URL,
                "application/vnd.github+json",
                "fcmfix/" + currentVersion
        );
        try {
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new UpdateException(activity.getString(R.string.update_error_http, code));
            }
            String jsonText = readUtf8Bounded(conn.getInputStream(), MAX_JSON_BYTES);
            JSONObject obj = new JSONObject(jsonText);
            String tagName = obj.optString("tag_name", "").trim();
            String rawHtmlUrl = obj.optString("html_url", RELEASES_PAGE_URL);
            String htmlUrl = UpdateLogic.isAllowedDownloadUrl(rawHtmlUrl) ? rawHtmlUrl : RELEASES_PAGE_URL;
            String body = truncateNotes(obj.optString("body", ""));

            JSONArray assets = obj.optJSONArray("assets");
            List<UpdateLogic.AssetCandidate> candidates = new ArrayList<>();
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject asset = assets.optJSONObject(i);
                    if (asset == null) {
                        candidates.add(null);
                        continue;
                    }
                    candidates.add(new UpdateLogic.AssetCandidate(
                            asset.optString("name", ""),
                            asset.optString("browser_download_url", "")
                    ));
                }
            }
            int bestIdx = UpdateLogic.selectBestApkAssetIndex(candidates);
            if (bestIdx < 0 || assets == null) {
                return new ReleaseInfo(tagName, htmlUrl, null, null, 0L, null, body);
            }
            JSONObject asset = assets.getJSONObject(bestIdx);
            return new ReleaseInfo(
                    tagName,
                    htmlUrl,
                    asset.optString("name", UPDATE_APK_FILENAME),
                    asset.optString("browser_download_url", ""),
                    asset.optLong("size", 0L),
                    UpdateLogic.normalizeSha256Digest(asset.optString("digest", null)),
                    body
            );
        } finally {
            conn.disconnect();
        }
    }

    private DownloadResult downloadWithRedirects(
            long reqId,
            ReleaseInfo release,
            File partFile,
            ProgressViews progressViews
    ) throws Exception {
        HttpURLConnection conn = openValidatedConnection(
                release.apkDownloadUrl,
                "application/octet-stream",
                "fcmfix/" + getCurrentVersionName()
        );
        try {
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new UpdateException(activity.getString(R.string.update_error_http, code));
            }
            long expectedBytes = conn.getContentLengthLong();
            if (expectedBytes <= 0) {
                expectedBytes = release.apkSizeBytes;
            }
            if (expectedBytes > MAX_APK_BYTES) {
                throw new UpdateException(activity.getString(R.string.update_error_size_limit));
            }

            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            long totalRead = 0L;
            long lastUiUpdateMs = 0L;
            final long finalExpected = expectedBytes;

            try (InputStream in = new BufferedInputStream(conn.getInputStream());
                 FileOutputStream out = new FileOutputStream(partFile)) {
                int read;
                while ((read = in.read(buffer)) != -1) {
                    if (isInactive(reqId)) {
                        throw new UpdateException("Cancelled");
                    }
                    totalRead += read;
                    if (totalRead > MAX_APK_BYTES) {
                        throw new UpdateException(activity.getString(R.string.update_error_size_limit));
                    }
                    digest.update(buffer, 0, read);
                    out.write(buffer, 0, read);

                    long now = System.currentTimeMillis();
                    if (now - lastUiUpdateMs >= 100L || (finalExpected > 0 && totalRead >= finalExpected)) {
                        lastUiUpdateMs = now;
                        final long currentRead = totalRead;
                        runOnUiIfCurrent(reqId, () -> updateProgressViews(progressViews, currentRead, finalExpected));
                    }
                }
                out.flush();
            }
            return new DownloadResult(toLowerHex(digest.digest()));
        } finally {
            conn.disconnect();
        }
    }

    private HttpURLConnection openValidatedConnection(
            String initialUrl,
            String acceptHeader,
            String userAgent
    ) throws Exception {
        String currentUrl = initialUrl;
        for (int i = 0; i <= MAX_REDIRECTS; i++) {
            if (!UpdateLogic.isAllowedDownloadUrl(currentUrl)) {
                throw new UpdateException(activity.getString(R.string.update_error_redirect));
            }
            HttpURLConnection conn = (HttpURLConnection) new URL(currentUrl).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Accept", acceptHeader);
            conn.setRequestProperty("User-Agent", userAgent);

            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307
                    || code == 308) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null || location.trim().isEmpty()) {
                    throw new UpdateException(activity.getString(R.string.update_error_redirect));
                }
                currentUrl = new URL(new URL(currentUrl), location).toString();
                continue;
            }
            return conn;
        }
        throw new UpdateException(activity.getString(R.string.update_error_redirect));
    }

    private void promptOrLaunchInstall(File apkFile, String fallbackUrl) {
        if (canRequestPackageInstalls()) {
            launchInstaller(apkFile, fallbackUrl);
            return;
        }
        pendingInstallFile = apkFile;
        showDialog(new AlertDialog.Builder(activity)
                .setTitle(R.string.update_permission_title)
                .setMessage(R.string.update_permission_message)
                .setPositiveButton(R.string.update_open_settings, (dialog, which) -> {
                    try {
                        Intent intent = new Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + activity.getPackageName())
                        );
                        activity.startActivity(intent);
                    } catch (Throwable e) {
                        pendingInstallFile = null;
                        showErrorDialog(
                                activity.getString(R.string.update_error_generic, safeMessage(e)),
                                fallbackUrl
                        );
                    }
                })
                .setNegativeButton(R.string.update_cancel, (dialog, which) -> pendingInstallFile = null)
                .setOnCancelListener(dialog -> pendingInstallFile = null));
    }

    private void launchInstaller(File apkFile, String fallbackUrl) {
        try {
            Uri uri = FileProvider.getUriForFile(
                    activity,
                    activity.getPackageName() + ".fileprovider",
                    apkFile
            );
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(intent);
        } catch (Throwable e) {
            Log.w(TAG, "Failed to launch installer", e);
            showErrorDialog(
                    activity.getString(R.string.update_error_generic, safeMessage(e)),
                    fallbackUrl
            );
        }
    }

    private boolean canRequestPackageInstalls() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O
                || activity.getPackageManager().canRequestPackageInstalls();
    }

    private void showUpToDateDialog(String currentVersion) {
        showDialog(new AlertDialog.Builder(activity)
                .setTitle(R.string.update_up_to_date_title)
                .setMessage(activity.getString(R.string.update_up_to_date_message, currentVersion))
                .setPositiveButton(R.string.ok, (d, w) -> {})
                .setNeutralButton(R.string.update_open_github, (d, w) -> openUrl(RELEASES_PAGE_URL)));
    }

    private void showUpdateAvailableDialog(String currentVersion, ReleaseInfo release) {
        StringBuilder message = new StringBuilder();
        if (release.apkDownloadUrl != null && !release.apkDownloadUrl.isEmpty()) {
            message.append(activity.getString(
                    R.string.update_available_summary,
                    currentVersion,
                    release.tagName,
                    release.apkName,
                    UpdateLogic.formatBytes(release.apkSizeBytes)
            ));
        } else {
            message.append(activity.getString(
                    R.string.update_available_no_apk,
                    currentVersion,
                    release.tagName
            ));
        }
        if (!release.notes.isEmpty()) {
            message.append("\n\n").append(release.notes);
        }
        message.append(activity.getString(R.string.update_signing_mismatch_hint));

        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.update_available_title, release.tagName))
                .setMessage(message.toString())
                .setNegativeButton(R.string.update_cancel, (d, w) -> {})
                .setNeutralButton(R.string.update_open_github, (d, w) -> openUrl(release.htmlUrl));
        if (release.apkDownloadUrl != null && !release.apkDownloadUrl.isEmpty()) {
            builder.setPositiveButton(R.string.update_download_install, (d, w) -> startDownload(release));
        }
        showDialog(builder);
    }

    private void showErrorDialog(String message, String fallbackUrl) {
        showDialog(new AlertDialog.Builder(activity)
                .setTitle(R.string.update_error_title)
                .setMessage(message)
                .setPositiveButton(R.string.ok, (d, w) -> {})
                .setNeutralButton(R.string.update_open_github, (d, w) -> openUrl(fallbackUrl)));
    }

    private ProgressViews showProgressDialog(long reqId, String title, String statusText, boolean indeterminate) {
        if (!canShowDialog()) {
            return null;
        }
        dismissActiveDialog();
        int pad = (int) (20 * activity.getResources().getDisplayMetrics().density);
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(pad, pad / 2, pad, pad / 2);

        ProgressBar progressBar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setIndeterminate(indeterminate);
        progressBar.setMax(100);
        layout.addView(progressBar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        ));

        TextView statusView = new TextView(activity);
        statusView.setText(statusText);
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        textParams.topMargin = pad / 2;
        layout.addView(statusView, textParams);

        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(title)
                .setView(layout)
                .setCancelable(false)
                .setNegativeButton(R.string.update_cancel, (d, w) -> {
                    if (requestSeq.get() == reqId) {
                        cancelled.set(true);
                        requestSeq.incrementAndGet();
                        inFlight.set(false);
                    }
                })
                .create();
        activeDialog = dialog;
        dialog.show();
        return new ProgressViews(progressBar, statusView);
    }

    private void updateProgressViews(ProgressViews views, long currentBytes, long expectedBytes) {
        if (views == null || !canShowDialog()) {
            return;
        }
        if (expectedBytes > 0) {
            int percent = (int) Math.min(100L, (currentBytes * 100L) / expectedBytes);
            views.progressBar.setIndeterminate(false);
            views.progressBar.setProgress(percent);
            views.statusView.setText(String.format(
                    Locale.US,
                    "%d%% (%s / %s)",
                    percent,
                    UpdateLogic.formatBytes(currentBytes),
                    UpdateLogic.formatBytes(expectedBytes)
            ));
        } else {
            views.progressBar.setIndeterminate(true);
            views.statusView.setText(UpdateLogic.formatBytes(currentBytes));
        }
    }

    private void showDialog(AlertDialog.Builder builder) {
        if (!canShowDialog()) {
            return;
        }
        dismissActiveDialog();
        activeDialog = builder.create();
        activeDialog.show();
    }

    private void dismissActiveDialog() {
        if (activeDialog != null) {
            try {
                if (activeDialog.isShowing()) {
                    activeDialog.dismiss();
                }
            } catch (Throwable ignored) {
            }
            activeDialog = null;
        }
    }

    private boolean canShowDialog() {
        return !destroyed && !activity.isFinishing() && !activity.isDestroyed();
    }

    private boolean isInactive(long reqId) {
        return destroyed || cancelled.get() || requestSeq.get() != reqId;
    }

    private void finishIfCurrent(long reqId) {
        if (requestSeq.get() == reqId) {
            inFlight.set(false);
        }
    }

    private void runOnUiIfCurrent(long reqId, Runnable action) {
        if (isInactive(reqId)) {
            return;
        }
        activity.runOnUiThread(() -> {
            if (!isInactive(reqId)) {
                action.run();
            }
        });
    }

    private void openUrl(String url) {
        if (!UpdateLogic.isAllowedDownloadUrl(url)) {
            url = RELEASES_PAGE_URL;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(intent);
        } catch (Throwable e) {
            Log.w(TAG, "Cannot open URL: " + url, e);
        }
    }

    private String getCurrentVersionName() {
        try {
            PackageInfo info = activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0);
            if (info.versionName != null && !info.versionName.trim().isEmpty()) {
                return info.versionName.trim();
            }
        } catch (Throwable ignored) {
        }
        return "0.0.0";
    }

    private static String readUtf8Bounded(InputStream in, int maxBytes) throws IOException {
        try (BufferedInputStream buffered = new BufferedInputStream(in);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int total = 0;
            int read;
            while ((read = buffered.read(buf)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new IOException("Response too large");
                }
                out.write(buf, 0, read);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String truncateNotes(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.length() <= MAX_NOTES_CHARS) {
            return trimmed;
        }
        return trimmed.substring(0, MAX_NOTES_CHARS).trim() + "…";
    }

    private static String toLowerHex(byte[] bytes) {
        char[] hex = "0123456789abcdef".toCharArray();
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = hex[v >>> 4];
            out[i * 2 + 1] = hex[v & 0x0F];
        }
        return new String(out);
    }

    private static void clearDirectory(File dir) {
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            deleteQuietly(child);
        }
    }

    private static void deleteQuietly(File file) {
        if (file != null && file.exists()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    private static String safeMessage(Throwable e) {
        String msg = e.getMessage();
        return (msg == null || msg.trim().isEmpty()) ? e.getClass().getSimpleName() : msg;
    }

    private static final class ProgressViews {
        final ProgressBar progressBar;
        final TextView statusView;

        ProgressViews(ProgressBar progressBar, TextView statusView) {
            this.progressBar = progressBar;
            this.statusView = statusView;
        }
    }

    private static final class ReleaseInfo {
        final String tagName;
        final String htmlUrl;
        final String apkName;
        final String apkDownloadUrl;
        final long apkSizeBytes;
        final String apkSha256Hex;
        final String notes;

        ReleaseInfo(
                String tagName,
                String htmlUrl,
                String apkName,
                String apkDownloadUrl,
                long apkSizeBytes,
                String apkSha256Hex,
                String notes
        ) {
            this.tagName = tagName;
            this.htmlUrl = htmlUrl;
            this.apkName = apkName;
            this.apkDownloadUrl = apkDownloadUrl;
            this.apkSizeBytes = apkSizeBytes;
            this.apkSha256Hex = apkSha256Hex;
            this.notes = notes;
        }
    }

    private static final class DownloadResult {
        final String sha256Hex;

        DownloadResult(String sha256Hex) {
            this.sha256Hex = sha256Hex;
        }
    }

    private static final class UpdateException extends Exception {
        UpdateException(String message) {
            super(message);
        }
    }
}
