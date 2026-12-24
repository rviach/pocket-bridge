package dev.codexpocket.bridge;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class PocketAccessibilityService extends AccessibilityService {
    private static volatile PocketAccessibilityService instance;
    private boolean autoConfirmRunning;

    static boolean isEnabled(Context context) {
        try {
            ComponentName component = new ComponentName(context, PocketAccessibilityService.class);
            String enabled = Settings.Secure.getString(context.getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled == null) return false;
            String full = component.flattenToString();
            String shortName = component.flattenToShortString();
            for (String item : enabled.split(":")) {
                if (item.equalsIgnoreCase(full) || item.equalsIgnoreCase(shortName)) return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    static PocketAccessibilityService get() {
        return instance;
    }

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        try { startForegroundService(new Intent(this, BridgeService.class)); } catch (Throwable ignored) {}
        try {
            AccessibilityServiceInfo info = getServiceInfo();
            if (info != null) {
                info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                    | AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                    | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
                setServiceInfo(info);
            }
        } catch (Exception ignored) {}
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}

    @Override public void onInterrupt() {}

    @Override public void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }

    private <T> T onMain(Callable<T> action, T fallback) {
        final Object lock = new Object();
        final Object[] result = new Object[1];
        final boolean[] done = new boolean[1];
        Handler handler = new Handler(Looper.getMainLooper());
        handler.post(() -> {
            try { result[0] = action.call(); } catch (Throwable ignored) {}
            synchronized (lock) {
                done[0] = true;
                lock.notifyAll();
            }
        });
        synchronized (lock) {
            long deadline = System.currentTimeMillis() + 4000L;
            while (!done[0]) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) break;
                try { lock.wait(remaining); } catch (InterruptedException ignored) { break; }
            }
        }
        if (!done[0] || result[0] == null) return fallback;
        //noinspection unchecked
        return (T) result[0];
    }

    boolean tap(final float x, final float y) {
        Boolean result = onMain(() -> {
            Path path = new Path();
            path.moveTo(x, y);
            android.accessibilityservice.GestureDescription.StrokeDescription stroke =
                new android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 60);
            return dispatchGesture(
                new android.accessibilityservice.GestureDescription.Builder().addStroke(stroke).build(), null, null);
        }, Boolean.FALSE);
        return Boolean.TRUE.equals(result);
    }

    boolean swipe(final float x1, final float y1, final float x2, final float y2, final long duration) {
        final long safeDuration = Math.max(50L, Math.min(duration, 10000L));
        Boolean result = onMain(() -> {
            Path path = new Path();
            path.moveTo(x1, y1);
            path.lineTo(x2, y2);
            android.accessibilityservice.GestureDescription.StrokeDescription stroke =
                new android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, safeDuration);
            return dispatchGesture(
                new android.accessibilityservice.GestureDescription.Builder().addStroke(stroke).build(), null, null);
        }, Boolean.FALSE);
        return Boolean.TRUE.equals(result);
    }

    boolean setText(final String text) {
        Boolean result = onMain(() -> {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return false;
            AccessibilityNodeInfo target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (target == null || !target.isEditable()) target = findEditable(root, 0);
            if (target == null) return false;
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text == null ? "" : text);
            return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        }, Boolean.FALSE);
        return Boolean.TRUE.equals(result);
    }

    private AccessibilityNodeInfo findEditable(AccessibilityNodeInfo node, int depth) {
        if (node == null || depth > 40) return null;
        if (node.isEditable()) return node;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo found = findEditable(node.getChild(i), depth + 1);
            if (found != null) return found;
        }
        return null;
    }

    boolean key(final String key) {
        final String name = key == null ? "" : key.trim().toLowerCase(Locale.ROOT);
        Boolean result = onMain(() -> {
            switch (name) {
                case "back": return performGlobalAction(GLOBAL_ACTION_BACK);
                case "home": return performGlobalAction(GLOBAL_ACTION_HOME);
                case "recents":
                case "recent": return performGlobalAction(GLOBAL_ACTION_RECENTS);
                case "notifications":
                case "notification": return performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS);
                case "quick_settings":
                case "quicksettings": return performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS);
                case "power_dialog":
                case "power": return performGlobalAction(GLOBAL_ACTION_POWER_DIALOG);
                case "enter":
                case "done":
                case "ime_enter": {
                    AccessibilityNodeInfo root = getRootInActiveWindow();
                    if (root == null) return false;
                    AccessibilityNodeInfo focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                    if (focused == null) focused = findEditable(root, 0);
                    if (focused == null) return false;
                    return focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
                }
                default: return false;
            }
        }, Boolean.FALSE);
        return Boolean.TRUE.equals(result);
    }

    JSONObject dumpTree() {
        JSONObject result = onMain(() -> {
            JSONObject out = new JSONObject();
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                out.put("ok", false);
                out.put("error", "No active window (is Accessibility enabled?)");
                return out;
            }
            JSONArray nodes = new JSONArray();
            int[] count = new int[]{0};
            collect(root, 0, nodes, count);
            out.put("ok", true);
            out.put("package", root.getPackageName() == null ? "" : root.getPackageName().toString());
            out.put("count", nodes.length());
            out.put("nodes", nodes);
            return out;
        }, null);
        if (result == null) {
            JSONObject error = new JSONObject();
            try { error.put("ok", false).put("error", "UI tree timed out"); } catch (Exception ignored) {}
            return error;
        }
        return result;
    }

    private void collect(AccessibilityNodeInfo node, int depth, JSONArray out, int[] count) {
        if (node == null || depth > 45 || count[0] >= 1800) return;
        count[0]++;
        try {
            JSONObject item = new JSONObject();
            CharSequence text = node.getText();
            CharSequence desc = node.getContentDescription();
            if (!TextUtils.isEmpty(text)) item.put("text", text.toString());
            if (!TextUtils.isEmpty(desc)) item.put("desc", desc.toString());
            if (!TextUtils.isEmpty(node.getClassName())) item.put("class", node.getClassName().toString());
            if (!TextUtils.isEmpty(node.getPackageName())) item.put("pkg", node.getPackageName().toString());
            if (!TextUtils.isEmpty(node.getViewIdResourceName())) item.put("id", node.getViewIdResourceName());
            Rect bounds = new Rect();
            node.getBoundsInScreen(bounds);
            item.put("bounds", new JSONArray().put(bounds.left).put(bounds.top).put(bounds.right).put(bounds.bottom));
            item.put("clickable", node.isClickable());
            item.put("editable", node.isEditable());
            item.put("scrollable", node.isScrollable());
            item.put("focused", node.isFocused());
            item.put("enabled", node.isEnabled());
            item.put("visible", node.isVisibleToUser());
            out.put(item);
        } catch (Exception ignored) {}
        for (int i = 0; i < node.getChildCount(); i++) {
            collect(node.getChild(i), depth + 1, out, count);
        }
    }

    JSONObject clickText(String text, boolean exact, String packageFilter) {
        final String needle = text == null ? "" : text.trim().toLowerCase(Locale.ROOT);
        final String pkgFilter = packageFilter == null ? "" : packageFilter.trim().toLowerCase(Locale.ROOT);
        JSONObject result = onMain(() -> {
            JSONObject out = new JSONObject();
            if (needle.isEmpty()) return out.put("ok", false).put("error", "text is required");
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return out.put("ok", false).put("error", "No active window");
            AccessibilityNodeInfo target = findText(root, needle, exact, pkgFilter, 0);
            if (target == null) return out.put("ok", false).put("error", "Text not found on screen");
            Rect bounds = new Rect();
            target.getBoundsInScreen(bounds);
            AccessibilityNodeInfo clickable = target;
            for (int i = 0; i < 6 && clickable != null && !clickable.isClickable(); i++) {
                clickable = clickable.getParent();
            }
            boolean clicked;
            if (clickable != null && clickable.isClickable()) {
                clicked = clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                if (!clicked) {
                    Rect cb = new Rect();
                    clickable.getBoundsInScreen(cb);
                    float x = (cb.left + cb.right) / 2f;
                    float y = (cb.top + cb.bottom) / 2f;
                    Path path = new Path();
                    path.moveTo(x, y);
                    clicked = dispatchGesture(new android.accessibilityservice.GestureDescription.Builder()
                        .addStroke(new android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 60))
                        .build(), null, null);
                    out.put("x", x).put("y", y);
                }
            } else {
                float x = (bounds.left + bounds.right) / 2f;
                float y = (bounds.top + bounds.bottom) / 2f;
                Path path = new Path();
                path.moveTo(x, y);
                clicked = dispatchGesture(new android.accessibilityservice.GestureDescription.Builder()
                    .addStroke(new android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 60))
                    .build(), null, null);
                out.put("x", x).put("y", y);
            }
            if (!clicked) return out.put("ok", false).put("error", "Click action was not accepted");
            out.put("ok", true);
            out.put("bounds", new JSONArray().put(bounds.left).put(bounds.top).put(bounds.right).put(bounds.bottom));
            if (!TextUtils.isEmpty(target.getText())) out.put("matchedText", target.getText().toString());
            if (!TextUtils.isEmpty(target.getContentDescription())) out.put("matchedDesc", target.getContentDescription().toString());
            return out;
        }, null);
        if (result == null) {
            JSONObject error = new JSONObject();
            try { error.put("ok", false).put("error", "Click timed out"); } catch (Exception ignored) {}
            return error;
        }
        return result;
    }

    private AccessibilityNodeInfo findText(AccessibilityNodeInfo node, String needle, boolean exact, String pkgFilter, int depth) {
        if (node == null || depth > 45) return null;
        String pkg = node.getPackageName() == null ? "" : node.getPackageName().toString().toLowerCase(Locale.ROOT);
        boolean packageOk = pkgFilter.isEmpty() || pkg.contains(pkgFilter);
        if (packageOk) {
            String text = node.getText() == null ? "" : node.getText().toString();
            String desc = node.getContentDescription() == null ? "" : node.getContentDescription().toString();
            String combined = (text + " " + desc).trim().toLowerCase(Locale.ROOT);
            boolean matches = exact && !needle.isEmpty()
                ? (text.equalsIgnoreCase(needle) || desc.equalsIgnoreCase(needle))
                : combined.contains(needle);
            if (matches && node.isVisibleToUser()) return node;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo found = findText(node.getChild(i), needle, exact, pkgFilter, depth + 1);
            if (found != null) return found;
        }
        return null;
    }

    byte[] screenshotPng() throws Exception {
        final CountDownLatch latch = new CountDownLatch(1);
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        final int[] failure = new int[]{0};
        Handler handler = new Handler(Looper.getMainLooper());
        handler.post(() -> {
            try {
                takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
                    @Override public void onSuccess(ScreenshotResult screenshot) {
                        try {
                            HardwareBuffer buffer = screenshot.getHardwareBuffer();
                            Bitmap hardwareBitmap = Bitmap.wrapHardwareBuffer(buffer, screenshot.getColorSpace());
                            if (hardwareBitmap != null) {
                                Bitmap bitmap = hardwareBitmap.copy(Bitmap.Config.ARGB_8888, false);
                                if (bitmap != null) bitmap.compress(Bitmap.CompressFormat.PNG, 100, output);
                            }
                            if (buffer != null) buffer.close();
                        } catch (Throwable ignored) {}
                        finally { latch.countDown(); }
                    }

                    @Override public void onFailure(int errorCode) {
                        failure[0] = errorCode;
                        latch.countDown();
                    }
                });
            } catch (Throwable error) {
                failure[0] = -1;
                latch.countDown();
            }
        });
        if (!latch.await(6, TimeUnit.SECONDS)) throw new Exception("Screenshot timed out");
        if (output.size() == 0) throw new Exception("Screenshot failed" + (failure[0] != 0 ? " (" + failure[0] + ")" : ""));
        return output.toByteArray();
    }

    void startAutoConfirmInstall() {
        if (autoConfirmRunning) return;
        autoConfirmRunning = true;
        final Handler handler = new Handler(Looper.getMainLooper());
        final int[] attempts = new int[]{0};
        handler.post(new Runnable() {
            @Override public void run() {
                if (!autoConfirmRunning || attempts[0]++ > 120) {
                    autoConfirmRunning = false;
                    return;
                }
                try {
                    AccessibilityNodeInfo root = getRootInActiveWindow();
                    if (root != null) {
                        String pkg = root.getPackageName() == null ? "" : root.getPackageName().toString().toLowerCase(Locale.ROOT);
                        if (pkg.contains("packageinstaller") || pkg.contains("installer")) {
                            String[] labels = {"install", "встановити", "update", "оновити", "install anyway", "встановити все одно", "continue", "продовжити", "ok", "гаразд"};
                            AccessibilityNodeInfo button = findButton(root, labels, 0);
                            if (button != null) {
                                if (button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                                    autoConfirmRunning = false;
                                    return;
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {}
                handler.postDelayed(this, 450);
            }
        });
    }

    private AccessibilityNodeInfo findButton(AccessibilityNodeInfo node, String[] labels, int depth) {
        if (node == null || depth > 45) return null;
        String text = node.getText() == null ? "" : node.getText().toString().trim().toLowerCase(Locale.ROOT);
        String desc = node.getContentDescription() == null ? "" : node.getContentDescription().toString().trim().toLowerCase(Locale.ROOT);
        for (String label : labels) {
            if (text.equals(label) || desc.equals(label)) return node;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo found = findButton(node.getChild(i), labels, depth + 1);
            if (found != null) return found;
        }
        return null;
    }
}
