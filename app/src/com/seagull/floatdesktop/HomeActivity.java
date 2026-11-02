package com.seagull.floatdesktop;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PictureInPictureParams;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 桌面主界面 —— 复刻 Vivo 智能车载 CarLauncher 的横向桌面（批次 C17 起四页）。
 *
 * 结构（对齐参考 activity_launcher.xml + carmode_dock_view.xml）：
 *   [0] 负一屏（NegScreenView）            —— 最左
 *   [1] 驻车桌面（CarHomePage + DeskBlocks）—— 批次 C17 起是唯一的桌面页
 *   [2] 主界面（PipBoard 画布：地图 / 音乐）—— 默认页，进应用就是它
 *   [3] 全部应用（AppGridPage）            —— 右滑过来
 *   + 常驻底部导航栏（DockBar：车机玻璃 Dock，媒体控件内嵌其中），三页共用同一条
 *
 * 与参考一致的几条硬约束：
 *   · 没有原生顶栏（参考里主布局顶部只有状态栏留白，没有标题条）——
 *     用户原话「顶栏实在太丑了」，这里整条去掉，管理入口下沉到「全部应用」页；
 *   · 导航栏常驻、不随翻页消失（参考的 carmode dock 就是常驻 overlay）；
 *   · 打开应用后导航栏仍然在：应用画面渲染在桌面自己的画布窗口里，
 *     点导航栏「首页」即回主界面 —— 对应参考的「导航栏不变、点击返回桌面」。
 *
 * 静态 API（PREFS / AppEntry / loadApps / pinStatic）被另外几个文件依赖，保持兼容。
 */
public class HomeActivity extends BaseActivity implements AppGridPage.Host {

    public static final String PREFS = "seagull";

    /* 页序（批次 C17）：四页恒在，不再有「可关掉的页」。
       壁纸桌面页已并进驻车页（它的组件成了驻车页的一层），所以这里全是常量 ——
       从前驻车页可关、下标得动态算的那套（pageCar/-1）随本批一起删掉了。 */
    private static final int PAGE_NEG = 0;
    private static final int PAGE_CAR = 1;
    private static final int PAGE_MAIN = 2;
    private static final int PAGE_APPS = 3;

    private final Handler ui = new Handler(Looper.getMainLooper());

    private PagerView pager;
    private DockBar dock;
    private WallpaperVideoView videoLayer;   // 批次 CI：动态壁纸层（root 最底层）
    private AppGridPage appsPage;
    private NegScreenView negPage;
    private CarHomePage carPage;   // 批次 C：驻车首页（C17 起 = 唯一桌面页）
    private android.content.BroadcastReceiver pkgReceiver;
    private android.content.BroadcastReceiver screenReceiver;   // 批次 XN8：息屏/锁屏生命周期
    private PipBoard pip;
    private IslandView island;
    private NavCard navCard;
    private PipCardDeck deck;   // 批次 D2：右上卡片区宿主（导航/车况/行程/相册）
    private TextView pipBox;
    private VdPipView vdPip;   // 批次 W3：桌面内嵌画中画（车联同款，Activity 内视图）
    private String lastSkin = "";

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CrashGuard.install(this);   // O4：兜底器装在一切之前
        if (CrashGuard.consumeRecovery(this)) {
            toast("检测到连续崩溃，画布已恢复默认布局");
        }
        lastSkin = skinSignature();
        carMode = getIntent() != null && getIntent().getBooleanExtra("car_mode", false);
        selfReport();
        // 通知监听自授权（参考实现同款）：底栏音乐条的数据源 —— 没授权系统只返回
        // 空会话列表、横幅整条隐藏。反射直授，系统随即重绑 MediaListenerService，
        // 全程无 UI 无重启。
        // 批次 XN8 修 P1-2：ensureAccess 链含多条 su fork（Caps.exec 单条 3s 超时，
        // 首次授权弹窗未点时全挂）——主线程串行跑三条 = 冷启 ANR。整体丢后台，
        // 授权完成时机不影响 UI（服务层自己重绑/重挂）。
        final android.content.Context self = this;
        new Thread(() -> {
            try {
                MediaListenerService.ensureAccess(self);
                KeyMapService.ensureAccess(self);
                BallService.ensureAccess(self);
            } catch (Throwable ignore) {}
        }, "seagull-su-grant").start();
        // 授权→重绑是异步的（服务 onListenerConnected 才连上）：首次 bindMedia
        // 多半拿不到数据，2s 后补刷一次（回归修复：横幅不显示）
        ui.postDelayed(this::refreshMini, 2000L);
        if (BallService.isOn(this)) {
            try { startService(new Intent(this, BallService.class)); } catch (Throwable ignore) {}
        }
        KeepAliveService.ensure(this);      // KB18：保活前台服务（常驻通知提进程优先级）
        setContentView(buildUi());
        refreshMini();
        ui.postDelayed(tick, 30_000L);
        ObdEngine.start(this);   // P1：引擎按配置自动启停，进程内线程
        // 审计 M6：装卸/更新应用即时失效 loadApps 缓存（TTL 20s 是兜底）
        android.content.IntentFilter pf = new android.content.IntentFilter();
        pf.addAction(Intent.ACTION_PACKAGE_ADDED);
        pf.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pf.addAction(Intent.ACTION_PACKAGE_REPLACED);
        pf.addDataScheme("package");
        pkgReceiver = new android.content.BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                invalidateAppsCache();
            }
        };
        try {
            registerReceiver(pkgReceiver, pf);
        } catch (Throwable t) {
            android.util.Log.w("SeagullHome", "包广播注册失败", t);
        }
        // 批次 XN8 接线 releaseOnLock/pauseOnScreenOff：屏幕开合广播 → PipBoard
        // 生命周期挂点（息屏暂停/锁屏释放，开关关着时 PipBoard 内部直接短路）。
        screenReceiver = new android.content.BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                if (pip == null) return;
                String a = i.getAction();
                if (Intent.ACTION_SCREEN_OFF.equals(a)) pip.onScreenOff();
                else if (Intent.ACTION_SCREEN_ON.equals(a)
                        || Intent.ACTION_USER_PRESENT.equals(a)) pip.onScreenOn();
            }
        };
        android.content.IntentFilter sf = new android.content.IntentFilter();
        sf.addAction(Intent.ACTION_SCREEN_OFF);
        sf.addAction(Intent.ACTION_SCREEN_ON);
        sf.addAction(Intent.ACTION_USER_PRESENT);
        try {
            registerReceiver(screenReceiver, sf);
        } catch (Throwable t) {
            android.util.Log.w("SeagullHome", "屏幕广播注册失败", t);
        }
        // 批次 W4：收 hook 进程（高德/网易云）的注入心跳，RootPanel 诊断行用
        HookDiagnostics.register(this);
        // P0：root 在位 → 自动静默授权全部权限 + 保活（内部版本幂等，不重复刷）
        RootGate.init(this);
        RootGate.ensureAll(this);
        // P2：悬浮应用槽（两个画中画窗口的替代形态，总开关+槽位绑定在设置页）
        FloatSlotsService.ensure(this);
        // P5：保活自愈体系——崩溃黑匣 + 主线程心跳
        CrumbLog.install(this);
        CrumbLog.crumb("HomeActivity onCreate");
        UiWatchdog.start();
    }

    /**
     * 自检上报：把持久化真实状态打到 logcat。
     * 用途：root shell 看到的是过滤后的挂载命名空间（/data/data 只有 2 项），
     * 无法从外部判断 SharedPreferences 是否落盘，只能让应用自己报。
     */
    private void selfReport() {
        try {
            java.io.File dir = getFilesDir().getParentFile();
            java.io.File xml = new java.io.File(dir, "shared_prefs/" + PREFS + ".xml");
            // 审计 L12：不再把 dataDir 绝对路径打进 logcat（设备指纹信息），
            // 存档存在性/尺寸 + 配置计数保留 —— 诊断价值不变
            android.util.Log.i("SeagullDiag",
                    "selfReport | xmlExists=" + xml.exists()
                    + (xml.exists() ? " size=" + xml.length() : "")
                    + " | mode=" + model.mode
                    + " dock=" + model.dock.size()
                    + " pinned=" + model.pinned.size()
                    + " widgets=" + model.widgets.size()
                    + " folders=" + model.folders.size()
                    + " apps=" + model.allApps.size());
        } catch (Throwable t) {
            android.util.Log.w("SeagullDiag", "自检上报失败", t);
        }
    }

    /**
     * 悬浮桌面授权链（用户拍板）：首次打开桌面 → 主动弹授权引导页（悬浮窗/无障碍/
     * 通知监听/定位 逐项引导 + ADB 脚本）；无障碍曾经开过又掉了（ROM 杀服务/误关）
     * → 回桌面再弹要求补授权。root 在位由 RootGate 静默授权不弹页。
     * 一次桌面会话最多自动弹一次，不纠缠；设置页「悬浮权限引导」随时可进。
     */
    private boolean permChainShown = false;

    private void permChain() {
        if (permChainShown) return;
        try {
            RootGate.ensureAll(this);   // root 在位：静默补授权（版本幂等）
            boolean ov = OverlayGate.canReally(this);
            boolean a11y = OverlayGate.a11yEnabled(this);
            // 无障碍基线记忆：开着就记「曾经开过」，掉了保留旧值
            OverlayPermissionActivity.markA11yWasOn(this,
                    a11y || OverlayPermissionActivity.a11yWasOn(this));
            if (ov && a11y) {
                if (!OverlayPermissionActivity.chainDone(this)) {
                    OverlayPermissionActivity.markChainDone(this);
                }
                return;
            }
            boolean firstRun = !OverlayPermissionActivity.chainDone(this);
            boolean a11yDropped = OverlayPermissionActivity.a11yWasOn(this) && !a11y;
            if (!firstRun && !a11yDropped) return;   // 老用户缺可选权限 → 不打扰
            permChainShown = true;
            if (a11yDropped) toast("无障碍已断开，请重新授权");
            startActivity(new Intent(this, OverlayPermissionActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable t) {
            android.util.Log.w("SeagullHome", "授权链失败", t);
        }
    }

    /** 批次 CI：退后台停动态壁纸（解码器与电池都不陪跑）。 */
    @Override protected void onPause() {
        super.onPause();
        if (videoLayer != null) videoLayer.pauseForBackground();
        // 批次 C 复盘：桌面一退后台，驻车页就交出借来的画中画输出面并摘心跳。
        // 借面记的是 PipBoard 实例上的账，设置页里那两块实验台（MirrorActivity /
        // 画中画实验台）另有自己的板，看不见这笔账 —— 不还就会跟它们抢同一块屏的
        // 输出，回来还得靠换页才纠正；心跳每拍那一次「屏还在不在」的判断和玻璃取色
        // 也不该在后台陪跑
        if (carPage != null) carPage.setActive(false);
        if (deck != null) deck.onPause();   // 批次 D2：卡片区退后台停取数
    }

    @Override protected void onResume() {
        super.onResume();
        permChain();   // 悬浮桌面授权链：首次弹出 / 无障碍掉线补授权
        // 批次 W3：画中画嵌在桌面里（车联同款 —— Activity 内视图，非悬浮窗）。
        // root 面板点推荐应用后回桌面，这里把 VdPipView 挂到最上层并开始部署；
        // 从前台 Activity 起锚点无 BAL 限制，也不需要悬浮窗授权。
        syncVdPip();
        // 批次 W：VdPip 自愈（复刻车联 MainActivity.onResume → c.h()）——
        // 任务被系统拉回主屏后，一回桌面就重跑锚点+move-task 搬回画布（幂等）
        VirtualPipController.redeploy(this);
        // 从设置页 / 壁纸选择回来：配置变了就整屏重画一次
        model.load();
        String sig = skinSignature();
        if (!sig.equals(lastSkin)) {
            lastSkin = sig;
            Skin.apply(model);
            model.loadApps();
            // 旧 pip 的待跑 redeploy/selfHeal 摘掉 + 退订 root 事件订阅：
            // setContentView 会造新的 PipBoard，旧订阅不摘的话新板 startWatch
            // 见 subscribed()=true 就挂空转，BUMP 事件全进旧板（持死旧树）
            if (pip != null) pip.detachWatch();
            // 旧 NavCard 的订阅摘掉：AmapNavClient 单例活得比页面久，
            // 不摘的话 buildUi 造的新卡片会跟废弃实例并存（双份回调、持死旧树）
            if (deck != null) { deck.detach(); deck = null; navCard = null; }
            setContentView(buildUi());
            if (pip != null) pip.onResume();   // 新板接线（redeploy/selfHeal/repin/watch）
            syncWallVideo();   // 新视图树没有视频层：按当前 key 重建
        } else {
            if (pip != null) pip.onResume();
            if (appsPage != null) appsPage.setApps(loadApps(this));
            if (dock != null) dock.applySkin();
            if (carPage != null) { carPage.applySkin(); carPage.tick(); carPage.syncBlocks(); }
            // 批次 C：驻车页的位姿/投影/图片都是 onDraw 现取，不用重造视图树，
            // 从设置页回来只要重画一次（进 skinSignature 会让每格滑杆都重建整屏）
            // 回来的路上还要按当前页恢复订阅与借面 —— onPause 一律摘掉了，
            // 这里不补就再也没有翻页事件来唤醒它（驻车页会永远停在卡片态）
            if (carPage != null) {
                carPage.setActive(pager != null && pager.getCurrentItem() == PAGE_CAR);
                carPage.refresh();
            }
            syncWallVideo();   // 批次 CI：设置页换了动态壁纸，回来即换源
        }
        applyDockY(0);         // 批次 C8：设置里改了「壁纸页默认收起底栏」，回来立刻生效
        if (island != null) {
            island.bind(model);
            island.setVisibility(model.islandEnabled ? View.VISIBLE : View.GONE);
        }
        if (deck != null) deck.onResume();   // 设置页回来同步开关/选中卡（批次 D2）
        // 批次 X：设置页开关导航卡回来 → 右列布局同步（开=还原占比，关=槽2 上移占位）
        if (pip != null) pip.applyNavPresence();
        // 批次 E2：授权软降级 —— 回桌面重评一次（设置页可能刚激活完）。
        // 只动增强层：OBD 停刷新、画中画不部署，桌面本体一律不碰。
        applyLicenseGate();
        // K4：绑/解绑高德导航服务（幂等；bindService 异步不卡主线程）。
        // 绑定挂在进程级单例上（与 NavCard 同寿），桌面退后台仍保持连接 ——
        // 回桌面卡片立即有数据；开销只有一条 binder 连接。
        // 批次 XN：启停与信源仲裁收口到 NavSource.apply —— navFollowPip 开时
        // 按槽1绑定包名择源（车机高德→NC / 手机高德→AN / 其他→全停），关时
        // legacy 静态 navPkg 绑定 + 门全开（历史行为逐字节不变）。
        NavSource.apply(this, model);
        // 悬浮桌面改造：从别的应用回桌面 → 强制贴框重挂（onResume 时画布布局
        // 还没落定，延迟一拍等 SLOT_RECT 刷新；leaveHome 摘过的卡由 ensure 重建）
        if (model != null && model.floatSlotsEnabled) {
            FloatSlotsService.ensure(this);
            ui.postDelayed(() -> {
                if (pip != null) pip.syncNow();
                FloatSlotsService.ensure(this);
            }, 420);
        }
        if (model != null && model.keepScreenOn) {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        Weather.arm(this);          // 20 分钟一次；数据过期时立刻取
        // Weather 的定时刷新写的是它自己的模型实例，桌面这份 model 得重读 JSON
        // 才能拿到新 weatherCode/summary（否则壁纸联动/负一屏天气卡一直旧数据）
        Weather.onUpdated = () -> {
            model.load();
            syncWallVideo();
            // 批次 C6：驻车页信息层那行「天气 · 位置」也吃这次更新，
            // 不刷新的话它要等到跨零点或用户回前台才翻新
            if (carPage != null) carPage.refresh();
        };
        // L1 导航通知横幅：岛内容随解析结果即时刷新
        NavNotiParser.setListener(() -> {
            if (island != null && model != null) island.bind(model);
        });
        Lyrics.start(this);         // 一秒一跳，组件条/极简屏的歌词都从它出
        Lyrics.removeSink(islandSink);
        Lyrics.addSink(islandSink); // sink 恒为同一实例：CopyOnWrite 集合会永久持死
        // 批次 NB：导航信息 sink（NavInfoReceiver 同款保活纪律——先摘后挂防重复）
        if (navCard != null) {
            NavInfoReceiver.removeSink(navCard);
            NavInfoReceiver.addSink(navCard);
            // 批次 NC：高德车机版协议通道 sink（同保活纪律）
            AmapProtocolClient.removeSink(navCard);
            AmapProtocolClient.addSink(navCard);
        }
        refreshMini();              // 媒体条跟着会话状态走（没会话整条隐藏）
        // 常驻画中画被系统拉回主屏时搬回去（节流在 MirrorHost 里）
        // 批次 XN8 复盘：releaseOnLock（锁屏释放）拆掉的画布会在亮屏 onResume
        // 走到这里被 healHome/relaunchIfAbsent 按绑定关系重建——正是想要的行为
        //（用户开了这个开关 = 锁屏省资源、解锁自动回来），不打架。
        MirrorHost.healHome(this);
        TaskEngine.fireDesktop(this);   // 桌面启动触发（同进程只跑一次）
        TaskEngine.arm(this);           // 定时任务每分钟看一眼
    }

    /**
     * 批次 E2：授权软降级的唯一落点。
     *
     * 一次调用只做三件事，且都在主线程、都不打网络（网络在 refresh 里异步）：
     *   · 停/起 OBD 刷新（未激活不连蓝牙，省得留一条看不见的后台链路）；
     *   · 让卡片区按当前裁决重算显隐（PipCardDeck 内部读 License 缓存）；
     *   · 到点才 refresh；验证完如果裁决变了，把增强层重新放出来。
     * 桌面本体、时钟、壁纸、应用列表、音乐、设置永远不经过这里 —— 这是设计红线。
     */
    private void applyLicenseGate() {
        if (License.degraded(this)) ObdEngine.stop();
        else ObdEngine.start(this);
        if (deck != null) deck.onResume();
        maybeShowTerms();
        maybeRemindLicense();
        License.refresh(this, licenseCb);
    }

    /**
     * 批次 E8：前台心跳。
     *
     * 车机桌面可以连续几小时停在同一页，`onResume` 不会再来第二次 —— 只挂在回桌面上的话，
     * 作者那边的「撤销 / 停用 / 直接授权」就永远落不了地。挂在现成的 30 秒 tick 上，但
     * **每轮只问一次 {@code pingDue}**：不到一个心跳（10 分钟）一个包都不发，网络失败也算
     * 「发过了」，断网不会变成重试风暴。
     */
    private void licenseHeartbeat() {
        if (!License.pingDue(this)) return;
        License.refresh(this, licenseCb);
    }

    /** 验证回来（或压根没到点、直接拿缓存裁决）后，把增强层按当前态重新落一遍。 */
    private final License.Cb licenseCb = (verdict, msg) -> {
        if (isFinishing() || isDestroyed()) return;
        if (License.degraded(this)) {
            ObdEngine.stop();
        } else {
            ObdEngine.start(this);
            if (pip != null) pip.deployIfBound();   // 刚激活完：把画中画补回来
        }
        if (deck != null) deck.onResume();
        if (carPage != null) carPage.refresh();
    };

    /** 授权条款只在本进程第一次回桌面时谈一次（点过「同意」或关掉都不再出现）。 */
    private void maybeShowTerms() {
        if (termsShown || !License.termsPending(this)) return;
        termsShown = true;
        termsDialogOpen = true;
        ui.postDelayed(() -> {
            if (isFinishing() || isDestroyed()) return;
            new android.app.AlertDialog.Builder(this)
                    .setTitle("海鸥桌面需要联网验证授权")
                    .setMessage(License.TERMS)
                    .setPositiveButton("同意", (d, w) -> License.acceptTerms(HomeActivity.this))
                    .setNegativeButton("先看看", null)
                    .show();
        }, 2500L);
    }

    /** 条款弹窗每个进程最多谈一次（用户关了或同意了都不该再骚扰）。 */
    private boolean termsShown;
    /** 条款弹窗正开着：提醒弹窗要等它关掉，别两层叠在一起。 */
    private boolean termsDialogOpen;

    /** 提醒弹窗每个进程最多一次（跨天的节流在 License.startupReminder 里）。 */
    private boolean reminded;

    /**
     * 授权提醒：到期/欠验证时说一句话，一天最多一次。
     *
     * 节流在 License 里（按墙上时钟记日），这里只管「本进程别弹第二遍」，
     * 以及别和授权条款弹窗抢同一个时机。
     */
    private void maybeRemindLicense() {
        if (reminded) return;
        if (License.termsPending(this)) return;      // 先让条款说完，别抢同一屏
        final String msg = License.startupReminder(this);
        if (msg == null) return;
        reminded = true;
        ui.postDelayed(() -> {
            if (isFinishing() || isDestroyed() || termsDialogOpen) return;
            new android.app.AlertDialog.Builder(this)
                    .setTitle("授权需要联网验证")
                    .setMessage(msg)
                    .setPositiveButton("去授权", (d, w) -> startActivity(
                            new Intent(this, SettingsSectionActivity.class)
                                    .putExtra(SettingsSectionActivity.EXTRA_SECTION, "license")))
                    .setNegativeButton("稍后", null)
                    .show();
        }, 4000L);
    }

    /** 岛上的歌词一秒一跳。 */
    private final Lyrics.Sink islandSink = new Lyrics.Sink() {
        @Override public void onLyric(String[] w, String t, String a) {
            // 展示方（HomeActivity/岛）可能已被销毁：拿不住就别硬塞
            if (isFinishing() || isDestroyed()) return;
            if (model != null && model.islandLyric && island != null) island.bind(model);
            if (carPage != null) carPage.tick();
        }
    };

    /** 主题 / 壁纸 / 字号 / 画布权重变了才重画，避免每次回桌面都闪一下。 */
    private String skinSignature() {
        if (model == null) return "";
        // 批次 X：整屏重建的"时间项"降频 —— 原版带小时桶，固定日夜模式下每个
        // 整点都强制整树 setContentView 重建（新 PipBoard + root 事件退订/重订
        // 竞态窗口），是「整点前后卡一下」的来源。现在：
        //   · 日期桶（天级）恒参与 —— 保底组件条时钟/日期卡跨零点能翻新；
        //   · 小时桶只在「跟随系统」日夜模式参与 —— AUTO 靠 6/19 点翻日夜，
        //     需要小时级触发重算（与 Skin.isLight 同源时钟，边界吻合）。
        java.util.Calendar cal = java.util.Calendar.getInstance();
        String date = new java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US)
                .format(cal.getTime());
        String hour = model.dayNight == LauncherModel.DayNight.AUTO
                ? SysOps.clockHHmm().substring(0, 2) : "";
        return model.themeId + "|" + model.customAccent + "|" + model.dayNight
                + "|" + model.wallDay + "|" + model.wallNight + "|" + model.wallDim
                + "|" + model.fontScale + "|" + model.pipWeightA + ":" + model.pipWeightB
                + "|R" + model.themeRadius + "G" + model.themeGlass + "O" + (model.themeOutline ? 1 : 0)
                + "|" + date + "|" + hour
                + "|" + model.dockPos.name();   // 批次 B1：Dock 位置变了走整树重建（横条/侧栏/隐藏）
    }

    @Override protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        FloatSlotsService.REBIND_HOOK = null;   // 槽卡长按换应用的桥随桌面摘除
        ObdEngine.stop();                   // P1：桌面走了一定停轮询
        if (negPage != null) negPage.setActive(false);   // 2s root 轮询别带进坟墓
        if (carPage != null) carPage.onDestroy();        // 批次 C：摘心跳订阅
        if (pip != null) pip.onDestroy();   // 只断 Surface，VD 留给 MirrorHost 常驻
        if (deck != null) deck.detach();   // 摘导航订阅 + 卡片取数（单例活得比页面久）
        Lyrics.removeSink(islandSink);      // sink 保活纪律：Activity 走了一定摘掉
        if (navCard != null) NavInfoReceiver.removeSink(navCard);   // 批次 NB 同纪律
        if (navCard != null) AmapProtocolClient.removeSink(navCard);   // 批次 NC 同纪律
        Weather.onUpdated = null;           // K1：静态钩子别持死旧桌面
        NavNotiParser.setListener(null);    // L1：同上
        try { if (pkgReceiver != null) unregisterReceiver(pkgReceiver); } catch (Throwable ignore) {}
        // 批次 XN8：屏幕广播同步摘（sink 保活纪律）
        try { if (screenReceiver != null) unregisterReceiver(screenReceiver); } catch (Throwable ignore) {}
        HookDiagnostics.unregister(this);
        super.onDestroy();
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (carPage != null) carPage.tick();
            if (island != null && model != null) island.bind(model);
            if (pip != null) pip.updateHintsPublic();
            if (dock != null) dock.tick();
            refreshMini();   // 30s 一次兜底扫描；播放态变化有 MediaController 回调即时刷
            // 批次 XN8 接线 perf：性能档位真实生效——LOW 档 30s tick 降频到 60s
            // 且跳过画布自愈（巡检全交守护进程 BUMP 事件），MID 保持 30s，
            // HIGH 30s 全量。设置页改档 → render() 重建 → tick 重建自然换周期。
            boolean lowPerf = model != null && model.perf == LauncherModel.Perf.LOW;
            if (pip != null && !lowPerf) pip.selfHealPublic();
            licenseHeartbeat();   // 批次 E8：前台心跳（10 分钟最多一个包，见 pingDue）
            ui.postDelayed(this, lowPerf ? 60_000L : 30_000L);
        }
    };

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        // 批次 XN8 接线 bgKeep：后台保留几个窗口。系统内存吃紧（TRIM_MEMORY_*
        // ≥ RUNNING_LOW）时，按用户设置的保留数收敛画布——0=全断（保桌面），
        // 1=只留正在看的那块，2/3=多留。默认 1。上次收敛时间节流 30s 防抖。
        if (level < TRIM_MEMORY_RUNNING_LOW) return;
        if (model == null || pip == null) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastBgTrimAt < 30_000L) return;
        lastBgTrimAt = now;
        int keep = Math.max(0, Math.min(3, model.bgKeep));
        pip.releaseCanvasSlots(keep);
        android.util.Log.i("SeagullBgKeep", "内存压力 " + level + " → 保留 " + keep + " 块画布");
    }

    private long lastBgTrimAt;

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (pip != null) pip.onActivityResult(req, res, data);   // 录屏授权只在投影兜底路径才弹
        if (deck != null) deck.onActivityResult(req, res, data);  // 批次 D2：相册卡选图回执
        if (carPage != null) carPage.onActivityResult(req, res, data); // 批次 C17：桌面小组件 bind 回执
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    /** 底部导航栏（批次 CH 车机玻璃 Dock）：悬浮贴底，四周留边 + 大圆角，66dp 条高。 */
    private static final int DOCK_H = 66;
    private static final int DOCK_SIDE = 10;
    private static final int DOCK_BOTTOM = 8;

    private int dockH() { return dp(DOCK_H + DOCK_BOTTOM); }

    /** 批次 B1：dockPos 是不是纵向侧栏（LEFT/RIGHT）。 */
    private boolean dockSide() {
        return model != null && (model.dockPos == LauncherModel.DockPos.LEFT
                || model.dockPos == LauncherModel.DockPos.RIGHT);
    }

    /** 批次 B1：侧栏宽度 = dockWidth 夹在 [96dp, 屏宽-2*DOCK_SIDE]。
     *  96dp 下限保媒体横幅（btnRow 三键 ~90dp）放得下；小屏让位给可用宽。 */
    private int dockSideW() {
        int avail = getResources().getDisplayMetrics().widthPixels - dp(2 * DOCK_SIDE);
        int w = dp(Math.max(model == null ? 76 : model.dockWidth, 96));
        return Math.min(w, Math.max(avail, dp(96)));
    }

    /** 批次 BB：true = 底部导航栏已收起（单应用模式自动收，回桌面自动展开）。 */
    private boolean dockCollapsed;

    /**
     * 批次 C8：壁纸页底栏「点一下才露」。只在壁纸页生效，纯悬浮层偏移 ——
     * 绝不像 setDockCollapsed 那样改 pager.bottomMargin：那会让画布长高 →
     * surfaceChanged → VD resize，而用户只是想看张壁纸（AI-GUIDE 红线）。
     */
    private boolean dockPeek;
    private final Runnable dockHide = new Runnable() {
        @Override public void run() { dockPeek = false; applyDockY(180); }
    };
    private float tapX, tapY;
    private boolean tapTrack;
    private static final float TAP_SLOP_DP = 14f;
    /** 车机投屏模式（vivo互联车机屏）：部署时带 car_mode=true —— 板上车机屏
     *  会做 VD 二次合成（每帧多一层全屏合成），叠加 vivo 的 ScreenRecord 采集
     *  就是双倍合成、掉帧卡顿。车机屏默认纯桌面（壁纸+底栏+音乐条，轻量），
     *  要挂车机 app 再手动开板。 */
    private boolean carMode;

    /* ------------------------- UI 构建 ------------------------- */

    /** 画中画开关 ↔ VdPipView 挂载同步。skin 重建后 getParent()==null 会重新挂。
     *  NB18：开关持久化 —— 进程被杀重开后这里从 prefs 恢复 true，视图重建、
     *  Surface 回调重新建屏+搬任务，画中画自愈（无需再删了重开）。 */
    private void syncVdPip() {
        boolean want = VirtualPipController.isEnabled(this);
        if (want && (vdPip == null || vdPip.getParent() == null)) {
            android.view.ViewGroup content = findViewById(android.R.id.content);
            if (content != null) {
                vdPip = new VdPipView(this);
                content.addView(vdPip, vdPip.pipLayout());
            }
        } else if (!want && vdPip != null) {
            android.view.ViewGroup p = (android.view.ViewGroup) vdPip.getParent();
            if (p != null) p.removeView(vdPip);
            vdPip = null;
        }
    }

    private View buildUi() {
        FrameLayout root = new FrameLayout(this);
        applyWallpaper(root);

        // 四页横向分页（复刻参考的 CustomViewPager）：左滑负一屏/壁纸 / 主界面 / 右全部应用
        // 批次 J：最左加负一屏（聚合卡），首屏仍是主界面
        pager = new PagerView(this);
        negPage = new NegScreenView(this, model);
        FrameLayout mainPage = buildMainPage();
        appsPage = new AppGridPage(this, this);
        appsPage.setApps(loadApps(this));
        pager.addView(negPage);
        // 批次 C17：驻车页是唯一的桌面页（原壁纸页已并入，成为它最上面的组件层）。
        // pip 在 buildMainPage 里先造好：驻车页的地图预览借它的输出面，
        // 点预览回主页看大画布（本页不做触摸回注，AI-GUIDE 4.5）
        carPage = new CarHomePage(this, model, pip, () -> setPage(PAGE_MAIN, true));
        pager.addView(carPage);
        pager.addView(mainPage);
        pager.addView(appsPage);
        pager.setOnPageChanged(index -> onPageChanged(index));
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(-1, -1);
        // 批次 B1：dockPos 决定 pager 让位方向 —— 底栏让高 / 侧栏让宽 / 隐藏不让位
        if (model.dockPos == LauncherModel.DockPos.BOTTOM) {
            plp.bottomMargin = dockH();   // 常驻导航栏不被翻页内容盖住
        } else if (model.dockPos == LauncherModel.DockPos.LEFT) {
            plp.leftMargin = dockSideW();
        } else if (model.dockPos == LauncherModel.DockPos.RIGHT) {
            plp.rightMargin = dockSideW();
        }
        root.addView(pager, plp);

        // 常驻导航栏（批次 CH 车机玻璃 Dock：四格菜单+时间 | 应用图标+媒体横幅 | Logo+网络+电量；
        // 批次 B1：dockPos=LEFT/RIGHT 走纵向侧栏（DockBar 构造期竖排），HIDDEN 不挂载）
        dock = model.dockPos == LauncherModel.DockPos.HIDDEN ? null
                : new DockBar(this, model, dockListener);
        if (dock != null) {
            dock.setOnBannerClick(this::focusMediaCanvas);
            FrameLayout.LayoutParams dlp;
            if (dockSide()) {
                dlp = new FrameLayout.LayoutParams(dockSideW(), -1,
                        model.dockPos == LauncherModel.DockPos.LEFT ? Gravity.LEFT : Gravity.RIGHT);
                dlp.topMargin = dp(DOCK_BOTTOM);
                dlp.bottomMargin = dp(DOCK_BOTTOM);
                if (model.dockPos == LauncherModel.DockPos.LEFT) dlp.leftMargin = dp(DOCK_SIDE);
                else dlp.rightMargin = dp(DOCK_SIDE);
            } else {
                dlp = new FrameLayout.LayoutParams(-1, dp(DOCK_H), Gravity.BOTTOM);
                dlp.leftMargin = dp(DOCK_SIDE);
                dlp.rightMargin = dp(DOCK_SIDE);
                dlp.bottomMargin = dp(DOCK_BOTTOM);
            }
            root.addView(dock, dlp);
            // 批次 C8：整树重建（旋转 / 换肤 / 改页数）后底栏要按当前页归位一次 ——
            // 停在驻车页时新 DockBar 的 translation 默认 0，不补这一下就露在壁纸上
            applyDockY(0);
        }

        // 海鸥岛：顶部居中的胶囊，浮在桌面上
        island = new IslandView(this);
        island.setOnClickListener(v -> startActivity(new Intent(this, SettingsSectionActivity.class)
                .putExtra(SettingsSectionActivity.EXTRA_SECTION, "island")));
        island.setVisibility(model != null && model.islandEnabled ? View.VISIBLE : View.GONE);
        root.addView(island, new FrameLayout.LayoutParams(dp(model == null ? 320 : model.islandWidth),
                dp(40), Gravity.TOP | Gravity.CENTER_HORIZONTAL));

        // 右上卡片区（批次 AN 导航卡 → D2 四张卡）：位置是 PipBoard 右侧 40% 的上区
        //（用户拍板的布局：左 60% 画中画1=导航 / 右上卡片区 / 右下画中画2，竖 splitter
        // 可拖）。导航中显示引导信息，空闲显示车速；长按换卡（车况/行程/相册）。
        // pip 在 buildMainPage() 里先建（见上），此时 attach 即可。
        // 批次 D2：卡片区宿主（一个位置四张卡：导航/车速、车况、行程、相册）。
        // 长按任意卡 = 换卡菜单；导航中强制显示导航卡（PipCardDeck 内部处理）。
        deck = new PipCardDeck(this, model);
        navCard = deck.navCard();
        deck.setOnPresenceChange(() -> {
            // 「收起右上卡片区」→ 右列按 navEnabled 收起（skinSignature 不含
            // navEnabled，不显式调就没有任何刷新路径）
            if (pip != null) pip.applyNavPresence();
        });
        // NB8（回滚 NB6 的错误）：卡片只属于画中画板——用户原话「导航卡片在
        // 画中画2的上面」= PipBoard 右侧 40% 的上区（navHost）。NB6 我误判
        // 「翻页看不到是 bug」挂到 root 全局——那是全局糊脸，用户从没要过。
        // 板外（壁纸页/负一屏/应用页/不开板）不显示，开板才在右上区出现。
        if (pip != null) pip.attachNavCard(deck);
        deck.onResume();

        // 系统画中画形态下的精简视图（系统 PiP 里只显示这一层）
        pipBox = new TextView(this);
        pipBox.setText("海鸥桌面 · 画中画");
        pipBox.setTextColor(Skin.c(R.color.leaf));
        pipBox.setTextSize(14);
        pipBox.setGravity(Gravity.CENTER);
        pipBox.setBackgroundColor(Skin.c(R.color.ground));
        pipBox.setVisibility(View.GONE);
        root.addView(pipBox, new FrameLayout.LayoutParams(-1, -1));

        // 开机一律落画中画主页：桌面就在左滑一页，没有必要开机先看壁纸
        // （原「开机就停在这页」开关随 C17 删除）。
        pager.setCurrentItem(PAGE_MAIN, false);
        return root;
    }

    /** 主界面（第 1 页）：PipBoard 双画布（地图 + 音乐）。媒体控件已内嵌进底部 Dock。 */
    private FrameLayout buildMainPage() {
        FrameLayout page = new FrameLayout(this);
        // 批次 CI：主页透明 —— 壁纸与暗度遮罩从 root 透出来，画中画不再压一块深底
        page.setBackgroundColor(0x00000000);

        pip = new PipBoard(this, slot -> PipBoard.showPicker(this, slot, pip), true, model);
        // 长按悬浮槽卡换应用：槽卡（服务进程悬浮窗）经 REBIND_HOOK 转发到桌面画布选择器
        FloatSlotsService.REBIND_HOOK = slot -> {
            if (pip != null && !isFinishing()) PipBoard.showPicker(this, slot, pip);
        };
        // 点画布 = 进入该应用：铺满内容区（导航栏原地不动）
        pip.setOnEnterSlot(this::expandSlot);
        // 批次 S：画布键条已移除（桌面底栏为统一底栏）——
        // 退回分屏走 DockBar logo 的 onHome（showSplit + 翻页 + 解锁横滑 + 导航栏展开，语义一致）
        // 批次 S：键条已移除（桌面底栏为统一底栏），onToggleDock 注入一并下线
        // 批次 AD：画布直接铺到内容区底部（与底栏零缝隙）
        // 批次 CI：整卡悬浮 —— 四周 10dp 边距露壁纸，配合 PipBoard 画布圆角
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(-1, -1);
        int pm = dp(10);
        plp.setMargins(pm, pm, pm, pm);
        page.addView(pip, plp);
        return page;
    }

    /**
     * Dock 媒体横幅点击：媒体源正在画布里 → 导焦到那块画布（不新开页面）；
     * 媒体源在后台（没进画布）→ 什么都不做，不挤占当前应用。
     */
    private void focusMediaCanvas() {
        MediaListenerService.Snap s = MediaListenerService.snap();
        if (s == null || s.pkg == null || s.pkg.isEmpty()) return;
        if (pip == null) return;
        if (s.pkg.equals(PipBoard.loadPkg(this, 1))) pip.focusSlot(1);
        else if (s.pkg.equals(PipBoard.loadPkg(this, 2))) pip.focusSlot(2);
    }

    /** 刷媒体横幅（内嵌在底部 Dock 中段）：没会话 → 整条隐藏不占位。 */
    private void refreshMini() {
        if (dock == null) return;
        MediaListenerService.refresh(this);
        MediaListenerService.Snap s = MediaListenerService.snap();
        // 挂载哪个播放器就控制哪个（批次 MB）：优先画布里槽位上的音乐包，
        // 没有（音乐 app 没挂画布/从桌面图标开的）→ 当前会话兜底
        String target = mountedMusicPkg();
        dock.bindMedia(s, target);
    }

    /** 画布槽位（1/2）上正挂着的音乐包；没有返回 null。 */
    private String mountedMusicPkg() {
        for (int slot : new int[]{1, 2}) {
            try {
                String p = PipBoard.loadPkg(this, slot);
                if (p != null && MediaListenerService.isMusicPkg(p)) return p;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /**
     * 壁纸铺底 + 背景遮罩。遮罩层加在 root 的最底层，页内容透明地盖在上面：
     * 第 0 页（壁纸桌面）与第 1 页（画中画，批次 CI 起透壁纸）都能看到壁纸。
     */
    private void applyWallpaper(FrameLayout root) {
        boolean hasVideo = model.wallVideo != null && !model.wallVideo.isEmpty();
        if (hasVideo) {
            // 动态壁纸在播时静态大图不再解码（盖住了还白占几十 MB 内存）
            root.setBackgroundColor(Skin.c(R.color.ground));
        } else {
            int w = getResources().getDisplayMetrics().widthPixels;
            int h = getResources().getDisplayMetrics().heightPixels;
            String path = currentWallPath();
            android.graphics.Bitmap bmp = Wallpaper.loadForScreen(this, path, w, h);
            if (bmp == null) {
                root.setBackgroundColor(Skin.c(R.color.ground));
            } else {
                android.graphics.drawable.BitmapDrawable bd =
                        new android.graphics.drawable.BitmapDrawable(getResources(), bmp);
                bd.setGravity(Gravity.FILL);
                root.setBackground(bd);
            }
        }
        // 批次 CI：动态壁纸层（视频循环静音）压在静态底之上、遮罩与三页之下
        videoLayer = null;
        if (hasVideo) {
            videoLayer = new WallpaperVideoView(this, model.wallVideo);
            root.addView(videoLayer, 0, new FrameLayout.LayoutParams(-1, -1));
        }
        if (model.wallDim > 0) {
            View dim = new View(this);
            dim.setBackgroundColor((model.wallDim * 255 / 100) << 24);
            dim.setClickable(true);      // 挡住壁纸，防止穿透点击
            root.addView(dim, new FrameLayout.LayoutParams(-1, -1));
        }
    }

    /** 当前该用哪张：浅色用白天图，深色优先夜间图。 */
    private String currentWallPath() {
        if (model == null) return "";
        if (Skin.isLight(model)) return model.wallDay;
        return model.wallNight.isEmpty() ? model.wallDay : model.wallNight;
    }

    /**
     * 动态壁纸层同步（批次 CI）：onResume 幂等对齐 —— 开了就挂上（root 最底层，
     * 遮罩之下）、换源就 setPath、关了就摘层。皮肤重建路径由 applyWallpaper 负责。
     * 批次 K1：联动开着时优先播天气包视频（后台解析，解析中不动现有层），
     * 包里没匹配再回落手动设置的动态壁纸。
     */
    private void syncWallVideo() {
        String want = model.wallVideo == null ? "" : model.wallVideo;
        if (model.wallWeatherLink) {
            final String key = model.weatherCode + "|" + model.dayNight + "|"
                    + model.wallWeatherDir + "|" + want;
            if (!key.equals(wallWxKey)) {
                wallWxKey = key;
                wallWxDone = false;
                WeatherWall.resolve(getApplicationContext(), model, hit -> {
                    // key 变了说明期间又发起了新一轮解析：旧回调的旧包别落层，
                    // 免得短暂显示旧天气视频（新回调回来才该动）
                    if (!key.equals(wallWxKey) || isDestroyed() || isFinishing()) return;
                    wallWxPath = hit;
                    wallWxDone = true;
                    syncWallVideo();       // 回主线程后重新对齐
                });
            }
            if (!wallWxDone) return;       // 解析中：保持现状，别闪
            if (wallWxPath != null) { alignVideoLayer(wallWxPath); return; }
        }
        alignVideoLayer(want);
    }

    /** videoLayer 幂等对齐（批次 CI 原逻辑抽平）：空源摘层，非空挂层/换源。 */
    private void alignVideoLayer(String want) {
        // 桌面已销毁/重建中：别再往已拆的根上挂解码器（Weather 回调可能在死后才到）
        if (isDestroyed() || isFinishing()) return;
        if (want.isEmpty()) {
            if (videoLayer != null) {
                FrameLayout p = (FrameLayout) videoLayer.getParent();
                if (p != null) p.removeView(videoLayer);
                videoLayer = null;
            }
            return;
        }
        if (videoLayer == null || videoLayer.getParent() == null) {
            // 批次 C17：视频层挂窗口最底层（原先顺带挂在壁纸页的根上 —— 那页没了）
            if (getWindow() == null) return;
            FrameLayout root = (FrameLayout) getWindow().getDecorView();
            videoLayer = new WallpaperVideoView(this, want);
            root.addView(videoLayer, 0, new FrameLayout.LayoutParams(-1, -1));
        } else {
            videoLayer.setPath(want);
        }
    }

    /** K1 联动解析缓存：key=code|dayNight|dir|manual，path=null 表示包里没货。 */
    private String wallWxKey = null;
    private String wallWxPath = null;
    private boolean wallWxDone = true;

    /* ------------------------- 底部导航栏 ------------------------- */

    /**
     * 玻璃 Dock 回调（批次 CH）：四格菜单 = 全部应用页 ⇄ 桌面主页切换；
     * Dock 应用按「默认开在几号窗口」路由（1/2 号窗口走画布，其余直接启动）；
     * Logo = 回桌面主页。
     */
    private final DockBar.Listener dockListener = new DockBar.Listener() {
        @Override public void onApps() {
            if (pip != null) pip.showSplit();
            boolean toApps = pager == null || pager.getCurrentItem() != PAGE_APPS;
            enableSwipe(true);
            setDockCollapsed(false);
            setPage(toApps ? PAGE_APPS : PAGE_MAIN, true);
        }
        @Override public void onApp(LauncherModel.App a) {
            if (a == null || a.pkg == null || a.pkg.isEmpty()) return;
            int slot = model == null ? 0 : model.windowOf(a.pkg);
            if (slot > 0) {
                // 悬浮桌面改造：悬浮槽模式 → Dock 图标落槽 = 绑悬浮槽（不拉画布）
                if (model.floatSlotsEnabled) {
                    bindFloatSlot(slot, a.pkg);
                } else {
                    PipBoard.savePkg(HomeActivity.this, slot, a.pkg);
                    expandSlot(slot);
                }
            } else {
                launch(a.pkg);
            }
        }
        /** 长按 Dock 图标 = 管理入口（对齐 DesktopView dockMenu 口径）：
         *  换默认窗口 / 全屏打开 / 从 Dock 拿下来。 */
        @Override public void onAppLongPress(LauncherModel.App a) {
            if (a == null || a.pkg == null || model == null) return;
            int cur = model.windowOf(a.pkg);
            String[] opts = {
                    (cur == 1 ? "● " : "○ ") + "默认开在 1 号窗口",
                    (cur == 2 ? "● " : "○ ") + "默认开在 2 号窗口",
                    "全屏打开（当前窗口留着）",
                    "替换应用…",
                    "从 Dock 拿下来"
            };
            new AlertDialog.Builder(HomeActivity.this)
                    .setTitle(a.label)
                    .setItems(opts, (d, which) -> {
                        switch (which) {
                            case 0: model.setDockWindow(a.pkg, cur == 1 ? 0 : 1); break;
                            case 1: model.setDockWindow(a.pkg, cur == 2 ? 0 : 2); break;
                            case 2: model.setDockWindow(a.pkg, 0); launch(a.pkg); break;
                            case 3: replaceDockApp(a); break;
                            default: model.toggleDock(a.key()); break;
                        }
                        if (dock != null) dock.bind(model);
                    })
                    .show();
        }
        /** 长按 Dock 图标「替换应用」：原地换人，顺序位次不变（批次 CI）。
         *  位次按「生效列表」（没自定义过时是默认推荐），否则空 dock 里 indexOf=-1
         *  会静默失败 —— 用户反馈过替换点了没反应。 */
        private void replaceDockApp(final LauncherModel.App a) {
            final List<String> keys = new ArrayList<>(model.dockKeys());
            final int i = keys.indexOf(a.key());
            if (i < 0) return;
            final List<HomeActivity.AppEntry> apps = loadApps(HomeActivity.this);
            if (apps.isEmpty()) { toast("没有可用应用"); return; }
            String[] names = new String[apps.size()];
            for (int k = 0; k < apps.size(); k++) names[k] = apps.get(k).label;
            new AlertDialog.Builder(HomeActivity.this)
                    .setTitle("替换成哪个应用？")
                    .setItems(names, (d, w) -> {
                        // 存进 dock 的必须是 App.key()（包名/Activity 类名）：
                        // 早期版本存了裸包名，find() 匹配失败，Dock 重画时整格被跳过
                        //（用户看到的「替换完图标消失」）——按包名解析回全 key 再落
                        String key = null;
                        for (LauncherModel.App ap : model.allApps) {
                            if (ap.pkg.equals(apps.get(w).pkg)) { key = ap.key(); break; }
                        }
                        if (key == null) key = apps.get(w).pkg;
                        if (model.dock.isEmpty()) model.dock.addAll(keys);
                        if (key.equals(a.key()) || model.dock.contains(key)) {
                            toast("它已经在 Dock 里了");
                            return;
                        }
                        model.dock.remove(i);
                        model.dock.add(i, key);
                        model.save();
                        if (dock != null) dock.bind(model);
                    })
                    .show();
        }
        @Override public void onHome() {
            if (pip != null) pip.showSplit();
            setPage(PAGE_MAIN, true);
            enableSwipe(true);
            setDockCollapsed(false);
        }
        /** 5G 旁快捷键：驻车页 ⇄ 桌面主页 toggle（悬浮窗版本下该位原无功能）。 */
        @Override public void onNetShortcut() {
            boolean onCar = pager != null && pager.getCurrentItem() == PAGE_CAR;
            if (onCar) {
                setPage(PAGE_MAIN, true);          // 驻车 → 桌面主页
            } else {
                if (pip != null) pip.showSplit();
                setPage(PAGE_CAR, true);           // 其他页 → 驻车
            }
            enableSwipe(true);
        }
    };

    /**
     * 切到具体应用界面（批次 AD）：把该槽的画布铺满内容区，底部导航栏原地不动。
     *
     * 关键在「只改布局、不重启应用」：画布本身是应用的虚拟屏镜像，铺满只是把
     * SurfaceView 变大，应用进程一直在跑 —— 所以导航不中断、音乐不暂停；
     * 点导航栏「首页」即 showSplit() 退回桌面主页。
     */
    private void expandSlot(int which) {
        if (pip == null) return;
        setPage(PAGE_MAIN, true);
        enableSwipe(false);              // 单应用模式锁住左右翻页，免得手一划把应用划走
        // 批次 S：导航栏不再收起——桌面底栏为统一底栏（用户反馈），应用画布 = Dock 上方内容区
        pip.showSingle(which);
        String pkg = PipBoard.loadPkg(this, which);
        if (pkg == null || pkg.isEmpty()) {
            PipBoard.showPicker(this, which, pip);   // 空槽：先让用户选应用
        } else {
            pip.focusSlot(which);
            // 【批次 AE】只部署进入的这一个槽。旧代码 deployIfBound() 会把隐藏槽
            // 也部署一遍 —— 隐藏槽没有 Surface，触发 VD 重建把另一个在跑的应用
            // 连屏带任务拆掉（进音乐杀高德 / 进高德杀音乐）。
            pip.deploySlotPublic(which);
            pip.healSlotSoon(which);     // singleTask 拉回默认屏的兜底（学参考 xphook 语义）
        }
    }

    private void setPage(int index, boolean animate) {
        if (pager != null) pager.setCurrentItem(index, animate);
    }

    private void enableSwipe(boolean on) {
        if (pager != null) pager.setSwipeEnabled(on);
    }

    /* ---------------- N1 桌面手势（壁纸页） ----------------
     *  双指下滑 = 熄屏（root input POWER；无 root 静默无效）
     *  单指快速上滑 = 进画中画分屏（PipBoard 长按拖拽调分屏已有，见 PipBoard 触摸区）
     *  只在壁纸页生效：主界面画布是应用自己领地，手势不掺和。 */

    private float gsX0, gsY0, gsX1, gsY1;   // 双指起点（按 pointerId 配对，防先抬一根错位）
    private int gsId0 = -1, gsId1 = -1;
    private float gsPinch0 = -1f;           // 双指初始间距：捏合缩放（间距大变）不触发熄屏
    private float gsSx, gsSy;               // 单指起点
    private long gsSt;
    private boolean gsTwoFired, gsUpFired;
    /** 这一串手势的起点是不是落在空白处（批次 C17）：压在块上就不参与任何桌面手势。 */
    private boolean gsArmed;

    @Override public boolean dispatchTouchEvent(MotionEvent ev) {
        // 批次 C17：桌面只剩驻车页。「空白处手势」仍然归这里，但起点必须真的在空白处
        // （车身把手 / 地图预览窗 / 任何组件都算控件的领地），由 gestureWatch 自己判。
        int cur = pager == null ? -1 : pager.getCurrentItem();
        if (cur == PAGE_CAR) gestureWatch(ev);
        else { gsTwoFired = false; gsUpFired = false; }
        if (floatingPage(cur)) floatingTap(ev);
        return super.dispatchTouchEvent(ev);
    }

    /** O1 方控媒体键兜底：media 键被路由到前台窗口（launcher）时转 transportControls。 */
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (MediaKeyRouter.handle(event, this)) return true;
        return super.dispatchKeyEvent(event);
    }

    private void gestureWatch(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_POINTER_DOWN:
                if (!gsArmed) break;
                if (ev.getPointerCount() >= 2) {
                    gsId0 = ev.getPointerId(0);
                    gsId1 = ev.getPointerId(1);
                    int i0 = ev.findPointerIndex(gsId0), i1 = ev.findPointerIndex(gsId1);
                    if (i0 >= 0 && i1 >= 0) {
                        gsX0 = ev.getX(i0); gsY0 = ev.getY(i0);
                        gsX1 = ev.getX(i1); gsY1 = ev.getY(i1);
                        gsPinch0 = (float) Math.hypot(gsX1 - gsX0, gsY1 - gsY0);
                    }
                    gsTwoFired = false;
                }
                break;
            case MotionEvent.ACTION_MOVE:
                if (!gsArmed) break;
                if (!gsTwoFired && gsId0 >= 0 && gsId1 >= 0) {
                    int i0 = ev.findPointerIndex(gsId0), i1 = ev.findPointerIndex(gsId1);
                    if (i0 >= 0 && i1 >= 0 && ev.getPointerCount() >= 2) {
                        // 两根手指都下滑超过 130px 才算：单指误触第二指点一下不算
                        // 捏合缩放时手指常整体下坠：间距变化大就当捏合，不熄屏
                        float d0 = ev.getY(i0) - gsY0, d1 = ev.getY(i1) - gsY1;
                        float pinch = (float) Math.hypot(
                                ev.getX(i1) - ev.getX(i0), ev.getY(i1) - ev.getY(i0));
                        boolean pinching = Math.abs(pinch - gsPinch0) > 60f;
                        if (d0 > 130f && d1 > 130f && !pinching) {
                            gsTwoFired = true;
                            lockScreen();
                        }
                    }
                }
                break;
            case MotionEvent.ACTION_DOWN:
                gsId0 = -1; gsId1 = -1; gsPinch0 = -1f;
                gsSx = ev.getX(); gsSy = ev.getY();
                gsSt = SystemClock.elapsedRealtime();
                gsUpFired = false;
                // 事件坐标是窗口坐标，换到驻车页本地坐标再判命中（页面可能不在窗口原点）
                int[] loc = new int[2];
                if (carPage != null) carPage.getLocationInWindow(loc);
                gsArmed = carPage != null
                        && carPage.blankAt(ev.getX() - loc[0], ev.getY() - loc[1]);
                break;
            case MotionEvent.ACTION_UP:
                if (!gsArmed) break;
                if (!gsUpFired && SystemClock.elapsedRealtime() - gsSt < 420) {
                    float dy = ev.getY() - gsSy, dx = ev.getX() - gsSx;
                    // 快速上甩：竖向 160px+ 且横漂不超过竖程一半
                    if (dy < -160f && Math.abs(dx) < Math.abs(dy) * 0.5f) {
                        gsUpFired = true;
                        setPage(PAGE_MAIN, true);
                    }
                }
                break;
            default:
                break;
        }
    }

    /** 双指下滑熄屏：root input 按 POWER（屏幕亮→灭）。失败静默（无 root 车机）。 */
    private void lockScreen() {
        Toast.makeText(this, "熄屏", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try { Caps.exec("input keyevent KEYCODE_POWER"); } catch (Throwable ignore) { }
        }, "SeagullLock").start();
    }


    /** 翻页回调：单应用模式锁了翻页，万一被程序切走，这里兜底退回分屏。 */
    private void onPageChanged(int index) {
        // 悬浮桌面改造（页级联动）：悬浮窗只固定在主页画框当中 ——
        //  · 滑到驻车页/负一屏 → 收起（摘卡 + closemap），绝不溢出到别的页面；
        //  · 回主页 → 拉服务重挂 + 强制贴框（画布矩形刷新两拍，防翻页动画中尺寸未定）
        if (model != null && model.floatSlotsEnabled) {
            if (index == PAGE_MAIN) {
                FloatSlotsService.ensure(this);
                if (pip != null) pip.syncNow();
            } else {
                FloatSlotsService.leaveHome(this);
            }
        }
        if (index != PAGE_MAIN && pip != null && pip.isSingle()) {
            pip.showSplit();
            enableSwipe(true);
            setDockCollapsed(false);
        }
        // 批次 J：负一屏可见时才跑开关状态轮询（2s tick 在 setActive 里控）
        if (negPage != null) negPage.setActive(index == PAGE_NEG);
        // 批次 C：驻车页同理 —— 不可见不订阅心跳、不取数
        if (carPage != null) carPage.setActive(index == PAGE_CAR);
        // 批次 C8：换页 = 底栏回到该页的默认形态；点出来的那一会儿不跨页留痕
        ui.removeCallbacks(dockHide);
        dockPeek = false;
        applyDockY(180);
    }

    /* ---------------- 批次 BB：导航栏收起 / 唤出 ---------------- */

    /**
     * 收起 / 唤出底部导航栏（完整形态：边距 + 滑动）。
     *
     * 收起 = 两件事：① 导航栏滑出屏外；② pager 的底边距（dockH）归零 ——
     * 画布跟着长高 → surfaceChanged → VD resize，应用窗口拿到整屏高度，
     * 这正是「进应用要满屏」的落点。回桌面（首页/其他）时反向展开。
     * 不依赖 pip.isSingle()：expandSlot 里先收导航栏后 showSingle，时序无关。
     * 批次 S：唯一调用方是回桌面的展开路径（收起侧随键条一起下线）。
     */
    private void setDockCollapsed(boolean hide) {
        if (pager == null) return;
        dockCollapsed = hide;
        // 批次 B1：轴向化 —— 底栏改 bottomMargin、侧栏改左/右边距，都让画布
        // 变大/回落 → surfaceChanged → VD resize，应用窗口拿到整屏，落点不变
        FrameLayout.LayoutParams plp = (FrameLayout.LayoutParams) pager.getLayoutParams();
        boolean side = dockSide();
        int wantV = (!side && !hide) ? dockH() : 0;
        int wantS = (side && !hide) ? dockSideW() : 0;
        int changed = 0;
        if (plp.bottomMargin != wantV) { plp.bottomMargin = wantV; changed++; }
        if (side) {
            if (model.dockPos == LauncherModel.DockPos.LEFT) {
                if (plp.leftMargin != wantS) { plp.leftMargin = wantS; changed++; }
            } else if (plp.rightMargin != wantS) { plp.rightMargin = wantS; changed++; }
        }
        if (changed > 0) pager.setLayoutParams(plp);
        if (dock == null) return;   // 批次 B1：HIDDEN 没有可收放的栏
        dock.setVisibility(View.VISIBLE);
        applyDockY(180);
    }

    /**
     * 这一页是不是「浮在壁纸上、把底栏让给画面」的那类页：批次 C17 起只剩驻车页
     * （原纯壁纸页已并入其中）。
     */
    private boolean floatingPage(int cur) {
        return cur == PAGE_CAR;
    }

    /** 当前正对着用户的是不是那一页（换页之外的场合用，比如整树重建后归位）。 */
    private boolean onFloatingPage() {
        return pager != null && floatingPage(pager.getCurrentItem());
    }

    /**
     * 底栏纵向位置的唯一出口。两个来源各管一半，取「该藏的那一个」：
     *   · dockCollapsed —— 批次 BB 的整栏收起，配合边距把画布拉满，是真布局变化；
     *   · 批次 C8 壁纸页 / C14 驻车页 —— 用户没点出来时藏起来，纯 translationY。
     * 收在一个出口是为了谁改底栏位置都不会把另一个的状态覆盖掉（两个 setter
     * 各写各的 translationY，迟早互相打脸）。
     */
    private void applyDockY(int durMs) {
        if (dock == null) return;
        boolean hide = CarHomeCfg.dockHidden(dockCollapsed, onFloatingPage(),
                model != null && model.wallDockHideByDefault, dockPeek);
        if (dockSide()) {
            // 批次 B1：侧栏沿 X 轴滑出/滑回（左栏向左、右栏向右）
            float tx = model.dockPos == LauncherModel.DockPos.LEFT
                    ? (hide ? -(dockSideW() + dp(12)) : 0f)
                    : (hide ? (dockSideW() + dp(12)) : 0f);
            if (Math.abs(dock.getTranslationX() - tx) < 1f) return;
            if (durMs <= 0) dock.setTranslationX(tx);
            else dock.animate().translationX(tx).setDuration(durMs).start();
        } else {
            float ty = hide ? dockH() + dp(12) : 0f;
            if (Math.abs(dock.getTranslationY() - ty) < 1f) return;
            if (durMs <= 0) dock.setTranslationY(ty);
            else dock.animate().translationY(ty).setDuration(durMs).start();
        }
    }

    /**
     * 悬浮页上的一次轻点 = 把底栏露出来，N 毫秒后自己收回去（批次 C8 建，C14 起驻车页同一条）。
     * 只认「按下没挪动」的抬手：横向翻页、双指熄屏、捏合缩放都不算（那些手势
     * 有自己的去处，底栏跟着闪一下是干扰）。驻车页里点在地图预览窗上那一下也是同一口径
     * —— 那一按同时会跳主页，回来时 dockPeek 已被 onPageChanged 归零，不会留下半截底栏。
     */
    private void floatingTap(MotionEvent ev) {
        int a = ev.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            tapX = ev.getX(); tapY = ev.getY();
            tapTrack = ev.getPointerCount() == 1;
            return;
        }
        if (a == MotionEvent.ACTION_POINTER_DOWN) { tapTrack = false; return; }
        if (a != MotionEvent.ACTION_UP || !tapTrack) return;
        tapTrack = false;
        if (Math.abs(ev.getX() - tapX) > dp(TAP_SLOP_DP)
                || Math.abs(ev.getY() - tapY) > dp(TAP_SLOP_DP)) return;
        if (dock == null || model == null || !model.wallDockHideByDefault) return;
        ui.removeCallbacks(dockHide);
        dockPeek = true;
        applyDockY(180);
        // 0 = 不自动收起（CarHomeCfg.hideMs 放行 0，设置里那项就叫「一直不收」）
        if (model.wallDockHideMs > 0) ui.postDelayed(dockHide, model.wallDockHideMs);
    }

    /* ------------------------- AppGridPage.Host ------------------------- */

    @Override public void onOpenApp(String pkg, int slot) {
        if (pkg == null || pkg.isEmpty()) return;
        // 悬浮桌面改造：悬浮应用槽模式 → 选应用 = 绑悬浮槽（SlotCard 悬浮承载）。
        // 不走虚拟屏部署、不看适配名单 —— 槽卡自绘，任何应用都能悬浮。
        // 放在 PipAdapted 闸门之前：这是「选了应用不悬浮」的根因闸门。
        if (model != null && model.floatSlotsEnabled) {
            bindFloatSlot(slot == 2 ? 2 : 1, pkg);
            setPage(PAGE_MAIN, true);
            enableSwipe(false);
            return;
        }
        // 批次 B2「未适配应用跳出桌面」：不进 PipAdapted 名单的应用绝不挂画布/
        // 落槽 —— 直接全屏启动（桌面退后台）。应用页单击、长按选槽、音乐组件
        // 点按（openPlayingInPip）全部汇聚到这一处，闸门统一。
        if (!PipAdapted.isAdapted(pkg)) {
            TaskEngine.launchPublic(this, pkg);
            Toast.makeText(this, "该应用未适配画中画，已全屏打开", Toast.LENGTH_SHORT).show();
            return;
        }
        int s = slot == 1 ? 1 : 2;
        PipBoard.savePkg(this, s, pkg);
        setPage(PAGE_MAIN, true);
        enableSwipe(false);
        if (pip != null) {
            // 铺满内容区 = 「切到具体软件界面」；批次 S：导航栏保持常显（统一底栏）
            pip.showSingle(s);
            pip.deploySlotPublic(s);
            pip.focusSlot(s);
        }
    }

    /**
     * 悬浮桌面改造：把应用绑到悬浮槽 —— 槽位落档 + 悬浮槽服务重载 + 画布绑定同步。
     * 悬浮窗权限缺失时直接带用户去授权引导（选了应用却毫无反应是最差体验）。
     */
    private void bindFloatSlot(int slot, String pkg) {
        try {
            PipBoard.savePkg(this, slot, pkg);   // 画布绑定同步（导航信源仲裁认 mirror_pkg）
            LauncherModel m = model != null ? model : new LauncherModel(this, false);
            if (slot == 1) m.slotPkg1 = pkg; else m.slotPkg2 = pkg;
            m.save();
            FloatSlotsService.reload(this);
            if (pip != null) pip.showSplit();    // 防旧单应用态遗留：画布回分屏预览
            if (!OverlayGate.canReally(this)) {
                toast("还差悬浮窗权限，正在打开授权引导");
                try {
                    startActivity(new Intent(this, OverlayPermissionActivity.class));
                } catch (Throwable ignored) {
                }
                return;
            }
            String label = pkg;
            try {
                label = String.valueOf(getPackageManager().getApplicationLabel(
                        getPackageManager().getApplicationInfo(pkg, 0)));
            } catch (Throwable ignored) {
            }
            toast(label + " 已悬浮（槽 " + slot + "）");
        } catch (Throwable t) {
            android.util.Log.w("SeagullHome", "悬浮槽绑定失败", t);
        }
    }

    /**
     * 音乐组件点按（批次 C16）：把正在出声的 app 送进画中画并铺满。
     *
     * 用户原话：「点击是进入播放器的画中画界面，不是什么本地音乐组件」。
     * 这里只认媒体会话里的包名 —— 也就是真的在播的那个 app（QQ音乐 / 网易云 / 落雪…），
     * 不碰本地曲库。槽位选择顺序：已经在某个槽上 → 就进那个槽；否则占一个空槽；
     * 两个槽都被别的 app 占着就什么都不做，只提示 —— 绝不为了放首歌把别人踹下去。
     */
    public void openPlayingInPip() {
        MediaListenerService.Snap s = MediaListenerService.snap();
        if (s == null || s.pkg == null || s.pkg.isEmpty()) {
            toast("没有正在播放的音乐");
            return;
        }
        String pkg = s.pkg;
        int slot = pkg.equals(PipBoard.loadPkg(this, 1)) ? 1
                : pkg.equals(PipBoard.loadPkg(this, 2)) ? 2 : 0;
        if (slot == 0) {
            if (PipBoard.loadPkg(this, 1).isEmpty()) slot = 1;
            else if (PipBoard.loadPkg(this, 2).isEmpty()) slot = 2;
        }
        if (slot == 0) {
            toast("画中画两个槽都占着，先长按槽位清一个");
            return;
        }
        onOpenApp(pkg, slot);   // 落盘 + 切主页 + 铺满 + 部署 + 焦点，一条路
    }

    @Override public void onPinApp(String pkg) {
        pinStatic(this, pkg);
        toast("已固定到底部 Dock");
    }

    @Override public void onSearch() {
        startActivity(new Intent(this, SearchActivity.class));
    }

    @Override public void onSettings() {
        startActivity(new Intent(this, SettingsHubActivity.class));
    }

    /** G2 场景一键：快捷栏 @scene: 点击入口。 */
    public void applyScene(String name) {
        LauncherModel.Scene s = model == null ? null : model.findScene(name);
        if (s == null) { toast("场景不存在，请重新选择"); return; }
        if (pip == null) return;
        pip.applyScene(s.pkgA, s.pkgB);
        toast("已应用场景：" + name);
    }

    /** H 批次：行车块定位授权回执 → 壁纸页重仲裁可见性并订阅更新。 */
    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        super.onRequestPermissionsResult(req, perms, results);
        if (req == LocationHelper.REQ_PERM && carPage != null) carPage.refreshGpsBlock();
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    /* ------------------------- 系统画中画（L2） ------------------------- */

    /** 进入系统原生画中画。全系统同时只允许一个 PiP 窗口。 */
    public void enterPip(View source) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        try {
            if (!getPackageManager().hasSystemFeature(
                    PackageManager.FEATURE_PICTURE_IN_PICTURE)) return;
            PictureInPictureParams.Builder b = new PictureInPictureParams.Builder();
            if (Build.VERSION.SDK_INT >= 26) {
                b.setAspectRatio(new android.util.Rational(16, 9));
            }
            if (source != null) {
                Rect r = new Rect();
                source.getGlobalVisibleRect(r);
                b.setSourceRectHint(r);
            }
            enterPictureInPictureMode(b.build());
        } catch (Throwable t) {
            android.util.Log.w("SeagullPip", "进画中画失败", t);
            toast("进画中画失败：" + t);
        }
    }

    @Override public void onPictureInPictureModeChanged(boolean inPip, Configuration cfg) {
        super.onPictureInPictureModeChanged(inPip, cfg);
        if (pager != null) pager.setVisibility(inPip ? View.GONE : View.VISIBLE);
        if (dock != null) dock.setVisibility(inPip ? View.GONE : View.VISIBLE);
        if (island != null) {
            island.setVisibility(inPip || model == null || !model.islandEnabled
                    ? View.GONE : View.VISIBLE);
        }
        if (deck != null) deck.setForcedHidden(inPip);
        if (pipBox != null) pipBox.setVisibility(inPip ? View.VISIBLE : View.GONE);
    }

    @Override public void onUserLeaveHint() {
        super.onUserLeaveHint();
        // 用户按 Home 离开桌面时自动进系统画中画（历史 LSPosed 路线已拆除，
        // 目标应用不再被 hook 进 PiP；桌面自身精简 PiP 视图保留）。
        enterPip(null);
        // 悬浮桌面改造：离开桌面收起悬浮窗（桌面级保险，不依赖无障碍事件）
        FloatSlotsService.leaveHome(this);
    }

    /* ------------------------- 兼容静态 API ------------------------- */

    /** 应用条目（被 AppListActivity / MirrorActivity / RootPanelActivity / VirtualDisplayActivity 复用）。 */
    public static class AppEntry {
        public final String label;
        public final String pkg;
        public final Drawable icon;
        AppEntry(String label, String pkg, Drawable icon) {
            this.label = label; this.pkg = pkg; this.icon = icon;
        }
    }

    /**
     * 审计 M6：应用列表进程级缓存。queryIntentActivities + 每个应用
     * loadLabel/loadIcon 在低端车机上一次几百毫秒 —— 桌面重建、AppListActivity、
     * VirtualDisplayActivity、PipBoard 抽屉反复全量重拉。缓存 + 20s TTL，
     * 装卸/更新广播即时失效。
     */
    private static volatile List<AppEntry> APPS_CACHE;
    private static volatile long APPS_CACHE_AT;
    private static final long APPS_TTL_MS = 20_000;

    /** 装卸应用后调（包广播 receiver 已挂），下次 loadApps 全量重扫。 */
    public static void invalidateAppsCache() { APPS_CACHE = null; }

    /** 静态加载器：调用方必须传 Context（未 attach 的 Activity 实例会 NPE 炸进程）。 */
    public static List<AppEntry> loadApps(Context ctx) {
        List<AppEntry> hit = APPS_CACHE;
        if (hit != null && System.currentTimeMillis() - APPS_CACHE_AT < APPS_TTL_MS) {
            return new ArrayList<>(hit);   // 拷贝出去：调用方改列表不动缓存
        }
        PackageManager pm = ctx.getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<android.content.pm.ResolveInfo> ris;
        try {
            ris = pm.queryIntentActivities(main, 0);
        } catch (Throwable t) {
            android.util.Log.w("SeagullApps", "queryIntentActivities 失败", t);
            return new ArrayList<>();
        }
        List<AppEntry> list = new ArrayList<>();
        if (ris == null) return list;
        String self = ctx.getPackageName();
        for (android.content.pm.ResolveInfo ri : ris) {
            if (ri == null || ri.activityInfo == null) continue;
            ApplicationInfo ai = ri.activityInfo.applicationInfo;
            if (ai == null || self.equals(ai.packageName)) continue;
            try {
                list.add(new AppEntry(String.valueOf(ai.loadLabel(pm)), ai.packageName,
                        ai.loadIcon(pm)));
            } catch (Throwable ignore) {}
        }
        Collections.sort(list, new Comparator<AppEntry>() {
            @Override public int compare(AppEntry a, AppEntry b) {
                return a.label.compareToIgnoreCase(b.label);
            }
        });
        APPS_CACHE = list;
        APPS_CACHE_AT = System.currentTimeMillis();
        return new ArrayList<>(list);
    }

    public void launch(String pkg) {
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
            if (i == null) return;
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            startActivity(i);
        } catch (Throwable ignore) {}
    }

    /** 静态入口：供其他 Activity 把应用固定到 Dock（走新的 LauncherModel，key = pkg/cls）。 */
    public static void pinStatic(Context ctx, String pkg) {
        try {
            LauncherModel m = new LauncherModel(ctx);
            for (LauncherModel.App a : m.allApps) {
                if (a.pkg.equals(pkg)) {
                    if (!m.dock.contains(a.key())) {
                        m.dock.add(a.key());
                        m.save();
                    }
                    return;
                }
            }
        } catch (Throwable t) {
            android.util.Log.w("SeagullHome", "pinStatic 失败", t);
        }
    }
}
