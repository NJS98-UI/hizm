# 海鸥悬浮桌面 · 开发文档

> 新桌面开发任务：原「海鸥桌面」（LSPosed 画中画方案）整体改造为**免 root 悬浮桌面**。
> 独立仓库，与原 /workspace/seagull-desktop 仓库完全隔离，代码永不回推原仓库。

- 包名：`com.seagull.floatdesktop`
- 应用名：海鸥悬浮桌面
- minSdk 29 / targetSdk 33
- 版本号：`1.0.<git 短哈希>`（人眼可核对构建来自哪个提交），versionCode = 构建时刻 unix 秒
- 方案设计文档：[OVERLAY-FLOAT-REFORM.md](OVERLAY-FLOAT-REFORM.md)（P0-P6 分阶段）

---

## 1. 架构总览

核心思想（自闭桌面哲学）：**不悬浮别人的画面，悬浮别人的数据；唯一例外是支持 showmap 协议的应用（高德车机版 / 星环注入版），用广播指挥它把真画面开进画框矩形。**

```
HomeActivity（桌面）
 ├─ PipBoard 画布 —— 两个画中画槽位矩形（SLOT_RECT），布局变化驱动悬浮窗贴框
 ├─ FloatSlotsService（前台服务，保活载体）
 │   ├─ SlotCard × 2 —— 每槽一张自绘卡（悬浮窗本体），经 FloatHost 挂出
 │   ├─ mount(slot, pkg) —— 绑定/重挂/贴框/showmap 发射
 │   └─ onForegroundChanged —— 回桌面重挂贴框 / 离开桌面收起
 ├─ FloatHost —— WindowManager 悬浮窗层（addView/raise/bump/flags/位置记忆）
 ├─ AmapMapDirect —— showmap/closemap 广播指挥 + floated ACK 接收
 ├─ RootGate —— 有 root 自动授权全部权限；无 root 走 GUI/ADB 引导
 ├─ OverlayGate —— 悬浮窗权限 probe 实测（1×1 addView）+ 负缓存 + 降级链
 ├─ AppLaunch —— 8 级候选链拉起任意应用（无障碍豁免通道优先）
 ├─ KeyMapService —— 无障碍服务：前台判定 fgPackage + launchGlobal 豁免启动
 ├─ TaskEngine —— 任务引擎，openPip 路由到悬浮槽
 └─ CrumbLog / UiWatchdog —— 崩溃黑匣 / 主线程心跳
```

### 关键模块职责

| 模块 | 职责 | 要点 |
|------|------|------|
| `OverlayGate` | 悬浮窗权限 | overlayType()=2038，降级 {2038,2010}；probe 1×1 实测；负缓存 2.5s/正缓存 10s |
| `RootGate` | root 自动授权 | GRANT_VER 版本号幂等；10 条授权命令（appops/pm grant/cmd notification/dumpsys whitelist）；无 root 直接 false |
| `FloatHost` | 悬浮窗层 | MODE_TAPPABLE(296)/MODE_THROUGH(312)/MODE_INDICATOR(280)；raise=remove+**跨帧**add；bump 400/1600/3200ms 自愈 |
| `SlotCard` | 槽卡 | 三型渲染（NAV/MEDIA/GENERIC）+ LIVEAPP 把手；单击拉起/×长按关槽/主体长按换应用；showmap 发射与 ACK 让位 |
| `FloatSlotsService` | 双槽服务 | 前台服务保活；rebuild/mount；前台联动（onForegroundChanged/hideForPicker/leaveHome） |
| `AmapMapDirect` | 真画面协议 | showmap(x,y,w,h,dpi) —— **w/h 是右下角坐标不是宽高**；ACK `cn.kuwo.plus.floated`；isCarAmap 前缀匹配 |
| `AppLaunch` | 后台拉起 | getLaunchIntent→Leanback→LAUNCHER 前2→CAR→类名启发式→exported 兜底 8 级 |
| `CrumbLog` | 黑匣 | 环形 60 条 + UncaughtExceptionHandler 落盘 files/crumb.log —— **修崩溃全靠它** |
| `UiWatchdog` | 心跳 | 1s 心跳迟到 >2s 记卡顿 |

---

## 2. 关键协议（反编译实锤）

### 2.1 showmap / closemap（真画面开窗）

```
Action:  com.autonavi.plus.showmap / com.autonavi.plus.closemap
目标:    setPackage(高德包名) —— 定向广播
Extras:  x, y  —— 矩形左上角（屏幕绝对坐标）
         w, h  —— ★右下角坐标★（x+w 才是宽度！不是宽高！）
         dpi   —— 屏幕密度
```

- 高德车机版收到后把原生地图窗开进指定矩形；closemap 收回恢复全屏
- **星环悬浮补丁注入器**（第三方重打包工具）给任意应用注入同一协议的监听：
  收到 showmap 把应用主界面根 View 摘出来挂进悬浮窗 ——「整个应用界面悬浮」
- 注入版成功悬浮后回 ACK 广播 `cn.kuwo.plus.floated` —— 海鸥收到后槽卡让位

### 2.2 高德包名（共存版陷阱）

| 包名 | 说明 |
|------|------|
| `com.autonavi.amapauto` | 标准车机版 |
| `com.autonavi.amapautoys` | 猴哥 9.5 **共存版**（改名重打包） |

- 只认 `amapauto` 精确包名 → 共存版永远收不到广播，地图永远不出来
- `isCarAmap()` 用前缀匹配 `com.autonavi.amapauto`，两个都覆盖

### 2.3 导航数据（自闭桌面线）

- `AmapNavClient` 服务绑定 + `AUTONAVI_STANDARD_BROADCAST_SEND` 广播（KEY_TYPE 分发表）
- 媒体数据 `Lyrics`：NotificationListener + MediaSession，1s 心跳

---

## 3. 构建指南

纯命令行构建（无 Gradle），脚本 [app/build.sh](../app/build.sh)：

```bash
# 沙盒/桌面环境
SEAGULL_SDK=/opt/asdk \
SEAGULL_JAVA_HOME=/root/.local/share/mise/installs/java/25 \
bash app/build.sh
# 产物：app/out/SeagullLauncher.apk
```

工具链（沙盒里都是现下载装的）：

| 工具 | 来源 |
|------|------|
| aapt2 / apksigner / zipalign | build-tools_r34-linux.zip（dl.google.com），解压到 /opt/asdk/build-tools/34.0.0 |
| d8 | **app/libs/r8.jar = r8 9.5.28**（dl.google.com/android/maven2），不要用自带 d8 8.2.2 |
| JDK | 25（javac --release 11） |
| android.jar | 工程自带 app/libs/android.jar（**裁剪版**，见踩坑 #2） |

签名：`app/keystore/seagull-release.keystore`（不进 git；密码环境变量 `SEAGULL_KS_PASS` > properties 文件 > 兜底默认）。**与原海鸥桌面签名不同，不能覆盖安装旧包。**

网络：沙盒直连失败时走代理 `HTTPS_PROXY=http://127.0.0.1:18080`。

---

## 4. 交互约定（当前版本）

| 操作 | 行为 |
|------|------|
| 单击槽卡/画布槽位 | 全屏打开绑定的应用 |
| 长按槽卡 600ms（按住不动） | 弹换应用选择器（画布弹层） |
| 长按槽卡右上角 × 600ms | 解绑关槽（防误触） |
| 绑定非高德应用 | **自动挂载**（用户定案 2026-11-01 二次修订，推翻「不自动拉起」）：拉起应用 → settle 2.2s → GLOBAL_ACTION_HOME 回桌面 → ensure 重挂 → showmap 悬浮。slotAutoMount 开关可关（关 = 旧行为 toast 提示手动开一次） |
| 冷启动 / 自更新 | BootReceiver 后 8s 起两槽串行自动挂载（每槽预算 6.5s），用户不再需要各点一次 |
| 拉伸画框改变大小 | 同矩形去重；尺寸真变化 → close→400ms→show 重建（注入版 resize 不会自己重排）+ 1.6/4/8s 三连自愈重申 |
| 回桌面 | 槽卡重挂贴框 + showmap 重发（应用开过一次就自动悬浮） |
| 打开「选择应用」弹层 | hideForPicker：先收悬浮窗防遮挡，关弹层恢复 |

---

## 5. 踩坑实录（全部真实发生，按主题归类）

### 5.1 构建链

1. **沙盒没有 Android SDK**：aapt2/apksigner/d8 全不在。修复：从 dl.google.com 下载 build-tools_r34-linux.zip 解压重排目录结构。
2. **工程 android.jar 是裁剪版**：没有 `AppOpsManager.OP_SYSTEM_ALERT_WINDOW` int 常量、没有 `Settings.Secure.ENABLED_NOTIFICATION_LISTENERS`。修复：全部改字符串形式 —— `checkOpNoThrow("android:system_alert_window",...)`、`getString(cr, "enabled_notification_listeners")`（自闭桌面 WinProbe 同款写法）。
3. **D8 8.2.2 NPE**：`Cannot invoke String.length() because <parameter1> is null`，定位到 JDK25 javac 产出的 class 旧 D8 解析不了。修复：**r8.jar 升 9.5.28**（app/libs/r8.jar）。注意 **maven central 没有 r8**（404），在 dl.google.com/android/maven2/com/android/tools/r8/ 的 maven-metadata.xml 里查版本。
4. **aapt2 link 报 assets 路径不存在**：拆 LSPosed 删了 assets/ 目录，build.sh 还在 `-A assets`。修复：目录存在才拼 `-A`。
5. **版本号写死导致「检查更新」永远已是最新**：versionName 必须 `1.0.<git短哈希>`，versionCode 用 unix 秒。

### 5.2 运行时崩溃（最贵的一课）

6. **同帧 remove+add 同一个 View → 闪退** ★最大的坑★
   现象：打开桌面秒退，`count24h=5`。
   crumb.log 实锤栈：`NullPointerException @ ViewRootImpl.performTraversals — View.getContext() on a null object reference`。
   根因：`FloatHost.raise()` 对同一 View 同一帧 `removeViewImmediate` 后立刻 `addView`，部分 ROM 上 ViewRootImpl 状态残留，下一帧 traversal 拿到 null context。
   修复：**raise 改跨帧重挂**（remove 后 postDelayed 60ms 再 addView），幂等可重入。
   教训：**悬浮窗的 remove→add 永远不要同帧；任何 raise 高频化之前先想这个坑。**
7. **渲染线程异常 = 必闪退**：onDraw 里任何未捕获异常（如 Path.op 在个别 ROM 抛）直接崩整个进程。修复：onDraw 全段 try 兜死，异常当没画过。

### 5.3 协议对齐

8. **showmap 的 w/h 是右下角坐标不是宽高**：当成宽高发 → 地图只开左上角一个点。反编译猴哥桌面 AmapFloatingCardController 逐字确认。
9. **共存版包名发错 = 地图永远不出来**：只发 `amapauto`，用户装的是 `amapautoys`。修复：前缀匹配 + 优先指挥槽位绑定的那个高德。
10. **注入版应用必须进程活着才响应 showmap**：重启车机后从没打开过的应用，payload 的 mainView=null，showmap 无效。修复：不自动拉起（用户嫌打扰），改「绑定后提示用户自己开一次，回桌面自动悬浮」——与高德使用习惯一致。
11. **showmap 同矩形去重防闪**：布局回调连发/重复挂载时反复指挥应用重定位 = 界面一闪一闪。只有矩形真变了才发；尺寸变化才 close→show 重建（注入版 resize 不会自己重排布局）。

### 5.4 悬浮窗与交互

12. **满框透明窗盖画布 = 交互全挡死**（两次翻车同根因）：给未挂真界面的槽挂满框透明窗，画布的点击/长按全失效。修复：未真画面时只挂小把手窗，满框只发生在真界面就位后（穿透档不挡触摸）。
13. **长按按住不动收不到 MOVE 事件**：onTouchEvent 里依赖 MOVE 判长按 = 手指不动永远不触发。修复：ACTION_DOWN 时 `postDelayed(600ms)` 计时器，MOVE 超 slop/UP/CANCEL 时 removeCallbacks。
14. **× 短按误触**：贴框后画布巨大，36dp 热区一碰就解绑丢槽。修复：关槽只认 × 长按 600ms，短按不动作。
15. **targetSdk 33 动态注册广播**：跨应用广播（发方是普通应用）必须 `Context.RECEIVER_EXPORTED`，否则 A13+ 按 NOT_EXPORTED 处理 = 静默失效。
16. **离开桌面收起依赖无障碍事件 = 事件丢了就不收**：桌面级保险 `HomeActivity.onUserLeaveHint` 直调 leaveHome()（不依赖无障碍），无障碍链做兜底。
17. **自动拉起应用的判定**：进桌面就拉应用太打扰（用户明确反对）。定案：用户自己开一次应用，回桌面 showmap 自动挂上。

### 5.5 工程纪律（血泪）

18. **补丁摞补丁会把状态机搞烂**：连续 6 版在「成功版」上叠把手/隐形/遮罩/自动拉起四层补丁互相打架，占位卡写「已悬浮」但真界面挂不出来。止损：**git checkout 回滚到唯一验证成功的版本，只保留崩溃修复，然后逐项重做、每项验收**。
19. **Edit 工具误匹配会静默破坏代码**：扩展 KeyMapService 时 old_string 匹配错位，方法体被并进别的方法产生 duplicate。纪律：**每次复杂 Edit 后 git diff 核对，编译不过先 diff 再猜。**
20. **数据模型字段语义要核实**：LauncherModel 构造第二参数=是否枚举应用（只读写档必须传 false，枚举很贵）。
22. **bump 自愈把让位态窗口重新压到应用界面上**：挂窗后 400/1600/3200ms 三次 raise 重挂，注入版应用刚把界面浮进画框就被重挂的卡撕一帧/压顶（用户实测：洛雪「卡片小组件和悬浮全界面一起显示」、长按换应用弹不出）。修复：FloatHost 加 IMMUNE 免疫集（setLive 让位时标记），bump/raise/跨帧重挂回调全部先查免疫；hideForPicker/leaveHome/onSlotClosed 统一 clearImmune()。**凡「重挂保活」类机制，必须给「应用真界面在位」状态让路。**
23. **isLiveApp 精确 equals 匹配断在 fork 包名**：洛雪改版包名 cn.toside.music.mobile 变体匹配不上 = 被当普通应用画大卡盖界面。改前缀 startsWith("cn.toside.music")。**名单匹配一律前缀化，fork/共存版是常态。**
24. **仿照2 悬浮 APK 协议普查（2026-11-01，dex strings 实锤）**：七星影仓 com.tianwei.qxyc / 汽水 com.luna.music.car / 影视仓 com.mygithub0.* / 儿歌多多 com.duoduo.child.storyhd / 网易云 com.netease.cloudmusic.iot 都是完整星环协议（showmap+floated ACK），走既有「满框卡→探测→ACK 让位」链路，**不进** isLiveApp 名单；QQ音乐车机 com.tencent.qqmusiccar 有 showmap 无 ACK 字符串（响应但可能不让位，真机验证）；百度车机飞屏版 com.baidu.naviauto 无广播协议（自悬浮），进名单出把手。注入版要自己挂 overlay → RootGate LIVE_APP_PKGS 同步扩充，GRANT_VER 2→3 触发重授权。
25. **「不自动拉起」定案被真实使用推翻（2026-11-01）**：每绑定一个应用都要「手动开一次」的摩擦在槽位多了之后不可接受，用户要求全自动。实现 SlotAutoMount（拉起→settle→GLOBAL_ACTION_HOME→重挂）+ mountAll 冷启动串行挂载。**新坑两个**：① LAST_MOUNTED 记账区分「新绑定」与「回桌面重挂」——不记账则每次回桌面 ensure 都会重新拉一遍应用；② 非开机路径加前台守卫（fgPackage 非桌面则跳过）——进程崩溃自动重启时用户正在别的应用里，硬拉等于劫持屏幕。
26. **拉伸 resize 会把注入版悬浮搞掉（网易云实测直接退出挂载）**：注入版悬浮态下收到新矩形不会自己重排布局，硬塞大矩形 = 界面崩掉。修复：让位态尺寸真变化时 close→400ms→show 重建，另加 1.6/4/8s 三连自愈重申（同矩形 show 对还浮着的版本无害幂等）。**凡「让位」状态机，都要配一条「掉挂自愈」路径，不能只靠应用自觉。**

---

## 8. 长按失灵专题（用户要求 1 的完整根因链）

「长按悬浮桌面选应用弹不出来」不是一个 bug，是三件事叠加：

1. **bump 重挂吃手指**：按住卡上 600ms 等长按计时器走完，中途 bump 的 raise 把窗摘 60ms——这根手指的 DOWN 事件随窗消失，MOVE/UP 永远不来，计时器成僵尸。
2. **僵尸计时器凭空弹选择器**：下一根手指任何 DOWN 都会重新 postDelayed，但旧计时器没人摘（ACTION_DOWN 只重置标志位不 removeCallbacks）——选择器可能在手指早已离开时弹出，还弹在「窗口已 detach」的死状态上。
3. **让位态窗口被重挂抢回触摸**：应用界面在位时卡转穿透档，bump 重挂又把它变回可交互层，应用界面收到的触摸被截胡。

修复组合拳：REBIND_CHECK 触发前校验 FloatHost.isAttached（僵尸不弹）；让位态 IMMUNE 免疫 bump/raise；重挂跨帧回调二次校验免疫。


---

## 5b. 自悬浮应用族扩展实录（LXNM / MD3Music，2026-11-01）

星环协议从「MeloX 一家」扩展成「应用族」——新增应用只需三处接入，全部收在 `AmapMapDirect`：

### 冻结穿透双通道（无 root 核心突破）
- 实测定律：HyperOS greezer 连 mediaPlayback FGS 进程都冻（pid 反复进 Frozen 名单），
  广播 showmap 直接 `Greezer Denial ... SKIPPED`；但 **binder 调用强制解冻**（THAW reason: check_binder）
- 主通道 = `startService`（带矩形 extras，x/y/w/h 猴哥右下角语义）→ 目标 app 的 exported
  服务 onStartCommand 里直接挂窗；广播降级为星环老注入版兼容通道
- ACK 关联不变：直投/广播都写 LAST_SHOW_PKG，回包靠「3 秒内最近 showmap 的包」认领

### 新应用接入清单（照抄即可）
1. 应用侧：`CarFloatHook.kt`（协议+摘窗）+ `CarFloatKeepService.kt`（FGS 载体+直投接收）+
   manifest 服务声明（action 自定义，如 `com.md3.carfloat.FLOAT`）+ MainActivity onCreate 调 install
2. 海鸥侧：`RootGate` 名单/前缀 + `AmapMapDirect.floatSvcAction` 包名族映射 + `SlotCard.isInjectApp`
3. Flutter 应用特有：FlutterView 摘窗后引擎 Surface 不自动重建——`detachFromFlutterEngine()`
   + `attachToFlutterEngine()` 强制重挂（悬浮与还原两条路径都要），否则黑屏

### 版本
- 应用侧版本随各自 fork tag（LXNM v1.8.87 / MD3Music v6.2.3+）
- 海鸥桌面：1.0.9fafa92 起

---

## 5c. 对照「自闭极简桌面」复盘（2026-11-02，悬浮架构收敛）

用户反馈三连（车机实战）：①频繁 root 授权弹窗 ②频繁触发挂载悬浮窗挡界面 ③激活锁失效还能挂。
反编译参考实现（`com.cartech.desktop`，targetSdk 28）逐条对照后落地：

### 参考实现的关键策略（zibi-out/jadx-a42）
1. **单 Activity 常驻**：悬浮调度全在 DeskActivity 内，无 Service 重建循环
2. **无障碍零监听**：`DotA11y.onAccessibilityEvent` 空实现——只当 back/home/recents/后台拉起豁免的扳机用
3. **showmap 防重**：`kuwoFloated + kuwoLastRect` 同矩形跳过（skip 日志限 3 条防刷屏）
4. **状态门**：`floatsSuppressed`（全屏 overlay 让位时 true，重发任务全部短路）+ `kuwoResendGen` 代际号（旧重发任务作废）
5. **离开桌面**：closemap 全槽收 + floatsSuppressed=true；**回桌面**：restoreMapIfBound 重置状态重挂
6. **root 零运行时调用**：仅安装期授权一次

### 海鸥的修复（对照清单逐项）
- F1 `slotAutoMount` 默认 **false**（频繁拉起的根源；设置页可开）
- F2 `onForegroundChanged` degraded 短路：未激活时悬浮联动整体静默
- F3 `Caps.execMulti`：grantAll 9+N 条命令合并**单次 su 会话**（之前每条一个会话 = KSU 弹窗轰炸）
- F4 show 出口拦截（上轮）+ reload 失效即收起（上轮）——degraded 全链静默闭环

### 悬浮槽架构下 License 门的迁位记录
旧架构门在 `deploySlot()` 第二行；悬浮改造后 `floatMode()` 第一行 return 导致门被短路。
现收口三层：绑定拒（FloatSlotsService）→ 开机跳过（SlotAutoMount）→ **show 唯一出口拦截**
（AmapMapDirect.show 首行）+ reload 失效即收起。反向验证：degraded 时「showmap 拦截×4 + 窗口=0」。

---

## 6. 已知限制

- **应用真界面窗口四角是直角**：窗口归应用自己开，广播只能指挥位置/大小，指挥不了形状。圆角只能海鸥自己画的层做（应用窗改不了）。
- **showmap 协议依赖应用版本**：高德不同版本/注入器 payload 版本行为可能不同，真机是唯一裁判。
- **targetSdk 33 后台启动限制**：依赖无障碍豁免通道（KeyMapService.launchGlobal）；无障碍未开时 AppLaunch 候选链兜底，个别 ROM 可能拦截。
- **签名独立**：与原海鸥桌面签名不同，装新包前必须卸载旧包。

## 7. 真机待验清单

- [ ] 无 root：GUI/ADB 引导 probe 通过；有 root：授权幂等不重复弹
- [ ] 长按槽卡换应用弹层、× 长按解绑
- [ ] 高德真画面：绑共存版 amapautoys → 画框内原生地图、拉伸跟随、翻页收起、回桌面贴回
- [ ] 注入版应用：打开一次 → 回桌面界面悬浮进画框 → 拉伸后布局重建
- [ ] 杀进程自愈：前台服务/BootReceiver 重挂
- [ ] 闪退回归：反复进出应用/拉伸画框/来回切页（raise 跨帧修复后 count24h 应为 0）
