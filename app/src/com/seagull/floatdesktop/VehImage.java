package com.seagull.floatdesktop;

/**
 * 批次 C5：车辆图的像素后处理 —— 纯 int[] 运算，零 Android 依赖。
 *
 * 为什么不吃 Bitmap：这几步（裁透明边、白底转透明、边缘羽化、盒式模糊）本质是逐像素
 * 改 alpha 或改色，抽成 int[] 就能在 JVM 里用造的图钉死（VehImageCheck），而不必为了验证
 * 一个边界是否差一像素去装模拟器。Android 侧只负责 getPixels / createBitmap 两次搬运。
 *
 * 像素格式固定 ARGB_8888 的 int 表示：>>>24 alpha、>>16 r、>>8 g、&0xFF b。
 * 全部就地改或返回新数组，绝不返回 null 表示「没内容」以外的意思。
 */
final class VehImage {

    private VehImage() { }

    /** 裁边结果：{新宽, 新高, 左上角在原图里的 x, y}；整图全透明返回 null。 */
    static final class Box {
        final int w, h, x, y;
        Box(int w, int h, int x, int y) { this.w = w; this.h = h; this.x = x; this.y = y; }
    }

    /* ==================== 1. alpha 包围盒 ==================== */

    /**
     * 不透明像素的包围盒（含边界）。a == 0 视为空。
     *
     * 为什么值得做：用户图十有八九带一大圈透明边（导出时的画布），不裁掉的话
     * 「车」在页面上永远偏小、投影还落在透明区中间 —— 看着就是贴了张图。
     * 裁完之后等比摆位吃的是车本身的尺寸，摆多大就是多大。
     */
    static Box alphaBox(int[] px, int w, int h) {
        if (px == null || w <= 0 || h <= 0 || px.length < w * h) return null;
        int l = w, t = h, r = -1, b = -1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                if ((px[row + x] >>> 24) == 0) continue;
                if (x < l) l = x;
                if (x > r) r = x;
                if (y < t) t = y;
                if (y > b) b = y;
            }
        }
        if (r < l || b < t) return null;                 // 整图全透明
        return new Box(r - l + 1, b - t + 1, l, t);
    }

    /** 按包围盒裁出一张新图（拷贝，不动原数组）。Box 为 null 时原样返回。 */
    static int[] crop(int[] px, int w, Box bx) {
        if (px == null || bx == null) return px;
        int[] out = new int[bx.w * bx.h];
        for (int y = 0; y < bx.h; y++) {
            System.arraycopy(px, (y + bx.y) * w + bx.x, out, y * bx.w, bx.w);
        }
        return out;
    }

    /* ==================== 2. 白底转透明 ==================== */

    /**
     * 把接近白色的像素按「离白有多远」线性抠成透明（纯色底的官方渲染图最吃这一招）。
     *
     * 判据用两个量：lo = 三通道最小值（越暗越不像白底）、sat = 最大减最小
     * （越饱和越不像白底），d = max(255-lo, sat) 就是「离白底的距离」。
     * d >= th 完全保留，d == 0 完全透明，中间线性过渡 —— 不做二值硬切，
     * 硬切会在车身边留一圈锯齿状的白渣，比不抠还难看。
     */
    static void keyWhite(int[] px, int th) {
        if (px == null || th <= 0) return;
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            if ((c >>> 24) == 0) continue;                       // 已经透明，别把黑当白
            int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
            int lo = Math.min(r, Math.min(g, b));
            int d = Math.max(255 - lo, Math.max(r, Math.max(g, b)) - lo);
            if (d >= th) continue;
            int a = (int) ((c >>> 24) * (d / (float) th) + 0.5f);
            px[i] = (a << 24) | (c & 0x00FFFFFF);
        }
    }

    /* ==================== 3. 边缘羽化 ==================== */

    /**
     * 四边各 fe 像素宽的带里，alpha 线性衰减到 0（贴到最外圈就是全透）。
     *
     * 说清楚它是什么、不是什么：这是「图的外沿」渐隐，不是车身轮廓分割。
     * 配合裁透明边用才有意义 —— 裁完边后车的最外沿就是图的边，羽化这一圈，
     * 车的头尾和车顶就融进壁纸里；不裁边直接羽化，只会把看不见的透明区
     * 再变透明一次，白做功。
     */
    static void feather(int[] px, int w, int h, int fe) {
        if (px == null || fe <= 0 || w <= 0 || h <= 0) return;
        // 带宽不能超过半边，否则中心也被抹平（40dp 的滑杆配 200px 的图就会这样）
        int band = Math.min(fe, Math.min(w, h) / 2);
        for (int y = 0; y < h; y++) {
            int dy = Math.min(y, h - 1 - y);
            int row = y * w;
            for (int x = 0; x < w; x++) {
                int k = Math.min(dy, Math.min(x, w - 1 - x));
                if (k >= band) continue;                          // 带外不动
                int c = px[row + x];
                int a = c >>> 24;
                if (a == 0) continue;
                a = a * k / band;
                px[row + x] = (a << 24) | (c & 0x00FFFFFF);
            }
        }
    }

    /* ==================== 4. 盒式模糊（批次 C11 全息玻璃） ==================== */

    /**
     * 可分离盒式模糊（横一遍竖一遍，越界索引钳到端点 = 复制边），就地改。
     *
     * 只用于驻车页的全息玻璃：先降采样再糊，半径是降采样后的像素数，
     * 所以整块玻璃的计算量和预览窗的实际尺寸脱钩（百来个点，主线程一次几十微秒）。
     * RenderScript 新代码不许碰、RenderEffect 要 API 31（本项目 minSdk 29），
     * 而这块糊本来就要逐像素压 alpha 渐变 —— 反正都要走一遍数组，糊在这里一起糊完。
     *
     * alpha 通道跟着糊是有意的：玻璃的 alpha 渐变是糊完之后另外盖上去的（见 MapGlass），
     * 传进来的源是全不透明的壁纸采样，糊完仍全不透明，不会自己长出透明边。
     */
    static void boxBlur(int[] px, int w, int h, int r) {
        if (px == null || w <= 0 || h <= 0 || px.length < w * h) return;
        if (r <= 0) return;                                   // 0 = 关掉效果（合法设置）
        if (r > w) r = w;
        if (r > h) r = h;
        int[] tmp = new int[w * h];
        blur1d(px, tmp, w, h, r, true);
        blur1d(tmp, px, w, h, r, false);
    }

    /** 一维滑窗：horiz=true 按行糊，false 按列糊。窗口和用 long，防大半径下累加溢出。 */
    private static void blur1d(int[] src, int[] dst, int w, int h, int r, boolean horiz) {
        int len = horiz ? w : h;
        int lines = horiz ? h : w;
        int step = horiz ? 1 : w;
        int win = 2 * r + 1;
        for (int l = 0; l < lines; l++) {
            int base = horiz ? l * w : l;
            long ar = 0, ag = 0, ab = 0, aa = 0;
            for (int k = -r; k <= r; k++) {
                int c = src[base + clampIdx(k, len) * step];
                ar += (c >> 16) & 0xFF;
                ag += (c >> 8) & 0xFF;
                ab += c & 0xFF;
                aa += c >>> 24;
            }
            for (int i = 0; i < len; i++) {
                dst[base + i * step] = (int) ((aa / win) << 24) | ((int) (ar / win) << 16)
                        | ((int) (ag / win) << 8) | (int) (ab / win);
                // 滑一格：进一个出一个，两个索引都钳到端点（复制边，不会把黑色当外延吃进来）
                int ci = src[base + clampIdx(i + r + 1, len) * step];
                int co = src[base + clampIdx(i - r, len) * step];
                ar += ((ci >> 16) & 0xFF) - ((co >> 16) & 0xFF);
                ag += ((ci >> 8) & 0xFF) - ((co >> 8) & 0xFF);
                ab += (ci & 0xFF) - (co & 0xFF);
                aa += (ci >>> 24) - (co >>> 24);
            }
        }
    }

    private static int clampIdx(int i, int len) {
        return i < 0 ? 0 : (i >= len ? len - 1 : i);
    }
}
