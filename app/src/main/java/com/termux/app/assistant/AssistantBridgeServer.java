package com.termux.app.assistant;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.AlarmClock;
import android.system.Os;

import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import com.termux.R;
import com.termux.app.browser.BrowserActivity;
import com.termux.app.terminal.CLIAgentManager;
import com.termux.app.terminal.OpenCodeLink;
import com.termux.shared.termux.TermuxConstants;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Localhost-only HTTP/JSON bridge allowing Personal AI Assistants (OpenClaw, Hermes, etc.)
 * running in Termux/PRoot to perform safe Android actions gated by {@link AssistantPermissionManager}.
 */
public final class AssistantBridgeServer {

    private static final String CHANNEL_ID = "xyzide_personal_assistant";
    private static final AtomicInteger NOTIF_SEQ = new AtomicInteger(7000);

    private static ServerSocket serverSocket;
    private static Thread acceptThread;
    private static volatile boolean running = false;
    private static volatile int activePort = 0;
    private static volatile String activeToken = "";

    private AssistantBridgeServer() {
    }

    public static int getActivePort() {
        return activePort;
    }

    public static String getActiveToken() {
        return activeToken;
    }

    public static synchronized void ensureStarted(Context context) {
        if (context == null) return;
        if (running && serverSocket != null && !serverSocket.isClosed()) {
            return;
        }
        final Context appCtx = context.getApplicationContext();
        try {
            serverSocket = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
            activePort = serverSocket.getLocalPort();
            activeToken = generateToken();
            running = true;
            writeBridgeInfoFile(activePort, activeToken);

            acceptThread = new Thread(() -> acceptLoop(appCtx), "assistant-bridge");
            acceptThread.setDaemon(true);
            acceptThread.start();
        } catch (Exception ignored) {
            running = false;
            activePort = 0;
        }
    }

    private static ExecutorService requestExecutor;

    public static synchronized void stop() {
        running = false;
        activePort = 0;
        activeToken = "";
        deleteBridgeInfoFiles();
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (Exception ignored) {
            }
            serverSocket = null;
        }
        if (requestExecutor != null) {
            try {
                requestExecutor.shutdownNow();
            } catch (Exception ignored) {
            }
            requestExecutor = null;
        }
    }

    private static synchronized ExecutorService getExecutor() {
        if (requestExecutor == null || requestExecutor.isShutdown()) {
            requestExecutor = Executors.newFixedThreadPool(8);
        }
        return requestExecutor;
    }

    private static void acceptLoop(Context appCtx) {
        while (running) {
            try {
                ServerSocket ss = serverSocket;
                if (ss == null || ss.isClosed()) break;
                final Socket client = ss.accept();
                getExecutor().execute(() -> handleClient(appCtx, client));
            } catch (Exception e) {
                if (!running) break;
            }
        }
    }

    private static void handleClient(Context appCtx, Socket client) {
        try (Socket s = client) {
            s.setSoTimeout(12000);
            BufferedInputStream in = new BufferedInputStream(s.getInputStream());
            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) return;
            String method = parts[0].toUpperCase(Locale.US);
            String path = parts[1];

            int contentLength = 0;
            String providedToken = "";
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String name = line.substring(0, colon).trim().toLowerCase(Locale.US);
                    String val = line.substring(colon + 1).trim();
                    if ("content-length".equals(name)) {
                        try {
                            contentLength = Math.max(0, Math.min(65536, Integer.parseInt(val)));
                        } catch (NumberFormatException ignored) {
                        }
                    } else if ("x-xyzide-token".equals(name)) {
                        providedToken = val;
                    }
                }
            }

            if (!constantTimeEquals(activeToken, providedToken)) {
                sendJson(s.getOutputStream(), 401, "{\"error\":\"unauthorized\"}");
                return;
            }

            String body = "";
            if (contentLength > 0) {
                byte[] buf = new byte[contentLength];
                int readTotal = 0;
                while (readTotal < contentLength) {
                    int n = in.read(buf, readTotal, contentLength - readTotal);
                    if (n < 0) break;
                    readTotal += n;
                }
                body = new String(buf, 0, readTotal, StandardCharsets.UTF_8);
            }

            try {
                routeRequest(appCtx, method, path, body, s.getOutputStream());
            } catch (Throwable t) {
                try {
                    sendJson(s.getOutputStream(), 500,
                            "{\"error\":\"bridge_internal_error\",\"detail\":"
                                    + OpenCodeLink.MiniJson.quote(t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage())
                                    + "}");
                } catch (Exception ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void routeRequest(Context appCtx, String method, String path,
                                     String body, OutputStream out) throws Exception {
        AssistantPermissionManager permMgr = new AssistantPermissionManager(appCtx);
        PersonalAssistantManager paMgr = new PersonalAssistantManager(appCtx);
        PersonalAssistantManager.AssistantConfig cfg = paMgr.getConfig();

        int qIdx = path.indexOf('?');
        String pathOnly = qIdx >= 0 ? path.substring(0, qIdx) : path;
        String rawQuery = qIdx >= 0 ? path.substring(qIdx + 1) : "";

        if ("GET".equals(method) && "/health".equals(pathOnly)) {
            sendJson(out, 200, "{\"ok\":true,\"machine\":\"android\",\"linuxAvailable\":"
                    + CLIAgentManager.isWorkshopAvailable()
                    + ",\"assistant\":" + OpenCodeLink.MiniJson.quote(cfg.displayName)
                    + ",\"engine\":" + OpenCodeLink.MiniJson.quote(paMgr.getActiveEngine().id)
                    + ",\"port\":" + activePort + "}");
            return;
        }

        if ("GET".equals(method) && "/device".equals(pathOnly)) {
            sendJson(out, 200, buildDeviceStatusJson(appCtx));
            return;
        }

        if ("GET".equals(method) && "/apps".equals(pathOnly)) {
            if (!permMgr.isAllowedForBridge(AssistantPermissionManager.CapabilityScope.INTENTS, cfg.confirmRiskyActions)) {
                permMgr.recordAudit("intents", "GET /apps", "denied");
                sendJson(out, 403, "{\"error\":\"intents_permission_denied\"}");
                return;
            }
            String filter = extractQueryParam(rawQuery, "q");
            permMgr.recordAudit("intents", "List installed apps" + (filter.isEmpty() ? "" : " (" + filter + ")"), "allowed");
            sendJson(out, 200, listInstalledAppsJson(appCtx, filter));
            return;
        }

        if ("GET".equals(method) && "/permissions".equals(pathOnly)) {
            sendJson(out, 200, permMgr.formatPolicyJson());
            return;
        }

        Map<String, Object> json = parseJsonBodySafe(body);

        if ("POST".equals(method) && "/termux-api".equals(pathOnly)) {
            String action = json == null ? "" : OpenCodeLink.MiniJson.str(json, "action");
            AssistantPermissionManager.CapabilityScope scope = TermuxApiCompat.scopeFor(action);
            if (scope == null) {
                sendJson(out, 400, "{\"error\":\"unsupported_termux_api_action\"}");
                return;
            }
            if (!permMgr.isAllowedForBridge(scope, cfg.confirmRiskyActions)) {
                permMgr.recordAudit(scope.key, "Termux API: " + action, "denied");
                sendJson(out, 403, "{\"error\":\"" + scope.key + "_permission_denied\"}");
                return;
            }
            TermuxApiCompat.Result result = TermuxApiCompat.execute(appCtx, action, json);
            permMgr.recordAudit(scope.key, "Termux API: " + action,
                    result.ok ? "allowed" : "failed");
            sendJson(out, result.ok ? 200 : 400, result.json);
            return;
        }

        if ("POST".equals(method) && "/notify".equals(pathOnly)) {
            if (!permMgr.isAllowedForBridge(AssistantPermissionManager.CapabilityScope.NOTIFICATIONS, cfg.confirmRiskyActions)) {
                permMgr.recordAudit("notifications", "POST /notify", "denied");
                sendJson(out, 403, "{\"error\":\"notifications_permission_denied\"}");
                return;
            }
            String title = json != null ? OpenCodeLink.MiniJson.str(json, "title") : cfg.displayName;
            String msg = json != null ? OpenCodeLink.MiniJson.str(json, "body") : "";
            postNotification(appCtx, title == null ? cfg.displayName : title, msg == null ? "" : msg);
            permMgr.recordAudit("notifications", "Notification: " + (title == null ? "" : title), "allowed");
            sendJson(out, 200, "{\"ok\":true}");
            return;
        }

        if ("/clipboard".equals(pathOnly)) {
            if (!permMgr.isAllowedForBridge(AssistantPermissionManager.CapabilityScope.CLIPBOARD, cfg.confirmRiskyActions)) {
                permMgr.recordAudit("clipboard", method + " /clipboard", "denied");
                sendJson(out, 403, "{\"error\":\"clipboard_permission_denied\"}");
                return;
            }
            if ("GET".equals(method)) {
                String text = readClipboard(appCtx);
                permMgr.recordAudit("clipboard", "Read clipboard", "allowed");
                sendJson(out, 200, "{\"text\":" + OpenCodeLink.MiniJson.quote(text) + "}");
            } else if ("POST".equals(method)) {
                String text = json != null ? OpenCodeLink.MiniJson.str(json, "text") : "";
                writeClipboard(appCtx, text == null ? "" : text);
                permMgr.recordAudit("clipboard", "Write clipboard (" + (text == null ? 0 : text.length()) + " chars)", "allowed");
                sendJson(out, 200, "{\"ok\":true}");
            } else {
                sendJson(out, 405, "{\"error\":\"method_not_allowed\"}");
            }
            return;
        }

        if ("POST".equals(method) && "/open".equals(pathOnly)) {
            String url = json != null ? OpenCodeLink.MiniJson.str(json, "url") : "";
            String lowerUrl = url != null ? url.toLowerCase(Locale.US) : "";
            boolean isWeb = lowerUrl.startsWith("http://") || lowerUrl.startsWith("https://");
            AssistantPermissionManager.CapabilityScope scope = isWeb
                    ? AssistantPermissionManager.CapabilityScope.BROWSER
                    : AssistantPermissionManager.CapabilityScope.INTENTS;
            if (!permMgr.isAllowedForBridge(scope, cfg.confirmRiskyActions)) {
                permMgr.recordAudit(scope.key, "Open: " + url, "denied");
                sendJson(out, 403, "{\"error\":\"" + scope.key + "_permission_denied\"}");
                return;
            }
            if (url == null || url.trim().isEmpty()) {
                sendJson(out, 400, "{\"error\":\"missing_url\"}");
                return;
            }
            boolean opened = openTarget(appCtx, url.trim(), isWeb);
            permMgr.recordAudit(scope.key, "Open: " + url.trim(), opened ? "allowed" : "failed");
            sendJson(out, opened ? 200 : 500, opened ? "{\"ok\":true}" : "{\"error\":\"open_failed\"}");
            return;
        }

        if ("POST".equals(method) && "/alarm".equals(pathOnly)) {
            if (!permMgr.isAllowedForBridge(AssistantPermissionManager.CapabilityScope.NOTIFICATIONS, cfg.confirmRiskyActions)) {
                permMgr.recordAudit("notifications", "POST /alarm", "denied");
                sendJson(out, 403, "{\"error\":\"notifications_permission_denied\"}");
                return;
            }
            int hour = intField(json, "hour", 8);
            int min = intField(json, "min", 0);
            String label = json != null ? OpenCodeLink.MiniJson.str(json, "label") : "Assistant Alarm";
            boolean ok = setAlarm(appCtx, hour, min, label == null ? "Assistant Alarm" : label);
            permMgr.recordAudit("notifications", "Set alarm " + hour + ":" + min, ok ? "allowed" : "failed");
            sendJson(out, ok ? 200 : 500, ok ? "{\"ok\":true}" : "{\"error\":\"alarm_failed\"}");
            return;
        }

        if ("/memory".equals(pathOnly)) {
            if (!permMgr.isAllowedForBridge(AssistantPermissionManager.CapabilityScope.MEMORY, cfg.confirmRiskyActions)
                    || !cfg.memoryEnabled) {
                permMgr.recordAudit("memory", method + " /memory", "denied");
                sendJson(out, 403, "{\"error\":\"memory_disabled_or_denied\"}");
                return;
            }
            if ("GET".equals(method)) {
                sendJson(out, 200, "{\"memory\":" + OpenCodeLink.MiniJson.quote(paMgr.readMemoryText()) + "}");
            } else if ("POST".equals(method)) {
                String note = json != null ? OpenCodeLink.MiniJson.str(json, "note") : "";
                if (note != null && !note.trim().isEmpty()) {
                    String current = paMgr.readMemoryText();
                    paMgr.writeMemoryText((current.isEmpty() ? "" : current.trim() + "\n") + "- " + note.trim() + "\n");
                    permMgr.recordAudit("memory", "Added note", "allowed");
                }
                sendJson(out, 200, "{\"ok\":true}");
            } else {
                sendJson(out, 405, "{\"error\":\"method_not_allowed\"}");
            }
            return;
        }

        if ("POST".equals(method) && "/launch-app".equals(pathOnly)) {
            if (!permMgr.isAllowedForBridge(AssistantPermissionManager.CapabilityScope.INTENTS, cfg.confirmRiskyActions)) {
                permMgr.recordAudit("intents", "POST /launch-app", "denied");
                sendJson(out, 403, "{\"error\":\"intents_permission_denied\"}");
                return;
            }
            String target = json != null ? OpenCodeLink.MiniJson.str(json, "target") : "";
            boolean launched = launchInstalledApp(appCtx, target);
            permMgr.recordAudit("intents", "Launch app: " + target, launched ? "allowed" : "failed");
            sendJson(out, launched ? 200 : 404, launched ? "{\"ok\":true}" : "{\"error\":\"app_not_found\"}");
            return;
        }

        if ("POST".equals(method) && "/call".equals(pathOnly)) {
            if (!permMgr.isAllowedForBridge(AssistantPermissionManager.CapabilityScope.INTENTS, cfg.confirmRiskyActions)) {
                permMgr.recordAudit("intents", "POST /call", "denied");
                sendJson(out, 403, "{\"error\":\"intents_permission_denied\"}");
                return;
            }
            String number = json != null ? OpenCodeLink.MiniJson.str(json, "number") : "";
            String callMode = placePhoneCall(appCtx, number);
            permMgr.recordAudit("intents", "Call: " + number + " (" + callMode + ")", !"failed".equals(callMode) ? "allowed" : "failed");
            sendJson(out, !"failed".equals(callMode) ? 200 : 500,
                    !"failed".equals(callMode)
                            ? "{\"ok\":true,\"mode\":" + OpenCodeLink.MiniJson.quote(callMode) + "}"
                            : "{\"error\":\"call_failed\"}");
            return;
        }

        if ("GET".equals(method) && "/screen".equals(pathOnly)) {
            if (!isAccessibilityBridgeAllowed(permMgr, cfg.confirmRiskyActions)) {
                permMgr.recordAudit("accessibility", "GET /screen", "denied");
                sendJson(out, 403, "{\"error\":\"accessibility_permission_denied\",\"hint\":\"Enable Accessibility in Xyz.IDE Permissions Manager\"}");
                return;
            }
            AgentAccessibilityService svc = AgentAccessibilityService.getInstance();
            if (svc == null) {
                sendJson(out, 503, "{\"error\":\"accessibility_service_not_enabled\",\"hint\":\"Turn ON Xyz.IDE Agent Accessibility in Android Settings -> Accessibility\"}");
                return;
            }
            String summary = svc.dumpScreenSummary();
            permMgr.recordAudit("accessibility", "Read screen UI", "allowed");
            sendJson(out, 200, "{\"screen\":" + OpenCodeLink.MiniJson.quote(summary) + "}");
            return;
        }

        if ("POST".equals(method) && ("/tap".equals(pathOnly) || "/type".equals(pathOnly)
                || "/global".equals(pathOnly) || "/scroll".equals(pathOnly))) {
            if (!isAccessibilityBridgeAllowed(permMgr, cfg.confirmRiskyActions)) {
                permMgr.recordAudit("accessibility", "POST " + pathOnly, "denied");
                sendJson(out, 403, "{\"error\":\"accessibility_permission_denied\"}");
                return;
            }
            AgentAccessibilityService svc = AgentAccessibilityService.getInstance();
            if (svc == null) {
                sendJson(out, 503, "{\"error\":\"accessibility_service_not_enabled\",\"hint\":\"Turn ON Xyz.IDE Agent Accessibility in Android Settings -> Accessibility\"}");
                return;
            }
            boolean ok;
            if ("/tap".equals(pathOnly)) {
                String text = json != null ? OpenCodeLink.MiniJson.str(json, "text") : "";
                ok = svc.tapByTextOrCoords(text, intField(json, "x", -1), intField(json, "y", -1));
                permMgr.recordAudit("accessibility", "Tap: " + (text != null && !text.isEmpty() ? text : "coords"), ok ? "allowed" : "failed");
            } else if ("/type".equals(pathOnly)) {
                String text = json != null ? OpenCodeLink.MiniJson.str(json, "text") : "";
                ok = svc.typeIntoFocused(text);
                permMgr.recordAudit("accessibility", "Type text (" + (text == null ? 0 : text.length()) + " chars)", ok ? "allowed" : "failed");
            } else if ("/scroll".equals(pathOnly)) {
                String dir = json != null ? OpenCodeLink.MiniJson.str(json, "direction") : "down";
                ok = svc.performScroll(dir);
                permMgr.recordAudit("accessibility", "Scroll: " + (dir == null ? "down" : dir), ok ? "allowed" : "failed");
            } else {
                String action = json != null ? OpenCodeLink.MiniJson.str(json, "action") : "";
                ok = svc.performGlobalNav(action);
                permMgr.recordAudit("accessibility", "Nav action: " + action, ok ? "allowed" : "failed");
            }
            sendJson(out, ok ? 200 : 500, ok ? "{\"ok\":true}" : "{\"error\":\"accessibility_action_failed\"}");
            return;
        }

        sendJson(out, 404, "{\"error\":\"not_found\"}");
    }

    private static boolean launchInstalledApp(Context ctx, String target) {
        if (target == null || target.trim().isEmpty()) return false;
        String q = target.trim().toLowerCase(Locale.US);
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent direct = pm.getLaunchIntentForPackage(target.trim());
            if (direct != null) {
                direct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(direct);
                return true;
            }
            for (ApplicationInfo info : pm.getInstalledApplications(0)) {
                Intent launch = pm.getLaunchIntentForPackage(info.packageName);
                if (launch == null) continue;
                CharSequence label = pm.getApplicationLabel(info);
                if ((label != null && label.toString().toLowerCase(Locale.US).contains(q))
                        || info.packageName.toLowerCase(Locale.US).contains(q)) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(launch);
                    return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private static int intField(Map<String, Object> json, String key, int fallback) {
        if (json == null) return fallback;
        Object v = json.get(key);
        if (v instanceof Number) return ((Number) v).intValue();
        if (v instanceof String) {
            try {
                return Integer.parseInt((String) v);
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }

    private static void postNotification(Context ctx, String title, String body) {
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "Personal AI Assistant", NotificationManager.IMPORTANCE_DEFAULT);
            nm.createNotificationChannel(ch);
        }
        NotificationCompat.Builder b = new NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_service_notification)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
                .setAutoCancel(true);
        nm.notify(NOTIF_SEQ.incrementAndGet(), b.build());
    }

    private static String readClipboard(Context ctx) {
        AtomicReference<String> ref = new AtomicReference<>("");
        CountDownLatch latch = new CountDownLatch(1);
        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null && cm.hasPrimaryClip()) {
                    ClipData clip = cm.getPrimaryClip();
                    if (clip != null && clip.getItemCount() > 0 && clip.getItemAt(0).getText() != null) {
                        ref.set(clip.getItemAt(0).getText().toString());
                    }
                }
            } catch (Exception ignored) {
            } finally {
                latch.countDown();
            }
        });
        try {
            latch.await(1500, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
        }
        return ref.get();
    }

    private static void writeClipboard(Context ctx, String text) {
        CountDownLatch latch = new CountDownLatch(1);
        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("Assistant", text));
                }
            } catch (Exception ignored) {
            } finally {
                latch.countDown();
            }
        });
        try {
            latch.await(1500, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
        }
    }

    private static boolean openTarget(Context ctx, String url, boolean isWeb) {
        try {
            if (isWeb) {
                Intent i = new Intent(ctx, BrowserActivity.class);
                i.putExtra(BrowserActivity.EXTRA_URL, url);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
            } else {
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean setAlarm(Context ctx, int hour, int min, String label) {
        try {
            Intent i = new Intent(AlarmClock.ACTION_SET_ALARM)
                    .putExtra(AlarmClock.EXTRA_HOUR, Math.max(0, Math.min(23, hour)))
                    .putExtra(AlarmClock.EXTRA_MINUTES, Math.max(0, Math.min(59, min)))
                    .putExtra(AlarmClock.EXTRA_MESSAGE, label)
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static void sendJson(OutputStream out, int code, String json) throws Exception {
        byte[] payload = json.getBytes(StandardCharsets.UTF_8);
        String reason;
        switch (code) {
            case 200: reason = "OK"; break;
            case 400: reason = "Bad Request"; break;
            case 401: reason = "Unauthorized"; break;
            case 403: reason = "Forbidden"; break;
            case 404: reason = "Not Found"; break;
            case 405: reason = "Method Not Allowed"; break;
            case 503: reason = "Service Unavailable"; break;
            default: reason = "Internal Server Error"; break;
        }
        String headers = "HTTP/1.1 " + code + " " + reason + "\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + payload.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
        out.write(payload);
        out.flush();
    }

    private static String readLine(InputStream in) throws Exception {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') buf.write(b);
            if (buf.size() > 8192) break;
        }
        if (b == -1 && buf.size() == 0) return null;
        return new String(buf.toByteArray(), StandardCharsets.US_ASCII);
    }

    private static String generateToken() {
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        StringBuilder sb = new StringBuilder(32);
        for (byte b : bytes) {
            sb.append(String.format(Locale.US, "%02x", b & 0xff));
        }
        return sb.toString();
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null || a.isEmpty() || a.length() != b.length()) return false;
        int diff = 0;
        for (int i = 0; i < a.length(); i++) {
            diff |= a.charAt(i) ^ b.charAt(i);
        }
        return diff == 0;
    }

    private static boolean isAccessibilityBridgeAllowed(AssistantPermissionManager permMgr, boolean confirmRisky) {
        AssistantPermissionManager.AccessMode mode =
                permMgr.getMode(AssistantPermissionManager.CapabilityScope.ACCESSIBILITY);
        if (mode == AssistantPermissionManager.AccessMode.DENY) return false;
        if (mode == AssistantPermissionManager.AccessMode.ALLOW) return true;
        // ASK mode requires explicit ALLOW when confirmRiskyActions is enabled.
        return !confirmRisky && AgentAccessibilityService.isConnected();
    }

    private static String placePhoneCall(Context ctx, String rawNumber) {
        if (rawNumber == null || rawNumber.trim().isEmpty()) return "failed";
        String num = rawNumber.trim().replaceFirst("^tel:", "");
        Uri uri = Uri.parse("tel:" + num);
        boolean canDirectCall = ContextCompat.checkSelfPermission(ctx, Manifest.permission.CALL_PHONE)
                == PackageManager.PERMISSION_GRANTED;
        try {
            if (canDirectCall) {
                Intent callIntent = new Intent(Intent.ACTION_CALL, uri);
                callIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(callIntent);
                return "direct_call";
            }
        } catch (Exception ignored) {
        }
        try {
            Intent dialIntent = new Intent(Intent.ACTION_DIAL, uri);
            dialIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(dialIntent);
            return "dialer";
        } catch (Exception e) {
            return "failed";
        }
    }

    static Map<String, Object> parseJsonBodySafe(String body) {
        if (body == null || body.trim().isEmpty()) return null;
        try {
            return OpenCodeLink.MiniJson.asMap(OpenCodeLink.MiniJson.parse(body));
        } catch (Exception e) {
            return null;
        }
    }

    private static String extractQueryParam(String query, String key) {
        if (query == null || query.isEmpty()) return "";
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && key.equals(pair.substring(0, eq))) {
                try {
                    return java.net.URLDecoder.decode(pair.substring(eq + 1), "UTF-8").trim();
                } catch (Exception e) {
                    return pair.substring(eq + 1).trim();
                }
            }
        }
        return "";
    }

    private static String buildDeviceStatusJson(Context ctx) {
        int batteryPct = -1;
        boolean charging = false;
        try {
            Intent batt = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (batt != null) {
                int level = batt.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = batt.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (level >= 0 && scale > 0) batteryPct = (level * 100) / scale;
                int plugged = batt.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
                charging = plugged != 0;
            }
        } catch (Exception ignored) {
        }
        String distro = CLIAgentManager.getWorkshopDistro(ctx);
        boolean linuxInstalled = CLIAgentManager.isWorkshopAvailable();
        return "{"
                + "\"machine\":\"android\","
                + "\"manufacturer\":" + OpenCodeLink.MiniJson.quote(Build.MANUFACTURER) + ","
                + "\"model\":" + OpenCodeLink.MiniJson.quote(Build.MODEL) + ","
                + "\"androidSdk\":" + Build.VERSION.SDK_INT + ","
                + "\"androidRelease\":" + OpenCodeLink.MiniJson.quote(Build.VERSION.RELEASE) + ","
                + "\"batteryPct\":" + batteryPct + ","
                + "\"charging\":" + charging + ","
                + "\"accessibilityConnected\":" + AgentAccessibilityService.isConnected() + ","
                + "\"activePackage\":" + OpenCodeLink.MiniJson.quote(AgentAccessibilityService.getLastPackageName()) + ","
                + "\"linuxDistroInstalled\":" + linuxInstalled + ","
                + "\"linuxDistro\":" + OpenCodeLink.MiniJson.quote(distro)
                + "}";
    }

    private static String listInstalledAppsJson(Context ctx, String filter) {
        String q = filter == null ? "" : filter.trim().toLowerCase(Locale.US);
        StringBuilder arr = new StringBuilder("[");
        int count = 0;
        try {
            PackageManager pm = ctx.getPackageManager();
            for (ApplicationInfo info : pm.getInstalledApplications(0)) {
                if (pm.getLaunchIntentForPackage(info.packageName) == null) continue;
                CharSequence labelCs = pm.getApplicationLabel(info);
                String name = labelCs == null ? info.packageName : labelCs.toString();
                if (!q.isEmpty()
                        && !name.toLowerCase(Locale.US).contains(q)
                        && !info.packageName.toLowerCase(Locale.US).contains(q)) {
                    continue;
                }
                if (count > 0) arr.append(',');
                arr.append("{\"name\":").append(OpenCodeLink.MiniJson.quote(name))
                        .append(",\"package\":").append(OpenCodeLink.MiniJson.quote(info.packageName))
                        .append('}');
                if (++count >= 120) break;
            }
        } catch (Exception ignored) {
        }
        arr.append(']');
        return "{\"count\":" + count + ",\"apps\":" + arr + "}";
    }

    private static void writeBridgeInfoFile(int port, String token) {
        String json = "{\"port\":" + port + ",\"token\":" + OpenCodeLink.MiniJson.quote(token) + "}";
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        for (File f : CLIAgentManager.getCandidateXyzideFiles("assistant_bridge.json")) {
            try {
                File p = f.getParentFile();
                if (p != null && !p.exists()) p.mkdirs();
                try (FileOutputStream fos = new FileOutputStream(f)) {
                    fos.write(bytes);
                }
                try {
                    Os.chmod(f.getAbsolutePath(), 0600);
                } catch (Throwable ignored) {
                }
            } catch (Exception ignored) {
            }
        }
    }

    private static void deleteBridgeInfoFiles() {
        for (File f : CLIAgentManager.getCandidateXyzideFiles("assistant_bridge.json")) {
            try {
                if (f.isFile()) f.delete();
            } catch (Exception ignored) {
            }
        }
    }
}
