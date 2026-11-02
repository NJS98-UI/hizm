package com.seagull.floatdesktop;

import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * 设置分区页：按 EXTRA_SECTION 渲染 17 个分区之一（文案逐字对齐海鸥桌面）。
 *
 * 职责：把 LauncherModel 已有的配置字段接上 UI 与持久化。
 * 「有则增强，无则隐藏」：需要 root / 特殊权限的操作只在能力可用时出现。
 * 各分区的完整功能落地节点：布局(已有) Dock(P0-5) 快捷栏(P0-6) 主题(P0-7) 极简屏(P1-1)
 * 小白点(P1-2) 天气(P1-3) 歌词(P1-4) 任务引擎(P1-5) 海鸥岛(P1-6) 触摸通道(P2-3)。
 */
public class SettingsSectionActivity extends BaseActivity {

    public static final String EXTRA_SECTION = "section";

    private static final String[] FN_KEYS = QuickBar.FN_KEYS;
    private static final String[] FN_LABELS = QuickBar.FN_LABELS;

    private String section;

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        section = getIntent().getStringExtra(EXTRA_SECTION);
        if (section == null) section = "system";
        // 审计 H4 配套：systemBody 渲染要 Caps.level/canVirtualDisplay，首调会 fork su。
        // 后台先预热缓存，抢在用户点进「能力」分节前落地
        new Thread(() -> {
            try { Caps.hasRoot(); } catch (Throwable ignore) {}
            try { Caps.level(this); } catch (Throwable ignore) {}
            try { Caps.canVirtualDisplay(this); } catch (Throwable ignore) {}
        }, "seagull-capwarm").start();
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        model.loadApps();
        render();
        // 批次 E9：进「授权」这一页就顺手核对一次。用 refresh 而不是 verifyNow ——
        // 到点才真打网络（见 License.due），否则每次进设置都是一个包。
        if ("license".equals(section)) autoVerifyOnce();
    }

    /** 上一次自动核对的失败原因；只在授权页显示一次，不弹窗骚扰。 */
    private String verifyNote;

    /** 自动核对：结果只更新本页文字（手动「立即验证」才弹结果框）。 */
    private void autoVerifyOnce() {
        License.refresh(this, (verdict, msg) -> {
            if (dead()) return;
            if (java.util.Objects.equals(msg, verifyNote)) return;   // 没变化就别重建视图
            verifyNote = msg;
            render();
        });
    }

    private void render() {
        // 主题/强调色在这页改，改完立即重取色板再重建视图；
        // 旧实现 Skin 一直是 onCreate 时的旧色，用户点了主题看不到变化（批次 V 坐实）
        Skin.apply(model);
        setContentView(build());
    }

    /* ==================== 页面骨架 ==================== */

    private LinearLayout col;

    private View build() {
        ScrollView sv = new ScrollView(this);
        col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(Skin.c(R.color.ground));
        col.setPadding(dp(16), dp(12), dp(16), dp(24));

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = new TextView(this);
        back.setText("← 返回设置");
        back.setTextColor(Skin.c(R.color.leaf));
        back.setTextSize(15);
        back.setOnClickListener(v -> finish());
        head.addView(back);
        TextView t = new TextView(this);
        t.setText("  " + titleOf(section));
        t.setTextColor(Skin.c(R.color.text));
        t.setTextSize(17);
        head.addView(t);
        col.addView(head);

        buildBody();

        sv.addView(col);
        return sv;
    }

    private static String titleOf(String id) {
        switch (id) {
            case "dock": return "Dock 栏";
            case "blocks": return "桌面组件块";
            case "obd": return "车辆数据";
            case "quickbar": return "快捷栏";
            case "garden": return "极简屏";
            case "ball": return "小白点";
            case "theme": return "主题与壁纸";
            case "carhome": return "驻车首页";
            case "screen": return "屏幕";
            case "island": return "海鸥岛";
            case "weather": return "天气";
            case "lyrics": return "歌词";
            case "window": return "窗口";
            case "touch": return "触摸";
            case "tasks": return "自动化任务";
            case "bootanim": return "开机动画";
            case "system": return "系统";
            case "license": return "授权";
            case "neg": return "负一屏";
            case "market": return "车机工具";
            case "about": return "关于";
            default: return "布局";
        }
    }

    private void buildBody() {
        switch (section) {
            case "dock": dockBody(); break;
            case "blocks": blocksBody(); break;
            case "obd": obdBody(); break;
            case "quickbar": quickbarBody(); break;
            case "garden": gardenBody(); break;
            case "ball": ballBody(); break;
            case "theme": themeBody(); break;
            case "carhome": carhomeBody(); break;
            case "screen": screenBody(); break;
            case "island": islandBody(); break;
            case "weather": weatherBody(); break;
            case "lyrics": lyricsBody(); break;
            case "window": windowBody(); break;
            case "touch": touchBody(); break;
            case "tasks": tasksBody(); break;
            case "bootanim": bootanimBody(); break;
            case "system": systemBody(); break;
            case "license": licenseBody(); break;
            case "neg": negBody(); break;
            case "market": marketBody(); break;
            case "about": aboutBody(); break;
            default: layoutBody(); break;
        }
    }

    /* ==================== 各分区 ==================== */

    private void layoutBody() {
        note("布局在「布局与组件」页配置。");
        actionRow("打开布局与组件", "桌面分区模式 · 组件条 · 显示应用名称",
                v -> startActivity(new Intent(this, LayoutModeActivity.class)));
    }

    private void dockBody() {
        sectionLabel("位置");
        choiceRow("Dock 位置", model.dockPos.label, () -> {
            String[] names = {"底部", "左侧", "右侧", "不显示"};
            choiceDialog("Dock 位置", names, model.dockPos.ordinal(), i -> {
                model.dockPos = LauncherModel.DockPos.values()[i];
                model.save(); render();
            });
        });

        sectionLabel("大小与透明度");
        sliderRow("放几个", 1, LauncherModel.DOCK_MAX, model.dockCount, " 个",
                v -> { model.dockCount = v; });
        sliderRow("宽度（底部时=高度）", 40, 140, model.dockWidth, " dp", v -> { model.dockWidth = v; });
        sliderRow("图标大小", 28, 72, model.dockIconSize, " dp", v -> { model.dockIconSize = v; });
        sliderRow("间距", 0, 24, model.dockGap, " dp", v -> { model.dockGap = v; });
        sliderRow("透明度", 0, 100, model.dockAlpha, " %", v -> { model.dockAlpha = v; });
        note("往右拉，Dock 越透明，背后的壁纸露得越多。");
        note("替换某个槽的应用：回桌面长按 Dock 上那个图标 →「替换应用…」，"
                + "这里点槽位是移除，长按桌面图标也能「从 Dock 拿下来」。");

        sectionLabel("行为");
        toggleRow("自动收起", model.dockAutoHide, () -> { model.dockAutoHide = !model.dockAutoHide; });
        toggleRow("固定（侧栏满了也不收起）", model.dockFixed, () -> { model.dockFixed = !model.dockFixed; });
        toggleRow("Dock 上的时间", model.dockShowClock, () -> { model.dockShowClock = !model.dockShowClock; });
        note("数量改小时，多出的应用会保留，改回来还在。");

        sectionLabel("驻车页上的这一条");
        toggleRow("默认收起底栏", model.wallDockHideByDefault,
                () -> model.wallDockHideByDefault = !model.wallDockHideByDefault);
        choiceRow("呼出后停留", hideMsLabel(), () -> {
            String[] names = {"3 秒", "5 秒", "8 秒", "15 秒", "一直不收"};
            int[] vals = {3000, 5000, 8000, 15000, 0};
            int def = 1;
            for (int i = 0; i < vals.length; i++) if (model.wallDockHideMs == vals[i]) def = i;
            choiceDialog("呼出后停留", names, def, i -> {
                model.wallDockHideMs = vals[i];
                model.save(); render();
            });
        });
        note("只管桌面那一页。底栏平时滑出屏外，点一下屏幕就露出来，"
                + "过一会儿自己收回去。横向翻页、双指熄屏、捏合缩放都不算「点一下」"
                + "（双指手势只在空白处生效，压在预览窗/组件上不算）。"
                + "这是整条栏浮着藏起来，画布尺寸一点没动 —— 不会让画中画里的应用重排。");

        sectionLabel("Dock 应用（点击移除）");
        if (model.dock.isEmpty()) {
            note("Dock 为空 — 长按应用图标可固定");
        } else {
            for (int i = 0; i < model.dock.size(); i++) {
                final String key = model.dock.get(i);
                LauncherModel.App a = model.find(key);
                if (a == null) a = model.findByPkg(key);   // 兼容历史裸包名 key
                String label = a != null ? a.label : key;
                actionRow("槽位 " + (i + 1) + "：" + label, "点击移除", v -> {
                    model.toggleDock(key);
                    render();
                });
            }
        }

        sectionLabel("每个应用默认开在哪个窗口");
        note("设成 1 号 / 2 号后，点 Dock 图标直接进对应小窗；没设的应用点图标全屏打开。");
        List<String> dockKeys = new ArrayList<>(model.dock);
        if (dockKeys.isEmpty()) dockKeys.addAll(defaultDockKeys(model));
        for (int i = 0; i < dockKeys.size(); i++) {
            LauncherModel.App a = model.find(dockKeys.get(i));
            if (a == null) a = model.findByPkg(dockKeys.get(i));   // 兼容历史裸包名 key
            if (a == null) continue;
            final LauncherModel.App fa = a;
            int w = model.windowOf(a.pkg);
            choiceRow(fa.label, w == 0 ? "全屏" : (w == 1 ? "1 号窗口" : "2 号窗口"), () -> {
                String[] names = {"全屏", "1 号窗口", "2 号窗口"};
                choiceDialog(fa.label, names, w, k -> {
                    model.setDockWindow(fa.pkg, k);
                    render();
                });
            });
        }
    }

    /** Dock 为空时设置页也要能配窗口：沿用桌面那套默认候选。 */
    private List<String> defaultDockKeys(LauncherModel m) {
        String[] prefer = {"com.android.dialer", "com.android.mms", "com.android.chrome",
                "com.android.camera", "com.android.settings"};
        List<String> out = new ArrayList<>();
        for (String p : prefer) {
            for (LauncherModel.App a : m.allApps) if (a.pkg.equals(p)) { out.add(a.key()); break; }
        }
        if (out.isEmpty()) for (int i = 0; i < Math.min(5, m.allApps.size()); i++) out.add(m.allApps.get(i).key());
        return out;
    }

    /** 桌面组件六块的总开关（拖动/缩放在驻车页空白长按 → 桌面组件…，这里管显隐）。 */
    private void blocksBody() {
        sectionLabel("信息块显隐");
        toggleRow("行车块（车速/海拔航向/行程）", model.wallGpsEnabled, () -> {
            model.wallGpsEnabled = !model.wallGpsEnabled;
            model.save(); render();
        });
        toggleRow("倒数日块", model.wallCdEnabled, () -> {
            model.wallCdEnabled = !model.wallCdEnabled;
            model.save(); render();
        });
        toggleRow("系统监控块", model.wallMonEnabled, () -> {
            model.wallMonEnabled = !model.wallMonEnabled;
            model.save(); render();
        });
        // 批次 C16：本地队列块退役，这里改成唯一那块音乐组件的开关（键仍是 wallPlayer*）
        toggleRow("音乐组件（封面 / 歌名 / 歌手 / 歌词）", model.wallPlayerEnabled, () -> {
            model.wallPlayerEnabled = !model.wallPlayerEnabled;
            model.save(); render();
        });
        toggleRow("G值表块", model.wallGEnabled, () -> {
            model.wallGEnabled = !model.wallGEnabled;
            model.save(); render();
        });
        note("开着但桌面上没看到的：回桌面页空白处长按 →「桌面组件…」，按名字找回，"
                + "或长按块拖位置。倒计时块要配目标日，点块直接进配置。");

        sectionLabel("说明");
        note("行车块没定位权限时会缩成「点按开启定位」，权限给了自动展开。"
                + "监控块/CPU 采样走 root，拿不到就显示 --。音乐组件点按进画中画的播放器，"
                + "长按弹自己的菜单（大小 / 换色 / 隐藏）。本地曲库在上一页「本地音乐」里点。");
    }

    private void obdBody() {
        sectionLabel("OBD 连接");
        toggleRow("车辆数据（OBD2）", model.obdEnabled, () -> {
            model.obdEnabled = !model.obdEnabled;
            model.save();
            if (model.obdEnabled) ensureBtPerm();
            render();
        });
        String macLabel = model.obdMac.isEmpty()
                ? "未选（先到系统蓝牙配对 ELM327）" : model.obdMac;
        actionRow("适配器", macLabel, v -> pickAdapter());
        choiceRow("刷新间隔", model.obdIntervalMs + " ms", () -> {
            String[] names = {"1000 ms", "2000 ms", "3000 ms", "5000 ms"};
            int cur = -1;
            int[] vals = {1000, 2000, 3000, 5000};
            for (int i = 0; i < vals.length; i++) if (vals[i] == model.obdIntervalMs) cur = i;
            if (cur < 0) cur = 1;
            choiceDialog("刷新间隔", names, cur, i -> {
                model.obdIntervalMs = vals[i];
                model.save(); render();
            });
        });

        sectionLabel("亏电提醒");
        choiceRow("电压阈值", String.format(Locale.US, "%.1f V", model.obdVoltLow), () -> {
            String[] names = {"11.5 V", "12.0 V", "12.5 V"};
            float[] vals = {11.5f, 12.0f, 12.5f};
            int cur = 1;
            for (int i = 0; i < vals.length; i++)
                if (vals[i] == model.obdVoltLow) cur = i;
            choiceDialog("电压阈值", names, cur, i -> {
                model.obdVoltLow = vals[i];
                model.save(); render();
            });
        });

        sectionLabel("实时状态");
        ObdEngine.State s = ObdEngine.STATE;
        note(String.format(Locale.US,
                "%s\n转速 %s  水温 %s\n电压 %.1f V  油量 %s",
                s.status,
                Float.isNaN(s.rpm) ? "--" : String.format(Locale.US, "%.0f rpm", s.rpm),
                Float.isNaN(s.coolantC) ? "--" : String.format(Locale.US, "%.0f°C", s.coolantC),
                Float.isNaN(s.voltageV) ? 0f : s.voltageV,
                Float.isNaN(s.fuelPct) ? "--" : String.format(Locale.US, "%.0f%%", s.fuelPct)));

        sectionLabel("说明");
        note("需要 ELM327 蓝牙头子：先到系统蓝牙配对，再回这里选适配器。"
                + "打开开关后引擎自动连（断线每 5s 重试）。行车块会优先显示 OBD 车速，"
                + "监控块加一行电压。断电熄火后数据停更属于正常。");
    }

    private void pickAdapter() {
        if (!ensureBtPerm()) return;
        try {
            BluetoothAdapter ad = BluetoothAdapter.getDefaultAdapter();
            if (ad == null || !ad.isEnabled()) {
                toast("先打开系统蓝牙");
                return;
            }
            java.util.Set<BluetoothDevice> bonded = ad.getBondedDevices();
            if (bonded == null || bonded.isEmpty()) {
                toast("还没有已配对设备，先到系统蓝牙配对 ELM327");
                return;
            }
            java.util.List<BluetoothDevice> list = new java.util.ArrayList<>(bonded);
            String[] names = new String[list.size()];
            for (int i = 0; i < list.size(); i++) {
                String n = list.get(i).getName();
                names[i] = (n == null || n.isEmpty() ? "未命名" : n)
                        + "\n" + list.get(i).getAddress();
            }
            new AlertDialog.Builder(this)
                    .setTitle("选 OBD 适配器")
                    .setItems(names, (DialogInterface d, int which) -> {
                        d.dismiss();
                        model.obdMac = list.get(which).getAddress();
                        model.save();
                        toast("已选 " + model.obdMac);
                        render();
                    })
                    .setNegativeButton("取消", null)
                    .show();
        } catch (SecurityException e) {
            toast("缺蓝牙权限");
        } catch (Throwable t) {
            toast("读不到蓝牙列表");
        }
    }

    /** 蓝牙连接权限（Android 12+ 运行时申请）；true=已有。 */
    private boolean ensureBtPerm() {
        if (android.os.Build.VERSION.SDK_INT < 31) return true;
        if (checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT)
                == PackageManager.PERMISSION_GRANTED) return true;
        try {
            requestPermissions(new String[]{
                    android.Manifest.permission.BLUETOOTH_CONNECT}, 9001);
        } catch (Throwable t) {
            toast("这台机器不给蓝牙权限，OBD 连不上");
        }
        return false;
    }

    private void quickbarBody() {        note("放进组件条：长按组件条（或桌面空白处）→「+ 快捷栏」。"
                + "每个桌面布局各有一份快捷栏：在「布局与组件」切布局后回来改这里，改的是那一份。");
        actionRow("当前布局", model.mode.label, v ->
                startActivity(new Intent(this, LayoutModeActivity.class)));

        sectionLabel("快捷栏格子");
        for (int i = 0; i < LauncherModel.QUICKBAR_MAX; i++) {
            final int idx = i;
            String cur;
            if (i < model.quickbar.size()) {
                LauncherModel.QuickSlot q = model.quickbar.get(i);
                cur = q.key == null || q.key.isEmpty() ? "空"
                        : (q.isFunc() ? fnLabel(q.key.substring(4)) : q.label);
            } else {
                cur = "空";
            }
            choiceRow("快捷栏第 " + (i + 1) + " 格", cur, () -> slotDialog(idx));
        }

        sectionLabel("快捷开关");
        fnChoiceRow("快捷开关 1", model.quickBtn1, v -> { model.quickBtn1 = v; });
        fnChoiceRow("快捷开关 2", model.quickBtn2, v -> { model.quickBtn2 = v; });

        sectionLabel("场景一键");
        if (model.scenes.isEmpty()) {
            note("还没有场景 — 新建一个，把两块画布布成预设的应用组合，再放进快捷栏一键切换。");
        }
        for (int i = 0; i < model.scenes.size(); i++) {
            final LauncherModel.Scene s = model.scenes.get(i);
            actionRow(s.name, sceneAppLabel(s.pkgA) + " / " + sceneAppLabel(s.pkgB), v -> sceneMenu(s));
        }
        actionRow("＋ 新建场景", "定义画布 1 / 画布 2 的应用组合", v -> createScene());
    }

    /** G2 场景一键：新建 / 配置 / 重命名 / 删除。 */
    private void createScene() {
        inputDialog("场景名称", "", n -> {
            String name = n == null ? "" : n.trim();
            if (name.isEmpty()) return;
            if (model.findScene(name) != null) { toast("已有同名场景"); return; }
            LauncherModel.Scene s = new LauncherModel.Scene(name, "", "");
            model.scenes.add(s);
            model.save();
            render();
            sceneMenu(s);
        });
    }

    private void sceneMenu(final LauncherModel.Scene s) {
        String[] opts = {"画布 1：" + sceneAppLabel(s.pkgA), "画布 2：" + sceneAppLabel(s.pkgB),
                "重命名", "删除"};
        choiceDialog("场景：" + s.name, opts, -1, i -> {
            if (i == 0) {
                appPicker("画布 1", a -> { s.pkgA = a.pkg; model.save(); render(); });
            } else if (i == 1) {
                appPicker("画布 2", a -> { s.pkgB = a.pkg; model.save(); render(); });
            } else if (i == 2) {
                inputDialog("重命名场景", s.name, n -> renameScene(s, n));
            } else {
                confirmDialog("删除场景", "删除「" + s.name + "」？快捷栏里引用它的格子会一并清空。", () -> removeScene(s));
            }
        });
    }

    private void renameScene(LauncherModel.Scene s, String n) {
        String name = n == null ? "" : n.trim();
        if (name.isEmpty() || name.equals(s.name)) return;
        if (model.findScene(name) != null) { toast("已有同名场景"); return; }
        String oldKey = "@scene:" + s.name;
        String newKey = "@scene:" + name;
        for (LauncherModel.QuickSlot q : model.quickbar) if (oldKey.equals(q.key)) q.key = newKey;
        for (List<LauncherModel.QuickSlot> l : model.allQuickbars())
            for (LauncherModel.QuickSlot q : l) if (oldKey.equals(q.key)) q.key = newKey;
        s.name = name;
        model.save();
        render();
    }

    private void removeScene(LauncherModel.Scene s) {
        String key = "@scene:" + s.name;
        model.scenes.remove(s);
        for (LauncherModel.QuickSlot q : model.quickbar) if (key.equals(q.key)) q.key = "";
        for (List<LauncherModel.QuickSlot> l : model.allQuickbars())
            for (LauncherModel.QuickSlot q : l) if (key.equals(q.key)) q.key = "";
        model.save();
        render();
    }

    private void scenePickDialog(java.util.function.Consumer<String> pick) {
        if (model.scenes.isEmpty()) {
            toast("还没有场景，先「＋ 新建场景」");
            return;
        }
        String[] names = new String[model.scenes.size()];
        for (int i = 0; i < names.length; i++) names[i] = model.scenes.get(i).name;
        choiceDialog("选场景", names, -1, i -> pick.accept(names[i]));
    }

    private String sceneAppLabel(String pkg) {
        if (pkg == null || pkg.isEmpty()) return "空位";
        for (LauncherModel.App a : model.allApps) if (a.pkg != null && a.pkg.equals(pkg)) return a.label;
        return pkg;
    }

    private void slotDialog(final int idx) {
        String[] opts = {"清空", "选择应用…", "功能按钮…", "场景…"};
        choiceDialog("快捷栏第 " + (idx + 1) + " 格", opts, -1, i -> {
            if (i == 0) {
                model.clearQuickSlot(idx);
                render();
            } else if (i == 1) {
                appPicker("选应用", a -> {
                    model.setQuickSlot(idx, a.key(), a.label);
                    render();
                });
            } else if (i == 3) {
                scenePickDialog(n -> {
                    model.setQuickSlot(idx, "@scene:" + n, n);
                    render();
                });
            } else {
                choiceDialog("功能按钮", FN_LABELS, -1, j -> {
                    model.setQuickSlot(idx, "@fn:" + FN_KEYS[j], FN_LABELS[j]);
                    render();
                });
            }
        });
    }

    private void fnChoiceRow(String label, String cur, Consumer<String> set) {
        String shown = cur == null || cur.isEmpty() ? "无" : fnLabel(cur.startsWith("@fn:") ? cur.substring(4) : cur);
        choiceRow(label, shown, () -> {
            String[] opts = new String[FN_LABELS.length + 1];
            opts[0] = "无";
            System.arraycopy(FN_LABELS, 0, opts, 1, FN_LABELS.length);
            int curIdx = -1;
            if (cur != null && cur.startsWith("@fn:")) {
                for (int i = 0; i < FN_KEYS.length; i++) if (FN_KEYS[i].equals(cur.substring(4))) curIdx = i + 1;
            }
            final int def = curIdx;
            choiceDialog(label, opts, def, i -> {
                set.accept(i == 0 ? "" : "@fn:" + FN_KEYS[i - 1]);
                model.save(); render();
            });
        });
    }

    private static String fnLabel(String key) {
        for (int i = 0; i < FN_KEYS.length; i++) if (FN_KEYS[i].equals(key)) return FN_LABELS[i];
        return key;
    }

    private void gardenBody() {
        // 审计 NB20：删掉原「长按小白点进极简屏」开关 —— 纯摆设（model.gardenEnabled
        // 无任何功能消费它，点了毫无作用，就是用户说的「只有显示没接入」）。
        // 极简屏入口 = 下方「进一次极简屏看看」。小白点按需求只保留单击回桌面。
        sliderRow("壁纸压暗", 0, 100, model.gardenDim, " %", v -> { model.gardenDim = v; });
        choiceRow("摆法", model.gardenStyle.label, () -> {
            LauncherModel.GardenStyle[] vals = LauncherModel.GardenStyle.values();
            String[] names = new String[vals.length];
            for (int i = 0; i < vals.length; i++) names[i] = vals[i].label;
            choiceDialog("摆法", names, model.gardenStyle.ordinal(), i -> {
                model.gardenStyle = vals[i];
                model.save(); render();
            });
        });
        actionRow("进一次极简屏看看", "看看现在的样子", v ->
                startActivity(new Intent(this, GardenActivity.class)));
        note("点上面「进一次极简屏看看」进去；点小白点或按返回键随时回桌面。"
                + "极简屏的压暗跟外观里的背景遮罩是两份，互不影响。");
    }

    private void ballBody() {
        toggleRow("显示小白点", model.ballEnabled, () -> {
            model.ballEnabled = !model.ballEnabled;
            model.save();
            if (model.ballEnabled && !Caps.canOverlay(this)) {
                toast("还没给悬浮窗权限，先点下面那一行");
            } else {
                BallService.setEnabled(this, model.ballEnabled);
            }
            render();
        });
        actionRow("悬浮窗权限", Caps.canOverlay(this) ? "已授权" : "未授权（点这里去开）", v -> {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } catch (Throwable ignore) {}
        });
        sliderRow("大小", 32, 96, model.ballSize, " dp", v -> { model.ballSize = v; });
        sliderRow("透明度", 20, 100, model.ballAlpha, " %", v -> { model.ballAlpha = v; });
        actionRow("回到默认位置", model.ballX < 0 ? "已在左下角" : "重新贴边", v -> {
            model.ballX = -1; model.ballY = -1;
            model.save();
            BallService.setEnabled(this, false);
            if (model.ballEnabled) BallService.setEnabled(this, true);
            render();
        });
        note("点一下回桌面（任何界面都一样），拖动挪位置，松手自动贴边。");
        note("极简屏里的小白点跟悬浮球是同一个球，位置大小共用。");
    }

    private void themeBody() {
        sectionLabel("主题色");
        for (int i = 0; i < Theme.IDS.length; i++) {
            final int idx = i;
            themeRow(Theme.NAMES[i], Theme.ACCENTS[i], Theme.IDS[i].equals(model.themeId), () -> {
                model.themeId = Theme.IDS[idx];
                model.customAccent = "";
                model.save(); render();
            });
        }
        actionRow("自定义主题色", model.customAccent.isEmpty() ? "十六进制，如 #8CC26A" : model.customAccent, v ->
                inputDialog("自定义主题色", model.customAccent.isEmpty() ? "#" : model.customAccent, hex -> {
                    String s = hex.trim().toUpperCase(Locale.ROOT);
                    if (s.length() == 7 && s.startsWith("#")) {
                        try {
                            Long.parseLong(s.substring(1), 16);
                            model.customAccent = s;
                            model.themeId = "custom";
                            model.save(); render();
                            return;
                        } catch (Throwable ignore) {}
                    }
                    toast("格式不对，要 #RRGGBB");
                }));

        sectionLabel("主题包（N2）");
        sliderRow("圆角系数", 50, 150, model.themeRadius, " %", v -> { model.themeRadius = v; });
        sliderRow("卡片玻璃", 0, 80, model.themeGlass, " %", v -> { model.themeGlass = v; });
        toggleRow("全局描边", model.themeOutline, () -> {
            model.themeOutline = !model.themeOutline;
            model.save(); render();
        });
        note("圆角系数整体放大缩小所有卡片圆角；玻璃让卡片半透明压出壁纸（车机白墙很配）；"
                + "描边给卡片加一圈淡边。回桌面立即生效，跟主题一起记。");

        sectionLabel("日夜与文字");
        choiceRow("日夜模式", model.dayNight.label, () -> {
            LauncherModel.DayNight[] vals = LauncherModel.DayNight.values();
            String[] names = new String[vals.length];
            for (int i = 0; i < vals.length; i++) names[i] = vals[i].label;
            choiceDialog("日夜模式", names, model.dayNight.ordinal(), i -> {
                model.dayNight = vals[i];
                model.save(); render();
            });
        });
        note("跟随系统 = 按本机时间切：06:00~19:00 浅色，其余深色。");
        sliderRow("全局字号", 50, 150, model.fontScale, " %", v -> { model.fontScale = v; });
        sliderRow("背景遮罩", 0, 100, model.wallDim, " %", v -> { model.wallDim = v; });
        note("壁纸太亮就拉遮罩，文字颜色会跟着壁纸明暗自动翻色。");

        sectionLabel("壁纸");
        actionRow("白天壁纸", model.wallDay.isEmpty() ? "未设置" : model.wallDay, v -> pickWall(true));
        actionRow("夜间壁纸", model.wallNight.isEmpty() ? "未设置" : model.wallNight, v -> pickWall(false));
        actionRow("清空壁纸", "回到纯色底", v -> {
            model.wallDay = ""; model.wallNight = "";
            model.wallVideo = "";
            for (LauncherModel.Wall w : new ArrayList<>(model.wallLib)) model.removeWall(w);
            model.save(); render();
        });
        actionRow("动态壁纸（视频）",
                model.wallVideo.isEmpty() ? "未设置" : "已设置 · 循环静音播放",
                v -> pickWallVideo());
        actionRow("清除动态壁纸", "换回静态图", v -> {
            model.wallVideo = "";
            model.save(); render();
        });

        sectionLabel("天气联动（K1）");
        toggleRow("随天气换动态壁纸", model.wallWeatherLink, () -> {
            model.wallWeatherLink = !model.wallWeatherLink;
            model.save(); render();
        });
        actionRow("壁纸包目录", model.wallWeatherDir.isEmpty() ? "未选择" : "已选择",
                v -> pickWxWallDir());
        note("包根目录下建子目录放视频：sunny 晴 / cloudy 多云阴 / fog 雾 / "
                + "rain 雨 / snow 雪 / night 夜间。夜间主题优先 night，"
                + "没匹配到回落上面手动设置的动态壁纸；天气 20 分钟自动对齐。");

        sectionLabel("壁纸库（" + model.wallLib.size() + " / " + LauncherModel.WALL_LIB_MAX + "）");
        if (model.wallLib.isEmpty()) {
            note("还没有壁纸。点「白天壁纸」从相册选一张。");
        } else {
            for (LauncherModel.Wall w : new ArrayList<>(model.wallLib)) {
                wallRow(w);
            }
        }
        note("动态壁纸挑一段视频循环静音播放（批次 CI 已支持）；"
                + "毛玻璃（RenderEffect）等有实测收益再加。");
    }

    /* ==================== 驻车首页（批次 C） ==================== */

    private static final int REQ_VEHIMG = 0x5A15;
    private static final int REQ_PHOTO = 0x5A16;   // 批次 D3：相册卡导入

    /**
     * 组件文字颜色预设（批次 C15）：0 = 跟随主题，其余直接是 ARGB 存档值。
     * 只给预设不放开取色器：这一页是隔着方向盘看的，需要的是「黑 / 白 / 两支强调色」
     * 这几个可靠选项，不是 1600 万色 —— 后者在车机上只会调出一堆看不清的组合。
     * 名字与值一一对应，加一个就要同时加另一边（下标就是存档映射）。
     */
    private static final String[] CAR_TEXT_NAMES =
            {"跟随主题", "纯白", "浅灰", "纯黑", "天空蓝", "香槟金"};
    private static final int[] CAR_TEXT_VALUES =
            {0, 0xFFFFFFFF, 0xFFE5E5E7, 0xFF1C1C1E, 0xFF4FC3F7, 0xFFFFD479};

    /** 存档值 → 预设名。不在预设里（改过档 / 以后新增的色）就报色值，绝不假装是默认。 */
    private static String carTextColorLabel(int v) {
        for (int i = 0; i < CAR_TEXT_VALUES.length; i++) {
            if (CAR_TEXT_VALUES[i] == v) return CAR_TEXT_NAMES[i];
        }
        return String.format("自定义 #%08X", v);
    }

    private static int carTextColorIndex(int v) {
        for (int i = 0; i < CAR_TEXT_VALUES.length; i++) {
            if (CAR_TEXT_VALUES[i] == v) return i;
        }
        return 0;
    }

    private void carhomeBody() {
        sectionLabel("这一页");
        note("桌面现在只有这一页：原来的「壁纸桌面」已并进来，时钟 / 行车 / 倒数 / 监控 /"
                + "音乐组件与第三方小组件都在本页（空白处长按 → 编辑桌面）。"
                + "「启用本页」「开机停这页」两个开关随合并一起删掉了 —— 本页恒在，"
                + "开机落画中画主页，左滑一页就是这里。");

        sectionLabel("车辆名称");
        actionRow("车型名", model.vehName, v -> inputDialog("车型名", model.vehName, s -> {
            model.vehName = s.trim(); model.save(); render();
        }));
        actionRow("副标题", model.vehSub, v -> inputDialog("副标题", model.vehSub, s -> {
            model.vehSub = s.trim(); model.save(); render();
        }));
        note("名字随便填，长到屏幕放不下会自动截；副标题留空就不占那一行。");

        sectionLabel("时钟与问候");
        LauncherModel.CarClockFont[] fonts = LauncherModel.CarClockFont.values();
        String[] fontNames = new String[fonts.length];
        for (int i = 0; i < fonts.length; i++) fontNames[i] = fonts[i].label;
        choiceRow("时钟字体", model.clockFont.label, () ->
                choiceDialog("时钟字体", fontNames, model.clockFont.ordinal(), i -> {
                    model.clockFont = fonts[i];
                    model.save(); render();
                }));
        sliderRow("时钟大小", 40, 250, Math.round(model.clockScale * 100), "%",
                v -> model.clockScale = v / 100f);
        toggleRow("显示星期", model.carShowWeek, () -> {
            model.carShowWeek = !model.carShowWeek;
            model.save(); render();
        });
        toggleRow("显示农历", model.carShowLunar, () -> {
            model.carShowLunar = !model.carShowLunar;
            model.save(); render();
        });
        toggleRow("问候语", model.greetingOn, () -> {
            model.greetingOn = !model.greetingOn;
            model.save(); render();
        });
        actionRow("问候语内容",
                model.greetingText.trim().isEmpty() ? "留空：按时段自动问候" : model.greetingText,
                v -> inputDialog("问候语内容", model.greetingText, s -> {
                    model.greetingText = s.trim();
                    model.save(); render();
                }));
        note("「镂空数字」是只描边不填的表盘字，远看最清楚；留空的问候语会按时段换话"
                + "（早上好 / 中午好 / 下午好 / 晚上好 / 夜深了）。天气那行取不到就整行不显示，"
                + "不会摆一行「未获取」。");

        sectionLabel("文字颜色");
        choiceRow("两列文字与时钟", carTextColorLabel(model.carTextColor), () ->
                choiceDialog("文字颜色", CAR_TEXT_NAMES, carTextColorIndex(model.carTextColor), i -> {
                    model.carTextColor = CAR_TEXT_VALUES[i];
                    model.save(); render();
                }));
        note("管驻车页上的全部文字：此刻列、这台车列、大时钟。选「跟随主题」时与别页一致"
                + "（换主题/日夜一起变）；选了具体颜色就固定用它，日期、农历、天气、副标题"
                + "这几行按同一支色降透明度 —— 不会出现「白字配灰字」两种色。"
                + "壁纸太亮看不清就换黑色，太暗就换纯白或浅灰。");

        sectionLabel("右侧内容区");
        LauncherModel.CarSideMode[] smodes = LauncherModel.CarSideMode.values();
        String[] snames = new String[smodes.length];
        for (int i = 0; i < smodes.length; i++) snames[i] = smodes[i].label;
        choiceRow("这一列显示什么", model.carSideMode.label, () ->
                choiceDialog("这一列显示什么", snames, model.carSideMode.ordinal(), i -> {
                    model.carSideMode = smodes[i];
                    model.save(); render();
                }));
        choiceRow("导航画面来自", slotText(model.carMapSlot), () ->
                choiceDialog("导航画面来自", new String[]{"1 号画布", "2 号画布"},
                        model.carMapSlot - 1, i -> {
                            model.carMapSlot = CarHomeCfg.slot(i + 1);
                            model.save(); render();
                        }));
        toggleRow("全息玻璃", model.carMapGlass, () -> {
            model.carMapGlass = !model.carMapGlass;
            model.save(); render();
        });
        sliderRow("地图浓度", 10, 100, model.carMapOpacity, "%",
                v -> model.carMapOpacity = v);
        sliderRow("中心清晰度", 0, 100, model.carMapClear, "%",
                v -> model.carMapClear = v);
        sliderRow("边缘雾化", 0, 100, model.carMapFog, "%",
                v -> model.carMapFog = v);
        sliderRow("边缘消散宽度", 0, 50, model.carMapFade, "%",
                v -> model.carMapFade = v);
        sliderRow("雾化半径", 0, 40, model.carMapBlur, "dp",
                v -> model.carMapBlur = v);
        toggleRow("预览压暗（关掉玻璃才生效）", model.carMapWeak, () -> {
            model.carMapWeak = !model.carMapWeak;
            model.save(); render();
        });
        note("导航画面不是另开一个应用，是**借**那块画布已经开好的虚拟屏输出：屏、任务、"
                + "导航进程一个都不动，右滑看驻车页、滑回主页看大的，两边同时有画面。"
                + "所以这块画布得先在画中画主页点起来过 —— **没画面时这一列直接不出现**"
                + "（批次 C15 起不再留一块占住壁纸的空卡片）；想永远看到一张固定卡片就选「氛围卡片」。"
                + "「2 号画布」若在主页设成「点一下才进入」，没进过之前也借不到，同样不出现。");
        note("画面按导航那块屏的原比例完整摆进画布，宽和高一起缩 —— 不裁切，也不靠裁切装融合。"
                + "「全息玻璃」开着时卡片底板摘掉，画面上盖一层取自身身后壁纸色的雾："
                + "中心清晰度=正中留多透，边缘消散宽度=这圈「实 → 散」占多宽（0 = 只有一层均匀雾、"
                + "边上不渐隐），边缘雾化=雾往里堆多快（最外沿一定是全实，边彻底散掉），"
                + "雾化半径=雾取自多远的范围，地图浓度=画面本体自己的透明度。"
                + "这几条怎么调都不合意，就关掉「全息玻璃」回到卡片底板那套观感（这时「预览压暗」才轮得上）。");
        note("预览窗不吃导航里的点击：点它等于回主页看那块大画布，导航里那些小按钮要在主页上按。"
                + "长按它拖动、双指捏合，改的都是这块窗自己在页上的位置和大小，不会传进导航。");

        sectionLabel("车辆图");
        LauncherModel.VehImageMode[] modes = LauncherModel.VehImageMode.values();
        String[] modeNames = new String[modes.length];
        for (int i = 0; i < modes.length; i++) modeNames[i] = modes[i].label;
        choiceRow("图片来源", model.vehImageMode.label, () ->
                choiceDialog("图片来源", modeNames, model.vehImageMode.ordinal(), i -> {
                    model.vehImageMode = modes[i];
                    model.save(); render();
                }));
        final List<String> ids = VehicleArt.ids(this);
        if (ids.isEmpty()) {
            actionRow("内置车型", "这台机器没有打包车型素材", null);
        } else {
            choiceRow("内置车型", VehicleArt.label(model.vehPreset), () ->
                    choiceDialog("内置车型", ids.toArray(new String[0]), ids.indexOf(model.vehPreset),
                            i -> {
                                model.vehPreset = ids.get(i);
                                model.save(); render();
                            }));
        }
        actionRow("从相册选一张车辆图",
                model.vehCustomPath.isEmpty() ? "未上传（要车的侧面图）" : "已上传，重新选会覆盖",
                v -> pickVehImg());
        actionRow("清除上传图", "回到内置车型或自绘剪影", v -> {
            VehicleArt.customFile(this).delete();
            VehicleArt.forget();
            model.vehCustomPath = "";
            model.vehImageMode = LauncherModel.VehImageMode.DEFAULT;
            model.save(); render();
        });
        note("实际显示：" + srcText(CarHomeCfg.resolve(
                model.vehImageMode == LauncherModel.VehImageMode.CUSTOM,
                model.vehCustomPath, model.vehPreset, VehicleArt.presets(this)))
                + "。上传的图读不到就退回内置车型，内置车型也没有就退回自绘剪影 —— "
                + "这一页永远不会开天窗。");

        sectionLabel("位置与大小");
        sliderRow("左右位置", 5, 95, Math.round(model.vehX * 100), "%",
                v -> model.vehX = v / 100f);
        sliderRow("地面高低", 20, 95, Math.round(model.vehY * 100), "%",
                v -> model.vehY = v / 100f);
        sliderRow("车辆大小", 40, 250, Math.round(model.vehScale * 100), "%",
                v -> model.vehScale = v / 100f);
        note("「地面高低」按车底边算：车始终停在你放的那条线上，放大只往上长，不会往地下沉。");

        sectionLabel("摆位与组件");
        toggleRow("此刻列（时钟 / 日期 / 问候 / 天气）", model.carTopOn, () -> {
            model.carTopOn = !model.carTopOn;
            model.save(); render();
        });
        toggleRow("这台车列（车型名 / 副标题）", model.carNameOn, () -> {
            model.carNameOn = !model.carNameOn;
            model.save(); render();
        });
        toggleRow("车辆层（车图）", model.carVehOn, () -> {
            model.carVehOn = !model.carVehOn;
            model.save(); render();
        });
        actionRow("复位整页摆位", "只收回位置与大小，车名 / 字号 / 玻璃参数一条不动", v -> {
            model.resetCarPlace();
            render();
        });
        note("这四块在驻车页上都能按住拖到任意位置：长按某个块就开始拖（往左拖也不会翻页）；"
                + "双指捏合缩放地图预览窗和车身；点一下文字列、或长按车身不动，出这一块的菜单；"
                + "空白处长按进「组件管理」增删。这三行开关和页上菜单改的是同一份存档，哪边按都一样。");
        note("拖乱了用「复位整页摆位」收回原位 —— 它只动位置与大小，车名、字号、玻璃参数一条不碰。"
                + "「位置与大小」那三条滑杆调的就是车辆层的位置与大小，和页上按住车拖是同一组数；"
                + "预览窗和两列文字没有滑杆，只能在页上拖。");

        sectionLabel("车底投影");
        toggleRow("投影", model.vehShadowOn, () -> {
            model.vehShadowOn = !model.vehShadowOn;
            model.save(); render();
        });
        sliderRow("投影浓度", 0, 100, model.vehShadowAlpha, "%",
                v -> model.vehShadowAlpha = v);
        sliderRow("投影宽度", 4, 64, model.vehShadowRadius, "dp",
                v -> model.vehShadowRadius = v);

        sectionLabel("边缘融合（只对图片有效）");
        toggleRow("边缘羽化", model.vehFeatherOn, () -> {
            model.vehFeatherOn = !model.vehFeatherOn;
            VehicleArt.forget(); model.save(); render();
        });
        sliderRow("羽化宽度", 0, 40, model.vehFeatherDp, "dp",
                v -> { model.vehFeatherDp = v; VehicleArt.forget(); });
        toggleRow("自动裁掉透明边", model.vehTrimAlpha, () -> {
            model.vehTrimAlpha = !model.vehTrimAlpha;
            VehicleArt.forget(); model.save(); render();
        });
        toggleRow("白底转透明", model.vehKeyWhite, () -> {
            model.vehKeyWhite = !model.vehKeyWhite;
            VehicleArt.forget(); model.save(); render();
        });
        sliderRow("白底阈值", 1, 80, model.vehKeyTh, "",
                v -> { model.vehKeyTh = v; VehicleArt.forget(); });
        note("羽化是把图的四边渐隐掉，白底转透明适合纯色底的官方图。"
                + "上传的图导入时就缩到长边 1600，这几项都是逐像素算的，正常图一次也就几十毫秒；"
                + "真遇到超过 400 万像素的图会整段跳过加工（只用原图显示），不为这个卡桌面。"
                + "调完回桌面看一眼，不满意再回来调。");
    }

    private static String srcText(CarHomeCfg.VehSrc src) {
        switch (src) {
            case CUSTOM: return "上传的图";
            case PRESET: return "内置车型";
            default: return "自绘剪影";
        }
    }

    /** 壁纸页底栏停留时长的当前文案；脏值（存档里被别的版本写坏）显示成默认 5 秒。 */
    private String hideMsLabel() {
        int v = CarHomeCfg.hideMs(model.wallDockHideMs);
        if (v == 0) return "一直不收";
        if (v % 1000 == 0) return v / 1000 + " 秒";
        return (v / 1000f) + " 秒";
    }

    /** 画布槽位显示成「N 号画布 · 应用名」，没挂载就说没挂载 —— 驻车页两项选择都用它。 */
    private String slotText(int slot) {
        String base = (slot == 2 ? "2 号画布" : "1 号画布");
        try {
            String pkg = PipBoard.loadPkg(this, slot);
            if (pkg == null || pkg.isEmpty()) return base + " · 没挂载应用";
            CharSequence l = getPackageManager().getApplicationLabel(
                    getPackageManager().getApplicationInfo(pkg, 0));
            return base + " · " + l;
        } catch (Throwable t) {
            return base + " · 应用已卸载";
        }
    }

    private void pickVehImg() {
        try {
            startActivityForResult(Wallpaper.chooser(), REQ_VEHIMG);
        } catch (Throwable t) {
            toast("这台设备没有相册选择器");
        }
    }

    private static final int REQ_WALL = 0x5A11;
    private static final int REQ_WALLVIDEO = 0x5A12;
    private static final int REQ_WXWALLDIR = 0x5A13;
    private static final int REQ_CFGIMP = 0x5A14;

    /** K1 壁纸包根目录：SAF 目录树，免存储权限，授予持久化即可长期读。 */
    private void pickWxWallDir() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
            startActivityForResult(i, REQ_WXWALLDIR);
        } catch (Throwable t) {
            toast("这台设备没有文件选择器");
        }
    }

    private void pickWallVideo() {
        try {
            startActivityForResult(Wallpaper.chooserVideo(), REQ_WALLVIDEO);
        } catch (Throwable t) {
            toast("这台设备没有文件选择器");
        }
    }

    private void pickWall(final boolean day) {
        try {
            startActivityForResult(Wallpaper.chooser(), REQ_WALL);
            wallPickIsDay = day;
        } catch (Throwable t) {
            toast("这台设备没有相册选择器");
        }
    }

    private boolean wallPickIsDay = true;

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_PHOTO) {
            if (res != RESULT_OK || data == null || data.getData() == null) return;
            // 与壁纸/车图同款：全量流拷贝丢后台，主线程只收结果（审计 M1）
            final Uri pu = data.getData();
            toast("正在导入图片…");
            new Thread(() -> {
                final boolean ok = PhotoCard.importTo(this, pu);
                runOnUiThread(() -> {
                    if (dead()) return;
                    toast(ok ? "已导入相册卡片" : "这张图读不出来");
                    render();
                });
            }, "photo-import").start();
            return;
        }
        if (req == REQ_CFGIMP) {
            if (res != RESULT_OK || data == null || data.getData() == null) return;
            final android.net.Uri cfg = data.getData();
            // 批次 C10：导入不再是主线程一趟 —— 档里现在可能带一张 base64 车图，
            // 读流 + 校验 + 落盘最坏是几 MB 的 IO，主页就在这一下里卡住（审计 M1）
            toast("正在导入配置…");
            new Thread(() -> {
                final String err = ConfigPort.importFrom(this, cfg);
                runOnUiThread(() -> {
                    if (dead()) return;
                    if (err == null) toast("已导入，点「重启桌面」生效");
                    else msgDialog("导入被拒绝", err + "\n\n现有配置没有动。");
                    render();
                });
            }, "cfg-import").start();
            return;
        }
        if (req == REQ_WXWALLDIR) {
            if (res != RESULT_OK || data == null || data.getData() == null) return;
            Uri tree = data.getData();
            try {
                // 持久化读授权：重启后仍能读壁纸包
                getContentResolver().takePersistableUriPermission(tree,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Throwable t) {
                toast("目录授权未持久化，重启后可能要重选");
            }
            model.wallWeatherDir = tree.toString();
            model.save();
            render();
            return;
        }
        if (req == REQ_WALLVIDEO) {
            if (data == null || data.getData() == null) return;
            final Uri u = data.getData();
            toast("正在导入动态壁纸…");
            // 视频动辄几十 MB，拷贝丢后台，主线程只收结果（批次 CI 复盘修正）
            new Thread(() -> {
                final String p = Wallpaper.importVideo(model, u);
                runOnUiThread(() -> {
                    if (dead()) return;
                    if (p == null) { toast("这段视频读不出来，换一段试试"); render(); return; }
                    model.wallVideo = p;
                    model.save();
                    render();
                });
            }, "wall-video-import").start();
            return;
        }
        if (req == REQ_VEHIMG) {
            if (data == null || data.getData() == null) return;
            final Uri u = data.getData();
            toast("正在导入车辆图…");
            // 与壁纸、视频同款：全量读写丢后台，主线程只收结果（审计 M1）
            new Thread(() -> {
                final String err = VehicleArt.importImage(this, u);
                runOnUiThread(() -> {
                    if (dead()) return;
                    if (err != null) { toast(err); render(); return; }
                    model.vehCustomPath = VehicleArt.customFile(this).getAbsolutePath();
                    model.vehImageMode = LauncherModel.VehImageMode.CUSTOM;
                    model.save();
                    render();
                });
            }, "veh-img-import").start();
            return;
        }
        if (req != REQ_WALL || data == null || data.getData() == null) return;
        // 审计 M1：图片导入是全量流拷贝（大照片几十 MB），与视频同款后台化
        final android.net.Uri u = data.getData();
        new Thread(() -> {
            final LauncherModel.Wall w = Wallpaper.onPicked(model, "", u);
            runOnUiThread(() -> {
                if (dead()) return;
                if (w == null) { render(); return; }
                if (wallPickIsDay) model.useWall(w, false);
                else model.useWall(w, true);
                render();
            });
        }, "wall-img-import").start();
    }

    private void wallRow(final LauncherModel.Wall w) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(11), dp(14), dp(11));
        row.setBackground(Skin.round(Skin.c(R.color.card), 12f));

        TextView tv = new TextView(this);
        tv.setText(w.name + (w.used ? "  · 正在用" : ""));
        tv.setTextColor(Skin.c(R.color.text));
        tv.setTextSize(13);
        row.addView(tv, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView day = miniBtn("白天", v -> { model.useWall(w, false); render(); });
        row.addView(day);
        TextView night = miniBtn("夜间", v -> { model.useWall(w, true); render(); });
        row.addView(night);
        TextView del = miniBtn("删除", v -> {
            model.removeWall(w);
            render();
        });
        row.addView(del);

        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.bottomMargin = dp(6);
        row.setLayoutParams(p);
        col.addView(row);
    }

    private TextView miniBtn(String label, View.OnClickListener l) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(Skin.c(R.color.leaf));
        tv.setTextSize(12);
        tv.setPadding(dp(8), dp(4), dp(8), dp(4));
        tv.setOnClickListener(l);
        return tv;
    }

    private void themeRow(String name, int accent, boolean on, Runnable pick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(11), dp(14), dp(11));
        row.setBackground(Skin.round(on ? Skin.c(R.color.card) : Skin.c(R.color.panel), 12f));

        View sw = new View(this);
        sw.setBackground(Skin.round(accent, 6f));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(dp(20), dp(20));
        row.addView(sw, sp);

        TextView tv = new TextView(this);
        tv.setText((on ? "  ● " : "  ○ ") + name);
        tv.setTextColor(on ? Skin.c(R.color.leaf) : Skin.c(R.color.text));
        tv.setTextSize(14);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, -2, 1f);
        tp.leftMargin = dp(6);
        row.addView(tv, tp);

        row.setOnClickListener(v -> pick.run());
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.bottomMargin = dp(6);
        row.setLayoutParams(p);
        col.addView(row);
    }

    private void screenBody() {
        sectionLabel("横屏");
        sliderRow("屏幕外边距（左右）", 0, 48, model.marginH, " dp", v -> { model.marginH = v; });
        sliderRow("屏幕外边距（上下）", 0, 48, model.marginV, " dp", v -> { model.marginV = v; });
        sliderRow("窗口之间的缝", 0, 24, model.gap, " dp", v -> { model.gap = v; });

        sectionLabel("竖屏（单独一份）");
        sliderRow("屏幕外边距（左右）", 0, 48, model.portMarginH, " dp", v -> { model.portMarginH = v; });
        sliderRow("屏幕外边距（上下）", 0, 48, model.portMarginV, " dp", v -> { model.portMarginV = v; });
        sliderRow("窗口之间的缝", 0, 24, model.portGap, " dp", v -> { model.portGap = v; });
        actionRow("竖屏复制横屏的值", "把上面横屏的三项搬过来", v -> {
            model.portMarginH = model.marginH;
            model.portMarginV = model.marginV;
            model.portGap = model.gap;
            model.save(); render();
        });

        sectionLabel("方向与显示");
        choiceRow("屏幕方向", model.orientation.label, () -> {
            LauncherModel.Orientation[] vals = LauncherModel.Orientation.values();
            String[] names = new String[vals.length];
            for (int i = 0; i < vals.length; i++) names[i] = vals[i].label;
            choiceDialog("屏幕方向", names, model.orientation.ordinal(), i -> {
                model.orientation = vals[i];
                model.save(); render();
            });
        });
        toggleRow("保持亮屏", model.keepScreenOn, () -> {
            model.keepScreenOn = !model.keepScreenOn;
            applyKeepScreenOn();
        });
        // 批次 XN8 审计：topInfoBar 的渲染面（buildTopBar/buildInfoBar）在批次 AD
        // 重构时整条删除，「顶部信息栏」开关无对象可管——降级为信息行，不再给
        // 无效开关（字段按旧档兼容保留，不再画 toggleRow）。
        note("顶部信息栏已随桌面 2.0 重构移除（时钟常驻 Dock 上，可在「外观」开 Dock 时钟）。");
        toggleRow("自动同步网络时间", model.autoNetworkTime, () -> {
            model.autoNetworkTime = !model.autoNetworkTime;
            model.save();
            SysOps.R r = SysOps.setAutoTime(model.autoNetworkTime);
            if (!r.ok) toast("需要 root 通道：" + r.out);
        });
        note("隐藏系统栏需要平台签名，公开版不可达，对应入口不显示。");

        // 批次 B3-R「应用内密度」已随 LSPosed 模块拆除一并移除：
        // 它写 persist.seagull.car.density 由 Xposed hook 覆写 DisplayMetrics
        // 消费，悬浮桌面版没有 hook 进程，保留只会是死开关。
    }

    /* ---------------- 悬浮应用槽：槽位标签 + 应用选择 ---------------- */

    private String slotLabel(String pkg) {
        if (pkg == null || pkg.trim().isEmpty()) return "未绑定（点击选择应用）";
        try {
            return getPackageManager().getApplicationLabel(
                    getPackageManager().getApplicationInfo(pkg, 0)) + "\n" + pkg;
        } catch (Throwable t) {
            return pkg + "（已卸载）";
        }
    }

    /** 应用选择对话框：已装可启动应用单选，首项 = 解绑。选中即绑定并重载槽服务。 */
    private void pickApp(final int slot) {
        new Thread(() -> {
            final java.util.List<String> pkgs = new java.util.ArrayList<>();
            final java.util.List<String> labels = new java.util.ArrayList<>();
            try {
                android.content.pm.PackageManager pm = getPackageManager();
                Intent q = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
                java.util.List<android.content.pm.ResolveInfo> list = pm.queryIntentActivities(q, 0);
                java.util.Set<String> seen = new java.util.HashSet<>();
                for (android.content.pm.ResolveInfo ri : list) {
                    String p = ri.activityInfo.packageName;
                    if (p.equals(getPackageName()) || !seen.add(p)) continue;
                    pkgs.add(p);
                    try {
                        labels.add(pm.getApplicationLabel(
                                pm.getApplicationInfo(p, 0)).toString() + "  (" + p + ")");
                    } catch (Throwable t) {
                        labels.add(p);
                    }
                }
            } catch (Throwable ignored) {
            }
            runOnUiThread(() -> {
                if (dead()) return;
                int n = labels.size();
                String[] items = new String[n + 1];
                items[0] = "（解绑 · 清空此槽位）";
                for (int i = 0; i < n; i++) items[i + 1] = labels.get(i);
                android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
                        .setTitle("槽位 " + slot + " · 选择应用")
                        .setItems(items, (d, which) -> {
                            String sel = which == 0 ? null : pkgs.get(which - 1);
                            LauncherModel m = new LauncherModel(this, false);
                            if (slot == 1) m.slotPkg1 = sel; else m.slotPkg2 = sel;
                            m.save();
                            // 悬浮版应用（自带悬浮窗）：绑定即拉起，应用自己悬浮全画面
                            if (sel != null && SlotCard.isLiveApp(sel)) {
                                AppLaunch.launch(this, sel);
                            }
                            FloatSlotsService.reload(this);
                            render();
                        })
                        .setNegativeButton("取消", null)
                        .create();
                // 选择器防遮挡：悬浮窗盖在弹层上面没法选 —— 开前收起、关后恢复
                dlg.setOnShowListener(d -> FloatSlotsService.hideForPicker(this));
                dlg.setOnDismissListener(d -> FloatSlotsService.ensure(this));
                dlg.show();
            });
        }, "seagull-pickapp").start();
    }

        private void applyKeepScreenOn() {
        model.save();
        if (model.keepScreenOn) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        render();
    }

    private void islandBody() {
        toggleRow("显示海鸥岛", model.islandEnabled, () -> { model.islandEnabled = !model.islandEnabled; });
        sliderRow("距顶部偏移（挖孔 / 圆角）", 0, 80, model.islandOffsetY, " dp", v -> { model.islandOffsetY = v; });
        sliderRow("宽度", 200, 480, model.islandWidth, " dp", v -> { model.islandWidth = v; });
        toggleRow("海鸥岛显示歌词", model.islandLyric, () -> { model.islandLyric = !model.islandLyric; });
        note("歌词长时省略；状态栏隐藏时浮在窗口上。浮层在后续版本接入。");
    }

    private void weatherBody() {
        choiceRow("城市来源", model.citySource.label, () -> {
            LauncherModel.CitySource[] vals = LauncherModel.CitySource.values();
            String[] names = new String[vals.length];
            for (int i = 0; i < vals.length; i++) names[i] = vals[i].label;
            choiceDialog("城市来源", names, model.citySource.ordinal(), i -> {
                model.citySource = vals[i];
                model.save();
                fetchWeather();
                render();
            });
        });
        actionRow("当前城市", model.weatherCity.isEmpty() ? "未设置（例：杭州）" : model.weatherCity, v ->
                inputDialog("城市名", model.weatherCity, city -> {
                    model.setCity(city);
                    fetchWeather();
                    render();
                }));
        toggleRow("每 20 分钟自动更新", model.weatherAuto, () -> { model.weatherAuto = !model.weatherAuto; });
        actionRow("点按获取天气", Weather.summary(model), v -> fetchWeather());
        if (model.citySource == LauncherModel.CitySource.AUTO_GPS) {
            actionRow("定位权限", locGranted() ? "已授权" : "未授权（点这里去开）", v -> grantLocation());
        }
        if (!model.weatherForecast.isEmpty()) {
            sectionLabel("未来 3 天");
            note(model.weatherForecast);
        }
        actionRow("更新于", Weather.updatedLabel(model.weatherUpdatedAt), null);
        if (!model.weatherError.isEmpty()) note("上次没取到：" + model.weatherError);
        note("数据源 Open-Meteo 公开接口（免 key）。天气组件在组件条里，点一下就能手动取一次。");
    }

    private void fetchWeather() {
        Weather.refresh(this, model, () -> runOnUiThread(() -> { if (!dead()) render(); }));
    }

    private boolean locGranted() {
        try {
            return checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION)
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    /** root 机直接 pm grant，普通机走系统弹窗。 */
    private void grantLocation() {
        String perm = android.Manifest.permission.ACCESS_COARSE_LOCATION;
        if (Caps.hasRoot()) {
            // 审计 H4：pm grant 是 su fork（3s 超时），挪后台
            new Thread(() -> {
                Caps.exec("pm grant " + getPackageName() + " " + perm);
                runOnUiThread(() -> { if (!dead()) render(); });
            }, "seagull-grant").start();
            return;
        }
        try {
            requestPermissions(new String[]{perm}, 9001);
        } catch (Throwable t) {
            toast("这台机器不给定位权限，按网络判断城市也一样能用");
        }
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code == 9001) render();
    }

    private void lyricsBody() {
        /* 批次 B4：浮动歌词悬浮窗 */
        sectionLabel("浮动歌词");
        toggleRow("显示浮动歌词", model.floatLyrics, () -> {
            model.floatLyrics = !model.floatLyrics;
            FloatLyricsService.setEnabled(model, model.floatLyrics);
        });
        if (model.floatLyrics) {
            note("悬浮窗可拖动；双击或向外甩出即关闭（开关会同步熄灭）。");
            sliderRow("字号", 60, 180, model.floatTextSize, "%", v -> {
                model.floatTextSize = v;
                LauncherModel.bumpCfg();
                FloatLyricsService.restyle(model);
            });
            sliderRow("透明度", 30, 100, model.floatAlpha, "%", v -> {
                model.floatAlpha = v;
                LauncherModel.bumpCfg();
                FloatLyricsService.restyle(model);
            });
            sliderRow("行数", 1, 8, model.floatLines, " 行", v -> {
                model.floatLines = v;
                LauncherModel.bumpCfg();
                FloatLyricsService.restyle(model);
            });
            sliderRow("上下边距", 0, 40, model.floatPadY, "dp", v -> {
                model.floatPadY = v;
                LauncherModel.bumpCfg();
                FloatLyricsService.restyle(model);
            });
            actionRow("回到默认位置", "下次打开悬浮窗回到屏幕下 1/4", v -> {
                model.floatX = 0; model.floatY = -1;
                model.save();
                LauncherModel.bumpCfg();
                FloatLyricsService.restyle(model);
            });
        }
        choiceRow("歌词来源", model.lyricSource.label, () -> {
            LauncherModel.LyricSource[] vals = LauncherModel.LyricSource.values();
            String[] names = new String[vals.length];
            for (int i = 0; i < vals.length; i++) names[i] = vals[i].label;
            choiceDialog("歌词来源", names, model.lyricSource.ordinal(), i -> {
                model.lyricSource = vals[i];
                LauncherModel.bumpCfg();
                model.save(); render();
            });
        });
        choiceRow("歌词行数", model.lyricLines == 0 ? "自动（横屏 5 / 竖屏 3）" : model.lyricLines + " 行", () -> {
            String[] names = {"自动（横屏 5 / 竖屏 3）", "1 行", "2 行", "3 行", "4 行", "5 行"};
            choiceDialog("歌词行数", names, model.lyricLines, i -> {
                model.lyricLines = i;
                LauncherModel.bumpCfg();
                model.save(); render();
            });
        });
        sliderRow("歌词字号", 50, 200, model.lyricSize, " %", v -> { model.lyricSize = v; });
        choiceRow("对时偏移", offsetLabel(model.lyricOffsetMs), () -> {
            String[] names = {"-2 秒", "-1.5 秒", "-1 秒", "-0.5 秒", "0", "+0.5 秒", "+1 秒", "+1.5 秒", "+2 秒"};
            int cur = 4;
            for (int i = 0; i < names.length; i++) {
                int v = -2000 + i * 500;
                if (v == model.lyricOffsetMs) { cur = i; break; }
            }
            final int def = cur;
            choiceDialog("对时偏移", names, def, i -> {
                model.lyricOffsetMs = -2000 + i * 500;
                LauncherModel.bumpCfg();
                model.save(); render();
            });
        });
        sliderRow("媒体卡片行数", 1, 6, model.mediaCardLines, " 行", v -> { model.mediaCardLines = v; });
        toggleRow("状态栏歌词", model.lyricStatusBar, () -> { model.lyricStatusBar = !model.lyricStatusBar; LauncherModel.bumpCfg(); });
        toggleRow("通知文字歌词", model.lyricNotification, () -> { model.lyricNotification = !model.lyricNotification; LauncherModel.bumpCfg(); });
        toggleRow("车载蓝牙歌词（媒体信息）", model.lyricBluetooth, () -> { model.lyricBluetooth = !model.lyricBluetooth; });
        toggleRow("落雪直连（广播歌词）", model.lxLinkEnabled, () -> {
            model.lxLinkEnabled = !model.lxLinkEnabled;
            LauncherModel.bumpCfg();
        });
        actionRow("这首歌词不对（换版本）", "在搜到的版本里轮换", v -> {
            Lyrics.nextVersion(this);
            toast("换了一版");
        });
        String ck = Lyrics.currentKey();
        toggleRow("当前这首不显示歌词", ck.isEmpty() ? false : model.lyricHidden.contains(ck), () -> {
            if (ck.isEmpty()) { toast("现在没有歌在放"); return; }
            if (model.lyricHidden.contains(ck)) model.lyricHidden.remove(ck);
            else model.lyricHidden.add(ck);
            LauncherModel.bumpCfg();
            model.save(); render();
        });
        if (ck.isEmpty()) note("10.9 这首不显示歌词、10.10 换版本都要先有歌在放。");
        actionRow("清空歌词缓存", "缓存的 lrc 文件", v -> toast("清了 " + Lyrics.clearCache(this) + " 个"));
        actionRow("通知使用权", notiListenerOn() ? "已授权" : "未授权（点这里去开）", v -> {
            try { startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)); }
            catch (Throwable ignore) {}
        });
        note("车载蓝牙歌词走媒体信息，不需通知权限。歌词组件在组件条里，极简屏里也会显示同一份。");
    }

    private String splitLabel() {
        if (model.pipWeightA == 1 && model.pipWeightB == 1) return "1:1 等分";
        if (model.pipWeightA == 3 && model.pipWeightB == 2) return "3:2 左大";
        if (model.pipWeightA == 2 && model.pipWeightB == 3) return "2:3 右大";
        return model.pipWeightA + ":" + model.pipWeightB;
    }

    private String offsetLabel(int ms) {
        if (ms == 0) return "0";
        return (ms > 0 ? "+" : "") + (ms / 1000f) + " 秒";
    }

    private boolean notiListenerOn() {
        try {
            String s = Settings.Secure.getString(getContentResolver(),
                    "enabled_notification_listeners");
            if (s == null) return false;
            // 审计 L14：按 ComponentName 精确比对，contains 会撞别的监听器类名里
            // 恰好内嵌本包名的场景
            String want = new android.content.ComponentName(this, MediaListenerService.class)
                    .flattenToString();
            for (String item : s.split(":")) {
                if (item.trim().equals(want)) return true;
            }
            return false;
        } catch (Throwable t) { return false; }
    }

    private void windowBody() {
        choiceRow("性能档位", model.perf.label, () -> {
            LauncherModel.Perf[] vals = LauncherModel.Perf.values();
            String[] names = new String[vals.length];
            for (int i = 0; i < vals.length; i++) names[i] = vals[i].label;
            choiceDialog("性能档位", names, model.perf.ordinal(), i -> {
                model.perf = vals[i];
                model.save(); render();
            });
        });
        toggleRow("兼容模式（强制应用可调整大小）", model.compatMode, () -> { model.compatMode = !model.compatMode; });
        sliderRow("后台保留几个窗口", 0, 3, model.bgKeep, " 个", v -> { model.bgKeep = v; });
        toggleRow("锁屏后释放画中画", model.releaseOnLock, () -> { model.releaseOnLock = !model.releaseOnLock; });
        toggleRow("息屏暂停", model.pauseOnScreenOff, () -> { model.pauseOnScreenOff = !model.pauseOnScreenOff; });
        choiceRow("画中画分割", splitLabel(), () -> {
            String[] names = {"1:1 等分", "3:2 左大", "2:3 右大"};
            int[] wa = {1, 3, 2}, wb = {1, 2, 3};
            int def = 0;
            for (int i = 0; i < wa.length; i++) {
                if (model.pipWeightA == wa[i] && model.pipWeightB == wb[i]) def = i;
            }
            choiceDialog("画中画分割", names, def, i -> {
                model.pipWeightA = wa[i];
                model.pipWeightB = wb[i];
                model.save(); render();
            });
        });
        sectionLabel("点一下画布要不要放大");
        toggleRow("1 号画布点一下进全屏", model.pipEnterFull1,
                () -> model.pipEnterFull1 = !model.pipEnterFull1);
        toggleRow("2 号画布点一下进全屏", model.pipEnterFull2,
                () -> model.pipEnterFull2 = !model.pipEnterFull2);
        note("关掉后那块画布就是纯预览：点它没反应（分屏态本来也不往应用里注手势，"
                + "小窗上误操作反而容易点错）。空画布点一下仍然弹选择器 —— 那是挂应用的入口，"
                + "不是进应用；2 号画布那张「点一下进入」的占位卡也照旧进全屏，它是明确按钮。"
                + "Dock 图标、全部应用页、场景一键这些入口都不受这个开关影响。");

        note("默认显示大小与每应用独立缩放需要虚拟屏（L3），普通应用被系统拒绝，公开版不提供。");

        sectionLabel("窗口搬运（需 root）");
        actionRow("收回窗口", "把虚拟屏上的窗口搬回主屏", v -> rootOnly(
                () -> bgTaskDialog("收回窗口", () -> TaskMover.reclaim(this, MirrorSlot.newestDisplay()))));
        actionRow("从边缘小标签拉回", "把主屏上的窗口拉进虚拟屏", v -> rootOnly(
                () -> bgTaskDialog("拉回窗口", () -> TaskMover.pullBack(this, MirrorSlot.newestDisplay()))));
        actionRow("搬运排障", "dumpsys 里的 displayId / taskId", v -> rootOnly(
                () -> bgTaskDialog("搬运排障", () -> TaskMover.dump(this))));

        sectionLabel("入口");
        actionRow("窗口能力自检页", "能力探测与逐项验证",
                v -> startActivity(new Intent(this, WindowTestActivity.class)));
        actionRow(getString(R.string.mirror_title), getString(R.string.mirror_sub),
                v -> startActivity(new Intent(this, MirrorActivity.class)));
    }

    private void touchBody() {
        sliderRow("防误滑阈值", 0, 50, model.touchThreshold, " px", v -> { model.touchThreshold = v; });
        choiceRow("长按判定", (model.longPressMs / 1000f) + " 秒", () -> {
            String[] names = {"0.3 秒", "0.5 秒"};
            int def = model.longPressMs == 300 ? 0 : 1;
            choiceDialog("长按判定", names, def, i -> {
                model.longPressMs = i == 0 ? 300 : 500;
                model.save(); render();
            });
        });
        // 批次 XN8 接线：这两个开关（+下面的 choiceRow）现在真实生效——
        // TouchForward.feed 按此裁决三通道（守护进程中继→root 命令→无障碍
        // dispatchGesture）。无障碍路要求 KeyMapService 无障碍服务已开。
        toggleRow("无障碍通道（公开版主通道）", model.useAccessibility, () -> { model.useAccessibility = !model.useAccessibility; model.save(); });
        toggleRow("root 注入通道", model.useRootInput, () -> { model.useRootInput = !model.useRootInput; model.save(); });
        // 批次 CD：删掉「跟手」开关 —— 命令通道跟手（一串 su 分段 swipe，每段 fork 一个
        // 进程还串行排队）被坐实为「只能点不能滑」的根因，已改为抬起后一条完整 swipe；
        // 守护进程中继天生真跟手。开关两头都管不到新行为，留着只会误导。
        // （model.touchFollow 字段保留：旧存档里还有这个键，读写不删。）
        sectionLabel("12.2 触摸方式");
        choiceRow("注入方式", model.useRootInput ? "root 中继/命令" : "无障碍通道", () -> {
            String[] names = {"root 中继/命令", "无障碍通道"};
            int def = model.useRootInput ? 0 : 1;
            choiceDialog("注入方式", names, def, i -> {
                model.useRootInput = i == 0;
                model.useAccessibility = i == 1;
                model.save(); render();
            });
        });
        actionRow("注入排障", "最近几条命令与返回", v -> msgDialog("注入排障", touchLog()));
        actionRow("能力说明", "为什么没反应", v -> msgDialog("触摸通道", TouchForward.degradeNote(this)));
        note("跟手开着时滑动会拆成多条命令（每条 ≥16ms），关掉就是抬起时一次发完。");
    }

    private void tasksBody() {
        actionRow("新建任务", model.tasks.size() + " / " + LauncherModel.TASK_MAX + " 条",
                v -> taskCreateFlow());
        sectionLabel("任务列表（点击管理）");
        if (model.tasks.isEmpty()) {
            note("还没有任务。");
        } else {
            for (int i = 0; i < model.tasks.size(); i++) {
                final LauncherModel.Task t = model.tasks.get(i);
                actionRow((t.enabled ? "● " : "○ ") + t.name, t.describe(), v -> taskManage(t));
            }
        }
        note("任务随桌面配置一起导出。桌面启动 / 系统启动在打开桌面时执行，定时任务每分钟对一次表。");
        if (Caps.hasRoot()) actionRow("开机动画 · 生成一次", "本地素材合成（待开发）", null);
    }

    private void taskCreateFlow() {
        if (model.tasks.size() >= LauncherModel.TASK_MAX) {
            toast("最多 " + LauncherModel.TASK_MAX + " 条");
            return;
        }
        inputDialog("任务名称", "", name -> {
            if (name.trim().isEmpty()) { toast("名字不能为空"); return; }
            LauncherModel.Task t = new LauncherModel.Task(name.trim());
            LauncherModel.TaskTrigger[] trs = LauncherModel.TaskTrigger.values();
            String[] trNames = new String[trs.length];
            for (int i = 0; i < trs.length; i++) trNames[i] = trs[i].label;
            choiceDialog("触发条件", trNames, t.trigger.ordinal(), ti -> {
                t.trigger = trs[ti];
                if (t.trigger == LauncherModel.TaskTrigger.TIMER) { askAtMinThen(t, null); return; }
                askActionThenAdd(t);
            });
        });
    }

    /** 13.4 定时触发要问「每天几点」，问完再走原来的动作流程。 */
    private void askAtMinThen(final LauncherModel.Task t, final Runnable next) {
        inputDialog("每天几点几分（例：730 表示 07:30）", "-1", s -> {
            try {
                int v = Integer.parseInt(s.trim());
                if (v < 0) { t.atMin = -1; }
                else {
                    // 按提示词口径解析成 HHMM：730 → 07:30
                    // （旧实现当成"第 730 分钟"= 12:10，和提示词自相矛盾）
                    int h = v / 100, mnt = v % 100;
                    t.atMin = (h <= 23 && mnt <= 59) ? h * 60 + mnt : -1;
                }
            } catch (Throwable e) {
                t.atMin = -1;
            }
            if (next == null) askActionThenAdd(t);
            else next.run();
        });
    }

    private void askActionThenAdd(final LauncherModel.Task t) {
        LauncherModel.TaskAction[] acts = LauncherModel.TaskAction.values();
        String[] acNames = new String[acts.length];
        for (int i = 0; i < acts.length; i++) acNames[i] = acts[i].label;
        choiceDialog("执行动作", acNames, t.action.ordinal(), ai -> {
            t.action = acts[ai];
            if (t.action == LauncherModel.TaskAction.OPEN_PIP
                    || t.action == LauncherModel.TaskAction.OPEN_APP) {
                appPicker("选目标应用", a -> { t.pkg = a.pkg; askDelayThenAdd(t); });
            } else {
                askDelayThenAdd(t);
            }
        });
    }

    private void askDelayThenAdd(final LauncherModel.Task t) {
        inputDialog("延迟秒数（0 = 不延迟）", "0", s -> {
            try {
                long sec = Long.parseLong(s.trim());
                if (sec < 0) sec = 0;
                if (sec > 86400L * 7) sec = 86400L * 7;   // 上限 7 天：旧实现秒数>约24.8天时
                t.delayMs = (int) (sec * 1000);           // 乘 1000 会把 int 顶成负数，任务反而立即触发
            } catch (Throwable e) { t.delayMs = 0; }
            if (model.addTask(t)) render();
        });
    }

    private void taskManage(final LauncherModel.Task t) {
        String[] opts = {t.enabled ? "停用" : "启用", "删除"};
        choiceDialog(t.name, opts, -1, i -> {
            if (i == 0) {
                t.enabled = !t.enabled;
                model.updateTask();
                render();
            } else if (i == 1) {
                model.removeTask(t);
                render();
            }
        });
    }

    /** 批次 D3：选卡片区显示哪张（与长按卡片同一个 model.pipCard）。 */
    private void pickPipCard() {
        final String[] ids = PipCards.DEFAULTS;
        String[] labels = new String[ids.length];
        int cur = 0;
        for (int i = 0; i < ids.length; i++) {
            labels[i] = PipCards.label(ids[i]);
            if (ids[i].equals(PipCards.normalize(model.pipCard))) cur = i;
        }
        new AlertDialog.Builder(this)
                .setTitle("卡片区显示哪张卡")
                .setSingleChoiceItems(labels, cur, (d, w) -> {
                    model.pipCard = ids[w];
                    model.save();
                    d.dismiss();
                    render();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmClearPhotos() {
        int n = PhotoCard.countOf(this);
        if (n == 0) { toast("相册里还没有图片"); return; }
        new AlertDialog.Builder(this)
                .setTitle("清空相册卡")
                .setMessage("删除已导入的 " + n + " 张图片？")
                .setPositiveButton("清空", (d, w) -> {
                    java.io.File[] all = PhotoCard.dir(this).listFiles();
                    if (all != null) for (java.io.File f : all) f.delete();
                    toast("相册已清空");
                    render();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void bootanimBody() {
        note("公开版保留本地素材管理：生成、格式校验、成品文件。安装进系统需要 Magisk（root），没有 root 时对应入口自动隐藏。");
        actionRow("开机动画 · 生成一次", "本地素材合成（待开发）", null);
        if (Caps.hasRoot()) {
            actionRow("开机动画安装器", "把生成的动画装进系统（需 Magisk）", null);
        }
    }

    private void systemBody() {
        toggleRow("开机自启", model.autoHome, () -> { model.autoHome = !model.autoHome; });
        toggleRow("开机恢复画布", model.autoRestore, () -> { model.autoRestore = !model.autoRestore; });

        sectionLabel("导航与增强（批次 AN）");
        toggleRow("右上卡片区", model.navEnabled, () -> { model.navEnabled = !model.navEnabled; });
        note("画中画板右侧上区（画中画2 上面）那一块：导航中显示转向 + 剩余距离 + 路名；"
                + "不导航时显示车速。下面两行选卡片 / 管相册，长按卡片也能切。");
        // 批次 XN：信源跟随画中画1 —— 「画中画1是哪个地图在导航就转发哪个的导航信息」
        toggleRow("导航信源跟随画中画1", model.navFollowPip, () -> {
            model.navFollowPip = !model.navFollowPip;
            NavSource.apply(this, model);   // 拨完立即生效（回桌面 onResume 幂等重跑）
        });
        note("开 = 画中画1 挂哪个地图就只转发哪个地图的导航信息：车机版高德走车机协议通道，"
                + "手机版高德走手机车联通道，其他应用/空槽不转发（未适配的地图本来也拿不到数据）。"
                + "关 = 维持之前四通道并存、最新更新者上屏的历史行为。");
        actionRow("卡片区显示哪张卡", PipCards.label(model.pipCard), v -> pickPipCard());
        actionRow("相册卡 · 导入图片",
                "已导入 " + PhotoCard.countOf(this) + " 张（存应用私有目录）",
                v -> {
                    try { startActivityForResult(Wallpaper.chooser(), REQ_PHOTO); }
                    catch (Throwable t) { toast("这台车机上没有选图器"); }
                });
        actionRow("相册卡 · 清空", "删掉已导入的全部图片", v -> confirmClearPhotos());
        actionRow("root 增强链路（rootbridge）", "当前：" + Caps.rootBridgeLabel()
                + " · persist.seagull.rootbridge", v -> {
            toast("正在切换…");   // 读/设 prop 都走 exec，全部放子线程
            new Thread(() -> {
                boolean ok = Caps.setRootBridge(!Caps.rootBridgeOn());
                runOnUiThread(() -> {
                    toast(ok ? "已切换 root 增强链路，下次部署画中画生效"
                            : "设置失败（需要 root）");
                    render();
                });
            }).start();
        });
        note("root 建屏 / 启动拦截 / 事件订阅的总开关。出问题在这里一键回旧链路，"
                + "等价于 setprop persist.seagull.rootbridge 0，秒级生效不用卸载。");

        sectionLabel("配置备份");
        actionRow("导出配置", "布局/Dock/主题/天气歌词/目的地等全部配置 + 上传的车辆图，打包成 JSON 分享", v -> {
            new Thread(() -> {
                try {
                    final java.io.File f = ConfigPort.exportTo(this, currentVersionName());
                    runOnUiThread(() -> {
                        if (dead()) return;
                        if (f == null) { toast("导出文件写不进去"); return; }
                        toast("已导出：" + f.getName());
                        try { ConfigPort.share(this, f); } catch (Throwable t) { toast("没有能接文件的应用"); }
                    });
                } catch (Throwable t) {
                    RootLog.w("SettingsSec", "导出失败", t);
                    runOnUiThread(() -> { if (!dead()) toast("导出失败：" + t.getMessage()); });
                }
            }, "cfg-export").start();
        });
        actionRow("导入配置", "从文件管理器选导出的 JSON，校验通过才写入（失败不动现有配置）", v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("application/json");
            try { startActivityForResult(i, REQ_CFGIMP); } catch (Throwable t) {
                i.setType("*/*");
                try { startActivityForResult(i, REQ_CFGIMP); } catch (Throwable ignore) {
                    toast("这台机器没有文件选择器");
                }
            }
        });
        note("档里带上你在驻车桌面传的那张车图（原图超过 2MB 就只导配置、不带图）。"
                + "手动投进 files/veh/ 的同名预设图不在打包范围内；"
                + "导入一份没带图的旧档不会清掉当前车图。");

        sectionLabel("15.10 系统监控");
        // 审计 H4：monitorLine 内含 /proc/stat 双读 + Thread.sleep(120) + 温度文件读，
        // 只在点按时后台采样，渲染期放占位文案
        actionRow("CPU / 温度 / 内存", "点按采集当前采样", v -> {
            bgTaskDialog("系统监控", () -> SysOps.monitorLine(this));
        });
        actionRow("设为默认桌面", "把默认桌面改成海鸥桌面", v -> {
            try {
                startActivity(new Intent(Settings.ACTION_HOME_SETTINGS));
            } catch (Throwable e) {
                try { startActivity(new Intent(Settings.ACTION_SETTINGS)); } catch (Throwable ignore) {}
            }
        });
        actionRow("重启桌面", "关掉并重新打开海鸥桌面", v ->
                confirmDialog("重启桌面？", "桌面会立刻重启。", () -> {
                    Intent i = new Intent(this, HomeActivity.class);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                    startActivity(i);
                    finishAffinity();
                }));
        actionRow("恢复出厂配置", "布局、Dock、外观、天气与歌词、自动化任务都会换成默认值。建议先导出备份。", v ->
                confirmDialog("恢复出厂配置？", "全部配置都会换成默认值。", () -> {
                    model.factoryReset();
                    toast("已恢复出厂配置");
                    render();
                }));

        sectionLabel("能力");
        actionRow("悬浮权限引导", "无 root 装机：GUI/ADB 双路开悬浮窗+无障碍+通知监听",
                v -> startActivity(new android.content.Intent(this, OverlayPermissionActivity.class)));

        /* ---------------- 悬浮应用槽（两个画中画窗口 → 两个自由绑定槽位） ---------------- */
        sectionLabel("悬浮应用槽");
        toggleRow("启用悬浮应用槽", model.floatSlotsEnabled, () -> {
            model.floatSlotsEnabled = !model.floatSlotsEnabled;
            model.save();
            FloatSlotsService.reload(this);
            render();
        });
        actionRow("槽位 1 · 应用", slotLabel(model.slotPkg1),
                v -> pickApp(1));
        actionRow("槽位 2 · 应用", slotLabel(model.slotPkg2),
                v -> pickApp(2));
        toggleRow("自动挂载（选择/开机自动悬浮）", model.slotAutoMount, () -> {
            model.slotAutoMount = !model.slotAutoMount;
            model.save();
            render();
        });
        actionRow("自悬浮应用管理", floatInjectSummary(),
                v -> showFloatInjectManager());
        note("开 = 绑定即自动拉起应用并回桌面悬浮（冷启动也自动挂两槽），"
                + "不再需要手动点一次；关 = 旧手动模式（绑定后自己开一次应用）。");
        note("槽卡悬浮在桌面之上：单击打开应用、长按拖动位置、右上 × 解绑。"
                + "绑地图/音乐类 App 自动变成导航 HUD / 媒体歌词卡。");
        if ("com.autonavi.amapauto".equals(model.slotPkg1)
                || "com.autonavi.amapautoys".equals(model.slotPkg1)
                || "com.autonavi.amapauto".equals(model.slotPkg2)
                || "com.autonavi.amapautoys".equals(model.slotPkg2)
                || (model.slotPkg1 != null && model.slotPkg1.startsWith("cn.kuwo."))
                || (model.slotPkg2 != null && model.slotPkg2.startsWith("cn.kuwo."))) {
            toggleRow("高德真画面（地图嵌进槽卡矩形）", model.slotMapDirect, () -> {
                model.slotMapDirect = !model.slotMapDirect;
                model.save();
                if (!model.slotMapDirect) AmapMapDirect.close(this);
                FloatSlotsService.reload(this);
                render();
            });
            note("把原生地图窗摆进槽位矩形（猴哥 9.5 同款协议，自动识别"
                    + "共存版/标准版高德）；触摸/缩放/路况全部原生。");
        }

        actionRow("root 通道", Caps.rootWho(), v -> {
            new Thread(() -> {
                Caps.hasRoot();
                runOnUiThread(() -> { if (!dead()) render(); });
            }).start();
        });
        actionRow("当前窗口档位", Caps.levelName(Caps.level(this)), null);
        actionRow("虚拟屏（L3）", Caps.canVirtualDisplay(this) ? "可用"
                : "不可用 —— 需 uid=1000。root 侧方案：把本应用装进 /system/priv-app", null);
        actionRow("root 桥接快照", "守护进程 watch / 拦截 / 武装 / 持有屏（K1 R11 · K3 R7）", v -> {
            new Thread(() -> {
                final String s = PrivClient.state();   // 可能 fork su，后台线程跑
                runOnUiThread(() -> msgDialog("root 桥接快照", s));
            }).start();
        });
        actionRow("画中画体检", "窗口帧 vs 虚拟屏尺寸，直接给「铺没铺满」的结论",
                v -> runPipCheck(false));
        actionRow("画中画修复", "把画布里的应用冷启动到虚拟屏（铺满的最后手段）",
                v -> runPipCheck(true));
        note("立即校时与系统自动时间需要平台签名，公开版不可达，对应入口不显示。");
    }

    /* ==================== J 批次：负一屏 ==================== */

    /** 负一屏：限行规则 + 导航目的地管理（负一屏卡片读取同一份 LauncherModel）。 */
    private void negBody() {
        sectionLabel("限行");
        toggleRow("显示限行卡", model.restrictEnabled, () -> {
            model.restrictEnabled = !model.restrictEnabled;
            model.save();
        });
        inputDialog("限行城市", model.restrictCity, s -> {
            model.restrictCity = s;
            model.save();
        });
        inputDialog("尾号轮换（十个数字，逗号按周一..周五分组）", model.restrictTails, s -> {
            if (s.isEmpty() || s.replace(",", "").length() != 10) {
                toast("需要 10 个数字，逗号分组");
                return;
            }
            model.restrictTails = s;
            model.save();
        });
        note("格式如 1,6,2,7,3,8,4,9,5,0（周一限 1/6 … 周五限 5/0），周末不限行。");

        sectionLabel("导航目的地");
        java.util.List<LauncherModel.NegDest> ds = model.dests();
        for (final LauncherModel.NegDest d : ds) {
            actionRow(d.name, "经纬度 " + d.lat + ", " + d.lng,
                    v -> destMenu(d));
        }
        if (ds.size() < 4) {
            actionRow("＋ 添加目的地", "最多 4 条，点卡片直接拉起导航",
                    v -> addDest());
        }
        note("坐标用高德 GCJ-02：在 map.amap.com 拾取器里选中地点，复制经纬度粘贴即可。");
    }

    private void destMenu(final LauncherModel.NegDest d) {
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(d.name)
                .setItems(new CharSequence[]{"改名称", "改坐标", "删除"}, (dg, which) -> {
                    if (which == 0) {
                        inputDialog("改名称", d.name, s -> {
                            d.name = s;
                            model.setDests(model.dests());
                            render();   // 列表行文本即时更新（此前只有存档没有重绘）
                        });
                    } else if (which == 1) {
                        editCoord(d);
                    } else {
                        model.removeDest(d);
                        render();
                    }
                })
                .show();
    }

    private void editCoord(final LauncherModel.NegDest d) {
        inputDialog("纬度（lat，如 39.9042）", String.valueOf(d.lat), s -> {
            try {
                final double la = Double.parseDouble(s.trim());
                if (la < -90 || la > 90) { toast("纬度范围 -90..90"); return; }
                inputDialog("经度（lng，如 116.4074）", String.valueOf(d.lng), s2 -> {
                    try {
                        final double lo = Double.parseDouble(s2.trim());
                        if (lo < -180 || lo > 180) { toast("经度范围 -180..180"); return; }
                        d.lat = la;
                        d.lng = lo;
                        model.setDests(model.dests());
                    } catch (NumberFormatException e) {
                        toast("经度格式不对");
                    }
                });
            } catch (NumberFormatException e) {
                toast("纬度格式不对");
            }
        });
    }

    private void addDest() {
        inputDialog("目的地名称", "", s -> {
            if (s.isEmpty()) { toast("名称不能为空"); return; }
            final LauncherModel.NegDest d = new LauncherModel.NegDest();
            d.name = s;
            editCoord(d);
        });
    }

    private void marketBody() {
        actionRow("本地音乐", "Music 目录 / U盘 / root 三来源扫描，播放联动桌面歌词",
                v -> startActivity(new Intent(this, MusicActivity.class)));
        actionRow(getString(R.string.root_panel_title), getString(R.string.root_panel_sub),
                v -> startActivity(new Intent(this, RootPanelActivity.class)));
        actionRow(getString(R.string.window_test_title), "能力探测与逐项验证",
                v -> startActivity(new Intent(this, WindowTestActivity.class)));
        actionRow(getString(R.string.mirror_title), getString(R.string.mirror_sub),
                v -> startActivity(new Intent(this, MirrorActivity.class)));
            actionRow("强制停止应用", "输入包名，root 通道执行", v ->
                inputDialog("包名", "", pkg -> {
                    if (pkg.trim().isEmpty()) return;
                    // 审计 H4：forceStop 是 su fork（3s 超时），挪后台
                    new Thread(() -> {
                        SysOps.R r = SysOps.forceStop(pkg.trim());
                        runOnUiThread(() -> toast(r.toString()));
                    }, "seagull-forcestop").start();
                }));
        note("亮度 / 音量 / Wi-Fi / 蓝牙 / 飞行模式开关在 root 面板里。");
    }

    private void aboutBody() {
        String ver = "1.0";
        long code = 0;
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            ver = pi.versionName;
            code = pi.versionCode;
        } catch (Throwable ignore) {}
        actionRow("版本信息", "海鸥桌面 " + ver + " (" + code + ")", null);
        actionRow("作者信息", "公开版多窗口车机桌面 · 无账号 / 无会员 / 纯本地", null);
        actionRow("体检报告", "能力探测汇总", v ->
                msgDialog("体检报告", Caps.report(this)));
        actionRow("安装包指纹", "签名证书 SHA-256", v -> showFingerprint());
        actionRow("检查更新", "对比 GitHub 上最新的 release", v -> checkUpdate());
        note("不做登录、会员、云端存档、分享码。备份/恢复只走本地文件导入导出。");
    }

    /* ------------------------- 画中画体检 / 修复（批次 AI） ------------------------- */

    /**
     * 「铺没铺满、触摸准不准」的现场证据（不用抓日志）：
     * 遍历活跃虚拟屏 → 列出屏上每个应用窗口的帧（dumpsys window displays）→
     * 对照屏尺寸给结论。repair=true 时额外把画布里的应用冷启动到该屏（最后手段：
     * 铺满巡检/布局抖动都救不回来的顽固应用）。
     */
    private void runPipCheck(final boolean repair) {
        toast(repair ? "正在修复…" : "正在体检…");
        new Thread(() -> {
            StringBuilder sb = new StringBuilder();
            int[] ds = MirrorSlot.activeDisplays();
            if (ds.length == 0) {
                sb.append("当前没有活跃的画中画虚拟屏。\n先在桌面部署画中画，再回来体检。");
            }
            for (int d : ds) {
                sb.append("虚拟屏 displayId=").append(d);
                android.hardware.display.DisplayManager adm =
                        (android.hardware.display.DisplayManager) getSystemService(DISPLAY_SERVICE);
                android.view.Display disp = adm == null ? null : adm.getDisplay(d);
                int dw = -1, dh = -1;
                if (disp != null) {
                    android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
                    disp.getRealMetrics(dm);
                    dw = dm.widthPixels;
                    dh = dm.heightPixels;
                }
                sb.append("  ").append(dw > 0 ? dw + "x" + dh : "尺寸未知").append('\n');

                String[][] wins = RootOps.displayWindows(d);
                if (wins.length == 0) sb.append("  <没解析到任何窗口帧>\n");
                String fixPkg = null;
                long fixArea = -1;
                for (String[] w : wins) {
                    try {
                        int l = Integer.parseInt(w[1]), t = Integer.parseInt(w[2]);
                        int r = Integer.parseInt(w[3]), b = Integer.parseInt(w[4]);
                        int ww = r - l, hh = b - t;
                        String pct = (dw > 0 && dh > 0)
                                ? "  " + ww * 100 / dw + "%×" + hh * 100 / dh + "%"
                                : "";
                        String verdict = (dw > 0 && ww >= dw * 92 / 100 && hh >= dh * 92 / 100)
                                ? "铺满 ✓" : "未铺满 ✗";
                        sb.append("  ").append(w[0]).append('\n')
                                .append("    frame=[").append(l).append(',').append(t)
                                .append("][").append(r).append(',').append(b)
                                .append("]  ").append(ww).append('x').append(hh)
                                .append(pct).append("  ").append(verdict).append('\n');
                        // 修复目标 = 最大的非本应用窗口（锚点/桌面自己不算）
                        if (!w[0].startsWith("com.seagull.floatdesktop/")
                                && (long) ww * hh > fixArea) {
                            fixArea = (long) ww * hh;
                            int slash = w[0].indexOf('/');
                            fixPkg = slash > 0 ? w[0].substring(0, slash) : w[0];
                        }
                    } catch (Throwable ignore) {}
                }
                if (repair && fixPkg != null) {
                    Caps.exec("am force-stop " + fixPkg);
                    try { Thread.sleep(800); } catch (InterruptedException ignore) {}
                    boolean ok = RootOps.launchOnDisplay(this, fixPkg, d);
                    sb.append("\n  修复：").append(fixPkg).append(" 冷启动到 displayId=")
                            .append(d).append(ok ? " ✓" : " ✗（看日志）").append('\n');
                }
                sb.append('\n');
            }
            if (repair) {
                sb.append("提示：修复=冷启动，音乐/导航状态会重置；铺满巡检救不回来才用它。\n");
            } else {
                sb.append("触摸错位的原理：触摸按「应用铺满虚拟屏」换算，窗口没铺满就全偏。\n");
                sb.append("未铺满 ✗ 时先回桌面重部署（等 6 秒自动巡检修复），仍不行再点「画中画修复」。\n");
            }
            final String rep = sb.toString();
            runOnUiThread(() -> msgDialog(repair ? "画中画修复" : "画中画体检", rep));
        }).start();
    }

    /* ------------------------- LSPosed 模块自检（已拆除） -------------------------
     * 原 runLspCheck/lspCheckReport 随 LSPosed 模块拆除一并移除：
     * 模块、hook、SeagullLsp 日志都不存在了，自检没有可检对象。 */

    /** 17.3 检查更新：打 GitHub releases/latest，跟本机 versionName 比。 */
    private void checkUpdate() {
        final String cur = currentVersionName();
        toast("在问 GitHub…");
        new Thread(() -> {
            String tag = "", url = "", note2 = "";
            try {
                String json = httpText("https://api.github.com/repos/canfunan/seagull-apks/releases/latest");
                org.json.JSONObject o = new org.json.JSONObject(json);
                tag = o.optString("tag_name", "");
                url = "";
                org.json.JSONArray assets = o.optJSONArray("assets");
                for (int i = 0; assets != null && i < assets.length(); i++) {
                    org.json.JSONObject a = assets.optJSONObject(i);
                    if (a != null && a.optString("name", "").endsWith(".apk")) {
                        url = a.optString("browser_download_url", "");
                        break;
                    }
                }
            } catch (Throwable t) {
                note2 = "查不到：" + (t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage());
            }
            final String fTag = tag, fUrl = url, fNote = note2;
            runOnUiThread(() -> {
                if (!fNote.isEmpty()) { msgDialog("检查更新", fNote); return; }
                if (fTag.isEmpty()) { msgDialog("检查更新", "这个仓库还没有 release"); return; }
                String latest = fTag.startsWith("v") ? fTag.substring(1) : fTag;
                if (latest.equals(cur)) { msgDialog("检查更新", "当前 " + cur + " 已是最新"); return; }
                String[] opts = fUrl.isEmpty() ? new String[]{"知道了"}
                        : new String[]{"下载安装包（" + latest + "）", "知道了"};
                choiceDialog("有新版本 " + latest, opts, -1, i -> {
                    if (i == 0 && !fUrl.isEmpty()) downloadApk(fUrl, latest);
                });
            });
        }).start();
    }

    /** tag_name 来自 GitHub release，只留版本号字符：挡 "../" 之类写出沙盒的文件名。 */
    private static String safeVer(String v) {
        if (v == null) return "update";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < v.length() && sb.length() < 32; i++) {
            char ch = v.charAt(i);
            if ((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')
                    || (ch >= '0' && ch <= '9') || ch == '.' || ch == '-' || ch == '_') sb.append(ch);
        }
        return sb.length() == 0 ? "update" : sb.toString();
    }

    /** 17.4 自更新：下到 filesDir，用系统安装器装（清单已申请 REQUEST_INSTALL_PACKAGES）。 */
    private void downloadApk(String url, String ver) {
        toast("开始下载 " + ver);
        new Thread(() -> {
            java.io.File out = null;
            String err = "";
            try {
                // 与 res/xml/file_paths.xml 的 "updates" 映射对齐：下载件放
                // files/updates/ 子目录，别把 files/ 根目录混进暴露面
                java.io.File dir = new java.io.File(getFilesDir(), "updates");
                if (!dir.isDirectory()) dir.mkdirs();
                out = new java.io.File(dir, "seagull-" + safeVer(ver) + ".apk");
                java.net.HttpURLConnection c =
                        (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
                try {
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(60000);
                    try (java.io.InputStream in = c.getInputStream();
                         java.io.FileOutputStream fo = new java.io.FileOutputStream(out)) {
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) > 0) fo.write(buf, 0, n);
                    }
                } finally {
                    try { c.disconnect(); } catch (Throwable ignore) {}
                }
            } catch (Throwable t) {
                err = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            }
            final java.io.File f = out;
            final String e = err;
            runOnUiThread(() -> {
                if (dead()) return;
                if (f == null || !f.isFile()) { msgDialog("下载失败", e); return; }
                try {
                    // 审计 L9：GitHub release 资产没有可用的摘要字段，能落地的完整性
                    // 校验是 ZIP 魔数 + 最小尺寸（签名不匹配由 PackageInstaller 安装期兜底）
                    if (!apkLooksSane(f)) {
                        msgDialog("装不上", "下载的包不完整（大小或格式不对），重试一次。\n"
                                + f.getAbsolutePath());
                        return;
                    }
                    // content:// + FileProvider：targetSdk 24 起 Uri.fromFile()
                    // 直接 FileUriExposedException（旧实现就是这样，装新版本必崩）
                    android.net.Uri u = SeagullFileProvider.uriFor(SettingsSectionActivity.this, f);
                    if (u == null) {
                        msgDialog("装不上", "拿不到 " + f.getAbsolutePath() + " 的分享地址");
                        return;
                    }
                    Intent i = new Intent(Intent.ACTION_VIEW);
                    i.setDataAndType(u, "application/vnd.android.package-archive");
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                } catch (Throwable t2) {
                    msgDialog("装不上", "这台机器不允许安装未知来源：" + t2.getMessage()
                            + "\n包在 " + f.getAbsolutePath());
                }
            });
        }).start();
    }

    /** 审计 L9：下载产物最小完整性校验（ZIP 头 PK + 体积下限）。 */
    private static boolean apkLooksSane(java.io.File f) {
        try {
            if (f.length() < 64 * 1024) return false;
            try (java.io.InputStream in = new java.io.FileInputStream(f)) {
                byte[] magic = new byte[2];
                return in.read(magic) == 2 && magic[0] == 'P' && magic[1] == 'K';
            }
        } catch (Throwable t) {
            return false;
        }
    }

    private static String httpText(String url) throws Exception {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        try {
            c.setConnectTimeout(6000);
            c.setReadTimeout(8000);
            c.setRequestProperty("Accept", "application/vnd.github+json");
            java.io.InputStream in = c.getResponseCode() >= 400 ? c.getErrorStream() : c.getInputStream();
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toString("UTF-8");
        } finally {
            try { c.disconnect(); } catch (Throwable ignore) {}
        }
    }

    private String currentVersionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return "1.0";
        }
    }

    /** root 才给的动作：没 root 就说清楚，不做盲试。 */
    private void rootOnly(Runnable r) {
        if (!Caps.hasRoot()) { toast("这台机器没有 root，这个动作做不了"); return; }
        r.run();
    }

    private String touchLog() {
        java.util.List<String> lines = TouchForward.lastLines();
        if (lines.isEmpty()) return "还没有注入记录（窗口还没部署或没点过）";
        return android.text.TextUtils.join("\n", lines);
    }

    private void showFingerprint() {
        new Thread(() -> {
            String fp;
            try {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                byte[] sig;
                PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(),
                        PackageManager.GET_SIGNING_CERTIFICATES);
                android.content.pm.SigningInfo si = pi.signingInfo;
                sig = si.hasMultipleSigners() ? si.getApkContentsSigners()[0].toByteArray()
                        : si.getSigningCertificateHistory()[0].toByteArray();
                StringBuilder sb = new StringBuilder();
                for (byte b : md.digest(sig)) sb.append(String.format("%02X", b)).append(':');
                fp = sb.substring(0, sb.length() - 1);
            } catch (Throwable t) {
                fp = "读取失败：" + t;
            }
            final String out = fp;
            runOnUiThread(() -> msgDialog("安装包指纹", out));
        }).start();
    }

    /* ==================== 通用控件 ==================== */

    private void sectionLabel(String s) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextColor(Skin.c(R.color.leaf));
        tv.setTextSize(13);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.topMargin = dp(20); p.bottomMargin = dp(6);
        tv.setLayoutParams(p);
        col.addView(tv);
    }

    private void note(String s) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextColor(Skin.c(R.color.text_dim));
        tv.setTextSize(12);
        tv.setPadding(dp(4), dp(10), dp(4), dp(4));
        col.addView(tv);
    }

    /** 自悬浮应用管理入口的摘要文案：N 个自加 + 已适配 M 个。 */
    private String floatInjectSummary() {
        try {
            java.util.Set<String> user = RootGate.getUserFloatPkgs(this);
            return user.isEmpty() ? "点击添加（手输包名 / 勾选已安装应用）"
                                  : "已自加 " + user.size() + " 个";
        } catch (Throwable t) { return "点击添加"; }
    }

    /** 内置已适配应用名单（与 RootGate.LIVE_APP_PKGS 对齐，用于高亮/置顶标注）。 */
    private static final String[] BUILTIN_FLOAT_PKGS = {
            "cn.toside.music.mobile", "com.netease.cloudmusic.iot",
            "com.tencent.qqmusiccar", "com.luna.music.car",
            "com.tianwei.qxyc", "com.mygithub0.v3036tvbox0.osd_kitkat",
            "com.duoduo.child.storyhd", "com.baidu.naviauto",
            "com.lladlam.melox.android", "com.lxnetease.music", "com.md3music.md3music",
    };

    private static boolean builtinFloatPkg(String p) {
        for (String b : BUILTIN_FLOAT_PKGS) if (p.startsWith(b)) return true;
        return false;
    }

    /** 自悬浮应用管理对话框：已适配高亮置顶 + 已安装勾选 + 手输包名 + 自加列表可移除。 */
    private void showFloatInjectManager() {
        java.util.Set<String> user = RootGate.getUserFloatPkgs(this);
        java.util.List<CharSequence> lines = new java.util.ArrayList<>();
        java.util.List<String> actions = new java.util.ArrayList<>();  // "user:pkg" / "add"
        // A) 自加名单（置顶展示，点按移除）
        java.util.List<String> userSorted = new java.util.ArrayList<>(user);
        java.util.Collections.sort(userSorted);
        for (String p : userSorted) {
            String label = "★ 自加 · " + p + "（点按移除）";
            lines.add(label); actions.add("user:" + p);
        }
        // B) 手动添加
        lines.add("＋ 手动输入包名添加"); actions.add("add");
        // C) 已安装应用（已适配的置顶+高亮）
        java.util.List<String> installed = new java.util.ArrayList<>();
        try {
            android.content.pm.PackageManager pm = getPackageManager();
            Intent q = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            for (android.content.pm.ResolveInfo ri : pm.queryIntentActivities(q, 0)) {
                String p2 = ri.activityInfo.packageName;
                if (!p2.equals(getPackageName()) && !installed.contains(p2)) installed.add(p2);
            }
        } catch (Throwable ignored) {}
        java.util.List<String> head = new java.util.ArrayList<>(), tail = new java.util.ArrayList<>();
        for (String p2 : installed) (builtinFloatPkg(p2) ? head : tail).add(p2);
        java.util.Collections.sort(head); java.util.Collections.sort(tail);
        for (String p2 : head) {
            String mark = user.contains(p2) ? " ✓ 已添加" : " ✓ 内置已适配";
            lines.add(android.text.Html.fromHtml(
                    "<b>" + appLabel(p2) + mark + "</b><br/><small>" + p2 + "</small>",
                    android.text.Html.FROM_HTML_MODE_LEGACY));
            actions.add(user.contains(p2) ? "toggle:" + p2 : "builtin");
        }
        for (String p2 : tail) {
            lines.add(appLabel(p2) + "  (" + p2 + ")");
            actions.add("toggle:" + p2);
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("自悬浮应用管理")
                .setItems(lines.toArray(new CharSequence[0]), (d, which) -> {
                    if (which >= actions.size()) return;
                    String act = actions.get(which);
                    if (act.equals("add")) { promptAddFloatPkg(); return; }
                    if (act.startsWith("user:")) {
                        String p = act.substring(5);
                        java.util.Set<String> u2 = RootGate.getUserFloatPkgs(this);
                        u2.remove(p);
                        RootGate.setUserFloatPkgs(this, u2);
                        render();
                        return;
                    }
                    if (act.startsWith("toggle:")) {
                        String p = act.substring(7);
                        java.util.Set<String> u2 = RootGate.getUserFloatPkgs(this);
                        if (u2.contains(p)) u2.remove(p); else u2.add(p);
                        RootGate.setUserFloatPkgs(this, u2);
                        render();
                        return;
                    }
                    // builtin：未添加的内置应用 → 转入手动添加预填
                    // （内置名单已生效，仅提示）
                    android.widget.Toast.makeText(this,
                            "该应用已内置适配，无需添加", android.widget.Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void promptAddFloatPkg() {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setHint("com.example.music（包名，逗号可加多个）");
        et.setSingleLine(false);
        new android.app.AlertDialog.Builder(this)
                .setTitle("手动添加自悬浮应用包名")
                .setView(et)
                .setPositiveButton("添加", (d, w) -> {
                    java.util.Set<String> u = RootGate.getUserFloatPkgs(this);
                    for (String t : et.getText().toString().split("[,，\\s]+")) {
                        t = t.trim();
                        if (t.matches("[A-Za-z0-9_.]+")) u.add(t);
                    }
                    RootGate.setUserFloatPkgs(this, u);
                    render();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private String appLabel(String pkg) {
        try {
            return getPackageManager().getApplicationLabel(
                    getPackageManager().getApplicationInfo(pkg, 0)).toString();
        } catch (Throwable t) { return pkg; }
    }

    private void toggleRow(String label, boolean on, Runnable flip) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(12), dp(14), dp(12));
        row.setBackground(Skin.round(on ? Skin.c(R.color.card) : Skin.c(R.color.panel), 12f));
        TextView tv = new TextView(this);
        tv.setText((on ? "☑ " : "☐ ") + label);
        tv.setTextColor(on ? Skin.c(R.color.leaf) : Skin.c(R.color.text));
        tv.setTextSize(14);
        row.addView(tv);
        row.setOnClickListener(v -> { flip.run(); model.save(); render(); });
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.bottomMargin = dp(6);
        row.setLayoutParams(p);
        col.addView(row);
    }

    private void choiceRow(String label, String current, Runnable open) {
        actionRow(label, current, open == null ? null : v -> open.run());
    }

    private void actionRow(String title, String sub, View.OnClickListener l) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(11), dp(14), dp(11));
        box.setBackground(Skin.round(l == null ? Skin.c(R.color.panel) : Skin.c(R.color.card), 12f));

        TextView a = new TextView(this);
        a.setText(title);
        a.setTextColor(Skin.c(R.color.text));
        a.setTextSize(14);
        box.addView(a);

        if (sub != null && !sub.isEmpty()) {
            TextView b = new TextView(this);
            b.setText(sub);
            b.setTextColor(Skin.c(R.color.text_dim));
            b.setTextSize(12);
            box.addView(b);
        }

        // 批次 XN7 审计：l==null 的行（「更新于」「当前窗口档位」这类信息展示 +
        // 「待开发」入口）视觉上已用 panel 底色区分，但setOnClickListener(null)
        // 在部分 ROM 上仍会把可点击态留在无障碍/按压反馈里——显式置不可点击。
        if (l != null) {
            box.setOnClickListener(l);
        } else {
            box.setClickable(false);
            box.setFocusable(false);
        }
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.bottomMargin = dp(6);
        box.setLayoutParams(p);
        col.addView(box);
    }

    private void sliderRow(String label, int min, int max, int val, String unit, IntConsumer apply) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(10), dp(14), dp(12));
        box.setBackground(Skin.round(Skin.c(R.color.card), 12f));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        TextView name = new TextView(this);
        name.setText(label);
        name.setTextColor(Skin.c(R.color.text));
        name.setTextSize(14);
        top.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));
        final TextView value = new TextView(this);
        value.setText((val) + unit);
        value.setTextColor(Skin.c(R.color.leaf));
        value.setTextSize(14);
        top.addView(value);
        box.addView(top);

        SeekBar sb = new SeekBar(this);
        sb.setMax(max - min);
        sb.setProgress(Math.max(0, Math.min(max, val) - min));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) {
                    int v = p + min;
                    value.setText(v + unit);
                    apply.accept(v);
                }
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) { model.save(); }
        });
        box.addView(sb, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.bottomMargin = dp(6);
        box.setLayoutParams(p);
        col.addView(box);
    }

    /* ==================== 授权（批次 E2） ==================== */

    /**
     * 授权分区。做四件事：看状态、输在线码、贴应急码、给指纹。
     *
     * 每条都要能在断网下有用：状态行走本地判定，应急码纯本地验签，
     * 只有「立即验证 / 激活」需要网络（失败也不改判，见 License.applyJson）。
     */
    private void licenseBody() {
        if (License.degraded(this)) {
            note("⚠ " + License.status(this)
                    + "；画中画与右上卡片区已停用，桌面功能不受影响。");
        } else {
            note(License.status(this));
        }
        String nudge = License.nudge(this);
        if (nudge != null) note(nudge);

        // 策略摊开：档位、到期、下次验证、宽限都要看得见。
        // 用户反馈「功能没加」的根因就在这里——策略全在行为里，界面上只有一句「有效」。
        long n = System.currentTimeMillis() / 1000L;
        String kd = License.kind(this);
        long exp = License.expiresAt(this);
        long lastOk = License.lastOkAt(this);
        actionRow("授权档位", LicenseState.label(kd), null);
        actionRow("有效期至", LicenseState.KIND_PERM.equals(kd) || exp <= 0
                ? "永久有效" : dateTime(exp) + "（" + LicenseState.human(LicenseState.remaining(exp, n)) + "）", null);
        actionRow("自动联网验证", LicenseState.KIND_NONE.equals(kd)
                ? "联网后自动开始 3 天试用"
                : "全量验证每 " + LicenseState.human(LicenseState.intervalSec(kd))
                + "一次；心跳核对每 " + LicenseState.human(LicenseState.HEARTBEAT_SEC) + "一次，"
                + "桌面活着就会自己核对（撤销/续费最长这个周期内生效）"
                + "\n上次成功：" + when(lastOk), null);
        long gl = LicenseState.graceLeft(exp, kd, n);
        if (gl > 0) actionRow("离线宽限", "还剩 " + LicenseState.human(gl)
                + "；宽限用完仍不联网才软停用（桌面不受影响）", null);
        if (verifyNote != null) note("本次自动核对：" + verifyNote);

        // 联系方式：买授权、换绑、撤销申诉都从这里找。不联网也看得到。
        actionRow("联系方式", "QQ 群 " + License.CONTACT_GROUP
                + " · 作者 QQ " + License.CONTACT_AUTHOR, v0 -> {
            try {
                android.content.ClipboardManager cm =
                        (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) cm.setText("QQ群 " + License.CONTACT_GROUP
                        + " / 作者QQ " + License.CONTACT_AUTHOR);
            } catch (Throwable ignored) { }
            msgDialog("联系方式", License.CONTACT_TEXT
                    + "\n\n买授权、申请换绑、撤销申诉都可以在这里找到作者。\n（已复制到剪贴板）");
        });

        actionRow("立即验证", "上一次联网验证：" + when(License.lastOkAt(this)), v0 -> {
            toast("验证中…");
            verifyNote = null;      // 手动验证的结果走弹窗，别和本页的自动核对混在一起
            License.verifyNow(this, (verdict, msg) -> {
                if (!dead()) render();
                msgDialog("验证结果", msg == null ? "已核对：" + License.status(this) : msg);
            });
        });
        actionRow("输入激活码", License.code(this).isEmpty()
                ? (LicenseState.KIND_NONE.equals(License.kind(this))
                    ? "还没有激活码（联网后自动开始 3 天试用）"
                    : "已由作者直接授权，无需输入激活码")
                : "当前：" + LicenseState.grouped(License.code(this)), v0 ->
                inputDialog("输入激活码（12 位，不区分大小写）", License.code(this), s -> {
                    toast("提交中…");
                    License.activate(this, s, (verdict, msg) -> {
                        if (dead()) return;
                        render();
                        if (msg != null) msgDialog("激活结果", msg + "\n\n" + License.CONTACT_TEXT);
                        else if (LicenseState.V_ACTIVE.equals(verdict))
                            msgDialog("激活成功", License.status(this));
                        else msgDialog("未激活", License.status(this) + "\n\n" + License.CONTACT_TEXT);
                    });
                }));
        actionRow("应急码（离线用）", "整段粘贴，以 EMG1. 开头；不需要联网", v0 ->
                inputDialog("粘贴应急码", "", s -> {
                    msgDialog("应急码", License.redeemEmergency(this, s));
                    render();
                }));
        actionRow("本机设备指纹", License.fingerprint(this), v0 -> {
            try {
                android.content.ClipboardManager cm =
                        (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) cm.setText(License.fingerprint(this));
            } catch (Throwable ignored) { }
            msgDialog("设备指纹", "本机指纹：" + License.fingerprint(this)
                    + "\n\n只由机型与系统标识算出，不含位置、电话、应用列表。"
                    + "买授权或申请换绑时把这串发给作者。\n（已复制到剪贴板）");
        });
        actionRow("授权与隐私说明", "看一次就行", v0 -> {
            License.acceptTerms(this);
            msgDialog("授权说明", License.TERMS);
        });
        actionRow("验证服务器地址（调试）", License.server(this), v0 ->
                inputDialog("服务器地址", License.server(this), s -> {
                    License.setServer(this, s);
                    render();
                }));
        note("降级只停用画中画、右上卡片区与行车增强；桌面、时钟、壁纸、应用列表、"
                + "音乐、设置永远可用，断网也不会变砖。");
        if (!License.enforced()) {
            note("当前版本只计算并显示授权状态，尚未启用停用逻辑。");
        }
    }

    /** 本地时区的「年-月-日 时:分」，用于到期时间；0 返回「—」。 */
    private String dateTime(long epochSec) {
        if (epochSec <= 0) return "—";
        return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                .format(new java.util.Date(epochSec * 1000L));
    }

    /** 「多久以前」的人话，0 视为「从未」。 */
    private String when(long epochSec) {
        if (epochSec <= 0) return "从未";
        long d = (System.currentTimeMillis() / 1000L - epochSec) / LicenseState.DAY;
        if (d <= 0) return "今天";
        return d + " 天前";
    }

    /* ==================== 对话框 ==================== */

    private void choiceDialog(String title, String[] options, int cur, IntConsumer pick) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setSingleChoiceItems(options, cur, (DialogInterface d, int which) -> {
                    d.dismiss();
                    pick.accept(which);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void inputDialog(String title, String cur, Consumer<String> ok) {
        EditText et = new EditText(this);
        et.setText(cur);
        et.setSelection(et.getText().length());
        et.setTextColor(Skin.c(R.color.text));
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(et)
                .setPositiveButton("确定", (DialogInterface d, int w) -> ok.accept(et.getText().toString()))
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmDialog(String title, String msg, Runnable ok) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(msg)
                .setPositiveButton("确定", (DialogInterface d, int w) -> ok.run())
                .setNegativeButton("取消", null)
                .show();
    }

    private void msgDialog(String title, String msg) {
        if (dead()) return;   // 审计 H5：后台任务回来时页面可能已销毁，弹窗必炸 BadTokenException
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(msg)
                .setPositiveButton("好", null)
                .show();
    }

    /** 审计 H5：所有异步回执统一先过这道闸。 */
    private boolean dead() {
        return isFinishing() || isDestroyed();
    }

    /** 审计 H4：root/dumpsys 重活在后台跑，结果回主线程弹窗（TaskMover 一族用）。 */
    private void bgTaskDialog(String title, java.util.concurrent.Callable<String> job) {
        new Thread(() -> {
            String out;
            try { out = job.call(); } catch (Throwable t) { out = "执行失败：" + t; }
            final String o = out;
            runOnUiThread(() -> msgDialog(title, o));
        }, "seagull-rootop").start();
    }

    private void appPicker(String title, Consumer<LauncherModel.App> pick) {
        ScrollView sv = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < model.allApps.size(); i++) {
            final LauncherModel.App a = model.allApps.get(i);
            TextView tv = new TextView(this);
            tv.setText(a.label + "\n" + a.pkg);
            tv.setTextColor(Skin.c(R.color.text));
            tv.setTextSize(13);
            tv.setPadding(dp(16), dp(10), dp(16), dp(10));
            tv.setOnClickListener(v -> {
                if (dialog != null) dialog.dismiss();
                pick.accept(a);
            });
            list.addView(tv);
        }
        sv.addView(list);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(sv)
                .setNegativeButton("取消", null)
                .show();
        dialog = dlg;
    }

    private AlertDialog dialog;

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
