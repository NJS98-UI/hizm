package com.seagull.floatdesktop;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;

/**
 * 磨砂玻璃底（批次 CH，从 DockBar 抽出共用）：80% 透明近黑圆角矩形 +
 * 1px 玻璃描边 + 顶部高光线。画成 Drawable 而非叠 View，收起/唤出的
 * 位移动画不会把高光留在屏外。DockBar 与 PipBoard 键条共用一份实现。
 */
class GlassDrawable extends Drawable {
    private static final int BAR_BG = 0xCC121216;
    private static final int BAR_EDGE = 0x22FFFFFF;
    private static final int BAR_TOP = 0x30FFFFFF;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint top = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float radius;
    /** 填充基色 alpha（批次 V1）：setAlpha 按它等比缩放——玻璃度 <100 时
     *  alpha 通道已经编进 fillColor，老实现直接 setAlpha(a) 会把玻璃度冲掉。 */
    private final int fillBaseAlpha;

    /** 批次 V1：底色 × 玻璃度 → 填充色（glass 80 = alpha 0xCC，即 DockBar/键条
     *  沿用的视觉口径；100 全实、0 全透——调用方自管下限，本类不做夹取）。 */
    static int applyGlass(int base, int glass) {
        int g = Math.max(0, Math.min(100, glass));
        int a = Math.round(0xFF * g / 100f);
        return (a << 24) | (base & 0x00FFFFFF);
    }

    GlassDrawable(float cornerDp) {
        this(cornerDp, 0x121216, 80);   // 老口径：近黑底 80% 玻璃（BAR_BG 原值）
    }

    /** 批次 V1：自定义底色与玻璃度（导航卡片接主题 card 色用，DockBar/键条不变）。 */
    GlassDrawable(float cornerDp, int baseColor, int glassPercent) {
        radius = cornerDp * Skin.density;
        int fillColor = applyGlass(baseColor, glassPercent);
        fillBaseAlpha = (fillColor >>> 24);
        // alpha 通道交给 setAlpha 单一来源管（构造期即置基值）
        fill.setColor(0xFF000000 | (fillColor & 0x00FFFFFF));
        fill.setAlpha(fillBaseAlpha);
        edge.setColor(BAR_EDGE);
        edge.setStyle(Paint.Style.STROKE);
        edge.setStrokeWidth(2f);
        top.setColor(BAR_TOP);
        top.setStrokeWidth(2f);
    }

    @Override public void draw(Canvas cv) {
        float w = getBounds().width(), h = getBounds().height();
        if (w <= 0 || h <= 0) return;
        cv.drawRoundRect(0, 0, w, h, radius, radius, fill);
        cv.drawRoundRect(1f, 1f, w - 1f, h - 1f, radius - 1f, radius - 1f, edge);
        cv.drawLine(radius, 1.5f, w - radius, 1.5f, top);
    }

    /** 三支画笔一起淡（fill/edge/top 各按自身基色 alpha 等比缩放）。
     *  批次 V1：fill 的基 alpha 从常量改为 fillBaseAlpha（玻璃度可配后，
     *  等比缩放必须按真实基值算，否则 setAlpha(255) 会把玻璃度拉回 100）。 */
    @Override public void setAlpha(int a) {
        fill.setAlpha(Math.round(fillBaseAlpha * a / 255f));
        edge.setAlpha(Math.round(0x22 * a / 255f));
        top.setAlpha(Math.round(0x30 * a / 255f));
        invalidateSelf();
    }
    @Override public void setColorFilter(android.graphics.ColorFilter cf) {
        fill.setColorFilter(cf); invalidateSelf();
    }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
