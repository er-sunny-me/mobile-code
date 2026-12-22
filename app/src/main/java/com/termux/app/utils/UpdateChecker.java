package com.termux.app.utils;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

import com.termux.BuildConfig;

public class UpdateChecker {
    private static final String TAG = "UpdateChecker";
    private static final String API_URL = "https://api.github.com/repos/er-sunny-me/mobile-code/releases/latest";
    public static final String PREFS_UPDATE = "xyzide_update_prefs";
    public static final String KEY_EXPECTED_DOWNLOAD_ID = "expected_update_download_id";

    public static void checkForUpdates(final Context context) {
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(API_URL);
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(5000);
                conn.setReadTimeout(8000);
                conn.setRequestProperty("Accept", "application/vnd.github.v3+json");

                int responseCode = conn.getResponseCode();
                if (responseCode == 200) {
                    StringBuilder response = new StringBuilder();
                    try (BufferedReader in = new BufferedReader(
                            new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                        String inputLine;
                        while ((inputLine = in.readLine()) != null) {
                            response.append(inputLine);
                        }
                    }

                    JSONObject jsonResponse = new JSONObject(response.toString());
                    String latestVersion = jsonResponse.getString("tag_name").trim().replaceFirst("^[vV]+", "");
                    String currentVersion = BuildConfig.VERSION_NAME.trim().replaceFirst("^[vV]+", "");

                    if (isVersionNewer(currentVersion, latestVersion)) {
                        JSONArray assets = jsonResponse.getJSONArray("assets");
                        String downloadUrl = selectApkAssetUrl(assets);

                        if (downloadUrl != null && isAllowedDownloadUrl(downloadUrl)) {
                            final String finalDownloadUrl = downloadUrl;
                            new Handler(Looper.getMainLooper()).post(() -> showUpdateDialog(context, latestVersion, finalDownloadUrl));
                        }
                    }
                }
            } catch (Exception e) {
                Log.e(TAG, "Failed to check for updates", e);
            } finally {
                if (conn != null) conn.disconnect();
            }
        }).start();
    }

    private static String selectApkAssetUrl(JSONArray assets) {
        String abiMatch = null;
        String universalMatch = null;
        String firstApk = null;
        String[] abis = Build.SUPPORTED_ABIS != null ? Build.SUPPORTED_ABIS : new String[0];
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.optJSONObject(i);
            if (asset == null) continue;
            String name = asset.optString("name", "").toLowerCase(Locale.US);
            String url = asset.optString("browser_download_url", "");
            if (!name.endsWith(".apk") || !isAllowedDownloadUrl(url)) continue;
            if (firstApk == null) firstApk = url;
            if (name.contains("universal") && universalMatch == null) universalMatch = url;
            if (abiMatch == null) {
                for (String abi : abis) {
                    if (abi != null && name.contains(abi.toLowerCase(Locale.US))) {
                        abiMatch = url;
                        break;
                    }
                }
            }
        }
        if (abiMatch != null) return abiMatch;
        if (universalMatch != null) return universalMatch;
        return firstApk;
    }

    static boolean isAllowedDownloadUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        try {
            Uri uri = Uri.parse(url);
            if (!"https".equalsIgnoreCase(uri.getScheme())) return false;
            String host = uri.getHost();
            if (host == null) return false;
            String lower = host.toLowerCase(Locale.US);
            return lower.equals("github.com")
                    || lower.endsWith(".github.com")
                    || lower.endsWith(".githubusercontent.com");
        } catch (Exception e) {
            return false;
        }
    }

    static boolean isVersionNewer(String currentVer, String latestVer) {
        try {
            String curCore = currentVer.trim().replaceFirst("^[vV]+", "").split("[-+]", 2)[0];
            String latCore = latestVer.trim().replaceFirst("^[vV]+", "").split("[-+]", 2)[0];
            String[] currentParts = curCore.split("\\.");
            String[] latestParts = latCore.split("\\.");
            int length = Math.max(currentParts.length, latestParts.length);
            for (int i = 0; i < length; i++) {
                int currentPart = i < currentParts.length ? Integer.parseInt(currentParts[i]) : 0;
                int latestPart = i < latestParts.length ? Integer.parseInt(latestParts[i]) : 0;
                if (latestPart > currentPart) return true;
                if (latestPart < currentPart) return false;
            }
            // Same core version: stable release beats pre-release
            boolean curPre = currentVer.contains("-");
            boolean latPre = latestVer.contains("-");
            if (curPre && !latPre) return true;
            return false;
        } catch (Exception e) {
            Log.e(TAG, "Version parse error", e);
            return false;
        }
    }

    private static void showUpdateDialog(final Context context, String latestVersion, final String downloadUrl) {
        if (!(context instanceof Activity)) return;
        Activity activity = (Activity) context;
        if (activity.isFinishing() || activity.isDestroyed()) return;
        new AlertDialog.Builder(activity)
                .setTitle("Update Available")
                .setMessage("A new version (" + latestVersion + ") is available. Do you want to download and install it?")
                .setPositiveButton("Update Now", (dialog, which) -> startDownload(activity, downloadUrl, latestVersion))
                .setNegativeButton("Later", null)
                .setCancelable(false)
                .show();
    }

    private static void startDownload(Context context, String downloadUrl, String version) {
        if (!isAllowedDownloadUrl(downloadUrl)) return;
        try {
            String safeVersion = version.replaceAll("[^a-zA-Z0-9._-]", "_");
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(downloadUrl));
            request.setTitle("Xyz.IDE Update");
            request.setDescription("Downloading version " + safeVersion);
            request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "XyzIDE-" + safeVersion + ".apk");
            request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setMimeType("application/vnd.android.package-archive");

            DownloadManager manager = (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
            if (manager != null) {
                long downloadId = manager.enqueue(request);
                SharedPreferences prefs = context.getApplicationContext()
                        .getSharedPreferences(PREFS_UPDATE, Context.MODE_PRIVATE);
                prefs.edit().putLong(KEY_EXPECTED_DOWNLOAD_ID, downloadId).apply();
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to start download", e);
        }
    }
}
