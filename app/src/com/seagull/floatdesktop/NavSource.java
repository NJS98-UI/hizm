package com.seagull.floatdesktop;

import android.content.Context;

/**
 * 批次 XN：导航信源仲裁 —— 「画中画1是哪个地图在导航，就转发哪个地图的信息」。
 *
 * 四条数据源汇入 NavCard（AN 手机高德车联 / NC 车机高德协议 / NB vivo hook /
 * 通知解析），历史上全部并存、最新写入者赢（30s 保鲜）——手机+车机同时导航时
 * 互相覆盖抖动。本类按 PipBoard 槽1 绑定的包名决定放行谁：
 *
 *   navFollowPip=false（默认）—— 门全开，行为与 XN 之前逐字节一致（navPkg
 *     静态绑定 AN，NC/NB 照旧）；
 *   navFollowPip=true —— 槽1 包名裁决：
 *     · 车机高德（amapauto）→ 只放行 CAR（NC），AN 停绑；
 *     · 手机高德（minimap）→ 只放行 PHONE（AN+NB），AN 绑槽1 包名，NC 帧不发到卡；
 *     · 其他/空槽        → 全停（未适配的地图本来也拿不到数据，「不用管」）。
 *
 * 仲裁机制 = 消费端门闩（NavCard 每帧问 allowPhone/allowCar）+ AN 绑定启停。
 * NC 不做服务级停启：JsonProtocolService 由 MediaListenerService 常驻，
 * binder 常挂开销可忽略，帧不到卡即等效关闭——少一条unbind/rebind状态机，
 * 少一类「车机通道再也起不来」的回归面（NC 复盘里 bind 失败永久卡死的前科）。
 *
 * 线程：savePkg 在主线程，apply 幂等且只做启绑/拨布尔；门闩 volatile。
 * 静态弱持有 model：PipBoard.savePkg/refreshPkgCache 是静态路径拿不到实例，
 * HomeActivity.onResume 的 apply 会先于任何槽位变更刷新该引用。
 */
public final class NavSource {

    /** 激活信源（legacy 模式恒 ALL：门全开，历史并存行为）。 */
    public enum Which { PHONE, CAR, ALL, NONE }

    private static volatile boolean allowPhone = true;
    private static volatile boolean allowCar = true;
    /** 门闩拨动后的回调（NavCard 立即重估显隐，不等下一帧）。
     *  CopyOnWrite 多播：NavCard 构造挂/detach 摘（同 sink 纪律）——
     *  单槽 Runnable 会被「旧卡 detach 晚于新卡注册」的时序擦掉新注册。 */
    private static final java.util.concurrent.CopyOnWriteArrayList<Runnable> LISTENERS =
            new java.util.concurrent.CopyOnWriteArrayList<>();
    /** 静态路径（PipBoard.savePkg 等）用的最近一次 model 引用。 */
    private static volatile LauncherModel lastModel;

    private NavSource() {}

    public static boolean allowPhone() { return allowPhone; }
    public static boolean allowCar() { return allowCar; }

    /** NavCard 注册（构造挂、detach 摘，同 sink 纪律）。 */
    public static void addOnChange(Runnable r) { if (r != null) LISTENERS.addIfAbsent(r); }
    public static void removeOnChange(Runnable r) { if (r != null) LISTENERS.remove(r); }

    private static void fireChange() {
        for (Runnable r : LISTENERS) {
            try { r.run(); } catch (Throwable ignore) {}
        }
    }

    /** 批次 XN8 修 P1-1：视图回调必须回主线程。apply 的后台调用点（ConfigPort
     *  导入线程 cfg-import、CrashGuard 崩溃线程）会走到 stop()→deliver(null)→
     *  NavCard.showQuick()→setVisibility——后台线程直接操作视图 =
     *  CalledFromWrongThreadException。主线程直跑，否则 post 回主线程。
     *  start/stop（binder 操作）本身线程安全（synchronized），留原线程。 */
    private static final android.os.Handler MAIN = new android.os.Handler(
            android.os.Looper.getMainLooper());

    private static void fireChangeOnMain() {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            fireChange();
        } else {
            MAIN.post(NavSource::fireChange);
        }
    }

    /** PipBoard.savePkg / refreshPkgCache（静态）入口。 */
    public static void onSlotBindingChanged(Context ctx) {
        LauncherModel m = lastModel;
        if (m != null) apply(ctx, m);
    }

    /**
     * 决策 + 应用（幂等）。HomeActivity.onResume / 槽位变更 / 设置开关 /
     * deck 关卡菜单都调这里，出口状态恒一致。
     */
    public static Which apply(Context ctx, LauncherModel model) {
        lastModel = model;
        boolean bindPhone = false;      // 是否要保证 AN 绑定
        String bindPkg = null;
        boolean phone = true, car = true;   // 门闩（legacy 全开）

        if (model == null || !model.navEnabled) {
            phone = false; car = false;     // 总开关关：全闩 + AN 停
        } else if (model.navFollowPip) {
            String slot1 = PipBoard.loadPkg(ctx, 1);
            if (isCarNavPkg(slot1)) {
                phone = false; car = true; bindPhone = false;
            } else if (isPhoneNavPkg(slot1)) {
                phone = true; car = false; bindPhone = true; bindPkg = slot1;
            } else {
                phone = false; car = false; bindPhone = false;   // 未适配/空槽：全停
            }
        } else {
            bindPhone = true; bindPkg = model.navPkg;   // legacy：静态绑定 + 门全开
        }

        AmapNavClient nav = AmapNavClient.get(ctx);
        if (bindPhone && bindPkg != null && !bindPkg.isEmpty()) nav.start(bindPkg);
        else nav.stop();

        boolean changed = phone != allowPhone || car != allowCar;
        allowPhone = phone;
        allowCar = car;
        if (changed) fireChangeOnMain();   // 拨闩后让 NavCard 立即重估（清残留信息态）
        return currentWhich();
    }

    /** 当前激活源（诊断/设置页展示用；legacy=ALL，总开关关=NONE）。 */
    public static Which currentWhich() {
        if (allowPhone && allowCar) return Which.ALL;
        if (allowPhone) return Which.PHONE;
        if (allowCar) return Which.CAR;
        return Which.NONE;
    }

    /** 车机高德（NC 通道服务方）。 */
    public static boolean isCarNavPkg(String pkg) {
        return pkg != null && pkg.contains("amapauto");
    }

    /** 手机高德（AN 车联服务方；后续接百度/腾讯再扩表）。 */
    public static boolean isPhoneNavPkg(String pkg) {
        return pkg != null && pkg.contains("autonavi.minimap");
    }
}
