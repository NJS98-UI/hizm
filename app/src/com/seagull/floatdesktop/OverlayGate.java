package com.seagull.floatdesktop;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;

/**
 * 悬浮窗权限总闸（P0 权限层，自闭桌面 OverlayWin/LayerPlan 同构）。
 *
 * 海鸥悬浮桌面的一切悬浮窗口（应用槽卡/悬浮球/歌词/真画面矩形）都从这里过。
 * 核心经验（自闭桌面反编译结论，docs/OVERLAY-FLOAT-REFORM.md §1.1）：
 *
 *  · Settings.canDrawOverlays 在车机 ROM 上会虚报 —— 必须 1×1 窗 addView 实测；
 *  · probe 负结果缓存 2.5s（NEG_REPROBE_MS）：失败后短窗口内直接回 false，
 *    不反复折腾 WindowManager（addView 抛异常本身很贵）；
 *  · 窗口类型恒 TYPE_APPLICATION_OVERLAY(2038)，兜底链 {2038, 2010} 逐个试；
 *  · flags 三档语义在 FloatHost（本类只管「能不能挂」）。
 */
public final class OverlayGate {

    private static final String TAG = "SeagullOverlayGate";

    /** 窗口类型降级链：2038 应用悬浮层（与地图同层，后加者在上）；2010 系统错误层兜底。 */
    public static final int[] TYPE_CANDIDATES = {
            android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,  // 2038
            android.view.WindowManager.LayoutParams.TYPE_SYSTEM_ERROR,         // 2010
    };

    /** 默认（也是唯一主）类型：minSdk 29 恒 2038。 */
    public static int overlayType() {
        return android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
    }

    private static final long NEG_REPROBE_MS = 2500;
    private static volatile Boolean sProbeOk;
    private static volatile long sNegAt;
    private static volatile long sPosAt;

    private OverlayGate() {}

    /** 系统开关态（可能虚报，只作展示与快判）。 */
    public static boolean allowed(Context ctx) {
        try {
            return Settings.canDrawOverlays(ctx);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 1×1 真挂实测：能 addView 再立刻摘掉才算真有权限。 */
    public static boolean probe(Context ctx) {
        WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) return false;
        View v = new View(ctx);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                1, 1, overlayType(),
                android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT);
        try {
            wm.addView(v, lp);
            wm.removeViewImmediate(v);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "probe 实测失败: " + t.getMessage());
            return false;
        }
    }

    /**
     * 权限终判（带缓存）：
     *  · 负结果缓存 2.5s —— 权限页刚关回来等情况立即重探，其余短窗口直接 false；
     *  · 正结果缓存 10s —— probe 是 addView/摘除的真实窗口操作，成功后没必要频繁做。
     */
    public static boolean canReally(Context ctx) {
        long now = SystemClock.elapsedRealtime();
        Boolean ok = sProbeOk;
        if (ok != null && !ok && now - sNegAt < NEG_REPROBE_MS) return false;
        if (ok != null && ok && now - sPosAt < 10_000) return true;
        boolean r = allowed(ctx) && probe(ctx);
        sProbeOk = r;
        if (r) sPosAt = now; else sNegAt = now;
        return r;
    }

    /** 缓存重置（权限页返回 / 体检刷新时调）。 */
    public static void resetProbe() {
        sProbeOk = null;
        sNegAt = 0;
        sPosAt = 0;
    }

    /** 把 Dialog/Window 抬到悬浮层（设置弹窗弹到别的 App 上面用）。 */
    public static boolean lift(android.view.Window w) {
        try {
            if (w == null) return false;
            w.setType(overlayType());
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "lift 失败: " + t.getMessage());
            return false;
        }
    }

    /** GUI 引导：跳系统「显示在其他应用上层」权限页，直接定位到本包。 */
    public static boolean openPermissionPage(Context ctx) {
        try {
            Intent it = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + ctx.getPackageName()));
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(it);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "跳权限页失败: " + t.getMessage());
            return false;
        }
    }

    /** 本包无障碍服务是否已在 Settings.Secure 里启用（前台判定/后台拉起依赖它）。 */
    public static boolean a11yEnabled(Context ctx) {
        try {
            String s = Settings.Secure.getString(
                    ctx.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (s == null || s.isEmpty()) return false;
            ComponentName cn = new ComponentName(ctx, KeyMapService.class);
            for (String part : s.split(":")) {
                ComponentName c = ComponentName.unflattenFromString(part.trim());
                if (c != null && c.equals(cn)) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** ADB 放行命令（权限页展示/复制用；root 时 RootGate 用同一命令静默执行）。 */
    public static String adbCommand(Context ctx) {
        return "adb shell appops set " + ctx.getPackageName() + " SYSTEM_ALERT_WINDOW allow";
    }
}
