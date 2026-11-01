package com.seagull.floatdesktop;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

import java.util.HashMap;
import java.util.Map;

/**
 * 悬浮窗统一挂载点（P1 窗口层，自闭 OverlayWin/AmapHud/FloatLyric/FloatHomeChip
 * 四处窗口机制的收敛体）。
 *
 * 职责（docs/OVERLAY-FLOAT-REFORM.md §4 映射表）：
 *  · addView 带降级链 {2038, 2010} 逐个试，全部失败走 OverlayDiag.noteFail；
 *  · raise() = remove+add 原参数重挂 —— 与高德地图同层（2038）时把卡片重新压上去；
 *  · bump()  = 挂窗后 400/1600/3200ms 三次重贴（防 ROM 偷拆窗，FloatHomeChip 同款）；
 *  · flags 三档：MODE_TAPPABLE(296 可交互) / MODE_THROUGH(312 穿透) /
 *    MODE_INDICATOR(280 透传提示)，拖拽时临时 |=16 解锁触摸；
 *  · 位置记忆：key → (x,y) 持久化 + 贴边钳制。
 *
 * 所有悬浮窗口（悬浮应用槽/悬浮球/歌词/真画面矩形）都经这里挂出。
 */
public final class FloatHost {

    private static final String TAG = "SeagullFloatHost";

    /** 可交互：NOT_FOCUSABLE+NOT_TOUCH_MODAL+LAYOUT_IN_SCREEN = 296（自闭 AmapHud 拖动态）。 */
    public static final int MODE_TAPPABLE =
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
    /** 穿透：296 + NOT_TOUCHABLE = 312（纯显示，触摸落到底下窗口）。 */
    public static final int MODE_THROUGH = MODE_TAPPABLE
            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
    /** 透传提示：NOT_FOCUSABLE+NOT_TOUCHABLE+LAYOUT_IN_SCREEN = 280（纯提示不可摸）。 */
    public static final int MODE_INDICATOR =
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
    /** 拖拽解锁位：临时允许触摸（悬窗收到 move 后自己加，up 后移除）。 */
    public static final int FLAG_UNLOCK_TOUCH = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;

    private static final long[] BUMP_DELAYS = {400, 1600, 3200};
    private static final Handler UI = new Handler(Looper.getMainLooper());

    /** 已挂窗口登记：key → 挂载参数（raise/bump/hide 都按 key 找回）。 */
    private static final Map<String, Entry> LIVE = new HashMap<>();

    /**
     * 沉浸应用在位名单（槽卡让位后）：这些 key 对应的窗口已给应用真界面让位，
     * bump/raise 一律不许再动 —— 重挂有 60ms 摘除期，会把刚压上去的应用界面
     * 撕下来一帧；更糟的是手指正按在卡上时窗被摘，这根手指的触摸流直接死掉，
     * 长按换应用永远弹不出来（用户实测：长按悬浮桌面选不了应用）。
     * 放入：SlotCard 让位（高德 mapLive / 注入版 floated ACK / LIVEAPP 把手）；
     * 摘除：hideForPicker / leaveHome / onSlotClosed 统一走 clearImmune()。
     */
    private static final java.util.Set<String> IMMUNE = new java.util.HashSet<>();

    /** 标记窗口进入「禁止 bump/raise」状态（让位时调）。 */
    public static void setImmune(String key, boolean on) {
        if (on) IMMUNE.add(key);
        else IMMUNE.remove(key);
    }

    /** 清空全部免疫标记（收窗/换绑后状态重置）。 */
    public static void clearImmune() {
        IMMUNE.clear();
    }

    /** 触摸保持期：窗口被手指按住时 bump 一律跳过（400/1600/3200ms 重挂会把
     *  按着的手指摘掉 —— 长按换应用失灵的直接根因）。key → 截止时刻。 */
    private static final Map<String, Long> HOLD_UNTIL = new HashMap<>();

    /** 手指按下时调：此后 ms 毫秒内该 key 的 bump 全部跳过。 */
    public static void holdBump(String key, long ms) {
        HOLD_UNTIL.put(key, System.currentTimeMillis() + ms);
    }

    private static class Entry {
        Context ctx;
        View view;
        WindowManager.LayoutParams lp;
        String posKey;
        int bumps;
    }

    private FloatHost() {}

    /* ---------------- 挂载 / 摘除 ---------------- */

    /**
     * 挂一个悬浮窗（降级链逐 type 试）。
     * @param posKey 位置记忆键（null = 不记忆，位置以 x/y 为准）
     * @return true = 已挂上
     */
    public static synchronized boolean attach(Context ctx, View v, WindowManager.LayoutParams lp,
                                              String key, String posKey) {
        detach(key);
        IMMUNE.remove(key);   // 全新挂载：免疫态不跨挂载残留
        WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) return false;
        if (posKey != null) {
            int[] p = loadPos(ctx, posKey);
            if (p != null) { lp.x = p[0]; lp.y = p[1]; }
        }
        // 降级链：2038 应用悬浮层 → 2010 系统错误层兜底
        Throwable last = null;
        for (int type : OverlayGate.TYPE_CANDIDATES) {
            lp.type = type;
            try {
                wm.addView(v, lp);
                Entry e = new Entry();
                e.ctx = ctx.getApplicationContext();
                e.view = v;
                e.lp = lp;
                e.posKey = posKey;
                LIVE.put(key, e);
                bump(key);   // 挂上就排三次重贴自愈
                Log.i(TAG, "attach " + key + " type=" + type + " xy=(" + lp.x + "," + lp.y + ")");
                return true;
            } catch (Throwable t) {
                last = t;
            }
        }
        OverlayDiag.noteFail("FloatHost.attach(" + key + ")", last);
        return false;
    }

    /** 快捷构建 LayoutParams（gravity 左上、TRANSLUCENT）。 */
    public static WindowManager.LayoutParams lp(int w, int h, int flags) {
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                w, h, OverlayGate.overlayType(), flags, PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.START | Gravity.TOP;
        return p;
    }

    /**
     * remove+add 原参数重挂：把窗口重新压到同层最上（高德地图回前台后调）。
     * 崩溃修复（crumb.log NPE @ ViewRootImpl.performTraversals 实锤）：同帧内
     * removeViewImmediate → addView 同一个 View，部分 ROM 上 ViewRootImpl 状态
     * 残留，下一帧 traversal 拿 null context 直接崩 —— 改为跨一帧（60ms）重挂。
     */
    public static synchronized boolean raise(String key) {
        Entry e = LIVE.get(key);
        if (e == null) return false;
        if (IMMUNE.contains(key)) {
            Log.i(TAG, "raise 跳过（让位态，应用真界面在位）: " + key);
            return true;
        }
        WindowManager wm = (WindowManager) e.ctx.getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) return false;
        try {
            wm.removeViewImmediate(e.view);
        } catch (Throwable ignore) { /* 本来就没挂着，继续 add */ }
        final Entry fe = e;
        final WindowManager fwm = wm;
        final String k = key;
        UI.postDelayed(() -> {
            // 跨帧期间应用回了 ACK（免疫标记立起）→ 不许再挂回去，
            // 否则卡又压到应用界面上头（洛雪小组件压顶的残余路径）
            if (IMMUNE.contains(k)) {
                synchronized (LIVE) { LIVE.remove(k); }
                Log.i(TAG, "raise 重挂中止（让位态）: " + k);
                return;
            }
            Throwable last = null;
            for (int type : OverlayGate.TYPE_CANDIDATES) {
                fe.lp.type = type;
                try {
                    fwm.addView(fe.view, fe.lp);
                    Log.i(TAG, "raise " + k + " type=" + type);
                    return;
                } catch (Throwable t) {
                    last = t;
                }
            }
            OverlayDiag.noteFail("FloatHost.raise(" + k + ")", last);
            synchronized (LIVE) { LIVE.remove(k); }
        }, 60);
        return true;
    }

    /** 摘窗（不抛、不记失败——主动隐藏走这里）。 */
    public static synchronized void detach(String key) {
        HOLD_UNTIL.remove(key);
        Entry e = LIVE.remove(key);
        if (e == null) return;
        try {
            WindowManager wm = (WindowManager) e.ctx.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) wm.removeViewImmediate(e.view);
        } catch (Throwable ignored) {
        }
    }

    public static synchronized boolean isAttached(String key) {
        return LIVE.containsKey(key);
    }

    /** 摘掉本进程经 FloatHost 挂出的全部窗口（服务 onDestroy 用）。 */
    public static synchronized void detachAll() {
        for (String k : LIVE.keySet().toArray(new String[0])) detach(k);
    }

    /* ---------------- bump 自愈 ---------------- */

    /**
     * 400/1600/3200ms 三次 remove+add 重贴（FloatHomeChip 同款）：
     * 防 ROM 权限服务/全屏应用把刚挂的窗偷拆掉。
     */
    public static void bump(String key) {
        for (int i = 0; i < BUMP_DELAYS.length; i++) {
            final String k = key;
            UI.postDelayed(() -> {
                // 让位态窗口绝不重挂：应用真界面在位时 bump 会把它撕一帧，
                // 还会吃掉按在卡上的手指（长按失灵的根因）
                if (!isAttached(k) || IMMUNE.contains(k)) return;
                // 手指按住期间跳过本轮：重挂摘窗 = 手指的 DOWN 随窗消失
                Long until = HOLD_UNTIL.get(k);
                if (until != null && System.currentTimeMillis() < until) return;
                raise(k);
            }, BUMP_DELAYS[i]);
        }
    }

    /* ---------------- 位置更新 / 记忆 ---------------- */

    /** 拖拽/布局回调后更新窗口位置并落盘（贴边钳制由调用方算好传入）。 */
    public static synchronized void updatePosition(Context ctx, String key, int x, int y) {
        Entry e = LIVE.get(key);
        if (e == null) return;
        try {
            WindowManager wm = (WindowManager) e.ctx.getSystemService(Context.WINDOW_SERVICE);
            e.lp.x = x;
            e.lp.y = y;
            wm.updateViewLayout(e.view, e.lp);
            if (e.posKey != null) savePos(e.ctx, e.posKey, x, y);
        } catch (Throwable t) {
            OverlayDiag.noteFail("FloatHost.updatePosition(" + key + ")", t);
        }
    }

    /** 临时切换 flags（拖拽解锁/锁定；穿透↔可交互切换同用）。 */
    public static synchronized void updateFlags(String key, int flags) {
        Entry e = LIVE.get(key);
        if (e == null) return;
        try {
            WindowManager wm = (WindowManager) e.ctx.getSystemService(Context.WINDOW_SERVICE);
            e.lp.flags = flags;
            wm.updateViewLayout(e.view, e.lp);
        } catch (Throwable t) {
            OverlayDiag.noteFail("FloatHost.updateFlags(" + key + ")", t);
        }
    }

    /** 悬浮桌面改造（用户要求 1/2）：贴框同步 —— 位置+尺寸一起改（画布布局驱动）。 */
    public static synchronized void updateRect(Context ctx, String key, int x, int y, int w, int h) {
        Entry e = LIVE.get(key);
        if (e == null || w <= 0 || h <= 0) return;
        try {
            WindowManager wm = (WindowManager) e.ctx.getSystemService(Context.WINDOW_SERVICE);
            e.lp.x = x;
            e.lp.y = y;
            e.lp.width = w;
            e.lp.height = h;
            wm.updateViewLayout(e.view, e.lp);
            if (e.posKey != null) savePos(e.ctx, e.posKey, x, y);
        } catch (Throwable t) {
            OverlayDiag.noteFail("FloatHost.updateRect(" + key + ")", t);
        }
    }

    /** 当前窗口的 LayoutParams（调用方读宽高/位置算贴边）。 */
    public static synchronized WindowManager.LayoutParams params(String key) {
        Entry e = LIVE.get(key);
        return e == null ? null : e.lp;
    }

    /* ---------------- 位置持久化 ---------------- */

    private static SharedPreferences posStore(Context ctx) {
        return ctx.getSharedPreferences("floatpos", Context.MODE_PRIVATE);
    }

    public static void savePos(Context ctx, String key, int x, int y) {
        try {
            posStore(ctx).edit().putInt(key + ".x", x).putInt(key + ".y", y).apply();
        } catch (Throwable ignored) {
        }
    }

    public static int[] loadPos(Context ctx, String key) {
        try {
            SharedPreferences sp = posStore(ctx);
            if (!sp.contains(key + ".x")) return null;
            return new int[]{sp.getInt(key + ".x", 0), sp.getInt(key + ".y", 0)};
        } catch (Throwable t) {
            return null;
        }
    }

    /** 屏幕内钳制 + 贴边吸附（距边 < 24dp 吸到边上，上下留 24dp 不顶出屏）。 */
    public static int[] clamp(Context ctx, int x, int y, int w, int h) {
        android.util.DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        int sw = dm.widthPixels, sh = dm.heightPixels;
        int edge = (int) (dm.density * 24 + 0.5f);
        x = Math.max(0, Math.min(x, sw - w));
        y = Math.max(0, Math.min(y, sh - h));
        if (x < edge) x = 0;
        else if (x > sw - w - edge) x = sw - w;
        if (y < edge) y = 0;
        else if (y > sh - h - edge) y = sh - h;
        return new int[]{x, y};
    }
}
