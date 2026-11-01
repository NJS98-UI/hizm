package com.seagull.floatdesktop;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;

/**
 * 批次 C11：驻车页地图预览的「全息玻璃」层 —— 一张盖在借来的画面之上的雾层。
 *
 * 它解决的是「不要卡片叠层感」这一条。做法不是给 SurfaceView 做实时高斯模糊
 * （live surface 糊不了，RenderEffect 又要 API 31，本项目 minSdk 29），而是：
 *   1. 从 root 正在铺的那张壁纸里，抠出预览窗这一块矩形对应的像素（先降采样到网格）；
 *   2. 网格上做一次盒式模糊（VehImage.boxBlur），半径吃 carMapBlur；
 *   3. 逐像素压 alpha：中心只留一点雾（100% - 中心清晰度）、最外沿压到全实（255），
 *      中间这条「实 → 散」的过渡带宽度 = 短边 x 边缘消散宽度，边缘雾化管雾往里堆多快；
 *      算法全在 CarHomeCfg 的纯函数里，可自检；
 *   4. 这张「背景色 + 中心透边缘全实」的位图盖在画面上 —— 地图的边在预览窗边界上就已经
 *      散进它自己身后的背景里，看不见矩形框，看着像地图浮在全息玻璃里。
 *
 * 三层参数分别落在三处：**画面本体** = SurfaceView 的 alpha（carMapOpacity），
 * **中心雾** 与 **边缘雾** = 这张玻璃位图的 alpha 渐变（carMapClear / carMapFog）。
 * 裁切一次都不做 —— 地图主体永远保持完整比例，边缘全部交给雾化。
 *
 * 代价与纪律：
 *   · 只在签名变了才重算（壁纸、矩形、六个参数、日夜任何一个变了才算一次），
 *     心跳那一拍绝不进这里（审计 M1）；网格最多一百来个点，主线程一次几十微秒；
 *   · 缓存的位图是**共享只读**的，调用侧只画不回收（对齐 Wallpaper.loadForScreen 的规矩）；
 *   · 取色用的壁纸路径必须和 HomeActivity 铺的是同一份，所以走 Skin.currentWall，
 *     不在这里再判一遍日夜 —— 两处判断迟早打脸。
 */
final class MapGlass {

    private MapGlass() { }

    /** 取色网格长边上限（像素）：玻璃本来就是糊的，网格再细也看不出来，只是白算。 */
    private static final int GRID_MAX = 132;

    private static String key;
    private static Bitmap cache;

    /**
     * 要一块盖在 (box 矩形) 上的玻璃；sig 完全没变就复用上一张。
     *
     * @param wall   当前壁纸（铺满屏那一份，可为 null：动态壁纸或压根没设）
     * @param box    预览窗在屏幕上的像素矩形（调用侧 getLocationOnScreen 取的现值）
     * @param scrW   屏幕宽高，用来把 box 映射进 wall 自己的像素坐标
     *               （壁纸是 Gravity.FILL 铺满的，wall 尺寸不一定等于屏幕尺寸）
     */
    static Bitmap get(Context c, LauncherModel m, Bitmap wall, Rect box,
                      int scrW, int scrH, String sig) {
        if (c == null || m == null || sig == null) return null;
        int bw = box == null ? 0 : box.width(), bh = box == null ? 0 : box.height();
        if (bw <= 1 || bh <= 1) return null;
        synchronized (MapGlass.class) {
            if (sig.equals(key) && cache != null && !cache.isRecycled()) return cache;
        }
        float dens = c.getResources().getDisplayMetrics().density;
        int sc = Math.max(1, Math.round(Math.max(bw, bh) / (float) GRID_MAX));
        int gw = Math.max(2, bw / sc), gh = Math.max(2, bh / sc);

        Bitmap grid = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(grid);
        if (wall != null && !wall.isRecycled()) {
            Rect src = mapToWall(box, wall.getWidth(), wall.getHeight(), scrW, scrH);
            Paint p = new Paint();
            p.setFilterBitmap(true);
            p.setDither(false);
            cv.drawBitmap(wall, src, new Rect(0, 0, gw, gh), p);
        } else {
            // 没有静态壁纸（动态壁纸在播 / 用户没设图）：拿本页底色当取色源，
            // 玻璃照样有中心清边缘雾的层次，只是不跟着画面变 —— 这是降级不是事故
            cv.drawColor(Skin.c(R.color.ground));
        }
        int[] px = new int[gw * gh];
        grid.getPixels(px, 0, gw, 0, 0, gw, gh);
        grid.recycle();                       // 这张是我们自己造的，画完就可以收

        int[] out = new int[gw * gh];
        // 两件事一起在这里做完（都在糊之前，顺序不能倒）：
        //   1. 半透明像素先落到本页底色上 —— 壁纸 PNG 有透明洞的话，直接糊会把洞里的
        //      全 0 颜色糊成一团黑雾，alpha 渐变一盖就成了一块黑斑；
        //   2. 跟着壁纸遮罩压暗 —— root 上盖的是 alpha=wallDim% 的黑，取色不压就是
        //      预览里的雾比屏幕其余部分亮一截，那就又变成一块卡片。
        int keep = 100 - CarHomeCfg.pct(m.wallDim, 0);
        int bg = Skin.c(R.color.ground);
        int bgR = (bg >> 16) & 0xFF, bgG = (bg >> 8) & 0xFF, bgB = bg & 0xFF;
        for (int i = 0; i < px.length; i++) {
            int p = px[i];
            int a = p >>> 24, r = (p >> 16) & 0xFF, g = (p >> 8) & 0xFF, b = p & 0xFF;
            if (a < 255) {
                int inv = 255 - a;
                r = (r * a + bgR * inv) / 255;
                g = (g * a + bgG * inv) / 255;
                b = (b * a + bgB * inv) / 255;
            }
            out[i] = 0xFF000000 | ((r * keep / 100) << 16)
                    | ((g * keep / 100) << 8) | (b * keep / 100);
        }
        // 半径按网格缩放到屏像素口径；0 就是 0 —— boxBlur 见 r<=0 直接返回，
        // 这里不能再 max(1,...)，否则「雾化半径 = 0」这项设置在语义上是骗人的。
        int blur = Math.max(0, Math.round((float) Math.max(0, m.carMapBlur) * dens / sc));
        VehImage.boxBlur(out, gw, gh, blur);

        int band = CarHomeCfg.fadeBand(gw, gh, m.carMapFade);
        for (int y = 0, i = 0; y < gh; y++) {
            for (int x = 0; x < gw; x++, i++) {
                int a = CarHomeCfg.fogAlpha(CarHomeCfg.edgeIn(x, y, gw, gh, band),
                        m.carMapClear, m.carMapFog);
                out[i] = (a << 24) | (out[i] & 0x00FFFFFF);
            }
        }
        Bitmap b = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888);
        b.setPixels(out, 0, gw, 0, 0, gw, gh);
        synchronized (MapGlass.class) {
            key = sig;
            cache = b;                        // 旧的那张只是丢引用，绝不 recycle（可能有人在画）
        }
        return b;
    }

    /**
     * 屏幕矩形 → 壁纸位图矩形。壁纸按 Gravity.FILL 铺满屏幕，所以是两个方向各自线性拉伸；
     * 源矩形必须非零宽且落在图内，否则 drawBitmap 直接抛（这是崩在心跳上的那类事故）。
     */
    private static Rect mapToWall(Rect box, int wallW, int wallH, int scrW, int scrH) {
        if (scrW <= 0) scrW = wallW;
        if (scrH <= 0) scrH = wallH;
        int l = clamp(box.left * wallW / scrW, 0, wallW - 1);
        int r = clamp(Math.round((float) box.right * wallW / scrW), l + 1, wallW);
        int t = clamp(box.top * wallH / scrH, 0, wallH - 1);
        int b = clamp(Math.round((float) box.bottom * wallH / scrH), t + 1, wallH);
        return new Rect(l, t, r, b);
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
