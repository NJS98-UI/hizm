package com.seagull.floatdesktop;

/**
 * 批次 C3：驻车页车辆轮廓的纯几何 —— 形状单位制下的坐标表，零 Android 依赖。
 *
 * 为什么单独一个类：VehicleView 要拿它拼 Path，而「形状是否闭合、轮拱是否压到地面、
 * 等比适配会不会越界」这些是能脱离设备钉死的，抽成纯数就能进 JVM 自检
 * （VehicleShapeCheck）。改坐标只改这里，渲染侧不许自己加魔法数。
 *
 * 坐标系：形状空间 1000 × 320（长:高 = 3.125:1，轿跑侧视比例），x 向右、y 向下，
 * 地面线 y=302。渲染侧用 VehicleShape.fit() 把它等比塞进视图，绝不拉伸。
 * 车型是 SU7 风格溜背轿跑的侧视剪影（自绘，不含任何厂商素材）。
 */
public final class VehicleShape {

    private VehicleShape() { }

    /** 形状空间尺寸与地面线。 */
    public static final float SW = 1000f;
    public static final float SH = 320f;
    public static final float GROUND = 302f;

    /** 段类型：直线到 (x,y)；半圆拱（arcTo，起点在右、逆时针过顶落到左）。 */
    public static final int LINE = 0;
    public static final int ARCH = 1;

    /**
     * 车身轮廓，每段 5 个数 {type, x, y, rUnused, rUnused}；ARCH 段的
     * x,y = 轮心，第 5 位 = 半径。路径顺序：前保下沿 → 鼻 → 机盖 → 风挡 →
     * 车顶 → 溜背 → 尾 → 后保 → 底边（右→左，含两个轮拱）→ 闭合。
     */
    public static final float[] BODY = {
            LINE, 30f, 234f, 0f, 0f,
            LINE, 10f, 226f, 0f, 0f,
            LINE, 4f, 202f, 0f, 0f,
            LINE, 14f, 174f, 0f, 0f,
            LINE, 46f, 156f, 0f, 0f,
            LINE, 96f, 144f, 0f, 0f,
            LINE, 210f, 132f, 0f, 0f,
            LINE, 300f, 124f, 0f, 0f,     // cowl（机盖后沿）
            LINE, 400f, 52f, 0f, 0f,      // 风挡上沿
            LINE, 500f, 40f, 0f, 0f,      // 车顶最高点
            LINE, 600f, 48f, 0f, 0f,
            LINE, 700f, 74f, 0f, 0f,      // 溜背
            LINE, 800f, 104f, 0f, 0f,
            LINE, 880f, 120f, 0f, 0f,
            LINE, 950f, 130f, 0f, 0f,
            LINE, 988f, 146f, 0f, 0f,
            LINE, 996f, 176f, 0f, 0f,     // 尾端
            LINE, 988f, 208f, 0f, 0f,
            LINE, 966f, 234f, 0f, 0f,     // 后保下沿
            LINE, 836f, 234f, 0f, 0f,
            ARCH, 770f, 234f, 68f, 0f,    // 后轮拱
            LINE, 278f, 234f, 0f, 0f,
            ARCH, 215f, 234f, 68f, 0f,    // 前轮拱
            LINE, 30f, 234f, 0f, 0f,      // 回到起点（闭合）
    };

    /** 轮拱最低点（= 底边线），轮廓与轮拱必须共用它，自检钉死。 */
    public static final float SILL = 234f;

    /** 侧窗（深色玻璃）多边形，{x,y} 交替，自动闭合。 */
    public static final float[] GLASS = {
            372f, 108f,
            412f, 66f,
            520f, 54f,
            612f, 62f,
            686f, 96f,
            660f, 106f,
            404f, 114f,
    };

    /** 轮：{cx, cy, r} × 2（前、后），r 与轮拱同心略小，露出轮胎边。 */
    public static final float[] WHEELS = {
            215f, 234f, 60f,
            770f, 234f, 60f,
    };

    /** 轮毂半径（画五辐用）。 */
    public static final float RIM = 34f;

    /** 前大灯刀片：{x,y} 交替四边形。 */
    public static final float[] HEADLAMP = {
            52f, 158f, 108f, 146f, 116f, 156f, 58f, 168f,
    };

    /** 尾灯带：{x,y} 交替四边形。 */
    public static final float[] TAILLAMP = {
            928f, 140f, 986f, 150f, 984f, 166f, 926f, 158f,
    };

    /** 腰线（一条贯穿的折线，{x,y} 交替）：低置的轿跑肩线。 */
    public static final float[] BELT = {
            120f, 168f, 420f, 156f, 700f, 150f, 940f, 148f,
    };

    /** 侧裙高光（底边上方一条细亮线）：{x1,y1,x2,y2}。 */
    public static final float[] SKIRT = {150f, 228f, 860f, 228f};

    /** 门把手：{x, y, w, h} × 2。 */
    public static final float[] HANDLES = {
            470f, 150f, 44f, 7f,
            596f, 148f, 44f, 7f,
    };

    /** B 柱（玻璃中间那道竖隔）：{x1,y1,x2,y2}。 */
    public static final float[] PILLAR = {534f, 54f, 522f, 110f};

    /** 形状宽高比（等比适配用，恒正）。 */
    public static float aspect() {
        return SW / SH;
    }

    /**
     * 等比适配 + 摆位（批次 C3 的核心不变量，全部由 VehicleShapeCheck 钉住）：
     * 在 (w × h) 的画布（= 整页）里按位姿求形状盒。返回 3 个 float
     * {left, top, size} —— size = 每 1 形状单位占多少像素，渲染侧拿它乘坐标即可；
     * 位图路径（preset / 用户上传）用同一个 size 算 dst 矩形，两条路径不会长歪。
     *
     * 位姿语义（和 LauncherModel.vehX/vehY 的注释一致）：
     *   xRatio = 车盒**水平中心**占页宽的比例；
     *   yRatio = 车盒**底边**（地面线）占页高的比例 —— 以底边为锚，放大时车向上长，
     *            「停在同一条路上」，不会出现越放大越往地下沉的观感。
     *
     * 四条硬规矩：
     *   1. w 或 h <= 0（首帧未测量）→ size 返回 0，调用侧必须直接 return，不画；
     *   2. 任何 scale、任何位姿都不许超出画布（left/top >= 0 且右下不越界），
     *      越界既露边也会让描边和投影被切一半；
     *   3. 只等比，绝不为填满高度而拉伸 —— 压扁是「图片贴上去」感的头号来源；
     *   4. size 对 scale 单调不减：把旋钮往右拧，车只能变大或顶到上限，不能变小。
     */
    public static float[] fit(int w, int h, float xRatio, float yRatio, float scale) {
        return place(w, h, SW, SH, xRatio, yRatio, scale);
    }

    /**
     * 通用等比摆位：把 sw × sh 的源（形状单位，或用户上传图 / preset 图的像素）
     * 塞进 w × h 的画布。锚位、上限、单调性规则和 {@link #fit} 完全一致 ——
     * 位图路径和自绘路径共用这一份算法，两条路的车才不会一个偏左一个偏右。
     * 返回 {left, top, size}，size = 每 1 **源单位** 占多少像素。
     */
    public static float[] place(int w, int h, float sw, float sh,
                               float xRatio, float yRatio, float scale) {
        if (w <= 0 || h <= 0 || sw <= 0f || sh <= 0f) return new float[]{0f, 0f, 0f};
        float s = scale <= 0f ? 1f : Math.min(scale, 3f);
        // 基准盒：宽吃页宽 50%、高吃页高 34%，取小的那个。剩下的是底栏、
        // 右侧内容区和天空，所以车不会一进来就把座舱糊满
        float size = Math.min((w * 0.50f) / sw, (h * 0.34f) / sh) * s;
        // 顶到画布上限就停住：先钳 size 再算 left/top，否则越界 + left 变负
        size = Math.min(size, Math.min(w / sw, h / sh));
        float dw = sw * size, dh = sh * size;
        float left = clamp(w * CarHomeCfg.ratio(xRatio, 0.27f) - dw / 2f, 0f, w - dw);
        // yRatio 默认 0.68 = 信息层上列与车辆互不压的最低默认值，见 LauncherModel.vehY
        float top = clamp(h * CarHomeCfg.ratio(yRatio, 0.68f) - dh, 0f, h - dh);
        return new float[]{left, top, size};
    }

    private static float clamp(float v, float lo, float hi) {
        return hi < lo ? lo : Math.max(lo, Math.min(v, hi));
    }

    /** 轮心是否落在底边线上（轮廓与轮必须同心，否则轮拱切不进车身）。 */
    public static boolean wheelsOnSill() {
        for (int i = 0; i < WHEELS.length; i += 3) {
            if (Math.abs(WHEELS[i + 1] - SILL) > 0.01f) return false;
        }
        return true;
    }
}
