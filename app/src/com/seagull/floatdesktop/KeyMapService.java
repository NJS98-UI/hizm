package com.seagull.floatdesktop;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * 按键映射（批次 KM，复刻参考桌面普通版 KeyMapService）：
 * AccessibilityService 拦截硬件按键 → 按映射表改派动作。
 *
 * 为什么用 AccessibilityService：它是唯一能在**不 root 改框架**的前提下
 * 拿到原始硬件键事件并「吃掉」的官方通道（canRequestFilterKeyEvents）。
 * 参考实现同款：serviceInfo.flags |= FLAG_REQUEST_FILTER_KEY_EVENTS(32)。
 *
 * 默认映射（车机桌面最常用，可在 RootPanel 改 persist.seagull.keymap 覆盖）：
 *   音量+ (24) → 下一曲      音量- (25) → 上一曲      耳机键 (79) → 播放/暂停
 * 有音乐 app 挂载画布时打给挂载的那个（挂载哪个控制哪个，同底栏播放器语义）。
 *
 * 授权（root 级，用户要求）：ensureAccess() 用 su settings put 直写
 * enabled_accessibility_services + accessibility_enabled，不弹设置 UI 不重启。
 */
public class KeyMapService extends AccessibilityService {

    private static final String TAG = "SeagullKeyMap";
    /** 映射表 prop：格式 "24:next:25:prev:79:playpause"（键码:动作 成对），空=用默认表。 */
    public static final String PROP_MAP = "persist.seagull.keymap";
    /** 开关 prop：1=开（默认）/ 0=关。 */
    public static final String PROP_ON = "persist.seagull.keymap.on";
    private static volatile String mapCached;
    private static volatile long mapCachedAt;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        INSTANCE = this;
        try {
            AccessibilityServiceInfo info = getServiceInfo();
            if (info != null) {
                info.flags |= AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
                // 批次 XN8：dispatchGesture 需要 CAPABILITY_CAN_CONTROL magnification
                // 之外无额外 capability；FLAG_REQUEST_FILTER_KEY_EVENTS 已够。原想
                // 拉 CAN_RETRIEVE_WINDOW_CONTENT（capability 字段无公开 setter，
                // 走 manifest 能力声明），实测不必要——删。
                setServiceInfo(info);
            }
        } catch (Throwable t) {
            Log.w(TAG, "setServiceInfo 失败: " + t);
        }
        // 批次 XN8：注册为 TouchForward 的无障碍注入器——设置页「注入方式=无障碍
        // 通道」后，画中画触摸经 dispatchGesture 注入（公开版无 root 的主通道）。
        TouchForward.setAccessibilityInjector(this::injectMotion);
        Log.i(TAG, "按键映射服务已连接（无障碍注入器已挂）");
    }

    /** 批次 XN8：dispatchGesture 注入（任意线程可调，回调回本服务线程）。 */
    private boolean injectMotion(android.view.MotionEvent e) {
        try {
            if (e == null) return false;
            android.accessibilityservice.GestureDescription.Builder b =
                    new android.accessibilityservice.GestureDescription.Builder();
            int n = Math.min(e.getPointerCount(), 2);   // dispatchGesture 每次一个 stroke 流；多指用多 stroke
            long downTime = e.getDownTime();
            boolean started = false;
            for (int i = 0; i < n; i++) {
                int a = i == 0 ? e.getActionMasked() : android.view.MotionEvent.ACTION_POINTER_DOWN;
                android.accessibilityservice.GestureDescription.StrokeDescription s =
                        strokeFor(e, i, a, downTime, started);
                if (s == null) continue;
                b.addStroke(s);
                started = true;
            }
            if (!started) return false;
            boolean ok = dispatchGesture(b.build(), null, null);
            return ok;
        } catch (Throwable t) {
            Log.w(TAG, "无障碍注入失败: " + t.getClass().getSimpleName());
            return false;
        } finally {
            e.recycle();   // 批次 XN8 复盘：feed() obtain 的快照事件由注入端回收
        }
    }

    /** 单指事件 → 一次连续 stroke（MOVE 段用 willContinue 拼流；tap/swipe 直发）。 */
    private android.accessibilityservice.GestureDescription.StrokeDescription strokeFor(
            android.view.MotionEvent e, int idx, int action, long downTime, boolean started) {
        long dt = Math.max(16, e.getEventTime() - Math.max(downTime, e.getEventTime() - 300));
        android.graphics.Path path = new android.graphics.Path();
        path.moveTo(e.getX(idx), e.getY(idx));
        if (action == android.view.MotionEvent.ACTION_MOVE && lastA11yPoint[idx] != null) {
            path.lineTo(e.getX(idx), e.getY(idx));
        }
        android.accessibilityservice.GestureDescription.StrokeDescription s =
                new android.accessibilityservice.GestureDescription.StrokeDescription(
                        path, 0, Math.max(24, dt), action == android.view.MotionEvent.ACTION_MOVE);
        if (action == android.view.MotionEvent.ACTION_MOVE) {
            lastA11yPoint[idx] = new float[]{e.getX(idx), e.getY(idx)};
        } else if (action == android.view.MotionEvent.ACTION_UP
                || action == android.view.MotionEvent.ACTION_CANCEL) {
            lastA11yPoint[idx] = null;
        } else {
            lastA11yPoint[idx] = new float[]{e.getX(idx), e.getY(idx)};
        }
        return s;
    }

    /** 无障碍通道的上一触点（MOVE 段 lineTo 用；UP/CLEAR 清）。 */
    private final float[][] lastA11yPoint = new float[2][];

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        INSTANCE = null;
        TouchForward.setAccessibilityInjector(null);   // 服务断开必须摘注入器
        // 悬浮桌面授权链：无障碍掉线即时告知（回桌面 permChain 会再弹补授权页）
        CrumbLog.crumb("a11y onUnbind（无障碍掉线）");
        try {
            android.widget.Toast.makeText(this,
                    "海鸥悬浮桌面：无障碍已断开，回桌面可重新授权",
                    android.widget.Toast.LENGTH_LONG).show();
        } catch (Throwable ignored) {
        }
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        TouchForward.setAccessibilityInjector(null);
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // 批次悬浮改造（P4）：TYPE_WINDOW_STATE_CHANGED → 前台包名判定，
        // 全 App 悬浮卡显隐/高德真画面让位的唯一数据源（自闭 KeyMapA11y 同构）
        try {
            if (event != null
                    && event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    && event.getPackageName() != null) {
                String p = event.getPackageName().toString();
                if (!p.isEmpty()) {
                    FG_PACKAGE = p;
                    // 悬浮桌面改造（用户要求 3）：前台切换 → 悬浮槽贴框/收起联动
                    FloatSlotsService.onForegroundChanged(this, p);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onInterrupt() {
    }

    /* ---------------- 前台判定 + 后台拉起豁免（悬浮桌面 P4 核心） ---------------- */

    /** 最近一次窗口事件的前台包名（volatile，任意线程读）。 */
    private static volatile String FG_PACKAGE;

    /** 当前前台包名；无障碍未连上时返回 null（调用方按未知处理，不猜测）。 */
    public static String fgPackage() {
        return FG_PACKAGE;
    }

    public static boolean isConnected() {
        return INSTANCE != null;
    }

    private static volatile KeyMapService INSTANCE;

    /** 回桌面：GLOBAL_ACTION_HOME（等效按 HOME 键，自动挂载链用）。无障碍在位才可用。 */
    public static boolean goHome() {
        KeyMapService svc = INSTANCE;
        if (svc == null) return false;
        try {
            return svc.performGlobalAction(GLOBAL_ACTION_HOME);
        } catch (Throwable t) {
            Log.w(TAG, "goHome 失败: " + t);
            return false;
        }
    }

    /** 无障碍服务上下文直接启动：后台拉起豁免通道（自闭 DotA11y.launch 同构）。 */
    public static void launchGlobal(Intent it) {
        KeyMapService svc = INSTANCE;
        if (svc == null) return;
        try {
            it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            svc.startActivity(it);
        } catch (Throwable t) {
            Log.w(TAG, "launchGlobal 失败: " + t);
        }
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        try {
            if (event == null || !isOn()) return super.onKeyEvent(event);
            int code = event.getKeyCode();
            String action = mappingFor(code);
            if (action == null) return super.onKeyEvent(event);
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                // 映射键的 DOWN 一律吃掉：原键行为（音量调节）不发生，
                // 只等 UP 时执行映射动作 —— 旧版放行 DOWN 导致「音量照变 + 又切歌」双重动作
                return true;
            }
            if (event.getAction() != KeyEvent.ACTION_UP) return true;
            if (event.getRepeatCount() > 0) return true;   // 长按重复吃掉
            dispatch(action);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "处理按键出错: " + t);
            return false;
        }
    }

    /** 开关：prop persist.seagull.keymap.on，默认开。
     *  批次 XN8 修 P2：onKeyEvent 每个按键都走一次 su fork getprop（连击时每次
     *  50-300ms 叠加）——加 10s 缓存，与 mappingFor 同口径；setOn 时主动失效。 */
    private static volatile String onCached;
    private static volatile long onCachedAt;

    public static boolean isOn() {
        long now = android.os.SystemClock.elapsedRealtime();
        String c = onCached;
        if (c != null && now - onCachedAt < 10_000L) return "1".equals(c);
        try {
            String v = SysOps.getProp(PROP_ON);
            if (v == null || v.trim().isEmpty()) v = "1";
            onCached = v.trim();
            onCachedAt = now;
            return "1".equals(onCached);
        } catch (Throwable t) {
            return true;
        }
    }

    public static void setOn(boolean on) {
        try {
            onCached = null;   // XN8：立刻失效缓存
            onCachedAt = 0;
            SysOps.setProp(PROP_ON, on ? "1" : "0");
        } catch (Throwable ignored) {
        }
    }

    /** 键码 → 动作名（prop 优先，空则默认表）。prop 读走 root su，10s 缓存。 */
    private String mappingFor(int code) {
        long now = System.currentTimeMillis();
        String map;
        if (now - mapCachedAt < 10_000) {
            map = mapCached;
        } else {
            map = null;
            try {
                map = SysOps.getProp(PROP_MAP);
            } catch (Throwable ignored) {
            }
            mapCached = map;
            mapCachedAt = now;
        }
        if (map != null && !map.trim().isEmpty()) {
            String[] kv = map.trim().split(":");
            for (int i = 0; i + 1 < kv.length; i += 2) {
                try {
                    if (Integer.parseInt(kv[i].trim()) == code) return kv[i + 1].trim();
                } catch (NumberFormatException ignored) {
                }
            }
            return null;
        }
        // 默认表：音量上下曲 + 耳机键播放暂停
        switch (code) {
            case KeyEvent.KEYCODE_VOLUME_UP:   return "next";
            case KeyEvent.KEYCODE_VOLUME_DOWN: return "prev";
            case KeyEvent.KEYCODE_HEADSETHOOK: return "playpause";
            default: return null;
        }
    }

    /** 动作分发：媒体控制打给挂载画布的那个播放器；导航类打桌面。 */
    private void dispatch(String action) {
        String pkg = null;
        try {
            for (int slot : new int[]{1, 2}) {
                String p = PipBoard.loadPkg(this, slot);
                if (p != null && MediaListenerService.isMusicPkg(p)) { pkg = p; break; }
            }
            if (pkg == null) {
                MediaListenerService.Snap s = MediaListenerService.snap();
                pkg = s == null ? null : s.pkg;
            }
        } catch (Throwable ignored) {
        }
        switch (action) {
            case "next":
            case "prev":
            case "playpause":
                MediaListenerService.control(pkg, action);
                break;
            case "home":
                startActivity(new Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_HOME)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                break;
            default:
                break;
        }
        Log.i(TAG, "按键映射执行: " + action + (pkg != null ? " → " + pkg : ""));
    }

    /* ---------------- root 级自授权（不弹 UI、不重启） ---------------- */

    /** 无障碍服务是否已授权。 */
    public static boolean isEnabled(Context ctx) {
        try {
            String s = Settings.Secure.getString(ctx.getContentResolver(),
                    "enabled_accessibility_services");
            if (s == null || s.isEmpty()) return false;
            ComponentName cn = new ComponentName(ctx, KeyMapService.class);
            for (String part : s.split(":")) {
                ComponentName c = ComponentName.unflattenFromString(part.trim());
                if (c != null && c.equals(cn)) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * root 直写无障碍授权：enabled_accessibility_services 追加本服务 +
     * accessibility_enabled=1。用户要求走 root 级授权 —— su settings put 一次到位。
     */
    public static void ensureAccess(Context ctx) {
        if (ctx == null || isEnabled(ctx)) return;
        ComponentName cn = new ComponentName(ctx, KeyMapService.class);
        String flat = cn.flattenToString();
        try {
            // 批次 XN8 修 P2：getprop 读不了 Settings.Secure 的键（恒空 + 白付一次
            // su fork）——直接走 settings get。
            String cur = Caps.exec("settings get secure enabled_accessibility_services");
            String nv;
            if (cur == null || cur.trim().isEmpty() || "null".equals(cur.trim())) {
                nv = flat;
            } else {
                String c = cur.trim();
                nv = c.contains(flat) ? c : c + ":" + flat;
            }
            Caps.exec("settings put secure enabled_accessibility_services '" + nv + "'");
            Caps.exec("settings put secure accessibility_enabled 1");
            Log.i(TAG, "按键映射 root 授权完成: " + nv);
        } catch (Throwable t) {
            Log.w(TAG, "root 授权失败: " + t);
        }
    }
}
