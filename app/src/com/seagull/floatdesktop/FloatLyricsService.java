package com.seagull.floatdesktop;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 批次 B4：浮动歌词悬浮窗（TYPE_APPLICATION_OVERLAY）。
 *
 * 数据：Lyrics.addSink 只当「1s 节拍器」，窗口文本由自己调
 * Lyrics.window(ctx, m, floatLines) 取 —— 行数跟浮动窗自己的配置走，
 * 不跟桌面时钟块。当前句下标用 Lyrics.indexInWindow（与 pipeline 同一套
 * 中心对齐公式，所见即所指），高亮 = ForegroundColorSpan + RelativeSizeSpan。
 *
 * 手势：拖动换位（raw 差值即位移，落位 model.floatX/floatY）；
 * 双击 / 向外甩出 = 关闭功能（setEnabled false，设置页开关同步熄灭）。
 *
 * 开关：model.floatLyrics；setEnabled 同 BallService 款 —— 写 model + 起停服务。
 * 配置变更：LauncherModel.bumpCfg() 后 FloatLyricsService.restyle(ctx) 整窗重建。
 */
public class FloatLyricsService extends android.app.Service {
    private static final String TAG = "SeagullFloatLyric";

    private static FloatLyricsService inst;

    private WindowManager wm;
    private Handler ui;
    private LinearLayout win;
    private TextView[] lines;
    private WindowManager.LayoutParams lp;
    private String lastTitle = "";

    /* 拖动手势状态 */
    private float downRawX, downRawY;
    private long downAt;
    private boolean dragging;
    private int startX, startY;
    private VelocityTracker vt;
    private long lastTapAt;
    private ValueAnimator anim;

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        inst = this;
        ui = new Handler(Looper.getMainLooper());
        BallService.ensureAccess(this);   // root 直放 overlay：appops set，不弹设置不重启
        if (!isOn(this)) { stopSelf(); return; }
        Lyrics.start(this);               // 心跳总线常驻，sink 1s 一拍
        Lyrics.addSink(sink);
        try {
            buildWindow();
            Log.i(TAG, "浮动歌词已挂起");
        } catch (Throwable t) {
            Log.w(TAG, "浮动歌词挂起失败（overlay 权限？）: " + t);
            stopSelf();
        }
    }

    @Override
    public void onDestroy() {
        Lyrics.removeSink(sink);
        if (inst == this) inst = null;
        if (anim != null) { anim.cancel(); anim = null; }
        try { if (win != null) wm.removeView(win); } catch (Throwable ignored) {}
        win = null;
        Log.i(TAG, "浮动歌词已摘下");
        super.onDestroy();
    }

    /* ---------------- 窗口 ---------------- */

    private void buildWindow() {
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        LauncherModel m = cfg(this);
        lines = new TextView[Math.max(1, Math.min(m.floatLines, 8))];
        win = new LinearLayout(this);
        win.setOrientation(LinearLayout.VERTICAL);
        win.setGravity(Gravity.CENTER);
        win.setBackground(Skin.round(0x66000000, 18f));
        int padV = dp(this, m.floatPadY);
        win.setPadding(dp(this, 14), padV, dp(this, 14), padV);

        for (int i = 0; i < lines.length; i++) {
            TextView t = new TextView(this);
            t.setSingleLine(true);
            t.setGravity(Gravity.CENTER);
            t.setShadowLayer(dp(this, 2), 0, dp(this, 1), 0xB3000000);
            t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, textSizeDip(m));
            win.addView(t, new LinearLayout.LayoutParams(-2, -2));
            lines[i] = t;
        }

        lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        lp.x = m.floatX;   // 拖动落位（gravity 锚点偏移），0 = 回中
        lp.y = m.floatY >= 0 ? m.floatY
                : getResources().getDisplayMetrics().heightPixels * 3 / 4;   // 首挂兜底：屏幕下 1/4
        lp.alpha = Math.max(0.3f, Math.min(1f, m.floatAlpha / 100f));

        win.setOnTouchListener(gestures);
        wm.addView(win, lp);
        lastTitle = "\u0000";   // 强制首帧刷歌名行
        refresh();
    }

    private float textSizeDip(LauncherModel m) {
        float pct = Math.max(40, Math.min(200, m.floatTextSize)) / 100f;
        return 16f * pct * Math.max(0.5f, Math.min(2f, m.fontScale / 100f));
    }

    /** sink / 节拍：取自己的窗口并渲染。 */
    private void refresh() {
        if (win == null) return;
        LauncherModel m = cfg(this);
        int n = lines.length;
        String[] w = Lyrics.window(this, m, n);
        // 歌名行：只在换歌时重排（避免每秒 relayout）
        String np = Lyrics.nowPlaying();
        if (!np.equals(lastTitle)) {
            lastTitle = np;
            lines[0].setText(np.isEmpty() ? "♪" : np);
        }
        int cl = Lyrics.playing() ? Lyrics.indexInWindow(n) : -1;
        for (int i = 0; i < n; i++) {
            String s = (w != null && i < w.length && w[i] != null) ? w[i] : "";
            boolean isCur = (i == cl && i != 0 && !s.isEmpty());
            CharSequence shown = s;
            if (isCur) {
                SpannableStringBuilder sb = new SpannableStringBuilder(s);
                sb.setSpan(new ForegroundColorSpan(Skin.c(R.color.leaf)), 0, sb.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new RelativeSizeSpan(1.25f), 0, sb.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                shown = sb;
            }
            TextView t = lines[i];
            if (i == 0) {
                t.setTextColor(np.isEmpty() ? 0x80FFFFFF : Skin.c(R.color.text));
                t.setTypeface(null, Typeface.BOLD);
            } else {
                t.setText(shown);
                t.setTextColor(isCur ? Skin.c(R.color.leaf) : 0x99FFFFFF);
                t.setTypeface(null, isCur ? Typeface.BOLD : Typeface.NORMAL);
            }
        }
    }

    private final Lyrics.Sink sink = (window, title, artist) -> ui.post(this::refresh);

    /** 字号 / 透明度 / 边距轻量应用（配置页拖动中每档都调，不走 WM 重挂）。 */
    private void restyleLive(LauncherModel m) {
        float dip = textSizeDip(m);
        for (TextView t : lines) t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, dip);
        int padV = dp(this, m.floatPadY);
        win.setPadding(dp(this, 14), padV, dp(this, 14), padV);
        if (lp != null) lp.alpha = Math.max(0.3f, Math.min(1f, m.floatAlpha / 100f));
        try { wm.updateViewLayout(win, lp); } catch (Throwable ignored) {}
    }

    /** 配置变更（字号/行数/边距/透明度）：整窗重建，overlay 窗改布局不如拆了重挂。 */
    private void rebuild() {
        if (win != null) {
            try { wm.removeView(win); } catch (Throwable ignored) {}
            win = null;
        }
        if (anim != null) { anim.cancel(); anim = null; }
        buildWindow();
    }

    /* ---------------- 手势：拖动 / 双击关 / 甩出关 ---------------- */

    private final View.OnTouchListener gestures = new View.OnTouchListener() {
        @Override
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downRawX = e.getRawX(); downRawY = e.getRawY();
                    downAt = System.currentTimeMillis();
                    startX = lp.x; startY = lp.y;
                    dragging = false;
                    if (vt != null) vt.recycle();
                    vt = VelocityTracker.obtain();
                    vt.addMovement(e);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    if (vt != null) vt.addMovement(e);
                    float dx = e.getRawX() - downRawX;
                    float dy = e.getRawY() - downRawY;
                    if (!dragging && Math.abs(dx) > touchSlop()) dragging = true;
                    if (dragging) {
                        lp.x = startX + (int) dx;   // raw 差值即位移，不依赖 gravity 口径
                        lp.y = startY + (int) dy;
                        try { wm.updateViewLayout(win, lp); } catch (Throwable ignored) {}
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP: {
                    if (vt != null) { vt.addMovement(e); vt.computeCurrentVelocity(1000); }
                    float vx = vt == null ? 0 : vt.getXVelocity();
                    float vy = vt == null ? 0 : vt.getYVelocity();
                    if (vt != null) { vt.recycle(); vt = null; }
                    long dt = System.currentTimeMillis() - downAt;
                    if (dragging) {
                        if (dt < 600 && (Math.abs(vx) > 4000 || Math.abs(vy) > 4000)) {
                            shutdown();   // 甩出 = 关
                        } else {
                            LauncherModel m = FloatLyricsService.this.cfg(FloatLyricsService.this);
                            m.floatX = lp.x; m.floatY = lp.y; m.save();
                        }
                        return true;
                    }
                    if (dt < 300) {   // 未拖动：双击（600ms 内两连点）= 关
                        long now = System.currentTimeMillis();
                        if (now - lastTapAt < 600) { lastTapAt = 0; shutdown(); }
                        else lastTapAt = now;
                    }
                    return true;
                }
                case MotionEvent.ACTION_CANCEL:
                    if (vt != null) { vt.recycle(); vt = null; }
                    dragging = false;
                    return true;
                default:
                    return false;
            }
        }
    };

    /** 关闭功能：写 model.floatLyrics=false + 停服务，设置页开关同步熄灭。 */
    private void shutdown() {
        LauncherModel m = cfg(this);
        m.floatLyrics = false;
        m.save();
        LauncherModel.bumpCfg();
        stopSelf();
    }

    private int touchSlop() {
        return ViewConfiguration.get(this).getScaledTouchSlop();
    }

    /* ---------------- 开关 / 配置同步 ---------------- */

    private static LauncherModel cfgM;
    private static int cfgVer;

    /** 注入调用方（设置页）的活 model：拖动中的未落盘值也能实时进服务。 */
    private static void adopt(LauncherModel m) {
        cfgM = m;
        cfgVer = LauncherModel.cfgVersion();
    }

    private static LauncherModel cfg(Context ctx) {
        int v = LauncherModel.cfgVersion();
        LauncherModel m = cfgM;
        if (m == null || v != cfgVer) {
            m = new LauncherModel(ctx, false);
            cfgM = m;
            cfgVer = v;
        }
        return m;
    }

    /** 开关读 model.floatLyrics（设置页「显示浮动歌词」同源）。 */
    public static boolean isOn(Context ctx) {
        try { return cfg(ctx).floatLyrics; } catch (Throwable t) { return false; }
    }

    /**
     * 起停服务。吃调用方（设置页）的活 model：先 adopt 再起停，
     * onCreate→isOn 读到的就是刚翻转后的值，不会被服务侧旧缓存 stopSelf 掉。
     * （走 LauncherModel.context() 公开访问器。）
     */
    public static void setEnabled(LauncherModel m, boolean on) {
        adopt(m);
        try {
            Context c = m.context();
            if (on) c.startService(new Intent(c, FloatLyricsService.class));
            else c.stopService(new Intent(c, FloatLyricsService.class));
        } catch (Throwable ignored) {}
    }

    /**
     * 配置变更同步（设置页改字号/行数/透明度/边距后调）。
     * 直接吃调用方的活 model（拖动中的未落盘值实时生效）；行数变了才整窗重建，
     * 字号/透明度/边距走轻量刷新，避免拖动中每档一次 WM IPC。
     */
    public static void restyle(LauncherModel m) {
        FloatLyricsService s = inst;
        if (s == null || s.ui == null) return;
        adopt(m);
        s.ui.post(() -> {
            if (s.win == null) return;
            int want = Math.max(1, Math.min(m.floatLines, 8));
            if (s.lines == null || s.lines.length != want) {
                s.rebuild();
            } else {
                s.restyleLive(m);
                s.refresh();
            }
        });
    }

    private int dp(Context c, int v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }
}
