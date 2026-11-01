# 后续开发清单

> **已完成：OneStep 借鉴落地系列（批次 AK~AN，2026-10-19）** —— 代码全部落地、javac 通过、
> 自检 39 项全过；真机验收清单在 `docs/UPDATE-CHECKLIST.md`（逐项 🟡），
> 批次记录与复盘（含风险清单）在 `docs/DEVLOG.md`，架构/排障在 `docs/AI-GUIDE.md` §10。
> 总开关 `persist.seagull.rootbridge`（设置页可切，0 = 秒级回退 AJ 行为）。

## K 系列 —— OneStep 借鉴落地（只借思路，实现全部自写）

### 已落地（代码）
- [x] K1/AK 守护进程扩展：PrivCodec 8 个新事务（CREATE/RESIZE/SURFACE/RELEASE/ARM/CTRL/WATCH/STATE）
      + EVT 事件推送；TaskWatcher 实时任务监听（只推 BUMP，不解析任务详情）；
      PrivClient 订阅通道；PipBoard 毫秒级自愈 + 巡检降频（在线 8s / 离线 2.5s）
- [x] K2/AL root TRUSTED+PUBLIC 虚拟屏：RootMain 建屏四事务（systemContext +
      TrustedFlags 候选降级）；Surface 过线（Parcel+Base64）；MirrorSlot root 优先路
      + 失败回落旧三路；syncSize/nudge/detach/teardown 全加 root 分支
- [x] K3/AM 全局启动拦截：LaunchController（武装路由 5s TTL + 豁免从宽 + 异常放行 +
      回复字节纪律）；MirrorSlot 部署即武装；STATE 快照可见
- [x] K4/AN 高德导航卡片：AmapNavClient（bind 官方 NAVIGATION_SERVICE，手写 transact，
      明文/AES-GCM 双解，8s 保鲜四路全清）+ NavCard（无导航隐藏，PiP 强隐位）
      + LauncherModel/HomeActivity/设置页接线
- [x] K5 对齐与复盘：UPDATE-CHECKLIST 逐项打勾（3 处偏差记录在案）；DEVLOG 四批次
      + 复盘章（协议最终形态、风险清单）；AI-GUIDE §10（拓扑/事务表/降级树/铁律）；
      PrivCodecCheck 增补新事务用例

### 待真机验收（🟡，容器做不了）
- [ ] K1：守护进程 uid=0 启动日志、触摸延迟对比、rootbridge=0 回滚、BUMP 自愈毫秒级
- [ ] K2：dumpsys display 查 trusted/public、**点歌词不跳主屏**（核心）、网易云 8s 铺满、
      IME 能否弹进画布、密度抖动在 root 屏上依然成立
- [ ] K3：零跳屏闪现、HOME 正常、分享/登录流不碎、QQ 音乐/百度地图改道、下线解除
- [ ] K4：开导航实时更新、结束 8s 消失、强杀清干净、画中画无回归
- [ ] 三次回归基线：AJ（模块链路）→ AK（守护链路）→ AL/AM/AN 后各一次

### 遗留（本系列明确不做/待议）
- [ ] 车机版高德（com.autonavi.amapauto）是否开放同一导航 action —— 实测后配 navPkg
- [ ] Zygisk 模块（SECURE 黑屏等）——出现痛点再立项
- [ ] 密度策略分设备分支 —— 280dp 基准已实测有效，不动

> 基线：`FEATURE-MATRIX.md`(205 条，5 组 / 17 分区)
> 顺序原则：先让「桌面」真的能用（纯公开 API），再加特色功能，最后做 root 增强层。
>
> **状态**：P0~P2 的代码全部落地（批次 A~I，见 `docs/DEVLOG.md`）。
> 标 🟡 的是「代码已写、未在真机验收」——容器里做不了 root 命令、悬浮窗授权、录屏授权与车机布局验证。
> 接手前先读 `docs/AI-GUIDE.md`（怎么改、怎么验证、怎么排障）。

---

## P0 —— 让桌面可用（全部公开 API，无权限依赖）

### P0-1 持久化与数据层 ✅ 已完成
- [x] 统一 `PREFS`：`LauncherModel` 曾用 `"seagull_launcher"`，与 `HomeActivity.PREFS = "seagull"` 不一致，
      导致写入与读取是两个文件 → 已改为引用 `HomeActivity.PREFS`
- [x] `apply()` → `commit()`，保证首次启动立即落盘
- [x] `LauncherModel` 扩展为全量配置单一事实源（布局/Dock/快捷栏/菜园/小白点/外观/屏幕/岛屿/天气/歌词/窗口/触摸/任务）
- [x] 存档加版本号 `v`，枚举用 `optEnum` 容错（旧存档不认识的值回落默认，不抛异常）
- **验收**：`logcat -s SeagullDiag` 显示 `xml=.../seagull.xml exists=true`

### P0-2 设置骨架 🟡 代码已写，未验收
- [x] `SettingsHubActivity`：5 组 / 17 分区入口，逐字对齐原文案
      - 桌面 → 布局 | Dock 栏 | 快捷栏 | 菜园 | 小白点
      - 外观 → 主题与壁纸 | 屏幕 | 海鸥岛
      - 天气与歌词 → 天气 | 歌词
      - 高级功能 → 窗口 | 触摸 | 自动化任务 | 开机动画
      - 系统与工具 → 系统 | 车机工具 | 关于
- [x] 设置项搜索（全局搜设置项名 + 应用名，结果可直接启动应用）
- [x] `SettingsSectionActivity`：17 个分区页，接上 `LauncherModel` 全部已有配置字段的
      UI 与持久化（选择 / 开关 / 滑杆 / 输入对话框 / 应用选择器）
- [x] `Theme`：14 套内置配色表 + 自定义主题色解析（选择与预览已落，全局换肤在 P0-7）
- [x] 已接的最小生效项：Dock 位置=不显示时隐藏、Dock 数量截断、组件条透明度、保持亮屏（公开 API 路径）
- [x] 旧 `SettingsActivity` 改为兼容跳转；桌面「设置」按钮指向 Hub
- [ ] 真机验收：从桌面进设置，能点进每个分区并返回，返回后配置不丢
- **验收**：从桌面进设置，能点进每个分区并返回，返回后配置不丢

### P0-3 文件夹闭环 🟡 代码已写，未验收
- [x] `LauncherModel.mergeInto / renameFolder / dissolveFolder / removeFromFolder / addToFolder`
- [x] `FolderActivity`（打开 / 改名 / 解散 / 移出）
- [x] `DesktopView` 拖拽压合（`onInterceptTouchEvent` + `hitTest`）
- [x] 拖到文件夹图标上 → 并入（`@folder:` tag 分支已写）
- [x] 自动归类：`LauncherModel.CATEGORIES/categoryOf/autoGroup`
- [x] 长按图标 → 上移/下移/置顶/固定/拿下/固定到 Dock/应用信息（批次 D）
- [ ] 真机拖拽验收
- **验收**：长按 A 拖到 B 上松手 → 生成文件夹；点进去能改名/移出/解散；杀进程重进仍在

### P0-4 应用搜索 ✅
- [x] `SearchActivity`：输入即时过滤（应用名 + 包名）
- [x] 拼音首字母匹配（`Pinyin.java`，ICU `Transliterator "Han-Latin"`）
- [x] 搜索结果可直接启动 / 固定到 Dock
- **验收**：输入 2 个字符出结果，点结果能启动

### P0-5 Dock 全配置 ✅
- [x] 位置（底部/左侧/右侧/不显示）
- [x] 数量（1~8）
- [x] 宽度（底部时=高度）
- [x] 图标大小 / 间距
- [x] 透明度（实时预览）
- [x] 自动收起（把手）/ 固定
- [x] Dock 时钟开关；长按 Dock 应用 → 默认开在几号窗口（`MirrorActivity` 双槽）
- [x] 数量改小时保留多出的应用
- **验收**：改任一项立即生效且重启后保持

### P0-6 快捷栏 ✅
- [x] `QuickBar` 组件：组件条里的一条小 Dock
- [x] 每格放应用或功能按钮（7 个功能：亮度/音量 ±、静音、Wi-Fi、蓝牙、飞行模式）
- [x] 每个桌面布局各有一份（按 `LauncherModel.Mode` 分组存 `quickbars`）
- [x] 长按组件条 →「+」→ 选组件 / 长按组件 → 管理
- [x] 自检 `app/selfcheck/QuickbarCheck.java`
- **验收**：快捷栏能放 3 个应用 + 2 个功能按钮并点击生效

### P0-7 主题与壁纸 ✅（毛玻璃 6.10 暂缓）
- [x] `Theme` + `Skin`：14 套内置配色 + 自定义十六进制主题色
- [x] 日夜模式（跟随系统 / 深色 / 浅色）
- [x] 壁纸：白天 / 夜间两套，从系统相册选
- [x] 壁纸库（上限 24，满了给提示）
- [x] 背景遮罩 `wallDim`
- [x] 文字颜色自动（壁纸亮度抽样 16×16）+ 自动字底
- [x] 全局字号缩放（`BaseActivity.attachBaseContext` 改 `fontScale`，全用 sp）
- [ ] 毛玻璃（6.10）：要 RenderEffect，暂缓
- **验收**：切主题全局变色，换壁纸立即生效，重启保持

### P0-8 屏幕设置 ✅
- [x] 屏幕外边距（左右 / 上下）
- [x] 窗口之间的缝
- [x] 屏幕方向（跟随系统 / 固定横屏 / 固定竖屏）
- [x] 横屏 / 竖屏两套边距与缝（`portMarginH/V`、`portGap`）
- [ ] 保持亮屏（`SysOps.keepScreenOn` 已实现，接 UI）
- [ ] 顶部信息栏（日期 / Wi-Fi / 电量）开关
- [ ] 自动同步网络时间（接 UI）

### P0-9 槽 2 点击进入 + CarPlay 导航栏 🟡 代码已写，未验收（批次 CG）
- [x] 槽 2 进程级闸门：上电后只显示「点击进入」占位卡，不自动部署应用
- [x] 解除口子 = 显式意图（占位卡点击 / 导航栏音乐键 / 选择器选定 / 桌面指定投屏）
- [x] DockBar 重画：CarPlay 通栏深色玻璃条 + 白色细线图标 + iOS 式选中圆点
- [ ] 真机：重启桌面进程（或重启车机）→ 主界面右侧画布显示网易云占位卡，
      网易云进程未启动（`pidof com.netease.cloudmusic` 为空）
- [ ] 真机：点占位卡或点导航栏「音乐」→ 部署进单应用；回桌面恢复分屏实时预览
- [ ] 真机：导航栏观感 —— 通栏贴底深色条、无文字无分隔线、选中项白点；
      换浅色主题底栏仍为深色
- **验收**：占位卡状态下网易云不自启；进入后本次上电内常驻语义不变（回桌面预览、音乐不断）

---

## P1 —— 特色功能

### P1-1 菜园 🟡 代码已写，未验收
- [x] 长按叶子进菜园，再长按退出
- [x] 大时钟 + 歌词（歌词接批次 G 的 `Lyrics`）
- [x] 壁纸压暗 `gardenDim`（浅色主题下遮罩换黑色）
- [x] 返回键回桌面
- [x] 菜园里点叶子出应用列表
- [x] 3 种摆法（居中大钟 / 左上时钟+底部歌词 / 大字时间日期）
- [ ] 进菜园时画中画窗口隐藏（4.7，需要窗口焦点控制）

### P1-2 小白点 🟡 代码已写，未验收
- [x] `BallService` 悬浮球（`TYPE_APPLICATION_OVERLAY`）
- [x] 可拖到任意位置，松手贴最近左右边
- [x] 位置记在本机
- [x] 点一下回桌面，长按进出菜园
- [x] Dock 关着时点悬浮球改为出全部应用
- [x] 大小 / 透明度；开机自启

### P1-3 天气组件 ✅
- [x] `Weather.java`：Open-Meteo 公开接口（免 key；和风要 key，见矩阵 9.7）
- [x] 城市来源（自动定位 ✅ / 手动指定 ✅ / 按网络判断 🟡 退化为沿用缓存城市）
- [x] 当前天气 + 未来 3 天
- [x] 每 20 分钟刷新 + 点按手动取
- [x] 组件条天气格

### P1-4 歌词组件 ✅
- [x] 媒体会话（`MediaSessionManager`，一秒一跳）
- [x] 来源：播放器自带 🟡（公开 API 读不到任意 metadata 键）/ 本地 .lrc ✅ / 在线酷狗 ✅
- [x] 行数（自动 横屏 5 / 竖屏 3）、字号
- [x] 对时偏移（±0.5s / 1s）
- [x] 歌词缓存 + 清空（`app/selfcheck/LrcCheck.java` 15 项自检）
- [x] 这首不显示歌词 / 这首歌词不对（换版本）
- [x] 状态栏 / 通知文字歌词
- [x] 媒体卡片行数（设置项已接，卡片本体未做）

### P1-5 自动化任务 ✅
- [x] `TaskEngine`：触发器 + 动作
- [x] 触发：桌面启动 / 系统启动 / 定时（每分钟对表）
- [x] 动作：延迟 / 在画中画打开应用 🟡 / 移除主屏任务 / 打开应用
- [x] 新建 / 删除 / 启停
- [x] 上限 20 条
- [x] 随桌面配置一起导出

### P1-6 海鸥岛 🟡 代码已写，未验收
- [x] 顶部胶囊浮层（`IslandView`，浮在桌面这层）
- [x] 距顶部偏移（挖孔 / 圆角）
- [x] 宽度 + 歌词省略
- [ ] 状态栏隐藏时浮在窗口上（8.6，要再开一个悬浮窗）
- [ ] 挖孔/圆角自动检测（8.7，用手动偏移代替）

### P1-7 关于页 ✅
- [x] 版本信息
- [x] 检查更新（GitHub `releases/latest`）
- [x] 自更新（下载 apk 交系统安装器）
- [x] 体检报告（能力探测汇总）
- [x] 安装包指纹（签名证书 SHA-256）

---

## P2 —— root 增强层（自动隐藏，无 root 不影响安装）

### P2-1 窗口镜像 🟡 代码已写，未在车机复验
- [x] `MirrorSlot`：`MediaProjection.createVirtualDisplay` + root 搬应用 + 触摸注入
- [x] 正式 UI（`MirrorActivity`）：授权 → 选应用 → 建屏 → 搬应用 → 渲染到 `SurfaceView`
- [x] 双槽位 A/B
- [ ] 亮度/缩放/裁剪

### P2-2 窗口搬运与保活 🟡 代码已写，root 命令待真机验证
- [x] `dumpsys activity activities` 解析 `displayId=` 找 `taskId`
- [x] 收回窗口 / 从边缘小标签拉回（`TaskMover`，按序试三条 `am` 命令并回传真实输出）
- [ ] 窗口丢失自动重建（需 L3）
- [ ] 重启后恢复窗口（需 L3）

### P2-3 触摸转发调优 ✅（无障碍通道只留开关）
- [x] 防误滑阈值、长按判定（300/500ms）
- [x] 跟手（`touchFollow`，每 ≥16ms 一小段）
- [x] 触摸方式选择（root input / 无障碍）、注入排障日志
- [x] 修 `input -d N input tap` 双写 input（批次 J）
- [ ] 无障碍 `dispatchGesture` 通道：整套无障碍服务授权成本高，暂缓

### P2-4 系统监控增强 ✅
- [x] CPU（`/proc/stat` 两次采样差）/ 温度 / 内存一行读数
- [x] 一键清理后台（`SysOps.killBackground`）
- [x] 息屏暂停 + 亮屏恢复（开关已接）

### P2-5 root 守护进程与 L3 修复 🟡 代码已写，真机待验（批次 J + 批次 K）
- [x] `PrivCodec` 线协议 + `PrivCodecCheck` 30 项自检（纯 JVM）
- [x] `PrivClient`：`su -c setsid app_process` 拉起守护进程、断线重连、会话级禁用
- [x] `RootMain`：反射 `startActivityAsUser`（setLaunchDisplayId）/ `injectInputEvent`（多指）/ `moveRootTaskToDisplay` / `removeTask`
- [x] 守护进程在位时触摸改原始事件中继（多指、零命令开销）
- [x] 复核 `findTaskId` 的 dumpsys 口径（已知坑 #11）—— 段头归属，`TaskScan` + `DumpParseCheck` 14 项
- [x] **批次 K：画中画三条实测抱怨根治**
  - [x] 抱怨③「进去桌面还不是画中画界面」：TRUSTED 屏优先（`RootOps.grantTrustedDisplayRole` 授 COMPANION_DEVICE_APP_STREAMING → `TrustedFlags` 5 组候选 + 受信位 1<<7 校验），MediaProjection 屏回落 `projectionFallbackFlags()`
  - [x] VD flags 从 `PUBLIC|AUTO_MIRROR` 改为 `PUBLIC|OWN_CONTENT_ONLY|PRESENTATION`（AUTO_MIRROR 会把手机桌面镜像进画中画，参考实现已证伪）
  - [x] 启动 flags 0x18000000 → **0x18800000**（补 EXCLUDE_FROM_RECENTS，singleTask 目标不带 MULTIPLE_TASK 会拉主屏已有任务到前台）+ `--user 0`
  - [x] 抱怨①「画中画应跟随画布大小」：VD 按 SurfaceView 实际像素 1:1 建（`MirrorActivity.canvasW/H`），触摸 scale=1f 零换算
  - [x] 抱怨②「点击不进去软件」：1:1 建屏修坐标偏移；另加 `RootOps.ensureOnDisplay` 保守自愈（singleTask 应用虚拟屏内跳转拉走任务时搬回，解析失败不重拉）
  - [x] `TrustedFlagsCheck` 10 项 / `StackListCheck` 12 项自检（前者需 `-cp android-33.jar`）
- [ ] 真机验证（用户操作）：① `am role get-role-holder` 是否真授到 ADD_TRUSTED_DISPLAY、dumpsys display 看 seagull-pipN flags 是否带 TRUSTED ② SELinux 放行角色授予/abstract socket ③ ROM 是否裁剪 `moveRootTaskToDisplay`

### P2-6 画中画界面极简化 + 常驻 + 统一签名 ✅ 代码已写，CI 待验（批次 L）
- [x] **抱怨「每次进入桌面还是应用界面」根因修复**：VD 生命周期改挂进程级 `MirrorHost`，退出画中画页只断 Surface 不拆屏（旧版 onDestroy 拆屏 → 屏上任务倒回默认屏 → 桌面冒全屏应用）
- [x] **界面只剩两块画布**：删掉全部按钮/诊断区/机制说明/小标签；两画布各占半屏，长按选应用（GestureDetector 截长按 + 补 CANCEL 掐 TouchForward 残留笔画），对话框带「清空该槽」
- [x] 部署后立即 `ensureOnDisplay` + 桌面 resume 自愈（`MirrorHost.healHome`，3s 节流）
- [x] **统一签名**：`keystore/seagull-release.keystore`（唯一签名文件）+ build.sh/CI 改造 + secrets（SEAGULL_KEYSTORE_B64 / SEAGULL_KS_PASS）+ `docs/SIGNING.md`
- [ ] 用户验收：装本包需先卸载旧版一次（旧包是随机签名，此后永久免卸载）；两次 CI 产物 `apksigner verify --print-certs` 指纹应一致

### P2-7 画中画成为首屏（左右分割 + 默认横屏 + 底栏精简）✅ 代码已写，CI 待验（批次 M）
- [x] **进应用即画中画**：新增 `PipBoard`（可复用面板），HomeActivity 内容层改成 PipBoard ⇄ DesktopView 二选一，默认画中画；桌面网格降为次级层（底栏「桌面/画中画」按钮切换）
- [x] **左右分割**：两块画布各 weight 1 左右排（旧版上下半屏废弃）；VD 仍按画布实测像素 1:1
- [x] **桌面默认横屏**：`LauncherModel.orientation` 默认 AUTO → LANDSCAPE
- [x] **界面精简**：底栏砍「镜像小窗」（子页面已无意义）与「叶」键（菜园走 设置 → 桌面 → 菜园 / 小白点长按）；顶栏「整理」只在桌面模式显示
- [x] `MirrorActivity` 薄壳化（躯干=PipBoard）：Dock 投应用入口 + SelfTestMirror 自检保留；画布逻辑两份并一份
- [x] 同槽部署/挂面串行化（`synchronized (slot)`），防并行双建 VD
- [ ] 用户验收：进应用首屏是不是画中画；切「桌面」网格正常；横屏下车机/手机都正常

### P2-8 CarPlay 纪律移植：单焦点 / 卡片化 / 空态 / MiniPlayer（批次 N）
- [x] **单焦点**（车机交互安全红线）：非焦点画布第一下触摸只切焦点不吃进 App；切换瞬间给失焦画布补 `ACTION_CANCEL`（多指鬼拖痕）；input 子命令通道不发 CANCEL，守护中继通道才会 —— 中继优先再添一实据
- [x] **空态大按钮**：≥80dp 高 + 16dp 圆角 + 半透明白描边，点一下直接弹选择器（空画布无 App 可误触）；长按仍是更换应用
- [x] **卡片化**（圆角暂缓）：深色卡底 + 1px 半透明白描边 + 8dp 缝；SurfaceView 窗外致 `clipToOutline` 圆角裁剪部分设备失效，换 TextureView 顺滑度不划算，方角+描边，卡 padding 12dp 预留真圆角
- [x] **环境光三档遮罩**：TYPE_LIGHT 采样（公开 API 免权限）+ 低通 + 20/2000 lux 回差，非焦点画布黑遮罩 0.45/0.35/0.28
- [x] **顶栏精简**：画中画模式压 40dp 只留 时间+设置；搜索/日期/整理下沉桌面模式
- [x] **MiniPlayer**：36dp 媒体条（只有上一首/播放/下一首，热区外扩 12dp），媒体会话不活跃则整条隐藏；数据源复用通知监听器 `getActiveSessions`，不新起服务不加权限；空白区点击双场景规则 —— 媒体源在画布内→导焦，在后台→什么都不做
- [x] **画布权重配置化**：`LauncherModel.pipWeightA/pipWeightB` 默认 1:1（钳 1~10），设置 → 窗口 →「画中画分割」三选一；权重变 → VD 尺寸跟着变仍 1:1
- [x] C 层只埋接口不接线：`CanvasSource` 接口 + `StreamCanvasSource` 占位 + `MirrorSlot implements CanvasSource` + `TouchTransformer`（`setDisplay(displayId, scaleX)`，identity 恒 1 与批次 M 行为一致）+ `TransformCheck` 21 项纯 JVM 自检全过
- [ ] 用户验收：单画布焦点切换跟手、空态按钮弹选择器、MiniPlayer 三键控音乐/双场景点击；切分割比例后 VD 尺寸变化
- [ ] **下一批**：DiPlay 推流接入（StreamCanvasSource 写解码帧 + ScalingTransformer 画布像素→iPhone 分辨率）、多指中继补缩放链自检、默认权重预设 7:3/3:7

### P2-9 批次 N 三个回归修复（选择器 / 高德铺满 / 应用跳主屏）✅ 代码已写，CI 待验（批次 O）
- [x] **选择不了应用**：卡内 SurfaceView `setClickable(true)` 吞掉整块画布触摸（长按/空态按钮全失效）→ SurfaceView 保持不可点击，触摸统一回卡容器；空态大按钮补 `setOnClickListener`（已知坑 §16）
- [x] **失焦 UP 外泄**：非焦点画布第一下只切焦点后，UP 仍被注进刚失焦的 App（地图里多点一下）/ 空画布顺带弹选择器 → `armed[w]` 门闩：仅 DOWN 时即焦点的画布才放行后续事件
- [x] **高德铺不满**：小尺寸怪宽高比 VD 上应用走 letterbox 兼容模式，按手机尺寸渲染居中留黑边 → 部署成功后 `am compat enable FORCE_RESIZE_APP + NEVER_FIX_ORIENTATION <pkg>`，清空槽 `am compat reset`
- [x] **应用跳主屏**：`launchOnDisplay` 从未 force-stop（已知坑 #5），`am start` 对已在运行应用静默投递主屏实例 → 部署前先 `am force-stop`；`selfHeal()`（目标在主屏用守护进程 moveRootTaskToDisplay 搬回）加进 30s tick 周期跑
- [ ] 用户验收：空画布点大按钮弹选择器、长按已选画布换应用；高德铺满画布（无黑边）；应用不再跳到手机主屏；若有残留回传 logcat（SeagullPipBoard 焦点切换 / SeagullRootOps ensureOnDisplay / am compat 日志）

### P2-10 批次 P 三轮复盘修复 🟡 代码已写，typecheck + 153 项自检通过，推送待发
用户原话："帮我全部代码复盘三次找bug"。三轮：并行分组精读 → 亲自复核 → 自检/交叉验证。确凿 bug 分级修（崩溃 → 数据丢失 → 红线 → 泄漏 → 健壮性）：
- [x] **P0 崩溃 ①** `BallService.longPressRun` 无 `FLAG_ACTIVITY_NEW_TASK`：从 Service 上下文起 Activity 秒崩（Android 12+ 更严），onDestroy 补 removeCallbacks；`snap()` 前先 `model.load()` 修快照回写覆盖新配置
- [x] **P0 崩溃 ②** `VirtualDisplayActivity` onCreate 没 `host.attach(this)`：回调里拿宿主=null；su 探测移后台线程；`append` 改 synchronized + 回主线程 setText
- [x] **P0 崩溃 ③** `Uri.fromFile()` 发安装 intent（targetSdk 24+ = FileUriExposedException）：纯 SDK 自绘 `SeagullFileProvider`（manifest + res/xml/file_paths.xml，零依赖不引 androidx）
- [x] **VD 故障态** `VirtualDisplayHost.create` 传 AUTO_MIRROR（设备分身屏）→ 去掉；displayId 取不到时 release 再返回
- [x] **焦点状态错乱** `PipBoard.switchFocus` 未撤销来源槽的 armed/longFired（切换后旧槽继续吞手势）；`requestConsent` 去重 + su 探测移后台；`pollToken` 覆盖前 stop 旧 projection；onDestroy `ui.removeCallbacksAndMessages(null)`
- [x] **am start 误判成功** `RootOps.launchOnDisplay` 只判 "无 Error"：`Warning: Activity not started...` 既无 Error 也无 Exception 会把"没起来"当成功 → 要求正向 `Starting` 且无 Warning/Abort；包名/组件名经 `safeComponent` 白名单才进命令
- [x] **触摸变换方向反了** `TouchTransformer.scaling` 注释说 dst→src，代码算的 src→dst（VD 模式会放大而非裁切）→ 纠正为 src/dst 并更新文档；`TransformCheck` 重写为 54 项（方向往返断言钉死）
- [x] **解析器漏任务 = 自愈失效** `StackScan` 同一 display 被 `displayId=0 stacks=2` 尾随内容覆盖成 -1（taskOnDisplay 全判"不在"→ 反复 force-stop 停掉用户应用）→ `leadingInt` 段头容错 + `lineHasPkg/segHasPkg` 包名边界匹配（com.foo 不再撞 com.foobar）；`TaskScan` 同源改边界匹配；`StackListCheck` 重写 30 项
- [x] **TaskMover.frontTask 找不到任务**：正则只认 `taskId=`，真实 dump 是 `Task{#42}` → 两种都认
- [x] **热区互抢** MiniPlayer 三按钮共用 TouchDelegate：第三个 expandHotZone 把前两个的有效区顶掉 → `MultiDelegate` 合派 + `installHotZone()` 钳回行边界（行外 1px 属于画布/底栏，不抢）
- [x] **会话泄漏** `MediaListenerService`：onSessionDestroyed/onListenerDisconnected 先 `unregisterCurrent()`；`HomeActivity` sink 恒单例 + onDestroy `removeSink`（旧实现每次 onResume push 一整个 Activity）
- [x] **主线程枚举应用** 每秒 tick 读配置时 `new LauncherModel(ctx)` 跑全量 `loadApps()`（每应用一次 loadLabel IPC）：新增 `LauncherModel(ctx, false)` 只读存档重载，歌词/天气/悬浮球/触摸阈值/pinStatic 之外全部切过去
- [x] **天气链断** Weather TICK 在 weatherAuto=false 或 ctx==null 早退时 armed 留在 true → 20 分钟链断掉，桌面不重启再也不刷新
- [x] **窗口卡片泄漏** WindowService 重复 START_CARD 不关旧卡（悬浮窗/VD/投影全泄漏）；无 projection 时空转前台服务常驻 → close 时 stopService；WindowCard.close 顺手停服务
- [x] **LauncherModel 数据脏** widgets 存档 `optInt` 把 JSON null 读成 0（时钟悄悄复活）+ toggleWidget 不校验范围；factoryReset 漏掉全部标量（字号/透明/外观/歌词/天气/分割权重，实测"恢复出厂"后字号还停 130%）→ `resetScalars()` 补齐
- [x] **悬浮球跑出屏幕** ballX/ballY 恢复时只判 <0，>屏宽的脏值 + FLAG_LAYOUT_NO_LIMITS 直接渲染到屏幕外（用户以为服务挂了）→ 钳回 [0, 屏-球径]
- [x] **桌面拖文件夹按名定位** DesktopView `dst.split(":")` 找名字相同文件夹会串，且 model() 可能为 null → 走 model.addToFolder/mergeInto，先判空
- [x] **su 悬挂 = ANR 源** Caps.exec 无超时，KernelSU 弹窗没人点时主线程被钉死 → 3s 超时 + destroyForcibly + 输出 256KB 上限
- [x] **私有 socket 无鉴权** RootMain 任意 uid 可发指令（拉起虚拟屏/注入触摸的特权通道）→ peer uid 只放行 root/system/shell；单行 64KB 上限，超长行读干再拒
- [x] **协议脏报文** PrivCodec.split(" ") 吞尾随空串；MOTION 的 count 与实参不匹配时静默只取前几段 → split(-1) + 长度必须严格相等
- [x] **QuickBar NPE** host.model() 返回 null 时 `m.quickbar.size()` 秒崩 HomeActivity → 返回空 View
- [x] **自检泄漏** SelfTestMirror 中途 return 不停 mp（前台服务+投影授权活到杀进程）→ safeStop + 正常出口补 mp.stop()；`autoPip` 死代码（prefs 里从未写入此 key）清理
- [ ] typecheck + 全部自检（153 项）已过；commit/push/CI 轮询、证书核对待做

---

## 明确不做

| 项目 | 原因 |
|---|---|
| 账号 / 登录 / 注册 | 需求明确砍掉 |
| 会员 / PRO / 兑换码 / 支付 | 同上 |
| 云端存档 / 分享码 | 同上 |
| 开机动画云端生成 | 依赖账号体系，可保留纯本地版 |
| 平台签名才能做的系统改写 | 公开版不可达（见 FEATURE-MATRIX 第六节 D 类） |
| 破解 / 绕过原版激活 | 不做 |

---

## 已知坑（写代码时注意）

1. **`PREFS` 必须只有一处定义** —— 曾经两个文件各用各的名字，数据互相看不见。
2. **`commit()` 优先于 `apply()`** —— 首次启动立即需要落盘时，`apply()` 可能还没写完进程就被回收。
3. **root shell 看到的 `/data/data` 是过滤后的挂载命名空间** —— 从外部 `ls` 判断应用数据是否存在会误判。
   要判断持久化状态，让应用自己打日志（`SeagullDiag`）。
4. **`am force-stop` 一次只能带一个包名**。
5. **`am start` 对已在运行的应用会静默投递到主屏实例** —— 搬屏前必须先 `am force-stop`。
6. **`DesktopView` 只能有 `(Context, Host)` 一个构造函数** —— 多个重载会导致 `reference to DesktopView is ambiguous`。
7. **lambda 捕获的局部变量必须 effectively final** —— 需要重赋值时先算好再赋给 `final` 变量。
8. **取色一律用 `Skin.c(R.color.x)`** —— `getColor()` 拿到的是资源固定值，主题切换后不变；
   自定义 View 里也不能用 Activity 的 `getColor`。
9. **`LauncherModel.load()` 开头必须有 `reset()`** —— 少了它 `widgets/folders/tasks/pinned`
   每次重读都追加一遍，越用越胖。
10. **手势导航条占屏幕底部约 40px** —— 布局要留底部 inset。
11. **`dumpsys activity activities` 的 display 归属**：按 `Display #N` 段头切分，
    后续 `* Task{...}` 行归当前 N；Task 行本身**没有** `displayId=` 字段（少数 ROM 例外，
    `TaskScan` 两种都认）。
12. **`am stack list` 不能按 `displayId=` 分段** —— 它逐行描述 stack 属性，stack 行里就带
    `displayId=` 字样，看到它就切段会把同一个 stack 后面的 task 行切丢。
    正确口径：`displayId=N` 的 stack 自身成段头，`stackId=` → `taskId=` → `*TaskRecord{}` /
    `topActivity=` 依次归属当前段（见 `StackScan` + `StackListCheck` 12 项）。
13. **SurfaceView 塞进 View 卡里绝对不能 `setClickable(true)`** —— 一旦可点击，
    它会在 dispatchTouchEvent 最前面判定可点击并吞掉整块区域的触摸，宿主的
    长按/空态按钮/触摸转发全死（批次 N 选择器失效就是这个）。SurfaceView 保持
    不可点击，所有触摸收在卡容器的 OnTouchListener。
14. **失焦画布的第一下触摸只切焦点，后续事件也要拦** —— 只拦 DOWN 是不够的：
    同一手势的 UP 会顺着 `slot.onTouch(e)` 被注入刚失焦的 App（凭空多点一下），
    空画布还会顺带弹选择器。用 `armed[w]` 门闩：DOWN 时即焦点才放行 MOVE/UP。
15. **`am start` 搬屏前必须先 `am force-stop <pkg>`**（已知坑 #5 的执行）——
    `launchOnDisplay` 若不做，singleTask 应用会复用主屏老栈，画中画黑屏、
    手机主屏反被应用盖住（"返回桌面也显示不了"）。见批次 O。
16. **小尺寸 / 怪宽高比虚拟屏上应用会 letterbox** —— 按手机尺寸渲染居中留黑边
    （"高德铺不满"）。root `am compat enable FORCE_RESIZE_APP <pkg>` +
    `am compat enable NEVER_FIX_ORIENTATION <pkg>` 解掉；`am compat reset <pkg>`
    在清空槽时还原，别污染主屏。

---

## 环境依赖清单

| 依赖 | 用途 | 备注 |
|---|---|---|
| `aapt2` (arm64) | 资源链接 + 生成 R.java | Termux 需手动放 |
| JDK 17+ | javac | `JAVA_TOOL_OPTIONS=-Duser.home=$HOME` |
| `d8` (R8 9.5.20) | dex 转换 | 旧版 R8 8.2.2 有 NPE |
| `apksigner` | 签名 | 自动生成 debug keystore |
| `android.jar` (API 33) | 编译引导类路径 | 放 `libs/` |
| `zipalign` | 对齐（可选） | 缺失时跳过，apksigner 输出本身已对齐 |

### P2-11 批次 Q 两个画布问题修复（VD 嵌套 / 高德黑边）🟡 代码已写，typecheck 过，真机待验
- [ ] 用户验收 ①第二画布里套着第一画布：根因是两块画布共用同一个 MediaProjection 会话 —— 一个投影会话只能建一块虚拟屏，第二块 `createVirtualDisplay` 会把第一块的画面"复印"过来。修复见 PipBoard.pollToken（同一次授权结果取两份独立 MediaProjection，proj[1]/proj[2] 各建各 VD）+ 共屏检测网（两槽握同一 displayId 直接拆本槽并留 error 日志）
  - 验证：双画布各选一个应用，`dumpsys display | grep -i virtual` 应出现 **2 条** seagull-pip1 / seagull-pip2；logcat 抓 `SeagullPipBoard` 两份投影会话就绪
- [ ] 用户验收 ②高德四周黑边：根因不是 VD 尺寸，是密度（densityDpi≈440 传给 366px 宽小屏 = ~85dp 视口，应用按小屏布局/触发 size compat 居中留黑边）。修复见 PipBoard.dpiFit()：画布像素折成 ~280dp 基准反算 dpi（366px @ ~209dpi），宽高两侧都钳，≥mdpi ≤设备默认；am compat FORCE_RESIZE_APP + NEVER_FIX_ORIENTATION 保持
  - 验证：两块画布分别跑时钟看是否各自铺满（时钟 = App  laying out normally）；再跑高德，看黑边是否消失。若时钟仍黑边 → 是 ROM 层 letterbox，加 `am compat enable FORCE_RESIZE_APP` 未生效，抓 `dumpsys activity containers | grep -A5 sizeCompat`
- [ ] 已删「点击接管」TextView 覆盖层（用户：界面只要两个画布，别加多余东西）；非焦点画布只剩环境光遮罩 + 焦点描边
- [ ] 注意：VD 依赖 TRUSTED 直建（DisplayManager 6 参公开重载，API 33+，角色授予需真机验证）；TRUSTED 失败时走投影路径，两槽各自一份会话

### P2-12 批次 R 实验台回灌（CarWithX 建屏三铁律 + 锚点 + 缺席重拉）🟡 代码已写，typecheck/自检过，真机待验
- [ ] 用户验收 ①铺满：建屏首选已改为 flags=0 私有屏直建（日志 `私有屏直建成功 flags=0`）；dpiFit 保持。验证：两块画布分别跑时钟看铺满；仍黑边则抓 `dumpsys activity containers | grep -A5 sizeCompat` + `logcat -s SeagullMirror`
- [ ] 用户验收 ②回桌面不再消失：锚点常驻（`logcat -s SeagullAnchor` 应见 `锚点就位 task=N displayId=M`）；`dumpsys display | grep -i virtual` 仍 2 条；回桌面 30s 内被拉回主屏的应用自动搬回（`桌面自愈 槽 N: 目标已在虚拟屏`）
- [ ] 用户验收 ③画布黑屏自愈：在画中画里按返回退出应用，60s 内画布应自动重拉该应用（`logcat -s SeagullMirrorHost` 见 `应用缺席 → 重拉`）；重拉 60s 节流，连续退出只补拉一次
- [ ] 双槽护栏：两个槽绑同一个应用时，自愈绝不动对槽实例（日志 `目标任务在其他虚拟屏 d=N，不动`）
- [ ] 投影撤销不误拆：录屏授权撤销后，私有屏/TRUSTED 屏的画中画应继续活着（只有投影屏才拆）
- [ ] 授权链退化确认：flags=0 直建成功时全程不应弹录屏授权框（这是本批次的 UX 核心收益）

### P2-13 批次 S 遗留：私有屏弹回检测 ⚪ 等真机证据
- [ ] 风险：singleTask 目标（网易云）若被系统从 flags=0 私有屏弹回主屏，ensureOnDisplay 搬回会 3s 一次循环（move 非重拉，负载可控但治标）。判据：logcat 见 `桌面自愈/自愈` 连续出现 `目标任务不在虚拟屏` + 主屏冒全屏应用
- [ ] 修法（有证据后做）：ensureOnDisplay 对同一槽连续 N 次（3 次）搬回后仍不在目标屏 → 判定该私有屏不收留此任务 → 自动拆屏按三路重排升级到 TRUSTED 重建
### P2-14 批次 S 遗留：Android 14 录屏 token 单次有效 ⚪ 低优先（兜底路径）
- [ ] API 34 上 resultData 一次性：pollToken 第二次 getMediaProjection 必抛 SecurityException，现有 catch+共用降级+日志在位（嵌套画面风险仅存在于私有屏+TRUSTED 都失败且 Android 14 的组合）
- [ ] 根治：needProj 且 API>=34 时连续弹两次授权（每槽各一次），token 各自消费

### P2-15 批次 T 全库复盘修复验收（安全 3 / 正确性 8 / 性能 3 / 健壮性 2）🟡 代码已写，typecheck/自检过，真机待验
- [ ] SysOps 白名单：设置→「强制停止应用」输 `com.foo; rm -rf /` / 空串 / 非法包名，应 toast「参数不合法」且不执行；合法包名 force-stop 仍正常（`FAIL/OK` 文案不变）
- [ ] RootMain 双 uid 修复（重点）：普通安装下 daemon 现在应接受本家连接——`adb shell` 直接 `logcat -s SeagullPrivd` 重启 app 后应无「拒绝非特权 peer uid=10xxx」；同时确认 adb shell 连接仍被拒（uid=2000 不再放行）
- [ ] 点图标启动：桌面图标 / Dock / 文件夹内图标点开应用应真的启动（旧实为静默失败）；`logcat -s SeagullModel` 不应再出现「启动失败 … AndroidRuntimeException」
- [ ] 布局页列表：设置→桌面→布局，「桌面布局」应立即列出 7 个模式（旧实现永远空白）；点切换 + 组件开关仍正常
- [ ] 「开机自动回桌面」开关关掉后重启，桌面不应被拉起（旧实现恒 true）；开启仍拉起
- [ ] 组件条长按加组件：应能加「歌词」「快捷栏」（旧实现点了没反应）；加满 4 个继续加应 toast「组件都放满了」
- [ ] 任务搬屏：双槽下收回/拉回，目标应是正确屏上的任务（displayId 边界修复）
- [ ] 同名文件夹：建两个同名文件夹，桌面应各占一个图标（旧实现只显示一个）
- [ ] 配置导入：喂一份语法对、语义错的 JSON（缺必填字段的壳），导入应失败且重启后配置保持导入前的值（旧实现会污染存档）
- [ ] 恢复出厂：改字号 130% / Dock 全配置 / 菜园 / 小白点 / 海鸥岛 / 天气城市 / 歌词 / 触摸阈值后恢复出厂，全部应回默认值（旧实现只回 16 个标量）
- [ ] 性能体感：连点多个设置开关、长按拖动图标，主线程不应再有 commit() 同步卡顿；桌面反复重画图标不重新解码（省电流量无回归）
- [ ] 歌词长播 10 分钟以上，歌词行应仍跟上播放进度（15 跳锚定修复漂移）
- [ ] 换肤/换壁纸来回切多次，`dumpsys` 看 DesktopView 实例不累积（sink 泄漏修复）；画中画 Surface 无重复（cancelPending 修复）
- [ ] 检查更新→下载安装包：文件名形如 `seagull-1.1.apk`（tag_name 消毒），落盘 `files/updates/`，安装 intent 正常弹出

### P2-16 批次 T 遗留：代理发现但未亲自复核的项 ⚪→✅ 批次 V 已清账（坐实 12 处修复 / 杀 14 项误报 / 2 项架构级转 P2-18，详见 DEVLOG 批次 V）
- [x] GardenActivity：dp(ballX) 双倍换算坐实已修（ballX 是像素）；时钟不走字坐实已修（秒级 ticker）
- [x] BallService：长按后松手 tap() 双触发坐实已修（longFired）；tap 区域判定杀（slop 逻辑成立）
- [x] RootPanelActivity：envInfo 2×su + hasRoot 冷调压主线程坐实已修（全挪后台）；「reload su×2」不存在（杀）
- [x] VirtualDisplayHost：create/release 跨线程竞态坐实已修（synchronized）；volatile/attach 前 ISE 杀（不可达）
- [x] WindowTestActivity：refresh 主线程 su 坐实已修；getDisplay NPE 杀（catch Throwable 兜住）
- [x] Lrc：BOM 坐实已修；超长 mm NFE 崩主线程坐实已修（复核中新发现）；[mm:99]/重复时间戳杀（宽容解析/设计内）
- [x] Pinyin：土耳其 I 杀（已全程 Locale.ROOT）；输入上限杀（缓存 400 上限）
- [x] Theme：accent 校验杀（两路径有 try/catch，无裸 parseColor）
- [x] MediaListenerService：通知正文进 logcat 坐实已修（隐私）；playPause 竞态杀（两向 no-op）
- [x] Wallpaper：流泄漏 + 孤儿文件坐实已修（try-with-resources / removeWall 连带删文件）；主线程解码坐实转 P2-18；purgeWalls 杀（函数不存在）
- [x] SettingsSection：HHMM 730 误解析坐实已修（按 HHMM 口径）；delayMs int 溢出坐实已修（long + 7 天上限）；-1 永不到点杀（describe 可见可编辑）；Skin.apply 时机坐实已修（render 前补）
- [x] SelfTest：亮度/音量副作用坐实已修（亮度还原 / 音量改只读）；mirror 校验杀（taskOnDisplay 在位）
- [x] TaskEngine：name 重算杀（触发是持久化枚举字段）
- [x] HomeActivity：死 prefs 已删；island sink 双轨杀（设计内多订阅）
- [x] DesktopView：dispatchDraw 每帧分配坐实已修（预分配）；空文件夹 AIOOBE 杀（双层修剪）
- [x] RootMain：thread-per-connection 维持记录备查（连接数固定 + 空闲看门狗）
- [x] BootReceiver：更新路径无视开关 + 开机任务被 autoHome 连带吞坐实已修（开关只管拉界面，任务只在真 BOOT）
- [x] LauncherModel：loadApps 主线程坐实转 P2-18；WallpaperActivity loadLabel 杀（类不存在）

### P2-18 批次 V 坐实但架构级的项（下批专项）⚪ 未动
- [ ] loadApps() 异步化：6 个页面 onCreate 主线程全机枚举（Home/Search/AppList/SettingsHub/SettingsSection/VirtualDisplay），bloaty 设备 queryIntentActivities 100ms+；需给各页补占位渲染 + 回调刷新
- [ ] 壁纸后台解码管线：loadForScreen 在 Garden/Desktop/Home onCreate 同步 decode（已降采样但仍是主线程解码）；连带三处渲染时机改造
- [ ] 附带口径：上方两项做完后，RootPanel/WindowTest/VirtualDisplay 的后台线程模式（isFinishing 检查 + 回贴 UI）可作为统一范式推广

### P2-17 批次 U CarPlay 换皮验收（skin-only：预设 + 圆角 + 字号）🟡 代码已写，typecheck 过 + 123 项自检过，真机待验
- [ ] 新装/恢复出厂默认「苹果互联」；主题页可切到其他预设并切回，色值齐全
- [ ] 外观页强调色：自定义颜色覆盖 leaf 时，底仍是中性灰（不串色）
- [ ] 桌面圆角：编辑条/chip/dock 把手/组件卡/快捷栏为圆角或胶囊；应用页行、设置页行、搜索输入同
- [ ] 画中画两块画布 Surface 保持方角（预期），标题条与浮动卡片颜色跟随主题
- [ ] 小字号可读：QuickBar、应用列表、应用详情副文案在新字号下不拥挤
- [ ] 版本升级覆盖安装（旧随机签名包→新包需先卸载一次，装后确认默认主题=苹果互联）

### P2-19 LSPosed 模块验收（画中画应用强制横屏 / 跨屏注入）🟡 代码已写，真机待验（批次 AF 更新口径）
- [ ] 装新包（**版本信息页应显示 `1.0.<短哈希>`**；若还是 `1.0` 说明装的是旧包，先解决这个）
- [ ] **设置 → 系统 →「LSPosed 模块自检」**（批次 Z 新增，免 logcat）：先用一次高德 /
      网易云，再点它。报告会逐进程给「已注入 ✓ / 未注入 ✗」，未注入会点名该补勾哪个包 ——
      以后反馈带上这一段即可，不必接 adb
- [ ] LSPosed 管理器出现「海鸥桌面」模块 → 启用 + 作用域勾上高德 / 网易云 / SystemUI
      （**重点**：作用域是启用时快照的，批次 W~X 期间新增过的包名可能没进已保存的名单，需手动补勾）
- [ ] 自检里出现 `handleLoadPackage: com.autonavi.minimap`。一条都没有 → 模块没被注入，
      与本仓库代码无关，只查管理器
- [ ] 再看到 `已挂载 … → H1/H2/H3 窗口语义` + `H2 hookOrientationOverride OK`，
      且没有 `H1 失败` / `H2 失败`（批次 Y 起三段各自 try/catch，失败会单独点名）
- [ ] 强杀高德（`am force-stop com.autonavi.minimap`）→ 重开 → 画中画部署：横屏铺满、两侧黑边消失
      （批次 Z 起 `relaxCompat` 提前到起进程之前，本次部署就吃到 FORCE_RESIZE_APP +
      NEVER_FIX_ORIENTATION；以前要部署第二次才生效）
- [ ] **（批次 AF）网易云画中画里点歌词/封面等页面**：应用闪到主屏后 **2.5s 内自动回画中画**
      （tap 自愈扑空时由常驻巡检兜住；`logcat -s SeagullCar` 应有 `巡检搬回 槽 n: 已搬回…`）
- [ ] **（批次 AF）跳走后返回桌面**：画布不再永久黑屏（第④搬运通道 dumpsys 兜住
      "am stack list 解析不出 + 守护进程失败"的设备）
- [ ] **（批次 AG）C0 总闸生效**：画布里点歌词/封面应**直接不跳**（不再依赖 2.5s 搬回）；
      自检报告「displayId 注入」应 >0 次 —— 0 次 = 模块没注入目标进程（回查作用域）
- [ ] **（批次 AH）部署后 2~5s 内自动铺满**：搬任务路部署的应用不再留黑边
      （布局抖动强制重排）；铺满后触摸位置自动归位
- [ ] **（批次 AJ）密度抖动触发重建**：部署后 ~3.5s 和 ~6.7s 各有一轮密度 ±8 抖动，
      画布内应用 activity 重建（不杀进程、音乐不断）；网易云的竖屏烙印
      （反编译坐实：base/b 按 display 0 宽高比烙 PORTRAIT override）应在重建后
      被 D 段改写为横屏 → 8 秒内铺满
- [ ] **（批次 AJ）D 段证据行**：logcat -s SeagullLsp 出现
      `D 改写 applyOverrideConfiguration: 竖屏 → 横屏 (com.netease.cloudmusic.base.b…)`
      —— 没有这行 = 模块没注入网易云进程，先查 LSPosed 作用域
- [ ] **（批次 BB）进应用自动收起导航栏**：点画布 / Dock「地图」「音乐」进应用 →
      底部导航栏滑出、画布满屏（应用窗口跟着长高）；键条点「导航栏」浮层唤出 Dock，
      再点收起；点「桌面」/「首页」回分屏 → 导航栏自动回原位
- [ ] **（批次 BB）网易云黑边**：搬屏路径现在也会先写 FORCE_RESIZE_APP（旧版只有
      冷启动路写，搬屏路整个跳过 —— 截图坐实的左右 ~9% 对称黑边真因）。
      进网易云 8 秒内要么即时重排铺满，要么巡检冷启动修复铺满；
      若冷启动后仍对称黑边 = 应用内部固定宽高比，另案处理（回报截图即可）
- [ ] **（批次 AI）触摸归位（实锤修复）**：重启手机（换新守护进程）后，画布内点击
      应准确 —— 若 setDisplayId 反射失败，守护进程现在拒绝注入并自动退回
      `input -d` 命令通道，绝不再静默把事件注到主屏
- [ ] **（批次 AI）部署 6 秒后自动铺满**：铺满巡检会探测窗口帧，未铺满自动冷启动
      修复（logcat -s SeagullCar 看「铺满巡检 槽 n: …」）
- [ ] **（批次 AI）画中画体检**：设置 → 系统 → 画中画体检，截图报告即可反馈
      （窗口帧 + 铺满% + 结论；「画中画修复」= 手动冷启动最后手段）
- [ ] **（批次 AH）触摸归位**：高德/网易云在画布内点击位置准确（此前因应用不满
      画布而全偏）
- [ ] 高德内部横竖屏状态机与 WM 无死循环冲突（观察 10 分钟导航）
- [ ] 名单外应用（勾选作用域但不在 TARGETS）不受影响
- [ ] 弹窗/透明页被拉横屏的实际体验确认（车机场景预期可接受）

### P2-20 批次 C 驻车桌面（小米 SU7 风格）验收 🟡 代码已写，typecheck + 19 项自检全过，真机待验
> 二十行功能表见 `FEATURE-MATRIX.md` 九节；批次记录与三轮复盘见 `docs/DEVLOG.md`「批次 C1–C3 … 批次 C — 对齐清单与总体复盘」，
> 批次 C11（地图预览等比摆位 + 全息玻璃融合、音乐卡退役）与 C12（四块任意摆位 + 组件管理增删复位）、
> C13（预览换 TextureView：完整画面 + 与主页同一个四角圆角）、C14（缓冲几何钉成屏尺寸：整块画面 + 驻车页共用底栏手势）、C15（拖动回弹修复 + 预览列不留占位 + 组件字色可自定义）、C16（驻车页挂第三方小组件 + 音乐组件独立并点进画中画 + 组件文字重色）、C17（壁纸页删除并入驻车页：桌面只剩一页）见同文件末段。
> 借面五条纪律（不许 resize、缓冲几何必须等于屏几何 / 记账先清 / 废板不动共享槽 / 异步失败要改口 / 融合只许用雾不许用裁切）
> 见 `docs/AI-GUIDE.md` §4.7，出任何黑屏先按它对照；
> 桌面块摆位与拖动的四条口径（同一套 Drag/BlockPlace、只存比例、拖动中不重算、松手先重摆再落盘）见 §4.9。

- [ ] **页序与合并（批次 C17）**：开机落画中画主页，左滑一页是驻车桌面（**全桌面只有这一页**），再左是负一屏，右滑是全部应用；
      设置里不再有「启用驻车首页 / 开机就停在这页」两行（页面恒在）；升级安装（不清数据）后驻车页上**只有一个时钟**（大时钟），
      老用户的组件摆位/显隐/字号原样生效，时钟块可在「编辑桌面 → 桌面组件…」打开
- [ ] **车名/副标题**：改成任意字符串（中文、超长、带 emoji）→ 实时预览生效、重启不丢、不溢出压到车辆
- [ ] **车辆图三条路**：①上传一张白底截图 → 抠白/裁边/羽化三级生效，边缘不出现「贴在壁纸上的矩形」；
      ②内置车型（当前 `assets/veh/` 为空，应显示「这台机器没有打包车型素材」而不是崩溃或空白）；
      ③删掉上传图 → 自动回落自绘剪影，不留破图
- [ ] **位姿**：三条滑杆（左右位置 / 地面高低 / 车辆大小）改完即生效、重启不丢；放大时车只往上长、
      不往地下沉（地面线锚定）；换壁纸、换主题后车还在原来那条线上
- [ ] **借面导航**：先在画中画主页槽 1 挂载高德 → 右滑驻车页应看到**实时**导航画面，
      滑回主页两块画布**都要还有画面**（这是 Y5 事故面：借面把主画布掏空）；root 屏与投影屏两条通道分别验一次
- [ ] **借面尺寸红线**：驻车页预览框尺寸与主页画布明显不同，但导航画面**不许因此重建/黑一下**（只换面、绝不 resize 虚拟屏；
      批次 C13 起这块面是 `TextureView` 的 `SurfaceTexture` 包成的 Surface，批次 C14 起它的**缓冲几何被
      `CarSideView.pinBuffer` 钉成 `outputSize()` 那个分辨率**（逐像素等于屏），而我们**不给它设任何变换矩阵**；
      VD 本身一个字节都没动，项目里也不再有 `setFixedSize`）
- [ ] **还面**：驻车页 → 回主页、进设置、进画中画实验台 / `MirrorActivity`、退后台再回来，
      任何一条路走完主页画布都能在 1~2s 内恢复；logcat 不应出现「废板改共享槽输出归属」
- [ ] **等比完整摆位（批次 C11 只管好了框的比例，「不裁」要靠 C13 那步自己算缩放）**：槽 1 挂竖屏高德、槽 2 挂横屏视频，各右滑看一次 ——
      两种比例下地图都应**整块完整**缩进显示画布（宽或高某一维刚好贴边，另一维留空），**右上角那一截不再被切掉**，
      车辆图层与底栏不被推走；同一比例反复滑动预览窗尺寸不该变（`fitInside` 幂等）
- [ ] **全息玻璃融合**：开着玻璃时**看不见卡片底板边框**，地图四周散进身后壁纸，像浮在玻璃里；
      五个滑杆各拉一遍确认看得懂 —— 地图浓度（画面本体透明度）、中心清晰度（中间留多少雾）、边缘雾化
      （雾往中间堆多快）、边缘消散宽度（外沿那条过渡带的宽度，0 = 整幅均匀薄雾）、雾化半径（玻璃糊得多细，0 = 不糊）；
      改完滑杆重启不丢，且**不许出现「预览窗边缘一条硬线」**
- [ ] **关掉玻璃回到 C7 观感**：「全息玻璃」关掉 → 卡片底板回来、预览压暗滑杆重新生效（开着玻璃时压暗不管预览，
      因为玻璃自己已经按同一份遮罩取过色了）；「预览弱覆盖」只在关玻璃时参与
- [ ] **玻璃不拖心跳**：驻车页停 10 分钟不做任何操作，`MapGlass` 一次都不重算（签名没变）；
      翻页 / 换壁纸 / 换主题 / 拖滑杆时应各重算一次，且**不崩在 `drawBitmap`**（源矩形为 0 或越界是这类事故的面）
- [ ] **音乐卡已退役（批次 C11，用户：「那个音乐组件就不需要了」）**：驻车页右侧不该再出现任何音乐区/播放按钮，
      设置里「音乐控制谁」这一行也没了；`carMusicSlot` 按 §4.8 仍留着（照常 save/load/恢复出厂 = 2，只是没人读它了），
      老用户配置档导入不许报错
- [ ] **点画布进全屏**：设置里逐槽开关生效后，分屏态点槽 1/槽 2 分别按配置进或不去全屏单应用
- [ ] **壁纸页底栏**：默认收起 → 点一下露出 → 停留设的毫秒数后自收；期间主页/Dock 一切正常，
      **画布尺寸不应因此变化**（说明没偷改 `pager.bottomMargin`）
- [ ] **借不到就退卡片（第 4 轮新签的行为）**：root 屏那一路故意制造一次挂面失败（比如守护进程掉线）→
      驻车页 1~2s 内自动退回自绘卡片并还面，**不许出现「黑面 + 每秒闪一次卡片」**；回主页点一次那块画布后
      再右滑应能重新借到（`logcat -s SeagullMirror` 有「借出挂面失败」但只那一次）
- [ ] **车辆图每帧成本（第 4 轮改的缓存）**：驻车页反复左右滑动 20 次不掉帧；换车型/换上传图/调后处理滑杆
      仍然立刻生效（`VehicleArt.forget()` 作废了每帧结论）；知道一条取舍：拿 adb 直接替换
      `filesDir/veh/` 里的同名图不会立刻反映，重启桌面才认
- [ ] **导入导出带图**：导出 JSON 发给另一台机（或先导入回自己）→ 车图与配置一起回来；
      超 2MB 的原图应「只导配置、不带图」并给出提示；导入无图旧档不应清空当前车图
- [ ] **自由摆位（批次 C12）**：预览窗、此刻列、这台车列、车身四块各自长按起拖，摆到四角与正中各一次 ——
      往左拖到底**不许变成翻页**（`Drag` 在长按起拖那一刻就 `requestDisallowInterceptTouchEvent`），
      松手后重启桌面位置一位都不丢；贴边时留出 8dp，字与阴影不被切掉
- [ ] **捏合缩放预览窗（批次 C12）**：拖到最小（0.4）与最大（2.5）各一次，画面仍是**完整原比例**
      （只许整体变小，绝不允许出现「读一块」那种裁切）；松手后滑回主页，那块画布画面照常，
      借面没被这次缩放打断（框变大只是让 `pinBuffer` 补钉一次，面没有重建）
- [ ] **完整画面 + 四角圆角（批次 C13，用户原话：「要四角圆角，跟主界面一样」「要的是地图的所有界面显示」）**：
      ①预览窗四角与主页画布**同一个半径、同一种圆法**（`PipBoard.CARD_CORNER_DP` = 20dp，都走
      `Skin.roundCorners`），四角不透出方边；②槽 1 挂横屏、槽 2 挂竖屏各看一次 —— 画面必须是
      **那一屏的完整界面**（状态栏、底栏、路的两侧都在框内），不许再出现「只剩右上角一块」；
      ③把导航界面滚到四个边角各一次，驻车页看到的应当跟着走 —— 这条是「完整」唯一可信的验法；
      ④拖拽、捏合、来回翻页 20 次，画面都不该闪黑或重建（`TextureView` 的纹理只在离页时销毁）
- [ ] **C13 的两条新风险（真机必查，容器里判不了）**：①root 路借面走的是
      `PrivClient.surface(d, sf)`，那块 sf 现在换成 `SurfaceTexture` 包出来的面 —— 主页快照 Y5
      已经这么用过一次，但驻车页这条是「借出去」而不是「快照态」，挂不上时 `borrowHealthy` 应改口、
      1~2s 内退回卡片且**不每秒闪**；②预览缓冲不再是小框尺寸，最坏情况按整块屏分配
      （如 1000×700 ≈ 2.8MB），驻车页停十分钟看 `dumpsys meminfo` 不该持续涨
- [ ] **整块画面的最终裁决（批次 C14，用户原话：「不是只剩地图的一个角」）**：`adb logcat -s SeagullCarSide`
      应出现「预览缓冲钉成屏尺寸 WxH（视图 wxh）」且 W×H == `outputSize()`；此时预览窗里必须是
      **那一屏的完整界面**（状态栏、底栏、路的两侧都在框内）。**这一条判不了就先看日志**：
      日志有这行而画面仍缺一角 → `setDefaultBufferSize` 被这台 ROM 的合成器忽略，只能靠下面那条缩放兜底
- [ ] **守护进程缩放兜底是否生效（批次 C14b，两条保险中的第二条）**：`adb logcat -s SeagullPrivd` （守护）/
      `SeagullPriv`（客户端）里 SURFACE 那行应是「root 屏 <id> surface 已挂载 scale=1」；
      ①`scale=fail` → `Display#setScalingMode` 在这台机上被拒（隐藏 API / 只读），只剩缓冲几何那条；
      ②回执**完全没有 `scale=`** → 常驻进程还是老版（升级不代表守护已重启），客户端会记
      「守护进程未回执缩放」，此时画面完整性就**全靠 C14a 的钉缓冲**，那条日志必须同时在；
      ③两层都生效时**不许出现黑边**：SCALE_TO_FIT 叠在逐像素等大的缓冲上应该是 1 倍，出现黑边说明
      两边尺寸不一致（框被改过而没补钉），这是本批最可能的返工面
- [ ] **还面之后不许letterbox（批次 C14b 的反向风险）**：驻车页借面走 SCALE_TO_FIT，还面必须回 FREEZE；
      还完立刻在主页点那块画布的四个角与正中 —— 触摸落点与画面内容要对得上（§4.5 的坐标是按 1:1 算的，
      留着 SCALE_TO_FIT 会把画面缩进信箱，坐标就整体偏了）
- [ ] **捏大/拖小预览窗后仍完整（批次 C14a 的补钉路径）**：把预览窗从 0.4 捏到 2.5 各一次，
      每次松手后 logcat 应出现「… 尺寸刚被 TextureView 改回视图大小，补钉」，画面**不许跟着视图变小一角**
      （`TextureView.onSizeChanged` 会把默认缓冲尺寸改回视图宽高，这条是 C14 唯一的复位路径）
- [ ] **拖动不回弹（批次 C15 修的真 bug）**：把地图预览窗拖到页面上任意位置松手 —— 必须**停在松手的地方**，不许弹回原位；重启桌面后仍在那个位置（`carMapX/carMapY` 已落盘）。四个角各拖一次（贴边时留 8dp，字与画面不被切），往左拖到底**不许变成翻页**；捏合放大后松手也不许跳位（`endMove` 改成了先读后摆）
- [ ] **没画面时整列不出场（批次 C15）**：PIP 模式下把导航杀掉 → 驻车页右侧那块卡片**直接消失**，壁纸露出完整（不许留一块空圆角底板，也不许留「导航没在跑」那行字）；回主页把导航点起来再右滑 → 那块画面自己回来，不要手动翻两次。设置里选「氛围卡片」→ 静态卡片照旧常驻（那是用户明确要的，不是占位）
- [ ] **组件文字颜色（批次 C15）**：设置 → 驻车首页 → 文字颜色，六个预设逐个点一遍 —— 此刻列、这台车列、大时钟**同时**变；日期/农历/天气/副标题用同一支色变淡（不许出现「白字配灰字」两种色）；「跟随主题」应随换主题/日夜一起翻色；选黑色配亮壁纸、选纯白配暗壁纸各看一眼可读性；改完重启不丢，恢复出厂回「跟随主题」
- [ ] **驻车页底栏与壁纸页同逻辑（批次 C14c）**：驻车页默认收起底栏 → 点一下露出 → 停留设的毫秒数后自收；
      ①翻页到主页/全部应用不该残留"刚掀开"的状态（`onPageChanged` 归零）；②设置里那个开关现在管两张页，
      关掉后两张页都常驻显示；③驻车页里双指捏合预览窗**不许误触熄屏**（双指监视只归壁纸页）；
      ④画布尺寸不应因底栏掀起而变（没偷改 `pager.bottomMargin`）
- [ ] **主页快照那张图可能有同款双缩（C14 排查带出的新项，本批未动）**：`PipBoard.fitSnapTransform`
      按 `tv.getWidth()/vdW()` 算倍率设进 `setTransform`，而那块缓冲本来就是 VD 尺寸 —— 与本批删掉的
      `scaleFit` 是同一个形状。现在是"能看"的状态所以没动它；真机验快照直渲时留意：画布比屏小就该看到
      画面又小又居中留大边，画布比屏大就该看到画面被放大出框。任一条对不上，就把它按 §4.7 第 1 条改成
      「零矩阵 + 拉伸到视图」再验一次
- [ ] **车身把手（批次 C12）**：按住车拖只动车不动页；捏合只改车的大小；
      把手必须跟着实际占位盒走（车缩小后车身以外又要能翻页）。车与文字叠上了那是用户自己在调构图，
      本页不做碰撞避让（C.16 已标 ⛔）
- [ ] **组件管理（批次 C12）**：空白处长按 → 四行显隐逐行点一遍，藏起来的块收不到触摸，
      再长按空白必须能从同一处恢复；预览那一行点的仍是 `carSideMode` 三态（设置页那行看到的状态要一致）；
      设置页「摆位与组件」三行开关与页上菜单改的是同一份存档，哪边按过另一边立刻是对的
- [ ] **复位整页摆位（批次 C12）**：把四块全拖乱、捏乱，再按复位 —— 十个数回默认，
      车名、字号、玻璃参数、显隐一条都不该被动；恢复出厂之后再看一眼，摆位同样回位
- [ ] **桌面组件层回归（批次 C17：原壁纸页那六块整体搬进驻车页）**：六块 + 第三方小组件的拖动、双指缩放、选中把手、
      显隐清单必须和搬之前一模一样（重点：往左拖不翻页、重启不丢位、小组件缩放后位置不漂）；
      空白处轻点/长按不能被这层吞掉（长按要出「编辑桌面」）；停在别的页时 GPS/传感器/播放器轮询应当停掉
- [ ] **恢复出厂**：驻车页 48 个标量全部回默认（批次 C11 加了 6 个全息玻璃参数、C12 加了 7 条摆位与 3 条显隐、C15 加了 1 条字色；C17 删掉 `carHomeEnabled`/`carHomeBoot` 两条，计数 50 → 48；
      重点看车名/位姿/底栏毫秒数/时钟字体四项是否真的回位）
- [ ] **性能**：驻车页停留 10 分钟，`adb shell dumpsys gfxinfo com.seagull.carlauncher` 无持续掉帧；
      借面期间主页翻页动画不卡

- [ ] **桌面挂第三方小组件（批次 C16 落地，C17 收敛成唯一一套 host）**：空白长按 →「添加小组件…」、「编辑桌面 → 桌面组件…」末行
      都能加；加进来的组件**能拖、能长按改大小 / 移除**，重启桌面还在原位（记录仍是 `wallWidgetsJson`）。
      三个必验点：①**升级用户**（C16 版本挂过小组件的）升级后组件必须还在原位 —— 保留的是 0x5E59 那套 host；
      ②系统 bind 授权页（第一次挂第三方组件时弹）回执必须回到桌面（`CarHomePage.onActivityResult` → `DeskBlocks.REQ_BIND=0x5E01`），
      授权完立刻出现，不是要再点一次；③把组件所在 app 卸载后重进 —— 记录自动清掉、不崩不留空壳。
      已知取舍：恢复出厂只清记录不释放 id，系统记账里可能留几个孤儿 id，不占屏、不再现
- [ ] **音乐组件独立（批次 C16，用户：「不要和本地音乐组件弄在一起…点击是进入播放器的画中画界面」）**：
      组件管理里只剩一行「音乐组件（封面 / 歌名 / 歌手 / 歌词 / 进度）」，**本地队列那块不再出现**；
      放一首歌（QQ音乐 / 网易云 / 落雪任选）→ 封面圆角、歌名、歌手、歌词走马灯、时间与进度条都要对得上，
      ⏮⏯⏭ 对**正在放的那个 app** 生效；点卡片 → 直接进画中画并铺满播放器界面（不是本地曲库页）；
      已经在画中画某个槽里时点卡片 = 进那个槽；两个槽都占着要提示、**不许把别人踹下去**；没在放歌时点卡片
      弹「没有正在播放的音乐」。已知风险：正在出声的 app 若没装成可投屏应用，进画中画会落在空态，属系统限制
- [ ] **组件文字重色（批次 C16，用户：「所有组件文字不要用淡颜色…壁纸上面显示不清楚」）**：
      换成一张高对比照片壁纸，看桌面六块与驻车页两列 —— 次级文字（日期/农历/天气/副标题/来源行/提示行）
      必须是**接近正文的实色**而不是灰字，且带一层投影；换浅色主题再看一眼投影要翻成白光（不许黑影糊字）。
      设置页那种「次级灰」不受影响（那里有不透明底）。驻车页自定义字色的弱化行现在 82% alpha，
      不再有「白字配一片灰」的观感

- [ ] **手势起点判定（批次 C17）**：驻车页空白处双指下滑 = 熄屏、单指快速上滑 = 回画中画主页；
      起点压在**地图预览窗 / 车身 / 任意组件**上时**一律不许触发**（那些地方的双指归捏合）；
      点空白一下仍能掀起底栏，横滑仍能翻页
- [ ] **切页省电（批次 C17）**：停在别的页 10 分钟（`dumpsys sensorservice` 看本应用无订阅、
      `dumpsys location` 无请求），回驻车页 GPS/行车块 1 秒内恢复刷新；音乐组件轮询同理

### P2-21 批次 D1/D2 导航卡空闲态车速 + 右上卡片区四张卡 🟡 代码已写，typecheck + 20 项自检全过，真机待验

- [ ] **导航卡空闲态（批次 D1，用户：「不导航的时候就显示车速吧，不显示回家和公司了」）**：
      不开导航时右上卡是**大字车速 + km/h**，右列有 OBD 给 `rpm / 水温`；`🏠 回家`/`🏢 公司`
      两个按钮**整个消失**（连广播/协议链路一起删了，别再有残留入口）。
      三个必验点：①OBD 接上 → 数值跟仪表一致且带 "OBD" 来源；②OBD 未接、定位已授权 →
      走 GPS 估算；③两样都没有 → 显示 `--`，不许出现停在某个数字不动
- [ ] **导航优先**：正在导航时不管卡片区选的是哪张，都显示引导信息（转向/距离/路名）；
      导航结束 30s 内自动回到用户之前选的那张卡；导航中再去换卡，退出导航后按新选择显示
- [ ] **卡片切换（批次 D2）**：长按任意卡 → 只弹**一个**菜单（四张卡 ●/○ + 导入/清空相册 +
      收起卡片区）；选完立刻切换，重启桌面仍是同一张（`pip_card`）
- [ ] **车况 / 行程卡**：车况四行（转速/水温/电压/油量）随 OBD 实时变化，离线显示状态行；
      行程卡的里程/时长与驻车页行车块一致，无定位权限时给一行提示而不是空卡
- [ ] **相册卡**：长按 →「导入图片到相册…」→ 系统选图器（这台车机上是否可用是首要未知）→
      导入后立刻显示；可见时 5s 轮播、点一下立刻下一张；清空后回到「相册为空」；
      重启后图片还在（`files/photos`）；连续导入 10 张、停留 10 分钟看内存不涨（单张位图）
- [ ] **收起 / 加回**：菜单「收起右上卡片区」→ 右列收起、画中画2 上移；设置 → 系统 →
      「右上卡片区」重新打开 → 原占比与选中卡都还原
- [ ] **省电**：停在车况/行程/相册卡时翻到别的页，`dumpsys sensorservice`/`location` 里本应用
      订阅应消失；回到主页 1 秒内恢复

- [ ] **设置入口（批次 D3）**：设置 → 系统 → 「卡片区显示哪张卡」单选四张卡，返回桌面立即生效；
      「相册卡 · 导入图片」走系统选图器并显示张数；「清空」删除后回到「相册为空」；
      这三行与长按卡片菜单写的是同一个 `pip_card`（两边互相能看到对方的结果）

### P2-22 批次 E1/E2 授权体系（服务端 + 端侧判定）🟡 服务端已上线；主域仍有 Cloudflare 质询，端侧走自动退备

契约全文见 `docs/LICENSE-PLAN.md`（策略表 / API / D1 schema / 应急码格式 / 密钥边界）。

- [x] **服务端**：`license/`（Worker 1100 行 + D1 schema + mint/emg/verify/export 工具 +
      `selftest.mjs` 53 条断言 + 部署手册 + 上线清单）
- [x] **端侧**：`LicenseState`（策略/裁决/码清洗/Base32，172 项自检）、`Emg`（载荷 + P-256 验签）、
      `License`（指纹/prefs/网络/软降级）
- [x] **接线**：画中画不建屏、卡片区（含导航卡）收起、OBD 停刷新、设置 → 授权分区六行、首启条款
- [x] **部署**：D1 `seagull-license` 建好并灌完 17 条 schema；Worker 上传（D1 绑定 +
      `ADMIN_TOKEN`）；`lic.caogenfunan.me` 绑成 Worker custom domain；workers.dev 已启用；
      `/health`、`/api/trial`、`/api/verify`、`/api/admin/stats` 全部实测通过；
      管理密码已用 `setpw` 设定（改密只认 `ADMIN_TOKEN`）
- [ ] **主域质询**：`lic.caogenfunan.me` 被 Cloudflare 托管质询（403 + HTML），WAF skip 规则无效
      （免费版 Bot Fight Mode 不吃 skip）。端侧已自动退到 workers.dev；要根治需在控制台关
      Bot Fight Mode 或把该域名 Security Level 调至 Essentially Off（影响整个 zone，待决定）
- [x] **公钥落地**：作者本机生成的 P-256 公钥已嵌进 `Emg.PUBLIC_KEY_SPKI`
      （指纹 `16d6474a…`，`LicenseCheck.productionKey` 11 项钉住）；私钥只在作者机器上
- [x] **翻转 `LicenseState.ENFORCED`**：已改为 `true`（批次 E4）。降级=画中画不建屏+卡片区收起+OBD 停刷；
      回滚只能改回 false 重新出包（服务端救不了已降级的机器）
- [x] **修事故：激活一律「缺少设备指纹或激活码」**（2026-10-27）：`base()` 把 `}` 写死，
      调用方再拼 `,"code":…`，请求体不是合法 JSON，Worker 当空对象 → `MISSING_PARAMS`。
      请求体拼装收进 `LicenseState.deviceJson()`，`LicenseCheck.bodyJson()` 10 项钉形状（182 项全绿）
- [x] **服务端严格化（批次 E7，2026-10-27 已上线）**：`readBody()` 取代
      `request.json().catch(() => ({}))`——坏 JSON 回 `BAD_JSON`（含数组/`null`），
      空请求体仍算 `{}` 交给 `MISSING_*`，「没传」与「传坏了」分开；两处调用点（公共 + 管理端）都换掉，
      端侧不改判所以无需重新出包；`selftest.mjs` 68 → 78 条；线上实测四种请求形状 + 真机 verify 未受影响，
      `LICENSE_VERSION=E7-2026-10-27`
- [x] **批次 E5/E6（档位/宽限/心跳/提醒/直接授权/停用）**：
      档位扩到 试用/七天/月卡/年卡/永久（3/7/30/365/∞ 天），验证 1/1/7/7/30 天，
      **宽限从到期时刻起算** 3/3/7/30/30 天；`offlineVerdict` 补上缓存裁决（撤销断网即复活的老 bug）；
      心跳（撤销落地周期，现为 10 分钟，见 E8）+ 提醒一天一次；服务端 `daysFor/grant/pause/resume`，
      管理端长按设备 → 直接授权 / 停用 / 恢复；自检 220 / 68 / 67 全绿
- [x] **联系方式落地**：`LicenseState.CONTACT_*`（QQ 群 95155696 / 作者 37886842）——
      启动提醒、设置→授权「联系方式」行（可复制）、激活失败弹窗三处共用一份文案
- [x] **授权策略可见化（用户反馈「功能没加进去」）**：设置→授权第一屏新增四行只读状态
      「授权档位 / 有效期至（含剩余）/ 自动联网验证（全量间隔 + 心跳 + 上次成功）/
      离线宽限（还剩多久）」；管理端长按改为**快捷操作弹窗**（直接授权 / 停用恢复 / 查看详情），
      点按仍是详情，列表上方加一行「点设备看详情 · 长按直接授权 / 停用 / 恢复」
- [x] **批次 E8：前台心跳真正接线 + 周期压到 10 分钟**（坐实「撤销当时联网当时就失效」）：
      原来 `License.refresh` 只有 `onResume` 一个调用点，车机桌面连续几小时停在同一页就永不触发，
      心跳常量与判定函数都在却没人调 —— 新增纯函数 `LicenseState.pingDue(now, lastPingAt)`
      （按**发起**时间节流，断网不会变成重试风暴；回拨方向与 `due()` 相反，各有分工）、
      `License.lastPingAt/pingDue/markPing`，桌面 30 秒 tick 里挂 `licenseHeartbeat()`，
      与 `applyLicenseGate` 共用同一个降级回调；`HEARTBEAT_SEC` 1h → 10min（一天 144 次、约 40 KB），
      TERMS / 设置页 / 管理端回执同步改口；`LicenseCheck` 220 → 229
- [x] **批次 E9：逐条对账原始方案 + 修「点进设备却管不了」**：
      ①管理端设备详情/快捷/码详情三处改用**自建滚动弹窗**（详情与动作按钮在同一个 `ScrollView` 里）——
      `AlertDialog.setMessage()+setItems()` 走的是 messagePanel/listPanel 两个独立区块、外层不一起滚，
      车机屏矮时动作被顶出可视区，看着就是「点进去只有说明没有按钮」；
      ②列表新增与行一一对应的 `shown` 数组（原来按下标取原始 `rows`，遇到被跳过的元素会**打开另一台设备**），
      空列表占位行不再响应点击；设备管理加「刷新这台」；
      ③进「设置 → 授权」自动核对一次（`refresh`，到点才发包；只有手动「立即验证」弹结果）；
      ④验证失败不再静默：`LicenseState.classifyFail/failReason` 五类原因（没网/超时/返回网页/空/未知）
      上屏，文案禁含「撤销/过期/失效/停用」——验证没成功 ≠ 授权没了；`LicenseCheck` 229 → 260
- [x] **部署 Worker（E6）**：已用 API 直传上线（`multipart` 覆盖 `seagull-license`，绑定 D1 +
      `LICENSE_VERSION=E6-2026-10-27`，`ADMIN_TOKEN` 保留）；实测 week 发码→激活、
      pause→verify 返回 paused、resume→active、grant month/perm 覆盖，测试行已清
- [ ] **端侧验收**：①设置→授权状态行显示"未激活 · 联网后自动开始 3 天试用"，指纹 16 位且重启不变；
      ②发一条测试码 → activate 成功 → verify active；③断网重启走宽限（试用 48h / 年卡 14d / 永久 60d）；
      ④应急码粘贴生效、服务端 emg 表出现 used+usedBy；⑤管理端 revoke 后该设备下次 verify 立即降级；
      ⑥**心跳专项（E8）**：桌面停在首页不动、不切前台，管理端点「停用」→ ≤10 分钟自己降级；
      点「直接授权」→ ≤10 分钟自己恢复；期间设置→授权的「上次成功」应跟着走
- [x] **批次 E3**：管理 APK `admin/`（`com.seagull.licadmin`，与桌面端同签名不同包）——
      统计条、设备台账（搜索 / 状态过滤 / 离线天数 / 试用剩余）、发码（年卡/永久）、
      撤销与恢复、解绑、拉黑、备注、最近事件、导出 CSV；只带管理员密码，
      **不含任何 Cloudflare 凭据**；`admin/selfcheck/run.sh` 59 项全绿；
      CI 与桌面端同 job 出包，release 里多一个 `SeagullLicAdmin.apk`
- [x] **批次 E4（端侧强制 + 激活语义修正）**：`ENFORCED=true` 已翻转；`planActivate` 修掉
      首绑吃配额、自助换绑不可达、同码重贴白送续期三个缺陷；降级时画中画显式提示
      「授权未激活 · 设置 → 授权」（不再停在"启动中…"）；生产公钥（指纹 `16d6474a…`，
      `LicenseCheck.productionKey` 11 项钉住）随 E4 一并生效：应急码从此可验、激活码无法伪造
- [ ] **批次 E4b（仓库拆分）**：建公开 `seagull-releases` 产物仓 → 本仓转私密 → CI 改指向
      （顺序不能反，否则现有下载链接会断）；端侧强制开关不依赖这一步，已独立完成
