package com.seagull.floatdesktop;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 驻车页信息层（批次 C6 建，C12 起两列可自由摆位）：左上「此刻」列 + 左下「这台车」列，
 * 全部配置驱动。
 *
 * 批次 C12 加的三件事都只落在这一层：
 *  · 两列各挂一个 Drag（按住拖 = 挪位置，点一下或长按不动 = 这一列的菜单），
 *    摆位走 BlockPlace，口径与壁纸页那七块一致；
 *  · carTopOn / carNameOn 控两列显隐（编辑菜单里的「删除 / 添加」）；
 *  · 列宽随文字变，所以每次 refresh 末尾都要按中点比例重摆一次。
 *
 * 为什么分两列而不是排成一列：默认位姿下车辆横在中间那条带（底边 68% 高、车高约 34%，
 * 也就是占 34%~68%），一整列文字往下堆一定会压到车顶。所以只取上下两条空带 ——
 * 上列是时钟/日期/农历/问候/天气·位置，下列是车型名与副标题，车辆横在中间不被打扰。
 * 用户把 vehY 拖高或拖低时可能与文字叠上，那是他自己在调构图，本页不做碰撞避让
 * （要做对得先量车辆的实际不透明盒，代价远大于收益）。
 *
 * 四条纪律（详见 CarHomePage 头注释，这里落信息层那几条）：
 *  1. 原位改文字：set() 先比较再赋值；一分钟只写一次时钟，跨零点才整块翻新。
 *     隐藏的行是 GONE 不是空串，绝不留空行顶开下面的内容。
 *  2. 不缓存配置副本：每次刷新都从 LauncherModel 现读；脏检查位只在 CarClockView 里。
 *  3. 周期只有 Heartbeat：本视图不起 Handler，可见性由宿主 setActive 管，不可见不 tick。
 *  4. 颜色只在建视图时取一次：themeId/dayNight/fontScale 全在 skinSignature 里，
 *     换肤一定走整树重建，所以这里不留 applySkin() 第二条路（VehicleView 同理）。
 */
final class CarInfoView extends FrameLayout {

    private final LauncherModel model;
    /**
     * 整页刷新出口（由 CarHomePage 传进来）。本类只管自己两列，但「复位摆位」会连车身的
     * 位姿一起改、隐藏某一列后把手也要跟着收 —— 那都是页面上的事，得叫页面自己来。
     */
    private final Runnable pageRefresh;

    /** 两列各自是一个可拖动块（批次 C12）：摆位走 BlockPlace，口径与壁纸页那七块一致。 */
    private final LinearLayout topCol;
    private final LinearLayout nameCol;

    private final CarClockView clock;
    private final TextView date;
    private final TextView lunar;
    private final TextView greet;
    private final TextView meta;
    private final TextView name;
    private final TextView sub;

    /** 上一拍写进时钟的分钟数、上一次翻新的日期键 —— 都只为了「没变就什么都不做」。 */
    private String lastMinute = "";
    private String lastDay = "";

    CarInfoView(Context c, LauncherModel m, Runnable pageRefresh) {
        super(c);
        this.model = m;
        this.pageRefresh = pageRefresh;
        setClickable(false);     // 整页不吃触摸：手势与悬浮控件归 HomeActivity 收

        // ---- 上列：此刻 ----
        clock = new CarClockView(c, m);
        date = line(c, 15f, R.color.text_dim, 4f, 0f);
        lunar = line(c, 13f, R.color.text_dim, 2f, 0f);
        greet = line(c, 15f, R.color.text, 10f, 0f);
        meta = line(c, 13f, R.color.text_dim, 4f, 0f);
        topCol = column(c);
        topCol.addView(clock, row(c, 0f));
        topCol.addView(date);
        topCol.addView(lunar);
        topCol.addView(greet);
        topCol.addView(meta);
        addView(topCol, free(c));
        topCol.setOnTouchListener(new Drag(topCol,
                (dx, dy) -> BlockPlace.shiftBy(topCol, getWidth(), getHeight(), dx, dy, dp(c, INSET_DP)),
                () -> colMenu(true), () -> colMenu(true), () -> savePos(topCol, true), null));

        // ---- 下列：这台车 ----
        name = line(c, 28f, R.color.text, 0f, 0.02f);
        name.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        sub = line(c, 14f, R.color.text_dim, 3f, 0.22f);   // 拉开字距：副标题是一行刻字
        nameCol = column(c);
        nameCol.addView(name);
        nameCol.addView(sub);
        addView(nameCol, free(c));
        nameCol.setOnTouchListener(new Drag(nameCol,
                (dx, dy) -> BlockPlace.shiftBy(nameCol, getWidth(), getHeight(), dx, dy, dp(c, INSET_DP)),
                () -> colMenu(false), () -> colMenu(false), () -> savePos(nameCol, false), null));
    }

    /** 页边留白：与壁纸页、预览窗同一个数。 */
    private static final float INSET_DP = 8f;

    /** 两列都从左上角按 margin 摆位（批次 C12 之前是四角贴边，那是「不能动」的实现方式）。 */
    private static FrameLayout.LayoutParams free(Context c) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.LEFT);
        lp.leftMargin = dp(c, 24f);
        lp.topMargin = dp(c, INSET_DP);
        return lp;
    }

    /**
     * 把两列摆到存档比例上。文本变了（车名长短、有没有农历行）列宽就变，
     * x 是中点比例，所以每次 refresh 末尾都要重摆一次才不会看着偏了。
     */
    void place() {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        int inset = dp(getContext(), INSET_DP);
        BlockPlace.apply(topCol, w, h, model.carTopX, model.carTopY, inset);
        BlockPlace.apply(nameCol, w, h, model.carNameX, model.carNameY, inset);
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        place();
    }

    /** 松手落盘：top=true 记「此刻」列，false 记「这台车」列。 */
    private void savePos(android.view.View col, boolean top) {
        float[] r = BlockPlace.ratiosOf(col, getWidth(), getHeight());
        if (r == null) return;
        if (top) {
            model.carTopX = CarHomeCfg.dragRatio(r[0]);
            model.carTopY = CarHomeCfg.dragRatio(r[1]);
        } else {
            model.carNameX = CarHomeCfg.dragRatio(r[0]);
            model.carNameY = CarHomeCfg.dragRatio(r[1]);
        }
        model.save();
    }

    /**
     * 点一下 / 长按不动 = 这一列自己的菜单（批次 C12「添加 / 删除」落在文字块上的样子）。
     * 「复位整页摆位」走 model.resetCarPlace() 这一个出口：默认值只有 LauncherModel 里一份，
     * 这里再抄一遍就迟早和设置页、恢复出厂对不上号。
     * 菜单里只有「隐藏」没有「显示」：列一藏起来触摸就落不到它身上，这条菜单也就点不到了，
     * 要恢复请走空白长按 → 组件管理。
     */
    private void colMenu(boolean top) {
        String[] items = {"隐藏这一列", "复位整页摆位"};
        new AlertDialog.Builder(getContext())
                .setTitle(top ? "「此刻」这一列" : "「这台车」这一列")
                .setItems(items, (d, w) -> {
                    d.dismiss();
                    if (w == 0) {
                        if (top) model.carTopOn = false;
                        else model.carNameOn = false;
                        model.save();
                    } else {
                        model.resetCarPlace();
                    }
                    pageRefresh.run();
                })
                .setNegativeButton("完成", null)
                .show();
    }

    /** 刷新入口：配置变了 / 回到本页 / 跨零点都走这里，内部一律先比较后赋值。 */
    void refresh() {
        if (model == null) return;
        // 整列显隐先看（批次 C12）：GONE 不是 INVISIBLE —— 留着高度就还在原位顶着一块空位
        show(topCol, model.carTopOn);
        show(nameCol, model.carNameOn);
        java.util.Calendar now = java.util.Calendar.getInstance();
        int year = now.get(java.util.Calendar.YEAR);
        int month = now.get(java.util.Calendar.MONTH) + 1;
        int day = now.get(java.util.Calendar.DAY_OF_MONTH);
        int dow = now.get(java.util.Calendar.DAY_OF_WEEK);
        int hour = now.get(java.util.Calendar.HOUR_OF_DAY);

        lastMinute = SysOps.clockHHmm();
        lastDay = dayKey(year, month, day);

        clock.setTime(lastMinute);
        clock.syncStyle();          // 字形/倍率变了才重量一次，没变连 requestLayout 都不发

        set(date, CarHomeCfg.dateLine(month, day, dow, model.carShowWeek));
        // 农历超表（表外年份）lineFor 返回空串 → 整行 GONE，不显示半截
        set(lunar, model.carShowLunar ? LunarCalendar.lineFor(year, month, day) : "");
        set(greet, CarHomeCfg.greeting(model.greetingOn, model.greetingText, hour));
        // 传原始 weatherSummary：没取到时是空串，宁可不显示，也不摆一行「未获取」
        set(meta, CarHomeCfg.metaLine(model.weatherSummary, model.weatherCity));
        set(name, model.vehName);
        set(sub, model.vehSub);
        paint();          // 批次 C15：字色（跟随主题 / 用户选的那一支）先落到各视图
        place();          // 行的显隐会改列宽，中点比例下必须跟着重摆
    }

    /**
     * 批次 C15：文字颜色统一出口。0 = 跟随主题（Skin 那一套），否则用用户选的色。
     *
     * 为什么弱化行不另配一个色：两列 + 时钟必须是**一套字**，用户选了「香槟金」，
     * 日期那几行只是同一支金变淡（`CarHomeCfg.dimOf` 按比例降 alpha），
     * 而不是突然冒出一行灰。0 时仍然走主题的 text_dim（那是主题设计的一部分）。
     *
     * 先比较后赋值（审计 M4）：颜色没变就一次 setTextColor 都不发。
     */
    private void paint() {
        int base = model.carTextColor;
        int strong = base == 0 ? Skin.c(R.color.text) : base;
        int dim = base == 0 ? Skin.compDim() : CarHomeCfg.dimOf(base, 82);
        tint(greet, strong);
        tint(name, strong);
        tint(date, dim);
        tint(lunar, dim);
        tint(meta, dim);
        tint(sub, dim);
        clock.setInk(strong);     // 自绘时钟不吃 TextView 那套，把色交给它
    }

    private static void tint(TextView tv, int color) {
        if (tv.getCurrentTextColor() != color) tv.setTextColor(color);
    }

    /**
     * Heartbeat 每拍一次（只在页面可见时挂着）。绝大多数秒只做两次字符串比较。
     */
    void tick() {
        String m = SysOps.clockHHmm();
        if (m.equals(lastMinute)) return;
        java.util.Calendar now = java.util.Calendar.getInstance();
        String d = dayKey(now.get(java.util.Calendar.YEAR),
                now.get(java.util.Calendar.MONTH) + 1,
                now.get(java.util.Calendar.DAY_OF_MONTH));
        if (!d.equals(lastDay)) { refresh(); return; }   // 跨零点：星期/农历/问候全要翻新
        lastMinute = m;
        clock.setTime(m);
    }

    /** 日期键：tick 与 refresh 共用一个算法，不然「今天」在两处口径不一致会反复整块翻新。 */
    private static String dayKey(int year, int month, int day) {
        return year + "-" + month + "-" + day;
    }

    /* ------------------------- 建视图的小工具 ------------------------- */

    private static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setClickable(false);
        return l;
    }

    /** 列内一行：字号、颜色、行距、字距都在建的时候定死，之后只换文字。 */
    private static TextView line(Context c, float sp, int colorRes, float topDp, float track) {
        TextView t = new TextView(c);
        // 批次 C16：压在壁纸上的两列文字统一加投影（paint() 只改色，不碰这一层）
        t.setTextColor(Skin.c(colorRes));
        t.setShadowLayer(3f, 0f, 1.5f, Skin.shadow());
        t.setTextSize(sp);
        if (track > 0f) t.setLetterSpacing(track);
        t.setIncludeFontPadding(false);
        t.setMaxLines(1);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setLayoutParams(row(c, topDp));
        return t;
    }

    /** 行间距：dp 过一遍 density，绝不能用 px 常量（车机密度从 160 到 320 都有）。 */
    private static LinearLayout.LayoutParams row(Context c, float topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, topDp);
        return lp;
    }

    private static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics()));
    }

    /* ------------------------- 写文字的唯一出口 ------------------------- */

    /**
     * 先比较后赋值（审计 M4/M5）：文本没变不 setText，可见性没变不 setVisibility。
     * 空串一律 GONE —— 不是 INVISIBLE，留着高度就会把下面的行顶开。
     */
    private static void set(TextView tv, String s) {
        String v = s == null ? "" : s.trim();
        boolean show = !v.isEmpty();
        if (show && !v.contentEquals(tv.getText())) tv.setText(v);
        int want = show ? VISIBLE : GONE;
        if (tv.getVisibility() != want) tv.setVisibility(want);
    }

    /** 整列显隐：同样先比较后赋值（审计 M4/M5），没变就一次 setVisibility 都不发。 */
    private static void show(android.view.View v, boolean on) {
        int want = on ? VISIBLE : GONE;
        if (v.getVisibility() != want) v.setVisibility(want);
    }
}
