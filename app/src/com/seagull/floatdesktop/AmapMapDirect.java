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

    /** 可摆放的包：车机版高德系 + 酷我系（真画面/数据卡）+ 任意包（showmap 探测，未注入应用无视广播无害）。 */
    public static boolean placeable(String pkg) {
        return pkg != null && !pkg.isEmpty();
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

    /** 直投协议 action：自悬浮应用注册的 exported 服务（binder 解冻通道）。
     *  通道 action 按应用族区分，全部带同名参数（x/y/w/h 右下角语义，close=1 关闭）：
     *  com.melox.carfloat.FLOAT  → MeloX 系（com.lladlam.melox.*）
     *  com.lxnm.carfloat.FLOAT   → LXNM 系（com.lxnetease.music.*） */
    public static String floatSvcAction(String pkg) {
        if (pkg != null && pkg.startsWith("com.lxnetease.music")) return "com.lxnm.carfloat.FLOAT";
        if (pkg != null && pkg.startsWith("com.md3music.md3music")) return "com.md3.carfloat.FLOAT";
        return ACTION_FLOAT_SVC;
    }

    private static final String ACTION_FLOAT_SVC = "com.melox.carfloat.FLOAT";

    public static void show(Context ctx, String boundPkg, int x, int y, int w, int h) {
        if (w <= 0 || h <= 0) return;
        // 激活门（唯一出口收口）：未激活时任何悬浮指挥一律不发——
        // 已绑定槽位的重挂/槽卡点击/自动链在 degraded 下全部到此为止。
        if (License.degraded(ctx)) {
            Log.w(TAG, "showmap 拦截：未激活");
            return;
        }
        // 悬浮注入版适配（星环悬浮补丁协议）：非高德包名 = 直发给它 —— 注入版应用
        // 收 showmap 把自己整个界面挂进矩形；没注入的应用收不到广播，无害。
        String pkg = isCarAmap(boundPkg) ? targetPkg(ctx, boundPkg) : boundPkg;
        if (pkg == null) {
            Log.w(TAG, "showmap 跳过：没有已安装的高德车机版");
            return;
        }
        LAST_SHOW_PKG = pkg;       // ACK 无包名，靠「最近发过谁」关联回来
        LAST_SHOW_AT = System.currentTimeMillis();
        // 通道1（MeloX 系自悬浮）：startService 直投 —— binder 调用强制解冻 greezer
        // 冻结的进程（THAW reason: check_binder），服务 onStartCommand 直接带矩形挂窗。
        // 广播通道对冻结进程必被 Greezer Denial SKIPPED（实测 mediaPlayback FGS 也拦不住冻）。
        try {
            Intent svc = new Intent(floatSvcAction(pkg)).setPackage(pkg);
            svc.putExtra("x", x).putExtra("y", y)
               .putExtra("w", x + w).putExtra("h", y + h);   // 猴哥语义：右下角坐标
            ctx.startService(svc);
            Log.i(TAG, "float-svc -> " + pkg + " rect(" + x + "," + y + "," + (x + w) + "," + (y + h) + ")");
        } catch (Throwable t) {
            // 无此服务 = 星环老注入版/高德，走广播；前台限制抛异常也走广播兜底
            Log.i(TAG, "float-svc 不可用（广播兜底）: " + t.getMessage());
        }
        // 通道2（星环注入版 + 兜底）：定向广播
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

    /** 收回地图窗（高德回全屏 / 注入版应用界面塞回原窗口）。绑定了具体包就指挥它，否则探测高德。 */
    public static void close(Context ctx) {
        close(ctx, null);
    }

    public static void close(Context ctx, String boundPkg) {
        String pkg = isCarAmap(boundPkg) ? targetPkg(ctx, boundPkg) : boundPkg;
        if (pkg == null || pkg.isEmpty()) return;
        // 通道1：直投 close（解冻 + 服务内还原），见 show() 注释
        try {
            Intent svc = new Intent(floatSvcAction(pkg)).setPackage(pkg);
            svc.putExtra("close", true);
            ctx.startService(svc);
        } catch (Throwable ignored) { }
        // 通道2：广播兜底
        try {
            Intent it = new Intent(ACTION_CLOSE);
            it.setPackage(pkg);
            ctx.sendBroadcast(it);
            Log.i(TAG, "closemap -> " + pkg);
        } catch (Throwable t) {
            Log.w(TAG, "closemap 失败: " + t.getMessage());
        }
    }

    /* ---------------- 注入版应用 ACK（星环悬浮补丁协议） ---------------- */

    /** 注入版应用成功悬浮后发的确认广播；拿不到界面发 noview。 */
    public static final String ACTION_ACK = "cn.kuwo.plus.floated";
    public static final String ACTION_NOVIEW = "cn.kuwo.plus.noview";

    private static volatile String LAST_SHOW_PKG;
    private static volatile long LAST_SHOW_AT;

    public interface AckListener {
        void onFloatAck(String pkg);
    }

    private static final java.util.concurrent.CopyOnWriteArrayList<AckListener> ACKS =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    public static void addAckListener(AckListener l) { ACKS.addIfAbsent(l); }

    public static void removeAckListener(AckListener l) { ACKS.remove(l); }

    private static android.content.BroadcastReceiver ackRx;

    /**
     * ACK 接收（主线程分发）。ACK 广播不带包名 —— 用「3 秒内最近 showmap 的包」关联。
     * 进程级注册一次；未注入应用从不 ACK，监听零成本。
     */
    public static void registerAck(Context ctx) {
        if (ackRx != null) return;
        ackRx = new android.content.BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                String pkg = LAST_SHOW_PKG;
                long at = LAST_SHOW_AT;
                if (pkg == null || System.currentTimeMillis() - at > 3000) return;
                final String p = pkg;
                boolean ok = ACTION_ACK.equals(i.getAction());
                Log.i(TAG, (ok ? "floated" : "noview") + " ack -> " + p);
                for (AckListener l : ACKS) {
                    try {
                        if (ok) l.onFloatAck(p);
                    } catch (Throwable ignored) {
                    }
                }
            }
        };
        android.content.IntentFilter f = new android.content.IntentFilter();
        f.addAction(ACTION_ACK);
        f.addAction(ACTION_NOVIEW);
        try {
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                ctx.getApplicationContext().registerReceiver(ackRx, f,
                        android.content.Context.RECEIVER_EXPORTED);
            } else {
                ctx.getApplicationContext().registerReceiver(ackRx, f);
            }
        } catch (Throwable t) {
            Log.w(TAG, "ACK 接收器注册失败: " + t.getMessage());
            ackRx = null;
        }
    }
}
