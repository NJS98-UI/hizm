package com.seagull.floatdesktop;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/**
 * root 自动授权总闸（P0，用户需求：检测到 root → 自动静默授权所有权限 + 保活）。
 *
 * 有 root：开机/首启后台静默跑一遍授权命令集（appops/settings/pm/dumpsys），
 * 全部免弹窗，一次到位；无 root：什么都不做，GUI/ADB 引导交给 OverlayPermissionActivity。
 *
 * 已授权标记带版本号（PREF_VER），代码升级授权集后自动重跑一遍。
 * 幂等：每条命令先查后设，重复执行无害。
 */
public final class RootGate {

    private static final String TAG = "SeagullRootGate";
    private static final String PREF = "rootgate";
    private static final String KEY_VER = "granted_ver";
    /** 授权集版本：命令列表变更时 +1，触发已刷机用户重跑。 */
    private static final int GRANT_VER = 3;
    /**
     * 悬浮应用授权名单：悬浮窗 1/2 槽位能绑定的自悬浮/星环注入版应用 ——
     * 它们悬浮时要自己挂 TYPE_APPLICATION_OVERLAY，缺 appops 授权 = showmap
     * 收到了界面也浮不出来（星环注入版会回 noview）。
     *  · 原名单：LX 音乐（洛雪）、网易云车机悬浮版
     *  · 仿照2 扩充（/storage/emulated/0/仿照2/ 实测包名）
     */
    private static final String[] LIVE_APP_PKGS = {
            "cn.toside.music.mobile", "com.netease.cloudmusic.iot",
            "com.tencent.qqmusiccar",        // QQ音乐车机悬浮版
            "com.luna.music.car",            // 汽水音乐悬浮测试版
            "com.tianwei.qxyc",              // 七星影仓悬浮版
            "com.mygithub0.v3036tvbox0.osd_kitkat", // 影视仓V3悬浮版
            "com.duoduo.child.storyhd",      // 儿歌多多HD悬浮版
            "com.baidu.naviauto",            // 百度地图车机悬浮版（飞屏）
            "com.lladlam.melox.android",     // MeloX 横屏悬浮版（自构建，星环协议注入）
            "com.lxnetease.music.mobile",    // LXNM 洛雪网易云悬浮版（自构建，星环协议注入）
            "com.md3music.md3music",         // MD3Music 酷狗概念悬浮版（自构建，星环协议注入）
    };

    /** 精确名单之外的「前缀授权」包：MeloX/LXNM debug 构建带 .dev 后缀，前缀覆盖。 */
    private static final String[] LIVE_APP_PREFIXES = {
            "com.lladlam.melox.android",
            "com.lxnetease.music",
            "com.md3music.md3music",         // MD3 debug/tv flavor 后缀覆盖
    };

    private static boolean liveAppMatched(String p) {
        for (String s : LIVE_APP_PKGS) if (s.equals(p)) return true;
        for (String pre : LIVE_APP_PREFIXES) if (p.startsWith(pre)) return true;
        // 用户自加名单（设置页「自悬浮应用管理」持久化到 prefs，运行时合并）：
        for (String u : userFloatPkgs()) if (u.equals(p) || p.startsWith(u)) return true;
        return false;
    }

    private static final java.util.Set<String> USER_PKGS = new java.util.HashSet<>();
    private static long USER_PKGS_AT = 0;

    /** 用户自加的自悬浮包名（SharedPreferences: floatInjectPkgs，逗号分隔）。 */
    private static java.util.Set<String> userFloatPkgs() {
        Context c = appCtx;
        if (c == null) return USER_PKGS;
        long now = System.currentTimeMillis();
        if (now - USER_PKGS_AT < 4000 && !USER_PKGS.isEmpty()) return USER_PKGS; // 4s 缓存
        try {
            SharedPreferences sp = c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            java.util.Set<String> out = new java.util.HashSet<>();
            for (String raw : sp.getString(KEY_USER_PKGS, "").split(",")) {
                String t = raw.trim();
                if (!t.isEmpty()) out.add(t);
            }
            synchronized (USER_PKGS) { USER_PKGS.clear(); USER_PKGS.addAll(out); }
            USER_PKGS_AT = now;
        } catch (Throwable ignored) {}
        return USER_PKGS;
    }

    private static final String KEY_USER_PKGS = "floatInjectPkgs";

    /** 设置页写入用户名单（存 prefs；RootGate 侧 4s 缓存自动刷新）。 */
    public static void setUserFloatPkgs(Context ctx, java.util.Collection<String> pkgs) {
        try {
            StringBuilder sb = new StringBuilder();
            for (String p : pkgs) { if (sb.length() > 0) sb.append(','); sb.append(p.trim()); }
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .edit().putString(KEY_USER_PKGS, sb.toString()).apply();
            synchronized (USER_PKGS) { USER_PKGS.clear(); USER_PKGS.addAll(pkgs); }
            USER_PKGS_AT = System.currentTimeMillis();
        } catch (Throwable ignored) {}
    }

    /** 读当前用户名单（设置页回显）。 */
    public static java.util.Set<String> getUserFloatPkgs(Context ctx) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            java.util.Set<String> out = new java.util.HashSet<>();
            for (String raw : sp.getString(KEY_USER_PKGS, "").split(",")) {
                String t = raw.trim();
                if (!t.isEmpty()) out.add(t);
            }
            return out;
        } catch (Throwable t) { return new java.util.HashSet<>(); }
    }

    private static Context appCtx;

    /** 海鸥 Application/首帧调用一次：给 userFloatPkgs 缓存一个 ApplicationContext。 */
    public static void init(Context ctx) {
        if (appCtx == null && ctx != null) {
            appCtx = ctx.getApplicationContext();
            USER_PKGS_AT = 0;
        }
    }

    private RootGate() {}

    /** 是否已（在本版本下）成功授权过。 */
    public static boolean hasGranted(Context ctx) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            return sp.getInt(KEY_VER, -1) >= GRANT_VER;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void markGranted(Context ctx) {
        try {
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .edit().putInt(KEY_VER, GRANT_VER).apply();
        } catch (Throwable ignored) {
        }
    }

    /**
     * 入口：有 root → 后台静默授权全套；无 root → 直接返回 false（不阻塞调用线程）。
     * BootReceiver / HomeActivity 首帧后各调一次；内部自带版本幂等，重复调不重复刷。
     */
    public static boolean ensureAll(final Context ctx) {
        if (ctx == null) return false;
        if (!Caps.hasRoot()) {
            Log.i(TAG, "无 root，跳过自动授权（走 GUI/ADB 引导）");
            return false;
        }
        if (hasGranted(ctx)) return true;
        new Thread(() -> {
            try {
                grantAll(ctx);
                markGranted(ctx);
                Log.i(TAG, "root 自动授权完成");
                try { CrumbLog.crumb("RootGate root 自动授权完成"); } catch (Throwable ignored) {}
            } catch (Throwable t) {
                Log.w(TAG, "root 自动授权异常: " + t);
            }
        }, "seagull-rootgate").start();
        return true;
    }

    /** 授权命令集（阻塞式，必须后台线程调）。 */
    public static void grantAll(Context ctx) {
        String pkg = ctx.getPackageName();
        List<String> cmds = new ArrayList<>();

        // 1) 悬浮窗（appops 24）：一切悬浮卡/悬浮球/歌词的前提
        cmds.add("appops set " + pkg + " SYSTEM_ALERT_WINDOW allow");
        // 2) MediaProjection 免系统录屏弹窗（镜像兜底路 B 用）
        cmds.add("appops set " + pkg + " PROJECT_MEDIA allow");
        // 3) 通知监听：媒体信息/歌词数据源
        cmds.add("cmd notification allow_listener "
                + new ComponentName(ctx, MediaListenerService.class).flattenToString());
        // 4) 无障碍：前台判定 + 全局键 + 后台拉起豁免
        cmds.add("settings put secure accessibility_enabled 1");
        // 5) 定位（天气/车速）
        cmds.add("pm grant " + pkg + " android.permission.ACCESS_FINE_LOCATION");
        cmds.add("pm grant " + pkg + " android.permission.ACCESS_COARSE_LOCATION");
        // 6) 通知（A13+ 运行时权限）
        cmds.add("pm grant " + pkg + " android.permission.POST_NOTIFICATIONS");
        // 7) 全外部存储（MANAGE_EXTERNAL_STORAGE 免设置页）
        cmds.add("appops set " + pkg + " MANAGE_EXTERNAL_STORAGE allow");
        // 8) 电池优化白名单：后台不被杀（保活第一层）
        cmds.add("dumpsys deviceidle whitelist +" + pkg);

        for (String c : cmds) {
            String out = Caps.exec(c);
            Log.i(TAG, (out == null ? "✗" : "✓") + " " + c);
        }

        // 9) 无障碍服务追加写（需要读当前值拼接，单独处理）
        grantA11y(ctx);

        // 10) 悬浮版应用（LX 音乐/网易云 iot 车机悬浮版/MeloX 横屏悬浮版等）：
        //     顺带给它们开悬浮窗权限 —— 自动挂载拉起后应用要自己挂悬浮界面，
        //     缺这一步 showmap 收到了界面也浮不出来（星环版会回 noview）
        java.util.LinkedHashSet<String> targets = new java.util.LinkedHashSet<>();
        targets.addAll(java.util.Arrays.asList(LIVE_APP_PKGS));
        try {
            for (android.content.pm.PackageInfo pi :
                    ctx.getPackageManager().getInstalledPackages(0)) {
                if (liveAppMatched(pi.packageName)) targets.add(pi.packageName);
            }
        } catch (Throwable ignored) {
        }
        for (String lp : targets) {
            String out = Caps.exec("appops set " + lp + " SYSTEM_ALERT_WINDOW allow");
            Log.i(TAG, (out == null ? "✗" : "✓") + " appops set " + lp + " SYSTEM_ALERT_WINDOW allow");
        }

        // 11) 唤醒锁持有（KeepAliveService 常驻配合，保活第二层）
        Caps.exec("svc power stayon true");
    }

    /** 无障碍开关直写（KeyMapService.ensureAccess 同款，RootGate 统一调度）。 */
    private static void grantA11y(Context ctx) {
        try {
            ComponentName cn = new ComponentName(ctx, KeyMapService.class);
            String flat = cn.flattenToString();
            String cur = Caps.exec("settings get secure enabled_accessibility_services");
            String nv;
            if (cur == null || cur.trim().isEmpty() || "null".equals(cur.trim())) {
                nv = flat;
            } else {
                String c = cur.trim();
                nv = c.contains(flat) ? c : c + ":" + flat;
            }
            Caps.exec("settings put secure enabled_accessibility_services " + nv);
            Log.i(TAG, "✓ 无障碍已写入: " + nv);
        } catch (Throwable t) {
            Log.w(TAG, "无障碍直写失败: " + t);
        }
    }

    /** ADB 引导文案（无 root 用户照抄执行；与 grantAll 命令集一一对应）。 */
    public static String adbScript(Context ctx) {
        String pkg = ctx.getPackageName();
        String cn = new ComponentName(ctx, KeyMapService.class).flattenToString();
        String nl = new ComponentName(ctx, MediaListenerService.class).flattenToString();
        return "# 悬浮窗（必须）\n"
                + "adb shell appops set " + pkg + " SYSTEM_ALERT_WINDOW allow\n"
                + "# 无障碍（前台判定/后台拉起）\n"
                + "adb shell settings put secure enabled_accessibility_services " + cn + "\n"
                + "adb shell settings put secure accessibility_enabled 1\n"
                + "# 通知监听（媒体/歌词）\n"
                + "adb shell cmd notification allow_listener " + nl + "\n"
                + "# 定位 / 通知\n"
                + "adb shell pm grant " + pkg + " android.permission.ACCESS_FINE_LOCATION\n"
                + "adb shell pm grant " + pkg + " android.permission.ACCESS_COARSE_LOCATION\n"
                + "adb shell pm grant " + pkg + " android.permission.POST_NOTIFICATIONS\n"
                + "# 电池白名单（保活）\n"
                + "adb shell dumpsys deviceidle whitelist +" + pkg + "\n"
                + "# 验证\n"
                + "adb shell appops get " + pkg + " SYSTEM_ALERT_WINDOW";
    }
}
