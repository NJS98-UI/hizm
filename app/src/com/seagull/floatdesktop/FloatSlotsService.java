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

    private SlotCard card1, card2;

    public static boolean isRunning() { return RUNNING; }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        RUNNING = true;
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
        release(card1); card1 = null;
        release(card2); card2 = null;
        FloatHost.detach("slot1");
        FloatHost.detach("slot2");
        super.onDestroy();
    }

    /* ---------------- 槽卡生命周期 ---------------- */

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
            return;
        }
        SlotCard old = slot == 1 ? card1 : card2;
        if (old != null && pkg.equals(old.boundPkg())) return;   // 未变，不重挂
        release(old);
        SlotCard card = new SlotCard(this, slot, pkg, this);
        int w = SlotCard.cardW(this), h = SlotCard.cardH(this);
        WindowManager.LayoutParams lp = FloatHost.lp(w, h, FloatHost.MODE_TAPPABLE);
        if (slot == 1) card1 = card; else card2 = card;
        boolean ok = FloatHost.attach(this, card, lp, "slot" + slot, "slot" + slot);
        if (!ok) {
            // 权限真没了：不能静默 —— 引导页由用户从设置页进（OverlayPermissionActivity）
            Log.w(TAG, "slot" + slot + " 挂载失败（overlay 权限缺失？）");
        } else if (slot == 2 && card1 == null) {
            // 只开了槽 2：默认位置往下挪一档，避免和悬浮球/通知重叠
            lp.y += h + dp(12);
            FloatHost.updatePosition(this, "slot2", lp.x, lp.y);
        }
    }

    private void release(SlotCard card) {
        if (card == null) return;
        card.recycle();
    }

    @Override
    public void onSlotClosed(int slot) {
        LauncherModel m = new LauncherModel(this, true);
        if (slot == 1) m.slotPkg1 = null; else m.slotPkg2 = null;
        m.save();
        // 悬浮桌面改造：画布绑定同步清（画布回空态、选择器一致；槽 1 顺带触发导航信源重仲裁）
        PipBoard.savePkg(this, slot, "");
        release(slot == 1 ? card1 : card2);
        if (slot == 1) card1 = null; else card2 = null;
        if (slot == 1) AmapMapDirect.close(this);   // 高德真画面收回
        FloatHost.detach("slot" + slot);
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
        if (!RUNNING) { ensure(ctx); return; }
        try {
            ctx.startService(new Intent(ctx, FloatSlotsService.class));
        } catch (Throwable ignored) {
        }
    }

    /** 前台判定联动（P4）：进入非桌面 App 时收窄/隐藏，回桌面恢复。 */
    public static void onForegroundChanged(Context ctx, String fgPkg) {
        try {
            if (!RUNNING || fgPkg == null) return;
            LauncherModel m = new LauncherModel(ctx, false);
            boolean onHome = ctx.getPackageName().equals(fgPkg);
            // 策略：桌面前台 → 两槽全显；其他 App 前台 → 保留（车机常驻 HUD 场景），
            // 槽 1 若挂了高德真画面，进非高德 App 收回地图避免两层地图
            if (m.slotMapDirect && AmapMapDirect.placeable(m.slotPkg1)) {
                if (AmapMapDirect.AMAP_PKG.equals(fgPkg)) return;   // 高德自己在前台，矩形留着
                AmapMapDirect.close(ctx);
            }
            if (onHome && KeyMapService.isConnected()) {
                // 回桌面把卡片重新压上（2038 同层后被地图压下去的情形）
                FloatHost.raise("slot1");
                FloatHost.raise("slot2");
            }
        } catch (Throwable t) {
            Log.w(TAG, "onForegroundChanged: " + t.getMessage());
        }
    }

    /* ---------------- 工具 ---------------- */

    private static boolean empty(String s) { return s == null || s.trim().isEmpty(); }

    private int dp(float v) {
        return (int) (getResources().getDisplayMetrics().density * v + 0.5f);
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
