package com.seagull.floatdesktop;

import java.io.File;

/**
 * 批次 C 驻车首页：配置钳制 + 车辆图回退决策 —— 纯 Java，不碰任何 Android 类。
 *
 * 存在的理由有两件：
 *  1. 存档脏值（越界比例、负数毫秒、0 倍率）在 load 时统一收敛，别把事故带进渲染；
 *  2. 「用户图被删 / preset 图没放」这条回退链是整页不崩的关键，必须能被钉住测。
 * 两者都跟 Context 无关，所以抽在这里，CarHomeCheck 直接跑（含 File 存在性的用例用临时文件）。
 *
 * 跑法见 app/selfcheck/CarHomeCheck.java 头注释。
 */
final class CarHomeCfg {

    private CarHomeCfg() { }

    /** 车辆图最终来源。DRAW = 内置自绘剪影，永远可用，是回退链的地板。 */
    enum VehSrc { CUSTOM, PRESET, DRAW }

    /** 比例（0~1 开区间）：脏值回落默认。0 和 1 视为事故（贴边=看不见）。 */
    static float ratio(float v, float def) {
        return v > 0f && v < 1f ? v : def;
    }

    /** 倍率：允许区间 0.4~2.5，越界回落默认（0 会让车辆整块消失）。 */
    static float scale(float v, float def) {
        return v >= 0.4f && v <= 2.5f ? v : def;
    }

    /** 百分比（透明度一类）：0~100 之外是配置事故。 */
    static int pct(int v, int def) {
        return v >= 0 && v <= 100 ? v : def;
    }

    /**
     * 拖动用的比例钳制（批次 C12）：越界**夹到边界**，不像 ratio() 那样回落默认。
     * 差别是有意的：读档时 1.7 是脏值（该回默认），拖动时 1.7 只是「用户还想往右推」，
     * 回默认会让块突然跳回屏幕中间 —— 那是「拖不动」的手感事故。
     * 上下各留 2%：完全 0/1 会让块的中心贴到页边，只剩半块在屏上。
     */
    static float dragRatio(float v) {
        return v < 0.02f ? 0.02f : (v > 0.98f ? 0.98f : v);
    }

    /** 拖动/捏合用的倍率钳制：夹进 [0.4, 2.5]，与 scale() 同一区间，只是不回落默认。 */
    static float dragScale(float v) {
        return v < 0.4f ? 0.4f : (v > 2.5f ? 2.5f : v);
    }

    /** dp 尺寸（阴影半径、羽化宽度）：0 合法（= 关掉效果），上限防内存炸。 */
    static int dp(int v, int def, int max) {
        return v >= 0 && v <= max ? v : def;
    }

    /** 底栏自动收起时长：0 = 不自动收起（合法语义），负数才是脏值。 */
    static int hideMs(int v) {
        return v >= 0 ? v : 5000;
    }

    /** 画布槽号只认 1 / 2，其余（含 0、3、负数）落 2 —— 与 PipBoard 的槽语义一致。 */
    static int slot(int v) {
        return v == 1 ? 1 : 2;
    }

    /** 白底转透明阈值：0~80，0 = 等于关掉但语义模糊，所以按脏值处理回落默认 24。 */
    static int keyTh(int v) {
        return v > 0 && v <= 80 ? v : 24;
    }

    /**
     * 预设图探针：「这个 id 的图在不在」。目录、APK 内 assets 都只是一种实现 ——
     * 回退链只认这个接口，所以 VehicleArt 不必为了 assets 再抄一份判定逻辑。
     */
    interface Has { boolean has(String id); }

    /** 目录实现：id.png / id.webp 任一存在且非空。dir 为 null = 没有这个目录。 */
    static Has inDir(final File dir) {
        if (dir == null) return id -> false;
        return id -> readable(new File(dir, id + ".png").getPath())
                || readable(new File(dir, id + ".webp").getPath());
    }

    /** 多个探针取并集（内置 assets ∪ 用户可投图的 filesDir/veh）。 */
    static Has any(final Has... hs) {
        return id -> {
            for (Has h : hs) if (h != null && h.has(id)) return true;
            return false;
        };
    }

    /**
     * 车辆图回退链（决策表，渲染侧只认这一个入口）：
     *   imageMode=CUSTOM 且 customPath 可读 → CUSTOM
     *   否则 presetId 合法且有图            → PRESET
     *   否则                                → DRAW（自绘剪影，地板）
     * 任何一步都不许抛：路径为 null/空、探针为 null、目录不存在、文件是 0 字节，全部往下落。
     */
    static VehSrc resolve(boolean wantCustom, String customPath, String presetId, Has presets) {
        if (wantCustom && readable(customPath)) return VehSrc.CUSTOM;
        if (presetId != null && !presetId.isEmpty() && presets != null) {
            String safe = safeName(presetId);
            if (safe != null && presets.has(safe)) return VehSrc.PRESET;
        }
        return VehSrc.DRAW;
    }

    /**
     * preset id 白名单化（批次 C 安全边界）：vehPreset 是存档里用户可改的字符串，
     * 它会拼进文件路径，所以只认 [A-Za-z0-9_-]，且不许以 . 开头或含 ".." ——
     * 非法一律返回 null，调用侧落 DRAW，绝不拿它去拼路径。
     */
    static String safeName(String id) {
        if (id == null || id.isEmpty() || id.length() > 40) return null;
        if (id.charAt(0) == '.' || id.contains("..")) return null;
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.';
            if (!ok) return null;
        }
        return id;
    }

    /* ==================== 右侧内容区三态（批次 C7） ==================== */

    /** 驻车页右列显示什么：整个不出场、自绘氛围卡、还是画中画借来的真导航画面。 */
    enum SidePlan { NONE, CARD, LIVE }

    /**
     * 右列分流决策。三个入参都是已经判好的布尔，这里只做组合 ——
     * CarHomeCfg 保持纯 Java（不引 LauncherModel / PipBoard / Android），自检能直接跑。
     *
     * 批次 C15 改口径（用户：「右侧有一个玻璃卡片占住壁纸？不需要那个卡片占位」）：
     * 画中画模式只为**真画面**存在 —— 借不到面时整列不出现（NONE），不再退成自绘卡片
     * 占着壁纸。CARD 现在只有一个来源：用户在设置里明确选了「氛围卡片」。
     * 为什么不留占位：这一列本来就压在壁纸上，一块没有内容的圆角底板既是视觉噪音，
     * 也会被当成「卡住了」；想要固定卡片的人选 CARD 模式，两种意图从此分得开。
     */
    static SidePlan sidePlan(boolean off, boolean wantsPip, boolean canBorrow) {
        if (off) return SidePlan.NONE;
        if (!wantsPip) return SidePlan.CARD;
        return canBorrow ? SidePlan.LIVE : SidePlan.NONE;
    }

    /**
     * 「浮在壁纸上」的那几页（纯壁纸页 + 批次 C14 起的驻车页）该不该把底栏藏起来。
     * 两个来源各管一半，取「该藏的那一个」：
     *   · collapsed —— 批次 BB 的整栏收起（配合边距把画布拉满，是真布局变化）；
     *   · 悬浮页 + 用户设了默认收起 + 这次没点出来 —— 纯悬浮层偏移。
     * 收在纯函数里是因为这条式子同时被换页、轻点、整树重建三处调用，
     * 任何一处自己再判一遍就迟早打脸。
     *
     * 第二个入参刻意不叫 onWallpaper：驻车页进来之后它就是「这一页是不是把底栏浮着藏」，
     * 判的是页面性质，不是页面名字（HomeActivity.floatingPage）。
     */
    static boolean dockHidden(boolean collapsed, boolean floatingPage,
                              boolean hideByDefault, boolean peeked) {
        return collapsed || (floatingPage && hideByDefault && !peeked);
    }

    /* ==================== 地图预览：几何与全息玻璃（批次 C11） ==================== */

    /**
     * 完整画面按**原比例**塞进画布（fitInsideCanvas）：宽和高一起缩，返回画布内摆得下的
     * {宽, 高}（像素）。脏入参（任一边 <= 0）返回 null —— 调用侧保持上一次摆位，不猜。
     *
     * 为什么必须有这一条：旧实现宽度钉死 340dp、只跟着源比例改高度，再夹一个上限，
     * 于是「框的比例」和「那块屏的比例」根本不相等 —— 不等比的框一定会让画面变形，
     * 后面无论谁来缩放都补救不回来。所以这里宁可让框变窄，也绝不再动单边。
     *
     * 更正（批次 C13 复盘）：C11 曾把「只剩地图右上角一块」归因于这个不等比，判断错了。
     * 裁切发生在缓冲几何那一侧（批次 C14 定案），与框的比例无关。等比框这一条仍然必须成立 ——
     * 显示层 TextureView 是把整块缓冲**拉伸**到自己的视图边界的（AOSP Layer::draw），
     * 框与屏同比例，这一拉伸才既不裁也不扁；比例一旦不等，画面就是被拉扁的那一种错法。
     * **不许用裁切去模拟融合。**
     */
    static int[] fitInside(int srcW, int srcH, int maxW, int maxH) {
        if (srcW <= 0 || srcH <= 0 || maxW <= 0 || maxH <= 0) return null;
        int w = maxW;
        int h = (int) Math.round((double) maxW * srcH / srcW);
        if (h > maxH) {                                   // 高度顶不住 → 反过来由高度定宽
            h = maxH;
            w = (int) Math.round((double) maxH * srcW / srcH);
        }
        return new int[]{Math.max(1, w), Math.max(1, h)};
    }

    /**
     * 边缘消散带的宽度（像素）：按**短边**的百分比算，上限 50%。
     * 上限不是装饰 —— 带子一旦超过短边的一半，两条带就在中间汇合，整块玻璃全糊住，
     * 「若隐若现」变成「什么都看不见」。0 = 不留消散带（整块均匀雾，也是合法设置）。
     */
    static int fadeBand(int w, int h, int fadePct) {
        int shortSide = Math.min(w, h);
        if (shortSide <= 1) return 0;
        int p = Math.min(50, pct(fadePct, 25));
        return (int) Math.round((double) shortSide * p / 100.0);
    }

    /**
     * 这一像素有多「靠中心」：0 = 最外圈，1 = 已经进入带内。
     * band <= 0 时全图按带内算（没有消散带）。坐标出界按最外圈，绝不抛。
     */
    static float edgeIn(int x, int y, int w, int h, int band) {
        if (band <= 0) return 1f;
        int d = Math.min(Math.min(x, w - 1 - x), Math.min(y, h - 1 - y));
        if (d < 0) return 0f;
        float t = d / (float) band;
        return t > 1f ? 1f : t;
    }

    /**
     * 这一像素上玻璃该有多实（alpha 0~255）—— 三层参数里的两层都在这里：
     *
     *   中心雾 = 100% - innerClarity（清晰度 0.7 → 正中只压 30% 的雾，地图仍是主角）
     *   最外沿 = 255（全实）：地图的边在这里彻底散进背景，预览窗不再有可见的矩形边界
     *              —— 这才是「边缘交给雾化」的落点，不是靠裁掉一截来装融合
     *   outerFog = 雾从哪儿开始堆：0 → 雾只贴最外一小条（k=2，u²），
     *              100 → 从中心就一路线性糊到边（k=1）。
     *              消散宽度设 0 是另一码事：那时全图一片均匀薄雾，边上不再渐隐，
     *              预览窗那条矩形直边会重新露出来 —— 想要「看不见边界」就别把它设 0
     *
     * u = 1 - 靠心度，alpha = 中心雾 + (255 - 中心雾) * u^k。入参全部先钳制：
     * 这一层的脏值只该让画面变糊或变干净，不该让 alpha 溢出成一块黑。
     */
    static int fogAlpha(float inner, int clearPct, int fogPct) {
        double t = inner < 0f ? 0d : (inner > 1f ? 1d : inner);
        int base = 255 * (100 - pct(clearPct, 70)) / 100;
        double k = 2d - pct(fogPct, 35) / 100d;
        double u = 1d - t;
        return base + (int) Math.round((255 - base) * Math.pow(u, k));
    }

    /**
     * 浓度百分比 → alpha 浮点（0~1）。钳在 5~100：0% 等于把地图抹没，那是事故不是设置，
     * 真不想要画面应该把「这一列显示什么」关掉，而不是把浓度拉到底。
     */
    static float opacityF(int v) {
        int p = v < 5 ? 5 : (v > 100 ? 100 : v);
        return p / 100f;
    }

    /* ==================== 信息层文本（批次 C6） ==================== */

    /**
     * 组件文字颜色（批次 C15）：0 = 跟随主题（Skin 那一套 text/text_dim），其余就是 ARGB 色值。
     *
     * 为什么 alpha 为 0 的色值算脏值：那是「完全透明的字」，用户看见的是「文字没了」，
     * 与「跟随主题」在界面上的区别只有一次误操作 —— 一律当没设，回落跟随主题。
     * 其余通道原样保留：纯黑（0xFF000000）是合法选择（浅色壁纸上的常规做法）。
     */
    static int textColor(int v) {
        return (v >>> 24) == 0 ? 0 : v;
    }

    /**
     * 弱化行（日期 / 农历 / 天气 / 副标题）用**同一支色**降 alpha，绝不另配一个颜色：
     * 两列 + 时钟必须是一套字，用户选了什么色，弱化的那几行只是变淡。
     * 0 原样返回 0（调用侧改回主题的 text_dim）。
     */
    static int dimOf(int color, int alphaPct) {
        if (color == 0) return 0;
        int a = Math.round(255f * pct(alphaPct, 68) / 100f);
        return (a << 24) | (color & 0x00FFFFFF);
    }

    private static final String[] WEEK_CN = {"日", "一", "二", "三", "四", "五", "六"};

    /** 问候行最长字数：这一行是氛围不是正文，长了会压掉车辆与侧栏。 */
    private static final int GREET_MAX = 40;

    /**
     * 日期行「10月26日 周一」。dayOfWeek 用 Calendar 口径（1=周日 … 7=周六）。
     * 两条回退各管一半：星期脏了只丢星期，日期脏了整行丢掉 —— 报错的日期比没日期更糟。
     */
    static String dateLine(int month, int day, int dayOfWeek, boolean showWeek) {
        if (month < 1 || month > 12 || day < 1 || day > 31) return "";
        String s = month + "月" + day + "日";
        if (showWeek && dayOfWeek >= 1 && dayOfWeek <= 7) s += " 周" + WEEK_CN[dayOfWeek - 1];
        return s;
    }

    /**
     * 问候行：关 → ""（调用方按空串隐藏整行）；开但用户把字删光 → 退时段问候。
     * 所以「开着问候、文本为空」不会留一行空白，也不会让整行凭空消失。
     */
    static String greeting(boolean on, String text, int hour) {
        if (!on) return "";
        String t = flat(text);
        return t.isEmpty() ? timed(hour) : clip(t, GREET_MAX);
    }

    /** 时段问候（用户没写话时的地板）：边界取日常作息，不追求天文精度。 */
    static String timed(int hour) {
        int h = hour >= 0 && hour <= 23 ? hour : 12;   // 脏小时按正午，不许抛
        if (h < 5) return "夜深了，注意休息。";
        if (h < 11) return "早上好，今天也交给我。";
        if (h < 13) return "中午好，记得吃饭。";
        if (h < 18) return "下午好，路况平稳。";
        if (h < 23) return "晚上好，回家路上小心。";
        return "夜深了，注意休息。";
    }

    /**
     * 天气 · 位置行：两段都缺才返回 ""。天气没取到时调用方传空串（而不是
     * Weather.summary 的「未获取」占位），驻车页宁可少一行，也不要一行「取不到」。
     */
    static String metaLine(String weather, String city) {
        String w = flat(weather), c = flat(city);
        if (w.isEmpty()) return c;
        if (c.isEmpty()) return w;
        return w + " · " + c;
    }

    /**
     * 一行化清洗：空白与控制字符（换行、制表）压成一个空格、去首尾、剔除零宽字符。
     * 用户从备忘录粘一句带换行的话，不许因此把桌面顶开一行。
     */
    private static String flat(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length());
        boolean pending = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\u200B' || c == '\uFEFF' || c == '\uFFFC') continue;
            if (Character.isWhitespace(c) || Character.isISOControl(c)) {
                pending = b.length() > 0;
                continue;
            }
            if (pending) { b.append(' '); pending = false; }
            b.append(c);
        }
        return b.toString();
    }

    /** 按码点截断（代理对不许切半），超字数补省略号。 */
    private static String clip(String s, int maxCp) {
        if (s.codePointCount(0, s.length()) <= maxCp) return s;
        return s.substring(0, s.offsetByCodePoints(0, maxCp)) + "…";
    }

    private static boolean readable(String path) {
        if (path == null || path.isEmpty()) return false;
        try {
            File f = new File(path);
            return f.isFile() && f.length() > 0 && f.canRead();
        } catch (Throwable t) {
            return false;
        }
    }
}
