package com.seagull.floatdesktop;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;

import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.HashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 画中画面板（批次 N 重写）—— 左右两块画布，单焦点，卡片化，空态大按钮。
 *
 * 参照 CarPlay Dashboard 的三条纪律移植到 VD 双画中画：
 *   ① 多卡片并排，但只有一个主焦点 —— 触摸只进焦点画布；
 *   ② 扫视优先 —— 空态是「＋ 选择应用」大按钮，不是一行小字；
 *   ③ 常驻 chrome 不被 App 覆盖 —— 卡片是普通 View 层，SurfaceView 在卡内。
 *
 * 单焦点规则（车机安全红线）：
 *   · 非焦点画布的第一下触摸 = 只切焦点，不吃进 App；给刚失焦的画布补 CANCEL
 *     （掐掉残留笔画，多指场景下的鬼拖痕全靠这个）；
 *   · 空画布没有 App 可误触，第一下触摸直接弹选择器（可发现性优先）。
 *
 * 卡片化：批次 CI 起卡片与画布都按 outline 裁圆角（半径 {@link #CARD_CORNER_DP}，
 * 实现收在 {@link Skin#roundCorners}，驻车页预览窗引用同一个数）。
 * SurfaceView 的圆角裁剪仍待真机验证（部分设备对独立显示层失效）—— 正因如此，
 * 需要「完整画面 + 圆角」的驻车页预览改用 TextureView（批次 C13，AI-GUIDE §4.7）。
 * 卡底比画布大出 {@link #CARD_PAD}。
 *
 * 遮罩亮度：非焦点画布盖一层黑，透明度跟环境光三档（SensorManager.TYPE_LIGHT，
 * 公开 API 不要权限）：夜间 0.45 / 常态 0.35 / 白天强光 0.28。
 *
 * 常驻语义（批次 L）：VD 归进程级 MirrorHost，切走只断 Surface 不拆屏。
 */
public final class PipBoard extends LinearLayout {

    /** 宿主：长按画布 / 点空态按钮时由它弹应用选择。 */
    public interface Host {
        void onPickApp(int slot);
    }

    private static final String TAG = "SeagullPipBoard";
    private static final int REQ_CONSENT = 0x5EA4;
    private static final String PREFS = "seagull";

    private static final int SPLIT_W = 16;        // 分隔把手热区宽（自绘细线居中，肉眼几乎不可见）
    private static final float SPLIT_MIN = 0.22f; // 单侧最小占比，防止把手拖到某块画布消失
    private static final int FADE_MS = 150;       // 焦点/遮罩淡入，不做缩放弹跳（防分心）
    // 批次 AD：去框感 —— 描边、卡底、内边距全删，遮罩也压到几乎看不出"另一块被罩住"
    private static final float MASK_LOW = 0.10f;  // 白天强光：遮罩最薄，画面要看得清
    private static final float MASK_MID = 0.16f;  // 常态
    private static final float MASK_HI = 0.24f;   // 夜间：遮罩最厚
    private static final float LUX_NIGHT = 20f;   // 低于它算夜间（带回差）
    private static final float LUX_DAY = 2000f;   // 高于它算白天强光
    /** 批次 AA：底部常驻键条高度。显示时挤压画布盒的底边距，应用窗口随 VD resize。 */
    /** 批次 CI：键条玻璃化后悬浮贴底 —— 左右/底边距露壁纸，与 DockBar 同语言。 */

    /** 键条占用的总高度：条高 + 底边距（画布挤压与 VD 定尺寸都用它，保证一致）。 */
    private int keybarReserve() { return 0; }   // 批次 S：键条移除，VD 全高

    private final Activity act;
    private final Host host;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final LauncherModel model;

    /**
     * 录屏会话：两个槽各持一份独立 MediaProjection（批次 Q 修"第二个画布里是
     * 第一个画布"）。一个 MediaProjection 只能建一块虚拟屏；两块画布共用一个
     * 会话时，第二块 createVirtualDisplay 出来的屏会把第一块画面直接复印过来
     * （用户实测的"递归套娃"）。用同一次授权结果分别取两份会话，各建各的 VD。
     * VD 归进程级 MirrorHost 常驻，退出页面只断 Surface 不收。
     */
    private final MediaProjection[] proj = new MediaProjection[3];
    private MediaProjection projection;   // 兼容旧字段：proj[1] 的别名，勿单独赋值

    private MediaProjection projFor(int which) {
        MediaProjection p = which >= 1 && which <= 2 ? proj[which] : null;
        return p != null ? p : projection;
    }
    private MirrorSlot slotA, slotB;
    private SurfaceView svA, svB;
    private FrameLayout colA, colB;       // 两块画布的容器（单应用模式下隐藏其一）
    private FrameLayout boxA, boxB;       // 画布盒：Surface/提示/空态/遮罩都在里面，键条挤压它的底边距
    private View splitter;                // 中间可拖的分隔把手：拖它 = 改两块画布的占比
    private TextView hintA, hintB;        // 画布中央状态行（启动中…/需要录屏授权…）
    private View emptyA, emptyB;          // 空态大按钮（空画布才有）
    private View maskA, maskB;            // 非焦点遮罩
    /** true = 单应用模式：一块画布铺满内容区，另一块藏起来但**不停用**（导航/播放不中断）。 */
    private boolean singleMode;
    private int singleWhich = 1;
    private boolean draggingSplit;
    private float splitDownRaw, splitDownRatio;
    /* 批次 NB：右侧竖排（上=导航卡 NavCard，下=槽2）+ 竖 splitter */
    private LinearLayout rightCol;
    private FrameLayout navHost;
    private View vSplitter;
    private boolean draggingVSplit;
    private float vSplitDownRaw, vSplitDownRatio;
    private float vPreviewRatio = -1f;
    /**
     * 拖动中的预览占比（&lt;0 = 没在拖）。
     *
     * 这是「拖了会变大变小、松手又弹回 55 开」的根治点：拖动过程**只画一条预览线**，
     * 一次都不动虚拟屏 —— 松手才真正改两块画布的宽度。原来每帧改 weight 会连发
     * resize，应用来不及按新尺寸重绘，看到的画面和触摸坐标就会错位。
     */
    private float previewRatio = -1f;
    /** 点画布 = 进入该应用（由 HomeActivity 注入：铺满内容区 + 同步底栏高亮）。 */
    private EnterListener enterListener;
    private final android.graphics.Paint previewPaint = new android.graphics.Paint(
            android.graphics.Paint.ANTI_ALIAS_FLAG);

    public interface EnterListener { void onEnter(int which); }

    public void setOnEnterSlot(EnterListener l) { this.enterListener = l; }
    /** 批次 AA：键条「桌面」键 = 退回桌面分屏（宿主同步底栏高亮/翻页），没注入就本地 showSplit。 */
    private final boolean[] longFired = {false, false, false};
    /** armed[i] = 本手势（从 DOWN 起）发生在这块画布已是焦点的时候，才允许外注入。 */
    private final boolean[] armed = {false, false, false};
    /** 录屏授权去重标志（两个槽同时需要投影时只弹一次）。 */
    private boolean consentRequesting = false;

    /** 单焦点：只有它能收触摸。初始槽 1。 */
    private int focusSlot = 1;

    /* ---------------- 批次 CG：槽 2「点击才进入」闸门 ---------------- */

    /**
     * 用户原话「把第二个画中画弄成点击下方图标才进入软件」。进程级总闸：
     * 上电（进程新建）后槽 2 只显示占位卡（见 buildGate），**不自动部署应用**；
     * 点占位卡或点导航栏「音乐」（deploySlotPublic(2)）才真正部署进入。
     * 进程级而非页面级：换肤重建页面时若用户已经进过（本进程内），回桌面
     * 仍显示实时预览而不是把播放中的应用重新盖一层占位卡；车机每次上电
     * 进程新建 → 闸门自动回到「未进入」，符合「点火后才点一下」的车机直觉。
     */
    private static boolean s2Entered;

    /** 显式进入（导航栏音乐键 / 占位卡 / 选择器选定 / 桌面指定投屏）解除闸门。 */
    public static void markEntered(int which) {
        if (which == 2) {
            s2Entered = true;
            Log.i(TAG, "槽 2 闸门解除（用户显式进入）");
        }
    }

    private FrameLayout gateB;            // 槽 2 占位卡（绑定但未进入时盖在画布上）
    private ImageView gateIcon;
    private TextView gateName;
    private TextView gateHint;

    /* ---------------- 批次 CF：不可缩放应用的快照预览 ---------------- */

    /**
     * 快照预览（vivo FusionApp「白名单分级」思路的用户态落地）：
     *
     * 应用分两种 ——
     *   · 可安全 resize（resizeableActivity=true 或声明了 SCREEN_SIZE 类
     *     configChanges，高德/百度地图等）：维持原路径，VD 跟画布 resize，
     *     分屏布局永远正确；
     *   · 不可缩放（resizeableActivity=false，网易云 3.1.0）：VD 建屏后尺寸
     *     **终身锁定**为单应用画布尺寸，分屏时输出挂快照读面（ImageReader 拉帧
     *     刷 ImageView）—— 应用侧零感知，Activity 不重建，歌词页/播放状态
     *     「桌面往返」原地保留；单应用时输出切回 SurfaceView，1:1 实显 + 触摸透传。
     *
     * SurfaceView 的「非 1:1 缩放显示」整条链路不再存在 —— 批次 CE 之所以
     * 「全乱了」，正是赌了这条链路的合成行为（非等比压缩 + 设备相关裁切）。
     */
    /**
     * 批次 Y5：frozen 槽的快照预览升级为「VD 输出直挂 TextureView」—— GPU 合成
     * 零拷贝、实时帧率，取代 ImageReader + 600ms 主线程拷贝泵。snapOn[w] 语义
     * 不变（分屏 + frozen 槽 + 已部署时预览走快照面）；Surface 生命周期由
     * SurfaceTextureListener 驱动，缓存在 snapSurf 便于销毁时 release。
     */
    private TextureView snapA, snapB;
    private final Surface[] snapSurf = new Surface[3];
    /** snapOn[w] = 槽 w 正处于快照预览态（分屏 + frozen 槽）。 */
    private final boolean[] snapOn = {false, false, false};
    /** 审计 L13：读多写少的判定缓存，换 ConcurrentHashMap 免去每次过全锁 */
    private static final Map<String, Boolean> RESIZE_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    /** 环境光三档得出的遮罩透明度。 */
    private float maskAlpha = MASK_MID;

    public PipBoard(Activity act, Host host) {
        this(act, host, true);
    }

    /** autoDeploy=false 给自检页用：镜框照建，但不抢在自检前面部署。 */
    public PipBoard(Activity act, Host host, boolean autoDeploy) {
        this(act, host, autoDeploy, new LauncherModel(act));
    }

    public PipBoard(Activity act, Host host, boolean autoDeploy, LauncherModel model) {
        super(act);
        this.act = act;
        this.host = host;
        this.model = model != null ? model : new LauncherModel(act);
        setOrientation(HORIZONTAL);
        // 批次 CI：本体透明，透出 HomeActivity 壁纸（root 壁纸在最底层，
        // 主页/本板不再垫 ground 底色）。MirrorActivity 复用时它自带 ground 兜底。
        setBackgroundColor(0x00000000);
        setPadding(0, 0, 0, 0);   // 批次 AD：画布铺满内容区，不留任何内边距（去框感）

        svA = new SurfaceView(act);
        svB = new SurfaceView(act);
        hintA = new TextView(act);
        hintB = new TextView(act);

        colA = column(1);
        colB = column(2);
        addView(colA, new LinearLayout.LayoutParams(0, -1, Math.max(1, this.model.pipWeightA)));
        splitter = buildSplitter();
        addView(splitter, new LinearLayout.LayoutParams(dp(SPLIT_W), -1));
        // 右侧 40% 竖排：上=导航卡宿主（navHost，批次 NB），中=竖 splitter，下=槽2
        // （colB 原样搬进来，MirrorSlot/SurfaceView/nudge/自愈全不动）
        rightCol = new LinearLayout(act);
        rightCol.setOrientation(LinearLayout.VERTICAL);
        navHost = new FrameLayout(act);
        rightCol.addView(navHost, new LinearLayout.LayoutParams(-1, 0,
                Math.max(1, model.pipWeightNav)));
        vSplitter = buildVSplitter();
        rightCol.addView(vSplitter, new LinearLayout.LayoutParams(-1, dp(SPLIT_W)));
        rightCol.addView(colB, new LinearLayout.LayoutParams(-1, 0,
                Math.max(1, 100 - model.pipWeightNav)));
        addView(rightCol, new LinearLayout.LayoutParams(0, -1, Math.max(1, this.model.pipWeightB)));

        // 进程级常驻槽：上次退出没拆屏，直接拿回来接着用
        slotA = MirrorHost.slot(act, "pip1");
        slotB = MirrorHost.slot(act, "pip2");
        // G1 开机恢复窗口：本次开机后 90s 内首次建板，slot2 视为已显式进入
        // （批次 CG 的手动门槛只管日常手动打开；开机把上次画布布回来是本批次的验收）。
        // 用 elapsedRealtime 判定（官方语义=本次开机起算），规避 BOOT 广播与
        // home 启动的时序竞态；开关 autoRestore=false 时保持 CG 原语义。
        if (model.autoRestore
                && android.os.SystemClock.elapsedRealtime() < 90_000L
                && !pkgOf(2).isEmpty()) {
            s2Entered = true;
        }
        updateHints();
        applyFocusVisuals(false);
        applyNavPresence(false);   // 批次 X：冷启/换肤重建按 navEnabled 收右列（不触发重挂，见方法注释）
        // 悬浮桌面改造（用户要求 1/2）：悬浮窗贴框 —— 槽位画布布局一变（拖分隔把手/
        // 切单应用/翻页）就把屏幕矩形推给悬浮槽（尺寸=画布、位置=画布、真画面跟随）
        if (floatMode()) {
            colA.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or2, ob) -> syncSlotRect(1));
            colB.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or2, ob) -> syncSlotRect(2));
            colA.post(() -> syncSlotRect(1));
            colB.post(() -> syncSlotRect(2));
        }
        // 批次 XN5：冷启首部署延 250ms —— 构造期首帧宽 2244 是布局未稳定的
        // 错误尺寸（真机 logcat 实证），在它上面建屏 = 应用按错尺寸渲染后再被
        // resize 一次 = 多黑一次。等布局落定 + surfaceChanged 去抖（120ms）
        // 一起把首部署压到稳定帧上；screen 期间 surfaceCreated 也会兜底挂载。
        if (autoDeploy) ui.postDelayed(this::deployIfBound, 250);
    }

    /* ------------------------- 生命周期（宿主转发） ------------------------- */

    public void onResume() {
        updateHints();
        applyFocusVisuals(false);
        ui.postDelayed(this::redeployIfPossible, 300);
        ui.postDelayed(this::selfHeal, 600);
        // 批次 CF：部署落地后对齐快照态（直接进桌面分屏时 frozen 槽要转快照预览）
        ui.postDelayed(this::applySnapshotMode, 900);
        startRepin();   // 批次 AF：跳主屏后自动搬回（监听在线 8s 兜底拍，离线 2.5s）
        startWatch();   // 批次 AK：root 事件订阅，BUMP 触发自愈（毫秒级，替代靠拍等）
    }

    /**
     * 宿主重建 UI（换肤 / 换壁纸等）时调：只摘待跑的 redeploy/selfHeal 回调。
     * Surface 不在这里处理——SurfaceView 随旧树 detach 时 surfaceDestroyed
     * 会自然走到 slot.detachSurface（见建卡处的 Callback）。
     */
    public void cancelPending() { ui.removeCallbacksAndMessages(null); }

    /**
     * 宿主换肤重建（本实例整体废弃）时调：在 cancelPending 基础上把 root 事件
     * 订阅也退掉——静态订阅还挂着的话，新板 startWatch 见 subscribed()=true
     * 就只置 watching 不重订，BUMP 事件全进旧板（新板自愈失效+旧树被持死）。
     */
    public void detachWatch() {
        live = false;         // 批次 C7 复盘：见 live 字段注释
        ui.removeCallbacksAndMessages(null);
        watching = false;
        new Thread(PrivClient::unsubscribe, "pip-unwatch").start();
    }

    /**
     * 这块板还是不是当前在用的那一块。换肤重建（detachWatch）和销毁（onDestroy）
     * 都会把它按下去。废板绝不再许动 MirrorSlot 的输出归属：驻车页的还面发生在
     * setContentView **之后**（旧树 detach 才走到），那一下会给废板排上一条
     * applySnapshotMode；等它 400ms 后跑起来时，新板早已把活面挂好，废板却按自己
     * 那些已经销毁的画布把输出改回去 —— 主页画布从此黑掉，而且废板再没有
     * surfaceCreated 来纠正（AI-GUIDE 4.4 的同族事故，只是这次不是 release 屏而是抢面）。
     */
    private volatile boolean live = true;

    /** 退出只断 Surface —— 屏与应用留给 MirrorHost 常驻；没有活跃屏才收 token。 */
    public void onDestroy() {
        live = false;         // 批次 C7 复盘：同上，废板不再动共享槽
        // postDelayed(redeployIfPossible/selfHeal) 必须摘：300ms 内
        // finish 时它们仍会对已销毁 Activity 的 SurfaceView 起后台线程
        ui.removeCallbacksAndMessages(null);
        snapOn[1] = false;
        snapOn[2] = false;
        borrowed = 0;     // 批次 C7：本板都要没了，借出记账一并清零（新板会重新借）
        if (slotA != null) slotA.detachSurface();
        if (slotB != null) slotB.detachSurface();
        watching = false;
        // 订阅连接挂着后台线程，页面销毁就退订（onResume 会重订）；fork su 不能在主线程
        new Thread(PrivClient::unsubscribe, "pip-unwatch").start();
        // 批次 XN8 修 P1-2：投影会话无条件停——activeCount>0 只说明还有槽活着
        // （本地 VD 也 register），不代表投影还被引用；留着 = 系统录屏指示灯 +
        // 前台服务通知跨页面常驻。MediaProjection 按引用计数本就该页面走即停，
        // 下次需要时 onActivityResult 重新授权。
        stopProjections();
        PipProjectionService.stop(act);
    }

    private void stopProjections() {
        for (int i = 1; i <= 2; i++) {
            if (proj[i] != null) {
                try { proj[i].stop(); } catch (Throwable ignore) {}
                proj[i] = null;
            }
        }
        projection = null;
    }

    /** 录屏授权结果。返回 true 表示本面板消费了这次回调。 */
    public boolean onActivityResult(int req, int res, Intent data) {
        if (req != REQ_CONSENT) return false;
        if (res != Activity.RESULT_OK || data == null) {
            Log.w(TAG, "录屏授权被拒 → 投影兜底路径不可用");
            return true;
        }
        final int code = res;
        final Intent d = data;
        PipProjectionService.start(act);
        pollToken(code, d, 0);
        return true;
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        SensorManager sm = (SensorManager) act.getSystemService(Context.SENSOR_SERVICE);
        if (sm == null) return;
        Sensor light = sm.getDefaultSensor(Sensor.TYPE_LIGHT);
        if (light == null) return;   // 车机没环境光：遮罩固定在常态档
        try { sm.registerListener(lightListener, light, SensorManager.SENSOR_DELAY_NORMAL); }
        catch (Throwable t) { Log.w(TAG, "环境光注册失败: " + t); }
        // 批次 Y6：采样节流挂全局 1s 心跳（与歌词/Dock 横幅共用一拍，不再自挂定时器）
        Heartbeat.add(luxTick);
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        Heartbeat.remove(luxTick);
        SensorManager sm = (SensorManager) act.getSystemService(Context.SENSOR_SERVICE);
        if (sm != null) { try { sm.unregisterListener(lightListener); } catch (Throwable ignore) {} }
    }

    /** 环境光 → 遮罩透明度。传感器事件原生到达，本拍只做 1s 节流 + 低通 +
     *  三档带回差，别每帧动 alpha。 */
    private final Heartbeat.Tick luxTick = new Heartbeat.Tick() {
        @Override public void onTick(long uptimeMs) {
            SensorEventListener l = lightListener;
            if (l instanceof LightPump) ((LightPump) l).pumpIfDirty();
        }
    };

    /**
     * 环境光采样泵（批次 Y6 重构）：onSensorChanged 只记"脏位"（取最新一帧），
     * 实际的低通/三档判定/遮罩刷新挪到心跳拍的 pumpIfDirty —— 传感器回调线程
     * 零 View 操作，主线程每秒至多一次 alpha 计算。
     */
    private final class LightPump implements SensorEventListener {
        private volatile boolean dirty;
        private volatile float lastLux = -1f;
        private float avg = -1f;

        @Override public void onSensorChanged(SensorEvent e) {
            if (e == null || e.values == null || e.values.length == 0) return;
            lastLux = e.values[0];
            dirty = true;
        }

        @Override public void onAccuracyChanged(Sensor s, int a) {}

        /** 心跳拍上调用（主线程）：有新采样才算一拍。 */
        void pumpIfDirty() {
            if (!dirty) return;
            dirty = false;
            float lux = lastLux;
            avg = (avg < 0f) ? lux : avg * 0.8f + lux * 0.2f;
            float target;
            if (avg < LUX_NIGHT) target = MASK_HI;
            else if (avg > LUX_DAY) target = MASK_LOW;
            else target = MASK_MID;
            if (Math.abs(target - maskAlpha) > 0.01f) {
                maskAlpha = target;
                applyMaskAlpha();
            }
        }
    }

    private final LightPump lightPump = new LightPump();
    private final SensorEventListener lightListener = lightPump;

    /* ------------------------- 两张卡片（左右分割） ------------------------- */

    /**
     * 一块画布 = 一个容器：批次 AD 删掉了卡底/描边/内边距，批次 CI 起整卡
     * 圆角悬浮 —— 卡片与 SurfaceView 都按 OUTLINE 裁圆角（画布四角透壁纸），
     * HomeActivity 一侧再给 PipBoard 让 10dp 边距。
     * 画布上方依次叠：状态行 / 空态大按钮 / 非焦点遮罩。
     * 触摸统一走容器 OnTouchListener（覆盖层都不是点击目标）。
     */
    private FrameLayout column(int which) {
        FrameLayout card = new FrameLayout(act);
        card.setBackground(null);
        card.setClipChildren(false);
        roundify(card);   // 批次 CI：快照/遮罩/占位卡/空态都跟着裁圆角

        // 批次 AA：画布盒 —— Surface/提示/空态/遮罩全收进来；键条显示时挤压盒底边距，
        // 应用窗口跟着 VD resize（attachTo/syncSize 按盒实际尺寸走），不用改任何坐标换算。
        FrameLayout box = new FrameLayout(act);
        if (which == 1) boxA = box; else boxB = box;
        box.setClipChildren(false);

        SurfaceView view = which == 1 ? svA : svB;
        roundify(view);   // 批次 CI：打洞区域按圆角裁（API 23+ SurfaceView 支持 outline 裁剪）
        box.addView(view, new FrameLayout.LayoutParams(-1, -1));

        // 批次 Y5：快照预览层（盖在 SurfaceView 上，仅 frozen 槽的分屏态亮出）
        // —— TextureView 直渲 VD 输出（GPU 合成零拷贝），SurfaceTextureListener
        // 驱动输出面的建立与回收
        TextureView snap = new TextureView(act);
        snap.setVisibility(View.GONE);
        box.addView(snap, 1, new FrameLayout.LayoutParams(-1, -1));
        if (which == 1) snapA = snap; else snapB = snap;
        snap.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(SurfaceTexture st,
                                                            int width, int height) {
                MirrorSlot s = slotOf(which);
                if (s == null) return;
                attachSnapOutput(which, s);
                if (snapOn[which]) {
                    if (s.setSnapshotMode(true)) {
                        fitSnapTransform(which == 1 ? snapA : snapB, s.vdW(), s.vdH());
                    }
                }
            }

            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st,
                                                              int width, int height) {
                MirrorSlot s = slotOf(which);
                if (s != null) fitSnapTransform(which == 1 ? snapA : snapB, s.vdW(), s.vdH());
            }

            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                MirrorSlot s = slotOf(which);
                detachSnapOutput(which, s);
                return true;
            }

            @Override public void onSurfaceTextureUpdated(SurfaceTexture st) { }
        });

        TextView hint = which == 1 ? hintA : hintB;
        hint.setText("长按选择应用");
        hint.setTextColor(Skin.c(R.color.text_dim));
        hint.setTextSize(13);
        hint.setGravity(Gravity.CENTER);
        hint.setBackgroundColor(0x80000000);
        hint.setVisibility(View.GONE);
        box.addView(hint, new FrameLayout.LayoutParams(-1, -1));

        View empty = which == 1 ? (emptyA = emptyButton()) : (emptyB = emptyButton());
        FrameLayout.LayoutParams ep = new FrameLayout.LayoutParams(-2, -2);
        ep.gravity = Gravity.CENTER;
        box.addView(empty, ep);
        // 空态大按钮自己收点击（它是可点击的 child，触摸不经卡容器）。
        // 【坑】卡内 SurfaceView 绝不能 setClickable(true)：一旦可点击，它会吞掉
        // 整块画布的触摸（批次 N 因此两块画布都弹不出选择器），卡容器的长按/转发
        // 全死。SurfaceView 保持不可点击，触摸统一走卡容器 OnTouchListener。

        View mask = new View(act);
        mask.setBackgroundColor(Color.BLACK);
        mask.setAlpha(0f);
        mask.setVisibility(View.GONE);
        if (which == 1) maskA = mask; else maskB = mask;
        box.addView(mask, new FrameLayout.LayoutParams(-1, -1));

        // 批次 CG：槽 2 占位卡盖在最上层 —— 绑定但未进入时遮住空画布
        if (which == 2) {
            gateB = buildGate();
            gateB.setVisibility(View.GONE);
            box.addView(gateB, new FrameLayout.LayoutParams(-1, -1));
        }

        card.addView(box, new FrameLayout.LayoutParams(-1, -1));
        // 批次 S：键条移除（用户反馈：固定桌面底栏为统一底栏），键条不再挂载；
        // barA/barB 恒 null，applyKeybar 判空短路。VD 恢复全高（keybarReserve=0）。
        // 批次 AD：删掉焦点描边。两块画布之间那条亮线正是用户说的"框框 / 边框感"。

        // 单一触摸入口：焦点拦截 / 空态选择 / 手势转发全在这判
        final int w = which;
        empty.setOnClickListener(v -> openPick(w));   // 空态按钮是卡内可点击 child，自己收点击
        final GestureDetector gd = new GestureDetector(act,
                new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public void onLongPress(MotionEvent e) {
                longFired[w] = true;
                MirrorSlot s = slotOf(w);
                if (s != null && s.ready()) cancelStroke(s);   // 掐掉残留笔画再弹选择器
                openPick(w);
            }
        });
        card.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            MirrorSlot s = slotOf(w);
            if (singleMode) {
                // 单应用模式：整块画布就是应用界面本身，触摸全量转发（多指/长按都成立）。
                // 坐标按画布实际尺寸逐轴换算（批次 AE）——铺满/缩半都不跑偏。
                if (a == MotionEvent.ACTION_DOWN) {
                    if (w != focusSlot) switchFocus(w);
                    syncCanvasSize(s, view);
                }
                if (s != null && s.ready()) s.onTouch(e, view.getWidth(), view.getHeight());
                if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    armed[w] = false;
                    // 应用内跳页可能把任务拉回默认屏（singleTask 拉回，参考 xphook
                    // 用 startActivity 注入堵的就是这个）——抬手后补两次自愈
                    if (a == MotionEvent.ACTION_UP) healSlotSoon(w);
                }
                return true;
            }
            // 分屏模式：画布只当预览 —— 点一下 = 进入该应用（铺满内容区、底栏跟随），
            // 手势不再往应用里注。两层好处：小画布上不会误操作应用；也彻底避开
            // 「半个画布 + 虚拟屏 resize」期间的坐标错位。
            if (a == MotionEvent.ACTION_DOWN) {
                longFired[w] = false;
                if (w != focusSlot) switchFocus(w);
                syncCanvasSize(s, view);
                gd.onTouchEvent(e);
                return true;
            }
            gd.onTouchEvent(e);
            if (a == MotionEvent.ACTION_UP && !longFired[w]) {
                if (pkgOf(w).isEmpty()) openPick(w);
                // 批次 C9：这块画布设成「点一下不放大」——分屏态本来就不往应用注手势
                // （批次 AD 的防误操作设计），所以关着就是纯预览，什么都不做
                else if (!enterFull(w)) { /* 有意什么都不做 */ }
                // 批次 CG：占位态点画布 = 进入（与点占位卡/导航栏音乐键同路）
                else if (w == 2 && !s2Entered) enterSlot(w);
                else if (s == null || !s.ready()) openPick(w);
                else enterSlot(w);
            }
            if (a == MotionEvent.ACTION_CANCEL) longFired[w] = false;
            return true;
        });

        view.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder h) {}
            @Override public void surfaceChanged(SurfaceHolder h, int f, int wd, int ht) {
                MirrorSlot s = slotOf(w);
                if (s == null || wd <= 0 || ht <= 0) return;
                cvW[w] = wd;
                cvH[w] = ht;
                // 批次 CF：快照态不响应 —— 分屏预览时输出必须留在快照读面上，
                // 把 SurfaceView 的面挂回去预览就黑了（applySnapshotMode 统一管切换）
                if (snapOn[w]) return;
                // 批次 C7：面被驻车页借走期间，本板画布尺寸再怎么变都不许把输出抢回来
                if (borrowed == w) return;
                // 批次 XN5：120ms 去抖 —— 冷启/翻页/换肤时布局逐轮稳定，
                // surfaceChanged 连环轰炸，每发都是一次 vd.resize（应用整屏重渲染
                // = 一次黑闪）。只让风暴的最后一发生效；真用户操作（拖 splitter）
                // 延迟 120ms 无感。同尺寸重复帧由 attachSurface 的幂等短路兜底。
                if (attachPending[w] != null) ui.removeCallbacks(attachPending[w]);
                final SurfaceHolder fh = h;
                final int fw = wd, fht = ht, fslot = w;
                attachPending[w] = () -> {
                    attachPending[fslot] = null;
                    MirrorSlot s2 = slotOf(fslot);
                    if (s2 == null || borrowed == fslot || snapOn[fslot]) return;
                    attachTo(s2, fh.getSurface(), fw, fht);
                };
                ui.postDelayed(attachPending[w], 120);
            }
            @Override public void surfaceDestroyed(SurfaceHolder h) {
                MirrorSlot s = slotOf(w);
                // 批次 C7：借出期间本板这块面销毁绝不能 detach —— 那会把驻车页正在
                // 显示的输出一起断掉（同一个槽只有一块输出面，谁挂上算谁的）
                if (s != null && borrowed != w) s.detachSurface();
                updateHints();
            }
        });
        // 注意：这里绝不能 view.setClickable(true) —— 见上面 openPick 处的说明。
        return card;
    }

    private MirrorSlot slotOf(int which) { return which == 1 ? slotA : slotB; }

    /**
     * 手势开始前把虚拟屏尺寸对齐到画布实际像素。
     *
     * 「点了选项却错位」的根因就在这：画布被拉伸/改宽之后，若虚拟屏没有跟着 resize
     * 到同一尺寸，应用仍按旧尺寸出画面、被合成器缩放到画布上，而触摸按新尺寸原样注入
     * —— 越往右下偏得越多。这里在每根手势的 DOWN 上校一次，尺寸漂了就 resize 一次。
     */
    private void syncCanvasSize(MirrorSlot s, SurfaceView sv) {
        if (s == null || sv == null) return;
        int wd = sv.getWidth();
        int ht = sv.getHeight();
        if (wd <= 0 || ht <= 0) return;
        int w = (s == slotA) ? 1 : 2;
        cvW[w] = wd;
        cvH[w] = ht;
        // 批次 CC：DOWN 校准只对齐像素尺寸，密度不动（对齐车联助手 —— 密度恒定，
        // 点击期间不触发应用 density 重配/重排；密度只在建屏/挂面时由 dpiFit 定）。
        s.syncSize(wd, ht);
    }

    /**
     * 这块画布「点一下是否进全屏」（批次 C9：槽 1 / 槽 2 各一个独立开关）。
     * 关着 = 点画布什么都不做。分屏态本来就不往应用注手势（批次 AD），所以这不是
     * 「改成小窗里操作」，就是纯预览 —— 用户要的是别一碰就放大。
     * 两处不受这个开关管：空槽点一下仍弹选择器（那是挂载应用的入口，不是进入应用）；
     * 槽 2 那张「点一下进入」的占位卡仍进入（它是明确按钮，谈不上误触）。
     */
    private boolean enterFull(int which) {
        if (model == null) return true;
        return which == 1 ? model.pipEnterFull1 : model.pipEnterFull2;
    }

    /** 悬浮桌面改造：悬浮应用槽模式？（槽位应用由 SlotCard 悬浮承载，画布不虚拟屏部署） */
    private boolean floatMode() {
        try { return model != null && model.floatSlotsEnabled; }
        catch (Throwable t) { return false; }
    }

    /** 悬浮桌面改造：槽位画布的最近屏幕矩形 {x,y,w,h}（悬浮窗贴框用；布局回调驱动）。
     *  静态跨实例 —— 换肤重建后新板首帧就能给出上一板的有效矩形。 */
    public static final int[][] SLOT_RECT = new int[2][4];

    /** 悬浮桌面改造：把槽位画布的屏幕矩形推给悬浮槽（贴框 + 尺寸同步 + 真画面跟随）。 */
    private void syncSlotRect(int which) {
        View v = which == 1 ? colA : colB;
        if (v == null || v.getWidth() <= 0 || v.getHeight() <= 0) return;
        try {
            int[] loc = new int[2];
            v.getLocationOnScreen(loc);
            int[] rect = SLOT_RECT[which - 1];
            boolean changed = rect[0] != loc[0] || rect[1] != loc[1]
                    || rect[2] != v.getWidth() || rect[3] != v.getHeight();
            rect[0] = loc[0];
            rect[1] = loc[1];
            rect[2] = v.getWidth();
            rect[3] = v.getHeight();
            if (changed) FloatSlotsService.syncSlotRect(getContext(), which);
        } catch (Throwable ignored) {
        }
    }

    /** 悬浮桌面改造：外部强制同步（翻回主页时调）——立即一拍 + 布局稳定后再一拍
     *  （翻页动画中画布尺寸可能未定，guard 会拦掉第一拍，350ms 后那拍兜底）。 */
    public void syncNow() {
        syncSlotRect(1);
        syncSlotRect(2);
        ui.postDelayed(() -> {
            syncSlotRect(1);
            syncSlotRect(2);
        }, 350);
    }

    /** 静态场景（showPicker）用的读档版：model 实例拿不到时直接读配置档。 */
    private static boolean floatModeStatic(Context c) {
        try { return new LauncherModel(c, false).floatSlotsEnabled; }
        catch (Throwable t) { return false; }
    }

    /** 悬浮桌面改造：选定应用 → 写悬浮槽绑定 + 重载悬浮槽服务（画布绑定由 savePkg 同步）。
     *  pkg=null = 解绑（「清空该槽」同步清悬浮槽）。 */
    private static void bindFloatSlotStatic(Context c, int which, String pkg) {
        try {
            LauncherModel m = new LauncherModel(c, false);
            if (which == 1) m.slotPkg1 = pkg; else m.slotPkg2 = pkg;
            m.save();
            FloatSlotsService.reload(c);
        } catch (Throwable ignored) {
        }
    }

    /** 点画布进入应用：交给 HomeActivity（切单应用 + 同步底栏高亮），没注入就本地降级。
     *  悬浮桌面改造：悬浮槽模式下没有虚拟屏可进 —— 点画布 = 全屏启动该应用。 */
    private void enterSlot(int which) {
        if (floatMode() && !pkgOf(which).isEmpty()) {
            AppLaunch.launch(act, pkgOf(which));
            return;
        }
        if (enterListener != null) { enterListener.onEnter(which); return; }
        showSingle(which);
    }

    /* ------------------------- 画布占比：可拖的分隔把手 ------------------------- */

    /**
     * 分隔把手（批次 AD 新增）：两块画布中间那 16dp 热区，居中自绘一条几乎看不见的
     * 细线 + 三颗握持点，拖动它就改两块画布的宽度占比（例如让地图占得更宽）。
     *
     * 拖动时只改 layout weight（画布实时跟着变），**松手才落盘**：
     *   · 拖动过程不写 SharedPreferences，避免每帧 IO；
     *   · 落盘后下次进桌面沿用这个占比。
     * 只改布局尺寸、不禁用/重启任何应用 —— 地图导航、音乐播放都不会中断。
     */
    private View buildSplitter() {
        final View h = new View(act) {
            private final android.graphics.Paint p = new android.graphics.Paint(
                    android.graphics.Paint.ANTI_ALIAS_FLAG);

            @Override protected void onDraw(android.graphics.Canvas c) {
                if (singleMode || draggingSplit) return;
                float cx = getWidth() / 2f;
                float cy = getHeight() / 2f;
                p.setStyle(android.graphics.Paint.Style.FILL);
                p.setColor(0x1FFFFFFF);                 // 握持区底色，让人找得到这条把手
                c.drawRoundRect(cx - dp(9), cy - dp(36), cx + dp(9), cy + dp(36),
                        dp(9), dp(9), p);
                p.setStyle(android.graphics.Paint.Style.STROKE);
                p.setStrokeCap(android.graphics.Paint.Cap.ROUND);
                p.setStrokeWidth(Math.max(2f, dp(2)));
                p.setColor(0x66FFFFFF);
                c.drawLine(cx, cy - dp(22), cx, cy + dp(22), p);
            }
        };
        h.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (singleMode) return false;
                    draggingSplit = true;
                    splitDownRaw = e.getRawX();
                    splitDownRatio = currentRatio();
                    v.getParent().requestDisallowInterceptTouchEvent(true);
                    PipBoard.this.invalidate();
                    h.invalidate();
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    if (!draggingSplit) return true;
                    int w = PipBoard.this.getWidth();
                    if (w <= 0) return true;
                    // 只更新预览线位置，绝不改 layout：一次 resize 都不发
                    previewRatio = clampRatio(splitDownRatio + (e.getRawX() - splitDownRaw) / w);
                    PipBoard.this.invalidate();
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    if (!draggingSplit) return true;
                    draggingSplit = false;
                    v.getParent().requestDisallowInterceptTouchEvent(false);
                    float r = previewRatio > 0f ? previewRatio : currentRatio();
                    previewRatio = -1f;
                    applySplitRatio(r, true);   // 松手才真正改宽度：整个拖动过程只 resize 一次
                    PipBoard.this.invalidate();
                    h.invalidate();
                    return true;
                }
                default:
                    return true;
            }
        });
        return h;
    }

    /** 拖动预览线：画在画布之上、底栏之下，松手前不碰任何虚拟屏。 */
    @Override protected void dispatchDraw(android.graphics.Canvas c) {
        super.dispatchDraw(c);
        if (previewRatio <= 0f) return;
        float x = getWidth() * previewRatio;
        previewPaint.setColor(0xFF0F77FF);              // 品牌蓝：拖动时唯一的高亮
        previewPaint.setStrokeWidth(Math.max(2f, dp(2)));
        previewPaint.setStyle(android.graphics.Paint.Style.STROKE);
        previewPaint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
        c.drawLine(x, dp(8), x, getHeight() - dp(8), previewPaint);
        // 批次 NB：竖 preview（右侧上/下分界）—— 只画右半区
        if (vPreviewRatio > 0f) {
            float left = getWidth() * currentRatio();
            float y = getHeight() * vPreviewRatio;
            c.drawLine(left + dp(SPLIT_W), y, getWidth() - dp(4), y, previewPaint);
        }
    }

    private static float clampRatio(float r) {
        if (r < SPLIT_MIN) return SPLIT_MIN;
        if (r > 1f - SPLIT_MIN) return 1f - SPLIT_MIN;
        return r;
    }

    /** 当前左画布占比（0~1）。 */
    private float currentRatio() {
        float a = Math.max(1, model.pipWeightA);
        float b = Math.max(1, model.pipWeightB);
        return a / (a + b);
    }

    /** 设占比并立即改两块画布的 weight；persist=true 时落盘（松手那一下）。 */
    private void applySplitRatio(float ratio, boolean persist) {
        if (colA == null || rightCol == null) return;
        ratio = clampRatio(ratio);
        int a = Math.max(1, Math.round(ratio * 100f));
        int b = Math.max(1, 100 - a);
        LinearLayout.LayoutParams la = (LinearLayout.LayoutParams) colA.getLayoutParams();
        LinearLayout.LayoutParams lb = (LinearLayout.LayoutParams) rightCol.getLayoutParams();
        la.weight = a;
        lb.weight = b;
        colA.setLayoutParams(la);
        rightCol.setLayoutParams(lb);
        if (persist) {
            model.pipWeightA = a;
            model.pipWeightB = b;
            saveAsync("画布占比已落盘 A:B = " + a + ":" + b);
        }
    }

    /** 竖 splitter（批次 NB）：右侧 40% 的上(导航卡)/下(槽2)分界，拖拽改 navHost 高度。
     *  与横 splitter 同套纪律：拖动只画预览线，松手才改 layout（一次 resize）。 */
    private View buildVSplitter() {
        final View h = new View(act) {
            private final android.graphics.Paint p = new android.graphics.Paint(
                    android.graphics.Paint.ANTI_ALIAS_FLAG);

            @Override protected void onDraw(android.graphics.Canvas c) {
                if (draggingVSplit) return;
                float cy = getHeight() / 2f;
                float cx = getWidth() / 2f;
                p.setStyle(android.graphics.Paint.Style.FILL);
                p.setColor(0x1FFFFFFF);
                c.drawRoundRect(cx - dp(36), cy - dp(9), cx + dp(36), cy + dp(9),
                        dp(9), dp(9), p);
                p.setStyle(android.graphics.Paint.Style.STROKE);
                p.setStrokeCap(android.graphics.Paint.Cap.ROUND);
                p.setStrokeWidth(Math.max(2f, dp(2)));
                p.setColor(0x66FFFFFF);
                c.drawLine(cx - dp(22), cy, cx + dp(22), cy, p);
            }
        };
        h.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    draggingVSplit = true;
                    vSplitDownRaw = e.getRawY();
                    vSplitDownRatio = currentVRatio();
                    v.getParent().requestDisallowInterceptTouchEvent(true);
                    h.invalidate();
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    if (!draggingVSplit) return true;
                    int hh = PipBoard.this.getHeight();
                    if (hh <= 0) return true;
                    float dy = e.getRawY() - vSplitDownRaw;
                    float r = vSplitDownRatio + dy / hh;
                    // NB14：像素最小（colB 保 240px）替代比例 0.15-0.85——
                    // 用户实测「只能变小不能变大」：85% 上限 + 15% 最小双卡，
                    // 画中画2 稍一拖就顶住。现在保底 240px，其余全给导航卡片。
                    float minNav = Math.min(0.9f, 240f / hh);
                    float maxNav = 1f - Math.min(0.9f, 240f / hh);
                    vPreviewRatio = Math.max(minNav, Math.min(maxNav, r));
                    PipBoard.this.invalidate();
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    if (!draggingVSplit) return true;
                    draggingVSplit = false;
                    v.getParent().requestDisallowInterceptTouchEvent(false);
                    float r = vPreviewRatio > 0f ? vPreviewRatio : currentVRatio();
                    vPreviewRatio = -1f;
                    applyVSplitRatio(r, true);
                    PipBoard.this.invalidate();
                    h.invalidate();
                    return true;
                }
                default:
                    return true;
            }
        });
        return h;
    }

    /** 当前右侧上(导航卡)占比（0~1）。 */
    private float currentVRatio() {
        float n = Math.max(1, model.pipWeightNav);
        float c = Math.max(1, 100 - model.pipWeightNav);
        return n / (n + c);
    }

    /** 设右侧上/下占比并改 navHost/colB 的 weight；persist 时落盘。 */
    private void applyVSplitRatio(float ratio, boolean persist) {
        if (navHost == null || colB == null) return;
        // NB14：与拖动预览同套像素最小（240px）——松手落盘也按它
        int hh = PipBoard.this.getHeight();
        int lo = 15, hi = 85;
        if (hh > 0) {
            lo = Math.max(15, Math.min(90, Math.round(240f / hh * 100f)));
            hi = Math.min(90, Math.max(15, 100 - lo));
        }
        int n = Math.max(lo, Math.min(hi, Math.round(ratio * 100f)));
        int c = Math.max(1, 100 - n);
        LinearLayout.LayoutParams ln = (LinearLayout.LayoutParams) navHost.getLayoutParams();
        LinearLayout.LayoutParams lc = (LinearLayout.LayoutParams) colB.getLayoutParams();
        ln.weight = n;
        lc.weight = c;
        navHost.setLayoutParams(ln);
        colB.setLayoutParams(lc);
        if (persist) {
            model.pipWeightNav = n;
            saveAsync("右侧上(导航卡)/下(槽2)占比已落盘 = " + n + ":" + c);
        }
    }

    /**
     * 批次 X：布局权重的落盘走单线程后台 —— LauncherModel.save 是全量 JSON
     * 序列化（大存档数十 ms），拖拽松手那一下在主线程跑它就是一次可感知的
     * 掉帧。串行队列保证连续松手不乱序；权重字段已先行更新，读路径不受影响。
     */
    private static final java.util.concurrent.ExecutorService SAVE_EXEC =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "pip-save");
                t.setDaemon(true);
                return t;
            });

    private void saveAsync(String doneLog) {
        final LauncherModel m = model;
        SAVE_EXEC.execute(() -> {
            try {
                m.save();
                Log.i(TAG, doneLog);
            } catch (Throwable t) {
                Log.w(TAG, "布局落盘失败", t);
            }
        });
    }

    /** 右上区挂卡片宿主（批次 D2 起挂的是 PipCardDeck，不只导航卡）。
     *  批次 V1-③：deck 高度改 MATCH——原先 WRAP 时卡片只按内容排版，
     *  拖竖 splitter 改 navHost 高度对卡片毫无影响（用户「固定死了」根因）；
     *  现在 navHost（画中画2 上区）变高变矮，卡片区实时跟随。 */
    public void attachNavCard(android.view.View nav) {
        if (navHost == null || nav == null) return;
        if (nav.getParent() == navHost) return;
        android.view.ViewGroup p = (android.view.ViewGroup) nav.getParent();
        if (p != null) p.removeView(nav);
        // NB9：宽度 MATCH_PARENT（原来 WRAP——信息态长文本把卡片横向撑爆，
        // 挤压 colB 还把竖 splitter 的触摸区盖住，用户实测「拖不动」）。
        // V1-③：高度也 MATCH（原先 WRAP 只按内容高，splitter 拖拽不联动），
        // 卡片内部自管居中/自适应。
        navHost.addView(nav, new FrameLayout.LayoutParams(-1, -1,
                android.view.Gravity.CENTER));
    }

    /** 批次 NB：NavCard 从右上区摘走（还给 HomeActivity 摆左上）。 */
    public void detachNavCard(android.view.View nav) {
        if (nav == null) return;
        if (nav.getParent() == navHost) navHost.removeView(nav);
    }

    /* ---------------- 批次 X：导航卡移除 → 槽 2 上移占位 ---------------- */

    /**
     * 导航卡开关 → 右列布局：navOn=false 时 navHost/vSplitter 收起，colB
     * （画中画2）吃满整个右列 —— 与「槽 2 单应用铺满」同一套动作
     * （applySingleVisuals 先例：GONE 的 child 不参与 weight 分配，colB
     * 天然占住导航卡让出的整个区域）；navOn 恢复时按用户拖出来的
     * pipWeightNav 原样还原，调校值不丢。
     *
     * 调用点：构造器（冷启/换肤重建）、applySingleVisuals 分屏还原分支
     * （防「移除→进单应用→退分屏」空洞复现）、HomeActivity 的移除回调与
     * onResume（设置页开关路径）—— skinSignature 不含 navEnabled，不调
     * 它就没有任何刷新路径。
     */
    public void applyNavPresence() { applyNavPresence(true); }

    private void applyNavPresence(boolean reattach) {
        if (navHost == null || colB == null) return;
        // 槽 2 铺满态右侧内部本来就是 GONE，别跟 applySingleVisuals 打架
        if (singleMode && singleWhich == 2) return;
        boolean navOn = model == null || model.navEnabled;
        if (navOn) {
            LinearLayout.LayoutParams ln = (LinearLayout.LayoutParams) navHost.getLayoutParams();
            LinearLayout.LayoutParams lc = (LinearLayout.LayoutParams) colB.getLayoutParams();
            navHost.setVisibility(View.VISIBLE);
            ln.weight = Math.max(1, model.pipWeightNav);
            lc.weight = Math.max(1, 100 - model.pipWeightNav);
            navHost.setLayoutParams(ln);
            colB.setLayoutParams(lc);
            if (vSplitter != null) vSplitter.setVisibility(View.VISIBLE);
        } else {
            navHost.setVisibility(View.GONE);
            if (vSplitter != null) vSplitter.setVisibility(View.GONE);
        }
        // colB 尺寸变了：布局稳定后按新尺寸重挂画布（可缩放应用 VD 跟着
        // resize；frozen 槽走快照等比缩放 —— 两条都是既有安全路径）。
        // 构造器路径传 false：自检模式（autoDeploy=false）不能让 reattachAll
        // 的 180ms 延迟部署抢在自检前面跑。
        if (reattach) reattachAll();
    }

    /* ------------------------- 键条（批次 AA~S） -------------------------
     *
     * 批次 S 移除：单应用铺满时的玻璃键条（返回/桌面/导航栏）下线——桌面
     * DockBar 为统一底栏（用户反馈）。VD 内应用可用自身返回 UI；退回分屏
     * 走 DockBar logo。RootOps.injectKey 的 BACK 注入能力随键条一并下线。
     */

    /** 单应用模式：把某块画布铺满内容区。另一块只是隐藏，**不销毁、不杀进程**。 */
    public void showSingle(int which) {
        if (which != 1 && which != 2) return;
        singleMode = true;
        singleWhich = which;
        applySingleVisuals();
    }

    /** 回到分屏（桌面主页）。 */
    public void showSplit() {
        if (!singleMode) return;
        singleMode = false;
        applySingleVisuals();
    }

    public boolean isSingle() { return singleMode; }

    private void applySingleVisuals() {
        if (colA == null || colB == null || rightCol == null) return;
        // 层级（批次 NB 后）：PipBoard[ colA | splitter | rightCol[ navHost | vSplitter | colB ] ]
        // single 铺满 = 一侧 weight 给满、另一侧整个 GONE；rightCol 内部权重跟着还原
        LinearLayout.LayoutParams la = (LinearLayout.LayoutParams) colA.getLayoutParams();
        LinearLayout.LayoutParams lr = (LinearLayout.LayoutParams) rightCol.getLayoutParams();
        LinearLayout.LayoutParams lb = (LinearLayout.LayoutParams) colB.getLayoutParams();
        LinearLayout.LayoutParams ln = navHost != null
                ? (LinearLayout.LayoutParams) navHost.getLayoutParams() : null;
        if (singleMode) {
            boolean a = singleWhich == 1;
            colA.setVisibility(a ? View.VISIBLE : View.GONE);
            la.weight = a ? 1 : 0;
            rightCol.setVisibility(a ? View.GONE : View.VISIBLE);
            lr.weight = a ? 0 : 1;
            if (!a) {
                // 槽2 铺满：右侧内部导航卡/竖把手让位，colB 吃满 rightCol
                if (navHost != null) navHost.setVisibility(View.GONE);
                if (vSplitter != null) vSplitter.setVisibility(View.GONE);
                lb.weight = 1;
            }
            if (splitter != null) {
                splitter.setVisibility(View.GONE);
                splitter.requestLayout();
            }
        } else {
            colA.setVisibility(View.VISIBLE);
            la.weight = Math.max(1, model.pipWeightA);
            rightCol.setVisibility(View.VISIBLE);
            lr.weight = Math.max(1, model.pipWeightB);
            // 批次 X：分屏还原时过导航卡开关 —— 移除后 navHost/vSplitter 保持
            // 收起、colB 吃满右列（不过这里的话「移除→进单应用→退分屏」空洞复现）
            boolean navOn = model == null || model.navEnabled;
            if (navHost != null) {
                navHost.setVisibility(navOn ? View.VISIBLE : View.GONE);
                if (ln != null && navOn) ln.weight = Math.max(1, model.pipWeightNav);
            }
            if (vSplitter != null) vSplitter.setVisibility(navOn ? View.VISIBLE : View.GONE);
            lb.weight = Math.max(1, 100 - model.pipWeightNav);
            if (splitter != null) {
                splitter.setVisibility(View.VISIBLE);
                splitter.invalidate();
            }
        }
        colA.setLayoutParams(la);
        rightCol.setLayoutParams(lr);
        colB.setLayoutParams(lb);
        if (ln != null && navHost != null) navHost.setLayoutParams(ln);
        applyKeybar(singleMode ? singleWhich : 0);
        applyFocusVisuals(false);
        reattachAll();
        // 批次 CF：布局稳定后对齐快照态（frozen 槽：分屏→快照读面，单应用→SurfaceView）
        ui.postDelayed(this::applySnapshotMode, 300);
    }

    /**
     * 批次 AA：键条显隐 + 画布盒底边距挤压。
     * which=0 是分屏 —— 两条键条都藏、盒边距归零；单应用只亮当前槽那条。
     * 挤压盒而不是留键条叠在画面上：SurfaceView 变小 → surfaceChanged →
     * attachTo 按 new 尺寸 resize VD，应用窗口天然不被键条盖住（私有 VD 没有
     * SystemUI 导航栏，应用布局不知道要留边，只能物理让位）。
     */
    private void applyKeybar(int which) {
        // 批次 S：键条已移除——画布不让位（squeeze 恒 0），barA/barB 恒 null
        if (boxA != null) {
            FrameLayout.LayoutParams pa = (FrameLayout.LayoutParams) boxA.getLayoutParams();
            if (pa.bottomMargin != 0) {
                pa.bottomMargin = 0;
                boxA.setLayoutParams(pa);
            }
        }
        if (boxB != null) {
            FrameLayout.LayoutParams pb = (FrameLayout.LayoutParams) boxB.getLayoutParams();
            if (pb.bottomMargin != 0) {
                pb.bottomMargin = 0;
                boxB.setLayoutParams(pb);
            }
        }
    }

    /* ---------------- 批次 CF：快照预览核心 ---------------- */

    /**
     * frozen 槽的固定 VD 尺寸 = 单应用画布尺寸：全宽 × (全高 - 键条总占高)。
     * 单应用态 SurfaceView 尺寸与此严格一致（applyKeybar 挤压同一总量）→
     * 1:1 实显零换算；分屏态输出在快照读面，画布只显示等比缩小的 ImageView。
     */
    private int[] fixedVdSize() {
        int reserve = keybarReserve();
        int w = getWidth() > 0 ? getWidth()
                : designW(1) + designW(2) + dp(SPLIT_W);
        int h = getHeight() > 0 ? getHeight() - reserve
                : Math.max(1, act.getResources().getDisplayMetrics().heightPixels
                        - dp(150) - reserve);
        return new int[]{Math.max(1, w), Math.max(1, h)};
    }

    /**
     * 应用能否安全吃 VD resize？false → 冻结尺寸 + 快照预览。
     * 判据：application 级 resizeableActivity=true 放行；否则 activity 必须声明
     * ORIENTATION|SCREEN_SIZE|SMALLEST_SCREEN_SIZE 三位 configChanges 才放行
     * （三位齐 = 应用承诺自己吃下所有几何变化，不重建）。拿不到信息一律按
     * 可缩放走老路 —— 绝不破坏现有应用的现状。
     */
    private static boolean canResize(Context c, String pkg) {
        // 批次 XN8 接线 compatMode：「兼容模式（强制应用可调整大小）」——开了就
        // 跳过 frozen 判定全放行（应用要自己吃 resize；配合 XposedEntry 的
        // ABSORB_CONFIG 位，实际由 hook 吸收重建）。缓存档位随开关变化，这里
        // 直读设置（SP 读是内存级，触摸路不调本方法，无性能问题）。
        try {
            LauncherModel m = new LauncherModel(c, false);
            if (m.compatMode) return true;
        } catch (Throwable ignore) {}
        Boolean hit = RESIZE_CACHE.get(pkg);
        if (hit != null) return hit;
        boolean can = true;
        try {
            PackageManager pm = c.getPackageManager();
            Intent i = pm.getLaunchIntentForPackage(pkg);
            if (i != null) {
                ActivityInfo ai = pm.getActivityInfo(i.getComponent(), 0);
                // ApplicationInfo.resizeableActivity 未进编译 jar（隐藏字段）→ 反射取，
                // 拿不到按「未声明」走（targetSdk≥24 默认可缩放，别冤枉正常应用）
                boolean declaredFalse = true;
                try {
                    java.lang.reflect.Field f = android.content.pm.ApplicationInfo.class
                            .getField("resizeableActivity");
                    Object v = f.get(ai != null ? ai.applicationInfo : null);
                    if (v instanceof Boolean && (Boolean) v) declaredFalse = false;
                } catch (Throwable reflectionMiss) {
                    declaredFalse = false;   // 字段不存在 → 无法判定 → 走老路
                }
                if (declaredFalse) {
                    int cc = ai != null ? ai.configChanges : 0;
                    can = (cc & ActivityInfo.CONFIG_ORIENTATION) != 0
                            && (cc & ActivityInfo.CONFIG_SCREEN_SIZE) != 0
                            && (cc & ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE) != 0;
                }
            }
        } catch (Throwable t) {
            can = true;   // 查询失败宁可走老路
        }
        RESIZE_CACHE.put(pkg, can);
        Log.i(TAG, "canResize " + pkg + " = " + can
                + (can ? "" : " → 冻结 VD 尺寸 + 快照预览（防重建回首页）"));
        return can;
    }

    /**
     * 单应用 ↔ 分屏切换后（布局稳定一拍）对齐两槽的快照态。
     * want = 分屏 + frozen 槽 + 已部署：TextureView 亮出，VD 输出直挂其
     * SurfaceTexture（批次 Y5 零拷贝直渲；面未 available 时等监听器再挂）。
     * 切单应用：输出挂回 SurfaceView（liveSurface），TextureView 撤掉。
     */
    private void applySnapshotMode() {
        if (!live) return;            // 废板不再动共享槽的输出归属（见 live 字段注释）
        for (int w = 1; w <= 2; w++) {
            MirrorSlot s = slotOf(w);
            TextureView snap = w == 1 ? snapA : snapB;
            if (borrowed == w) continue;              // 批次 C7：借出期间不动输出归属
            boolean want = !singleMode && s != null && s.resizeFrozen()
                    && s.displayId() > 0 && notEmpty(pkgOf(w));
            // 批次 X 短路条件保留：快照态没变且（要快照时）输出面还活着就不动
            if (want == snapOn[w] && (!want || s.snapshotSurface() != null)) continue;
            snapOn[w] = want;
            if (want) {
                if (snap != null) snap.setVisibility(View.VISIBLE);
                if (s.snapshotSurface() == null && snap != null) attachSnapOutput(w, s);
                boolean ok = s.setSnapshotMode(true);
                if (ok && snap != null) fitSnapTransform(snap, s.vdW(), s.vdH());
                Log.i(TAG, "槽 " + w + (ok
                        ? " → 快照直渲（零拷贝，VD 尺寸锁定）"
                        : " → 快照待 TextureView 就绪（监听器自动接续）"));
            } else {
                if (s != null && s.displayId() > 0) {
                    Surface cur = (w == 1 ? svA : svB).getHolder().getSurface();
                    if (cur != null && cur.isValid()) {
                        // frozen：attachSurface 走冻结分支只挂面不 resize，且把
                        // liveSurface 刷成当前有效面（快照切回实显挂的就是它）
                        s.attachSurface(cur, s.vdW(), s.vdH(), s.vdDpi());
                    } else {
                        s.setSnapshotMode(false);
                    }
                }
                if (snap != null) snap.setVisibility(View.GONE);
            }
        }
    }

    /** TextureView 就绪时把它的 SurfaceTexture 包装成输出面交给槽（旧的先 release）。 */
    private void attachSnapOutput(int w, MirrorSlot s) {
        TextureView tv = w == 1 ? snapA : snapB;
        if (tv == null || !tv.isAvailable()) return;
        Surface old = snapSurf[w];
        Surface ns = new Surface(tv.getSurfaceTexture());
        snapSurf[w] = ns;
        s.setSnapshotOutput(ns);
        if (old != null && old != ns) {
            try { old.release(); } catch (Throwable ignore) {}
        }
    }

    /** TextureView 销毁：输出面交还槽（槽内部会摘 VD 输出），本地缓存 release。 */
    private void detachSnapOutput(int w, MirrorSlot s) {
        Surface old = snapSurf[w];
        snapSurf[w] = null;
        if (s != null) s.setSnapshotOutput(null);
        if (old != null) {
            try { old.release(); } catch (Throwable ignore) {}
        }
    }

    /** 快照面按 FIT_CENTER 变换（VD 尺寸锁定，只有画布尺寸变化才需要重算）。 */
    private void fitSnapTransform(TextureView tv, int vw, int vh) {
        if (tv == null || vw <= 0 || vh <= 0
                || tv.getWidth() <= 0 || tv.getHeight() <= 0) return;
        float sx = tv.getWidth() / (float) vw;
        float sy = tv.getHeight() / (float) vh;
        float sc = Math.min(sx, sy);
        android.graphics.Matrix m = new android.graphics.Matrix();
        m.setScale(sc, sc);
        m.postTranslate((tv.getWidth() - vw * sc) / 2f, (tv.getHeight() - vh * sc) / 2f);
        tv.setTransform(m);
    }

    /**
     * 单应用 ↔ 分屏切换后，把两块画布的 Surface 重新挂上。
     *
     * 「返回桌面后第二块画布黑屏」的根因：一列被 GONE 掉时 SurfaceView 会 surfaceDestroyed，
     * 此时 detachSurface 只断输出（VD 和任务栈都还在），但再显示时 surfaceChanged 未必
     * 会再来一次，或者来得太早（VD 刚做完 resize）。这里等布局稳定一帧后主动重挂 +
     * 幂等补部署（已在跑就只搬屏），应用不会重启，导航/播放不断。
     */
    public void reattachAll() {
        postDelayed(() -> {
            redeployIfPossible();
            deployIfBound();
        }, 180);
    }

    /** 空态大按钮：≥80dp 高、16dp 圆角、半透明白描边、图标+文字上下排布。 */
    private View emptyButton() {
        TextView b = new TextView(act);
        b.setText("＋\n选择应用");
        b.setGravity(Gravity.CENTER);
        b.setTextColor(0xF0FFFFFF);
        b.setTextSize(18);
        b.setMinHeight(dp(80));
        b.setMinWidth(dp(160));
        b.setPadding(dp(24), dp(16), dp(24), dp(16));
        GradientDrawable g = new GradientDrawable();
        g.setColor(0x33FFFFFF);
        g.setStroke(dp(1), 0x80FFFFFF);
        g.setCornerRadius(dp(16));
        b.setBackground(g);
        return b;
    }

    /* ---------------- 批次 CG：槽 2 占位卡 ---------------- */

    /**
     * 槽 2 的「点击进入」占位卡：CarPlay 风格 —— 深底 + 白圆角图标卡（内嵌应用
     * 图标）+ 应用名 + 一行提示。点击 = 与导航栏「音乐」同一条路（enterSlot →
     * HomeActivity.expandSlot → 部署进单应用）；长按 = 换应用（与空画布一致）。
     */
    private FrameLayout buildGate() {
        FrameLayout gate = new FrameLayout(act);
        // 批次 CI：占位卡玻璃化 + 圆角与画布一致 —— 透出下层壁纸，与 Dock/键条同一语言
        gate.setBackground(new GlassDrawable(CARD_CORNER_DP));
        gate.setClickable(true);   // 吃掉点击，别穿透到卡容器（容器 UP 会走 enterSlot 双触发）

        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);

        // 图标卡：56dp 白底圆角，内嵌应用图标（CarPlay dock 的 app icon 观感）
        FrameLayout iconCard = new FrameLayout(act);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(0xFFFFFFFF);
        cardBg.setCornerRadius(dp(13));
        iconCard.setBackground(cardBg);
        int pad = dp(6);
        iconCard.setPadding(pad, pad, pad, pad);
        iconCard.setClickable(false);
        gateIcon = new ImageView(act);
        gateIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iconCard.addView(gateIcon, new FrameLayout.LayoutParams(-1, -1));
        col.addView(iconCard, new LinearLayout.LayoutParams(dp(56), dp(56)));

        gateName = new TextView(act);
        gateName.setTextColor(0xF0FFFFFF);
        gateName.setTextSize(16);
        gateName.setGravity(Gravity.CENTER);
        gateName.setSingleLine(true);
        LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(-2, -2);
        nl.topMargin = dp(12);
        col.addView(gateName, nl);

        gateHint = new TextView(act);
        gateHint.setTextColor(0x8CFFFFFF);
        gateHint.setTextSize(12);
        gateHint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(-2, -2);
        hl.topMargin = dp(4);
        col.addView(gateHint, hl);

        gate.addView(col, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        gate.setOnClickListener(v -> enterSlot(2));
        gate.setOnLongClickListener(v -> { openPick(2); return true; });
        return gate;
    }

    /** 占位卡内容刷新：显示当前绑定应用的图标与名称。 */
    private void refreshGate() {
        if (gateIcon == null) return;
        String pkg = pkgOf(2);
        if (pkg == null || pkg.isEmpty()) return;
        // 悬浮桌面改造：占位卡文案按模式切换（悬浮槽模式下点按 = 全屏启动）
        if (gateHint != null) {
            gateHint.setText(floatMode() ? "已悬浮 · 点击全屏打开" : "点击进入 · 长按更换");
        }
        try {
            PackageManager pm = act.getPackageManager();
            gateIcon.setImageDrawable(pm.getApplicationIcon(pkg));
            gateName.setText(String.valueOf(pm.getApplicationLabel(
                    pm.getApplicationInfo(pkg, 0))));
        } catch (Throwable t) {
            gateIcon.setImageDrawable(null);
            gateName.setText(pkg);
        }
    }

    /* ------------------------- 单焦点 ------------------------- */

    /**
     * 切焦点：给刚失焦的画布补一个 CANCEL —— 多指场景（一指在左画布拖着、
     * 二指点右画布）下，左 App 留着一道鬼拖痕全靠这个掐掉。守护中继通道
     * 会把 CANCEL 真的送进 App；命令通道本来就丢弃 CANCEL。
     */
    private void switchFocus(int to) {
        if (to == focusSlot) return;
        int from = focusSlot;
        focusSlot = to;
        Log.i(TAG, "焦点 槽" + from + " → 槽" + to);
        // 撤掉旧画布的在途手势武装：多指时一指正拖着旧画布，此后它的 MOVE/UP
        // 必须全部作废（只补 CANCEL 不够，armed 不撤事件照样注进旧 App）。
        armed[from] = false;
        longFired[from] = false;
        cancelStroke(slotOf(from));
        applyFocusVisuals(true);
    }

    /** 外部导焦（MiniPlayer 空白区点击用）。 */
    public void focusSlot(int which) {
        if (which == 1 || which == 2) switchFocus(which);
    }

    private void cancelStroke(MirrorSlot s) {
        if (s == null || !s.ready()) return;
        long now = SystemClock.uptimeMillis();
        MotionEvent c = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0);
        try {
            int w = (s == slotA) ? 1 : 2;
            s.onTouch(c, cvW[w], cvH[w]);
        } catch (Throwable t) { Log.w(TAG, "失焦 CANCEL 失败: " + t); }
        c.recycle();
    }

    /** 非焦点画布只盖一层很薄的环境光遮罩（批次 AD 已删描边，不再有任何边框）。 */
    private void applyFocusVisuals(boolean animate) {
        for (int i = 1; i <= 2; i++) {
            View mask = i == 1 ? maskA : maskB;
            boolean focus = (i == focusSlot);
            boolean bound = !pkgOf(i).isEmpty();
            if (mask != null) {
                mask.setVisibility(!focus && bound ? View.VISIBLE : View.GONE);
                if (!focus && bound) {
                    if (animate) mask.animate().alpha(maskAlpha).setDuration(FADE_MS).start();
                    else mask.setAlpha(maskAlpha);
                }
            }
        }
    }

    private void applyMaskAlpha() {
        for (int i = 1; i <= 2; i++) {
            View mask = i == 1 ? maskA : maskB;
            if (mask != null && mask.getVisibility() == View.VISIBLE) {
                mask.animate().alpha(maskAlpha).setDuration(FADE_MS).start();
            }
        }
    }

    /* ------------------------- 提示 / 空态显隐 ------------------------- */

    private void updateHints() {
        setHint(1, slotA);
        setHint(2, slotB);
        applyFocusVisuals(false);
    }

    private void setHint(int which, MirrorSlot s) {
        TextView hint = which == 1 ? hintA : hintB;
        View empty = which == 1 ? emptyA : emptyB;
        if (hint == null) return;
        String pkg = pkgOf(which);
        // 批次 CI：纯空槽把 SurfaceView 藏掉 —— 打洞消失，壁纸从透明栈里透出来；
        // 有绑定/有槽位才挂面（surfaceChanged 回调会在可见后自动 attach，链路自愈）
        SurfaceView sv = which == 1 ? svA : svB;
        // 批次 E4：降级时不建屏，也就没有画面可显示 —— 挂面只会是一块黑，
        // 所以这里连面一起收掉，让占位文案干净地落在壁纸上。
        boolean degraded = License.degraded(getContext());
        boolean wantCanvas = !degraded
                && ((s != null && s.ready()) || (pkg != null && !pkg.isEmpty()));
        int wantV = wantCanvas ? View.VISIBLE : View.GONE;
        if (sv.getVisibility() != wantV) sv.setVisibility(wantV);
        // 批次 CG：槽 2 绑定了应用但还没被显式进入 → 占位卡接管，其余状态全藏
        if (which == 2 && gateB != null) {
            boolean gated = !s2Entered && pkg != null && !pkg.isEmpty();
            if (gated) refreshGate();
            gateB.setVisibility(gated ? View.VISIBLE : View.GONE);
            if (gated) {
                hint.setVisibility(View.GONE);
                if (empty != null) empty.setVisibility(View.GONE);
                return;
            }
        }
        if (pkg == null || pkg.isEmpty()) {
            // 空态：大按钮占位，状态行藏起
            hint.setVisibility(View.GONE);
            if (empty != null) empty.setVisibility(View.VISIBLE);
            return;
        }
        if (empty != null) empty.setVisibility(View.GONE);
        if (degraded) {
            // 别让用户以为在「启动中…」卡住了：这是授权没通过，不是应用没起来
            hint.setText("授权不可用\n设置 → 授权");
            hint.setVisibility(View.VISIBLE);
            return;
        }
        // 悬浮桌面改造：悬浮槽模式 → 画布只作绑定指示，应用在悬浮槽卡上
        if (floatMode()) {
            hint.setText("已悬浮 · 点按全屏打开");
            hint.setVisibility(View.VISIBLE);
            return;
        }
        if (s != null && s.ready()) {
            // 批次 AE：刚挂上 900ms 内先报「画面就绪中…」，等应用出第一帧再撤
            // （学 Vivo MapSurfaceViewHelper 的封面延迟揭示，AMap 给 2 秒）
            if (SystemClock.uptimeMillis() < revealUntil[which]) {
                hint.setText("画面就绪中…");
                hint.setVisibility(View.VISIBLE);
            } else {
                hint.setVisibility(View.GONE);
            }
            return;
        }
        if (s != null && s.needsProjection()) hint.setText("需要录屏授权…");
        else if (s != null && s.displayId() > 0) hint.setText("挂载中…");
        else hint.setText("启动中…");
        hint.setVisibility(View.VISIBLE);
    }

    /* ------------------------- 授权链 ------------------------- */

    public void requestConsent() {
        // 去重：两个槽同时要投影时会连弹两次授权，旧 MediaProjection 被直接覆盖
        // （不 stop 不反注册回调，录屏会话泄漏到进程结束）
        if (consentRequesting) { Log.i(TAG, "录屏授权进行中，跳过重复申请"); return; }
        consentRequesting = true;
        // allowProjectMedia 是 su 命令（数百 ms），丢后台；startActivityForResult 回主线程
        new Thread(() -> {
            RootOps.allowProjectMedia(act);
            ui.post(() -> {
                try {
                    MediaProjectionManager mpm = (MediaProjectionManager)
                            act.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
                    act.startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CONSENT);
                } catch (Throwable t) {
                    Log.w(TAG, "申请录屏失败: " + t);
                } finally {
                    consentRequesting = false;
                }
            });
        }, "pip-consent").start();
    }

    private void pollToken(int code, Intent data, int tries) {
        if (PipProjectionService.running) {
            try {
                MediaProjectionManager mpm =
                        (MediaProjectionManager) act.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
                MediaProjection fresh = mpm.getMediaProjection(code, data);
                if (fresh == null) { Log.w(TAG, "getMediaProjection 返回 null"); return; }
                // 覆盖前先停旧的：否则旧录屏会话 + 回调泄漏到进程结束
                stopProjections();
                proj[1] = fresh;
                // 第二份会话（同一次授权结果再取一次）。拿不到就退而共用一份：
                // 那样槽 2 的 VD 会复印槽 1 的画面，日志留证，至少能定位。
                MediaProjection second = null;
                try {
                    second = mpm.getMediaProjection(code, data);
                } catch (Throwable t) {
                    Log.w(TAG, "第二份投影会话取得失败: " + t);
                }
                proj[2] = second;
                if (second == null) {
                    proj[2] = fresh;
                    Log.w(TAG, "拿不到第二份投影会话：槽 2 将复用槽 1 的（画面可能嵌套，"
                            + "看 dumpsys display | grep -i virtual 只有一块屏）");
                } else {
                    Log.i(TAG, "两份投影会话就绪：两槽各自建各自的虚拟屏");
                }
                projection = fresh;
                MediaProjection.Callback cb = new MediaProjection.Callback() {
                    @Override public void onStop() {
                        Log.w(TAG, "录屏被系统撤销");
                        // 批次 XN8 修 P1-2：本地引用同步清空——onProjectionStopped
                        // 只管槽 teardown，不碰 proj[]，留着已死的引用 =
                        // onDestroy 的 stopProjections 也 stop 不到（已死再 stop 无害
                        // 但字段脏），且下次 projFor() 会拿到死会话建屏失败。
                        proj[1] = null;
                        proj[2] = null;
                        projection = null;
                        MirrorHost.onProjectionStopped(act);
                    }
                };
                fresh.registerCallback(cb, ui);
                if (second != null) second.registerCallback(cb, ui);
                deployIfBound();
            } catch (Throwable t) {
                Log.w(TAG, "getMediaProjection 失败: " + t);
            }
            return;
        }
        if (tries > 10) { Log.w(TAG, "投屏前台服务未能启动（轮询超时）"); return; }
        ui.postDelayed(() -> pollToken(code, data, tries + 1), 200);
    }

    /* ==================== 批次 C7：驻车页借用输出面 ==================== */

    /**
     * 当前被驻车页借走输出面的槽号（0 = 没借）。
     *
     * 为什么是「借面」而不是「再建一块 VD」：同一个应用跑两份要么抢任务
     * （launchOnDisplay 会把原槽上的任务搬走，主页画布直接黑），要么双进程吃内存；
     * 借面只换 VirtualDisplay 的输出 Surface —— 屏、任务栈、导航/播放进程一律不动，
     * 与 AI-GUIDE 4.4「退出页面绝不拆屏」不冲突（这里根本没拆屏，只是换个地方显示）。
     * PagerView 同屏只露一页，所以同一时刻最多一个借方，一个 int 就够记账。
     */
    private int borrowed;

    /**
     * 能不能把槽 which 的输出借出去（驻车页每次分流都先问这句）。
     * 四个条件缺一个就宁可退回自绘卡片：
     *   · 没绑应用 / 屏还没建起来（用户从没在主页点过那块画布）—— 借面绝不替用户启动应用；
     *   · 「点击才进入」的闸门（批次 CG）没开 —— 右滑一下就把用户没打算跑的应用拉起来，
     *     这是 CG 明确禁的行为；
     *   · 已经被另一个槽占着 —— 记账只有一个 int，不支持两块同时外借。
     */
    public boolean canBorrow(int which) {
        if (which != 1 && which != 2) return false;
        if (borrowed != 0 && borrowed != which) return false;
        MirrorSlot s = slotOf(which);
        if (s == null || !notEmpty(pkgOf(which))) return false;
        if (which == 2 && !s2Entered) return false;
        // 上次借出去挂面就没成（root 路异步失败）：这一路先封上，等本板自己重新挂面
        // 才放行 —— 不封就会每秒「借→失败→再借」，黑面和重试来回闪（C15 起失败是整列不出场）。
        if (!s.borrowHealthy()) return false;
        return s.displayId() > 0;
    }

    /** 驻车页预览窗用：槽 which 的输出借给外部 Surface。返回 false = 借不到（调用侧整列不出场）。 */
    public boolean borrowSlot(int which, Surface sf, int w, int h) {
        if (w <= 0 || h <= 0 || sf == null || !sf.isValid()) return false;
        if (!canBorrow(which)) return false;
        MirrorSlot s = slotOf(which);
        if (!s.borrowOutput(sf)) return false;
        borrowed = which;
        return true;
    }

    /**
     * 归还：输出挂回本板自己的画布。记账一定先清 —— 后面任何一步失败都不能让本槽
     * 继续被判成「借出中」，否则自动部署/重挂/快照三条链会一起跳过它，主页画布永久黑。
     */
    public void giveBackSlot(int which) {
        if (borrowed != which) return;             // 没借过就不动（幂等）
        borrowed = 0;
        if (!live) return;      // 废板：输出归属交给正在重建的新板，别拿自己那些死面去抢
        MirrorSlot s = slotOf(which);
        if (s == null) return;
        SurfaceView sv = which == 1 ? svA : svB;
        // 画布可能已经没面了（页面销毁中）：returnOutput 会摘面待重挂，不替用户建屏
        s.returnOutput(sv == null ? null : sv.getHolder().getSurface());
        ui.postDelayed(this::applySnapshotMode, 400);
    }

    /** 借出中的槽是否还是那块屏（驻车页每拍自检用：屏被拆了就该还面退场）。 */
    public boolean borrowedAlive() {
        MirrorSlot s = slotOf(borrowed);
        // displayId 只回答「屏还在」，不回答「面挂上了没」—— root 路的挂面是异步的，
        // 失败要在这里改口，否则驻车页就一直端着黑面（第 4 轮复盘 P2#2）。
        return borrowed != 0 && s != null && s.displayId() > 0 && s.borrowHealthy();
    }

    /** 驻车页按这个比例摆预览窗（借面不 resize；缩放由借方自己的矩阵做，比例不对就会被拉扁）。 */
    public int[] slotOutputSize(int which) {
        MirrorSlot s = slotOf(which);
        return s == null ? null : s.outputSize();
    }

    /* ------------------------- 部署 ------------------------- */

    /** 有绑定的画布就自动部署（进页面即画中画，不需要用户点任何按钮）。 */
    public void deployIfBound() {
        deploySlot(1);
        deploySlot(2);
    }

    private void deploySlot(int which) {
        // 悬浮桌面改造：悬浮槽模式 → 槽位应用由 SlotCard 悬浮承载，画布绝不虚拟屏部署
        if (floatMode()) { setHint(which, slotOf(which)); return; }
        // 批次 E2：软降级不建屏 —— 授权没通过时虚拟屏/镜像属于增强功能，
        // 一律停在占位卡；激活回来后下一次部署自然恢复，不需要重启桌面。
        if (License.degraded(getContext())) { setHint(which, slotOf(which)); return; }
        // 批次 CG：槽 2 未被显式进入 → 只显示占位卡，绝不自动部署
        if (which == 2 && !s2Entered) { setHint(2, slotOf(2)); return; }
        // 批次 C7：输出面在驻车页手里，自动部署会连面一起抢回去 —— 跳过，
        // 归还时 giveBackSlot 会补一次挂面，不会留在没人管的中间态
        if (borrowed == which) return;
        MirrorSlot slot = slotOf(which);
        if (slot == null) return;
        String pkg = pkgOf(which);
        if (pkg == null || pkg.isEmpty()) { setHint(which, slot); return; }
        SurfaceView svView = which == 1 ? svA : svB;
        // 【批次 AE】画布还没 Surface 时绝不盲部署：
        //   · VD 已在（换应用/重挂场景）→ deploy 内部幂等处理；
        //   · VD 不在 → 首次部署一律等 surfaceChanged → attachTo 带真 surface 来，
        //     屏和任务都诞生在真实尺寸上。旧逻辑在这里用 designW 估的假尺寸 +
        //     null surface 建屏，正是「黑屏 + 应用被反复冷启动」的源头。
        Surface liveSurf = (svView != null && svView.getHolder().getSurface() != null
                && svView.getHolder().getSurface().isValid()) ? svView.getHolder().getSurface() : null;
        if (liveSurf == null) { setHint(which, slot); return; }
        // 尺寸在主线程取好（View 宽高读的是布局结果）：frozen 固定尺寸 = 单应用
        // 画布尺寸（1:1 零缩放、分屏快照等比缩小、建屏后终身不 resize）；
        // 可缩放应用跟画布实际像素。
        final int[] fs = fixedVdSize();
        final int vw = svView != null && svView.getWidth() > 0 ? svView.getWidth() : designW(which);
        final int vh = svView != null && svView.getHeight() > 0 ? svView.getHeight()
                : Math.max(1, act.getResources().getDisplayMetrics().heightPixels - dp(150));
        final MirrorSlot s = slot;
        final MediaProjection mp = projFor(which);
        final boolean wantSnap = snapOn[which];   // 主线程读快照态（数组非 volatile，bg 读有可见性风险）
        setHint(which, slot);
        new Thread(() -> {
            // 同一槽的部署/挂面串行：并行会双建 VD
            synchronized (s) {
                // 批次 X：canResize 的 PackageManager 查询 + 反射挪进部署线程 ——
                // 此前在主线程，换应用首次点击必发一次 binder 往返（点击到出画面
                // 之间白白卡一下）。判定有进程级缓存，只有首查有开销。
                // 批次 CF：先按应用能力定冻结位 —— 不可缩放应用（网易云）VD 尺寸
                // 终身锁定，分屏走快照；可缩放应用（地图）一切照旧。
                boolean frozen = !canResize(act, pkg);
                s.setResizeFrozen(frozen);
                // 快照态部署必须喂快照读面：喂 SurfaceView 的面会把输出从快照
                // 切回实显，预览黑掉
                Surface surf = (wantSnap && frozen && s.snapshotSurface() != null)
                        ? s.snapshotSurface() : liveSurf;
                if (surf == null || !surf.isValid()) return;
                int w = frozen ? fs[0] : vw;
                int h = frozen ? fs[1] : vh;
                boolean ok = s.deploy(mp, pkg, surf, w, h, dpiFit(w, h));
                final boolean needProj = s.needsProjection();
                ui.post(() -> {
                    setHint(which, s);
                    // 两块画布抢同一块 VD 的检测网：哪块屏被两个槽同时握着，
                    // 槽 2 直接拆掉并报错。静默共屏的后果就是"画布里套着画布"。
                    MirrorSlot other = slotOf(which == 1 ? 2 : 1);
                    if (s.displayId() > 0 && other != null && other.displayId() == s.displayId()) {
                        Log.e(TAG, "槽 " + which + " 与对槽共用 displayId=" + s.displayId()
                                + "（VD 独立失败，画面会嵌套）→ 拆掉本槽");
                        s.teardown();
                    }
                    Log.i(TAG, "槽 " + which + " → " + s.describe() + (ok ? "" : " [失败]"));
                    if (needProj && mp == null) requestConsent();
                });
                if (frozen) {
                    // 批次 CF：frozen 槽跳过铺满巡检 —— 它的修复动作是 force-stop
                    // 冷启动，对网易云等于「回首页」，比「没铺满」严重得多。首部署
                    // 后的竖屏烙印由 frozen 密度拍（finishDeploy 内 2s 拍）修复。
                    return;
                }
                // 【批次 AI/AJ】部署 8 秒后铺满巡检：两轮抖动（2s/4.5s 起，各持续
                // ~2.2s）都结束后才判定。窗口帧 < 屏尺寸 92% → 冷启动修复。
                // 解析失败绝不动进程（宁可漏修不可误杀）。
                ui.postDelayed(() -> new Thread(() -> {
                    try {
                        // 批次 X：部署是秒级 su 链，用户中途退出的话这拍落地时
                        // Activity 已销毁 —— 短路，别拿死 Activity 跑 root 命令
                        if (act.isDestroyed() || act.isFinishing()) return;
                        MirrorSlot s2 = slotOf(which);
                        if (s2 == null || s2.displayId() <= 0) return;
                        String out = RootOps.ensureFilled(act, pkg, s2.displayId(), s2.vdW(), s2.vdH());
                        Log.i(TAG, "铺满巡检 槽 " + which + ": " + out);
                    } catch (Throwable t) {
                        Log.w(TAG, "铺满巡检异常: " + t);
                    }
                }, "pip-fill" + which).start(), 8000);
            }
        }, "pip-deploy" + which).start();
    }

    /**
     * 画布像素 → VD 密度（批次 Q 修"高德四周黑边"）。
     *
     * 黑边的主因不是 VD 尺寸，是密度：直接把手机 densityDpi（440）传给一块
     * 366px 宽的小屏，应用看到的是 ~85dp 视口，多数 App（高德）把它当小屏，
     * 按自己声明的最小宽度渲染后居中留黑边（size compat 表现）。
     * 折成 280dp 基准再反算 dpi：画布 366px @ 209dpi ≈ 280dp 宽，与一台紧凑
     * 手机视口同量级，应用按正常手机版式铺满。触摸坐标不受 dpi 影响（仍 1:1）。
     */
    private int dpiFit(int w, int h) {
        int def = act.getResources().getDisplayMetrics().densityDpi;
        int targetDp = 280;                       // 紧凑手机视口宽
        int byW = Math.round(w * 160f / targetDp);
        int byH = Math.round(h * 160f / targetDp);
        int v = Math.max(byW, byH);               // 取大：宽高两侧视口都不超过目标 dp
        if (v < 160) v = 160;                      // 再小就 mdpi，低于它应用会按低密度锯齿渲染
        if (v > def) v = def;                      // 不超过设备默认，别让字大过设计稿
        return v;
    }

    /** 没量到画布时的兜底宽度：整屏扣掉中间分隔把手，再按权重比例切。 */
    private int designW(int which) {
        int avail = act.getResources().getDisplayMetrics().widthPixels - dp(SPLIT_W);
        int wa = Math.max(1, model.pipWeightA);
        int wb = Math.max(1, model.pipWeightB);
        int w = which == 1 ? wa : wb;
        return Math.max(1, (int) ((long) avail * w / (wa + wb)));
    }

    /** 给外部（选了新应用后）调：部署指定槽。 */
    public void deploySlotPublic(int which) {
        // 批次 CG：显式部署 = 用户主动进入（导航栏音乐键 / 选择器选定）→ 解除闸门
        if (which == 2) s2Entered = true;
        deploySlot(which);
        // 批次 CF：新应用可能是 frozen（快照）也可能不是 —— 落地后重新对齐
        ui.postDelayed(this::applySnapshotMode, 400);
    }

    /**
     * G2 场景一键：两槽包名落盘后整体布屏。
     * 场景语义 = 用户显式动作：有内容的 slot2 解除闸门；空槽恢复占位卡
     * （重新上闸，避免「场景清空后被下一次自动部署意外占位」）。
     * 主线程调用（QuickBar tap 链路）；deploy 内部自带同槽串行与幂等。
     */
    public void applyScene(String pkgA, String pkgB) {
        savePkg(act, 1, pkgA == null ? "" : pkgA);
        savePkg(act, 2, pkgB == null ? "" : pkgB);
        s2Entered = !pkgOf(2).isEmpty();
        updateHints();
        deployIfBound();
        ui.postDelayed(this::applySnapshotMode, 400);
    }

    /** 批次 XN8 接线 releaseOnLock/pauseOnScreenOff：屏幕生命周期挂点。
     *  HomeActivity 的 SCREEN_OFF/ON/USER_PRESENT 广播转发到这里：
     *  息屏 → pauseOnScreenOff=true 时断全部输出面（VD 留着，亮屏自愈重挂）；
     *  锁屏 → releaseOnLock=true 时连 VD 一起拆（下次部署重新授权/重建）。 */
    public void onScreenOff() {
        try {
            LauncherModel m = new LauncherModel(act, false);
            if (m.releaseOnLock) {
                teardownAll();
                Log.i(TAG, "锁屏释放：画布全拆");
                return;   // VD 都拆了，息屏暂停不必再做
            }
            if (m.pauseOnScreenOff) {
                releaseCanvasSlots(0);
                Log.i(TAG, "息屏暂停：输出面全断（VD 保留）");
            }
        } catch (Throwable t) {
            Log.w(TAG, "屏幕生命周期处理失败", t);
        }
    }

    /** 亮屏/解锁：息屏暂停过的面由巡检 redeployIfPossible/surfaceChanged 自愈重挂。 */
    public void onScreenOn() {
        try {
            LauncherModel m = new LauncherModel(act, false);
            if (m.pauseOnScreenOff) {
                ui.postDelayed(this::redeployIfPossible, 800);
                Log.i(TAG, "亮屏恢复：800ms 后重挂输出面");
            }
        } catch (Throwable ignore) {}
    }

    /** 全拆两槽（锁屏释放用——比 releaseCanvasSlots 更狠，连 VD 都收回）。 */
    private void teardownAll() {
        for (int i = 1; i <= 2; i++) {
            MirrorSlot s = slotOf(i);
            if (s != null) {
                try { s.teardown(); } catch (Throwable ignore) {}
            }
        }
    }

    /** 批次 XN8 接线 bgKeep：按保留数收敛画布。keep=0 全 detach（VD 留给
     *  MirrorHost 常驻，只断输出面省电）；keep≥1 从左往右保前 keep 块
     *  （槽1 是地图/导航优先级最高，永远先保它）。内存缓和后 surfaceChanged
     *  /巡检 redeployIfPossible 自动 reattach（attachSurface 幂等短路兜底）。 */
    public void releaseCanvasSlots(int keep) {
        for (int i = 1; i <= 2; i++) {
            MirrorSlot s = slotOf(i);
            if (s == null || !s.ready()) continue;
            if (i <= keep) continue;
            if (borrowed == i) continue;   // 驻车页借用的面不抢
            s.detachSurface();
            Log.i(TAG, "bgKeep：断槽 " + i + " 输出面（保留 " + keep + "）");
        }
    }

    private void attachTo(MirrorSlot slot, Surface surface, int w, int h) {
        if (surface == null || !surface.isValid()) return;
        // 批次 XN8 修 P1-3：废板守卫——surfaceChanged 去抖回调是 120ms 后才跑的
        // Runnable，换肤/整树重建窗口里旧板的 pending 会在新板建屏挂面之后才落，
        // 把旧树的 Surface 抢挂到共享槽（applySnapshotMode 同款守卫先例 :1144）。
        if (!live) return;
        final int which = slot == slotA ? 1 : 2;
        // 悬浮桌面改造：悬浮槽模式 → 不建屏不挂面（Surface 回调链绕不过这里）
        if (floatMode() && !pkgOf(which).isEmpty()) return;
        // 批次 CG：surfaceChanged 驱动的自动挂载同样吃闸门 —— 不拦的话
        // 槽 2 的画布一布局就会把应用部署起来，「点击才进入」形同虚设
        if (which == 2 && !s2Entered) { setHint(2, slot); return; }
        final String pkg = pkgOf(which);
        if (pkg == null || pkg.isEmpty()) { setHint(which, slot); return; }
        final MirrorSlot s = slot;
        final MediaProjection mp = projFor(which);
        // 批次 CF：frozen 槽任何建屏/回退路都喂固定尺寸（attachSurface 冻结分支
        // 只挂面用不到尺寸，但 attachSurface 失败回退 deploy 时会用它建屏 ——
        // 分屏半宽尺寸一旦建进去，frozen 的「终身锁定」就锁在错尺寸上了）
        int fw = w, fh = h;
        if (s.resizeFrozen()) {
            int[] fs = fixedVdSize();
            fw = fs[0];
            fh = fs[1];
        }
        final int dpi = dpiFit(fw, fh);
        final int ffw = fw, ffh = fh;
        new Thread(() -> {
            // 同槽串行，理由见 deploySlot
            synchronized (s) {
                boolean ok = s.attachSurface(surface, ffw, ffh, dpi);
                if (!ok) ok = s.deploy(mp, pkg, surface, ffw, ffh, dpi);
                final boolean needProj = s.needsProjection();
                final boolean fOk = ok;
                ui.post(() -> {
                    int w2 = (s == slotA) ? 1 : 2;
                    if (fOk && s.ready()) {
                        // 揭示延迟：应用出第一帧前 hint 不撤，黑帧不被看见
                        revealUntil[w2] = SystemClock.uptimeMillis() + 900;
                        ui.postDelayed(() -> setHint(w2, s), 950);
                    }
                    setHint(w2, s);
                    Log.i(TAG, "槽 " + w2 + " → " + s.describe()
                            + " 画布 " + w + "x" + h + "@" + dpi + "dpi");
                    if (needProj && mp == null) requestConsent();
                });
            }
        }, "pip-attach" + (slot == slotA ? "1" : "2")).start();
    }

    private void redeployIfPossible() {
        // 悬浮桌面改造：悬浮槽模式绝不重部署 —— 这条链绕过 deploySlot 直接
        // attachTo，把画布绑定的高德拉进虚拟屏 = 用户看到的「跳到高德/画布乱」
        if (floatMode()) return;
        for (int i = 1; i <= 2; i++) {
            MirrorSlot s = slotOf(i);
            SurfaceView sv = i == 1 ? svA : svB;
            if (s == null || s.ready() || sv == null) continue;
            if (borrowed == i) continue;              // 批次 C7：借出的槽不归本板重挂
            if (sv.getHolder().getSurface() == null || !sv.getHolder().getSurface().isValid()) continue;
            if (!notEmpty(pkgOf(i))) continue;
            // 批次 X：缺投影授权的槽（私有屏/TRUSTED 直建都失败且没有 token）
            // 别再自动重部署 —— 部署必失败，失败又会 requestConsent，巡检每拍
            // 一次 = 授权弹窗周期性重弹。等用户显式动作（选择器/点画布）再要授权。
            if (s.needsProjection() && projFor(i) == null) continue;
            attachTo(s, sv.getHolder().getSurface(), sv.getWidth(), sv.getHeight());
        }
    }

    /** 保守自愈：解析不出栈结构就跳过，绝不重拉（m12 教训）。应用真缺席（画中画里按了返回）才节流重拉。 */
    private void selfHeal() {
        // 悬浮桌面改造：悬浮槽模式绝不自愈搬应用 —— RootOps.ensureOnDisplay 会把
        // 画布绑定的高德任务搬进虚拟屏/拉起来，悬浮模式下这是「莫名跳高德」的根因
        if (floatMode()) return;
        for (int i = 1; i <= 2; i++) {
            MirrorSlot s = slotOf(i);
            if (s == null || s.displayId() <= 0 || !s.ready()) continue;
            String pkg = pkgOf(i);
            if (pkg == null || pkg.isEmpty()) continue;
            final int slotNo = i;
            final MirrorSlot fs = s;
            new Thread(() -> {
                // 批次 X：先对账屏活性 —— 在后台线程做（teardownVd 拿 LIFE_LOCK，
                // 部署线程持锁做 su 是秒级，主线程同步等它就是 ANR）。屏死而状态
                // 没回滚的话，后面的搬任务全在空转，黑帧没人管。
                if (fs.invalidateIfDead()) {
                    ui.post(PipBoard.this::redeployIfPossible);
                    return;
                }
                String out = RootOps.ensureOnDisplay(act, pkg, fs.displayId());
                if (out != null && out.startsWith(RootOps.DEAD)) {
                    MirrorHost.reviveIfDead(act, slotNo, pkg, fs.displayId());
                } else if (out != null && out.startsWith(RootOps.ABSENT)) {
                    MirrorHost.relaunchIfAbsent(act, slotNo, pkg, fs.displayId());
                }
                if (out != null && !out.isEmpty()) Log.i(TAG, "自愈 槽 " + slotNo + ": " + out);
            }, "pip-heal" + i).start();
        }
    }

    /**
     * 点一下之后的兜底自愈（批次 Z）：网易云这类 singleTask 应用在虚拟屏里跳页时，
     * 新 Activity 常被系统按「默认屏」拉起，整块任务被拉回主屏 —— 画布黑掉、主屏
     * 反被它全屏盖住，用户描述就是「点一下跳主屏」。
     *
     * 为什么要有这条：模块的 setLaunchDisplayId 注入只在模块真被注进目标进程时才生效
     * （框架/作用域任一环没到位就静默失效）；这条走 root 的 am task move-task，不依赖
     * 任何框架，是模块路线的兜底。补两次延时（600ms / 1600ms）：跳页的开窗有几帧延迟，
     * 一次可能扑空。
     */
    /** 节流自愈入口：进入单应用后补两次（600/1600ms），兜住 singleTask 拉回默认屏。 */
    public void healSlotSoon(int which) {
        if (which != 1 && which != 2) return;
        ui.postDelayed(() -> healSlotNow(which), 600);
        ui.postDelayed(() -> healSlotNow(which), 1600);
    }

    private void healSlotNow(int which) {
        MirrorSlot s = slotOf(which);
        if (s == null || s.displayId() <= 0 || !s.ready()) return;
        final String pkg = pkgOf(which);
        if (pkg == null || pkg.isEmpty()) return;
        final MirrorSlot fs = s;
        new Thread(() -> {
            // 批次 X：死屏对账（bg 线程，理由同 selfHeal）→ 回滚重建，
            // 用户点的这一下就有反应，而不是落在黑帧上没声音
            if (fs.invalidateIfDead()) {
                ui.post(PipBoard.this::redeployIfPossible);
                return;
            }
            String out = RootOps.ensureOnDisplay(act, pkg, fs.displayId());
            // 批次 X：点画布 = 显式意图 —— 应用缺席直接重拉（绕节流），
            // 进程被后台杀掉走复活路；此前这条链只记日志，用户点黑画布没反应
            if (out != null && out.startsWith(RootOps.DEAD)) {
                MirrorHost.reviveIfDead(act, which, pkg, fs.displayId());
            } else if (out != null && out.startsWith(RootOps.ABSENT)) {
                MirrorHost.relaunchIfAbsent(act, which, pkg, fs.displayId(), true);
            }
            if (out != null && !out.isEmpty()) Log.i(TAG, "点后自愈 槽 " + which + ": " + out);
            // 批次 CF：frozen 槽搬回后绝不抖动 —— VD 尺寸锁定，窗口随 move-task
            // 自动回原尺寸；一次 resize/密度变化对网易云就是一次重建回首页。
            if (out != null && out.contains("已搬回") && !fs.resizeFrozen()) {
                ui.post(fs::nudgeLayout);
            }
        }, "pip-tap-heal" + which).start();
    }

    /* ---------------- 批次 AF：常驻巡检搬回 ---------------- */

    /**
     * 2.5s 一拍的巡检：singleTask 目标（网易云）在画布内跳页（歌词/封面页）时，
     * 整个任务被系统拉回默认屏 —— tap 自愈只补两次（600/1600ms）可能都扑空，
     * 「跳走」就永久化成「画布黑屏 + 主屏全屏应用」。常驻巡检把它变成
     * 「最多 2.5s 自动搬回」，应用与播放状态都不中断（move-task 不杀进程）。
     *
     * 只搬不拉（ensureOnDisplay 红线不变）：应用真退出走既有缺席重拉路径
     * （relaunchIfAbsent），这里绝不重拉，防虚拟屏里叠出第二个实例。
     */
    private static final long REPIN_MS = 2500;
    private final Runnable repinRun = new Runnable() {
        @Override public void run() {
            // 批次 X：每拍先补一次幂等重挂 —— 屏死亡回滚（invalidate/守护进程
            // 换代）后的重建不必等下一拍，未部署 + 有 Surface + 有绑定才动手，
            // 已部署时是纯判空开销
            ui.post(PipBoard.this::redeployIfPossible);
            new Thread(() -> {
                for (int i = 1; i <= 2; i++) {
                    MirrorSlot s = slotOf(i);
                    if (s == null || s.displayId() <= 0 || !s.ready()) continue;
                    // 屏活性对账：屏没了状态没回滚 → 回滚，交给下一拍顶部的 redeploy
                    if (s.invalidateIfDead()) continue;
                    String pkg = pkgOf(i);
                    if (pkg == null || pkg.isEmpty()) continue;
                    try {
                        String out = RootOps.ensureOnDisplay(act, pkg, s.displayId());
                        if (out != null && out.startsWith(RootOps.DEAD)) {
                            MirrorHost.reviveIfDead(act, i, pkg, s.displayId());
                        }
                        if (out != null && out.contains("已搬回")) {
                            Log.i(TAG, "巡检搬回 槽 " + i + ": " + out);
                            // 批次 CF：frozen 槽搬回后零扰动（见点后自愈同款注释）
                            if (!s.resizeFrozen()) {
                                ui.post(() -> {
                                    s.nudgeLayout();          // 批次 AH：搬回后强制重排铺满
                                    redeployIfPossible();
                                });
                            }
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "巡检 槽 " + i + " 异常: " + t);
                    }
                }
            }, "pip-repin").start();
            // R9（清单）：root 事件监听在线 → 自愈由 BUMP 毫秒级触发，巡检降为
            // 8s 纯兜底拍（防监听通道失联后无人搬回）；离线保持 2.5s 原状。
            ui.postDelayed(this, watching ? 8000 : REPIN_MS);
        }
    };

    /** onResume 启动（幂等）；onDestroy / cancelPending 的 removeCallbacksAndMessages 会摘掉。 */
    public void startRepin() {
        ui.removeCallbacks(repinRun);
        ui.postDelayed(repinRun, REPIN_MS);
    }

    /* ---------------- 批次 AK：root 事件订阅（BUMP 自愈 / ROUTED 刷新） ---------------- */

    /** true = 事件订阅连接活着（自愈由 BUMP 毫秒级触发，巡检降为兜底拍）。 */
    private volatile boolean watching;

    /**
     * 订阅守护进程事件（幂等）。订阅会 fork su，全程后台线程；回调在 watch 线程上，
     * 一律 ui.post 回主线程。空气开关关闭 = 整段跳过（行为与 AJ 一致）。
     */
    public void startWatch() {
        // 已订阅也重走 subscribe：subscribe 是"换 listener 连接复用"的幂等语义，
        // 换肤重建后旧板的回调可能还挂着（detachWatch 的退订是异步线程，可能
        // 抢不过新板），重订一次保证 BUMP 事件进的是当前这块板
        new Thread(() -> {
            // rootBridgeOn 未命中缓存时 exec getprop（fork，秒级）—— 不能在 onResume
            // 主线程读，整段判断随订阅线程走
            if (!Caps.rootBridgeOn()) return;
            boolean ok = PrivClient.subscribe(PipBoard.this::onEvtLine);
            ui.post(() -> watching = ok);
            Log.i(TAG, "事件订阅" + (ok ? "已上线（BUMP 触发自愈）" : "不可用，巡检照旧 2.5s"));
        }, "pip-watch").start();
    }

    /** 事件行派发（watch 线程 → 主线程）。 */
    private void onEvtLine(String line) {
        ui.post(() -> {
            if (line.startsWith(PrivCodec.EVT + " " + PrivCodec.EVT_BUMP)) {
                // 任务栈有变化：复用既有自愈（只搬不拉的护栏全在里面），带节流
                selfHeal();
                return;
            }
            if (line.startsWith(PrivCodec.EVT + " " + PrivCodec.EVT_VDLOST)) {
                // 批次 Y1：守护进程的屏被系统移除 —— 毫秒级回滚重建，不等巡检
                String[] p = line.split(" ");
                int d = p.length > 2 ? parseD(p[2]) : -1;
                if (d > 0) onVdLost(d);
                return;
            }
            if (line.startsWith(PrivCodec.EVT + " " + PrivCodec.EVT_ROUTED)) {
                // 拦截改道完成：pkg 已被重新启动到画布屏 —— 刷新提示 + 补一次自愈
                String[] p = line.split(" ");
                String pkg = p.length > 2 ? p[2] : "";
                String dsp = p.length > 3 ? p[3] : "?";
                Log.i(TAG, "拦截改道 " + pkg + " → 画布 display " + dsp);
                for (int i = 1; i <= 2; i++) {
                    final int slot = i;   // lambda 捕获要求 effectively final
                    MirrorSlot s = slotOf(slot);
                    if (s != null && s.displayId() > 0 && s.displayId() == parseD(dsp)) {
                        healSlotSoon(slot);
                        ui.postDelayed(() -> setHint(slot, s), 1500);
                    }
                }
            }
        });
    }

    private static int parseD(String s) {
        try { return Integer.parseInt(s.trim()); } catch (Throwable t) { return -1; }
    }

    /**
     * 批次 Y1：EVT VDLOST 消费端。哪个槽握着这块已死的屏就把哪个槽回滚
     * （invalidateIfDead 内部有二次探活 + expected-displayId 守卫，不会误拆
     * 在途新屏），随后立刻 redeploy —— 从事件到达（守护进程 onDisplayRemoved）
     * 到重建发令全程毫秒级，黑屏窗口从"最多一个巡检周期"缩到一次部署时长。
     */
    private void onVdLost(int displayId) {
        for (int i = 1; i <= 2; i++) {
            final MirrorSlot s = slotOf(i);
            if (s == null || s.displayId() != displayId) continue;
            Log.w(TAG, "EVT VDLOST d" + displayId + " → 槽 " + i + " 回滚重建");
            new Thread(() -> {
                if (s.invalidateIfDead()) {
                    ui.post(PipBoard.this::redeployIfPossible);
                }
            }, "pip-vdlost" + i).start();
        }
    }

    private boolean notEmpty(String s) { return s != null && !s.isEmpty(); }

    /** 画布实际尺寸缓存（cancelStroke 补 CANCEL 时用同一坐标系）。 */
    private final int[] cvW = new int[3], cvH = new int[3];
    /** 批次 XN5：surfaceChanged 去抖 pending（每槽一个；postDelayed 120ms，
     *  连环回调只留最后一发）。布局风暴期不发任何真实 attach/resize。 */
    private final Runnable[] attachPending = new Runnable[3];
    /** 揭示延迟（批次 AE，学 Vivo MapSurfaceViewHelper 的封面时序）：
     *  surface 刚挂上时应用还没出第一帧，立即撤提示会看见黑/花帧；
     *  hint 多留 900ms 再撤。 */
    private final long[] revealUntil = new long[3];

    private String pkgOf(int which) { return loadPkg(act, which); }

    /** 画布圆角半径：与键条/占位卡同一语言（批次 CI）；驻车页预览窗也引用这一个数（C13）。 */
    static final float CARD_CORNER_DP = 20f;

    /** 视图按 outline 裁圆角（View 自身与子树都会被裁）——实现已经收到 Skin，两处不再各写一遍。 */
    private void roundify(View v) {
        Skin.roundCorners(v, CARD_CORNER_DP);
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                act.getResources().getDisplayMetrics()));
    }

    /* ------------------------- 应用选择 ------------------------- */

    /** 宿主长按/点空态后调它。选完即部署；「清空该槽」拆屏并停掉画中画里的应用。 */
    public static void showPicker(Activity act, int which, PipBoard board) {
        // 用户要求（1023）：「选择画中画应用只显示适配的应用，不适配的默认
        // 不能添加」—— 没进 PipAdapted 名单的 app 挂上画布也是黑屏/尺寸错/
        // 启动被拒（技能问题模型），选它等于给用户找别扭。直接不渲染。
        // 批次 B2：用户拍板加「显示全部应用」开关（pip_show_all_apps，默认关）。
        // 开着时未适配应用也列出，但点击走「跳出桌面」普通启动（不落槽不挂载）。
        List<HomeActivity.AppEntry> all = HomeActivity.loadApps(act);
        List<HomeActivity.AppEntry> apps = new ArrayList<>();
        // 悬浮桌面改造：悬浮槽模式 → 全部应用都可选（槽卡自绘，不渲染应用画面，
        // 不需要适配名单）；虚拟屏模式维持原名单闸门
        boolean fMode = floatModeStatic(act);
        for (HomeActivity.AppEntry e : all) {
            if (fMode || PipAdapted.isAdapted(e.pkg) || PipAdapted.showAllEnabled(act)) apps.add(e);
        }
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(Skin.c(R.color.ground));
        int p = (int) (14 * act.getResources().getDisplayMetrics().density);
        col.setPadding(p, p - 2, p, p - 2);

        TextView title = new TextView(act);
        title.setText("槽 " + (which == 1 ? "A" : "B") + (fMode ? " 选悬浮应用" : " 选应用"));
        title.setTextColor(Skin.c(R.color.text));
        title.setTextSize(16);
        col.addView(title);

        if (apps.isEmpty()) {
            TextView empty = new TextView(act);
            empty.setText("暂无适配的应用\n(已安装的适配应用会显示在这里)");
            empty.setTextColor(0x99FFFFFF);
            empty.setTextSize(13);
            int ep = (int) (14 * act.getResources().getDisplayMetrics().density);
            empty.setPadding(ep, ep, ep, ep);
            col.addView(empty);
        }

        for (HomeActivity.AppEntry e : apps) {
            final boolean adapted = PipAdapted.isAdapted(e.pkg);
            TextView tv = new TextView(act);
            tv.setText(e.label + "   " + e.pkg
                    + (!fMode && !adapted ? "   （未适配 · 点击全屏打开）" : ""));
            tv.setTextColor(!fMode && !adapted ? 0x8DFFFFFF : Skin.c(R.color.text));
            tv.setTextSize(13);
            tv.setPadding(p, p - 4, p, p - 4);
            tv.setBackground(Skin.round(adapted || fMode ? Skin.c(R.color.card) : 0x26FFFFFF, 12f));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = p / 2;
            tv.setLayoutParams(lp);
            tv.setOnClickListener(v -> {
                if (fMode) {
                    // 悬浮桌面改造：选定 = 绑悬浮槽 —— SlotCard 悬浮承载（导航 HUD/
                    // 媒体歌词/通用入口卡），画布只记绑定不部署虚拟屏。
                    // 不看适配名单：槽卡不渲染应用画面，任何应用都能悬浮。
                    savePkg(act, which, e.pkg);
                    bindFloatSlotStatic(act, which, e.pkg);
                    Log.i(TAG, "悬浮槽 " + which + " → " + e.pkg);
                    Toast.makeText(act, e.label + " 已悬浮（槽 " + which + "）",
                            Toast.LENGTH_SHORT).show();
                } else if (!adapted) {
                    // 批次 B2：未适配应用绝不挂画布 —— 跳出桌面普通全屏启动。
                    TaskEngine.launchPublic(act, e.pkg);
                    Toast.makeText(act, "该应用未适配画中画，已全屏打开", Toast.LENGTH_SHORT).show();
                } else {
                    savePkg(act, which, e.pkg);
                    Log.i(TAG, "槽 " + which + " → " + e.pkg);
                    if (board != null) board.deploySlotPublic(which);
                }
                ((Dialog) v.getTag()).dismiss();
            });
            col.addView(tv);
        }

        // 「显示全部应用」开关（批次 B2）：挂列表底部，切换后重开本选择器刷新列表。
        // 默认关 = 老行为只列适配名单；开了未适配的也列出（点击=全屏打开不挂载）。
        final TextView toggle = new TextView(act);
        toggle.setText(PipAdapted.showAllEnabled(act)
                ? "显示全部应用：开（点击关闭）" : "显示全部应用：关（点击开启）");
        toggle.setTextColor(0xFF7FB8E8);
        toggle.setTextSize(12);
        toggle.setPadding(p, p - 2, p, p - 2);
        toggle.setBackground(Skin.round(0x1A7FB8E8, 12f));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
        tlp.topMargin = p;
        toggle.setLayoutParams(tlp);
        toggle.setOnClickListener(v -> {
            boolean now = !PipAdapted.showAllEnabled(act);
            PipAdapted.setShowAll(act, now);
            Log.i(TAG, "显示全部应用 → " + now);
            ((Dialog) v.getTag()).dismiss();
            showPicker(act, which, board);   // 重开一次，列表按新开关重渲染
        });
        col.addView(toggle);

        ScrollView sv = new ScrollView(act);
        sv.addView(col);
        Dialog dlg = new android.app.AlertDialog.Builder(act)
                .setView(sv)
                .setNeutralButton("清空该槽", (d, w) -> {
                    MirrorHost.clear(act, which);
                    // 悬浮桌面改造：悬浮槽绑定同步清（槽卡摘除；savePkg 落 mirror_pkg 空值）
                    if (floatModeStatic(act)) bindFloatSlotStatic(act, which, null);
                    if (board != null) board.updateHintsPublic();
                })
                .setNegativeButton("关闭", null)
                .create();
        // 选择器防遮挡：悬浮窗（地图真画面/槽卡）盖在弹层上面没法选 ——
        // 打开前收起，关掉后恢复贴框
        dlg.setOnShowListener(d -> FloatSlotsService.hideForPicker(act));
        dlg.setOnDismissListener(d -> FloatSlotsService.ensure(act));
        // dialog 建好后挂到每一行上，点完即关
        for (int i = 1; i < col.getChildCount(); i++) col.getChildAt(i).setTag(dlg);
        dlg.show();
    }

    private void openPick(int which) {
        if (host != null) host.onPickApp(which);
    }

    /** 供 showPicker 的「清空该槽」回调刷新提示。 */
    public void updateHintsPublic() { updateHints(); }

    /** 周期自愈入口（HomeActivity tick 调）。 */
    public void selfHealPublic() { selfHeal(); }

    /** 批次 X：槽位绑定包名进程级缓存。pkgOf 在触摸/hint/事件链上高频走，
     *  每次 SharedPreferences 读首调是主线程 IO。写路径全部收口到 savePkg
     *  （MirrorHost.clear 也走它），缓存永远新鲜；进程重启首读回填。 */
    private static final String[] PKG_CACHE = new String[3];

    public static String loadPkg(Context ctx, int which) {
        if (which < 1 || which > 2) return "";
        String c = PKG_CACHE[which];
        if (c != null) return c;
        String v = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString("mirror_pkg" + which, "");
        v = v == null ? "" : v;
        PKG_CACHE[which] = v;
        return v;
    }

    public static void savePkg(Context ctx, int which, String pkg) {
        final String v = pkg == null ? "" : pkg;
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("mirror_pkg" + which, v).apply();
        if (which >= 1 && which <= 2) PKG_CACHE[which] = v;
        // 悬浮版应用（自带悬浮窗）：绑定那一刻拉起 —— 应用自己悬浮出全画面，
        // 海鸥只挂把手；解绑（空包名）不拉。加载器在后台线程，拉起丢主线程。
        if (!v.isEmpty() && SlotCard.isLiveApp(v)) {
            android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
            h.postDelayed(() -> {
                try { AppLaunch.launch(ctx.getApplicationContext(), v); }
                catch (Throwable ignored) {
                }
            }, 400);
        }
        // 批次 XN：槽1 绑定变了 → 导航信源立即重仲裁（navFollowPip 开时切源/启停 AN）。
        if (which == 1) NavSource.onSlotBindingChanged(ctx);
    }

    /**
     * 批次 X：外部路径（配置导入 ConfigPort / 崩溃恢复 CrashGuard）直写了
     * prefs 后调 —— 重新读盘刷新槽位缓存，否则同进程「重启桌面」读到旧绑定。
     */
    public static void refreshPkgCache(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        for (int w = 1; w <= 2; w++) {
            String v = sp.getString("mirror_pkg" + w, "");
            PKG_CACHE[w] = v == null ? "" : v;
        }
        // 批次 XN：配置导入/崩溃恢复路径同样重仲裁（旁路写不走到 savePkg）
        NavSource.onSlotBindingChanged(ctx);
    }
}
