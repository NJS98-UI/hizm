package com.seagull.floatdesktop;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

/**
 * 主线程心跳看门狗（P5，自闭 UiWatchdog 同构精简）：
 * 后台线程每秒往主线程 post 一个心跳，心跳若迟到 >2s 记一次卡顿到 CrumbLog。
 * 车机桌面被 I/O 或 binder 拖死主线程时，crumb 时间线立刻能看出。
 */
public final class UiWatchdog {

    private static final String TAG = "SeagullUiWatchdog";
    private static final long BEAT_MS = 1000;
    private static final long STALL_MS = 2000;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Thread BEATER = new Thread(UiWatchdog::beatLoop, "seagull-uiwatchdog");
    private static volatile boolean running;
    private static volatile long lastBeatAt = SystemClock.elapsedRealtime();

    private UiWatchdog() {}

    public static synchronized void start() {
        if (running) return;
        running = true;
        BEATER.setDaemon(true);
        BEATER.start();
        Log.i(TAG, "主线程心跳看门狗已启动");
    }

    private static void beatLoop() {
        while (running) {
            long now = SystemClock.elapsedRealtime();
            long late = now - lastBeatAt;
            if (late > STALL_MS) {
                CrumbLog.crumb("UI 卡顿 " + late + "ms（主线程 " + late + "ms 没跑心跳）");
                Log.w(TAG, "主线程卡顿: " + late + "ms");
            }
            lastBeatAt = now;
            MAIN.post(() -> lastBeatAt = SystemClock.elapsedRealtime());
            try {
                Thread.sleep(BEAT_MS);
            } catch (InterruptedException e) {
                return;
            }
        }
    }
}
