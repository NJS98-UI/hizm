# 开发日志（按批次）

每个批次 = 一个可交付的小主题。写法固定：**目标 → 改了什么 → 复盘（做对/做错/修正）→ 验证 → 遗留**。

构建与验证口径：

| 环节 | 方式 |
|---|---|
| 类型检查 | `bash /tmp/opencode/typecheck.sh`（只跑 javac，不出 APK） |
| APK 构建 | GitHub Actions：`.github/workflows/build-apk.yml`，复用 `app/build.sh` 七步链路 |
| 自检 | `app/selfcheck/*.java`，纯 java 直接跑，断言式 |

---

## 批次 XN8 — 全量代码复盘：摆设设置项接线 + 全库 bug 修复

### 目标

用户令：「全量复盘所有代码，找后台设置没有具体功能的、代码错误的、逻辑错误的，
找出所有错误。」四路并行审计（设置项交叉引用 / 核心大文件 / 中大文件 / 中小
文件+全库），产出后用户拍板：「这些设置没有接线，要接线，而不是删除掉。」

### 审计结论摘要

- **摆设设置项 10 项**（有 UI 有存档无任何业务消费点）：perf 性能档位 /
  compatMode 兼容模式 / bgKeep 后台保留 / releaseOnLock 锁屏释放 /
  pauseOnScreenOff 息屏暂停 / mediaCardLines 媒体卡片行数 / lyricBluetooth
  车载蓝牙歌词 / topInfoBar 顶部信息栏 / useAccessibility + useRootInput
  触摸通道开关。FEATURE-MATRIX 多处标 ✅ 与实际不符（如 11.19/11.20）。
- **P0×2**：①MirrorSlot root-TRUSTED 分支 finishDeploy 时 displayId 仍 -1
  （XN7 引入，主路部署必败，正是「TRUSTED 角色授予失败」真因之一）；
  ②NavInfoReceiver 用 RECEIVER_NOT_EXPORTED 注册，A13+ 上高德→海鸥导航
  广播全灭（NB2/NB4 通道静默失效）。
- **P1×10**：NAV_CLEAR 死分支（guard 只认 NAV_INFO）/ stop() 后台线程
  deliver(null) 直接 setVisibility（CalledFromWrongThreadException）/
  投影会话泄漏（activeCount 短路 + onProjectionStopped 不清 proj[]）/
  attachTo 缺 live 守卫（废板 120ms 补挂抢槽）/ HomeActivity.onCreate 主线
  程三条 su 链（ANR）/ 换肤泄漏旧 NavCard（NavInfoReceiver sink 不摘）/
  factoryReset 漏 10+ 字段 / MediaListenerService granted 快路径主线程 su +
  disallow/allow 重绑自激励循环 / ConfigPort 8KB 分块逐块 UTF-8 解码（中文
  跨块必 U+FFFD，导入静默损坏）/ Lyrics 落雪直连两参注册（A13+ 不导出）。
- **P2×20+**：sendRequest 死代码、rootBased 恒 false、锁纪律、可见性、
  TaskScan displayId 边界、KeyMapService 每按键 su fork、MusicLib fd 泄漏、
  CoverCache HashMap 裸奔、MirrorHost 墙钟节流、SelfTest 亮度还原失效等。

### 改了什么

**P0（2 处）**
1. MirrorSlot root-TRUSTED 分支补 `displayId` 赋值 + register + vdW/H/dpi
   （原提前 return 绕过了本地三路的公共段）。
2. NavInfoReceiver SDK≥33 改 `RECEIVER_EXPORTED`（发送方在高德进程，跨应用
   广播；对照 HookDiagnostics 正确写法）。NAV_CLEAR 分流前移，clear 分支复活。

**摆设设置项接线（用户指令：接线不删除）**
- useAccessibility/useRootInput/注入方式 → TouchForward 三通道裁决：
  rootInput=true 走守护进程中继→root 命令回退；false 走 KeyMapService 新注册
  的 AccessibilityInjector（dispatchGesture，onUnbind/onDestroy 摘除）。
  MirrorSlot/VdPipView 两处构造点注入 useRootInput。
- lyricBluetooth → 真蓝牙歌词：Lyrics.push 每句推给本地 MusicService 会话
  （WeakReference 桥 + 增量重建 baseMeta），写 METADATA_KEY_LYRICS（stub jar
  裁了该常量 → 反射取，AOSP 固定值兜底），蓝牙 AVRCP 转发到车机屏。
- mediaCardLines → DeskBlocks 两处 wantLines 的自动档上限（1-6），
  lyricLines 显式值仍优先。
- perf → HomeActivity.tick：LOW 档 30s→60s 降频 + 跳过画布自愈巡检
  （自愈交守护进程 BUMP 事件），MID/HIGH 原样。
- bgKeep → HomeActivity.onTrimMemory（≥RUNNING_LOW，30s 节流）→
  PipBoard.releaseCanvasSlots(keep) 断超额槽输出面（借出面不抢）。
- compatMode → PipBoard.canResize 直读设置，开了就跳过 frozen 判定全放行。
- releaseOnLock/pauseOnScreenOff → HomeActivity 新注册 SCREEN_OFF/ON/
  USER_PRESENT 广播 → PipBoard.onScreenOff/onScreenOn：息屏断输出面（VD 留）、
  锁屏连 VD 全拆；亮屏 800ms 后 redeployIfPossible 自愈重挂；锁屏拆掉的
  画布由 onResume 的 healHome/relaunchIfAbsent 按绑定重建。
- topInfoBar → 例外：渲染面在批次 AD 重构时整条删除，**无对象可接**——设置
  行降级为说明文字（字段按旧档兼容保留）。这是唯一一个没接线的，原因如上。
- P1-4 顺带修：NavCard.detach 补 NavInfoReceiver.removeSink（换肤泄漏链断根）。

**P1（其余）**
- AmapNavClient.stop() 的 deliver(null) 改 main.post；NavSource.fireChange
  拆出 fireChangeOnMain（后台调用点 ConfigPort 导入线程/CrashGuard 不再
  直接操作视图）。
- PipBoard 投影撤销回调清 proj[1]/proj[2]/projection；onDestroy 无条件
  stopProjections + PipProjectionService.stop（activeCount 短路删除）。
- attachTo 补 live 守卫（applySnapshotMode 同款）。
- HomeActivity.onCreate 三条 ensureAccess 链挪后台线程（seagull-su-grant）。
- factoryReset 补 pipWeightNav/obd*/mediaCardLines/lyricBluetooth/perf/
  compatMode/bgKeep/releaseOnLock/pauseOnScreenOff/useAccessibility/
  useRootInput 等漏项。
- MediaListenerService.ensureAccess 全量异步化 + 进程级 GRANT_RAN 闩
  （防 disallow/allow→重绑→onCreate→再 disallow/allow 自激励循环）。
- ConfigPort.importFrom 字节读全再一次 UTF-8 解码（跨块中文不再截断）。
- Lyrics 落雪直连 SDK≥33 显式 RECEIVER_EXPORTED。
- ballSize/ballAlpha 双读去重；theme load 缺省与 save 对齐（carplay）。

**P2（择要）**
- TaskScan displayId 边界匹配（与 TaskMover 批次 T 同口径）。
- KeyMapService.isOn 10s 缓存（每按键不再 fork su）；ensureAccess 删
  getprop 读 Settings 的必空调用。
- BallService.onCreate 的 ensureAccess/buildBall 挪后台+主线程回贴。
- MusicLib.lrcFor try-with-resources + 循环读满（fd 泄漏 + 欠读截断）。
- CoverCache.NEG 换 ConcurrentHashMap。
- MirrorHost.healHome 节流换 elapsedRealtime（时钟回拨不再抑制自愈）。
- SelfTest 亮度先记原值再写测试值（批次 V 的「还原」修复实际没生效）。
- AmapNavClient 帧级 Log.i 降 Log.d（256KB 缓冲保护）。
- actionRow(null) 显式不可点击（无障碍/按压反馈残留）。
- 悬浮球等闲置死字段按旧档兼容保留未动（winDefaultScale/winLockMap/
  layoutPreset/customLayoutName/carMusicSlot/appScale/wallMus*/touchFollow/
  gardenEnabled/hideSystemBars——无 UI 无消费，删除无收益，留序列化兼容）。

### 复盘（做对/做错/修正）

- **做对**：XposedEntry 不读 LauncherModel、ConfigPort 走整档 JSON——字段级
  消费点结论成立，四路审计的设置项判定没有假阴性路径。P0-1 的 displayId
  写点穷举（全文件仅 3 处）让结论无可辩驳。
- **做错（本批内自查抓到）**：①BallService onCreate 改后台时 edit 把闭合
  括号残留成孤儿（typecheck 前 grep 复查抓到）；②HomeActivity onActivityResult
  两次 edit 把两行粘连（同上抓到）；③KeyMapService injectMotion 的
  obtain 快照没人 recycle——复盘补 finally recycle；④TouchForward 里写了
  一个没人调的 injectViaAccessibility 辅助（复盘删除）；⑤KeyMapService
  capabilities 字段无公开 setter（typecheck 抓到，本来也不必要，删）。
- **修正认知**：FEATURE-MATRIX 的 ✅ 不可信（11.8/11.19/11.20 全是错的），
  后续验收以「grep 消费点」为准。topInfoBar 这类「渲染面已删」的字段，
  接线的前提是渲染面存在——不存在时降级说明行比复活一条 200 行的旧渲染
  路更诚实。

### 验证

- javac --release 11 全量类型检查 GREEN（每步一跑，最终全量复跑）。
- 真机待验：触摸无障碍通道（需开 KeyMapService 无障碍服务）、蓝牙歌词
  （本地播放 + 车机蓝牙连接看 METADATA_KEY_LYRICS 转发）、息屏暂停/锁屏
  释放/亮屏自愈、性能档位降频、内存压力 bgKeep 收敛、导入含中文配置档
  不再乱码、导航结束后卡片立即隐藏（NAV_CLEAR 复活）、TRUSTED 屏部署
  成功率（XN7 的 displayId 回归）。

### 遗留

- sendRequest（NC 通道主动查询）未接：高德 amapauto 是否注册后全量推送
  未实证，接错节奏反而打爆协议——留到真机抓包后再定。
- rootBased 恒 false 的一批死分支（root resize/borrow/detach root 路与
  onRespawn 清理）未删：守护进程建屏留有复活可能，删了要连注释一起清，
  属独立清理批次。
- License.io() 懒加载无双检 [存疑]：当前调用链全主线程，加了反而引入
  无谓锁——留观察。
- 审计发现的 DeskBlocks.refreshMonRows 裸线程、ObdEngine/MusicService
  每拍全量 JSON 解析等性能项未动（不影响正确性，合并进后续性能批次）。

---

## 批次 XN7 — root 守护进程在本机复活（nice-name 兼容 + Stub 反射三连修）

### 目标

用户报「手机版高德画中画好卡」「双指缩放没做」。排查发现两症状同根：
**root 守护进程在这台 MIUI 车机上从未成功拉起过**——触摸全走 `input`
命令通道（单指，双指缩放物理不可能），root 链全部 fork su（卡顿源）。

### 根因（probe 实锤，逐层剥洋葱）

1. `app_process --nice-name=...`：本机 ROM 不认该参数（`vm-printf: Unknown
   argument` 秒退）→ ensure() 两版拉起全灭 → 永久 disabled。
2. `asInterface` 反射写错作用类：它是 **$Stub 内部类的静态方法**，接口类
   没有——`Class.forName(接口).getMethod("asInterface")` 在老 ROM 蒙混
   过关（继承链扫到），本机严格按声明查找 → MOVE_ROOT/LAUNCH/MOTION 全灭。
   probe.jar 实证：接口类无该方法、Stub 类有。
3. `setActivityController` 首参是 **IActivityController 接口**不是 IBinder，
   `findSet` 过滤条件 `p[0]==IBinder.class` 永不匹配 →「重载未找到（ROM
   裁剪？）」是自己看走眼（probe：接口方法存在）。
4. 裸 CtrlBinder 直接 invoke：`IllegalArgumentException: argument 1 has
   type IActivityController, got CtrlBinder` —— 需先经
   `IActivityController$Stub.asInterface` 包成代理。
5. 守护进程进程无 Looper（app_process 直启），`ActivityThread.systemMain()`
   构造 H handler 炸 → CREATE 全灭。main() 起手 Looper.prepare 兜底。

### 改了什么

- `PrivClient.ensure()`：拉起命令改三版探测（无参版→nice-name 版→setsid
  兜底），`export CLASSPATH` 形式（内联 VAR=x 在部分 su 实现丢环境）。
- `RootMain.serviceProxy(iface, binder)`：asInterface 统一 helper（接口→
  $Stub 回退），六处调用点全部换装；`LaunchController.install`/
  `TaskWatcher.start/stop` 同款。
- `RootMain.main/sysCtx`：Looper.prepare 双保险。
- `LaunchController.findSet`：首参按接口名匹配（兼容 IBinder 怪实现）；
  `install` 先 `IActivityController$Stub.asInterface(ctrlBinder)` 包代理。
- `MirrorSlot.deployLocked`：**撤回 AL 批次的守护进程建屏段**——surface
  经行协议（Parcel.marshall）传输必炸（Surface 含 binder/FD 不可 marshall，
  真机实证「root 屏建成但面永远挂不上」）。本地 `createTrustedVd`（批次 K
  root 授角色老路）拿同样的 TRUSTED 屏且面零传输；守护进程保留启停/搬任务/
  自愈/订阅/RESIZE 等无面操作。

### 结果（真机实证）

- `守护进程已连接（无 nice-name 版）`、`事件订阅已上线`、`systemContext
  就绪`、`VDLOST 监听已注册`；
- `setActivityController installed`（批次 AM 启动拦截链复活）；
- LAUNCH 走守护进程毫秒级（对比 fork su 秒级）、MOVE_ROOT 成功、
  自愈 BUMP 毫秒级触发；
- surface 序列化失败 0 次，槽位部署稳定（本地 TRUSTED/私有屏直建 +
  守护进程搬任务）。

### 复盘

- **AL 批次的设计在本机从未真正工作过**：守护进程死 → 建屏静默回落本地
  三路，`PrivClient.surface` 的 marshall 炸弹潜伏至今，守护进程一复活就炸
  「画中画全不挂载」——用户一句「你干了啥啊」点破。降级路掩盖了主路从未
  通过的事实，与 XN2 教训同源。
- 修复期间装包会杀桌面进程，但**守护进程不跟桌面同死**（app_process 常驻），
  旧 jar 的旧代码继续应答新客户端——「改了代码、重启了应用、行为还是不对」
  的隐藏时序。排障必杀守护进程（`pkill -f 'app_process /system-bin
  com.seagull.carlauncher'`）。
- probe.jar 方法值得沉淀：编译一个探针类 dex 进 app_process 跑，直接在
  目标 ROM 上问「这个类/方法/参数到底在不在」，比读日志猜快得多。

### 遗留

- 双指缩放待真机手势验证（守护进程复活后 MOTION 多指注入路已通，理论可用）；
- 卡顿复测：巡检从 2.5s fork su 降为 BUMP+8s，预期显著改善；
- `abstract namespace 构造反射失败，退 RESERVED`（LocalServerSocket 隐藏
  构造签名差异，已自动降级可用，另案清理）。

---

## 批次 XN6 — 画中画黑闪真根因：密度抖动无差别强制重建（XN5 未遂的真凶）

### 目标

用户反馈 XN5 没解决：「什么意思呢？也没解决啊」。扩 logcat 缓冲重抓部署后
完整时间线，真凶现形。

### 根因（logcat 实锤）

```
55.950 部署完成（冷启动路，一次到位）
58.901 布局抖动(尺寸) 1321x833→834
58.901 密度抖动 420→428→420（触发 activity 重建）  ← 黑一次
61.401 同上再来一轮                                ← 又黑一次
```

批次 AJ 的「两拍布局抖动」里，密度 ±8 那拍是**故意触发 activity 重建**的
（修网易云竖屏烙印：密度一变必重建 → 重跑 attachBaseContext → D 段 hook
改朝向）。批次 CF 之后网易云已走 frozen 专属路，这拍对所有非 frozen 应用
（含车机高德）就是无差别强制重建 ×2 次/部署 = 用户看到的黑闪。且首次部署
走冷启动路（应用按屏原生尺寸渲染），连尺寸拍都没有要修的东西。

### 改了什么（`MirrorSlot.java`）

1. `deployLocked` 抖动触发加 `moved` 条件：只在**搬任务路**（应用带着旧
   窗口进新屏，才有旧尺寸要修）后抖；冷启动路直接跳过。
2. `nudgeLayout` 收窄为**只抖尺寸 ±1px**——密度拍的职责整体归还
   `nudgeDensityOnly`（frozen 专属）。非 frozen 可缩放应用自己会重排，
   永不需要强制重建。
3. `nudgeRoot` 同步收窄（去掉 ±8 两步）。

### 复盘

- XN5 教训的延续：第一次抓日志没看到这层，因为 logcat 主缓冲 256KB 被
  MIUI 4KB/行巨型日志秒刷，抖动日志全滚掉了——`logcat -G 4M` 后一抓一个准。
  **修不动时先怀疑证据链不完整，别急着换方案**。
- 大锤类机制（为特定应用的病设计的通用手段）必须有作用域：AJ 的密度拍
  当年是全局的，CF 给网易云划了 frozen 路却忘了把锤子收回去，留了两年
  无差别砸所有人。修完应该在「作用范围」维度再过一遍所有类似机制。

### 验证

- 修后冷启（17:20 实测）：直建 1 次 + 部署 1 次 + **密度抖动 0 次**；
- typecheck GREEN，装机成功。

### 遗留

真机多场景验证：冷启/翻页/拖 splitter 黑闪次数（预期 0 次）；网易云 frozen
路的密度拍保留（确认没被误伤）。

---

## 批次 XN5 — 画中画部署黑闪修复（surfaceChanged 去抖 + attach 幂等 + 首部署等布局）

### 目标

用户原话：「画中画有的时候为什么会一闪一闪黑屏好几次才能挂载？」

### 根因（logcat 实锤）

冷启/翻页回来时布局逐轮稳定，SurfaceView 尺寸 2244x834→1321x834 每轮都发
surfaceChanged → 每发都无条件 `vd.resize + setSurface` → 车机高德整屏重新
渲染、落地前画布全黑。真机抓到 **2 秒 4 次部署**（37.654/37.825/39.189/39.356
「已就绪」，宽 2244→1321 变更）——每个布局中间态黑一次 = 「一闪一闪好几次」。

### 改了什么

1. `MirrorSlot.attachSurface` 幂等短路：同面+同尺寸+同 dpi+已就绪 → 零动作
   return true（对齐 `syncSize:684` 早就有的正确姿势）。frozen 槽不短路
   （挂面路有自己的 snapMode 收口，保持原语义）。
2. `PipBoard` surfaceChanged 120ms 去抖（每槽一个 pending Runnable，连环
   回调只留最后一发）：布局风暴期内不发任何真实 attach/resize。真用户拖
   splitter 延迟 120ms 无感。onDestroy 的 removeCallbacksAndMessages(null)
   顺带清 pending。
3. 冷启首部署延 250ms：构造期首帧宽 2244 是布局未稳定的错误尺寸（logcat
   实证），在它上面建屏 = 应用按错尺寸渲染再被 resize = 多黑一次。等布局
   落定 + 去抖一起把首部署压到稳定帧。

### 复盘

- `syncSize` 有同尺寸短路而 `attachSurface` 没有——同一个类里两套口径，
  当年只修了触摸那条路。幂等性检查应当是所有「外部事件驱动」入口的标配。
- 验证踩坑：车机 logcat 主缓冲仅 256KB，MIUI 4KB/行窗口日志秒级刷掉全部
  应用日志——先 `logcat -G 4M` 再复现，不然永远「抓不到证据」。
- 修后实证（logcat 前后对比）：各槽 1 次建屏、尺寸一次到位、错误首建消失；
  同尺寸重复帧被短路（日志不再刷屏，幂等命中不打日志）。

### 验证

typecheck GREEN；装机冷启：`私有屏直建成功` 每 2 秒最多 1 次、无 2244 错误
尺寸建屏、「surface 已挂载」同尺寸无重复执行。

### 遗留

真机体验验证：冷启/翻页/拖 splitter 三场景黑闪次数（预期 0~1 次）；
`铺满巡检 槽1/槽2: 探测不到窗口帧` 持续出现（应用窗口 dumpsys 探测在
A17 的兼容问题，另案）。

---

## 批次 XN4 — 导航卡片 ETA 独立成行

### 目标

用户原话：「导航信息和预计到达时间不能分两行吗？」——次行原布局一行塞
「全程剩余 · 时间 · ETA」三截，字一多就挤（XN3 autosize 只是让它缩得看
得全，没解决挤）。

### 改了什么（`NavCard.java`）

右列改竖排两行：`total`（全程剩余 · 时间）在上，`eta`（预计 xx:xx）在下，
各自 autosize（区间随档位/fit 联动）。ETA 行显隐纪律：非空即刷新+计数清零，
**连续 5 帧空（≈5s）才 GONE**——ETA 是易失字段（临近目的地/改路会消失），
空帧立即擦会抖、不擦会鬼影，5 帧折中。showQuick 复位计数。

### 复盘

- autosize 与竖排叠加的连锁：右列宽度被 ETA 行拉宽时会挤压 mid 列——
  mid 是 weight=1 弹性列，可接受；真机看效果。
- NB16「空帧不擦」纪律拿到 ETA 上做了例外（易失字段 5 帧宽限），这是
  第一个明确记录的「按字段特性豁免」案例，后续字段接入要逐个判断。

### 验证

typecheck GREEN；装机待真机导航验证两行排版与 ETA 显隐节奏。

### 遗留

真机验证：ETA 行出现/消失节奏（5 帧宽限是否合适）、两行高度在极矮 navHost
下的表现（autosize 下限 10sp + 240px 夹取双保险）。

---

## 批次 XN3 — 导航卡片信息完整性 + 导航结束即时回落

### 目标

用户真机反馈两条：① 车机版高德导航卡片「信息不协调，不能全部显示在卡片上，
有时候吞几个字看不见」；② 「导航信息不是实时生效吗？我都关闭导航了，还显示
导航信息呢？导航中不会也好几秒不刷新吧？」

### 改了什么（`NavCard.java`）

1. **吞字 → autosize 缩字号**：`road`（路名行）原来只 setMaxLines(1) 没有
   ellipsize——长路名（如「掉头 进入 xxx大道」）超宽**硬截断，字直接没了**；
   `total`（次行）NB16 的「ETA 超 18 字符整个丢弃」更粗暴。两行改 TextView
   原生 `setAutoSizeTextTypeUniformWithConfiguration`：放不下自动缩小到恰好
   放下（min 10sp 兜底），放得下保持原字号。ETA 永远不再被丢弃。
   - 复盘修自己两个错：① 初版 max 给了 99sp——autosize 语义是「区间内选
     能放下的**最大**字号」，max=99 会让短文案被放大到撑爆卡片；max 必须=
     目标字号（15×scale×fit），min=10 才是「只缩不放」。② autosize 启用后
     `setTextSize` 被忽略，applyScale 里改重设区间（随用户档位/fit 联动）。
2. **关导航 30s 才回落 → 6s 确认期 + 12s 保鲜双保险**：
   - `onGuideEnd` 从「什么都不做」（NB11 历史决定，怕半截帧误判闪屏）改为
     **6 秒确认期**：收到结束帧 6s 内无新数据才切车速态，期间任何真帧取消
     确认——闪屏的正解是「确认后再切」而不是「无视 end」；
   - `INFO_STALE_MS` 30s → 12s：帧周期秒级，12s 依然宽松，关导航最多 12s
     回车速态（原来 30s）；
   - 退后台/被压制/关开关时立即确认（看不见就别演）；
   - `onGuideEnd` 补 XN 信源门闩（非激活源不投递结束信号，防手机导航中
     被车机半截结束帧掐掉——复盘抓出来的门闩遗漏）；
   - detach 摘 endConfirm 定时器。

### 复盘

- 用户纠偏有价值：第一版老子做的是跑马灯（MARQUEE 滚动），用户一句
  「不是应该改字体大小吗」点破——信息完整显示的正确答案是缩字号适配
  容器，不是滚动。跑马灯全部回滚（3 处 setSelected），改 autosize。
- NB11 的历史教训依然成立（end 判据会飘），但当年的结论「所以无视 end」
  是过度修正——确认期方案两头都占：响应及时 + 误判免疫。
- 门闩纪律再+1：新增回调入口（onGuideEnd）必须先过 NavSource 检查，
  和三个数据回调同款。

### 验证

- typecheck GREEN ×3（跑马灯版/autosize 初版/区间修正版）；
- 真机 NC 通道协议帧正常（amapauto 进程活着时 bind 通，30200/80161 等帧进）；
- 装机冷启无异常。

### 遗留

- 「导航中好几秒不刷新」：无日志硬数据，车机高德的帧周期由车机高德决定
  （协议是它推的）；真机导航全程观察卡片跟手度，若确认卡顿再加帧间隔统计；
- fit 自适应（V1-②）与 autosize 叠加后的观感，真机确认。

---

## 批次 XN2 — 手机版高德通道端到端修复（双重 JSON + 断线自愈 + cmd 轮询）

### 目标

用户真机反馈：「导航卡片上面没有导航信息」。排查发现手机版高德（AN 通道）
连接/认证/注册全绿、导航中，但卡片零数据——批次 AN 通道**从未端到端通过**，
此前一直用车机版 NC 通道掩盖了这一点。

### 改了什么（`AmapNavClient.java` 为主）

1. **真根因：双重 JSON**（关键修复）。实测协议里 `datas` 是**字符串化的 JSON
   数组**：`"datas":"[{\"type\":4,...}]"`（还带 `bizType` 分组），不是用户
   文档 §2.1 写的裸数组——`optJSONArray("datas")` 恒 null，type=4 完整导航
   快照一直在这一行被静默丢弃。`datasArray()`/`objOrParsed()` 双形态兼容
   （数组/字符串都吃；type=16/23 的 data 同样是字符串化对象）。真机实证：
   `{"datas":"[{\"type\":4,\"data\":{routeRemainDist:6350,...}}]"}` 命中解析。
2. **断线自愈看门狗**：MIUI 杀高德后台（pid 8389→26792→28591 三代实测），
   AmapLinkService 断连后原实现停在 control=null 永久哑火。断连/bindingDied/
   nullBinding 三条死法统一进 10s 看门狗原包名重绑；onServiceConnected 拆，
   stop() 也拆。died 路径先 unbind 再重绑。本地 bound 标志在断连时同步复位
   （否则 start 永远短路）。
3. **cmd=5/7 周期轮询**（5s）：用户文档 §2.1 第 4 步——高德不是纯推送，
   要周期查询结构化信息 + 触发关键数据刷新。绑定成功即挂，断连/stop 摘。
4. **诊断日志**（定修后保留 i 级三条 + 降级 d 级帧流）：onPayload 进帧
   （d）、导航快照命中（i：evt/剩余/路名）、断连/重绑/NullBinding（w）。
   踩坑记录：MIUI 吞应用 Log.d（HyperOS 日志分级），诊断期必须用 Log.i。

### 复盘

- **教训 1：协议字段不能只信文档**。文档 §2.1 明写顶层 `{"datas":[...]}`，
  实测是字符串化数组——批次 AN 按文档写、typecheck 绿、连接认证绿，
  「全绿但没数据」。端到端验证必须含真实数据帧，不能停在「服务已连接」。
- **教训 2：静默 return 是反模式**。`datas==null → return` 无日志，把丢数据
  变成无声黑洞，排查多花了一个小时。关键路径的每个分叉现在都有日志。
- **教训 3：断连路径必须有日志**。CR DEAD 证据在 dumpsys 里躺了很久，
  logcat 里一个字没有——「没日志」不是「没事发生」。
- 排查路径复盘：配置✓→仲裁门闩✓→绑定存活（MIUI WakePath 拒 NC 是干扰项，
  那是车机版通道）→进程换代→帧流（onPayload 每秒进）→解密→**datas 形状**。
  五层全绿才见真根因，诊断日志逐层加、逐层验证是对的。
- XN 批次的消费端门闩（NavSource）与此无关：navFollowPip=false 门全开，
  配置读盘实证。

### 验证

- 真机（MIUI 车机，手机高德 17.01.0.2012 导航中）：
  `SeagullNav: 导航快照 evt=1 剩余=6350m` 端到端命中；
- 看门狗：高德进程被杀后 10s 自动重绑成功（logcat 三代进程实证）；
- 轮询：`poll cmd5/7 已发` 每 5s；帧流 830B/s 定位包持续进；
- typecheck GREEN，BUILD OK，root pm install 覆盖安装成功。

### 遗留

- 真机长测：导航全程卡片信息跟随、导航结束 8s 回车速态、MIUI 杀高德后
  卡片 10s 内自愈恢复；
- 数据帧里 type=5/8/12/14/21 全在流里（XN 遗留的二期扩展现在管道全通，
  只是解析层加类型）。

---

## 批次 XN — 导航信源仲裁：画中画1 择源（手机版高德转发）

### 目标

用户需求原话：「画中画1是哪个地图在导航就转发哪个导航的信息，没有适配的
不用管，也转发不了。」背景：四条数据源（AN 手机高德车联 / NC 车机高德协议 /
NB vivo hook / 通知解析）汇入 NavCard 历史上全部并存、最新写入者赢——
手机+车机同时导航时互相覆盖。AN 手机版通道批次 AN 已通（本机 17.01.0.2012
实测服务 exported），缺的只是择源仲裁。

### 改了什么

新 `NavSource.java`（~130 行）+ 6 处接线，+48/−5：

1. **NavSource 仲裁策略**：`apply(ctx, model)` 决策+应用幂等出口。
   `navFollowPip=false`（默认）= 门全开 + AN 静态绑 navPkg（历史行为）；
   true = 槽1 包名裁决：车机高德 → 只开 CAR 门（NC）；手机高德 → 只开
   PHONE 门（AN+NB）且 AN 绑槽1包名；其他/空槽 → 全停。机制 = 消费端门闩
   （volatile 双门）+ AN 启停；NC 不做服务级停启——JsonProtocolService 由
   MediaListenerService 常驻，帧不到卡即等效关闭，避开 NC 复盘里 bind 失败
   永久卡死的那类回归面。
2. **NavCard 门闩**：三个数据回调（onNavInfo/onGuide/onNavState）入口查
   `NavSource.allowPhone/allowCar`，非激活源不放行；`applyNavGate` 拨闩时
   立即重估显隐（enabled=false 路径回落车速态，切源路径只重估——等 30s
   保鲜超时自然回落，守 NB16「空帧不擦字段」纪律）。
3. **接线三处**：HomeActivity K4 段收口（原 4 行 if/else 换
   NavSource.apply，legacy 语义逐行等价）；PipBoard.savePkg/refreshPkgCache
   槽1 写路口钩子（选应用/清空槽/配置导入/崩溃恢复全覆盖）；
   SettingsSectionActivity 导航组新增「导航信源跟随画中画1」开关+说明。
4. **LauncherModel**：`navFollowPip` 字段 + JSON 写/读/重置三处（默认 false）。

### 复盘

- **修存量 bug**：deck 长按菜单「收起卡片区」原先只 setEnabled(false)，
  AN binder 照挂（onResume 不重跑）白耗连接；现统一走 NavSource.apply 停干净。
- **修自己写的 bug**：`NavSource.setOnChange` 单槽 Runnable 会被「旧卡
  detach 晚于新卡注册」的时序擦掉新注册 → 改 CopyOnWriteArrayList 多播
  （同项目 sink 纪律）；NavCard 侧 `this::applyNavGate` 方法引用每次求值
  产生新实例、remove 摘不掉 → 提为字段 `gateCb` 保同一实例。
- 门闩放 NavCard 消费端而不是 AmapProtocolClient 服务级：少一条
  unbind/rebind 状态机，NC 服务保活行为零改动，回归面最小。
- 单进程实证（manifest 无 android:process）：设置页拨闩与桌面同进程
  静态态生效，无跨进程同步问题。
- 已知限制（明说不藏）：仅槽1参与裁决（用户原话只提画中画1）；switch
  只在槽位绑定/开关/回桌面路径触发，地图应用中途自己在前台改导航状态
  不重仲裁（本来也不产生新数据帧，卡片只显示激活源）；其他地图（百度/
  腾讯）未接——isPhoneNavPkg 白名单式扩展点已留。

### 验证

- typecheck GREEN（XN-②/XN-③ 两次）；
- legacy 路径（navFollowPip=false）与 XN 前 K4 段逐行等价，行为不变；
- 槽位写路径穷举：showPicker 选应用 / 清空该槽（MirrorHost.clear→savePkg）/
  ConfigPort 导入 / CrashGuard 恢复 → 全部汇入 savePkg/refreshPkgCache 钩子。

### 遗留

- 真机双端验证：手机高德导航中把手机高德挂槽1 → 卡片出导航信息；切车机
  高德挂槽1 → 卡片切 NC 数据；挂非地图应用 → 卡片回落车速态；
- 二期候选：datas type 5/8/12/14/21 扩展消费（转向图/语音/红绿灯读秒/
  车道线）；百度/腾讯手机版接入（扩 isPhoneNavPkg + 对应客户端类）。

---

## 批次 V1 — 导航卡片视觉改造（毛玻璃 / 默认增大 / 画中画2高度联动）

### 目标

用户三点：① 导航卡片纯黑不美观，要底栏那种毛玻璃透一点壁纸；② 默认太小；
③ 卡片对画中画2「固定死了」——拖竖 splitter 改 navHost 高度，卡片纹丝不动。
另按用户要求：每步做完复盘找 bug 修复，批次收口总体复盘后才提交（本地，
用户真机验收后再推）。

### 改了什么

4 文件 +106/−28（typecheck 全程 GREEN，每步一跑）：

1. **毛玻璃底**（`NavCard.java` / `GlassDrawable.java`）：NavCard 构造里硬编码
   `GradientDrawable(0xE6101418)` 实底胶囊换成与底栏/键条同款 `GlassDrawable`。
   `GlassDrawable` 扩展双参构造（底色 × 玻璃度百分比），新增 `applyGlass` 静态
   helper；玻璃度接 N2 主题包「玻璃」旋钮：`glass = 100 - themeGlass`（0~80 →
   100~20），下限 20；`themeGlass=0`（默认）回落底栏原口径 80。基色恒深
   `0x121216` 不吃 `Skin.card`（亮色主题下 card 是浅色，白字会瞎）。
2. **默认增大 + 高度自适应**（`NavCard.java`）：字号档整体上调
   26/20/13/32 → 30/24/15/40（转速/水温列 14）；新增 `fit` 系数（1.0~1.6，
   √(h/基准) 映射）+ `onSizeChanged` 钩子：卡片实际高度超过基准内容高才放大，
   死区 0.05 防拖拽频跳，零视图重建。字号 = 用户 NB15 档位 × fit，⤢ 两档按钮
   保留作为手动微调。
3. **高度联动**（`PipBoard.java` / `PipCardDeck.java`）：「固定死了」根因 =
   `attachNavCard` 给 deck 的高度是 WRAP——卡片只按内容排版，navHost 变高变矮
   与它无关。改为 deck/导航卡都 MATCH（`Gravity.CENTER`），拖竖 splitter →
   navHost weight → deck → 卡片 → `onSizeChanged` 调字号，实时联动。
   其余三张卡（车况/行程/相册）保持 WRAP 不受牵连（相册按 4:3 取景设计）。

### 复盘

- **修了一个潜伏 bug**：`GlassDrawable.setAlpha` 原实现 `fill.setAlpha(a)`
  直接覆盖——玻璃度 <100 时任何 setAlpha 调用都会把玻璃度冲回 100。
  改为按构造期基值 `fillBaseAlpha` 等比缩放（当前无外部调用方，预防性修正）。
- **WRAP 自激回路提前绕开**：fit 自适应若在 WRAP 高度下激活会形成
  「字号↑→高度↑→再放大」正反馈（onSizeChanged 自激）。加了 `heightLocked`
  闸：只有 deck MATCH（V1-③）才开自适应，WRAP 老路径保持保守。
- **不重复造夹取**：原计划给 navHost 加 weight 下限，复盘发现
  `applyVSplitRatio` 已有 240px 最小像素夹取（lo≥15），放弃重复加码。
- 构造签名 1 参→2 参（注入 LauncherModel 读 themeGlass）。老 1 参构造
  先留了委托壳，自查后确认全仓仅 PipCardDeck 一处构造点，删壳简化。
- 换肤刷新链验证：`skinSignature()` 含 `themeGlass`（HomeActivity:378），
  拖玻璃滑杆 → 整树重建 → NavCard 构造重读，无需新增监听。
- 遗留观察点：① 极矮 navHost + 大字号极端组合下文本可能裁字（240px 夹取
  已缓解，真机再调）；② vivo 通道转向图标 bounds 仍 30dp 未随字号缩
  （本机通道死，低优）。

### 验证

- 每步 aapt2+javac typecheck GREEN（3 次）；
- 全仓 `new NavCard(` 唯一构造点 PipCardDeck，签名变更无遗漏；
- `GlassDrawable` 三处使用（DockBar/键条/导航卡）老路径视觉口径逐字节不变
  （1 参构造委托 0x121216×80%）；setAlpha 全仓无调用方（grep 实证）。

### 遗留

- 真机验证：拖竖 splitter 看卡片实时变高变矮+字号自适应；玻璃旋钮拖动
  回桌面看导航卡透光度；亮壁纸下读清度（底栏同口径，预期成立）；
- 二期候选：真·壁纸模糊（MapGlass 路子，~100 行，视频壁纸需回落）；
  大模式两行排版（navHost 高时转向+距离上下叠）。

---

## 批次 ZM — Android 17 多屏启动链路适配（会话抢救收口）

### 目标

A17 车机 ROM 上多屏启动链路四处失效：私有虚拟屏任务在 `am stack list` 整段失明、
守护进程启动路无落点校验（QQ音乐/酷狗/酷我 A17 跳应用外）、landedOnDisplay 的
`d<id>` grep 在 A17 恒为 0 导致两连修复每发必清栈、锚点未就绪时 move-task 撞
NPE（diagP 实测 `Task.getTopResumedActivity()` NPE）。全部修复且保证 A14 行为逐字节不变。

### 改了什么

只动 `RootOps.java`（+118/-15，五处独立机制）：
1. **stack list 失明兜底**：解析成功但 StackScan 找不到目标任务时，用 dumpsys
   TaskScan（displayId=-1）二次确认，查到按 exists 处理；
2. **守护进程路补落点校验**：PrivClient.launch 成功路原先直接 return，现补
   landedOnDisplay 校验，失败走两连修复；
3. **`twoStrikeRepair()` 提方法**：清栈两连（0x10008000 清旧栈 → 干净重启）从
   launchViaApi 路提取复用；
4. **landedOnDisplay 双解析**：A17 Task 行带 affinity token 无 `d<id>` token，
   legacy grep 恒 0 → 补 TaskScan Display #N 段头归口解析（14/17 通用），
   两条都查不到才算没落上；
5. **waitAnchorReady + 第⑤搬运通道**：固定 sleep 180ms 换锚点就绪轮询（≤1.2s，
   双锚点 affinity 都认）；shell 搬运失败时新增 dumpsys 定位 + `am task
   move-task` 通道（刻意避开触发 A17 NPE 的 `am stack move-task`）。

### 复盘

- 当时会话（2026-10-29）改完代码既没写 DEVLOG 也没提交，改动滞留 stash 两天；
- 收口时全量审计确认改动**纯 A17 无夹带**：每个 hunk 带批次标签，`.a17bak/`
  三份备份与当时 HEAD（a2ad7b5）逐字节一致（会话起点干净）；
- 每处机制都有 A14 短路条件（老 ROM 上新路径根本走不到），回归面收敛；
- MirrorSlot/StackScan 留了备份但最终未改动——当时评估过、没动笔。

### 验证

- 类型检查 GREEN（javac --release 11 rc=0，.tc/c1 全量 @srcs.txt）；
- patch 依赖符号（TaskScan.findTaskId / StackScan.segments / shellOk 等）在
  HEAD 全部存在，非半成品。

### 遗留

- 真机 A17 路测未跑：QQ音乐/酷狗/酷我导航跳应用外、diagP 搬运 NPE 两个场景需回归。

---

## 批次 AUDIT — 全量审计 35 项修复（高危6/中风险16/低风险13）

### 目标

用户要求对全仓库做代码级审计（root/特权链、虚拟屏/镜像链、服务/UI 链三路深审 + 桌面核心链人工复核），
输出审计报告后按清单逐项修复全部 35 项，每项复盘，最后出总报告并推送构建。

### 改了什么

高危 6 项：TouchForward 主线程 socket IO 快照化（H1）、RootMain pushEvent 写手线程化+有界队列（H2）、
QuickBar.runFn 后台化（H3）、设置页/RootPanel 主线程 root 调用簇统一 bgTaskDialog 后台化（H4）、
dead() 守卫全覆盖（H5）、MirrorSlot 生命周期 LIFE_LOCK 串行化（H6）。

中风险 16 项：LauncherModel IO_LOCK 消 CME 丢档 + Weather 持锁（M2）、歌词配置 CFG_VER 代际化
消 1Hz 全量 JSON 解析（M3）、歌词组件原位 setText（M4）、placeClockBox/placeWidget/IslandView
先比较后赋值消 requestLayout 风暴（M5）、loadApps 进程缓存+包广播失效（M6）、runWatch 身份校验 +
AtomicInteger + 30s 读超时（M7）、守护进程 GEN 代际握手（PONG 捎带 → 客户端清对账表，M8）、
共享投影引用计数（M9）、WindowCard vd.resize 优先（M10）、包名正则放行大写（M11）、注入坐标钳制（M12）、
快照双缓冲（M13）、armed 点按双触发修复（M14）、Surface blob 上限（M15）、su 进程强制回收（M16）。

低风险 13 项：注入面白名单（L1）、cpuPct 节流（L2）、HTTP 封顶（L3）、歌词目录去重（L4）、
XposedEntry 反射缓存（L5）、keepScreenOn 保存/恢复（L6）、能力缓存重探（L7）、RootMain 四处加固
（L8）、更新包完整性校验（L9）、allowBackup=false（L10）、FileProvider 只读（L11）、selfReport
去指纹（L12）、死代码/并发杂项（L13）、兼容注解（L14）、Constants 收编（L15）、QuickbarCheck
LruCache 垫片（L16，7 项自检首次全绿）。

文档：docs/FIXLIST.md（35/35 勾选+修复说明）、docs/AUDIT-REPORT.md（总报告，评分 6.5→8.5）。

### 复盘

做对：每批次修复后立即 --release 11 检查点（共 5 轮），三处编辑工具块匹配事故（save() 中段被吞、
injectTouch 重复、PipBoard canResize 重复+maskAlpha 被吞）全部被编译器当场捕获并修复，未带病提交。

做错/修正：编辑工具多行替换按首尾锚匹配，锚点间代码会被吞 —— 之后多行编辑必须小锚点 +
git diff 删除行核对。M8 的 DisplayListener、M6 的 pinStatic、L12 的门控方式做了三处有据取舍，
记录在总报告 §4。

### 验证

javac --release 11 全量通过；7 项自检 169 断言全绿（PrivCodec 39 / Transform 54 / Lrc 15 /
StackList 30 / TrustedFlags 10 / DumpParse 14 / QuickbarCheck 7）。真机四类场景（触摸/部署/断链/长稳）
待 CI 出包后验证，见总报告 §2。

### 遗留

真机回归是当前最大缺口；ROM 相关的私有屏行为差异依赖真机确认（降级链已完整）。

---

## 批次 CI — 画中画透壁纸圆角化 + 动态壁纸 + 壁纸页时钟编辑/小组件 + Dock 替换应用

### 目标

用户五条：① 应用界面也透出壁纸；② 壁纸页时间日期可编辑大小和移动位置、壁纸页可加小组件；
③ 支持一直循环播放的动态壁纸；④ 桌面画中画圆角显示；⑤ 底栏图标长按可替换应用。

### 改了什么

**画中画整卡悬浮 + 圆角（①④）**：
- HomeActivity 给 PipBoard 让四周 10dp 边距（原来铺满内容区），壁纸从四周透出 ——
  分屏、单应用（键条悬浮玻璃化已就位）两种形态统一「悬浮卡片浮在壁纸上」。
- PipBoard 新增 `roundify()`：画布卡（card，裁快照/遮罩/占位卡/空态）与 SurfaceView
  本体都按 outline 裁 `CARD_CORNER_DP=20` 圆角。SurfaceView 打洞跟随 outline 裁剪是
  API 23+ 支持的行为（视频播放器圆角同款做法），minSdk 29 无兼容问题。
- 槽 2 占位卡玻璃底圆角同步改 20。

**动态壁纸（③）**：
- `WallpaperVideoView`（新文件）：TextureView + MediaPlayer，`setLooping(true)` +
  `setVolume(0,0)` 恒静音循环（车机声音归系统），prepare 丢后台线程；
  Surface 销毁/摘树/onPause 全 release，回前台 `syncWallVideo()` 幂等重建。
- 层级：root 最底层 = 静态壁纸背景 → 视频层（index 0）→ 壁纸压暗遮罩 → 三页。
  视频层透出画中画透明区与壁纸页，压暗遮罩照常生效。
- 模型新增 `wallVideo`（JSON "wallVideo"）；`Wallpaper.chooserVideo()/importVideo()`
  从系统选择器拷进 `filesDir/walls/*.vid`（与静态图同一套无权限路径）。
- 设置页壁纸组新增「动态壁纸（视频）」「清除动态壁纸」两行；「清空壁纸」连带清视频；
  顺带把「视频壁纸暂不支持」的过期 note 改掉。

**壁纸页时钟编辑 + 小组件（②）**：
- WallpaperPage 重构：时钟+日期+媒体/歌词收进一个 `clockBox` 可拖动块 ——
  长按进入拖动（requestDisallowIntercept 拦掉 pager 横翻），位置存
  `wallClockX/x=中点比例、wallClockY/y=顶边比例`；长按原地松手弹字号菜单
  （小/标准/大/特大 = 0.7/1.0/1.3/1.6 倍），行距等比缩放。
- 系统小组件承载：AppWidgetHost（实例 id 0x5E59）+ BIND_APPWIDGET（清单已有）。
  长按页面空白 → 列出 `getInstalledProviders()` → `bindAppWidgetIdIfAllowed`
  （默认桌面静默通过）→ 要授权走系统 ACTION_APPWIDGET_BIND 回执（REQ_BIND=0x5E01，
  HomeActivity.onActivityResult 原样转发 poster）。组件尺寸取 provider minWidth/minHeight，
  可拖动摆位、长按移除；记录 `[{"id","x","y"}]` 存 `wallWidgetsJson`，被卸载的组件
  恢复时顺手清记录释放 id。startListening/stopListening 跟随页面挂树/摘树。

**Dock 替换应用（⑤）**：
- 长按 Dock 图标菜单插入「替换应用…」：原地换人（model.dock 同 index 删旧插新），
  顺序位次不变；已在 Dock 里的目标拒绝；换完 `dock.bind(model)` 刷新。

### 真机反馈修复轮

四条反馈对应的根因与修法：

1. **长按「替换应用」没反应** —— 用户没自定义过 Dock 时 `model.dock` 是空列表，
   `indexOf(a.key())` 拿 -1 就静默 return，选择器根本不弹。新增
   `LauncherModel.dockKeys()`（生效位次 = dock 非空用 dock，否则回默认推荐，
   与 DockBar 绘制同一套），replaceDockApp 按 `dockKeys()` 定位；首次替换先把
   生效列表整份落进 `model.dock` 再原位换人。顺带修 `toggleDock` 的同类坑：
   空 dock 时「从 Dock 拿下来」原实现会反向 add（想移除结果塞进去）。
2. **右滑应用列表不透壁纸** —— AppGridPage 构造里自己铺了 `ground` 底色
   （批次 CI 的透明化漏了它），改 TRANSPARENT；应用名已有胶囊底，可读性不受影响。
3. **时钟只显示前半段** —— `applyClock` 改完字号立刻用**旧的** measuredWidth
   做 clamp，放大后右缘溢出被页面裁掉。摆位改 `clockBox.post(::placeClockBox)`
   等重测完再做；`tick()`（时间文本变宽窄）与 `onSizeChanged` 同口径。
4. **时钟/组件缩放移动不便** —— 交互重做：
   - 组件**单击选中**：出描边框 + 右下角缩放把手，把手拖动自由改宽高（80dp 起步、
     页宽-16dp 封顶），松手把倍率 `s` 落进 `widgetPos`（{x,y,s} 三元，JSON 多存
     "s"）；**选中后拖动免长按**（armed 模式：按下即进拖动）；菜单加「重置大小」。
   - 时钟**双指捏合**连续缩放（0.5–2.4 倍，Drag 里 ScaleGesture 语义手写：
     两指间距比值累计），松手落 `wallClockScale`；字号菜单四档保留做兜底。

### 复盘

- 空槽 SurfaceView 藏掉（上一轮批次 CH 追加）是壁纸透出的前提：SurfaceView 的打洞
  区域无视窗口内容，壁纸在洞里根本看不见；藏掉后打洞消失，透明栈里壁纸自然透出。
- 时钟块位置口径定成「x=中点比例、y=顶边比例」是为了让默认 x=0.5 保持水平居中
  （块宽未知也能居中），两种对象（时钟块/组件）共用一套 Drag 手势与钳制逻辑。
- 视频壁纸恒静音 + 退后台 release 是刻意的：车机媒体声道绝不能被壁纸抢，
  解码器也不该在后台陪跑。
- **全量复盘修掉的四个雷**（提交前自查抓到）：
  1. `AppWidgetProviderInfo.loadLabel()` 被本地裁剪版 android.jar 改成了返回
     `String`，真机 framework 是 `CharSequence` —— 调用点描述符按 stub 生成，
     真机必抛 NoSuchMethodError（被 catch 吞掉不崩，但组件列表退化成类名）。
     改用 `p.label` 字段（新旧 framework 签名一致）。教训：**本地桩 jar 改过
     签名的 API，编译通过也等于没验证**，冷门 API 用字段或经典入口。
  2. 小组件在页面量尺寸前挂载（开机恢复路径），宽高被 80dp 下限兜底后不再
     变化 —— 新增 `refitWidget()`：布局完成后按 provider minWidth/minHeight
     重算尺寸再按比例回位（attachWidget 后 post 一次 + onSizeChanged 逐个 refit）。
  3. 视频导入（几十 MB）原先在主线程拷贝，挪后台线程，主线程只收结果。
  4. 挂了动态壁纸时静态大图不再解码（被视频盖住还白占几十 MB 内存）。
- 时钟块/组件拖动与 pager 横翻的共存：触摸消费靠 PagerView.onInterceptTouchEvent
  拦截横滑，requestDisallowIntercept 只在长按（拖动意图）后调用 —— 两者不打架。
- 历史遗留（与本批无关，记录备查）：QuickbarCheck 自 LauncherModel 引入静态
  LruCache 起在纯 JVM 下必抛 Stub!（桩 android.jar 无实现），CI 又没挂 selfcheck
  步骤，一直没人发现；修复需给自检提供真实 LruCache 垫片，另开批次处理。

### 验证

- `javac` 全量类型检查 OK（仅历史 deprecation note，无错误）。
- 交互面（拖动/长按/小组件绑定/视频播放）待真机验证 —— 本地无 Gradle/模拟器。

### 遗留

- 小组件尺寸用 provider 默认 minWidth/minHeight，暂不支持双指缩放调整组件大小。
- 动态壁纸选择走系统文件选择器，未做内置视频库。
- SurfaceView 圆角裁剪在个别厂商 ROM 上若不生效，回退方案是叠四角遮罩。

---

## 批次 CH — 底部 Dock 整条重画：车机悬浮玻璃底栏，媒体控件内嵌，退出键移除

### 目标

用户给了车机底栏视觉稿：左「四格多应用菜单 + 粗体时间」、中「圆形应用图标横排 +
媒体横幅预览条（歌名 + 暂停/下一曲）」、右「品牌 Logo + 5G 网络标识 + 电量百分比」；
磨砂玻璃、大圆角、悬浮常驻；音乐/地图用什么软件就显示什么图标；退出键不要。

### 改了什么

**DockBar 整条重写**（批次 CG 的 CarPlay 五键版退役）：
- 三段布局：左 = 四格菜单（G_APPS 细线 2x2 方格）+ 16sp 粗体 HH:mm；中 =
  `model.dock` 真实应用图标（40dp，outline 圆形裁剪 clipToOutline，横向 10dp 等距，
  上限 6 个）+ 媒体横幅胶囊（媒体 App 图标 22dp + 歌名 maxWidth 118dp 截断 +
  播放/暂停、下一曲两键，直发 `MediaListenerService` transport control）；
  右 = 海鸥 Logo（双 quadTo 弧线剪影，点击回桌面）+ 网络标识（WiFi 优先，蜂窝
  按代际 5G/4G/3G/2G）+ 电池自绘（外壳 + 正极帽 + 电量填充，≤20% 转警示橙）+ 百分比。
- 磨砂玻璃：80% 透明近黑圆角矩形（`0xCC121216`）+ 1px 玻璃描边 + 顶部高光线，
  恒深不跟主题（沿用批次 CG 口径：真模糊需 API 31 RenderEffect，车机不满足）。
- 悬浮：HomeActivity 侧 DOCK_SIDE=10 / DOCK_BOTTOM=8 留边，条高 66dp，圆角 24dp；
  `dockH()` 仍含底边距（74dp），收起滑出 86dp 依旧完全离屏，批次 BB 收起/唤出
  机制原样保留。
- Listener 重构：`onDock(int)` 五常量改为 `onApps() / onApp(App) / onHome()` 三回调。
  四格菜单 = APPS ⇄ MAIN 双态；dock 应用按 `windowOf` 路由（1/2 号窗口走
  `savePkg+expandSlot`，其余 `launch()` 全屏）——与设置页 Dock 组既有文案口径一致；
  Logo = 回桌面主页。`syncDock`/`setActive` 高亮体系随五键一起删除。

**MiniPlayer 退役**：媒体控件并入 Dock 横幅后，`buildMainPage` 不再挂 36dp 媒体条，
`applyMainInsets`（媒体条显形画布让位逻辑）整体删除；横幅空白区点击接原
`focusMediaCanvas`（导焦画布）。`MiniPlayer.java` 文件留档未删。

### 复盘

- **单应用内媒体控制不可见（用户拍板：维持）**：旧 MiniPlayer 常浮在画布上方，
  进应用也能控音乐；新设计横幅在 Dock 里，进应用 Dock 收起 → 想控音乐先键条唤出
  Dock。视觉稿「底栏常驻」与批次 BB「进应用收起拿满屏」二选一，用户选了后者。
- **媒体图标缓存**：横幅刷新很勤（会话回调 + 30s 兜底拍），`getApplicationIcon`
  每次 Binder，加 8 项静态 LruCache；命中走 `ConstantState.newDrawable` 出独立副本
  （同 `LauncherModel.icon` 口径，防多 View bounds 打架）。
- **网络标识诚实性**：无 READ_PHONE_STATE 时 `getNetworkType` 多半 UNKNOWN，
  兜底显示 5G（车机基本 4G/5G 在线）；WiFi 检测（ACCESS_NETWORK_STATE）是真的。
  项目自带 android.jar 无 `NETWORK_TYPE_LTE_CA` 常量，LTE 分支只留主常量。
- **宽度预算**：满配（5-6 图标 + 横幅 + 左右两段）约 750dp；车机横屏 ≥850dp 安全，
  竖屏/低密横屏可能裁横幅尾部 —— 横幅歌名 maxWidth 118dp 已是压缩后的结果，
  再窄只能降 MAX_ICONS，留待真机反馈。
- 按钮热区 22~26dp 无外扩（旧 MiniPlayer 有 12dp 外扩），真机若误触多再补。

### 验证

javac 全量类型检查 OK（项目自带 android.jar + xposed-api-82.jar）；纯 JVM 自检
LrcCheck 15 项 / PrivCodecCheck 39 项 / StackListCheck 30 项全过；R 引用零新增
（纯代码建 UI），aapt2 阶段无新风险。真机项标 🟡：玻璃观感 / 圆形图标裁剪 /
横幅与图标同排不溢出 / 唤出 Dock 控音乐路径。

### 遗留

- `MiniPlayer.java` 待新版真机确认后删除。
- 竖屏宽度预算（上面复盘第 4 条）。
- 底栏状态（时间/电量/网络）只在 30s tick 与整屏重建时刷，秒级时钟不走这条。

### 追加打磨（同批二段）

- **Dock 长按菜单补缺**：底部 Dock 图标此前无管理入口（DesktopView 的 dockMenu
  不在主路径上），长按补齐「换 1/2 号窗口 / 全屏打开 / 从 Dock 拿下来」，操作后
  `dock.bind(model)` 即时重画。Listener 加 `onAppLongPress`。
- **触控热区外扩**：menu/logo/播放/下一曲四键 View 加大（24→32、22→30、26→34dp），
  GlyphIconView 加 `contentScale` 把图形缩在内部画（0.73~0.75），视觉尺寸不变、
  热区整体大一圈 —— 车机手指友好，替代旧 MiniPlayer 的 12dp 外扩方案。
- **窄屏横幅自动让位**：布局后实测「图标区+横幅」超出中段宽度就藏横幅
  （fitPass + suppressedKey 防同一条媒体反复冒头），换歌或 onSizeChanged 后重试。
  竖屏 400dp 宽不再裁掉横幅尾部按钮。
- **网络标识诚实化**：无活跃网络 → "--"；有蜂窝链路但代际未知（无
  READ_PHONE_STATE）→ 兜底 5G；WiFi 真实检测不变。不再在完全没网时硬编 5G。
- **GlassDrawable.setAlpha** 三支画笔（fill/edge/top）按各自基色 alpha 等比同步。

---

## 批次 CG — 两句体验需求：槽 2「点击下方图标才进入」+ 底部导航栏整条换成苹果 CarPlay 风格

### ① 槽 2 点击才进入 —— 闸门必须是「进程级」的，且要拦住所有自动部署路径

用户原话「把第二个画中画弄成点击下方图标才进入软件」。现状是槽 2（网易云）随桌面
一起自动部署：`deployIfBound()`（构造/onResume/授权就绪三处触发）、surfaceChanged
驱动的 `attachTo` 自动挂载，哪条都绕不过。只堵 `deployIfBound` 一条会从 surfaceChanged
漏出去 —— 画布一布局就把应用部署起来了，闸门形同虚设。

**修**（PipBoard，全部收口在两个字段三处早退）：
- `static boolean s2Entered` 进程级总闸。**进程级而非页面级**是关键取舍：换肤重建
  页面时若用户本进程内已经进过，回桌面必须仍是实时预览（把播放中的应用重新盖一层
  「点击进入」占位卡就是 bug）；而车机每次上电进程新建，闸门自动回到「未进入」，
  恰好对上「点火后才点一下」的车机直觉，不需要任何持久化。
- 早退点三处：`deploySlot(2)`（deployIfBound 的唯一落点）、`attachTo`（surfaceChanged
  自动挂载）、`redeployIfPossible` 经由 attachTo 一并吃闸。selfHeal/巡检/healHome 都有
  `displayId>0 && ready()` 前置，未部署自然全跳过，不用改。
- 解除闸门的口子只有「显式意图」：`deploySlotPublic(2)`（导航栏音乐键 / 选择器选定 /
  全部应用页指定 2 号窗）和占位卡点击（走 enterSlot → expandSlot 同一条路）。
  MirrorActivity 的「桌面指定投屏」入口也补 `markEntered` —— 它是显式意图。
- 占位卡（buildGate）：CarPlay 风格深底 + 56dp 白圆角图标卡内嵌应用图标 + 应用名 +
  「点击进入 · 长按更换」。点击=进入，长按=换应用（与空画布语义一致）。
- 分屏画布点按逻辑同步改：占位态点画布 = 进入（原逻辑会弹选择器，语义错）。

### ② DockBar 苹果 CarPlay 风格重画

用户原话「下面导航栏实在太丑了，想要苹果互联风格的图标和导航栏」。旧版是 Vivo
carmode 复刻：浮起圆角条 + 竖分隔线 + 图标下带文字，确实不像 CarPlay。逐条对齐：

- 通栏贴底（DOCK_SIDE/DOCK_BOTTOM 归零）、无圆角；94% 近黑 + 顶部 1px 高光模拟
  玻璃上沿。恒深色不跟主题 —— CarPlay 在浅色主题下底栏也是黑的，这是风格的一部分。
- 纯图标无文字、无分隔线，五键等宽铺满；图标 30dp 白色细线几何（线宽统一 7%、
  圆头圆角）：首页=圆环（CarPlay home 键就是白圈）、地图=实心导航箭头、音乐=♫
  连尾双音符、其他=iOS 四圆角方格、退出=电源。
- 选中态 = 纯白 + iOS 式 4dp 小圆点；未选中 55% 白。
- `applySkin()` 保留但只重算选中态（HomeActivity 换肤路径不变）。

**验证**：javac 类型检查；真机项见 TODO P0-9。

**遗留**：占位卡期间的槽 2 不建 VD、不起应用进程 —— 若用户从不点，网易云完全不启动，
这正是需求；后台「回收槽 2」类设置项将来要考虑占位态的口径。

---

## 批次 CD — 用户三连报：只能点不能滑 / 边角点不到 / 歌词页回桌面变首页

三个现象，三个独立根因，全都不是批次 CC 的簿记问题 —— CC 修的是"换算口径"，
这三条分别是"命令通道性能"、"进程兼容位"、"Activity 重建"。

### ① 只能触摸、不能滑动 —— 命令通道「跟手」被坐实为死路

`TouchForward.stroke` 旧跟手模式把一条滑动拆成一串 `input swipe` 段（每 ≥2px 一段）。
每段的执行链是 `Caps.exec` → **fork 一个 su 进程**（Magisk 200~600ms）→ `input` 进程
再走完手势时长 → `run()` 里还串行排队（单 looper + f.get 阻塞）。手指 60Hz 划 1 秒 =
几十条命令压在队列里，应用收到的是一堆互不相干的微型拖动，中间隔着数百毫秒 ——
滚不动、更甩不起来。点击（一条命令）反而正常，于是「只能点、不能滑」。

**修**：命令通道对齐车联助手 —— **抬起后发一条完整 swipe**（真时长，50~2000ms），
短手势仍 tap；MOVE 只做 moved 判定不再发包。真跟手只有守护进程中继能提供（它本来就
是逐事件原样转发，不受影响）。半路从中继退回命令通道的手势按「无 DOWN」重建状态
（旧代码 lastX=0 会导致一条从 (0,0) 出发的鬼畜 swipe）。「跟手」开关删掉
（`model.touchFollow` 字段留档兼容，无行为）。

### ② 网易云边角点不到 —— 老进程从没吃到 FORCE_RESIZE_APP

批次 BB 注释宣称「写完 override 对运行中的任务也会即时重算」—— 真机证伪。
`am compat enable` 写的是**之后新起的进程**读的兼容配置；网易云带着主屏上的老进程
被 move-task 进画布时，FORCE_RESIZE_APP 常常没吃到它头上，letterbox 黑边一直在，
边角的点击全落在黑边上（中心点得到、边角点不到 = letterbox 的指纹）。

**修**：`relaxCompat(ctx, pkg)` 首次对某包写兼容位后 **force-stop 一次**，让随后的
冷启动（exists 检查自然变 false）吃进新配置；prefs 标记 `compat_written_<pkg>`
保证只杀这一次 —— 之后搬屏依旧保运行状态，播放/歌词不再被打断。
（首杀只发生在装新包后的第一次部署，代价是那一次部署会重启目标应用。）

### ③ 歌词页回桌面再进来变首页 —— 每次画布 resize 都在销毁重建 Activity

「桌面」键本身很干净（showSplit + Dock 回来，不杀不迁）。但 showSplit/expendSlot
会改画布尺寸 → VD resize → 对应用这是一次 **configuration change**
（screenSize/density 都在默认变化集里）→ 应用没声明 configChanges 时 Activity
被销毁重建 → 页内状态归零 → 歌词页变首页。进出单应用、收展 Dock、拖占比
全都触发一遍。车联助手没这问题纯粹因为它窗口尺寸恒定，应用一辈子不经历 size change。

**修**：模块新增 **H4 hookConfigChangesAbsorb** —— hook
`ActivityThread.performLaunchActivity`，launch 前把
ActivityClientRecord.info.configChanges 补上
KEYBOARD|KEYBOARD_HIDDEN|ORIENTATION|SCREEN_LAYOUT|UI_MODE|SCREEN_SIZE|
SMALLEST_SCREEN_SIZE|DENSITY|FONT_SCALE 各位 → 系统不再销毁重建，改走
onConfigurationChanged（窗口照常重排，页内状态保住）。不吸收 LOCALE：
语言变化仍走重建。验口：`logcat -s SeagullLsp` 应出现
`H4 hookConfigChangesAbsorb OK`。

### 验证

- javac（JDK17 --release 11，R.java 取自 v1.0.a0fe02f 反编译）全量过。
- 真机口径：
  1. 滑动：画布内上下滑列表应能滚动、能甩（首帧不跟手属预期 —— 命令通道本就
     不跟手，守护进程在位时才逐事件跟手）；
  2. 边角：装新包后第一次部署网易云会重启它一次（兼容位进新进程），之后画布
     应铺满、四角按钮可点；
  3. 歌词页：进歌词 → 桌面键 → 再进来应还在歌词页（需 LSPosed 模块加载，
     日志见 H4 OK）。

---

## 批次 CC — 反编译车联助手新版（base.apk）：触摸为什么"准"，两条不变量我们反着做了

### 目标

用户传上车联助手（com.leting）最新版 base.apk，要求反编译弄清"它的触摸怎么这么准"，
对照修海鸥。jadx 1.5.0 全量反编译（产物在 /workspace/tmp-leting/src，会话内临存）。

### 复盘（触摸"准"的真相 —— 不在注入器，在两条不变量）

**注入器毫无秘密**：PIP1/PIP2 的触摸分发器（`b1/d.java`、`b1/h.java`）与 7 月那版一字未改
—— `su -c input -d <id> tap/swipe`，异步 exec、不等待、不处理多指/CANCEL，当年报告点名的
"设计缺陷"全都在。**它准是因为它根本不需要换算坐标**：

- **不变量①：VD 尺寸永远严格等于触摸面尺寸**（`b1/b.java` surfaceChanged 回调）：
  `virtualDisplay.resize(surfaceW, surfaceH, dpi)` —— SurfaceView 每变一次，VD 同步跟一次，
  注入坐标 = View 坐标，1:1，全程零簿记。建屏时也是直接用 `SurfaceView.getWidth/Height`。
- **不变量②：密度恒定**：dpi 恒为主屏 densityDpi（`c.f3501b` 建屏时取一次），resize 只动
  像素尺寸不动密度 → 点击期间应用绝不发生 density 重配/重排。

我们恰好在这两条上反着做（`MirrorSlot.syncSize` 旧注释自己写着"本地簿记先行，触摸换算
立即用新值"）：

- root 守护屏路径 resize 是**异步且无确认**的：簿记先写成新尺寸，真实 resize 排队走守护
  进程。窗口期里（乃至某些 ROM 静默拒绝 resize 时**永久**）"簿记说新尺寸、屏还是旧尺寸"，
  fx/fy 恒 1，点击整体偏移 —— 这才是「触摸不准」的主根因，批次 AD/AE 修的"比例映射"
  在簿记被污染后照样失真。
- in-process 路径 `vd.resize()` 抛异常时簿记也已先行更新 —— 同病。
- `PipBoard.syncCanvasSize` 在每次 DOWN 上 `dpiFit(w,h)` 重算密度 —— 点击可能触发应用
  density 重配 + 全量重排，屏上元素位置瞬移，手感就是"不准"。

**网易云防跳不是差距**：车联助手 xphook 对 `com.netease.cloudmusic.iot` 挂 H1~H6
（startActivity/startActivityForResult/Context 全入口注入 setLaunchDisplayId，判定=
「Activity 当前 displayId>0 且目标是网易云自己的 Activity」，`injectNeteaseDisplayId` 用
反射 ActivityOptions.fromBundle —— 我们批次 AG 已证明这在真机上必失败，换成了
putInt(KEY_LAUNCH_DISPLAY_ID)）。海鸥的 C1~C6 + C0 总闸（Instrumentation.execStartActivity）
覆盖面更全。这段逐行比对后确认无需改。

**部署链同样无差距**：锚点 Activity → `am stack move-task` 搬锚点 stack（`c1/h.d()`，
带 sleep 0.15 的 awk 脚本）→ 冷启动 API → `su am start --display` 兜底 —— 海鸥
`moveToAnchorRoot`/`launchOnDisplay` 一一对应。

### 改了什么

1. `MirrorSlot.syncSize`：签名去掉 dpi 参数（**密度恒定**，沿用建屏值）。root 路径改为
   `PrivClient.resize` **确认成功才记账**（`setSizeBookkeeping`，SIZE_LOCK 三元组原子更新）；
   失败保持旧尺寸并打日志 —— 在途/失败期间触摸按旧尺寸比例换算，与屏上被缩放的内容
   严格对齐。失败日志也是「root resize 被 ROM 拒绝」的唯一可见信号。
2. `MirrorSlot.deploy` root 重挂分支：同样的"确认后记账"，去掉簿记先行。
3. `MirrorSlot` 新增 `SIZE_LOCK` + `setSizeBookkeeping`；`onTouch` 修一处笔误
   （sy 回退误用 `transformer.scaleX()` → `scaleY()`）。
4. `PipBoard.syncCanvasSize`：DOWN 校准只传尺寸不传密度 —— 建屏/挂面（surfaceChanged →
   attachTo/deploy）才由 dpiFit 定密度，点击期不再触发应用重配。

### 验证

- javac（JDK17 --release 11，与 build.sh 同参；R.java 取自上一版产物反编译补齐）全量过。
- 真机口径：装新包 → 进画中画拖动分隔把手改占比 → 立刻点击高德缩放按钮/网易云按钮，
  落点应与看到的位置一致（改占比后第一下就准，不再要等第二下）；`logcat -s SeagullTouch
  SeagullLsp` 里 root 屏应出现「root 尺寸校准确认」，若出现「root resize 失败」请截图发回
  —— 那说明这台 ROM 的守护进程 resize 被拒，触摸会自动按旧尺寸比例换算保持准确。

### 遗留

- 车联助手的 VD 是 in-process 私有屏（flags=0，零依赖守护进程 resize）；海鸥 root 守护屏
  的 resize 若真机日志显示被 ROM 拒绝，下一步就是把 root 屏的尺寸变更也改走 in-process
  VD（或屏建成固定尺寸、触摸恒比例换算），真机日志出来再定。
- 车联助手 `onResume` 每次都重跑迁移+部署（幂等自愈）；海鸥已有 healSlotSoon + 巡检，
  覆盖面等价。

---

## 批次 BB — 截图坐实两件事：网易云搬屏路径漏写兼容位（黑边真因）+ 进应用自动收起导航栏

### 目标

用户发两张真机截图：① 网易云在画布里**左右对称黑边各 ~9%、窗口只有 ~82% 宽**（标准
size-compat letterbox 形态，不是竖版、不是错位）；② 底部 Dock 导航栏希望进应用时能收起来。

### 复盘（黑边真因终于闭环）

- 批次 Z 把 `relaxCompat` 提到「起进程之前」，但只覆盖**冷启动**路径；`launchOnDisplay`
  的「已有任务 → moveToAnchorRoot 搬屏」路径**整个跳过** relaxCompat —— 网易云带着主屏上的
  旧兼容态被 move-task 进画布，`FORCE_RESIZE_APP` 从来没写到它头上。这与用户截图严丝合缝：
  每次部署网易云都「搬屏成功（不杀进程）」，兼容位从未生效，letterbox 一直在。
- 批次 AH 曾在「搬任务路补兼容位」，但补的是 `moveToAnchorRoot` 内部一处；从 deploy/
  healSlotSoon/巡检进入的其他 `launchOnDisplay` 路径仍然漏。这次把 relaxCompat 提为
  `launchOnDisplay` 入口第一条，**所有路径无差别先写兼容位**。

### 改了什么

1. `RootOps.launchOnDisplay`：`relaxCompat(pkg)` 提到 exists 判断之前（批次 Z 注释迁移保留）。
   写完 override 对运行中任务也会即时重算（ActivityRecord onOverrideChanged → 重排），
   搬屏前写同样有效；即使某 ROM 不即时生效，+8s 的 ensureFilled 巡检也会用已写好的
   兼容位冷启动修复，两条路都通。
2. **进应用自动收起导航栏**（`HomeActivity`）：`setDockCollapsed(true)` 收起 = Dock 滑出屏外
   + pager 底边距（dockH）归零 → 画布长高 → surfaceChanged → VD resize，应用窗口拿到
   整屏高度。回桌面（首页/其他/翻页兜底/键条「桌面」）一律 `setDockCollapsed(false)` 展开回原位。
   不依赖 `pip.isSingle()` 时序（expandSlot 里先收栏后 showSingle）。
3. **键条第三键「导航栏」**（`PipBoard.buildKeybar`）：单应用里手动唤出/收起 Dock ——
   `toggleDock()` 只动 translationY 不改边距（浮层，不触发 VD resize，应用不闪一帧）。
   键条从 [返回|桌面] 变 [返回|桌面|导航栏]。

### 验证

- javac 类型检查过；自检全过。
- 真机口径：装新包（版本 `1.0.<短哈希>`）→ 进网易云 → 导航栏应收起、画布满屏 →
  若仍 letterbox，8s 后应看到「未铺满 → 已冷启动修复」并铺满；键条点「导航栏」唤出 Dock。

### 遗留

- 若网易云黑边在冷启动修复后仍在，则是应用内部固定宽高比（自带黑底舞台），WM 层
  无解 —— 只能让画布比例贴近应用设计比例，留真机验证后再定。
- Dock 收起状态不落盘（会话内有效），回桌面必展开，符合「进应用收、回桌面出」直觉。

---

## 批次 AK — K1：常驻 root 守护扩展（直注触摸 + 实时任务监听 + 事件订阅）

### 目标

OneStep4 §A/§B/§E 思路落地：把"每条 root 命令 fork 一次 su"升级为常驻守护进程统一承接，
任务自愈从 2.5s 轮询升级为事件触发。**只借思路，实现全部自写**（依据 `ONESTEP-BORROWING.md`）。

### 改了什么

- **协议层 `PrivCodec`**：新增 8 个 op —— `CREATE/RESIZE/SURFACE/RELEASE`（AL 建屏用）、
  `ARM/CTRL`（AM 拦截用）、`WATCH/STATE`（事件订阅/快照）；新增 `EVT` 推送行与
  BUMP/ROUTED/WATCH 三类事件。`PrivCodecCheck` 扩到 39 项全过。
- **守护进程 `RootMain`**：`WATCH on` 把当前连接转为事件订阅（一连接一订阅者，
  EOF 自动摘）；有订阅者才挂 `TaskWatcher`，空订阅自动注销监听；`doMotion` 注入前
  `LaunchController.touchAt(displayId)` 刷新武装 TTL（AM 的触摸证据链）；
  `doState` 一行快照（watch/held/subs/ctrl/armed）。
- **客户端 `PrivClient`**：新增 create/resize/surface/release/arm/ctrl/state 封装；
  独立订阅通道 `subscribe/unsubscribe`（watch 线程只读 EVT 行，应答行丢弃）。
- **`TaskWatcher`（新）**：root 进程反射注册系统 `ITaskStackListener`。**刻意不解析
  RunningTaskInfo 载荷**——各 ROM 事务号与字段漂移，解析错一个字段就可能把"对槽的
  实例"当目标任务（m12 红线）。一切事件 300ms 节流后推 `EVT BUMP`，自愈决策全在
  桌面既有护栏（ensureOnDisplay：只搬不拉、对槽绝不动）。
- **`PipBoard`**：onResume `startWatch()`、onDestroy 退订；订阅在线巡检降为 8s 兜底拍，
  离线保持 2.5s；BUMP 触发 `selfHeal()`（毫秒级自愈），ROUTED 刷新提示。
- **`Caps`**：空气开关 `persist.seagull.rootbridge`（`rootBridgeOn` 10s 缓存 / `setRootBridge`
  / `rootBridgeLabel` 只读缓存——设置页 UI 线程不能 fork getprop）。

### 复盘

- **做对**：没另起 ServiceManager.addService 服务。计划里是 OneStep 式 Binder 服务，
  复盘时确认现有 PrivClient/RootMain 本来就是常驻服务雏形（真机验证过拉起链路），
  折叠进同一守护进程 = 复用 60s 自退出、uid 白名单、setsid 拉起三件套，风险最小。
  LocalSocket EOF 感知等效 linkToDeath。
- **做对**：TaskWatcher 的"只触发不解析"取舍。OneStep 把任务详情推给桌面自己决策；
  我们的任务拓扑更险（双槽 + 对槽任务同名），BUMP + 既有护栏是唯一不踩 m12 的路。
- **修正**：`PipBoard.startWatch` 最初把 `Caps.rootBridgeOn()` 判断留在主线程——
  缓存未命中时 getprop 会 fork 进程，onResume 直接卡 UI。整段挪进订阅后台线程。
- **主线程纪律（本批立规）**：`PrivClient.ensureForTouch()` 主线程只接受"已连接"
  （掉线立即 false，手势余量退回 `input -d` 通道）；launch/move 等只许后台线程走完整
  `ensure()`。任何"可能 fork su"的调用都不许出现在主线程调用图里。

### 验证

javac 编译过；PrivCodecCheck 39 项全过。真机验收项见 `UPDATE-CHECKLIST.md` K1（🟡）。

### 遗留

订阅连接上其余 op 照常受理（无害：客户端不会在订阅连接上发请求）——协议上留了口子，
真机验收后若要用再收紧。

---

## 批次 AL — K2：root 上下文 TRUSTED+PUBLIC 虚拟屏（跳主屏根治）

### 目标

OneStep4 §C 思路落地：私有屏"别的应用不许往里放东西"是跳主屏类问题的根源；
TRUSTED 位只有 root 上下文拿得到。屏由守护进程（uid 0）建，任务"生在画布"。

### 改了什么

- **`RootMain`**：`doCreate/doResize/doSurface/doRelease`。建屏用
  `ActivityThread.getSystemContext()`（app_process 里拿系统级 Context 的唯一正路，
  DisplayManager 注册在它上面）拿 DisplayManager；flags 走 `TrustedFlags.candidateFlags()+
  normalize` 候选降级（与本地 TRUSTED 路同一套序列），建后校验 Display flags TRUSTED 位，
  `HELD` 表持有（守护进程退出 = 屏全拆）。
- **surface 跨进程**：`Surface.writeToParcel` + `Base64(NO_WRAP)` 过行协议
  （NO_WRAP 无空白，行协议天然装得下），守护进程 `Surface.CREATOR.createFromParcel`
  还原挂载；空 blob `-` = 摘面（画布离场但屏与任务都留着）。
- **`MirrorSlot`**：`deploy` 加 root 优先路——`Caps.rootBridgeOn() && PrivClient.ensure()`
  先试 `PrivClient.create`，成则 `rootBased=true` 走 `finishDeploy` 公共段，失败回落
  本地三路（私有屏→TRUSTED→投影），行为与 AJ 一致；已有 root 屏时只 resize+挂面。
  `finishDeploy` 抽出公共段（relaxCompat→搬任务→冷启动→自愈→武装），root/本地同款。
- **root 分支全覆盖**：`syncSize`（本地簿记先行，触摸换算立即用新值，真实 resize 排队）、
  `nudgeLayout`（两拍抖动整段走守护进程 resize，专用线程 sleep 不占别人的路）、
  `detachSurface`（摘面不拆屏）、`teardownVd`（拆屏幂等 + **不无条件 disarm**——
  武装是全局单源，拆 A 槽不能解掉 B 槽的武装，过期由 5s TTL 自然失效）。

### 复盘

- **做对**：CREATE 不在时传 surface，单独走 SURFACE 事务——建屏（慢、可能降级重试）
  与挂面（画布每次 surfaceChanged 都来）解耦，画布重建不用重 建 屏。
- **做对**：跨槽武装保护。最初 teardownVd 里无条件 disarm 会误杀另一槽的武装路由，
  改为不在这里 disarm。
- **实测待验**：TRUSTED+PUBLIC 组合在 Android 14 上 PUBLIC×SHOW_WHEN_LOCKED_INSECURE
  冲突规避、IME 能否弹进画布——都是真机验收项（R7/R8 🟡）。
- **取舍**：密度策略（OneStep §F）不引入，280dp 基准已实测有效。

### 验证

javac 编译过。真机验收项见 `UPDATE-CHECKLIST.md` K2（🟡：dumpsys display 查 trusted/public、
点歌词不跳主屏、网易云 8s 铺满、IME 实测）。

### 遗留

无（本批范围）。

---

## 批次 AM — K3：IActivityController 全局启动拦截（不依赖 LSPosed）

### 目标

OneStep4 §D 思路落地：system_server 把全系统每次 Activity 启动先问控制器——
一条通道管全部应用，LSPosed C0 总闸漏勾的作用域（QQ 音乐/百度地图）一并覆盖。

### 改了什么

- **`LaunchController`（新，root 侧）**：
  - 安装：反射 `setActivityController(controller, false)`，优先 2 参重载回落 1 参；
    uid 0 直接过 SET_ACTIVITY_CONTROLLER 权限。
  - 决策（**宁放行不误拦**）：武装有效（ARM 登记的 displayId↔嵌入应用 + 5s 内有注入
    触摸）+ 目标≠嵌入应用自身 + 非 HOME/SECONDARY_HOME + 无 FLAG_FORWARD_RESULT
    + 不在 bypass 窗口（3s，防改道自锁）才拦；**解析/决策任何异常一律放行**。
  - 动作：先记 bypass，独立线程 `startActivityAsUser` 原意图原 flags 换落点屏
    （控制器回调在 system_server 启动关键路径上，重启动的 binder 往返绝不串行在里面），
    推 `EVT ROUTED pkg displayId`。
  - **回复字节纪律**（最初三目表达式写混过，改为显式分支）：activityStarting
    写 0(拦)/1(放)、activityResuming 恒 1（拦恢复=卡死应用）、
    appCrashed/appANR/systemNotResponding 恒 0（走系统默认，写 1 误杀应用、写 -1 卡死系统）。
  - `readInterfaceToken` 是隐藏 API，SDK jar 没有——反射调用。
- **`RootMain`**：`doArm`（displayId≤0 或 pkg="-" = 解除）、`doCtrl`、`doState`。
- **`MirrorSlot.finishDeploy`**：部署成功即 `arm(displayId,pkg)+ctrl(true)`（空气开关
  关闭时跳过——行为与 AJ 一致）。

### 复盘

- **做对**：豁免清单照思路不抄码。OneStep 的豁免集（HOME/result 回传/短 bypass/
  异常放行）是踩过坑的产物，语义全部吸收，实现自写。
- **做对**：拦截改道与 C0 hook 并存不冲突（C0 在应用进程 execStartActivity、控制器在
  system_server AMS 入口，控制器先到且覆盖面更大）——原计划的 `persist.seagull.c0`
  降级开关没有实际场景，未加（清单 AM-R6 已记偏差）。
- **风险认知**：IActivityController 全系统唯一，注册会顶掉 Monkey 等；system_server
  持有控制器 binder，守护进程死亡 = system_server 侧 binder 清理自动解除拦截，不留僵尸。
- **红线意识**：控制器崩溃/卡死 = 全系统启动瘫痪。因此异常放行是第一原则，
  拦截判定只用内存态、零 IO、改道走独立线程。

### 验证

javac 编译过。真机验收项见 `UPDATE-CHECKLIST.md` K3（🟡：零跳屏闪现、HOME 正常、
分享/登录流不碎、未勾作用域应用改道、下线解除）。

### 遗留

armed 状态在守护进程重启后丢失（内存态）——桌面部署时会重 arm，可接受。

---

## 批次 AN — K4：高德导航信息卡片（官方车联服务接入）

### 目标

OneStep4 §H 的数据源是高德官方开放接口（不是 OneStep 私有物）——自写协议实现，
桌面顶栏恢复导航播报卡片（旧导航信息区批次 R 前后已删）。

### 改了什么

- **`AmapNavClient`（新）**：bind `com.autonavi.minimap.service.NAVIGATION_SERVICE`
  （包名可配 `LauncherModel.navPkg`）。构建链没有 aidl 工具 → **控制/回调两端 Binder
  全部手写 transact**：控制端 ILinkSdkControl（1=authenticate/3=register/4=unregister），
  回调端 ILinkSdkCallback（1=onEvent/2=onEvent+fd，fd 里是大包 JSON）。载荷明文与
  AES-GCM 信封双解（`{encrypted,content}` → aad|key|nonce|密文，GCM tag 128）。
  `datas[].type==4` 是导航状态，取 8 个字段进 `NavState`。
- **数据保鲜**：8s 无更新判过期清空；onServiceDisconnected/onBindingDied/onNullBinding/
  强杀高德四路全清；断连重绑由 `start()` 幂等承接。
- **`NavCard`（新）**：半透明黑胶囊（转向黄 + 本段剩余/速度 + 路名 + 全程剩余）；
  maneuverId→文本箭头映射（缺图给直行箭头并记日志补映射）；无导航 GONE 不占位；
  `setEnabled` 打开时立即恢复上一次状态；`setForcedHidden` 给系统 PiP 模式用。
- **接线**：`LauncherModel` 加 navEnabled/navPkg（save/load/factoryReset 三段同步）；
  `HomeActivity` buildUi 挂卡、onResume 同步开关 + 起/停高德绑定、onDestroy/皮肤重画
  前 detach 摘订阅（单例活得比页面久，不摘会双份回调持死旧树）；系统 PiP 模式
  `setForcedHidden(true)`；设置页"系统"分区加「导航与增强」组（卡片开关 + rootbridge
  开关 + root 桥接快照行）。

### 复盘

- **做对**：车机纪律——只有信息没有按钮，司机看的不是让司机点的。
- **做对**：NavState 类限定符（`AmapNavClient.NavState`）——最初漏了限定符三处引用
  编译失败，编译器兜住。
- **协议事实**：事务号/datas[].type/字段名都是高德 LinkSDK 的公开互操作事实，
  逐条写在 AmapNavClient 头注释，版本漂移时按注释对表。
- **风险**：高德版本升级可能改字段名/加密策略——解析失败只丢数据不崩（Throwable 兜底），
  8s 过期自然清空。

### 验证

javac 编译过。真机验收项见 `UPDATE-CHECKLIST.md` K4（🟡：开导航实时更新、结束 8s 消失、
强杀清干净、画中画无回归）。

### 遗留

车机版高德（com.autonavi.amapauto）是否开放同一 action 待实测；不开放时 navPkg 配置
留作切换口，通知监听兜底不在本系列范围。

---

## 批次 AK~AN 复盘（OneStep 借鉴系列总结）

### 预期 vs 实现（三处有意偏差，全部记录在案）

| 计划 | 实现 | 为什么 |
|---|---|---|
| K1-R2 ServiceManager.addService 注册 Binder 服务 | 沿用 LocalSocket 行协议守护进程 | 现有骨架已在真机验证；uid 白名单+私有协议同等安全边界；EOF 感知等效 linkToDeath |
| K1-R7 新建 RootBridgeClient | 扩展 PrivClient | 同一进程同一连接池，两个客户端类只会双倍维护 |
| K3-R6 `persist.seagull.c0` 降级开关 | 未加 | root 控制器与 C0 hook 叠加不互斥（一个 system_server 入口一个应用进程入口），无降级场景 |

另有一处**刻意简化**：TaskWatcher 不解析任务详情只推 BUMP（防 ROM 字段漂移误动对槽任务），
自愈决策全在桌面既有护栏。

### 协议与开关的最终形态

- 通道：abstract socket `seagull.privd`；主连接一请求一应答（seq 对账），订阅连接单向推 EVT。
- 事务：`PING/LAUNCH/MOTION/MOVE/MOVE_ROOT/REMOVE/CREATE/RESIZE/SURFACE/RELEASE/ARM/CTRL/WATCH/STATE`。
- 事件：`EVT BUMP`（任务栈变化）/`EVT ROUTED pkg displayId`（拦截改道）/`EVT WATCH on`。
- 开关：`persist.seagull.rootbridge`（1=新链路，0/缺省=AJ 行为），设置页可切，
  getprop/setprop 均子线程 + 10s 缓存。
- 生命周期：守护进程 60s 无客户端自退出；订阅在线即不退；守护死 = root 屏全拆 +
  system_server 侧控制器/监听 binder 自动清理；桌面断线 = 订阅自动摘。

### 风险清单（现状 / 触发条件 / 缓解）

| 风险 | 现状 | 触发条件 | 缓解 |
|---|---|---|---|
| IActivityController 被 ROM 限制/裁剪 | install() 失败返回 false | ROM 删除重载或权限收紧 | ctrl(false) 照旧；跳主屏类问题回落 C0 hook + 轮询自愈（AJ 行为） |
| 控制器顶掉 Monkey 等既有控制器 | 注册即独占 | 用户同时跑 Monkey/自动化工具 | 无解（系统语义）；rootbridge 关掉即恢复 |
| TRUSTED flags 在不同 ROM 差异 | TrustedFlags 候选降级 + TRUSTED 位校验 | 某组 flags 被拒 | 逐候选降级；全被拒回落本地三路 |
| root 屏上 IME 不弹（PUBLIC 未生效） | 未验证（🟡 R7） | 真机实测 | 输入仍可回主屏输入框或外接键盘；不阻塞部署链路 |
| 守护进程被 LMK/用户杀死 | 屏全拆、拦截/监听自动解除 | 极端内存压力或手动 kill | 下一次操作 ensure() 重拉；PipBoard 巡检兜底拍一直在 |
| 高德协议版本漂移 | 解析 Throwable 兜底 + 8s 过期 | 高德升级改字段/加密 | 卡片静默消失不崩；按头注释对表补字段 |
| 拦截误伤（预测外的启动路径） | 豁免从宽 + 异常放行 | 用户反馈某应用启动被吞 | rootbridge 开关秒级关闭；armed TTL 5s 自愈；STATE 行定位 |

### 做对的三件事（对后续批次的纪律）

1. **主线程纪律**：一切可能 fork 的调用（ensure/getprop/subscribe）禁止出现在主线程
   调用图；主线程只接受"已连接"快路径。本系列三次踩线三次当场修。
2. **全局单源不互踩**：武装是全局单源——拆槽不 disarm（TTL 自然失效）、订阅是全局单源
   ——页面销毁即退订、空订阅自动注销系统监听。
3. **宁可降级不可卡死**：每条新链路都有"失败→旧路"的完整回落，且回落路径行为
   严格等于 AJ（空气开关验证口径）。

---

## 批次 AJ — 反编译网易云 iot 版：铺满问题的终极根因（PORTRAIT 烙印）+ 密度抖动强制重建

用户要求反编译网易云看为什么不能铺满。反编译对象：`com.netease.cloudmusic.iot`
（用户上传的"网易云.apk"，证实画中画2 绑的是 IoT 版）。工具：pyaxmlparser（manifest）
+ apktool 2.9.3（smali/resources）。

### 反编译证据链

1. **manifest**：`targetSdk=29`、`resizeableActivity=true`、`android.max_aspect=2.4`、
   所有 activity `screenOrientation=SENSOR`、`configChanges=0x620`
   （SCREEN_SIZE|UI_MODE|KEYBOARD_HIDDEN，**不含 DENSITY=0x1000** —— 这个伏笔决定
   修复手段）、主题链 `vg→l→x→lk→…→Theme.Material.Light.NoActionBar`，无
   windowIsFloating/windowFixedWidth（排除浮动窗口假说），`windowBackground` 是
   深色 drawable（黑边=窗口背景裸露）。
2. **base/b.attachBaseContext（所有 iot 界面的基类）** —— 根因：

   ```java
   DisplayMetrics dm = v1.b(null);      // activity=null！
   // v1.a(null) → Application.getSystemService(WINDOW_SERVICE).getDefaultDisplay()
   //              = 进程默认屏 display 0（手机主屏，竖屏 1080x2400，ratio≈0.45）
   float ratio = dm.widthPixels / (float) dm.heightPixels;
   if (ratio <= 1.3f) {                  // 竖屏主屏必然命中
       Configuration c = new Configuration();
       c.orientation = ORIENTATION_PORTRAIT;
       applyOverrideConfiguration(c);    // 烙死，onConfigurationChanged 永不重算
   }
   ```

   三个致命点：读的是 **display 0**（不是 activity 所在屏）；判定**只在 attach 时
   跑一次**；PORTRAIT override 是应用进程内部的，**compat/尺寸抖动都改不掉**。
   移到横屏画布后 UI 仍按竖屏配置渲染 → 四周黑边 + 触摸按满窗口映射全偏。

3. **为什么既有 D 段没生效**：`hookPortraitConfigOverride`（批次 AA）hook 点正确
   （ContextThemeWrapper.applyOverrideConfiguration，PORTRAIT→LANDSCAPE），iot 包也
   在 TARGETS 里 —— 但它只在 **attachBaseContext 时**触发；搬任务路部署的是在
   手机上早已初始化完的旧 activity 实例，attach 早就跑过了，hook 永远没机会。
   冷启动修复（批次 AI）能重建进程，但杀进程（断音乐/导航）。

### 修复：密度抖动 = 不杀进程的 activity 重建

网易云 `configChanges` 不含 DENSITY → **密度一变 activity 必重建**（重跑
attachBaseContext → D 段把 PORTRAIT 改写为 LANDSCAPE → 横屏渲染铺满），进程不死、
音乐不断。`nudgeLayout` 升级为两拍：尺寸 ±1px（可缩放应用重排）+ 密度 ±8 再回
（触发重建，±8 肉眼无感，1s 内完成）。铺满巡检从 6s 推迟到 8s（避开抖动窗口，
防止重建中途误判未铺满而误杀进程）。

### 验证口径（真机）

- 部署画中画 8 秒内应铺满；`logcat -s SeagullLsp` 应出现
  `D 改写 applyOverrideConfiguration: 竖屏 → 横屏 (com.netease.cloudmusic.base.b…)`
  —— 这行就是 hook 生效的直接证据；
- 若一直不出现该行 → 模块没注入网易云进程（查 LSPosed 作用域）；
- 铺满巡检日志（`logcat -s SeagullCar`："铺满巡检 槽 n: …"）与「画中画体检」报告
  仍可作为兜底证据。

---

## 批次 AI — 8E96 无效后的深度排查：守护进程静默误注主屏（实锤）+ 铺满探测自修复 + 画中画体检

用户反馈批次 AH 仍无效：网易云不铺满、两应用触摸全偏。深度排查结论：

### 实锤①：守护进程注入可能一直把事件注到主屏（fail-closed 修复）

[RootMain.buildMotion] 里 `MotionEvent.setDisplayId` 是 @hide 方法，反射失败时旧代码
**只打一行警告、继续注入** —— 事件没带 displayId 就落到主屏 (display 0)。表现：

- 画布里的应用触摸全错（事件去了主屏），高德网易云一起错，与应用铺不铺满无关；
- 主屏上只是零星误触，用户看不到明显 chaos，只有"触摸位置不对"这一个可感症状。

**修复**：反射失败 → 拒绝注入（recycle 事件、返回 err）→ TouchForward 收到 err 把
本次手势余下事件退回 `input -d <id>` 命令通道（displayId 是命令行参数，无此问题）。
宁可不响应，不可注错屏。注意：守护进程是老代码的话不重启不会更新 —— 验收前先
重启一次手机。

### 实锤②：铺满与否第一次有了现场证据链（不再靠猜）

此前「不铺满」的修复（兼容位、布局抖动）都是盲打：不知道窗口在 VD 上的实际帧。
本批把探测做进应用：

- **RootOps.windowFrameOnDisplay / displayWindows**：解析 `dumpsys window displays`
  （兼容 `mDisplayId=N` / `Display #N` 两种头格式），取目标屏上窗口的 frame=[l,t][r,b]。
  解析失败一律返回空/null，**宁可漏修不可误杀**。
- **RootOps.ensureFilled**：窗口帧任一轴 < 屏尺寸 92% → force-stop + 在该屏冷启动
  （deploy 时已写好兼容位，新进程必然按屏尺寸布局）。
- **PipBoard 铺满巡检**：部署 6 秒后自动跑一次（抖动 2s/4.5s 之后才判定），
  结果进 `logcat -s SeagullCar`（"铺满巡检 槽 n: …"）。
- **设置 → 系统 → 画中画体检**：列出每块虚拟屏的尺寸 + 每个窗口的帧 + 铺满百分比
  + 结论（✓/✗），截图即可反馈；**画中画修复** = 手动冷启动最后手段。

### 为什么批次 AH 抖动可能没用（留档）

抖动强制 config change，对"可缩放但布局停旧尺寸"的应用有效；对真·size-compat
（应用拒绝 resize，WM 层 letterbox）无效 —— 那类只有冷启动 + 兼容位能救。
铺满巡检的探测结果会告诉我们到底是哪一类：体检里窗口帧本身不满 = size-compat
（巡检会自动冷启动）；窗口帧满但画面仍有黑边 = 应用自绘边距（另一类问题）。

---

## 批次 AH — 「网易云不铺满 + 高德/网易云触摸全偏」：搬入后布局抖动 + 搬任务路补兼容位

**用户截图坐实**：网易云在画布内四周留黑边不铺满（顶部细、底部大、左右对称），且
两个应用的触摸都不准。

### 统一根因：搬任务路缺两样东西

部署首选「搬已有任务」（move-task，保导航/播放状态）。这条路此前：

1. **relaxCompat 从未执行** —— 兼容位只在冷启动路（launchOnDisplay）里写。应用被
   搬进虚拟屏时进程还是旧的（兼容位只对新进程生效），FORCE_RESIZE_APP /
   NEVER_FIX_ORIENTATION 都吃不到，非可缩放应用维持旧尺寸 → 画布内留黑边。
2. **没有任何重排时机** —— surface 挂载时的 resize 若与旧尺寸相同是 no-op；应用
   窗口停在搬入前的尺寸、卡在画布一角。触摸按"满屏比例"换算（TouchForward 逐轴
   映射的前提是应用铺满 VD），点在可见内容上自然全偏 —— 两个应用一起偏。

### 修复

**① relaxCompat 提到 deploy() 里两条部署路之前**（MirrorSlot.deploy）：搬任务路
也先把兼容位写好，当前进程吃不到没关系，之后任何一次冷启动都会铺满。

**② 布局抖动 nudgeLayout**：VD 高度 -1px 再 450ms 后回弹 —— 强制系统对这块屏发
一轮 config change，画布里的应用按当前 VD 尺寸重新布局、铺满。不杀进程、不丢
导航/播放状态。触发点：

- 部署成功后两拍（+2s / +4.5s，给搬入/挂面留完成时间）；
- 点后自愈"已搬回"后（healSlotNow）；
- 巡检搬回"已搬回"后（repinRun）—— 跳走搬回同样存在旧布局问题。

配套：vdDpi 字段随每处 resize（deploy / reattach / attachSurface / syncSize）
记录，抖动回弹时保持 dpi 不变；回弹前校验 displayId 未变（屏重建则放弃）。

**验证**：javac --release 11 全树通过（167 class）。
真机口径：重新部署画中画 → 2~5 秒内应用应自动铺满画布 → 触摸位置随铺满自动归位。
若抖动后仍不铺满（应用真的拒绝 resize），强制重开一次该应用（进程吃到了
relaxCompat 的兼容位）即铺满 —— 这是一次性代价。

---

## 批次 AG — 「为什么网易云有的地方点了就跳主屏？」：C0 总闸 + 注入去 hidden-api 化

**目标**：用户要求网易云"像高德那样固定好"。先讲清机制再改代码。

### 为什么高德不跳、网易云跳

高德车机使用全程在一个 Activity 里（点击不启动新 Activity），没有"跳"的机会。
网易云点歌词/封面要启动**新 Activity**，而系统要把新 Activity 放到某个屏上——
画布是本应用自建的**私有虚拟屏**，系统判定"别的应用不许往里放"，
落点回落主屏，singleTask 任务整体被拉走。

### 病根（读码坐实两条，都在模块 C 段）

**① 6 个入口 hook 挂不全。** C1~C6 挂在 startActivity 的 6 个签名上，但应用进程内
所有 Activity 启动的**必经终点是 Instrumentation.execStartActivity**
（Activity.startActivityForResult 与 ContextImpl.startActivity 最终都调它）。
任何一条内部路径绕过这 6 个口就直接漏掉。

**② 注入对"已有 options"静默失败。** 旧 `injectDisplayId` 对应用自带的 options
Bundle 走 `ActivityOptions.fromBundle` 反射还原 —— fromBundle 是 @hide，
API 28+ 被 hidden-api 拦截，真机上**反射必失败 → 原样返回 → 一条都没注入**。
凡是网易云自带跳转参数的路径（它的页面转场基本都带）等于裸奔。

### 修复

**C0 总闸**（XposedEntry.hookExecStartActivity，挂在全部 TARGETS）：
枚举 `Instrumentation.execStartActivity` 全部重载逐条 `hookMethod` 挂载
（桩 jar 没有 hookAllMethods，且桩补了 `XposedBridge.hookMethod` —— Xposed
原始 API，所有框架版本都有，不受 api-82 桩限制）。规则：

- 启动方在主屏（displayId=0）→ 不干预，绝不能把手机上的正常使用钉进画布；
- 目标组件是本应用（或解析不出）→ 注入 launchDisplayId 留在画布
  ——「画布内导航不出画布」，这就是高德式固定；
- 目标是别的应用（外跳浏览器/分享）→ 不注入，外跳正常走。

**注入去 hidden-api 化**（injectDisplayId 重写）：对已有 Bundle 直接
`putInt("android.activity.launchDisplayId", id)` —— 该键是 AOSP
ActivityOptions.KEY_LAUNCH_DISPLAY_ID 的稳定字符串（API 26 起），
系统侧按同键读取、未知键忽略；应用自带的动画/共享元素参数原样保留。
零 hidden-api 依赖，C2/C4/C5 从"必失败"变"必成功"。

**自检升级**（SettingsSectionActivity.lspCheckReport）：报告新增
「displayId 注入: N 次」—— C0 真正工作时计数 >0，用户不抓日志即可确认
"注入"这件事本身在发生，不再只看"进程挂载"。

**验证**：javac --release 11 全树通过（167 class，桩 jar 重打）。
真机口径：装新包 → LSPosed 确认模块启用 + 作用域 → 强杀网易云重开 →
进画布点歌词/封面 → 应不再跳主屏；自检里「displayId 注入」应 >0 次。

**遗留**：PendingIntent（通知栏点击）走系统进程，模块够不着 —— 那类跳转
仍靠批次 AF 的 2.5s 巡检搬回兜底。

---

## 批次 AF — 网易云「点歌词/封面就跳主屏 + 回桌面画布黑屏」：自愈通道补全 + 常驻巡检搬回

**目标**：用户实测两个症状：① 画中画里点网易云的歌词/封面等页面，应用直接全屏跑回
手机主屏；② 进入应用后返回桌面，画中画画布黑屏不再恢复。两个症状是同一条链：
singleTask 任务被系统拉回默认屏后，**所有搬回通道都没把它搬回来**。

### 病根：ensureOnDisplay 的保守放弃区间太宽

搬回链有三条通道：① 守护进程反射 ② `am stack move-task` ③ `am task move-task`，
但 ②③ 都依赖 `am stack list` 的文本可解析。真机上出现过解析不出（空段/格式差异）的
ROM —— 这时只剩守护进程一条路，它一旦失败就走 `return "am stack list 不可用且守护
进程搬屏失败，跳过自愈"`，**静默放弃**。表现恰好是：跳走 → tap 自愈两次全扑空 →
回桌面 healHome 也放弃 → 画布永远黑屏。

### 修复

**① 第④搬运通道：dumpsys（RootOps.ensureViaDumpsys）**

`dumpsys activity activities` 与 `am stack list` 是**两套完全独立的输出格式**
（`Display #N` 段头归口 + `Task{...#id}`，TaskScan 解析）。am stack list 解析不出时
它仍可能可用。通道内保持与解析路径同一条护栏：目标已在虚拟屏 → 不动；同名任务在
其他虚拟屏（别的槽的实例）→ 不动；任何屏都找不到 → ABSENT（只搬不拉红线不变）。
定位后走 moveTaskToDisplay（守护进程反射 → `am task move-task`）。

**② 常驻巡检搬回（PipBoard.repinRun）**

tap 自愈只在抬手后补两次（600/1600ms），跳页的开窗时序一变就全扑空。新增 2.5s 一拍
的巡检：两槽逐个 ensureOnDisplay（单线程串行，不并发打 su），检测到"已搬回"就
`redeployIfPossible` 补一次表面重挂。效果：**跳主屏从"永久黑屏"变成"最多 2.5s 自动
回到画中画"**，move-task 不杀进程，播放/导航状态不中断。

生命周期：onResume 里 `startRepin()`（幂等，先 removeCallbacks 再 post）；
onDestroy / cancelPending 的 `removeCallbacksAndMessages(null)` 自然摘除，无需 onPause。

只搬不拉的边界保持：应用真被用户退出（ABSENT）走既有 `relaunchIfAbsent` 节流重拉，
巡检**绝不重拉** —— 防止虚拟屏里叠出第二个实例（m12 双画布一起坏的教训）。

**验证**：javac --release 11 全树通过（166 class）。真机待验口径：
点歌词/封面 → 应用闪到主屏后 2.5s 内自动回画中画；返回桌面画布不再黑。

**遗留**：跳主屏瞬间主屏仍会闪现全屏应用一瞬 —— 根治要靠 LSPosed 模块
（setLaunchDisplayId 注入）或受信虚拟屏（uid=1000），巡检是模块失效时的兜底。

---

## 批次 AA — 网易云车机版强制横屏（反编译坐实两条病根）+ 画布键条（返回/桌面）+ 重挂载

**目标**：用户报「网易云车机版 3.1.0 竖版 / 没有底部导航 / 返回桌面后点不回去」，
要求像 hook 高德一样：强制横屏、进入应用固定底部键条（导航栏）、返回桌面能重新挂载。
先反编译 APK 找病根再动手。

### 反编译结论（jadx，com.netease.cloudmusic.iot，targetSdk 29）

1. **manifest 全家 `screenOrientation="sensor"`** —— 旧 H2 判据（竖屏系列 or
   UNSPECIFIED）对 sensor(4) 一条不改，首帧方向由 VD 自然方向决定 → 横屏不成立；
2. **IotActivityBase.attachBaseContext 宽高比 ≤1.3 时 `new Configuration();
   orientation=1; applyOverrideConfiguration(...)`** —— 在应用进程内把 Resources
   配置按竖屏摆，走 ContextThemeWrapper 层，WM 侧 H2 够不着 → 画布不够宽就整体切
   竖版形态（顶部 Tab）。反编译确认该应用**任何形态都没有底部导航栏**
   （sw1080dp-land / land = 左侧栏，port = 顶部 Tab），底部键条只能桌面自绘。

### 改了什么

1. `XposedEntry.java`：
   - **H2 判据扩写**：新增 `shouldRewrite(req, target)` —— 与目标同侧放行；
     异侧 / 竖屏系列 / 跟随类（sensor / fullSensor / user / fullUser / nosensor /
     behind / locked / unspecified）一律改 target。网易云 manifest 的 sensor 从此
     进门就改横屏；
   - **新增 D 段** `hookPortraitConfigOverride()`：hook 框架类
     `ContextThemeWrapper.applyOverrideConfiguration`（公开 API 不受混淆影响），
     只拦「显式 orientation=PORTRAIT」的 override，目标为横屏时改写成 LANDSCAPE，
     其余（含 AppCompat 合法调用）原样放行。独立 try/catch，失败不牵连 H1~H3。
2. `PipBoard.java`（画布键条）：
   - 每块画布 = 画布盒(box) + 底部键条(bar) 嵌套；键条【返回 | 桌面】两键，
     `KEYBAR_DP=34`，分屏预览模式隐藏，单应用铺满才顶出（`applyKeybar`）；
   - **键条挤压画布盒底边距**而非叠在画面上：SurfaceView 变小 → surfaceChanged →
     attachTo 按新尺寸 resize VD —— 私有 VD 无 SystemUI 导航栏、应用布局不知道
     要留边，物理让位是唯一不被盖的方案；
   - **返回键** = `RootOps.injectKey(displayId, 4)`（input -d <id> keyevent 4，
     注进应用）；**桌面键** = `ExitListener.onExit` 回宿主（无监听则本地降级
     showSplit）。键条 setClickable 吃掉自身区域触摸，不穿透；
   - 触摸纪律不变：单应用模式全量转发（DOWN 上 syncCanvasSize 校尺寸），分屏
     预览只切焦点/进应用。
3. `HomeActivity.java`：`pip.setOnExitSlot(...)` —— 键条「桌面」与导航栏「首页」
   同路径：showSplit + enableSwipe(true) + syncDock(HOME)。应用留在虚拟屏后台
   不杀，MirrorHost 只断 Surface 不拆屏，再点画布秒回。
4. `RootOps.java`：新增 `injectKey(displayId, keycode)`。
5. `MirrorHost.java`：`relaunchIfAbsent` 重载带 `force` —— 用户主动点画布 /
   键条属显式意图，绕过 60s 重拉节流（正是「返回桌面后点不回去」的挡板）；
   后台自愈仍走节流防连环 force-stop。
6. `AndroidManifest.xml`：xposeddescription 补 D 段说明。

### 验证

- javac --release 11 全树 0 错误（64 源文件，含历史 gen 的 R.java）；
- CI 构建（build-apk.yml）出包，versionName 1.0.<git 短哈希> 供核对。

### 真机验收清单

1. 画布选网易云车机版 → 铺满后应横屏无黑边（若仍竖版：先看 LSPosed 作用域
   是否勾了网易云 + 强杀其进程重开，再用「LSPosed 模块自检」看 D 段日志）；
2. 单应用底部应有常驻【返回 | 桌面】键条，应用画面不被盖（键条下应用窗口
   物理缩让）；
3. 键条「返回」应触发应用内返回；「桌面」退回分屏主页；
4. 退桌面后立刻点画布 → 应用应能重新挂上（不受 60s 节流限制）。

### 遗留

- D 段 hook 挂在 ContextThemeWrapper 上，凡显式竖屏 override 都会被改横 ——
  目标应用内的确要竖屏的页面（若有）也会被拉横，与 H2 口径一致，车机场景可接受；
- 键条按钮圆角按压态用了 setBackground(null) 切换，个别 ROM 上高亮可能不显，
  不影响功能。

---

## 批次 Z — 用户「不方便抓日志，直接改」：三条不依赖框架的确定性修法

**目标**：用户明确说不方便抓 logcat，要求直接改。没有现场日志时，能坐实的只有
「不依赖 LSPosed 是否注入」的那几条 —— 本批全部走 root 通道 + 应用内可见，
换掉任何一条都能单独解释用户看到的现象。

### ① 兼容位写在起进程之后 → 本次部署根本不吃（高德竖版黑边的直接病根之一）

`RootOps.launchOnDisplay` 的顺序原来是：
`am force-stop` → `launch`（成功后才）`relaxCompat(pkg)`。

而 `am compat enable FORCE_RESIZE_APP / NEVER_FIX_ORIENTATION` **只对之后新起的进程
生效**。于是：

- 本次部署：应用已经起来了，才写兼容位 → 进程不读，高德仍按 manifest 的
  `PORTRAIT` 建窗 → 塞进横屏画布就是竖版 + 左右黑边；
- 用户以为"改了没用"，其实是"这次没用、下次才好"。

**修复**：把 `relaxCompat(pkg)` 移到 `am force-stop` 之后、launch 之前，本次即生效。
删掉三处 launch 成功后的重复调用（单一口径，避免下次又被改回去）。

### ② 网易云点一下跳主屏：补一条不依赖模块的兜底

模块的 `setLaunchDisplayId` 注入（C 段）只在模块真被注进网易云进程时才生效；框架 /
作用域任一环没到位就静默失效，表现就是"点一下跳主屏"。而现有的自愈只在
**桌面 onResume** 时跑（`MirrorHost.healHome`），跳走之后桌面并不在前台，自愈永远
轮不上 —— 于是应用一直停主屏。

**修复**：`PipBoard` 在每次「抬手点击」后补两次延时自愈（600ms / 1600ms），走
`RootOps.ensureOnDisplay`（root 的 `am task move-task`），把被拉走的任务搬回画布。
这条与模块无关，模块失效时它就是唯一兜底。跳页开窗有几帧延迟，所以补两次。

### ③ 「模块到底有没有被注入」搬进应用内

用户抓不了日志，等价于**永远无法判断是"模块没注入"还是"注入了但 hook 没生效"**，
后面每批改动都只能靠猜。新增设置 → 系统 →「LSPosed 模块自检」：
root 跑一次 `logcat -d -s SeagullLsp`，据此直接给结论：

- 没装 LSPosed / 模块无日志 → 逐条列出"启用模块 + 作用域勾哪几个包 + 强杀重开"；
- 有日志 → 逐进程报「高德 / 网易云 / SystemUI 已注入 ✓ / 未注入 ✗」，未注入直接点名
  该补勾哪个包。

这样下一轮反馈能带上"自检结果"，不用再让用户去接 adb。

**验证**：`javac --release 11`（`libs/android.jar` + `libs/xposed-api-82.jar`）全树通过，
151 个 class 产出；三条改动均为纯逻辑/顺序调整，无新依赖。

**遗留**：本文三条都是"能坐实"的改动，不代表高德黑边只有这一个病根 —— 方向劫持
（H2）仍依赖模块被注入高德进程，需靠 ③ 的自检结果来判定还需不需要继续往下挖。

---

## 批次 Y — 用户三连报"还是不行"：一个是构建产物问题，一个是模块被自己吞了

**目标**：用户反馈高德画中画仍竖版黑边、网易云点一下仍跳主屏、并且明确说"模块像没
生效一样"。三条同时成立，指向的不是某条 hook 写错，而是**模块根本没有在目标进程
里跑起来**（或跑的是旧包）。本批只做能坐实的两件事，不再盲加 hook。

### ① 构建产物：版本号写死 1.0 → 用户可能一直装着旧包

`app/build.sh` 里 `aapt2 link --version-code 1 --version-name 1.0` 是硬编码的，带来两个后果：

- GitHub release tag 由 versionName 拼出（CI `TAG="v$VER"`），**永远都是 `v1.0`**；
  应用内「检查更新」是拿 `releases/latest` 的 tag 去掉 `v` 跟本机 versionName 比
  （见 `SettingsSectionActivity.checkUpdate`），于是**恒等于 → 永远回「已是最新」**。
- 用户侧看到的现象就是：仓库明明推了新批次、CI 也跑了，但"检查更新"说不用更新，
  他手里那个包还是批次 V 之前的 —— 之后每批模块改动都"像没生效一样"。
  批次 X 也记过一次"源码已改、产物没重建"，同源。

**修复**：`build.sh` 每次构建现算版本号 ——
`versionName = 1.0.<git 短哈希>`、`versionCode = unix 秒`。
短哈希让人眼能核对"手上这包是不是当前提交"（版本信息页会显示），
tag 也随之每次不同，`releases/latest` 指向最新包这条承诺不变。

### ② 模块加载：一个 try 包住三段 hook，H1 抛一次就把 H2 全吞了

`XposedEntry.handleLoadPackage` 原来把 A(SystemUI)/B(H1~H3)/C(网易云) 全塞在
**同一个 try/catch** 里。只要 H1 在某个 ROM 上抛一次（`findAndHookMethod` 签名不匹配
就会抛），后面的 **H2 方向劫持（高德铺满画布全靠它）和 H3 一条都装不上**，
而且只留一行 `hook setup failed`，外观上就是"模块像没生效"。

**修复**：拆成三段各自 try/catch，每段失败单独记日志（`A 段失败` / `H1 失败` /
`H2 失败` …），互不牵连。

### ③ 日志第一条无条件打，且移到开关/白名单之前

原来是白名单通过后才 `log("已挂载 …")`。作用域勾错时日志里**连一条来访记录都没有**，
排查时分不清"LSPosed 没注进来"和"注进来了但被开关/名单挡掉"。
现在 `handleLoadPackage` 第一行就是 `log("handleLoadPackage: " + pkg)`。

### ④ 放宽 xposedminversion：93 → 82

判据是"越低越兼容"：LSPosed 的过滤条件是 `xposedminversion <= 框架 getXposedVersion()`，
所以 82 的可加载集合是 93 的**严格超集** —— 框架报 82 时只有 82 能过，报 93/102 时两者都过。
我们的编译期签名桩本来就是 api-82（`libs/xposed-api-82.jar`），82 才与桩一致。
参考实现 com.leting 写 93 能跑只说明 93 够用，不说明 93 最优。

### 复盘

- 做错：连续几批都在"加 hook / 改 hook"，但**没有一条证据说明模块被加载过**；
  用户在设备上的体感是"没反应"，最可能的解释一直是链路而不是逻辑。
  排查顺序应当是：产物是不是最新 → 模块有没有注进来 → hook 有没有抛 → 才轮到 hook 逻辑。
- 判据固化：`logcat | grep SeagullLsp` 里**必须有** `handleLoadPackage: <包名>`。
  没有它，后面所有 hook 讨论都是空的。
- 保留的结论（未改）：本项目画中画是 VirtualDisplay + SurfaceView（`PipBoard`），
  不是系统原生 PiP。所以 A 段（hook SystemUI `PipBoundsAlgorithm`）对本项目**不生效**，
  真正决定高德铺满的只有目标进程里的 H2。A 段暂时留着（若将来走系统 PiP 才有用），
  不再把它当成主要机制。

### 验证

- `bash -n app/build.sh`；本地无 aapt2/javac（无 SDK），类型检查走 CI。
- 真机验收（P2-19 已更新口径）：装**版本号带短哈希**的新包 → 高德强杀重启 →
  `logcat -s SeagullLsp` 先要看到 `handleLoadPackage: com.autonavi.minimap`，
  再看 `H2 hookOrientationOverride OK`。

### 遗留

- 若 `handleLoadPackage` 一条都不出现：问题在 LSPosed 侧（模块未启用 / 作用域未勾 /
  框架版本低于 82），与本仓库代码无关，只能由用户在管理器里核对。
- 网易云的 displayId 注入依赖目标 Activity 启动时所在 displayId > 0；
  若应用实际落在主屏（部署失败），这条也不触发 —— 先看 `MirrorSlot.describe()`。

## 批次 X — LSPosed 模块不生效的复盘：模块根本没被加载 + 两条死 hook

**目标**：用户报「还是不行」（高德画中画仍竖版黑边、网易云点击跳主屏）。
全面复盘模块侧代码，逐条对齐参考实现（`xphook` = CarWithX `com.leting` 的
AmapPipHook + NetEasePipAdapter；`WFreeHook` = 车联助手桌面的窗口语义模块），
找出「参考能生效、我们为什么不能」。

### ① 模块压根没被加载（批次 W 自己写错了）

`AndroidManifest.xml` 里 `xposedminversion=102`。这个 meta-data 的含义是
**「本模块要求框架提供的 Xposed API 最低版本」**，LSPosed 加载前会拿它跟
`XposedBridge.getXposedVersion()` 比，**大了就直接跳过加载** —— 模块在管理器里
看得见、作用域也勾了，但任何进程都进不去，`SeagullLsp` 一条日志都没有。

- 唯一可信证据：参考实现 `reference/carplay-re/sources/netease-pip-adapter/app/src/main/AndroidManifest.xml`
  是 `93`（这是实测能用的那份）。LSPosed 的 legacy de.robv API 版本号就是 93。
- 批次 W 里「API 102」的来源是 `xphook` 的日志字符串
  `"CarWithX LSPosed API102 loaded"` —— 那是它自己打的广告，不是清单声明值，读错了。
- 改成 `93`（≤ 任何 102 框架，也 = 框架自身的 93，两个方向都满足）。

### ② 网易云那两条 `Context.startActivity` 是死 hook

`XposedHelpers.findAndHookMethod(Context.class, "startActivity", ...)` 挂的是
**抽象基类 Context 上声明的那份实现**。`startActivity` 在 `ContextWrapper` /
`ContextImpl` / `Activity` 里全部被 override，虚拟分派永远走不到 Context 那份，
挂上去一次也不会触发。参考实现自己也有这个毛病，照抄就把病一起抄进来了。

- 而网易云 IoT 的播放页正是 **Service/Application 侧**拉起的 —— 恰好是这对死 hook
  本该负责的那条路，所以「点一下照样跳主屏」。
- 改成挂 `android.app.ContextImpl`（所有非 Activity Context 的最终实现，
  `ContextWrapper.mBase` 就是它），活动 Activity 侧仍由另外 4 条覆盖。
- 顺带把 6 条 hook 各自包 try/catch（对齐参考的写法）：某台 ROM 上少一个签名，
  不该把后面几条一起吞掉。

### ③ H2 漏了批次 W 的 onCreate 强拉（被重写时丢了）

批次 W 原本有 `hook Activity.onCreate(after) → setRequestedOrientation(横屏)`，
重写成 WFreeHook 版时丢了。**只 hook set/get 改不动 WM 侧的 ActivityRecord**：
高德首屏 Activity 的 `screenOrientation=1(PORTRAIT)` 写在 manifest 里，WM 建窗时
读的是 manifest，不是应用读回的那个值 —— 首帧必然竖版。补回来（H2b），
`onCreate` 后再显式请求一次目标方向；这次调用会再进 setRequestedOrientation 的
hook，参数已是目标值，原样放行，无递归。

### 复盘

- 做错：把「日志字符串」当「清单声明值」；把「参考实现有这个 hook」当成
  「这个 hook 有效」。两个都是**没验证据就当事实**，代价是整批功能静默失效 ——
  而且失效方式最恶劣：不崩、不报错、日志里啥也没有。
- 判据固化：任何「模块没生效」的排查，第一步是确认 `SeagullLsp` 有没有日志；
  没有就只查加载链（xposedminversion → 模块启用 → 作用域 → 产物是不是最新），
  不要先去怀疑 hook 逻辑。

### 验证

- `XposedEntry.java` 括号/结构平衡 + 逐条对齐参考；javac 类型检查走 CI（本地无 javac）。
- 真机验收：`adb logcat -s SeagullLsp` 应出现
  `已挂载 com.android.systemui → AmapPip 尺寸缩放 0.6`、`C1..C6 OK`、`H2 ... OK`。

### 遗留

- `Context.startActivity` 死 hook 的结论同样适用于 `ContextWrapper` 之外的写法，
  本批只修了网易云这一段；其余段没用到 `Context.startActivity`。
- 参考实现 `xphook` 的 ② 号缺陷（死 hook）说明「照抄参考」本身不是充分条件，
  后面再移植参考代码时，先判一遍「这个 hook 到底会不会被调用」。

## 批次 S — 全库复盘：复读画中画链路（~2700 行）+ 全库高危模式扫描，修 4 处确凿问题

**目标**：用户要求复盘全部代码找必修问题。精读批次 R 触碰过的完整链路
（MirrorSlot / RootOps / MirrorHost / PipBoard / StackScan / TrustedFlags /
PipAnchorActivity / Caps / TouchForward / PrivClient），HomeActivity 接线抽查，
其余 50+ 文件按模式扫描（静态 Activity 泄漏 / 主线程 sleep / API 门控 / 资源释放）。

**修掉的确凿问题**

1. **锚点在 API 29 上秒崩（P1）**：`PipAnchorActivity.onCreate` 直接调
   `Activity.getDisplay()`——该 API 是 API 30+，minSdk 29。29 的设备上
   NoSuchMethodError → 锚点起不来 → VD 上没有常驻 task → 空屏被系统清理，
   批次 R 的锚点机制整体失效。→ `SDK_INT >= 30` 门控（调用点必须门控，
   光判空救不了 NoSuchMethodError）。
2. **锚点实例无限叠加（P1）**：manifest 里锚点是 standard launchMode，
   `launchAnchor` 只带 NEW_TASK——同 affinity 会路由进既有锚点 task 并
   【新增一个透明实例】，永不 finish。每次部署（换应用/换尺寸重建）叠一个。
   → manifest 加 `launchMode="singleTask"`：复用 task 且单实例，真幂等。
3. **守护进程掉线后首触 ANR（P1）**：触摸手势链 feed → replay →
   `PrivClient.motion` → `ensure()` 在【主线程】跑；ensure 失败时
   waitConnect sleep 500ms×N + fork su，最多 ~3.5s（ANR 阈值 5s）。
   → 新增 `ensureForTouch()`：主线程只接受"已连接"（available 快查），
   掉线立即 false → TouchForward 本手势余下事件退回命令通道
   （跑在 seagull-touch 线程）；launch/move 仍走完整 ensure（调用方全在后台线程）。
4. **重拉节流竞态（P2）**：`MirrorHost.lastRelaunch` 是跨线程读写的
   long[]（桌面自愈线程 + 画布自愈线程都写），无同步 → long 撕裂 +
   双重重拉。→ `RELAUNCH_LOCK` 包住判定+写入。

**顺手清理**：`MirrorSlot.deploy` 里 `register(displayId)` 调了两次（223/229 行）。

**复核过没问题的**（免得下次重查）：`Caps.exec` 超时路径有 destroyForcibly
兜底、读线程随进程回收；`StackScan` 批次 P 的包名边界修复在位且
StackListCheck 30 项覆盖；`TouchForward` 手势解释/降级链完整；`PrivClient`
所有公开操作在类锁内、roundTrip 失败即关连接；`PipBoard` 单焦点/armed/CANCEL
链路、同槽部署串行锁、onDestroy 摘回调；全库无静态 Activity/Context 泄漏、
无主线程 sleep（除 PrivClient 本批修的）、su 通道超时全覆盖。

**遗留（记 TODO，等真机证据再动）**：①私有屏弹回检测——singleTask 目标
（网易云）若被系统从 flags=0 私有屏弹回主屏，ensureOnDisplay 搬回会 3s 一次
循环（move 不重拉，负载可控但治标）；连续 N 次弹回应升级 TRUSTED 重建，
先记 P2-13。②Android 14 录屏授权 token 单次有效：两份投影会话在 API 34 上
第二次 getMediaProjection 必失败（现有 catch + 共用降级 + 日志在位），
根治要改两次授权申请，记 P2-14。

**验证**：typecheck OK；自检 6 套全过（30/54/14/15/10/PrivCodec）。



## 批次 R — 实验台回灌：CarWithX 建屏三铁律移植 + 锚点 + 缺席重拉

**目标**：把 `seagull-pip-lab`（复刻 CarWithX）在真机验证过的路子回灌主项目，修三个症状：
两个画中画没铺满、回桌面画中画消失、画布黑屏无人重拉。

**复盘（症状 → 根因 → 修法，全部读代码推出）**

1. **铺不满**：主项目建屏走 `TRUSTED|PUBLIC` 全量 flags（`TrustedFlags.candidateFlags` 组 1），
   PUBLIC 屏被系统当"第二块真屏"，size-compat/letterbox 决策与私有屏不同路；
   CarWithX 全家（实验台在用户 Redmi K60 实测）用 flags=0 私有屏出画面。
   → 建屏顺序改为 ①flags=0 私有屏（零授权零弹窗）→ ②TRUSTED → ③投影兜底；
   `dpiFit`（批次 Q）保留不动。真机若仍黑边，按 TODO P2-11 口径抓
   `dumpsys activity containers | grep -A5 sizeCompat` 定位 ROM 层兼容框。
2. **回桌面消失**：两股根因。
   a) 应用在画中画里按返回退出后，`RootOps.ensureOnDisplay` 尾部返回
   "可能已退出"就没人管了 —— 画布永久黑屏（确凿代码级根因）。
   → `ensureOnDisplay` 改回 `ABSENT` 前缀标记（仅栈解析成功时），新增
   `MirrorHost.relaunchIfAbsent` 60s 节流重拉；桌面自愈（`healHome`）与
   画布自愈（`PipBoard.selfHeal`）都接上。
   b) singleTask 任务被系统拉回主屏：原有 healHome 兜底之外，补 CarWithX
   锚点 —— 部署建屏成功立即把 `PipAnchorActivity`（新增，空/透明/
   excludeFromRecents/独立 affinity）起在 VD 上，重钉有稳定落点、
   空屏不被系统清理。`launchAnchor` 只带 NEW_TASK（幂等复用锚点 task），
   【绝不能带 MULTIPLE_TASK】否则每次部署叠一个锚点 task。
   锚点的 "Warning: brought to the front" 是好结果，正向证据判据在此放宽。
3. **没有持久化**：主项目绑定早有持久化（`PipBoard.savePkg` → prefs
   `seagull/mirror_pkgN`，`MirrorHost` 进程级持槽，重启后 `deployIfBound` 重建）；
   该症状来自实验台（复刻版确实没写持久化）。回灌后两版行为一致。

**其他改动**

- `MirrorSlot`：新增 `createPlainVd`（flags=0 私有屏）与 `mode` 诊断字段
  （"直建(flags=0)" / "TRUSTED" / "投影"）；`describe()` 显示建屏路。
- `MirrorHost.onProjectionStopped`：只拆 `projectionBased()` 的屏 ——
  批次 R 起私有屏/TRUSTED 屏与投影无关，投影被撤销不能再误拆它们
  （旧判定 `!trusted()` 会把私有屏也拆了，这是重排建屏顺序后必须跟着改的一处）。
- `ensureOnDisplay` 新增双槽护栏：目标在**其他**虚拟屏有同名 task 时不动
  （否则重拉会 force-stop 掉对槽正在跑的实例，两块画布一起死）。

**验证**：typecheck OK；自检 6 套全过（Transform 54 / StackList 30 / DumpParse 14 /
Lrc 15 / TrustedFlags 10 / PrivCodec）；真机验收口径见 TODO P2-12。

**遗留**：LSPosed 模块（网易云强制横屏/吞 PiP）仍在实验台，主线是否合并待用户拍板
（影响包形态：单 APK 变 LSPosed 双体型）；`am compat` 在 HyperOS 上对
NEVER_FIX_ORIENTATION 的接受度未验证，失败仅记日志。

---

## 批次 T — 全库代码复盘（65 文件）：坐实 16 处问题（安全 3 / 正确性 8 / 性能 3 / 健壮性 2），杀掉 2 个误报

**目标**：用户要求「把整个项目代码都复盘一遍，看有没有 bug、性能问题、安全风险，有就修复」。
8 个并行审查代理全库扫过（60s 超时省缺），我再逐项亲自读码复核——
**每条发现必须自己从代码推出才动手**，杀掉 2 个确凿的误报（见下）。

**复核坐实 & 已修（16 处）**

安全：
1. **SysOps 注入**：`forceStop/killBackground/clearCache/grant/installApk` 参数零校验直拼
   `su -c`；UI 入口 `SettingsSectionActivity`「强制停止应用」的用户输入文本直达。
   → 新增 `safePkg/safePath/safePerm` 白名单（包名两段 [A-Za-z0-9_]，路径禁空格/;/&/..，权限名点分段），不过直接返回「参数不合法」。
2. **RootMain uid 白名单双误**：①放行 SHELL_UID(2000)——adb shell 连抽象 socket 即可以
   root 通道拉起虚拟屏/转发触摸，KernelSU 同意框白给；②白名单只有 0/1000/2000，
   **不含本家 uid(10xxx)——普通安装下 launcher 自己的连接全被拒**，PRIV_LAUNCH/MOTION/MOVE
   全程静默降级成 shell 慢通道。→ 撤 SHELL_UID；新增 `selfUid()`（反射
   `Process.getUidForName` → 回落 `dumpsys package` 的 userId=/appId= 双通道）放行本家。
3. **下载文件名注入**：`downloadApk` 用 GitHub release tag_name 直拼文件名（可 `../`
   穿越）。→ `safeVer()` 只留 [A-Za-z0-9._-] 且限长；下载落盘同时收敛到 `files/updates/`
   子目录，与 `file_paths.xml` 的 `path="updates"` 对齐（旧 path="." 把整个 files/ 圈进映射）。

正确性：
4. **`LauncherModel.launch()` 死路**：ctx 是 applicationContext，`asNewTask=false` 不加
   FLAG_ACTIVITY_NEW_TASK → startActivity 必抛 AndroidRuntimeException 被 catch 吞 →
   桌面图标/Dock/文件夹点开应用静默无响应（DesktopView/QuickBar/FolderActivity 全链路）。
   → NEW_TASK 恒加（asNewTask 参数保留）。
5. **`LayoutModeActivity` 布局列表永远空**：`rebuildRows()` 往旧 listCol 填完行又
   `setContentView(build())` 换一棵全新的空树，行随旧树被丢弃；首屏更是没人调它。
   → `build()` 内 `fillModeRows()`，`rebuildRows()` 只整树重建。
6. **`BootReceiver` 读错 key**：读顶层 SP 的 `"autoHome"`，而模型存在 K_LAYOUT JSON 里
   （`save()` 的 `o.put("autoHome")`）——「开机自动回桌面」开关恒为默认 true。
   → 改走 `new LauncherModel(ctx, false).autoHome`。
7. **`TaskMover.frontTask` grep 无边界**：`displayId=1` 会命中 `displayId=10/11…` 的行，
   收回/拉回搬错屏上的任务。→ `'displayId=N[^0-9]'` 边界；`taskId=` 加 `\b`。
8. **`homeKeys` 同名文件夹去重**：`covered.add(f.name)` 按名字去重，两个同名文件夹
   只有一个能在桌面占位。→ 改按 Folder 身份（LinkedHashSet + Folder 无 equals）。
9. **`toggleWidget` 死按钮**：`id > 4` 硬编码把 5(歌词)/6(快捷栏) 丢掉，而
   `DesktopView.makeWidget` 两个渲染器都在、菜单也列 7 项。→ 放开到 0~6 并返回
   boolean，满 WIDGET_MAX 时菜单给 toast 反馈；`load()` 钳制同步放到 0~6。
10. **`importScheme` 先写后读**：语法对、语义错的存档让 load 抛异常，方法返 false 但
    存档已被污染，重启停在 defaults，用户以为导入失败、配置已丢。→ catch 里撤回 prev
    并重新 load。
11. **`QuickBar.tap()` NPE**：`@fn:` 分支不判 null 直接 `host.model().context()`，
    Activity 销毁窗口期点功能按钮必崩。→ 与应用分支同样先判空。

性能：
12. **`LauncherModel.save()` `commit()`**：配置保存全在主线程（拖动/开关），commit 同步
    fsync 大存档卡几十毫秒。→ `apply()`。
13. **图标无缓存**：`icon()` 每次 `getApplicationIcon` = 一趟 Binder + 位图解码，
    桌面重画/拖动/组件条刷新全靠它。→ `LruCache(96)`，命中时从 ConstantState 取
    独立副本（共享位图无解码，各 View bounds 不打架）。
14. **`Lyrics` pos 漂移**：播放中纯墙钟累加，postDelayed 真实间隔误差长播漂出秒级。
    → 每 15 跳用 `ps.getPosition()+now-getLastPositionUpdateTime()` 重新锚定。

健壮性：
15. **`factoryReset` 名不副实**：`resetScalars()` 只回 16 个标量，Dock/菜园/小白点/
    海鸥岛/天气/歌词/窗口/触摸/快捷按钮全系列漏重置（用户实测过：重置后字号还是 130%）。
    → 补全全部标量字段。
16. **两处泄漏/健壮**：`DesktopView` 歌词 sink 构造时匿名注册、从不摘除，换肤重建
    每次泄漏一整棵旧视图树 → 单实例 + onAttached/onDetached 配套；`HomeActivity` 换肤
    重建时旧 PipBoard 的 redeploy/selfHeal 回调无人摘 → 新增 `PipBoard.cancelPending()`
    在重建前调。另：`Lyrics.http()` 加 1MB 回包封顶。

**复核后杀掉的误报（记录判据，避免下批复盘又报一遍）**

- **WindowCard AUTO_MIRROR「未持 MediaProjection 会 SecurityException」**：误报。
  构造即持 `MediaProjection projection`（:41/:56-58），AUTO_MIRROR+投影是标准镜像写法；
  且 attach 失败只记日志、不会走到 close()。
- **Lyrics `getActiveSessions(null)`「换歌链路死」**：误报。:199 有歌名/歌手比对，
  变化即 `lookup` 重查；会话为空是通知监听权限门槛，属设计行为。
- **SeagullFileProvider「file_paths.xml path='.' 暴露整个 files/」**：误报。
  这是手写 ContentProvider，根本不读 file_paths.xml，`fileFor` 有 canonical 前缀校验。
  XML 仍顺手收紧（防将来换成真 FileProvider 时踩坑）。

**验证**：typecheck OK；自检 6 套全过（PrivCodec/Transform/StackList/DumpParse/Lrc/
TrustedFlags）；真机验收口径见 TODO P2-15。

**遗留**：代理发现里未亲自复核的项（GardenActivity dp 双倍密度+时钟不走字、BallService
长按/点按双触发、RootPanelActivity 主线程 su×2、VirtualDisplayHost 未同步、Lrc BOM/
[mm:99]、Pinyin locale、Theme accent 弱校验、MediaListenerService 打印通知正文、
Wallpaper 流泄漏、SettingsSection 定时器 HHMM 误解析、SelfTest 改设备亮度/音量、
Skin.apply 时机等）列 TODO P2-16，下批复盘继续。RootMain 线程-per-连接无上限
（本家连接数固定，风险低）记 P2-16。

---

## 批次 A — P0-3 文件夹闭环 + P0-4 应用搜索

**目标**：长按 A 拖到 B 上生成文件夹；搜索按名称/包名/拼音首字母过滤。

**改动**

- `LauncherModel.homeKeys()`：pinned 为空时自动枚举，全在文件夹里也不会渲染成空桌面。
- `LauncherModel.CATEGORIES/categoryOf()/autoGroup()/dissolveFolderQuiet()/dissolveAllFolders()`：按包名前缀分 8 类，单应用分类自动解散。
- 新增 `Pinyin.java`：`android.icu.text.Transliterator("Han-Latin")` 取首字母，不引第三方词典。
- 新增 `SearchActivity.java`：结果点击启动，长按 → Dock / 文件夹 / 应用信息。
- `HomeActivity` 顶栏、`AppListActivity` 各加搜索入口；`LayoutModeActivity` 加自动归类与解散全部。

**复盘**

- 做对：拼音走平台 ICU，比塞一份词典小两个数量级，且 `android.jar` 里本来就有这个类。
- 做错：`homeKeys()` 原来只认 `pinned`，纯文件夹布局的桌面是空的 —— 这是个「首次启动就空白」的必现 bug，优先级高于搜索。
- 修正：搜索结果的长按菜单直接复用 `LauncherModel` 的 `toggleDock/addToFolder`，没有另建一套数据通路。

**验证**：`javac` 0 错误。

**遗留**：拼音首字母只覆盖 `Transliterator` 的通用规则，多音字不完美（中文桌面通病，够用）。

---

## 批次 B — P0-5 Dock 全配置

**目标**：Dock 位置/数量/粗细/图标大小/间距/透明度/自动收起/固定/时钟全部可配，长按图标选默认窗口。

**改动**

- `LauncherModel`：`dockWindow`（pkg → 1/2）+ `windowOf()/setDockWindow()`，save/load/reset 全链路。
- `DesktopView` 重写 Dock 部分：`FrameLayout` 根 + 主列侧边 margin + Dock 兄弟节点按 gravity 定位；`applyDockLayout()` 统一落布局参数；`applyCollapse()` 做贴边平移 + 把手展开；`dockMenu()` 长按菜单。
- `MirrorActivity`：`EXTRA_PKG`/`EXTRA_SLOT` + `intentFor(ctx,pkg,slot)`，onCreate 预写槽位并自动走录屏授权链。
- `SettingsSectionActivity.dockBody()`：9 项配置 + 每应用默认窗口（Dock 为空时用默认候选应用）。

**复盘**

- 做对：Dock 的位置/粗细/透明度/收起全部集中在 `applyDockLayout()`/`applyCollapse()` 两个方法里，其他代码不碰布局参数，改起来只有一处。
- 做错：默认 Dock 键位里写了 5 个包名硬编码；一旦桌面上一个都没有，底栏会空。改成「优先常见包名 → 都没有就取前 5 个」两级兜底。
- 修正：`dockWindow` 只存包名不存 key（同一包多入口时两个入口会互相覆盖），取舍上选了包名，因为「默认开在几号窗口」本来就是应用级属性。

**验证**：`javac` 0 错误；`build.sh` 出签名 APK（119345 bytes）。

**遗留**：自动收起只做了贴边平移，没做「侧栏塞满时自动变窄」。

---

## 批次 C — P0-6 快捷栏

**目标**：组件条里的一条小 Dock，每格放应用或功能按钮，每个布局各有一份。

**改动**

- 新增 `QuickBar.java`：`FN_KEYS/FN_LABELS`（7 个功能按钮）+ `runFn()` 执行 + `build()` 造视图。
- `SettingsSectionActivity` 的功能按钮表改为引用 `QuickBar.FN_KEYS`（原先两处各写一份 7 项清单）。
- `DesktopView`：组件条长按（或桌面空白处长按）出「加组件」菜单；长按单个组件可拿下/前后挪；组件 id=6 渲染 `QuickBar`。
- `LauncherModel.switchMode(Mode)` + `quickbarByMode`：每个桌面布局各存一份，存/取抽成纯静态 `swapQuickbar()`。
- `SysOps` 补 `isWifiOn/isBluetoothOn/isAirplaneOn`，开关按钮需要读当前态。
- 自检 `app/selfcheck/QuickbarCheck.java`：7 项断言。

**复盘**

- 做对：把「每布局一份」的存取逻辑抽成不依赖 Context 的纯静态方法，才有办法用普通 java 跑断言自检。
- 做错：自检第一版写 `cur.get(0).key()`，`QuickSlot.key` 是字段不是方法 —— 一编译就暴露，说明把自检放在同包下直接调包级静态方法是对的。
- 修正：`LayoutModeActivity` 的组件列表原本是 5 项、第 5 项叫「温度」，而桌面组件条里根本没有温度组件，两处对不上。统一到 `DesktopView.WIDGET_NAMES`。

**验证**：自检 7 项通过；`build.sh` 出 APK（123441 bytes）。

**遗留**：竖屏快捷栏（3.7）没做；功能按钮只支持 7 个，亮度/音量是相对调节，依赖 root 通道。

---

## 批次 D — P0-7 主题与壁纸

**目标**：切主题全局变色、壁纸白天/夜间两套、壁纸库、全局字号、文字颜色按壁纸明暗自动翻。

**改动**

- 新增 `Skin.java`：运行时配色层。`c(R.color.x)` 是全局唯一取色口，`apply(LauncherModel)` 按主题色 + 日夜算出 ground/panel/card/leaf/text 全套；颜色混合自己按通道插值（`androidx ColorUtils` 不在依赖里）。
- 新增 `BaseActivity.java`：所有页面改继承它。`attachBaseContext` 里把 `Configuration.fontScale` 乘上全局字号（一次生效，全部界面用的都是 sp）；`onCreate` 里 `Skin.apply()`。
- 新增 `Wallpaper.java`：`ACTION_OPEN_DOCUMENT` 选图 → 拷进 `filesDir/walls/` → 入壁纸库；`loadForScreen()` 抽样解码铺满；`isBright()` 抽样 16×16 算平均亮度。
- `HomeActivity`：`applyWallpaper()` 铺底 + 遮罩层；顶/底栏改用 `Skin.bar()`（亮壁纸上半透明 = 自动字底）；`skinSignature()` 只在主题/壁纸/字号/小时变化时整屏重画，避免每次回桌面都闪。
- `LauncherModel`：`load()` 开头补 `reset()`；`fontScaleOf(Context)` 静态只读字号（attachBaseContext 用，不跑应用枚举）；`pinnedIndex/movePinned/pinTop`（自己摆的布局）。
- `DesktopView`：非整理模式下长按图标 = 自己摆布局菜单（上移/下移/置顶/固定/拿下来/固定到 Dock/应用信息）；长按文件夹 = 打开/解散。
- 机械替换：15 个文件里 `getColor(R.color.x)` → `Skin.c(R.color.x)`，全部 `extends Activity` → `extends BaseActivity`。

**复盘**

- 做对：颜色不再从 `resources` 直接取，而是过 `Skin`。换主题只要 `Skin.apply()` 一次 + 重建视图，全屏生效，零散落点。
- 做错（3 个，都在替换阶段）：
  1. 正则 `getColor(R.color.x)` 命中了 `ctx.getColor(R.color.x)`，产出 `ctx.Skin.c(...)` 这种非法代码。已改回。
  2. `HomeActivity.barBtn(label, colorRes, ...)` 传的是变量，正则没命中，漏了一处 `getColor(colorRes)`。
  3. `android.graphics.Gravity` 不存在，`BitmapDrawable.setGravity` 要的是 `android.view.Gravity.FILL`。
- 修正：`LauncherModel.load()` 原本不清空列表字段，`widgets/folders/tasks/quickbar` 每次重读都会叠加 —— 这是首屏就可能出现的越读越胖 bug，现在 `load()` 开头先 `reset()`。
- 决策：壁纸亮度判定用「抽样 16×16 算平均亮度」，不引图像库；`isBright()` 的解码带 `inSampleSize=16`，一张 4K 图也就解出几百像素。

**验证**：`typecheck.sh` 通过。

**遗留**

- 毛玻璃（6.10）没做：`RenderEffect` 在 API 31+ 才有，minSdk 29 要自己降级，不划算。
- 视频壁纸（6.9）没做：解码开销与车机性能冲突。
- 日出日落精确切换（6.4 细分）用固定 06:00~19:00 代替，联网取日出日落等天气模块落地后再补。
- 主题色只做单色派生（accent → 一整套），没有做每套主题独立配 9 个色值。

---

## 批次 E — P0-8 屏幕设置

**目标**：外边距 / 缝真的作用到桌面；屏幕方向；横竖屏两套布局分开；信息栏关掉后时间挪到 Dock。

**改动**

- `LauncherModel`：`portMarginH/portMarginV/portGap` + `marginHOf(portrait)/marginVOf/gapOf` 三个取值口；save/load 补三个键。
- `BaseActivity.applyOrientation()`：`AUTO` → UNSPECIFIED，`LANDSCAPE` → SENSOR_LANDSCAPE，`PORTRAIT` → SENSOR_PORTRAIT；`isPortrait()` 供页面判断用。
- `BaseActivity` 持有 `protected LauncherModel model`，6 个页面删掉各自的 `private LauncherModel model` 与 `new LauncherModel(this)`（每个 Activity 少构造一次，省一次 `queryIntentActivities`）。
- `DesktopView.refresh()`：主列 padding 走 `marginHOf/marginVOf`，网格格子 margin 走 `gapOf`（原来写死 `dp(12)/dp(2,5)`）。
- `HomeActivity.buildTopBar()`：`topInfoBar` 关掉就整条隐藏，并强制 `dockShowClock = true`。
- `SettingsSectionActivity.screenBody()`：横屏 / 竖屏两组滑杆 + 「竖屏复制横屏的值」，方向选择，保持亮屏，信息栏，自动校时。

**复盘**

- 做对：外边距没有新增字段去覆盖旧字段，而是加三个 `…Of(portrait)` 取值口，页面上只判断一次方向。
- 做错：删各页面的 model 字段时用正则顺手把 `model = new LauncherModel(this);` 也删了，`HomeActivity.onResume` 里靠基类的 model 续命 —— 顺序上没问题，但 `HomeActivity` 原来是 `super.onCreate` 之后自己建 model，现在完全依赖基类，注释里要写清，否则以后有人插一行就炸。
- 决策：竖屏布局「分开存」只覆盖边距与缝这三项，没有把 Dock、桌面模式一起分。理由：桌面模式/Dock 是用户显式摆的，分成两套会让「我在竖屏调了下」和「横屏怎么变了」互相打架；边距是跟着屏幕物理尺寸走的东西，必须分开。

**验证**：`typecheck.sh` 通过。

**遗留**：横竖屏切换时 Activity 会重建（没加 `configChanges`），应用重启一次；7.8「横竖屏切换应用不重启」需要窗口控制，矩阵里本就是 ⛔。

---

## 批次 F — P1-1 菜园 + P1-2 小白点

**目标**：菜园整屏（大时钟 + 歌词 + 叶子），叶子长按进出；悬浮球可拖、贴边、点一下回桌面、长按进菜园。

**改动**

- 新增 `GardenActivity.java`：三种摆法（居中大钟 / 左上时钟+底部歌词 / 大字时间日期）；遮罩走 `gardenDim`，与外观的 `wallDim` 是两份；时钟带 `setShadowLayer` 当字底；叶子点=全部应用、长按=退出；返回键回桌面。
- 新增 `BallService.java`：`TYPE_APPLICATION_OVERLAY` 悬浮球，拖动时改 `WindowManager.LayoutParams.x/y`，松手贴最近的左右边并 `model.save()`；点=回桌面（Dock 关着时改成出全部应用）、长按=进菜园；长按判定用设置里的 `longPressMs`。
- `LauncherModel`：新增 `ballAlpha`（5.12）；`ballX/ballY/ballSize` 由菜园叶子与悬浮球共用（它们是同一个「小白点」）。
- `HomeActivity` 底栏加「叶」：点=全部应用，长按=进菜园（`gardenEnabled` 关着时提示去设置开）。
- `BootReceiver` 开机后按 `ballEnabled` 拉起悬浮球。
- `SettingsSectionActivity`：菜园分区加「进一次菜园看看」；小白点分区接上 `BallService.setEnabled()`、透明度滑杆、回默认位置。
- Manifest：注册 `GardenActivity` 与 `BallService`。

**复盘**

- 做对：菜园和悬浮球共用一份位置/大小，模型没膨胀成两套字段；「小白点」在两个场景是同一个东西，拆成两份迟早对不上。
- 做错：叶子背景色一开始写成 `Skin.c(R.color.leaf) & 0x66FFFFFF` —— 这是把 alpha 换成了不透明的白，等于白圆底。正确写法是 `(0x66 << 24) | (color & 0x00FFFFFF)`。这类「alpha 与 RGB 用同一个掩码混搭」的错，肉眼在编译期看不出来，只有 review 能抓到。
- 决策：菜园不给悬浮窗权限、不做成 Service —— 它就是一个 Activity，进菜园时别的应用本来就在后台跑，「画中画藏起来」不需要额外动作。
- 决策：长按用 `postDelayed` 而不是 `GestureDetector`，少一个类；代价是手指按住不动也会触发，符合「长按进菜园」的直觉。

**验证**：`typecheck.sh` 通过。

**遗留**：4.4 / 4.14 歌词与字号跟随等批次 G 的歌词模块；4.7 画中画联动未做（矩阵里标 🟡，需要窗口焦点控制）。

---

## 批次 G — P1-3 天气 + P1-4 歌词

**目标**：天气组件（当前 + 未来 3 天、20 分钟自动、点按刷新、手动/定位城市）；歌词组件（三种来源、行数字号对时、缓存清空、这首不显示、换版本、通知歌词），菜园歌词从占位换成真歌词。

**改动**

- 新增 `Weather.java`：Open-Meteo 公开接口（地名查询 + 预报，免 key 免注册 HTTPS）。`refresh()` 在单线程池里跑，回主线程回调；`arm()` 是 20 分钟单例定时器，桌面 onResume 起、数据过期时立刻取一次；`code()` 把 WMO 码翻成中文；`dayName()` 出今天/明天/后天/周几。
- 新增 `Lrc.java`：纯 Java 的 LRC 解析（行首连续时间戳、分号/冒号小数、一行多时间戳=副歌重复、乱序按时间排、元信息行剔除）+ `indexAt()` 找当前行。刻意不碰任何 Android 类，方便 JVM 自检。
- 新增 `Lyrics.java`：`MediaSessionManager.getActiveSessions()` 读当前歌（一秒一跳，`getPosition()` 是快照所以按墙钟自己累加）；三种来源（播放器自带 → 只扫 `description.extras`，拿不到走在线；本地 lrc → Music 目录两层深度；在线 → 酷狗搜候选 + 按 id 下 base64）；缓存 `filesDir/lyrics/<key>.lrc`；`nextVersion/clearCache`；`Sink` 回调把窗口推给组件条与菜园；同句不重复发通知。
- `LauncherModel`：天气加 `weatherAuto/Summary/Forecast/Error/Lat/Lon` + `setCity()`（改城市清缓存坐标）。
- `DesktopView`：组件 4 显示天气（点一下手动取）、组件 5 显示歌词两行；构造时注册 `Lyrics.Sink`，只在放了歌词组件时每秒重画组件条。
- `GardenActivity`：歌词行换成真歌词（只改 TextView 文字，不重建视图，10.15 与组件条同乘 `lyricSize`）。
- `SettingsSectionActivity`：天气分区接上取数/定位权限（root 走 `pm grant`，普通机走 `requestPermissions`）；歌词分区补状态栏/通知/蓝牙三个开关 + 换版本 + 这首不显示 + 清缓存。
- Manifest：加 `INTERNET/ACCESS_NETWORK_STATE/ACCESS_COARSE/FINE_LOCATION`。
- 新增 `app/selfcheck/LrcCheck.java`：15 项断言（时间戳换算、副歌重复、乱序排序、无时间戳丢弃、播放位置落在两句之间）。

**复盘**

- 做对：把 LRC 解析拆成零 Android 依赖的 `Lrc`，换来一个真能在 JVM 上跑的 15 项自检。时间戳是「算错一行就整首跑偏」的地方，这层测试值这 40 行。
- 做错（三个，写的时候都以为对了）：
  1. `PlaybackState.getDuration()` 编译不过 —— 它是 @hide。改用 `MediaMetadata.getLong(METADATA_KEY_DURATION)`。
  2. `getActiveSessions()` 返回的是 `List<MediaController>`（API23+），不是 `List<MediaSession>`，我按老印象写了 `new MediaController(ctx, token)`。直接遍历 controller 就行。
  3. `MediaMetadata.getBundle(String)` 也是 @hide，公开 API 读不到任意 metadata 键。10.2「播放器自带」只能退到 `getDescription().getExtras()`，扫不到就走在线 —— 这条在矩阵里标 🟡 并写清原因，不假装做到了。
- 决策：一秒一跳里只 `new LauncherModel` 一次（读存档要解 JSON，三次/秒太浪费），`advance/push/window` 都吃传进来的实例。
- 决策：隐藏的静态 Context 一开始留了 `sCtx`（缓存读写要用），看着像全局变量；改成所有方法显式带 `Context`，只留一个 `appCtx` 给定时器用。
- 决策：天气源选 Open-Meteo 而不是和风（9.7）。和风要 key、要注册，公开版没法开箱即用；换回来只需改 `Weather.FC_URL` 与地名接口两个常量。矩阵里 9.7 标 ⛔ 并写了这个替代路径。

**验证**：`typecheck.sh` 通过；`LrcCheck` 15 项通过。

**遗留**：9.4 按网络判断、10.2 播放器自带、10.11 状态栏真显示、10.14 卡片本体受平台/后续批次限制；真机联网与播放验证仍待做。

---

## 批次 H — P1-5 任务引擎 + P1-6 海鸥岛 + P1-7 关于

**目标**：任务能真的自己跑；顶部胶囊能显示；关于页能查更新并自更新。

**改动**

- 新增 `TaskEngine.java`：`fireDesktop`（同进程只跑一次）/ `fireBoot` / `arm`（每分钟对表）三个触发，动作层实现 `OPEN_APP / OPEN_PIP / REMOVE_FROM_HOME / DELAY`。
- `LauncherModel.Task` 加 `atMin`（定时触发的「每天第几分钟」），`describe()` 会把时间说成人话（`每天 07:30`）；`appNameOf/shortName` 把包名换成应用名。
- 新增 `IslandView.java`：顶部居中胶囊，`onDraw` 里圆角矩形 + 主副两行文字，超宽尾部省略；`bind(model)` 按设置摆位置并取内容。
- `HomeActivity`：`root` 上挂 `IslandView`（不进 `mainCol`，免得被布局挤动），onResume 与 30 秒 tick 都 `bind`，另注册 `Lyrics.Sink` 让岛上歌词一秒一跳；点一下进海鸥岛设置分区。
- `SettingsSectionActivity`：定时任务多问一句「每天几点几分」；关于页接上「检查更新」（GitHub releases/latest 对版本）与「自更新」（下 apk 到 filesDir → 系统安装器）；指纹改用 `GET_SIGNING_CERTIFICATES`。
- `BootReceiver`：开机跑 `TaskEngine.fireBoot`。

**复盘**

- 做对：定时任务用「每分钟对一次表」而不是 `AlarmManager`。`AlarmManager` 要权限、要 exact alarm 白名单（API 31+ 还收紧），一分钟精度对「每天 07:30 打开导航」完全够用；多出来的代价只是一分钟误差。
- 做错：`Task.describe()` 在 `static` 嵌套类里调实例方法 `appNameOf`，编译不过。拆成 `static shortName()`（截包名尾巴）与实例 `appNameOf()` 两份——任务列表里 `allApps` 已经加载过，用实例那份能显示真名，静态上下文才用短名。
- 决策：13.6「在画中画打开应用」用官方 `android.support.picture_in_picture` extra，Android 没有「强制别人进 PiP」的 API。矩阵里标 🟡 并写清原因，不假装 100% 生效。
- 决策：海鸥岛浮在桌面自己这层（`FrameLayout` 顶层），不新开悬浮窗。跨应用浮起来要再造一个 Overlay Service；等 8.6 真被用到再上，ponytail 已写进类注释。
- 决策：8.7 挖孔/圆角检测没做，用手动偏移代替。自动检测要读 `DisplayCutout`，拿不到就得靠 `WindowInsets` 猜，收益不抵成本。

**验证**：`typecheck.sh` 通过；CI（`5197fce`，批次 G）`completed success`。

**遗留**：8.6 / 8.7 见上；13.6 受目标应用限制；开机动画（14.x）整体未做，要 Magisk 侧配合。

---

## 批次 I — P2 root 增强层（触摸转发 / 窗口搬运 / 系统监控）

**目标**：把三块 root 能力从「有开关没实现」变成真能跑：触摸转发、窗口搬运、系统监控。

**改动**

- 新增 `TouchForward.java`：整条触摸状态机。DOWN 记起点；MOVE 时按「跟手」开关分流（开=每 ≥16ms、位移 ≥2px 发一小段 `input -d <id> input swipe`；关=等抬手一次发完）；抬起时没滑动的补一次 `tap`；CANCEL 什么都不发。命令串行执行，最近 12 条命令与返回进静态环形日志（12.8 排障）。
- `MirrorSlot` 的 `onTouch` 改成把 `MotionEvent` 整个喂给 `TouchForward`，删掉自己那套 `downX/downAt` + `HandlerThread`。
- `LauncherModel` 加 `touchFollow`（12.5）。
- 新增 `TaskMover.java`：`dumpsys` 解析 `displayId=` 找 `taskId`，然后按顺序试三条搬运命令（`am task move-to-display` / `am stack move-task` / `cmd activity task move-to-display`），把每条的真实返回原样拼成一段文字给 UI 看。
- `MirrorActivity` 槽位右缘加「收回」小标签（11.14），点一下后台线程跑搬运，结果进诊断行。
- `SysOps` 加 `cpuPct()`（`/proc/stat` 两次采样差，120ms 间隔）与 `monitorLine()`（CPU/温度/内存一行）。
- 设置页：触摸分区补「注入方式」「跟手」「注入排障」「能力说明」；窗口分区补「收回窗口 / 拉回窗口 / 搬运排障」（都过 `rootOnly()`，没 root 就直说）；系统分区补「CPU / 温度 / 内存」。

**复盘**

- 做对：`TaskMover` 没有赌一个「通用写法」，而是按顺序试并把每条命令的返回原样摊在 UI 上。`am task` 的子命令各家 ROM 裁得不一致，容器里没法验证，能交付的最有价值形态就是「证据可见 + 一键试」。
- 做错：`SysOps.monitorLine` 第一版写的是 `getMemoryClass() - availMem/MB` —— 把「本应用堆上限」和「系统可用内存」相减，得到的数字没有任何意义。改成 `(totalMem - availMem) / totalMem`。这类「单位对不上但能编译」的错，只有把两个 API 的语义放一起看才抓得到。
- 做错：`TouchForward` 的 `lastAt` 一开始声明成 `float`（跟 `lastX/lastY` 写在一行），`e.getEventTime()` 是 `long`，编译期就报了。这个是纯手滑，编译器当场拦住。
- 决策：跟手靠「拆成多条短 swipe」实现，不用 `input motionevent`（API 30+ 才有，低配车机未必有）。代价是命令量变大，日志里能直接看到，够用。
- 决策：12.6 无障碍 `dispatchGesture` 只留开关没实现 —— 那要一整套无障碍服务 + 用户手动到系统里授权，公开版首发不值得。矩阵标 🟡 写明原因。

**验证**：`typecheck.sh` 通过；CI（`89908c3`，批次 H）`completed success`。

**遗留**：11.13/11.14/13.6/12.6 都要在真机（有 root）上验证命令可用性；容器里只能保证代码路径与降级提示正确。

---

## 批次 J — root 守护进程 + L3 黑屏/触摸修复

**目标**：L3（虚拟屏窗口）建了屏但不出画面、触摸打不进去——两个根因一起修：
① 虚拟屏 flags 把第三方应用的窗口拦在外面；② 特权动作全依赖 fork root shell 的
`am`/`input` 命令，慢且表达不了多指。机制对齐 Extendroid：root uid 守护进程
进程内反射隐藏 API（startActivityAsUser / injectInputEvent / moveRootTaskToDisplay）。

**改动**

- 新增 `PrivCodec.java`：Launcher 与守护进程之间的行文本协议
  （`PING / LAUNCH / MOTION / MOVE / REMOVE`，一请求一应答，脏报文丢事件不杀进程）。
  刻意零 `android.*` import，协议层能在纯 JVM 上自检。
- 新增 `PrivClient.java`：app 侧 LocalSocket 客户端。`su -c setsid sh -c
  'CLASSPATH=base.apk exec app_process RootMain'` 拉起守护进程（setsid 脱离桌面进程组，
  桌面被杀重建不陪葬；不 waitFor，app_process 是常驻进程等它退出会死锁）。
  拉起失败判会话级禁用，后续命令照旧走 shell 兜底。
- 新增 `RootMain.java`：root uid 守护进程。反射 `ServiceManager` 拿服务，
  `IActivityManager.startActivityAsUser`（优先 am 同款 11 参重载，callingPackage 固定
  `com.android.shell`，`ActivityOptions.setLaunchDisplayId` 指定目标屏）；
  `IInputManager.injectInputEvent` + `MotionEvent.setDisplayId` 注入 MotionEvent
  （多指、带时间戳，真手势保真）；`moveRootTaskToDisplay` / `removeTask` 搬屏删任务。
  无客户端 60s 自退出，不宿留。
- `MirrorSlot` 建屏 flags 改 `PUBLIC | AUTO_MIRROR`：去掉 `OWN_CONTENT_ONLY`
  （只显示与建屏者同 UID 的内容——黑屏根因，导航/音乐 task 明明在屏上）与
  `PRESENTATION`（展示屏语义，同样拦第三方窗口）。
- `TouchForward`：修触摸命令双写 `input` 的 bug（`input -d N input tap` 必然报
  未知子命令）；守护进程在位时改「原始事件中继」——MotionEvent 连坐标带时间戳原样
  进目标屏，多指缩放天然成立，每次手势零命令开销；通道钉在每次 DOWN 上，手势中途不换。
- `RootOps.launchOnDisplay` 改三路（守护进程反射 → 公开 API → `am start`）；
  `moveTaskToDisplay` 优先守护进程 `moveRootTaskToDisplay`。
- `VirtualDisplayHost`：flags 同修；`launchViaRoot` 走 RootOps 三级链；
  新增 `attach(Context)` 与 `launchViaAm`（裸 am 口径，排障对比用）。
- `SelfTestL3`：补 `PrivClient.status()` 行与裸 am 对比步。
- `Caps`：有 root 即认为 L3 可用（🟡 待真机验证），新增 `vdPath()` 让体检报告
  写清落地路径（system uid 直连 / root 守护进程反射 / 不可用）。
- 新增 `app/selfcheck/PrivCodecCheck.java`：30 项协议自检。

**复盘**

- 做对：协议层不碰 `android.*`，30 项断言在容器里真跑得起来（协议错一个字符，
  对面整条命令失效，这层测试值）。降级链做成硬规则：PrivClient 每一步失败都只
  「如实返回 false」，命令永远有 shell 兜底。
- 做错：MOTION 报文第一版没带 displayId —— 守护进程同时服务两块镜像槽，
  事件必须自带目标屏，不能默认「就一块」。
- 做错：长按的守护进程实现第一版发的是 `CANCEL` —— CANCEL 语义是「取消手势」，
  长按得是 DOWN→保持→UP 同点。
- 决策：守护进程用 `app_process` 而不是 native 守护 —— 直接复用 APK 里的 Java
  反射代码，省一套 NDK 构建与 .so 分发；隐藏 API 在 app_process 里无 enforcement。
- 决策：`setsid` 拉起 + 60s 空闲自退的组合，而不是常驻 —— 桌面被杀重建时守护
  进程不必重启，孤儿 root 进程也有兜底。

**验证**：`typecheck.sh` 通过；`PrivCodecCheck` 30 项通过。守护进程路径
（SELinux 是否放行 abstract socket、HyperOS KernelSU 域、ROM 是否裁剪
moveRootTaskToDisplay）容器里验不了，全部标 🟡 待真机。

**遗留**：① 真机验证守护进程全链路；② 手势中途连接断掉时，余下事件会掉
（已记日志，下次手势自动恢复）；③ `findTaskId` 的 `dumpsys` 解析口径与
TODO 已知坑 #11（Task 行本身没有 `displayId=`）不符，`moveTaskToDisplay`
的 taskId 来源要复核；④ `launchViaApi` 公开 API 路径在 HyperOS 上被
SecurityException 拒过一次，守护进程路径是否绕过待真机确认。






---

### 批次 J 补：dumpsys 口径复核（已知坑 #11）

**目标**：复核遗留项 ③ —— `findTaskId` 按 `displayId=` 在 Task 行里找屏，
与坑 #11（Task 行没有这个字段，归属看段头）矛盾，`moveTaskToDisplay`
搬的 task 可能不是你以为的那个。

**改动**

- 新增 `TaskScan.java`：从 `dumpsys activity activities` 文本扫 task 的纯 JVM
  解析层（零 android import，模式照 PrivCodec）。display 归属改按
  `Display #N` 段头切分；少数 ROM 的 Task 行自带 `displayId=` 的也认，
  两种口径都过。只认 `* Task{}` 行，`Task id #77` 详情行不认。
- `RootOps.moveTaskToDisplay`：dumpsys 只拉一次 —— 先定位任意实例，
  再确认目标 task 不在目标屏上（已在就是 no-op，如实报「已在」，别让人
  以为搬成功了）。同包两个 display 各有一个 task 时，严格模式不搬错
  实例（displayId>0 找不到就 -1，绝不回退）。
- 新增 `DumpParseCheck` 14 项自检，现场取材：同包在主屏 #77 和虚拟屏
  #88 各活一个 task —— 段头归属错一步，搬的就是另一个实例。
- TODO 坑 #11 补一句「少数 ROM 例外，TaskScan 两种都认」；顺手删了
  已知坑里重复粘贴的 10/11 两条。

**验证**：`typecheck.sh` 通过；`DumpParseCheck` 14 项、`PrivCodecCheck`
30 项、`LrcCheck` 15 项均通过。

**复盘**

- 做对：解析层继续放纯 JVM 类里，「同一包在两个屏各有一个 task」这种
  最容易骗过肉眼的边界，用真实格式的 fixture 钉死成断言，不用等真机。
- 决策：`moveTaskToDisplay` 的 taskId 仍取「第一个」而不是「主屏上的」
  —— 语义是「把这个包现有的 task 搬到目标屏」，搬之前加已在判断兜底；
  真要按屏挑，TaskScan 的严格模式已经现成。

## 批次 K — 画中画镜像：VD 1:1、触摸进得去、目标任务不被拉回主屏

**目标**：修用户实测三条抱怨（对标 carlink-desktop m13 / OneStep4）：
①画中画应跟随画布大小 ②点击不进去软件 ③进去桌面还不是画中画界面。

**参考实现依据**（`/tmp/opencode/refs/carlink-desktop-private`，0.2-m13 +
OneStep4 逐行亲核）：

- 抱怨③根因：Android 14 ActivityStarter 只允许 home-affinity / TASK_ON_HOME
  任务落**【受信】虚拟屏**；MediaProjection 屏无 TRUSTED，注入 launchDisplayId
  也会被拉回默认屏。解法：root 授 `android.app.role.COMPANION_DEVICE_APP_STREAMING`
  角色 → RoleController 授签名级 `ADD_TRUSTED_DISPLAY` → 用公开 6 参
  `createVirtualDisplay`（android-33.jar javap 确认 public）建 TRUSTED 屏。
- 批次 J 的 `PUBLIC|AUTO_MIRROR` 被参考实现证伪：任务不在屏上时 AUTO_MIRROR
  把手机桌面镜像进画中画。参考版实测组合 `PUBLIC|OWN_CONTENT_ONLY|PRESENTATION`，
  其真机截图证明高德/网易云能渲染进 PiP（推翻「OWN_CONTENT_ONLY 黑屏」假设——
  黑屏实为任务没上去）。
- 启动 flags 0x18000000 → **0x18800000**（补 EXCLUDE_FROM_RECENTS；m8 真机结论：
  singleTask 目标不带 MULTIPLE_TASK 会拉主屏已有任务到前台），另加 `--user 0`。
- singleTask 应用在虚拟屏内跳转会拉走任务 → 需 `am stack list` 解析 + 保守自愈。

**改动**

- 新增 `TrustedFlags.java`：5 组 flag 候选（最全→最保守）/ normalize（SDK≥30
  保 TRUSTED；PUBLIC 强制带 OWN_CONTENT_ONLY、剥 INSECURE_KEYGUARD、永远剥
  SECURE）/ `hasTrusted` 位校验（Display flags TRUSTED=1<<7）/ 兜底
  `projectionFallbackFlags()`/ `describe()`。
- 新增 `StackScan.java`：`am stack list` 纯 JVM 解析（displayId 段头归属、
  stackId→taskId→*TaskRecord 行、isRunningOnDisplay / findTaskOnDisplay /
  firstTaskOnDisplay）。坑：stack 行自带 `displayId=` 字样，不能拿它当段头。
- `RootOps.java`：`LAUNCH_FLAGS = 0x18800000`；新增
  `grantTrustedDisplayRole`/`roleState`（进程内缓存、幂等、
  `am role add-role-holder --user 0 <role> <pkg> 0`）；新增 `ensureOnDisplay`
  保守自愈（守护进程 `moveRootTaskToDisplay` 优先，回退 `am task move-task`，
  解析失败不重拉——m12 教训：误判重拉会在虚拟屏内叠出两个目标任务）；
  `launchOnDisplay` 加 `--user 0`，`launchViaApi` 补 EXCLUDE_FROM_RECENTS。
- `MirrorSlot.java`：`deploy` 改 TRUSTED 优先（createTrustedVd：SDK≥33 +
  角色授予 + 5 组候选 + 受信位校验，失败 release 候选），失败回落
  MediaProjection `projectionFallbackFlags()`；`projection` 允许 null
  （needsProjection 标记）；desize 注释改 1:1 口径；describe 加 trusted/
  needsProjection。
- `MirrorActivity.java`：`deployNow` 不再强制录屏 token；VD 尺寸改
  `canvasW()/canvasH()`（优先 SurfaceView 实测，退回 全宽-dp(32) × dp(200)
  设计尺寸）——1:1 建屏后 `TouchForward.scale()`=1f 就是几何正确；
  `attachTo` 去掉 projection 门；`deploySlot` 去掉 UI 线程 su 前置检查，
  统一交给后台 deploy 决策；wait 遮罩按 `slot.ready()` 隐藏；onResume 接
  `ensureOnDisplay`（ensureOnDisplay）；诊断区加角色/受信状态。
- `SelfTestL3` 补 ⑨⑩：角色授予日志 + ensureOnDisplay + StackScan 核对。
- `SelfTestMirror` 补 ⓪ TRUSTED 屏探测：逐组候选建无 Surface 探测屏，
  读回 `displayFlags` 校验 TRUSTED 位并 release，日志直接回答「受信到位没有」。
- `Caps.vdPath()`：root 在手的设备按 SDK 区分口径（Android 14 起需 TRUSTED）。
- 新增自检：`TrustedFlagsCheck` 10 项、`StackListCheck` 12 项。

**验证**：`typecheck.sh` 通过；`TrustedFlagsCheck` 10 项（需 `-cp
android-33.jar`）、`StackListCheck` 12 项、`StackListCheck` 依赖的纯 JVM 层
零 android import。真机验证项见 TODO P2-5。

**复盘**

- 做对：把「Android 14 拉回任务」的机制问题交给 root 角色授予 + 受信位校验，
  几何问题（画布 1:1）用 SurfaceView 实测尺寸解决，两个抱怨根因各归其位；
  `am stack list` 解析层继续放纯 JVM 类 + 12 项断言，不等真机。
- 决策：自愈保守——`am stack list` 解析失败就跳过，不重拉任务（误拉会在
  虚拟屏内叠出两个目标任务，比不修更糟）。
- 遗留：手势中途 daemon 断连时余下事件丢弃，下次手势恢复（已知取舍）；
  TRUSTED 屏若受 SELinux 阻挡仍需回落投影兜底，届时抱怨③ 只能缓解不能根治。

## 批次 L — 画中画界面极简化（只要两个画布）+ 画中画常驻 + 统一签名

**目标**：用户三条实测反馈：
①「每次进入桌面还是应用界面，我要画中画界面」
②「界面只要两个画布！长按选择应用！不要多余的东西！」
③「弄个签名密钥统一签名，以后都用一个签名文件，写 md 文档」。

**根因**

- 「退出镜像页 → 桌面冒出全屏应用」的机制找到了：MirrorActivity.onDestroy
  里 slotA.teardown() → vd.release()，**VD 一释放，系统就把屏上的任务
  倒回默认屏**。用户每次退出画中画页回桌面，目标应用就全屏冒出来——
  这正是「每次进入桌面还是应用界面」。
- 签名漂移实锤：拉两次 CI 产物比对，证书 SHA-256 不同
  （`5e1bc2…` vs `eb7204…`）。旧 build.sh 在没有 secret 时每次现场
  生成随机密钥 → 每个包签名都不一样 → 覆盖安装必失败，只能卸载重装。

**改动**

- 新增 `MirrorHost.java`：画中画槽的进程级持有者。VD 生命周期挂进程，
  退出 MirrorActivity 只 `detachSurface()`（画面断、屏与应用留着），
  再进来把 Surface 挂回同一块 VD；`healHome()` 给桌面 onResume 调
  （节流 3s，保守自愈）；录屏被撤销时只拆投影屏（受信屏不依赖投影）。
- 重写 `MirrorActivity`：界面只有两块画布（各占半屏，黑底），
  长按画布选应用（GestureDetector 截走长按、先给 TouchForward 补一个
  CANCEL 掐掉残留笔画，再弹应用列表；对话框带「清空该槽」），
  点/滑/拖照常转发进画中画。删掉全部按钮、诊断区、机制说明；
  空画布只留一行居中提示。部署失败/缺授权自动补弹录屏授权框。
- `MirrorSlot`：构造改用 applicationContext（进程级常驻不泄漏 Activity）；
  deploy 成功搬完应用立刻 `ensureOnDisplay` 自愈一次（不等用户切页面）；
  teardown 只由 MirrorHost.clear 触发。
- `HomeActivity.onResume` 接 `MirrorHost.healHome(this)`。
- 统一签名：生成 `app/keystore/seagull-release.keystore`（RSA 2048 /
  10000 天 / alias seagull-release），build.sh 第 7 步改用它
  （密码：env `SEAGULL_KS_PASS` > properties > 兜底），CI 增加
  「还原统一签名密钥」步（`SEAGULL_KEYSTORE_B64` + `SEAGULL_KS_PASS`），
  `.gitignore` 加 `keystore/`，两个 secret 已用 PAT 设进仓库，
  新写 `docs/SIGNING.md`（含签名漂移实锤表、备份/轮换/排障）。

**验证**：`typecheck.sh` 通过；自检不变（批次 K 的 TrustedFlagsCheck 10 项 /
StackListCheck 12 项此前已过，本批未动其输入）。签名一致性需 CI 产物比对：
两次构建的 `apksigner verify --print-certs` 应打出同一 SHA-256。

**复盘**

- 做对：先拉旧产物做取证再动手，签名漂移从"疑似"变"实锤"；
  把"退出拆屏"这条机制从代码里读出来，没有盲猜。
- 决策：VD 常驻 = 画中画里的应用退出页面后继续在后台跑（音乐类正是
  想要的行为）；要停只能长按 → 清空该槽（force-stop）。
- 遗留：TRUSTED 角色在其设备上是否真授到，仍要用户回传 logcat
  （`SeagullRootOps` 的"TRUSTED 角色授予"行 + `dumpsys display` 的
  seagull-pipN flags）；不成立则走投影兜底 + 自愈，画中画会偶发被拉走。
- 换签名的代价：用户设备上已装的旧版是随机签名，本包需卸载重装一次，
  之后永久免卸载。

## 批次 M — 画中画成为首屏（左右分割 + 桌面降级 + 默认横屏 + 底栏精简）

**目标**：用户四条新要求：
①「画中画左右分割」②「桌面默认横屏」③「进入应用应该是画中画界面，
不应该是设置里的子界面」④「界面太多不合理的地方精简一下」。

**改动**

- 新增 `PipBoard.java`：可复用画中画面板（LinearLayout，左右两块画布各
  weight 1）。长按画布 → 宿主弹应用列表（长按被 GestureDetector 截走、
  先给 TouchForward 补 CANCEL 掐残留笔画；对话框带「清空该槽」= 拆屏 +
  force-stop）；点/滑/拖照常转发。部署/挂面/自愈/录屏授权补弹全包在
  面板里，同槽部署串行化（`synchronized (slot)`，防并行双建 VD 漏屏）。
- `HomeActivity`：内容层改成 FrameLayout 二选一 —— `PipBoard`（默认首屏）
  ⇄ `DesktopView`（次级层，底栏第一个按钮切回）。顶栏「整理」只在桌面
  模式显示；onResume 在画中画模式转 `pip.onResume()`；onDestroy 转
  `pip.onDestroy()`；onActivityResult 转授权结果；30s tick 改为刷新画布提示。
- `MirrorActivity` 薄壳化：躯干就是一块 PipBoard（构造参数
  `autoDeploy` 给自检页关掉抢跑），只剩两个用途 —— DesktopView Dock 的
  「投进画中画」入口（intentFor 不变）与 SelfTestMirror 自检（selftest
  extra 不变，onActivityResult 先问 SelfTestMirror.isOurRequest）。
  两份画布逻辑并成一份，漂移面归零。
- 底栏精简：砍「镜像小窗」（画中画已是首屏，那个子页面没意义）与含义
  不明的「叶」键（菜园改从 设置 → 桌面 → 菜园 / 小白点长按 进）；
  设置里菜园分区的说明文字同步改。
- `LauncherModel.orientation` 默认 `AUTO` → **`LANDSCAPE`**（用户：桌面
  默认横屏；竖屏党仍可在 设置 → 显示 改，BaseActivity 已有分支）。

**验证**：`typecheck.sh` 通过。画面/自愈行为未变的证据链：批次 K/L 的
TrustedFlagsCheck 10 项、StackListCheck 12 项输入未动；VD 常驻、部署串行化
改动都在 PipBoard 内部，链路与批次 L 实测一致。

**复盘**

- 决策：画中画做成「可复用 View」而不是「又一个 Activity」—— 用户要的
  「进应用就是画中画」本质上是首屏换内容层，Activity 跳转反而多一层。
- 决策：桌面网格保留为次级层而不是删掉 —— 组件条/Dock/文件夹这些既有
  功能还在，砍掉等于回退一批次。
- 遗留：真机三问照旧（TRUSTED 角色是否授到 / SELinux / moveRootTaskToDisplay），
  要用户回传 logcat（`SeagullRootOps` 的"TRUSTED 角色授予"行 +
  `dumpsys display` 的 seagull-pipN flags）。

## 批次 N — CarPlay 纪律移植：单焦点 / 卡片化 / 空态大按钮 / MiniPlayer（C 层只埋接口）

**目标**：用户拿来苹果 CarPlay 互联界面设计思路做参照，拍板四条移植：
单焦点（触摸只进焦点画布）、圆角暂缓改视觉卡片化、MiniPlayer 双场景点击规则、
分割比例锁 1:1 但权重配置化；另按"埋接口不接线"节奏给 DiPlay 推流铺路。

**改动**

- `PipBoard` 重写（A 层，用户四条车机交互修复）：
  - **单焦点**（安全红线）：非焦点画布的第一下触摸只切焦点不吃进 App；
    切换瞬间给刚失焦的画布补 `ACTION_CANCEL`（`cancelStroke`）——多指场景
    （一指拖着左画布、二指点右画布）的鬼拖痕全靠它掐掉。守护中继通道会
    把 CANCEL 真的送进 App，命令通道本来就丢弃 CANCEL（TouchForward.java:139）。
  - **空态大按钮**：≥80dp 高、16dp 圆角、半透明白描边、「＋ 选择应用」
    上下排布；点一下直接弹选择器（空画布没有 App 可误触，可发现性优先于
    焦点语义），长按仍是"更换应用"；按下态 alpha 0.6 兜底车机无震动马达。
  - **卡片化**：深色卡底 + 1px 半透明白描边 + 8dp 缝；卡底比画布大出
    CARD_PAD=12dp，将来开真圆角不露黑边。**圆角暂缓**：SurfaceView 是
    窗外合成，`clipToOutline` 圆角裁剪在部分设备失效，换 TextureView 又
    划不来（GPU 拷贝+延迟），本批方角。
  - **环境光三档遮罩**：非焦点画布盖黑，透明度跟 `SensorManager.TYPE_LIGHT`
    （公开 API 不要权限）：夜间 0.45 / 常态 0.35 / 白天强光 0.28，1s 采样
    + 低通 + 20/2000 lux 带回差，不每帧动 alpha。
- `MiniPlayer` 新文件（B 层）：36dp 常驻媒体条，层级在画布之上、底栏之下；
  只有上一首/播放暂停/下一首三个按钮（热区 TouchDelegate 外扩 12dp，探出
  36dp 条身）；没有进度条没有封面；媒体会话不活跃时整条隐藏不占位。
  数据源走 `MediaSessionManager.getActiveSessions`（MediaListenerService
  就是已启用的通知监听器，不另起服务不加权限）， transport control 直接
  对会话下发，不经过画布。
  **双场景点击规则**（用户拍板）：媒体源在画布里 → 空白区点击导焦到那块
  画布；媒体源在后台（没进画中画）→ 什么都不做，绝不挤占当前应用。
- `HomeActivity`：顶栏画中画模式压到 40dp 且只留 时间+设置（搜索/整理/
  日期全部下沉到桌面模式或应用页）；MiniPlayer 接线；30s tick 兜底扫会话。
- `LauncherModel`：新增 `pipWeightA/pipWeightB`（默认 1:1，钳制 1~10），
  设置 → 窗口 → 「画中画分割」三选一；权重变→VD 尺寸跟着变，保持 1:1。
  skinSignature 带上权重，改了立刻整屏重画。
- C 层（只埋接口不接线）：`CanvasSource`（MirrorSlot 本来就实现这四个
  方法，implements 上去零逻辑变化）、`StreamCanvasSource` 空实现占位、
  `TouchTransformer`（identity/scaling 两静态工厂）+ MirrorSlot 的
  `setDisplay(displayId, transformer.scaleX())` 一行接线（identity 恒 1，
  行为与批次 M 完全一致）+ `TransformCheck` 自检 21 项纯 JVM 全过。

**验证**：`typecheck.sh` 通过；`TransformCheck`（恒等/等比/零保护/负数/
describe）全过。VD 常驻、部署串行化等链路与批次 M/L 一致，未动输入。

**复盘**

- 做对：把"非焦点拦截所有触摸"和"最后触摸的画布获焦点"的矛盾显式收敛成
  "第一下只切焦点"—— CarPlay 同样行为；空画布单独留"直接选应用"的口子，
  没让安全规则把可发现性堵死。
- 决策：SurfaceView 方角是性能换正确性——画中画要 30~60fps 跟手，圆角
  等真机验证 TextureView 再说。
- 决策：MiniPlayer 数据源复用通知监听器拿 `getActiveSessions`，没新起
  服务没新权限——车机上多一个常驻服务就多一个被杀的理由。
- 遗留：DiPlay 推流接入时要实现 StreamCanvasSource（解码帧写 Surface）
  + ScalingTransformer（画布像素→iPhone 分辨率），并给多指中继补缩放链
  路的自检；VD 与推流混排的默认权重预设（7:3 / 3:7）下一批做。

## 批次 O — 批次 N 三个回归的修复（选择器 / 高德铺满 / 应用跳主屏）

**目标**：用户拿到批次 N 包实测报三件事，逐一定位并修：
① 两块画中画都选不了应用；② 高德地图在画布里铺不满；③ 有的软件跳转到
应用界面、返回桌面也回不来。

**根因与修复**

1. **选择不了应用 = 批次 N 自己写的坑**：`column()` 里给卡内 `SurfaceView`
   `setClickable(true)`，它变成可点击 child 之后吞掉整块画布的触摸 —— 长按选
   应用（走卡容器的 GestureDetector）、空态按钮点击全部失效。
   - 修复：SurfaceView 保持**不可点击**，触摸统一回卡容器 OnTouchListener；
     空态大按钮补 `setOnClickListener(v -> openPick(w))`（它自己就是可点击
     child，走自己的分发链）。
   - **教训加进已知坑**：SurfaceView 设在卡里可以，设 clickable 就会吃掉宿主
     的触摸回调——这是 SurfaceView 的可点击判定在 dispatchTouchEvent 最前面
     生效导致的，跟 z-order 无关。
2. **失焦画布顺手把 UP 注进旧 App**（修 ① 时顺手发现的同源漏洞）：非焦点
   画布第一下 DOWN 只切焦点后，之后的 UP 仍会走 `s.onTouch(e)` 被注入刚失焦
   的 App（地图里凭空多点一下），空画布还会顺带弹出选择器。
   - 修复：`armed[w]` 门闩——只有 DOWN 时就是焦点的画布，本手势后续的
     MOVE/UP/长按/选应用才放行。
3. **高德铺不满 = letterbox 兼容模式**：小尺寸 + 怪宽高比的虚拟屏上，应用按
   手机尺寸渲染再居中留黑边（`setDisplayId` 那套独立分辨率被拒之后的可见表现）。
   - 修复：部署成功后 root 执行 `am compat enable FORCE_RESIZE_APP <pkg>`
     + `am compat enable NEVER_FIX_ORIENTATION <pkg>`（前者取消 letterbox，
     后者别锁 manifest 的 screenOrientation，跟着虚拟屏方向转）。清空槽时
     `am compat reset <pkg>` 还原，不污染主屏。
4. **应用跳主屏 = 已知坑 #5 没被执行**：`launchOnDisplay` 从未 force-stop，
   `am start` 对已在主屏运行的应用会静默投递到主屏实例（singleTask 复用），
   应用直接盖住桌面 → "返回桌面也显示不了"。
   - 修复：部署前先 `am force-stop <pkg>` 再起；另外把 `selfHeal()`
     （`ensureOnDisplay`：目标落在主屏就用守护进程 moveRootTaskToDisplay
     搬回）从只在 onResume 跑，加到 30s tick 里周期跑。

**验证**：typecheck.sh 通过。三条修复都是命令链 + 触摸分发层的确定性修改，
没有需要真机才能看结果的新链路（am compat / force-stop 缺命令时只记日志）。

**复盘**

- 做错：批次 N 的"卡片化"重构把触摸入口搬到卡容器时，顺手给 SurfaceView
  加了 clickable（无效的多余行），直接断掉选择应用入口——**新写触摸层必须
  自检"空画布能弹选择器"这一条**，已经连续两个批次在这栽跟头。
- 做对：把 ① 和"失焦 UP 外泄"分开修，armed 门闩一次性把两个洞都堵住。
- 决策：letterbox 用 `am compat` 而不是去要系统签名 API（公开版拿不到），
  命令失败只是日志；`am compat` 对主屏同包也生效，所以 clear 时 reset。

---

## 批次 P — 三轮复盘：并发精读 + 亲自复核 + 自检交叉验证

用户要求"全部代码复盘三次找bug"。执行口径：bug 必须确凿（读代码推出，
不能靠"可能"），三轮分工——并行 5 个 agent 分组精读 → 我逐条复核
（滤掉猜的）→ 非平凡逻辑写自检钉住。修复排序：崩溃 → 数据丢失 → 红线 → 泄漏 → 健壮性。

### P0 崩溃（三条，全部真机必现）

1. **`BallService.longPressRun` 没有 `FLAG_ACTIVITY_NEW_TASK`**
   （BallService.java）：从 Service 上下文 `startActivity` 缺该 flag 直接
   `AndroidRuntimeException` 秒崩，Android 12 起更严。附带修 onDestroy 的
   removeCallbacks 与 `snap()` 前 `model.load()`（快照回写会覆盖新配置）。
2. **`VirtualDisplayActivity` onCreate 没 `host.attach(this)`**：
   所有回调拿宿主=null 空转。附带 su 探测移后台（原在主线程，root 弹窗 = ANR）、
   `append` 改 synchronized + 回主线程 setText（跨线程 setText 崩）。
3. **`Uri.fromFile()` 发安装 intent**（SettingsSectionActivity）：targetSdk 24+
   = FileUriExposedException，"下载新版本"必崩。项目不许引 androidx，
   照 FileProvider 最小面自绘 `SeagullFileProvider`（query/insert/delete/update
   按需实现，files/ 内路径规范化防跨目录穿越）。

### 数据 / 状态正确性

4. **`StackScan` 同一 display 被尾随内容覆盖成 -1**：段头真实形态
   `displayId=0 stacks=2`，旧取第二个 `split()[1]` 得 `stacks=2` → 再
   `displayId=0` 又覆盖一次，`segOf` 永远返回 -1 → `taskOnDisplay` 全判
   "不在" → ensureOnDisplay 自愈会反复误 force-stop 用户应用。
   改 `leadingInt` 前缀解析（接受尾随内容）+ 包名边界匹配
   （`lineHasPkg/segHasPkg`，`com.foo` 不再撞 `com.foobar`）。TaskScan 同源。
   StackListCheck 重写 30 项（尾随段头、前缀碰撞、空输入、taskId 非数字）。
5. **`TaskMover.frontTask` 找不到任务**：正则只认 `taskId=`，真实 dump 是
   `Task{hash #123 ...}` → 两种形态都认。
6. **`am start` 误判成功**：`Warning: Activity not started...` 既无 Error
   也无 Exception，旧判据（无 Error 即成功）会把"没起来"当成功，于是不
   自愈。改正向判定：必须含 `Starting` 且无 `Warning`/`Abort`。
   另加 `safeComponent` 白名单才拼命令。
7. **`TouchTransformer.scaling` 方向注释与实现相反**（注释 dst→src，
   代码 src→dst）：TransformCheck 重写 54 项，用方向往返断言钉死。
   identity 仍恒 1：VD 模式零行为变化是"埋接口不改行为"的兜底。
8. **`PipBoard.switchFocus` 不撤销来源槽的 armed/longFired**：切焦点后旧槽
   继续吞后续手势。
9. **`HomeActivity` sink 每 onResume 漏一个 Activity**：`islandSink`
   是同一实例但旧代码无 remove，CopyOnWrite 集合永久持有已销毁的
   Activity（onLyric 每秒调一次 bind）。改 remove + add 恒单例 + onDestroy 摘。
10. **天气 20 分钟链断**：TICK 早退（weatherAuto=false / ctx==null）时
    `armed` 留在 true → `arm()` 直接 return，桌面不重启就再也不刷新。
11. **LauncherModel 两处数据脏**：widgets 存档 `optInt` 把 JSON null 读成 0
    （时钟组件悄悄复活）；`factoryReset` 漏掉全部标量（用户实测：恢复出厂
    后字号还停在 130%）→ `resetScalars()` 补齐字号/透明/外观/歌词/天气/权重。
12. **悬浮球恢复位置只判 <0**：>屏宽的脏值 + FLAG_LAYOUT_NO_LIMITS 直接
    渲染到屏幕外（用户以为服务挂了）→ 钳回 [0, 屏-球径]。
13. **桌面拖文件夹按名定位**：`dst.split(":")` 找同名文件夹会串；改走
    `model.addToFolder/mergeInto`（带 folderOf 迁移），并先判 model() 空。
14. **QuickBar NPE**：host.model() 空时 `m.quickbar.size()` 秒崩 HomeActivity。

### 泄漏 / 资源

15. **`Caps.exec` 无超时 = ANR 源**（QuickBar/Settings 多处命中）：改 3s
    超时 + `destroyForcibly` + 输出 256KB 上限，读输出放线程池。
16. **`VirtualDisplayHost.create` 传 AUTO_MIRROR**：建的是设备分身屏不是
    绘图屏；displayId 取不到时先 release 再返回。
17. **`WindowService` 重复建卡不关旧卡**：悬浮窗/VD/投影全泄漏；无 projection
    时空转前台服务常驻到进程死 → close 时 stopService。
18. **`SelfTestMirror` 中途 return 不停 mp**：前台服务 + 投影授权活到杀进程。
19. **`MediaListenerService` onSessionDestroyed/onListenerDisconnected 不
    unregister**：会话回调留在已销毁 controller 上。
20. **`LauncherModel` 全量 loadApps 在主线程**：每秒 tick 读配置时也跑一次
    （每应用一次 loadLabel IPC）。新增 `(ctx, false)` 只读存档重载，
    歌词/天气/悬浮球/触摸阈值全切过去（pinStatic 仍要全量）。
21. **`MirrorSlot.touchFor` 懒初始化无锁**：部署线程与触摸主线程都首触，
    各起一个 HandlerThread，被覆盖的泄漏。

### 安全（红线）

22. **RootMain 私有 socket 无鉴权**：抽象 socket 上任意同命名空间进程可连，
    等于给任意 app 开"拉起虚拟屏 + 注入触摸"的特权通道 → peer uid 只放行
    root/system/shell。单行 64KB 上限，超长行读干再拒。
23. **PrivCodec 脏报文**：`split(" ")` 吞尾随空串；MOTION 的 count 与实参
    不匹配时静默只取前几段 → `split(-1)` + 长度严格相等。
24. **MOVE/REMOVE 命令参数**：RootMain 已有 try/catch 兜底，本批次只补
    `Split(-1)`/空串校验路径。

### 清理

25. **`autoPip` 死代码**：prefs 里从未写入此 key，恒 false。删。

### 验证

- `typecheck.sh`（javac 全量）通过。
- 自检全套通过：TransformCheck 54 / StackListCheck 30 / PrivCodecCheck 30 /
  DumpParseCheck 14 / LrcCheck 15 / TrustedFlagsCheck 10 = **153 项**。
- QuickbarCheck 需现生成 R（R.java 由 aapt2 产出），本批次未改其面，
  沿用旧结果。

### 复盘

- 做对：解析器类 bug（StackScan/TaskScan/PrivCodec）全部写进自检，下一轮
  改口径先跑自检再上设备。
- 做错：`Caps.exec` 的超时方案第一版直接在 `Exec` 里写 `linux.os.Process`，
  被 `import android.os.Process` 遮蔽编译失败四次才看出——**本文件顶部已有
  `android.os.Process` import，写 `java.lang.Process` 必须写全限定名**。
- 决策：MOVE/REMOVE 的 uid 校验放在 RootMain（守护进程侧）而不是 RootOps
  （应用侧）：应用侧可被 hook，守护进程是唯一可信边界。

---

## 批次 Q — 用户实测两画布问题：第二画布里套着第一画布 + 高德黑边；删「点击接管」

### ① 套娃（第二个画布里显示第一个画布）

**根因不是槽位逻辑，是投影会话配额。** 两块画布复用同一个 `MediaProjection`
对象：Android 的一个录屏投影会话只能建一块虚拟屏，第二块
`mp.createVirtualDisplay(...)` 出来的屏会把第一块的画面整体"复印"过来 ——
用户描述的"镜像复制第一个画布、无限递归嵌套"正是这个表现。（自查代码时
两槽各建 VD 的写法是对的，错在把同一个 mp 传给两个槽。）

**修复**：
- `PollToken` 用同一次授权结果取**两份**独立 MediaProjection
  （`mpm.getMediaProjection(code, data)` 调两次），`proj[1]/proj[2]`
  各建各的 VD；Session 各自 stop、各自注册回调。
- 拿不到第二份时**显式降级**并写 error 级日志（不再静默套娃），
  日志提示靠 `dumpsys display | grep -i virtual` 只看到一块屏。
- `MirrorSlot.teardownVd()` 停自己那份会话（每槽独占，不会误杀对槽）。
- 共屏检测网：两槽握同一 displayId → 直接拆本槽 + error 日志
  （宁可拆一条，也别再出现套娃）。

### ② 高德四周黑边

**根因是密度，不是尺寸。** VD 尺寸本来就是按 SurfaceView 像素 1:1 建的；
黑边来自把设备 densityDpi（K60 ≈ 440）传给 366px 宽的小屏 —— 应用看到
~85dp 视口，高德按"小屏设备"版式渲染，或触发 size compat 后居中留黑边。

**修复**：`dpiFit()` —— 画布像素折成 ~280dp 基准反算 dpi
（366px @ ~209dpi ≈ 280dp，与紧凑手机视口同量级），宽高两侧都钳，
不低于 mdpi、不高于设备默认。触摸坐标走 VD 像素，不受 dpi 影响（仍 1:1）。
`am compat enable FORCE_RESIZE_APP + NEVER_FIX_ORIENTATION` 保持
（清槽时 reset）。**验收口径**：先拿时钟 App 验VD 铺满（时钟铺满→VD 参数
没问题；时钟也黑边→ROM 层 letterbox，另查 sizeCompat）；再验高德。

### ③ 删「点击接管」

用户原话："还有点击接管什么鬼？"。这是我自作聪明加的非焦点画布提示，
违背了"界面只要两个画布，不要多余的东西"。删掉 TextView 本体与显隐逻辑，
非焦点画布**只留环境光遮罩 + 焦点描边**。

### 复盘

- 做错：批次 L 引入的两槽共用一个投影会话，直到用户真机跑双画布才暴露。
  共享受限资源（投影/麦克风/相机）必须逐槽独占，写两槽架构时就该问一句
  "这个 session 允许多少实例"。
- 决策：黑边先按"密度"修而不是按"尺寸"修 —— VD 尺寸本来就 1:1，唯一可疑
  的就是密度；时钟 App 是判据（应用铺满是 VD 参数问题，只有高德不铺满是
  它自己的小屏版式）。

## 批次 U — CarPlay 风格换皮（新增「苹果互联」预设）

用户拍板范围（question 确认）：**只换皮不动结构**——新增「苹果互联」主题预设 +
全局圆角语言；PiP 画布的 SurfaceView 保持方角（真圆角待 TextureView 化，单独批次）。

### ① 新预设「苹果互联」

- `Theme` 数组 index 0 新增 `"carplay"` / 显示名「苹果互联」/ 强调色 `#0A84FF`；
  `DEFAULT_ID = "carplay"`，新装与恢复出厂即此风格（`LauncherModel` themeId 字段默认 +
  resetScalars 两处同步）。
- `Skin.apply` 识别 carplay 走 Apple 系统色板：深色底 `ground #000 / panel #1C1C1E /
  card #2C2C2E / leaf #0A84FF / leafDim #0060DF / text #FFF / textDim #8E8E93 /
  bad #FF453A / warn #FF9F0A`；浅色底 `#F2F2F7 / #FFF / #FFF / #007AFF /
  text #000 / textDim 由 0x3C3C43 混 40% 白`。**中性灰阶不带主题色倾向**是 CarPlay
  的视觉核心；自定义强调色仍可覆盖 leaf（换苹果底 + 自定义蓝不冲突）。
- `colors.xml` 编译期默认同步成 Apple 深色（首帧兜底不再泛绿）；`styles.xml`
  colorAccent 本就指向 `@color/leaf`，拾取 Apple 蓝无需改。

### ② 全局圆角语言

- `Skin` 新增造形 helpers：`round(color, dp)` / `pill(color)`（999dp 变胶囊），
  用静态 `density`（apply 时刷新）换算 px，**调用点不必传 Context**，sweep 机械化。
  密度兜底 3f（约 xxhdpi）。
- sweep 27 处 `setBackgroundColor(Skin.c(R.color.card))` 及同型 → `Skin.round(...)`：
  行/盒/容器 12dp（AppList、Folder、Search、SettingsHub、SettingsSection、RootPanel、
  VirtualDisplay、WindowTest、PipBoard、LayoutMode、DesktopView 组件卡/快捷栏、
  HomeActivity 底按钮）；按钮/把手/搜索框/编辑条 pill（HomeActivity chip、MiniPlayer、
  DesktopView dockHandle、Search 输入、SettingsHub 搜索行）；SettingsSection 色片 6dp。
- 保持平面的 15 处：全屏 ground、dockBar、PipBoard 画布容器、顶/底栏（CarPlay
  栏本就用平底）。WindowCard 标题条原是写死绿 `0xCC131a15`，改走
  `Skin.bar(Skin.c(R.color.card))` + textDim（换肤后浮动卡片不再掉色）。

### ③ 可读性微抬

CarPlay 风格上 9/10sp 偏小：全部 9sp→11sp、10sp→12sp（QuickBar×3、DesktopView×4、
WindowCard 标题、AppList/Folder/Search 副文案）。

### 验收口径（真机）

1. 新装/恢复出厂默认进「苹果互联」；主题切到「薄荷」/「叶影」再切回，颜色齐全回位
2. 桌面：编辑条、chip、dock 把手、组件卡、快捷栏均为弧度/胶囊；其余区域纯平面
3. 画中画两块画布 Surface 仍为方角、无圆角伪影（预期行为）
4. 浮动卡片（WindowCard）标题条跟随当前主题变色
5. 小字号屏幕：QuickBar / 应用列表副文案可读，无拥挤

## 批次 V — P2-16 遗留 17 项逐条复盘（亲自读码坐实 / 杀误报）

范围：批次 T 期间代理报了 17 项但未经亲自复核的清单（P2-16）。本批逐项读码，
坐实 12 处修掉，杀 14 项误报，另坐实 2 项架构级问题列 P2-18 下批做。

### 坐实修复（按文件）

- **GardenActivity**：① 叶子坐标 `dp(ballX)` 双倍换算——ballX/ballY 由 BallService.snap
  存的是**像素**（lp.x/lp.y），这里再过 dp()，440dpi 机上叶子飞到 2.75 倍远；
  改直接用像素并钳屏内。② 时钟不走字——build 只画一帧，补 Handler 每秒刷新
  时钟与日期（onResume 起、onPause 停）。
- **BallService**：长按 500ms 弹菜园后松手，`!moved` 仍成立 → tap() 又把桌面盖上。
  补 longFired 标志位，长按已发就不再 tap。
- **RootPanelActivity**：onResume 主线程跑 envInfo = 2 次真实 su 落地
  （settings get + dumpsys focus，各 3s 超时）；hasRoot 冷缓存首调也压主线程。
  两者挪后台线程回贴 UI；root 探测先画 UI 后台补警示条。
- **WindowTestActivity**：同型——Caps.report 冷缓存时主线程起 su；排障页恰恰最常被
  adb 直启，缓存最可能冷。挪后台线程。
- **VirtualDisplayHost**：create/release 加 synchronized——排障页每个按钮各起一条
  线程（btn() 里 new Thread），连点两下就是跨线程竞态：release 后 create 把
  displayId 写回去，屏永远释放不掉。（volatile 指控被 synchronized 连带覆盖；
  「attach 前 launchViaRoot 抛 ISE」不可达——attach 恒在 onCreate 先行，杀。）
- **Lrc**：① BOM（U+FEFF）trim() 剥不掉 → 首行时间戳对不上行首被丢，parse 入口剥。
  ② 超长 [mm:…] 让 parseLong 抛 NFE——lookup 的 MAIN.post 里那次调用会把
  **主线程崩掉**（外层 catch 只包 POOL 线程），时间戳解析就地兜 NFE break。
  [mm:99] 与重复时间戳是宽容解析/设计内行为，杀。
- **MediaListenerService**：onNotificationPosted 把每条通知标题+正文打进 logcat——
  本服务只借监听器身份拿 getActiveSessions 调用权，通知内容零用途，纯隐私泄漏，撤。
  playPause 快照竞态两个方向都收敛为 no-op，杀。
- **Wallpaper/LauncherModel**：① importImage 异常路径流泄漏（无 finally）→
  try-with-resources，半截文件落盘即删。② 库满 addWall 失败时孤儿文件残留 → 删。
  ③ removeWall 只删库条目**永不删盘上文件**，「恢复出厂清空壁纸库」后 walls 目录
  全是孤儿 → 删条目时连带删文件（只认 files/walls 目录，外部路径不碰）。
- **SelfTest**：自检把用户亮度钉死 128、音量打到 7 且不还原 → 亮度写后还原
  （保留写通道验证），音量没有可靠读回 API 改只读探针。
- **HomeActivity**：prefs 字段死代码（PREFS 常量另有他用保留）——删字段/赋值/import。
  island 与 DesktopView 双 sink 是设计内多订阅，杀。
- **DesktopView**：dispatchDraw 逐帧 new Rect/int[2] → 预分配字段复用。
  空文件夹 AIOOBE 杀：load（folders.add 前 isEmpty 检查）与自动整理（<2 键即解散）
  双层修剪，瞬时态同线程内消化，get(0) 不可达空列表。
- **BootReceiver**：判定出一个结构性错位——fireBoot 嵌在 pull() 里，**关「开机回桌面」
  会连带吞掉全部开机任务**；而 MY_PACKAGE_REPLACED 更新路径又无视开关硬拉界面 +
  重放开机任务。重构：autoHome 只管拉不拉界面（开机/更新都尊重）；开机任务与
  悬浮球自启只在真 BOOT 走（更新后 sticky 服务系统自己会拉起，不重放任务）。
- **SettingsSectionActivity**：① 定时解析与提示词自相矛盾——「730 表示 07:30」实际
  当成第 730 分钟 = 12:10；按 HHMM 口径解析（730 → 07:30，h≤23/m≤59 校验）。
  ② 延迟秒数 >约 24.8 天时 `*1000` 把 int 顶成负数，任务反而**立即触发**；
  改 long 解析 + 7 天上限。③ render() 从不重跑 Skin.apply——主题页里改主题，
  页面自己还挂着旧色板；render 前补 Skin.apply。（「默认 -1 永不到点」杀：
  describe() 显式标未定且可编辑。）

### 杀掉的误报（9 项 + 2 项记录在案）

tap 区域判定（slop 逻辑成立）、VirtualDisplayHost volatile（synchronized 覆盖）、
launchViaRoot attach 前 ISE（不可达）、WindowTest getDisplay NPE（catch Throwable 兜住）、
Lrc [mm:99]/重复时间戳、Pinyin 土耳其 I（已全程 Locale.ROOT）与输入无上限（缓存 400 上限）、
Theme accent 校验过松（两条路径都有 try/catch，全工程无裸 parseColor）、playPause 竞态、
purgeWalls 删当前壁纸（函数不存在，实际问题是反向的 removeWall 不删文件，已修）、
SelfTestMirror 结果未校验（taskOnDisplay 三处核对在位）、TaskEngine name 重算（触发是
持久化枚举字段）、空文件夹 AIOOBE、island sink 双轨、RootMain thread-per-connection
（本家连接数固定 + 空闲看门狗，维持记录备查）、WallpaperActivity loadLabel（该类不存在）。

### 坐实但架构级，列 P2-18

- loadApps() 主线程全机枚举：6 个页面 onCreate 直调（Home/Search/AppList/Settings×2/
  VirtualDisplay），bloaty 设备上 queryIntentActivities 100ms+。异步化要给 6 个页面
  补回调/占位渲染，超出"小修"范畴。
- 壁纸主线程解码：loadForScreen 在 Garden/Desktop/Home 的 onCreate 里同步 decode；
  后台加载管线连带三处渲染时机改造。

### 复盘

- P2-16 的 17 项里 14 项是误报——代理批量扫出的"嫌疑清单"价值在于圈定阅读范围，
  结论仍必须自己读码下。本批两处最有价值的收获（主线程崩 Lrc NFE、BootReceiver
  开关吞任务）都是复核过程中顺藤摸出的新问题，清单本身都没点名。

---

## 批次 W — 内置 LSPosed 模块：画中画应用强制横屏（真机截图坐实竖屏黑边后立项）

**目标**：用户真机截图显示画中画里高德/音乐 App 全是竖版 UI + 两侧大黑边，
并且拍板做 LSP 模块 hook（LSPosed API 102）。此前批次 R 的 `NEVER_FIX_ORIENTATION`
只能解锁 manifest 声明，挡不住应用运行时自己调 `setRequestedOrientation(PORTRAIT)`
——这条路线对高德无效，之前把"解锁 manifest"当成成立的能力是复盘误判，本批修正。

**注入点侦查（下载官方包静态分析）**

- 包：`com.autonavi.minimap` v17.00.0.2005（targetSdk 35，8 个 dex ~93MB），
  入口 activity-alias `com.autonavi.map.activity.SplashActivity`。
- manifest：几十个 Activity 声明 `screenOrientation=1`（PORTRAIT）——竖屏第一帧
  就是这么来的；少量 `=2`（user）/`=3`（behind）。
- dex 调用方扫描（自研 `/tmp/opencode/amap/dexscan.py`：解析 dex 头 +
  method_ids 名字匹配 + class_defs code 区间 + invoke 字节码正则定位调用方）：
  **106 个类**引用 `Activity.setRequestedOrientation`——mPaaS/H5 容器
  （H5ScreenPlugin/NXScreenOrientationProxyImpl）、支付宝 SDK、amap bundle
  （SpeakerModeManager/ModuleHeadunit/NaviMapView 等）全都在运行时反复锁方向。
- 结论：注入点 = `android.app.Activity` 基类，进程级 hook 全量覆盖 manifest 锁 +
  106 个运行时调用点，一个点管全部。

**改了什么**

1. `XposedEntry.java`（新增，自包含——跑在目标进程，LSPosed 自己的 classloader
   加载本 APK，主项目其他类在目标进程不存在，禁止引用）：
   - hook `Activity.setRequestedOrientation`：args[0] 非 SENSOR_LANDSCAPE(6) 一律改写；
   - hook `Activity.onCreate`（after）：创建完强拉一次横屏，第一帧就是横的；
     内部这次调用会再进 hook 1，参数已是目标值原样放行，无递归；
   - TARGETS 白名单（高德/百度/腾讯地图/网易云/QQ音乐）双重过滤，勾了名单外的
     应用也不生效。
2. XposedBridge 签名桩 `app/libs/xposed-api-82-stub-src/`（7 文件，签名与上游
   api-82 一致）→ `app/libs/xposed-api-82.jar`（5.5KB）只进编译期 classpath
   （javac + d8 --lib），运行时由 LSPosed 提供，不进 dex。
3. manifest：`xposedmodule`/`xposeddescription`/`xposedminversion=102`（这是 LSPosed
   API 版本号，用户用的就是 102，与参考实现 CarWithX `com.leting` 一致；此前误写 82
   ——那是编译期签名桩 artifact 的版本，不是 API 版本）/`xposedscope=@array/xposed_scope`。
4. `res/values/arrays.xml`：默认作用域与 TARGETS 一致；`assets/xposed_init`：
   入口类 FQCN。
5. `build.sh`：aapt2 link 加 `-A assets`；javac/d8 挂签名桩；缺桩/缺 assets
   前置 fail（防静默打出无模块的包）。

**使用步骤**：装新包 → LSPosed 管理器启用「海鸥桌面」（作用域按 xposed_scope
预填，可增删）→ 强杀目标应用进程（高德）让其重启加载 hook → 画中画部署高德。

**验证**：javac 类型检查过（含新 jar classpath）；自检 123/123；dex 扫描法
在 8 个 dex 上跑通（106 命中即证）。真机验收列 P2-19。

**遗留**：目标 App 的弹窗/透明页也会被拉横屏（预期内，车机场景可接受）；
应用内部横竖屏状态机若与 WM 冲突需真机看 logcat（SeagullLsp tag）。

## 批次 G 开机链（G1+G2）

**G1 开机自启恢复** — 官方语义是「本次开机后恢复上次的画布」，用
SystemClock.elapsedRealtime<90s 判开机窗口，规避 BOOT 广播与 home 启动的时序
竞态，零新增进程间通信。slot1 复用现有 deployIfBound+300/600/900ms redeploy+
selfHeal+repin 重试链；slot2 只在开机窗口内放行 s2Entered（autoRestore 开且
pkgOf(2) 非空），批次 CG 的「手动显式进入」语义日常保持。新增
LauncherModel.autoRestore（默认开）+ 设置页「开机恢复画布」开关 +
Manifest QUICKBOOT_POWERON。

**G2 场景一键** — 一键把两块画布布成预设应用组合。复用 QuickBar 现成的
@fn: 前缀分发模式，场景 key 约定 @scene:<名字>（名字而非索引，重排序安全）：

- LauncherModel：Scene{name,pkgA,pkgB} + scenes 列表（全局共享）+ findScene，
  存档 save/load 增 scenes 数组（n/a/b 字段）；
- QuickBar：@scene: 格渲染为叶子色文本，tap 分发 host.onScene(name)
  （接口默认方法，宿主按需覆写）；
- DesktopView：quickSlotMenu 增「场景…」+ Host.onScene 转发
  HomeActivity.applyScene；scenePickDialog（无场景时提示去设置页）；
- PipBoard.applyScene(pkgA,pkgB)：savePkg 两槽落盘 + s2Entered 按 pkgB 非空
  放行/上闸 + updateHints + deployIfBound（幂等部署链）+ 快照重对齐；
  空槽场景 slot2 回落占位语义；
- 设置页（快捷栏）：场景 section（新建/画布 1/画布 2/重命名/删除），
  重命名与删除同步清洗所有布局快捷栏里的 @scene: key（quickbarByMode
  为 private，新增 allQuickbars() 访问器）；删除场景即清格，悬空 key 兜底
  toast「场景不存在」。

**复盘**：QuickBar/设置页的既有模式（choiceRow/actionRow/inputDialog/
appPicker）让本功能零新增 UI 范式；主要坑是编辑工具多行 oldString 按首尾
锚块匹配吞中间内容（QuickBar cell 与桌面菜单两处），改小锚点编辑后 javac
恢复绿。真机待验：场景点击→双槽重布的流畅度、空场景（两槽都占位）回落
表现。javac --release 11 绿。

**批次 G 小结**：开机链两功能均走「复用既有机制 + 最小新增」，G1 零新
状态机（窗口判定+重试链），G2 零新 UI 范式（key 约定+幂等部署）。

## 批次 H GPS 管线（H1-H4）

**H1 LocationHelper**（新文件）— 车速/海拔航向/行程共用的单例定位管线：
acquire/release 配对 fanout，最后一个退订者 removeUpdates；GPS_PROVIDER 在位
优先、否则回落 NETWORK；requestLocationUpdates 1s/0m 节流；回调切主线程；
10s 无新 fix = 失联（UI 显示 --）。权限：ACCESS_FINE/COARSE_LOCATION
（manifest 新增）+ 点按行车块运行时申请，回执经
HomeActivity.onRequestPermissionsResult 转发。

**H2/H3/H4 行车块**（WallpaperPage）— 调研期发现原定落点 makeWidget 所在的
DesktopView 已是上代桌面死代码（零实例化），按 BACKLOG「与时钟/歌词同套摆位
缩放」的原始意图改落壁纸页：一个可拖动/双指缩放的行车块，三行分别为
车速（大字 km/h）、海拔+八方位航向、行程（点火时长+里程，speed>1.5m/s
计入位移，重启归零）。可见性仲裁：关（model.wallGpsEnabled，隐藏后经时钟
块菜单「显示行车块」恢复）/ 无权限（缩成「点按开启定位」）/ 有权限
（订阅 1s 更新，事件驱动原位 setText）。摆位/缩放存 model.wallGpsX/Y/Scale，
JSON 存档与 wallClock 同构。

**复盘**：本批次的真正工作是「找到活的落点」——BACKLOG 写的是 makeWidget
加一类，但那个组件条已死；硬塞死代码等于交付不可见功能。改落壁纸页后
Drag/Zoom/存档三套机制全部复用，新增代码只有可见性仲裁与三行格式化。
真机待验：车机 GPS 天线在位（dumpsys location）、隧道丢星显示 --、
授权弹窗与回执刷新、驻车归零。javac --release 11 绿。

## 批次 I 信息组件（I1-I5）

**I1 LunarCalendar**（新文件 + LunarCheck 自检）— 自研单文件查表法落地，
关键决策：位表不由网页抄写，而是用 lunar-java（cn.6tail:lunar 1.7.3，仅
生成期用，进不了 APK）逐项生成 1900-2100 共 201 项，与社区经典表
（1900=0x04bd8...）逐位一致；随后全量表内 67537 天逐日与 lunar-java 比对
0 差异，LunarCheck 固化 30 个机器生成用例（锚点/春节/闰月首末/表界）。
教训入册：手写万年历期望值错 10 处，期望值必须机器生成。

**I2 农历行** — 时钟块日期行下加 "农历 腊月十九 · 乙巳(蛇)"，超表隐藏，
随字号等比缩放。

**I3 倒计时块** — 壁纸页独立块（可拖/可缩放），点按菜单改名称/改日期
（AlertDialog+EditText，yyyy-MM-dd 校验）；距目标 N 天/就是今天/已过 N 天；
跨零点由 30s tick 重算；未配置时显示「点按设置」。

**I4 指南针兜底** — 独立罗盘盘面在车机（横屏固定+GPS 航向常在）价值低，
落为行车块航向行的兜底源：GPS fresh 时用 GPS bearing，失联（>10s）时用
加速度计+磁力计融合方位角（500ms 节流、横屏 remap、最短角差平滑）；
无磁力计的车机静默降级为 "--"。

**I5 监控块** — 内存/CPU/存储三行小字，默认关（时钟块菜单开）；采样在
后台线程（cpuPct 内部 120ms sleep 不能上 UI 线程），结果回 UI 线程原位
setText；30s tick 驱动。

**复盘**：壁纸页「块」生态成型——时钟/行车/倒数/监控四块共用 Drag/Zoom/
placeBlock/saveBlockPos 一套机制，时钟块菜单升级为块总开关（隐藏的块在
这里找回）。lunar 表生成→全量验证→固化自检的流水线可复用到后续任何
「查表+验证」类数据。真机待验：车机磁力计有无、农历行字号观感、
倒数块菜单操作路径。javac --release 11 绿 + LunarCheck 绿。

## 批次 J 负一屏（J1-J5）

**J1 容器** — NegScreenView（FrameLayout 双列卡）作为桌面第 0 页挂入 PagerView
（PAGE_NEG，原壁纸/主界面/应用页顺移，默认页 PAGE_MAIN 不变）；翻页驱动
setActive(on)：2s 开关状态轮询只在负一屏可见时跑，离开页即 removeCallbacks，
杜绝在其他页白烧 root exec（延续审计 M4 纪律）。

**J2 天气卡+限行卡** — 天气卡点按 Weather.refresh，正文 summary+三天预报+
updatedLabel（时间源 model.weatherUpdatedAt，草稿期误写 weatherAt 已纠）；
限行卡解析 restrictTails "1,6,2,7,3,8,4,9,5,0"（周一..周五各限两个尾号），
周末显示今日不限行；设置页新增「负一屏」分区（开关+城市+尾号 10 位校验）。

**J3 快捷开关** — WiFi/蓝牙/飞行四 chip（热点 chip 直开系统热点页），
状态 2s 轮询 isWifiOn/isBluetoothOn/isAirplaneOn 后原位改色（M4），
toggle 走 SysOps.set* 并 toast R 结果（草稿期把 R.out 误记为 R.msg 已纠）。
RESEARCH A5 结论落地：热点 service call 交易号随 ROM 漂移，弃探号改直开
TetherSettings（intent 主名 + com.android.settings.TetherSettings 双保险）。

**J4 日志导出** — RootLog 全文 + logcat -d -t 500 -s Seagull*，头部带
versionName（构建注入 git 短哈希，报障即版本）；三级回落：/sdcard/Seagull
File API → root cp → getExternalFilesDir；导出后台线程，回执 uiPost 后台
线程纪律。

**J5 目的地卡** — 数据统一 LauncherModel.NegDest/dests()/setDests()/removeDest()
（设置页增删改、负一屏长按删，同源 JSON negDests 最多 4 条）；拉起级联
amapuri dev=0（GCJ02 直传）→ baidumap coord_type=gcj02，resolver 探测 +
Manifest <queries> 声明；草稿期 NegScreenView 自带 Dest 解析与模型重复，
收编进 LauncherModel（DRY）。

**复盘**：① 页序重排只动 PAGE_ 常量与 addView 顺序，PagerView 任意页数
基建零改动（当初按 index layout 的设计此时兑现）；② 轮询生命周期挂宿主
翻页而非页面自身可见性，是「车机省电」与「root exec 节制」的交叉点；
③ 本批次草稿三处 API 记忆偏差（R.out、weatherUpdatedAt、inputDialog 3 参）
全靠 javac 兜住——先写码后对签名的流程风险被类型检查完全覆盖，但下次
应在写码前先 grep 签名再动手，减少一轮返工。真机待验：热点页拉起、
导航深链级联、/sdcard 直写在目标 ROM 是否放行。javac --release 11 绿。

## 批次 K 壁纸联动（K1）

**K1 天气联动** — 联动属于 opt-in：设置页「主题与壁纸」加开关+壁纸包目录
（ACTION_OPEN_DOCUMENT_TREE，takePersistableUriPermission 持久化读授权，
免存储权限）。目录约定（调研业界粒度：晴/多云/阴/雨/雪/雾+昼夜变体）：
包根目录下 sunny/cloudy/fog/rain/snow/night 六个子目录，各放一段循环视频
（mp4/webm/3gp/mkv 取第一个）。映射：WMO 0-1 晴、2-3 多云阴、45/48 雾、
51-67+80-82+95+ 雨、71-77+85/86 雪；夜间主题（dayNight=DARK）优先 night/，
没匹配回落手动动态壁纸（RESEARCH B6：匹配失败回落当前壁纸）。

实现要点：① weatherCode 随 Weather.refresh 落档（-1=未取，换城市/恢复出厂
清 -1）；② WallpaperVideoView 增加 content:// 源支持（SAF Uri 走
setDataSource(context, uri) 两行改动）；③ SAF 子目录列举跨 Binder，
WeatherWall.resolve 放后台线程、结果回主线程；④ HomeActivity.syncWallVideo
升级为「联动键缓存」：key=code|dayNight|dir|manual，键不变直接复用上次解析
结果，解析中不动现有层（防闪）；⑤ Weather.onUpdated 静态钩子把「取数完成」
事件递给宿主（NegScreen 手动刷新/设置页刷新/20 分钟自动档全走这一条），
onDestroy 摘除防静态持死。

**复盘**：动态壁纸基建（批次 CI 的 videoLayer/setPath）这次只加了两块砖
——Uri 源与联动键缓存——零基建改动，验证了当初「换源就 setPath」的幂等
设计。SAF 目录树方案取代「每类视频 SAF 单选导入」：用户选一次目录、
改包内容即时生效。真机待验：目录授权持久化在目标 ROM 的兼容性、
夜间优先的实际观感、解析失败的静默回落。javac --release 11 绿。

## 批次 L 导航卡片（L1）

**L1 导航通知解析骨架** — 按清单只做骨架：NavNotiParser 静态解析器
（NAV_PKGS 高德/百度三包名 + T_TURN/T_REMAIN 两个正则模板常量），模板
句式按语音播报同构（"N米后右转"/"前方N米右转"/"剩余 N 公里"）先行铺底，
**真机把两类导航的 ongoing 通知实际文案探明后在常量处填改**——这是清单
明示的延期项，骨架交付不等于模板终稿。

管线三口：onNotificationPosted → feed（isOngoing 且模板命中才更新，
否则清态=静默隐藏）、onNotificationRemoved → retract（导航通知被撤当
导航结束）、onListenerConnected → 回放 getActiveNotifications（服务重启
后岛横幅不用等下一次播报）。IslandView.bind 横幅优先于时钟/歌词；
HomeActivity onResume 挂静态监听、onDestroy 摘（与 Weather.onUpdated
同一纪律）。

**复盘**：① 网上查不到两类导航通知栏的权威格式（语音播报句式倒是确认了
距离+转向的结构），骨架+模板常量正是为此设计的落点；② 与 NavCard
（批次 AN 车联服务）完全解耦：车联通走卡片、通知通走岛横幅，两条数据源
互不等待；③ 正文解析结果只进内存不进 logcat，延续批次 V 的通知隐私线。
真机待验：高德/百度 ongoing 通知实际文案（回填模板）、百度车机版包名
（现挂 com.baidu.BaiduMap，车版可能是 com.baidu.BaiduMap.car 之类）。
javac --release 11 绿。

## 批次 M 本地音乐（M1-M5）

**M1 扫描** — 三来源：① 公开 Music 目录 File API（Lyrics.localFile 同一前例）；
② StorageManager.getStorageVolumes() 可移动+mounted 卷，getDirectory()
（API 30+ 公开）可读走 File 遍历，读不动记 uuid 交 root find；③ root find
/mnt/media_rw /storage 全量兜底。命名约定「歌手 - 歌名.ext」拆元数据
（与 Lyrics 找 .lrc 的约定天然对齐），不逐个开 MediaMetadataRetriever
（大库太慢）；同目录同名 .lrc 记进 track.lrcPath。后台线程，上限 2000 首。

**M2 播放服务** — MediaPlayer+前台服务+标准 MediaSession。设计核心：
本地播放就是一条普通媒体会话 —— MiniPlayer（getActiveSessions）和歌词
组件自动读到，播放/暂停/切歌/seek 经 transport 回调回到服务，MiniPlayer
的控制键不用改一行代码就管本地歌。prepare 放后台线程（本地大 flac 同步
prepare 不上主线程）；AudioFocusRequest(GAIN) 正常申请。

**M3 列表页** — 播放头+ListView 全曲目；点行=队列即列表从该首播；进度条
拖完松手才 seek；高亮行变了才 notifyDataSetChanged。

**M4 歌词联动** — 关键发现：框架 MediaMetadata 没有自定义键（LYRICS 是
androidx 的常量），fromSession 只能读 description.extras，而框架 Builder
注入不了 extras —— 「元数据塞 lrc 全文」路线封死。改走两条现成路：
Music 目录的歌由 Lyrics.localFile 同名命中；U盘/root 来源由新增的
MusicLib.lrcFor(title,artist) 在 Lyrics 解析链里兜底（扫描缓存线性找）。

**M5 桌面块** — musBox 第五块进块生态（Drag/Zoom/placeBlock/saveBlockPos
全复用）：当前曲+下两首+提示行，点按开 MusicActivity（选歌=点歌），
长按=块菜单；时钟块菜单加「显示音乐块」；tick 原位 setText。

**复盘**：① M2 的「白拿」设计最值：会话标准协议让 MiniPlayer/歌词/控制
三处 UI 零改动接入本地播放，验证了当初把 MiniPlayer 押在 MediaSession
而非私有快照上的正确性；② M4 的 androidx 依赖陷阱差点踩进去——写码前
先 grep 框架 API 再定方案，这次是 javac 拦住了；③ 扫描缓存（MusicLib.last）
成为 M3/M5/M4 三处共用数据源，一次扫描全桌面受益。真机待验：U盘热插拔
后的重扫（现只在进页/开块时扫，插拔事件未监听）、前台通知在目标 ROM 的
常驻表现、ROOT find 的 2>/dev/null 在 toybox 的兼容性。javac --release 11 绿。

## 批次 N 手感（N1 桌面手势 / N2 主题包 / N3 G值表块）

**做了什么**
- N1：HomeActivity.dispatchTouchEvent 挂桌面手势，只在壁纸页（PAGE_POSTER）生效——双指各下滑 130px 熄屏（root `input keyevent KEYCODE_POWER`，线程跑，无 root 静默无效+toast 提示）；单指 420ms 内上甩 160px（横漂 < 竖程一半）进画中画分屏页。长按拖拽调分屏 PipBoard 触摸区已有，不重复造。
- N2：主题包三旋钮全局化——Skin.radiusScale（round() 统一乘，胶囊不描边防挤）、Skin.glassAlpha（panel/card 吃额外 alpha 压壁纸=毛玻璃观感，ground 不动保对比）、Skin.outline（描边=文字/底色中间调 alpha 0x40）；设置页「主题包」区三个控件（圆角 50~150% / 玻璃 0~80% / 描边开关）；模型 themeRadius/themeGlass/themeOutline 落 JSON，出厂重置归位。
- N3：G值表块（第六块，musBox 同款 Drag/placeBlock/saveBlockPos 生态）——加速度计幅值 /9.80665 低通 0.2 得当前 G，会话内峰值跟踪；点按菜单（大小/清零峰值/隐藏）、长按总菜单找回；时钟块菜单加「显示G值块」；150ms 节流+文本变化才 setText（审计纪律）。频谱弃决策落档：Visualizer 要 RECORD_AUDIO，桌面常驻权限成本过高。
- 传感器改造：startSensors 拆开加速度计与磁力计的绑定——原来两个都拿到才注册，现在加速度计单独够用（G 块零磁力计依赖），磁力计缺失时指南针兜底照旧静默失效（accOk&&magOk 门）。模型 wallGx/Y/Scale/Enabled JSON 三处（save/load）齐。

**复盘**
① 手势选在 dispatchTouchEvent 而非 pager OnTouchListener：窗口级先于子 View 消费，PipBoard 的 SurfaceView 和壁纸页的 Drag 都拦不住它，但副作用是块上快甩也会翻页（块会被带一下）——阈值 160px+420ms 已把误触压到可接受，真机再调；② 上滑手势只在壁纸页开、主界面画布不掺和：地图应用自己的滚动是它的领地，桌面手势跨界会打架；③ startSensors 的「加速度计+磁力计都到位才注册」原来是为了指南针，N3 把 G 块也压进来后必须拆开——旧逻辑会让 G 块在无磁力计车机上直接哑火；④ 熄屏方案选 root input 而非 DevicePolicyManager.lockNow：后者要设备管理员激活弹窗，车机场景一次性 root 前提下前者零交互。真机待验：input POWER 在目标 ROM 是否 toggles 熄屏（有的 ROM 灭屏后按 POWER 又点亮）、双指手势与壁纸页 widget 长按的冲突、玻璃 alpha 在亮色主题下卡片文字对比度。javac --release 11 绿。

## 终局 — 三次大复盘与修复（三组并行精读 → 亲自复核 → 自检交叉验证）

**第一轮（并行分组精读）**：三组 explore 子代理分别精读数据/服务层、UI 层、集成链，报回 30+ 条发现。P0 崩溃级：无。

**第二轮（逐条亲自复核）+ 修复（19 处）**

媒体链：
- MusicService prepare 竞态（快速连点切歌互踩静态 instance → 双路出声/泄漏/状态污染）：单线程 Executor 串行化切歌与续播的 prepare
- MusicService 焦点形同虚设（AudioFocusRequest 没挂监听器，导航播报被音乐盖住）：挂 OnAudioFocusChangeListener，LOSS/LOSS_TRANSIENT/CAN_DUCK 一律 pause
- MusicService 暂停态 PlaybackState 带 speed=1.0（AVRCP/仪表按速度外推会漂移）：暂停时 0f
- MusicService 起播失败仍占媒体会话（把其他已暂停播放器顶下去）：失败路径 setActive(false)
- MusicActivity 进度轮询从未启动（poll 只自续没人 post，播放头整页冻结）：onResume 起播 + onPause 摘除
- Lyrics.getActiveSessions(null)（无 MEDIA_CONTENT_CONTROL 必抛 SecurityException 被 catch 吞掉 → 歌词管线整体静默失效，M4 的 lrcFor 兜底成死代码）：传 MediaListenerService 的 ComponentName，与 MediaListenerService.refresh 同口径
- MusicLib.scan 并发（tick 与列表页可同时触发三来源扫描 + root exec）：进行中并入，回调登记集合统一回发；异常路径 finally 复位防止永久卡死

通知链：
- NavNotiParser 非 ongoing 通知误清横幅（导航应用推广通知一到达/一撤回就打断导航横幅）：liveKey 记录展示中的那条通知，feed 非 ongoing 忽略、retract 只认 liveKey

天气链：
- Weather 定时刷新写自己的模型实例，桌面 model 不重读（壁纸联动/负一屏天气卡永远旧数据，K1 钩子白接）：onUpdated 处理里先 model.load()
- syncWallVideo 解析回调乱序（两次天气更新间隔短时旧包短暂落层）：回调捕获发起时 key，不匹配丢弃
- alignVideoLayer 销毁后回调（死后往已拆的根挂解码器）：入口 isDestroyed/isFinishing 守卫

UI/生命周期：
- WallpaperPage onAttachedToWindow 漏 refreshGBlock/refreshMusBlock（换肤重建后两块永久消失且菜单找不回）：补齐
- NegScreenView 2s root 轮询泄漏（换肤重建后旧实例永久空转 + 树被 Handler 持死）：onDetachedFromWindow 自摘 + HomeActivity.onDestroy 补 setActive(false)
- NegScreenView.setActive(true) 漏 refreshDests（设置页改完目的地负一屏显示旧数据）：补齐
- musBox 长按错挂 showMonMenu（改的是监控块，复制粘贴串位）：补 showMusMenu（字号+隐藏音乐块）
- applySkin 漏 musL0-L3 补色（换主题音乐块保持旧色）：补齐
- G 块隐藏不摘传感器（行车块也关时 60Hz 空转）：refreshGBlock 隐藏路径按需 stopSensors
- 主题三旋钮不进 skinSignature（设置完回桌面不生效，要等下次重建）：themeRadius/Glass/Outline 拼进签名
- HomeActivity 包广播 receiver 不注销（匿名实例持死 Activity）：存字段 + onDestroy 注销
- 换肤路径旧 PipBoard 的 PrivClient 静态订阅不摘（新板 startWatch 见 subscribed()=true 挂空转，事件全进旧板持死旧树）：PipBoard.detachWatch()（cancelPending+退订）+ startWatch 改为无条件重订（subscribe 幂等换回调）；换肤分支补新板 onResume 接线 + syncWallVideo 重建视频层

手势：
- gestureWatch 按指针下标跟踪（先抬一根手指 getY(0) 错位可误熄屏）：pointerId 配对 + findPointerIndex
- 双指捏合缩放带下坠误触发熄屏：记初始间距，变化 >60px 判为捏合不熄屏

Manifest/杂项：
- 缺 FOREGROUND_SERVICE_MEDIA_PLAYBACK（Android 14+ 起音乐前台服务起不来）：补
- ACCESS_FINE/COARSE_LOCATION 重复声明：去重
- LOCKED_BOOT_COMPLETED 死条目（receiver 非 directBootAware 永远收不到）：删
- LocationHelper 开机时定位服务全关则整段会话永不重试：onProviderEnabled 补起订（appContext 持有防泄漏）
- SettingsSectionActivity 目的地改名称后不重绘：补 render()

**自检交叉验证（第三轮）**：javac --release 11 全量绿 + 8 项 selfcheck 全绿（DumpParse 14 / Lrc 15 / PrivCodec 39 / Quickbar 7 / StackList 30 / Transform 54 / TrustedFlags 10 / LunarCheck 30）。QuickbarCheck 的历史 Stub! 问题（DEVLOG :151 记录待修）本次顺手修掉：app/selfcheck/shim/android/util/LruCache.java 纯 JVM 垫片，运行时置于 classpath 最前覆盖桩实现，API 面按 LauncherModel/DockBar 实际用量实现。

**记录在案未修（P2，理由）**：
- MusicLib rootFind 走 Caps.exec 固定 3s 超时：U 盘曲目极多时第三来源可能静默为空——放宽超时要动 Caps 全局契约（其他 exec 调用方共用），列为真机验收项（表格 #9）实测定夺
- 新增 AlertDialog 未做统一生命周期解绑：与全项目既有弹窗同模式（换肤重建路径 WindowLeaked 风险），全局改造风险大于收益，维持现状
- addDest 坐标步骤取消时整条丢弃：UX 瑕疵，交互流程改动留真机验收后定

## 终局补丁 — BACKLOG #5 验收缺口：重启后播放列表与进度保留

**缺口**：M2 队列是纯内存态，BACKLOG #5 验收项「重启后播放列表与进度保留」未覆盖——清单对齐时只核对了功能项，漏了逐条验收标准。

**做法**：LauncherModel 增 musicQueueJson（路径数组）/musicIdx（断点曲序）/musicPos（断点秒数）三字段（save/load/reset 齐）；MusicService 落档点=play（换队列）/step（切歌）/seek/pause/onDestroy，恢复点=MusicActivity 扫描回执后 tryRestore + resume() 冷启兜底（MiniPlayer/方向盘直接按播放也能接上）；tryRestore 按存档路径对 MusicLib 扫描结果重挂队列（路径失效的曲目跳过，全失效返回不硬撑），断点秒数走 pendingSeekMs 在 prepare 起播后一次 seekTo。

**复盘**：① 写 persistPos 时顺手写了 `musicQueueJson = null` 想"不动这个字段"——JSONObject.put(key, null) 语义是**删键**，等于每次暂停都把队列清掉；LauncherModel 构造器自带 load()，重载注释（withApps=false=只读存档+只写场景）早写明了正确用法，读题不仔细；② save() 是全量落档无合并，任何"new 一个 model 改一个字段再 save"都必须走构造器加载路径——这条纪律值得进 MEMORY；③ 清单对齐要对着验收标准逐条核，不能只看功能标题。

## 用户反馈修复 — Dock 替换应用消失 + 设置页功能找不到

**Dock 替换应用后图标不显示（真 bug，三层修）**
- 根因：HomeActivity.replaceDockApp 往 dock 存的是裸包名（AppEntry.pkg），而 LauncherModel.App.key() 是「包名/Activity类名」（loadApps 给每个入口都填了 cls）——DockBar.bind 里 find(裸包名) 恒 null → continue 跳过整格，且坏 key 已 save 落档，从此那格永远空白。
- 修复：① 写入侧——replaceDockApp 按包名回 allApps 解析成全 key 再落档；② 读取侧——DockBar.bind 与设置页 dockBody find 失败时 findByPkg 兜底（旧坏档也能照常渲染）；③ 档案侧——LauncherModel.load() 里把历史裸包名 key 归一成全 key（withApps=false 实例无 allApps 自动跳过，下次带列表的 load 收敛）。

**设置页找不到功能（入口缺失）**
- 负一屏设置页（限行城市/尾号/目的地卡管理）在 SettingsHubActivity.SECTIONS 里压根没有行——J 批次造了 negBody 但忘了挂入口，功能等于黑洞。补 hub 行（桌面组）。
- 新增「桌面组件块」分区（hub 桌面组）：行车块/倒数日块/监控块/本地音乐块/G值表块五个显隐开关集中在设置里，之前只能通过壁纸页时钟块菜单找回（用户根本不知道这条路径）。开关改动 HomeActivity.onResume 走 poster.syncBlocks() 即时生效（onAttachedToWindow 同步点收敛成 syncBlocks）。
- 搜索关键词补齐：主题包/圆角/玻璃/描边/动态壁纸/天气联动/壁纸库（theme）、场景一键/布屏（quickbar）、本地音乐（market）、桌面手势/双指锁屏（touch）、导航横幅（island）、替换应用（dock）。
- dockBody 加指引：替换应用的入口在桌面长按 Dock 图标。

**复盘**：① 前几轮复盘的「权限面/入口面」核对漏了 SettingsHubActivity 的 SECTIONS 表——设置入口本身也是个需要「清单对齐」的面，光核对 SectionActivity 的 case 分支没用，得核对 hub 有没有行；② 替换应用这个 bug 在 M 批次前的代码里就存在（「用户反馈过替换点了没反应」的注释说明 CI 批次修过一半：修了 indexOf 找不到位次，没修 key 格式），根因是两个 key 格式（pkg vs pkg/cls）在代码里并存，写侧转格式时漏了这一处。

## 批次 O 日常可用度（O1-O4）
- O1 方控媒体键 — MediaKeyRouter 独立类（HomeActivity.dispatchKeyEvent 单点接线）：本地会话(playing/paused)优先→列表第一个→无会话 return false 走系统路由（不抢键）；DOWN 执行/UP 吞掉防二次；SecurityException（通知监听未授权）退回默认路由并 RootLog。转发日志 1s 节流（方控长按连发 down）。javac 绿。
- O2 专辑封面 — 双路：本地 MusicService 懒提取（PREP 线程 MediaMetadataRetriever，LRU4 按路径）→ publishState 塞 ALBUM_ART → 蓝牙歌词/方控链路白拿；远端 CoverCache（键 title|artist，LRU2，URI 后台单线程解码，同键 60s 负缓存）。音乐块加 musArt 缩略图行（22dp，前置），空闲分支升级「蓝牙播放中」覆盖渲染（Lyrics.activeController 开 public 复用，本地占位为默认渲染再覆盖=无状态残留）；MiniPlayer 加 56dp 封面位。设计偏离记录：块背景遮罩弃（换肤玻璃背景会打架）改前置缩略图，requirements.md AC4 同步改写。javac 绿。
- O3 配置导出/导入 — ConfigPort：prefs 全键 JSON（String/Boolean 直存、StringSet 打 __set 标记、其余类型跳过记日志=前向保护）+ meta 壳(ts/v/commit)；导出 files/export/ 5 份轮转，SeagullFileProvider 放开 export/ 段（原来只认 updates/）走 ACTION_SEND；导入 SAF 限 5MB 先 parseImport 校验（缺 meta/v/keys/非 JSON 各给可读文案）后单次 apply 批写回+bumpCfg，失败零污染。纯函数 buildExportJson/parseImport 抽出供 JVM 自检。javac 绿。
- O4 崩溃自恢复 — CrashGuard：uncaught 包装器（RootLog+files/crash/ 10 份轮转+同签名 24h 内 3 次置标记）→ 委托原处理器保系统终止语义；处理链自身全 try-catch（兜底器二次崩溃=什么都留不下）。consumeRecovery 在 HomeActivity.onCreate UI 建立前消费标记：清 mirror_pkg1/2（PipBoard.loadPkg 数据源）画布回落默认布局+一次性 toast。负一屏日志导出并入 crash 文件（最近 5 份原文）。签名=异常类名+首帧（车机同因崩溃首帧稳定，不含 message——同一崩溃点 msg 多变）。javac 绿。
- 自检基建 — org.json 垫片（shim/org/json，单遍递归下降 ~200 行）：android.jar 的 org.json 是 Stub 跑不了 JVM，ConfigCheck 需要。教训一：垫片只上运行时 classpath，与源码分开发编译（把垫片混进源码编译会让 Lyrics 的真 API 调用对不上垫片子集）；教训二：手写 brace 截取法有暗坑（`sb.length()>0` 恒真这类自欺条件），重写成单遍递归下降一遍过。10 项自检全绿（新增 ConfigCheck 14 项/CrashSigCheck 14 项）。

## 批次 P OBD2 车辆数据
- P1 ObdEngine/ObdParser — 零依赖自写 ELM327（协议作业抄 pires/obd-java-api 与 obd2_kit 公开清单，公式=SAE J1979 事实标准）：SPP UUID 00001101…，bonded 过滤 obdMac；AT 初始化 ATZ/ATE0/ATL0/ATS0/ATH0/ATSP0/0100 逐条等 '>'（2s 超时）；单命令轮询五 PID（010D 车速/010C 转速/0105 水温/0142 电压/012F 油量），0142 失效补 ATRV；断线 5s 重连、连续 10 轮全失效判离线重连；static State 快照（volatile 逐字段）UI 侧 1s tick 自取——零回调、与歌词管线同节奏；引擎自身全 catch 降级离线（兜底器纪律：数据功能不能拖死桌面）。HomeActivity onCreate start/onDestroy stop（ui.removeCallbacksAndMessages 不影响独立线程，stop 自己管）。
- P2 设置分区 obd — hub SECTIONS 加行（keywords 车辆数据/OBD/转速/水温/电压/电瓶/亏电/ELM327）+groupOf 归「高级功能」+subtitle 读引擎实时状态；section 侧：开关（开时顺手 ensureBtPerm）、适配器 bonded 列表单选（存 MAC 字符串）、间隔 choiceRow、阈值三档、实时状态 note（status+转速/水温/电压/油量）。设计偏离：REQ_OBD=0x5A15 没用——BLUETOOTH_CONNECT 复用天气定位的 9001 请求码，结果处理就是 render，语义完全一致；Manifest 三蓝牙权限前批次已在，无新增。
- P3 块接入 — 行车块：OBD 车速有效覆盖 gpsBig（"xx km/h OBD" 角标可分辨数据源），失效回落 GPS 估算（obdBigOverridden 布尔门）；新增转速/水温行（gpsObd 13sp dim），离线/失效收起不留空行；无定位权限分支也吃 OBD 车速（缩着的块照样显示真车速）。监控块加电压行（monL4，电瓶 x.x V，同样离线收起）。亏电提醒：低于阈值持续 60s 本地通知一次（channel seagull_obd，静音），恢复自动复位（R4.2）。刷新节奏：1s 精刷走定位事件流（有定位权限时），30s tick 兜底（无权限分支只有 tick 驱动——发现点：updateGpsRows 无权限时不被调用，兜底必须在 tick 里加显式行）。
- 自检 ObdCheck 24 项 — 五 PID 公式（含 13.48V/50.2% 精确向量）+无空格/多 ECU/回显/SEARCHING 过渡/错误 token/空串/null/缺字节/非法 hex/ATRV 带 V 裸数垃圾。修一处测试自身 bug：NaN 走 Math.abs 比较恒 false，断言工具缺 isNan 分支。11 套自检全绿。
- 待真机：ELM327 头子配对连接、熄火重连、OBD 车速 vs GPS 真值对比、电压/亏电提醒（验收表 17 项）。模拟器/桌面验不了蓝牙串口，代码只过了公式与协议解析层。

## 批次 Q 组件管理（负一屏卡片 + 壁纸页块）
- Q1 NegCards 纯逻辑 — DEFAULTS 序 weather/switches/restrict/dest/log；normalize（去未知 key/缺失追加序尾/去重保序，saved 空表回落默认）；move 相邻交换越界原样；filterHidden 清洗。LauncherModel 加 negOrder/negHidden（List<String>，save 存 JSONArray/load optJSONArray 逐项收）+ wallClockEnabled。
- Q2 负一屏 — 五卡视图构造一次、relayout 只动挂载关系（reparent，chip 颜色/天气文本零丢失）；卡片长按菜单 上移/下移/隐藏/组件管理；根视图空白长按 = 组件管理清单（点行切显隐，支持全隐藏，空白入口永远可找回）。默认序分列与 J1 原版逐卡一致。
- Q3 壁纸页 — 背景长按从「直接添加小组件」升级为入口菜单（添加小组件=原行为 / 组件管理）；组件管理六块清单含时钟块（新 wallClockEnabled 门，applyClock 统一控制，农历行随钟走）；时钟菜单追加 组件管理/隐藏时钟块 两项，原找回项保留。块全隐藏后空白长按仍可用（监听在页面根上）。
- 自检 NegCardsCheck 20 项 — 修一个设计错误：纯奇偶位分列会把日志卡（flat 第 5 位、偶数）分进左列，与原版右列 3 卡布局冲突；改成交替发牌+末位余数进右列（colOf 挂 total 参数），并加用例锁死默认分列。教训：分列规则必须拿真实布局当测试向量，不能拍脑袋写完再"验证"。12 套自检全绿。
- 交互偏离记录：负一屏移动用「长按→菜单→上移/下移」而非真拖拽（对齐全应用 AlertDialog 菜单习惯，跨列拖拽复杂度高收益低）；壁纸页六块真拖拽本就有（Drag 管线），本次只补时钟块隐藏与统一管理入口。

## 批次 R 音乐控制与直连歌词（底栏播放器 + 音乐块播放器化 + CARLINK 直连）
- R1 底栏迷你播放器 — btnPrev（G_PREV=左竖条+右三角，G_NEXT 镜像）插播放键前；标题列改竖排 LinearLayout[title, track]，进度条 3dp 自绘（track 圆角底+fill 直接改 LayoutParams.width），无时长/无会话 GONE；mediaTick 1s runnable 只在横幅 VISIBLE 时续跳（bindMedia VISIBLE 分支 post、GONE/抑制/detach 全 removeCallbacks，防幽灵跳）；进度=PlaybackState pos+速度×(now-lastUpdate) 外推（mediaProgress 0~1，无时长 -1）；封面走 CoverCache.get（artwork 位图+URI 双路已就绪），coverKey 记当前键——换曲才复位应用图标，同曲 1s 轮询不闪图标；MediaListenerService 加 meta()/mediaProgress() 静态读。
- R1.5 音乐块播放器化 — 封面 22→28dp+点按=playPause（封面区当播放键，零新增控件）；musLyric 12sp 单行歌词（Lyrics.Sink 注册，构造挂 onLyric 最后一槽 setText，空文本自然收起）；musCtrl 控制行 ⏮⏯⏭（GlyphIconView 30dp 热区 0.74 scale），本地队列或远端会话存在才露，纯空闲收起；播放态图标随 refreshMusBlock（本地 isPlaying/远端 PlaybackState）更新。
- R2 直连接收层 — CarLink 纯静态（JVM 可测）：ACTION com.seagull.carlauncher.CAR_LYRIC、extras line/line_t/pos/st/title/artist/cover、FRESH_MS=5000；fresh（ts=0 或超窗不新鲜，时钟倒退=刚收到算新鲜）；override（开关+新鲜双门，n 槽全空、翻译占倒数第二(n≥2)、当前行占最后——消费方统一把最后一槽当当前行；空行=全空清显；fallback 原数组永不被改写）。Lyrics.Direct volatile 四字段+registerReceiver（start() 注册一次，重复调用幂等，注册失败置 null 静默）；window() 头部单点覆盖——push 侧 sinks 与外部直调者（时钟块 tick）全部自动吃到，管线内零散布。
- R3 直连封面 — CoverCache.fromUri(key,uri) 新入口（LRU 命中→60s 负缓存→EX 后台解码），get() 原 URI 分支抽 decodeAsync 共用（行为零变化）；音乐块 showRemoteMedia 无会话封面时回落直连封面：fromUri 发起解码+musArt.postDelayed 1.2s 一次性补绘（isAttachedToWindow 守卫，重复 refresh 叠加 post 也只是 LRU 命中，无害）。
- 设置/开关 — LauncherModel.lxLinkEnabled 默认 true（老用户升级零操作，optBoolean 兜底），歌词分区 toggleRow「落雪直连（广播歌词）」bumpCfg+save（cfg 缓存代际失效，window 读侧立即生效）。
- 协议文档 docs/CARLINK.md — action/extras 名冻结表、行变化才发/空行清显/封面变化才带三条纪律、桌面 5s 断流回落语义、落雪 LyricModule 接桥说明、v1 版本纪律（新 extra 一律可选）。
- 自检 CarLinkCheck 24 项 — 修两处测试自身断言错：①时钟倒退用例预期反了（now<lastTs 恰说明广播刚到，应判新鲜）；②「新数组」回归断言写成空串（实际应等于行文本"A"）。教训：写新鲜度/槽位类用例先在纸上把边界语义过一遍再落笔。13 套自检全绿；javac --release 11 全量绿。
- 待真机（验收表 19 项）：底栏进度推进与封面、音乐块歌词行/控制键/封面点按、落雪补丁包（另一仓库 CI）装上后行级同步、断流 5s 回落、关开关复原。
- R4 落雪端补丁（lx-music-car fork carlink 分支 c6fbfab）— 评估期结论「行级时机在原生 LyricPlayer」落地：钩子挂 Lyric.setCurrentLyric（onPlay/onSetLyric/pauseLyric 全走这，行变化+清显一个口）；翻译取 extendedLyrics[0]（refreshLyric 先 translation 后 roma 的序保证），roma 行按内容比对剔除；st 用 LyricPlayer.isPlay（包级可见）。三个关键门全拆/绕：①LyricModule.lyric 懒建只在桌面歌词/蓝牙歌词开时发生——setLyric 改为懒建，直连不依赖任何 lx 开关；②refreshLyric 的 !isRunPlayer 早退会把解析链整个拦死（lines 永空→play 早退→零广播）——拆门，解析一歌一次成本可忽略；③pauseLyric 的清显也挂过 isRunPlayer——改为无条件（暂停/切歌广播空行，桌面清显，视图侧 isShowLyricView 门内行为零变化）。零 JS 改动。
- R4 CI 出包 — 落雪构建挂进海鸥桌面 build-apk.yml 新 job：clone caogenfunan123/lx-music-car carlink 分支（补丁常驻分支头，随分支走）→ npm ci（Node 18=.nvmrc）→ 还原 SEAGULL_KEYSTORE_B64 → gradlew assembleRelease -PMYAPP_UPLOAD_*（同海鸥签名，覆盖安装免卸载；secret 未配退回 debug 签名）。SDK/NDK 用 runner 预装（lx 自家 CI 同款依赖）。产物 lx-music-car-apk。
- 踩坑记录：lx 克隆 push 报 credential helper 500——桌面仓库的认证是 remote URL 内嵌 token（credential.helper 配置只是环境模板残留），lx 克隆照抄 set-url 后即通。
- R4 发布与验证 — 落雪包同款发布纪律落地：lx job 末步 gh release create/upload -R caogenfunan123/lx-music-car（tag=v<versionName>=v1.9.1-car.1，universal 改名 lx-music-car.apk 单资产固定 URL：releases/latest/download/lx-music-car.apk）；跨仓发布用桌面仓库新 secret CROSS_RELEASE_TOKEN（secrets API + pynacl sealed box 加密写入）。交付验证：双包 v1 JAR 签名块解 PKCS#7 取 X.509 指纹完全一致（71:33:05:F0…）——apksigner 的 SEAGULL-.RSA 与 gradle 的 CERT.RSA 只是签名块命名差异，证书本体同签，覆盖安装互不冲突。

## 批次 S 统一底栏与独立播放器（真机反馈三件套）
- S1 底栏迷你播放器权重化 — 用户反馈「底栏没有小的播放器」，根因在 O2 时代的 fitPass 设计：media 块 wrap-content，放不下就把整条藏掉（suppressedKey 记键防复闪）。宽屏画布上中段被 apps 菜单占掉，media 长期被"抑制"——机制正确但体验为负。重构：media 改 (0,-2,1f) weight 占满中段剩余宽（恒等于剩余宽，物理上永不超宽），titleCol weight=1 弹性收缩+去 maxWidth（省略号接力），progTrack 改 MATCH_PARENT（mediaTick 里 progTrack.getWidth() 逻辑零改动）；fitPass/suppressedKey/onSizeChanged 三件套整体删除。教训：LinearLayout 里"预估宽度再决定显隐"永远该先想 weight——让布局系统自己分。
- S2 独立播放器块（第七块）— 用户反馈「壁纸桌面音乐要一个单独的播放器控制组件，要能够设置大小颜色」。musBox 是队列视角（下两首/提示行），播放器块专注控制：row0[封面 44dp 点=playPause + 列[标题 15sp/来源 11sp]] + 歌词行（Lyrics.window 直取，与 musLyric sink 语义一致取最后一槽）+ 时间 m:ss/m:ss + 进度条（槽宽×进度，plTrack.post 布局后取宽，DockBar.mediaTick 同款）+ ⏮⏯⏭ 36dp。数据源统一 MediaListenerService.snap（本地/蓝牙/落雪通吃，比 musBox 的本地队列/远端会话双分支还简单）；空态「未在播放」但控制键保留（切歌后立刻有数据）。1s 自驱 playerTick（onAttached 启/onDetached 停/enabled 门三重防幽灵跳）。换色 PlayerSkin 六预设白绿蓝橙粉黄——单色方案：文本/控制键/进度填充同色，进度槽恒 33% 透明白（深壁纸兜底可读），GlyphIconView 加实例级 tint(int)（DockBar INK 默认不动）。缩放沿用捏合管线（0.5~2.4，只缩文本，封面/控制键固定——与 mus 块纪律一致）。长按菜单 尺寸四档+换颜色（单选）+隐藏；组件管理清单第七行；showClockMenu 找回项追加。LauncherModel wallPlayer 五字段持久化（x/y/s/c/on）。
- S3 移除画布键条 — 用户反馈「进入画中画那个底栏去掉，固定桌面的底栏为统一底栏」。PipBoard 玻璃键条（返回/桌面/导航栏）整体下线：buildKeybar/keyButton/KEYBAR 常量/barA/barB/ExitListener/DockToggleListener 全删，keybarReserve() 恒 0（VD 恢复全高，fixedVdSize/applyKeybar 的 squeeze 参数链保留但恒 0，改结构风险最小）；createCard 键条挂载块删除；HomeActivity 的 setOnExitSlot/setOnToggleDock 注入与 toggleDock() 删除。语义落点：Dock 恒显（expandSlot 不再 setDockCollapsed(true)，单应用态底部就是 DockBar）——批次 AD 画布与底栏零缝隙设计天然成立；退回分屏走 DockBar logo onHome（showSplit+enableSwipe+setDockCollapsed(false)，与原键条桌面键语义完全一致，故 ExitListener 直接删而非并入）；RootOps.injectKey BACK 注入能力随键条下线（应用自带返回 UI 可用，退出=logo）。踩坑：清理 DockToggleListener 的 edit 顺带吞掉了夹在两条注释中间的 ExitListener 声明——git diff 逐行核对发现，grep 全文件零声明确认后顺势全删（键条没了，两个监听都成死代码）。
- 自检 PlayerCheck 17 项 — 预设等长/色值向量/越界回落/名称回落/循环一致性/trackBg/fmtMs 七向量（0/负/进位/边界 599999→9:59、3599999→59:59）。14 套自检全绿；javac --release 11 全量绿。
- 待真机（验收表 20 项）：底栏横幅自适应（长标题省略不消失）、播放器块拖动/捏合/换色/隐藏找回、单应用态画布无键条且 DockBar 恒在、logo 退回分屏。

## 批次 S-RESTORE（9f71341）：一比一还原车联助手 hook
- 背景：升 xposedminversion 102（880cf64）后用户回报 hook 仍不生效；用户确认 hook 能力蓝本=车联助手（com.leting 3.0.0，备份 canfunan/leting-carlink）
- 做法：dexdump 逐指令译回 gaodehook.HookEntry（高德 7 hook）+ wangyihook.HookEntry（网易云手机/车机版 7 hook），类名/TAG/日志串/try 分层全对齐原版；xposed_init 三入口（XposedEntry + 两个克隆并存，A/C/C0/D 段保留）
- 交付：/workspace/SeagullLauncher.apk（1.0.9f71341，原签 713305f0）；装后强杀高德/网易云看 GaodeHook:/WangyiHook: 日志

## 批次 V（amapauto 纯 VD PiP 修正）：建屏主体与 Surface 挂接两处根因
- 现象：批次 U（a1bc017）装最新包后悬浮窗仍看不到高德画面。
- 根因①：VirtualPipController 在【应用进程内】用 PUBLIC 位建屏 —— 普通 uid 建的屏不受信，ActivityStarter 拒绝非属主上非信任屏，am start --display 落屏失败。本仓库已验证的路是 root 守护进程 uid 0 建 TRUSTED+PUBLIC 屏（RootMain CREATE / PrivClient.create，MirrorSlot 在用）。
- 根因②：守护进程建的屏没有 VirtualDisplay 对象，setSurface() 根本不存在 —— Surface 必须走 PrivClient.surface(displayId, surface)（Parcel+Base64 行协议，RootMain SURFACE 事务）。
- 修法：create() 先走 PrivClient.create（失败降回本地 PUBLIC 屏，保留批次 U 行为）；新增 attachSurface() 按建屏路径自动分流（root 屏过线协议、放后台线程防 ANR；本地屏直接 setSurface）；launchAmap() root 屏优先 PrivClient.launch（daemon setLaunchDisplayId，与 RootOps.launchOnDisplay 同款），退回 am start --display；release() 同步分流。PipOverlayService 三个 surface 回调全部改走 attachSurface，状态行显式标注 root TRUSTED 屏 / 本地屏，用户一眼看出走了哪条路。
- 批次 V 续（黑屏二分）：悬浮窗可见但画布黑 → 剩两种可能（任务没落屏 / 落屏但 Surface 断）。修三处 + 把判别做进状态行：① am start 输出校验，Error/Exception/Permission Denial 不再当成功；② attachSurface 记录挂接结果（此前静默失败）；③ SurfaceView setFixedSize 为 VD 分辨率（清晰 + resize 不再重建 surface）。新增 probeContent()：root `screencap -d <id>` 量 VD 截屏体积（纯黑几 KB，有内容 >50KB），2.5s/7s 两次探测，结论直接写状态行 —— 屏黑=落屏问题，屏有内容但窗口黑=Surface 链路问题。

## 批次 W —— 一比一复刻车联助手 3.0.0 的 VD 画中画管线

**依据**：`docs/CARWITH-ANALYSIS.md`（全量反编译报告）。黑屏三根因逐一对应复刻：

1. **落屏：锚点 + am stack move-task**（车联 c1/h.d，主路）
   - 新增 `VdPipAnchorActivity`：独立 taskAffinity(`com.seagull.carlauncher.pipanchor`) +
     excludeFromRecents + 透明 + setFinishOnTouchOutside(false)，复刻 PipAnchorActivity。
     先以属主身份把锚点放上私有屏（必然成功）→ 屏上有 root task →
     root `am stack move-task $TASK $ROOT true` 把高德搬进去。
   - shell 脚本**逐字**取自车联 smali（仅类名替换）；其 ROOT 解析只认旧格式 `^Stack id=`，
     Android 12+ 是 `rootTask id=`，失败时补丁脚本再试一次（兼容两种格式）。
   - 车联的降级链原样复刻：直启（flags 269500416 + setLaunchDisplayId）→
     root `am start --display -f 0x10104000`；再留 daemon 直启做第四层保险。
   - **不再 force-stop**：搬活任务（车联原文如此）。
2. **Surface：同进程直调**（车联 b1/b）—— `createVirtualDisplay(..., surface, flags=0, ...)`
   建屏直传，surfaceChanged → `vd.resize(视图宽高)` + `setSurface`，surfaceDestroyed →
   只摘 surface。批次 V 的 root 守护进程建屏 + 跨进程行协议整条退场（daemon 只剩第四层保险）。
3. **自愈：onResume 重部署**（车联 MainActivity.onResume → c.h()）——
   `HomeActivity.onResume → VirtualPipController.redeploy()`，幂等，任务被拉回主屏后
   回桌面即搬回。
4. **VD 尺寸 = SurfaceView 视图尺寸**：resize 跟随窗口拉伸（车联无黑边、触摸零换算的根本），
   触摸坐标映射自然退化为 1:1；探针（screencap 二分）保留。

**编译**：javac 全量 0 error（R.java 借用 gen-20261019 产物）。
**验收**：部署后状态行应显示「锚点+move-task · 探测中… → 屏有内容(NKB)」；
高德被拉回主屏后回桌面一次即自动搬回。

## 批次 W2 —— 用户截图实锤：目标应用写死车机版 = 每次必败；补「推荐应用」

用户截图（横屏主屏上的手机版高德 + 黑边、无任何画中画窗口）+ 反馈
「车联助手 lsp 里有推荐应用，你这个都没有，而且一直都没成功过」。复盘发现：

1. **画中画目标写死 `com.autonavi.amapauto`（车机版）**。用户设备上装的是
   手机版高德（截图即证）—— 没装车机版 → `resolveComponent` 返回 null →
   deploy 第一步就「解析不到入口 Activity」→ 四条落屏路全不用跑，每次必败。
   而车联助手的画中画目标就是**手机版高德**（其 xposed_scope 含
   com.autonavi.minimap；VD 布局按手机 app 适配）。
2. **「推荐应用」缺失**。车联助手在自己的界面里列出推荐应用，点谁画谁。
   海鸥只给一个写死的按钮。

修复：
- `VirtualPipController` 增加 `RECOMMEND{minimap, amapauto, netease}` +
  `pickTarget()`（用户点选 > 手机版高德 > 车机版 > 网易云，按装没装探测）
  + `setTarget()`。
- `RootPanelActivity` 增加「推荐应用（点谁画谁）」区：三个应用条目，未装的
  标注；点选后 stopService→startForegroundService 重建悬浮窗（换目标必须
  重启服务，否则 VD 还挂在旧包上）。
- 悬浮窗状态行带目标包名：`VD#N com.autonavi.minimap · 部署中…`。
- `xposed_scope` 补车联 3.0.0 同款条目（miui.carlink / baidu.carlife.xiaomi /
  samsung.android.carlink / luna.music），LSPosed 推荐作用域与其对齐。

## 批次 W3 —— 像素级复刻补完：画中画从「悬浮窗服务」改为「桌面内嵌视图」

用户怒评「像素级复刻你咋就听不懂」点醒最后一块拼图：**车联助手的画中画是
自家 Activity 里的一个视图（b1/c PipUI / PIP1 布局），不是系统悬浮窗**。
W2 的悬浮窗服务在三个关键面上全是车联的反面：

| | 车联助手 | W2 悬浮窗服务（已删） |
|---|---|---|
| 承载 | Activity 内 SurfaceView（PIP1：横屏 60% 宽全高/竖屏全屏） | TYPE_APPLICATION_OVERLAY 独立窗口 |
| 悬浮窗授权 | **不需要** | 需要 SYSTEM_ALERT_WINDOW，没授权 addView 直接抛异常 → 用户设备上一次都没出现过 |
| 部署上下文 | 前台 Activity（无 BAL 限制） | 后台 Service（Android 12+ 起 Activity 可能被静默拦） |
| 自愈 | Activity.onResume 天然 | 服务永远在前台， onResume 自愈挂桌面侧，链路绕 |

**改动**：
- 新增 `VdPipView`：PIP1 尺寸逻辑 + 顶栏（返回/60%/拉伸/状态/关）+ SurfaceView
  + 拉伸手柄 + input -d 触摸转发，全部照抄车联 b1/c；boot 管线复用
  VirtualPipController（W 批次锚点+move-task 链不变）。
- `HomeActivity.onResume → syncVdPip()`：开关开着就挂到 android.R.id.content
  最上层（skin 重建后 getParent()==null 自动重挂）；关闭即摘。
- `RootPanel` 推荐应用点选 → setTarget + setEnabled(true) + finish()，
  回桌面即出现（车联同款流程）。
- 删除 `PipOverlayService`（java + manifest 条目）—— 悬浮窗方案退役。

**编译**：javac 全量 0 error。

---

## NB20 · 极简屏改名 + 小白点归一 + 设置页摆设审计（2026-10-24）

### 1. 「菜园」→「极简屏」（用户需求①：软件里还有一个菜园）

上一批只清了「野菜」，漏了「菜园」——同为参考实现语境词。全 src 28 处
UI 文案/注释统一替换：菜园 → 极简屏（JSON key `garden*` 与类名不动，
动了会丢用户配置）。配套清理叶子语境：极简屏内圆球「叶」字 → 「●」，
设置文案里「叶子」→「小白点」。

### 2. 小白点归一（用户需求②：只要一个功能——点哪都回桌面）

- BallService 删左滑返回（input keyevent 4）与上滑最近任务（187），
  唯一手势 = 单击 CATEGORY_HOME 回桌面主页；拖动仅挪位置（贴边记忆）。
- GardenActivity 内小白点原先「点一下出全部应用」→ 同步归一为
  点一下 finish 回桌面。
- 设置页 note 文案同步为真实行为。

### 3. 设置页摆设审计（用户需求③：有些功能只有显示没接入）

两级审计：

- **字段级**：LauncherModel 全部 public 标量字段逐一数消费点。9 个孤儿
  （customLayoutName / negDestsJson / hideSystemBars / winDefaultScale /
  winLockMap / appNameOf / scaleOf / exportScheme / importScheme）——
  全部**没有设置 UI**，用户看不到，不构成「摆设开关」，属内部遗留暂留。
- **UI 级**：SettingsSectionActivity 98 个行控件绑定的 model 字段全部有
  真实消费点；抽查天气（真联网 open-meteo）/动态壁纸/海鸥岛/壁纸包目录
  均真接线。
- **实锤一处摆设**：`gardenEnabled`（原「长按小白点进极简屏」开关）——
  字段只有存取，无任何功能消费（BallService 根本没有长按手势）。
  已从设置页删除该开关，摘要页（SettingsHub）同步改为只报摆法。
  model 字段保留（旧档序列化兼容）。

### 4. 复盘结论（用户需求④）

本批之前的反复失败（画中画四轮、距离字段三轮、转向表一轮）共同根因：

1. **从参考实现抄结构时，没有对「数据语义」做官方源头验证** ——
   icon 枚举拍脑袋分组（NB12）、距离 key 抄错段位（NB14）、
   开关用内存态（KB 早期）。NB17/NB19 之后立规矩：
   **每个协议字段/枚举值，先找到官方定义或反编译铁证，再接线**。
2. **摆设开关的成因 = 文案先行、功能没落地**（gardenEnabled 就是
   典型）。规矩：设置页每加一个开关，同批次必须有消费点，或不开 UI。
3. 验证闭环靠用户截图 + 反编译源码行号交叉，不再靠推理。

---

## NB21 · 三轮全量代码复盘（2026-10-24）

用户要求「深度复盘所有代码三次」。三轮视角：① 正确性/崩溃面（主线程精读
画中画管线全文件）② 线程安全/生命周期（子代理全量扫描）③ 资源/性能/
一致性（子代理全量扫描）。

### 修复清单（7 项）

1. **suExec 无超时**（VirtualPipController，P1）：su 授权弹窗无人点时
   waitFor 永远阻塞 → boot/redeploy 线程卡死 → 画中画永远「部署中…」
   （用户体感"没生效"的一个隐藏根因）。加 8s 超时 + destroyForcibly。
2. **画中画点选目标不持久化**（P1）：sTargetPkg 纯内存态，进程被杀后
   用户在推荐应用里点选的目标丢失，冷启回落自动探测（目标悄悄漂移成
   手机版高德）。持久化到 prefs pipTarget + 冷启懒加载，与 pipEnabled
   开关同款机制。
3. **部署链静态字段竞态**（P2）：anchorAndMove/directStart 直读
   sDisplayId，redeploy 线程与 boot 线程并发时可读到被 release() 清零
   的值。改为 deploy 开头 final 快照逐层传参。
4. **VdPipView.vdId 跨线程可见性**（P2）：boot 线程写、主线程触摸转发
   读，无 volatile。补 volatile。
5. **RootMain dumpsys 无超时**（P2）：守护进程 selfUid 路径 readLine
   遇异常流无限阻塞。补 5s waitFor 兜底。
6. **RootLog chmod waitFor 无超时**（P3）：补 3s 超时。
7. **RootPanel setTarget 签名更新**：两处调用点随 ② 更新。

### 排除的疑点（审计过、判定无问题）

- RootPanel「点谁画谁」：RootPanelActivity:281 确认 setTarget(pkg) 在位。
- NegScreenView 2 秒 tick：refreshSwitchState 走 Settings.Global 直读
  （ContentResolver），零 su 调用，非热路径风险。
- 设置页 98 个行控件字段：NB20 已全量审计，均有真实消费点。
- RootPanel/HomeActivity getIntent() NPE：子代理误报（Activity 规范
  保证非 null，且 82 行有显式判空）。
- VdPipView probe postDelayed：各只跑一次，无堆积。

### 自愈链完整性结论（三轮复盘后的画中画自愈全景）

- 进程活着 + 屏活着：onResume → redeploy 重搬（幂等）✓
- 进程活着 + 任务被拉回主屏：同上自愈 ✓
- 进程被杀重开：syncVdPip 按持久化开关重挂视图 → surfaceCreated 重建
  屏 → pickTarget 按持久化点选部署 ✓（本批 ② 补齐最后一环：目标不漂移）
- su 卡死：本批 ① 兜底，8s 后走四条部署链的下一层 ✓

---

## NB22 · 杀后台画中画拉不回来的根因与修复（2026-10-24）

用户问：为什么杀后台后画中画无法自愈？软件怎么判断的？

### 原理（自愈判定链全景）

- 触发点 = 回到海鸥桌面（onResume）：syncVdPip 读持久化开关挂视图 →
  surfaceCreated 重建屏 → deploy 四条链。
- 判断盲区：部署链只盲目重跑，从不探测「目标任务还活着吗」。

### 根因（拉不回来的真相）

move-task 搬的是「已存在的活任务」。目标应用（高德）被后台清理一起
杀掉后，am stack list 里根本没有它的 taskId → 车联原版脚本 exit 41 →
部署链跌进直启（setLaunchDisplayId），Android 9+ 第三方直启私有屏常被
静默重定向回主屏 → 画中画黑屏。海鸥进程被杀那侧 NB21 已闭环（开关+
目标双持久化），本次补齐目标应用那一侧。

### 修复（3 处）

1. deploy 开头 ensureTargetAlive(pkg)：pidof 探测；死 → monkey 主屏
   拉活 → 等 1.8s 任务注册 → 再走锚点+move-task。
2. anchorAndMove exit 41 分支：补拉活 + 补丁版脚本重搬第二次
   （防探测与被杀的 race）。
3. VdPipView 探针升级：7s 探针实测「屏黑」→ 状态行标注「自动重搬」
   + 后台自动 redeploy 一次（任务被拉回主屏的自愈兜底）。

---

## NB23 · 小圆点手动自愈方案（2026-10-24）

用户提议：① 点击小圆点绑定海鸥主页（不是默认桌面）② 长按弹二级菜单
（自愈所有 / 画中画1 / 画中画2）。

### 关键发现

小圆点 goHome() 原来发 CATEGORY_HOME —— 回到的是**系统默认桌面**！
海鸥 onResume 永远不触发，被动自愈链根本没人跑。用户「点了球画中画
还是不回来」的现象与此完全吻合。

### 实现

1. goHome() 改直启 HomeActivity（NEW_TASK|CLEAR_TOP|RESET），失败才
   回落 CATEGORY_HOME。
2. 长按 500ms（拖动取消）弹菜单 overlay（贴球右侧，8s 自动收起）：
   - 自愈所有画中画 → healAll（pickTarget 全链）
   - 自愈画中画1/2 → 动态列已装推荐应用前两个（高德手机版/车机版/网易云）
3. VirtualPipController 新增 healTarget/healAll：ensureTargetAlive 探测
   拉活 → 屏活着锚点+move-task 重搬；屏未建 → Toast 提示并自动 goHome
   触发重建管线。
4. 自愈全程后台线程（探测/su/等待秒级），结果真实上报 Toast。

---

## 批次 X — 画中画挂载提速 + 黑屏自愈闭环 + 导航卡移除槽2占位（2026-10-25）

用户原话：画中画挂载/切换太卡；画中画软件被杀后台后无法自愈、直接黑屏；导航卡片移除后画中画2 应默认向上拉伸占住导航卡位置。

### 黑屏根因（复盘坐实的三个盲区）

自愈链（selfHeal/repin/healHome/healSlot）全部以 ready && displayId>0 为门槛，但从不验证这块屏还活着：

1. 守护进程 60s 空闲自退出后 su 重启换代，HELD 清空，root 屏全死，槽状态位不回滚 → 自愈空转，永久黑帧。
2. 本地屏被 ROM 回收 / 投影被撤销：同样屏死状态活。
3. 任务记录还在屏上但进程已被后台清理杀掉（am stack list 永远报「已在虚拟屏」）→ 只搬不拉的红线在这里等于永不复活。

### 改动

- MirrorSlot.invalidateIfDead()：DisplayManager.getDisplay 探活（root 屏带 PUBLIC、本地屏创建者可见、投影屏 PUBLIC，三形态都查得到），确认屏死 teardownVdIfStill(expected) 回滚（锁内复核 displayId 防误拆新屏）。接入 selfHeal / healSlotNow / repinRun / healHome 四链。
- PrivClient.onRespawn（换代）回调起 pip-respawn 线程对 rootBased 槽做探活回滚（异步线程避免 PrivClient 类锁 × LIFE_LOCK 的 ABBA）。
- RootOps 新前缀 dead:（任务在屏 + ps -A 双信源探明进程死）；MirrorHost.reviveIfDead：force-stop 清死任务 + 原屏冷启动，独立 15s 节流（与 ABSENT 重拉分开，音乐类按返回退出走 ABSENT 路，服务不被误杀）。relaunchIfAbsent 60s → 15s。
- 挂载提速：relaxCompat 2~3 次 su 合并为 1 次（compat ×2 + 首写 force-stop 并入）；canResize 的 PackageManager binder 挪进部署线程（换应用首点不再主线程卡 binder）；布局权重落盘改 pip-save 单线程后台（拖拽松手不再主线程全量 JSON 序列化）；LauncherModel.load() 与 save() 共持 IO_LOCK（后台 save 与主线程 load 的 CME 收口）。
- 无 root 早退：ensureOnDisplay 入口 Caps.hasRoot() 短路 —— 此前无 root 设备巡检每 2.5s × 2 槽 fork 注定失败的 su，常态 su 风暴。
- 快照泵挪后台线程（2MB 帧拷贝不再压主线程，双缓冲访问串行化）。
- skinSignature 时间项降频：日期桶（天级）恒参与保时钟/日期卡跨零点翻新；小时桶只在 DayNight.AUTO 参与 —— 固定日夜模式不再每小时整点整树重建。
- 导航卡移除 → 槽2 上移：PipBoard.applyNavPresence()（navOn=false 时 navHost/vSplitter GONE、colB 吃满右列；恢复时按 pipWeightNav 原值还原），接线四处：构造器（reattach=false 版，不惊动自检）、applySingleVisuals 分屏还原分支（堵「移除→进单应用→退分屏」空洞复现）、HomeActivity 移除回调、onResume（设置页开关路径）。复用 applySingleVisuals 槽2铺满分支的既有先例，零新增持久化字段。
- 槽位绑定缓存 PKG_CACHE：pkgOf 高频链路（触摸/hint/事件）去 SharedPreferences 读；全部写路径收口 savePkg；ConfigPort 导入 / CrashGuard 恢复直写盘后 refreshPkgCache()。
- 投影缺 token 的槽不再被巡检自动重部署（redeployIfPossible 加 needsProjection 门槛）—— 此前授权弹窗会被 2.5s 巡检周期性重弹。
- frozen 槽死屏重建后快照态恢复：applySnapshotMode 短路条件复核快照读面存活性。
- 铺满巡检加 isDestroyed 短路（部署是秒级 su 链，用户中途退出不再拿死 Activity 跑命令）。

### 复盘（三轮独立审查）

- 第一轮（编译/线程/泄漏）：全量锁序审计无环（PrivClient 类锁 → MirrorSlot.class 与 LIFE_LOCK → PrivClient.class 不构成反向）；修复 respawn 拆新屏竞态、invalidateIfDead check-then-act、PKG_CACHE×CrashGuard、snapOn 可见性、pip-fill 销毁后触达。
- 第二轮（逻辑闭环）：回滚→重建闭环成立无死循环（回滚后 displayId=-1 探活恒 false；重建走 deployLocked 全量链，搬任务路保运行状态）；applyNavPresence 与 applySingleVisuals 全状态组合代入无冲突；DEAD 判定 pidof 单信源改 ps -A 双信源（多进程音乐应用 :play 子进程存活不被误杀）。
- 第三轮（回归）：ConfigPort 导入绕缓存（必修，已修）；投影授权重弹（必修，已修）；relaxCompat 合并后首写共 3s 超时的低风险注记（真机量时长，遗留）。

### 验证

- typecheck（aapt2 + R.java + javac --release 11，与 CI build.sh 第 3 步同参）：104 源文件 0 错误。
- selfcheck 14/14 PASS（shim 垫片置前 classpath 跑通 ConfigCheck/QuickbarCheck 等 JVM 断言）。
- 未出本地 APK（按约定 APK 一律 CI 产）。

### 遗留

- 合并 su 的首写命令整体 3s 超时上限：慢端机上可能被 destroyForcibly 截断（letterbox 修复概率略升），待真机量一次时长。
- VdPipView 的每手势 fork su `input -d` 通道（200~600ms 迟滞）是旧链路，归一到 TouchForward 属独立批次。
- PrivClient 全类锁在部署长往返期间让触摸 motion 排队（审计 H1 已注明），需细粒度锁改造。

---

## 批次 Y7 — 守护进程连接握手鉴权（2026-10-25）

**目标**：`seagull.privd` 抽象 socket 加握手鉴权，作为 uid 白名单之外的纵深防御。

**先纠偏一个前提**：实施时核实，批次 T 已经给守护进程加了 peer uid 白名单（只放行 root / system / 本应用 uid，getPeerCredentials 取不到即拒绝）——"任何 app 都能连上来注入触摸"在现行代码里并不成立。本批次的握手是**第二道门**：防白名单语义将来被改坏、防 ROM 上 getPeerCredentials 异常路径，并给连接日志留审计痕迹。

### 改动

- PrivCodec 新增 `OP_AUTH`：连接上的第一条请求必须是 `AUTH <32位十六进制密钥>`。
- 密钥唯一事实源 = 应用私有目录 `files/privd.key`（客户端 SecureRandom 生成、prefs 存副本、写文件；root 守护进程按连接读取，30s 缓存）——重装/清数据后密钥随数据重生，守护进程永不自持一份，杜绝双写不一致。
- RootMain.serve：`authRequired()`（`persist.seagull.privd_auth` != 0，缺省开）且密钥可读时，首请求非 AUTH → `auth required` 拒接；AUTH 密钥不匹配 → `auth failed` 断开（常量时间比较防时序侧信道）。密钥**读不到** → fail-open 放行 + RootLog 留痕（不在 SELinux 读不了 app 文件的 ROM 上把整条特权通道打断——那时的暴露面与旧版完全相同）。
- PrivClient：控制连接（waitConnect）与订阅连接（runWatch）都在发首条业务请求前握手；对面回 `unknown op`（升级窗口的旧守护进程）→ 标记 legacy 免握手放行，保证新旧混跑不死锁。
- seq 计数器换 AtomicLong（runWatch 线程不再持类锁调用 nextSeq）。

### 复盘（本项）

- 做对：密钥生命周期挂在"文件"而非"守护进程内存"上，重装/换代零手工对账；升级窗口双向兼容（新客户端↔旧守护 unknown-op 放行；旧客户端↔新守护拒接但走既有 shell 降级链，不堵死）。
- 做错（编译期抓到 3 处，均已修）：PrivClient 漏 import SharedPreferences；RootLog.w 签名是三参（两次误传两参）。
- 风险评估：fail-open 分支只在"密钥文件读不到"时触发，等于精确回退到旧行为；authRequired() 反射失败按"开"处理，客户端恒带 AUTH，不产生兼容性歧义。
- 验证：typecheck 104 文件 0 错误；selfcheck 14/14 PASS（PrivCodecCheck 覆盖编解码回归）。

---

## 批次 Y4 — 守护进程常驻可选（2026-10-25）

**目标**：给守护进程加"常驻"开关，把"闲置 60s 自退出 → 换代 → 客户端全链重建（重走建屏+搬任务）"这条黑屏路径从根上砍掉。

### 改动

- RootMain.startWatchdog：启动时读 `persist.seagull.privd_resident`（SystemProperties 反射，与 rootbridge 同一套空气开关纪律）。`1` = watchdog 循环里直接 continue，**永不空闲自退出**（屏、任务栈、watch 订阅全部原地保留）；缺省 `0` = 维持原语义（60s 无客户端自退出），行为零变化。
- 启动日志落一行 `watchdog 启动 resident=x idleExit=60000ms`（RootLog 同步进 /data/local/tmp/seagull-root.log，排障可见）。

### 复盘（本项）

- 做对：改动收敛在 watchdog 一个循环里，`clients`/`lastActive` 记账逻辑原样保留（订阅连接活跃度统计不受影响）；开关缺省关，老用户零感知。
- 已知边界（有意为之，写清楚）：开关在守护进程**启动时判一次**，setprop 之后要等守护进程重启（下一次 ensure 的拉起窗口）才生效。要立即生效可以 `su -c "setprop persist.seagull.privd_resident 1; pkill -f seagull-privd"`，客户端下一次 ensure 会带新值拉起。
- 权衡：常驻 = 一个 root app_process 常驻内存（持有 HELD 屏与 binder 连接），换来的是屏不换代。车机长期供电场景收益远大于内存代价；手表/省电场景用缺省值即可。
- 验证：typecheck 104 文件 0 错误。自检不覆盖守护进程（纯 JVM 域），真机验收看 `dumpsys display | grep seagull` 在闲置 60s 后是否仍持有虚拟屏。

---

## 批次 Y1 — 屏死亡事件化自愈（EVT VDLOST）（2026-10-25）

**目标**：把"屏死了要等 2.5~8s 巡检才发现"升级成毫秒级事件驱动，黑屏窗口缩到一次部署时长。

### 改动

- RootMain：启动时注册 `DisplayManager.DisplayListener`（专用 HandlerThread `seagull-vdlisten`，不占别的线程）。`onDisplayRemoved` 只在**HELD 表持有**该屏时广播 `EVT VDLOST <id>` —— 系统其他 display 的增删一律不推，不制造噪音。注册失败（sysCtx 不可达等）仅降级为"无事件、巡检兜底"，不影响守护进程其他能力。
- PrivCodec：新增事件类型 `EVT_VDLOST`。
- PipBoard.onEvtLine：新增 VDLOST 分支 → `onVdLost(displayId)`：哪个槽握着这块屏就把哪个槽丢后台线程做 `invalidateIfDead()`（内部有 DisplayManager 二次探活 + expected-displayId 守卫，不误拆在途新屏），确认回滚后立刻 `redeployIfPossible()` —— 重建发令全程毫秒级。

### 复盘（本项）

- 做对：事件只作"加速器"，不是唯一路径 —— 订阅离线时 2.5/8s 巡检兜底原样保留（双保险）；有意拆屏（doRelease）先摘 HELD 再 release，事件不会误报给客户端；三条线程链（守护 HandlerThread → EVT writer → 客户端 watch 线程 → ui.post → bg 回滚）全程无主线程阻塞、无新锁。
- 做错（编译期抓到 1 处，已修）：RootLog.w 又一次按两参调用（三参签名带 Throwable）—— 这是连续第三次踩同一个签名坑，后续 RootLog 调用统一先核对签名。
- 与批次 X 的关系：X 的 invalidateIfDead 是"对账能力"，本批次给它接上"毫秒级触发源"；gen 换代回滚（onRespawn）仍是独立路径，两者互补不重叠。
- 验证：typecheck 104 文件 0 错误；selfcheck 14/14 PASS。真机验收：手动 `am display remove`（或 ROM 回收）后 logcat 应在毫秒级出现 `EVT VDLOST` → `回滚重建`，画布自动恢复。

---

## 批次 Y3 — 触摸与部署解耦（motion 专用连接）（2026-10-25）

**目标**：根治"挂载/部署期间点屏幕发木"——部署链的每个守护进程长往返（create/launch/surface）不再让正在划动的手指排队。

### 根因

PrivClient 全类锁 + 全部操作共用一条 socket：motion（每事件一次往返）与控制操作（部署期密集长往返）在同一把锁后串行。审计 H1 注明过，用户感知就是挂载时触摸迟滞。

### 改动

- motion 拆到**专用连接**（独立 LocalSocket）+ **专用锁 MOTION_LOCK**：部署的重负载再大也碰不到触摸链路。
- 锁序纪律（防 ABBA 的关键设计）：只允许 `MOTION_LOCK → PrivClient 类锁`（motionReady 里的 ensure 拉起守护进程），**绝不反向** —— closeQuietly（持类锁）与 handleGen（换代）里的 closeMotion 都是无锁幂等操作（mSock/mIn/mOut volatile），最坏情况是并发关连接导致一次 IO 异常，由 roundTripMotion 的兜底重连吸收。
- 主线程纪律保留：motionReady 在主线程上只接受"已连上"，ensure/fork su 只许后台线程（原 ensureForTouch 的 ANR 防线原样迁入，方法本体删除）。
- 换代联动：handleGen 检测到 gen 变化时强制 closeMotion，下一次 motion 自动重连新守护进程；重连握手走 Y7 的 AUTH。
- motion 不再 `synchronized`（类锁）：控制操作与触摸完全并行。

### 复盘（本项）

- 做对：连接生命周期四个来源（建立、正常往返、IO 失败、换代强制）全部收敛到 closeMotion 一个出口，无泄漏路径；TouchForward 的通道降级语义不变（motion 失败 → 本手势退回命令通道），失败模式与旧版完全一致。
- 风险评估：守护进程恰好死了的手势，touch 线程会在 MOTION_LOCK 内走 ensure（fork su 最多 ~3.5s）——与旧 ensureForTouch 的最坏阻塞相同，且只阻塞 seagull-touch 线程不阻塞主线程；正常场景（守护活着）motion 连接常驻，零额外开销。
- 验证：typecheck 104 文件 0 错误；selfcheck 14/14 PASS。真机验收：挂载应用期间连续划动另一块画布，触摸应无排队感；`logcat | grep motion 专用连接` 建立一次后不再反复重连。

---

## 批次 Y2 — VdPip 触摸归一 TouchForward（2026-10-25）

**目标**：桌面内嵌画中画（VdPipView）退役"自攒手势 + 每手势一条 `input -d` su 命令"旧通道（200~600ms 迟滞、单指、跟手差），并入 PipBoard 主线同一套触摸管线。

### 改动

- onStageTouch 的手势解释器（DOWN/MOVE 攒状态、UP 算 tap/swipe + 时长）整体删除，改为逐事件喂 `TouchForward.feed()`：`setDisplay(vdId, sx, sy)` + `setVdBounds(w,h)` 与 MirrorSlot 用法同款（画布内比例 = VD 内比例，resize 在途也点哪儿是哪儿）。
- 通道选择自动获得 TouchForward 的全部能力：守护进程在位 → 原始事件中继（真跟手、真多指、零 fork su，走 Y3 的 motion 专用连接）；不在位 → 自动退「抬起后一条完整 swipe」命令通道（批次 CD 语义）。
- 阈值来源与 MirrorSlot 同款：`LauncherModel(ctx,false).touchThreshold/longPressMs`（用户调校值统一生效）。
- 生命周期：onDetachedFromWindow 里 `tf.shutdown()` 回收 HandlerThread（换肤重建/关闭都不留线程泄漏）；懒初始化沿用 MirrorSlot 的 DCL 纪律。
- 顶栏「返回」键保留一次性 keyevent 命令（无手势语义），inputFails 计数器原样。

### 复盘（本项）

- 做对：没有新造轮子 —— VdPip 的触摸问题在主线（批次 CD/AE/H1）里早就解决过，这里只做"接线"；删除自攒手势代码后 VdPipView 净少 ~40 行，两条画中画链路的触摸手感从此同源。
- 做对（细节）：每事件重算 sx/sy 而不是 DOWN 时缓存 —— VdPip 的窗口支持拖拽拉伸（vlp.width 实时变），旧实现 UP 时才换算会有窗口拖动中的坐标错位，新实现天然规避。
- 已知边界：TouchForward 的命令通道坐标按 setVdBounds 钳制，VdPip 的 VD 尺寸来自 VirtualPipController.width()/height()（部署后即固定），与 MirrorSlot 的动态 resize 场景等价。
- 验证：typecheck 104 文件 0 错误。真机验收：开桌面内嵌画中画，滑动列表应真跟手（中继通道），logcat 无 `input -d` su 命令刷屏。

---

## 批次 Y5 — 分屏预览零拷贝（TextureView 直渲）（2026-10-25）

**目标**：frozen 槽（网易云类不可缩放应用）的分屏预览从"ImageReader 拉帧 → 主线程 600ms 一拍 CPU 拷 2MB → ImageView"（约 1.6fps 的 PPT + 周期性 GC 压力）升级为 VD 输出直挂 TextureView —— GPU 合成零拷贝、实时帧率、零轮询。

### 改动

- MirrorSlot：`snapReader`（ImageReader）与 `acquireSnapshot`/双缓冲位图/`snapEnsure` 整体退役。新模型：`snapOut`（volatile Surface，由 PipBoard 的 TextureView 提供）+ `setSnapshotOutput(Surface)`（TextureView available/destroyed 的收发口，销毁时若正处快照态立即摘 VD 输出防黑帧）+ `setSnapshotMode(boolean)` 改为**带返回值**（快照面未就绪返回 false，调用方等监听器接续）。root 屏与本地屏两条挂面路径（PrivClient.surface / vd.setSurface）语义不变。
- PipBoard：`snapA/snapB` 从 ImageView 换 **TextureView**，`SurfaceTextureListener` 驱动输出面生命周期：available → `attachSnapOutput`（新 Surface 包装 SurfaceTexture，旧的先 release）+ 若已处快照态立即挂 VD 输出；destroyed → `detachSnapOutput` + 通知槽摘输出。新增 `fitSnapTransform`（等比 FIT_CENTER 变换矩阵，替代 ImageView 的 scaleType）。`applySnapshotMode` 重写：不再启动/停止泵，快照面未就绪时返回等待、监听器自动接续；批次 X 的"输出面存活性复核"短路条件原样保留。`SNAP_INTERVAL_MS`/`pumpSnapshots`/`snapPumping` 删除。
- 线程纪律：TextureView 回调在主线程，`setSnapshotOutput` 内 root 屏摘输出走 rootExecAsync（后台队列），主线程零阻塞。

### 复盘（本项）

- 做对：Surface 的生命周期单一归属（PipBoard 建/毁，MirrorSlot 只消费），杜绝"ImageReader 归槽、ImageView 归板"两头管的老结构；`setSnapshotMode` 带返回值把"面未就绪"从静默失败变成显式状态，监听器接续路径闭环（TextureView 后 available → 挂 VD 输出 → fit 变换）。
- 做对（内存）：旧实现的 ~3.3MB/s 分配压力（每拍 2MB 位图）归零，600ms 定时器消失 —— 这本身就是 Y6（定时器收敛）的一部分。
- 已知边界：TextureView 走 GPU 合成，极老车机（无硬件叠加层支持 SurfaceTexture）上会软件合成 —— 性能仍优于 CPU 拷贝泵，且 minSdk 29 设备基本都有硬件支持；frozen 槽的触摸语义不变（分屏预览不透传触摸，点画布=进入单应用）。
- 验证：typecheck 104 文件 0 错误；selfcheck 14/14 PASS。真机验收：网易云分屏预览应流畅实时（不再 600ms 一跳），单应用↔分屏往返歌词页/播放状态原地保留（零重建不变量保持）。

---

## 批次 Y6 — 定时器收敛（全局 1s 心跳总线）（2026-10-25）

**目标**：把散落的 1s 级主线程 postDelayed（Lyrics 歌词跳拍、DockBar 媒体横幅、PipBoard 环境光节流）收敛成一条心跳，减少常驻唤醒源与同帧多次消息泵。快照泵 600ms 定时器已随批次 Y5 一并消失。

### 改动

- 新增 `Heartbeat`：进程级主线程 1s 心跳。CopyOnWriteArrayList 监听 + 单一 postDelayed 自续环；消费方异常单独捕获（一个坏消费者不拖死总线）；总线常驻（空拍开销可忽略，模块随到随用不用管起停顺序）。
- Lyrics：自跳 TICK 退役 → `Heartbeat.Tick`（`running` 门槛语义不变：stop 即摘）。
- DockBar：媒体横幅 mediaTick 自续环退役 → 心跳消费方，横幅不可见时首行短路零工作；bindMedia 的 add/remove 与 onDetachedFromWindow 的清理对齐（View 摘树即摘监听，无泄漏）。
- PipBoard：环境光改为"脏位泵"——onSensorChanged（传感器线程）只记最新采样与脏位，低通/三档/alpha 刷新挪到心跳拍（主线程每秒至多一次计算，传感器回调零 View 操作）；`LUX_INTERVAL_MS` 节流常量删除（节流由心跳节拍天然提供）。
- NegScreenView 的 2s 开关轮询保持独立（仅负一屏可见时运行，不属常驻源，收敛收益小于改动风险——记录为有意不动）。

### 复盘（本项）

- 做对：净减 3 个常驻 1s 定时器（Lyrics/DockBar/环境光）+ 1 个 600ms 泵（Y5），全部汇成 1 条；消费方接口用 `Tick.onTick(uptimeMs)` 而非 Runnable，将来分频需求（30s 时钟等）可在消费方内部数帧，总线不加复杂度。
- 做对（纪律）：心跳回调轻量约束写进类注释；所有消费方首行都有可见性/运行位短路，空闲拍成本是几次布尔判断。
- 已知边界：心跳总线本身常驻（即使无人消费）——1s 一次空 Handler 消息的开销在车机上不可测，换来模块间零协调成本；Heartbeat 没做优先级/延迟注册排序（CopyOnWrite 遍历序即注册序），当前消费方无顺序依赖。
- 验证：typecheck 104 文件 0 错误；selfcheck 14/14 PASS（Lyrics 相关 LrcCheck/CarLinkCheck 全过，管线行为未变）。

---

## 批次 Y — 对齐清单与总体复盘（2026-10-25）

### 对齐清单（七项 全部完成）

| # | 项 | 状态 | 关键落点 |
|---|---|---|---|
| Y7 | 守护进程连接握手鉴权 | ✅ | OP_AUTH + files/privd.key（常量时间比较、fail-open 降级、新旧混跑兼容）；uid 白名单仍是第一道门（本批次起，纵深防御） |
| Y4 | 守护进程常驻可选 | ✅ | persist.seagull.privd_resident=1 → watchdog 不自退出；缺省原语义 |
| Y1 | 屏死亡事件化自愈 | ✅ | 守护进程 DisplayListener → EVT VDLOST → 秒级回滚重建；巡检兜底保留 |
| Y3 | 触摸与部署解耦 | ✅ | motion 专用连接 + MOTION_LOCK（单向锁序）；ensureForTouch 退役 |
| Y2 | VdPip 触摸归一 | ✅ | VdPipView 喂 TouchForward（中继真跟手/命令兜底自动选择）；自攒手势与每手势 fork su 退役 |
| Y5 | 分屏预览零拷贝 | ✅ | ImageReader 600ms CPU 泵退役 → VD 输出直挂 TextureView（GPU 合成实时帧率） |
| Y6 | 定时器收敛 | ✅ | 新增 Heartbeat 全局 1s 总线；Lyrics/DockBar 横幅/环境光三定时器归一（+Y5 的 600ms 泵消失） |

### 总体复盘

**验证**：typecheck（aapt2+R.java+javac --release 11，104 源文件）0 错误；selfcheck 14/14 PASS；每子项完成后单独复盘一次（见各自批次段）。

**改动范围核查**：git status 对批次 X 基线精确显示 8 改 + 1 新增（Heartbeat.java）+ DEVLOG.md，无越界波及；已删符号（snapPumping/SNAP_INTERVAL_MS/ensureForTouch/LUX_INTERVAL_MS/acquireSnapshot）全仓库无残留引用。

**总体复盘发现并修复（P0，1 处）**：
- MirrorSlot.attachSurface 的 frozen 分支不重置 `snapMode` —— frozen 槽「分屏（快照态）→ 点画布进单应用」时：attachSurface 挂 live 输出 → TextureView 转 GONE 后 surface 异步销毁 → setSnapshotOutput(null) 按"仍在快照态"把刚挂上的 live 输出再摘掉 → **单应用黑屏（必现路径）**。修复：frozen 分支挂 live 面时统一 `snapMode = false`（"挂 live = 退出快照态"在所有路径收口）。修复后 typecheck/selfcheck 复跑全绿。

**逐项风险核对结论**（交叉审查要点，独立代理因并发限制不可用，由本人逐条核过）：
- 锁序：MOTION_LOCK → PrivClient 类锁单向唯一；closeQuietly（持类锁）调用的 closeMotion 无锁幂等（mSock/mIn/mOut volatile），无 ABBA 环。
- Y7 兼容：旧守护对 AUTH 回 `err:unknown op AUTH` → 客户端 payload 含 "unknown op" 放行（encodeErr 格式已核对）；runWatch AUTH 失败走 finally 清理，下次 startWatch 自愈重订。
- Y7 握手覆盖：控制连接（waitConnect）、订阅连接（runWatch）、motion 连接（connectMotion）三条全部先 AUTH。
- Y1 幂等：onVdLost/heal/repin 并发对同一槽 invalidateIfDead —— 探活 + expected-displayId 守卫双重幂等；与 onRespawn 换代回滚互补不冲突。
- Y5 状态机：单应用↔分屏往返 liveSurface/snapOut/snapMode 三态收敛（P0 修复后）；Surface 生命周期单一归属（PipBoard 建毁、MirrorSlot 消费）。
- Y6 等价性：Lyrics.step / DockBar 横幅的每秒工作与旧实现同为"主线程 1s"（只是合并了消息泵）；环境光低通/三档语义不变，计算挪到主线程心跳拍（旧实现在传感器回调=主线程，等价）。
- Heartbeat 常驻空拍：1s 一条 Handler 消息 + 遍历空表，开销不可测；消费方异常单独捕获不拖死总线。

**遗留（不阻塞）**：
- Y7 的密钥读取在守护进程侧 fail-open（密钥文件读不到时免握手）——精确回退旧行为；若要更严可改为 fail-close（排障后再评估）。
- Y4 开关在守护进程启动时判一次，setprop 后需等下一次拉起生效（已在 Y4 段写明立即生效的操作方法）。
- VdPip 的部署链（VirtualPipController）仍是旧脚本路，与 PipBoard 主线的部署现代化（批次 X）不同源 —— 归一属独立批次。

---

## 批次 C1–C3 — 驻车首页地基：独立一页 + 位姿存档 + 自绘车辆层（2026-10-26）

> 命名说明：本节 C1~C10 是「小米 SU7 驻车桌面」系列，与上面 1431 行的「批次 C — P0-6 快捷栏」无关，两轮都用了字母 C 纯属撞名。

**目标**：把驻车桌面做成桌面里真实的一页（画中画主页右滑进入），并且车辆本体先能看、能调、能存 —— 后面所有图层都盖在这个地基上。

### 改动

- **C1 存档**：`LauncherModel` 加一组驻车页字段（整页开关、开机落页、车型名/副标题、图片来源与预设 id、位姿 vehX/vehY/vehScale、投影三参数、羽化两参数、抠白/裁边开关与阈值、时钟字形与倍率、问候语、星期/农历行、右侧内容区模式与槽号、底栏默认收起与停留毫秒、逐槽「点一下进全屏」）。save/load 双向带默认值 + 钳制；脏值收敛与「用户图 → preset → 自绘」回退链全部抽进纯 Java 的 `CarHomeCfg`。
- **C2 页序**：驻车页插在海报页与画中画主页之间。因为这一页可关，`PAGE_MAIN` / `PAGE_APPS` 从 `static final` 改成实例字段按开关算；`carHomeEnabled` 并入 `skinSignature`（`navEnabled` 当年踩过同一个坑：不进签名就没有任何重建路径）。开机落页走 `pageForBoot()`，本页被关掉时不许把用户甩到不存在的页。
- **C3 车辆层**：`VehicleShape` 只放形状单位（1000×320）的坐标表与摆位规则，`VehicleView` 只做等比适配 + 车漆渐变 + 玻璃/腰线/灯/轮 + 车底投影。摆位在 `onDraw` 里算，不动 LayoutParams；`fit()` 以底边（地面线）为锚，放大只向上长。

### 复盘（本项）

- 做对：回退链、钳制、单调性全留在能被 JVM 钉住的那一侧（CarHomeCheck 47 项 + VehicleShapeCheck 238 项），渲染类里不留判断逻辑分支。
- 做对：`fit()` 以地面线为锚这条规则进了自检 —— 「换倍率车就像停在同一条路上」是设计意图，不是巧合。
- 做错（当场改）：初版按 `static final` 的页序写死三个入口（Dock 跳主页、负一屏右滑、开机落页），页可关之后全部失效；改成实例字段 + 统一 `pageCar/pageMain/pageApps` 取值。
- 边界：本页不吃任何触摸，手势与悬浮控件全部归宿主 `HomeActivity`；侧栏与信息层此时还是空容器（C6/C7 填）。
- 验证：124 文件 javac 0 错误；CarHomeCheck 47 / VehicleShapeCheck 238 全绿；1076 行新增。

---

## 批次 C4 — 车辆图三级回退落地（2026-10-26）

**目标**：让「随便换一台车」成为真功能 —— 用户上传、内置预设、自绘剪影三条路共用一套摆位与回退，而不是三处各判一遍。

### 改动

- 新增 `VehicleArt`：`content:` / 文件 / `asset:` 三种来源走同一条解码通道，按目标长边 `inSampleSize` 采样 + 单条缓存（键含 mtime，原地换图立刻生效）；导入只拦「一定会翻车」的三条（打不开、短边 <200 的缩略图、比例离谱到 8:1 之外），长边等比缩到 1600 落盘，主观好坏交给预览页自己看。
- `CarHomeCfg.resolve` 的第 4 参数从 `File` 换成 `Has` 探针（`inDir(dir)` / `any(...)` 两种实现）：APK 内 `assets/veh` 与用户可投图的 `filesDir/veh` 因此共用一条回退链，用户目录优先。
- `VehicleShape` 抽出 `place(源宽, 源高, …)`，`fit` 只是它在形状单位下的特例 —— 照片车和自绘车从此共用同一套摆位与上限规则。
- `VehicleView` 分两路：有位图画位图，没有画自绘；投影改成两层压扁的正圆径向渐变（先在纵向压扁的坐标系里画圆再还原），消掉直接铺在椭圆上那圈硬边。
- 设置页新增「驻车首页」分区（这一页 / 车辆名称 / 时钟与问候 / 右侧内容区 / 车辆图 / 位置与大小 / 车底投影 / 边缘融合）。

### 复盘（本项）

- 做对：把「图从哪来」和「图怎么摆」彻底拆开，`VehicleView` 只认「位图为 null 就自绘」这一条，不再关心来源。
- 做错（设计层，抽了探针才修掉）：`resolve` 原先直接吃 `File`，内置 assets 分支就得在设置页和渲染处各抄一遍存在性判定 —— 两条链迟早分叉。
- 已知边界：解码发生在 `onDraw` 的取数路径上（与 `Wallpaper.loadForScreen` 同口径，靠采样 + 单条缓存把成本压到同量级）。这条在总体复盘中被再审一次并维持原判。
- 验证：561 行新增，CarHomeCheck +32（回退链 8 类输入 × 探针组合）。

---

## 批次 C5 — 车辆图后处理：抠白 / 裁透明边 / 边缘羽化（2026-10-26）

**目标**：用户手里的车图多是白底截图，直接放上去就是「一张贴在壁纸上的矩形」。要能在纯 Java 里抠、裁、融边，并且可测。

### 改动

- 新增 `VehImage`：`alphaBox` 找不透明包围盒、`crop` 按盒裁、`keyWhite` 按 `min(r,g,b)` 与色差做线性坡道（不是硬切，避免白边残留）、`feather` 把四边 alpha 渐变到 0。全部只在 `int[]` 上工作，零 Android 依赖。
- `VehicleArt.load` 走 `postProcess`，`postKey`（三个开关 + 阈值）并入缓存键 —— 调滑杆不需要重新解码原图。
- 内存护栏：加工前若像素超过 4M 就返回原图跳过后处理（导入侧已缩到长边 1600，正常到不了）。

### 复盘（本项）

- 做对：顺序是硬约束并写进注释与自检 —— 抠白 → 裁边 → 羽化。反过来先裁边会把白底留在包围盒里，羽化作用在未抠的边上只会把白底抹成半透明。Java2D 侧渲染图里「只裁边（白底不抠）→ 360×180」就是这个反例。
- 做错（第一版）：`keyWhite` 用硬阈值切，边缘留一圈锯齿状白边；改成坡道后干净。
- 验证：333 行新增；新增 `VehImageCheck` 52 项（含盒计算、坡道两端、裁剪越界、羽化单调性）。

---

## 批次 C6 — 驻车页信息层（2026-10-26）

**目标**：时钟、日期/星期、农历、问候语、天气·位置、车型名与副标题 —— 全部配置驱动，一秒一次的成本必须接近零。

### 改动

- `CarInfoView` 两列：左上「此刻」= 时钟 / 日期+星期 / 农历 / 问候 / 天气·位置；左下「这台车」= 车型名 + 副标题。
- `CarClockView` 自绘而不是 TextView：`DIGITAL`（镂空）要在同一份字形上切 `Paint.Style.STROKE` 再叠一层 `0x3A` 淡填充补对比度，而 TextView 的 TextPaint 在 API 35 之前拿不到。三种字形只在 `configure()` 一处分岔；字号走 SP，自动吃全局字号。
- 周期只挂 `Heartbeat`：本页可见才订阅；绝大多数秒只做两次字符串比较，跨零点才整块翻新；天气取到新版走 `Weather.onUpdated → refresh`。
- 写文字的唯一出口 `set()`：先比较后赋值，空串一律 GONE（不是 INVISIBLE），不留空行顶开下面的内容。
- 默认 `vehY` 0.56 → 0.68。
- `CarHomeCfg` 新增纯 Java 文本层：`dateLine / greeting / timed / metaLine` + 一行化清洗与按码点截断。

### 复盘（本项）

- 做对：默认位姿是**量出来的**，不是猜的 —— 用沙箱里的 Java2D 侧渲染（`/tmp/veh/`，不入库）看信息层上列在 density 2.0 上吃掉三成屏高，车再高一点就两头叠字。改默认的同时钉进自检（脏 yRatio 回落 0.68、默认位姿车顶不贴屏顶）。
- 做对：分两列是因为默认位姿下车辆横在中间那条带；一整列往下堆一定压车顶。用户把车拖高拖低仍可能叠字，那是他自己调构图，本页**不做碰撞避让**（要做对得先量不透明盒，代价远大于收益）—— 这条写进类注释，免得以后有人补。
- 验证：543 行新增；CarHomeCheck 53 → 85 项，VehicleShapeCheck 238 → 241 项。

---

## 批次 C7 — 右侧内容区：借画中画输出面做导航预览 + 音乐控制卡（2026-10-26）

**目标**：导航画面复用画中画（用户决策 1），音乐也来自画中画那两槽（用户决策 4 的答案：可以），但不许为驻车页再开一块虚拟屏。

### 改动

- `MirrorSlot` 新增 `borrowOutput(Surface)` / `returnOutput(Surface)` / `outputSize()`：**只换 VD 的输出 Surface，绝不 resize、绝不重算 dpi**，走的是批次 Y5「快照直渲」那条既有路子（输出面尺寸与建屏尺寸无关，缩放交给合成器）。
- `PipBoard` 加 `borrowed` 一个 int（PagerView 同屏只露一页，最多一个借方）+ `canBorrow / borrowSlot / giveBackSlot / borrowedAlive / slotOutputSize`；六条既有链路全部加护栏：`surfaceChanged` / `surfaceDestroyed` / `deploySlot` / `redeployIfPossible` / `applySnapshotMode` / `onDestroy`。
- 新增 `CarSideView`（340dp 一列）：预览窗（SurfaceView + 可选压暗遮罩 + 自绘卡片）按 `outputSize()` 的比例摆高（clamp 120~240dp，差 <2dp 不重摆）；音乐控制卡（标题/歌词行 + ⏮ ▶/⏸ ⏭）。三态决策在 `CarHomeCfg.sidePlan`（LIVE / CARD / NONE）。
- `CarHomePage` 加内容层容器与 `side` 的可见性/刷新/销毁转发；`LauncherModel` 加 `carSideMode / carMapSlot / carMapWeak / carMusicSlot`；设置页加「右侧内容区」一节。

### 复盘（本项）

- 做对（最关键的一步）：想通「VD 的输出面可以是任意尺寸，合成器负责缩放」这个既有事实，借面才成立。**否决的两条路**：① 再起一块 VD 跑同一个应用 —— `RootOps.launchOnDisplay` 会把原槽的任务搬走，主页画布直接黑，而且 `MirrorHost` 的 heal/clear 硬按下标 1..2 记账，第三槽没人管；② 双进程 —— 车机内存不划算。（子代理曾提议 `MirrorHost.slot(ctx,"carSide")` 第三槽，核实后确认是错的。）
- 做对：借不到就退卡片，这一列永不空（没绑应用 / 屏还没建 / 槽 2「点一下进入」的闸门没开 / 用户选了 CARD，全落卡片；选 OFF 才整列 GONE）。
- 做错 1（逻辑死路，当场改）：初版用 `mapSv.setVisibility(GONE)` 藏预览 —— SurfaceView 一隐藏 surface 就销毁，之后再没有 `surfaceCreated`，等 `canBorrow` 变 true 也永远醒不来。改成卡片实心盖住预览面（surface 常驻）+ `tick()` 里发现能借就补挂。
- 做错 2（体验闪烁）：换槽时先算 plan 再还面，而 `canBorrow` 看见本板还欠着上一槽会直接判「借不到」→ 白闪一拍卡片。改成先还再判。
- 做错 3（纪律）：初版每秒发 `MediaListenerService.playing(pkg)`（binder 往返）。改成只读进程内快照，带 binder 的深查每 5 拍一次，页面不可见时一次都不发（审计 M1）。
- 纪律：预览窗**不吃触摸** —— 点它 = 回主页看大画布；AI-GUIDE 4.5 那套焦点 + ACTION_CANCEL 不在本页复制。`giveBackSlot` 先清记账再挂面：挂面失败也不能让本槽继续被判「借出中」，否则三条重挂链一起跳过它 → 主页永久黑。
- 验证：638 行新增；CarHomeCheck 85 → 92（sidePlan 组合 + 独立计数判据 cntNone=4/cntCard=3/cntLive=1）。

---

## 批次 C8 — 壁纸页底栏：默认收起、点一下露出、N 毫秒后自收（2026-10-26）

**目标**：用户决策 6 —— 壁纸页那条底栏默认藏起来，点屏幕露出，停留 N 毫秒后自己收回，两个参数都可配。

### 改动

- 底栏纵向位置收到唯一出口 `applyDockY()`：批次 BB 的整栏收起（真布局变化，会改 `pager.bottomMargin` 让画布拉满）与 C8 的壁纸页悬浮隐藏（只 `translationY`）两个来源在这里取「该藏的那一个」。
- 判定式抽成纯函数 `CarHomeCfg.dockHidden(collapsed, onWallpaper, hideByDefault, peeked)`。
- `posterTap()` 只认「按下没挪动 14dp 的抬手」：ACTION_POINTER_DOWN 直接取消跟踪；换页时 `dockPeek` 清零并 `removeCallbacks(dockHide)`。
- 整树重建（旋转 / 换肤 / 改页数）与 `onResume` 后各补一次 `applyDockY(0)`。
- `hideMs` 语义：0 = 一直不收（合法值），负数才是脏值。

### 复盘（本项）

- 做对：壁纸页这条**绝不碰 `pager.bottomMargin`** —— 那是 VD resize 的引信（AI-GUIDE 红线），用户只是想看张壁纸，不该顺手把画中画里的应用重排一遍。
- 做对：收一个出口。原来两处各写各的 `translationY`，迟早互相打脸（BB 收起 ↔ C8 隐藏的中间态不可名状）。
- 做对：唤出只认「按下没挪动的抬手」。横向翻页、双指下滑熄屏、捏合缩放都有自己的去处，底栏跟着闪一下是干扰。
- 做错 1：第一版直接在 setter 里写 `translationY`，两个来源打架；改成唯一出口。
- 做错 2（自检口径）：初版穷举断言是「把实现式子重抄一遍」的空话；改成独立判据 —— 16 组合里**恰好 9 个该藏** + 整栏收起时另三个参数怎么都不影响结果。顺带把自己算错的 10 纠正成 9。
- 验证：119 行新增；CarHomeCheck 92 → 102 项。

---

## 批次 C9 — 设置项补齐（2026-10-26）

**目标**：把 7 条决策里最后落地的两条（底栏那两个参数、逐槽「点一下要不要放大」）做成设置项。

### 改动

- 「Dock 栏」分区加一节「壁纸页上的这一条」：默认收起底栏（开关）+ 呼出后停留（3/5/8/15 秒 / 一直不收）+ 一条说明。
- 「窗口」分区加一节「点一下画布要不要放大」：槽 1、槽 2 各一个开关 + 一条说明。
- `PipBoard` 画布点按分流读 `pipEnterFull(w)`：关着 = 纯预览，点它没反应。
- 顺手把 C5 那条内存护栏写成用户看得懂的话（逐像素加工超过 400 万像素整段跳过）。

### 复盘（本项）

- 落位偏差（有意为之，记录在案）：底栏那两行进的是「Dock 栏」而不是新立一个「首页与底栏」分区 —— 它就是底栏的行为，跟「自动收起 / 固定 / 显示时间」摆在一起才找得到；为两个开关新立分区要多改四处注册、还要在设置主页加一个入口，代价大于收益。
- 做对（边界写清楚）：`pipEnterFull` 只管「分屏态点画布」这一个含糊动作。两处刻意不受管 —— 空画布点一下仍弹选择器（那是挂应用的入口，不是进应用），槽 2 那张「点一下进入」的占位卡仍进全屏（明确按钮，谈不上误触）。Dock 图标 / 全部应用页 / 场景一键这些入口本来也不走这条分支。这条写进设置页的说明，不靠用户猜。
- 验证：52 行新增；typecheck 130 文件 0 错误，17/17 自检绿。

---

## 批次 C10 — 配置档带上车图（2026-10-26）

**目标**：导出/导入不再出现「配置都在、车没了」。

### 改动

- 导出侧 `attachVehImage`：把 `files/veh_custom.png` 以 base64（NO_WRAP）挂到 keys 的保留键 `__veh_custom_png`；没图 / 超过 2MB / 读不动一律记日志跳过，配置照样能导。
- 导入侧 `detachBinary` 在 `restoreKeys` 这个唯一入口的第一步就把附件摘干净；prefs 写完后 `restoreVehImage` 才落盘：先 `inJustDecodeBounds` 验解得开，坏图不写；写入走 RootLog 那套 `tmp → delete → rename`；成功才 `VehicleArt.forget()`。
- 回落语义：档里没这个键 = 什么都不做，导入一份旧档不会清掉当前车图。
- 设置页：导入从 `onActivityResult` 的主线程挪到 `cfg-import` 后台线程（审计 M1），`runOnUiThread + dead()` 回主线程弹结果；导出/导入两行文案与 note 写明带图范围与 2MB 上限。
- `ConfigCheck` 15 → 23 项；`org.json` 垫片补 `remove()`（与 android.jar 同签名）。

### 复盘（本项）

- 做对：单一漏斗（`restoreKeys` 第一行 detach）而不是「调用方记得先摘」—— 二进制进 prefs 的代价是 2MB 字符串常驻 + 每次 save() 重抄一遍，这个错不能靠纪律来防。
- 做对：导出侧失败绝不掐掉整个导出（一张图读不动不该让用户拿不到配置）；上限同时判 `length()` 与读到的字节数，防读的过程中用户重新上传把文件撑大。
- 做错 1（编译期抓到）：`bin.put(...)` 在 android.jar 里抛 checked `JSONException`，而 `restoreKeys` 不声明 throws —— 一次 javac 失败会让 17 个自检全部报 ClassNotFound。改成内部 try/catch 并写明这个 catch 只为挡签名，不吞正常数据。
- 做错 2（自检写错）：把 `parseImport(export).toString()`（只剩 keys，没有 meta 壳）再喂给 `parseImport` → 「缺少 meta 段」被拒。自检该走完整线协议文本。
- 取舍：不做多附件（`files/veh/` 里的同名预设覆盖图不打包），在设置页 note 写明；2MB 这条线不放宽，因为 base64 膨胀 4/3 后仍要留在 5MB 读入上限内。
- 验证：179 行新增；typecheck 130 文件 0 错误，17/17 自检全绿。

---

## 批次 C — 对齐清单与总体复盘（2026-10-26）

### 对齐清单（十项 全部完成）

| # | 项 | 状态 | 关键落点 |
|---|---|---|---|
| C1 | 配置存档（车型名 / 图片 / 位姿 / 各层开关） | ✅ | LauncherModel 驻车区 +32 标量（含 vehPose 嵌套 11 项），脏值收敛与回退链抽进纯 Java 的 CarHomeCfg |
| C2 | 独立一页（画中画主页右滑进） | ✅ | 页序改实例字段 + carHomeEnabled 进 skinSignature + pageForBoot 兜底 |
| C3 | 车辆层自绘 | ✅ | VehicleShape 形状单位 + VehicleView（车漆跟主题、两层压扁投影、地面线为锚） |
| C4 | 车辆图三级回退 + 导入 | ✅ | VehicleArt 单通道解码/采样/缓存；resolve 走 Has 探针；位图与自绘共用 place |
| C5 | 图片后处理 | ✅ | VehImage 抠白 → 裁边 → 羽化（顺序硬约束，>4MP 跳过），VehImageCheck 52 项 |
| C6 | 信息层 | ✅ | CarInfoView 两列 + CarClockView 三字形自绘；只挂 Heartbeat；默认 vehY 降到 0.68 |
| C7 | 右侧内容区（地图预览走画中画、音乐同源） | ✅ | MirrorSlot.borrowOutput 不 resize + PipBoard borrowed 六条护栏 + CarSideView 三态 |
| C8 | 壁纸页底栏悬浮隐藏 | ✅ | applyDockY 唯一出口 + CarHomeCfg.dockHidden 纯函数；不碰 pager.bottomMargin |
| C9 | 设置项补齐（底栏两参数 / 逐槽进全屏） | ✅ | dockBody 与 windowBody 各一节；pipEnterFull 只管分屏态点画布 |
| C10 | 配置档带上车图 | ✅ | attachVehImage / detachBinary / restoreVehImage；导入挪后台线程 |

### 总体复盘（四轮）

**第 1 轮 —— 自查（改动范围与存档口径）**：`git diff ed12568~1..HEAD` 精确落在 21 个文件（9 新建 + 12 修改），3397 行新增，没有越界波及；已删符号无残留。抓到一处 P1：**批次 C 的驻车字段（现共 32 条，第 4 轮逐条复核过），一个都没进 `LauncherModel.resetScalars()`** —— 用户实测过的「恢复出厂后字号还是 130%」是同一个洞的翻版，值与字段声明处逐条对齐后补齐（提交 c88387d）。

**第 2 轮 —— 独立审查 + 逐条复核**：只读审查代理报 3 条 P1 / 4 条 P2，逐条回代码判定：

- **确凿并已修（4 处，提交 61d35c9）**：
  1. *废板抢面*（P1，必现）：驻车页的还面发生在旧树 detach，也就是 `setContentView` **之后**，于是给已经 `detachWatch()` 清理过的旧 PipBoard 又排上一条 `applySnapshotMode(400ms)`；400ms 后它拿自己那些已销毁的画布去改共享槽的输出归属 → 主页画布永久黑，且旧板再无 `surfaceCreated` 纠正（AI-GUIDE 4.4 的同族事故，这次不是 release 屏而是抢面）。修法：`PipBoard.live`（`detachWatch`/`onDestroy` 按下），`giveBackSlot` 与 `applySnapshotMode` 认它。
  2. *心跳订阅漏摘*（P1）：`buildUi` 直接换 `carPage`，旧实例收不到 `setActive(false)`，订阅永远指着离开窗口的树。按 `NegScreenView` 已立的「自己摘自己」规矩补 `onDetachedFromWindow`。
  3. *退后台占着借来的面*（P1，与 1 同源）：借面记账在 PipBoard 实例上，设置页里的画中画实验台 / `MirrorActivity` 各有自己的板、看不见这笔账 → 桌面退后台一律还面，`onResume` 按当前页恢复（不补就再也没有翻页事件唤醒它）。
  4. *后台线程回收正在画的位图*（P1，崩溃风险）：`VehicleArt.forget()` 会被 SAF 导入与 C10 的配置导入从后台线程调进来，而 `onDraw` 可能正拿着那一张 —— 改成与 `Wallpaper` 缓存同口径：只丢引用不 `recycle`。
- **判过、不改（理由写进代码与本段）**：`onDraw` 里同步解码（与 `Wallpaper.loadForScreen` 完全同一条路子，采样 + 单条缓存 + 4MP 后处理护栏兜住成本，为它加一套异步预热的竞态比省下的抖动更贵）；音乐区每 5 拍一次 `playing()` binder、点按走 `control()`（DockBar 每拍查 `mediaProgress`、点按直接 `control`，这里比它更省）；借面不持 `LIFE_LOCK`（与批次 Y5 快照直渲同纪律；MirrorSlot:208 写明同步拿 LIFE_LOCK 会与「持 LIFE_LOCK 等 PrivClient 锁」的部署线程 ABBA 死锁 —— 把 M1 违规换成死锁不是进步）。
- **不属本系列**：`PKG_CACHE` 无 volatile（批次 N 的既有实现，本系列未触碰）。

**第 3 轮 —— 与需求清单对齐**：7 条决策全部落到实现与设置项；4 处偏差/取舍记录在案（底栏两行的分区落位、`pipEnterFull` 只管分屏点画布、C7 不新建第三块 VD、C10 不带多附件）。文档同步四处：AI-GUIDE（§3 目录地图 + §4.7 借面四规 + §4.8 加标量必改三处 + §5 步骤 2）、本 DEVLOG、FEATURE-MATRIX（九节驻车首页 17 行）、TODO（P2-20 真机验收 13 项）。

**第 4 轮 —— 推送前独立复查（只读审查代理 + 逐条复核）**：审查代理报 P1 无、P2 三条。逐条回代码：

- **P2#1/#3 确凿，已修**：`VehicleArt.load()` 是 `VehicleView.onDraw` 每帧都走的路径，而它每帧重算「这台车该用哪张图」—— `presets(c)` 每次新建三个探针 lambda + 把 assets 清单整份复制成新 `Set` + 若干次 `File.canRead/lastModified`（stat 系统调用）+ 一次长字符串拼接。翻页动画一屏 60 帧就付 60 次。修法：把结论缓存成 `VehicleArt.Probe`（快照六个配置值 + px + 解析出的 src/ref/key），命中整块复用，任何一项变了才重新 `look()`；`forget()` 连它一起作废（换图/清图/导入配置都走它）。代价记在注释里：拿 adb 直接替换 `filesDir/veh/` 里的同名图不会再被立刻发现（以前靠每帧 stat 碰巧兜住），换图走设置页/导入一切照旧。`CarHomeCfg.resolve` 那条决策表本身没动，CarHomeCheck 继续钉着。
- **P2#2 确凿，已修（换个更省的做法）**：root 路 `borrowOutput` 把挂面事务丢给守护进程就当场返回 true，异步失败只在日志里躺着 → 驻车页端着一块永远不来的黑面，要用户翻页才恢复。改法：`MirrorSlot.borrowHealthy`（volatile）记下这次异步挂面的真实结果，`PipBoard.borrowedAlive()` 认它（借方一拍内还面退回卡片，主页画布自己重挂），`canBorrow()` 也认它 —— 否则会变成「借→失败→退卡片→再借」每秒闪一次。健康度只在**本板自己重新挂面**时复位（`deployLocked` / `attachSurface`），刻意不在还面路径上复位；异步回调里也不写 `lastError`（那是主线程字段，跨线程改它就是又一个竞争）。§4.7 补成四条硬规矩。
- 审查代理结尾把「恢复出厂清全部标量」写成 27 个 —— 实际按字段声明区数是 **32 条**（`vehPose` 里嵌着 11 项），前三轮文档里 26/27 两个口径都留下过，本轮逐条对齐后全部订正为 32。顺带抓到两处注释/文档与代码不符：`LauncherModel` 里 `vehPreset` 还写着早期方案的 `files/vehicle/presets/`（实际 `filesDir/veh/` ∪ `assets/veh/`）、`ConfigPort` 类注释车图路径同类笔误，都已订正。

**四轮合计的口径**：结论是**可以推送**。P1 清零，第 4 轮两条 P2 已改；剩余已知项全部写进下面的遗留清单，不藏。

**验证口径**：typecheck（javac --release 11 等价口径 + R.java 桩，130 源文件）0 错误；纯 JVM 自检 17/17 全绿（CarHomeCheck 102 / VehicleShapeCheck 241 / VehImageCheck 52 / ConfigCheck 23 / LunarCheck 30 等）。容器里没有 Android SDK，APK 一律 CI 产；驻车页的**实际观感、借面在 root 屏与投影屏两路的表现、点按与换页手感全部是 🟡 待真机**。

**遗留（不阻塞）**：
- 内置车型图库是空的（`assets/veh/` 无素材），设置页会显示「这台机器没有打包车型素材」—— 出图属独立事项。
- 驻车页不做文字与车辆的碰撞避让（有意为之，见 C6）。
- `CarClockView.onMeasure/onDraw` 每次都新建 `Paint.FontMetrics`；每分钟一次的量级，未优化。
- 借面的记账仍是「同屏最多一个借方」这一个 int（PagerView 语义下成立）；若将来允许两页同显（分屏桌面）就得换成按槽的集合。
- 第 4 轮换来的两处取舍（都写在代码注释里，不是漏洞）：①车辆图「该用哪张」的结论按配置缓存，拿 adb 直接替换 `filesDir/veh/` 同名图不会立刻生效（设置页/导入路径照旧）；②root 借面异步失败后本槽对驻车页封借，只有回主页点一次画布（或画布重新拿到面）才再给机会 —— 表现是「退回卡片」而不是「每秒闪一次」。

---

## 批次 C11 — 地图预览：等比完整摆位 + 全息玻璃融合，音乐卡退役（2026-10-26）

**目标**（用户原话四条）：①「把画中画地图等比例尺寸放在显示画布里面，而不是读取画中画右上角一块」；
②不要「卡片叠层感」，要「画中画界面四周雾化融入地图界面，若隐若现」「地图界面浮在全息玻璃里」的融合感；
③融合参数分三层（画面本体浓度 / 中心清晰度 / 边缘雾化 + 边缘消散宽度），并且明确一条红线 ——
**地图主体保留完整比例，边缘交给雾化，不要用裁切去模拟融合**；④「那个音乐组件就不需要了」。

### 改动

- **摆位（P1 观感 bug 的正根）**：`CarSideView.fitBox()` 原来是**钉死宽度、高度只做上限夹取** ——
  框的比例（1.417）和虚拟屏输出的比例（横屏 1.778 / 竖屏 0.563）根本不一样，`SurfaceView` 又把画面按自己
  的宽高**拉伸**，于是竖屏导航被横框摊开、多出来的一截从右下角切掉，看着就像「只读了右上角一块」。
  改成 `CarHomeCfg.fitInside(srcW, srcH, maxW, maxH)`（两个方向一起等比缩，取刚好装下的那一档）
  + `mapSv.getHolder().setFixedSize(w, h)`（本项目第一处也是唯一一处 `setFixedSize`）+ `Gravity.END`
  让右边缘钉住不动。**`setFixedSize` 只钉这块面自己的缓冲，不碰 `MirrorSlot.outputSize()` 那个虚拟屏分辨率**
  —— §4.7 第 1 条红线照旧成立，只是补上了「摆位也必须等比」这半句。
- **`MapGlass`（新）**：盖在借来的画面上的雾层。`Skin.currentWall` + `Wallpaper.loadForScreen` 取 root
  正在铺的那张壁纸 → 按预览窗在屏上的矩形映射进壁纸自己的像素空间（壁纸是 Gravity.FILL 拉伸铺的，
  不映射就会取错一块）→ 降采样到长边 ≤132 的网格 → 半透明像素先合成到本页底色、并跟 `wallDim` 一起压暗
  （顺序不能倒：带着透明洞直接糊会糊出一团黑雾）→ `VehImage.boxBlur` → 逐像素压 alpha → 出图。
  单槽缓存 + 签名门（壁纸代次 / 屏幕尺寸 / 框矩形 / 六个参数 / 日夜，任何一个变了才重算），
  旧位图只丢引用绝不 `recycle`（对齐 `Wallpaper` / `VehicleArt` 的既有规矩）。
- **`VehImage.boxBlur`（新）**：可分离盒式模糊，整数滑动和 + long 累加器，两端**复制边缘**（不做环绕也不做镜像）。
- **`CarHomeCfg` 新增四个纯函数**：`fitInside` / `fadeBand` / `edgeIn` / `fogAlpha` —— 几何与雾的算法全部
  落在这层，Android 侧一行算式都不留，自检才钉得住。
- **音乐整块退役**：`CarSideView` 里的 `musBox/musTitle/musLine/playBtn/musPkg/musPlaying/togglePlay/
  pickMusicPkg/refreshMusic/btn()` 与每 5 拍一次的 `playing()` binder 全部删除，设置页「音乐控制谁」一行删除。
  `carMusicSlot` 字段按 §4.8 **留着**（仍 save/load/恢复出厂 = 2），注释写明是谁撤的、为什么留。
- **设置项**：「全息玻璃」开关 + 地图浓度 / 中心清晰度 / 边缘雾化 / 边缘消散宽度 / 雾化半径 五个滑杆；
  原来的「预览压暗」改名成「预览压暗（关掉玻璃才生效）」—— 开着玻璃时雾层已经按同一份遮罩取过色，
  再叠一层黑就是双重压暗。
- **标量 32 → 38**：六个参数全部进 声明 / save / load / `resetScalars()` 四处（§4.8），逐条复核过。
- **热路径**：`tick()` 里的 binder 调用随音乐一起删干净，现在只剩一次「借来的屏还在不在」；
  `box` 上加 `OnLayoutChangeListener`，`fitBox()` 改完 `LayoutParams` 之后用它把玻璃矩形补正一次
  （不加就慢一帧：这一拍用的是上一次那个错位置的取色矩形）。

### 复盘（本项）

- **雾的语义中途推翻过一次（值得记）**：第一版 `fogAlpha` 用 smoothstep，边缘 = base + outerFog，按默认值
  算出来是 165 —— 半透的边还是能看见一个矩形，正好犯用户要防的那条。改成**最外沿永远 255（全散掉）**，
  `outerFog` 不控制「边缘有多浓」而控制「雾往里堆多快」（指数 `k = 2 − fog/100`），
  `innerClarity` 只决定中心那一层薄雾（雾底 = `100 − innerClarity`）。改完再回头订正自检断言（76 / 133 / 255）、
  `LauncherModel` 的字段注释、`MapGlass` 头注释和设置页说明 —— **一处语义改动要跟着五个地方**，
  这就是为什么算法必须先抽进 `CarHomeCfg` 而不是留在 View 里。
- **`fadeBand = 0` 是有意义的一档**：0 = 不做边缘过渡，整幅糊度均匀；不是「关掉玻璃」。写进设置页说明。
- **`carMapBlur = 0` 差点被写成「其实还是糊的」**：`MapGlass` 里原来写的是 `Math.max(1, ...)`，滑杆拉到 0
  仍然做一次模糊 —— 设置在语义上骗人。已去掉 `max(1, ...)`，`boxBlur` 见 `r <= 0` 直接返回。
- **为什么不用现成的模糊 API**：live `SurfaceView` 的内容不属于本进程的视图树，`RenderEffect`（API 31+）
  够不着它，RenderScript 又已在 API 31 废弃、且本仓库零三方依赖。**能糊的只有我们自己那张雾图**，
  所以路线必然是「盖一层取自身身后壁纸色的雾」，而不是「糊地图」。这条写进 §4.7 第 5 条，
  下次有人想加裁切 / 圆角来「模拟融合」时先撞这面墙。
- **已知降级（不是 bug）**：铺的是动态壁纸（`model.wallVideo` 非空）时静态图让位，玻璃退回本页底色取色 ——
  层次还在，只是不跟着画面变；`SurfaceView.setAlpha` 自 API 24 由合成器负责，个别车机 ROM 若不支持这层透明度，
  表现是「地图偏亮」，不是崩溃，玻璃的边沿雾化仍然成立。
- **做对**：借面语义一行没动 —— `borrowed` 记账、六条护栏链、`giveBackSlot` 先清账、废板不碰共享槽、
  异步失败要改口，全部照旧；C11 只改「摆位」和「上面盖什么」。音乐删除走「UI 删、字段留」而不是顺手删存档。
- **验证过程中的两个坑**（都记下来，因为它们是这类项目的常态）：
  ①`MapGlass` 里 for 循环局部变量 `int c` 和形参 `Context c` 重名 → javac 一处失败让 **17 个自检全部**
  报 `Could not find or load main class`，看起来像「全崩了」，其实只有一个错；查错先看第 1 段类型检查的输出。
  ②自检自己写错两处：`fitInside` 期望值该是 `Math.round(202.5)=203` 不是 202；
  「半白半黑糊完极差必须收窄」这条断言本身是错的 —— 复制边缘的语义就是让两端保持纯净，改成钉**过渡点精确值
  （153/102/51）+ 两端仍是 255/0 + 逐行不变 + 单调**，比原来那条更强。
- **可视化留证**：`/tmp/veh/GlassRender.java`（Java2D 侧渲染工具，按仓库规矩不提交）出 `c11-glass.png`：
  横屏源 `fitInside=500x281`、竖屏源 `fitInside=169x300`，老口径 340x240 对应比例差 152%（多出来那截就是被切掉的），
  新口径下右上角标记始终在画面里。
- **规模**：15 个文件（14 改 + 新建 `MapGlass.java`），+776 / −181 行；类型检查 131 文件 0 错误；纯 JVM 自检 17/17 全绿，
  `CarHomeCheck` 102 → **146** 项、`VehImageCheck` 52 → **69** 项。
- **与清单对齐**：`FEATURE-MATRIX.md` 九节表头改「批次 C1~C11」，C.6（boxBlur + 69 项）、C.9（等比摆位修正）、
  **C.10（音乐行整行换成全息玻璃融合）**、C.11（关玻璃才走卡片态）、C.15（32 → 38）各订一处；
  `docs/AI-GUIDE.md` §3 目录地图补 `MapGlass.java`、§4.7「四条硬规矩」→「五条硬规矩」；
  `TODO.md` P2-20 删「音乐卡」验收项、加 5 条 C11 项、恢复出厂 32 → 38。
  本轮之前的段落里「32 条标量」「音乐区」是当时的历史口径，按 DEVLOG 只追加的规矩不回改，以本段为准。
- **待真机**：等比摆位在 root 屏 / 投影屏两路、玻璃融合在实际屏幕素质上的观感、五个滑杆的默认值手感
  （现取 `mapOpacity=55 / innerClarity=70 / outerFog=35 / fade=25 / blur=18dp`）全部 🟡。

---

## 批次 C12 — 驻车页四块自由摆位 + 组件管理（增删 / 复位）（2026-10-26）

**目标**（用户原话）：「这个导航页能不能加任意移动的组件，像壁纸桌面页一样，能添加，删除，移动。
画中画位置也要能够移动行不行？」—— 拆成三步做，每步单独复盘：
(a) 把壁纸页那套拖动 / 摆位机器抽成共用件；(b) 驻车页四块接上自由摆位（含预览窗捏合缩放）；
(c) 编辑模式的「添加 / 删除」与「复位摆位」。**第三方 AppWidget 上驻车页明确后置**（对齐清单 C.20 ⬜）：
那要先和壁纸页共用一个 `AppWidgetHost` 并把 `onActivityResult` 的 REQ_BIND 按页面分流，是独立一批。

### (a) 抽共用件：`Drag.java` / `BlockPlace.java`

壁纸页那套语义（单击 = tap、长按 = 起拖并拦住翻页、已选中按下即拖、双指 = 捏合、松手 = 落盘）
和摆位口径（x = 块中点比例、y = 块顶边比例、8dp inset）原本整个封在 2066 行的 `WallpaperPage` 里，
是一个私有内部类 + 十二个各写一遍的摆位方法。直接抄一份到驻车页是最低成本的做法，也是最容易出事的：
这两套语义各自都在真机上被打过一轮（「往左拖变成翻页」「重启后块跑出屏幕」），复制一份迟早漏一条。

- `Drag` 从内部类提成文件级 `final class Drag implements View.OnTouchListener`，语义逐行照搬不改 ——
  改语义就等于在这次「抽取」里夹带一次行为变更，出问题时分不清是哪一路。
  `Move` / `Zoom` 两个函数接口跟着提出来（CI 用 `--release 11`，内部类不许声明接口，同批次 CI 那条规矩）。
  `GestureDetector` 改用 `target.getContext()`，不再依赖外围 View。
- `BlockPlace` 把「比例 ↔ 像素」那套式子中立成纯函数：`place` / `nudge` / `save` 三个算法 +
  `apply` / `shiftBy` / `ratiosOf` / 内部 `write` 四个 View 搬运。先比较再 `setLayoutParams`（审计 M5）。
- `WallpaperPage` 里这十二个方法改成薄壳转调（`placeBlock/nudgeBlock/saveBlockPos/placeClockBox/
  nudgeClock/saveClockPos/placeGpsBox/nudgeGps/saveGpsPos/placeWidget/nudgeWidget` 与把手那处比例回写），
  本页从此不留第二份摆位算法；顺带删掉搬空了的内部类与一个不再用到的 import。
- 新增 `app/selfcheck/BlockPlaceCheck.java`（30 项）：夹边界、脏比例、子块大于父块、父尺寸非法、
  `nudge` 取整方向（12.4→12 / −30.6→−31）、place→save 往返一致（相对容差）、单调与幂等，
  以及「四档车机分辨率 × 441 个摆位点全部留在页内」。

**复盘（a）**：抽第一版时顺手加了 `Drag.isDragging()` 和 `BlockPlace.afterMeasure()` 两个「以后用得上」的口子，
没有一个调用点 → 按仓库规矩（不给用不上的东西留壳）删掉。`WallpaperPage` 净减 200 行左右，
说明这次是真抽取，不是包装一层。壁纸页行为一行没改，回归风险全在「转调后参数是否一致」，
所以 `BlockPlaceCheck` 先钉算法，再靠真机回归那七块（TODO P2-20 已列一条专门的项目）。

### (b) 驻车页四块接上自由摆位

新增 7 条摆位标量（`LauncherModel`：`carMapX/Y/carMapScale`、`carTopX/Y`、`carNameX/Y`），
车身沿用批次 C1 那三条 `vehX/vehY/vehScale` —— 加一个「按住车拖」的入口，不是再加一组平行字段。

- **预览窗**（`CarSideView`）：宿主给它的从「右下角一块 + `Gravity.END` 24dp」改成整页 `MATCH_PARENT`，
  窗自己在页内按比例摆（`placeBox`）。C11 的等比那条纪律一行没退：`fitBox` 仍用
  `CarHomeCfg.fitInside(源屏尺寸, 上限盒)`，上限盒 = 340×300dp × `carMapScale`，倍率乘在盒上、
  不乘在单边 —— 等比关系与倍率无关。`MIN_H_DP=120` 只兜短屏，不夹画面比例。
- **捏合与缓冲**：`setSize` 每帧只改视图 `LayoutParams`，`SurfaceHolder.setFixedSize` 留到松手那一次
  （`commitFixedSize`）。每帧钉缓冲 = 每帧重分配一块，且会连着触发 `surfaceChanged` → 借面路径反复走。
  拖动 / 捏合期间 `moving=true`，布局监听直接返回，玻璃不重算（旧的雾图拉伸顶一下），松手算准。
- **两列文字**（`CarInfoView`）：`topCol` / `nameCol` 提到字段级，各挂一个 `Drag`；
  `refresh()` 末尾必带一次 `place()` —— 行的显隐会改列宽，而 x 是中点比例，不重摆就会看着偏了。
- **车身**：不给整页 `VehicleView` 接触摸（那会把每一次横滑翻页都先吃掉），改成在车辆层盖一块
  **照实际占位盒尺寸**的透明把手（`VehicleView.hitBox()` 用与 `onDraw` 同一套 `VehicleShape.place`，
  所以有图和自绘两条路的盒子都对）。把手只在长按 / 捏合时 `requestDisallowInterceptTouchEvent(true)`，
  普通横滑仍然翻页 —— 这是「能拖」和「还能翻页」唯一不打架的摆法。
- **钳制分两套**（`CarHomeCfg`）：`dragRatio`（夹 0.02~0.98）/ `dragScale`（夹 0.4~2.5）给拖动用，
  越界**夹边界**；读档仍走 `ratio` / `scale`，脏值**回默认**。两者不能混：拖到边界时回默认
  会让块在用户手里跳回屏幕中间，那是手感事故。
- `CarHomeCheck` 146 → **158** 项：新增「拖动钳制」一段（含 0 / 负数 / 1.7 三种脏入参，
  并显式断言「拖到 1.7 绝不等于回默认 0.80」）与一条 0.4 倍率下 `fitInside` 仍等比（相对误差 < 2%）。

**复盘（b）**：三处自己写错、当场改掉的地方 ——
① 一开始给 `dragRatio` 加了一条「NaN 必须落地板 0.02」的断言，实际两头的比较都是 false 会原样返回 NaN。
这不是代码的 bug，是断言是我凭空造的：上游 `ratio()` / `scale()` 已经把 NaN 挡在读档路径外，
拖动路径拿不到 NaN。**删掉这条用例，而不是为了让断言通过去改代码** —— 自测造假比漏测更难查。
② 等比断言用了绝对容差 ±2px，`fitInside(720,1280,136,120)` 得 68×120，差 440 直接红。
比例正确性只有相对误差说得清，改成 < 2% 并把百分比打进失败信息。
③ 捏合松手时 `model.save()` 写了两遍（外层一次 + `endMove` 一次）；`box.setOnClickListener` 在挂了
`Drag`（`onTouch` 返回 true）之后永远不会响，「点一下回主页」这条 C7 语义必须走 `Drag` 的 tap 回调，
旧的 click listener 是死代码，删。
④ 松手顺序：先 `placeBox()` 再 `ratiosOf()`。反过来会把「捏合后已经探出页面」的位置当成用户意图存档，
下次刷新块跳回来 —— 「存的和看的不一样」这类 bug 最难查，因为每次单看都「合理」。

### (c) 组件管理（增删）与复位

- 三条显隐标量 `carTopOn / carNameOn / carVehOn`。「删除」在这一页就是显隐，不另发明一套移除语义；
  **预览那块不开新旋钮** —— 它早有 `carSideMode` 三态，编辑菜单那一行搬的就是同一个开关，
  否则同一个块会有两个互相不同步的「显不显示」。
- `resetCarPlaceDefaults()` 是摆位十项默认值的唯一一份（`vehX/Y/Scale` + 预览三条 + 两列四条），
  `resetScalars()` 与新增的公开出口 `resetCarPlace()`（设置页「复位整页摆位」）都走它。
  复位只动摆位与位姿：车名、字号、玻璃参数、显隐一条都不碰 —— 用户想收回位置，不该顺手把车名清空。
- 页面级入口：`CarHomePage` 长按空白 → 「组件管理 / 复位整页摆位 / 操作提示」（对齐壁纸页
  `showEditMenu` + `manageBlocksDialog` 那套手感）；块级入口：点文字列或长按车身不动 → 这一块自己的菜单。
  块级菜单只写「隐藏」不写「显示」：藏起来的块收不到触摸，那条「显示」永远点不到，
  恢复入口必须留在页级和设置页两处 —— 这是本轮复盘时发现并纠正的（第一版两边都写了 toggle）。
- `VehicleView` 关掉时 `onDraw` 直接返回、`hitBox()` 返回 null，把手跟着收成 0×0。
  不能只把倍率压到 0：那样车底投影还留一圈黑印在原地，看着像渲染 bug；把手留着则用户会在一篇空白上
  拖出一台看不见的车。
- 设置页 `carhome` 分区加「摆位与组件」小节：三行开关 + 一行「复位整页摆位」+ 两段说明；
  原「预览窗不接触摸」那句改成「不吃导航里的点击，但能拖能捏」—— 不改就是误导。

**复盘（c）**：本轮唯一一处存档风险是 §4.8 那条老规矩（加标量 = 同时改三处）。三条新布尔与七条摆位
逐条核对过字段声明 / `o.put` / 读档默认 / `resetScalars()` 四处，且三处默认值（字段初始化、读档回落、
复位）数字完全一致 —— 已 grep 对过一遍。`resetScalars()` 的注释从「现共 45 个」改到 48。
剩下的已知重复是「字段初始化 = 读档回落」这一对，那是全仓库 200 多条标量共有的写法，
本轮不为驻车页十项单独立一套常量，只在 §4.9 记下「复位与恢复出厂必须共用一份默认值」。

### 总体复盘（批次 C12 三轮之后）

- **架构上真正得到的东西**：摆位与触摸从「每个页面各一份」变成「一份实现 + 两个使用方」。
  以后再加一块（比如后置的第三方小组件上驻车页）只需要一个 `Drag` 加一对比例字段。
- **没有为「像壁纸页一样」而牺牲驻车页的既有纪律**：借面五条（§4.7）一条没动 —— 不 resize、
  记账先清、废板不碰共享槽、异步失败改口、融合只用雾不用裁切；`setFixedSize` 仍是全项目唯一一处，
  只是改成松手时钉。心跳仍然只有 `Heartbeat` 一条总线，本页没有新起 Handler。
- **热路径复查**：拖动每帧 = 一次 margin 比较写；捏合每帧 = 一次 `fitInside` + 一次 margin 写；
  玻璃、`setFixedSize`、存档全部只在松手那一次。刷新仍先比较后赋值。
- **两处顺手清理**：`CarInfoView.corner()`（四角贴边那套写法的残留，已无调用点）与
  `CarHomePage.dp()` 死方法删掉；`CarHomePage` 头注释里「本页自身不吃触摸」改成实话
  （现在本页长点击是要进编辑菜单的）。
- **规模**：12 个文件（3 新建 + 9 改），+1000 / −335 行；类型检查 134 文件 0 错误；
  纯 JVM 自检 18/18 全绿，`CarHomeCheck` 146 → **158** 项，`BlockPlaceCheck` 新增 **30** 项。
  分两个提交：`C12a` 抽共用件，`C12b/c` 驻车页摆位 + 组件管理。
- **与清单对齐**：`FEATURE-MATRIX.md` 表头「批次 C1~C12」，C.15 改 48 个标量，新增 C.18（四块摆位与捏合）、
  C.19（编辑模式增删与复位）、C.20（第三方小组件后置 ⬜）；`docs/AI-GUIDE.md` §3 补 `Drag.java` /
  `BlockPlace.java` 两行并订正 `CarHomePage/CarInfoView/CarSideView/VehicleView/CarHomeCfg/WallpaperPage` 六行、
  §4.7 规则 1 补倍率与松手钉缓冲、结尾「预览窗不吃触摸」改口、新增 **§4.9**（四条配套规矩）、
  §4.8 记 48 与默认值一份；`TODO.md` P2-20 表头改 18 项自检 / 二十行功能表，新增 6 条 C12 真机项
  （含一条专门回验壁纸页抽公共件是否回归），恢复出厂 38 → 48。
- **待真机（全部 🟡）**：把手盒与车实际轮廓的贴合度（有图 / 自绘两条路都要看）、捏合时雾图拉伸的观感、
  长按起拖与车机翻页手势在真实 ROM 上是否抢焦点、48 项恢复出厂、以及壁纸页那七块的回归。

---

## 批次 C13 — 驻车页导航预览：整块画面 + 四角圆角（2026-10-27）

**目标（用户原话）**：「驻车页面那个导航画中画要四角圆角，具体就是跟主界面一样，而且现在那个
画中画还是只显示地图画布的右上角，我要的是地图的所有界面显示。」三条决定：①症状确认是**裁切**
（「只是位置偏到地图右上角一块」）；②圆角**就用主界面那种**；③**接受 TextureView 这条路**
（「我就是要全景地图真实渲染在那个画中画界面，不是跟主页画中画一样的吗？」）。

**先把上一轮的误诊认下来**：批次 C11 我把「只剩右上角一块」判成「预览框比例 ≠ 那块屏的比例 →
合成器铺进不等比缓冲 → 多出来的一截被裁」。这个判断是错的，而且错得有意义 ——
不等比只会让画面**变形**，不会让它少一块。真正的病根是**显示层选了 SurfaceView 的非 1:1 显示**：
这条链路本仓库早就定过性（PipBoard 类注释原话，批次 CE「之所以全乱了，正是赌了这条链路的合成行为
（非等比压缩 + 设备相关裁切）」，此后画布一律 1:1，`syncCanvasSize` 每次按下都把它钉回 1:1）。
C11 等于把同一注重新赌了一次，而 `MirrorSlot.borrowOutput` 那句「输出面比建屏小由合成器缩放」
是从批次 Y5 抄来的信心 —— Y5 的显示侧是 **TextureView**，跟 SurfaceView 不是一条链路。
用户连着两轮说「还是只显示右上角」，第二轮我不该再讨论框的比例，该去读那条链路的判决书。

### (a) 显示层：SurfaceView → TextureView

- `mapSv` 换成 `mapTv`（`TextureView`，仍在 `box` 最底层，上面依次是玻璃雾层 / 压暗遮罩 / 卡片）。
- 借面生命周期从 `SurfaceHolder.Callback` 三个回调改到 `SurfaceTextureListener` 四个：
  available → 记下纹理尺寸 + 建面 + `applyFit` + `tryBorrow`；sizeChanged → 记尺寸 + `applyFit`；
  destroyed → **先 `giveBack()` 再 `dropSurface()`**、作废变换签名、`refresh()` 退回卡片、返回 true；
  updated → 空实现。顺序写反就是把一块正在死的面挂到屏上，主页那块画布会跟着黑。
- 那块 `Surface` 只在 `ensureSurface()` 一处 `new Surface(surfaceTexture)` 并缓存复用，
  只在纹理销毁 / `release()` 时 release。心跳每秒都可能重试借面，每拍新建 = 每拍重分配一块缓冲。
- `setFixedSize` 与 `commitFixedSize()` 整条删除 —— 全项目现在没有任何 `setFixedSize`。
  捏合松手那一次不再「钉缓冲」，只走 `endMove()`（§4.9 那条「拖动中不重算玻璃」照旧成立）。

### (b) 缩放：交回我们自己算

- 新增纯函数 `CarHomeCfg.scaleFit(viewW, viewH, srcW, srcH)` → `{倍率, dx, dy}`
  （`sc = min(viewW/srcW, viewH/srcH)`，两侧各留 `(view - src*sc)/2`），脏入参返回 null 让调用侧保持上一次变换。
- `CarSideView.applyFit()` 把它设进 `mapTv.setTransform(...)`，签名 = 视图与源四个尺寸，
  同一签名不重设矩阵（心跳每拍都走 refresh，不能每拍造 Matrix）。
- **缩放基准优先用 SurfaceTexture 报出来的缓冲尺寸**，报不出来才退回 `slotOutputSize()`。
  这是本批唯一一处「两条路都可能对」的取舍，写进注释：缓冲跟着框走时倍率正好是 1（合成器已经
  把整块屏铺进这块缓冲，见 MirrorSlot:666 那条描述），恒等变换即完整画面；万一这台机器给的是
  屏原始尺寸的缓冲，倍率就是真·等比缩小。因为框与屏同比例（`fitInside`），两种情形都是
  「完整、不裁、不扁」，**最坏只会多留一点边，不会少一块画面** —— 这正是不再猜合成器的理由。
- `CarHomeCheck` 新增 17 项（158 → 175）：恒等、对半缩、竖屏源进横框、脏入参四例，
  加一条八组合的穷举判据「缩完必须整块落在框内且居中」——这条就是 C13 的验收式子。

### (c) 四角圆角

- `PipBoard.CARD_CORNER_DP`（20dp）由 private 改包内可见，`roundify` 的实现上收成
  `Skin.roundCorners(view, dp)` —— 全项目一处 outline 裁剪实现，主页画布与驻车页预览窗引用同一个数。
- `CarSideView` 在 `box` 上 `Skin.roundCorners(box, PipBoard.CARD_CORNER_DP)`；裁的是外框，
  画面层 / 玻璃 / 遮罩 / 卡片一起跟着圆，不用各裁一遍。卡片底板 `Skin.round(..., 14f)` 同步改成同一个数，
  否则「底板圆、画面方」在关玻璃时看得清清楚楚。
- 与 §4.7 第五条不打架：那是「融合只许用雾、不许用裁切」，讲的是**拿裁切假装融进壁纸**；
  圆角是窗口**形状**，写在同一条后面并加了一句口径说明，免得下一轮又被当成违规删掉。
- 顺手订正 PipBoard 类注释里那句自相矛盾的「SurfaceView 保持方角不裁剪」—— 批次 CI 起
  `roundify(view)` 早就在画布上调过了，注释没跟上。同时记下真正有效的那半句：SurfaceView 的
  outline 裁剪在部分设备失效（独立显示层），这恰恰是驻车页改用 TextureView 的附带收益。

### 复盘（批次 C13）

- **做对**：这轮先读判决书再动手 —— `syncCanvasSize`、CE 的类注释、Y5 的 `fitSnapTransform`
  三处读完，病灶与可用替代同时到位；没有「再试一次比例」这种第二次赌。
- **做对**：把缩放抽成 `CarHomeCheck` 钉得住的纯函数，并且断言写成「不许探出框」而不是
  「等于某个倍数」—— 换设备、换 ROM 都不会把这条判据带跑偏。
- **纪律复查（§4.7 五条逐条过）**：①不 resize、不重算 dpi → 借的还是 `borrowOutput`，一条没动，
  等比这一条从「框等比」升级成「框等比 + 缩放自己算」；②六条链跳过借出槽 + 还面先清记账 → 未改；
  ③废板不动共享槽、`onPause` 还面 → 未改；④root 路异步失败要改口 → `borrowHealthy` / `borrowedAlive`
  的口径没变，只是这次递给它的面换成 SurfaceTexture 包的那块（**待真机**：Y5 是「快照态」用同一块面，
  C13 是「借出去」用它，守护进程那侧认不认还得实测一次；不认的兜底就是既有的退回卡片，不闪）；
  ⑤融合只用雾 → 雾层取色矩形仍然按 `box` 走，框与画面同比例，裁圆角不动它。
- **热路径**：拖动每帧一次 margin 写（不变）；`applyFit` 有签名门，捏合期间只可能因纹理尺寸变化重设，
  每拍心跳走到 `refresh()` 时签名相同 → 空转；玻璃仍只在签名变的那一次算。
- **已知代价**：预览缓冲最坏情况按整块屏分配（如 1000×700 ≈ 2.8MB），比 C11 那块小框大；
  记进 TODO 的真机项（`dumpsys meminfo` 观察十分钟）。不打算为它加动态降采样 —— 那条要先解决的问题
  是「借来的屏能不能被要求画小一点」，而 §4.7 第 1 条恰恰禁止。
- **规模**：代码 6 个文件（`CarSideView` / `CarHomeCfg` / `Skin` / `PipBoard` / `MirrorSlot` + 自检
  `CarHomeCheck`），+233 / −65 行；另四处文档同步（AI-GUIDE / FEATURE-MATRIX / TODO / 本段）。
  类型检查 134 文件 0 错误；纯 JVM 自检 18/18 全绿（`CarHomeCheck` 158 → **175** 项）。
- **与清单对齐**：`FEATURE-MATRIX.md` 表头改「批次 C1~C13」、C.9 撤掉那句错诊断并指向新行、
  新增 C.21；`docs/AI-GUIDE.md` §3 订正 `CarHomeCfg/CarSideView/Skin` 三行、§4.7 第 1 条整段重写
  （含误诊记录）、第 5 条补「圆角是形状裁剪」；`TODO.md` P2-20 表头补 C13、两条旧项里的
  `setFixedSize` 说法改口、新增 2 条真机项（完整画面验法 + C13 两条新风险）。
- **待真机（全部 🟡）**：整块画面是否真的不再少一角（本轮全部判断的最终裁决）、四角圆角在
  TextureView 上的实际观感、root 路借 SurfaceTexture 面是否被守护进程接受、放大后缓冲内存代价。

---

## 批次 C14 — 驻车页预览显示整块画面（修缓冲几何）+ 驻车页共用底栏手势

### 目标

用户连着三条诉求：① 驻车页那块导航预览**要看到整块画面**，不是"只剩地图的一个角"（C13 换显示层没治好）；
② 驻车页也**默认隐藏底栏**，触碰显示几秒，跟壁纸页一个逻辑；③ 每步都要复盘，文档与清单对齐后再走 CI。

### 先说病根：三次误诊才找对（这段是本批最重要的产出）

症状一直是"预览窗里只有画面右上角那一块"。三轮各猜了一次，三轮都错：

1. **C11**：`SurfaceView` + `setFixedSize`，赌"非 1:1 的 SurfaceView 由合成器缩放"。这条链路本仓库
   批次 CE 就定过性是死路 → 已删。
2. **C11 的诊断**："框比例 ≠ 屏比例所以被裁"。不等比只会**变形**，不会少一块 → 判断错了。
3. **C13**：换 `TextureView` 并把缩放收回自己算（`scaleFit` + `setTransform`）。显示层换对了，
   但那套矩阵是**第二个错**：AOSP `libs/hwui/Layer.cpp::Layer::draw` 里
   `textureMatrixInv.preScale(1/layerW, 1/layerH); textureMatrixInv.postScale(image.w, image.h);
   matrix = Concat(layerTransform, textureMatrix)` —— TextureView **本来就把整块缓冲拉伸到自己的
   视图边界**，`setTransform` 压在这层拉伸之上（视图空间）。再乘一个 0.3 倍就是**双缩**：画面又小又偏。

真正的病根在**缓冲几何**，不在显示层也不在比例：借来的 VD 是建屏尺寸（1000×700 这类），
`SurfaceTexture` 的默认缓冲却被 TextureView 按视图宽高开成一小块（如 510×360）。SurfaceFlinger
把"这块屏"往"这块面"上合成时，视口是整个 VD、frame 是缓冲大小，`SCALING_MODE_FREEZE` 就是 1:1 拷贝
→ 只有左上角那一块落进缓冲，其余全在框外。**用户看到的"右上角一块"从来不是裁切，是 1:1 平铺后只剩一角。**

**反证（同一次实验里读到的）**：`TextureView.onSizeChanged` 里先
`mSurface.setDefaultBufferSize(getWidth(), getHeight())`、后回调 `onSurfaceTextureSizeChanged`。
也就是说**任何钉好的缓冲几何，只要视图尺寸一变就被改回视图大小**。C13 那版捏合实验里"捏大画面就变大一片"
正是这条在起作用 —— 它当时被我读成"显示层跟视图走，所以缩放该我们做"，方向完全反了。

所以 C14 的做法是：**让缓冲几何 == 屏尺寸**（frame 与视口逐像素相等，合成器缩不缩放都不可能少给画面），
剩下的"屏 → 小框"由 TextureView 那层拉伸自动完成，**我们一个矩阵都不加**。

### (a) C14a：预览缓冲几何钉成屏尺寸

- `CarSideView.pinBuffer(SurfaceTexture st, boolean force)`：目标尺寸取 `pip.slotOutputSize(carMapSlot)`，
  调 `st.setDefaultBufferSize(src)`，记 `pinW/pinH` 去重（`force` 时不看签名 —— 必须补钉的场景）。
  钉不上只记 warning，不改借面结论：还有 (b) 那层兜底。
- 三个回调串起来：**available** → `pinBuffer(st,false)` 再 `ensureSurface()`（第一块缓冲就该是屏的尺寸，
  不能先建面再改）；**sizeChanged** → `pinBuffer(st,true)`（刚被 TextureView 改回视图大小）；
  **destroyed** → 先 `giveBack()` 再 `dropSurface()`，`pinW/pinH/texW/texH` 全部归零。
- `fitBox()` 里也调 `pinBuffer(null,false)`：**缓冲几何与框大小是两件事** —— 第一次知道屏尺寸往往发生在
  布局之后（`outputSize()` 要等屏建起来），那时不补钉就要等下一次心跳。
- 删除：`applyFit()`、`fitSig`、`import android.graphics.Matrix`、`CarHomeCfg.scaleFit`（纯函数本体）。
  `texW/texH` 只留作日志诊断用。
- `CarHomeCheck`：17 项 `scaleFit` 断言整块撤掉（它们钉的是已被推翻的方案，留着比没有更坏 ——
  下次实现会被它拽回矩阵路线），换成一条注释记下 `Layer::draw` 的证据 + 2 项 `fitInside` 判据
  （矮画布里高吃满、仍然等比，"这时不该再叠任何矩阵"）。175 → **160** 项。

### (b) C14b：让守护进程会缩放（第二层保险）+ 协议向后兼容

只做 (a) 就是押 `setDefaultBufferSize` 被这台机器的 SF 认。所以 root 路另问一次缩放：

- `PrivCodec`：`SCALE_NONE=-1 / SCALE_FREEZE=0 / SCALE_FIT=1`；`surfaceArgs(id, blob, mode)`
  （`mode==SCALE_NONE` 时**第三个参数不发**；blob 为 null/空 → `"-"`）、`parseSurfaceScale(args)`
  （长度不足 / `"-"` / 非数字 / 值不在 {0,1} → 一律 `SCALE_NONE`）、`scaleTag(mode, applied)`、
  `hasScaleAck(payload)`。四个都无 Android 依赖，JVM 自检直接钉。
- `RootMain.doSurface`：解析 mode，清面与挂面两条分支都在 **`vd.setSurface(...)` 之前**
  `applyScaling(vd, mode)` —— 反射 `android.view.Display#setScalingMode(int)`（守护进程是 `app_process`
  起的，hidden API 限制已关），把 `scale=none|<mode>|fail` 写进回执。
  `FIT_WITH_CROPPING(2)` 一律不用：它就是把画面切掉的那种缩，正是我们要避免的症状。
- `PrivClient.surface(id, surface, mode)`：`mode != SCALE_NONE` 且成功、但回执里没有 `scale=` →
  判定对面是**老版常驻进程**，记一句"整块画面交给客户端缓冲几何兜底"，**不因此报失败**。
- `MirrorSlot`：借出（`borrowOutput`）要 `SCALE_FIT`，归还（`returnOutput`）回 `SCALE_FREEZE`。
  归还必须改回 FREEZE：主页画布是 1:1 的（`syncCanvasSize`），留着 SCALE_TO_FIT 会在这块屏上
  引入 letterbox，而 §4.5 注入的触摸坐标是按 1:1 算的 → 点哪儿和画哪儿错位。
- 兼容矩阵（`PrivCodecCheck` 第 10 节 20 项钉死，39 → **59** 项）：
  新客户端 + 老守护 → 三参被当噪音忽略，回执无 `scale=`，客户端 (a) 顶上；
  老客户端 + 新守护 → 两参解析成 `SCALE_NONE`，沿用屏当前模式，行为不变；
  线上字节级对照：`"17 SURFACE 5 <blob>\n"`（不表态）vs `"18 SURFACE 5 <blob> 1\n"`（要缩放）。
- `MirrorSlot.borrowOutput` 注释重写为"两条叠加的保险"并写明**为什么两条都得留**：只做②就把"画面齐全"
  押在一个隐藏 API + 一台机器的合成器上；只做①就赌 `setDefaultBufferSize` 被认；两者症状完全一样
  （只剩一个角），事后排查极贵。

### (c) C14c：驻车页与壁纸页共用同一套底栏手势

- `HomeActivity.dispatchTouchEvent`：两个谓词分开判，别再写成同一个 `if` 的分支
  （第一版就这么错过一次 —— 把 `gsTwoFired/gsUpFired` 复位放进了底栏分支的 `else`，驻车页那条路就不会复位）：
  `if (cur == PAGE_POSTER) gestureWatch(ev); else { gsTwoFired=false; gsUpFired=false; }`
  与 `if (floatingPage(cur)) floatingTap(ev);`。
- `floatingPage(cur)` = `PAGE_POSTER || cur == pageCar`；`posterTap` → `floatingTap`；
  `applyDockY` 的判据走 `onFloatingPage()`；`onPageChanged` 里翻页把 `dockPeek` 归零
  （驻车页 → 主页不该残留"刚掀开"的状态）；`onPoster()` 删除（已无调用者）。
- `CarHomeCfg.dockHidden(...)` 文档改成页无关口径；十六组合穷举逻辑与条数不动（仍"恰好九个该藏"），
  只把注释里"壁纸页"的说法放宽成"悬浮页"。
- `LauncherModel` 的键名 `wallDockHideByDefault` / `wallDockHideMs` **一个都不改**：键是持久合同，
  改名会让老用户已经存的开关与时长读不回默认值。语义变宽只写进注释。
- 设置页文案跟着改：小标题"壁纸页与驻车页上的这一条"，说明补一句"驻车页里的双指只归地图预览窗自己用，
  不会误触熄屏"（两页共用手势后，这是用户最可能担心的一点）。

### 复盘（批次 C14）

- **做错（本批的核心教训）**：C13 那轮我已经把"不许赌合成器"写进 §4.7，却在同一个批里把缩放收回自己算，
  这仍然是猜 —— 猜的方向从"SF 会不会缩"换成"TextureView 会不会按缓冲原样画"。**猜系统组件的画法，
  和猜它的缩放是同一种错**。停下来的办法只有一个：去读 AOSP 源码（`Layer.cpp` / `TextureView.java`），
  读到的这两处一次性推翻了两条假设，也指出了真正的战场是缓冲几何。此后凡是"画面为什么是这个尺寸/位置"
  的问题，先确定 frame 与 buffer 的大小，再谈变换。
- **做错（同一次错里漏的第二点）**：第一刀仍然把 `pinBuffer` 当成"钉一次就完"，没读 `onSizeChanged`；
  读到才发现钉过的几何每次布局都会被改回视图大小。**任何"设一次就生效"的系统属性，都要问它的复位路径**。
- **做对**：(a)(b) 两层保险都留，而不是"找到新解释了就把旧的删了"。症状一致的两条错路排查极贵，
  能用一条日志（`scale=` 回执 / `pinBuffer` 的钉尺寸记录）在现场分开，就先把两条都装好。
- **做对**：协议扩展坚持"不发即老行为"，并把线上字节形态写进自检；这是本仓库第一次改 root 行协议，
  现场常驻进程可能长期是老版（升级不代表守护已重启）。
- **做对**：自检敢于删除。17 项钉错方案的断言如果留着，会把下一轮实现拽回矩阵路线。
- **纪律复查（§4.7 逐条）**：①不 resize、不重算 dpi → 一条没动，`PipBoard.borrowSlot` 只校验
  `w>0/h>0`，从不 resize；新增的 `pinBuffer` 钉的是**借方自己的缓冲**，与那块 VD 无关，不违反第 1 条；
  ②六条链跳过借出槽 + 还面先清记账 → 未改；③废板不动共享槽、`onPause` 还面 → 未改；
  ④root 路异步失败要改口 → `borrowHealthy` 口径不变，只是缩放失败**不记为不健康**（缩放是加分项，
  不是借面成立与否）；⑤融合只用雾 → 未改。
- **热路径**：`pinBuffer` 有 `pinW/pinH` 签名门，每拍心跳走到时是空转；只有 `force`（视图尺寸真的变过）
  才重新下发。借面路径上没有任何新增的 binder/socket 往返。
- **规模**：代码 11 个文件（`CarSideView` / `CarHomeCfg` / `HomeActivity` / `LauncherModel` /
  `SettingsSectionActivity` / `MirrorSlot` / `PrivCodec` / `PrivClient` / `RootMain` + 自检
  `CarHomeCheck` / `PrivCodecCheck`），+303 / −66 行；文档四处同步（本段、AI-GUIDE §3/§4.7/§10.2、
  FEATURE-MATRIX 表头与 C.21/C.22、TODO P2-20）。类型检查 134 文件 **0 错误**；纯 JVM 自检 18/18 全绿
  （`CarHomeCheck` 175 → **160**、`PrivCodecCheck` 39 → **59**，净 −16 项：删掉的是已被推翻的方案）。
- **遗留（下一批或直接真机）**：
  ① `PipBoard.fitSnapTransform`（主页快照直渲，Y5 起）与本批删掉的矩阵是**同一个双缩形状**
  —— 它按 `tv.getWidth()/vdW()` 算倍率设进 `setTransform`，而缓冲本来就是 VD 尺寸。
  本批不动它（主页现在是"能看"的状态，动它属于另一个验收项），已写进 TODO 单独一条。
  ② 预览缓冲现在按整块屏分配（1000×700 ≈ 2.8MB/槽），内存代价待真机观察。

### 待真机（全部 🟡）

整块画面是否真的补齐（本批全部判断的最终裁决）；这台 ROM 认不认 `setDefaultBufferSize`
（看 logcat `SeagullCarSide` 那行"预览缓冲钉成屏尺寸"）与 `Display#setScalingMode`
（看守护进程回执 `scale=1` 还是 `scale=fail` / 无回执）；两层保险叠加会不会反而出黑边；
捏大/拖小预览窗后画面是否仍然完整（`force` 补钉那条路）；驻车页底栏默认隐藏 + 点按掀起的观感；
预览缓冲放大后的内存曲线（`dumpsys meminfo` 观察十分钟）。

## 批次 C15 — 拖动回弹修在读写顺序上 + 预览列不再占位 + 组件字色可自定义（2026-10-27）

### 目标

用户三条原话：①「为什么驻车页面的地图没办法拖动移动位置？移动了反而还会回去原位」；
②「为什么右侧有一个玻璃卡片占住壁纸？不需要那个卡片占位」；③「驻车页面的组件字体要能够自定义颜色」。
三条都不是新功能，是**已经交付的东西在真机上表现不对**，所以本批的重点全部放在找根因，而不是加东西。

### (a) 拖动松手即回弹：不是手势问题，是"先摆位再读数"

`CarSideView` 的拖动本身一直有效（手指按住时框跟着走），坏在 `endMove()` 的**顺序**：

```java
// 改之前
placeBox();                                   // 按 model.carMapX/Y 摆框 —— 还是旧值
float[] r = BlockPlace.ratiosOf(box, getWidth(), getHeight());
model.carMapX = CarHomeCfg.dragRatio(r[0]);   // 读到的位置已经被自己摆回去了
model.carMapY = CarHomeCfg.dragRatio(r[1]);
```

`ratiosOf` 读的是 `box` 当前的 `getLeft()/getTop()`，而 `placeBox()` 读的是 `model.carMapX/Y`。
先 `placeBox()` 等于**用旧坐标把框弹回原位，再去读这个已经归位的框** —— 于是视觉上弹回去，
存盘存的也是旧值，下一次刷新继续弹。这解释了用户描述的"移动了反而还会回去原位"：
它确实回到了原位，因为代码把原位当成了结果。

修法是把顺序倒过来（读 → 夹 → 摆 → 存），与仓库里另外两个自由摆位点保持一致
（`CarInfoView.savePos()`、`WallpaperPage.saveClockPos()` 都是先量后写）：

```java
moving = false;
float[] r = BlockPlace.ratiosOf(box, getWidth(), getHeight());
if (r != null && model != null) {
    model.carMapX = CarHomeCfg.dragRatio(r[0]);
    model.carMapY = CarHomeCfg.dragRatio(r[1]);
}
placeBox();          // 现在按新值摆，顺带把捏合越界夹回来
glassSig = null;
if (model != null) model.save();
```

`placeBox()` 仍留在后面：它是**夹持后的幂等重摆**（捏大到越界时把框收回框内），不能省，
但只能在新值写进 model 之后执行。`glassSig = null` 触发下一拍重算雾，拖动后玻璃融合跟得上。

### (b) 玻璃卡片占位：`sidePlan` 把"没借到屏"当成了 CARD

C15 之前 `CarHomeCfg.sidePlan()` 是二选一：画中画开着就 `CARD`，借到屏才 `LIVE`。
也就是**用户选了画中画、但此刻没有可借的输出面**（导航没跑 / 守护没起 / 借面失败）时，
右边会退回一张不透明圆角卡 + "还没挂载导航"这类占位文案 —— 正是用户说的"玻璃卡片占住壁纸"。

改成三态，并且把"没画面"和"氛围卡片"分开：

```java
static SidePlan sidePlan(boolean off, boolean wantsPip, boolean canBorrow) {
    if (off) return SidePlan.NONE;
    if (!wantsPip) return SidePlan.CARD;       // 只有用户明确选了氛围卡片才出卡
    return canBorrow ? SidePlan.LIVE : SidePlan.NONE;   // 要画面但借不到 → 整列不出场
}
```

配套三处，缺一处就会退回原样：

- `CarSideView.refresh()`：`plan == NONE` → 整列 `GONE`；底板与玻璃拆成两个开关 ——
  `glassLook`（雾/融合）+ 新增的 `plate`（圆角不透明底板）。之前它们绑在同一个 `glassOn` 上，
  所以"关玻璃"必然带回一张实心卡。现在 `applyLook(glassOn, plateOn)` 各管各的：
  `setBackground(plateOn ? Skin.round(...) : null)`。
- 占位文案只在 `cardMode` 里赋值，PIP 空窗期不再往卡上写字。
- `tick()`：PIP 模式下没有画面时整列是 `GONE` 的，而 `TextureView` 在 `GONE` 状态下不会建纹理，
  `ensureSurface()` 永远是 null 就永远借不上。所以进 `tryBorrow()` 之前先
  `if (getVisibility() != VISIBLE) { refresh(); return; }` —— 先让这一列可见，下一拍再借。
  这是本批唯一一处"看得见才借得到"的时序坑，注释里写清了。

顺带把三处文案改准：设置页与首页状态行现在区分「已显示（氛围卡片）」/
「已显示（画中画导航，没画面时不出现）」，`MirrorSlot` 与 `PipBoard` 的注释同步为
"借不到就整列不出现，不留占位"。

### (c) 组件字色：一个标量 + 按 alpha 派生的弱化层

设计取舍：**只加一个颜色标量**，同时管左右两列和时钟，不给每个 TextView 各开一项。
理由写在 `CarHomeCfg` 的注释里 —— 组件们共享同一块壁纸，逐项配色没人会去调，而"一项全灰/全白"
是用户真正想解决的事（深色壁纸上白字看不清）。

- `CarHomeCfg.textColor(int v)`：`(v >>> 24) == 0` → `0`，语义是"跟随主题"；
  其余原样返回。`0` 不可能是合法颜色（全透明），拿它当哨兵不需要额外字段。
- `CarHomeCfg.dimOf(color, pct)`：`0` → `0`；否则只改 alpha、**保留 RGB**，
  默认 68% 得到弱化文字。这样六个预设不需要各自再定一套次级色。
- `LauncherModel.carTextColor`：存盘/读取/复位三处都走 `textColor()` 归一化，
  存量配置（无此键）读出来是 0，行为与 C14 完全一致。
- `CarInfoView.paint()`：在 `refresh()` 末尾、`place()` 之前统一刷一遍 ——
  `greet/name` 用强色，`date/lunar/meta/sub` 用弱色，`clock.setInk(强色)`。
  每个 `tint()` 都是 `getCurrentTextColor() != color` 才 set：`refresh()` 在心跳里跑，
  这个比较让热路径退化成几次 int 比较。
- `CarClockView.setInk(int)` + `inkColor()`：时钟是自绘的，`Paint` 的颜色得自己取；
  `setInk` 变化时才 `invalidate()`，`configure()/configureGhost()` 都读 `inkColor()`。
  顺带这也修了此前时钟永远用 `R.color.text`、不跟主题走的问题。
- 设置页：驻车首页 → 「文字颜色」一行，六选一（跟随主题 / 纯白 / 浅灰 / 纯黑 / 天空蓝 / 香槟金）。
  没做取色器：`choiceDialog` 已有的单选形态够用，且任意 ARGB 在浅色壁纸上大概率是灾难；
  `carTextColorLabel()` 对非预设值仍返回 `自定义 #AARRGGBB`，将来要接取色器不用改读法。
- `Skin.c()` 对非调色板 id 原样返回，所以六个预设直接写 ARGB 常量即可，不需要新增 `colors.xml` 条目。

### 复盘

- **做错（本批唯一真 bug 的形态）**：C11 起这套拖拽我就写好了，自检也钉了 `dragRatio` 的夹持，
  却从没钉过「松手之后 model 里的值是不是手指停下的位置」。**纯函数测得再全，也替代不了
  一次"顺序"的检查** —— 这类 bug 不在任何单测的视野里，只在"先写后读还是先读后写"这一层。
  以后凡是"拖动/输入结束"的回调，先问一句：我读的位置，和我刚写的位置，谁覆盖谁？
- **做对**：把 `CarInfoView.savePos()` 拉出来当参照。同一个仓库里已经有两个写对的同类，
  说明这不是"难"，是"抄漏了"。
- **做对**：修 (b) 时没有只改 `sidePlan` 就收工，而是顺着问"那这列还会不会画出底板"
  → 发现 `glassLook` 一个开关管两件事 → 才拆出 `plate`。只改枚举会留下"透明但仍在占位的列"。
- **做对**：`tick()` 那个 `GONE` 不建纹理的坑是一次推演出来的（`ensureSurface` 在 `GONE` 下恒 null），
  不是真机撞出来的；注释写明了因果，避免下一批把它当冗余代码删掉。
- **修正（自检口径）**：写 `dimOf` 的越界断言时先按"夹回 100%"写，实测 `pct(500, 68)`
  返回的是**默认值 68** 而不是 100 —— `CarHomeCfg.pct` 对越界值一律按脏值回落。
  断言改成期望 173（=255×68%），标签写成「alpha 百分比越界按脏值回落 68%」。
  这是第二次在自检里踩"这个函数的容错策略是回落不是夹持"，已在断言标签里写死口径。

### (b) 的边界（写清楚，免得下批再问）

`sidePlan` 现在三态，`CARD` 只可能来自 `!wantsPip`。也就是说**用户一旦选了画中画，就再也回不到
氛围卡片**，除非去设置里改回来 —— 这是有意的：选了画中画的人要的是导航画面，不是一张写着
"导航没在跑"的卡。`CarHomePage` 的状态行文案同步区分了这两种"已显示"。

### 验证

`cd app && bash /tmp/tc/check.sh`：类型检查 134 文件 **0 错误**；纯 JVM 自检 18/18 全绿，
`CarHomeCheck` 160 → **170**（新增 `textColor` 4 项、`dimOf` 5 项、`sidePlan` 改口径 1 项）。
改动 13 个文件 **+235 / −71**：代码 9 个（`CarSideView` / `CarHomeCfg` / `LauncherModel` /
`CarInfoView` / `CarClockView` / `SettingsSectionActivity` / `CarHomePage` / `MirrorSlot` / `PipBoard`）
+ 自检 `CarHomeCheck` + 文档四处（本段、AI-GUIDE §3/§4.7/§10、FEATURE-MATRIX 表头与 C.18/C.23/C.24、
TODO P2-20 与末段验收）。

### 待真机（全部 🟡）

① 地图预览窗拖到页面任意位置松手必须停在原地，杀进程重进仍在原位（这条是本批的验收核心）；
② PIP 模式下杀掉导航 → 右侧**整列消失**、壁纸完整；再起导航 → 列自己回来并借到画面
（`tick()` 的可见性先行使能生效）；③ 设置里六种字色逐个看：强/弱两级层次是否够、
纯黑字在深色壁纸上是否可读（不可读属预期，但要在文档里说清这是用户自己的选择）；
④ C14 的遗留仍未裁决（`setDefaultBufferSize` / `setScalingMode` 是否被这台 ROM 认、
`PipBoard.fitSnapTransform` 的双缩形状）—— 与本批互不影响，继续挂在 TODO。

## 批次 C16 — 驻车页挂第三方小组件 + 音乐组件独立 + 组件文字重色（2026-10-27）

### 目标

用户三条（对着真机截图提的）：

1. 「壁纸桌面的那个组件管理为什么不在驻车页面显示？这个也要」—— 对应清单里一直挂 ⬜ 的
   **C.20 驻车页挂第三方 AppWidget**（批次 C12 有意后置的那一条）；
2. 「音乐组件修一下 不要和本地音乐组件弄在一起。要单独摘出来。弄好看一点，歌词封面，播放器，
   作者，歌名，什么都要显示出来。点击是进入播放器的画中画界面，不是什么本地音乐组件」；
3. 「所有组件文字不要用淡颜色 要用重的颜色，不然在壁纸上面显示不清楚」。

### (a) 驻车页挂第三方小组件（C.20 落地）

批次 C12 后置的理由写的是「得先和壁纸页共用一个 `AppWidgetHost`（`HOST_ID=0x5E59` 只能有一个主）」。
真做的时候发现这句话得改：**不是"只能有一个主"，而是"一个 host 只认自己 allocate 的 id"**。
两页共用一个 host，任何一次离页重建都会 `deleteAppWidgetId` 对方的组件 —— 用户看到的就是
"换个页回来组件没了"。所以本批**各开一套**：

- `CarHomePage` 新增第六层 `widgetLayer`（压在最上面）+ `AppWidgetHost(0x5E5A)`，
  记录存 `carWidgetsJson`；壁纸页那边一字不动（0x5E59 + `wallWidgetsJson`）。
- 编解码抽成纯函数 `WidgetStore`（`encode/decode`，格式与壁纸页内联的那份完全一致）：
  坏串 → 空表不抛、`id <= 0` 丢弃、缺 x/y 回落默认位、`s <= 0` → 1、重复 id 后者覆盖。
  抽出来不是为了复用，是为了**能自检** —— 这份 JSON 是"重启后组件还在原位"的唯一依据。
- 入口三处：空白长按 →「添加小组件…」；组件管理末行「添加小组件…（已挂 N 个）」；
  组件自己长按 →「重置大小 / 移除」。bind 授权回执由 `HomeActivity.onActivityResult`
  按页转发（`CarHomePage.REQ_BIND=0x5E02`）。
- 摆位走同一套 `BlockPlace`（8dp 边距、比例存档、`Drag` 拖动 + 长按菜单），
  `onSizeChanged` 与首帧后各 `refitWidget` 一次（壁纸页踩过的"首帧前 provider 尺寸拿不准"同因同法）。

### (b) 音乐组件：把本地曲库那一块整块摘掉

桌面原来有**两块**音乐相关的东西：`musBox`（M5 本地队列视角：本地库队列 + 点击进
`MusicActivity`）和 `playerBox`（S2 播放器块：封面/歌名/来源/歌词/时间/进度/控制）。
用户说的"弄在一起"就是这两块并排摆在同一张壁纸上的观感，而"点击进本地音乐组件"说的是 `musBox`。

处理是删，不是改：`musBox` 连同 `applyMus/refreshMusBlock/showRemoteMedia/ensureMusicScanned/
showMusMenu`、`Lyrics.addSink` 那段、组件管理里的「音乐块」一行、时钟块菜单里的「显示音乐块」
一并撤掉（本地曲库仍可从设置页进，那里本来就有一行入口）。桌面只剩一块 **音乐组件**：

- 数据源只有系统媒体会话（`MediaListenerService.snap` + `Lyrics`），不碰 `MusicService` 的队列；
- 封面圆角 12dp（`Skin.roundCorners`，和画布/预览窗同一套形状口径）；
- 歌名 22sp / 歌手 15sp / 歌词 16sp 走马灯 / 时间 13sp / 进度条 / ⏮⏯⏭；
- **点按 = `HomeActivity.openPlayingInPip()`**：取媒体会话里的包名（正在出声的那个 app），
  已在某个画中画槽就进那槽，否则占一个空槽，两槽都占着只提示、**绝不把别人的 app 踹下去**；
  没在放歌就提示「没有正在播放的音乐」。走到 `onOpenApp(pkg, slot)` 那条既有的路
  （落盘 + 切主页 + `showSingle` + 部署 + 焦点），不另写一套"进应用"的流程。
- 顺手修了一个一直没人看见的 bug：`refreshPlayerBlock` 从来不 `placeBlock`，
  只有改倍率时才摆位 —— 也就是说第一次打开组件时它永远落在左上角（0,0）。
  现在刷新时补一次 `placeBlock`（`BlockPlace.apply` 内部先比较后赋值，热路径无成本）。

### (c) 组件文字：只有两档，且都重

用户要的不是"再给我一个颜色开关"（C15 已经给了），而是**默认就得读得清**。
主题算出来的 `textDim` 是往 ground 混 45% 的灰，压在照片壁纸上等于没有：

- `Skin.compDim()`：把 `textDim` 再往正文拉 70%，只留一点点层次；alpha 一律 0xFF ——
  壁纸明暗不可控，靠透明换层次就是不可读的来源。
- 壁纸页 `tv()` 与 `applySkin()`、驻车页 `CarInfoView.line()` / `paint()` 全部改走它；
  **设置页那套灰阶不动**（那里有不透明底，层级还靠它）。
- 再加 `Skin.shadow()` 一层投影（亮壁纸白光、暗壁纸黑影），给同一批文字垫底 ——
  照片壁纸总有一块背景跟字同色，投影是最后一道保险。
- 驻车页自定义字色的弱化行从 `dimOf(base, 68)` 提到 `dimOf(base, 82)`。

### 复盘

- **做错（差点没发现的那种）**：`WidgetStore` 的 `encode` 一开始把 `arr.put(o)` 包在
  `catch (Throwable ignore)` 里，编译期对着 android.jar 完全正常，真机也正常 ——
  但自检跑在**仓库自己的 org.json 垫片**上，垫片的 `JSONArray` 没有 `put`，
  于是每一轮都静默返回 `"[]"`。**是自检把它逼出来的**：不是"修复了一个 bug"，
  而是"这个 throw 吞掉了一次 NoSuchMethodError，本来会在真机上表现为'摆完重启全丢'"。
  教训：`catch (Throwable)` 里至少要留一句日志，或者像这样让纯函数被自检直接打脸。
- **做错（顺序）**：本批先删 `musBox` 再想"点按该去哪"，中间有一版 `playerBox` 的 tap 是 `null`。
  正确顺序应该是先定"用户点它要发生什么"，再决定删哪块 —— 删除是不可逆动作，方向没定就删，
  删完还得回头补入口。
- **做对**：没有为了"共用一个 host"去改壁纸页。那句话本身是错的（不是唯一主，是 id 归属），
  而绕开错的约束比实现它便宜得多，也顺手把壁纸页的回归面压到零。
- **做对**：点按音乐卡没有新写一条"启动应用"的路，而是复用 `onOpenApp` ——
  那条路已经处理了落盘、切页、单应用模式、部署与焦点，抄一份就会漏掉其中两步。
- **做对（取舍写进代码）**：两个画中画槽都占着时只提示、不抢占。用户点的是"看播放器"，
  不是"把地图干掉"，这类破坏性动作不能替用户决定。
- **纪律复查（§4.9 六条）**：①摆位仍只存比例，小组件与七块同一口径；②热路径没有新增重算
  （`placeBlock` 先比较）；③松手先重摆再落盘（`Drag` 的 save 回调里 `ratiosOf` 读的是当前盒）；
  ④"删除"在小组件上就是真删（`deleteAppWidgetId`），不套显隐开关 —— 第三方组件没有"隐着保留"的意义；
  ⑤host 每页一套（新写进 §4.9 第 5 条）；⑥壁纸上的文字只两档 + 投影（§4.9 第 6 条）。
- **已知取舍**：恢复出厂把 `carWidgetsJson` 清成 `"[]"`，但没有 `deleteAppWidgetId`
  （`LauncherModel` 里没有 Context，也不该为了这个把 Activity 拉进来）——
  系统记账里会留几个孤儿 id，不占屏、不再现。与壁纸页同款行为，已写进 TODO。

### 验证

`cd app && bash /tmp/tc/check.sh`：类型检查 **136 文件 0 错误**；纯 JVM 自检 **19 项全绿**
（新增 `WidgetStoreCheck` 24 项：空/坏串、往返、坏条目、重复 id、越界不夹、非对象元素）。
`CarHomeCheck` 仍 170 项（本批没动 `CarHomeCfg` 的决策层）。

### 待真机（全部 🟡）

① 驻车页加组件：首次会弹系统 bind 授权页 → 回执必须落到驻车页并立刻出现（不是要点两次）；
② 两页各挂一份同一小组件，来回翻页 20 次都还在原位（这是 host 分开的唯一理由，必须验）；
③ 卸载组件所属 app 后重进 → 记录自动清、不崩、不留空壳；
④ 音乐卡：QQ音乐/网易云/落雪各放一首，封面、歌名、歌手、歌词、进度是否对；
点卡片是否进画中画并铺满播放器界面；两个槽都占着是否只提示；没放歌是否提示；
⑤ 高对比照片壁纸上看组件次级文字：应当明显比之前重（还嫌淡就把 `compDim` 的 0.30 调低）；
亮色主题下投影应翻成白光；
⑥ C14/C15 的遗留仍未裁决（`setDefaultBufferSize` / `setScalingMode` / `fitSnapTransform` 双缩）。

---

## 批次 C17（2026-10-27）桌面合并：壁纸页删除，组件并进驻车页

用户原话：「壁纸桌面和驻车页面两个其实保留这个驻车就行了。壁纸桌面删除掉，
然后把那几个重新绑定到驻车不行吗？不行你就重新写不行吗？」→ 追问「你觉得应该怎么办？」→「行 你做吧」。

### (a) 方案：搬层，不重写

先否掉了自己上一轮提的「镜像层 + 共享摆位」——用户一句「太复杂了」是对的：
镜像层要解决双 tick、双 host、位置同步、旋转偏移，四件事都是新的 bug 面。
真正便宜的路是**让原页面变成驻车页的一层**：

- `WallpaperPage` → `git mv` 成 `DeskBlocks`，类里那一千多行一行没重写；
- 它本来就不绑页面：只建 View、读 `model.wallXxx`、挂 `Drag`。挂到 `CarHomePage` 最上层即成立；
- **键名一个都不动**（`wallClockX/Y/Scale`、`wallWidgetsJson`…）⇒ 老用户摆位/显隐/字号零迁移；
- 因此 `HomeActivity` 里那几十处 `poster.*` 全部改指 `carPage`，页序也终于能写成常量。

### (b) 具体落点

`DeskBlocks` 新增三个面（都只为"当一层"服务）：

- `setActive(boolean)`：可见时才订阅 GPS/传感器、才跑播放器 1s 轮询；`onAttachedToWindow`
  只代表"树活着"，不再顺带开取数。离页顺带 `deselectWidget()`（选中框不该跨页留着）。
- `blankAt(x,y)`：手势起点的空白判定 —— 依次看小组件层与六块，任一命中就算控件的领地。
- `showManage()` / `showAddWidget()` 公开给宿主（弹窗仍住在本层，宿主只做入口）。

`CarHomePage`：

- 第六层从 C16 的 `widgetLayer` 换成 `desk`；C16 那套 `0x5E5A` / `carWidgetsJson` /
  `showAddWidget` / `attachWidget` / `refitWidget` / `persistWidgets` 整段删除 ——
  一个 `AppWidgetHost` 只认自己 allocate 的 id，桌面只剩一页，留两套只会让老用户的组件丢一份。
  保留的是带历史的那套 `0x5E59` + `wallWidgetsJson`（顺手把内联 JSON 换成 `WidgetStore`，
  那 24 项自检终于作用在真正跑着的代码上）。
- 空白长按 = 全桌面唯一编辑入口，「编辑桌面」五项：添加小组件 / 桌面组件…（DeskBlocks）/
  驻车页组件…（原四行）/ 复位驻车页摆位 / 操作提示。
- 转发 `tick / applySkin / syncBlocks / refreshGpsBlock / onActivityResult`，并新增
  `blankAt`（车身把手 → 预览窗 → 组件层三级排除）。

`HomeActivity`：

- 四页常量：`PAGE_NEG=0 / PAGE_CAR=1 / PAGE_MAIN=2 / PAGE_APPS=3`；`pageCar=-1`、
  `pageForBoot()`、`carHomeEnabled`/`carHomeBoot` 两个开关与设置里那两行一起删掉；
  开机固定落画中画主页。
- `skinSignature` 去掉 `|V`（页数不再可变）。
- 手势搬到驻车页（双指熄屏 / 上滑回主页），但加一道 `gsArmed`：`ACTION_DOWN` 时问
  `carPage.blankAt()`，起点压在块/预览窗/车身上这一串手势**整体不参与**，否则会和
  捏合缩放、拖块打架。
- 动态壁纸层改挂 `getWindow().getDecorView()`（原先借壁纸页的 root）。

`LauncherModel`：

- `wallClockEnabled` 默认改 `false`；老存档由 `load()` 里的一次性迁移关掉一次
  （标记写 prefs 的 `desk_merged`，不写 layout JSON —— 写 JSON 要等下一次 save 才生效，
  这中间用户手动打开时钟、再 load 又会被关一次）。
- 删 `carHomeEnabled` / `carHomeBoot` / `carWidgetsJson` 三个字段与它们的存读、复位项。

### 复盘

- **做对（最值钱的一条）**：没有按上一轮自己的方案做「镜像层」。用户否掉复杂度的时候，
  真正该问的是"为什么需要两层"，而不是"怎么让两层同步"。
- **做对**：搬层而不是重写 —— 所有历史修复（C12 的 Drag/BlockPlace、C15 的 `placeBox` 顺序、
  C16 的音乐卡与文字色）原样继承，回归面只剩"层与宿主的关系"这一处。
- **做对（取舍）**：小组件保留老 host。`0x5E5A` 是前一天才加的，删它没有用户损失；
  删 `0x5E59` 等于让升级用户的组件全消失。
- **做错（过程）**：先删了壁纸页的 `setOnClickListener`/`setOnLongClickListener` 才想到
  "空白长按归谁" —— 顺序应该是先定入口（宿主），再把它吃掉的手势撤掉。中途仓库有一段时间
  编译不过，这是搬层的必然代价，但可以更短路（先加宿主转发、一次性切引用，再删页）。
- **纪律复查（§4.9）**：①摆位仍只存比例；②热路径无新增重算（`syncBlocks` 全是先比较后赋值）；
  ③松手先重摆再落盘，没动；④"删除"仍是显隐开关（时钟块的默认值改了，机制没变）；
  ⑤host 收敛为一套（§4.9 第 5 条已改写）；⑥文字两级 + 投影不变。

### 验证

`cd app && bash /tmp/tc/check.sh`：类型检查 **136 文件 0 错误**；自检 **19 项全绿**
（`WidgetStoreCheck` 24 项仍在，且现在覆盖的是真正在跑的编解码）。

### 待真机

① 升级安装（保留数据）→ 驻车页只有一个时钟，老组件都在原位；
② 空白处双指下滑熄屏 / 上滑回主页生效，起点压在预览窗或组件上不生效；
③ 停在别的页时传感器/定位订阅确实摘掉，回来 1s 内恢复；
④ 空白长按只出一个菜单（不出现"被组件层吞掉"的情况）；
⑤ 小组件在合并后的页面里拖动/缩放/重启复原照旧。

## 批次 D1/D2（2026-10-27）导航卡空闲态改车速 + 右上卡片区四张卡

### 目标

用户两条并列的要求：

1. 「导航卡片不导航的时候就显示车速吧，不显示回家和公司了。」—— 双态的**空闲态换内容**，
   不是新增卡片；
2. 「多加几个可以选择的卡片你觉得能加哪些…比如图片相册之类的。」—— 把原先只装导航卡的
   右上区改成**卡片槽**，先上 相册 / 车况 / 行程 三张。

### 改了什么

**(a) `NavCard`：空闲态 = 车速（D1）**

- 两态语义不变（信息态 / 空闲态），空闲态内容从「🏠 回家 / 🏢 公司」换成
  **大字车速 + km/h + 右列**。取数口径与驻车页行车块严格同源：
  `ObdEngine.STATE.speedFromObd` 有效 → 用 OBD 真车速；否则 `LocationHelper.last()` 且
  `fresh()` → `getSpeed()*3.6`；两者都没有 → `--`（绝不编数字）。
  右列有 OBD 就给 `rpm / 水温`，没有就给 `OBD/GPS 车速` 来源提示。
- 刷新挂全局 `Heartbeat`（1s），定位走 `LocationHelper` 的**引用计数**：可见时 acquire、
  不可见 release —— 与驻车页共用同一路定位，不新增常驻唤醒源。
- 删除回家/公司整条链路（约 90 行）：`quickBtn` / `homeUri` / `launchNavHome` /
  `launchAmapAuto` / `setNavPkgProvider` 与它们背后的 `AUTO_WIDGET_GO_HOME` 广播、
  30010/30306 协议下发。连带删除只服务它的 `PipBoard.currentNavPkg`、
  `NAV_PKGS_FOR_HOME`、`AmapProtocolClient.pageJump/goToHomeOrCompany`。
- 显隐口径收敛成一个 `applyVisibility()`：`enabled`（设置开关）× `forcedHidden`（系统 PiP）
  × `suppressed`（卡片区正显示别的卡），三者任一为真整条 GONE 且停车速订阅。
  新增 `OnModeChange`（导航态翻转时通知宿主）与 `isNavigating()`。

**(b) `PipCardDeck`：一个位置四张卡（D2）**

- 新类挂在原 `navHost` 里（`PipBoard.attachNavCard` 本来就收任意 View），一次只显示一张。
  选中项落盘 `model.pipCard`（`PipCards.normalize` 洗过，老存档没有这个键 → `nav`，零迁移）。
- **导航优先**：`NavCard` 一进信息态就强制切回导航卡，结束后回到用户选的那张 ——
  导航信息永远压过相册。
- 长按任意卡 = 卡片区菜单：● 换卡 / 导入图片 / 清空相册 / 收起右上卡片区。
  收起仍然只是把 `navEnabled` 置 false（右列按老规矩让给画中画2），设置页开关照旧可加回。
- 取数随显隐：`StatusCard/TripCard/PhotoCard` 各自 `setActive`，离开即摘心跳/定位/轮播；
  系统 PiP 进入时 `setForcedHidden` 一并停掉。

**(c) 三张新卡**

| 类 | 数据 | 说明 |
|---|---|---|
| `StatusCard` | `ObdEngine.STATE` 四项 | 转速/水温/电压/油量 + 在线状态，只读快照，不新开轮询 |
| `TripCard` | `LocationHelper` tripKm/tripSeconds + `fuelPct` | 里程/时长/均速/油量；无定位权限给一行提示 |
| `PhotoCard` | `files/photos` | 系统 `ACTION_OPEN_DOCUMENT` 导入到私有目录（与壁纸同一套，零新权限）；可见时 5s 轮播、点击下一张；同一时刻只持一张位图，按目标宽度降采样 |

**(d) 纯逻辑与自检**

- `PipCards`（卡片 id / 列表 / 标签 / 归一）+ `PipCardsCheck` 29 项：未知 id 回落 nav、
  列表无重复、标签互不相同、`all()` 与 `DEFAULTS` 同序。
- `LauncherModel.pipCard`：`pip_card` 键，save/load/reset 三处齐全。

**(e) 连带**

- 设置页「导航信息卡片」文案改为「右上卡片区」，说明补上四张卡与相册导入路径。

### 复盘

- **做对**：卡片槽没有新建布局，只是换了 `navHost` 里装的东西 —— 这正是上一轮调研里
  「两 app + 一卡片」成本最低的理由，落地时兑现了。
- **做对**：车速取数与驻车页共用 `ObdEngine`/`LocationHelper`，没有第二套定位/轮询；
  1s 刷新并入 `Heartbeat`，没有新增定时器。
- **做错（中途纠正）**：`NavCard` 原来自带长按弹窗（移除卡片），卡片槽又需要长按换卡 ——
  两个弹窗会打架。改成**长按只归 `PipCardDeck`**，`NavCard` 的 `OnRemoveListener` 整段删除。
- **做错（中途纠正）**：`PhotoCard` 构造时就解码第一张图 —— 用户选了导航卡也白解一张，
  改成构造只清点、可见才解码。
- **取舍**：相册没有去读系统相册（`MANAGE_EXTERNAL_STORAGE` 在 manifest 里声明了，但全项目
  没有 `ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION` 的运行时入口，真机上大概率没授权）。
  走壁纸同款的「选图 → 拷私有目录」，真机已验证过的路径，风险最低。
- **纪律复查（§4.9）**：①卡片区不引入新的摆位存档（只一个选中 id）；②热路径全 setText，
  解码只在换图时；③删除功能（回家/公司）连协议方法一起删，没留死代码；④相册卡内存单张，
  离卡停轮播；⑤`navHost` 仍是唯一宿主，`applyNavPresence` 逻辑一字未改。

### 验证

`cd app && bash /tmp/tc/check.sh`：类型检查 **142 文件 0 错误**；自检 **20 项全绿**
（新增 `PipCardsCheck` 29 项）。

### 待真机（全部 🟡）

① 高德导航开始 → 卡片自动切到引导信息；结束 30s → 回到用户选的那张（选了相册就回相册）；
② OBD 未接线时车速走 GPS，两样都没有显示 `--`，不跳数字；
③ 相册导入（这台车机的选图器是否可用）→ 5s 轮播 → 重启后仍是同一张/同一序号；
④ 长按任意卡只弹一个菜单；「收起卡片区」后画中画2 上移占位，设置里能加回；
⑤ 停在车况/行程/相册卡时，切到别的页后心跳与定位订阅确实停掉（dumpsys 或日志核对）。

## 批次 D3（2026-10-27）卡片区补设置入口

### 目标

用户：「设置里面有卡片添加的选项吗？没有找到」—— D2 只做了长按卡片换卡，设置页里
只有一个总开关，等于把功能藏在了手势里。

### 改了什么

- 设置 → 系统，`右上卡片区` 开关下面补三行：
  - **卡片区显示哪张卡**：单选对话框（导航/车速、车况仪表、本次行程、相册），
    写的是同一个 `model.pipCard`，和长按卡片等价；
  - **相册卡 · 导入图片**：系统选图器 → `PhotoCard.importTo`（拷贝逻辑从实例方法
    提成静态，设置页与卡片共用一处口径），后台线程落盘；
  - **相册卡 · 清空**：确认后删除 `files/photos` 下全部图片。
- `PhotoCard.countOf()` 给设置页显示张数；`refreshIfActive()` + `PipCardDeck.onResume`
  让「在设置页导入完回桌面」立刻看到新图（卡片本来 active 时 setActive(true) 会早退）。

### 复盘

- 做错：D2 把换卡只做成手势，没有给设置入口 —— 用户找不到就是没做。惯例应该是
  「手势 + 设置各一条路」，两边写同一个持久字段。
- 做对：导入逻辑提成静态后只有一份，设置页和卡片不会各拷一份流式代码。

## 批次 E1/E2（2026-10-27）授权体系：服务端 + 端侧判定

### 目标

用户：「加应用体验时长还有激活一年或者永久的激活码，和用 git 存放激活数据，另外弄一个仓库放
激活码和激活数据」，后续把参数敲定：试用 3 天一天一验、离线提醒、永久放宽到一月一验、
需要离线应急长码、要一个单独的管理 APK、在线验证为主、仓库转私密。

### 改了什么

**(a) 契约先行**：`docs/LICENSE-PLAN.md` 一次写死策略表、标识定义、API 信封与端点、
D1 schema、应急码格式、密钥边界。服务端（JS）、端侧（Java）、签发脚本（Python）三方
只认这一份，谁改字段必须同步改它。

**(b) 服务端 `license/`**：Cloudflare Worker（`src/index.js`，1100 行）+ D1 schema +
`wrangler.toml` + 工具脚本（`gen-keys.sh` / `mint.py` / `emg.py` / `verify.py` / `export.py`）
+ `selftest.mjs`（29 条断言）+ 部署手册与上线清单。管理端鉴权是 `Bearer ADMIN_TOKEN`（脚本）
或 `pw`（管理 APK），同 IP 错 5 次锁 15 分钟，**Cloudflare 令牌绝不进 APK**。

**(c) 端侧三类**：
- `LicenseState`：间隔 / 宽限 / 到期 / 回拨 / 裁决 / 码清洗 / Base32，全纯函数；
- `Emg`：应急码载荷拼法、解析、`SHA256withECDSA` 验签；
- `License`：指纹（ANDROID_ID + Build 字段，不含位置电话应用列表）、prefs 缓存、
  HttpURLConnection（6s/8s 超时、单线程 + 主线程回调）、`degraded()` 与软降级文案。

**(d) 接线**：`PipBoard.deploySlot` 未激活不建屏；`PipCardDeck.apply` 未激活连导航卡
一起收起；`HomeActivity.applyLicenseGate()` 一处收口（OBD 停刷新 + 卡片区重算 + 到点才验证，
验证完把增强层补回来）；首次回桌面谈一次条款。设置新增「授权」分区：状态、立即验证、
输入激活码、粘贴应急码、设备指纹（点击复制）、条款、服务器地址（调试）。

### 复盘

- **Ed25519 改 P-256**：讨论时定的 Ed25519，落地前发现 `Signature.getInstance("Ed25519")`
  要 API 33，本项目 minSdk 29 且车机 ROM 参差。授权路径不能依赖设备，改成
  `SHA256withECDSA`（API 1 就有），签名 71B DER、应急码约 190 字符 —— 反正它是粘贴的。
- **KV 改 D1**：管理端要求「谁离线 / 试用剩余 / 按状态筛选」，KV 无条件查询且最长 60s
  最终一致，管理界面会读脏。D1 强一致 + 随便查，这个量级碰不到免费额度。
- **应急码必须能被撤销**：初版服务端只在 `active` 分支给应急码记账 —— 恰恰是「服务器查无
  授权」时才用应急码，永远记不到账；端侧 `decide()` 也可能让应急窗口盖住撤销。改成：
  记账移到裁决之前 + 响应带 `emgStatus` + 端侧见 `revoked` 就清本地窗口 + `revoked/blacklist`
  是**强否决**（应急码救不了）。否则应急码就是一个撤不掉的后门。
- **失败关闭**：`LicenseState.serverVerdict()` 对不认识的裁决词一律按 revoked，
  绝不"未知 = 放行"；`decide()` 里服务端答了就把 `lastOkAt` 重置，防止长期离线拿旧值装新。
- **同步接口绝不打网络**：`degraded()` 只读缓存。它站在布屏路径上，阻塞一下就是黑屏级事故。
- **`ENFORCED=false` 先只算不锁**：服务端还没上线就锁，等于把所有装机用户的画中画当场删掉。
  判定与状态全部计算并显示，锁的动作留到 E4 翻转常量。这一步是"功能做完了但先不生效"，
  跟没做不一样：真机可以先验一遍状态显示对不对，再开锁。
- **条款文本只留一份**：本来 HomeActivity 弹窗与设置页各写了一遍，收敛到 `License.TERMS`。
  法务口径两处不同版本迟早出事。

### 验证

- 全量 typecheck 146 个文件 0 错误；自检 21 项全绿，新增 `LicenseCheck` 161 项
  （策略表 13、到期与节奏 12、裁决与文案 35、码清洗 21、Base32 20、应急码 40、验签全回路 20，
  含 RFC 4648 官方向量与 Python 侧逐字节对拍的载荷串）；`node license/selftest.mjs` 29 条断言全过。
- 验签回路用**运行时临时生成的 P-256 密钥**做签发→整条码→解析→验签，生产私钥从不进沙箱。

### 待真机 / 待线上（🟡）

1. 装 E2 包后设置 → 授权：状态行应显示"未激活 · 联网后自动开始 3 天试用"，指纹 16 位稳定
   （重启、切页都不变）。
2. Worker 部署完成后：`/health` 有响应 → `mint.py` 发一条测试码 → 真机 activate 成功、
   verify 返回 active、断网重启走宽限。
3. 应急码：`emg.py` 生成 → 设置页粘贴 → 显示"应急授权生效中"，并且服务端 emg 表出现 used + usedBy。
4. 撤销链路：管理端 revoke 一条码 → 该设备下一次 verify 立即降级（不能靠离线续命）。
5. 翻转 `ENFORCED=true` 之前，先把 1~4 全验完。

## 2026-10-27 批次 E2 部署复盘（Cloudflare 上线）

### 做了什么

- D1 `seagull-license`（APAC）建库并执行全部 17 条 schema；Worker `seagull-license`
  上传（`SEAGULL_LIC` 绑定 + `LICENSE_VERSION`），`ADMIN_TOKEN` 写成 secret。
- `lic.caogenfunan.me` 绑为 Worker custom domain；workers.dev 子域为脚本单独打开
  （默认是 `enabled:false`，不开就一直是 `error code: 1042`）。
- 端到端实测：`/health`、`/api/trial`（3 天，重复调用不续期）、`/api/verify`、
  `/api/admin/stats`。测试设备与事件行事后从 D1 清掉，`health.devices` 归零。
- 管理密码用新加的 `admin/setpw` 设定。

### 三个坑（都记进 LICENSE-PLAN §10 了）

1. **`/api/admin/setup` 是单向门**：设过就不能改。加 `setpw`，只认 `ADMIN_TOKEN`。
   这也顺手堵了「公开仓库里写着 setup 路径，路人抢注」的风险。
2. **workers.dev 默认关闭**：`GET /accounts/<a>/workers/scripts/<s>/subdomain` 返回
   `enabled:false`，此时所有路径都是 `error code: 1042`。不是代码问题，是没开。
3. **自定义域被 Cloudflare 托管质询**：`cf-mitigated: challenge` + 403 HTML，
   换 UA / HTTP1.1 / JSON Accept 全一样。免费版 Bot Fight Mode 不吃 WAF skip 规则
   （`products=[bic,securityLevel,...]` 建成功了但不生效），而令牌没有 Zone Settings:Edit
   权限，`security_level` 改不动。**所以端侧改成主域→备域自动切换**：拿到非 JSON
   （HTML 质询页）就换 workers.dev，两个都失败才算本次离线。

### 结论

授权判定与网络**解耦**——这是这套系统最重要的性质。主域打不通不影响试用、激活、
宽限期和应急码，只影响「服务器能不能及时看到这台机器」。要彻底消掉质询，只剩
控制台两种操作（关 Bot Fight Mode / Security Level 调 Essentially Off），
后者影响整个 `caogenfunan.me`，不擅自改。

## 2026-10-27 批次 E3：授权管理 APK

### 目标

作者要能在一个界面上看清「谁在用、谁离线、谁试用快到期」，并且当场发码/撤码/换绑。
用户原话：「管理授权的apk做了吗？」「一次性把剩下能做的都做完，然后生成管理端apk，
最后给我下载链接，和告诉我怎么用。」

### 改了什么

- 新工程 `admin/`（包名 `com.seagull.licadmin`，与桌面端**同签名不同包**，可共存）：
  - `Api.java`：只认「服务器地址 + 管理员密码」，主域被质询就退 workers.dev；
    **没有任何 Cloudflare 令牌/R2 凭证**。
  - `AdminActivity.java`：单 Activity 两态（登录页 / 工作台）。界面全代码搭建，
    工程里没有 `res/`，也就不需要 R 类 —— 这是本工程能塞进纯命令行构建的关键。
  - `Fmt.java`：纯文本规整（服务器地址、剩余天数、最近在线、离线天数、码分组），
    无 android 依赖，`admin/selfcheck/run.sh` 59 项断言在 JVM 上跑。
- `admin/build.sh`：照 `app/build.sh` 压缩成 6 步（链接 manifest / javac / d8 / 组包 /
  zipalign / 签名），复用同一把 keystore。
- CI：同一个 `build` job 里多一步「编译管理端 APK」，release 资产变成两个：
  `SeagullLauncher.apk` + `SeagullLicAdmin.apk`（tag 仍是 `v1.0.<短哈希>`）。

### 复盘

- **一个 Activity + 代码搭界面**是这类「自用小工具」的最优解：不用维护 res/、
  不用 R 类、不用 layout 文件，构建链路和桌面端共用一套。
- **`Fmt` 单独成类**的价值：所有「剩 0 天 / 已过期 / 永久」的口径只在这一处，
  管理端和设备端说的是同一句话，不会出现后台显示「剩 1 天」而桌面已经锁了。
- **退备逻辑要和端侧一致**：主域被 Cloudflare 质询时，管理端也是一样的 HTML 403，
  所以 `Api` 里复制了同一套「拿到非 JSON 就换地址」。两边要求一致，收益才一致。
- **管理员密码仍可能被抢注**：`/api/admin/setup` 无需鉴权，公开仓库里路径是明写的，
  上线后必须第一时间设密码（本次部署已设），之后只能靠 `setpw`（只认 ADMIN_TOKEN）改。
- 管理端没做「按时间排序 / 分页翻页」：自用规模（几十台）用 `limit=200` 一次拉完更省事，
  等台账过千再补。

### 补一次（首包版本号踩坑）

首个管理端包 `versionName` 落在 `1.0`，不是 `1.0.<短哈希>`：`admin/AndroidManifest.xml`
里写了 `android:versionCode/versionName`，`aapt2 link --version-name` **只补空缺、不改已有值**。
桌面端的 manifest 从来没写过这两个属性，所以那条路一直没暴露这个问题。
改法：manifest 不写版本号，全部交给 build.sh 注入。

## 2026-10-27 应急公钥落地（E2 收尾 → E4 前置）

作者在自己机器上跑了 `license/tools/gen-keys.sh`，把 SPKI 公钥贴了回来。
私钥留在那台机器上，沙箱里没有、仓库里也没有 —— 这条边界守住了，应急码才不是自造的。

- 公钥放进 `Emg.PUBLIC_KEY_SPKI`，`License.EMG_PUBLIC_KEY` 改成引用它：
  **只此一份**，而且放在纯 Java 类里，自检才能在 JVM 上直接读。
- 顺手把验签里的「解码 + KeyFactory」抽成 `Emg.keyOf()`，`verify()` 和
  `hasPublicKey()` 共用一条路径 —— 少一处复制就少一处能悄悄写错的地方。
- 新增 `LicenseCheck.productionKey`（11 项）：长度 91、SPKI 头 `30 59 30 13`、
  两条 OID（id-ecPublicKey / prime256v1）、**指纹钉死**（写进文档，换钥匙必须同步改），
  以及一条真正有用的断言 —— **临时密钥签出来的码用生产公钥必须验不过**。
- 作者贴的那个 `SHA2-256(stdin)` 指纹与 `SHA-256(DER)` 对不上，因为他那条命令哈希的是
  别的字节流。指纹只用于人工核对，嵌入是按值的，不影响正确性；文档里记的是 DER 版本，
  以后比对就用这个。

## 2026-10-27 批次 E4：端侧强制生效 + 激活语义修正

### 目标

用户：「已经失效的，我从新下发激活码激活，联网状态直接就可以启用才对吧？」——
先把这句确认成代码行为，再把 `ENFORCED` 翻上去。顺带查清激活路径上还有哪些
「看起来能用、实际不对」的地方。

### 改了什么

- 服务端新增 `planActivate(device, codeRow, fp, now)`：把「这次激活到底该怎么处理」
  从 IO 里拆出来，变成可测的纯函数。四种动作：
  `noop`（同机同码，保留原 `expiresAt`）、`bind`（首次绑定，不扣配额）、
  `rebind`（换机，扣一次配额并交回旧指纹）、`INVALID_CODE` / `CODE_REVOKED` /
  `REBIND_LIMIT`（拒绝）。
- `handleActivate` 改为围绕它写：`noop` 不再重置到期时间；换绑时把旧设备
  `code=NULL, status='expired', expires_at=now-1`（一台码只能亮一台机器）；
  设备行的 `rebinds_used` 用 `COALESCE(rebinds_used,0)+deviceMoved`，
  「换码」不算换设备。
- `selftest.mjs` 改成 `import` 真函数（之前是复制了一份在测试里，测的是副本），
  新增 9 个 `planActivate` 场景 → 53 条断言全绿。
- 端侧：`LicenseState.ENFORCED=true`；降级时画中画不建屏、改为显式提示
  「授权未激活 / 设置 → 授权」；`Emg` 生产公钥随此版生效。

### 复盘

- **三个缺陷同源**：`handleActivate` 里「先判 `CODE_BOUND` 再判换绑」的顺序，
  导致换绑分支永远走不到；配额扣减写在设备行上，于是首绑也扣；`noop` 复用了
  `expiresAt = now + days`，于是重贴等于免费续期。三处都只在「换机/重贴」这种
  真实会发生的路径上暴露，点一下按钮看不出来。教训：**把决策折成纯函数**，
  用表驱动把每条路径都摆出来，比在 IO 里打补丁可靠得多。
- **`CODE_BOUND` 这种「看起来更安全」的判断最危险**：它让自助换绑彻底不可用，
  用户只能找作者手动解绑，而这正是设计里要避免的单点。
- **翻转 `ENFORCED` 前先验证「救得回来」**：实测撤销 → 发新码 → `verdict: active`
  → `rebindsUsed: 0`，联网即时恢复。翻转的代价是「降级机器救不回旧包」，
  但只要能发新码恢复，这个代价可接受。
- **`lastOkAt=0` 的取舍**：新装未激活时本地没有成功记录，按「没验过」处理，
  直接降级 —— 不会出现「装了就永久白用」。

## 2026-10-27 事故：设备端激活一律「缺少设备指纹或激活码」

### 现场

E4 出包后作者在车机上输入管理端刚发的码，设备弹「缺少设备指纹或激活码」。
同一台机器的 3 天试用（首启自动开始）一直正常，服务端台账里也有这台设备。

### 根因

`License.base()` 把结尾的 `}` 写死了：

```java
return "{\"fp\":\"" + esc(...) + ... + "\"}";      // 已经闭合
```

调用方又在它后面接 `,"code":"…"`，拼出来是

```text
{"fp":"…","hw":"…"},"code":"MF82SQGF2C9G"        ← 不是合法 JSON
```

Worker 用 `request.json().catch(() => ({}))`，解析失败就把请求体当空对象，
`handleActivate` 里 `if (!fp || !code)` 立刻命中，回 `MISSING_PARAMS`
「缺少设备指纹或激活码」。

这解释了为什么只有两类请求看起来「坏得很奇怪」：

- **首启试用不带码**，`base()` 单独就是合法 JSON → 一直正常，台账里也有设备；
- **激活、带码验证**要往后接字段 → 一律解析失败 → 全被判「缺参数」。

这条 bug 从 E1 就存在，之前所有激活验证都是 curl 手写 JSON 测的，
**端侧真实请求从未带码跑过**。教训比 bug 本身更值钱。

### 改了什么

- 请求体拼装收进 `LicenseState.deviceJson(fp, app, api, hw, code, emgId)`：
  一处开括号、一处闭括号，可选字段内部追加；`esc` 一并搬过去（纯 Java，可自检）。
- `License.body()` 只剩取版本号/机型/指纹，不再手写 JSON。
- 新增 `LicenseCheck.bodyJson()`（10 项）：无码/带码请求体逐字比对、
  空串不写键、最后一个字符必须是 `}`、**不允许出现 `},`**（正是事故形态）、
  引号/反斜杠/控制字符转义。→ 182 项全绿。

### 复盘

- **`.catch(() => ({}))` 把客户端 bug 伪装成了「参数没传」**：服务端应该对不可解析的
  请求体直接回 `BAD_JSON`，否则错误信息会一直指向错误的方向。这次没改服务端
  （沙箱里没有 Cloudflare 令牌，不能部署，改了就是仓库与线上不一致），
  记在这里，下次带令牌时先做。
- **端到端只有 curl 等于没测**：curl 手写的 JSON 天然合法，恰好绕开了唯一的失败点。
  自检现在钉的是「请求体的字符串形状」，因为这一层没有 Android 依赖，
  是纯逻辑里最靠外、也最容易被忽略的一段。
- **试用跑通不代表激活能跑通**：两条路共用 `base()`，但只有一条在不带码时成立。
  验一条链路要连着验另一条。

## 2026-10-27 批次 E5/E6：档位与宽限重定、心跳与提醒、直接授权与停用

作者三条要求：①客户端全自动联网验证，三天试用一天一验，验不到提醒，到期宽限 3 天
再不用就停；月卡七天一验宽限七天，年卡宽限一个月，永久一个月一验；②管理端长按设备
能直接授权（7 天/1 月/1 年/永久）、能撤销、撤销联网即失效；③时间按时间戳走，
不要在后台停表。另：调试用的服务器地址行**保留**，启动验证**保留**。

### 功能 1：档位与宽限重定（合规于作者口径）

- 档位从 3 个变 5 个：`trial / week / month / year / perm`，时长 3/7/30/365/∞。
- 验证间隔：试用与七天 24h，月卡与年卡 7 天，永久 30 天。
- **宽限改为从「到期时刻」起算**（3/3/7/30/30 天），不再从「上次成功验证」起算。
- 新增 `cutoff / passedCutoff / graceLeft`，判定只看绝对时间戳。
- 复盘：把宽限挂在"上次验证"上是实现视角，用户问的是"我到期后还能用几天"。
  改成到期起算后，端侧少了一个隐含状态，用户也能自己算。
  代价写进文档：长期离线的机器也能顶满宽限——但离线机器本来就拦不住，撤销仍是一票否决。
  这次顺带发现 `offlineVerdict` 只算了到期与宽限、没把缓存的 revoked 传进去，
  **撤销过的机器断一次网就能复活**；已把 cached verdict 一并入参，自检里钉住。

### 功能 2：时间戳与心跳

- `now()` 本来就是墙上时钟 + 服务器偏移，退后台/杀进程都不停表；这次把它写进文档，
  并把判定全部改成绝对时间比较。
- 新增心跳 `HEARTBEAT_SEC = 1h`：前台、距上次成功验证超过一小时就静默再验一次。
- 复盘：没有心跳，「撤销」在年卡上最长要等 7 天，作者说的"当时就失效"根本做不到。
  心跳是唯一能同时满足"低流量"和"及时撤销"的办法；代价是每小时一次请求，
  几十台的量对 Worker 免费额度毫无压力。

### 功能 3：提醒弹窗

- `License.startupReminder()`：到期或欠验证时给一句话，`REMIND_GAP_SEC = 1 天` 本地节流。
- 首页回桌面时弹一次，带「去授权」直达设置页；**与授权条款弹窗互斥**，不抢同一屏。
- 复盘：节流必须放在状态层而不是 UI——断网时每次回桌面都会走到那条路径，
  放 UI 就是弹窗刷屏。

### 功能 4：服务端档位 / 停用 / 直接授权

- `daysFor(kind)` 单点定义档位天数，`planActivate` 在 `codes.days` 为空时按档位兜底。
- `adjudicate` 新增 `paused`：**可恢复的否决**，优先级 `blacklist > revoked > paused > expired > active`。
- 新增管理动作：`grant`（直接授权，当场生成一张绑好这台机器的内部码）、
  `pause` / `resume`（停用/恢复，码不动）。
- 复盘：直接授权**也生成一张码**，而不是给设备打一个"无码授权"标记——
  这样撤销、解绑、换绑、台账全走同一条路径，不会多出一类要单独照顾的状态。
  已知副作用：直接授权会覆盖设备上的旧码，旧码行仍保持原绑定（不会自动作废），
  换档位时建议先撤销旧码。

### 功能 5：管理端长按与菜单

- 设备列表支持**长按**直接打开详情（作者在车上单手用）。
- 详情菜单新增「直接授权…」（7 天 / 一个月 / 一年 / 永久）、「停用这台 / 恢复这台」。
- 复盘：停用做成与撤销并列的独立动作，是因为撤销不可恢复、误点代价太大；
  停用随时能开回来。菜单里把「直接授权…」放第一项，是因为它是最常用的正向操作。

### 总体复盘

- 这批改的是**承诺**（几天宽限）和**权限边界**（谁能停谁），所以每一条都先写进
  `LicenseState` 的纯函数与自检，再让 UI 去读——UI 只允许"显示"，不允许"决定"。
- 两个自检数量：`LicenseCheck` 172 → 217 项，`selftest.mjs` 53 → 68 条，`AdminCheck` 59 → 67 项。
- 遗留：Worker 代码已改完但**沙箱里没有 Cloudflare 令牌，本次未能部署**。
  在部署之前，线上仍只认 year/perm，也没有 grant/pause —— 端侧代码是前向兼容的。

## 2026-10-27 补：联系方式进提醒与设置

- 把 `QQ 群 95155696 / 作者 QQ 37886842` 收进 `LicenseState.CONTACT_*`（纯 Java，可自检），
  `License.CONTACT_*` 直接引用，**只此一份**。
- 三处露头：①启动提醒弹窗正文末尾；②设置 → 授权第一屏的「联系方式」行（点了弹窗并复制到剪贴板）；
  ③激活失败/未激活结果的弹窗末尾（用户最需要找人的时刻）。
- 自检补 3 项（号码必须是纯数字、文案里两个号都在），`LicenseCheck` 220 项。
- 复盘：号码这种「到处贴一遍」的信息最怕改一处漏一处，因此不写在三处 UI 里，而是写进纯逻辑常量，
  由自检保证两个号都在文案里。

## 2026-10-27 部署 E6（week/month + grant/pause/resume 上线）

### 做了什么

- 用账号 API 令牌把 `license/src/index.js` 直传到 `seagull-license`：
  `PUT /accounts/<acc>/workers/scripts/seagull-license`，`multipart` 里带
  `metadata`（`main_module=index.js`、D1 绑定 `SEAGULL_LIC`、`LICENSE_VERSION=E6-2026-10-27`）
  和模块源码；`ADMIN_TOKEN` 是独立 secret，覆盖部署不会丢。
- `license/wrangler.toml` 补上真实 `database_id` 与版本号，以后 `wrangler deploy` 直接可用。

### 实测（线上，workers.dev）

| 场景 | 结果 |
|---|---|
| `issue {kind:"week"}` | `V3V5-6YJS-N26A`，days=7 |
| 该码激活新设备 | `active, kind=week, expiresAt=now+7d, rebindsUsed=0` |
| `pause` + `verify` | 返回 `paused`（可恢复的否决） |
| `resume` + `verify` | 回到 `active` |
| `grant {kind:"month"}` | 当场生成码并绑定，`verify` = `active, month, +30d` |
| 同设备再 `grant perm` | 覆盖为 `perm, expiresAt=0, remaining=-1` |

测试设备/事件行已从 D1 删除；线上现在仍是 1 台真实设备。

### 复盘

- **部署不需要 wrangler**：Worker 是 ES module，`multipart` + `main_module` 就够了。
  沙箱里装 wrangler 反而更慢，而且它要读配置文件、可能顺手改 `compatibility_date`。
- **secret 与脚本是两类资源**：覆盖脚本不会清掉 `ADMIN_TOKEN`，否则每次部署都要重设密码，
  这类"部署一次就锁死后台"的坑很容易忽略，所以在文档里点明。
- **令牌权限只要两样**：Workers Scripts:Edit + D1:Edit（本次实测 D1 只读+写 Query 都通）。
  令牌用完应当立刻在控制台吊销——它现在贴在聊天记录里，已经不是秘密了。

## 2026-10-27 授权策略「可见化」补强（回应：功能没加进去）

### 问题

用户装上 APK 后认为上一轮只加了联系方式。核对后确认：档位/宽限/心跳/直接授权/停用都在
代码与 APK 里（DEX 逐串命中），但**界面上几乎看不见**——都藏在行为里：

- 档位名只在持有该档位时才出现，且只在状态行末尾；
- 到期时间、下次验证间隔、宽限剩余、心跳周期，设置页一个字都没写；
- 管理端长按与点按打开同一个详情弹窗，作者长按了也看不出「长按有独立能力」。

### 改动

- 设置 → 授权第一屏新增四行只读状态（`actionRow(..., null)`）：
  「授权档位」「有效期至（yyyy-MM-dd HH:mm + 剩余）」「自动联网验证（全量间隔 + 心跳 +
  上次成功）」「离线宽限（还剩，仅宽限期内出现）」。全部走 `LicenseState` 纯函数，不新增判定。
- 管理端长按改成**快捷操作弹窗**：直接授权 / 停用或恢复 / 查看详情；点按仍是详情。
  列表上方加一行提示「点设备看详情 · 长按直接授权 / 停用 / 恢复」。
- 自检不动逻辑，仅界面接线：220 / 68 / 67 仍全绿。

### 复盘

- **「功能做了」和「用户能看见」是两件事**：策略类功能尤其如此，它有价值的那一刻（断网、
  到期、被撤销）用户不在界面上。第一屏必须有一块静态的「我现在是什么档位、还剩多久、
  多久验一次」，否则再正确的策略也会被当成没做。
- 长按如果和点按同效，就等于没做长按。交互入口必须给出**不同的结果**，并在列表上留一句提示，
  否则发现不了。

## 2026-10-27 E7：服务端请求体严格化（BAD_JSON），补上事故留下的那条错误路径

### 为什么现在做

`License.base()` 那次事故的根因有两半：客户端拼坏了 JSON（已修，`deviceJson` 收口 + 自检钉形状），
以及服务端 `request.json().catch(() => ({}))` 把坏格式吞成空对象（当时记在 TODO 里等令牌）。
只修前半的话，下一次任何客户端拼包 bug 仍然会以「缺少设备指纹或激活码」的面目出现——
这条掩盖路径本身是个 bug，不该长期留在生产里。

### 改动（纯服务端，不动端侧，不需要重新出包）

- 新增 `readBody(request)`：
  - 合法对象 → `{body}`；
  - 解析失败 / 数组 / 字面量 `null` → `{err: BAD_JSON}`（400，文案直说「不是合法 JSON」）；
  - **空请求体仍算 `{}`**：那是「没传参数」，交给各自校验回 `MISSING_*`。
    「没传」和「传坏了」必须是两个错误码，否则又变成新的掩盖。
- 两处 `request.json().catch(() => ({}))`（公共端点、管理端点）全部换掉，坏包在鉴权之前就被拒。
- 端侧不需要改：`applyJson` 对未知 `err` 本来就不改判，`BAD_JSON` 自然落到「不动已有授权」这一支。
- `selftest.mjs` 新增 10 条断言（含 2026-10-27 事故的真实形状 `{"fp":"FP1"},"code":…}`），
  总数 68 → 78；`readBody` 是导出函数，测试打的是真实现。

### 线上实测（workers.dev，`LICENSE_VERSION=E7-2026-10-27`）

| 请求 | 结果 |
|---|---|
| `POST /api/verify` 带提前闭合的对象 | `{"ok":false,"err":"BAD_JSON",…}`（以前是 MISSING_FP） |
| 同端点空请求体 | `{"ok":false,"err":"MISSING_FP","msg":"缺少设备指纹"}` |
| 同端点合法请求（真机指纹） | `active / year / remaining=31531232`，授权未受影响 |
| `POST /api/admin/devices` 带 `not json` | `BAD_JSON`（坏包在密码校验之前就挡掉） |
| `GET /health` | `devices:1, codes:2`（生产数据没动） |

### 复盘

- **修 bug 要连「为什么这个 bug 难发现」一起修**：客户端拼包是这次的原因，错误码含糊是这次没
  被立刻看穿的原因。少修后者，下次换个形式还会再来。
- **严格化只能往「更早报错」方向做，不能往「改判」方向做**：新错误码必须落在端侧「不改判」的分支里，
  否则服务端一次收紧就会把已付费的机器打成降级。上线前专门确认了这条。
- **部署保持 `compatibility_date` 原值**（2024-12-01），`ADMIN_TOKEN` 是 secret、覆盖脚本不会丢；
  改这两项任何一项都可能让管理端当场登不进去。

## 2026-10-27 批次 E8：前台心跳真正接线（并把周期从 1 小时压到 10 分钟）

### 发现的问题

写 E5/E6 时把「撤销最长 1 小时落地」当作已完成，但只看常量、没看触发点：`License.refresh`
全仓只有一个调用点，在 `applyLicenseGate()` 里，而它只在 `onResume` 走一次。车机桌面是
launcher —— 它可以连续几个小时停在同一页，`onResume` 根本不会再来第二次。结果：

- 作者点「撤销 / 停用 / 直接授权」，设备可能几天都不核对（除非用户手动进设置点「立即验证」）；
- 「当时联网当时就失效」这句承诺在生产上是空的。

心跳常量存在、判定函数存在、自检也绿 —— 唯独没人调用它。**策略类的东西，触发点和公式同等重要。**

### 改动

- `LicenseState.pingDue(now, lastPingAt)`（纯函数）：距上次**发起**超过 `HEARTBEAT_SEC` 才打。
  用发起时间而不是成功时间做节流，是因为断网时 `lastOkAt` 不变，按它判定会让 30 秒一次的
  tick 变成重试风暴；`now < lastPingAt`（时钟回拨）一律不打，回拨的惩罚由
  `clockRollback` → `decide()` 那条路负责，两边方向相反、各有分工。
- `License` 新增 `lastPingAt` / `pingDue`；`refresh`（真打网络时）和 `activate` 都 `markPing`，
  `applyJson` 成功后按服务器纠正过的时钟把它一起重算，避免校时后白等一个周期。
- `HomeActivity`：已有的 30 秒 `tick` 里加 `licenseHeartbeat()`（只问 `pingDue`，不到点一个包
  都不发）；`applyLicenseGate` 与心跳共用同一个回调 `licenseCb`，裁决变了就把 OBD / 卡片区 /
  画中画重新落一遍 —— 两处降级逻辑必须同一份，否则以后改一处漏一处。
- `HEARTBEAT_SEC` 由 `1 h` 改为 `10 * MINUTE`。原始要求是「撤销了当时联网当时就失效」：
  1 小时太慢，1 分钟太费流量，10 分钟是一台机器一天 144 次请求、约 40 KB。
- 文案跟着改：`TERMS`、设置页「自动联网验证」行、管理端授权回执「最长 10 分钟内部署到设备」。

### 自检

`LicenseCheck` 220 → 229：`pingDue` 钉住「从没打过 / 刚打过 / 差 1 分钟 / 整周期闭区间 /
远超周期 / 回拨不打」，外加 `due()` 与 `pingDue()` 在回拨上方向相反的两条对照断言。

### 复盘

- **常量存在 ≠ 逻辑在跑**。这类"写了判定函数但没有任何调用点"的洞，只有顺着
  「谁在什么时候叫它」去查才看得见，光看策略表和自检是绿的最容易被骗。
- **节流要按发起时间，奖励按成功时间**。混用就会把断网场景变成请求风暴；这两个时刻
  在 `License` 里分别是 `lastPingAt` 和 `lastOkAt`，别再合回一个字段。
- **生效延迟是承诺的一部分**，改它要连带改用户看得见的话（条款、设置页、管理端回执），
  不然端侧 10 分钟、文案还写 1 小时，作者按错的预期等结果。

## 2026-10-27 批次 E9：对照原始方案做差集 —— 管理端点进设备「管不了」的真因

### 用户的问题

「为什么我说的点击设备，根本管理不了具体设备？」以及「方案里那些东西你到底更新了多少」。
先把方案逐条摊开对（见下表），再定位这条能复现的界面问题。

### 逐条对账（方案 → 实际）

| 方案条目 | 状态 | 说明 |
|---|---|---|
| 删掉「验证服务器地址（调试）」 | ⛔ 按你后来的指示保留 | 你明确说过「这条留着」，所以它一直在 |
| 启动 / 回前台自动验证 | ✅ E2 起 | |
| **进设置→授权时验一次** | ✅ 本批 E9 | 之前没有。用 `refresh`（到点才发包），不是强制验证 |
| **验证失败时提示原因** | ✅ 本批 E9 | 之前 `run()` 把异常吞了、msg 传 `null`，界面上「什么也没发生」 |
| 策略表（3/7/30/365/∞；1/1/7/7/30 天一验；宽限 3/3/7/30/30） | ✅ E5 | 宽限口径也按你的要求改成**从到期时刻起算** |
| 一天最多弹一次提醒 | ✅ E5 | `REMIND_GAP_SEC = 1 d`，本地记账 |
| 长按设备直接授权 / 撤销 / 恢复 | ✅ E6 + E8 快捷弹窗 | |
| 直接授权不走激活码、但留台账 | ✅ E6 | 服务端 `admin_grant` 事件 + 内部码（`note=管理员直接授权`） |
| 心跳 | ✅ E8，且比方案更狠 | 方案写 1 小时；E8 查到它**根本没被调用**，接线后压到 10 分钟 |
| 时间戳（后台冻结不倒计） | ✅ 一直是墙上时钟 + 服务器偏移；E5 把宽限判定改成纯绝对时间比较 | |
| 撤销 / 停用分开 | ✅ E5/E6 | `revoked` 不可恢复，`paused` 可恢复，两者都是离线强否决 |
| 状态行写清「已被作者停用」 | ✅ E5 | `V_PAUSED` 单独一行文案 |
| 提醒节流做在本地 | ✅ E5 | 服务端不参与 |
| 永久也验（30 天） | ✅ E5 | |
| 试用绑指纹、重装不补 | ✅ E1 | 服务端记账 |
| 「谁给的、还剩多久」追责链 | 🟡 够用但弱 | 靠「查看最近事件」的 `admin_grant`，设备详情本身不显示发放来源 |

### 修掉的两条真问题

1. **管理端「点进设备却管不了」的根因**：设备详情用 `AlertDialog.setMessage() + setItems()`，
   这两个在这套布局里是**两个独立区块（messagePanel / listPanel），外层不会一起滚**。
   一台设备的详情有 8 行、动作有 9~10 条，车机屏矮，动作列表被顶出可视区 —— 看着像
   「点进去只有说明，没有能按的按钮」。改成**自建的滚动弹窗**：详情 + 每条动作一个 `Button`
   全放在同一个 `ScrollView` 里，`deviceDialog` / `quickDialog` / `codeDialog` 三处统一走它。
2. **列表行与数据错位**：显示用的 `items` 是过滤掉非对象元素后逐行拼的，点击却按下标去取
   原始 `rows` —— 一旦服务端返回里夹一个非对象元素，点第 k 行打开的是**另一台设备**。
   新增与行一一对应的 `shown` 数组，点击/长按一律走它；空列表那行占位「（空）没有匹配的记录」
   也不再响应点击。
3. 附带：设备管理弹窗加「刷新这台」，动作做完直接重开当前设备的详情（数据仍是上一次拉到的，
   但要立刻确认状态变化时比退回列表再点进去快）。

### 失败原因落地

`LicenseState.classifyFail(Throwable)` + `failReason(kind)`（纯函数，无 android 依赖）：
`connect / timeout / html / empty / other` 五类，各自一句人话。
`html` 就是主域被 Cloudflare 网页质询挡住的样子，端侧据此能区分「没网」和「域名被拦」。
自检钉住一条纪律：**失败文案里不许出现「撤销 / 过期 / 失效 / 停用」**——验证没成功不等于授权没了，
判定早就在 `decide()` 里按缓存与宽限算好了，文案不能顺带吓用户。

### 自检

`LicenseCheck` 229 → 260（分类映射 8 条 + 文案纪律 21 条等）；管理端 `AdminCheck` 67 条不变
（它只覆盖纯格式化层 `Fmt`，弹窗改动在 JVM 上测不到，如实标注为需真机验收）。

### 复盘

- **「对话框能弹出来」不等于「功能能用」**。小屏 + 长文案 + 多条动作时，必须自己检查
  这些区块是否共享同一个滚动容器；用系统 dialog 的两个独立面板拼内容，等于赌屏幕够高。
- **显示模型和数据模型必须一一对应**。凡是「过滤/跳过一些元素后逐行渲染」的列表，
  点击下标就只能查那份"被同样过滤过的"数组，不能回原始数据取。
- 对账要按原始方案逐条查差集，不能只汇报"我做了什么"。这次三条漏项（进页验证、失败原因、
  以及更早的**心跳没接线**）都是这么冒出来的。

## 2026-10-28 批次 B 五件套（B2→B5→B1→B3→B4）

操作者五点需求：① 纵向侧边 Dock（媒体横幅保留）② 悬浮歌词+底栏多行歌词 ③ toside 进 PiP 白名单+「显示全部应用」开关 ④ root 改分辨率/密度+15 秒确认还原 ⑤ 未适配应用永不进 PiP、普通启动。实现与逐条复盘见 docs/BATCH-B.md，清单索引已进 DEVTASKS.md 批次 B 段。

### 语义级翻车四连（都在 B4，javac 全绿之后靠复盘抠出来的）

1. **floatX 只写不读**。buildWindow 落 `lp.x = m.floatX` 时拖动保存链路是通的，但窗口重建读回位置那行压根没写——左右拖完重启回中。教训：持久化字段要成对检查「写路径」和「读路径」，grep 字段名两头都要出现。
2. **两份 model 实例打架**。设置页 `BaseActivity.model` 是自己 new 的，服务侧 `cfg()` 缓存另一份；slider 落盘在 onStopTrackingTouch，拖动中服务读到的全是旧值。修法是反转所有权：服务不再自己读盘，`restyle(model)/setEnabled(model)` 直接吃调用方的活实例（adopt 注入），拖动中未落盘的值也实时生效。教训：同一份配置被两个组件持有缓存时，要么单实例要么显式注入，靠「bumpCfg 让缓存失效重读盘」兜不住写盘滞后的场景。
3. **拖动中每档一次整窗重挂**。restyle 原来 post rebuild，WM addView/removeView 风暴+肉眼可见闪烁。改成行数变了才 rebuild，字号/透明度/边距走 restyleLive（setTextSize/setPadding/lp.alpha+updateViewLayout）。教训：实时预览旋钮必须区分「要重建的」和「改属性就够的」。
4. **setEnabled 代写盘**。第一版 setEnabled 里 `cfg(ctx).floatLyrics = on; m.save()`——服务侧 cfg 缓存可能是旧的，这次 save 会把设置页还没保存的其他改动一起冲掉；而且 flip 时服务 onCreate→isOn 读旧缓存直接 stopSelf，开关开不起来。修法：设置页 flip 先翻自己的 model（toggleRow 自带 save+render），setEnabled 只 adopt+起停，绝不碰盘。教训：静态入口函数「顺手帮忙写配置」是所有权泄漏，配置写入权必须归持有该实例的一方。

### 其他批次要点
- B1 竖排后进度条惯性翻车（horizontal width 思维直接零宽），轴向适配收口到 dockSide/dockSideW；javac 定决赋值检查揪出 13 个 final 字段二次赋值。
- B3 elapsedRealtime 跨重启归零正好是「重启即还原」语义；keep() 先探 root 再拆安全网；无 root 整区隐藏而非置灰。
- B5 多行统一走 Lyrics.window 窗口取词而非手拼字符串，标题行自动让位。
- B2 toside 只进桌面侧 PiP 白名单不进 XposedEntry.CAR_PKGS（hook 面与决策面分离，口径记录在 BATCH-B.md）。
- 纪律验证：全局无人调用 Lyrics.stop()（心跳总线 DockBar/时钟块共用），FloatLyricsService 只 addSink。

## 批次 B3-R（2026-10-29）—— B3 wm 路线判死与遮罩拆除

**触发**：用户复盘两条——①分辨率/密度该改「应用内」而不是系统级；②RootPanel 早有应用内密度滑杆（persist.seagull.car.density，CAR·H6 批次），B3 等于造了第二个轮子；③「投屏后启动虚拟遮罩的东西」要求去掉。

**取证**：真机 getprop 揪出 persist.sys.miui_resolution=[1080,2400,420] + resolutiontuner.enable=true——wm Override 是 ROM 调度器管的，wm density reset 后立即复查 Override 纹丝不动（exit 0 但值被秒回写）。wm 级路线在这台机器物理性死亡，不是代码 bug。

**改动**：
- 删 DispOverride.java（156 行）+ 设置页 wm 段（inputDialog/15s 确认/还原三件套 + runDispApply）+ HomeActivity safetyNet；
- 设置页新段「车机显示适配·应用内密度」：inputDialog 写 PROP_DENSITY（0=关，0–960），SysOps.setProp，成功后 render() 刷新行标签；XposedEntry PROP_DENSITY private→public（双拷贝同步，cmp 验证仅剩两处历史注释 diff）；
- 删 ToolBarCoverService.java（98 行）+ HomeActivity:107 自启 + manifest:323 声明——Xposed hookVivoCarToolBar 源头拦截已是唯一正路，遮罩是 hook 不通年代的化石；
- 真机恢复：density prop→0（车机应用回真实密度），vdsize=1170x1028 保留（部署画布写的工作值）。

**自查坑**：javac rc=127 假绿（PATH 里没 javac，error grep 0 是空集）——改绝对路径重跑；curDpi 非 effectively final 炸 lambda（try 块里赋值过）——final 拷贝 curDpiF 收口。终检 .tc/c1 全绿（AAPT2 compile/link OK + javac rc=0，125 源）。

**遗留口径**：B3 的 15s 确认窗设计纪律（危险操作可回滚）在应用内路线上不再需要——prop 写入只影响车机应用下次启动的显示密度，无黑屏风险面。

## 2026-10-29 · 本地构建链路落地（CI 退役为手动档）

**起因**：B3-R 的 CI run（40787077449）两个 APK 都编译签名成功，卡在「留档产物」步——账号级 500MB artifact 配额打满（257 个历史包占着）。私有仓 Actions 免费额度小，不值得为每次 push 烧。

**改动**：
- 全部历史 artifact 清空（196+2 个），配额归零；
- workflow 触发段只留 workflow_dispatch（commit 545c0e8），推送不再自动构建；
- 本地构建链路验证通过：Termux aapt2/apksigner + 宿主 JDK21 + d8.jar（Termux d8 包手工解包拷到 app/libs/r8.jar，build.sh 自动识别走 java -cp D8；zipalign 缺失自动跳过）；
- 发布改手工：tag=v1.0.<短哈希>，双资产 clobber 传 release，固定下载地址 releases/latest/download/ 语义不变；
- 新文档 docs/BUILD-LOCAL.md：依赖清单、签名钥匙来源（canfunan/signing-key 备份仓 + 指纹核对）、发布步骤、类型检查复刻命令；
- .gitignore 补 app/libs/r8.jar（构建工具不入库）。

**签名钥匙回归**：CI 用 SEAGULL_KEYSTORE_B64 secret 还原（只写不可读），本地从备份仓 canfunan/signing-key 拉回 seagull-release.keystore（密码 seagull-release，SHA-256 713305f0…9bf9 与 CI 历史包完全一致）。release v1.0.545c0e8 为首个本地构建双资产版（桌面 475917B + 管理端 29075B），B3-R 代码就此正式出货。
