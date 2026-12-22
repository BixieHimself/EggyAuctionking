package com.pixelsight.ai;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.view.accessibility.AccessibilityManager;

import java.util.List;

/** 悬浮窗、无障碍、屏幕录制三项运行权限的检查与跳转。 */
public final class AiPermissions {
    private AiPermissions() {}

    public static boolean hasOverlay(Context ctx) {
        if (ctx == null) return false;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) return Settings.canDrawOverlays(ctx);
            return true;
        } catch (Throwable e) { return false; }
    }

    public static boolean hasAccessibility(Context ctx) {
        if (ctx == null) return false;
        try {
            AccessibilityManager am = (AccessibilityManager) ctx.getSystemService(Context.ACCESSIBILITY_SERVICE);
            if (am == null) return false;
            if (!am.isEnabled()) return false;
            List<android.accessibilityservice.AccessibilityServiceInfo> list = am.getEnabledAccessibilityServiceList(
                    android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
            if (list == null) return false;
            for (android.accessibilityservice.AccessibilityServiceInfo info : list) {
                if (info != null && info.getResolveInfo() != null && info.getResolveInfo().serviceInfo != null) {
                    String pkg = info.getResolveInfo().serviceInfo.packageName;
                    if (pkg != null && (pkg.equals(ctx.getPackageName()) || pkg.startsWith("com.pixelsight"))) return true;
                }
            }
            // 也接受系统设置里已开启任意无障碍服务（部分 ROM 不返回列表）
            String enabled = Settings.Secure.getString(ctx.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            return enabled != null && (enabled.contains(ctx.getPackageName()) || enabled.contains("com.pixelsight"));
        } catch (Throwable e) { return false; }
    }

    public static boolean hasScreenCapture(Context ctx) {
        if (ctx == null) return false;
        try {
            return ctx.getSharedPreferences("pixelsight_ai", Context.MODE_PRIVATE).getBoolean("screen_capture_granted", false);
        } catch (Throwable e) { return false; }
    }

    public static void markScreenCaptureGranted(Context ctx, boolean granted) {
        if (ctx == null) return;
        try {
            ctx.getSharedPreferences("pixelsight_ai", Context.MODE_PRIVATE).edit()
                    .putBoolean("screen_capture_granted", granted).apply();
        } catch (Throwable ignored) {}
    }

    public static String statusText(Context ctx) {
        return (hasOverlay(ctx) ? "悬浮窗：已开启" : "悬浮窗：未开启")
                + "  |  " + (hasAccessibility(ctx) ? "无障碍：已开启" : "无障碍：未开启")
                + "  |  " + (hasScreenCapture(ctx) ? "录屏：已授权" : "录屏：未授权");
    }

    /** 打开悬浮窗授权页。 */
    public static void openOverlaySettings(Context ctx) {
        if (ctx == null) return;
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + ctx.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Throwable e) {
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
            } catch (Throwable ignored) {}
        }
    }

    /** 打开系统无障碍设置页，让用户开启 EggyAuctionking 无障碍服务。 */
    public static void openAccessibilitySettings(Context ctx) {
        if (ctx == null) return;
        try {
            Intent i = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Throwable ignored) {}
    }

    /** 发起屏幕录制授权。需要在 Activity 里用 startActivityForResult 拿 resultCode/data。 */
    public static boolean requestScreenCapture(Activity activity, int requestCode) {
        if (activity == null) return false;
        try {
            android.media.projection.MediaProjectionManager mpm =
                    (android.media.projection.MediaProjectionManager) activity.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            if (mpm == null) return false;
            Intent i = mpm.createScreenCaptureIntent();
            activity.startActivityForResult(i, requestCode);
            return true;
        } catch (Throwable e) { return false; }
    }

    /** 预览环境里拿不到 onActivityResult，退化为打开系统权限/设置入口。 */
    public static void requestAllFromContext(Context ctx) {
        if (ctx == null) return;
        if (!hasOverlay(ctx)) { openOverlaySettings(ctx); return; }
        if (!hasAccessibility(ctx)) { openAccessibilitySettings(ctx); }
    }
}
