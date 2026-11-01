package com.seagull.floatdesktop;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 悬浮权限引导页（P0，自闭桌面 SettingsDialog 权限栏同构）。
 *
 * 无 root 装机的「说明书」：悬浮窗 → 无障碍 → 通知监听 → 定位，
 * 每项 = 状态行 + 去开启 按钮；另给 ADB 一键脚本（照抄自闭文案，换海鸥包名）。
 * root 用户不需要这页 —— RootGate.ensureAll 已静默授权，页面顶部会如实显示。
 */
public class OverlayPermissionActivity extends Activity {

    /* ---------------- 授权链状态（独立 SP，非桌面配置） ---------------- */

    private static android.content.SharedPreferences sp(Context c) {
        return c.getSharedPreferences("permchain", Context.MODE_PRIVATE);
    }

    /** 授权链完成标记（HomeActivity 检测到全绿时写；首次链未完成 → 开桌面主动弹本页）。 */
    public static void markChainDone(Context c) {
        try { sp(c).edit().putBoolean("done", true).apply(); } catch (Throwable ignored) {
        }
    }

    public static boolean chainDone(Context c) {
        try { return sp(c).getBoolean("done", false); } catch (Throwable t) { return false; }
    }

    /** 无障碍「曾经开过」记忆 —— 掉线检测的基线（开了又掉 → 回桌面要求补授权）。 */
    public static void markA11yWasOn(Context c, boolean on) {
        try { sp(c).edit().putBoolean("a11yWasOn", on).apply(); } catch (Throwable ignored) {
        }
    }

    public static boolean a11yWasOn(Context c) {
        try { return sp(c).getBoolean("a11yWasOn", false); } catch (Throwable t) { return false; }
    }

    private LinearLayout body;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        OverlayGate.lift(getWindow());   // 弹到别的 App 上面（悬浮桌面纪律）
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Color.parseColor("#F2F3F5"));
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (getResources().getDisplayMetrics().density * 16);
        body.setPadding(pad, pad, pad, pad);
        sv.addView(body, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(sv);
    }

    @Override
    protected void onResume() {
        super.onResume();
        render();
    }

    private void render() {
        body.removeAllViews();
        title("悬浮权限引导");

        if (RootGate.hasGranted(this)) {
            note("root 在位，权限已自动授权（RootGate）。本页仅供核对。");
        }

        // ① 悬浮窗（一切悬浮卡的前提）
        boolean ov = OverlayGate.canReally(this);
        section(ov ? "✓ 悬浮窗：实测可用" : "✗ 悬浮窗：未授权（必须）", ov ? "#2E7D32" : "#C62828");
        if (!ov) {
            button("去开启（跳系统设置）", v -> OverlayGate.openPermissionPage(this));
            adbBox("ADB 一条命令放行：\n" + OverlayGate.adbCommand(this));
        }

        // ② 无障碍（前台判定 / 全局键 / 后台拉起豁免）
        boolean a11y = OverlayGate.a11yEnabled(this);
        section(a11y ? "✓ 无障碍：已启用" : "✗ 无障碍：未启用（卡片显隐/免 root 拉起 App）",
                a11y ? "#2E7D32" : "#C62828");
        if (!a11y) {
            button("去开启（无障碍设置）", v -> {
                try {
                    startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (Throwable t) {
                    toast("跳转失败：" + t.getMessage());
                }
            });
        }

        // ③ 通知监听（媒体/歌词数据）
        boolean nl = OverlayDiag.notiListenEnabled(this);
        section(nl ? "✓ 通知监听：已启用" : "○ 通知监听：未启用（悬浮歌词需要）",
                nl ? "#2E7D32" : "#8D6E63");
        if (!nl) {
            button("去开启（通知使用权）", v -> {
                try {
                    startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (Throwable t) {
                    toast("跳转失败：" + t.getMessage());
                }
            });
            adbBox("ADB 一条命令放行：\nadb shell cmd notification allow_listener "
                    + getPackageName() + "/" + MediaListenerService.class.getName());
        }

        // ④ 定位（天气/车速）
        boolean loc = checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
        section(loc ? "✓ 定位：已授权" : "○ 定位：未授权（天气卡需要）",
                loc ? "#2E7D32" : "#8D6E63");
        if (!loc) {
            button("去授权（系统弹窗）", v ->
                    requestPermissions(new String[]{
                            android.Manifest.permission.ACCESS_FINE_LOCATION,
                            android.Manifest.permission.ACCESS_COARSE_LOCATION}, 1));
        }

        // ADB 全套脚本
        title("ADB 一键脚本（无 root 车机）");
        note("电脑 adb 连车机，逐条粘贴执行；执行完回本页看状态变绿。");
        adbBox(RootGate.adbScript(this));

        // 体检
        button("悬浮体检（AppOps / probe / 失败记录）", v -> {
            OverlayGate.resetProbe();
            new AlertDialog.Builder(this)
                    .setTitle("悬浮体检")
                    .setMessage(OverlayDiag.report(this))
                    .setPositiveButton("好", null)
                    .show();
        });
    }

    /* ---------------- 极简构建式 UI（无新 res，风格随 Theme.Seagull） ---------------- */

    private void title(String s) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextSize(18);
        tv.setPadding(0, dp(18), 0, dp(6));
        body.addView(tv);
    }

    private void section(String s, String color) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(15);
        tv.setTextColor(Color.parseColor(color));
        tv.setPadding(0, dp(10), 0, dp(4));
        body.addView(tv);
    }

    private void note(String s) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(13);
        tv.setTextColor(Color.parseColor("#666666"));
        tv.setPadding(0, dp(2), 0, dp(4));
        body.addView(tv);
    }

    private void button(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(4), 0, dp(4));
        body.addView(b, lp);
    }

    private void adbBox(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(12);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextColor(Color.parseColor("#333333"));
        tv.setBackgroundColor(Color.parseColor("#E8EAED"));
        tv.setPadding(dp(10), dp(8), dp(10), dp(8));
        tv.setTextIsSelectable(true);
        tv.setGravity(Gravity.START);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(4), 0, dp(8));
        body.addView(tv, lp);
        Button cp = new Button(this);
        cp.setText("复制以上命令");
        cp.setAllCaps(false);
        cp.setOnClickListener(v -> {
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("adb", text));
                toast("已复制");
            } catch (Throwable t) {
                toast("复制失败：" + t.getMessage());
            }
        });
        body.addView(cp, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private int dp(float v) {
        return (int) (getResources().getDisplayMetrics().density * v + 0.5f);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
