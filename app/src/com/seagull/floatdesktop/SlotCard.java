package com.seagull.floatdesktop;

import android.content.Context;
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
        // 前缀匹配：LX 音乐及其 fork/改版（cn.toside.music.mobile/.lite/...）——
        // equals 匹配不到 fork 包名 = 被当普通应用画大卡，大卡盖住应用自己的悬浮
        // 界面（用户实测：洛雪音乐卡片小组件和悬浮全界面一起显示）
        if (pkg.startsWith("cn.toside.music")
                || pkg.startsWith("com.netease.cloudmusic.iot")) return true;
        // 仿照2 适配（/storage/emulated/0/仿照2/ 实测）：
        //  · 星环注入版（七星影仓 com.tianwei.qxyc / 汽水 com.luna.music.car /
        //    影视仓 com.mygithub0.* / 儿歌多多 com.duoduo.child.storyhd /
        //    QQ音乐车机 com.tencent.qqmusiccar / 网易云 com.netease.cloudmusic.iot）
        //    【不进名单】—— 它们收 showmap 把整个界面挂进满框矩形并回 floated
        //    ACK，走「满框卡 → showmap 探测 → ACK 让位」成熟链路，进名单反而断 showmap；
        //  · 百度车机飞屏版 com.baidu.naviauto 无广播协议（dex 实锤），悬浮由
        //    应用自己管 —— 进名单出把手，避免误画导航数据卡。
        return pkg.startsWith("com.baidu.naviauto");
    }

    /** 自悬浮注入版应用（星环协议：海鸥双通道指挥 + ACK 让位）。
     *  走「满框卡 → showmap → ACK 让位」链，与星环注入版同路 —— 不进 isLiveApp。 */
    public static boolean isInjectApp(String pkg) {
        return pkg != null && (pkg.startsWith("com.lladlam.melox.android")
                || pkg.startsWith("com.lxnetease.music")
                || pkg.startsWith("com.md3music.md3music"));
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
    /**
     * 沉浸让位态（用户要求 2）：应用真界面已盖进本槽矩形 —— 槽卡完全让位，
     * 禁止 bump/raise 重挂（重挂 = 应用界面被撕一帧 + 按着的触摸流被吃掉），
     * 卡身透明只留窗口（拖回重挂的靶点），× 也不画 —— 它挡在应用界面上。
     */
    private boolean live;
    /** 贴框模式（悬浮应用槽）：固定在画框当中，禁自由拖拽（用户要求 3）。 */
    private final boolean frameLocked;

    public interface Listener {
        void onSlotClosed(int slot);
        /** 长按槽卡：请求换应用（弹画布选择器）。 */
        void onSlotRebind(int slot);
    }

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
        /* 注入版应用 ACK（星环悬浮补丁）：showmap 探测后应用回了 floated 就真界面让位。
         * 全类型监听（悬浮版名单也监听）：洛雪这类星环注入版回 ACK 后把手才让位，
         * 不监听 = 把手永远画着 + bump 重挂抢到应用界面上头（用户实测：小组件和
         * 悬浮全界面一起显示）。 */
        AmapMapDirect.registerAck(c);
        AmapMapDirect.addAckListener(this);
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
            // 同矩形去重（踩坑 #11）：布局回调重复触发不重发，防应用界面一闪一闪
            if (lastSent != null && lastSent[0] == fx && lastSent[1] == fy
                    && lastSent[2] == fw && lastSent[3] == fh) return;
            boolean wasLive = mapLive || live;
            boolean sizeChanged = lastSent != null
                    && (lastSent[2] != fw || lastSent[3] != fh);
            if (AmapMapDirect.isCarAmap(pkg)) {
                // 高德系：真画面开关（默认开）直接判定 —— 高德不发 ACK。
                // 保持旧渲染契约（描边框 + TAPPABLE，交互不回归）
                LauncherModel m = new LauncherModel(c, false);
                if (m.slotMapDirect) {
                    AmapMapDirect.show(c, pkg, fx, fy, fw, fh);
                    lastSent = new int[]{fx, fy, fw, fh};
                    mapLive = true;
                    FloatMask.attach(c, slot, fx, fy, fw, fh);   // D2 遮罩层
                    postInvalidate();
                }
                return;
            }
            if (wasLive && sizeChanged) {
                // 拉伸重建（用户要求 2 + 踩坑 #11）：注入版 resize 不会自己重排布局，
                // 浮着的状态下硬塞新矩形会把它搞挂（网易云实测直接退出挂载）——
                // close 让应用先收回，再 show 新矩形让它重新挂进来。
                AmapMapDirect.close(c, pkg);
                live = false;
                mapLive = false;
                try {
                    FloatHost.setImmune("slot" + slot, false);
                    FloatHost.updateFlags("slot" + slot, FloatHost.MODE_TAPPABLE);
                } catch (Throwable ignored) {
                }
                postInvalidate();
                final int[] rect = new int[]{fx, fy, fw, fh};
                lastSent = rect;   // 先记账：400ms 重建窗口内再来布局拍，去重直接拦掉
                postDelayed(() -> {
                    try {
                        AmapMapDirect.show(getContext(), pkg,
                                rect[0], rect[1], rect[2], rect[3]);
                        FloatMask.attach(getContext(), slot,
                                rect[0], rect[1], rect[2], rect[3]);   // D2 遮罩层
                        armReassert();
                    } catch (Throwable ignored) {
                    }
                }, 400);
                return;
            }
            // 所有绑定应用统一 showmap 探测：星环注入版响应并把整个界面挂进满框，
            // 回 floated ACK → setLive 让位；未注入应用收不到广播（setPackage 定向），
            // 零副作用 —— isLiveApp 名单只作为「没 ACK 时的把手兜底」，不再拦截探测。
            // LIVEAPP 不在这里提前让位：应用还没浮起来时把手是唯一拉起入口，
            // 让位统一由 floated ACK 驱动（构造里已对全类型开 ACK 监听）。
            AmapMapDirect.show(c, pkg, fx, fy, fw, fh);
            lastSent = new int[]{fx, fy, fw, fh};
            if (wasLive) armReassert();   // 移动/重挂后也排自愈重申
        } catch (Throwable ignored) {
        }
    }

    /** 最近一次 showmap 的矩形（去重 + 尺寸变化判定；detach 时清空）。 */
    private int[] lastSent;
    /** 自愈重申防重入。 */
    private boolean reassertArmed;
    private static final long[] REASSERT_DELAYS = {1600, 4000, 8000};

    /**
     * 悬浮自愈重申（用户要求 2）：应用把悬浮界面搞丢（resize/自身重建）后，
     * 重发 showmap 让它重新挂进来 —— 应用还浮着时同矩形 show 是无害幂等
     * （注入版自己会丢弃同矩形请求），掉了就被捞回来。
     */
    private void armReassert() {
        if (reassertArmed) return;
        reassertArmed = true;
        for (long d : REASSERT_DELAYS) {
            final long delay = d;
            final boolean isLast = d == REASSERT_DELAYS[REASSERT_DELAYS.length - 1];
            postDelayed(() -> {
                try {
                    int[] r = lastSent;
                    if (r != null && (mapLive || live)) {
                        AmapMapDirect.show(getContext(), pkg, r[0], r[1], r[2], r[3]);
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (isLast) reassertArmed = false;
                }
            }, delay);
        }
    }

    private void closeMapIfAny() {
        try {
            if (AmapMapDirect.placeable(pkg)) {
                AmapMapDirect.close(getContext(), pkg);
                FloatMask.detach(getContext(), slot);   // D2 遮罩层同步摘
                mapLive = false;
                live = false;
                lastSent = null;
                reassertArmed = false;
                FloatHost.setImmune("slot" + slot, false);
                postInvalidate();
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 沉浸让位统一入口（星环 floated ACK 驱动）：应用真界面已盖进本槽矩形 ——
     * 卡身完全画空（用户要求 2：小组件不显示），禁 bump/raise 重挂（重挂会把
     * 应用界面撕一帧 + 按着的触摸流被吃掉），主窗转穿透档把触摸还给应用界面。
     * 同时挂一个小把手 pill（可交互）：穿透主窗收不到任何触摸，换应用/拉起
     * 的入口全在把手上（长按 600ms 换应用 / 单击拉起）。
     * 同态直接返回，避免 refreshMapRect 连发时反复切 flags 闪屏。
     */
    private void setLive(boolean on) {
        if (live == on) return;
        live = on;
        try {
            FloatHost.setImmune("slot" + slot, on);
            FloatHost.updateFlags("slot" + slot, on ? FloatHost.MODE_THROUGH
                    : FloatHost.MODE_TAPPABLE);
        } catch (Throwable ignored) {
        }
        if (on) {
            ensureHandle();
            // attach 会清免疫标记，把手的免疫要在挂完之后立（防 bump 重挂闪烁）
            try { FloatHost.setImmune(handleKey(slot), true); } catch (Throwable ignored) {}
        } else {
            dropHandle();
        }
        postInvalidate();
    }

    /* ---------------- 让位态把手 pill（穿透主窗的交互入口） ---------------- */

    private View handleWin;

    private static String handleKey(int slot) { return "slot" + slot + "-handle"; }

    /** 让位态交互把手：贴矩形底部中间的小条，可交互（单击拉起 / 长按换应用）。 */
    private void ensureHandle() {
        if (handleWin != null) return;
        try {
            Context c = getContext();
            android.widget.TextView h = new android.widget.TextView(c);
            h.setText("▶ " + null2dash(label));
            h.setTextColor(0xFFFFFFFF);
            h.setTextSize(12);
            h.setGravity(android.view.Gravity.CENTER);
            h.setBackground(new android.graphics.drawable.GradientDrawable() {{
                setColor(0x66000000);
                setCornerRadius(dp(17));
            }});
            final int hk = slot;
            h.setOnTouchListener((v, ev) -> {
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = ev.getRawX();
                        downY = ev.getRawY();
                        // 把手自己的 bump 也可能摘窗吃手指，同样压住
                        FloatHost.holdBump(handleKey(slot), 4000);
                        rebinding = false;
                        postDelayed(REBIND_CHECK, 600);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (Math.hypot(ev.getRawX() - downX, ev.getRawY() - downY) > dp(12)) {
                            removeCallbacks(REBIND_CHECK);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        removeCallbacks(REBIND_CHECK);
                        if (!rebinding) {
                            if (License.degraded(c)) {
                                android.widget.Toast.makeText(c,
                                        "激活已失效，请到设置页激活", android.widget.Toast.LENGTH_SHORT).show();
                            } else {
                                AppLaunch.launch(c, pkg);   // 单击拉起应用
                            }
                        }
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        removeCallbacks(REBIND_CHECK);
                        return true;
                    default:
                        return true;
                }
            });
            // 把手尺寸/位置：贴矩形底部中间；画布没量出来时退主窗矩形
            int fw, fh;
            int[] r = PipBoard.SLOT_RECT[slot - 1];
            if (r != null && r[2] > 0 && r[3] > 0) {
                fx0 = r[0]; fy0 = r[1]; fw = r[2]; fh = r[3];
            } else {
                WindowManager.LayoutParams lp0 = FloatHost.params("slot" + slot);
                if (lp0 == null) return;
                fx0 = lp0.x; fy0 = lp0.y; fw = lp0.width; fh = lp0.height;
            }
            int hw = handleW(), hh = handleH();
            WindowManager.LayoutParams lp = FloatHost.lp(hw, hh, FloatHost.MODE_TAPPABLE);
            lp.x = Math.max(0, fx0 + (fw - hw) / 2);
            lp.y = Math.max(0, fy0 + fh - hh - dp(8));
            if (FloatHost.attach(c, h, lp, handleKey(slot), null)) {
                handleWin = h;
            }
        } catch (Throwable ignored) {
        }
    }

    private void dropHandle() {
        if (handleWin == null) return;
        FloatHost.detach(handleKey(slot));
        handleWin = null;
    }

    private int handleW() { return dp(132); }
    private int handleH() { return dp(34); }

    /** 把手定位用的矩形原点（ensureHandle 现场取）。 */
    private int fx0, fy0;

    /** 窗口位置变化后（拖完/raise 后）重发 showmap 跟随新矩形。 */
    public void refreshMapRect() {
        // 贴框模式：矩形变化直接 show 新矩形（高德原窗重定位），不必 close 再开
        postDelayed(this::raiseMapIfAny, 60);
        // 让位态把手跟随新矩形（贴底部中间）
        if (live && handleWin != null) {
            postDelayed(() -> {
                try {
                    int[] r = PipBoard.SLOT_RECT[slot - 1];
                    if (r == null || r[2] <= 0) return;
                    int hw = handleW(), hh = handleH();
                    FloatHost.updateRect(getContext(), handleKey(slot),
                            r[0] + Math.max(0, (r[2] - hw) / 2),
                            r[1] + Math.max(0, r[3] - hh - dp(8)),
                            hw, hh);
                } catch (Throwable ignored) {
                }
            }, 80);
        }
    }

    /* ---------------- 渲染 ---------------- */

    @Override protected void onDraw(Canvas cv) {
        int w = getWidth(), h = getHeight();
        float r = dp(14);
        // 沉浸让位态：卡身完全画空（应用真界面已盖进本槽矩形，用户要求 2）。
        // 描边框和 × 都不画 —— 那也是压在应用界面上的「小组件」。
        if (live) {
            return;
        }
        // 高德真画面态：矩形里是高德原生地图（showmap 已指挥高德开窗），
        // 槽卡让位 —— 只画极淡描边标出矩形，不画数据卡（自闭桌面同款纪律）
        if (mapLive) {
            Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(dp(1.5f));
            stroke.setColor(Color.argb(90, 255, 255, 255));
            cv.drawRoundRect(new RectF(dp(1), dp(1), w - dp(1), h - dp(1)), r, r, stroke);
            cv.drawText("×", w - dp(18), dp(20), close);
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
    private boolean rebinding; // 主体长按换应用已触发
    private int winX, winY;

    /** 长按 600ms 判定（按住不动收不到 MOVE，用计时器）：位置没跑 → 换应用。
     *  触发前校验窗口仍在位：bump 重挂有 60ms 摘除期，按住期间窗口被摘 =
     *  这根手指的 DOWN 已丢、后续 MOVE/UP 收不到 —— 计时器成了僵尸，不校验
     *  就会在手指早已离开时凭空弹选择器（且永远弹自死的窗）。 */
    private final Runnable REBIND_CHECK = new Runnable() {
        @Override public void run() {
            if (!dragging && !closing && !rebinding && FloatHost.isAttached("slot" + slot)) {
                rebinding = true;
                if (listener != null) listener.onSlotRebind(slot);
            }
        }
    };

    @Override public boolean onTouchEvent(MotionEvent ev) {
        int w = getWidth();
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
                rebinding = false;
                // 手指在位：bump 重挂全程禁行（重挂摘窗 = 手指的 DOWN 随窗消失）
                FloatHost.holdBump("slot" + slot, 4000);
                // 长按计时器：手指按住不动收不到 MOVE，必须计时判定（600ms 未超 slop → 换应用）
                postDelayed(REBIND_CHECK, 600);
                return true;
            case MotionEvent.ACTION_MOVE:
                float dx = ev.getRawX() - downX, dy = ev.getRawY() - downY;
                if (Math.hypot(dx, dy) > dp(12)) removeCallbacks(REBIND_CHECK);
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
                            winX + (int) dx, winY + (int) dy, w, getHeight());
                    FloatHost.updatePosition(getContext(), "slot" + slot, p[0], p[1]);
                }
                return true;
            case MotionEvent.ACTION_UP:
                removeCallbacks(REBIND_CHECK);
                if (closing) {
                    closing = false;
                    return true;
                }
                if (rebinding) {       // 长按已弹选择器：抬起不触发单击拉起
                    rebinding = false;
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
                // 单击主体：拉起绑定的 App（无障碍豁免优先）
                if (License.degraded(getContext())) {
                    android.widget.Toast.makeText(getContext(),
                            "激活已失效，请到设置页激活", android.widget.Toast.LENGTH_SHORT).show();
                } else {
                    AppLaunch.launch(getContext(), pkg);
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(REBIND_CHECK);
                closing = false;
                rebinding = false;
                if (dragging) {
                    dragging = false;
                    FloatHost.updateFlags("slot" + slot, FloatHost.MODE_TAPPABLE);
                }
                return true;
            default:
                return super.onTouchEvent(ev);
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
            dropHandle();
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

    /** 注入版应用回了 floated ACK：它已把整个界面挂进本槽矩形 —— 卡身完全画空让位。 */
    @Override public void onFloatAck(String ackPkg) {
        if (ackPkg != null && ackPkg.equals(pkg)) {
            setLive(true);
        }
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
