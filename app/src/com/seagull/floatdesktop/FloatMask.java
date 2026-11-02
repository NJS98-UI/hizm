package com.seagull.floatdesktop;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Shader;
import android.graphics.BitmapShader;
import android.graphics.Matrix;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

/**
 * 槽位壁纸遮罩层（对照自闭桌面 DeskActivity.attachKuwoMask/syncKuwoMask/drawMask 定案）：
 * 悬浮应用在位时，给槽位矩形挂一层【纯视觉、永不挡手】的壁纸快照遮罩 ——
 *  · flags 0x118 = NOT_FOCUSABLE | NOT_TOUCHABLE | LAYOUT_IN_SCREEN：
 *    遮罩不聚焦不触摸，用户对矩形区域的触摸全部穿透到下面的悬浮窗/桌面；
 *  · 填充 = 壁纸快照（BitmapShader），遮罩视觉上"消失"在壁纸里；
 *  · 作用：悬浮窗 resize 中间态/坐标系偏差导致的应用窗口外溢被视觉兜住，
 *    且外溢区域永远可点（参考桌面 D2 层的完整移植）。
 *
 * 单例双槽（mask1/mask2）。窗口类型与 FloatHost 同源（2038 降级链）。
 */
public final class FloatMask {
    private static final String TAG = "SeagullFloatMask";
    private static final Handler UI = new Handler(Looper.getMainLooper());

    private static final View[] MASKS = new View[2];
    private static final int[] LAST = new int[8];   // [slot*4..] x,y,w,h 缓存，同矩形跳过
    private static Bitmap wallSnap;
    private static int snapW, snapH;
    private static final Point SIZE = new Point();

    private FloatMask() {}

    private static int overlayType() {
        return android.os.Build.VERSION.SDK_INT >= 26
                ? android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : 2002;
    }

    /** 贴槽位遮罩（x,y,w,h 为屏幕绝对矩形；悬浮窗在位时调用）。 */
    public static void attach(final Context ctx, final int slot, int x, int y, int w, int h) {
        if (ctx == null || slot < 1 || slot > 2) return;
        final int i = slot - 1;
        if (w <= 0 || h <= 0) { detach(ctx, slot); return; }
        int off = i * 4;
        if (LAST[off] == x && LAST[off + 1] == y && LAST[off + 2] == w && LAST[off + 3] == h
                && MASKS[i] != null) return;   // 同矩形不重排
        LAST[off] = x; LAST[off + 1] = y; LAST[off + 2] = w; LAST[off + 3] = h;
        UI.post(() -> {
            try {
                WindowManager wm = (WindowManager) ctx.getApplicationContext()
                        .getSystemService(Context.WINDOW_SERVICE);
                if (wm == null) return;
                View v = MASKS[i];
                if (v == null) {
                    v = new View(ctx.getApplicationContext()) {
                        @Override protected void onDraw(Canvas c) { drawWall(c, this); }
                    };
                    MASKS[i] = v;
                    WindowManager.LayoutParams lp = params(x, y, w, h);
                    wm.addView(v, lp);   // 先 add = z 低于后 add 的悬浮窗 ✓
                    Log.i(TAG, "mask" + slot + " attached " + x + "," + y + " " + w + "x" + h);
                } else {
                    wm.updateViewLayout(v, params(x, y, w, h));
                }
            } catch (Throwable t) {
                Log.w(TAG, "attach" + slot + ": " + t.getMessage());
            }
        });
    }

    /** 摘槽位遮罩（closemap / 槽位解绑 / 服务销毁时调用）。 */
    public static void detach(Context ctx, int slot) {
        if (slot < 1 || slot > 2) return;
        final int i = slot - 1;
        int off = i * 4;
        LAST[off] = 0; LAST[off + 1] = 0; LAST[off + 2] = 0; LAST[off + 3] = 0;
        final View v = MASKS[i];
        MASKS[i] = null;
        if (v == null || ctx == null) return;
        UI.post(() -> {
            try {
                WindowManager wm = (WindowManager) ctx.getApplicationContext()
                        .getSystemService(Context.WINDOW_SERVICE);
                if (wm != null) wm.removeViewImmediate(v);
            } catch (Throwable ignored) {
            }
        });
    }

    /** 全部摘除（FloatSlotsService.onDestroy）。 */
    public static void detachAll(Context ctx) {
        detach(ctx, 1);
        detach(ctx, 2);
    }

    private static WindowManager.LayoutParams params(int x, int y, int w, int h) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(w, h, overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = x;
        lp.y = y;
        lp.setTitle("SeagullMask");
        // 与悬浮窗同款 inset 屏蔽（fitInsetsTypes 坑，见 CarFloatHook 复盘）——
        // 不屏蔽的话系统栏 fit 会把遮罩重排成全宽横条
        try {
            java.lang.reflect.Field f = lp.getClass().getField("fitInsetsTypes");
            f.set(lp, 0);
            java.lang.reflect.Field f2 = lp.getClass().getField("fitInsetsSides");
            f2.set(lp, 0);
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        } catch (Throwable ignored) {
        }
        return lp;
    }

    /** 壁纸快照填充（参考 drawMask：BitmapShader 平移到窗口原点，视觉=该处壁纸）。 */
    private static void drawWall(Canvas c, View v) {
        ensureSnap(v);
        if (wallSnap == null || wallSnap.isRecycled()) return;
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        BitmapShader sh = new BitmapShader(wallSnap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        Matrix m = new Matrix();
        m.setTranslate(-loc[0], -loc[1]);
        sh.setLocalMatrix(m);
        android.graphics.Paint p = new android.graphics.Paint(1);
        p.setShader(sh);
        c.drawRect(0, 0, v.getWidth(), v.getHeight(), p);
    }

    private static void ensureSnap(View v) {
        Context c = v.getContext();
        try {
            ((android.view.WindowManager) c.getSystemService(Context.WINDOW_SERVICE))
                    .getDefaultDisplay().getRealSize(SIZE);
            if (wallSnap != null && !wallSnap.isRecycled()
                    && snapW == SIZE.x && snapH == SIZE.y) return;
            android.app.WallpaperManager wpm = android.app.WallpaperManager.getInstance(c);
            android.graphics.drawable.Drawable d = wpm != null ? wpm.getDrawable() : null;
            if (d == null) { wallSnap = null; return; }
            wallSnap = Bitmap.createBitmap(SIZE.x, SIZE.y, Bitmap.Config.RGB_565);
            Canvas cv = new Canvas(wallSnap);
            d.setBounds(0, 0, SIZE.x, SIZE.y);
            d.draw(cv);
            snapW = SIZE.x;
            snapH = SIZE.y;
        } catch (Throwable t) {
            wallSnap = null;
            Log.w(TAG, "snap: " + t.getMessage());
        }
    }
}
