package com.seagull.floatdesktop;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/**
 * 批次 C3：车辆层 —— 驻车页那台车的渲染器。
 *
 * 坐标一律来自 {@link VehicleShape}（形状单位 1000×320），本类只做三件事：
 * 等比摆位 → 选路（有车辆图画位图，没有画自绘剪影）→ 车底投影。
 * 形状长什么样、改哪个点，一律回 VehicleShape 改，这里不许出现坐标魔法数；
 * 图从哪来（用户上传 / 内置 preset / 回退）一律回 VehicleArt 与 CarHomeCfg 判，
 * 这里只认「位图为 null 就自绘」。两条路径共用 VehicleShape.place，
 * 所以自绘的车和照片的车在同一页里摆位规则完全一致。
 *
 * 车漆跟主题走：以 Skin.c(R.color.leaf) 为基色派生亮暗两端，所以换主题、切日夜
 * 车会跟着换色 —— 这是「不像图片贴上去」的第一条。取色全走 Skin，
 * 只有灯具色是物理常量（白光灯 / 红尾灯），不参与主题。
 *
 * 刷新纪律：本视图无自身动画，配置变了由 CarHomePage.refresh() 调 invalidate()。
 * Path / RectF / Paint 全部字段级复用，每帧只 reset；渐变按帧重建（一次 invalidate
 * 才建一轮，比缓存一堆随尺寸失效的 Shader 对象更划算）。
 */
public final class VehicleView extends View {

    private final LauncherModel model;

    private final Path bodyPath = new Path();
    private final Path shape = new Path();
    private final RectF box = new RectF();
    private final Paint bodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glass = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tire = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dark = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lamp = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    /** 位图路径专用：缩放要插值，否则车的轮廓会带锯齿台阶。 */
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);

    /** 灯具色：物理常量，不进主题。 */
    private static final int LAMP_FRONT = 0xFFEAF3FF;
    private static final int LAMP_REAR = 0xFFD8342F;

    public VehicleView(Context c, LauncherModel m) {
        super(c);
        this.model = m;
        edge.setStyle(Paint.Style.STROKE);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        glass.setStyle(Paint.Style.FILL);
        setClickable(false);     // 与 SurfaceView 同纪律：可点击会吞掉整块区域的触摸
    }

    @Override protected void onDraw(Canvas cv) {
        final int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;          // 首帧未测量：什么都不画（fit 的硬规矩 1）
        // 批次 C12「组件管理」里删掉车辆层 = 这一层什么都不画。不能靠把倍率压到 0：
        // 那样投影还留一圈黑印在原地，看着像渲染 bug。
        if (model != null && !model.carVehOn) return;
        // 有图走图（用户上传 / 内置 preset），没图或读不出走自绘剪影 —— 判定全在
        // VehicleArt + CarHomeCfg，本类只认「位图为 null 就自绘」这一条
        Bitmap art = VehicleArt.load(getContext(), model, Math.max(w, h));
        if (art != null) drawArt(cv, art, w, h);
        else drawShape(cv, w, h);
    }

    /** 自绘路径：形状单位 1000×320，等比摆位后逐件画。 */
    private void drawShape(Canvas cv, int w, int h) {
        float[] f = VehicleShape.fit(w, h, poseX(), poseY(), poseScale());
        final float L = f[0], T = f[1], s = f[2];
        drawShadow(cv, L + VehicleShape.SW / 2f * s, T + VehicleShape.GROUND * s + 6f * s,
                VehicleShape.SW * 0.47f * s);
        buildBody(L, T, s);
        paintBody(cv, L, T, s);
        drawGlass(cv, L, T, s);
        drawTrim(cv, L, T, s);
        drawLamps(cv, L, T, s);
        drawWheels(cv, L, T, s);
    }

    /**
     * 位图路径：底边对齐 = 车停在地面上，左右按位姿中心。等比由 VehicleShape.place
     * 保证（和自绘共用一套规则），这里只负责投影 + 一次 drawBitmap。
     */
    private void drawArt(Canvas cv, Bitmap art, int w, int h) {
        float[] f = VehicleShape.place(w, h, art.getWidth(), art.getHeight(),
                poseX(), poseY(), poseScale());
        if (f[2] <= 0f) return;
        float dw = art.getWidth() * f[2], dh = art.getHeight() * f[2];
        drawShadow(cv, f[0] + dw / 2f, f[1] + dh, dw * 0.46f);
        box.set(f[0], f[1], f[0] + dw, f[1] + dh);
        cv.drawBitmap(art, null, box, bitmapPaint);
    }

    /**
     * 当前位姿下车辆的实际占位盒 {左, 上, 右, 下}（批次 C12：给「按住车直接拖」那块透明把手用）。
     * 与 onDraw 走同一套式子（VehicleShape.place），差别只是这里不画；有图/自绘两条路的
     * 盒子尺寸不同，所以必须像 onDraw 那样先问一次「这台车现在用哪张图」。
     */
    float[] hitBox() {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0 || model == null) return null;
        // 车被「组件管理」删掉了，把手就得跟着消失：留着那块透明把手，
        // 用户会在一片空白上长按出一台看不见的车。
        if (!model.carVehOn) return null;
        float sw = VehicleShape.SW, sh = VehicleShape.SH;
        Bitmap art = VehicleArt.load(getContext(), model, Math.max(w, h));
        if (art != null) {
            sw = art.getWidth();
            sh = art.getHeight();
        }
        float[] f = VehicleShape.place(w, h, sw, sh, poseX(), poseY(), poseScale());
        if (f == null || f[2] <= 0f) return null;
        return new float[]{f[0], f[1], f[0] + sw * f[2], f[1] + sh * f[2]};
    }

    private float poseX() { return model == null ? 0.27f : model.vehX; }
    private float poseY() { return model == null ? 0.68f : model.vehY; }
    private float poseScale() { return model == null ? 1f : model.vehScale; }

    /**
     * 车底投影：两层压扁的正圆渐变 —— 外层大范围淡（半影），内层窄而深（接触影）。
     *
     * 为什么不用 BlurMaskFilter：硬件加速下不生效，挂 software layer 的代价在车机上不划算
     * （结论同批次 N2 玻璃底）。为什么要把画布纵向压缩后再画圆：直接在压扁的 RectF 上
     * 铺径向渐变，渐变半径只能按长轴算，短轴方向就会露出一圈硬边 —— 这正是「图片贴上去」
     * 感的第二个来源。
     */
    private void drawShadow(Canvas cv, float cx, float groundY, float halfW) {
        if (model == null || !model.vehShadowOn || model.vehShadowAlpha <= 0) return;
        int a = Math.round(0xB0 * model.vehShadowAlpha / 100f) & 0xFF;
        float spread = Math.max(6f, halfW * 0.06f * (0.4f + model.vehShadowRadius / 40f));
        shadowLayer(cv, cx, groundY, halfW, spread * 1.9f, Math.round(a * 0.35f));
        shadowLayer(cv, cx, groundY, halfW * 0.78f, spread * 0.9f, a);
    }

    /** 在纵向压扁 k 倍的坐标系里画正圆渐变，落到屏上就是半轴 (rx, ry) 的软边椭圆。 */
    private void shadowLayer(Canvas cv, float cx, float gy, float rx, float ry, int alpha) {
        if (rx <= 0f || ry <= 0f || alpha <= 0) return;
        float k = ry / rx;
        float cy = gy / k;
        cv.save();
        cv.scale(1f, k);
        shadow.setShader(new RadialGradient(cx, cy, rx,
                (alpha << 24), 0x00000000, Shader.TileMode.CLAMP));
        cv.drawCircle(cx, cy, rx, shadow);
        cv.restore();
    }

    /** 轮廓 → Path：直线段照连，轮拱走 arcTo（Android 角度顺时针为正，-180 才过顶）。 */
    private void buildBody(float L, float T, float s) {
        bodyPath.reset();
        boolean first = true;
        for (int i = 0; i < VehicleShape.BODY.length; i += 5) {
            float x = VehicleShape.BODY[i + 1], y = VehicleShape.BODY[i + 2], r = VehicleShape.BODY[i + 3];
            if ((int) VehicleShape.BODY[i] == VehicleShape.LINE) {
                if (first) { bodyPath.moveTo(L + x * s, T + y * s); first = false; }
                else bodyPath.lineTo(L + x * s, T + y * s);
            } else {
                box.set(L + (x - r) * s, T + (y - r) * s, L + (x + r) * s, T + (y + r) * s);
                bodyPath.arcTo(box, 0f, -180f);   // arcTo 取值即拷贝，box 可继续复用
            }
        }
        bodyPath.close();
    }

    private void paintBody(Canvas cv, float L, float T, float s) {
        int base = Skin.c(R.color.leaf);
        bodyPaint.setShader(new LinearGradient(0f, T, 0f, T + VehicleShape.SH * s,
                new int[]{Skin.mix(base, 0xFFFFFFFF, 0.30f), base,
                        Skin.mix(base, Skin.c(R.color.ground), 0.62f)},
                new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
        cv.drawPath(bodyPath, bodyPaint);
        // 一道淡描边补金属高光（批次 N2 主题包三旋钮口径：描边=中间调淡边）
        edge.setShader(null);
        edge.setColor(Skin.mix(0xFFFFFFFF, base, 0.55f));
        edge.setAlpha(0x50);
        edge.setStrokeWidth(Math.max(1f, 1.6f * s));
        cv.drawPath(bodyPath, edge);
    }

    private void drawGlass(Canvas cv, float L, float T, float s) {
        poly(shape, VehicleShape.GLASS, L, T, s);
        int g0 = Skin.c(R.color.ground);
        glass.setShader(new LinearGradient(0f, T, 0f, T + VehicleShape.SH * s,
                new int[]{Skin.mix(g0, 0xFFFFFFFF, 0.22f), Skin.mix(g0, 0x000000, 0.60f)},
                new float[]{0f, 1f}, Shader.TileMode.CLAMP));
        glass.setAlpha(0xE6);
        cv.drawPath(shape, glass);
        line.setShader(null);
        line.setColor(Skin.mix(g0, 0xFFFFFFFF, 0.30f));
        line.setAlpha(0x60);
        line.setStrokeWidth(Math.max(1f, 1.2f * s));
        cv.drawPath(shape, line);
        line.setColor(Skin.mix(g0, 0x000000, 0.40f));
        line.setAlpha(0xC0);
        line.setStrokeWidth(Math.max(1f, 5f * s));
        cv.drawLine(L + VehicleShape.PILLAR[0] * s, T + VehicleShape.PILLAR[1] * s,
                L + VehicleShape.PILLAR[2] * s, T + VehicleShape.PILLAR[3] * s, line);
    }

    /** 腰线 + 侧裙（暗线 + 上方一道淡高光）+ 门把手。 */
    private void drawTrim(Canvas cv, float L, float T, float s) {
        line.setShader(null);
        line.setColor(Skin.c(R.color.ground));
        line.setAlpha(0x4A);
        line.setStrokeWidth(Math.max(1f, 2.2f * s));
        for (int i = 2; i < VehicleShape.BELT.length; i += 2) {
            cv.drawLine(L + VehicleShape.BELT[i - 2] * s, T + VehicleShape.BELT[i - 1] * s,
                    L + VehicleShape.BELT[i] * s, T + VehicleShape.BELT[i + 1] * s, line);
        }
        cv.drawLine(L + VehicleShape.SKIRT[0] * s, T + VehicleShape.SKIRT[1] * s,
                L + VehicleShape.SKIRT[2] * s, T + VehicleShape.SKIRT[3] * s, line);
        line.setColor(0xFFFFFFFF);
        line.setAlpha(0x22);
        line.setStrokeWidth(Math.max(1f, 1.4f * s));
        cv.drawLine(L + VehicleShape.SKIRT[0] * s, T + VehicleShape.SKIRT[1] * s - 3f * s,
                L + VehicleShape.SKIRT[2] * s, T + VehicleShape.SKIRT[3] * s - 3f * s, line);
        dark.setShader(null);
        dark.setColor(Skin.c(R.color.ground));
        dark.setAlpha(0x88);
        for (int i = 0; i + 3 < VehicleShape.HANDLES.length; i += 4) {
            box.set(L + VehicleShape.HANDLES[i] * s, T + VehicleShape.HANDLES[i + 1] * s,
                    L + (VehicleShape.HANDLES[i] + VehicleShape.HANDLES[i + 2]) * s,
                    T + (VehicleShape.HANDLES[i + 1] + VehicleShape.HANDLES[i + 3]) * s);
            // 只有 drawRoundRect：roundRect(RectF,...) 在本项目编译用的 android.jar（API 33）里没有
            cv.drawRoundRect(box, 3f * s, 3f * s, dark);
        }
    }

    private void drawLamps(Canvas cv, float L, float T, float s) {
        quad(cv, lamp, VehicleShape.HEADLAMP, L, T, s, LAMP_FRONT);
        quad(cv, lamp, VehicleShape.TAILLAMP, L, T, s, LAMP_REAR);
    }

    /** 轮：胎 + 圈 + 五辐 + 中心盖。 */
    private void drawWheels(Canvas cv, float L, float T, float s) {
        int rimColor = Skin.mix(Skin.c(R.color.text_dim), Skin.c(R.color.ground), 0.35f);
        tire.setShader(null); tire.setColor(0xFF121216);
        rim.setShader(null); rim.setColor(rimColor);
        dark.setShader(null); dark.setColor(Skin.c(R.color.ground)); dark.setAlpha(0xFF);
        line.setShader(null); line.setColor(rimColor);
        line.setStrokeWidth(Math.max(1f, 4.6f * s));
        for (int i = 0; i + 2 < VehicleShape.WHEELS.length; i += 3) {
            float cx = L + VehicleShape.WHEELS[i] * s;
            float cy = T + VehicleShape.WHEELS[i + 1] * s;
            float r = VehicleShape.WHEELS[i + 2] * s;
            float rr = VehicleShape.RIM * s;
            cv.drawCircle(cx, cy, r, tire);
            cv.drawCircle(cx, cy, rr, rim);
            for (int k = 0; k < 5; k++) {
                double an = Math.toRadians(k * 72 - 90);
                cv.drawLine(cx, cy, (float) (cx + Math.cos(an) * rr), (float) (cy + Math.sin(an) * rr), line);
            }
            cv.drawCircle(cx, cy, rr * 0.30f, dark);
        }
    }

    /** 四边形（灯）：填色 + 复用同一条临时 Path。 */
    private void quad(Canvas cv, Paint p, float[] q, float L, float T, float s, int color) {
        poly(shape, q, L, T, s);
        p.setShader(null);
        p.setColor(color);
        cv.drawPath(shape, p);
    }

    /** {x,y} 交替表 → 闭合 Path（已换算到视图像素）。 */
    private void poly(Path dst, float[] q, float L, float T, float s) {
        dst.reset();
        dst.moveTo(L + q[0] * s, T + q[1] * s);
        for (int i = 2; i < q.length; i += 2) dst.lineTo(L + q[i] * s, T + q[i + 1] * s);
        dst.close();
    }
}
