package com.seagull.floatdesktop;

import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 全局 1s 心跳总线（批次 Y6）。
 *
 * 旧状：Lyrics、DockBar、PipBoard 环境光各挂一个自己的 1s postDelayed ——
 * 三个独立唤醒源，同帧内多次消息泵（低端车机上就是 jank 与耗电）。现在统一
 * 成一条主线程 1s 心跳，消费方注册监听；计频（每 N 拍）由消费方自己数帧，
 * 总线不做分频记账。
 *
 * 纪律：
 *   · 回调在主线程，必须轻（微秒级），重活自己丢线程；
 *   · 监听用弱语义（CopyOnWrite + 持有短命对象时及时 remove）；
 *   · 总线常驻（进程级），没有消费者时仍然跳（1s 一次空拍开销可忽略，
 *     换来的是任何模块随到随用，不用管"谁先谁后起停"）。
 */
public final class Heartbeat {

    /** 每拍回调（主线程）。 */
    public interface Tick { void onTick(long uptimeMs); }

    private static final CopyOnWriteArrayList<Tick> TICKS = new CopyOnWriteArrayList<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile boolean running;

    private Heartbeat() {}

    /** 幂等注册；同一监听重复注册只记一次。 */
    public static void add(Tick t) {
        if (t == null || TICKS.contains(t)) return;
        TICKS.add(t);
        ensure();
    }

    public static void remove(Tick t) {
        TICKS.remove(t);
    }

    private static void ensure() {
        if (running) return;
        synchronized (Heartbeat.class) {
            if (running) return;
            running = true;
            MAIN.postDelayed(HEART, 1000L);
        }
    }

    private static final Runnable HEART = new Runnable() {
        @Override public void run() {
            MAIN.postDelayed(HEART, 1000L);
            long now = android.os.SystemClock.uptimeMillis();
            for (Tick t : TICKS) {
                try { t.onTick(now); } catch (Throwable e) {
                    android.util.Log.w("SeagullHeart", "心跳消费方异常", e);
                }
            }
        }
    };
}
