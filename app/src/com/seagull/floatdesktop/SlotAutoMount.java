package com.seagull.floatdesktop;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/**
 * 悬浮槽自动挂载器（用户要求 1/3：选择即显示、冷启动自愈）。
 *
 * 链路（每槽一条，串行防打架）：
 *   拉起应用（AppLaunch：无障碍豁免通道优先，星环注入版必须进程活着才有 payload）
 *   → settle（应用起进程 + 首帧就绪；星环摘界面挂悬浮要时间）
 *   → 回桌面（KeyMapService.goHome = GLOBAL_ACTION_HOME，等效 HOME 键；无障碍缺失退桌面 Intent）
 *   → FloatSlotsService.ensure 重挂贴框 → SlotCard.onAttachedToWindow 发 showmap → 应用悬浮
 *
 * 设计纪律：
 *  · live 应用（洛雪等）的「拉起」已由 PipBoard.savePkg 在绑定时负责（+400ms），
 *    这里只补回桌面 —— armOnly；普通/星环应用走完整链 mountNow。
 *  · 冷启动（BootReceiver）用 mountAll：两槽按 PER_APP_MS 预算串行，
 *    每槽「拉起→回桌面」走完再开下一槽，避免两个应用抢前台。
 *  · 全链可失败：拉不起/无障碍不在/回桌面失败都不炸，退化为用户手动点一次
 *    （旧行为兜底）。
 */
public final class SlotAutoMount {

    private static final String TAG = "SeagullAutoMount";
    private static final Handler UI = new Handler(Looper.getMainLooper());

    /** 每槽自动挂载时间预算（拉起 + settle + 回桌面 + 下一槽缓冲）。 */
    private static final long PER_APP_MS = 6500;
    /** 普通应用拉起后的 settle：起进程 + 首帧 + 星环 payload 摘界面。 */
    private static final long SETTLE_MS = 2200;

    private SlotAutoMount() {}

    /** 完整链：拉起应用 → settle → 回桌面 → 重挂悬浮。绑定选择器/设置页用。 */
    public static void mountNow(Context ctx, String pkg, long delayMs) {
        mountNow(ctx, pkg, delayMs, false);
    }

    /** fromBoot=true（冷启动链）：跳过前台判定（开机时无障碍可能还没上报前台）。 */
    public static void mountNow(Context ctx, String pkg, long delayMs, boolean fromBoot) {
        if (pkg == null || pkg.trim().isEmpty()) return;
        final Context app = ctx.getApplicationContext();
        UI.postDelayed(() -> {
            // 防打扰守卫：用户正在别的应用里（进程崩溃重启等）不自动拉起，
            // 等他回桌面时槽卡 + showmap 自然挂上
            if (!fromBoot) {
                String fg = KeyMapService.fgPackage();
                if (fg != null && !fg.equals(app.getPackageName())) {
                    Log.i(TAG, "前台在 " + fg + "，跳过自动拉起 " + pkg);
                    return;
                }
            }
            run(app, pkg);
        }, Math.max(0, delayMs));
    }

    /** 只回桌面 + 重挂（应用已由别处拉起时用，防双拉起）。live 应用绑定走这条。 */
    public static void armOnly(Context ctx, String pkg, long delayMs) {
        if (pkg == null || pkg.trim().isEmpty()) return;
        final Context app = ctx.getApplicationContext();
        UI.postDelayed(() -> goHomeAndArm(app, pkg), Math.max(0, delayMs));
    }

    /** 冷启动/自更新：两槽串行自动挂载（slotAutoMount 开关控制）。 */
    public static void mountAll(Context ctx, long initialDelayMs) {
        try {
            LauncherModel m = new LauncherModel(ctx.getApplicationContext(), false);
            if (!m.floatSlotsEnabled || !m.slotAutoMount) return;
            long d = Math.max(0, initialDelayMs);
            if (nonEmpty(m.slotPkg1)) {
                mountNow(ctx, m.slotPkg1, d, true);
                d += PER_APP_MS;
            }
            if (nonEmpty(m.slotPkg2)) {
                mountNow(ctx, m.slotPkg2, d, true);
            }
            Log.i(TAG, "mountAll: slot1=" + m.slotPkg1 + " slot2=" + m.slotPkg2
                    + " start=+" + Math.max(0, initialDelayMs) + "ms");
        } catch (Throwable t) {
            Log.w(TAG, "mountAll: " + t.getMessage());
        }
    }

    private static void run(Context app, String pkg) {
        try {
            boolean ok = AppLaunch.launch(app, pkg);
            Log.i(TAG, (ok ? "✓" : "✗") + " 自动挂载拉起 " + pkg);
            if (!ok) return;   // 拉不起就别回桌面（用户还在原地，免得闪一下）
            UI.postDelayed(() -> goHomeAndArm(app, pkg), SETTLE_MS);
        } catch (Throwable t) {
            Log.w(TAG, "mountNow: " + t.getMessage());
        }
    }

    private static void goHomeAndArm(Context app, String pkg) {
        try {
            // 回桌面主路：无障碍 GLOBAL_ACTION_HOME（等效 HOME 键，悬浮桌面 a11y 常开）；
            // 兜底：直接拉 HomeActivity（悬浮窗在位的应用多数 ROM 放行后台启动）
            if (!KeyMapService.goHome()) {
                try {
                    app.startActivity(new Intent(app, HomeActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                    | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
                } catch (Throwable t) {
                    Log.w(TAG, "回桌面兜底失败: " + t.getMessage());
                }
            }
            // 重挂 + showmap 由 onForegroundChanged → ensure 链路自然发生；
            // 这里补一拍 ensure 兜底（冷启动时服务可能还没被拉起）
            FloatSlotsService.ensure(app);
            try { CrumbLog.crumb("auto mount armed: " + pkg); } catch (Throwable ignored) {}
            Log.i(TAG, "回桌面待挂: " + pkg);
        } catch (Throwable t) {
            Log.w(TAG, "goHomeAndArm: " + t.getMessage());
        }
    }

    private static boolean nonEmpty(String s) {
        return s != null && !s.trim().isEmpty();
    }
}
