package com.termux.app.assistant;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Accessibility Service for Xyz.IDE Coding Agents &amp; Personal AI Assistant.
 *
 * <p>Enabled explicitly by the user in Android Accessibility settings and strictly gated
 * by {@link AssistantPermissionManager.CapabilityScope#ACCESSIBILITY} in {@link AssistantBridgeServer}.</p>
 */
public class AgentAccessibilityService extends AccessibilityService {

    private static volatile AgentAccessibilityService instance;
    private static volatile String lastPackageName = "";

    public static boolean isConnected() {
        return instance != null;
    }

    public static AgentAccessibilityService getInstance() {
        return instance;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event != null && event.getPackageName() != null) {
            lastPackageName = event.getPackageName().toString();
        }
    }

    @Override
    public void onInterrupt() {
        // No-op
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        if (instance == this) {
            instance = null;
        }
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        if (instance == this) {
            instance = null;
        }
        super.onDestroy();
    }

    private AccessibilityNodeInfo resolveActiveRoot() {
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root != null) {
                CharSequence pkg = root.getPackageName();
                if (pkg != null && pkg.length() > 0) {
                    lastPackageName = pkg.toString();
                }
                return root;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                List<android.view.accessibility.AccessibilityWindowInfo> windows = getWindows();
                if (windows != null) {
                    for (android.view.accessibility.AccessibilityWindowInfo w : windows) {
                        if (w == null) continue;
                        if (w.getType() == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) {
                            AccessibilityNodeInfo r = w.getRoot();
                            if (r != null) {
                                CharSequence pkg = r.getPackageName();
                                if (pkg != null && pkg.length() > 0) {
                                    lastPackageName = pkg.toString();
                                }
                                return r;
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    public String dumpScreenSummary() {
        StringBuilder sb = new StringBuilder();
        try {
            AccessibilityNodeInfo root = resolveActiveRoot();
            sb.append("package: ").append(lastPackageName == null ? "" : lastPackageName).append('\n');
            if (root == null) {
                sb.append("(no active window root)");
                return sb.toString();
            }
            List<String> lines = new ArrayList<>();
            collectNodes(root, lines, 55, 0);
            for (String line : lines) {
                sb.append(line).append('\n');
            }
            if (lines.isEmpty()) {
                sb.append("(window has no visible text or clickable nodes)");
            }
        } catch (Throwable t) {
            sb.append("(screen read error: ").append(t.getClass().getSimpleName()).append(')');
        }
        return sb.toString().trim();
    }

    private static void collectNodes(AccessibilityNodeInfo node, List<String> out, int limit, int depth) {
        if (node == null || out.size() >= limit || depth > 18) return;
        try {
            CharSequence text = node.getText();
            CharSequence desc = node.getContentDescription();
            boolean clickable = node.isClickable();
            boolean editable = node.isEditable();
            String label = !isEmpty(text) ? text.toString().trim()
                    : (!isEmpty(desc) ? desc.toString().trim() : "");
            if (label.length() > 140) {
                label = label.substring(0, 140) + "…";
            }
            if (!label.isEmpty() || clickable || editable) {
                Rect r = new Rect();
                node.getBoundsInScreen(r);
                String tag = editable ? "[input]" : (clickable ? "[btn]" : "[txt]");
                out.add(tag + " " + label + " @(" + r.centerX() + "," + r.centerY() + ")");
            }
            int count = node.getChildCount();
            for (int i = 0; i < count && out.size() < limit; i++) {
                collectNodes(node.getChild(i), out, limit, depth + 1);
            }
        } catch (Throwable ignored) {
        }
    }

    public boolean tapByTextOrCoords(String targetText, int x, int y) {
        try {
            if (targetText != null && !targetText.trim().isEmpty()) {
                AccessibilityNodeInfo root = resolveActiveRoot();
                if (root != null) {
                    AccessibilityNodeInfo match = findNodeByText(root, targetText.trim().toLowerCase(Locale.US), 0);
                    if (match != null) {
                        if (clickNodeOrParent(match)) {
                            return true;
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                            Rect r = new Rect();
                            match.getBoundsInScreen(r);
                            if (r.centerX() > 0 && r.centerY() > 0) {
                                return dispatchTapAt(r.centerX(), r.centerY());
                            }
                        }
                    }
                }
            }
            if (x >= 0 && y >= 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                return dispatchTapAt(x, y);
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private boolean dispatchTapAt(int x, int y) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false;
        Path p = new Path();
        p.moveTo(x, y);
        GestureDescription.StrokeDescription stroke = new GestureDescription.StrokeDescription(p, 0, 50);
        return dispatchGesture(new GestureDescription.Builder().addStroke(stroke).build(), null, null);
    }

    public boolean typeIntoFocused(String text) {
        try {
            AccessibilityNodeInfo root = resolveActiveRoot();
            if (root == null) return false;
            AccessibilityNodeInfo focus = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (focus == null) focus = findFirstEditable(root, 0);
            if (focus == null) return false;
            focus.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text == null ? "" : text);
            return focus.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static String getLastPackageName() {
        return lastPackageName;
    }

    public boolean performGlobalNav(String action) {
        if (action == null) return false;
        switch (action.trim().toLowerCase(Locale.US)) {
            case "back": return performGlobalAction(GLOBAL_ACTION_BACK);
            case "home": return performGlobalAction(GLOBAL_ACTION_HOME);
            case "recents": return performGlobalAction(GLOBAL_ACTION_RECENTS);
            case "notifications": return performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS);
            default: return false;
        }
    }

    public boolean performScroll(String direction) {
        String dir = direction == null ? "down" : direction.trim().toLowerCase(Locale.US);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            int w = Math.max(300, dm.widthPixels);
            int h = Math.max(400, dm.heightPixels);
            float sx = w * 0.5f;
            float sy = h * 0.5f;
            float ex = sx;
            float ey = sy;
            switch (dir) {
                case "up":
                    sy = h * 0.30f;
                    ey = h * 0.72f;
                    break;
                case "left":
                    sx = w * 0.25f;
                    ex = w * 0.78f;
                    break;
                case "right":
                    sx = w * 0.78f;
                    ex = w * 0.25f;
                    break;
                default: // "down" scrolls content downward (finger swipes up)
                    sy = h * 0.72f;
                    ey = h * 0.28f;
                    break;
            }
            Path p = new Path();
            p.moveTo(sx, sy);
            p.lineTo(ex, ey);
            GestureDescription.StrokeDescription stroke = new GestureDescription.StrokeDescription(p, 0, 280);
            if (dispatchGesture(new GestureDescription.Builder().addStroke(stroke).build(), null, null)) {
                return true;
            }
        }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null) {
            AccessibilityNodeInfo scrollable = findFirstScrollable(root);
            if (scrollable != null) {
                int action = "up".equals(dir) || "left".equals(dir)
                        ? AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                        : AccessibilityNodeInfo.ACTION_SCROLL_FORWARD;
                return scrollable.performAction(action);
            }
        }
        return false;
    }

    private static AccessibilityNodeInfo findFirstScrollable(AccessibilityNodeInfo node) {
        if (node == null) return null;
        if (node.isScrollable()) return node;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo found = findFirstScrollable(node.getChild(i));
            if (found != null) return found;
        }
        return null;
    }

    private static AccessibilityNodeInfo findNodeByText(AccessibilityNodeInfo node, String needle, int depth) {
        if (node == null || depth > 20) return null;
        try {
            if (!isEmpty(node.getText()) && node.getText().toString().toLowerCase(Locale.US).contains(needle)) {
                return node;
            }
            if (!isEmpty(node.getContentDescription())
                    && node.getContentDescription().toString().toLowerCase(Locale.US).contains(needle)) {
                return node;
            }
            int count = node.getChildCount();
            for (int i = 0; i < count; i++) {
                AccessibilityNodeInfo found = findNodeByText(node.getChild(i), needle, depth + 1);
                if (found != null) return found;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static AccessibilityNodeInfo findFirstEditable(AccessibilityNodeInfo node, int depth) {
        if (node == null || depth > 20) return null;
        try {
            if (node.isEditable()) return node;
            int count = node.getChildCount();
            for (int i = 0; i < count; i++) {
                AccessibilityNodeInfo found = findFirstEditable(node.getChild(i), depth + 1);
                if (found != null) return found;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean clickNodeOrParent(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo cur = node;
        int depth = 0;
        while (cur != null && depth++ < 6) {
            if (cur.isClickable() && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true;
            }
            cur = cur.getParent();
        }
        return false;
    }

    private static boolean isEmpty(CharSequence cs) {
        return cs == null || cs.length() == 0;
    }
}
