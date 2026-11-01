package com.seagull.floatdesktop;

/**
 * 自检：批次 C5 车辆图后处理 —— 裁透明边 / 白底转透明 / 边缘羽化，外加一条串起来的管线，
 * 以及批次 C11 给全息玻璃用的盒式模糊。
 *
 * 为什么值得钉：这几步全是逐像素改 alpha 或改色，边界差一格在真机上就是「车左边缺一块」
 * 或者「白底没抠干净留一圈灰边」，而这种图在设备上肉眼很难定位是哪一步错。
 * 用造出来的 int[] 图跑，尺寸、颜色、期望值都是我们自己定的，出问题就是逻辑问题。
 *
 * 跑法（纯 JVM）：
 *   mkdir -p /tmp/vic && javac -encoding UTF-8 -d /tmp/vic \
 *     app/src/com/seagull/carlauncher/VehImage.java app/selfcheck/VehImageCheck.java
 *   java -ea -cp /tmp/vic com.seagull.floatdesktop.VehImageCheck
 */
public class VehImageCheck {

    private static int n = 0;

    /** 不透明色 */
    private static int argb(int a, int r, int g, int b) {
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private static int[] blank(int w, int h) {
        return new int[w * h];
    }

    private static void put(int[] px, int w, int x, int y, int c) {
        px[y * w + x] = c;
    }

    public static void main(String[] args) {
        /* ---- 1. alpha 包围盒 ---- */
        int W = 12, H = 8;
        eq("整图全透明 → null", VehImage.alphaBox(blank(W, H), W, H), null);
        eq("脏数组（长度不够）→ null",
                VehImage.alphaBox(new int[W * H - 1], W, H), null);
        eq("宽为 0 → null", VehImage.alphaBox(new int[0], 0, 4), null);
        eq("高为负 → null", VehImage.alphaBox(new int[0], 4, -1), null);

        int[] one = blank(W, H);
        put(one, W, 3, 2, argb(255, 9, 9, 9));
        VehImage.Box b1 = VehImage.alphaBox(one, W, H);
        eq("单点：宽", b1.w, 1);
        eq("单点：高", b1.h, 1);
        eq("单点：x", b1.x, 3);
        eq("单点：y", b1.y, 2);

        int[] faint = blank(W, H);
        put(faint, W, 5, 5, argb(1, 200, 30, 30));      // alpha=1 也算内容
        eq("alpha=1 也算不透明", VehImage.alphaBox(faint, W, H).x, 5);

        int[] rect = blank(W, H);
        for (int y = 1; y <= 4; y++) for (int x = 2; x <= 5; x++) put(rect, W, x, y, argb(255, 1, 2, 3));
        VehImage.Box b2 = VehImage.alphaBox(rect, W, H);
        eq("矩形：宽=右-左+1", b2.w, 4);
        eq("矩形：高=下-上+1", b2.h, 4);
        eq("矩形：左上 x", b2.x, 2);
        eq("矩形：左上 y", b2.y, 1);

        int[] full = new int[W * H];
        for (int i = 0; i < full.length; i++) full[i] = argb(255, 5, 5, 5);
        VehImage.Box b3 = VehImage.alphaBox(full, W, H);
        eq("整图不透明：宽不变", b3.w, W);
        eq("整图不透明：高不变", b3.h, H);
        eq("整图不透明：原点起", b3.x + b3.y, 0);

        int[] corner = blank(W, H);
        put(corner, W, 0, 0, argb(255, 1, 1, 1));
        put(corner, W, W - 1, H - 1, argb(255, 1, 1, 1));
        VehImage.Box b4 = VehImage.alphaBox(corner, W, H);
        eq("对角两点：吃掉整幅", b4.w * b4.h, W * H);

        /* ---- 2. 裁剪 ---- */
        int[] cut = VehImage.crop(rect, W, b2);
        eq("裁剪后长度", cut.length, b2.w * b2.h);
        eq("裁剪后左上就是内容", cut[0], argb(255, 1, 2, 3));
        eq("裁剪后右下就是内容", cut[cut.length - 1], argb(255, 1, 2, 3));
        eq("裁剪不动原数组", rect[0], 0);
        check(VehImage.crop(rect, W, null) == rect, "Box 为 null 时原样返回");

        /* ---- 3. 白底转透明 ---- */
        int th = 20;
        int[] kw = new int[6];
        kw[0] = argb(255, 255, 255, 255);   // 纯白 → 全透
        kw[1] = argb(255, 0, 0, 0);         // 纯黑 → 不动
        kw[2] = argb(255, 245, 245, 245);   // d=10 → 一半
        kw[3] = argb(255, 235, 235, 235);   // d=20 → 保留
        kw[4] = argb(255, 255, 255, 0);     // 高饱和黄：lo=0 → d=255 → 保留
        kw[5] = argb(0, 255, 255, 255);     // 已经透明的白 → 还是全透
        VehImage.keyWhite(kw, th);
        eq("纯白抠成全透", kw[0] >>> 24, 0);
        eq("纯黑不动", kw[1] >>> 24, 255);
        eq("半程按线性", kw[2] >>> 24, 128);
        eq("刚到阈值保留", kw[3] >>> 24, 255);
        eq("饱和色不当白底", kw[4] >>> 24, 255);
        eq("已透明的不复活", kw[5] >>> 24, 0);
        eq("抠色不改颜色", kw[2] & 0x00FFFFFF, argb(0, 245, 245, 245) & 0x00FFFFFF);
        check((kw[2] >>> 24) < (kw[3] >>> 24), "越接近白越透明（单调）");

        int[] keep = {argb(255, 255, 255, 255)};
        VehImage.keyWhite(keep, 0);
        eq("阈值 0 = 不做抠图", keep[0] >>> 24, 255);
        VehImage.keyWhite(null, th);          // 不许炸
        int[] dark = {argb(128, 10, 10, 10)};
        VehImage.keyWhite(dark, th);
        eq("半透明暗色保持原 alpha", dark[0] >>> 24, 128);

        /* ---- 4. 边缘羽化 ---- */
        int fw = 21, fh = 21;
        int[] fe = new int[fw * fh];
        for (int i = 0; i < fe.length; i++) fe[i] = argb(200, 40, 60, 80);
        VehImage.feather(fe, fw, fh, 5);
        eq("最外圈全透", fe[0] >>> 24, 0);
        eq("角上全透", fe[fe.length - 1] >>> 24, 0);
        eq("带内第 2 格按比例", fe[fw + 3] >>> 24, 200 * 1 / 5);
        eq("带内第 4 格按比例", fe[fw * 10 + 3] >>> 24, 200 * 3 / 5);
        eq("带外不动", fe[fw * 10 + 10] >>> 24, 200);
        eq("上边中点全透", fe[10] >>> 24, 0);
        eq("左边中点全透", fe[fw * 10] >>> 24, 0);
        eq("羽化不改颜色", fe[fw * 10 + 10] & 0x00FFFFFF, argb(0, 40, 60, 80) & 0x00FFFFFF);

        int[] nofe = {argb(255, 1, 2, 3)};
        VehImage.feather(nofe, 1, 1, 0);
        eq("fe=0 什么都不做", nofe[0] >>> 24, 255);
        int[] tiny = new int[4];
        for (int i = 0; i < 4; i++) tiny[i] = argb(255, 5, 5, 5);
        VehImage.feather(tiny, 2, 2, 40);       // 带宽必被夹到半边=1，不能把中心也抹平后越界
        eq("小图夹带宽：左上全透", tiny[0] >>> 24, 0);
        eq("小图夹带宽：右下全透", tiny[3] >>> 24, 0);
        VehImage.feather(null, 4, 4, 2);        // 不许炸

        /* ---- 5. 串起来：白底官方图 → 抠白 → 裁边 → 羽化 ---- */
        int pw = 40, ph = 20;
        int[] pic = new int[pw * ph];
        for (int i = 0; i < pic.length; i++) pic[i] = argb(255, 255, 255, 255);   // 纯白底
        for (int y = 6; y < 14; y++) for (int x = 10; x < 26; x++)
            put(pic, pw, x, y, argb(255, 200, 40, 40));                            // 车身
        put(pic, pw, 12, 15, argb(255, 20, 20, 20));                                // 轮（白底下方）
        VehImage.keyWhite(pic, th);
        VehImage.Box pb = VehImage.alphaBox(pic, pw, ph);
        eq("抠完白底才裁得准：左", pb.x, 10);
        eq("抠完白底才裁得准：上", pb.y, 6);
        eq("抠完白底才裁得准：宽", pb.w, 16);
        eq("抠完白底才裁得准：高", pb.h, 10);      // 6..15，第 15 行是那只轮
        int[] trimmed = VehImage.crop(pic, pw, pb);
        VehImage.feather(trimmed, pb.w, pb.h, 3);
        eq("裁完再羽化：四边全透", trimmed[0] >>> 24, 0);
        eq("裁完再羽化：中心还在", trimmed[(pb.h / 2) * pb.w + pb.w / 2] >>> 24, 255);
        eq("裁完再羽化：尺寸就是车本身", trimmed.length, pb.w * pb.h);
        // 没内容时不许崩：整图被抠光 → alphaBox null → 不裁，羽化照常
        int[] gone = new int[9];
        for (int i = 0; i < 9; i++) gone[i] = argb(255, 255, 255, 255);
        VehImage.keyWhite(gone, 60);
        eq("整图都是白底 → 包围盒 null", VehImage.alphaBox(gone, 3, 3), null);
        eq("null 包围盒不裁", VehImage.crop(gone, 3, null), gone);

        /* ---- 6. 盒式模糊（批次 C11 全息玻璃的取色） ---- */
        // 单行脉冲：h=1 时竖向那一遍必是恒等，所以横向一遍的结果就是最终值，可以精确算
        int[] spike = {argb(255, 0, 0, 0), argb(255, 0, 0, 0), argb(255, 255, 255, 255),
                argb(255, 0, 0, 0), argb(255, 0, 0, 0)};
        VehImage.boxBlur(spike, 5, 1, 1);
        eq("脉冲：端点不动（复制边，不吃黑）", spike[0], argb(255, 0, 0, 0));
        eq("脉冲：左邻摊到三分之一", spike[1], argb(255, 85, 85, 85));
        eq("脉冲：自己也被摊薄", spike[2], argb(255, 85, 85, 85));
        eq("脉冲：右邻同样摊到三分之一", spike[3], argb(255, 85, 85, 85));
        eq("脉冲：右端点不动", spike[4], argb(255, 0, 0, 0));

        // 3x3 单点：横一遍竖一遍正好是 1/9 摊到全图（截断 255/9 = 28）
        int[] nine = new int[9];
        for (int i = 0; i < 9; i++) nine[i] = argb(255, 0, 0, 0);
        nine[4] = argb(255, 255, 255, 255);
        VehImage.boxBlur(nine, 3, 3, 1);
        boolean spread = true;
        for (int i = 0; i < 9; i++) if (nine[i] != argb(255, 28, 28, 28)) spread = false;
        eq("3x3 单点：两遍后全图均匀 28", spread, true);

        int[] flat = new int[12];
        for (int i = 0; i < 12; i++) flat[i] = argb(200, 10, 20, 30);
        VehImage.boxBlur(flat, 4, 3, 2);
        boolean same = true;
        for (int i = 0; i < 12; i++) if (flat[i] != argb(200, 10, 20, 30)) same = false;
        eq("纯色图糊完还是纯色（幂等，玻璃不会长出色斑）", same, true);

        int[] noop = {argb(255, 7, 7, 7), argb(255, 9, 9, 9)};
        VehImage.boxBlur(noop, 2, 1, 0);
        eq("半径 0 = 不动（0 是合法设置）", noop[1], argb(255, 9, 9, 9));
        int[] shortArr = {argb(255, 1, 1, 1), argb(255, 2, 2, 2)};
        VehImage.boxBlur(shortArr, 4, 4, 2);            // 数组比 w*h 短：必须原样返回
        eq("数组过短：不动", shortArr[1], argb(255, 2, 2, 2));
        VehImage.boxBlur(null, 4, 4, 2);                // 脏入参不许抛
        VehImage.boxBlur(new int[4], 0, 4, 2);
        check(true, "脏入参不抛");

        // 真糊的样子：左半白右半黑。r=2 时窗口宽 5，跨界那三格必须是精确的过渡值，
        // 而两端必须还是纯色 —— 后者是「复制边」的性质：糊不出图外的黑边。
        int W2 = 8, H2 = 4;
        int[] half = new int[W2 * H2];
        for (int y = 0; y < H2; y++) for (int x = 0; x < W2; x++) {
            int v = x < W2 / 2 ? 255 : 0;
            half[y * W2 + x] = argb(255, v, v, v);
        }
        VehImage.boxBlur(half, W2, H2, 2);
        eq("分界左一格：三白二黑", half[3] & 0xFF, 153);
        eq("分界右一格：二白三黑", half[4] & 0xFF, 102);
        eq("再往右一格：一白四黑", half[5] & 0xFF, 51);
        eq("最左还是纯白（复制边，不生成黑 halo）", half[0] & 0xFF, 255);
        eq("最右还是纯黑", half[W2 - 1] & 0xFF, 0);
        eq("每一行糊完一样（竖向那遍对等值列是恒等）", half[W2] & 0xFF, half[0] & 0xFF);
        boolean desc = true;
        for (int x = 1; x < W2; x++) if ((half[x] & 0xFF) > (half[x - 1] & 0xFF)) desc = false;
        check(desc, "过渡必须单调，不许中间冒出亮斑");

        System.out.println("VehImageCheck OK (" + n + " 项)");
    }

    private static void eq(String label, Object got, Object want) {
        n++;
        if (!String.valueOf(got).equals(String.valueOf(want))) {
            throw new AssertionError("VehImageCheck 失败: " + label + " → " + got + " != " + want);
        }
    }

    private static void check(boolean ok, String what) {
        n++;
        if (!ok) throw new AssertionError("VehImageCheck 失败: " + what);
    }
}
