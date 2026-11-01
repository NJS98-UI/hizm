package com.seagull.floatdesktop;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.view.View;
import android.widget.FrameLayout;

/**
 * 批次 D2：画中画板右上「卡片区」宿主。
 *
 * 一个位置、四张卡：导航/车速（NavCard）、车况仪表、本次行程、相册。选中项
 * 落盘 model.pipCard；导航中无视选择强制显示导航卡，导航结束回到用户选的那张
 * —— 导航信息永远优先，这是车上的常识（用户原话「第三格放卡片」）。
 *
 * 显隐/取数纪律：
 *   · 本宿主只负责「显示哪一张」；每张卡自带 setActive/setSuppressed，进入
 *     显示态才挂心跳与定位（离卡即摘）；
 *   · navEnabled 仍管整个区域（PipBoard.applyNavPresence 负责收起右列），本类
 *     不重复实现；
 *   · 长按任意卡 = 卡片区菜单（换卡 / 导入图片 / 清空 / 收起区域）—— 导航卡
 *     不再自己管长按，避免两处弹窗打架。
 */
public final class PipCardDeck extends FrameLayout {

    private final Activity act;
    private final LauncherModel model;
    private final NavCard nav;
    private final StatusCard status;
    private final TripCard trip;
    private final PhotoCard photo;

    /** 「收起卡片区」后宿主刷新右列（HomeActivity 注入：pip.applyNavPresence）。 */
    private Runnable onPresenceChange;

    public PipCardDeck(Activity act, LauncherModel m) {
        super(act);
        this.act = act;
        this.model = m;

        nav = new NavCard(act, m);
        status = new StatusCard(act);
        trip = new TripCard(act);
        photo = new PhotoCard(act);

        addCard(nav);
        nav.setHeightLocked(true);   // 批次 V1-③：deck 高度 MATCH（addCard 特例）→ 高度自适应字号开闸
        addCard(status);
        addCard(trip);
        addCard(photo);

        // 导航态优先：起/停都通知一次，宿主据此强制切卡或回原卡
        nav.setOnModeChange(navigating -> apply());
        apply();
    }

    private void addCard(View v) {
        // 批次 V1-③：导航/车速卡吃满 deck 高度（拖画中画2上方竖 splitter 时
        // 实时跟随变高变矮——用户「画中画2增大或变小导航卡片没变化」的修复）；
        // 其余三张卡保持 WRAP：车况/行程内容量固定、相册按 4:3 取景设计，
        // 拉满会变形。deck 自身在 navHost 里也是 MATCH（attachNavCard）。
        boolean fill = (v == nav);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, fill ? -1 : -2);
        v.setLayoutParams(lp);
        v.setVisibility(GONE);
        v.setOnLongClickListener(x -> {
            menu();
            return true;
        });
        addView(v);
    }

    public NavCard navCard() {
        return nav;
    }

    public void setOnPresenceChange(Runnable r) {
        onPresenceChange = r;
    }

    /** 设置页回来/换肤重建后同步（选中卡、总开关）。 */
    public void onResume() {
        nav.setPaused(false);
        nav.setEnabled(model == null || model.navEnabled);
        apply();
        photo.refreshIfActive();   // 设置页可能刚导入/清空过相册
    }

    /** 桌面退后台：所有卡停取数（选中的那张不动，回来接着显示）。 */
    public void onPause() {
        nav.setPaused(true);
        status.setActive(false);
        trip.setActive(false);
        photo.setActive(false);
    }

    /** 系统 PiP 进出：导航卡自己按最近状态恢复，其它卡跟随。 */
    public void setForcedHidden(boolean hide) {
        nav.setForcedHidden(hide);
        if (hide) {
            status.setActive(false);
            trip.setActive(false);
            photo.setActive(false);
        } else {
            apply();
        }
    }

    /** 系统选图回执；返回 true 表示本宿主消费。 */
    public boolean onActivityResult(int req, int res, Intent data) {
        return photo.onActivityResult(req, res, data);
    }

    public void detach() {
        nav.detach();
        status.setActive(false);
        trip.setActive(false);
        photo.setActive(false);
    }

    /* ------------------------- 显示哪一张 ------------------------- */

    /** 按「导航优先 → 用户选择」定显隐，并只管「正在显示」那张卡的取数。 */
    private void apply() {
        String want = nav.isNavigating()
                ? PipCards.NAV
                : PipCards.normalize(model == null ? null : model.pipCard);
        boolean show = (model == null || model.navEnabled) && !License.degraded(getContext());
        // 导航卡自己的显隐由 setSuppressed/setEnabled 管（它会按导航态、可见性
        // 一起重设，顺带起停车速心跳）——这里不再直接 setVisibility 抢它。
        // 批次 E2：未激活时连导航卡一起收起（卡片区整体属于增强功能，不是桌面本体）
        nav.setSuppressed(!show || !PipCards.NAV.equals(want));
        setShown(status, show && PipCards.STATUS.equals(want));
        setShown(trip, show && PipCards.TRIP.equals(want));
        setShown(photo, show && PipCards.PHOTO.equals(want));
        status.setActive(show && PipCards.STATUS.equals(want));
        trip.setActive(show && PipCards.TRIP.equals(want));
        photo.setActive(show && PipCards.PHOTO.equals(want));
    }

    private static void setShown(View v, boolean on) {
        v.setVisibility(on ? VISIBLE : GONE);
    }

    private void choose(String id) {
        if (model != null) {
            model.pipCard = PipCards.normalize(id);
            model.save();
        }
        apply();
    }

    /* ------------------------- 长按菜单 ------------------------- */

    private void menu() {
        String cur = PipCards.normalize(model == null ? null : model.pipCard);
        String[] cards = PipCards.DEFAULTS;
        String[] items = new String[cards.length + 3];
        for (int i = 0; i < cards.length; i++) {
            items[i] = (cards[i].equals(cur) ? "● " : "○ ") + PipCards.label(cards[i]);
        }
        items[cards.length] = "导入图片到相册…（当前 " + photo.count() + " 张）";
        items[cards.length + 1] = "清空相册";
        items[cards.length + 2] = "收起右上卡片区（设置里可加回）";

        new AlertDialog.Builder(act)
                .setTitle("右上卡片区")
                .setItems(items, (d, w) -> {
                    if (w < cards.length) {
                        choose(cards[w]);
                    } else if (w == cards.length) {
                        try {
                            act.startActivityForResult(Wallpaper.chooser(), PhotoCard.REQ_PICK);
                        } catch (Throwable ignore) {
                            android.widget.Toast.makeText(act, "这台车机上没有选图器",
                                    android.widget.Toast.LENGTH_SHORT).show();
                        }
                    } else if (w == cards.length + 1) {
                        photo.clearAll();
                        android.widget.Toast.makeText(act, "相册已清空",
                                android.widget.Toast.LENGTH_SHORT).show();
                    } else {
                        if (model != null) {
                            model.navEnabled = false;
                            model.save();
                        }
                        nav.setEnabled(false);
                        // 批次 XN：顺手修存量 bug —— 原先这里只 setEnabled(false)，
                        // AN 绑定照挂（HomeActivity.onResume 不重跑），关卡后
                        // binder 连接与后台数据白耗；统一走仲裁口停干净。
                        NavSource.apply(act, model);
                        apply();
                        if (onPresenceChange != null) onPresenceChange.run();
                    }
                })
                .show();
    }
}
