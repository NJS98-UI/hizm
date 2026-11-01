# 批次 B 五件套（2026-10-28）

来源：操作者 2026-10-28 五点清单（叠在批次 G–S 终局之后）。执行纪律沿用 docs/DEVTASKS.md：实现一个复盘一个 + 每批 javac 自查；五批全绿后清单对齐 + 总体复盘 + 单次推送（一个 commit 触发一次 CI）。

## 批次 B2 PiP 画中画：toside 适配 + 「显示全部应用」选择器
- [x] B2.1 `PipAdapted` 两个集合（TARGETS 通用白名单 :24 + CAR_PKGS 车机版名单 :57）都加 `cn.toside.music.mobile`（落雪音乐音乐版）。
- [x] B2.2 「显示全部应用」开关：`PipAdapted.showAllEnabled/setShowAll`（prefs `seagull`，键 `pip_show_all_apps`，默认关）。开关入口在 showPicker 弹窗列表底部——选择器局部偏好，不进 LauncherModel JSON 落档。
- [x] B2.3 `PipBoard.showPicker` 列表合流：默认只列适配名单；开关开了把未适配应用也列出来由用户自己试。选中适配应用 → 原落槽部署路径；选中未适配应用 → `TaskEngine.launchPublic` 普通启动，不落槽不部署。`HomeActivity.onOpenApp` :1101 闸门：未适配应用无条件普通启动+toast「该应用未适配画中画，已全屏打开」。
- [x] B2.4 `XposedEntry` 两份拷贝（`app/src` 与 `reposrc/`）同步：适配清单加 toside；`XposedEntry.CAR_PKGS` 维持不动（hook 面只认真机在用的三包，差异见下「已知口径」）。
- 复盘 — 设计红线（与代码逐字对齐版）：**未适配应用无论从哪个入口（桌面图标打开/选择器选中/正在播放组件点按）都普通启动，永不挂 PiP**；「显示全部应用」只放大选择器候选面，不改变任何挂载语义。落档选 prefs 而非 LauncherModel 字段的理由：开关只影响选择器列表渲染，动模型 JSON schema 是杀鸡用牛刀。CAR_PKGS 不同步的口径：那是 Xposed hook 面（注入目标），白名单是桌面侧决策面，两者数据来源与风险面不同，混一份容易把 hook 面意外扩大到音乐 App。

## 批次 B5 桌面块多行歌词
- [x] B5.1 播放器块（DeskBlocks 独立播放器块）：歌词行从单行改 `Lyrics.window(ctx, m, wantLines)` 多行，行数跟随设置页「歌词行数」（`lyricLines`，0=自动）；高亮行同款叶子色+加粗。
- [x] B5.2 时钟块歌词行同改 `Lyrics.window` 多行，与播放器块同源（`lyricLines` 一个旋钮管两处）。
- [x] B5.3 底栏（DockBar 迷你播放器）歌词区改两行：现行行走马灯（高亮主行）+ 邻行预览（上一行，暗色 9sp）；`Lyrics.window(ctx,null,2)` 取窗口 + `indexInWindow(2)==1` 判方向——歌首没有上一行就只显单行；设置页「歌词行数」=1 时整体退回单行（0=自动/2+ 都 cap 2，dock 横幅高度现实约束）。原单行走马灯渲染路径零改动（lyricLine 原样保留，lyricNext 追加其下）。
- 复盘 — 多行的正确姿势是「窗口取词」而非「单行字符串手动拼」：Lyrics.window 返回以当前行为中心的窗口数组，标题行进窗口时自动让位。wantLines=0 时 window 内部按车型/主题自适应，避免每处自己兜底。

## 批次 B1 纵向侧边 Dock
- [x] B1.1 `LauncherModel.DockPos` 枚举扩展（底部/侧边两档），`dockPos` 持久化；`skinSignature` 纳入 dockPos（换位置=换皮肤键，缓存自动失效）。
- [x] B1.2 `DockBar` 纵向模式：竖排图标列 + 纵向进度轨道（progTrack/progFill 轴向适配），`dockSide`/`dockSideW` 辅助函数供 HomeActivity 取侧边布局参数；收起时贴边留把手。
- [x] B1.3 `HomeActivity` 侧边接线：applyDockY 轴向适配（横向=左右偏移，纵向=上下偏移）；setDockCollapsed 边距写入走轴向分支；媒体横幅保留（side dock 不吃 banner）。
- 复盘 — 竖排后进度条最容易翻车：horizontal 惯性写成 `width=进度×W` 会在纵向变成零宽。轴向适配集中在 dockSide/dockSideW 两个出口，进度轨道 progTrack/progFill 单独分支。javac 定决赋值检查揪出 13 个 `final` 字段在 buildContent() 里二次赋值，全部去 final——smali 式小补丁过 javac 是唯一判据，编译器比眼睛可靠。

## 批次 B3 root 分辨率/密度调整（15 秒确认还原）
- [x] B3.1 `DispOverride` 新文件：`wm size WxH` / `wm density D` root 执行（Caps.exec 单点出口），输入校验 240..7680 / 80..960；`CONFIRM_MS=15_000`，`deadline` 存 elapsedRealtime。
- [x] B3.2 `HomeActivity.onCreate` 头部 `DispOverride.safetyNet(this)`：有 pending deadline 起后台线程立即 `wm size reset` + `wm density reset`——用户没按「保留」就回滚，变砖兜底；重启后 elapsedRealtime 归零，deadline 必然过期，safetyNet 同样复位。
- [x] B3.3 设置页「分辨率 / 密度（root）」分区：无 root 整区隐藏（Caps.hasRoot 门）；pending 态显示剩余秒数 + 「我看得见画面，保留」（keep 先探 root 再清 deadline）/「现在还原」两行；空闲态三行「调整分辨率/调整密度/还原系统默认」，输入校验失败 toast 不下手。
- 复盘 — elapsedRealtime 语义复盘过两遍：它包含深睡、不含关机，跨重启必清零——这正好是想要的「重启即还原」。keep() 先 `Caps.exec("true")` 探 root 再清 deadline，防止 root 掉线时把唯一的安全网拆了。密度变更会 recreate Activity，runDispApply 全程 dead() 守卫 + 后台线程执行 wm 命令，回 UI 只做 toast/render。

## 批次 B4 浮动歌词悬浮窗
- [x] B4.1 `FloatLyricsService` 新文件（TYPE_APPLICATION_OVERLAY|NOT_FOCUSABLE|NOT_TOUCH_MODAL）：`Lyrics.addSink` 当 1s 节拍器，文本自取 `Lyrics.window(ctx, m, floatLines)`（行 0=歌名，仅变化才更新）；当前行定位 `Lyrics.indexInWindow(n)`（与 pipeline 同款居中公式，高亮永远对上可见文本）。
- [x] B4.2 模型 8 字段落档（floatLyrics/floatTextSize/floatAlpha/floatLines/floatPadY/floatX/floatY + JSON save/load/resetDefaults）。
- [x] B4.3 设置页歌词分区：toggleRow「显示浮动歌词」+ 展开时字号(60–180%)/透明度(30–100%)/行数(1–8)/上下边距(0–40dp) 四个 sliderRow + 「回到默认位置」；手势：拖动换位（raw 差值，落盘 floatX/floatY）、双击关闭、向外甩出关闭（>4000px/s），关闭即同步熄灭设置开关（m.floatLyrics=false+save+bumpCfg）。
- [x] B4.4 权限：复用 `BallService.ensureAccess` 路数（root `appops set <pkg> SYSTEM_ALERT_WINDOW allow`，不进系统设置页、不重启）。
- 复盘 — 四处真问题，全部 javac 之外靠语义自查揪出：
  1. **floatX 只写不读**——buildWindow 落了 `lp.x = m.floatX` 没回读，左右拖完重启回中。修：buildWindow 读 floatX。
  2. **cfg 缓存实例与设置页 model 脱节**——设置页每进程一个 model 实例，服务侧 cfg() 缓存另一份；slider 拖动中 save 在 onStopTrackingTouch 才落盘，服务读盘全是旧值。修：`restyle(model)/setEnabled(model)` 直接 adopt 调用方的活 model（拖动中未落盘值实时进服务）。
  3. **拖动中每档一次 restyle 整窗重挂**——WM IPC 风暴。修：行数变了才 rebuild，字号/透明度/边距走 restyleLive 轻量路径（setTextSize/setPadding/lp.alpha + updateViewLayout）。
  4. **setEnabled 代写盘的所有权坑**——服务侧 cfg 缓存可能是旧的，代写会吃掉设置页未保存的别的改动；且 flip 时服务 onCreate→isOn 读旧缓存会直接 stopSelf，开关开不起来。修：设置页 flip 先翻自己的 model，setEnabled 只 adopt+起停，绝不写盘。
  - 纪律确认：FloatLyricsService 全程不调 `Lyrics.stop()`（心跳总线 DockBar/时钟块共用，全局无人调用，grep 验证）。

## 已知口径（对齐检查清单时说明，不算缺陷）
- `XposedEntry.CAR_PKGS` 不含 toside——CAR_PKGS 是 Xposed hook 面（注入目标包），与桌面侧 PiP 白名单是两个决策面；toside 只进白名单不进 hook 面。
- `TaskEngine.run` 的 `OPEN_PIP` 分支按操作者指示保留。
- B3 分辨率/密度分区无 root 时整区隐藏（不是禁用）——避免「灰按钮点不动」的困惑。

- B5.3 复盘 — 底栏「多行」没有照搬桌面块的 wantLines 全量：dock 横幅是 210dp 高度受限的迷你条，行数拉满 4 行会把三键挤出屏。cap 2 + 邻行预览是「多行歌词」在底栏语境的合理投影；indexInWindow 判方向保证歌首不显空行。

## 自查
- 每批 `.tc/bN` 独立目录：aapt2 compile + link OK，javac --release 11 `error:` 计数 0（B1/B2/B3/B4 各自通过；B4 终检与 B5.3 补丁后复检均含全部五批改动叠加）。
- B4 终检后仅补过 B5.3（DockBar 底栏两行），补丁后全量复检绿（AAPT2 compile/link OK + javac error: 0）。
## 对齐检查清单（实现完逐项核对，2026-10-28）
| # | 原始需求 | 状态 | 证据（代码锚点） |
|---|---|---|---|
| ① | 纵向侧边 Dock，媒体横幅保留 | ✅ 实现 | HomeActivity.dockSide()/dockSideW() :443/:450；LEFT/RIGHT 边距分支 :521-524；DockBar vert 全模式；横幅在 dock 内不吃布局，96dp 下限注释 :449 |
| ② | 悬浮歌词 + 底栏多行歌词 | ✅ 实现 | FloatLyricsService（悬浮窗）+ 设置页分区；DockBar 歌词区两行化（现行走马灯+上一行预览）；DeskBlocks 播放器卡 wantLines :972-974 + 时钟块 :1683-1687 |
| ③ | toside 进 PiP 白名单 + 「显示全部应用」开关 | ✅ 实现 | PipAdapted.TARGETS :24 + CAR_PKGS :57；showAllEnabled/setShowAll（prefs pip_show_all_apps）；开关在 showPicker 底部，开启后未适配应用进候选；未适配应用任何入口都普通启动（onOpenApp :1101、picker 选中分支） |
| ④ | root 改分辨率/密度 + 15 秒确认还原 | ✅ 实现 | DispOverride（CONFIRM_MS=15_000，elapsedRealtime deadline）+ HomeActivity.onCreate safetyNet :88 + 设置页分区（无 root 整区隐藏） |
| ⑤ | 未适配应用永不挂 PiP，普通启动 | ✅ 实现 | onOpenApp 闸门 :1101-1106（launchPublic+toast）；picker 选中未适配应用同走 launchPublic（PipBoard :2049/:2063） |

**效果不达预期项**：无。以下为本机（无真机/无车机 ROM）验不了、留真机验收的点：
| # | 项 | 预期 |
|---|---|---|
| 1 | B4 悬浮窗 | 歌词跟随播放滚动、高亮行对位；拖动落位重启保持；双击/甩出关闭后设置开关同步熄灭 |
| 2 | B4 权限 | 首次开启走 root appops 授权免弹窗；无 root 机型 toast 引导 |
| 3 | B3 wm | wm size/density 在目标 ROM 生效；15s 内不确认自动还原；重启后强制还原 |
| 4 | B1 竖排 Dock | 左右侧栏贴边收起/展开；进度条与三键在 96dp 最小宽下不挤出 |
| 5 | B5/B2 | 底栏两行歌词与桌面块行数联动（lyricLines=1 底栏退单行）；toside 播放时 PiP 挂载正常 |
| 6 | B4 sink | 悬浮窗打开期间时钟块/桌面块歌词不受影响（同总线不同渲染） |

## 批次 B 后记（B3-R 重做，2026-10-29）

B3 的 wm 级方案（DispOverride：wm size/density + 15s elapsedRealtime 确认窗 + safetyNet）推送后实测踩死路：本机 vivo ROM 挂着 resolutiontuner 分辨率调度器（persist.sys.miui_resolution=[1080,2400,420]，tuner enable=true），wm reset 写入后秒级被打回，wm 级覆盖根本写不住。且 wm 级改的是全系统分辨率，与「车机应用内适配」的真实诉求错位。

B3-R 重做口径：
- DispOverride.java 整删（156 行），设置页 wm 段换成「车机显示适配·应用内密度」inputDialog（写 persist.seagull.car.density，0=关，0–960 校验），与 RootPanel 滑杆同 prop 同语义；
- HomeActivity.onCreate 的 DispOverride.safetyNet 调用摘除（无 pending 状态可救）；
- 真机已恢复：persist.seagull.car.density=0（hook 关），vdsize 不动；wm override 为调度器正常态，不动。

同批顺带：ToolBarCoverService（车机屏底栏遮盖 overlay，98 行）整删——XposedEntry.hookVivoCarToolBar 已在源头拦 addView(NAVIGATION_BAR)，遮罩属双保险冗余，HomeActivity 自启 + manifest 声明一并清除。
