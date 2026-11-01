package com.seagull.floatdesktop;

import android.view.View;
import android.widget.FrameLayout;

/**
 * 批次 C12：桌面块「按比例摆位」的唯一算法出口（壁纸页七块 + 驻车页四块共用）。
 *
 * 口径和批次 CI 定下来的一样，两个页面绝不允许各写一遍：
 *   · x = 块**中点**在父容器宽度里的比例，y = 块**顶边**在父容器高度里的比例；
 *     为什么 x 用中点而 y 用顶边：横向用户是「把它摆在这条竖线上」，纵向是「从这条横线往下长」，
 *     真机反馈里最顺手的就这一种，改成两个都用中点会让文字块换字号时往上跳。
 *   · 四周留 inset（壁纸页 8dp）：贴边摆会切掉阴影和字距，看着像没渲染完。
 *   · 子块比父容器还大时不报错，退化成贴 inset（Math.max 那一手）——
 *     车机上有小屏（1280×720 / 密度 1.0）+ 特大字号的组合，块宽超过页宽是真会出现的事。
 *
 * 为什么纯算法与 View 搬运分开：上面那三条是「差一像素就会被看出来」的东西，
 * 纯 static 方法能在 JVM 里用造的数钉死（BlockPlaceCheck），不用装模拟器。
 */
final class BlockPlace {

    private BlockPlace() { }

    /** 比例 → 左上角像素。父尺寸非法（<= 0，还没测量）返回 null，调用侧保持原位。 */
    static int[] place(int parentW, int parentH, int childW, int childH,
                       float xRatio, float yRatio, int inset) {
        if (parentW <= 0 || parentH <= 0) return null;
        int cw = Math.max(0, childW), ch = Math.max(0, childH);
        int left = clamp(Math.round(parentW * xRatio - cw / 2f), inset,
                Math.max(inset, parentW - cw - inset));
        int top = clamp(Math.round(parentH * yRatio), inset,
                Math.max(inset, parentH - ch - inset));
        return new int[]{left, top};
    }

    /** 拖动增量 → 新左上角（同样夹在 inset 内）。父尺寸非法时原值返回，不让块飞到负坐标。 */
    static int[] nudge(int parentW, int parentH, int childW, int childH,
                       int left, int top, float dx, float dy, int inset) {
        int cw = Math.max(0, childW), ch = Math.max(0, childH);
        int nl = left, nt = top;
        if (parentW > 0) {
            nl = clamp(left + Math.round(dx), inset, Math.max(inset, parentW - cw - inset));
        }
        if (parentH > 0) {
            nt = clamp(top + Math.round(dy), inset, Math.max(inset, parentH - ch - inset));
        }
        return new int[]{nl, nt};
    }

    /** 左上角 → 存档比例。父尺寸非法返回 null（不写脏比例，这是「重启后块跑出屏幕」的来源）。 */
    static float[] save(int parentW, int parentH, int childW, int childH, int left, int top) {
        if (parentW <= 0 || parentH <= 0) return null;
        return new float[]{(left + Math.max(0, childW) / 2f) / parentW, (float) top / parentH};
    }

    /* ------------------------- View 侧搬运 ------------------------- */

    /** 按比例把块摆进父容器；位置没变就不碰 setLayoutParams（审计 M5：省一整轮 requestLayout）。 */
    static boolean apply(View box, int parentW, int parentH, float xRatio, float yRatio, int inset) {
        int[] p = place(parentW, parentH, box.getMeasuredWidth(), box.getMeasuredHeight(),
                xRatio, yRatio, inset);
        return writeMargins(box, p);
    }

    /** 拖动一帧：按当前 margin + 手指位移改位置。 */
    static boolean shiftBy(View box, int parentW, int parentH, float dx, float dy, int inset) {
        FrameLayout.LayoutParams lp = margins(box);
        if (lp == null) return false;
        int[] p = nudge(parentW, parentH, box.getMeasuredWidth(), box.getMeasuredHeight(),
                lp.leftMargin, lp.topMargin, dx, dy, inset);
        return write(box, p[0], p[1]);
    }

    /** 把块当前的位置读成存档比例；还没测量返回 null。 */
    static float[] ratiosOf(View box, int parentW, int parentH) {
        FrameLayout.LayoutParams lp = margins(box);
        if (lp == null) return null;
        return save(parentW, parentH, box.getMeasuredWidth(), box.getMeasuredHeight(),
                lp.leftMargin, lp.topMargin);
    }

    /* ------------------------- 内部 ------------------------- */

    private static boolean writeMargins(View box, int[] p) {
        return p != null && write(box, p[0], p[1]);
    }

    private static boolean write(View box, int left, int top) {
        FrameLayout.LayoutParams lp = margins(box);
        if (lp == null) return false;
        if (lp.leftMargin == left && lp.topMargin == top) return false;
        lp.leftMargin = left;
        lp.topMargin = top;
        box.setLayoutParams(lp);
        return true;
    }

    /** 只认 FrameLayout 的 margin 摆位；不是它（父容器用错了）就安静返回 null，不抛。 */
    private static FrameLayout.LayoutParams margins(View box) {
        Object o = box == null ? null : box.getLayoutParams();
        return o instanceof FrameLayout.LayoutParams ? (FrameLayout.LayoutParams) o : null;
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : Math.min(v, hi);
    }
}
