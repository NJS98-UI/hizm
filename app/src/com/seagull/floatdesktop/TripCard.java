package com.seagull.floatdesktop;

import android.app.Activity;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 批次 D2：右上卡片区「本次行程」卡。
 *
 * 数据全在 LocationHelper 的进程级行程状态里（tripKm/tripSeconds，进程起算），
 * 油量取 ObdEngine.STATE.fuelPct。本卡不自己算里程、不自己开定位通道：
 * 可见时 acquire（引用计数，与驻车页行车块共用同一路定位），不可见 release。
 *
 * 无定位权限时给一行提示，而不是空卡 —— 权限入口在驻车页行车块上。
 */
public final class TripCard extends LinearLayout {

    private final TextView km;
    private final TextView detail;
    private final TextView fuel;
    private final TextView hint;
    private boolean active;

    private final Heartbeat.Tick tick = t -> refresh();
    private final LocationHelper.Listener gps = loc -> refresh();

    public TripCard(Activity act) {
        super(act);
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xE6101418);
        bg.setCornerRadius(dp(act, 12));
        setBackground(bg);
        int pad = dp(act, 10);
        setPadding(pad, pad, pad, pad);

        km = new TextView(act);
        km.setTextColor(0xFFFFFFFF);
        km.setTextSize(24);
        km.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        km.setIncludeFontPadding(false);
        addView(km, new LayoutParams(-1, -2));

        detail = new TextView(act);
        detail.setTextColor(0xCCFFFFFF);
        detail.setTextSize(12);
        detail.setMaxLines(1);
        addView(detail, new LayoutParams(-1, -2));

        fuel = new TextView(act);
        fuel.setTextColor(0x99FFFFFF);
        fuel.setTextSize(12);
        fuel.setMaxLines(1);
        addView(fuel, new LayoutParams(-1, -2));

        hint = new TextView(act);
        hint.setTextColor(0x80FFFFFF);
        hint.setTextSize(11);
        hint.setMaxLines(1);
        hint.setVisibility(GONE);
        addView(hint, new LayoutParams(-1, -2));

        refresh();
    }

    /** 卡片区显示本卡时为真：心跳 + 定位订阅随显隐起停。 */
    public void setActive(boolean on) {
        if (active == on) return;
        active = on;
        if (on) {
            Heartbeat.add(tick);
            if (LocationHelper.hasPermission(getContext())) LocationHelper.acquire(getContext(), gps);
            refresh();
        } else {
            Heartbeat.remove(tick);
            LocationHelper.release(gps);
        }
    }

    private void refresh() {
        float k = LocationHelper.tripKm();
        long sec = LocationHelper.tripSeconds();
        km.setText(String.format(java.util.Locale.US, "%.1f km", k));
        float hours = sec / 3600f;
        int avg = hours > 0.001f ? Math.round(k / hours) : 0;
        detail.setText(String.format(java.util.Locale.US, "本次 %s · 均速 %d km/h",
                dur(sec), avg));

        ObdEngine.State s = ObdEngine.STATE;
        if (!Float.isNaN(s.fuelPct)) {
            fuel.setVisibility(VISIBLE);
            fuel.setText(String.format(java.util.Locale.US, "油量 %.0f%%", s.fuelPct));
        } else {
            fuel.setVisibility(GONE);
        }

        boolean perm = LocationHelper.hasPermission(getContext());
        hint.setVisibility(perm ? GONE : VISIBLE);
        if (!perm) hint.setText("未授权定位（驻车页行车块可授权）");
    }

    private static String dur(long sec) {
        if (sec >= 3600) {
            return String.format(java.util.Locale.US, "%d小时%02d分钟", sec / 3600, (sec % 3600) / 60);
        }
        return Math.max(1, sec / 60) + "分钟";
    }

    private static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics()));
    }
}
