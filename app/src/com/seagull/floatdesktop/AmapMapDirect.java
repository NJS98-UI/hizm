package com.seagull.floatdesktop;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.util.Log;

/**
 * 高德车机版真画面矩形（P3，协议按猴哥桌面 9.5 逐字对齐）。
 *
 * 高德车机版自带「把地图窗开到任意矩形」的广播接口：
 *   action = com.autonavi.plus.showmap / com.autonavi.plus.closemap，
 *   setPackage(高德包名)，showmap 带 int extras：
 *     x = 矩形左、y = 矩形顶、w = 矩形【右】、h = 矩形【底】（右下角坐标语义！）、
 *     dpi = 0（不强制 DIP）
 * 零录屏零注入零虚拟屏 —— 矩形内是高德原生地图，可摸可缩放可导航。
 *
 * 包名：猴哥 9.5 共存版高德 = com.autonavi.amapautoys（车机共存版，
 * 猴哥桌面默认指挥它）；标准车机版 = com.autonavi.amapauto。两者协议一致。
 * 海鸥自动探测：装了哪个指挥哪个（amapautoys 优先）。
 */
public final class AmapMapDirect {

    private static final String TAG = "SeagullMapDirect";
    public static final String ACTION_SHOW = "com.autonavi.plus.showmap";
    public static final String ACTION_CLOSE = "com.autonavi.plus.closemap";
    /** 猴哥 9.5 共存版高德（用户车机实际安装的版本，优先）。 */
    public static final String AMAP_PKG_YS = "com.autonavi.amapautoys";
    /** 标准车机版高德。 */
    public static final String AMAP_PKG = "com.autonavi.amapauto";

    /** 车机版高德系（amapauto/amapautoys/猴哥系共存变体都算；手机版 minimap 不算）。 */
    public static boolean isCarAmap(String pkg) {
        return pkg != null && pkg.startsWith("com.autonavi.amapauto");
    }

    /** 可摆放的包：车机版高德系 + 酷我系（真画面/数据卡）。 */
    public static boolean placeable(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        return isCarAmap(pkg) || pkg.startsWith("cn.kuwo.");
    }

    /**
     * 探测目标高德包名：槽位绑定包本身是车机高德系就直用（绑谁指挥谁）；
     * 否则扫已安装包：amapautoys 优先 → amapauto → 任意 com.autonavi.amapauto* 变体。
     */
    public static String targetPkg(Context ctx, String boundPkg) {
        if (isCarAmap(boundPkg)) return boundPkg;
        PackageManager pm = ctx.getPackageManager();
        String fallback = null;
        try {
            for (android.content.pm.PackageInfo pi : pm.getInstalledPackages(0)) {
                String p = pi.packageName;
                if (!isCarAmap(p)) continue;
                if (AMAP_PKG_YS.equals(p)) return p;          // 猴哥共存版最优先
                if (AMAP_PKG.equals(p)) return p;             // 标准车机版次之
                if (fallback == null) fallback = p;           // 其他共存变体兜底
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    /**
     * 把地图窗开到矩形（绝对屏幕像素；w/h 参数=宽高，发送端按猴哥协议转右下角坐标）。
     */
    public static void show(Context ctx, int x, int y, int w, int h) {
        show(ctx, null, x, y, w, h);
    }

    public static void show(Context ctx, String boundPkg, int x, int y, int w, int h) {
        if (w <= 0 || h <= 0) return;
        String pkg = targetPkg(ctx, boundPkg);
        if (pkg == null) {
            Log.w(TAG, "showmap 跳过：没有已安装的高德车机版");
            return;
        }
        try {
            Intent it = new Intent(ACTION_SHOW);
            it.setPackage(pkg);
            it.putExtra("x", x);
            it.putExtra("y", y);
            it.putExtra("w", x + w);   // 猴哥协议：w=右下角 x（right），不是宽度
            it.putExtra("h", y + h);   // 猴哥协议：h=右下角 y（bottom），不是高度
            it.putExtra("dpi", 0);     // 0 = 不强制 DPI
            ctx.sendBroadcast(it);
            Log.i(TAG, "showmap -> " + pkg + " rect(" + x + "," + y + "," + (x + w) + "," + (y + h) + ")");
        } catch (Throwable t) {
            Log.w(TAG, "showmap 失败: " + t.getMessage());
        }
    }

    /** 收回地图窗（高德回全屏）。绑定了具体高德就指挥它，否则探测。 */
    public static void close(Context ctx) {
        close(ctx, null);
    }

    public static void close(Context ctx, String boundPkg) {
        String pkg = targetPkg(ctx, boundPkg);
        if (pkg == null) return;
        try {
            Intent it = new Intent(ACTION_CLOSE);
            it.setPackage(pkg);
            ctx.sendBroadcast(it);
            Log.i(TAG, "closemap -> " + pkg);
        } catch (Throwable t) {
            Log.w(TAG, "closemap 失败: " + t.getMessage());
        }
    }
}
