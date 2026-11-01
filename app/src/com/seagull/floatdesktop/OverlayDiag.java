package com.seagull.floatdesktop;

import android.app.AppOpsManager;
import android.content.Context;
import android.os.Build;
import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/**
 * 悬浮窗体检 + 失败环形记录（P0，自闭桌面 WinProbe 同构）。
 * report() 给权限页/体检面板用；noteFail() 由窗口层（FloatHost）挂窗失败时记。
 */
public final class OverlayDiag {

    private static final String TAG = "SeagullOverlayDiag";
    private static final int MAX_FAILS = 14;
    private static final ArrayDeque<String> FAILS = new ArrayDeque<>();
    private static final SimpleDateFormat FMT =
            new SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA);

    private OverlayDiag() {}

    /** 记一次窗口失败（环形队列 + logcat + 面包屑）。 */
    public static synchronized void noteFail(String where, Throwable t) {
        String line = FMT.format(new Date()) + " " + where
                + (t == null ? "" : ": " + t.getMessage());
        if (FAILS.size() >= MAX_FAILS) FAILS.poll();
        FAILS.offer(line);
        Log.w(TAG, "noteFail: " + line);
        try { CrumbLog.crumb("窗口失败 " + line); } catch (Throwable ignored) {}
    }

    public static synchronized String recentFails() {
        if (FAILS.isEmpty()) return "（无失败记录）";
        StringBuilder sb = new StringBuilder();
        for (String s : FAILS) sb.append(s).append('\n');
        return sb.toString().trim();
    }

    /** AppOps 24 号 op（SYSTEM_ALERT_WINDOW）的真实状态字符串。 */
    public static String appOpsState(Context ctx) {
        try {
            AppOpsManager ao = (AppOpsManager) ctx.getSystemService(Context.APP_OPS_SERVICE);
            if (ao == null) return "AppOps 不可用";
            // 自闭 WinProbe 同款：字符串 op 名（工程 android.jar 为裁剪版，无 int 常量）
            int mode = ao.checkOpNoThrow("android:system_alert_window",
                    android.os.Process.myUid(), ctx.getPackageName());
            switch (mode) {
                case AppOpsManager.MODE_ALLOWED: return "allow（appops 24 = 允许）";
                case AppOpsManager.MODE_IGNORED: return "ignore（appops 24 = 静默丢弃）";
                case AppOpsManager.MODE_ERRORED: return "errored";
                default: return "mode=" + mode;
            }
        } catch (Throwable t) {
            return "查询失败: " + t.getMessage();
        }
    }

    /** 通知监听服务是否已启用（读 Settings.Secure ENABLED_NOTIFICATION_LISTENERS）。 */
    public static boolean notiListenEnabled(Context ctx) {
        try {
            String s = android.provider.Settings.Secure.getString(
                    ctx.getContentResolver(), "enabled_notification_listeners");
            if (s == null || s.isEmpty()) return false;
            android.content.ComponentName cn = new android.content.ComponentName(
                    ctx, MediaListenerService.class);
            for (String part : s.split(":")) {
                android.content.ComponentName c =
                        android.content.ComponentName.unflattenFromString(part.trim());
                if (c != null && c.equals(cn)) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 完整体检报告（权限页「体检」面板用）。 */
    public static String report(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("系统      : Android ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("root      : ").append(Caps.hasRoot() ? "有" : "无").append('\n');
        sb.append("系统开关   : ").append(OverlayGate.allowed(ctx) ? "已授权" : "未授权").append('\n');
        sb.append("AppOps 24 : ").append(appOpsState(ctx)).append('\n');
        OverlayGate.resetProbe();
        sb.append("实测挂窗   : ").append(OverlayGate.probe(ctx) ? "通过 ✓" : "失败 ✗").append('\n');
        sb.append("无障碍     : ").append(OverlayGate.a11yEnabled(ctx) ? "已启用" : "未启用").append('\n');
        sb.append("通知监听   : ").append(notiListenEnabled(ctx) ? "已启用" : "未启用").append('\n');
        sb.append("───────────────\n");
        sb.append("最近失败记录：\n").append(recentFails());
        return sb.toString();
    }
}
