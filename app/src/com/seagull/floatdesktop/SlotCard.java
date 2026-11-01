package com.seagull.floatdesktop;

import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

/**
 * 悬浮应用槽卡（悬浮桌面 P2 核心，自闭 AmapHud 渲染纪律 + FloatHomeChip 拖拽纪律）。
 *
 * 两个画中画窗口 → 两个自由绑定槽位，每个槽位一张自绘卡。按绑定 App 类型渲染：
 *  · NAV    导航卡：AmapNavClient + NavInfoReceiver 双数据源，画 距离/路名/转向；
 *  · MEDIA  媒体卡：Lyrics.Sink 画 歌名/歌手/当前歌词行；
 *  · GENERIC 通用入口卡：图标 + 应用名，点击即启动。
 * 交互：单击主体拉起 App（无障碍豁免通道）、长按拖动（位置记忆）、× 关闭槽位。
 * 纪律：只有信息没有复杂控件；数据空态如实显示；正文不进 logcat。
 */
public class SlotCard extends View implements
        AmapNavClient.Listener, NavInfoReceiver.Listener, Lyrics.Sink,
        AmapMapDirect.AckListener {

    public static final int TYPE_NAV = 0;
    public static final int TYPE_MEDIA = 1;
    public static final int TYPE_GENERIC = 2;
    /** 悬浮版应用（自带悬浮窗的应用）：海鸥只出小把手拉起，界面由应用自己悬浮。 */
    public static final int TYPE_LIVEAPP = 3;

    /**
     * 悬浮版应用名单：这些应用修改/定制版自带悬浮窗（启动后在应用内开悬浮
     * 即挂 TYPE_APPLICATION_OVERLAY 全画面），海鸥不画大卡挡它 —— 只出把手。
     *  · cn.toside.music.mobile   LX 音乐悬浮版（桌面歌词/悬浮播放器）
     *  · com.netease.cloudmusic.iot  网易云车机悬浮版（悬浮播放器）
     */
    public static boolean isLiveApp(String pkg) {
        if (pkg == null) return false;
        return pkg.equals("cn.toside.music.mobile")
                || pkg.startsWith("com.netease.cloudmusic.iot");
    }

    /** 卡片默认尺寸（px，构建时按密度算）。 */
    public static int cardW(Context c) { return dp(c, 300); }
    public static int cardH(Context c) { return dp(c, 112); }

    private final int slot;                 // 1 / 2
    private final String pkg;
    private final int type;
    private final String label;
    private final Listener listener;

    /* 绘制资产 */
    private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint txtSub = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint txtBig = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint close = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconP = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private android.graphics.Bitmap appIcon;

    /* 数据态 */
    private AmapNavClient.NavState nav;         // 高德车机版服务线
    private NavInfoReceiver.NavInfo navInfo;    // 广播线（vivo/其他地图）
    private String mTitle, mArtist, mLyric;
    private String status = "…";
    /** 高德真画面态（P3）：showmap 已发出 → 槽卡让位，只画极简框不画数据卡。 */
    private boolean mapLive;
    /** 贴框模式（悬浮应用槽）：固定在画框当中，禁自由拖拽（用户要求 3）。 */
    private final boolean frameLocked;

    public interface Listener { void onSlotClosed(int slot); }

    public SlotCard(Context c, int slot, String pkg, Listener l) {
        super(c);
        this.slot = slot;
        this.pkg = pkg;
        this.listener = l;
        this.type = typeOf(pkg);
        this.label = appName(c, pkg);
        boolean locked = true;
        try {
            locked = new LauncherModel(c, false).floatSlotsEnabled;
        } catch (Throwable ignored) {
        }
        this.frameLocked = locked;

        int r = dp(c, 14);
        bg.setColor(Color.argb(216, 20, 24, 30));
        txt.setColor(Color.WHITE);
        txt.setTypeface(Typeface.DEFAULT_BOLD);
        txt.setTextSize(dp(c, 17));
        txtSub.setColor(Color.argb(190, 255, 255, 255));
        txtSub.setTextSize(dp(c, 14));
        txtBig.setColor(Color.WHITE);
        txtBig.setTypeface(Typeface.DEFAULT_BOLD);
        txtBig.setTextSize(dp(c, 24));
        close.setColor(Color.argb(150, 255, 255, 255));
        close.setTextSize(dp(c, 14));
        close.setStrokeWidth(dp(c, 2));
        close.setStrokeCap(Paint.Cap.ROUND);
        setLayerType(LAYER_TYPE_SOFTWARE, null);
        try {
            android.graphics.drawable.Drawable d = c.getPackageManager()
                    .getApplicationIcon(pkg);
            appIcon = android.graphics.drawable.BitmapDrawable.class.cast(d) != null
                    ? ((android.graphics.drawable.BitmapDrawable) d).getBitmap() : null;
            if (appIcon == null && d != null) {
                // 非 bitmap 图标：画进一张位图备用
                appIcon = android.graphics.Bitmap.createBitmap(
                        dp(c, 44), dp(c, 44), android.graphics.Bitmap.Config.ARGB_8888);
                Canvas cv = new Canvas(appIcon);
                d.setBounds(0, 0, cv.getWidth(), cv.getHeight());
                d.draw(cv);
            }
        } catch (Throwable ignored) {
        }
        /* 数据订阅（按类型） */
        if (type == TYPE_NAV) {
            AmapNavClient.get(c).addListener(this);
            AmapNavClient.get(c).start(pkg);   // 绑的不是高德时静默失败，广播线仍可用
            NavInfoReceiver.addSink(this);
            NavInfoReceiver.register(c);
            if (nav != null) onNavState(nav);
        } else if (type == TYPE_MEDIA) {
            Lyrics.addSink(this);
            Lyrics.start(c);
        }
        /* 注入版应用 ACK（星环悬浮补丁）：showmap 探测后应用回了 floated 就真界面让位 */
        if (!SlotCard.isLiveApp(pkg)) {
            AmapMapDirect.registerAck(c);
            AmapMapDirect.addAckListener(this);
        }
    }

    public String boundPkg() { return pkg; }

    /** 包名 → 槽卡类型（悬浮版名单 > 车机地图/媒体名单）。 */
    public static int typeOf(String pkg) {
        if (pkg == null) return TYPE_GENERIC;
        if (isLiveApp(pkg)) return TYPE_LIVEAPP;   // 先于 MEDIA（网易云 iot 前缀重叠）
        if (pkg.startsWith("com.autonavi.") || pkg.equals("com.baidu.BaiduMap")
                || pkg.startsWith("com.baidu.naviauto") || pkg.startsWith("com.baidu.BaiduNavi")
                || pkg.startsWith("com.tencent.map")) return TYPE_NAV;
        if (pkg.startsWith("com.netease.") || pkg.startsWith("com.tencent.qqmusic")
                || pkg.startsWith("cn.kuwo.") || pkg.startsWith("com.kugou.")
                || pkg.startsWith("com.ximalaya.") || pkg.startsWith("fm.xiami")
                || pkg.startsWith("com.xiaoyutedge.") || pkg.startsWith("com.tencent.karaoke"))
            return TYPE_MEDIA;
        return TYPE_GENERIC;
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        raiseMapIfAny();
    }

    @Override protected void onDetachedFromWindow() {
        closeMapIfAny();
        super.onDetachedFromWindow();
    }

    /** 高德真画面 / 注入版应用真界面（P3+星环补丁）：矩形跟随（任意槽）。 */
    private void raiseMapIfAny() {
        Context c = getContext();
        try {
            // showmap 矩形 = 画布槽位满框（把手型槽卡窗口只有 150dp 小条，
            // 真界面必须开满框；画布没量出来时退本窗矩形兜底）
            int fx, fy, fw, fh;
            int[] r = PipBoard.SLOT_RECT[slot - 1];
            if (r != null && r[2] > 0 && r[3] > 0) {
                fx = r[0]; fy = r[1]; fw = r[2]; fh = r[3];
            } else {
                WindowManager.LayoutParams lp0 = FloatHost.params("slot" + slot);
                if (lp0 == null) return;
                fx = lp0.x; fy = lp0.y; fw = lp0.width; fh = lp0.height;
            }
            // 防闪：同矩形不重发（syncSlotRect 布局连发/挂载重复触发时，
            // 注入版每次收 showmap 都重定位会闪一下）；forceMapRefresh 清哨兵强制发
            if (fx == sentX && fy == sentY && fw == sentW && fh == sentH) return;
            sentX = fx; sentY = fy; sentW = fw; sentH = fh;
            if (AmapMapDirect.isCarAmap(pkg)) {
                // 高德系：真画面开关（默认开）直接判定 —— 高德不发 ACK
                LauncherModel m = new LauncherModel(c, false);
                if (m.slotMapDirect) {
                    AmapMapDirect.show(c, pkg, fx, fy, fw, fh);
                    boolean wasLive = mapLive;
                    mapLive = true;
                    postInvalidate();
                    if (!wasLive) postDelayed(this::shrinkToBar, 60);
                }
                return;
            }
            // 所有绑定应用统一 showmap 探测：星环注入版响应并把整个界面挂进满框，
            // 回 floated ACK → mapLive 让位；未注入应用收不到广播（setPackage 定向），
            // 零副作用 —— isLiveApp 名单只作为「没 ACK 时的把手兜底」，不再拦截探测
            AmapMapDirect.show(c, pkg, fx, fy, fw, fh);
        } catch (Throwable ignored) {
        }
    }

    private int sentX = Integer.MIN_VALUE, sentY, sentW, sentH;

    private void closeMapIfAny() {
        try {
            if (AmapMapDirect.placeable(pkg)) {
                AmapMapDirect.close(getContext(), pkg);
                mapLive = false;
                postInvalidate();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 窗口位置变化后（拖完/raise 后）重发 showmap 跟随新矩形。 */
    public void refreshMapRect() {
        // 贴框模式：矩形变化直接 show 新矩形（高德原窗重定位），不必 close 再开
        postDelayed(this::raiseMapIfAny, 60);
    }

    /** 回桌面强制重发 showmap（注入版界面可能被系统回收，同矩形也要再指挥一次）。 */
    public void forceMapRefresh() {
        sentX = Integer.MIN_VALUE;   // 清去重
        postDelayed(this::raiseMapIfAny, 60);
    }

    public boolean mapLive() { return mapLive; }

    /* ---------------- 渲染 ---------------- */

    @Override protected void onDraw(Canvas cv) {
        int w = getWidth(), h = getHeight();
        float r = dp(14);
        // 真画面/真界面态：应用自己的窗挂进画框了，槽卡缩成右上角小控制条 ——
        // 不遮界面；「⇄」=换应用（弹选择器）、「×」=关槽，长按同样弹选择器
        if (mapLive) {
            drawControlBar(cv, w, h);
            return;
        }
        cv.drawRoundRect(new RectF(0, 0, w, h), r, r, bg);

        if (type == TYPE_NAV) drawNav(cv, w, h);
        else if (type == TYPE_MEDIA) drawMedia(cv, w, h);
        else if (type == TYPE_LIVEAPP) drawLiveApp(cv, w, h);
        else drawGeneric(cv, w, h);

        // 右上角 ×（热区见 onTouchEvent）
        cv.drawText("×", w - dp(18), dp(20), close);
    }

    /** 右上角小控制条（真界面态专用）：⇄ 换应用 · × 关槽。 */
    public static int barW(Context c) { return dp(c, 132); }
    public static int barH(Context c) { return dp(c, 34); }

    private void drawControlBar(Canvas cv, int w, int h) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xCC16273A);
        cv.drawRoundRect(new RectF(0, 0, w, h), h / 2f, h / 2f, p);
        Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
        t.setColor(0xFFFFFFFF);
        t.setTextSize(dp(13));
        Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        dot.setColor(0x66FFFFFF);
        dot.setStrokeWidth(dp(1));
        cv.drawLine(w * 0.62f, dp(9), w * 0.62f, h - dp(9), dot);
        t.setTextAlign(Paint.Align.CENTER);
        cv.drawText("⇄ 换应用", w * 0.34f, h / 2f + dp(5), t);
        cv.drawText("×", w - dp(14), h / 2f + dp(5), t);
    }

    /**
     * 悬浮版应用把手：半透明圆角条（应用名），其余全透明 ——
     * 应用自己的悬浮窗全画面显示，把手只是「回桌面时的控制柄」。
     */
    private void drawLiveApp(Canvas cv, int w, int h) {
        float bh = dp(30);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xB3162732);
        cv.drawRoundRect(new RectF(dp(8), h - bh - dp(6), w - dp(8), h - dp(6)),
                bh / 2f, bh / 2f, p);
        Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
        t.setColor(0xFFFFFFFF);
        t.setTextSize(dp(14));
        t.setTextAlign(Paint.Align.CENTER);
        cv.drawText("▶ " + null2dash(label), w / 2f, h - dp(14), t);
    }

    private void drawNav(Canvas cv, int w, int h) {
        if (nav == null && navInfo == null) {
            empty(cv, "导航未开始 · " + label, "等待地图广播 / 导航服务…");
            return;
        }
        if (nav != null) {
            // 第一行：本段剩余 + 路名；第二行：全程 剩余时间/距离；第三行：下一路名
            cv.drawText(fmtDist(nav.segmentRemainM) + "  " + null2dash(nav.roadName),
                    dp(14), dp(34), txtBig);
            String eta = nav.routeRemainS > 0
                    ? (nav.routeRemainS / 60) + " 分钟 · " + fmtDist(nav.routeRemainM)
                    : null2dash(nav.nextRoadName);
            cv.drawText(eta, dp(14), h - dp(38), txtSub);
            cv.drawText("前往 " + null2dash(nav.nextRoadName), dp(14), h - dp(14), txt);
        } else {
            NavInfoReceiver.NavInfo i = navInfo;
            String op = (i.dist.isEmpty() ? "" : i.dist + i.unit + " ") + i.op;
            cv.drawText(op.isEmpty() ? label : op, dp(14), dp(34), txtBig);
            if (!i.t1.isEmpty()) cv.drawText("进入 " + i.t1, dp(14), h - dp(14), txt);
            if (!i.where.isEmpty()) cv.drawText(i.where, dp(14), h - dp(38), txtSub);
        }
    }

    private void drawMedia(Canvas cv, int w, int h) {
        if (mTitle == null) {
            empty(cv, "媒体待播 · " + label, "车机开始播放后显示歌名与歌词");
            return;
        }
        cv.drawText(mTitle, dp(14), dp(30), txt);
        cv.drawText(null2dash(mArtist), dp(14), dp(52), txtSub);
        cv.drawText(mLyric == null || mLyric.isEmpty() ? "♪ …" : mLyric,
                dp(14), h - dp(16), txtBig);
    }

    private void drawGeneric(Canvas cv, int w, int h) {
        int ix = dp(14), iy = (h - dp(44)) / 2;
        if (appIcon != null) {
            cv.drawBitmap(appIcon, null, new RectF(ix, iy, ix + dp(44), iy + dp(44)), iconP);
        } else {
            cv.drawRoundRect(new RectF(ix, iy, ix + dp(44), iy + dp(44)),
                    dp(10), dp(10), txtSub);
        }
        cv.drawText(null2dash(label), ix + dp(56), iy + dp(20), txt);
        cv.drawText("点击打开", ix + dp(56), iy + dp(40), txtSub);
    }

    private void empty(Canvas cv, String t, String s) {
        int w = getWidth();
        txt.setTextAlign(Paint.Align.CENTER);
        txtSub.setTextAlign(Paint.Align.CENTER);
        cv.drawText(t, w / 2f, getHeight() / 2f - dp(6), txt);
        cv.drawText(s, w / 2f, getHeight() / 2f + dp(18), txtSub);
        txt.setTextAlign(Paint.Align.LEFT);
        txtSub.setTextAlign(Paint.Align.LEFT);
    }

    /* ---------------- 交互：单击启动 / 长按拖动 / × 关闭 ---------------- */

    private float downX, downY;
    private long downAt;
    private boolean dragging;
    private boolean closing;   // × 长按关槽已触发（防 MOVE/UP 重复）
    private int winX, winY;

    @Override public boolean onTouchEvent(MotionEvent ev) {
        int w = getWidth(), h = getHeight();
        WindowManager.LayoutParams lp = FloatHost.params("slot" + slot);
        if (lp == null) return false;
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getRawX();
                downY = ev.getRawY();
                winX = lp.x;
                winY = lp.y;
                downAt = System.currentTimeMillis();
                closing = false;
                return true;
            case MotionEvent.ACTION_MOVE:
                float dx = ev.getRawX() - downX, dy = ev.getRawY() - downY;
                if (mapLive) {
                    // 控制条：无拖拽无长按——UP 分流即可
                    return true;
                }
                // × 长按 600ms 关槽（防误触）：贴框后画布巨大，右上角热区短按太容易碰上
                if (!closing && ev.getX() > w - dp(40) && ev.getY() < dp(40)
                        && System.currentTimeMillis() - downAt >= 600) {
                    closing = true;
                    if (listener != null) listener.onSlotClosed(slot);
                    return true;
                }
                // 贴框模式（悬浮应用槽）：固定在画框当中，位置由画布布局驱动，禁拖拽
                if (!frameLocked && !dragging && Math.hypot(dx, dy) > dp(12)
                        && System.currentTimeMillis() - downAt > 120) {
                    dragging = true;
                    // 拖拽解锁：临时允许本窗收 move（穿透档被 NOT_TOUCHABLE 压着时）
                    FloatHost.updateFlags("slot" + slot, lp.flags & ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
                }
                if (dragging) {
                    int[] p = FloatHost.clamp(getContext(),
                            winX + (int) dx, winY + (int) dy, w, h);
                    FloatHost.updatePosition(getContext(), "slot" + slot, p[0], p[1]);
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (closing) {
                    closing = false;
                    return true;
                }
                if (mapLive) {
                    // 控制条分流：右 38% = 关槽；其余 = 换应用（弹选择器）
                    if (ev.getX() > w * 0.62f) {
                        if (listener != null) listener.onSlotClosed(slot);
                    } else {
                        openPicker();
                    }
                    return true;
                }
                if (dragging) {
                    dragging = false;
                    FloatHost.updateFlags("slot" + slot,
                            FloatHost.MODE_TAPPABLE);
                    refreshMapRect();   // 真画面矩形跟随新位置
                    return true;
                }
                // × 区短按：不关也不启动（关槽只认长按 600ms，防误触）
                if (ev.getX() > w - dp(40) && ev.getY() < dp(40)) return true;
                // 长按主体（≥600ms）：换应用选择器（不是进应用也不是拖拽）
                if (frameLocked && System.currentTimeMillis() - downAt >= 600) {
                    openPicker();
                    return true;
                }
                // 单击主体：拉起绑定的 App（无障碍豁免优先）
                AppLaunch.launch(getContext(), pkg);
                return true;
            case MotionEvent.ACTION_CANCEL:
                closing = false;
                if (dragging) {
                    dragging = false;
                    FloatHost.updateFlags("slot" + slot, FloatHost.MODE_TAPPABLE);
                }
                return true;
            default:
                return super.onTouchEvent(ev);
        }
    }

    /** 跳悬浮应用槽设置页并自动弹该槽的换应用选择器（Service context 需 NEW_TASK）。 */
    private void openPicker() {
        try {
            Context c = getContext();
            Intent i = new Intent(c, SettingsSectionActivity.class);
            i.putExtra("pick_slot", slot);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    /* ---------------- 数据回调 ---------------- */

    @Override public void onNavState(AmapNavClient.NavState s) {
        nav = s;
        if (s == null) navInfo = null;
        postInvalidate();
    }

    @Override public void onNavInfo(NavInfoReceiver.NavInfo i) {
        if (nav != null) return;   // 服务线优先（高德车机版直连数据更全）
        navInfo = i;
        postInvalidate();
    }

    @Override public void onNavClear() {
        nav = null;
        navInfo = null;
        postInvalidate();
    }

    @Override public void onLyric(String[] window, String title, String artist) {
        mTitle = title;
        mArtist = artist;
        mLyric = window != null && window.length > 0 ? window[0] : null;
        postInvalidate();
    }

    /** 卡片销毁：摘数据订阅（纪律同 NavCard/Lyrics sink）。 */
    public void recycle() {
        try {
            if (type == TYPE_NAV) {
                AmapNavClient.get(getContext()).removeListener(this);
                NavInfoReceiver.removeSink(this);
            } else if (type == TYPE_MEDIA) {
                Lyrics.removeSink(this);
            }
            AmapMapDirect.removeAckListener(this);
        } catch (Throwable ignored) {
        }
    }

    /** 注入版应用回了 floated ACK：它已把整个界面挂进本槽矩形 —— 槽卡缩成右上角控制条并压顶。 */
    @Override public void onFloatAck(String ackPkg) {
        if (ackPkg != null && ackPkg.equals(pkg) && !mapLive) {
            mapLive = true;
            postInvalidate();
            postDelayed(this::shrinkToBar, 60);
        }
    }

    /** 真界面态窗口形态：缩成画框右上角小控制条 + raise 压到应用窗之上（可摸）。 */
    private void shrinkToBar() {
        Context c = getContext();
        int[] r = PipBoard.SLOT_RECT[slot - 1];
        int bw = barW(c), bh = barH(c);
        int x, y;
        if (r != null && r[2] > 0 && r[3] > 0) {
            x = r[0] + Math.max(0, r[2] - bw - dp(c, 6));
            y = r[1] + dp(c, 6);
        } else {
            android.util.DisplayMetrics dm = c.getResources().getDisplayMetrics();
            x = dm.widthPixels - bw - dp(c, 6);
            y = dp(c, 6);
        }
        FloatHost.updateRect(c, "slot" + slot, x, y, bw, bh);
        FloatHost.raise("slot" + slot);
    }

    /* ---------------- 工具 ---------------- */

    private static String fmtDist(int m) {
        return m >= 1000 ? String.format("%.1f 公里", m / 1000f)
                : (m <= 0 ? "—" : m + " 米");
    }

    private static String null2dash(String s) {
        return s == null || s.isEmpty() ? "—" : s;
    }

    private static String appName(Context c, String pkg) {
        try {
            return c.getPackageManager().getApplicationLabel(
                    c.getPackageManager().getApplicationInfo(pkg, 0)).toString();
        } catch (Throwable t) {
            return pkg;
        }
    }

    private int dp(float v) {
        return dp(getContext(), v);
    }

    private static int dp(Context c, float v) {
        return (int) (c.getResources().getDisplayMetrics().density * v + 0.5f);
    }
}
