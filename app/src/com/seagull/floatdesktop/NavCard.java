package com.seagull.floatdesktop;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 导航卡片（批次 AN + NB5 双态常驻；批次 D1 空闲态改车速）。
 *
 * 双态：
 *   信息态 —— 导航中：转向图标 + 本段剩余距离 + 路名 + 全程剩余。数据四路并存
 *     （任一来源 30s 内有更新即保持）：高德车机版 a80.k（NB4，字段最全）/
 *     高德手机版 Ucar bs6.a（NB2）/ vivo UCarMapService 归一化（NB）/ 高德车联
 *     官方服务（AN）。
 *   车速态 —— 无导航（构造/清除/超时）：大字车速 + 右侧 OBD 转速/水温。
 *     数据 OBD 优先（真车速），GPS 兜底（`loc.getSpeed()*3.6`），都没给
 *     「-- km/h」。回家的两个按钮在 D1 删除（用户：「不显示回家和公司了」）。
 *
 * 显隐由宿主（PipCardDeck）管：setEnabled 是功能开关、forcedHidden 是系统 PiP、
 * suppressed 是「卡片区正显示别的卡」。三者任一为真整条 GONE，且车速态只在
 * 真正可见时订阅心跳/定位（离卡不留唤醒源）。
 */
public final class NavCard extends LinearLayout implements AmapNavClient.Listener,
        NavInfoReceiver.Listener, AmapProtocolClient.Listener {

    private static final String TAG = "SeagullNavCard";
    /**
     * 信息态保鲜：任一来源超过这么久没更新就回快捷态（导航可能已结束但没收到清除）。
     * 批次 XN3：30s → 12s —— 用户实测「关闭导航了还显示导航信息」，30s 傻站
     * 太久；数据帧周期是秒级（onGuideEnd 6s 确认期是主路径），12s 依然宽松。
     */
    private static final long INFO_STALE_MS = 12_000L;
    /**
     * 批次 XN3：导航结束确认期。onGuideEnd 后这么久没有新数据帧才回落车速态；
     * 期间任何 onGuide/onNavState 帧都取消切换。NB11 当年「半截帧误判 end →
     * 信息/快捷来回闪屏」的正解不是无视 end（那要傻等 30s 保鲜），是确认后再切。
     */
    private static final long END_CONFIRM_MS = 6_000L;

    private final LinearLayout infoMode;   // 信息态容器（turn/mid/total）
    private final LinearLayout quickMode;  // 车速态容器（大字车速 + 右列 OBD）
    private final TextView turn;
    private final TextView dist;
    private final TextView road;
    private final TextView total;
    private final TextView eta;            // XN4：预计到达时间（独立一行，空时 GONE）
    /** XN4：etaText 连续空帧计数（≥5 隐藏 ETA 行，防缺字段帧抖动）。 */
    private int etaEmptyRun;
    private final TextView growBtn;        // NB15：⤢ 拉大/还原（两档字号，持久化）
    private final TextView spdBig;         // D1：车速大字
    private final TextView spdUnit;        // D1：km/h
    private final TextView spdSide;        // D1：右列（转速/水温，或数据来源提示）
    /** NB15：卡片字号档（1.0 标准 / 1.45 大）——用户原话「不能拉伸变大」。 */
    private float scale = 1f;
    /** 批次 V1-②：高度自适应系数（1.0~1.6）。navHost 变高时字号跟着涨，
     *  「画中画2拖大 → 卡片内容撑得满」；基准高以内恒 1.0 不缩字。 */
    private float fit = 1f;
    /** 批次 V1-②：自适应激活锁。只有高度被外部锁定（V1-③ 的 MATCH navHost）
     *  才置真——WRAP 高度由内容决定，激活会形成「字号↑→高度↑→再放大」
     *  正反馈循环（onSizeChanged 自激），此锁就是那口闸。 */
    private boolean heightLocked = false;
    /** 自适应基准：scale=1 时单行内容（字块 + 上下内边距）的自然高度。 */
    private static final float BASE_CONTENT_DP = 64f;
    /** D1：卡片区正显示别的卡时由宿主置真（整条 GONE，且不占心跳/定位）。 */
    private volatile boolean suppressed = false;
    /** 桌面在后台：不取车速（D1 省电，回来立刻恢复）。 */
    private volatile boolean paused = false;
    /** 当前是否处于导航信息态（宿主据此刻强制切卡）。 */
    private volatile boolean navigating = false;
    /** D1：导航态/车速态切换通知（PipCardDeck 用：导航中强制显示本卡）。 */
    public interface OnModeChange { void onMode(boolean navigating); }
    private OnModeChange modeListener;
    private boolean notifiedMode;
    /** D1：1s 心跳消费（只在车速态可见时挂）。 */
    private final Heartbeat.Tick speedTick = t -> renderSpeed();    /** D1：车速态可见时的定位订阅（OBD 没数据才用得上，引用计数与驻车页共用）。 */
    private final LocationHelper.Listener gpsListener = loc -> renderSpeed();
    private boolean gpsHeld;
    private final android.os.Handler ui = new android.os.Handler();
    private final Runnable staleTask = this::showQuick;
    /** 批次 XN：信源门闩回调（必须持有同一实例——方法引用每次求值都出新对象，
     *  add/remove 各写一遍 this::applyNavGate 会摘不掉，页面重建即泄漏）。 */
    private final Runnable gateCb = this::applyNavGate;

    public NavCard(Activity act, LauncherModel model) {
        super(act);
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        // 批次 V1：毛玻璃底 = 与底栏/键条同款 GlassDrawable（80% 透明近黑 +
        // 玻璃描边 + 顶部高光），替换原硬编码 0xE6101418 实底胶囊。
        // 基色沿用底栏恒深口径（文字恒白/黄，亮壁纸下同样读得清）；玻璃度
        // 接 N2 主题包「玻璃」旋钮（model.themeGlass，0~80 → 玻璃 100→20），
        // 设置页调透明度这里生效。不吃 Skin.card：亮色主题下 card 是浅色，
        // 白字会直接瞎。themeGlass=0（关）时按底栏原口径 80 玻璃。
        int glass = 80;
        if (model != null && model.themeGlass > 0) {
            glass = Math.max(20, 100 - model.themeGlass);
        }
        setBackground(new GlassDrawable(12, 0x121216, glass));
        int p = dp(act, 10);
        setPadding(dp(act, 14), p, dp(act, 14), p);
        // NB9 复盘：View 没有 setMaxHeight（TextView 才有）。防撑爆靠
        // pipWeightNav + 宽度 MATCH_PARENT（横不溢→不盖 splitter）——宽度纪律
        // 至今有效。批次 V1-③ 起高度也 MATCH（attachNavCard/addCard 同步改），
        // 卡片吃满 navHost、拖竖 splitter 实时联动，字号由 onSizeChanged
        // 高度自适应（见 fit/heightLocked），不再走「WRAP 按内容高」老口径。

        // NB15：恢复字号档（用户拉大后翻页/重建不回弹）
        try {
            scale = act.getSharedPreferences("seagull", Context.MODE_PRIVATE)
                    .getFloat("navCardScale", 1f);
        } catch (Throwable ignore) {
        }

        turn = new TextView(act);
        turn.setTextColor(0xFFF5C542);          // 转向提示黄：与地图应用的播报色一致
        turn.setGravity(Gravity.CENTER);
        turn.setMinWidth(dp(act, 40));

        LinearLayout mid = new LinearLayout(act);
        mid.setOrientation(VERTICAL);
        mid.setGravity(Gravity.CENTER_VERTICAL);
        dist = new TextView(act);
        dist.setTextColor(Color.WHITE);
        dist.setMaxLines(1);
        road = new TextView(act);
        road.setTextColor(0xCCFFFFFF);
        road.setMaxLines(1);
        // 批次 XN3：路名行超宽不再吞字（用户实测「吞几个字看不见」）——
        // TextView 原生 autosize 均匀缩字号，放不下缩到恰好放下；初始区间
        // 在 applyScale 按档位重设（这里先给占位区间）。
        road.setAutoSizeTextTypeUniformWithConfiguration(10, 15, 1,
                TypedValue.COMPLEX_UNIT_SP);
        mid.addView(dist);
        mid.addView(road);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0, -2, 1f);
        mlp.leftMargin = dp(act, 10);

        total = new TextView(act);
        total.setTextColor(0x99FFFFFF);
        total.setGravity(Gravity.RIGHT);
        total.setMaxLines(1);
        // XN3：次行同样 autosize（ETA 不再因超长被整个丢弃）；区间在 applyScale 重设
        total.setAutoSizeTextTypeUniformWithConfiguration(10, 15, 1,
                TypedValue.COMPLEX_UNIT_SP);

        // 批次 XN4：ETA 独立一行（用户原话「导航信息和预计到达时间不能分两行吗」）
        // ——原先 total 一行塞「全程剩余 · 时间 · ETA」三截，字一多就挤。
        // 右列竖排：total（全程剩余·时间）在上，eta（预计 xx:xx）在下，各自
        // autosize；ETA 空时整行 GONE，不留鬼影行。
        eta = new TextView(act);
        eta.setTextColor(0x99FFFFFF);
        eta.setGravity(Gravity.RIGHT);
        eta.setMaxLines(1);
        eta.setAutoSizeTextTypeUniformWithConfiguration(10, 15, 1,
                TypedValue.COMPLEX_UNIT_SP);
        eta.setVisibility(GONE);
        LinearLayout rightCol = new LinearLayout(act);
        rightCol.setOrientation(VERTICAL);
        rightCol.setGravity(Gravity.CENTER_VERTICAL);
        rightCol.addView(total);
        rightCol.addView(eta);

        // 信息态容器（整体显藏，NavCard 本体只做双态切换）
        infoMode = new LinearLayout(act);
        infoMode.setOrientation(HORIZONTAL);
        infoMode.setGravity(Gravity.CENTER_VERTICAL);
        infoMode.addView(turn);
        infoMode.addView(mid, mlp);
        infoMode.addView(rightCol, new LinearLayout.LayoutParams(-2, -2));
        // NB15：⤢ 拉大/还原 —— 点一下在 标准/大 两档之间切（像画中画拖拽的轻量替身）
        growBtn = new TextView(act);
        growBtn.setTextColor(0x88FFFFFF);
        growBtn.setGravity(Gravity.CENTER);
        growBtn.setPadding(dp(act, 6), 0, dp(act, 2), 0);
        growBtn.setOnClickListener(v -> {
            scale = scale > 1.2f ? 1f : 1.45f;
            try {
                getContext().getSharedPreferences("seagull", Context.MODE_PRIVATE)
                        .edit().putFloat("navCardScale", scale).apply();
            } catch (Throwable ignore) {
            }
            applyScale();
            Toast.makeText(getContext(), scale > 1.2f ? "卡片已拉大" : "卡片已还原", Toast.LENGTH_SHORT).show();
        });
        infoMode.addView(growBtn, new LinearLayout.LayoutParams(-2, -2));
        addView(infoMode, new LinearLayout.LayoutParams(-1, -2));

        // 车速态容器（D1：无导航时显示车速，不再出回家/公司按钮）
        quickMode = new LinearLayout(act);
        quickMode.setOrientation(HORIZONTAL);
        quickMode.setGravity(Gravity.CENTER_VERTICAL);
        spdBig = new TextView(act);
        spdBig.setTextColor(Color.WHITE);
        spdBig.setGravity(Gravity.CENTER_VERTICAL);
        spdBig.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        spdBig.setIncludeFontPadding(false);
        spdBig.setText("--");
        spdUnit = new TextView(act);
        spdUnit.setText("km/h");
        spdUnit.setTextColor(0x99FFFFFF);
        spdUnit.setGravity(Gravity.BOTTOM);
        spdSide = new TextView(act);
        spdSide.setTextColor(0x99FFFFFF);
        spdSide.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        spdSide.setMaxLines(2);
        quickMode.addView(spdBig, new LinearLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(-2, -2);
        ulp.leftMargin = dp(act, 5);
        ulp.bottomMargin = dp(act, 4);
        quickMode.addView(spdUnit, ulp);
        quickMode.addView(new android.view.View(act),
                new LinearLayout.LayoutParams(0, -1, 1f));   // 撑开：右列贴右边
        quickMode.addView(spdSide, new LinearLayout.LayoutParams(-2, -2));
        addView(quickMode, new LinearLayout.LayoutParams(-1, -2));

        applyScale();   // NB15：构造即按恢复的档位排版
        showQuick();   // 构造即快捷态（常驻）
        AmapNavClient client = AmapNavClient.get(act);
        client.addListener(this);
        AmapNavClient.NavState last = client.last();   // 页面重建时立即恢复上一次状态
        if (last != null) onNavState(last);
        // 批次 NC：高德车机版协议通道（主数据源——字段最全，跟车机屏同源）
        AmapProtocolClient.addSink(this);
        // 批次 XN：信源仲裁监听（拨闩立即重估显隐/清残留）
        NavSource.addOnChange(gateCb);
    }

    /** NB15：按当前档位重排全部字号/间距（构造与点击切换共用）。
     *  批次 V1-②：字号 = 用户档位 × 高度自适应系数。基础档上调
     *  （26/20/13 → 30/24/15/17）——「默认的小导航卡片有点太小了」；
     *  fit 系数由 onSizeChanged 按卡片实际高度算（1.0~1.6 封顶）。 */
    private void applyScale() {
        float s = scale * fit;
        turn.setTextSize(30 * s);
        dist.setTextSize(24 * s);
        // XN3：road/total 启用 autosize 后 setTextSize 被忽略——目标字号改为
        // 重设 autosize 区间的 max（min 10sp 兜底）。max=目标字号：短文案按
        // 原字号渲染，超长文案缩到恰好放下；随用户档位/fit 联动。
        int roadMax = Math.max(11, Math.round(15 * s));
        road.setAutoSizeTextTypeUniformWithConfiguration(10, roadMax, 1,
                TypedValue.COMPLEX_UNIT_SP);
        int totalMax = Math.max(11, Math.round(15 * s));
        total.setAutoSizeTextTypeUniformWithConfiguration(10, totalMax, 1,
                TypedValue.COMPLEX_UNIT_SP);
        int etaMax = Math.max(11, Math.round(15 * s));
        eta.setAutoSizeTextTypeUniformWithConfiguration(10, etaMax, 1,
                TypedValue.COMPLEX_UNIT_SP);
        growBtn.setTextSize(17 * s);
        growBtn.setText(scale > 1.2f ? "⤡" : "⤢");
        spdBig.setTextSize(40 * s);
        spdUnit.setTextSize(14 * s);
        spdSide.setTextSize(14 * s);
        int p = dp(getContext(), 12 * s);
        setPadding(dp(getContext(), 14 * s), p, dp(getContext(), 14 * s), p);
        turn.setMinWidth(dp(getContext(), 44 * s));
    }

    /**
     * 批次 V1-②：高度自适应字号（配合 V1-③ 卡片吃满 navHost 后生效）。
     * h 超过基准（scale=1 的自然内容高）才放大，封顶 1.6 防大屏溢出；
     * {@link #heightLocked} 是安全闸：WRAP 高度由内容决定时激活会正反馈
     * 自激（字号↑→高度↑→再放大），只有 MATCH navHost 才允许开。
     * 高度再变化只调 fit 系数，不重建视图——splitter 拖拽高频路径零视图重建。
     */
    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        if (!heightLocked || h <= 0) return;
        float natural = dp(getContext(), BASE_CONTENT_DP * scale) + 1f;
        if (h <= natural) {
            if (fit != 1f) { fit = 1f; applyScale(); }
            return;
        }
        float f = Math.max(1f, Math.min(1.6f, (float) Math.sqrt(h / natural)));
        if (Math.abs(f - fit) >= 0.05f) {   // 死区：防拖 splitter 时字号频跳
            fit = f;
            applyScale();
        }
    }

    /** 批次 V1-③ 接线：宿主改卡片高度口径后调用（置真开自适应 / 置假回 WRAP 保守口径）。 */
    public void setHeightLocked(boolean locked) {
        if (heightLocked == locked) return;
        heightLocked = locked;
        if (!locked && fit != 1f) { fit = 1f; applyScale(); }
    }

    /**
     * 批次 XN：信源门闩重估（NavSource 拨闩时立即调）。
     * 关着的通道若有残留信息态——总开关关（enabled=false 路径）直接回落
     * 车速态；仅切源（门关但信息态还挂着）只重估显隐，等 30s 保鲜超时自然
     * 回落，与「空帧不擦字段」的 NB16 纪律一致，不做破坏性清屏。
     */
    private void applyNavGate() {
        if (NavSource.allowPhone() && NavSource.allowCar()) return;   // legacy 全开
        if (!enabled && navigating) showQuick();
        applyVisibility();
    }

    /** 切信息态（重启 12s 保鲜；XN3：新帧摘掉结束确认）。 */
    private void showInfo() {
        navigating = true;
        ui.removeCallbacks(endConfirm);   // XN3：新数据帧 = 导航还在，取消结束确认
        if (infoMode != null) infoMode.setVisibility(VISIBLE);
        if (quickMode != null) quickMode.setVisibility(GONE);
        ui.removeCallbacks(staleTask);
        ui.postDelayed(staleTask, INFO_STALE_MS);
        applyVisibility();
    }

    /** 切车速态（D1：无导航时显示车速）。 */
    private void showQuick() {
        navigating = false;
        ui.removeCallbacks(staleTask);
        ui.removeCallbacks(endConfirm);   // XN3：态已切，确认定时器作废
        etaEmptyRun = 0;                  // XN4：ETA 行复位（下次导航重新积累）
        if (quickMode != null) quickMode.setVisibility(VISIBLE);
        if (infoMode != null) infoMode.setVisibility(GONE);
        applyVisibility();
    }

    /** 总开关（设置页"导航信息卡片"）：关了即便高德在导航也不显示。 */
    private volatile boolean enabled = true;
    /** 外部强制隐藏（系统 PiP 模式）：为真时导航事件也保持 GONE。 */
    private volatile boolean forcedHidden = false;

    /**
     * 显隐总口径：功能开关 / 系统 PiP / 卡片区正显示别的卡，任一为真就 GONE。
     * 车速态 1s 心跳与定位订阅只在「真正可见」时挂（D1 纪律：离卡不留唤醒源）。
     */
    private void applyVisibility() {
        boolean show = enabled && !forcedHidden && !suppressed && !paused;
        setVisibility(show ? VISIBLE : GONE);
        if (show && !navigating) startSpeed();
        else stopSpeed();
        // 只在态真正翻转时通知宿主（applyVisibility 一帧内可能被连调两次，
        // 无条件回调会让 PipCardDeck.apply 递归多跑几层）
        if (modeListener != null && notifiedMode != navigating) {
            notifiedMode = navigating;
            modeListener.onMode(navigating);
        }
    }

    public void setEnabled(boolean on) {
        enabled = on;
        if (!on) { applyVisibility(); return; }
        AmapNavClient.NavState s = AmapNavClient.get(getContext()).last();   // 打开瞬间立即恢复上一次状态
        if (s != null) onNavState(s); else showQuick();
    }

    /** 系统 PiP 进出时由宿主调用；退出后按最近一次导航状态恢复显隐。 */
    public void setForcedHidden(boolean hide) {
        forcedHidden = hide;
        if (hide) { applyVisibility(); return; }
        AmapNavClient.NavState s = AmapNavClient.get(getContext()).last();
        if (s != null) onNavState(s); else showQuick();
    }

    /** 桌面退后台（PipCardDeck 调用）：只停车速订阅，显隐口径不动。 */
    public void setPaused(boolean on) {
        if (paused == on) return;
        paused = on;
        applyVisibility();
    }

    /** 卡片区正在显示别的卡（PipCardDeck 调用）：整条 GONE，且停掉车速订阅。 */
    public void setSuppressed(boolean on) {
        // 不做「值没变就早退」：暂停/恢复那条路会先把 GONE 落下来，宿主再调一次
        // 同值 suppressed 正是要它把显隐重算回来（applyVisibility 本身幂等）
        suppressed = on;
        applyVisibility();
    }

    /** 当前是否导航信息态（宿主初始化时用来决定先显示哪张卡）。 */
    public boolean isNavigating() {
        return navigating;
    }

    /** 注入态切换监听（PipCardDeck：导航中强制显示本卡，结束后回原卡）。 */
    public void setOnModeChange(OnModeChange l) {
        modeListener = l;
        notifiedMode = navigating;
        if (l != null) l.onMode(navigating);
    }

    /* ------------------------- D1：车速态数据 ------------------------- */

    private void startSpeed() {
        if (quickMode == null || quickMode.getVisibility() != VISIBLE) return;
        Heartbeat.add(speedTick);
        if (!gpsHeld && LocationHelper.hasPermission(getContext())) {
            LocationHelper.acquire(getContext(), gpsListener);   // 引用计数：驻车页同款
            gpsHeld = true;
        }
        renderSpeed();
    }

    private void stopSpeed() {
        Heartbeat.remove(speedTick);
        if (gpsHeld) {
            LocationHelper.release(gpsListener);
            gpsHeld = false;
        }
    }

    /** OBD 优先（真车速）→ GPS 兜底 → 「--」；右列有 OBD 给转速/水温，否则给来源提示。 */
    private void renderSpeed() {
        if (quickMode == null || quickMode.getVisibility() != VISIBLE || getVisibility() != VISIBLE) return;
        ObdEngine.State s = ObdEngine.STATE;
        boolean obdSpeed = s.speedFromObd && !Float.isNaN(s.speedKmh);
        String big = null;
        String src = "";
        if (obdSpeed) {
            big = String.format(java.util.Locale.US, "%.0f", s.speedKmh);
            src = "OBD";
        } else if (LocationHelper.hasPermission(getContext()) && LocationHelper.fresh()) {
            android.location.Location loc = LocationHelper.last();
            if (loc != null) {
                big = String.format(java.util.Locale.US, "%.0f",
                        Math.max(0f, loc.getSpeed() * 3.6f));
                src = "GPS";
            }
        }
        spdBig.setText(big == null ? "--" : big);
        spdSide.setText(sideText(s, src));
    }

    private static String sideText(ObdEngine.State s, String src) {
        boolean rows = s.online && (!Float.isNaN(s.rpm) || !Float.isNaN(s.coolantC));
        if (rows) {
            String rpm = Float.isNaN(s.rpm) ? "转速 --"
                    : String.format(java.util.Locale.US, "%.0f rpm", s.rpm);
            String cool = Float.isNaN(s.coolantC) ? "水温 --"
                    : String.format(java.util.Locale.US, "水温 %.0f°C", s.coolantC);
            return rpm + "\n" + cool;
        }
        if (!src.isEmpty()) return src + " 车速";
        return "无车速数据";
    }

    /** 页面销毁时摘订阅（单例活得比页面久）。 */
    public void detach() {
        AmapNavClient.get(getContext()).removeListener(this);
        AmapProtocolClient.removeSink(this);
        NavSource.removeOnChange(gateCb);   // 批次 XN 同 sink 纪律
        // 批次 XN8 修 P1-4：NavInfoReceiver 是静态 SINKS，onResume 里 addSink 过
        // 的实例必须在这里摘——换肤/整树重建时旧 NavCard 不摘 = 每次重建泄一张
        // 卡（持旧 Activity + 视图树），桌面进程常驻累积放大。onDestroy 只摘当前
        // navCard 引用，重建间隔里的旧实例全靠这里兜底。
        NavInfoReceiver.removeSink(this);
        ui.removeCallbacks(staleTask);
        ui.removeCallbacks(endConfirm);   // XN3：离场摘定时器
        stopSpeed();          // D1：离场摘心跳/定位，别把唤醒源带进墓碑
        modeListener = null;
    }

    /**
     * 批次 NB：三地图归一化导航信息（vivo UCarMapService 通道）。
     * 与 onNavState（高德车联官方服务）两条线并存：车联通了看车联的（字段全），
     * 车联没通但地图在导航（vivo 白名单三手机版）看这条。直接渲染四个 TextView，
     * 不绕 NavState —— 这条线没有速度/全程剩余字段，total 行给 op+where 补充。
     */
    @Override public void onNavInfo(NavInfoReceiver.NavInfo info) {
        if (info == null || !enabled || forcedHidden || !NavSource.allowPhone()) {
            return;   // 空信息不切态（可能车联线的 onNavState 正在显示）；XN：非激活源不放行
        }
        showInfo();
        // 转向指示：高德原味 Icon 优先（NB2），回落 OPERATION 文本映射，再回落 id 映射
        boolean iconShown = false;
        if (info.icon != null) {
            try {
                android.graphics.drawable.Drawable d = info.icon.loadDrawable(getContext());
                if (d != null) {
                    d.setBounds(0, 0, dp(getContext(), 30), dp(getContext(), 30));
                    turn.setCompoundDrawables(null, d, null, null);
                    turn.setText("");
                    iconShown = true;
                }
            } catch (Throwable ignore) {
            }
        }
        if (!iconShown) {
            turn.setCompoundDrawables(null, null, null, null);
            turn.setText(!info.op.isEmpty() ? arrowOfOp(info.op) : arrowOf(info.iconId));
        }
        int m = NavInfoReceiver.parseMeters(info.dist, info.unit);
        // NB16：空值不覆盖 —— vivo hook 通道部分帧（只有 icon 没有 dist/路名）不得
        // 擦掉协议源已填的字段（用户实测「只剩 18公里·19分钟一行」的另一个元凶）
        if (m > 0) {
            dist.setText(fmtDist(m));
        } else if (!info.dist.isEmpty() && !info.unit.isEmpty()) {
            dist.setText(info.dist + info.unit);
        }
        // 路名：TITLE_1 优先；转向瞬间（当前路空）给 op + where
        String name = !info.t1.isEmpty() ? info.t1
                : (!info.op.isEmpty() ? info.op + " " + info.where : info.where);
        if (!name.trim().isEmpty()) {
            road.setText(name.trim());
        }
        String tail = !info.op.isEmpty() ? info.op : "";
        if (!info.where.isEmpty()) tail += (tail.isEmpty() ? "" : " · ") + info.where;
        if (!tail.isEmpty()) total.setText(tail);
    }

    /** 批次 NB5：导航结束回快捷态（回家/公司），不再整条隐藏。 */
    @Override public void onNavClear() {
        showQuick();
    }

    /**
     * 批次 NC：高德车机版协议引导信息（AmapProtocolClient → GuideInfoModel
     * 60 字段）。正常两行导航卡片（模仿腾讯 guide.f 契约）：
     *   主行：转向图标 + 下一段距离（大字）+ 下一道路名
     *   次行：全程剩余距离/时间 · ETA · 限速 · 红绿灯 · 电子眼
     * 文本箭头映射（高德协议 icon 是资源名/url，本地没图——一期文本化，
     * 二期按 icon 名映射本地 drawable）。
     */
    @Override public void onGuide(AmapProtocolClient.Guide g) {
        if (g == null || !enabled || forcedHidden || !NavSource.allowCar()) return;   // XN：非激活源不发到卡
        showInfo();
        // 主行（NB15：对齐官方渲染 —— 反编译 GuideInfoModel_JsonLubeParser +
        // GuideInfoProtocolData 坐实，车机屏渲染的数字其实是 *Auto 现成文案）：
        //   转向箭头 | 距离文案 | 转向词 + 进入路名
        // NB16：三个源（协议/车联/hook）交替推帧、字段互补不全——谁空谁不覆盖，
        // 「空帧擦掉上一帧」就是用户实测「只剩 18公里·19分钟一行」的根因。
        int iconId = g.newIcon != 0 ? g.newIcon : g.icon;
        if (iconId > 0) {
            turn.setText(arrowOf(iconId));
        }
        String word = arrowTextOf(iconId);
        // 距离行（NB17：真实 key segRemainDis/segRemainDisAuto——本段剩余距离，
        // 官方 Parser 第 30/57 行。之前误读 nextSeg*（下下段，常态 0）导致
        // 「即将」和距离空白。官方文案「186米」优先，数字兜底）：
        if (!g.segRemainDisAuto.isEmpty()) {
            dist.setText(g.segRemainDisAuto);
        } else if (g.segRemainDis > 0) {
            dist.setText(fmtDist(g.segRemainDis));   // 官方格式纯距离，不加"后"
        }   // 双空不覆盖——保留上一帧距离
        // 路名回退链：下一道路名 → 当前路名 → 不覆盖
        String roadName = !g.nextRoadName.isEmpty() ? "进入 " + g.nextRoadName
                : (!g.curRoadName.isEmpty() ? g.curRoadName : "");
        if (!roadName.isEmpty() || !word.isEmpty()) {
            road.setText((word.isEmpty() ? "" : word + " ") + roadName);
        }
        // 次行：全程距离 · 时间（XN4 独立一行）；ETA 移到第三行不再硬塞
        StringBuilder sb = new StringBuilder();
        if (!g.routeRemainDistanceAuto.isEmpty()) {
            sb.append(g.routeRemainDistanceAuto);
            if (!g.routeRemainTimeAuto.isEmpty()) sb.append(" · ").append(g.routeRemainTimeAuto);
        } else {
            sb.append(fmtDist(g.routeRemainDis));
            if (g.routeRemainTime > 0) sb.append(" · ").append(fmtTime(g.routeRemainTime));
        }
        if (sb.length() > 0) total.setText(sb.toString());
        // XN4：ETA 独立行——NB16「空帧不擦」的例外：ETA 是易失字段（临近
        // 目的地/改路会消失），空帧立即擦会抖，不擦会鬼影。折中：连续 5 帧
        // 空（≈5s）才隐藏，个别缺字段帧不触发。
        if (!g.etaText.isEmpty()) {
            eta.setText(g.etaText);
            eta.setVisibility(VISIBLE);
            etaEmptyRun = 0;
        } else if (eta.getVisibility() == VISIBLE && ++etaEmptyRun >= 5) {
            eta.setVisibility(GONE);
        }
    }

    /**
     * icon id → 转向词。NB19 全面纠偏 —— 旧表（2/3/4=右转、6/7/8=左转、5/9=掉头）
     * 是 NB12 拍脑袋分的组，与高德真实枚举完全错位，用户实测「左转显示右转」。
     * 权威依据 = 高德官方 AMapNaviIconType（iOS 导航 SDK AMapNaviCommonObj.h
     * 公开枚举，车机版协议 icon 同源 —— 铁证：车机版 GuideInfoProtocolData
     * convertIcon() 把 21/22/24→11、23→12、25/26/28→17、27→18，与本表
     * 11 进入环岛 / 12 驶出环岛 / 17、18 左行环岛逐字吻合）：
     *   1 车图标 | 2 左转 | 3 右转 | 4 左前方 | 5 右前方 | 6 左后方 |
     *   7 右后方 | 8 左转掉头 | 9 直行 | 10 途经点 | 11 进环岛 | 12 出环岛 |
     *   13 服务区 | 14 收费站 | 15 目的地 | 16 隧道 | 17/18 左行环岛 |
     *   19 右转掉头(左行) | 20 顺行 | 29+ 行人通道类
     */
    private static String arrowTextOf(int id) {
        switch (id) {
            case 2: return "左转";
            case 3: return "右转";
            case 4: return "左前方";
            case 5: return "右前方";
            case 6: return "左后方";
            case 7: return "右后方";
            case 8: case 19: return "掉头";
            case 11: case 17: return "进入环岛";
            case 12: case 18: return "驶出环岛";
            case 13: return "服务区";
            case 14: return "收费站";
            case 15: return "到达目的地";
            case 16: return "进入隧道";
            case 1: case 9: case 20: return "直行";
            default: return "";   // 0/1/29+ 无转向词
        }
    }

    /**
     * 批次 XN3：导航结束确认（6s）。收到 onGuideEnd 先不切——车机高德的
     * end 判据是「四个关键字段全空」，导航一收尾就可能在正常帧之前抢发半截
     * 帧（NB11「一闪一闪」的根源）。6s 内没有新帧才确认结束；任何新帧都会
     * 取消确认（showInfo 里统一摘 task）。已退后台时立即确认（看不见就别演）。
     */
    @Override public void onGuideEnd() {
        if (!NavSource.allowCar()) return;   // XN：非激活源（车机通道没被选）不投递结束信号
        if (paused || suppressed || !enabled || forcedHidden) {
            showQuick();
            return;
        }
        ui.removeCallbacks(endConfirm);
        ui.postDelayed(endConfirm, END_CONFIRM_MS);
    }

    /** 批次 XN3：结束确认定时器（onGuideEnd 6s 后执行；新帧到达会摘掉它）。 */
    private final Runnable endConfirm = () -> {
        if (!navigating) return;
        showQuick();
    };

    @Override public void onNavState(AmapNavClient.NavState s) {
        if (s == null || !enabled || forcedHidden) {
            showQuick();   // NB5：导航结束/关开关回快捷态；关开关时 setEnabled 已 GONE
            return;
        }
        if (!NavSource.allowPhone()) return;   // XN：非激活源不放行（不破坏既有态，只不更新）
        showInfo();
        if (s.maneuverId > 0) turn.setText(arrowOf(s.maneuverId));
        // NB16：空值不覆盖（与 onGuide 同纪律——车联源部分帧不得擦掉协议源已填的字段）
        if (s.segmentRemainM > 0) {
            dist.setText(fmtDist(s.segmentRemainM) + (s.speedKph > 0 ? "  " + s.speedKph + "km/h" : ""));
        }
        // 路名优先当前路，转向瞬间（当前路空）给"进入 + 下一路"
        String name = !s.roadName.isEmpty() ? s.roadName
                : (!s.nextRoadName.isEmpty() ? "进入 " + s.nextRoadName : "");
        if (!name.isEmpty()) {
            road.setText(name);
        }
        if (s.routeRemainM > 0 || s.routeRemainS > 0) {
            total.setText(fmtDist(s.routeRemainM) + " · " + fmtTime(s.routeRemainS));
        }
    }

    /**
     * maneuverId → 箭头。NB19：按高德官方 AMapNaviIconType 全表重排
     * （依据与分组论证见 arrowTextOf 注释）——旧表左右完全颠倒。
     * 29+ 行人/通道类无转向语义，一律直行。
     */
    /** OPERATION 文本 → 箭头（高德给中文操作词，比 id 映射准）。 */
    private static String arrowOfOp(String op) {
        if (op == null || op.isEmpty()) return "↑";
        if (op.contains("掉头")) return "⤿";
        if (op.contains("左") && op.contains("转")) return "↰";
        if (op.contains("右") && op.contains("转")) return "↱";
        if (op.contains("靠左")) return "↖";
        if (op.contains("靠右")) return "↗";
        if (op.contains("左")) return "↰";
        if (op.contains("右")) return "↱";
        return "↑";
    }

    private static String arrowOf(int id) {
        switch (id) {
            case 2: return "↰";                          // 左转
            case 3: return "↱";                          // 右转
            case 4: return "↖";                          // 左前方
            case 5: return "↗";                          // 右前方
            case 6: return "↙";                          // 左后方
            case 7: return "↘";                          // 右后方
            case 8: case 19: return "⤿";                 // 掉头
            case 11: case 17: return "↻";                // 进入环岛
            case 12: case 18: return "↺";                // 驶出环岛
            case 13: return "P";                         // 服务区
            case 14: return "▣";                         // 收费站
            case 10: case 15: return "⚑";                // 途经点/目的地
            case 1: case 9: case 20: default: return "↑"; // 直行/顺行/未知
        }
    }

    private static String fmtDist(int m) {
        if (m <= 0) return "现在";
        if (m < 1000) return m + "米";
        return String.format(java.util.Locale.US, "%.1f公里", m / 1000f);
    }

    private static String fmtTime(int sec) {
        if (sec <= 0) return "-";
        if (sec < 3600) return (sec + 59) / 60 + "分钟";
        return sec / 3600 + "小时" + (sec % 3600 + 59) / 60 + "分";
    }

    private static int dp(Context act, float v) {   // NB7: Activity→Context（onNavInfo 里 getContext() 要用）
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                act.getResources().getDisplayMetrics()));
    }
}
