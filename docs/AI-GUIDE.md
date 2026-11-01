# AI 开发指南

给「接手这个仓库的 AI / 新人」看的操作手册。读完这一篇就能独立改功能、验证、交付。

---

## 1. 这是什么

海鸥桌面：一个**无 Gradle** 的 Android 桌面启动器（Java + 手写资源 + 自建 `app/build.sh`）。
目标设备是车机 / 平板：横屏为主、可能没有 Google 服务、常有 root。
功能对标参照物「海鸥桌面」，逐条对照表在 `FEATURE-MATRIX.md`（205 条，含状态与原因）。

| 事实 | 值 |
|---|---|
| 包名 | `com.seagull.carlauncher` |
| 语言 / UI | Java + 纯代码建视图（无 XML 布局、无 AppCompat） |
| minSdk / targetSdk | 29 / 33 |
| 构建 | `app/build.sh`（aapt2 → javac → d8 → zipalign → apksigner，7 步） |
| 依赖 | **零第三方库**，只用 Android SDK |
| APK 产物 | GitHub Actions（`build-apk.yml`）出 artifact，本地不出包 |

---

## 2. 动手之前必读的四条规矩

1. **不改存档 key 名**。用户设备上已有数据；删/改 key 必须留回落读取，否则升级后桌面空白。
2. **配置只走 `LauncherModel`**。不许新建 SharedPreferences，不许在自己类里缓存配置副本。
3. **取色只走 `Skin.c()`**。别用 `getColor(R.color.x)` —— 那样拿不到运行时主题（见 §4）。
4. **Activity 一律继承 `BaseActivity`**。继承 `Activity` 会丢掉字号缩放与换肤。

---

## 3. 目录地图

```
app/
  AndroidManifest.xml          权限 + 组件注册（新增 Activity/Service 必须在这里登记）
  build.sh                     7 步 APK 构建，环境变量可覆盖（CI 用）
  selfcheck/                   纯 JVM 自检（21 个：QuickbarCheck / LrcCheck / PrivCodecCheck / DumpParseCheck / TrustedFlagsCheck / StackListCheck / BlockPlaceCheck / PipCardsCheck / LicenseCheck …）
  src/com/seagull/carlauncher/
    BaseActivity.java          公共基类：fontScale + Skin + 方向 + model
    LauncherModel.java         全量配置单一事实源（最大的文件，改它要小心）；Dock 生效位次统一走 dockKeys()（dock 空时回默认推荐——替换/拿下来/绘制共用，别再直接摸 dock 列表算 index）
    HomeActivity.java          桌面宿主：顶栏 + 内容层（PipBoard 画中画首屏 ⇄ DesktopView 网格）+ 底栏（DockBar，批次 CH 车机玻璃风格）；动态壁纸层挂窗口最底层（onPause 停播）；**批次 C17 起四页恒在 = 负一屏 / 驻车桌面 / 画中画主页 / 全部应用**（原壁纸页已并进驻车页，页下标全是常量，不再有「可关掉的页」）；「默认藏底栏 + 点按掀起」走 `floatingPage()`（只剩驻车页一页），双指熄屏 / 上滑回主页只在空白处生效（`CarHomePage.blankAt` 做起点判定）；`openPlayingInPip()`：音乐组件点按把正在出声的 app 送进画中画并铺满，槽都占着只提示
    CarHomePage.java           批次 C 驻车首页（小米 SU7 风格座舱首屏），**批次 C17 起是唯一的桌面页**：五层 = 环境 / 车辆 / 内容（预览窗）/ 信息（两列）/ **组件层 DeskBlocks**；批次 C12 起四块自由摆位（车身上盖一块照实际占位盒的透明把手），空白长按进「编辑桌面」（添加小组件 / 桌面组件… / 驻车页组件… / 复位 / 提示），可见性由宿主翻页 + onPause 驱动，并原样转发给 DeskBlocks 的 `setActive`。本页不再有 AppWidgetHost —— 小组件那唯一一套在 DeskBlocks 里（见 §4.9 第 5 条）
      CarHomeCfg.java          这一页的纯 Java 决策层：脏值钳制（ratio/scale 回默认、dragRatio/dragScale 夹边界，见 §4.9）、车辆图三级回退、右侧内容区三态、底栏该不该藏（dockHidden，批次 C14 起两张悬浮页共用）、预览窗等比摆位（fitInside；缓冲几何不在这里，见 §4.7 第 1 条）、玻璃雾 alpha 渐变（fadeBand/edgeIn/fogAlpha）—— 全部能被 JVM 自检钉住（CarHomeCheck）
      VehicleShape.java        自绘车辆的形状单位（1000×320 坐标表）+ 摆位/等比规则（位图与自绘共用 place）
      VehicleView.java         车辆层渲染：有图走图、没图走自绘剪影，车漆跟主题，车底两层压扁径向渐变投影；另有一条 hitBox() 把当前位姿下的实际占位盒报给页面上那块拖动把手（carVehOn 关掉时整层不画、hitBox 返回 null）
      VehicleArt.java          车辆图取数与导入：content/文件/asset 同一解码通道、按长边采样、单条缓存（不 recycle）、后处理开关进缓存键
      VehImage.java            位图像素后处理纯函数：抠白 → 裁透明边 → 边缘羽化，另有一条给全息玻璃用的可分离盒式模糊 boxBlur（VehImageCheck）
      CarInfoView.java         信息层两列：此刻（时钟/日期/农历/问候/天气·位置）+ 这台车（车型名/副标题）；批次 C12 起两列各挂 Drag 可自由摆位（carTopX/Y、carNameX/Y），carTopOn/carNameOn 控显隐，点一下出这一列的菜单；批次 C15 起字色统一由 paint() 出口落（carTextColor = 0 跟随主题，否则一支色 + 弱化行降 alpha，两列与时钟必须是一套字）
      CarClockView.java        自绘大时钟：SYSTEM/MONO/DIGITAL（镂空）三种字形共用一条测量与基线路径；批次 C15 起笔的颜色由 CarInfoView.paint() 经 setInk 喂进来（自绘不吃 TextView 的 setTextColor），换色只 invalidate 不重量
      CarSideView.java         内容层整页：预览窗按 carMapX/carMapY/carMapScale 自由摆位（C12），窗内借画中画某槽的输出面做导航预览（C11 起只剩这一件事，音乐卡已撤）；显示层是 **TextureView**（C13，四角圆角），批次 C14 起画面齐全靠 **pinBuffer** 把缓冲几何钉成屏尺寸（TextureView 自己会把整块缓冲拉伸到视图边界，所以**不设任何变换矩阵**），绝不再用非 1:1 SurfaceView —— 全项目唯一那处 setFixedSize 已删除。等比摆位与借面五规见 §4.7，拖动与捏合的热路径纪律见 §4.9；批次 C15 起 PIP 模式没画面时整列不出场（不留占位卡片，三态见 CarHomeCfg.sidePlan）
      MapGlass.java            导航预览的雾层：取预览窗身后那块壁纸色 → 降采样 → boxBlur → 按 CarHomeCfg 的 alpha 渐变逐像素压雾（中心透、最外沿全实），签名没变不重算
    DesktopView.java           桌面网格 + 组件条 + Dock + 拖拽压合 + 长按菜单
    Skin.java / Theme.java     运行时配色 / 内置 14 套主题；`Skin.roundCorners` 是全项目唯一的「按 outline 裁圆角」实现（主页画布与驻车页预览窗共用同一个数，C13）；批次 C16 起组件文字只有两级：正文 `c(R.color.text)` 与 `compDim()`（把 textDim 往正文拉 70%），另给 `shadow()` 一层投影 —— 设置页那套灰阶不参与
    WidgetStore.java           批次 C16：小组件摆位记录的纯函数编解码（id/x/y/s，坏串不抛、id<=0 丢弃），驻车页用；WidgetStoreCheck 24 项
    Wallpaper.java             壁纸导入 + 亮度抽样（含视频壁纸导入，批次 CI）
    WallpaperVideoView.java    动态壁纸层：TextureView+MediaPlayer 循环静音，退后台 release（批次 CI）
    Drag.java                批次 C12 共用件：桌面块触摸语义（单击 = tap、长按 = 起拖并拦住翻页、已选中按下即拖、双指 = 捏合、松手 = 落盘），DeskBlocks 六块与驻车页四块同一份
    BlockPlace.java          批次 C12 共用件：按比例摆位的唯一出口（x = 块中点比例、y = 块顶边比例、8dp inset；place/nudge/save 纯函数 + apply/shiftBy/ratiosOf 搬运），见 §4.9
    DeskBlocks.java            桌面组件层（批次 C17，原 WallpaperPage 整体搬来当驻车页的一层）：时钟块 / 行车块 / 倒数块 / 监控块 / G值表块 / 音乐组件 + **全项目唯一一套 AppWidgetHost（0x5E59 + wallWidgetsJson）**；摆位/缩放全走 Drag + BlockPlace，键名与原壁纸页**一字不改**（无数据迁移，只有 wallClockEnabled 被一次性置 false）。纪律：不 clickable（空白透给宿主）、取数只在 `setActive(true)` 时跑、`blankAt(x,y)` 给宿主做手势起点判定
    GardenActivity.java        菜园（三种摆法）
    IslandView.java            顶部胶囊
    BallService.java           小白点悬浮球
    Weather.java               天气（Open-Meteo）
    Lyrics.java / Lrc.java     歌词一跳一拍 / 纯 Java 解析
    TaskEngine.java            自动化任务
    TaskMover.java             窗口搬运（root）
    TouchForward.java          触摸转发（双通道：守护中继 / input 命令）
    MirrorSlot.java            虚拟屏镜像槽（两块；root TRUSTED 屏优先 → 私有屏直建 → TRUSTED 角色 → 投影兜底；1:1）
    MirrorHost.java            画中画槽进程级持有者：退出页面不断屏、桌面自愈、清空入口
    PipBoard.java              画中画面板：单焦点/卡片化/空态大按钮/环境光遮罩 + 部署/授权/自愈（HomeActivity 与 MirrorActivity 共用）；事件订阅（BUMP 自愈/ROUTED 提示）
    MiniPlayer.java            36dp 媒体条（批次 CH 退役：媒体控件并入 DockBar 横幅；文件留档未删）
    MediaListenerService.java  媒体会话快照 + transport control（MiniPlayer 数据源，通知监听器 getActiveSessions）
    CanvasSource.java          画布数据源接口（MirrorSlot 已实现；StreamCanvasSource 占位）
    TouchTransformer.java      画布→显示坐标缩放（identity 恒 1 / scaling 等比 + 零保护，纯 JVM 可自检）
    StreamCanvasSource.java    DiPlay 推流占位（全抛 UnsupportedOperation，下一批实现）
    MirrorActivity.java        画中画薄壳（躯干=PipBoard）：Dock 投应用入口 + SelfTestMirror 自检
    TrustedFlags.java          TRUSTED 屏 flag 候选/规范化/受信位校验
    StackScan.java             am stack list 解析：任务在哪个屏（纯 JVM，可自检）
    PrivCodec.java             守护进程线协议（纯 JVM，可自检）
    TaskScan.java              dumpsys 扫 task：display 归属看段头（纯 JVM，可自检）
    SelfTestL3.java / SelfTestMirror.java   L3 真机自检（⓪ TRUSTED 探测 + ①~⑩ 建屏/搬应用/触摸）
    PrivClient.java            守护进程客户端（拉起/重连/降级 + 建屏/拦截封装 + 事件订阅）
    RootMain.java              app_process 守护进程入口（反射隐藏 API；root 建屏/注入/搬任务/拦截宿主）
    TaskWatcher.java           root 侧 ITaskStackListener 桥（只推 BUMP 事件，不解析任务详情）
    LaunchController.java      root 侧 IActivityController 全局启动拦截（武装路由 + 豁免 + 改道）
    RootLog.java               root 侧落盘日志（/data/local/tmp/seagull-root.log，256KB 上限）
    AmapNavClient.java         高德官方导航服务客户端（手写 transact + AES-GCM 载荷）
    NavCard.java               导航卡片双态：导航中给引导信息，空闲给车速（OBD→GPS→--）
    PipCardDeck.java           右上卡片区宿主：导航/车速、车况、行程、相册四选一（导航优先）
    PipCards.java              卡片 id/列表/标签纯逻辑（JVM 自检）
    StatusCard.java            车况仪表卡（ObdEngine.STATE 四项）
    TripCard.java              本次行程卡（LocationHelper + 油量）
    PhotoCard.java             相册卡（files/photos，选图导入 + 5s 轮播）
    License.java               授权端侧胶水：指纹/存储/网络/软降级（同步接口只读缓存）
    LicenseState.java          授权策略纯计算：档位/间隔/宽限（从到期起算）/裁决/心跳节流 pingDue/失败原因分类/码清洗/Base32/请求体（JVM 自检）
    Emg.java                   离线应急长码：载荷拼法、解析、P-256 验签 + 生产公钥 PUBLIC_KEY_SPKI（JVM 自检）
    Caps.java / SysOps.java / RootOps.java   能力探测 / 系统操作 / root 通道
license/                       批次 E1 服务端（Worker + D1 + 签发工具，与 APK 同仓不同产物）
  src/index.js                 Cloudflare Worker：/api/trial|activate|verify|health + /api/admin/*（含 grant/pause/resume）
  schema.sql                   D1 建表（devices/codes/events/emg/admin_fails/rl/config）
  selftest.mjs               裁决逻辑纯函数自检（node license/selftest.mjs）
  tools/                     gen-keys.sh（作者本机出私钥）/ mint / emg / verify / export
  README.md                  从零部署手册；DEPLOY-CHECKLIST.md 上线前勾选
admin/                        批次 E3 管理端（独立 APK，包名 com.seagull.licadmin）
  build.sh                    与 app/build.sh 同一套 6 步（无 res/、无 R 类），复用同一把签名密钥
  src/com/seagull/licadmin/
    Api.java                  唯一出口：主域→workers.dev 自动退备，只带服务器地址 + 管理员密码
    AdminActivity.java        单 Activity 两态（登录页 / 工作台）：设备、激活码、发码、导出
    Fmt.java                  纯文本规整（到期/在线/码分组），JVM 自检 67 项
  selfcheck/run.sh            只编 Fmt + AdminCheck，不需要 Android SDK
docs/
  LICENSE-PLAN.md              授权体系唯一契约：策略表、API、应急码格式、密钥边界
  ARCHITECTURE.md              分层、模块职责、关键流程、存档 JSON（先读这个）
  DEVLOG.md                    每个批次的目标 / 改动 / 复盘（做错了也写进去）
  DEVICE-NOTES.md              车机与模拟器上的实测记录
  SIGNING.md                   统一签名密钥：唯一钥匙位置、CI secret、备份/轮换/排障
  TECHNIQUES.md                平台限制与绕法
FEATURE-MATRIX.md             205 条功能状态
TODO.md                        P0~P2 顺序与验收口径
```

---

## 4. 三个最容易踩的坑

### 4.1 颜色：拿到的不是主题色

```java
getColor(R.color.text)                 // 拿到资源里的固定值，主题切换后不变
Skin.c(R.color.text)                   // 拿到当前主题下的实际色值
```

`Skin.apply(model)` 在 `BaseActivity.onCreate` 里跑，把整张 `R.color` 表按主题重解析一遍。
取色时机晚于 `apply` 的写法一律无效。

### 4.2 字号：只在 `attachBaseContext` 生效一次

```java
@Override protected void attachBaseContext(Context base) {
    super.attachBaseContext(base);            // BaseActivity 已改 fontScale
}
// 之后所有 setTextSize 用 sp —— 不要再手动乘 model.fontScale
```

### 4.3 横竖屏：Activity 会重建

清单里除 `HomeActivity` 外都没写 `configChanges`，所以旋转 = 重建 = 应用重启一次。
所有「当前状态」必须能从 `LauncherModel` 还原，不要只放在内存字段里。

### 4.4 画中画：退出页面绝不能拆屏

VD 一旦 `release()`，系统会把屏上的任务倒回默认屏 —— 桌面立刻冒出全屏应用
（用户原话："每次进入桌面还是应用界面"）。VD 归进程级 `MirrorHost`，
`PipBoard.onDestroy`（HomeActivity / MirrorActivity 都转发到它）只
`detachSurface()`；拆屏的唯一入口是 `MirrorHost.clear()`
（长按 → 清空该槽，会 force-stop 画中画里的应用）。

### 4.5 画中画：触摸只进焦点画布，切换必须补 CANCEL

CarPlay 纪律（批次 N）：非焦点画布的第一下触摸只切焦点，**不吃进 App**；
切换瞬间给刚失焦的画布补 `ACTION_CANCEL`（`cancelStroke`）——否则多指
（一指拖着左画布、二指点右画布）会留下鬼拖痕。空画布例外：没有 App 可
误触，第一下直接弹选择器（可发现性优先）。

### 4.6 签名：每个包必须是同一把钥匙

build.sh 找不到 `keystore/seagull-release.keystore` 会现场生成临时密钥，
签名每次都不同 → 覆盖安装报 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`。
改动构建链路前先读 `docs/SIGNING.md`；本地比对签名用
`apksigner verify --print-certs` 看 SHA-256 是否一致。

### 4.7 画中画：借输出面只许换面，绝不动尺寸与归属

批次 C7 的驻车页导航预览不是第三块屏，而是**借**某槽的 VD 输出 Surface
（`MirrorSlot.borrowOutput` / `returnOutput`）。五条硬规矩：

1. **绝不 resize、绝不重算 dpi；「屏 → 小框」这一步既不许外包给合成器，也不许自己做矩阵**。
   VD 终身保持建屏尺寸（复用 `attachSurface` 会把借还一次变成「导航被拉着重排两回」——行车中不能这么干）。
   框与缓冲几何是**两件独立的事**，批次 C14 定案：
   - 框：`CarSideView.fitBox` 用 `CarHomeCfg.fitInside(outputSize(), 画布宽高)` 一次算出宽和高
     （**等比，绝不夹单边**；倍率 `carMapScale` 乘在上限盒上，等比关系与倍率无关）。
   - 缓冲几何：`CarSideView.pinBuffer` 把 `SurfaceTexture` 的默认缓冲尺寸**钉成屏的尺寸**，
     屏与面逐像素相等，合成器怎么缩都不可能造成「只剩一个角」。
     这条必须每次布局都补钉：`TextureView.onSizeChanged` 会先把默认缓冲尺寸**改回视图宽高**
     再回调 `onSurfaceTextureSizeChanged`，所以那个回调里要用 `force` 强制重钉（用户捏大/拖小预览窗
     就是走这条路，不补钉 = 钉过等于没钉）。
   - **绝不能再给 `TextureView` 设变换矩阵**：hwui 的 `Layer::draw` 本来就把整块缓冲
     `preScale(1/layerW,1/layerH) → postScale(bufW,bufH)` 拉伸到视图边界，`setTransform` 是压在
     这层拉伸**之上**的视图空间变换 —— 再乘一次「屏 → 框」的 0.3 倍就是双缩，画面又小又偏。
     批次 C13 那版 `CarHomeCfg.scaleFit` + `applyFit` 因此已删除。
   批次 C11 之前用的是 `SurfaceView` + `setFixedSize`，赌的是「非 1:1 的 SurfaceView 由合成器缩放」——
   这条链路批次 CE 就已定性为死路（PipBoard 类注释原话：非等比压缩 + 设备相关裁切），赌它的症状正是
   **用户看到的「只剩地图右上角一块」**。此后 C11/C13 又各误诊一次（详见 DEVLOG 批次 C14），
   最终口径：**等比框 + 缓冲几何 == 屏尺寸 + 零矩阵**，全项目不再有任何 `setFixedSize`。
   root 路另有一层兜底：向守护进程要 `SCALE_TO_FIT`（`PrivCodec.SCALE_FIT`），两条叠加的理由见
   `MirrorSlot.borrowOutput` 注释；旧版常驻进程不认识第三个参数时自动落回只有①的路。
   显示层选型顺带定了圆角：`TextureView` 在窗口内，outline 裁剪可靠；`SurfaceView` 是独立
   显示层，`clipToOutline` 在部分设备失效（主页画布那处仍属待真机验证）。
2. **借出期间六条既有链路全部跳过该槽**（`surfaceChanged` / `surfaceDestroyed` /
   `deploySlot` / `redeployIfPossible` / `applySnapshotMode` / `onDestroy`）。
   漏一条就会把输出从驻车页手里抢回去；反过来 `giveBackSlot` **先清记账再挂面**，
   挂面失败也不能让本槽继续被判「借出中」，否则三条重挂链一起跳过它 → 主页永久黑。
3. **废板不许再动共享槽**。换肤重建时还面发生在旧树 detach（即 `setContentView` 之后），
   那条延迟 `applySnapshotMode` 会在 400ms 后拿着旧板已销毁的画布去改输出归属。
   `PipBoard.live`（`detachWatch`/`onDestroy` 按下）就是为了堵这条路；
   桌面 `onPause` 也一律还面 —— 设置页里的画中画实验台 / MirrorActivity 各有自己的板，
   看不见这笔账。
4. **root 路的挂面是异步的，结论必须能改口**。`borrowOutput` 在主线程只能把事务丢给
   守护进程就返回 true（同步等 = ANR），所以失败要用 `MirrorSlot.borrowHealthy` 记下来：
   `borrowedAlive()` 答 false → 借方一拍内退回卡片并还面；`canBorrow()` 也认它，
   不然就会「借→失败→退卡片→再借」每秒闪一次。健康度只在**本板自己重新挂面**时
   复位（`deployLocked` / `attachSurface`），不在还面路径上复位。
5. **融合只许用雾，不许用裁切**（批次 C11）。借来的这块画面是 live surface：拿不到像素、
   `RenderEffect` 又要 API 31（本项目 minSdk 29），所以「毛玻璃」不能糊画面本身，
   只能**在它上面盖一层取自身身后壁纸色的雾**（`MapGlass`）：降采样 → `VehImage.boxBlur`
   → 按 `CarHomeCfg.fogAlpha` 逐像素压 alpha（中心只留三成雾、最外沿全实 → 预览窗
   没有可见矩形边界），画面本体再单独 `setAlpha(carMapOpacity)`。
   三条口径：① 地图主体永远保持完整比例（第 1 条那两步一起保证：等比框 + 缓冲几何钉成屏尺寸）；
   ② 卡片底板在借到画面且开着玻璃时必须摘掉（`setBackground(null)`），圆角填充板就是「卡片叠层感」的来源；
   ③ 取色必须走 `Skin.currentWall` + `Wallpaper.loadForScreen` 这一份现场，
   动态壁纸在播时落回本页底色，绝不另起一套配色判断。

   「四角圆角」不算违反本条：那是 `Skin.roundCorners` 的 **outline 形状裁剪**（半径
   `PipBoard.CARD_CORNER_DP`，主页画布与驻车页预览窗引用同一个数），裁的是窗口的形状，
   不是拿裁切去替代融合。融合永远只剩那层雾。

借不到就退回自绘卡片（没绑应用 / 屏还没建 / 槽 2 的「点击才进入」闸门没开 /
用户选了 CARD），选 OFF 才整列隐藏。预览窗**不吃导航里的点击**：点它 = 回主页看大画布，
§4.5 那套焦点 + ACTION_CANCEL 不在本页复制。批次 C12 起它可以按住拖、可以捏合缩放，
但改的只是这块窗自己在页上的位置和大小，一次触摸都不会回注进导航。

### 4.8 加标量字段 = 同时改三处

`LauncherModel` 的规矩是「加字段随便加，删字段要留回落」，但批次 C 的复盘抓到：
32 个新标量全没进 `resetScalars()`，「恢复出厂」于是名不副实（审计 P7 的同一条病）。
所以新加一个配置项必须同时落三处 —— **字段声明 + save/load 带默认值 + `resetScalars()`**，
少一处就是一个只有重装用户才会发现的洞。

驻车页到批次 C16 已经攒到 **50 个标量**（C 那批 32 + C11 玻璃 6 + C12 摆位 7 + C12 显隐 3 + C15 字色 1 + C16 小组件记录 1），
`resetScalars()` 一条不落。摆位这十项的默认值只有 `LauncherModel.resetCarPlaceDefaults()`
一份：恢复出厂和设置页「复位整页摆位」共用它，抄两遍迟早一处漏一项。

### 4.9 桌面块的位置与拖动：只有一套口径（批次 C12）

桌面上所有可拖块（`DeskBlocks` 的六块 + 驻车页那四块）的「拖到哪、多大、存成什么」必须走同两个文件：

  · `Drag.java` —— 触摸语义：单击 = tap、长按 = 起拖（同时
    `requestDisallowInterceptTouchEvent(true)` 拦住翻页）、已选中按下即拖、双指 = 捏合、
    松手 = 落盘。
  · `BlockPlace.java` —— 摆位口径：**x 是块中点在页宽里的比例，y 是块顶边在页高里的比例**，
    四周留 8dp inset；`place/nudge/save` 三个纯函数（JVM 自检钉死）+
    `apply/shiftBy/ratiosOf` 三个 View 搬运，写 margin 前先比较。

为什么抽成共用件而不是各写一遍：这两套语义差一点就是「往左拖变成翻页」「重启后块跑出屏幕」
「存的和看的不一样」三种最难查的 bug，它们各自都在真机上被打过一轮；复制一份迟早漏一条。

四条配套规矩：

1. 存档只存比例不存像素。新增摆位字段一律 `float x, y[, scale]`，读档走
   `CarHomeCfg.ratio/scale`（脏值回默认），拖动走 `dragRatio/dragScale`（脏值**夹边界**，
   绝不回落默认 —— 回默认会让块在用户手里突然跳回屏幕中间）。
2. 热路径纪律：拖动与捏合进行中不重算玻璃（`CarSideView.moving` 挡住布局监听），
   `setFixedSize` 只在松手那一次调，玻璃与文字一律先比较后赋值。
3. 松手必须先按最终尺寸重摆一次，再读比例落盘；顺序反了就把「已经出界」的位置
   当成用户意图存下来，下次刷新块会跳回去。
4. 「删除」在页上就是显隐开关（`carTopOn/carNameOn/carVehOn`；预览那块仍走 `carSideMode`
   三态，不另立第二个开关）。藏起来的块收不到触摸，所以恢复入口必须放在页级
   （空白长按 → 组件管理）和设置页两处，块自己的菜单里不许写「显示」那一条。
5. **第三方 AppWidget（批次 C17 起只有一套）**：一个 `AppWidgetHost` 只认**自己 allocate**
   的 id，换 host 等于把组件全丢。桌面只剩一页，所以只剩一套：`DeskBlocks` 的
   `HOST_ID=0x5E59` + `wallWidgetsJson`（编解码在 `WidgetStore`，坏串不抛）；
   C16 给驻车页临时加的 `0x5E5A` / `carWidgetsJson` 随合并删除 —— 保留带历史的那一套，
   老用户挂的小组件才不会消失。bind 授权回执 requestCode 仍按模块分流（0x5E01），
   统一在 `HomeActivity.onActivityResult` 转发给 `CarHomePage.onActivityResult`。
   组件视图用 `p.label` 字段取名字，不要调 `loadLabel()`（stub 与真机描述符不一致，
   会抛 `NoSuchMethodError`）。
6. **压在壁纸上的文字（批次 C16）**：只用两档 —— 正文 `Skin.c(R.color.text)` 与
   `Skin.compDim()`，再垫 `Skin.shadow()` 一层投影。**不许用 textDim 或 alpha 换层次**：
   壁纸是照片，灰一档就等于读不出来；层级交给字号与字重。设置页那种有不透明底的地方
   继续用 textDim，不受这条管。

---

## 5. 加一个功能的固定动作

```
1. FEATURE-MATRIX.md 里找到那条，先看备注里的平台限制
2. LauncherModel 加字段 + save/load（带默认值，枚举走 optEnum）+ resetScalars()（§4.8）
3. 写功能类（取数/状态机放静态类，展示放 Activity/View）
4. DesktopView / 各分区设置页接上入口
5. AndroidManifest.xml 登记新组件
6. 非平凡逻辑留一个自检：app/selfcheck/XxxCheck.java（纯 JVM、无框架）
7. 跑类型检查 → 写 DEVLOG → 提交
```

### 自检怎么写

```java
public class LrcCheck {
    public static void main(String[] args) {
        Lrc a = Lrc.parse("[00:12.34]第二句\n");
        if (a.times[0] != 12340) throw new AssertionError("时间戳");
        System.out.println("LrcCheck OK");
    }
}
```

跑法：`javac -d /tmp/sc <纯Java类> app/selfcheck/XxxCheck.java && java -ea -cp /tmp/sc <类名>`。
**要能脱离 Android 跑**，所以算法部分别 import android.\* —— 这也是 `Lrc` 被拆出来的原因。
例外：`TrustedFlagsCheck` 校验的 flag 常量来自 DisplayManager，需
`-cp /tmp/opencode/android-sdk/platforms/android-33.jar`（自检本身仍不跑 android 代码）。

---

## 6. 验证

### 6.1 类型检查（本地唯一允许的编译动作）

```bash
# 需要 android-33.jar 与一份 R.java stub，脚本已封装
bash /tmp/opencode/typecheck.sh
# 输出 TYPECHECK OK 才算过
```

必须带 `--release 11` 与 CI（build.sh 第 3 步）同语言级别：本地 javac 默认
17，Java 16 才放行「内部类声明静态成员/成员接口」，低级别源码只在 CI 炸
（批次 CI 踩过：WallpaperPage.Drag 里的 interface Move 提为文件级才修好）。

### 6.2 APK 构建（只走 CI）

本地**不**构建 APK。推 main 之后：

```bash
/tmp/opencode/g push origin main
# 查 Actions（匿名 API 会 rate limit，需要 token）
curl -s -H "Authorization: Bearer $TOKEN" \
  "https://api.github.com/repos/caogenfunan123/seagull-desktop/actions/runs?per_page=2"
```

`conclusion == success` 才算构建通过；失败就读 job log 里的 `== N/7 ==` 定位步骤。
若本机有完整 SDK，也可以 `SEAGULL_SDK=... SEAGULL_ANDROID_JAR=... bash app/build.sh` 自出包（产物在 `app/out/`）。

推送与签名核对（git 凭据 helper 在本环境间歇 500，用 token URL 兜底；每次推送必做）：

```bash
TOKEN=$(sed -nE 's#https://[^:]+:([^@]+)@github.com.*#\1#p' /root/.git-credentials)
git -c credential.helper= push https://x-access-token:$TOKEN@github.com/caogenfunan123/seagull-desktop.git main:main

# CI 状态轮询
export GH_TOKEN=$TOKEN
gh api repos/caogenfunan123/seagull-desktop/actions/runs --jq '.workflow_runs[0] | "\(.status) \(.conclusion // "-")"'

# 签名核对：本机包与 CI 产物必须是同一把钥匙（SIGNING.md 的 seagull-release）
/tmp/opencode/android-sdk/android-14/apksigner verify --print-certs \
  app/out/SeagullLauncher.apk | grep -m1 "SHA-256"
# 期望：8a13f859f2e44a113c6c52b68040703cf78b9d3b711ad440f490e820054a91fa
```

### 6.3 真机

容器里做不了的事：root 命令是否被这台 ROM 接受、悬浮窗授权、录屏授权、车机上的实际布局与性能。
这类功能在矩阵里标 🟡 并写清原因，不要写成 ✅。

---

## 7. 代码风格

- 注释写**为什么**，不写是什么。中文注释。
- 每个类头部一句话说明职责边界。
- 平台限制相关代码标 `ponytail:` 注释，写清天花板与升级路径。
- 不新增第三方依赖（无 Gradle，加依赖等于改构建链路）。
- 不做「以后可能用得上」的抽象：一个实现的接口、只配置一次的值，都不要。
- 保留清单权限里的「无害申请」（root/特权机才有意义，普通机申请也不报错），但**运行时**要过 `Caps.hasRoot()` 判定。

---

## 8. 提交与文档

- commit message：`feat: P1-3 天气 + P1-4 歌词 — 一句话说清做了什么`。
- 每个批次在 `docs/DEVLOG.md` 追加：目标 / 改动 / **复盘（做对、做错、决策）** / 验证 / 遗留。
  做错的部分照实写，这篇文档的价值一半在这里。
- 功能状态变化同步回 `FEATURE-MATRIX.md`，把 ⬜ 改成 ✅ / 🟡 / ⛔ 并写原因。
- `TODO.md` 勾掉已完成项。

---

## 9. 排障入口

| 现象 | 先看 |
|---|---|
| 桌面空白 / 图标不显示 | `LauncherModel.load()` 开头有没有 `reset()`；`homeKeys()` 返回是否为空 |
| 主题切换后颜色没变 | 取色是不是用了 `getColor` 而不是 `Skin.c` |
| 字体没跟着设置走 | Activity 是不是继承了 `Activity` 而不是 `BaseActivity` |
| 镜像窗口不显示 | `WindowTestActivity`（能力探测逐项验证）+ `MirrorSlot.describe()` |
| 触摸没反应 | 设置 → 触摸 → 注入排障（最近命令与返回）+ `Caps.rootWho()` + `PrivClient.status()` |
| 任务不执行 | `TaskEngine` 的 `trigger` / `atMin` / `enabled`；日志 tag `SeagullTask` |
| 歌词不动 | 媒体会话是否在播；`SeagullLyric` 日志；歌词来源是否选了「只用本地」 |
| 天气取不到 | 城市是否填了；`weatherError`；`SeagullWeather` 日志 |
| 构建挂在某一步 | CI job log 里 `== N/7 ==`；先在本地跑类型检查 |
| 守护进程连不上 | `PrivClient.status()`；`logcat -s SeagullPrivd SeagullPriv`；`cat /data/local/tmp/seagull-root.log`；`su -c` 手动拉起看报错（多半 SELinux 拦 socket） |
| root 屏黑屏/任务没进画布 | 设置 → 系统 → root 桥接快照（`held=` 有没有屏）；`dumpsys display` 看 trusted/public；`SeagullMirror` 日志里建屏/降级记录 |
| 某应用启动被吞（拦截误伤） | 先 `setprop persist.seagull.rootbridge 0` 秒级回滚；快照行看 `armed/routed`；`SeagullCtrl` 日志对决策 |
| 跳主屏又出现 | 快照行 `ctrl=` 是否 on、`watch=` 是否 1；守护进程可能死了 → 下一次触摸会重拉 |
| 导航卡片不出现 | 设置里「导航信息卡片」是否开；装没装高德、`SeagullNav` 日志（未提供服务=版本不开放）；导航结束 8s 后消失是正常保鲜 |

日志 tag 一览：`SeagullDiag` / `SeagullCaps` / `SeagullMirror` / `SeagullTouch` /
`SeagullTask` / `SeagullLyric` / `SeagullWeather` / `SeagullMover` / `SeagullBoot` /
`SeagullPriv` / `SeagullPrivd` / `SeagullWatch` / `SeagullCtrl` / `SeagullNav` / `SeagullNavCard`。
root 侧关键事件同时落盘 `/data/local/tmp/seagull-root.log`（256KB 上限，超限保留尾部）。

---

## 10. root 桥接（批次 AK~AN：OneStep 思路落地）

总开关 `persist.seagull.rootbridge`（1=新链路，0/缺省=完全回退 AJ 行为）。
设计依据 `docs/ONESTEP-BORROWING.md`，批次记录在 `docs/DEVLOG.md`，逐项验收在
`docs/UPDATE-CHECKLIST.md`。**改这条链路之前先读完本节**——它挂在全系统关键路径上。

### 10.1 拓扑

```
Launcher 进程（普通 uid）                    root 守护进程 RootMain（app_process，uid 0）
┌──────────────────────────┐   su 拉起      ┌─────────────────────────────────────┐
│ PrivClient ──主连接──────────────────────▶│ 行协议服务（abstract sock seagull.privd）│
│  launch/motion/move/      │  一请求一应答  │  RootMain: 注入/搬任务/建屏/launch    │
│  create/resize/surface/   │               │  TaskWatcher: ITaskStackListener     │
│  release/arm/ctrl/state   │               │  LaunchController: IActivityController│
│ PrivClient ──订阅连接─────▶ EVT BUMP/ROUTED│ RootLog: /data/local/tmp/…-root.log  │
└──────────────────────────┘               └─────────────────────────────────────┘
AmapNavClient ──bind──▶ 高德官方 NAVIGATION_SERVICE（独立于上链，只读数据 → NavCard）
```

### 10.2 事务表（PrivCodec，两端共用常量）

| op | 参数 → 应答 | 用途 |
|---|---|---|
| PING | → pong | 握手/心跳（ensure 连上必 ping） |
| LAUNCH | display comp flags → started | 守护进程内 startActivityAsUser（生在画布） |
| MOTION | display action down ev n [x y]* → injected/rejected | 直注触摸（setDisplayId；失败拒绝=fail-closed；顺手刷武装 TTL） |
| MOVE / MOVE_ROOT | taskId display / pkg display anchor → moved | 搬任务（按屏落点 / 锚点 root task） |
| REMOVE | taskId → removed | 移除任务 |
| CREATE / RESIZE | w h dpi → created id trusted=0/1 | root 建 TRUSTED+PUBLIC 屏 / 改尺寸 |
| SURFACE | id base64 [scale] → surface set/cleared [scale=…] | 挂画布面（Parcel+Base64；"-"=摘面）；批次 C14 起第三个参数可选 = `Display#setScalingMode`（0 FREEZE / 1 SCALE_TO_FIT，反射调用，总在 `setSurface` 之前），省略或脏值 = 不问缩放（**与老协议逐字节相同**），老常驻进程不回执 `scale=` 时客户端按「只有缓冲几何」继续跑 |
| RELEASE | id → released | 拆 root 屏（幂等） |
| ARM | display pkg（"-"=解除）→ armed | 登记武装路由源（拦截的决策依据） |
| CTRL | on/off → ctrl on/off | IActivityController 开关 |
| WATCH | on/off → subscribed | 当前连接转事件订阅（EVT 行推送） |
| STATE | → watch/held/subs/ctrl/armed 一行 | 快照（设置页自检） |

### 10.3 降级树

```
root 建屏（rootbridge=1 且 PrivClient.ensure() 成功）
├─ 成 → root TRUSTED 屏（"生在画布"，部署即 arm+ctrl）
└─ 败 → 私有屏直建(flags=0) → TRUSTED 角色屏 → MediaProjection 投影
守护进程不可用 → 旧 su 命令链路（RootOps），触摸退回 input -d
事件订阅失败 → PipBoard 巡检保持 2.5s 轮询（在线时才降到 8s 兜底拍）
拦截装不上/守护死 → system_server binder 自动清理，行为同 AJ
任何一步失败都不卡 UI：主线程禁止一切可能 fork 的调用（ensure/getprop/subscribe）
```

### 10.4 改这条链路的四条铁律

1. **拦截回调里绝不慢**：IActivityController 跑在 system_server 启动关键路径——
   零磁盘 IO、零 binder 往返（改道放独立线程）、任何异常一律放行；
   回复字节纪律见 LaunchController 头注释（写错一个字节 = 卡死系统或误杀应用）。
2. **全局单源不互踩**：武装（arm）与订阅（watch）都是全局单源——拆槽不 disarm
   （5s TTL 自然失效），页面销毁必退订，空订阅自动注销系统监听。
3. **对槽任务红线**：任何新的任务操作必须过既有护栏（ensureOnDisplay 的"只搬不拉、
   对槽绝不动"）；TaskWatcher 刻意不解析任务详情就是防 ROM 字段漂移踩这条线。
4. **行协议只加可选尾参、不改既有位置**（批次 C14 第一次真用到这条）：常驻 root 进程
   在升级后**可能仍是老版**（守护已运行就不重启，apk 更新 ≠ 守护更新），所以新字段一律
   追加在参数表尾部、缺省即老行为，并且要能从应答文本里认出对面是老版
   （SURFACE 的 `scale=` 回执：没有 = 老版，客户端不报错、改用自己的兜底）。
   这条有自检钉着（`PrivCodecCheck` 第 10 节：两参报文与老协议**逐字节相同**）。
