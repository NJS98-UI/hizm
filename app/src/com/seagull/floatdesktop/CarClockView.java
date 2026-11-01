package com.seagull.floatdesktop;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.View;

/**
 * 驻车页大时钟（批次 C6）：一支画笔三种字形，自己测量，不用 TextView。
 *
 * 为什么自绘：DIGITAL（镂空数字）要在同一份字形上切 Paint.Style.STROKE 再叠一层极淡的
 * 填充补对比度。TextView 的那支 TextPaint 拿不到（getTextPaint() 是 API 35），只能用
 * 自定义 View。顺带三种字形共用一条测量/基线路径，不会出现「换字体」和「换字号」
 * 两套逻辑各跑各的。
 *
 * 三条纪律：
 *  1. 字号、字形、颜色每次绘制/测量都从 LauncherModel + Skin 现取，内存里不留配置副本；
 *     唯一的例外是 appliedSize/appliedFont 两个脏检查位（同审计 M5 的先比较后赋值），
 *     它们只回答「要不要 requestLayout」，从不参与绘制取数。
 *  2. 一秒一次的只有分钟数字：setTime 自己比过才 invalidate，跨零点才整块翻新。
 *  3. 尺寸靠 onMeasure 自量，所以外层 wrap_content 列不用为字号改动 LayoutParams。
 */
final class CarClockView extends View {

    /** 基准字号（sp）：驻车页是隔着方向盘看的，比壁纸页时钟大一档。 */
    private static final float BASE_SP = 36f;

    /** 镂空笔画宽度 = 字号 × 这个系数。再粗糊住字腔，再细在车机低对比屏上消失。 */
    private static final float OUTLINE_K = 0.030f;

    /** 镂空底下那层淡填充的 alpha：只补对比度，不破坏「镂空」观感。 */
    private static final int DIGITAL_FILL_A = 0x3A;

    /** 首次测量时占位用的字串：分钟数还没来也要把宽度量准，避免首帧抖动。 */
    private static final String RULER = "00:00";

    private final LauncherModel model;
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ghost = new Paint(Paint.ANTI_ALIAS_FLAG);

    private String text = "";
    private float appliedSize = -1f;
    private int appliedFont = -1;
    /**
     * 字的颜色（批次 C15）：0 = 跟随主题。由 CarInfoView 在每次刷新时统一喂进来
     * （两列 + 时钟必须是一套字），自绘这几笔不吃 TextView 那套 setTextColor。
     */
    private int ink = 0;

    CarClockView(Context c, LauncherModel m) {
        super(c);
        this.model = m;
        setClickable(false);     // 与整页同纪律：不可点，别吞掉这块的触摸
    }

    /** 批次 C15：换字色只需重画（字形与字号没变，不必重量）。 */
    void setInk(int color) {
        if (color == ink) return;
        ink = color;
        invalidate();
    }

    /** 实际用的颜色：0 时现取主题色，换了主题（整树重建）自然跟着变。 */
    private int inkColor() {
        return ink == 0 ? Skin.c(R.color.text) : ink;
    }

    /** 时间文本（外部每分钟喂一次）。没变就一次绘制都不触发。 */
    void setTime(String t) {
        String v = t == null ? "" : t;
        if (v.equals(text)) return;
        text = v;
        invalidate();
    }

    /**
     * 字形/倍率变了才重量一次（由 CarInfoView.refresh 调用）。
     * 每拍都调也安全：比的是两个数，不等才 requestLayout。
     */
    void syncStyle() {
        float s = sizePx();
        int g = glyphId();
        if (s == appliedSize && g == appliedFont) return;
        appliedSize = s;
        appliedFont = g;
        requestLayout();
    }

    @Override protected void onMeasure(int ws, int hs) {
        configure(pen, sizePx());
        Paint.FontMetrics fm = pen.getFontMetrics();
        float pad = outlinePad();
        float w = pen.measureText(text.isEmpty() ? RULER : text) + pad * 2f;
        float h = fm.descent - fm.ascent + pad * 2f;
        setMeasuredDimension(View.resolveSize(Math.round(w), ws),
                View.resolveSize(Math.round(h), hs));
    }

    @Override protected void onDraw(Canvas cv) {
        if (text.isEmpty()) return;
        float size = sizePx();
        configure(pen, size);
        Paint.FontMetrics fm = pen.getFontMetrics();
        float x = (getWidth() - pen.measureText(text)) / 2f;
        // 居中公式本身就把 onMeasure 加的描边护边算在高度里，这里不再补第二次偏移
        float base = (getHeight() - fm.descent + fm.ascent) / 2f;
        if (pen.getStyle() == Paint.Style.STROKE) {
            // 先淡填充再描边：笔画压在字腔上，边缘仍是干净的镂空
            cv.drawText(text, x, base, configureGhost());
        }
        cv.drawText(text, x, base, pen);
    }

    /** 描边会往外吃半个笔画，测量按它加护边，否则贴边的笔画会被裁掉。 */
    private float outlinePad() {
        return pen.getStyle() == Paint.Style.STROKE ? pen.getStrokeWidth() / 2f : 0f;
    }

    /** 字号（px）：基准 × 用户倍率，SP 单位 → 自动吃全局字号 fontScale。 */
    private float sizePx() {
        float k = model == null ? 1f : CarHomeCfg.scale(model.clockScale, 1f);
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, BASE_SP * k,
                getResources().getDisplayMetrics());
    }

    /** 脏检查位：只取 ordinal 比较，绘制时仍走 configure() 现读配置。 */
    private int glyphId() {
        return model == null || model.clockFont == null ? -1 : model.clockFont.ordinal();
    }

    /** 三种字形唯一的分岔口：SYSTEM 系统常规、MONO 等宽粗体、DIGITAL 等宽镂空。 */
    private void configure(Paint p, float size) {
        LauncherModel.CarClockFont f = model == null ? null : model.clockFont;
        p.setTextSize(size);
        p.setTextAlign(Paint.Align.LEFT);
        p.setLetterSpacing(0f);
        p.setStrokeWidth(0f);
        p.setStyle(Paint.Style.FILL);
        p.setColor(inkColor());
        if (f == LauncherModel.CarClockFont.DIGITAL) {
            p.setTypeface(Typeface.MONOSPACE);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, size * OUTLINE_K));
        } else if (f == LauncherModel.CarClockFont.MONO) {
            p.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        } else {
            p.setTypeface(Typeface.DEFAULT);
        }
    }

    /**
     * 镂空那层淡填充：整支复制 pen（字形、字号、对齐全一致），只改样式与 alpha。
     * 两层必须共用同一份字面，否则淡填充会跟描边错开半个像素，看着像重影。
     */
    private Paint configureGhost() {
        ghost.set(pen);
        ghost.setStyle(Paint.Style.FILL);
        ghost.setStrokeWidth(0f);
        int c = inkColor();
        ghost.setColor((c & 0x00FFFFFF) | (DIGITAL_FILL_A << 24));
        return ghost;
    }
}
