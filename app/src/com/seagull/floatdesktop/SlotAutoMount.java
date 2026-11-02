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
        // 激活门：未激活时开机自动挂载整个跳过（悬浮窗是付费能力）
        if (License.degraded(ctx)) {
            Log.w(TAG, "mountAll 跳过：未激活");
            return;
        }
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

    /** 落地复查：到点看前台是不是桌面，不是就再来一轮（最多 MAX_HOME_TRIES 轮）。 */
    private static final long HOME_VERIFY_MS = 1600;
    private static final int MAX_HOME_TRIES = 3;

    /**
     * 回桌面（用户要求 1：必须回到海鸥桌面主页）：
     *  · 主路：无障碍豁免通道直接拉 HomeActivity 组件 —— GLOBAL_ACTION_HOME 回的
     *    是「系统默认桌面」，车机默认桌面不是海鸥时就回错地方；
     *  · 无障碍不在 → HomeActivity 直启兜底（本应用前台在位时不受后台启动限制）；
     *  · 落地复查：HOME_VERIFY_MS 后查前台，还不是海鸥就再拉（最多 3 轮），
     *    兜住「拉起被 ROM 拦掉/应用抢前台慢」的情况。
     */
    private static void goHomeAndArm(Context app, String pkg) {
        goHomeOnce(app, pkg, 0);
    }

    private static void goHomeOnce(Context app, String pkg, int attempt) {
        try {
            boolean kicked = false;
            if (KeyMapService.isConnected()) {
                // 豁免通道拉海鸥主页组件（确定性目标，不赌默认桌面设置）
                Intent home = new Intent(app, HomeActivity.class)
                        .setAction(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_HOME)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                KeyMapService.launchGlobal(home);
                kicked = true;
            } else {
                try {
                    app.startActivity(new Intent(app, HomeActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                    | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
                    kicked = true;
                } catch (Throwable t) {
                    Log.w(TAG, "回桌面兜底失败: " + t.getMessage());
                }
            }
            // 落地复查 + 重试（拦掉拉起被拦/抢前台慢的情况）
            if (kicked && attempt < MAX_HOME_TRIES - 1) {
                UI.postDelayed(() -> {
                    String fg = KeyMapService.fgPackage();
                    if (fg != null && !fg.equals(app.getPackageName())) {
                        Log.i(TAG, "回桌面未落地（前台 " + fg + "），重试 " + (attempt + 1));
                        goHomeOnce(app, pkg, attempt + 1);
                        return;
                    }
                    FloatSlotsService.ensure(app);
                    try { CrumbLog.crumb("auto mount armed: " + pkg); } catch (Throwable ignored) {}
                    Log.i(TAG, "已回桌面待挂: " + pkg);
                }, HOME_VERIFY_MS);
                return;
            }
            FloatSlotsService.ensure(app);
            try { CrumbLog.crumb("auto mount armed: " + pkg); } catch (Throwable ignored) {}
            Log.i(TAG, "回桌面待挂(末轮): " + pkg);
        } catch (Throwable t) {
            Log.w(TAG, "goHomeAndArm: " + t.getMessage());
        }
    }

    private static boolean nonEmpty(String s) {
        return s != null && !s.trim().isEmpty();
    }
}
