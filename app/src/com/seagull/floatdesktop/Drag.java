package com.seagull.floatdesktop;

import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;

import java.util.function.BooleanSupplier;

/** 块拖动回调（dx/dy 为手指位移，px）。CI 用 --release 11，内部类不允许声明接口，故提为文件级。 */
interface Move { void run(float dx, float dy); }

/** 双指捏合缩放回调（factor 自捏合起点累计）。 */
interface Zoom { void run(float factor); }

/**
 * 批次 C12：桌面块的触摸语义，从原壁纸页的内部类提出来共用（批次 C17 起由 DeskBlocks
 * 与驻车页上的几个块共用同一套）。
 *
 * 语义（批次 CI 反馈后定下，驻车页沿用同一套，不再另发明一遍）：
 *  - 单击 = tap（文字块弹自己的菜单；预览块保持「点一下回主页看大画布」）；
 *  - 长按 = 进入拖动，并按住不放直接挪位置；
 *  - armed（已选中）时按下即拖，免长按；
 *  - 拖动 = onMove，松手 = end 落盘；
 *  - 双指捏合 = zoom（连续缩放），factor 自捏合起点累计；
 *  - 长按 / armed 拖动期间 requestDisallowInterceptTouchEvent(true) 拦住翻页 ——
 *    没有这一条，块往左拖会变成「翻页走了」，这是批次 CI 那轮真机反馈的原始症状。
 *
 * 为什么能整块搬走：它只认 target 自己（拿 context、拿 parent）和四个回调，
 * 不认「这是哪一块」。位置怎么算、落到哪个字段，全在回调里，由各自的宿主决定。
 */
final class Drag implements View.OnTouchListener {

    private final View target;
    private final Move onMove;
    private final Runnable tap, longTap, end, zoomBegin, zoomEnd;
    private final Zoom zoomMove;
    private final BooleanSupplier armed;
    private final GestureDetector gd;
    private boolean dragging, moved, pinch, longPressed;
    private float lx, ly, spanStart, spanLast;

    /** 不带缩放的构造（组件用）。 */
    Drag(View target, Move onMove, Runnable tapAction, Runnable longTapAction,
         Runnable endAction, BooleanSupplier armedSupplier) {
        this(target, onMove, tapAction, longTapAction, endAction, armedSupplier,
                null, null, null);
    }

    Drag(View target, Move onMove, Runnable tapAction, Runnable longTapAction,
         Runnable endAction, BooleanSupplier armedSupplier,
         Runnable zoomBeginAction, Zoom zoomMoveAction, Runnable zoomEndAction) {
        this.target = target;
        this.onMove = onMove;
        this.tap = tapAction;
        this.longTap = longTapAction;
        this.end = endAction;
        this.armed = armedSupplier;
        this.zoomBegin = zoomBeginAction;
        this.zoomMove = zoomMoveAction;
        this.zoomEnd = zoomEndAction;
        this.gd = new GestureDetector(target.getContext(),
                new GestureDetector.SimpleOnGestureListener() {
                    @Override public boolean onDown(MotionEvent e) { return true; }
                    @Override public boolean onSingleTapConfirmed(MotionEvent e) {
                        if (tap != null) tap.run();
                        return true;
                    }
                    @Override public void onLongPress(MotionEvent e) {
                        dragging = true;
                        longPressed = true;
                        moved = false;
                        target.getParent().requestDisallowInterceptTouchEvent(true);
                    }
                });
    }

    @Override public boolean onTouch(View v, MotionEvent e) {
        gd.onTouchEvent(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lx = e.getRawX();
                ly = e.getRawY();
                if (armed != null && armed.getAsBoolean()) {
                    dragging = true;
                    moved = false;
                    target.getParent().requestDisallowInterceptTouchEvent(true);
                }
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                if (zoomMove != null && e.getPointerCount() == 2) {
                    pinch = true;
                    moved = true;
                    spanStart = spanLast = span(e);
                    if (zoomBegin != null) zoomBegin.run();
                    target.getParent().requestDisallowInterceptTouchEvent(true);
                }
                break;
            case MotionEvent.ACTION_MOVE:
                if (pinch) {
                    float s = span(e);
                    if (spanStart > 0 && s != spanLast) {
                        zoomMove.run(s / spanStart);
                        spanLast = s;
                    }
                    break;
                }
                if (!dragging) break;
                float dx = e.getRawX() - lx, dy = e.getRawY() - ly;
                if (Math.abs(dx) + Math.abs(dy) > 4) moved = true;
                lx = e.getRawX();
                ly = e.getRawY();
                onMove.run(dx, dy);
                break;
            case MotionEvent.ACTION_POINTER_UP:
                if (pinch) {
                    pinch = false;
                    if (zoomEnd != null) zoomEnd.run();
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (pinch) {
                    pinch = false;
                    if (zoomEnd != null) zoomEnd.run();
                }
                if (dragging) {
                    // 审计 M14：armed 组件快速点按 —— DOWN 即 dragging=true，
                    // 旧实现 UP 走 longTap 弹菜单 + 300ms 后 onSingleTapConfirmed
                    // 再触发 tap，一次点击双动作。现在 armed 快速点按只留给
                    // onSingleTapConfirmed（tap），长按菜单看 longPressed 标记。
                    if (moved && end != null) end.run();
                    else if (longPressed && longTap != null) longTap.run();
                    dragging = false;
                }
                longPressed = false;
                break;
        }
        return true;
    }

    /** 两指间距（视图坐标系，间距比值与绝对位置无关）。 */
    private static float span(MotionEvent e) {
        float dx = e.getX(0) - e.getX(1), dy = e.getY(0) - e.getY(1);
        return (float) Math.sqrt(dx * dx + dy * dy);
    }
}
