package com.seagull.floatdesktop;

import android.app.Activity;
import android.app.AlertDialog;
import android.appwidget.AppWidgetHost;
import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.os.Environment;
import android.os.StatFs;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 桌面组件层（批次 C17）—— 原来的「壁纸桌面页」退役，这一层整体搬进驻车页当一块图层。
 *
 * 用户原话：「壁纸桌面和驻车页面两个其实保留这个驻车就行了。壁纸桌面删除掉，
 * 然后把那几个重新绑定到驻车不行吗」。
 *
 * 为什么是"搬层"而不是"重写"：这 6 块组件不绑任何页面 —— 它们只是建 View、
 * 读 `model.wallXxx`、挂 `Drag`。改成一个图层，键名一个都不动，老用户的摆位/显隐/字号
 * 原样生效，**没有数据迁移**。页面没了，组件还在。
 *
 * 内容（与原壁纸页完全一致）：
 *  - 时钟块（时间/日期/农历/媒体/歌词）—— 因驻车页自带大时钟，默认关，可在组件管理打开；
 *  - 行车块（车速/海拔航向/行程 + OBD 行）、倒数块、监控块、G值表块；
 *  - 音乐组件（封面/歌名/歌手/歌词/进度/控制，点按进画中画播放器）；
 *  - 第三方小组件层（AppWidgetHost 0x5E59 + `wallWidgetsJson`）—— 全项目**唯一**一套，
 *    驻车页 C16 临时加的那套已随本批删除（id 是绑 host 的，保留老用户这套才不丢组件）。
 *
 * 纪律：
 *  1. 本层不设 clickable / longClickable —— 空白处的长按归宿主 CarHomePage（组件管理），
 *     触摸落在块或小组件上由它们自己的 Drag 处理，落在空白处一律透给宿主。
 *  2. 取数（GPS/传感器/播放器轮询）只在**本页可见**时跑：宿主翻页会调 setActive，
 *     不可见一律摘掉（车机上后台唤醒比桌面本身值钱）。
 *  3. 摆位/缩放/显隐全部沿用原键名，只有 `wallClockEnabled` 在合并升级时被一次性置 false
 *     （避免和驻车页大时钟叠成两个时间，见 LauncherModel 的 deskMerged 迁移）。
 */
public final class DeskBlocks extends FrameLayout {

    /** 小组件 bind 授权回执（HomeActivity.onActivityResult 原样转发进来）。 */
    public static final int REQ_BIND = 0x5E01;

    /** AppWidgetHost 实例 id：本应用专用，与系统其他 host 不冲突即可。 */
    private static final int HOST_ID = 0x5E59;

    private final TextView clock, date, media, lyric;
    /** I2 农历行：日期行下方的 "农历 腊月十九 · 乙巳(蛇)"。 */
    private final TextView lunarRow;
    private final LinearLayout clockBox;
    private final FrameLayout widgetLayer;
    private LauncherModel model;
    private AppWidgetHost host;
    private int pendingBindId;

    /** 选中框 + 右下角缩放把手（选中组件时出现，点空白取消）。 */
    private final View selFrame, selGrip;
    private int selWidgetId = -1;

    /** 双指缩放起始倍率快照。 */
    private float zoomBase = 1f;

    /** H 批次行车块：车速 / 海拔航向 / 行程三行，可拖动缩放，摆位存 model.wallGps*。 */
    private final LinearLayout gpsBox;
    private final TextView gpsBig, gpsMid, gpsTrip;
    private final TextView gpsObd;
    private boolean gpsAttached;

    /** I3 倒计时块：距目标日 N 天；配置（名称/日期）经点按菜单。 */
    private final LinearLayout cdBox;
    private final TextView cdBig, cdSub;

    /** I5 监控块：内存/CPU/存储三行小字，后台线程采样。 */
    private final LinearLayout monBox;
    /** S2 独立播放器块：专注控制（歌曲/来源/歌词/时间/进度/控制键），可换色缩放。 */
    private final LinearLayout playerBox;
    private final ImageView plArt;
    private final TextView plTitle, plSource, plLyric, plTime;
    private final View plFill;
    private final FrameLayout plTrack;
    private final LinearLayout plCtrl;
    private final DockBar.GlyphIconView plPrev, plPlay, plNext;
    private Runnable playerTick;
    private final LinearLayout gBox;
    private final TextView monL1, monL2, monL3;
    private final TextView monL4;
    private final TextView gBig, gSub;

    /** I4 指南针兜底：GPS 航向失联时用加速度计+磁力计方位角补显。 */
    private SensorManager sm;
    private final float[] accV = new float[3], magV = new float[3];
    private boolean accOk, magOk;
    private float sensAz = Float.NaN;
    private long lastSensAt;

    /** 已挂小组件的位置表：id → {x 中点比例, y 顶边比例, s 缩放倍率}。 */
    private final Map<Integer, float[]> widgetPos = new HashMap<>();

    /** 宿主是否把本层摆在了用户眼前（批次 C17：取数只在可见时跑）。 */
    private boolean active;

    public DeskBlocks(Context c, LauncherModel m) {
        super(c);
        this.model = m;
        setBackgroundColor(Color.TRANSPARENT);

        widgetLayer = new FrameLayout(c);
        addView(widgetLayer, new LayoutParams(-1, -1));

        /* 选中框（描边）+ 缩放把手（圆点）：盖在组件上方，点空白处取消选中 */
        selFrame = new View(c);
        GradientDrawable border = new GradientDrawable();
        border.setColor(Color.TRANSPARENT);
        border.setStroke(dp(2), 0xFF8AB4F8);
        border.setCornerRadius(dp(10));
        selFrame.setBackground(border);
        selFrame.setVisibility(GONE);
        addView(selFrame, new LayoutParams(0, 0, Gravity.TOP | Gravity.LEFT));
        selGrip = new View(c);
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(0xFF8AB4F8);
        dot.setStroke(dp(2), 0xFFFFFFFF);
        selGrip.setBackground(dot);
        selGrip.setVisibility(GONE);
        addView(selGrip, new LayoutParams(dp(26), dp(26), Gravity.TOP | Gravity.LEFT));
        selGrip.setOnTouchListener(gripTouch);

        clockBox = new LinearLayout(c);
        clockBox.setOrientation(LinearLayout.VERTICAL);
        clockBox.setGravity(Gravity.CENTER_HORIZONTAL);

        clock = tv(c, 62, R.color.text, true);
        date = tv(c, 16, R.color.text_dim, false);
        lunarRow = tv(c, 15, R.color.text_dim, false);
        media = tv(c, 15, R.color.text, false);
        lyric = tv(c, 14, R.color.text_dim, false);

        clockBox.addView(clock);
        clockBox.addView(date, topMargin(c, 6));
        clockBox.addView(lunarRow, topMargin(c, 4));
        clockBox.addView(media, topMargin(c, 30));
        clockBox.addView(lyric, topMargin(c, 4));
        addView(clockBox, new LayoutParams(-2, -2, Gravity.TOP | Gravity.LEFT));

        // 时钟块：单击弹字号菜单、双指捏合连续缩放、长按/拖动移位置
        clockBox.setOnTouchListener(new Drag(clockBox,
                (dx, dy) -> nudgeClock(dx, dy),
                this::showClockMenu,
                this::showClockMenu,
                this::saveClockPos,
                null,
                () -> zoomBase = model.wallClockScale <= 0 ? 1f : model.wallClockScale,
                f -> {
                    float s = clampf(zoomBase * f, 0.5f, 2.4f);
                    applyClockScale(s);
                    model.wallClockScale = s;
                },
                () -> model.save()));

        // H 批次行车块（车速/海拔航向/行程）：与时钟同套拖动/捏合摆位
        gpsBox = new LinearLayout(c);
        gpsBox.setOrientation(LinearLayout.VERTICAL);
        gpsBox.setGravity(Gravity.CENTER_HORIZONTAL);
        gpsBig = tv(c, 26, R.color.text, true);
        gpsMid = tv(c, 13, R.color.text_dim, false);
        gpsTrip = tv(c, 13, R.color.text_dim, false);
        gpsObd = tv(c, 13, R.color.text_dim, false);   // P3：OBD 转速/水温，离线收起
        gpsBox.addView(gpsBig);
        gpsBox.addView(gpsMid, topMargin(c, 6));
        gpsBox.addView(gpsTrip, topMargin(c, 3));
        gpsObd.setVisibility(GONE);
        gpsBox.addView(gpsObd, topMargin(c, 3));
        gpsBox.setVisibility(GONE);
        addView(gpsBox, new LayoutParams(-2, -2, Gravity.TOP | Gravity.LEFT));
        gpsBox.setOnTouchListener(new Drag(gpsBox,
                (dx, dy) -> nudgeGps(dx, dy),
                this::onGpsTap,
                this::onGpsTap,
                this::saveGpsPos,
                null,
                () -> zoomBase = model.wallGpsScale <= 0 ? 1f : model.wallGpsScale,
                f -> {
                    float s = clampf(zoomBase * f, 0.5f, 2.4f);
                    applyGpsScale(s);
                    model.wallGpsScale = s;
                },
                () -> model.save()));

        // I3 倒计时块：与行车块同套拖动/缩放；配置经点按菜单
        cdBox = new LinearLayout(c);
        cdBox.setOrientation(LinearLayout.VERTICAL);
        cdBox.setGravity(Gravity.CENTER_HORIZONTAL);
        cdBig = tv(c, 26, R.color.text, true);
        cdSub = tv(c, 13, R.color.text_dim, false);
        cdBox.addView(cdBig);
        cdBox.addView(cdSub, topMargin(c, 4));
        cdBox.setVisibility(GONE);
        addView(cdBox, new LayoutParams(-2, -2, Gravity.TOP | Gravity.LEFT));
        cdBox.setOnTouchListener(new Drag(cdBox,
                (dx, dy) -> nudgeBlock(cdBox, dx, dy),
                this::onCdTap,
                this::onCdTap,
                () -> saveBlockPos(cdBox, pos -> {
                    model.wallCdX = pos[0]; model.wallCdY = pos[1];
                }),
                null,
                () -> zoomBase = model.wallCdScale <= 0 ? 1f : model.wallCdScale,
                f -> {
                    float s = clampf(zoomBase * f, 0.5f, 2.4f);
                    applyCdScale(s);
                    model.wallCdScale = s;
                },
                () -> model.save()));

        // I5 监控块：内存/CPU/存储三行；默认关，时钟块菜单开
        monBox = new LinearLayout(c);
        monBox.setOrientation(LinearLayout.VERTICAL);
        monBox.setGravity(Gravity.CENTER_HORIZONTAL);
        monL1 = tv(c, 13, R.color.text_dim, false);
        monL2 = tv(c, 13, R.color.text_dim, false);
        monL3 = tv(c, 13, R.color.text_dim, false);
        monL4 = tv(c, 13, R.color.text_dim, false);   // P3：OBD 电压，离线收起
        monBox.addView(monL1);
        monBox.addView(monL2, topMargin(c, 3));
        monBox.addView(monL3, topMargin(c, 3));
        monL4.setVisibility(GONE);
        monBox.addView(monL4, topMargin(c, 3));
        monBox.setVisibility(GONE);
        addView(monBox, new LayoutParams(-2, -2, Gravity.TOP | Gravity.LEFT));
        monBox.setOnTouchListener(new Drag(monBox,
                (dx, dy) -> nudgeBlock(monBox, dx, dy),
                this::showMonMenu,
                this::showMonMenu,
                () -> saveBlockPos(monBox, pos -> {
                    model.wallMonX = pos[0]; model.wallMonY = pos[1];
                }),
                null,
                () -> zoomBase = model.wallMonScale <= 0 ? 1f : model.wallMonScale,
                f -> {
                    float s = clampf(zoomBase * f, 0.5f, 2.4f);
                    applyMonScale(s);
                    model.wallMonScale = s;
                },
                () -> model.save()));

        /* ---------------- 音乐组件（批次 C16 起是桌面唯一一块音乐卡） ----------------
         * 用户先说「不要和本地音乐组件弄在一起，要单独摘出来」，本批就把 M5 那块
         * 本地队列块整块删了：桌面只剩这一张，数据源只认系统媒体会话
         * （MediaListenerService.snap / Lyrics），点按进画中画的播放器，不是本地曲库。
         * 结构：row0[封面 110dp(点=playPause) + 列[歌名 22sp / 歌手·来源 15sp]]
         *       + 歌词 16sp 走马灯 + 时间 13sp + 进度条 + ⏮⏯⏭ 46dp。
         * 空态显示「未在播放」，控制键保留可按（切歌后立刻有数据）。
         * 换色 = PlayerSkin 单色方案（文本/控制键/进度填充同色）。
         */
        playerBox = new LinearLayout(c);
        playerBox.setOrientation(LinearLayout.VERTICAL);
        playerBox.setBackground(Skin.round(0x66000000, 18));
        playerBox.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout plRow0 = new LinearLayout(c);
        plRow0.setOrientation(LinearLayout.HORIZONTAL);
        plRow0.setGravity(android.view.Gravity.CENTER_VERTICAL);
        plArt = new ImageView(c);
        plArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Skin.roundCorners(plArt, 12);      // 批次 C16：封面圆角，和画布/预览窗同一套形状口径
        plArt.setOnClickListener(v -> MediaListenerService.playPause(controlTarget()));
        plRow0.addView(plArt, new LayoutParams(dp(110), dp(110)));
        LinearLayout plCol = new LinearLayout(c);
        plCol.setOrientation(LinearLayout.VERTICAL);
        plTitle = tv(c, 22, R.color.leaf, true);
        plTitle.setSingleLine(true);
        plTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        plSource = tv(c, 15, R.color.text_dim, false);
        plSource.setSingleLine(true);
        plSource.setEllipsize(android.text.TextUtils.TruncateAt.END);
        plCol.addView(plTitle);
        plCol.addView(plSource, topMargin(c, 2));
        LinearLayout.LayoutParams pcp = new LinearLayout.LayoutParams(-2, -2);
        pcp.leftMargin = dp(8);
        plRow0.addView(plCol, pcp);
        // 批次 MB 大卡：歌词行走马灯（超长自动滚）
        plLyric = tv(c, 16, R.color.text_dim, false);
        plLyric.setSingleLine(true);
        plLyric.setEllipsize(android.text.TextUtils.TruncateAt.MARQUEE);
        plLyric.setMarqueeRepeatLimit(-1);
        plLyric.setHorizontallyScrolling(true);
        plLyric.setSelected(true);
        plTime = tv(c, 13, R.color.text_dim, true);
        LinearLayout.LayoutParams ptlp = new LinearLayout.LayoutParams(-1, -2);
        ptlp.topMargin = dp(4);
        plTime.setLayoutParams(ptlp);
        plTrack = new FrameLayout(c);
        plTrack.setBackground(Skin.round(PlayerSkin.trackBg(), 3));
        plFill = new View(c);
        plTrack.addView(plFill, new LayoutParams(0, dp(5)));
        plTrack.setVisibility(GONE);
        plCtrl = new LinearLayout(c);
        plCtrl.setOrientation(LinearLayout.HORIZONTAL);
        plCtrl.setGravity(android.view.Gravity.CENTER);
        plPrev = new DockBar.GlyphIconView(c, DockBar.G_PREV).scale(0.74f);
        plPrev.setContentDescription("上一曲");
        plPrev.setOnClickListener(v -> MediaListenerService.control(controlTarget(), "prev"));
        plPlay = new DockBar.GlyphIconView(c, DockBar.G_PAUSE).scale(0.74f);
        plPlay.setContentDescription("播放/暂停");
        plPlay.setOnClickListener(v -> MediaListenerService.control(controlTarget(), "playpause"));
        plNext = new DockBar.GlyphIconView(c, DockBar.G_NEXT).scale(0.74f);
        plNext.setContentDescription("下一曲");
        plNext.setOnClickListener(v -> MediaListenerService.control(controlTarget(), "next"));
        LinearLayout.LayoutParams pkp = new LinearLayout.LayoutParams(dp(46), dp(46));
        pkp.rightMargin = dp(14);
        plCtrl.addView(plPrev, pkp);
        plCtrl.addView(plPlay, pkp);
        plCtrl.addView(plNext, pkp);
        playerBox.addView(plRow0);
        playerBox.addView(plLyric, topMargin(c, 4));
        playerBox.addView(plTime);
        LinearLayout.LayoutParams ptKlp = new LinearLayout.LayoutParams(-1, dp(3));
        ptKlp.topMargin = dp(3);
        playerBox.addView(plTrack, ptKlp);
        playerBox.addView(plCtrl, topMargin(c, 6));
        playerBox.setVisibility(GONE);
        addView(playerBox, new LayoutParams(dp(180), -2, Gravity.TOP | Gravity.LEFT));
        playerBox.setOnTouchListener(new Drag(playerBox,
                (dx, dy) -> nudgeBlock(playerBox, dx, dy),
                this::openPlayerPip,        // 批次 C16：点按 = 进画中画的播放器（不是本地曲库）
                this::showPlayerMenu,
                () -> saveBlockPos(playerBox, pos -> {
                    model.wallPlayerX = pos[0]; model.wallPlayerY = pos[1];
                }),
                null,
                () -> zoomBase = model.wallPlayerScale <= 0 ? 1f : model.wallPlayerScale,
                f -> {
                    float s = clampf(zoomBase * f, 0.5f, 2.4f);
                    applyPlayerScale(s);
                    model.wallPlayerScale = s;
                },
                () -> model.save()));
        // S2 自驱 tick：块可见时 1s 刷新（时间/进度/播放态），onAttached 启 onDetached 停
        playerTick = new Runnable() {
            @Override public void run() {
                if (active && model.wallPlayerEnabled && playerBox.getVisibility() == VISIBLE) {
                    refreshPlayerBlock();
                    postDelayed(this, 1000L);
                }
            }
        };
        applyPlayerColor(model.wallPlayerColor);

        // N3 G值表块：当前 G（低通）+ 峰值；点按菜单，长按总菜单
        gBox = new LinearLayout(c);
        gBox.setOrientation(LinearLayout.VERTICAL);
        gBox.setGravity(Gravity.CENTER_HORIZONTAL);
        gBig = tv(c, 26, R.color.leaf, true);
        gSub = tv(c, 13, R.color.text_dim, false);
        gBox.addView(gBig);
        gBox.addView(gSub, topMargin(c, 3));
        gBox.setVisibility(GONE);
        addView(gBox, new LayoutParams(-2, -2, Gravity.TOP | Gravity.LEFT));
        gBox.setOnTouchListener(new Drag(gBox,
                (dx, dy) -> nudgeBlock(gBox, dx, dy),
                this::showGMenu,
                this::showMonMenu,
                () -> saveBlockPos(gBox, pos -> {
                    model.wallGx = pos[0]; model.wallGy = pos[1];
                }),
                null,
                () -> zoomBase = model.wallGScale <= 0 ? 1f : model.wallGScale,
                f -> {
                    float s = clampf(zoomBase * f, 0.5f, 2.4f);
                    applyGScale(s);
                    model.wallGScale = s;
                },
                () -> model.save()));

        // 批次 C17：本层不再自己吃空白（从前是"页"，现在是一层）。空白长按归宿主，
        // 空白轻点也不该被这层吞掉 —— 底栏点按掀起、翻页都还要用。
        applyClock();
        applyGps();
        applyCd();
        applyMon();
        applyG();
        loadWidgets();
        tick();
    }

    /* ------------------------- 时钟块：位置与字号 ------------------------- */

    /** 时钟块默认：水平居中（x=中点比例），顶部 13%（y=顶边比例）。 */
    private void applyClock() {
        clockBox.setVisibility(model.wallClockEnabled ? VISIBLE : GONE);   // Q：组件管理可藏
        applyClockScale(model.wallClockScale <= 0 ? 1f : model.wallClockScale);
    }

    /** Q 批次：块显隐清单（含时钟块），点行切换（S2 扩到七块）。 */
    private void manageBlocksDialog() {
        // 批次 C16：音乐块（本地队列视角）退役 —— 桌面只留一块音乐组件（播放器块），
        // 用户要的是"歌词 / 封面 / 歌手 / 歌名"的媒体卡，不是本地曲库的另一份入口
        String[] keys = {"clock", "gps", "cd", "mon", "g", "player"};
        String[] labels = {"时钟块", "行车块", "倒数块", "监控块", "G值表块",
                "音乐组件（封面 / 歌名 / 歌手 / 歌词 / 进度）"};
        boolean[] on = {model.wallClockEnabled, model.wallGpsEnabled, model.wallCdEnabled,
                model.wallMonEnabled, model.wallGEnabled, model.wallPlayerEnabled};
        String[] items = new String[keys.length];
        for (int i = 0; i < keys.length; i++) {
            items[i] = labels[i] + (on[i] ? "（已显示）" : "（已隐藏）");
        }
        new AlertDialog.Builder(getContext())
                .setTitle("组件管理（点行切换显隐）")
                .setItems(items, (d, w) -> {
                    d.dismiss();
                    if (keys[w].equals("clock")) {
                        model.wallClockEnabled = !model.wallClockEnabled;
                        model.save();
                        applyClock();
                        return;
                    }
                    switch (keys[w]) {
                        case "gps": model.wallGpsEnabled = !model.wallGpsEnabled; break;
                        case "cd": model.wallCdEnabled = !model.wallCdEnabled; break;
                        case "mon": model.wallMonEnabled = !model.wallMonEnabled; break;
                        case "g": model.wallGEnabled = !model.wallGEnabled; break;
                        case "player": model.wallPlayerEnabled = !model.wallPlayerEnabled; break;
                        default: break;
                    }
                    model.save();
                    refreshGpsBlock();
                    refreshCdBlock();
                    refreshMonBlock();
                    refreshGBlock();
                    refreshPlayerBlock();
                })
                .setNegativeButton("完成", null)
                .show();
    }

    /** 应用倍率并摆位。摆位必须等重测后做：直接用旧 measuredWidth 会把放大后的
     *  右半截 clamp 出屏幕外（真机反馈「时间只显示前半段」就是它）。 */
    private void applyClockScale(float s) {
        clock.setTextSize(62 * s);
        date.setTextSize(16 * s);
        media.setTextSize(15 * s);
        lyric.setTextSize(14 * s);
        restackClockBox(s);
        clockBox.post(this::placeClockBox);
    }

    /** 字号变了行距跟着等比缩，视觉重心不变。 */
    private void restackClockBox(float s) {
        LinearLayout.LayoutParams lp;
        lp = (LinearLayout.LayoutParams) date.getLayoutParams(); lp.topMargin = dp(6 * s); date.setLayoutParams(lp);
        lp = (LinearLayout.LayoutParams) lunarRow.getLayoutParams(); lp.topMargin = dp(4 * s); lunarRow.setLayoutParams(lp);
        lp = (LinearLayout.LayoutParams) media.getLayoutParams(); lp.topMargin = dp(30 * s); media.setLayoutParams(lp);
        lp = (LinearLayout.LayoutParams) lyric.getLayoutParams(); lp.topMargin = dp(4 * s); lyric.setLayoutParams(lp);
    }

    /** 按比例摆位：x = 块中点在页宽里的比例，y = 块顶边在页高里的比例。 */
    private void placeClockBox() {
        // 时钟每秒 tick 都走到这里 —— BlockPlace.apply 内部就是「先比较后赋值」
        //（审计 M5：位置没变不碰 setLayoutParams，省一整轮 requestLayout + measure + layout）
        BlockPlace.apply(clockBox, getWidth(), getHeight(),
                model.wallClockX, model.wallClockY, dp(8));
    }

    private void nudgeClock(float dx, float dy) {
        BlockPlace.shiftBy(clockBox, getWidth(), getHeight(), dx, dy, dp(8));
    }

    private void saveClockPos() {
        float[] r = BlockPlace.ratiosOf(clockBox, getWidth(), getHeight());
        if (r == null) return;
        model.wallClockX = r[0];
        model.wallClockY = r[1];
        model.save();
    }

    private void showClockMenu() {
        // 隐藏掉的块在这里找回（时钟块菜单 = 壁纸块的总开关位）
        java.util.List<String> show = new ArrayList<>();
        if (!model.wallGpsEnabled) show.add("显示行车块");
        if (!model.wallCdEnabled) show.add("显示倒数块");
        if (!model.wallMonEnabled) show.add("显示监控块");
        if (!model.wallGEnabled) show.add("显示G值块");
        if (!model.wallPlayerEnabled) show.add("显示音乐组件");
        String[] sizes = {"小", "标准", "大", "特大"};
        String[] more = {"组件管理…", "隐藏时钟块"};
        String[] opts = new String[sizes.length + show.size() + more.length];
        for (int i = 0; i < sizes.length; i++) opts[i] = sizes[i];
        for (int i = 0; i < show.size(); i++) opts[sizes.length + i] = show.get(i);
        for (int i = 0; i < more.length; i++) {
            opts[sizes.length + show.size() + i] = more[i];
        }
        new AlertDialog.Builder(getContext())
                .setTitle("时间日期大小（按住拖动可移位置）")
                .setItems(opts, (d, w) -> {
                    String cmd = opts[w];
                    if (cmd.equals("组件管理…")) { manageBlocksDialog(); return; }
                    if (cmd.equals("隐藏时钟块")) {
                        model.wallClockEnabled = false;
                        model.save();
                        applyClock();
                        return;
                    }
                    if (w < sizes.length) {
                        model.wallClockScale = w == 0 ? 0.7f : w == 1 ? 1f : w == 2 ? 1.3f : 1.6f;
                        applyClock();
                    } else {
                        if (cmd.equals("显示行车块")) model.wallGpsEnabled = true;
                        else if (cmd.equals("显示倒数块")) model.wallCdEnabled = true;
                        else if (cmd.equals("显示监控块")) model.wallMonEnabled = true;
                        else if (cmd.equals("显示G值块")) model.wallGEnabled = true;
                        else if (cmd.equals("显示音乐组件")) model.wallPlayerEnabled = true;
                        refreshGpsBlock();
                        refreshCdBlock();
                        refreshMonBlock();
                        refreshGBlock();
                        refreshPlayerBlock();
                    }
                    model.save();
                })
                .show();
    }

    /* ------------------------- 行车块（H 批次 GPS 管线） ------------------------- */

    /** 行车块默认：左下（x=16%，y=74%），与时钟（顶部居中）错开。 */
    private void applyGps() {
        applyGpsScale(model.wallGpsScale <= 0 ? 1f : model.wallGpsScale);
    }

    private void applyGpsScale(float s) {
        gpsBig.setTextSize(26 * s);
        gpsMid.setTextSize(13 * s);
        gpsTrip.setTextSize(13 * s);
        LinearLayout.LayoutParams lp;
        lp = (LinearLayout.LayoutParams) gpsMid.getLayoutParams(); lp.topMargin = dp(6 * s); gpsMid.setLayoutParams(lp);
        lp = (LinearLayout.LayoutParams) gpsTrip.getLayoutParams(); lp.topMargin = dp(3 * s); gpsTrip.setLayoutParams(lp);
        gpsBox.post(this::placeGpsBox);
    }

    private void placeGpsBox() {
        BlockPlace.apply(gpsBox, getWidth(), getHeight(),
                model.wallGpsX, model.wallGpsY, dp(8));
    }

    private void nudgeGps(float dx, float dy) {
        BlockPlace.shiftBy(gpsBox, getWidth(), getHeight(), dx, dy, dp(8));
    }

    private void saveGpsPos() {
        float[] r = BlockPlace.ratiosOf(gpsBox, getWidth(), getHeight());
        if (r == null) return;
        model.wallGpsX = r[0];
        model.wallGpsY = r[1];
        model.save();
    }

    /** 无权限时点按 = 申请权限；有权限时点按 = 大小/清零/隐藏菜单。 */
    private void onGpsTap() {
        if (!model.wallGpsEnabled) return;
        if (!LocationHelper.hasPermission(getContext())) {
            if (getContext() instanceof Activity) LocationHelper.request((Activity) getContext());
            return;
        }
        showGpsMenu();
    }

    private void showGpsMenu() {
        new AlertDialog.Builder(getContext())
                .setTitle("行车信息（按住拖动可移位置）")
                .setItems(new String[]{"小", "标准", "大", "特大", "清零本次行程", "隐藏行车块"},
                        (d, w) -> {
                            if (w <= 3) {
                                model.wallGpsScale = w == 0 ? 0.7f : w == 1 ? 1f : w == 2 ? 1.3f : 1.6f;
                                applyGpsScale(model.wallGpsScale);
                            } else if (w == 4) {
                                LocationHelper.resetTrip();
                                updateGpsRows(LocationHelper.last());
                            } else {
                                model.wallGpsEnabled = false;
                                refreshGpsBlock();
                            }
                            model.save();
                        })
                .show();
    }

    /**
     * 可见性仲裁（每次 attach / 权限回执 / 开关切换走这里）：
     *  关 = 整块 GONE 并退订；无权限 = 只留「点按开启定位」提示行；
     *  有权限 = VISIBLE 并订阅 1s 更新（首个定位事件前显示 "--"）。
     */
    public void refreshGpsBlock() {
        if (!active) {
            // 不可见：只把可见性摆对，绝不订阅定位/传感器（批次 C17 纪律 2）
            if (gpsAttached) { LocationHelper.release(gpsListener); gpsAttached = false; }
            gpsBox.setVisibility(model.wallGpsEnabled ? VISIBLE : GONE);
            return;
        }
        if (!model.wallGpsEnabled) {
            if (gpsAttached) { LocationHelper.release(gpsListener); gpsAttached = false; }
            gpsBox.setVisibility(GONE);
            return;
        }
        if (LocationHelper.hasPermission(getContext())) {
            gpsBox.setVisibility(VISIBLE);
            gpsMid.setVisibility(VISIBLE);
            gpsTrip.setVisibility(VISIBLE);
            if (!gpsAttached) {
                LocationHelper.acquire(getContext(), gpsListener);
                gpsAttached = true;
            }
            startSensors();
            updateGpsRows(LocationHelper.last());
        } else {
            if (gpsAttached) { LocationHelper.release(gpsListener); gpsAttached = false; }
            gpsBox.setVisibility(VISIBLE);
            gpsBig.setText("点按开启定位");
            gpsMid.setVisibility(GONE);
            gpsTrip.setVisibility(GONE);
        }
    }

    private final LocationHelper.Listener gpsListener = this::updateGpsRows;

    /** 1s 定位事件原位 setText（审计 M4 纪律：事件驱动单行刷新，不整树重建）。 */
    private void updateGpsRows(Location loc) {
        if (gpsBox == null || gpsBox.getVisibility() != VISIBLE) return;
        refreshObdRows();
        if (!LocationHelper.hasPermission(getContext())) return;
        if (loc == null || !LocationHelper.fresh()) {
            if (!obdBigOverridden()) {
                gpsBig.setText("-- km/h");
                gpsMid.setText("海拔 -- · 航向 --");
            }
        } else if (!obdBigOverridden()) {
            float kmh = Math.max(0f, loc.getSpeed() * 3.6f);
            gpsBig.setText(String.format(java.util.Locale.US, "%.0f km/h", kmh));
            float brg = loc.getBearing();
            gpsMid.setText(String.format(java.util.Locale.US, "海拔 %.0f m · 航向 %s",
                    loc.getAltitude(), bearingLabel(brg)));
        }
        long sec = LocationHelper.tripSeconds();
        String dur = sec >= 3600
                ? String.format(java.util.Locale.US, "%d小时%02d分钟", sec / 3600, (sec % 3600) / 60)
                : String.format(java.util.Locale.US, "%d分钟", sec / 60);
        gpsTrip.setText(String.format(java.util.Locale.US, "行程 %.1f km · %s",
                LocationHelper.tripKm(), dur));
    }

    /** OBD 车速有效时覆盖 gpsBig；无效回落 GPS 估算。 */
    private boolean obdBigOverridden() {
        ObdEngine.State s = ObdEngine.STATE;
        if (!s.speedFromObd || Float.isNaN(s.speedKmh)) return false;
        gpsBig.setText(String.format(java.util.Locale.US, "%.0f km/h OBD", s.speedKmh));
        return true;
    }

    /** OBD 转速/水温行：在线有值显示，离线/失效收起（行车块回落纯 GPS 三行）。 */
    private void refreshObdRows() {
        if (gpsObd == null) return;
        ObdEngine.State s = ObdEngine.STATE;
        if (s.online && (!Float.isNaN(s.rpm) || !Float.isNaN(s.coolantC))) {
            gpsObd.setVisibility(VISIBLE);
            gpsObd.setText(String.format(java.util.Locale.US, "%s  %s",
                    Float.isNaN(s.rpm) ? "转速 --"
                            : String.format(java.util.Locale.US, "%.0f rpm", s.rpm),
                    Float.isNaN(s.coolantC) ? "水温 --"
                            : String.format(java.util.Locale.US, "水温 %.0f°C", s.coolantC)));
        } else {
            gpsObd.setVisibility(GONE);
        }
        // 无定位权限分支也吃 OBD 数据：块缩着时只更新 gpsBig/obd 行
        if (!LocationHelper.hasPermission(getContext()) && s.online) {
            if (s.speedFromObd && !Float.isNaN(s.speedKmh)) {
                gpsBig.setText(String.format(java.util.Locale.US, "%.0f km/h OBD", s.speedKmh));
            }
            refreshObdRowsVisibility();
        }
    }

    private void refreshObdRowsVisibility() {
        if (gpsObd == null) return;
        ObdEngine.State s = ObdEngine.STATE;
        gpsObd.setVisibility(s.online && (!Float.isNaN(s.rpm) || !Float.isNaN(s.coolantC))
                ? VISIBLE : GONE);
    }

    /** P3 监控块电压行：OBD 在线且电压有效才出现，否则收起不留空行。 */
    private void refreshMonVolt() {
        if (monL4 == null) return;
        ObdEngine.State s = ObdEngine.STATE;
        if (s.online && !Float.isNaN(s.voltageV)) {
            monL4.setVisibility(VISIBLE);
            monL4.setText(String.format(java.util.Locale.US, "电瓶 %.1f V", s.voltageV));
        } else {
            monL4.setVisibility(GONE);
        }
    }

    /** 航向角转八方位（负角取模；NaN = 无航向）。 */
    private static String bearingLabel(float deg) {
        if (Float.isNaN(deg)) return "--";
        String[] dirs = {"北", "东北", "东", "东南", "南", "西南", "西", "西北"};
        return dirs[Math.round(deg / 45f) & 7];
    }

    /* ------------------------- 块级通用：摆位/拖动/落盘 ------------------------- */

    /* 摆位算法本体在批次 C12 抽进 BlockPlace（驻车页四块共用同一口径），这里只留本页的调用。 */

    private void placeBlock(View box, float xRatio, float yRatio) {
        BlockPlace.apply(box, getWidth(), getHeight(), xRatio, yRatio, dp(8));
    }

    private void nudgeBlock(View box, float dx, float dy) {
        BlockPlace.shiftBy(box, getWidth(), getHeight(), dx, dy, dp(8));
    }

    private void saveBlockPos(View box, java.util.function.Consumer<float[]> put) {
        float[] r = BlockPlace.ratiosOf(box, getWidth(), getHeight());
        if (r == null) return;
        put.accept(r);
        model.save();
    }

    /* ------------------------- I3 倒计时块 ------------------------- */

    private void applyCd() {
        applyCdScale(model.wallCdScale <= 0 ? 1f : model.wallCdScale);
    }

    private void applyCdScale(float s) {
        cdBig.setTextSize(26 * s);
        cdSub.setTextSize(13 * s);
        cdBox.post(() -> placeBlock(cdBox, model.wallCdX, model.wallCdY));
    }

    /** 无配置时块显示设置提示，点按直接进配置。 */
    public void refreshCdBlock() {
        if (!model.wallCdEnabled) { cdBox.setVisibility(GONE); return; }
        cdBox.setVisibility(VISIBLE);
        cdSub.setVisibility(VISIBLE);
        updateCdRows();
    }

    private void onCdTap() {
        if (!model.wallCdEnabled) return;
        if (model.cdTarget.isEmpty()) { editCdDate(); return; }
        showCdMenu();
    }

    private void showCdMenu() {
        new AlertDialog.Builder(getContext())
                .setTitle("倒数日（按住拖动可移位置）")
                .setItems(new String[]{"改名称", "改日期", "小", "标准", "大", "特大", "隐藏"},
                        (d, w) -> {
                            if (w == 0) editCdLabel();
                            else if (w == 1) editCdDate();
                            else if (w <= 5) {
                                model.wallCdScale = w == 2 ? 0.7f : w == 3 ? 1f : w == 4 ? 1.3f : 1.6f;
                                applyCdScale(model.wallCdScale);
                            } else {
                                model.wallCdEnabled = false;
                                refreshCdBlock();
                            }
                            model.save();
                        })
                .show();
    }

    private void editCdLabel() {
        askText("倒数日名称", model.cdLabel.isEmpty() ? "回家" : model.cdLabel, v -> {
            model.cdLabel = v;
            model.save();
            updateCdRows();
        });
    }

    private void editCdDate() {
        askText("目标日（yyyy-MM-dd）", model.cdTarget, v -> {
            long days = cdDays(v);
            if (days == Long.MIN_VALUE) {
                Toast.makeText(getContext(), "日期格式不对，示例 2026-10-01", Toast.LENGTH_SHORT).show();
                return;
            }
            model.cdTarget = v;
            if (model.cdLabel.isEmpty()) model.cdLabel = "目标日";
            model.save();
            updateCdRows();
        });
    }

    /** 目标日距今天数（按本地零点差）；解析失败返回 Long.MIN_VALUE。 */
    private static long cdDays(String ymd) {
        try {
            String[] p = ymd.trim().split("-");
            if (p.length != 3) return Long.MIN_VALUE;
            int y = Integer.parseInt(p[0]), m = Integer.parseInt(p[1]), d = Integer.parseInt(p[2]);
            if (y < 1970 || y > 2200 || m < 1 || m > 12 || d < 1 || d > 31) return Long.MIN_VALUE;
            java.util.Calendar t = java.util.Calendar.getInstance();
            t.clear();
            t.set(y, m - 1, d, 0, 0, 0);
            java.util.Calendar now = java.util.Calendar.getInstance();
            now.set(java.util.Calendar.HOUR_OF_DAY, 0);
            now.set(java.util.Calendar.MINUTE, 0);
            now.set(java.util.Calendar.SECOND, 0);
            now.set(java.util.Calendar.MILLISECOND, 0);
            return (t.getTimeInMillis() - now.getTimeInMillis()) / 86_400_000L;
        } catch (Throwable t) {
            return Long.MIN_VALUE;
        }
    }

    private void updateCdRows() {
        if (cdBox.getVisibility() != VISIBLE) return;
        if (model.cdTarget.isEmpty()) {
            cdBig.setText("点按设置");
            cdSub.setText("倒数日");
            return;
        }
        long days = cdDays(model.cdTarget);
        if (days == Long.MIN_VALUE) {
            cdBig.setText("日期有误");
            cdSub.setText("点按重设");
            return;
        }
        if (days > 0) cdBig.setText(days + " 天");
        else if (days == 0) cdBig.setText("就是今天");
        else cdBig.setText("已过 " + (-days) + " 天");
        cdSub.setText(model.cdLabel.isEmpty() ? model.cdTarget : model.cdLabel + " · " + model.cdTarget);
    }

    /* ------------------------- I5 监控块 ------------------------- */

    private void applyMon() {
        applyMonScale(model.wallMonScale <= 0 ? 1f : model.wallMonScale);
    }

    private void applyMonScale(float s) {
        monL1.setTextSize(13 * s);
        monL2.setTextSize(13 * s);
        monL3.setTextSize(13 * s);
        monL4.setTextSize(13 * s);
        monBox.post(() -> placeBlock(monBox, model.wallMonX, model.wallMonY));
    }

    public void refreshMonBlock() {
        if (!model.wallMonEnabled) { monBox.setVisibility(GONE); return; }
        monBox.setVisibility(VISIBLE);
        refreshMonRows();
    }

    private void showMonMenu() {
        new AlertDialog.Builder(getContext())
                .setTitle("系统监控（按住拖动可移位置）")
                .setItems(new String[]{"小", "标准", "大", "特大", "隐藏"}, (d, w) -> {
                    if (w <= 3) {
                        model.wallMonScale = w == 0 ? 0.7f : w == 1 ? 1f : w == 2 ? 1.3f : 1.6f;
                        applyMonScale(model.wallMonScale);
                    } else {
                        model.wallMonEnabled = false;
                        refreshMonBlock();
                    }
                    model.save();
                })
                .show();
    }

    /* ------------- S2 独立播放器块（第七块，可换色缩放） ------------- */

    /** 尺寸：文本与卡片宽度按 s 缩放（封面与控制键是视觉锚点，固定不缩）。 */
    private void applyPlayerScale(float s) {
        plTitle.setTextSize(22 * s);
        plSource.setTextSize(15 * s);
        plLyric.setTextSize(16 * s);
        plTime.setTextSize(13 * s);
        LayoutParams lp = (LayoutParams) playerBox.getLayoutParams();
        int w = Math.round(dp(180) * s);
        if (lp.width != w) {
            lp.width = w;
            playerBox.setLayoutParams(lp);
        }
        playerBox.post(() -> placeBlock(playerBox, model.wallPlayerX, model.wallPlayerY));
    }

    /**
     * 点按音乐组件 = 进画中画的播放器（批次 C16）。
     * 「画中画」在本仓库指主页那两块画布：把正在出声的那个 app 送进槽位并铺满，
     * 用户看到的就是播放器自己的界面 —— 不是本地曲库 MusicActivity。
     */
    private void openPlayerPip() {
        Context c = getContext();
        if (c instanceof HomeActivity) {
            ((HomeActivity) c).openPlayingInPip();
            return;
        }
        Toast.makeText(c, "只能从桌面进入画中画播放器", Toast.LENGTH_SHORT).show();
    }

    /** 换色：单色方案——文本/控制键/进度填充同色，进度槽恒透明白。 */
    private void applyPlayerColor(int idx) {
        int col = PlayerSkin.color(idx);
        plTitle.setTextColor(col);
        plSource.setTextColor(col);
        plLyric.setTextColor(col);
        plTime.setTextColor(col);
        plPrev.tint(col);
        plPlay.tint(col);
        plNext.tint(col);
        plFill.setBackground(Skin.round(col, 5));
    }

    /** 块刷新：会话数据源（MediaListenerService.snap，本地/蓝牙/落雪通吃）。 */
    /** 挂载哪个播放器就控制哪个（批次 MB）：画布槽位上的音乐包，无则当前会话。 */
    private String controlTarget() {
        for (int slot : new int[]{1, 2}) {
            try {
                String p = PipBoard.loadPkg(getContext(), slot);
                if (p != null && MediaListenerService.isMusicPkg(p)) return p;
            } catch (Throwable ignored) {
            }
        }
        MediaListenerService.Snap s = MediaListenerService.snap();
        return s == null ? null : s.pkg;
    }

    public void refreshPlayerBlock() {
        if (!model.wallPlayerEnabled) {
            playerBox.setVisibility(GONE);
            if (playerTick != null) removeCallbacks(playerTick);
            return;
        }
        playerBox.setVisibility(VISIBLE);
        // 批次 C16 顺手修的：以前只有改倍率时才 placeBlock，首次显示永远落在左上角
        playerBox.post(() -> placeBlock(playerBox, model.wallPlayerX, model.wallPlayerY));
        MediaListenerService.Snap s = MediaListenerService.snap();
        boolean has = s != null && s.pkg != null && !s.pkg.isEmpty();
        if (has) {
            plTitle.setText(s.title != null && !s.title.isEmpty() ? s.title : "未知曲目");
            plSource.setText(s.artist != null && !s.artist.isEmpty() ? s.artist : s.pkg);
            plPlay.setKind(MediaListenerService.playing(controlTarget())
                    ? DockBar.G_PAUSE : DockBar.G_PLAY);
        } else {
            plTitle.setText("未在播放");
            plSource.setText("手机 / 蓝牙 / 本地音乐");
        }
        // 批次 B5：多行歌词 —— 行数走设置 lyricLines（0=自动，播放器大卡封顶 3 行
        // 防挤爆进度条；显式 1~5 原样尊重）。单行保持原走马灯，多行整窗展示。
        // 批次 XN8 接线 mediaCardLines：原「媒体卡片行数」滑杆 1-6 从未接进任何
        // 渲染（FEATURE-MATRIX 10.14 一直标 🟡）。现在把它当**媒体块上限行数**：
        // lyricLines=自动时 wantLines=mediaCardLines（1-6），显式 lyricLines 优先。
        int wantLines = model.lyricLines > 0 ? model.lyricLines
                : Math.max(1, Math.min(6, model.mediaCardLines));
        String[] lw = Lyrics.window(getContext(), model, wantLines);
        StringBuilder lsb = new StringBuilder();
        if (lw != null) {
            for (String l : lw) {
                if (l == null) continue;
                String t = l.trim();
                if (t.isEmpty()) continue;
                if (lsb.length() > 0) lsb.append('\n');
                lsb.append(t);
            }
        }
        if (lsb.length() == 0 || lsb.indexOf("\n") < 0) {
            plLyric.setSingleLine(true);
            plLyric.setEllipsize(android.text.TextUtils.TruncateAt.MARQUEE);
            plLyric.setHorizontallyScrolling(true);
            plLyric.setSelected(true);
        } else {
            plLyric.setSingleLine(false);
            plLyric.setEllipsize(null);
            plLyric.setHorizontallyScrolling(false);
            plLyric.setSelected(false);
            plLyric.setMaxLines(wantLines);
        }
        plLyric.setText(lsb.toString());
        // 封面：活动会话元数据 → CoverCache；本地音乐走 MusicService 艺术
        Bitmap art = null;
        android.media.session.MediaController mc = Lyrics.activeController(getContext());
        if (has && mc != null && mc.getMetadata() != null) {
            art = CoverCache.get(s.title == null ? "" : s.title,
                    s.artist == null ? "" : s.artist, mc.getMetadata());
        }
        if (art == null && has) art = MusicService.currentArt();
        if (art != null && !art.isRecycled()) {
            plArt.setImageBitmap(art);
            plArt.setVisibility(VISIBLE);
        } else {
            plArt.setImageBitmap(null);
            plArt.setVisibility(GONE);
        }
        // 时间 + 进度：布局完成后按槽宽填充（DockBar.mediaTick 同款）
        long dur = MediaListenerService.mediaDurMs();
        long pos = MediaListenerService.mediaPosMs();
        if (dur > 0 && pos >= 0) {
            plTime.setVisibility(VISIBLE);
            plTime.setText(PlayerSkin.fmtMs(pos) + " / " + PlayerSkin.fmtMs(dur));
            plTrack.setVisibility(VISIBLE);
            final float f = Math.max(0f, Math.min(1f, pos / (float) dur));
            plTrack.post(() -> {
                int w = plTrack.getWidth();
                if (w > 0) plFill.setLayoutParams(
                        new LayoutParams((int) (w * f), dp(3)));
            });
        } else {
            plTime.setVisibility(GONE);
            plTrack.setVisibility(GONE);
        }
    }

    /** 长按菜单：尺寸四档 + 换色 + 隐藏。 */
    private void showPlayerMenu() {
        new AlertDialog.Builder(getContext())
                .setTitle("音乐组件（按住拖动可移位置 · 双指捏合缩放）")
                .setItems(new String[]{"小", "标准", "大", "特大", "换颜色…", "隐藏"}, (d, w) -> {
                    if (w <= 3) {
                        model.wallPlayerScale = w == 0 ? 0.7f : w == 1 ? 1f : w == 2 ? 1.3f : 1.6f;
                        applyPlayerScale(model.wallPlayerScale);
                    } else if (w == 4) {
                        showPlayerColorDialog();
                        return;
                    } else {
                        model.wallPlayerEnabled = false;
                        refreshPlayerBlock();
                    }
                    model.save();
                })
                .show();
    }

    /** 换色单选：PlayerSkin 六预设，选中即刷。 */
    private void showPlayerColorDialog() {
        new AlertDialog.Builder(getContext())
                .setTitle("播放器颜色")
                .setSingleChoiceItems(PlayerSkin.NAMES, model.wallPlayerColor,
                        (d, w) -> {
                            model.wallPlayerColor = w;
                            applyPlayerColor(w);
                            model.save();
                            d.dismiss();
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    /* ---------------- N3 G值表块（加速度计，零权限） ---------------- */

    private void applyG() {
        applyGScale(model.wallGScale <= 0 ? 1f : model.wallGScale);
    }

    private void applyGScale(float s) {
        gBig.setTextSize(26 * s);
        gSub.setTextSize(13 * s);
        gBox.post(() -> placeBlock(gBox, model.wallGx, model.wallGy));
    }

    public void refreshGBlock() {
        if (!model.wallGEnabled) {
            gBox.setVisibility(GONE);
            // 传感器只有 G 块/行车块两个消费方：都不需要了就摘，别空转耗电
            if (!model.wallGpsEnabled || !LocationHelper.hasPermission(getContext())) stopSensors();
            return;
        }
        gBox.setVisibility(VISIBLE);
        if (active) startSensors();
        gBig.setText(gNow < 0 ? "-- G" : String.format(java.util.Locale.US, "%.2f G", gNow));
        gSub.setText(gPeak < 0 ? "等待数据 · 点按菜单" : String.format(java.util.Locale.US, "峰值 %.2f G · 点按菜单", gPeak));
    }

    private void showGMenu() {
        new AlertDialog.Builder(getContext())
                .setTitle("G值表（按住拖动可移位置）")
                .setItems(new String[]{"小", "标准", "大", "特大", "清零峰值", "隐藏"}, (d, w) -> {
                    if (w <= 3) {
                        model.wallGScale = w == 0 ? 0.7f : w == 1 ? 1f : w == 2 ? 1.3f : 1.6f;
                        applyGScale(model.wallGScale);
                    } else if (w == 4) {
                        gPeak = -1f;
                        refreshGBlock();
                    } else {
                        model.wallGEnabled = false;
                        refreshGBlock();
                    }
                    model.save();
                })
                .show();
    }

    /** 加速度计事件驱动（SENS 延迟 ~60Hz）；低通后写行，150ms 节流。 */
    private void updateG(float[] v, long now) {
        if (gBox.getVisibility() != VISIBLE) return;
        if (now - lastGAt < 150) return;
        lastGAt = now;
        float mag = (float) Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]) / 9.80665f;
        gNow = gNow < 0 ? mag : gNow + (mag - gNow) * 0.2f;
        if (gNow > gPeak) gPeak = gNow;
        String big = String.format(java.util.Locale.US, "%.2f G", gNow);
        if (!big.equals(gBig.getText().toString())) gBig.setText(big);
        String sub = String.format(java.util.Locale.US, "峰值 %.2f G · 点按菜单", gPeak);
        if (!sub.equals(gSub.getText().toString())) gSub.setText(sub);
    }

    private float gNow = -1f;      // 低通后的当前 G，-1 = 尚无数据
    private float gPeak = -1f;     // 本次会话峰值
    private long lastGAt;

    /**
     * 采样走后台线程：cpuPct 内部有 120ms sleep（SysOps L2 注释明确提示
     * 调用方放后台线程），tick 在 UI 线程上，直接调会卡帧。
     */
    private void refreshMonRows() {
        final Context ctx = getContext();
        new Thread(() -> {
            String l1 = "--", l2 = "--", l3 = "--";
            try {
                android.app.ActivityManager am = (android.app.ActivityManager)
                        ctx.getSystemService(Context.ACTIVITY_SERVICE);
                android.app.ActivityManager.MemoryInfo mi =
                        new android.app.ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                l1 = String.format(java.util.Locale.US, "内存 %dM / %dM",
                        mi.availMem / (1024 * 1024), mi.totalMem / (1024 * 1024));
            } catch (Throwable ignore) { }
            try { l2 = "CPU " + SysOps.cpuPct(); } catch (Throwable ignore) { }
            try {
                StatFs st = new StatFs(Environment.getDataDirectory().getPath());
                l3 = String.format(java.util.Locale.US, "存储 %.0fG / %.0fG",
                        st.getAvailableBytes() / 1e9, st.getTotalBytes() / 1e9);
            } catch (Throwable ignore) { }
            final String f1 = l1, f2 = l2, f3 = l3;
            uiPost(() -> {
                if (monBox.getVisibility() != VISIBLE) return;
                monL1.setText(f1);
                monL2.setText(f2);
                monL3.setText(f3);
            });
        }, "SeagullMon").start();
    }

    /* ------------------------- I4 指南针兜底（传感器） ------------------------- */

    private void startSensors() {
        if (sm != null) return;
        try {
            SensorManager m = (SensorManager) getContext()
                    .getSystemService(Context.SENSOR_SERVICE);
            Sensor a = m.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            if (a == null) return;   // N3 起加速度计单独够用；没有就整组静默降级
            sm = m;
            sm.registerListener(sensL, a, SensorManager.SENSOR_DELAY_UI);
            Sensor g = m.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD);
            if (g != null) sm.registerListener(sensL, g, SensorManager.SENSOR_DELAY_UI);
            // 车机无磁力计很常见：指南针兜底自动失效（accOk&&magOk 门），G值块照常工作
        } catch (Throwable t) {
            sm = null;
        }
    }

    private void stopSensors() {
        if (sm == null) return;
        try { sm.unregisterListener(sensL); } catch (Throwable ignore) { }
        sm = null;
        accOk = false;
        magOk = false;
        sensAz = Float.NaN;
    }

    private final SensorEventListener sensL = new SensorEventListener() {
        @Override public void onSensorChanged(SensorEvent e) {
            if (e.values == null || e.values.length < 3) return;
            if (e.sensor.getType() == Sensor.TYPE_ACCELEROMETER) {
                System.arraycopy(e.values, 0, accV, 0, 3);
                accOk = true;
                updateG(e.values, SystemClock.elapsedRealtime());
            } else if (e.sensor.getType() == Sensor.TYPE_MAGNETIC_FIELD) {
                System.arraycopy(e.values, 0, magV, 0, 3);
                magOk = true;
            }
            long now = SystemClock.elapsedRealtime();
            if (!accOk || !magOk || now - lastSensAt < 500) return;
            lastSensAt = now;
            float[] r = new float[9], out = new float[9], v = new float[3];
            if (!SensorManager.getRotationMatrix(r, null, accV, magV)) return;
            // 车机固定横屏：把屏幕坐标系转 90°，否则方位角偏 90°
            SensorManager.remapCoordinateSystem(r, SensorManager.AXIS_Y,
                    SensorManager.AXIS_MINUS_X, out);
            SensorManager.getOrientation(out, v);
            float az = (float) Math.toDegrees(v[0]);
            if (az < 0) az += 360f;
            // 低通平滑：磁力计原始值抖得厉害
            sensAz = Float.isNaN(sensAz) ? az : sensAz + shortestArc(sensAz, az) * 0.35f;
            if (sensAz < 0) sensAz += 360f;
            if (sensAz >= 360f) sensAz -= 360f;
            // 只有 GPS 航向失联时才补显（块可见 + 有权限才写）
            Location loc = LocationHelper.last();
            if (gpsBox.getVisibility() != VISIBLE
                    || !LocationHelper.hasPermission(getContext())) return;
            if (loc == null || !LocationHelper.fresh()) {
                gpsMid.setText(String.format(java.util.Locale.US, "海拔 -- · 航向 %s %.0f°",
                        bearingLabel(sensAz), sensAz));
            }
        }

        @Override public void onAccuracyChanged(Sensor s, int accuracy) { }
    };

    /** a→b 的最短角差（±180 内），供指数平滑用。 */
    private static float shortestArc(float a, float b) {
        float d = (b - a) % 360f;
        if (d > 180f) d -= 360f;
        if (d < -180f) d += 360f;
        return d;
    }

    /* ------------------------- 通用小件 ------------------------- */

    private void askText(String title, String cur, java.util.function.Consumer<String> ok) {
        final android.widget.EditText et = new android.widget.EditText(getContext());
        et.setText(cur);
        et.setSelection(et.getText().length());
        new AlertDialog.Builder(getContext())
                .setTitle(title)
                .setView(et)
                .setPositiveButton("确定", (d, w) -> ok.accept(et.getText().toString().trim()))
                .setNegativeButton("取消", null)
                .show();
    }

    private void uiPost(Runnable r) { post(r); }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (w <= 0 || h <= 0) return;
        clockBox.post(this::placeClockBox);
        gpsBox.post(this::placeGpsBox);
        cdBox.post(() -> placeBlock(cdBox, model.wallCdX, model.wallCdY));
        monBox.post(() -> placeBlock(monBox, model.wallMonX, model.wallMonY));
        gBox.post(() -> placeBlock(gBox, model.wallGx, model.wallGy));
        for (Integer wid : new ArrayList<>(widgetPos.keySet())) refitWidget(wid);
    }

    /**
     * 尺寸+位置一次校正：组件实际大小按 provider 的 minWidth/minHeight 重算
     *（首帧前页面没量完，曾按 80dp 下限兜底），摆位按记录比例居中回位。
     */
    private void refitWidget(int id) {
        View v = findWidget(id);
        float[] pos = widgetPos.get(id);
        if (v == null || pos == null || getWidth() <= 0 || getHeight() <= 0) return;
        try {
            AppWidgetProviderInfo info =
                    AppWidgetManager.getInstance(getContext()).getAppWidgetInfo(id);
            if (info != null) {
                float s = pos.length > 2 && pos[2] > 0 ? pos[2] : 1f;
                int w = sizeDim(info.minWidth, s, getWidth(), 80);
                int h = sizeDim(info.minHeight, s, getHeight(), 60);
                LayoutParams lp = (LayoutParams) v.getLayoutParams();
                if (lp.width != w || lp.height != h) {
                    lp.width = w;
                    lp.height = h;
                    v.setLayoutParams(lp);
                }
            }
        } catch (Throwable ignore) {}
        // 改尺寸要等重新量完再摆（否则 measuredWidth 还是旧值，居中会偏）
        v.post(() -> {
            float[] p2 = widgetPos.get(id);
            if (p2 != null) placeWidget(v, p2[0], p2[1]);
        });
    }

    /* ------------------------- 小组件（AppWidgetHost） ------------------------- */

    private AppWidgetHost host() {
        if (host == null) {
            host = new AppWidgetHost(getContext().getApplicationContext(), HOST_ID);
        }
        return host;
    }

    /** 宿主「添加小组件」入口：列出本机全部小组件，挑一个绑进来。 */
    public void showAddWidget() {
        AppWidgetManager awm = AppWidgetManager.getInstance(getContext());
        List<AppWidgetProviderInfo> all = awm.getInstalledProviders();
        final List<AppWidgetProviderInfo> picks = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (AppWidgetProviderInfo p : all) {
            if (p.provider == null) continue;
            String label;
            try {
                // 用 label 字段：stub 的 loadLabel() 返回类型与真机 framework 不一致，
                // 调用点描述符对不上会在真机抛 NoSuchMethodError（字段签名两边一致）
                label = p.label;
            } catch (Throwable t) {
                label = p.provider.getShortClassName();
            }
            if (label == null || label.trim().isEmpty()) label = p.provider.flattenToShortString();
            picks.add(p);
            names.add(label);
        }
        if (picks.isEmpty()) {
            android.widget.Toast.makeText(getContext(), "这台设备没有可用的小组件",
                    android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(getContext())
                .setTitle("添加小组件")
                .setItems(names.toArray(new String[0]), (d, w) -> bindTo(picks.get(w)))
                .show();
    }

    /** 分配 id → 直接绑（默认桌面免弹窗）；要授权就丢给系统 bind 页。 */
    private void bindTo(AppWidgetProviderInfo info) {
        try {
            final int id = host().allocateAppWidgetId();
            AppWidgetManager awm = AppWidgetManager.getInstance(getContext());
            if (awm.bindAppWidgetIdIfAllowed(id, info.provider)) {
                attachWidget(id, 0.5f, 0.42f, 1f);
                return;
            }
            pendingBindId = id;
            Intent i = new Intent(AppWidgetManager.ACTION_APPWIDGET_BIND);
            i.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id);
            i.putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider);
            ((Activity) getContext()).startActivityForResult(i, REQ_BIND);
        } catch (Throwable t) {
            android.widget.Toast.makeText(getContext(), "添加失败：" + t,
                    android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    /** HomeActivity.onActivityResult 转发进来的 bind 授权回执。 */
    public void onActivityResult(int req, int res, Intent data) {
        if (req != REQ_BIND || pendingBindId <= 0) return;
        int id = pendingBindId;
        pendingBindId = 0;
        if (res != Activity.RESULT_OK) {
            host().deleteAppWidgetId(id);
            return;
        }
        attachWidget(id, 0.5f, 0.42f, 1f);
    }

    /** 建 host 视图挂上墙：位置/倍率按记录（或默认中上），点选后可直接拖、把手缩放。 */
    private void attachWidget(final int id, float x, float y, float s) {
        try {
            AppWidgetManager awm = AppWidgetManager.getInstance(getContext());
            AppWidgetProviderInfo info = awm.getAppWidgetInfo(id);
            if (info == null) { host().deleteAppWidgetId(id); return; }
            AppWidgetHostView hv = host().createView((Activity) getContext(), id, info);
            float sc = s <= 0 ? 1f : s;
            int w = sizeDim(info.minWidth, sc, getWidth(), 80);
            int h = sizeDim(info.minHeight, sc, getHeight(), 60);
            widgetLayer.addView(hv, new LayoutParams(w, h, Gravity.TOP | Gravity.LEFT));
            widgetPos.put(id, new float[]{x, y, sc});
            placeWidget(hv, x, y);
            hv.setOnTouchListener(new Drag(hv,
                    (dx, dy) -> nudgeWidget(hv, id, dx, dy),
                    () -> selectWidget(id),
                    () -> showWidgetMenu(id),
                    this::persistWidgets,
                    () -> selWidgetId == id));
            persistWidgets();
            // 首帧前尺寸/位置都是近似值（页面还没量完），布局完成后按 provider 重算一次
            hv.post(() -> refitWidget(id));
        } catch (Throwable t) {
            android.widget.Toast.makeText(getContext(), "小组件挂载失败：" + t,
                    android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    /** 组件边长：provider 基准 × 缩放倍率，夹在 [minDp, 页宽/高 - 16dp]。 */
    private int sizeDim(float base, float s, int page, float minDp) {
        float d = getResources().getDisplayMetrics().density;
        int v = Math.round(base * d * s);
        return Math.max(Math.round(minDp * d), Math.min(v, Math.max(0, page - dp(16))));
    }

    private void placeWidget(View v, float x, float y) {
        BlockPlace.apply(v, getWidth(), getHeight(), x, y, dp(8));
    }

    private void nudgeWidget(View v, int id, float dx, float dy) {
        int w = getWidth(), h = getHeight();
        BlockPlace.shiftBy(v, w, h, dx, dy, dp(8));
        float[] pos = widgetPos.get(id);
        float[] r = BlockPlace.ratiosOf(v, w, h);
        if (pos != null && r != null) {
            pos[0] = r[0];
            pos[1] = r[1];
        }
        if (selWidgetId == id) syncSelFrame(v);
    }

    private void showWidgetMenu(final int id) {
        new AlertDialog.Builder(getContext())
                .setTitle("小组件")
                .setItems(new String[]{"重置大小", "移除小组件"}, (d, w) -> {
                    if (w == 0) {
                        float[] pos = widgetPos.get(id);
                        if (pos != null && pos.length > 2) pos[2] = 1f;
                        refitWidget(id);
                        persistWidgets();
                    } else {
                        if (selWidgetId == id) deselectWidget();
                        View v = findWidget(id);
                        if (v != null) widgetLayer.removeView(v);
                        widgetPos.remove(id);
                        try { host().deleteAppWidgetId(id); } catch (Throwable ignore) {}
                        persistWidgets();
                    }
                })
                .show();
    }

    private View findWidget(int id) {
        for (int i = 0; i < widgetLayer.getChildCount(); i++) {
            View v = widgetLayer.getChildAt(i);
            if (v instanceof AppWidgetHostView
                    && ((AppWidgetHostView) v).getAppWidgetId() == id) return v;
        }
        return null;
    }

    /** 开机/回来时按记录重建（编解码在 WidgetStore，纯函数、有 24 项自检兜着）。 */
    private void loadWidgets() {
        Map<Integer, float[]> saved = WidgetStore.decode(model.wallWidgetsJson);
        for (Map.Entry<Integer, float[]> e : saved.entrySet()) {
            int id = e.getKey();
            if (widgetPos.containsKey(id)) continue;
            AppWidgetManager awm = AppWidgetManager.getInstance(getContext());
            if (awm.getAppWidgetInfo(id) == null) {
                try { host().deleteAppWidgetId(id); } catch (Throwable ignore) {}
                continue;
            }
            float[] p = e.getValue();
            attachWidget(id, p[0], p[1], p.length > 2 ? p[2] : 1f);
        }
    }

    private void persistWidgets() {
        try {
            model.wallWidgetsJson = WidgetStore.encode(widgetPos);
            model.save();
        } catch (Throwable ignore) {}
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        // 批次 C17：挂上窗口只代表「树活着」，不代表用户在看着 —— 取数仍由 setActive 决定
        try { host().startListening(); } catch (Throwable ignore) { }
        if (active) feed();
        else syncBlocks();
    }

    /**
     * 可见性驱动（批次 C17 纪律 2）：宿主翻页时调用，不可见就摘掉一切周期取数。
     * 幂等 —— 同一状态重复调用不重新订阅。
     */
    public void setActive(boolean on) {
        if (active == on) return;
        active = on;
        if (on) {
            feed();
            tick();
        } else {
            if (gpsAttached) { LocationHelper.release(gpsListener); gpsAttached = false; }
            stopSensors();
            if (playerTick != null) removeCallbacks(playerTick);
            deselectWidget();     // 离页时选中框/把手不该留着，回来时会自己重建
        }
    }

    /** 可见时的取数总闸：显隐先归位，再按开关订阅定位/传感器与播放器轮询。 */
    private void feed() {
        syncBlocks();
        if (model.wallGpsEnabled && LocationHelper.hasPermission(getContext())) startSensors();
        if (playerTick != null) {
            removeCallbacks(playerTick);
            playerTick.run();
        }
    }

    /** 设置页/菜单改动后的显隐总同步（幂等）：五块各刷一遍可见性。 */
    public void syncBlocks() {
        refreshGpsBlock();
        refreshCdBlock();
        refreshMonBlock();
        refreshGBlock();
        refreshPlayerBlock();
    }

    /** 宿主「桌面组件管理」入口（批次 C17：空白长按归宿主，弹窗仍住在本层）。 */
    public void showManage() {
        manageBlocksDialog();
    }

    /**
     * 手势起点的空白判定（批次 C17）：返回 true = 这个点不在任何块/小组件上。
     * 宿主用它决定「这一下算不算空白处的手势」—— 指头压在块上就该归块自己。
     */
    public boolean blankAt(float x, float y) {
        if (hits(widgetLayer, x, y)) return false;
        return !hits(clockBox, x, y) && !hits(gpsBox, x, y) && !hits(cdBox, x, y)
                && !hits(monBox, x, y) && !hits(playerBox, x, y) && !hits(gBox, x, y);
    }

    /** 命中判定：可见且有尺寸的视图，按它在父容器里的矩形比。坐标是父容器坐标系。 */
    private static boolean hits(View v, float x, float y) {
        if (v == null || v.getVisibility() != VISIBLE) return false;
        float l = v.getLeft(), t = v.getTop();
        return v.getWidth() > 0 && v.getHeight() > 0
                && x >= l && x < l + v.getWidth() && y >= t && y < t + v.getHeight();
    }

    /** 组件的命中要再往里一层：widgetLayer 铺满整页，直接用它的矩形会永远命中。 */
    private static boolean hits(ViewGroup g, float x, float y) {
        for (int i = 0; i < g.getChildCount(); i++) {
            if (hits(g.getChildAt(i), x, y)) return true;
        }
        return false;
    }

    @Override protected void onDetachedFromWindow() {
        if (gpsAttached) { LocationHelper.release(gpsListener); gpsAttached = false; }
        stopSensors();
        if (playerTick != null) removeCallbacks(playerTick);
        try { if (host != null) host.stopListening(); } catch (Throwable ignore) { }
        super.onDetachedFromWindow();
    }

    /* ------------------------- 通用：拖动 + 捏合 ------------------------- */
    /* 触摸语义在批次 C12 抽成文件级共用件 Drag.java（驻车页同一套），
       这里只留 BlockPlace 那套摆位算法的调用。 */

    /* ------------------------- 组件选中态 ------------------------- */

    /** 单击组件：选中（出框 + 缩放把手），此后直接拖就能挪，免长按。 */
    private void selectWidget(int id) {
        View t = findWidget(id);
        if (t == null) { deselectWidget(); return; }
        selWidgetId = id;
        syncSelFrame(t);
        selFrame.setVisibility(VISIBLE);
        selGrip.setVisibility(VISIBLE);
    }

    private void deselectWidget() {
        selWidgetId = -1;
        selFrame.setVisibility(GONE);
        selGrip.setVisibility(GONE);
    }

    /** 选中框贴住组件（外扩 4dp），把手贴右下角。 */
    private void syncSelFrame(View t) {
        LayoutParams lp = (LayoutParams) t.getLayoutParams();
        LayoutParams fp = (LayoutParams) selFrame.getLayoutParams();
        fp.leftMargin = lp.leftMargin - dp(4);
        fp.topMargin = lp.topMargin - dp(4);
        fp.width = lp.width + dp(8);
        fp.height = lp.height + dp(8);
        selFrame.setLayoutParams(fp);
        LayoutParams gp = (LayoutParams) selGrip.getLayoutParams();
        gp.leftMargin = lp.leftMargin + lp.width - dp(13);
        gp.topMargin = lp.topMargin + lp.height - dp(13);
        selGrip.setLayoutParams(gp);
    }

    /** 组件缩放倍率 = 当前宽 / provider 基准宽（恢复时按它还原大小）。 */
    private float widgetScale(View v) {
        try {
            AppWidgetProviderInfo info = AppWidgetManager.getInstance(getContext())
                    .getAppWidgetInfo(((AppWidgetHostView) v).getAppWidgetId());
            if (info != null && info.minWidth > 0) {
                float d = getResources().getDisplayMetrics().density;
                return Math.max(0.3f, v.getLayoutParams().width / (info.minWidth * d));
            }
        } catch (Throwable ignore) {}
        return 1f;
    }

    /** 右下角把手：拖动改组件宽高，松手把倍率落盘。 */
    private final View.OnTouchListener gripTouch = new View.OnTouchListener() {
        private float sx, sy;
        private int sw, sh;

        @Override public boolean onTouch(View v, MotionEvent e) {
            final View t = findWidget(selWidgetId);
            if (t == null) return false;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    sx = e.getRawX();
                    sy = e.getRawY();
                    sw = t.getLayoutParams().width;
                    sh = t.getLayoutParams().height;
                    v.getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    LayoutParams lp = (LayoutParams) t.getLayoutParams();
                    lp.width = clamp(sw + Math.round(e.getRawX() - sx), dp(80),
                            Math.max(dp(80), getWidth() - dp(16)));
                    lp.height = clamp(sh + Math.round(e.getRawY() - sy), dp(60),
                            Math.max(dp(60), getHeight() - dp(16)));
                    t.setLayoutParams(lp);
                    syncSelFrame(t);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    float[] pos = widgetPos.get(selWidgetId);
                    if (pos != null) {
                        float[] r = BlockPlace.ratiosOf(t, getWidth(), getHeight());
                        if (r != null) {
                            pos[0] = r[0];
                            pos[1] = r[1];
                        }
                        pos[2] = widgetScale(t);
                    }
                    persistWidgets();
                    return true;
            }
            return false;
        }
    };

    private static float clampf(float v, float lo, float hi) {
        return v < lo ? lo : Math.min(v, hi);
    }

    /* ------------------------- 刷新与工具 ------------------------- */

    /** 跟着 HomeActivity 的 30s / Lyrics sink 刷新（不可见不来：时钟在 setActive 时补一次）。 */
    public void tick() {
        if (!active) return;
        if (clock != null) clock.setText(SysOps.clockHHmm());
        if (date != null) date.setText(SysOps.dateCn());
        if (clock != null) clockBox.post(this::placeClockBox);

        // I2 农历行：超表/异常 → 隐藏，不留空行
        if (lunarRow != null) {
            java.util.Calendar c = java.util.Calendar.getInstance();
            String ln = LunarCalendar.lineFor(c.get(java.util.Calendar.YEAR),
                    c.get(java.util.Calendar.MONTH) + 1, c.get(java.util.Calendar.DAY_OF_MONTH));
            lunarRow.setText(ln);
            lunarRow.setVisibility(ln.isEmpty() ? GONE : VISIBLE);
        }

        // I3 倒计时：跨天也要走（块可见时每 tick 重算）
        if (cdBox != null && cdBox.getVisibility() == VISIBLE) updateCdRows();
        // I5 监控：30s 一个采样周期，后台线程
        if (monBox != null && monBox.getVisibility() == VISIBLE) refreshMonRows();
        // P3 OBD：转速/水温行 + 电压行 30s 兜底刷（1s 精刷走定位事件流）
        if (gpsBox != null && gpsBox.getVisibility() == VISIBLE) refreshObdRows();
        if (monBox != null && monBox.getVisibility() == VISIBLE) refreshMonVolt();

        String now = Lyrics.nowPlaying();
        if (media != null) {
            media.setText(now == null ? "" : now);
            media.setVisibility(now == null || now.isEmpty() ? View.GONE : View.VISIBLE);
        }
        // 批次 B5：多行歌词 —— 行数走设置 lyricLines（0=自动 横屏5/竖屏3），
        // 窗口中心对齐当前句，非空行竖排展示（lyric 的 tv() 本就是多行 TextView）。
        // 批次 XN8：自动档同走 mediaCardLines 上限（见 refreshPlayerBlock 注释）。
        String line = "";
        try {
            int autoLines = model.lyricLines > 0 ? model.lyricLines
                    : Math.max(1, Math.min(6, model.mediaCardLines));
            String[] w = Lyrics.window(getContext(), model, autoLines);
            if (w != null && w.length > 0) {
                StringBuilder sb = new StringBuilder();
                for (String l : w) {
                    if (l == null) continue;
                    String t = l.trim();
                    if (t.isEmpty()) continue;
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(t);
                }
                line = sb.toString();
            }
        } catch (Throwable ignore) {}
        if (lyric != null) {
            lyric.setText(line);
            lyric.setVisibility(line.isEmpty() ? View.GONE : View.VISIBLE);
        }
    }

    /** 换肤后重刷配色。 */
    public void applySkin() {
        if (clock != null) clock.setTextColor(Skin.c(R.color.text));
        if (date != null) date.setTextColor(Skin.compDim());
        if (lunarRow != null) lunarRow.setTextColor(Skin.compDim());
        if (media != null) media.setTextColor(Skin.c(R.color.text));
        if (lyric != null) lyric.setTextColor(Skin.compDim());
        if (gpsBig != null) gpsBig.setTextColor(Skin.c(R.color.text));
        if (gpsMid != null) gpsMid.setTextColor(Skin.compDim());
        if (gpsTrip != null) gpsTrip.setTextColor(Skin.compDim());
        if (cdBig != null) cdBig.setTextColor(Skin.c(R.color.text));
        if (cdSub != null) cdSub.setTextColor(Skin.compDim());
        if (monL1 != null) monL1.setTextColor(Skin.compDim());
        if (monL2 != null) monL2.setTextColor(Skin.compDim());
        if (monL3 != null) monL3.setTextColor(Skin.compDim());
        if (gBig != null) gBig.setTextColor(Skin.c(R.color.leaf));
        if (gSub != null) gSub.setTextColor(Skin.compDim());
    }

    private static TextView tv(Context c, float size, int colorRes, boolean bold) {
        TextView t = new TextView(c);
        // 批次 C16：组件上的次级文字一律走 compDim（比主题 textDim 重得多），
        // 设置页那种"灰一档"的口径不往壁纸上搬
        t.setTextColor(colorRes == R.color.text_dim ? Skin.compDim() : Skin.c(colorRes));
        // 再加一层投影兜底：壁纸是照片，纯靠字色总有一块背景读不出来
        t.setShadowLayer(3f, 0f, 1.5f, Skin.shadow());
        t.setTextSize(size);
        if (bold) t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setIncludeFontPadding(false);
        return t;
    }

    private static LinearLayout.LayoutParams topMargin(Context c, float dpTop) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dpTop,
                c.getResources().getDisplayMetrics()));
        return lp;
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : Math.min(v, hi);
    }
}
