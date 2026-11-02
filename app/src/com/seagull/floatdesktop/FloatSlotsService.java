package com.seagull.floatdesktop;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;
import android.util.Log;
import android.view.WindowManager;

/**
 * 悬浮应用槽服务（悬浮桌面 P2 主载体）：
 * 把「两个画中画窗口」改造成「两个用户自由绑定的悬浮应用槽」。
 *
 * 每个槽位 = 一张 SlotCard（自绘，按 App 类型渲染）经 FloatHost 挂出：
 *  · 位置记忆（floatpos/slot1|slot2）、拖拽贴边、bump 自愈、raise 重压全走 FloatHost；
 *  · 槽 1 绑高德车机版 + slotMapDirect 开 → 真画面矩形（AmapMapDirect.showmap）；
 *  · 前台判定联动：非桌面前台时槽卡收到 setCompact（P4，后续接 KeyMapService.fgPackage）。
 *
 * 开关：model.floatSlotsEnabled + slotPkg1/slotPkg2（设置页「悬浮应用槽」段绑定）。
 * ensure() 幂等拉起；两槽全空或总开关关 → stopSelf。
 */
public class FloatSlotsService extends Service implements SlotCard.Listener {

    private static final String TAG = "SeagullFloatSlots";
    private static final String CH_ID = "seagull_floatslots";
    private static final int NOTI_ID = 0x5EA7;

    private static volatile boolean RUNNING;
    private static volatile FloatSlotsService INSTANCE;

    private SlotCard card1, card2;

    /** 长按槽卡换应用：桌面在位时由 HomeActivity 注册（弹画布选择器）。 */
    public interface RebindHook { void onRebindRequest(int slot); }
    public static volatile RebindHook REBIND_HOOK;

    public static boolean isRunning() { return RUNNING; }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        RUNNING = true;
        INSTANCE = this;
        try {
            startForeground(NOTI_ID, buildNoti(this));
        } catch (Throwable t) {
            Log.w(TAG, "startForeground 失败（继续以后台服务挂卡）: " + t);
        }
        rebuild();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        rebuild();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        RUNNING = false;
        INSTANCE = null;
        release(card1); card1 = null;
        release(card2); card2 = null;
        FloatHost.detach("slot1");
        FloatHost.detach("slot2");
        FloatMask.detachAll(this);   // D2 遮罩层兜底摘除
        FloatHost.clearImmune();
        super.onDestroy();
    }

    /* ---------------- 槽卡生命周期 ---------------- */

    /** 最近一次挂载的绑定包名（跨 leaveHome 存活）：区分「新绑定/换绑」与「回桌面重挂」，
     *  自动挂载只在真变更时触发 —— 否则每次回桌面都会把应用重新拉一遍。 */
    private static final String[] LAST_MOUNTED = new String[3];

    private void rebuild() {
        LauncherModel m = new LauncherModel(this, false);
        if (!m.floatSlotsEnabled || (empty(m.slotPkg1) && empty(m.slotPkg2))) {
            Log.i(TAG, "总开关关/两槽全空 → 停止");
            stopSelf();
            return;
        }
        mount(1, m.slotPkg1);
        mount(2, m.slotPkg2);
    }

    private void mount(int slot, String pkg) {
        if (empty(pkg)) {
            release(slot == 1 ? card1 : card2);
            if (slot == 1) card1 = null; else card2 = null;
            FloatHost.detach("slot" + slot);
            LAST_MOUNTED[slot] = null;
            return;
        }
        SlotCard old = slot == 1 ? card1 : card2;
        boolean bindingChanged = !pkg.equals(LAST_MOUNTED[slot]);
        if (old != null && pkg.equals(old.boundPkg())) return;   // 未变，不重挂
        release(old);
        SlotCard card = new SlotCard(this, slot, pkg, this);
        // 悬浮桌面改造（用户要求 1）：悬浮窗尺寸 = 画布槽位矩形（贴框）；
        // 画布还没量出矩形（桌面还没布局）时退默认卡尺寸，布局回调随后贴框修正
        int[] r = PipBoard.SLOT_RECT[slot - 1];
        boolean framed = r != null && r[2] > 0 && r[3] > 0;
        boolean live = SlotCard.isLiveApp(pkg);
        int w, h;
        if (live) {
            // 悬浮版应用：海鸥只挂一个小把手（应用自己悬浮全画面）
            w = dp(150);
            h = dp(40);
        } else {
            w = framed ? r[2] : SlotCard.cardW(this);
            h = framed ? r[3] : SlotCard.cardH(this);
        }
        WindowManager.LayoutParams lp = FloatHost.lp(w, h, FloatHost.MODE_TAPPABLE);
        if (live) {
            // 把手默认位：画布矩形底部中间（画布没量出来时退屏幕底部中间）
            int sx = getResources().getDisplayMetrics().widthPixels;
            int sy = getResources().getDisplayMetrics().heightPixels;
            int bx = framed ? r[0] + (r[2] - w) / 2 : (sx - w) / 2;
            int by = framed ? r[1] + r[3] - h - dp(8) : sy - h - dp(60);
            lp.x = Math.max(0, bx);
            lp.y = Math.max(0, by);
        } else if (framed) {
            lp.x = r[0];
            lp.y = r[1];
        }
        if (slot == 1) card1 = card; else card2 = card;
        LAST_MOUNTED[slot] = pkg;
        boolean ok = FloatHost.attach(this, card, lp, "slot" + slot, "slot" + slot);
        if (!ok) {
            // 权限真没了：不能静默 —— 引导页由用户从设置页进（OverlayPermissionActivity）
            Log.w(TAG, "slot" + slot + " 挂载失败（overlay 权限缺失？）");
        } else if (framed && !live) {
            card.refreshMapRect();   // 真画面矩形 = 画布矩形（把手无真画面）
        }
        // 自动挂载（用户要求 1：选择即显示，不再要求手动点一次）：
        //  · live 应用（洛雪/百度飞屏）：绑定侧已拉起（PipBoard.savePkg +400ms），
        //    这里只排回桌面 —— 应用自己的悬浮窗回桌面依然在；
        //  · 星环注入版/普通应用：完整链「拉起 → settle → 回桌面」—— 注入版必须
        //    进程活着才有 payload，回桌面后 ensure 重挂 → showmap → 界面自动悬浮；
        //  · 高德：showmap 真画面本就自动，不拉起。
        // 只在「新绑定/换绑」触发（LAST_MOUNTED 记账）；回桌面重挂（leaveHome 后
        // old==null）不触发，否则每次回桌面都把应用重新拉一遍。
        if (ok && bindingChanged && !AmapMapDirect.isCarAmap(pkg)) {
            // 激活门：未激活（过期/吊销/无码）拒绑自悬浮应用——悬浮窗是付费能力
            if (License.degraded(this)) {
                try {
                    android.widget.Toast.makeText(this,
                            "海鸥悬浮桌面：激活已失效，悬浮槽不可用（请到设置页激活）",
                            android.widget.Toast.LENGTH_LONG).show();
                } catch (Throwable ignored) {}
                Log.w(TAG, "绑定拒绝（未激活）: " + pkg);
                return;
            }
            boolean auto = true;
            try { auto = new LauncherModel(this, false).slotAutoMount; } catch (Throwable ignored) {}
            if (auto) {
                if (SlotCard.isLiveApp(pkg)) {
                    SlotAutoMount.armOnly(this, pkg, 2200);
                } else {
                    SlotAutoMount.mountNow(this, pkg, 300);
                }
            } else {
                try {
                    android.widget.Toast.makeText(this,
                            pkg + " 已绑定：打开一次它，回桌面界面自动悬浮进画框",
                            android.widget.Toast.LENGTH_LONG).show();
                } catch (Throwable ignored) {}
            }
        }
    }

    private void release(SlotCard card) {
        if (card == null) return;
        card.recycle();
    }

    /** 长按槽卡（600ms）→ 换应用：桌面在位就弹画布选择器，不在位忽略。 */
    @Override public void onSlotRebind(int slot) {
        RebindHook hook = REBIND_HOOK;
        if (hook != null) {
            try { hook.onRebindRequest(slot); } catch (Throwable t) { Log.w(TAG, "rebind: " + t.getMessage()); }
        }
    }

    public void onSlotClosed(int slot) {
        LauncherModel m = new LauncherModel(this, true);
        String oldPkg = slot == 1 ? m.slotPkg1 : m.slotPkg2;
        if (slot == 1) m.slotPkg1 = null; else m.slotPkg2 = null;
        m.save();
        // 悬浮桌面改造：画布绑定同步清（画布回空态、选择器一致；槽 1 顺带触发导航信源重仲裁）
        PipBoard.savePkg(this, slot, "");
        release(slot == 1 ? card1 : card2);
        if (slot == 1) card1 = null; else card2 = null;
        AmapMapDirect.close(this, oldPkg);   // 高德真画面/注入版应用界面收回
        FloatHost.detach("slot" + slot);
        FloatHost.clearImmune();
        LAST_MOUNTED[slot] = null;
        rebuild();   // 可能两槽全空 → stopSelf
    }

    /* ---------------- 静态控制（桌面/设置页调用） ---------------- */

    /** 幂等拉起（HomeActivity 首帧 / 设置页绑定变化 / BootReceiver 调）。 */
    public static void ensure(Context ctx) {
        try {
            ctx.startService(new Intent(ctx, FloatSlotsService.class));
        } catch (Throwable t) {
            Log.w(TAG, "悬浮槽服务拉起失败", t);
        }
    }

    /** 绑定变化后重载（设置页调用）。 */
    public static void reload(Context ctx) {
        // 激活门：未激活时把现存悬浮窗全部收掉（"失效即收起"），服务本体不启
        try {
            if (License.degraded(ctx)) {
                LauncherModel m2 = new LauncherModel(ctx, false);
                if (m2.slotPkg1 != null) AmapMapDirect.close(ctx, m2.slotPkg1);
                if (m2.slotPkg2 != null) AmapMapDirect.close(ctx, m2.slotPkg2);
                return;
            }
        } catch (Throwable ignored) {}
        if (!RUNNING) { ensure(ctx); return; }
        try {
            ctx.startService(new Intent(ctx, FloatSlotsService.class));
        } catch (Throwable ignored) {
        }
    }

    private static String LAST_FG;
    private static final android.os.Handler UI = new android.os.Handler(android.os.Looper.getMainLooper());
    private static final Runnable[] RECT_PEND = new Runnable[2];

    /**
     * 悬浮桌面改造（用户要求 3）：悬浮窗只固定在画框当中 ——
     *  · 离开桌面（进任何其他 App）→ 悬浮窗收起（摘卡 + 高德 closemap），绝不遮别的界面；
     *  · 回桌面 → 重挂贴框（mount 用画布矩形），真画面跟随。
     * KeyMapService.onAccessibilityEvent（前台窗口变化）驱动；fgPkg 相同直接短路。
     */
    public static void onForegroundChanged(Context ctx, String fgPkg) {
        if (fgPkg == null || fgPkg.equals(LAST_FG)) return;
        // 激活门：未激活 = 悬浮联动整体静默（不 ensure 不重建，参考自闭桌面零监听哲学）
        try {
            if (License.degraded(ctx)) { LAST_FG = fgPkg; return; }
        } catch (Throwable ignored) {}
        LAST_FG = fgPkg;
        try {
            boolean onHome = ctx.getPackageName().equals(fgPkg);
            FloatSlotsService svc = INSTANCE;
            if (onHome) {
                ensure(ctx);   // rebuild → mount（贴框）→ onAttachedToWindow 发 showmap
            } else if (svc != null) {
                leaveHome(ctx);
            }
        } catch (Throwable t) {
            Log.w(TAG, "onForegroundChanged: " + t.getMessage());
        }
    }

    /**
     * 选择器防遮挡：打开「选择应用」弹层前收起悬浮窗（摘卡+closemap），
     * 不动 LAST_FG —— dismiss 后 ensure() 即恢复贴框。PipBoard.showPicker /
     * SettingsSectionActivity.pickApp / HomeActivity 选择器统一接线。
     */
    public static void hideForPicker(Context ctx) {
        FloatSlotsService svc = INSTANCE;
        if (svc == null) return;
        try {
            LauncherModel m = new LauncherModel(ctx, false);
            svc.release(svc.card1);
            svc.card1 = null;
            svc.release(svc.card2);
            svc.card2 = null;
            FloatHost.detach("slot1");
            FloatHost.detach("slot2");
            FloatHost.clearImmune();
            AmapMapDirect.close(ctx, m.slotPkg1);   // 高德真画面/注入版界面收起
            AmapMapDirect.close(ctx, m.slotPkg2);
        } catch (Throwable t) {
            Log.w(TAG, "hideForPicker: " + t.getMessage());
        }
    }

    /**
     * 离开桌面收起（桌面级保险，不依赖无障碍）：HomeActivity.onUserLeaveHint 直调。
     * 无障碍没开/事件丢失时这条也兜得住 —— 离开桌面就摘卡 + closemap，绝不遮别的界面。
     */
    public static void leaveHome(Context ctx) {
        LAST_FG = null;   // 回桌面时 onForegroundChanged 不被 LAST_FG 短路
        FloatSlotsService svc = INSTANCE;
        if (svc == null) return;
        try {
            LauncherModel m = new LauncherModel(ctx, false);
            svc.release(svc.card1);
            svc.card1 = null;
            svc.release(svc.card2);
            svc.card2 = null;
            FloatHost.detach("slot1");
            FloatHost.detach("slot2");
            FloatHost.clearImmune();
            AmapMapDirect.close(ctx, m.slotPkg1);   // 高德真画面/注入版界面收起（不依赖开关）
            AmapMapDirect.close(ctx, m.slotPkg2);
        } catch (Throwable t) {
            Log.w(TAG, "leaveHome: " + t.getMessage());
        }
    }

    /**
     * 悬浮桌面改造（用户要求 1/2）：画布矩形变化 → 悬浮窗贴框同步（位置+尺寸）。
     * PipBoard.syncSlotRect（槽位布局回调）驱动；120ms 去抖 —— 拖分隔把手时
     * layout 连发，resize/showmap 只让最后一发生效，松手后最后一次必发。
     */
    public static void syncSlotRect(final Context ctx, final int slot) {
        FloatSlotsService svc = INSTANCE;
        if (svc == null || slot < 1 || slot > 2) return;
        int[] r = PipBoard.SLOT_RECT[slot - 1];
        if (r == null || r[2] <= 0 || r[3] <= 0) return;
        final int x = r[0], y = r[1], w = r[2], h = r[3];
        if (RECT_PEND[slot - 1] != null) UI.removeCallbacks(RECT_PEND[slot - 1]);
        RECT_PEND[slot - 1] = () -> {
            RECT_PEND[slot - 1] = null;
            SlotCard card = slot == 1 ? svc.card1 : svc.card2;
            if (card == null) return;
            if (SlotCard.isLiveApp(card.boundPkg())) {
                // 悬浮版应用把手：贴画布矩形底部中间（不占整框，画面归应用）
                int hw = sdp(ctx, 150), hh = sdp(ctx, 40);
                FloatHost.updateRect(ctx, "slot" + slot,
                        r[0] + Math.max(0, (r[2] - hw) / 2),
                        r[1] + Math.max(0, r[3] - hh - sdp(ctx, 8)),
                        hw, hh);
                return;
            }
            FloatHost.updateRect(ctx, "slot" + slot, x, y, w, h);
            card.refreshMapRect();   // 真画面矩形跟随
        };
        UI.postDelayed(RECT_PEND[slot - 1], 120);
    }

    /* ---------------- 工具 ---------------- */

    private static boolean empty(String s) { return s == null || s.trim().isEmpty(); }

    private int dp(float v) {
        return (int) (getResources().getDisplayMetrics().density * v + 0.5f);
    }

    /** 静态场景（syncSlotRect 的 RECT_PEND 回调）用的密度换算。 */
    private static int sdp(Context c, float v) {
        return (int) (c.getResources().getDisplayMetrics().density * v + 0.5f);
    }

    private static Notification buildNoti(Context ctx) {
        NotificationManager nm =
                (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        Notification.Builder b;
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CH_ID, "悬浮应用槽",
                    NotificationManager.IMPORTANCE_MIN);
            ch.setDescription("两个悬浮应用槽的宿主服务");
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
            b = new Notification.Builder(ctx, CH_ID);
        } else {
            b = new Notification.Builder(ctx);
        }
        return b.setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("海鸥悬浮桌面")
                .setContentText("悬浮应用槽运行中")
                .setOngoing(true)
                .build();
    }
}
