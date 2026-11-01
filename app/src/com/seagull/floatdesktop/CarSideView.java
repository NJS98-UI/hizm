package com.seagull.floatdesktop;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 驻车页的内容层（批次 C7 建，C11 重做显示，C12 加自由摆位，C13 换成 TextureView + 圆角，
 * C14 把「画面只剩一角」这件事修在缓冲几何上）：一块能拖到任何地方的导航预览，
 * 显示的是**那块屏的完整画面**，四角与主页画布同一个圆角。
 *
 * 地图预览不新建 VirtualDisplay，而是**借**画中画某一槽的输出面：
 * 同一个应用跑两份要么抢任务（launchOnDisplay 会把原槽的任务搬走，主页画布直接黑），
 * 要么双进程吃内存；借面只换 VD 的输出 Surface —— 屏、任务栈、导航进程都不动，
 * 而且 MirrorSlot.borrowOutput 明确不 resize，导航不会被拉着重排（AI-GUIDE §4.7 全貌）。
 *
 * 三件事各自归属，别混：
 *  1. **摆位（C12）**：本视图铺满整页，预览窗 `box` 按 model.carMapX/carMapY 的比例摆在页内，
 *     算法走 BlockPlace（与壁纸页七块同一口径）。长按住它拖就能挪，双指捏合改 carMapScale。
 *  2. **尺寸与缓冲几何（C11 + C14）**：框的宽高一起由 CarHomeCfg.fitInside 按源屏原比例算，
 *     绝不夹单边；递出去的那块面的**缓冲几何 = 那块屏的尺寸**（{@link #pinBuffer}）——
 *     面比屏小，SurfaceFlinger 就只把屏的一角 1:1 落进这块小缓冲，这就是「只剩右上角」的真根。
 *     钉成屏尺寸之后不用再加任何缩放矩阵：TextureView 天生把缓冲拉伸到自己的视图边界
 *     （AOSP Layer::draw 里 textureMatrix 就是「缓冲像素 ⇄ 层尺寸」那一映射，我们再
 *     setTransform 是压在这层拉伸之上 —— C13 那版等比矩阵因此是双缩，已删）。
 *     框与屏同比例由 2 的前半段保证，所以这一拉伸就是「整块、等比、填满」。
 *  3. **观感（C11 / C13）**：借到画面且开着玻璃时摘掉卡片底板，画面上盖一层 MapGlass 生成的雾，
 *     外沿彻底散进身后的壁纸色里。融合全靠这层雾，**一次裁切都不拿来做融合**；
 *     四角的 outline 裁剪是**形状**，不是融合手段（§4.7 第 5 条说的是后者）。
 *
 * 借不到就**整列不出场**（批次 C15：PIP 模式只为真画面存在，不留占位卡片；
 * 想要固定卡片请在设置里选「氛围卡片」）。三态在 CarHomeCfg.sidePlan。
 *
 * 四条纪律：
 *  1. 绝不 own/release VD：本视图只持有 PipBoard 借给它的一块 Surface，
 *     离开页面只还面，屏留在 MirrorHost（AI-GUIDE §4.4）；
 *  2. 预览窗不做触摸回注（那要另一套焦点 + ACTION_CANCEL 纪律，见 AI-GUIDE §4.5）：
 *     点它 = 回主页看那块大画布；拖动只改它在哪，不改它显示什么；
 *  3. 每拍心跳只做「那块屏还在不在」的本地判断，取色与模糊只在签名变了的那一次算（审计 M1）；
 *     Surface 也只创建一次并缓存，绝不每拍 new Surface —— 那是逐帧重分配缓冲。
 *  4. **拖动与捏合进行中不重算玻璃**（C12）：摆位监听每帧都会响，玻璃跟着每帧重算就是
 *     把几十微秒的事做成一秒钟六十次；拖动中让旧的那张雾图拉伸顶着，松手一次算准。
 */
final class CarSideView extends FrameLayout {

    /** 画面少一角时，logcat 只认这一条：钉缓冲成没成、借面给的是哪块尺寸。 */
    private static final String TAG = "SeagullCarSide";

    /** 显示画布上限（dp，倍率 1.0 时）：完整画面往里塞，宽高一起缩，绝不裁源画面。 */
    private static final float CANVAS_W_DP = 340f;
    private static final float CANVAS_H_DP = 300f;
    /** 还没借到面时的初始摆位（16:9 的常见比例），借到了再按那块屏的真实比例改。 */
    private static final float SEED_W_DP = 340f;
    private static final float SEED_H_DP = 191f;
    /** 短屏上也得摆得下一个能看的框（再窄就交回 fitInside 等比缩，不夹单边）。 */
    private static final float MIN_H_DP = 120f;
    /** 页边留白：与壁纸页那七块同一个数，两块页面不该有两种「贴边」的定义。 */
    private static final float INSET_DP = 8f;

    private final LauncherModel model;
    private final PipBoard pip;
    private final Runnable openMain;

    private final FrameLayout box;
    private final TextureView mapTv;      // 批次 C13：显示层换 TextureView（缩放与圆角都归我们管）
    private final ImageView glass;        // 批次 C11：全息玻璃雾层（盖在画面上）
    private final View weak;              // 关着玻璃时的压暗遮罩（carMapWeak，C7 的老观感）
    private final LinearLayout card;      // 自绘卡片（借不到面 / CARD 模式）
    private final TextView cardTitle;
    private final TextView cardSub;

    /**
     * 包着 mapTv 那块 SurfaceTexture 的输出面：借给槽的就是它。
     * 只在 {@link #ensureSurface()} 一处创建、在面销毁 / release() 时释放 ——
     * 每次心跳新建一块 = 每帧重分配一块全屏缓冲。
     */
    private Surface mapSurf;
    /** SurfaceTexture 报回来的视图尺寸（0 = 还不知道）：只进日志，缩放不再由它决定（批次 C14）。 */
    private int texW, texH;
    /**
     * 已经钉进纹理的缓冲几何（0 = 还没钉 / 钉失败）。同一尺寸不钉第二遍，免得白重分配缓冲 ——
     * 唯一的例外是视图尺寸变了那次：TextureView 在 onSizeChanged 里自己把默认缓冲尺寸改回视图
     * 大小，那次必须补钉，见 {@link #pinBuffer}。
     */
    private int pinW, pinH;

    /** 当前借到的槽号（0 = 没借）。归属记账只在 PipBoard 一份，这里只留还面用的号。 */
    private int held;
    private boolean active;

    /** 上一次摆进画布的像素尺寸（0 = 还没摆过），同一尺寸不摆第二遍。 */
    private int fitW, fitH;
    /** 当前是「全息」还是「卡片」外观，以及已应用的玻璃签名/位图：都只为「变了才动」。 */
    private boolean glassLook;
    /**
     * 底板（圆角不透明填充）现在在不在。与 glassLook 分开记：批次 C15 起 PIP 模式的
     * 「还没借到画面」那段空窗期也要摘底板，但那并不等于「玻璃开着」。
     */
    private boolean plate = true;
    private String glassSig;
    private Bitmap glassShown;
    /** 拖动/捏合进行中：玻璃先不重算（纪律 4），松手那次算准。 */
    private boolean moving;
    /** 捏合起始倍率快照。 */
    private float zoomBase = 1f;

    CarSideView(Context c, LauncherModel m, PipBoard board, Runnable goMain) {
        super(c);
        this.model = m;
        this.pip = board;
        this.openMain = goMain;
        setClickable(false);     // 与画布同纪律：可点击会吞掉整块区域的触摸

        // ---- 预览窗：画面在最底，玻璃雾层盖在上面，退回时才用卡片 ----
        box = new FrameLayout(c);
        box.setBackground(Skin.round(Skin.c(R.color.card), PipBoard.CARD_CORNER_DP));
        // 四角圆角与主页画布同一个数、同一个实现（批次 C13）；裁的是 box，
        // 画面层 / 玻璃 / 遮罩 / 卡片全都跟着它走，不必各裁一遍。
        Skin.roundCorners(box, PipBoard.CARD_CORNER_DP);
        glassLook = false;

        mapTv = new TextureView(c);
        mapTv.setClickable(false);
        box.addView(mapTv, fill());

        glass = new ImageView(c);
        glass.setScaleType(ImageView.ScaleType.FIT_XY);
        glass.setVisibility(GONE);
        box.addView(glass, fill());

        weak = new View(c);
        weak.setBackgroundColor(0xA6000000);    // 压暗：关着玻璃时预览仍是背景板
        weak.setVisibility(GONE);
        box.addView(weak, fill());

        cardTitle = text(c, 16f, R.color.text, true);
        cardSub = text(c, 13f, R.color.text_dim, false);
        card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        int pad = dp(c, 16f);
        card.setPadding(pad, pad, pad, pad);
        card.addView(cardTitle, rowLP(c, 0f));
        card.addView(cardSub, rowLP(c, 6f));
        box.addView(card, fill());

        LayoutParams blp = new LayoutParams(dp(c, SEED_W_DP), dp(c, SEED_H_DP), Gravity.TOP | Gravity.LEFT);
        blp.leftMargin = dp(c, INSET_DP);
        blp.topMargin = dp(c, INSET_DP);
        addView(box, blp);

        // 摆位落定后补一次玻璃：fitBox 改的是 LayoutParams，同一轮里 box.getWidth()
        // 还是旧值，取色矩形会慢一拍 —— 靠这个监听在真实尺寸出来时补上（签名没变就是空转）。
        // moving 期间不补：拖动每帧都在响这个监听，见类注释纪律 4。
        box.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (l == ol && t == ot && r == or && b == ob) return;
            if (moving) return;
            if (active && glassLook) updateGlass(true);
        });

        // 长按住拖 = 挪位置，捏合 = 改大小，点一下 = 回主页看那块大画布（C7 的老语义，
        // 走 Drag 的 tap 回调：Drag 吃掉了触摸，box 自己的 OnClickListener 永远不会响）
        box.setOnTouchListener(new Drag(box,
                (dx, dy) -> {
                    moving = true;
                    BlockPlace.shiftBy(box, getWidth(), getHeight(), dx, dy, dp(c, INSET_DP));
                },
                () -> { if (openMain != null) openMain.run(); },
                null,
                this::endMove,
                null,
                () -> zoomBase = CarHomeCfg.scale(model.carMapScale, 1f),
                f -> setSize(CarHomeCfg.dragScale(zoomBase * f)),
                this::endMove));       // 松手只走 endMove：C14 起钉的是屏尺寸，与框大小无关，这里不需要再管

        // 输出面的生命周期改由 SurfaceTextureListener 驱动（批次 C13，与主页快照 Y5 同一条路子）：
        // 面在这里建、在这里毁，借面与还面都挂在它上面，不再靠 SurfaceHolder 的三个回调。
        mapTv.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
                texW = w;
                texH = h;
                pinBuffer(st, false);       // 先钉几何，再建面：让第一块缓冲就是屏的尺寸
                ensureSurface();            // 只建一次并缓存：tick 反复借面也不该新建
                tryBorrow();                // 进页面时面往往比心跳早就绪，这里直接挂
            }

            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
                texW = w;
                texH = h;
                // 用户捏大/拖小预览窗：TextureView 刚把默认缓冲尺寸改回视图大小，必须强制补钉。
                // 这里不补，缓冲就又是「小框」，屏的一角再次顶满整个预览窗。
                pinBuffer(st, true);
            }

            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                // 面要没了还留着借出记账 = 那块屏的输出指向一块死面，主页也接不回来。
                // 顺序不能反：先还面，再放掉我们自己那块 Surface。
                giveBack();
                dropSurface();
                texW = 0;
                texH = 0;
                pinW = 0;               // 新纹理的缓冲几何是空的：钉过的记录必须作废，
                pinH = 0;               // 否则下次知道屏尺寸时被「同一尺寸不钉第二遍」挡掉
                refresh();                // 还面后重判：PIP 模式没画面时整列不出场（C15）
                return true;              // 交给系统释放纹理
            }

            @Override public void onSurfaceTextureUpdated(SurfaceTexture st) { }
        });
    }

    /** 可见性由宿主翻页驱动：进来借面，出去还面。 */
    void setActive(boolean on) {
        if (active == on) return;
        active = on;
        if (on) { refresh(); tryBorrow(); } else { giveBack(); }
    }

    /**
     * 预览窗命中判定（批次 C17）：坐标是本视图坐标系（它铺满整页，等于页内坐标）。
     * 宿主拿它判「这一下手势起点是不是压在预览窗上」—— 压上就归窗自己（拖动/捏合）。
     */
    boolean hitPreview(float x, float y) {
        if (getVisibility() != VISIBLE || box.getWidth() <= 0) return false;
        return x >= box.getLeft() && x < box.getRight()
                && y >= box.getTop() && y < box.getBottom();
    }

    /** 全量刷新：模式分流 + 尺寸 + 摆位 + 玻璃/压暗 + 卡片文案，一律原位改，不重建视图。 */
    void refresh() {
        if (model == null) return;
        CarHomeCfg.SidePlan plan = plan();
        setVisibility(plan == CarHomeCfg.SidePlan.NONE ? GONE : VISIBLE);
        if (plan == CarHomeCfg.SidePlan.NONE) {
            giveBack();
            applyLook(false, false);
            updateGlass(false);
            return;
        }
        fitBox();
        placeBox();
        boolean live = plan == CarHomeCfg.SidePlan.LIVE && held != 0;
        boolean glassOn = live && model.carMapGlass;
        boolean cardMode = plan == CarHomeCfg.SidePlan.CARD;
        // 底板只在两种场合存在：用户明确要卡片（CARD 模式），或借到了画面但关着玻璃
        // （C7 的老观感）。批次 C15：PIP 模式「还没借到」这段空窗期也摘掉底板 ——
        // 一块实心圆角卡压在壁纸上，正是用户说的「玻璃卡片占住壁纸」。
        applyLook(glassOn, cardMode || (live && !glassOn));
        mapTv.setAlpha(glassOn ? CarHomeCfg.opacityF(model.carMapOpacity) : 1f);
        // 占位文字只有 CARD 模式才有；PIP 模式没画面时这块是透明的（等于不存在）。
        // 绝不让 TextureView GONE：它一消失纹理就毁，等 VISIBLE 才重建，
        // 期间用户把导航点起来也没有 onSurfaceTextureAvailable 来唤醒借面。
        card.setVisibility(cardMode ? VISIBLE : GONE);
        // 压暗遮罩是「关掉全息玻璃」那条路的原样（carMapWeak），两条路互斥：
        // 玻璃自己已经带浓度与边缘雾，再压一层黑就只剩「一块脏玻璃」。
        weak.setVisibility(live && !glassOn && model.carMapWeak ? VISIBLE : GONE);
        if (cardMode) {
            set(cardTitle, "驻车氛围");
            set(cardSub, "地图预览在设置里可切成「画中画导航」");
        }
        updateGlass(glassOn);
    }

    /** 心跳每拍（只在页面可见时）：借来的屏还在不在 + 之前借不到现在能不能补挂。 */
    void tick() {
        if (held != 0) {
            // 屏被拆了（应用卸载 / 投影被撤 / root 代际变了）：还面并重判（PIP 模式就此不出场）
            if (pip == null || !pip.borrowedAlive()) { giveBack(); refresh(); }
        } else if (plan() == CarHomeCfg.SidePlan.LIVE) {
            // 之前借不到，现在能借了（用户刚在主页把导航点起来）：补挂一次。
            // 批次 C15：PIP 模式没画面时整列是 GONE 的（不占位），所以还得先把这一列
            // 显示出来 —— 纹理随可见性创建，GONE 状态下 ensureSurface 永远是 null，
            // 只补挂面是没有面可挂的（refresh 会翻成 VISIBLE，随后的布局回调接手借面）。
            if (getVisibility() != VISIBLE) { refresh(); return; }
            tryBorrow();
        }
    }

    /** 页面销毁：还面 + 断引用，屏留给 MirrorHost。 */
    void release() {
        giveBack();               // 先把输出交回槽，再放掉我们这块面（反了就是把死面挂屏上）
        dropSurface();
        active = false;
        glassSig = null;
        glassShown = null;
    }

    @Override protected void onDetachedFromWindow() {
        // 视图被摘走（翻页重建 / Activity 销毁）时绝不能把借出的面带走
        giveBack();
        super.onDetachedFromWindow();
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        // 首次测量 / 旋转 / 换肤整树重建：比例没变但页尺寸变了，摆位与上限盒都要重来
        if (w <= 0 || h <= 0) return;
        fitBox();
        placeBox();
        glassSig = null;
        if (active && glassLook) updateGlass(true);
    }

    /* ------------------------- 内部 ------------------------- */

    private CarHomeCfg.SidePlan plan() {
        if (model == null) return CarHomeCfg.SidePlan.NONE;
        boolean off = model.carSideMode == LauncherModel.CarSideMode.OFF;
        boolean wantsPip = model.carSideMode == LauncherModel.CarSideMode.PIP;
        boolean can = !off && wantsPip && pip != null && pip.canBorrow(model.carMapSlot);
        return CarHomeCfg.sidePlan(off, wantsPip, can);
    }

    /**
     * 按源屏原比例算出预览窗尺寸（批次 C11 的等比框 + C12 的倍率）。
     *
     * 三件事分开：这里只管**框的大小**，摆在哪归 placeBox()，缓冲的几何归 pinBuffer()。
     * 顺序有意义 —— 大小变了要重摆一次、玻璃签名作废；位置变了只要重摆，不碰玻璃。
     *
     * C14 起钉缓冲这件事与框大小**解耦**：钉的是那块屏的尺寸，只要知道了屏就钉一次，
     * 绝不能再挂在「框尺寸变了」这个条件里 —— 屏先建好、框后来没变的那些场合就会漏钉，
     * 又缩回只剩一角。
     */
    private void fitBox() {
        if (pip == null || model == null) return;
        int[] src = pip.slotOutputSize(model.carMapSlot);
        if (src == null || src[0] <= 0 || src[1] <= 0) return;   // 屏还没建：保持初始摆位
        pinBuffer(null, false);     // 缓冲几何与框大小是两件事：知道屏就该钉（C14）
        int[] f = canvasFor(src[0], src[1]);
        if (f == null || (f[0] == fitW && f[1] == fitH)) return;  // 大小没变：连布局都不用动
        fitW = f[0];
        fitH = f[1];
        LayoutParams lp = (LayoutParams) box.getLayoutParams();
        lp.width = f[0];
        lp.height = f[1];
        box.setLayoutParams(lp);
        glassSig = null;
    }

    /** 预览窗摆到页内的哪一处（C12）：口径与壁纸页那七块完全一致。 */
    private void placeBox() {
        if (model == null) return;
        BlockPlace.apply(box, getWidth(), getHeight(), model.carMapX, model.carMapY,
                dp(getContext(), INSET_DP));
    }

    /** 捏合过程中只改框的大小；纹理尺寸变了监听器会自己重算缩放。 */
    private void setSize(float scale) {
        model.carMapScale = scale;
        int[] f = canvasFor(seedSrcW(), seedSrcH());
        if (f == null) return;
        fitW = f[0];
        fitH = f[1];
        moving = true;
        LayoutParams lp = (LayoutParams) box.getLayoutParams();
        lp.width = f[0];
        lp.height = f[1];
        box.setLayoutParams(lp);
    }

    /**
     * 松手（拖动与捏合都走这里）：读位置 → 夹边界 → 重摆 → 玻璃作废重算 → 存档。
     *
     * 批次 C15 修的 bug（用户：「移动了反而还会回去原位」）：这里原来是先 placeBox()
     * 再 ratiosOf()，而 placeBox 读的是**还没更新的** model.carMapX/Y —— 刚拖出来的位置
     * 被按旧比例摆回去，紧接着 ratiosOf 读到的正是那个旧位置，于是存档也是旧的，
     * 松手即回弹。壁纸页与驻车页两列一直是「先读后摆」，只有这一处反了。
     *
     * 现在按同一口径：先 ratiosOf 拿当前位置（shiftBy/nudge 已经夹过 inset），
     * 再 placeBox() 用刚存的比例重摆一次 —— 捏合把框撑出页外时，这一下就是夹回页内，
     * 而且因为写回去的就是摆出来的那组数，重摆是幂等的，不会再「看着变了、存的没变」。
     */
    private void endMove() {
        moving = false;
        float[] r = BlockPlace.ratiosOf(box, getWidth(), getHeight());
        if (r != null && model != null) {
            model.carMapX = CarHomeCfg.dragRatio(r[0]);
            model.carMapY = CarHomeCfg.dragRatio(r[1]);
        }
        placeBox();
        glassSig = null;
        if (model != null) model.save();
        if (active && glassLook) updateGlass(true);
    }

    /** 源屏比例：借到面就用那块屏的真实尺寸，没借到用 16:9 的初始比例。 */
    private int seedSrcW() {
        int[] s = pip == null || model == null ? null : pip.slotOutputSize(model.carMapSlot);
        return s == null || s[0] <= 0 ? 16 : s[0];
    }

    private int seedSrcH() {
        int[] s = pip == null || model == null ? null : pip.slotOutputSize(model.carMapSlot);
        return s == null || s[1] <= 0 ? 9 : s[1];
    }

    /**
     * 上限盒 = CANVAS_*dp x 倍率，再被页高能装的那点夹一次；交给 fitInside 等比缩。
     * 只夹这一个盒，绝不夹预览窗的某一条边 —— 夹单边就是裁切画面。
     */
    private int[] canvasFor(int srcW, int srcH) {
        Context c = getContext();
        float s = CarHomeCfg.scale(model.carMapScale, 1f);
        int maxW = Math.round(dp(c, CANVAS_W_DP) * s);
        int maxH = Math.round(dp(c, CANVAS_H_DP) * s);
        int avail = getHeight() - dp(c, INSET_DP * 2);
        if (avail > 0) maxH = Math.min(maxH, avail);
        maxH = Math.max(maxH, dp(c, MIN_H_DP));
        return CarHomeCfg.fitInside(srcW, srcH, maxW, maxH);
    }

    /**
     * 把这块纹理的缓冲几何钉成**那块屏的尺寸**（批次 C14 的正根）。
     *
     * 症状与两轮误诊都指向同一件事：借来的屏按自己的分辨率往外画，而我们递过去的面
     * 只有一块小框那么大 —— SurfaceFlinger 把那块小缓冲当成了输出的 frame，viewport
     * 却还是整块屏，FREEZE 模式下 1:1 落进去，于是缓冲里只有其中一角。
     * C11 用 setFixedSize 把小框钉得更死、C13 换 TextureView 但缓冲仍按视图尺寸走、
     * C13 那版等比缩放矩阵更是压在了「已经缩好」的画面上 —— 三次都没打中这一点；
     * 用户把预览窗捏大到接近屏尺寸就"正常了"，正是这条式子的反面证据。
     *
     * 钉成屏尺寸之后 frame == viewport，缓冲里就是完整画面。剩下的「缩进小框」这一步
     * **不需要我们做**：TextureView 会把缓冲拉伸到自己的视图边界
     * （AOSP 源码坐实：{@code Layer::draw} 里 textureMatrix = 层尺寸 ⇄ 缓冲像素尺寸
     * 的双向映射，再与我们 setTransform 的矩阵复合）。框与屏同比例是 {@link #fitBox}
     * 保证的，所以这一拉伸天生就是「整块、等比、居中」，一个矩阵都不必加。
     *
     * force：视图尺寸一变，TextureView 自己就会把默认缓冲尺寸改回视图大小
     * （{@code onSizeChanged} 里那句 {@code setDefaultBufferSize(getWidth(), getHeight())}，
     * 且在回调 onSurfaceTextureSizeChanged 之前），"同一尺寸不钉第二遍"那个省事的判断
     * 正好会把这次必须的补钉挡掉 —— 所以补钉那一路必须强制。
     */
    private void pinBuffer(SurfaceTexture st, boolean force) {
        if (st == null) st = mapTv.isAvailable() ? mapTv.getSurfaceTexture() : null;
        if (st == null) return;                                  // 纹理还没起来
        int[] src = pip == null || model == null ? null : pip.slotOutputSize(model.carMapSlot);
        if (src == null || src[0] <= 0 || src[1] <= 0) return;   // 屏还没建：知道尺寸那次再钉
        if (!force && src[0] == pinW && src[1] == pinH) return;  // 同一尺寸不钉第二遍
        try {
            st.setDefaultBufferSize(src[0], src[1]);
            pinW = src[0];
            pinH = src[1];
            Log.i(TAG, "预览缓冲钉成屏尺寸 " + pinW + "x" + pinH + "（视图 " + texW + "x" + texH
                    + (force ? "，尺寸刚被 TextureView 改回视图大小，补钉" : "") + "）");
        } catch (Throwable t) {
            pinW = 0;
            pinH = 0;
            Log.w(TAG, "预览缓冲钉尺寸失败（交给守护进程缩放那条兜底）", t);
        }
    }

    /** 借面用的那块输出面：只在这里创建，缓存复用（纪律 3）。 */
    private Surface ensureSurface() {
        if (!mapTv.isAvailable()) return null;
        if (mapSurf != null && !mapSurf.isValid()) dropSurface();   // 被谁释放过：重建一块
        if (mapSurf == null) mapSurf = new Surface(mapTv.getSurfaceTexture());
        return mapSurf;
    }

    private void dropSurface() {
        if (mapSurf == null) return;
        try { mapSurf.release(); } catch (Throwable ignore) {}
        mapSurf = null;
    }

    private void tryBorrow() {
        if (pip == null || !active || model == null) return;
        // 换槽先还再判：canBorrow 看见本板还欠着上一槽会直接判成借不到，
        // 不先还就会白闪一拍卡片（设置里把「导航画面来自」从 1 号改 2 号）
        if (held != 0 && held != model.carMapSlot) giveBack();
        if (plan() != CarHomeCfg.SidePlan.LIVE) { giveBack(); refresh(); return; }
        if (held == model.carMapSlot) return;                 // 已经借到了，别重复挂面
        pinBuffer(null, false);   // 挂面之前把缓冲几何钉成屏尺寸：递给屏的那块面必须与屏等大
        Surface sf = ensureSurface();
        if (sf == null) return;                               // 纹理还没起来，等 available
        int w = mapTv.getWidth(), h = mapTv.getHeight();
        if (w <= 0 || h <= 0) return;                         // 还没布局，等布局稳定那一拍
        if (pip.borrowSlot(model.carMapSlot, sf, w, h)) {
            held = model.carMapSlot;
            fitBox();           // 知道屏的真实尺寸了：重摆框 + 按屏尺寸钉缓冲（C14）
            placeBox();
        }
        refresh();
    }

    private void giveBack() {
        if (held == 0) return;
        if (pip != null) pip.giveBackSlot(held);
        held = 0;
    }

    /**
     * 两种外观位：玻璃（雾层）与底板（圆角不透明填充），各自先比较后赋值（审计 M4 ——
     * Skin.round 每次都要造一个新的 GradientDrawable，每拍新建会把背景层重绘一遍）。
     *
     * 底板圆角 + 不透明填充正是「卡片叠层感」的来源，所以「借到画面且开着玻璃」时必须摘掉，
     * 让壁纸直接从画面底下透出来；批次 C15 起「PIP 模式还没借到画面」那段空窗期也摘掉
     * （plateOn=false）—— 否则一块实心卡片就顶在壁纸上，那正是用户看到的那块「占位」。
     */
    private void applyLook(boolean glassOn, boolean plateOn) {
        if (glassOn != glassLook) {
            glassLook = glassOn;
            if (!glassOn) {
                glassSig = null;
                glassShown = null;
            }
        }
        if (plateOn != plate) {
            plate = plateOn;
            box.setBackground(plateOn
                    ? Skin.round(Skin.c(R.color.card), PipBoard.CARD_CORNER_DP) : null);
        }
    }

    /**
     * 盖在画面上的全息玻璃。签名（壁纸那张位图的实例与世代 + 屏幕尺寸 + 矩形 + 遮罩
     * + 四个参数 + 底色）没变就直接返回 —— 心跳每拍也会走 refresh，绝不能每拍取色模糊。
     */
    private void updateGlass(boolean on) {
        if (!on) {
            glassSig = null;
            glassShown = null;
            if (glass.getVisibility() != GONE) glass.setVisibility(GONE);
            if (glass.getDrawable() != null) glass.setImageDrawable(null);
            return;
        }
        Context c = getContext();
        DisplayMetrics dm = c.getResources().getDisplayMetrics();
        int w = box.getWidth(), h = box.getHeight();
        if (w <= 1 || h <= 1) return;                 // 还没布局，等摆位监听回来补
        int[] at = new int[2];
        box.getLocationOnScreen(at);
        Bitmap wall = wallpaperForGlass();
        String sig = (wall == null ? "-" : System.identityHashCode(wall) + "/"
                + wall.getGenerationId()) + '|' + dm.widthPixels + 'x' + dm.heightPixels
                + '|' + at[0] + ',' + at[1] + ',' + w + 'x' + h
                + '|' + model.wallDim + '|' + model.carMapClear + ',' + model.carMapFog
                + ',' + model.carMapFade + ',' + model.carMapBlur + '|' + Skin.c(R.color.ground);
        if (sig.equals(glassSig) && glassShown != null && glass.getVisibility() == VISIBLE) {
            return;
        }
        Bitmap b = MapGlass.get(c, model, wall, new Rect(at[0], at[1], at[0] + w, at[1] + h),
                dm.widthPixels, dm.heightPixels, sig);
        if (b == null) { glassSig = null; return; }   // 框还不合尺寸，等摆位定了再说
        glassSig = sig;
        glassShown = b;
        glass.setImageBitmap(b);                      // 只有签名变了才走到这里（一次重绘）
        if (glass.getVisibility() != VISIBLE) glass.setVisibility(VISIBLE);
    }

    /**
     * 取色用的壁纸就是 HomeActivity 铺在 root 上的那一份（同一个缓存实例，不再解一遍码）。
     * 动态壁纸在播时静态图根本没上屏，拿它取色就是拿一块看不见的颜色去糊 —— 返回 null，
     * 让 MapGlass 落回本页底色。
     */
    private Bitmap wallpaperForGlass() {
        if (model == null) return null;
        String path = Skin.currentWall(model);
        if (path == null || path.isEmpty()) return null;
        if (model.wallVideo != null && !model.wallVideo.isEmpty()) return null;
        DisplayMetrics dm = getContext().getResources().getDisplayMetrics();
        try {
            return Wallpaper.loadForScreen(getContext(), path, dm.widthPixels, dm.heightPixels);
        } catch (Throwable t) {
            return null;
        }
    }

    private static TextView text(Context c, float sp, int colorRes, boolean bold) {
        TextView t = new TextView(c);
        t.setTextSize(sp);
        t.setTextColor(Skin.c(colorRes));
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setMaxLines(1);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setIncludeFontPadding(false);
        return t;
    }

    /** FrameLayout 里的铺满层（预览面 / 玻璃 / 遮罩 / 卡片都是它）。 */
    private static LayoutParams fill() {
        return new LayoutParams(-1, -1);
    }

    private static LinearLayout.LayoutParams rowLP(Context c, float topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = dp(c, topDp);
        return lp;
    }

    private static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    /** 先比较后赋值（审计 M4）：文本没变不 setText。 */
    private static void set(TextView tv, String s) {
        String v = s == null ? "" : s;
        if (!v.contentEquals(tv.getText())) tv.setText(v);
    }
}
