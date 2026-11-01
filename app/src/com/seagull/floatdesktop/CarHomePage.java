package com.seagull.floatdesktop;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;

/**
 * 批次 C 驻车首页：小米 SU7 风格座舱首屏。批次 C17 起它是桌面唯一的页面 ——
 * 原「壁纸桌面页」已并入，成为本页最上面的组件层。
 *
 * 五层，自下而上，和设计稿的分层一一对应：
 *   环境层 —— 本页不自绘背景，直接透 HomeActivity 挂在 root 最底层的壁纸 + 遮罩。
 *              这样换壁纸 / 主题 / 日夜只有一处生效，绝不会出现第二套配色；
 *   车辆层 —— vehicleLayer：车辆图（自绘剪影 / preset / 用户上传）+ 投影 + 边缘融合；
 *   内容层 —— sideLayer：地图预览，走画中画槽（CarSideView，批次 C11 起只有这一件事）；
 *   信息层 —— infoLayer：车型名与副标题、时钟、星期、问候语、天气、位置；
 *   组件层 —— DeskBlocks（批次 C17）：原「壁纸桌面页」整体搬进来（时钟/行车/倒数/
 *             监控/音乐/第三方小组件）；它的取数只在 setActive(true) 时跑；
 *   顶层   —— 滑动翻页与悬浮控件归宿主 HomeActivity 收；本页自己只做两件事：
 *             空白处长按进「组件管理」，以及把触摸分给车身上那块透明把手。
 *
 * 改这页之前先读三条红线：
 *  1. 本页绝不创建 / 持有 / 释放任何 VirtualDisplay。屏和任务归 MirrorHost / MirrorSlot，
 *     离开本页只许 detachSurface —— 拆屏会把屏上任务倒回默认屏，桌面立刻冒全屏应用
 *     （AI-GUIDE 4.4，批次 L 的原始事故）。
 *  2. 刷新一律原位改文字（审计 M4 纪律），不许 requestLayout 风暴；
 *     所有周期任务只挂 Heartbeat 全局 1s 总线，不再新起 Handler 定时器（批次 Y6 收敛）。
 *  3. 一切状态从 LauncherModel 读，不在内存字段里缓存配置副本 —— 旋转、换肤、
 *     整点都会走 setContentView(buildUi()) 重造本页，只有存档能还原现场。
 */
public final class CarHomePage extends FrameLayout {

    private final LauncherModel model;

    /** 车辆层容器（位图与自绘都在 VehicleView 里分流，不再叠第二个视图）。 */
    private final FrameLayout vehicleLayer;
    /** 内容层容器（批次 C7 填 CarSideView：地图预览）。 */
    private final FrameLayout sideLayer;
    /** 信息层容器：装 CarInfoView（名称 / 时钟 / 日期 / 农历 / 问候 / 天气·位置）。 */
    private final FrameLayout infoLayer;

    /**
     * 桌面组件层（批次 C17）：原壁纸页整页搬进来当一层 —— 六块 + 第三方小组件。
     * 它自带的 AppWidgetHost（0x5E59）是全项目唯一一套，老用户挂的小组件原样还在。
     */
    private final DeskBlocks desk;

    /** 自绘车辆（整页画布，摆位由 VehicleShape.fit 按 vehX/vehY/vehScale 算）。 */
    private final VehicleView vehicle;

    /**
     * 盖在车身上的透明把手（批次 C12）：长按住它拖 = 挪车，捏合 = 改车的大小。
     * 为什么不是一个 View 铺满整页去接触摸：那样任何一次横滑翻页都会先被它吃掉。
     * 把手的尺寸**照着车辆实际占位盒来**（VehicleView.hitBox），车身以外照旧翻页。
     */
    private final View carGrip;
    /** 捏合起始倍率快照。 */
    private float zoomBase = 1f;

    /** 信息层（名称 / 时钟 / 日期 / 农历 / 问候 / 天气·位置）。 */
    private final CarInfoView info;

    /** 内容层（地图预览借画中画输出面）；没有画中画板可借时为 null。 */
    private final CarSideView side;

    /** 本页是否可见：驱动 Heartbeat 订阅与取数节流（对齐 NegScreenView.setActive 语义）。 */
    private boolean active;

    /**
     * 心跳订阅：常开的一秒一次，代价只是 CarInfoView.tick 里两次字符串比较。
     * 不可见一定摘掉（红线 2）—— 车机上后台唤醒比桌面本身值钱。
     */
    private final Heartbeat.Tick beat = new Heartbeat.Tick() {
        @Override public void onTick(long uptimeMs) {
            if (!active) return;
            info.tick();
            if (side != null) side.tick();
        }
    };

    public CarHomePage(Context c, LauncherModel m, PipBoard board, Runnable goMain) {
        super(c);
        this.model = m;
        setClickable(false);     // 与 SurfaceView 同纪律：可点击会吞掉整块区域的触摸

        vehicleLayer = new FrameLayout(c);
        sideLayer = new FrameLayout(c);
        infoLayer = new FrameLayout(c);
        addView(vehicleLayer, new LayoutParams(-1, -1));
        addView(sideLayer, new LayoutParams(-1, -1));
        addView(infoLayer, new LayoutParams(-1, -1));
        // 组件层压在最上层：块与小组件自己吃触摸，空白处透给本页（它不 clickable）
        desk = new DeskBlocks(c, m);
        addView(desk, new LayoutParams(-1, -1));

        // 车辆层铺满整页：位姿是「页内比例」，所以视图尺寸恒定，只有 onDraw 里的
        // 盒会变 —— 摆位不靠 LayoutParams，就不会有 requestLayout 风暴（红线 2）
        vehicle = new VehicleView(c, m);
        vehicleLayer.addView(vehicle, new LayoutParams(-1, -1));

        carGrip = new View(c);
        vehicleLayer.addView(carGrip, new LayoutParams(0, 0, Gravity.TOP | Gravity.LEFT));
        carGrip.setOnTouchListener(new Drag(carGrip,
                (dx, dy) -> nudgeCar(dx, dy),
                null, this::carMenu,
                () -> { if (model != null) model.save(); layoutCarGrip(); },
                null,
                () -> zoomBase = CarHomeCfg.scale(model.vehScale, 1f),
                f -> {
                    model.vehScale = CarHomeCfg.dragScale(zoomBase * f);
                    vehicle.invalidate();
                    layoutCarGrip();
                },
                () -> { model.save(); layoutCarGrip(); }));

        // 内容层铺满整页（批次 C12 起）：预览窗摆在哪由 CarSideView 自己按存档比例算，
        // 这一层不再管对齐 —— 以前是 Gravity.END + 24dp 边距，那是「不能动」的写法。
        side = board == null ? null : new CarSideView(c, m, board, goMain);
        if (side != null) {
            sideLayer.addView(side, new LayoutParams(-1, -1));
        }

        // 信息层同理铺满整页，自己按存档比例摆两列（CarInfoView 头注释说为什么分两列）
        info = new CarInfoView(c, m, this::refresh);
        infoLayer.addView(info, new LayoutParams(-1, -1));

        // 批次 C12：空白处长按 = 编辑入口（组件管理 / 添加小组件 / 复位摆位 / 操作提示）。
        // 只有 LONG_CLICKABLE 被打开、clickable 仍然是 false（上面那行），所以单击照旧
        // 往下透给宿主手势；长按由本页吃掉并弹菜单。拖动块的拦截在 Drag 里，
        // 松手前 requestDisallowInterceptTouchEvent(true)，不会影响左右翻页。
        setOnLongClickListener(v -> { showEditMenu(); return true; });

        refresh();
    }

    /** 把拖动把手摆到车辆当前的实际占位盒上（位姿一变就要重来）。 */
    private void layoutCarGrip() {
        float[] r = vehicle.hitBox();
        LayoutParams lp = (LayoutParams) carGrip.getLayoutParams();
        if (r == null) {
            if (lp.width != 0 || lp.height != 0) {
                lp.width = lp.height = 0;
                carGrip.setLayoutParams(lp);
            }
            return;
        }
        int w = Math.round(r[2] - r[0]), h = Math.round(r[3] - r[1]);
        int l = Math.round(r[0]), t = Math.round(r[1]);
        if (lp.width == w && lp.height == h && lp.leftMargin == l && lp.topMargin == t) return;
        lp.width = w;
        lp.height = h;
        lp.leftMargin = l;
        lp.topMargin = t;
        carGrip.setLayoutParams(lp);
    }

    /** 按住车拖：位姿是页内比例，所以位移按页宽高换算，夹在边界不回落默认（见 dragRatio）。 */
    private void nudgeCar(float dx, float dy) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0 || model == null) return;
        model.vehX = CarHomeCfg.dragRatio(model.vehX + dx / (float) w);
        model.vehY = CarHomeCfg.dragRatio(model.vehY + dy / (float) h);
        vehicle.invalidate();
        layoutCarGrip();
    }

    /* ------------------------- 批次 C12：编辑模式（增删 / 复位 / 提示） ------------------------- */

    /**
     * 长按页面空白 = 编辑入口（批次 C17 起是全桌面唯一的编辑入口）。
     * 两个「组件管理」各管一半：桌面组件（时钟/行车/音乐…）住 DeskBlocks，
     * 本页自己的文字列/车辆/地图预览住这边。
     */
    private void showEditMenu() {
        String[] items = {"添加小组件…", "桌面组件…（时钟 / 行车 / 音乐…）",
                "驻车页组件…（文字列 / 车辆 / 地图）", "复位驻车页摆位", "怎么拖动、缩放、删除"};
        new AlertDialog.Builder(getContext())
                .setTitle("编辑桌面")
                .setItems(items, (d, w) -> {
                    d.dismiss();
                    if (w == 0) desk.showAddWidget();
                    else if (w == 1) desk.showManage();
                    else if (w == 2) manageBlocksDialog();
                    else if (w == 3) { model.resetCarPlace(); refresh(); }
                    else showHint();
                })
                .show();
    }

    /**
     * 四块显隐清单（「添加 / 删除」在这一页就是这一件事）：
     * 此刻列 / 这台车列 / 车辆层 / 地图预览。地图预览那块不开新旋钮 ——
     * 它的显隐早有 carSideMode 三态（OFF 就是删除，PIP/CARD 是两种显示），
     * 这里只是把同一个开关搬到编辑菜单上；从 OFF 恢复一律回到 PIP，
     * 要停在氛围卡片那种观感请去设置页选。
     */
    private void manageBlocksDialog() {
        boolean mapOn = model.carSideMode != LauncherModel.CarSideMode.OFF;
        String mapState = model.carSideMode == LauncherModel.CarSideMode.OFF ? "已隐藏"
                : model.carSideMode == LauncherModel.CarSideMode.CARD ? "已显示（氛围卡片）"
                : "已显示（画中画导航，没画面时不出现）";
        String[] items = {
                stateRow(model.carTopOn, "此刻列（时钟 / 日期 / 问候 / 天气）"),
                stateRow(model.carNameOn, "这台车列（车型名 / 副标题）"),
                stateRow(model.carVehOn, "车辆层（车图）"),
                "地图预览（" + mapState + "）",
        };
        new AlertDialog.Builder(getContext())
                .setTitle("组件管理（点行切换显隐）")
                .setItems(items, (d, w) -> {
                    d.dismiss();
                    switch (w) {
                        case 0: model.carTopOn = !model.carTopOn; break;
                        case 1: model.carNameOn = !model.carNameOn; break;
                        case 2: model.carVehOn = !model.carVehOn; break;
                        default:
                            model.carSideMode = mapOn ? LauncherModel.CarSideMode.OFF
                                    : LauncherModel.CarSideMode.PIP;
                            break;
                    }
                    model.save();
                    refresh();
                })
                .setNegativeButton("完成", null)
                .show();
    }

    private static String stateRow(boolean on, String label) {
        return label + (on ? "（已显示）" : "（已隐藏）");
    }

    /**
     * 长按车身不动（没拖动）= 车辆层自己的菜单。这里只有「隐藏」没有「显示」：
     * 车藏起来之后把手就跟着没了（VehicleView.hitBox 返回 null），这条菜单也就点不到了，
     * 要恢复请走空白长按 → 组件管理。
     */
    private void carMenu() {
        String[] items = {"隐藏车辆层", "复位整页摆位"};
        new AlertDialog.Builder(getContext())
                .setTitle("这台车")
                .setItems(items, (d, w) -> {
                    d.dismiss();
                    if (w == 0) { model.carVehOn = false; model.save(); }
                    else model.resetCarPlace();
                    refresh();
                })
                .setNegativeButton("完成", null)
                .show();
    }

    private void showHint() {
        new AlertDialog.Builder(getContext())
                .setTitle("操作提示")
                .setMessage("按住任一区块往任意方向拖 = 挪位置（按住不动再松手 = 出这个块的菜单）\n\n"
                        + "双指捏合 = 缩放地图预览窗与车身（文字列跟字号设置走，不吃捏合）\n\n"
                        + "点一下文字列 = 这一列的菜单；点一下地图预览 = 回主页看大画布\n\n"
                        + "空白处长按 = 组件管理（增删）、添加小组件与复位整页摆位\n\n"
                        + "小组件：按住拖 = 挪位置，长按 = 大小/移除\n\n"
                        + "双指下滑熄屏、单指快速上滑回画中画主页只在空白处生效（压在块/预览窗上不算）\n\n"
                        + "左右滑动照旧翻页 —— 只有按住块拖动的那一刻才拦住翻页")
                .setPositiveButton("知道了", null)
                .show();
    }

    /** 可见性驱动：宿主翻页时调用。不可见时不跑任何周期取数。 */
    public void setActive(boolean on) {
        if (active == on) return;
        active = on;
        if (on) {
            Heartbeat.add(beat);
            refresh();      // 回来先补一次：离页期间的分钟数与天气都攒着
            if (side != null) side.setActive(true);
            desk.setActive(true);   // 批次 C17：组件层的 GPS/传感器/播放器轮询也只在可见时跑
        } else {
            desk.setActive(false);      // 先停组件取数，再还面、摘心跳
            if (side != null) side.setActive(false);
            Heartbeat.remove(beat);
        }
    }

    public boolean isActive() {
        return active;
    }

    /** 全量刷新入口：配置变了 / 换肤 / 回到本页都走这里，内部一律原位改文字。 */
    public void refresh() {
        if (model == null) return;
        vehicle.invalidate();       // 车辆层只重画：位姿、投影、主题全在 onDraw 里现取
        layoutCarGrip();            // 把手跟着实际占位盒走（位姿可能是在设置里改的）
        info.refresh();             // 信息层逐行先比较后赋值（末尾会重摆两列）
        if (side != null) side.refresh();
        desk.syncBlocks();          // 批次 C17：设置页改了组件显隐，回来即对齐
    }

    /** 页面销毁：HomeActivity.onDestroy 转发 —— 还面 + 摘 Heartbeat 订阅 + 断引用。 */
    public void onDestroy() {
        setActive(false);                 // 出去的路上先还面再摘心跳（幂等）
        if (side != null) side.release(); // 绝不让一块借出去的 Surface 跟着这棵树死
    }

    /**
     * 换肤 / 旋转 / 改页数都会整树 setContentView 重建，旧实例不会收到 setActive(false)。
     * 与 NegScreenView 同一纪律：自己摘自己 —— 否则一条心跳订阅永远指向这棵已经
     * 离开窗口的树，每秒照常刷文字、照常向画中画借面（还把主页那块画布的输出去掉了）。
     */
    /** 页尺寸定了才摆得动东西：构造时整页还没测量，hitBox 与两列的比例都是空数。 */
    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) return;
        layoutCarGrip();
    }

    /* ------------------- 转发给组件层 / 宿主用的小接口（批次 C17） ------------------- */

    /** 30s 全局 tick / 歌词 sink：组件层的时钟、歌词行走这里。 */
    public void tick() { desk.tick(); }

    /** 换肤：组件层文字颜色跟着重刷。 */
    public void applySkin() { desk.applySkin(); }

    /** 显隐总同步（设置页回来 / 整树重建后）。 */
    public void syncBlocks() { desk.syncBlocks(); }

    /** 定位授权回执后组件层重新仲裁（行车块从「点按开启定位」展开）。 */
    public void refreshGpsBlock() { desk.refreshGpsBlock(); }

    /** 小组件 bind 授权回执（HomeActivity.onActivityResult 原样转发）。 */
    public void onActivityResult(int req, int res, Intent data) {
        desk.onActivityResult(req, res, data);
    }

    /**
     * 手势起点的空白判定（批次 C17）：车身把手、地图预览窗、任何组件/小组件
     * 压在指头下都返回 false —— 那些地方的手势归控件自己。
     */
    public boolean blankAt(float x, float y) {
        if (inBox(carGrip, x, y)) return false;
        if (side != null && side.hitPreview(x, y)) return false;
        return desk.blankAt(x, y);
    }

    private static boolean inBox(View v, float x, float y) {
        if (v == null || v.getVisibility() != View.VISIBLE || v.getWidth() <= 0) return false;
        float l = v.getLeft(), t = v.getTop();
        return x >= l && x < l + v.getWidth() && y >= t && y < t + v.getHeight();
    }
}
