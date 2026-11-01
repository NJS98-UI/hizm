# 海鸥桌面免 Root 悬浮桌面改造方案（自闭极简桌面路线）

> 依据：自闭极简桌面 9.99-ac590-r783（com.cartech.desktop，targetSdk 28）完整反编译源码
> （`/tmp/rev/out-r783`，jadx 产物，2076 个 java 文件，核心包 130+ 类全部过了一遍）。
> 对照目标：海鸥桌面 /workspace/seagull-desktop（com.seagull.carlauncher，minSdk 29 / targetSdk 33）。
> 状态：**方案，未动码**。批准后按第 7 节分阶段实施。

---

## 0. 一句话结论

自闭桌面证明了一件事：**车机上的"悬浮桌面"不需要 root、不需要虚拟屏、不需要注入**。
它只靠三样东西：

1. `SYSTEM_ALERT_WINDOW`（appops 24 号 op）+ `TYPE_APPLICATION_OVERLAY(2038)` 自绘窗口；
2. 一条无障碍服务（前台判定 + 全局键 + 后台拉起豁免）；
3. 高德车机版的**标准广播协议**（`AUTONAVI_STANDARD_BROADCAST_*`）直接喂数据、
   甚至用 `com.autonavi.plus.showmap/closemap` 广播**指挥高德把地图窗开到指定矩形**。

海鸥现有画中画链路（PiP + 私有虚拟屏 + MediaProjection + root 搬应用 + TouchForward 注入）
在这条路线下可以整体退役为可选增强。

---

## 1. 自闭桌面机制全解（反编译事实，带行号）

### 1.1 窗口类型层 —— OverlayWin / LayerPlan / WinProbe

| 事实 | 位置 |
|---|---|
| `overlayType()` = SDK≥26 ? **2038** : 2003 | [OverlayWin.java](file:///tmp/rev/out-r783/sources/com/cartech/desktop/OverlayWin.java) L32-34, L51-53 |
| 权限自查 `allowed()` = `Settings.canDrawOverlays` | OverlayWin L63-77 |
| **探针** `probe()`：真 addView 一个 1×1 窗（flags=24）再 removeViewImmediate，`Throwable`=没权限 | OverlayWin L105-125 |
| `canReally()` = allowed && probe，负结果缓存 2.5s（`NEG_REPROBE_MS`） | OverlayWin L21, L83-103 |
| 抬层 `lift(Window)` = `window.setType(overlayType())`，Dialog 抬层后登记进 LIFTED 列表 | OverlayWin L127-163 |
| 弹框安全路径 `show(Dialog)`：抬层→show→**700ms 后 verifyNow 查 decor 真可见**→失败降 TYPE_APPLICATION(2) 重弹 | OverlayWin L238-314 |
| 系统选择器（桌面选择器等）弹出前 `hideAllForSystemUi()` 把自家抬层框全藏，回来 `restoreAfterSystemUi()` 弹回 | OverlayWin L165-221 |
| 引导页 `openOverlayPermissionPage()` = `ACTION_MANAGE_OVERLAY_PERMISSION` + `package:` uri | OverlayWin L357-369 |
| 层级认知表：2038 与地图同层"后加的在上"；2010 系统错误层压得住地图；2006 不可触摸但层高；2003 安卓8以下压不住 → `needYieldMap()` 决定要不要让地图让位 | [LayerPlan.java](file:///tmp/rev/out-r783/sources/com/cartech/desktop/LayerPlan.java) L16-51 |
| 体检 `report()`：系统版本 / canDrawOverlays / **AppOps 24 号 op `checkOpNoThrow("android:system_alert_window", uid, pkg)`** / probe 结果 / 抬层类型 / 是否默认桌面 / 最近 14 条失败记录 | [WinProbe.java](file:///tmp/rev/out-r783/sources/com/cartech/desktop/WinProbe.java) L24-132 |
| `noteFail()`：窗口失败 → 环形队列(14 条) + CrashLog.crumb + blackBox | WinProbe L134-186 |
| `verifySoon(dialog, 700ms)`：show 之后验证真的画出来了，没画出来走降级 | WinProbe L211-250 |

### 1.2 各悬浮窗实例的 type/flags 值谱（全部用 overlayType()=2038）

| 窗口 | LayoutParams | flags 含义 | 位置 |
|---|---|---|---|
| 导航 HUD | `(WRAP,WRAP, 2038, flags(), TRANSLUCENT)`，gravity=START\|TOP | 可拖=**296**（NOT_FOCUSABLE+NOT_TOUCH_MODAL+LAYOUT_IN_SCREEN）；锁定/穿透=**312**（+NOT_TOUCHABLE） | [AmapHud.java](file:///tmp/rev/out-r783/sources/com/cartech/desktop/AmapHud.java) L482-487, L540-542 |
| 悬浮歌词（降级链） | `(屏宽,WRAP, candidates[i], 16777512, TRANSLUCENT)` | 16777512 = HARDWARE_ACCELERATED+NOT_FOCUSABLE+NOT_TOUCH_MODAL+LAYOUT_IN_SCREEN；候选链 = API≥26 ? **{2038, 2010}** : {2006, 2003, 2010}，逐个 addView 直到成功 | [FloatLyric.java](file:///tmp/rev/out-r783/sources/com/cartech/desktop/FloatLyric.java) L457-537 |
| 锁定切换 | `lp.flags \|= 16`（NOT_TOUCHABLE）/ `&= -17` 解锁 | 拖动模式临时可摸 | FloatLyric L553-560 |
| 回桌面小按钮 | `(WRAP,WRAP, 2038, 520, TRANSLUCENT)` | LAYOUT_NO_LIMITS+NOT_FOCUSABLE；拖拽记忆 + **400/1600/3200ms 三次重贴自愈（bump）** | [FloatHomeChip.java](file:///tmp/rev/out-r783/sources/com/cartech/desktop/FloatHomeChip.java) L87-122, L129-146 |
| 顶部遮盖条 | `(w,h, 2038, 536, TRANSLUCENT)` | NOT_FOCUSABLE+LAYOUT_IN_SCREEN+LAYOUT_NO_LIMITS；盖原车顶部图标 | [TopCover.java](file:///tmp/rev/out-r783/sources/com/cartech/desktop/TopCover.java) L88-96 |
| 地图角遮罩 | `(w,h, 2038, 536, TRANSLUCENT)`，抬高=remove+add | 同上 | [MapCornerMask.java](file:///tmp/rev/out-r783/sources/com/cartech/desktop/MapCornerMask.java) L99-104, L201-204 |
| 透传提示条 | `(WRAP,WRAP, 2038, 280, TRANSLUCENT)` | NOT_FOCUSABLE+NOT_TOUCHABLE+LAYOUT_IN_SCREEN（纯提示不可摸） | [StarSetup.java](file:///tmp/rev/out-r783/sources/com/cartech/desktop/StarSetup.java) L367-410 |
| 星环悬浮导航卡 | `(WRAP,WRAP, 2038, 40, TRANSLUCENT)` | NOT_FOCUSABLE+NOT_TOUCH_MODAL；拖拽/长按/点击 | [DeskActivity.java](file:///tmp/rev/out-r783/sources/com/car/desk/DeskActivity.java) L2041-2185 |
| probe 探针 | `(1,1, 2038, 24, TRANSLUCENT)` | NOT_FOCUSABLE+NOT_TOUCHABLE | OverlayWin L115 |

**要点：自闭桌面所有悬浮窗都是同一个 type（2038），差异只在 flags 三档（可交互 296 / 穿透 312+ / 透传 280）和 z 序管理。**

### 1.3 HUD 生命周期与"压地图"

- `show()`：build → addView → post 里 `fitToContent` + clamp 位置 → `AmapNav.startPull` → refresh（AmapHud L469-538）。
- `raise()`：**removeView + addView 原参数重挂**，用来在高德地图窗回前台后把 HUD 重新压上去；`onRaised` 回调 + `raiseIfShowing()` 给外部调用（AmapHud L457-463, L581-593）。
- `setSuspended(true)`：高德路口放大图出现时 HUD 暂藏，"给路口放大图让位，地图不动"（AmapHud L544-563）。
- `hide()`：removeView + `AmapNav.stopPull()`（AmapHud L565-579）。
- `apply()`：配置变更 = hide→show 重建（AmapHud L430-445）。

### 1.4 高德数据协议 —— AmapNav（免 root 拿导航数据的正路）

- **收**：`AUTONAVI_STANDARD_BROADCAST_SEND` + 9 个 WIDGET_ACTION
  （`AUTO_GUIDE_INFO_FOR_INTERNAL_WIDGET`、`AUTO_STATUS_FOR_INTERNAL_WIDGET`、
  `com.autonavi.amapauto.AUTO_WIDGET_UPDATE_{ROAD_NAME_INFO,SILENCE_ROADNAME_INFO,GPS_INFO,CAR_DIRECTION,CAMERA_INFO,TRAFFIC_LIGHT_INFO,CRUISE_TRAFFIC_LIGHT_INFO}`）
  （[AmapNav.java](file:///tmp/rev/out-r783/sources/com/cartech/desktop/AmapNav.java) L34-50）。
- **KEY_TYPE 分发表**（AmapNav L456-496）：10001 导航引导 / 10019 状态+昼夜 / 10030 城市 /
  12011 高速出口 / 60021 / 60073 红绿灯 / 13011 TMC 路况 / 13012 车道；
  无 KEY_TYPE 时按 extras key 嗅探（lane/light/road/camera）。
- **主动问**：发 `AUTONAVI_STANDARD_BROADCAST_RECV` + `KEY_TYPE` + `SOURCE_APP`，
  可 `setPackage(targetPkg)` 定向（AmapNav L1431-1451）；
  轮询 ask {10062 车道, 60073 红绿灯, 13011 路况} 每 6s，12011 出口每 30s（L1371-1397）。
  **海鸥已有同协议客户端（AmapProtocolClient/AmapNavClient/NavCard），此层基本免改造。**

### 1.5 指挥高德开窗 —— DualFloat（最接近"免 root 悬浮地图"的一招）

- 动作广播：`com.autonavi.plus.showmap` / `com.autonavi.plus.closemap`
  （[DualFloat.java](file:///tmp/rev/out-r783/sources/com/cartech/desktop/DualFloat.java) L34-41）。
- `pushBoth(sp, rect1, rect2, sink)`：给两个槽位各发一次 `send(pkg, showAction, x, y, w, h)`，
  被关掉的槽发 closemap（L135-150）；可摆的包 = `com.autonavi.amapauto` / `cn.kuwo.*`（L125-133）。
- 也就是说：**高德车机版自带"把地图窗开到任意矩形"的广播接口**，自闭桌面用它把地图嵌进
  桌面布局（还能左右分屏、调权重、交换槽位），全程免 root。这是海鸥"地图悬浮卡"的最优解。

### 1.6 无障碍三件套（免 root 的前台判定 + 全局键 + 后台拉起）

- **KeyMapA11y**（主进程，[KeyMapA11y.java](file:///tmp/rev/out-r783/sources/com/cartech/desktop/KeyMapA11y.java)）：
  - `onAccessibilityEvent`：`TYPE_WINDOW_STATE_CHANGED(32)` → `foregroundPackage` 静态 volatile —— 全 App 的前台判定来源（L184-196）；
  - `onKeyEvent` → KeyMapEngine 方控键映射（L199-208）；
  - `performBack/Home` = `performGlobalAction(1/2)`（L93-103, L160-170）；
  - `clickAt(x,y)` = `dispatchGesture`（L69-91）；
  - `dispatchMediaKey` = AudioManager + MEDIA_BUTTON 广播双通道（L105-158）；
  - 状态检测 `isEnabledInSettings()` 读 `Settings.Secure.enabled_accessibility_services`（L35-54）；引导 `openSettings()`（L56-67）。
- **DotA11y**（:star 进程，[DotA11y.java](file:///tmp/rev/out-r783/sources/com/car/desk/DotA11y.java)）：
  - `back/home/recents()` + **`launch(Intent)`：无障碍服务上下文里 startActivity，带后台启动豁免**（L86-99）—— 这是免 root 后台拉起第三方 App 的合法通道；
  - `enabled()` 同样读 Secure 字符串（L40-57）。

### 1.7 免 root 拉起第三方 App —— AppLaunch 候选链

[AppLaunch.java](file:///tmp/rev/out-r783/sources/com/cartech/desktop/AppLaunch.java) L25-140，8 级候选逐个试：
`getLaunchIntentForPackage` → Leanback → LAUNCHER 查询前 2 → LEANBACK_LAUNCHER / CAR_LAUNCHER / CAR_MODE →
`bestActivityName`（类名启发式 welcome/splash/main/home/launcher/entry/start/index）→ main/home/player 导出 Activity →
匿名 `MAIN+package` → 已知类名表（酷我）→ 第一个 exported Activity。`start()` 统一加 NEW_TASK。

### 1.8 权限引导体系（SettingsDialog）—— 免 root 时的"说明书"

| 内容 | 位置 |
|---|---|
| 「ADB 命令」栏全套文案：`cmd notification allow_listener`（通知监听）、`appops set <pkg> SYSTEM_ALERT_WINDOW allow`（悬浮窗）、`REQUEST_INSTALL_PACKAGES`、`pm grant ACCESS_FINE_LOCATION/ACCESS_COARSE_LOCATION`、`POST_NOTIFICATIONS`、电池白名单 | [SettingsDialog.java](file:///tmp/rev/out-r783/sources/com/cartech/desktop/SettingsDialog.java) L4428-4458 |
| 通知监听 + 悬浮窗各自单独的命令复制入口 + 当前状态展示 | L4467-4537 |
| 定位 / 电池优化白名单 / 安装权限 / 老系统写法 / 关安装校验 / 验证命令（`appops get`） | L4538-4593 |
| 「权限」栏 GUI 引导：读状态 → 重新检查 → 去开启，顺序 **悬浮窗→通知→定位→存储** | L4683-4779 |
| 悬浮窗体检面板：`layerReport()` + `allowed()` + `probeCache()` + 刷新自检 + 打开权限页 | L2930-2989 |
| 设置对话框自己抬层：`canReally()` → `window.setType(overlayType())`，让设置弹在别的 App 上面 | L1045-1064 |
| 无障碍引导：`isConnected()` / `isEnabledInSettings()` 三态展示 → `openSettings()` | L5270-5305 |
| 车机特殊：倒车/360 摄像头工作时收地图开关、车辆属性快照、摄像头占用探测 | L3311-3333 |

### 1.9 保活自愈体系

- [CrashLog.java](file:///tmp/rev/out-r783/sources/com/cartech/desktop/CrashLog.java) L74-135：默认 `UncaughtExceptionHandler` + `crumb()` 面包屑环形文件日志 + `blackBox()` 多文件黑匣子 + `export()`。
- [BootKick.java](file:///tmp/rev/out-r783/sources/com/cartech/desktop/BootKick.java) L187, L557-580：`kick()` / `bringBack()` 把被杀/崩溃后的桌面拉回。
- [RelaunchService.java](file:///tmp/rev/out-r783/sources/com/cartech/desktop/RelaunchService.java) L23-105：前台服务 + **fullScreenIntent 通知**，重启/升级后把桌面拉回前台。
- [UiWatchdog.java](file:///tmp/rev/out-r783/sources/com/cartech/desktop/UiWatchdog.java) L35-80：后台线程往主线程 post 心跳，>2s 迟到记一次卡顿。
- FloatHomeChip `bumpLater()`：挂窗后 400/1600/3200ms 三次 remove+add 重贴（防 ROM 偷拆窗）。
- BootReceiver：BOOT_COMPLETED → 按配置拉起（[BootReceiver.java](file:///tmp/rev/out-r783/sources/com/car/desk/BootReceiver.java) L8-21）。

### 1.10 车辆状态（CarStateWatch）

- 反射连 `android.car`，`getProperty(0x11400400 GEAR)` 读倒车挡（[CarStateWatch.java](file:///tmp/rev/out-r783/sources/com/cartech/desktop/CarStateWatch.java) L28-31, L208-235）；
- `CameraManager.registerAvailabilityCallback` 探测摄像头占用 → 360 全景开启时让地图让位（L390-487）；
- 属性清单快照 + 变化记录器（调试找"360 的信号"）。
- Manifest 声明 `android.car.permission.CAR_POWERTRAIN` 等 signature 级权限，车机上由系统预授权 —— **这条在无 root 普装场景拿不到，海鸥不依赖它**。

### 1.11 星环桌面（:star 独立进程）—— 参考价值

DeskActivity 是全屏 Activity 面板（edge-to-edge flags|=1792 + systemUiVisibility 5894，DeskActivity L521-550），
内嵌自定义 StatusBar 组件（L554-579），自带一个 overlayType 悬浮导航卡（L2041-2185），
返回动作走 `DotA11y.back()` 或 `sendKeyEvent(4)`（L2194-2218）。
**它证明"桌面 = 全屏 Activity + 若干 overlay 窗"的分层是成立的**，但海鸥本来就是 HOME 桌面，
不需要独立进程这个形态，星环只取它的悬浮导航卡和 DotA11y 模式。

---

## 2. 海鸥现状盘点（改造前）

| 模块 | 现状 | 免 root 路线下的命运 |
|---|---|---|
| 悬浮卡渲染 | PiP + 私有虚拟屏（[VirtualDisplayHost.java](file:///workspace/seagull-desktop/app/src/com/seagull/carlauncher/VirtualDisplayHost.java) L51-113）+ MediaProjection 镜像（[PipBoard.java](file:///workspace/seagull-desktop/app/src/com/seagull/cardeck/../carlauncher/PipBoard.java) L102-115 双槽） | **退役为可选增强**；卡片改由 overlay 窗口直接承载 |
| 应用上屏 | root `am start --display` / move-task（[RootOps.java](file:///workspace/seagull-desktop/app/src/com/seagull/carlauncher/RootOps.java) L117-206）+ 锚点 VdPipAnchorActivity | **退役**；改无障碍 `launch()` 豁免 + AppLaunch 候选链 |
| 触摸交互 | root 事件中继 / `input -d tap`（[TouchForward.java](file:///workspace/seagull-desktop/app/src/com/seagull/carlauncher/TouchForward.java) L12-34, L217-254） | **退役**；overlay 卡片本身可交互（flags 296），地图真画面走高德广播矩形后高德自己收触摸 |
| 授权 | 纯 root：`su appops set`（BallService L349-365, RootOps L49-50, `PROJECT_MEDIA` L84-88） | **改造重点**：加 probe 实测 + GUI 权限页 + ADB 命令引导（照抄自闭文案）；root 保留为"一键静默授权"快捷路径 |
| 无障碍 | KeyMapService 已有（FLAG_REQUEST_FILTER_KEY_EVENTS + dispatchGesture 注入） | 扩展：foregroundPackage 前台判定、performGlobalAction、`launch(Intent)` 后台拉起助手 |
| 高德数据 | AmapProtocolClient/AmapNavClient/NavCard 已对齐广播协议 | 直接复用；补 `com.autonavi.plus.showmap/closemap` 矩形指挥 |
| 悬浮基建 | BallService（悬浮球）、FloatLyricsService（悬浮歌词）已是 TYPE_APPLICATION_OVERLAY | 抽出公共 FloatGate/FloatHost 供新卡片复用 |
| 卡片 UI | PipCardDeck 四卡（导航/车速/车况/行程/相册，PipCardDeck L36-70, L123-149） | 布局与选择逻辑保留，宿主从 PiP 换成 overlay 窗口 |
| 日志/自愈 | 无 CrashLog 类，无 UI 心跳，挂窗后无 bump 自愈 | 新建（照抄自闭模式） |
| Manifest | SYSTEM_ALERT_WINDOW 已声明；targetSdk 33 | 无需加权限；注意 33 的后台启动限制比 28 严（见 §6） |

---

## 3. 改造后目标形态

```text
                     ┌────────────────────────────────────────────┐
                     │            海鸥桌面（HOME, 主进程）          │
                     │                                            │
  自闭桌面移植 ▶     │  OverlayGate  权限：canDrawOverlays+probe    │
                     │      │       GUI 权限页 + ADB 命令引导       │
                     │      ▼                                     │
                     │  FloatHost    统一 addView / raise / bump   │
                     │      │       type=2038, 降级链{2038,2010}    │
                     │      │       flags 三档: 296 / 312 / 280    │
                     │      ├──▶ 导航卡（NavCard, 数据=AmapNavClient）│
                     │      ├──▶ 车速/车况/行程/相册卡              │
                     │      ├──▶ 悬浮歌词 / 悬浮球（已有，收编）      │
                     │      └──▶ 地图真画面（二选一，见 §4）          │
                     │                                            │
                     │  KeyMapService（无障碍）                     │
                     │   ├ foregroundPackage 前台判定 → 卡片显隐     │
                     │   ├ performGlobalAction(BACK/HOME/RECENTS)  │
                     │   └ launch(Intent) 后台拉起 + AppLaunch 候选链│
                     └────────────────────────────────────────────┘
```

地图画面两条路（并存，开关切换）：

- **路 A（推荐主路）· 高德广播矩形**：发 `com.autonavi.plus.showmap` + 目标矩形，
  高德车机版自己把地图窗开到卡片位置，触摸、缩放、路况全部原生；进别的 App 前
  发 `closemap` 收回。零录屏、零注入、零虚拟屏。
- **路 B（兜底）· 镜像 overlay**：保留现有 MediaProjection 链，但把 SurfaceView
  挂进 overlay 窗口（不再进虚拟屏卡片），触摸靠高德协议/无障碍 dispatchGesture。
  路 A 不可用（高德版本不带 plus 广播）时启用。

---

## 4. 逐文件改造映射表

| 自闭桌面（参考） | 海鸥（新建/改造） | 内容 |
|---|---|---|
| OverlayWin.java | **新建** `OverlayGate.java` | overlayType()=2038（29 起恒定）、allowed()、probe() 1×1 实测、canReally() 2.5s 负缓存、lift()、verifySoon()、openOverlayPermissionPage() |
| WinProbe.java | **新建** `OverlayDiag.java` | report() 体检文本（含 AppOps 24 号 op 状态）、noteFail() 环形失败记录、verifyNow() |
| LayerPlan.java | 并入 OverlayGate | 降级链 {2038, 2010}；confidentAboveMap 简化（车机上 2010 仅作兜底） |
| （无） | **新建** `OverlayPermissionActivity.java` | 权限页：三态状态行 + 「去开启」+ 「ADB 命令」栏（照抄自闭 L4428-4593 文案，替换包名） |
| AmapHud.java 窗口部分 | **新建** `FloatHost.java` | 单例挂载点：addView/raise(remove+add)/bump(400/1600/3200ms)/hide；flags 三档选择器；位置记忆 |
| FloatHomeChip.java | 并入 FloatHost | 拖拽 + 贴边 + 位置持久化 + 触碰 slop |
| FloatLyric.java 降级链 | FloatHost 内部 | 逐 type 试 addView |
| AmapHud.java 元素渲染 | 改 `NavCard.java` 等四卡 | 卡片宿主从 PipCardDeck(PiP) 换成 FloatHost(overlay)；数据层不动 |
| DualFloat.java | **新建** `AmapMapDirect.java` | `showmap(x,y,w,h)` / `closemap()`；矩形跟随卡片位置；显隐门闸（前台判定/倒车） |
| DotA11y.java | 扩 `KeyMapService.java` | +`fgPackage`、+`launchGlobal(Intent)`、+`performBack/Home/Recents()` |
| AppLaunch.java | **新建** `AppLaunch.java`（8 级候选链） | 替换 TaskEngine.openPip 的 PiP 入口为普通启动（无障碍豁免） |
| CrashLog.java | **新建** `CrumbLog.java` | crumb 面包屑 + UncaughtExceptionHandler（海鸥现无此体系） |
| UiWatchdog.java | **新建**（可直接缩抄） | 主线程心跳 >2s 记卡顿 |
| FloatHomeChip.bumpLater | FloatHost 内部 | 挂窗后三次重贴自愈 |
| — | 改 `TaskEngine.java` openPip | 按开关路由：overlay 卡（新） / 旧 PiP（保留） |
| — | 改 `LauncherModel.java` | 新增 `overlayCardEnabled`、`mapCardMode(A/B)`、卡片位置等字段 |
| — | 改 `BallService.ensureAccess()` | root 不在时回落 GUI 引导（发广播打开 OverlayPermissionActivity），不再静默失败 |
| — | 退役清单 | RootOps.launchOnDisplay、VdPipAnchorActivity、TouchForward、VirtualDisplayHost 调用点降级为"路 B/调试用" |

---

## 5. 免 Root 授权矩阵（海鸥要引导的全部权限）

| 权限 | 用途 | 免 root 获取路径 | root 快捷路径（保留） |
|---|---|---|---|
| SYSTEM_ALERT_WINDOW | 一切悬浮卡 | GUI：`ACTION_MANAGE_OVERLAY_PERMISSION+package:`；ADB：`adb shell appops set com.seagull.carlauncher SYSTEM_ALERT_WINDOW allow`；验证：`adb shell appops get com.seagull.carlauncher SYSTEM_ALERT_WINDOW` | `su appops set … allow`（现有 BallService.ensureAccess） |
| 无障碍（BIND_ACCESSIBILITY_SERVICE） | 前台判定/全局键/后台拉起 | GUI：`ACTION_ACCESSIBILITY_SETTINGS`（用户手动开，无 ADB 正道） | `settings put secure enabled_accessibility_services …`（KeyMapService 现有做法） |
| 通知监听 | 媒体信息（已有） | GUI 跳转；ADB：`adb shell cmd notification allow_listener com.seagull.carlauncher` | 同左 |
| 定位 | 天气/车速 | `pm grant`（targetSdk 33 走运行时弹窗为主） | 同左 |
| MediaProjection（路 B 用） | 镜像兜底 | 系统录屏弹窗（用户点一次） | `appops set … PROJECT_MEDIA allow`（现有 RootOps L84-88） |

引导顺序照抄自闭：**悬浮窗 → 无障碍 → 通知 → 定位**，每项都给「状态行 + 去开启 + ADB 命令复制」三件套。

---

## 6. 风险与兼容

1. **targetSdk 33 的后台启动限制比自闭(28)严**：普通 `startActivity` 从后台会被拦。
   对策 = 无障碍服务上下文 `launch()`（自闭 DotA11y 已验证的豁免通道）+
   AppLaunch 候选链逐条试；HOME 桌面本身在前台时直接 startActivity 不受限。
2. **`com.autonavi.plus.showmap/closemap` 非公开 API**：自闭桌面用它操作高德车机版，
   海鸥目标车机的高德版本必须实测（先发 `closemap` 看地图是否收起）。不支持则走路 B。
3. **2010/2006 兜底层**在部分 ROM 被 AOSP 收紧，addView 可能仍抛异常 —— 降级链会自动
   落回 2038；若 2038 都失败（权限真没了），FloatHost 必须走 OverlayPermissionActivity 引导，不能静默。
4. **TYPE_APPLICATION_OVERLAY 与高德地图同层**：地图回前台后要 `raise()` 重挂
   （remove+add，自闭 AmapHud L581-593 已验证），并监听前台变化触发。
5. **flags 误用会摸不到/穿不透**：296（可交互）/312（穿透）/280（透传）三档照抄，
   拖拽时才临时解锁（`flags|=16` 切换）。
6. **车机上 `Settings.canDrawOverlays` 可能虚报**：必须以 probe 实测为准（自闭核心经验）。
7. **同任务栈抢焦点**：卡片仅显示时不给焦点（NOT_FOCUSABLE），点击动作改用
   PendingIntent/无障碍拉起，避免把用户正在用的 App 切到后台。

---

## 7. 分阶段实施（每阶段可独立验收）

| 阶段 | 内容 | 验收 |
|---|---|---|
| **P0 权限层** | 新建 OverlayGate + OverlayDiag + OverlayPermissionActivity；BallService.ensureAccess 无 root 回落 GUI；设置页加入口 | 无 root 装机 → 按引导开权限 → probe 通过；ADB 一条命令放行 → probe 通过 |
| **P1 窗口层** | 新建 FloatHost（addView/raise/bump/降级链/位置记忆）；悬浮球、悬浮歌词收编走 FloatHost | 悬浮球/歌词经 FloatHost 挂出；杀窗后 3.2s 内自愈 |
| **P2 卡片迁移** | PipCardDeck 四卡挂到 FloatHost；TaskEngine.openPip 加路由开关；保留旧 PiP 路径 | 桌面上四卡可拖拽/贴边/记忆位置；数据照常刷新 |
| **P3 地图画面** | 新建 AmapMapDirect（showmap/closemap+矩形）；开关切路 A；路 B=镜像 overlay 兜底 | 路 A：卡片矩形内高德原生地图可摸可导航；进 App 自动 closemap |
| **P4 前台判定+后台拉起** | KeyMapService 扩 foregroundPackage/launch/performGlobalAction；新建 AppLaunch 候选链；卡片显隐联前台 | 打开任意 App → 卡片按策略隐藏/保留；免 root 从卡片拉起第三方 App 成功 |
| **P5 保活自愈** | 新建 CrumbLog + UiWatchdog；BootKick 等价逻辑（海鸥已有开机自启则只补拉回）；卡片 bump | 崩溃有面包屑日志；主线程卡顿被记录；杀进程后桌面回得来 |
| **P6 收尾** | root/LSPosed 依赖降级为可选增强；RootOps/VdPipAnchor/TouchForward 归档进"调试面板"；文档更新 | 断 root、关 LSPosed 冷启整机跑通全部悬浮功能 |

---

## 8. 验收清单（最终形态）

- [ ] 全新无 root 车机：装 APK → 按 GUI/ADB 引导两条路都能把悬浮权限开起来（probe 实测通过）
- [ ] 导航/车速/车况/行程/相册五类悬浮卡免 root 常驻，可拖拽、贴边、位置记忆
- [ ] 地图卡路 A（广播矩形）成立：卡片内高德原生可交互；路 B（镜像）兜底可用
- [ ] 免 root 从悬浮卡拉起第三方 App（无障碍豁免通道）
- [ ] 方控键/返回/HOME/最近任务经无障碍全局动作生效
- [ ] 前台判定驱动卡片显隐（进 App 收起、回桌面展开）
- [ ] 杀进程/崩溃/重启后桌面与悬浮卡自愈回来；crumb 日志可导出
- [ ] 断 root、关 LSPosed 后以上全部仍成立；root 在位时仅多"静默授权"便利
