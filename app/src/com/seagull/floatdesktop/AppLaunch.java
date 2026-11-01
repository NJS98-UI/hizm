package com.seagull.floatdesktop;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.util.Log;

import java.util.List;

/**
 * 免 root 拉起第三方 App 的 8 级候选链（悬浮桌面 P4，自闭 AppLaunch 同构重写）。
 *
 * 目标：任意给定包名，总能找到一条「能启动」的路径。车机上很多第三方 App
 * （网易云车机版/酷我/定制导航）没有标准 LAUNCHER 入口，只逐级试：
 * getLaunchIntentForPackage → Leanback → LAUNCHER 查询前 2 → LEANBACK/CAR
 * → 类名启发式（welcome/splash/main/home/launcher/entry/start/index）
 * → main/home/player 导出 Activity → 匿名 MAIN → 已知类名表 → 第一个 exported。
 *
 * 启动通道分两路：
 *  · 无障碍在位 → KeyMapService.launchGlobal（后台启动豁免，悬浮桌面主路）；
 *  · 不在位     → 桌面自己在前台时 startActivity 也合法（HOME 前台不受限制）。
 */
public final class AppLaunch {

    private static final String TAG = "SeagullAppLaunch";

    /** 已知难产应用类名表（车机版常见非标准入口）。 */
    private static final String[] KNOWN_ENTRIES = {
            "com.kuwo.sports.ui.main.MainActivity",
            "cn.kuwo.player.main.MainActivity",
            "com.netease.cloudmusic.activity.MainActivity",
    };

    private AppLaunch() {}

    /** 启动入口（自动选通道）。返回 false = 候选链全灭。 */
    public static boolean launch(Context ctx, String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        Intent it = bestIntent(ctx, pkg);
        if (it == null) {
            Log.w(TAG, "launch 失败：候选链全灭 " + pkg);
            return false;
        }
        return start(ctx, it);
    }

    /** 直接启动已构造好的 Intent。 */
    public static boolean start(Context ctx, Intent it) {
        if (it == null) return false;
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            if (KeyMapService.isConnected()) {
                // 主路：无障碍上下文 startActivity = 后台启动豁免
                KeyMapService.launchGlobal(it);
                Log.i(TAG, "launch(无障碍豁免) " + it.getComponent());
                return true;
            }
            // 桌面在前台时合法；后台时可能被 A13+ 拦（返回 false 让调用方引导）
            ctx.startActivity(it);
            Log.i(TAG, "launch(前台直启) " + it.getComponent());
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "launch 异常: " + t.getMessage());
            return false;
        }
    }

    /** 8 级候选链：返回第一个能构造出来的启动 Intent。 */
    public static Intent bestIntent(Context ctx, String pkg) {
        PackageManager pm = ctx.getPackageManager();
        Intent it;

        // 1) 标准入口
        if ((it = pm.getLaunchIntentForPackage(pkg)) != null) return it;
        // 2) Leanback 入口
        it = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                .setPackage(pkg);
        if (hasResolve(pm, it)) return firstResolve(pm, it);
        // 3) LAUNCHER 查询前 2
        it = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setPackage(pkg);
        List<ResolveInfo> list = safeQuery(pm, it);
        if (list != null && !list.isEmpty()) {
            return component(pkg, list.get(0));
        }
        // 4) LEANBACK_LAUNCHER / CAR_LAUNCHER / CAR_MODE（3 已含 LEANBACK，这里补车机类）
        for (String cat : new String[]{"android.intent.category.CAR_LAUNCHER",
                "android.intent.category.CAR_MODE"}) {
            it = new Intent(Intent.ACTION_MAIN).addCategory(cat).setPackage(pkg);
            if (hasResolve(pm, it)) return firstResolve(pm, it);
        }
        // 5) 类名启发式：welcome/splash/main/home/launcher/entry/start/index
        List<ActivityInfo> acts = allActivities(pm, pkg);
        if (acts != null) {
            for (ActivityInfo ai : acts) {
                String n = (ai.name == null ? "" : ai.name).toLowerCase();
                for (String kw : new String[]{"welcome", "splash", "main", "home",
                        "launcher", "entry", "start", "index"}) {
                    if (n.contains(kw)) return component(pkg, ai);
                }
            }
            // 6) main/home/player 导出 Activity
            for (ActivityInfo ai : acts) {
                String n = (ai.name == null ? "" : ai.name).toLowerCase();
                if ((n.contains("main") || n.contains("home") || n.contains("player"))
                        && ai.exported) return component(pkg, ai);
            }
            // 7) 匿名 MAIN
            it = new Intent(Intent.ACTION_MAIN).setPackage(pkg);
            if (hasResolve(pm, it)) return firstResolve(pm, it);
            // 9) 已知类名表
            for (String cn : KNOWN_ENTRIES) {
                if (cn.startsWith(pkg)) {
                    try {
                        pm.getActivityInfo(new ComponentName(pkg, cn), 0);
                        return new Intent().setClassName(pkg, cn);
                    } catch (Throwable ignored) {
                    }
                }
            }
            // 8) 第一个 exported Activity
            for (ActivityInfo ai : acts) {
                if (ai.exported) return component(pkg, ai);
            }
        }
        return null;
    }

    /* ---------------- 工具 ---------------- */

    private static Intent firstResolve(PackageManager pm, Intent it) {
        List<ResolveInfo> list = safeQuery(pm, it);
        return list != null && !list.isEmpty() ? component(it.getPackage(), list.get(0)) : null;
    }

    private static boolean hasResolve(PackageManager pm, Intent it) {
        List<ResolveInfo> list = safeQuery(pm, it);
        return list != null && !list.isEmpty();
    }

    private static List<ResolveInfo> safeQuery(PackageManager pm, Intent it) {
        try {
            return pm.queryIntentActivities(it, 0);
        } catch (Throwable t) {
            return null;
        }
    }

    private static List<ActivityInfo> allActivities(PackageManager pm, String pkg) {
        try {
            android.content.pm.PackageInfo pi = pm.getPackageInfo(
                    pkg, PackageManager.GET_ACTIVITIES);
            return pi == null ? null : (pi.activities == null ? null
                    : java.util.Arrays.asList(pi.activities));
        } catch (Throwable t) {
            return null;
        }
    }

    private static Intent component(String pkg, ResolveInfo ri) {
        return new Intent().setClassName(pkg, ri.activityInfo.name);
    }

    private static Intent component(String pkg, ActivityInfo ai) {
        return new Intent().setClassName(pkg, ai.name);
    }
}
