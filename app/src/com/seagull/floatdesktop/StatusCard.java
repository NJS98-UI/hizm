package com.seagull.floatdesktop;

import android.app.Activity;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 批次 D2：右上卡片区「车况仪表」卡。
 *
 * 四行：转速 / 水温 / 电压 / 油量 —— 全部来自 ObdEngine.STATE（P1 已接的
 * 五个标准 PID），不在本卡新开任何蓝牙/轮询。原地 setText（审计 M4 纪律：
 * 事件驱动单行刷新，不整树重建）。
 *
 * 取数只在卡可见时跑（setActive）：卡片区切到别的卡、桌面退后台都不留
 * 1s 唤醒源。OBD 本身由 HomeActivity 管起停，本卡只读快照。
 */
public final class StatusCard extends LinearLayout {

    private final TextView rpm;
    private final TextView coolant;
    private final TextView volt;
    private final TextView fuel;
    private final TextView state;
    private boolean active;

    private final Heartbeat.Tick tick = t -> refresh();

    public StatusCard(Activity act) {
        super(act);
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xE6101418);
        bg.setCornerRadius(dp(act, 12));
        setBackground(bg);
        int pad = dp(act, 10);
        setPadding(pad, pad, pad, pad);

        rpm = addRow(act, "转速");
        coolant = addRow(act, "水温");
        volt = addRow(act, "电压");
        fuel = addRow(act, "油量");
        state = new TextView(act);
        state.setTextColor(0x80FFFFFF);
        state.setTextSize(11);
        state.setMaxLines(1);
        state.setEllipsize(android.text.TextUtils.TruncateAt.END);
        addView(state, new LayoutParams(-1, -2));
        refresh();
    }

    /** 一行「标签 …… 值」，返回值那一栏的 TextView。 */
    private TextView addRow(Context c, String label) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView k = new TextView(c);
        k.setText(label);
        k.setTextColor(0x99FFFFFF);
        k.setTextSize(12);
        TextView v = new TextView(c);
        v.setTextColor(0xFFFFFFFF);
        v.setTextSize(16);
        v.setGravity(Gravity.RIGHT);
        v.setMaxLines(1);
        row.addView(k, new LayoutParams(-2, -2));
        row.addView(new android.view.View(c), new LayoutParams(0, -1, 1f));
        row.addView(v, new LayoutParams(-2, -2));
        addView(row, new LayoutParams(-1, -2));
        return v;
    }

    /** 卡片区显示本卡时为真；离开即摘心跳。 */
    public void setActive(boolean on) {
        if (active == on) return;
        active = on;
        if (on) {
            Heartbeat.add(tick);
            refresh();
        } else {
            Heartbeat.remove(tick);
        }
    }

    private void refresh() {
        ObdEngine.State s = ObdEngine.STATE;
        rpm.setText(num(s.rpm, "%.0f", " rpm"));
        coolant.setText(num(s.coolantC, "%.0f", "°C"));
        volt.setText(num(s.voltageV, "%.1f", " V"));
        fuel.setText(num(s.fuelPct, "%.0f", "%"));
        String hint = s.online ? "OBD 在线" : s.status;
        if (hint == null || hint.isEmpty()) hint = "OBD 未在线";
        state.setText(hint);
    }

    private static String num(float v, String fmt, String unit) {
        if (Float.isNaN(v)) return "--";
        return String.format(java.util.Locale.US, fmt, v) + unit;
    }

    private static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics()));
    }
}
