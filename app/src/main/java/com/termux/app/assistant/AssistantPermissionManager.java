package com.termux.app.assistant;

import android.Manifest;
import android.app.Activity;
import android.app.AppOpsManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.PowerManager;
import android.os.Process;
import android.provider.Settings;
import android.text.TextUtils;
import android.widget.Toast;

import androidx.core.content.ContextCompat;

import com.termux.app.terminal.CLIAgentManager;
import com.termux.app.terminal.OpenCodeLink;
import com.termux.shared.termux.TermuxConstants;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Permission Manager & Audit Log for the Personal AI Assistant.
 *
 * <p>Manages two layers of access control:</p>
 * <ul>
 *   <li><b>Assistant Capability Scopes</b> (Allow / Ask / Deny per domain: shell, files, browser,
 *       intents, notifications/alarms, clipboard, memory, background daemon) + one-tap presets
 *       (Safe, Balanced, Power User).</li>
 *   <li><b>Android System Permissions</b> (All Files Storage, Notifications, Unrestricted Battery,
 *       Display Over Apps, Usage Access) with live check helpers and direct system grant intents.</li>
 * </ul>
 */
public class AssistantPermissionManager {

    public static final String PREFS_NAME = "personal_assistant_permissions_v1";
    private static final String KEY_PROFILE = "access_profile";
    private static final String KEY_SCOPE_PREFIX = "scope_";
    private static final String KEY_POLICY_MTIME = "policy_disk_mtime_v1";
    private static final int MAX_AUDIT_LINES = 200;

    public enum AccessMode {
        ALLOW("allow", "Allow"),
        ASK("ask", "Ask"),
        DENY("deny", "Deny");

        public final String wire;
        public final String label;

        AccessMode(String wire, String label) {
            this.wire = wire;
            this.label = label;
        }

        public static AccessMode fromWire(String raw, AccessMode fallback) {
            if (raw != null) {
                for (AccessMode mode : values()) {
                    if (mode.wire.equalsIgnoreCase(raw.trim())) {
                        return mode;
                    }
                }
            }
            return fallback;
        }
    }

    public enum AccessPreset {
        SAFE("safe", "Safe (Chat Only)"),
        BALANCED("balanced", "Balanced"),
        POWER_USER("power", "Power User");

        public final String wire;
        public final String label;

        AccessPreset(String wire, String label) {
            this.wire = wire;
            this.label = label;
        }

        public static AccessPreset fromWire(String raw) {
            if (raw != null) {
                for (AccessPreset p : values()) {
                    if (p.wire.equalsIgnoreCase(raw.trim())) return p;
                }
            }
            return BALANCED;
        }
    }

    public enum CapabilityScope {
        SHELL("shell", "💻", "Shell & Linux Commands",
                "Run bash/Ubuntu commands, scripts, and CLI utilities", AccessMode.ASK),
        FILES("files", "📁", "Storage & Device Files",
                "Read/write files across Downloads, Documents, and /sdcard", AccessMode.ASK),
        BROWSER("browser", "🌐", "Web & Built-in Browser",
                "Open URLs, check web pages, and preview local dashboards", AccessMode.ALLOW),
        INTENTS("intents", "📱", "Apps & Android Actions",
                "Launch apps, dialer, maps, and share sheets on device", AccessMode.ASK),
        NOTIFICATIONS("notifications", "🔔", "Notifications & Alarms",
                "Post status alerts, reminders, and set alarms/timers", AccessMode.ALLOW),
        CLIPBOARD("clipboard", "📋", "Android Clipboard",
                "Read copied text or place assistant output on clipboard", AccessMode.ASK),
        MEMORY("memory", "🧠", "Persistent Personal Memory",
                "Remember preferences, tasks, and notes across sessions", AccessMode.ALLOW),
        ACCESSIBILITY("accessibility", "♿", "Phone Control (Accessibility)",
                "Read active UI, tap buttons, type text & press Back/Home across apps", AccessMode.ASK),
        BACKGROUND("background", "⚡", "Background & Heartbeat",
                "Keep gateway daemon active and run periodic check-ins", AccessMode.DENY);

        public final String key;
        public final String icon;
        public final String title;
        public final String description;
        public final AccessMode balancedDefault;

        CapabilityScope(String key, String icon, String title,
                        String description, AccessMode balancedDefault) {
            this.key = key;
            this.icon = icon;
            this.title = title;
            this.description = description;
            this.balancedDefault = balancedDefault;
        }
    }

    public enum OsPermission {
        ALL_FILES("All Files & File Read/Write",
                "Required for Coding Agents, workspaces, Downloads & Assistant files", true),
        NOTIFICATIONS("Notifications & Alerts",
                "Setup status, auth alerts, and Personal Assistant notifications", true),
        BATTERY_UNRESTRICTED("Unrestricted Battery",
                "Keeps Terminal, Coding Agents & Assistant running in background", false),
        ACCESSIBILITY("Accessibility (Phone Automation)",
                "Lets Agents read UI, tap controls, type & work across phone apps", false),
        INSTALL_PACKAGES("Install Built APKs",
                "Allows One-Tap APK Build & Install directly from Xyz.IDE", false),
        OVERLAY("Display Over Other Apps",
                "Lets Agents open local apps & overlays from background", false),
        USAGE_ACCESS("Usage Stats Access",
                "Lets Personal AI Assistant inspect active app context", false),
        CAMERA("Camera & Torch",
                "Lets Personal AI Assistant use the phone torch through xyzide-assist", false);

        public final String title;
        public final String description;
        public final boolean required;

        OsPermission(String title, String description, boolean required) {
            this.title = title;
            this.description = description;
            this.required = required;
        }
    }

    public static class OsPermissionStatus {
        public final OsPermission permission;
        public final boolean granted;

        public OsPermissionStatus(OsPermission permission, boolean granted) {
            this.permission = permission;
            this.granted = granted;
        }
    }

    private final Context context;
    private final SharedPreferences prefs;

    public AssistantPermissionManager(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public AccessPreset getActivePreset() {
        syncPolicyFromDiskIfNewer();
        return AccessPreset.fromWire(prefs.getString(KEY_PROFILE, AccessPreset.BALANCED.wire));
    }

    public void applyPreset(AccessPreset preset) {
        if (preset == null) preset = AccessPreset.BALANCED;
        SharedPreferences.Editor ed = prefs.edit();
        ed.putString(KEY_PROFILE, preset.wire);
        Map<CapabilityScope, AccessMode> defaults = defaultsForPreset(preset);
        for (CapabilityScope scope : CapabilityScope.values()) {
            AccessMode mode = defaults.get(scope);
            if (mode == null) mode = scope.balancedDefault;
            ed.putString(KEY_SCOPE_PREFIX + scope.key, mode.wire);
        }
        ed.apply();
        syncPolicyFile();
        recordAudit("policy", "Preset applied: " + preset.label, "allowed");
    }

    public AccessMode getMode(CapabilityScope scope) {
        if (scope == null) return AccessMode.DENY;
        syncPolicyFromDiskIfNewer();
        String raw = prefs.getString(KEY_SCOPE_PREFIX + scope.key, null);
        return AccessMode.fromWire(raw, scope.balancedDefault);
    }

    /** Sync policy changes written on disk by coding agents via {@code xyzide-assist permissions set}. */
    public void syncPolicyFromDiskIfNewer() {
        File newest = null;
        long maxMtime = -1L;
        for (File f : CLIAgentManager.getCandidateXyzideFiles("assistant_permissions.json")) {
            if (f.isFile() && f.lastModified() >= maxMtime) {
                maxMtime = f.lastModified();
                newest = f;
            }
        }
        if (newest == null) return;
        long saved = prefs.getLong(KEY_POLICY_MTIME, -1L);
        if (maxMtime == saved) return;
        try {
            String raw = PersonalAssistantManager.readSmallText(newest);
            Map<String, Object> map = OpenCodeLink.MiniJson.asMap(OpenCodeLink.MiniJson.parse(raw));
            if (map != null) {
                SharedPreferences.Editor ed = prefs.edit();
                String profile = OpenCodeLink.MiniJson.str(map, "profile");
                if (profile != null && !profile.isEmpty()) {
                    ed.putString(KEY_PROFILE, profile);
                }
                Map<String, Object> scopes = OpenCodeLink.MiniJson.asMap(map.get("scopes"));
                if (scopes != null) {
                    for (CapabilityScope s : CapabilityScope.values()) {
                        String val = OpenCodeLink.MiniJson.str(scopes, s.key);
                        if (val != null) {
                            ed.putString(KEY_SCOPE_PREFIX + s.key, AccessMode.fromWire(val, s.balancedDefault).wire);
                        }
                    }
                }
                ed.putLong(KEY_POLICY_MTIME, maxMtime);
                ed.apply();
            }
        } catch (Exception ignored) {
        }
    }

    public void setMode(CapabilityScope scope, AccessMode mode) {
        if (scope == null || mode == null) return;
        prefs.edit()
                .putString(KEY_SCOPE_PREFIX + scope.key, mode.wire)
                .putString(KEY_PROFILE, detectMatchingPresetOrCustom(scope, mode))
                .apply();
        syncPolicyFile();
        recordAudit(scope.key, "Set to " + mode.label, mode == AccessMode.DENY ? "denied" : "allowed");
    }

    private String detectMatchingPresetOrCustom(CapabilityScope changed, AccessMode newMode) {
        for (AccessPreset preset : AccessPreset.values()) {
            Map<CapabilityScope, AccessMode> target = defaultsForPreset(preset);
            boolean allMatch = true;
            for (CapabilityScope s : CapabilityScope.values()) {
                AccessMode current = (s == changed) ? newMode : getMode(s);
                if (current != target.get(s)) {
                    allMatch = false;
                    break;
                }
            }
            if (allMatch) return preset.wire;
        }
        return "custom";
    }

    public Map<CapabilityScope, AccessMode> getAllModes() {
        Map<CapabilityScope, AccessMode> map = new EnumMap<>(CapabilityScope.class);
        for (CapabilityScope scope : CapabilityScope.values()) {
            map.put(scope, getMode(scope));
        }
        return map;
    }

    /** Pure policy table for each 1-tap preset (unit-testable). */
    public static Map<CapabilityScope, AccessMode> defaultsForPreset(AccessPreset preset) {
        Map<CapabilityScope, AccessMode> map = new EnumMap<>(CapabilityScope.class);
        for (CapabilityScope scope : CapabilityScope.values()) {
            if (preset == AccessPreset.POWER_USER) {
                map.put(scope, AccessMode.ALLOW);
            } else if (preset == AccessPreset.SAFE) {
                switch (scope) {
                    case BROWSER:
                    case MEMORY:
                        map.put(scope, AccessMode.ALLOW);
                        break;
                    case NOTIFICATIONS:
                        map.put(scope, AccessMode.ASK);
                        break;
                    default:
                        map.put(scope, AccessMode.DENY);
                        break;
                }
            } else {
                map.put(scope, scope.balancedDefault);
            }
        }
        return map;
    }

    public boolean isAllowedForBridge(CapabilityScope scope, boolean confirmRisky) {
        AccessMode mode = getMode(scope);
        if (mode == AccessMode.ALLOW) return true;
        if (mode == AccessMode.DENY) return false;
        // In ASK mode: allow non-destructive calls only when confirmRiskyActions is turned off.
        return !confirmRisky;
    }

    public static File getPolicyFile() {
        return new File(TermuxConstants.TERMUX_HOME_DIR_PATH, ".xyzide/assistant_permissions.json");
    }

    public static File getAuditLogFile() {
        return new File(TermuxConstants.TERMUX_HOME_DIR_PATH, ".xyzide/assistant_audit.log");
    }

    public String formatPolicyJson() {
        return formatPolicyJson(prefs.getString(KEY_PROFILE, AccessPreset.BALANCED.wire), getAllModes());
    }

    /** Pure JSON serializer for capability policies (unit-testable). */
    public static String formatPolicyJson(String profile, Map<CapabilityScope, AccessMode> modes) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"profile\":").append(OpenCodeLink.MiniJson.quote(profile == null ? "balanced" : profile));
        sb.append(",\"scopes\":{");
        CapabilityScope[] all = CapabilityScope.values();
        for (int i = 0; i < all.length; i++) {
            CapabilityScope s = all[i];
            AccessMode m = (modes != null && modes.get(s) != null) ? modes.get(s) : s.balancedDefault;
            if (i > 0) sb.append(',');
            sb.append(OpenCodeLink.MiniJson.quote(s.key)).append(':').append(OpenCodeLink.MiniJson.quote(m.wire));
        }
        sb.append("}}");
        return sb.toString();
    }

    public void syncPolicyFile() {
        File primary = getPolicyFile();
        String json = formatPolicyJson();
        writeSmallFile(primary, json);
        for (File f : CLIAgentManager.getCandidateXyzideFiles("assistant_permissions.json")) {
            if (!f.equals(primary) && f.isFile()) {
                writeSmallFile(f, json);
            }
        }
        if (primary.isFile()) {
            prefs.edit().putLong(KEY_POLICY_MTIME, primary.lastModified()).apply();
        }
    }

    public synchronized void recordAudit(String scope, String action, String decision) {
        String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
        String line = stamp + " | " + sanitizeAuditField(decision).toUpperCase(Locale.US)
                + " | " + sanitizeAuditField(scope)
                + " | " + sanitizeAuditField(action);
        List<String> lines = readAuditLines();
        lines.add(line);
        if (lines.size() > MAX_AUDIT_LINES) {
            lines = lines.subList(lines.size() - MAX_AUDIT_LINES, lines.size());
        }
        StringBuilder sb = new StringBuilder();
        for (String l : lines) {
            sb.append(l).append('\n');
        }
        writeSmallFile(getAuditLogFile(), sb.toString());
    }

    private static String sanitizeAuditField(String value) {
        if (value == null) return "";
        return value.replace('\r', ' ').replace('\n', ' ').replace('|', '/').trim();
    }

    public List<String> readAuditLines() {
        File logFile = getAuditLogFile();
        List<String> lines = new ArrayList<>();
        if (!logFile.isFile()) return lines;
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(logFile), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.trim().isEmpty()) {
                    lines.add(line);
                }
            }
        } catch (Exception ignored) {
        }
        return lines;
    }

    public String getAuditLogPreview() {
        List<String> lines = readAuditLines();
        if (lines.isEmpty()) {
            return "No permission actions logged yet.";
        }
        List<String> reversed = new ArrayList<>(lines);
        Collections.reverse(reversed);
        StringBuilder sb = new StringBuilder();
        int count = Math.min(reversed.size(), 40);
        for (int i = 0; i < count; i++) {
            sb.append(reversed.get(i)).append('\n');
        }
        return sb.toString().trim();
    }

    public void clearAuditLog() {
        File f = getAuditLogFile();
        if (f.exists()) {
            f.delete();
        }
    }

    // ------------------------------------------------------------------
    // Android System Permissions
    // ------------------------------------------------------------------

    public List<OsPermissionStatus> checkOsPermissions() {
        List<OsPermissionStatus> list = new ArrayList<>();
        for (OsPermission p : OsPermission.values()) {
            list.add(new OsPermissionStatus(p, isOsPermissionGranted(p)));
        }
        return list;
    }

    public boolean isOsPermissionGranted(OsPermission perm) {
        switch (perm) {
            case ALL_FILES:
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    return Environment.isExternalStorageManager();
                }
                return ContextCompat.checkSelfPermission(context,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
            case NOTIFICATIONS:
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    return ContextCompat.checkSelfPermission(context,
                            Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
                }
                return true;
            case BATTERY_UNRESTRICTED:
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
                    return pm != null && pm.isIgnoringBatteryOptimizations(context.getPackageName());
                }
                return true;
            case INSTALL_PACKAGES:
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    return context.getPackageManager().canRequestPackageInstalls();
                }
                return true;
            case ACCESSIBILITY:
                return AgentAccessibilityService.isConnected() || isAccessibilityEnabledInSettings(context);
            case OVERLAY:
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    return Settings.canDrawOverlays(context);
                }
                return true;
            case USAGE_ACCESS:
                return hasUsageStatsPermission(context);
            case CAMERA:
                return ContextCompat.checkSelfPermission(context,
                        Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
            default:
                return false;
        }
    }

    private static boolean hasUsageStatsPermission(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return true;
        try {
            AppOpsManager appOps = (AppOpsManager) context.getSystemService(Context.APP_OPS_SERVICE);
            if (appOps == null) return false;
            int mode = appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(), context.getPackageName());
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean isAccessibilityEnabledInSettings(Context context) {
        try {
            String enabled = Settings.Secure.getString(
                    context.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (TextUtils.isEmpty(enabled)) return false;
            String pkg = context.getPackageName();
            TextUtils.SimpleStringSplitter splitter = new TextUtils.SimpleStringSplitter(':');
            splitter.setString(enabled);
            while (splitter.hasNext()) {
                ComponentName cn = ComponentName.unflattenFromString(splitter.next());
                if (cn != null && pkg.equals(cn.getPackageName())
                        && AgentAccessibilityService.class.getName().equals(cn.getClassName())) {
                    return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    /** Build an Intent to request or open Settings for the given OS permission. */
    public Intent buildGrantIntent(OsPermission perm) {
        Uri pkgUri = Uri.parse("package:" + context.getPackageName());
        switch (perm) {
            case ALL_FILES:
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    return new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkgUri);
                }
                return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri);
            case NOTIFICATIONS:
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
                    i.putExtra(Settings.EXTRA_APP_PACKAGE, context.getPackageName());
                    return i;
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    Intent i = new Intent("android.settings.APP_NOTIFICATION_SETTINGS");
                    i.putExtra("app_package", context.getPackageName());
                    i.putExtra("app_uid", context.getApplicationInfo().uid);
                    return i;
                }
                return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri);
            case BATTERY_UNRESTRICTED:
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    return new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri);
                }
                return new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
            case ACCESSIBILITY:
                return new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
            case INSTALL_PACKAGES:
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    return new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, pkgUri);
                }
                return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri);
            case OVERLAY:
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    return new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri);
                }
                return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri);
            case USAGE_ACCESS:
                return new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS);
            default:
                return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri);
        }
    }

    /**
     * Launch the native runtime dialog or Settings screen for {@code perm}, guaranteeing
     * that Notification Settings opens reliably when runtime dialogs are suppressed.
     */
    public void launchOsPermissionGrant(Activity activity, OsPermission perm,
                                        int runtimeReqCode, boolean forceSettingsForNotif) {
        if (activity == null || perm == null) return;
        if (perm == OsPermission.NOTIFICATIONS && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            boolean alreadyAsked = prefs.getBoolean("asked_notif_runtime_v1", false);
            if (!forceSettingsForNotif && !alreadyAsked
                    && ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                prefs.edit().putBoolean("asked_notif_runtime_v1", true).apply();
                activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, runtimeReqCode);
                return;
            }
        }
        if (perm == OsPermission.CAMERA
                && ContextCompat.checkSelfPermission(activity, Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(new String[]{Manifest.permission.CAMERA}, runtimeReqCode);
            return;
        }
        if (perm == OsPermission.ALL_FILES && Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            List<String> legacy = new ArrayList<>();
            if (ContextCompat.checkSelfPermission(activity, Manifest.permission.READ_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED) {
                legacy.add(Manifest.permission.READ_EXTERNAL_STORAGE);
            }
            if (ContextCompat.checkSelfPermission(activity, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED) {
                legacy.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            }
            if (!legacy.isEmpty()) {
                activity.requestPermissions(legacy.toArray(new String[0]), runtimeReqCode);
                return;
            }
        }
        if (perm == OsPermission.ACCESSIBILITY) {
            Toast.makeText(activity,
                    "Turn ON 'Xyz.IDE Agent Accessibility' in Accessibility settings.",
                    Toast.LENGTH_LONG).show();
        }
        try {
            Intent intent = buildGrantIntent(perm);
            if (intent.resolveActivity(activity.getPackageManager()) != null) {
                activity.startActivity(intent);
                return;
            }
        } catch (Exception ignored) {
        }
        if (perm == OsPermission.ALL_FILES && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                activity.startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                return;
            } catch (Exception ignored) {
            }
        }
        try {
            Intent fallback = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + activity.getPackageName()));
            activity.startActivity(fallback);
        } catch (Exception e) {
            Toast.makeText(activity, "Open Android Settings to grant " + perm.title, Toast.LENGTH_LONG).show();
        }
    }

    public boolean areRequiredOsPermissionsGranted() {
        for (OsPermission p : OsPermission.values()) {
            if (p.required && !isOsPermissionGranted(p)) {
                return false;
            }
        }
        return true;
    }

    public boolean isOptionalDeclined(OsPermission perm) {
        return perm != null && prefs.getBoolean("os_declined_" + perm.name(), false);
    }

    public void setOptionalDeclined(OsPermission perm, boolean declined) {
        if (perm == null) return;
        prefs.edit().putBoolean("os_declined_" + perm.name(), declined).apply();
    }

    private static void writeSmallFile(File file, String content) {
        if (file == null) return;
        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            try (FileOutputStream fos = new FileOutputStream(file)) {
                fos.write((content == null ? "" : content).getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
    }
}
