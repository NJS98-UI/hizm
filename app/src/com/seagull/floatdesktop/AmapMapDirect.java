package com.seagull.floatdesktop;

import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * 高德车机版真画面矩形（P3，自闭 DualFloat 机制重写）。
 *
 * 高德车机版自带「把地图窗开到任意矩形」的广播接口：
 *   action = com.autonavi.plus.showmap / com.autonavi.plus.closemap，
 *   setPackage(com.autonavi.amapauto)，showmap 带 int extras x/y/w/h。
 * 零录屏零注入零虚拟屏 —— 卡片矩形内是高德原生地图，可摸可缩放可导航。
 *
 * 海鸥用它把「槽位绑定了高德」的场景升级成真画面（model.slotMapDirect 开关），
 * 显示时发 showmap 跟随槽卡矩形；收起/切走时发 closemap 收回。
 */
public final class AmapMapDirect {

    private static final String TAG = "SeagullMapDirect";
    public static final String ACTION_SHOW = "com.autonavi.plus.showmap";
    public static final String ACTION_CLOSE = "com.autonavi.plus.closemap";
    public static final String AMAP_PKG = "com.autonavi.amapauto";

    /** 可摆放的包（自闭 placeable 同名单：高德车机版 + 酷我系）。 */
    public static boolean placeable(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        return AMAP_PKG.equals(pkg) || pkg.startsWith("cn.kuwo.");
    }

    /** 把地图窗开到矩形（绝对屏幕像素）。 */
    public static void show(Context ctx, int x, int y, int w, int h) {
        if (w <= 0 || h <= 0) return;
        try {
            Intent it = new Intent(ACTION_SHOW);
            it.setPackage(AMAP_PKG);
            it.putExtra("x", x);
            it.putExtra("y", y);
            it.putExtra("w", w);
            it.putExtra("h", h);
            ctx.sendBroadcast(it);
            Log.i(TAG, "showmap " + x + "," + y + " " + w + "x" + h);
        } catch (Throwable t) {
            Log.w(TAG, "showmap 失败: " + t.getMessage());
        }
    }

    /** 收回地图窗（高德回全屏）。 */
    public static void close(Context ctx) {
        try {
            Intent it = new Intent(ACTION_CLOSE);
            it.setPackage(AMAP_PKG);
            ctx.sendBroadcast(it);
            Log.i(TAG, "closemap");
        } catch (Throwable t) {
            Log.w(TAG, "closemap 失败: " + t.getMessage());
        }
    }
}
