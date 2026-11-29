package com.termux.app.assistant;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.widget.Toast;

import androidx.core.content.ContextCompat;

import com.termux.app.terminal.OpenCodeLink;

import java.util.Locale;
import java.util.Map;

/**
 * A small, main-app bridge adaptation of selected Termux:API operations.
 *
 * <p>Upstream source: https://github.com/termux/termux-api (GPL-3.0-or-later).
 * This intentionally does not implement the upstream add-on's broadcast/socket protocol: it
 * executes inside Xyz.IDE and can therefore be protected by AssistantPermissionManager.
 * See THIRD_PARTY_NOTICES.md for the source files and attribution.</p>
 */
final class TermuxApiCompat {

    static final class Result {
        final boolean ok;
        final String json;

        Result(boolean ok, String json) {
            this.ok = ok;
            this.json = json;
        }
    }

    private TermuxApiCompat() {
    }

    static AssistantPermissionManager.CapabilityScope scopeFor(String action) {
        if (action == null) return null;
        switch (action.trim().toLowerCase(Locale.US)) {
            case "battery-status":
            case "wifi-connectioninfo":
            case "volume":
            case "torch":
                return AssistantPermissionManager.CapabilityScope.INTENTS;
            case "toast":
            case "vibrate":
                return AssistantPermissionManager.CapabilityScope.NOTIFICATIONS;
            default:
                return null;
        }
    }

    static Result execute(Context context, String action, Map<String, Object> args) {
        String normalized = action == null ? "" : action.trim().toLowerCase(Locale.US);
        try {
            switch (normalized) {
                case "battery-status":
                    return batteryStatus(context);
                case "wifi-connectioninfo":
                    return wifiConnectionInfo(context);
                case "volume":
                    return volume(context, args);
                case "torch":
                    return torch(context, boolField(args, "enabled", false));
                case "toast":
                    return toast(context, stringField(args, "message", ""), boolField(args, "long", false));
                case "vibrate":
                    return vibrate(context, intField(args, "duration", 300));
                default:
                    return error("unsupported_termux_api_action");
            }
        } catch (SecurityException e) {
            return error("android_permission_required");
        } catch (Exception e) {
            return error("termux_api_failed");
        }
    }

    private static Result batteryStatus(Context context) {
        Intent battery = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (battery == null) return error("battery_status_unavailable");
        int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        int percent = level < 0 || scale <= 0 ? -1 : Math.round(level * 100f / scale);
        int status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN);
        int plugged = battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
        int health = battery.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN);
        int temperature = battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0);
        return ok("{\"percentage\":" + percent
                + ",\"status\":" + status
                + ",\"health\":" + health
                + ",\"plugged\":" + plugged
                + ",\"temperature\":" + (temperature / 10f)
                + ",\"charging\":" + (plugged != 0) + "}");
    }

    @SuppressWarnings("deprecation")
    private static Result wifiConnectionInfo(Context context) {
        WifiManager wifi = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wifi == null) return error("wifi_unavailable");
        WifiInfo info = wifi.getConnectionInfo();
        if (info == null) return error("wifi_connection_unavailable");
        return ok("{\"ssid\":" + quote(info.getSSID())
                + ",\"bssid\":" + quote(info.getBSSID())
                + ",\"ip\":" + quote(ipAddress(info.getIpAddress()))
                + ",\"link_speed_mbps\":" + info.getLinkSpeed()
                + ",\"rssi\":" + info.getRssi()
                + ",\"frequency_mhz\":" + info.getFrequency()
                + ",\"network_id\":" + info.getNetworkId() + "}");
    }

    private static Result volume(Context context, Map<String, Object> args) {
        AudioManager audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (audio == null) return error("audio_unavailable");
        String streamName = stringField(args, "stream", "music").toLowerCase(Locale.US);
        int stream = streamFor(streamName);
        if (stream < 0) return error("invalid_stream");
        boolean set = args != null && args.containsKey("volume");
        if (set) {
            int requested = intField(args, "volume", audio.getStreamVolume(stream));
            int clamped = Math.max(0, Math.min(audio.getStreamMaxVolume(stream), requested));
            audio.setStreamVolume(stream, clamped, 0);
        }
        return ok("{\"stream\":" + quote(streamName)
                + ",\"volume\":" + audio.getStreamVolume(stream)
                + ",\"max_volume\":" + audio.getStreamMaxVolume(stream)
                + ",\"muted\":" + isMuted(audio, stream) + "}");
    }

    private static Result torch(Context context, boolean enabled) {
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            return error("camera_permission_required");
        }
        CameraManager manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
        if (manager == null) return error("torch_unavailable");
        try {
            for (String id : manager.getCameraIdList()) {
                Boolean flash = manager.getCameraCharacteristics(id)
                        .get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                if (Boolean.TRUE.equals(flash)) {
                    manager.setTorchMode(id, enabled);
                    return ok("{\"enabled\":" + enabled + "}");
                }
            }
        } catch (Exception ignored) {
            return error("torch_unavailable");
        }
        return error("torch_unavailable");
    }

    private static Result toast(Context context, String message, boolean longToast) {
        final String text = message == null ? "" : message;
        new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(context, text,
                longToast ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT).show());
        return ok("{\"shown\":true}");
    }

    @SuppressWarnings("deprecation")
    private static Result vibrate(Context context, int duration) {
        Vibrator vibrator = (Vibrator) context.getSystemService(Context.VIBRATOR_SERVICE);
        if (vibrator == null || !vibrator.hasVibrator()) return error("vibrator_unavailable");
        int safeDuration = Math.max(1, Math.min(10_000, duration));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createOneShot(safeDuration, VibrationEffect.DEFAULT_AMPLITUDE));
        } else {
            vibrator.vibrate(safeDuration);
        }
        return ok("{\"duration\":" + safeDuration + "}");
    }

    @SuppressWarnings("deprecation")
    private static boolean isMuted(AudioManager audio, int stream) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) return audio.isStreamMute(stream);
        return false;
    }

    private static int streamFor(String name) {
        switch (name) {
            case "alarm": return AudioManager.STREAM_ALARM;
            case "music": return AudioManager.STREAM_MUSIC;
            case "notification": return AudioManager.STREAM_NOTIFICATION;
            case "ring": return AudioManager.STREAM_RING;
            case "system": return AudioManager.STREAM_SYSTEM;
            case "call": return AudioManager.STREAM_VOICE_CALL;
            default: return -1;
        }
    }

    private static int intField(Map<String, Object> args, String key, int fallback) {
        if (args == null || args.get(key) == null) return fallback;
        Object value = args.get(key);
        if (value instanceof Number) return ((Number) value).intValue();
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static boolean boolField(Map<String, Object> args, String key, boolean fallback) {
        if (args == null || args.get(key) == null) return fallback;
        Object value = args.get(key);
        return value instanceof Boolean ? (Boolean) value : Boolean.parseBoolean(String.valueOf(value));
    }

    private static String stringField(Map<String, Object> args, String key, String fallback) {
        if (args == null || args.get(key) == null) return fallback;
        return String.valueOf(args.get(key));
    }

    private static String ipAddress(int address) {
        return (address & 0xff) + "." + ((address >> 8) & 0xff) + "."
                + ((address >> 16) & 0xff) + "." + ((address >> 24) & 0xff);
    }

    private static Result ok(String json) {
        return new Result(true, json);
    }

    private static Result error(String code) {
        return new Result(false, "{\"error\":" + quote(code) + "}");
    }

    private static String quote(String value) {
        return OpenCodeLink.MiniJson.quote(value == null ? "" : value);
    }
}
