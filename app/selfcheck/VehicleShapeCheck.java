package com.seagull.floatdesktop;

import java.util.Arrays;

/**
 * 自检：批次 C3 车辆轮廓几何 —— 等比适配不变量 + 轮廓闭合 + 轮拱/轮同心 + 各部件在界内。
 *
 * 为什么值得钉：这些是「车看起来对不对」的地基。fit() 一旦为了填满高度而拉伸，
 * 车就压扁；轮廓少闭合一段，填充就会漏出一个尖；轮拱半径与轮半径关系错了，
 * 轮子会掉到车外或整只埋进车身。三种都是真机上很难一眼定位的错。
 *
 * 跑法（纯 JVM）：
 *   mkdir -p /tmp/vsc && javac -d /tmp/vsc \
 *     app/src/com/seagull/carlauncher/VehicleShape.java app/selfcheck/VehicleShapeCheck.java
 *   java -ea -cp /tmp/vsc com.seagull.floatdesktop.VehicleShapeCheck
 */
public class VehicleShapeCheck {

    private static int n = 0;

    public static void main(String[] args) {
        /* ---- 1. 等比适配 + 摆位：四条硬规矩 ---- */
        float[] f = VehicleShape.fit(1400, 520, 0.5f, 0.9f, 1f);
        inside("常规尺寸不越界", f, 1400, 520);
        eq("底边锚到 yRatio", f[1] + VehicleShape.SH * f[2], 520f * 0.9f);
        eq("中心锚到 xRatio", f[0] + VehicleShape.SW * f[2] / 2f, 1400f * 0.5f);
        eq("宽高比恒定（等比不拉伸）",
                (VehicleShape.SW * f[2]) / (VehicleShape.SH * f[2]), VehicleShape.aspect());
        // 默认位姿（车偏左下，右侧留给内容层）：中心 = xRatio·w，底边 = yRatio·h
        float[] d = VehicleShape.fit(2400, 1200, 0.27f, 0.68f, 1f);
        inside("默认位姿不越界", d, 2400, 1200);
        eq("默认位姿中心 x", d[0] + VehicleShape.SW * d[2] / 2f, 2400f * 0.27f);
        eq("默认位姿底边 y", d[1] + VehicleShape.SH * d[2], 1200f * 0.68f);
        // 默认地面线 = 0.68（信息层上列与车辆互不压的最低默认值，LauncherModel.vehY 同源）
        float[] dy = VehicleShape.fit(1280, 480, 0.5f, 1.7f, 1f);      // 脏 yRatio → 走默认
        eq("脏 yRatio 底边 = 默认 0.68", dy[1] + VehicleShape.SH * dy[2], 480f * 0.68f);
        eq("脏 yRatio 与显式 0.68 同位", dy[1], VehicleShape.fit(1280, 480, 0.5f, 0.68f, 1f)[1]);
        check(dy[1] > 0f, "默认位姿车顶不贴屏幕顶（给信息层上列留带）");

        eq("未测量(0×0) → size 0", VehicleShape.fit(0, 0, 0.5f, 0.5f, 1f)[2], 0f);
        eq("负宽 → size 0", VehicleShape.fit(-10, 500, 0.5f, 0.5f, 1f)[2], 0f);
        eq("负高 → size 0", VehicleShape.fit(500, -1, 0.5f, 0.5f, 1f)[2], 0f);
        inside("极窄视口不越界", VehicleShape.fit(120, 900, 0.5f, 0.9f, 1f), 120, 900);
        inside("极扁视口不越界", VehicleShape.fit(2400, 160, 0.5f, 0.9f, 1f), 2400, 160);
        inside("1×1 不越界", VehicleShape.fit(1, 1, 0.5f, 0.5f, 1f), 1, 1);
        inside("放大 2.5 仍不越界", VehicleShape.fit(1280, 480, 0.5f, 0.9f, 2.5f), 1280, 480);
        inside("顶格放大 + 靠边摆位不越界", VehicleShape.fit(1280, 480, 0.99f, 0.9f, 2.5f), 1280, 480);
        inside("贴左边摆位不越界", VehicleShape.fit(1280, 480, 0.01f, 0.9f, 2.5f), 1280, 480);
        inside("脏 scale=0 当 1 处理", VehicleShape.fit(1280, 480, 0.5f, 0.9f, 0f), 1280, 480);
        inside("脏 scale 负数当 1 处理", VehicleShape.fit(1280, 480, 0.5f, 0.9f, -3f), 1280, 480);
        inside("脏 xRatio 回落默认", VehicleShape.fit(1280, 480, 1.7f, -0.2f, 1f), 1280, 480);
        eq("脏 xRatio 与显式 0.27 同位", VehicleShape.fit(1280, 480, 1.7f, 0.5f, 1f)[0],
                VehicleShape.fit(1280, 480, 0.27f, 0.5f, 1f)[0]);
        float[] s1 = VehicleShape.fit(1280, 480, 0.5f, 0.9f, 1f),
                s2 = VehicleShape.fit(1280, 480, 0.5f, 0.9f, 2f),
                s3 = VehicleShape.fit(1280, 480, 0.5f, 0.9f, 2.5f);
        check(s2[2] > s1[2], "scale 单调（放大确实变大）");
        check(s3[2] >= s2[2], "scale 单调不减（顶到上限也不变小）");
        check(s3[2] <= s1[2] * 2.501f, "scale 放大受画布上限约束");
        eq("底边为锚：放大只向上长", s1[1] + VehicleShape.SH * s1[2], s3[1] + VehicleShape.SH * s3[2]);

        /* ---- 2. 轮廓表结构 ---- */
        check(VehicleShape.BODY.length % 5 == 0, "BODY 每段 5 个数");
        check(VehicleShape.BODY.length >= 10, "BODY 段数够画一台车");
        int segs = VehicleShape.BODY.length / 5;
        float[] p0 = {VehicleShape.BODY[1], VehicleShape.BODY[2]};
        float[] pn = {VehicleShape.BODY[(segs - 1) * 5 + 1], VehicleShape.BODY[(segs - 1) * 5 + 2]};
        eq("轮廓首点 = 尾点（闭合）", Arrays.toString(p0), Arrays.toString(pn));
        int arches = 0;
        for (int i = 0; i < VehicleShape.BODY.length; i += 5) {
            int type = (int) VehicleShape.BODY[i];
            check(type == VehicleShape.LINE || type == VehicleShape.ARCH, "段类型合法 @" + i);
            float x = VehicleShape.BODY[i + 1], y = VehicleShape.BODY[i + 2];
            check(x >= 0 && x <= VehicleShape.SW, "段起点 x 在界内 @" + i + " (" + x + ")");
            check(y >= 0 && y <= VehicleShape.SH, "段起点 y 在界内 @" + i + " (" + y + ")");
            if (type == VehicleShape.ARCH) {
                arches++;
                float r = VehicleShape.BODY[i + 3];
                check(r > 0, "拱半径为正 @" + i);
                eq("拱圆心压在底边线上", y, VehicleShape.SILL);
                check(x - r >= 0f && x + r <= VehicleShape.SW, "拱不越出形状宽 @" + i);
            }
        }
        eq("轮拱数量 = 2", arches, 2);

        /* ---- 3. 轮与拱同心，且胎不穿出地面 ---- */
        check(VehicleShape.wheelsOnSill(), "轮心全部落在底边线上");
        eq("轮表长度 = 2×3", VehicleShape.WHEELS.length, 6);
        for (int i = 0; i < VehicleShape.WHEELS.length; i += 3) {
            float cx = VehicleShape.WHEELS[i], cy = VehicleShape.WHEELS[i + 1], r = VehicleShape.WHEELS[i + 2];
            check(cy + r <= VehicleShape.GROUND + 0.5f, "胎底不穿过地面线");
            check(cx - r >= 0f && cx + r <= VehicleShape.SW, "轮在形状内");
            check(r > VehicleShape.RIM && r < VehicleShape.RIM * 2f, "胎半径与轮毂比例合理");
            boolean matched = false;
            for (int j = 0; j < VehicleShape.BODY.length; j += 5) {
                if ((int) VehicleShape.BODY[j] == VehicleShape.ARCH
                        && Math.abs(VehicleShape.BODY[j + 1] - cx) < 0.01f) matched = true;
            }
            check(matched, "轮与某个轮拱同心 @" + i);
        }
        check(VehicleShape.WHEELS[0] < VehicleShape.WHEELS[3], "前轮在后方轮之前（车头朝左）");
        check(VehicleShape.RIM > 0 && VehicleShape.RIM < VehicleShape.WHEELS[2], "轮毂小于胎半径");

        /* ---- 4. 各部件坐标在界内、长度为偶数/4 的倍数 ---- */
        even("GLASS", VehicleShape.GLASS.length, 2);
        even("HEADLAMP", VehicleShape.HEADLAMP.length, 2);
        even("TAILLAMP", VehicleShape.TAILLAMP.length, 2);
        even("BELT", VehicleShape.BELT.length, 2);
        even("PILLAR", VehicleShape.PILLAR.length, 2);
        eq("SKIRT 是 4 个数", VehicleShape.SKIRT.length, 4);
        eq("HANDLES 是 4 的倍数", VehicleShape.HANDLES.length % 4, 0);
        inPts("GLASS", VehicleShape.GLASS);
        inPts("HEADLAMP", VehicleShape.HEADLAMP);
        inPts("TAILLAMP", VehicleShape.TAILLAMP);
        inPts("BELT", VehicleShape.BELT);
        inPts("PILLAR", VehicleShape.PILLAR);
        inPts("SKIRT", VehicleShape.SKIRT);
        for (int i = 0; i < VehicleShape.HANDLES.length; i += 4) {
            check(VehicleShape.HANDLES[i + 2] > 0 && VehicleShape.HANDLES[i + 3] > 0, "把手宽高为正");
            inRange("把手在界内", VehicleShape.HANDLES[i], VehicleShape.HANDLES[i + 1]);
        }
        // 玻璃必须整个落在车顶之下、底边线之上（否则穿帮）
        float roof = Float.MAX_VALUE;
        for (int i = 0; i < VehicleShape.BODY.length; i += 5) {
            roof = Math.min(roof, VehicleShape.BODY[i + 2]);
        }
        for (int i = 1; i < VehicleShape.GLASS.length; i += 2) {
            check(VehicleShape.GLASS[i] >= roof, "玻璃不高于车顶线 @y=" + VehicleShape.GLASS[i]);
            check(VehicleShape.GLASS[i] < VehicleShape.SILL, "玻璃不压到底边线");
        }
        // 灯必须在车身高度范围内、且一前一后
        check(VehicleShape.HEADLAMP[0] < VehicleShape.TAILLAMP[0], "前灯在尾灯之前");
        check(VehicleShape.GROUND > VehicleShape.SILL, "地面线低于底边线");
        check(VehicleShape.SH > VehicleShape.GROUND, "形状高大于地面线（投影有位置）");

        System.out.println("VehicleShapeCheck OK (" + n + " 项)");
    }

    private static void inside(String label, float[] f, int w, int h) {
        float dw = VehicleShape.SW * f[2], dh = VehicleShape.SH * f[2];
        check(f[2] > 0f, label + " size 为正");
        check(f[0] >= -0.01f, label + " left>=0");
        check(f[1] >= -0.01f, label + " top>=0");
        check(f[0] + dw <= w + 0.01f, label + " right<=w（" + (f[0] + dw) + " vs " + w + "）");
        check(f[1] + dh <= h + 0.01f, label + " bottom<=h（" + (f[1] + dh) + " vs " + h + "）");
    }

    private static void even(String name, int len, int step) {
        eq(name + " 长度为 " + step + " 的倍数", len % step, 0);
    }

    private static void inPts(String name, float[] p) {
        for (int i = 0; i < p.length; i += 2) {
            inRange(name + " 点在界内 @" + i, p[i], p[i + 1]);
        }
    }

    private static void inRange(String label, float x, float y) {
        check(x >= 0f && x <= VehicleShape.SW, label + " x=" + x);
        check(y >= 0f && y <= VehicleShape.SH, label + " y=" + y);
    }

    private static void eq(String label, float got, float want) {
        n++;
        if (Math.abs(got - want) > 0.5f) {
            throw new AssertionError("VehicleShapeCheck 失败: " + label + " → " + got + " != " + want);
        }
    }

    private static void eq(String label, Object got, Object want) {
        n++;
        if (!String.valueOf(got).equals(String.valueOf(want))) {
            throw new AssertionError("VehicleShapeCheck 失败: " + label + " → " + got + " != " + want);
        }
    }

    private static void check(boolean ok, String what) {
        n++;
        if (!ok) throw new AssertionError("VehicleShapeCheck 失败: " + what);
    }
}
