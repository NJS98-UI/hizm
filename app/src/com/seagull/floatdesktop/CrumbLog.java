package com.seagull.floatdesktop;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/**
 * 面包屑日志 + 崩溃黑匣（P5 保活自愈，自闭 CrashLog 同构精简）。
 *
 * crumb()：关键动作打点（挂窗失败/授权完成/槽位变化），环形 60 条，落盘
 * files/crumb.log —— 用户报障时一看时间线就知道卡在哪一步。
 * install()：默认 UncaughtExceptionHandler 先落盘再交回系统（不吞崩溃）。
 */
public final class CrumbLog {

    private static final String TAG = "SeagullCrumb";
    private static final int MAX = 60;
    private static final ArrayDeque<String> RING = new ArrayDeque<>();
    private static final SimpleDateFormat FMT =
            new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.CHINA);

    private CrumbLog() {}

    /** 崩溃兜底：异常先写盘再交回系统默认处理。主进程 onCreate 调一次。 */
    public static void install(Context ctx) {
        try {
            final Context c = ctx.getApplicationContext();
            final Thread.UncaughtExceptionHandler prev =
                    Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
                try {
                    crumb("CRASH " + t.getName() + ": " + e);
                    StackTraceElement[] st = e.getStackTrace();
                    for (int i = 0; i < st.length && i < 12; i++) crumb("  at " + st[i]);
                    flush(c);
                } catch (Throwable ignored) {
                }
                if (prev != null) prev.uncaughtException(t, e);
            });
        } catch (Throwable ignored) {
        }
    }

    /** 打点（内存环形 + logcat；落盘时机 = 崩溃/手动 flush）。 */
    public static synchronized void crumb(String msg) {
        String line = FMT.format(new Date()) + " " + msg;
        if (RING.size() >= MAX) RING.poll();
        RING.offer(line);
        Log.i(TAG, msg);
    }

    /** 环形内容全量落盘（files/crumb.log）。 */
    public static synchronized void flush(Context ctx) {
        try {
            File f = new File(ctx.getFilesDir(), "crumb.log");
            try (FileWriter w = new FileWriter(f, true)) {
                for (String s : RING) w.write(s + '\n');
            }
            RING.clear();
        } catch (Throwable t) {
            Log.w(TAG, "crumb 落盘失败: " + t.getMessage());
        }
    }

    /** 导出文本（设置页/体检面板展示）。 */
    public static synchronized String dump() {
        StringBuilder sb = new StringBuilder();
        for (String s : RING) sb.append(s).append('\n');
        return sb.length() == 0 ? "（无面包屑）" : sb.toString().trim();
    }
}
