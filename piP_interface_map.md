# 画中画（PiP）接口地图 — 只读调研报告

> 调研对象：`/data/seagull-desktop` 仓库，纯 Java 源码 `app/src/com/seagull/carlauncher/`
> 目标：为驻车首页 `CarHomePage.sideLayer` 嵌入画中画预览 + 音乐区提供接口事实依据。

---

## 1. PipBoard.java 全清单

### 结论
PipBoard 继承 `LinearLayout`，是画中画双槽面板。内部用 **SurfaceView**（svA/svB）承载 VirtualDisplay 的实时画面；frozen 槽（不可缩放应用）额外用 **TextureView**（snapA/snapB）做快照直渲（GPU 零拷贝）。所有 VD 归进程级 `MirrorHost` 常驻，PipBoard 只管 Surface 挂摘。

### 构造参数（4 个重载）

| 签名 | file:line |
|------|-----------|
| `public PipBoard(Activity act, Host host)` | PipBoard.java:217 |
| `public PipBoard(Activity act, Host host, boolean autoDeploy)` | PipBoard.java:222 |
| `public PipBoard(Activity act, Host host, boolean autoDeploy, LauncherModel model)` | PipBoard.java:226 |

- `Host` 接口：`void onPickApp(int slot)` — 长按/空态按钮弹应用选择器（PipBoard.java:72-74）
- `autoDeploy=false` 给自检页用（PipBoard.java:221 注释）

### 公开方法全清单

| 方法签名 | file:line | 用途 |
|----------|-----------|------|
| `public void setOnEnterSlot(EnterListener l)` | :149 | 注入点画布进单应用的回调 |
| `public static void markEntered(int which)` | :173 | 解除槽 2 闸门（进程级） |
| `public void onResume()` | :280 | 宿主转发：启动 repin/watch/selfHeal |
| `public void cancelPending()` | :296 | 摘待跑回调（换肤重建时） |
| `public void detachWatch()` | :303 | 退订 root 事件订阅 |
| `public void onDestroy()` | :310 | 只断 Surface，VD 留 MirrorHost 常驻 |
| `public boolean onActivityResult(int req, int res, Intent data)` | :338 | 录屏授权结果 |
| `public String currentNavPkg()` | :861 | 当前挂载着的导航 app 包名 |
| `public void attachNavCard(View nav)` | :876 | NavCard 挂进右上区 navHost |
| `public void detachNavCard(View nav)` | :889 | NavCard 从右上区摘走 |
| `public void applyNavPresence()` | :908 | 导航卡开关 → 右列布局重排 |
| `private void applyNavPresence(boolean reattach)` | :910 | 同上，带重挂控制 |
| `public void showSingle(int which)` | :943 | 进入全屏单应用模式 |
| `public void showSplit()` | :951 | 退回分屏（桌面主页） |
| `public boolean isSingle()` | :957 | 是否处于单应用模式 |
| `public void reattachAll()` | :1182 | 单/分屏切换后重挂两槽 Surface |
| `public void focusSlot(int which)` | :1299 | 外部导焦（MiniPlayer 空白区点击用） |
| `public void requestConsent()` | :1395 | 请求录屏授权 |
| `public void deployIfBound()` | :1465 | 两槽都有包名就部署 |
| `public void deploySlotPublic(int which)` | :1585 | 外部（选完应用后）部署指定槽 |
| `public void applyScene(String pkgA, String pkgB)` | :1599 | G2 场景一键：两槽包名落盘后整体布屏 |
| `public void healSlotSoon(int which)` | :1706 | 点一下后兜底自愈 |
| `public void startRepin()` | :1795 | 启动跳主屏后自动搬回 |
| `public void startWatch()` | :1809 | 启动 root 事件订阅 |
| `public void updateHintsPublic()` | :1982 | 刷新提示 |
| `public void selfHealPublic()` | :1985 | 周期自愈入口 |
| `public static String loadPkg(Context ctx, int which)` | :1992 | 读槽位绑定包名（带进程级缓存） |
| `public static void savePkg(Context ctx, int which, String pkg)` | :2003 | 写槽位绑定包名（写路径收口） |
| `public static void refreshPkgCache(Context ctx)` | :2014 | 外部直写 prefs 后刷缓存 |
| `public static void showPicker(Activity act, int which, PipBoard board)` | :1912 | 弹应用选择器 |

### 内部 View 承载

- **SurfaceView svA, svB**（PipBoard.java:115, 237-238）— 主输出，承载 VD 实时画面
- **TextureView snapA, snapB**（PipBoard.java:207, 445-448）— frozen 槽快照直渲（VD 输出挂 SurfaceTexture，GPU 合成零拷贝）
- **FrameLayout colA, colB**（:116）— 两块画布的容器（单应用模式下隐藏其一）
- **FrameLayout boxA, boxB**（:117）— 画布盒：Surface/提示/空态/遮罩都在里面

### "把某一槽的画布显示到某个 View"的入口

**没有这样的公开入口。** PipBoard 内部的 SurfaceView/TextureView 是构造时建好的私有字段（svA/svB/snapA/snapB），没有方法可以把某一槽的输出挂到外部任意 View 上。唯一挂 Surface 的路径是：
1. `attachTo(MirrorSlot, Surface, w, h)` — 私有方法（PipBoard.java:1608）
2. `MirrorSlot.attachSurface(Surface, w, h, dpi)` — 公开但需要 Surface 实例（MirrorSlot.java:603）
3. `MirrorSlot.setSnapshotOutput(Surface)` — 快照输出面（MirrorSlot.java:166）

---

## 2. MirrorSlot / MirrorHost

### 结论
**MirrorHost 拥有 VirtualDisplay 的生命周期**（进程级常驻），**MirrorSlot 是一块 VD 的镜像**（包含 VD 对象、displayId、Surface 挂摘、触摸转发）。一个槽绑定一个 Surface 通过 `deploy()` 或 `attachSurface()`。

### 谁拥有 VirtualDisplay

`MirrorHost` 是进程级持有者（MirrorHost.java:22-28）：
- `MirrorHost.slot(Context ctx, String name)` — 取或建进程级槽位（:44-51）
- `MirrorHost.slot(int which)` — 按编号取（:53-55）
- `SLOTS` 是 `static final Map<String, MirrorSlot>`（:28）

VD 归 MirrorHost 常驻的红线（MirrorHost.java:13-20 注释）：
> "VD 一旦释放，系统会把屏上的任务倒回默认屏...所以 VD 的生命周期挂在进程上而不是 MirrorActivity 上"

### 一个槽怎么绑定到一个 Surface

**`MirrorSlot.deploy(MediaProjection mp, String pkg, Surface surface, int w, int h, int dpi)`** — MirrorSlot.java:264
- 幂等部署，sig = pkg + surface + 尺寸，没变直接返回 true
- 必须在后台线程调用（内部跑 su）
- 建屏策略三路：①flags=0 私有屏直建 ②TRUSTED 直建 ③MediaProjection 兜底

**`MirrorSlot.attachSurface(Surface surface, int w, int h, int dpi)`** — MirrorSlot.java:603
- Surface 后到（SurfaceView 回调晚于建屏）：把已有 VD 的输出挂到这块 Surface
- frozen 槽只挂面不 resize（:606-627）

### detachSurface 的语义

**`MirrorSlot.detachSurface()`** — MirrorSlot.java:953-964
```java
public void detachSurface() {
    synchronized (LIFE_LOCK) {
        if (rootBased && displayId > 0) {
            final int d = displayId;
            rootExecAsync(() -> PrivClient.surface(d, null));
            ready = false;
            return;
        }
        try { if (vd != null) vd.setSurface(null); } catch (Throwable ignore) {}
        ready = false;
    }
}
```
**语义：只断输出，保留 VD 与目标任务栈。** 下次 surface 回来再挂（`attachSurface` / `deploy` 幂等处理）。

### 进程级常驻的纪律体现在哪几个方法里

1. **`MirrorHost.slot()`**（:44-51）— 进程级单例，退出页面不销毁
2. **`PipBoard.onDestroy()`**（PipBoard.java:310-325）— 只断 Surface 不拆屏
3. **`MirrorSlot.detachSurface()`**（:953-964）— 只 `setSurface(null)`，VD 保留
4. **`MirrorSlot.teardown()`**（:1056-1064）— 真正拆屏，唯一入口是 `MirrorHost.clear()`
5. **`MirrorHost.clear(Context ctx, int which)`**（:58-75）— 拆屏 + force-stop 应用 + 忘绑定

---

## 3. HomeActivity.java 中 PipBoard 的创建与布局

### buildUi() 里 PipBoard 的创建与布局

**HomeActivity.java:358-468** `buildUi()` 方法：

```java
// :364-381 创建 pager 并加页
pager = new PagerView(this);
// ...
FrameLayout mainPage = buildMainPage();  // :367
// ...
pager.addView(mainPage);  // :380

// :383-385 pager 的 bottomMargin
FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(-1, -1);
plp.bottomMargin = dockH();   // 常驻导航栏不被翻页内容盖住
root.addView(pager, plp);
```

**HomeActivity.java:451-468** `buildMainPage()` 方法：

```java
private FrameLayout buildMainPage() {
    FrameLayout page = new FrameLayout(this);
    page.setBackgroundColor(0x00000000);  // 批次 CI：主页透明

    pip = new PipBoard(this, slot -> PipBoard.showPicker(this, slot, pip), true, model);  // :456
    pip.setOnEnterSlot(this::expandSlot);  // :458

    // 批次 CI：整卡悬浮 —— 四周 10dp 边距露壁纸
    FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(-1, -1);
    int pm = dp(10);
    plp.setMargins(pm, pm, pm, pm);  // :465-466
    page.addView(pip, plp);  // :467
    return page;
}
```

### onPageChanged 里的完整逻辑

**HomeActivity.java:826-836**：

```java
/** 翻页回调：单应用模式锁了翻页，万一被程序切走，这里兜底退回分屏。 */
private void onPageChanged(int index) {
    if (index != pageMain && pip != null && pip.isSingle()) {
        pip.showSplit();
        enableSwipe(true);
        setDockCollapsed(false);
    }
    // 批次 J：负一屏可见时才跑开关状态轮询（2s tick 在 setActive 里控）
    if (negPage != null) negPage.setActive(index == PAGE_NEG);
    // 批次 C：驻车页同理 —— 不可见不订阅心跳、不取数
    if (carPage != null) carPage.setActive(index == pageCar);
}
```

**语义**：离开主页（pageMain）时，如果 PipBoard 处于单应用模式（`isSingle()`），强制退回分屏（`showSplit()`），解锁翻页，展开底栏。

### syncVdPip() / VirtualPipController 的角色

**HomeActivity.java:343-356** `syncVdPip()`：

```java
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
```

**角色**：`VirtualPipController` 是**另一套独立的 VD 画中画管线**（批次 W 复刻车联助手），与 PipBoard/MirrorSlot 体系并存。`syncVdPip()` 根据开关决定是否在 `android.R.id.content` 上挂 `VdPipView`（悬浮窗形态）。**这套与 PipBoard 无关，是独立的单 VD 单槽方案。**

---

## 4. VdPipView.java 与 VirtualPipController.java

### 结论
**VdPipView 和 VirtualPipController 是一套独立的、与 PipBoard 无关的 VD 画中画方案。** 它们是"单 VD、单槽、悬浮窗形态"的旧实现（批次 W 复刻车联助手）。**不能**在 PipBoard 之外的另一个 View 里挂 PipBoard 的画布。

### VdPipView.java

- 继承 `LinearLayout`，是桌面内嵌的画中画视图（VdPipView.java:33）
- 内部有自己的 `SurfaceView sv`（:41, 87）
- 部署走 `VirtualPipController.create()` 建独立 VD（:170）
- **与 PipBoard 的 MirrorSlot 完全无关**

### VirtualPipController.java

- 纯静态工具类（:32, 66 私有构造）
- 持有**一个**静态 VD：`private static VirtualDisplay sVd`（:58）
- `create(Context, String pkg, Surface sf, int w, int h, int dpi)` — 建屏（:162-184）
- `release()` — 拆屏（:452-464）
- **单例/所有权限制**：全局只有一个 `sVd`，`create()` 开头先调 `release()` 拆旧的（:164）

### 能不能在 PipBoard 之外的另一个 View 里再挂一块画布？

**不能。** 原因：
1. PipBoard 的画布输出挂在 `svA/svB`（SurfaceView）和 `snapA/snapB`（TextureView）上，都是 PipBoard 构造时建的私有字段
2. `MirrorSlot` 的 Surface 挂摘通过 `deploy()` 和 `attachSurface()`，需要传入 Surface 实例
3. 理论上可以从 `MirrorSlot` 拿到 `displayId`，然后自己建一个 SurfaceView 并调 `MirrorSlot.attachSurface()`，但这会**抢走** PipBoard 里对应槽的输出（一个 VD 只能挂一个 Surface）
4. `VirtualPipController` 是独立的单 VD 方案，与 PipBoard 的 MirrorHost/MirrorSlot 体系无关

---

## 5. 音乐相关接口

### DockBar.bindMedia

**DockBar.java:294-339**：

```java
public void bindMedia(MediaListenerService.Snap s, String targetPkg)
```

- 媒体横幅（升级为完整播放器）：歌名 + 歌词行走马灯 + 上下曲/播放暂停
- `targetPkg` = 要控制的包（画中画挂载的那个；null = 当前会话兜底）
- 调用点：`HomeActivity.refreshMini()`（:484-492）

### HomeActivity.focusMediaCanvas

**HomeActivity.java:475-481**：

```java
private void focusMediaCanvas()
```

- Dock 媒体横幅点击：媒体源正在画布里 → 导焦到那块画布（不新开页面）
- 媒体源在后台（没进画布）→ 什么都不做
- 接线：`dock.setOnBannerClick(this::focusMediaCanvas)`（:389）

### LauncherModel.mountedMusicPkg()

**HomeActivity.java:495-504**（不是 LauncherModel 的方法，是 HomeActivity 的私有方法）：

```java
private String mountedMusicPkg()
```

- 画布槽位（1/2）上正挂着的音乐包；没有返回 null
- 遍历两个槽，用 `PipBoard.loadPkg()` 读包名，`MediaListenerService.isMusicPkg()` 判定
- 调用点：`refreshMini()` 里 `dock.bindMedia(s, target)` 的 `target` 参数（:491）

### MiniPlayer.java

- 常驻媒体条（36dp 一条），固定在画布与底栏之间（MiniPlayer.java:22）
- 构造：`public MiniPlayer(Context ctx)`（:29）
- 绑定：`public void bind(MediaListenerService.Snap snap)`（:119）
- 导焦：`public void setOnInfoClick(Runnable r)`（:88）
- **与 DockBar.bindMedia 并存，共用 MediaListenerService 数据源**

### Lyrics.nowPlaying()

**Lyrics.java:191-193**：

```java
public static String nowPlaying() {
    return title.isEmpty() ? "" : (artist.isEmpty() ? title : artist + " - " + title);
}
```

- 返回当前播放的歌名（歌手 - 歌名格式）
- 静态方法，数据来自 Lyrics 内部的静态字段

### "音乐区复用画中画槽"最接近的实现

**WallpaperPage.refreshMusBlock()** — WallpaperPage.java:1046-1086

```java
public void refreshMusBlock()
```

- 壁纸页上的音乐块（musBox），原位改文本（M4 审计纪律，无结构重建）
- 数据源：`MusicService.queue()` / `MusicService.index()` / `MusicService.currentArt()` / `MusicService.isPlaying()`
- 远端会话兜底：`Lyrics.activeController(getContext())`（:1078）
- **与画中画槽无关**，musBox 是纯 UI 卡片，不挂 VD Surface

**最接近"音乐区复用画中画槽"的实现是 HomeActivity.mountedMusicPkg()**（:495-504）：它检查画中画槽 1/2 上挂的是不是音乐包，然后让 DockBar.bindMedia 控制那个包。**这是"音乐控制走画中画槽"的唯一接线点。**

---

## 6. 红线复核

### docs/AI-GUIDE.md

**§4.4 画中画：退出页面绝不能拆屏**（:117-123）：

> VD 一旦 `release()`，系统会把屏上的任务倒回默认屏 —— 桌面立刻冒出全屏应用
> （用户原话："每次进入桌面还是应用界面"）。VD 归进程级 `MirrorHost`，
> `PipBoard.onDestroy`（HomeActivity / MirrorActivity 都转发到它）只
> `detachSurface()`；拆屏的唯一入口是 `MirrorHost.clear()`
> （长按 → 清空该槽，会 force-stop 画中画里的应用）。

**§4.5 画中画：触摸只进焦点画布，切换必须补 CANCEL**（:125-130）：

> CarPlay 纪律（批次 N）：非焦点画布的第一下触摸只切焦点，**不吃进 App**；
> 切换瞬间给刚失焦的画布补 `ACTION_CANCEL`（`cancelStroke`）——否则多指
> （一指拖着左画布、二指点右画布）会留下鬼拖痕。空画布例外：没有 App 可
> 误触，第一下直接弹选择器（可发现性优先）。

### CarHomePage.java 头注释（:17-24）

> 改这页之前先读三条红线：
>  1. 本页绝不创建 / 持有 / 释放任何 VirtualDisplay。屏和任务归 MirrorHost / MirrorSlot，
>     离开本页只许 detachSurface —— 拆屏会把屏上任务倒回默认屏，桌面立刻冒全屏应用
>     （AI-GUIDE 4.4，批次 L 的原始事故）。
>  2. 刷新一律原位改文字（审计 M4 纪律），不许 requestLayout 风暴；
>     所有周期任务只挂 Heartbeat 全局 1s 总线，不再新起 Handler 定时器（批次 Y6 收敛）。
>  3. 一切状态从 LauncherModel 读，不在内存字段里缓存配置副本 —— 旋转、换肤、
>     整点都会走 setContentView(buildUi()) 重造本页，只有存档能还原现场。

### PipBoard.java 关于 bottomMargin

**PipBoard.java:1021-1037** `applyKeybar()` 方法（批次 S 键条移除后）：

```java
private void applyKeybar(int which) {
    // 批次 S：键条已移除——画布不让位（squeeze 恒 0），barA/barB 恒 null
    if (boxA != null) {
        FrameLayout.LayoutParams pa = (FrameLayout.LayoutParams) boxA.getLayoutParams();
        if (pa.bottomMargin != 0) {
            pa.bottomMargin = 0;
            boxA.setLayoutParams(pa);
        }
    }
    // ... boxB 同理
}
```

**语义**：键条移除后，boxA/boxB 的 bottomMargin 恒为 0。改 bottomMargin 会让画布挤压/释放，触发 surfaceChanged → VD resize。**现有代码里只有 setDockCollapsed() 改 pager 的 bottomMargin（HomeActivity.java:854-856），不改 PipBoard 内部的 box margin。**

### 关于"在别的页面挂同一块画布"

**没有显式禁止的注释/文档。** 但从代码结构看：
1. 一个 MirrorSlot 同一时刻只能挂一个 Surface（`deploy()` / `attachSurface()` 都是换 Surface，不是复制）
2. PipBoard 的 svA/svB/snapA/snapB 是私有字段，没有公开方法把输出挂到外部 View
3. 如果要在 CarHomePage.sideLayer 里显示画中画，必须新建 SurfaceView 并调 `MirrorSlot.attachSurface()`，但这会**抢走** PipBoard 对应槽的输出

---

## 在 CarSideView 里复用槽 1 或槽 2 的画面，最小改动方案（含风险）

### 方案 A：共享 Surface（不可行）

一个 VD 只能挂一个 Surface。如果 CarSideView 的 SurfaceView 调 `MirrorSlot.attachSurface()`，PipBoard 里对应槽的 svA/svB 就黑了（surfaceDestroyed → detachSurface）。**不能两边同时显示同一 VD 输出。**

### 方案 B：快照读面分流（可行，但有 frozen 限制）

**前提**：目标槽必须是 frozen 槽（`resizeFrozen() = true`，即不可缩放应用如网易云）。

**原理**：frozen 槽的 VD 输出在分屏态挂在 `snapA/snapB`（TextureView）上，由 `MirrorSlot.setSnapshotOutput(Surface)` 管理。如果能在 CarSideView 里也建一个 TextureView，并调 `setSnapshotOutput()` 把输出分流过来...

**问题**：`setSnapshotOutput()` 是**替换**语义（MirrorSlot.java:166-178），不是分流。新 Surface 进来，旧 Surface 就被替换。**PipBoard 的 snapA/snapB 会黑掉。**

### 方案 C：独立 VD（推荐，零侵入）

**在 CarSideView 里建一套独立的 MirrorSlot + VirtualDisplay**，与 PipBoard 的 slotA/slotB 完全无关。

**步骤**：
1. `MirrorHost.slot(Context ctx, String name)` 传一个新名字（如 `"carSide"`），拿到独立的 MirrorSlot 实例
2. CarSideView 内部建 SurfaceView，surfaceChanged 时调 `MirrorSlot.deploy(mp, pkg, surface, w, h, dpi)`
3. 包名从 `PipBoard.loadPkg(ctx, slot)` 读（与 PipBoard 共享绑定数据）
4. 音乐控制复用 `HomeActivity.mountedMusicPkg()` 的逻辑

**风险**：
- **VD 数量翻倍**：原来 2 个 VD（slotA/slotB），现在 3 个。Android 系统对 VD 数量有上限（设备相关，通常 4-8 个），3 个一般没问题
- **MediaProjection 授权**：如果走投影兜底路，需要额外的 MediaProjection 实例（一个 MP 只能建一个 VD）。但批次 R 起首选 flags=0 私有屏直建，不需要 MP
- **内存/CPU 开销**：多一个 VD = 多一个应用实例在跑（如果绑不同包）或同一个应用的多一份渲染（如果绑同包）
- **触摸转发**：CarSideView 的 SurfaceView 需要自己的 TouchForward，与 PipBoard 的互不干扰

**最小改动量**：
- 新建 `CarSideView.java`（约 200 行），内部建 SurfaceView + 独立 MirrorSlot
- `CarHomePage.java` 的 sideLayer 里 addView(CarSideView)
- `LauncherModel` 加 `carSidePkg` 字段（或用 `carMusicSlot` 指定的那个槽的包名）
- 零侵入 PipBoard / MirrorSlot / MirrorHost

### 方案 D：PipBoard 输出复制（不可行）

VD 输出是 GPU 渲染的 Surface，没有公开的"复制一份"API。ImageReader 可以读帧，但延迟高（批次 Y5 已退役这条路的 600ms 泵）。**不可行。**

### 结论

**方案 C（独立 VD）是唯一可行且零侵入的方案。** 风险可控（VD 数量 3 个在安全线内），改动集中在 CarSideView 新文件 + CarHomePage 接线 + LauncherModel 加一个字段。
