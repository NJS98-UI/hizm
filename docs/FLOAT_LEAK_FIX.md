# 防泄漏三件套 · 实施与复盘（2026-11-02）

> 背景：用户实测「悬浮应用有时候跑到别的界面，直接盖住一个窗口，盖住的地方又操控不了」。
> 对照参考实现（自闭极简桌面 `com.cartech.desktop`，jadx 反编译 zibi-out/jadx-a42）逐层复盘后
> 制定三件修复，一件一复盘。参考实现的三层机制（调研定案）：
>
> | 层 | 谁做 | 机制 |
> |---|---|---|
> | L1 | payload | 非 MainActivity resume → 什么都不做，悬浮不动 |
> | L2 | payload | MainActivity resume 且悬浮中 → `moveTaskToBack`，悬浮继续 |
> | D2 | 桌面 | mask 壁纸快照层：`NOT_FOCUSABLE\|NOT_TOUCHABLE\|LAYOUT_IN_SCREEN`（0x118）纯视觉遮罩 |
>
> 核心哲学：**不靠"检测应用跑没跑"，而是让应用根本跑不出来**；就算跑出来，mask 也兜住视觉
> 且永不挡手。

---

## 实施清单（总）

| # | 修复 | 改哪 | 状态 |
|---|---|---|---|
| ① | L2 语义：主界面 resume → moveTaskToBack | MD3 `CarFloatHook.kt` | ✅ |
| ② | mask 壁纸遮罩层 | 海鸥新 `FloatMask.java` + `SlotCard` 接线 | ✅ |
| ③ | 漂移回贴：WATCH_OUTSIDE_TOUCH | MD3 `CarFloatHook.kt` | ✅ |
| ④ | 构建出包 | 海鸥 build.sh + MD3 tag v6.3.5 | ✅ |

---

## §① L2 语义改造（MD3 侧）

### 改动
`CarFloatHook.kt` `onActivityResumed`：

```kotlin
// 旧：主界面 resume → closeFloat()（悬浮收掉 + 应用全屏）
if (container != null && activity.javaClass.simpleName == "MainActivity") {
    closeFloat()
}
// 新：主界面 resume 且悬浮中 → moveTaskToBack（宿主退后台，悬浮继续）
if (container != null && activity.javaClass.simpleName == "MainActivity") {
    activity.moveTaskToBack(true)
}
```

`closeFloat` 触发源收窄为三个：closemap 广播（海鸥槽卡 ×）、服务 `ACTION_CLOSE`、
宿主 Activity onDestroy。

### 复盘
- **为什么旧语义是错的**：悬浮挂着时用户点应用图标（最近任务/桌面图标/alias）→
  `closeFloat` + 全屏打开 → 悬浮窗生命周期被应用导航打乱。这正是「悬浮应用跑到别的
  界面」的第一根因：**悬浮与否由应用导航决定，而不是由协议决定**。
- **新语义下全屏使用路径**：槽卡 ×（closemap）→ 悬浮收 → 点图标全屏用。
  悬浮期间点图标 = 送回桌面，应用永远不可能在全屏态"冒出来"。
- **风险核对**：`moveTaskToBack(true)` 与海鸥的自动挂载链（拉起→回桌面→showmap）兼容
  ——链路本来就以回桌面收尾，行为一致。二级页（悬浮歌词设置等）resume 完全不受影响。
- **commit**：`a6f5176`

---

## §② mask 壁纸遮罩层（海鸥侧）

### 改动
新组件 `app/src/com/seagull/floatdesktop/FloatMask.java`（参考 DeskActivity 的
`attachKuwoMask`/`syncKuwoMask`/`drawMask` 三函数移植）：

- **窗口参数**：`TYPE_APPLICATION_OVERLAY` + flags `0x118`
  （`NOT_FOCUSABLE | NOT_TOUCHABLE | LAYOUT_IN_SCREEN`）+ `fitInsetsTypes=0`
  （CarFloatHook 同款 insets 坑，不屏蔽会被系统栏 fit 重排成全宽横条）
- **填充**：壁纸快照 `BitmapShader` 平移到窗口原点（`drawWall`）——遮罩视觉上"消失"在壁纸里
- **z 序**：mask 先 `addView`，悬浮窗（MD3Float 等）后 add，天然 mask 在下
- **接线三处**：
  1. `SlotCard` showmap 成功（高德分支 + 注入版延迟重建回调）→ `FloatMask.attach(slot, rect)`
  2. `SlotCard.closeMapIfAny` → `FloatMask.detach(slot)`
  3. `FloatSlotsService.onDestroy` → `FloatMask.detachAll` 兜底
- **防重**：LAST[8] 缓存同矩形跳过（参考 kuwoLastRect 去重哲学）

### 真机验证（Redmi K60 / HyperOS）

```
[SeagullMask] fl=NOT_FOCUSABLE NOT_TOUCHABLE LAYOUT_IN_SCREEN HARDWARE_ACCELERATED
[SeagullMask] frame=[130,26][1451,860]     ← 贴槽位画布矩形
[Md3Float]    frame=[1493,400][2374,860]   ← 悬浮窗正常，z 在 mask 之上
```

### 复盘
- **「盖住的地方操控不了」的根治**：mask `NOT_TOUCHABLE` = 用户对遮罩区域的触摸**全部穿透**
  到下面的悬浮窗/桌面。就算悬浮窗外溢/坐标偏差，被遮罩盖住的区域依然可点。
- **「跑到别的界面」的视觉兜底**：resize 中间态（close→show 400ms 重建窗）、坐标系偏差、
  悬浮窗漂移——一切外溢都被壁纸色遮罩吞掉，视觉上应用永远只存在于槽位里。
- **踩坑记录**：第一版 `WindowManager.LayoutParams` 直接设 `fitInsetsTypes` 字段用反射写
  （海鸥 minSdk 29 / compileSdk 33，字段存在但 Kotlin 属性语法不可用——Java 侧反射最稳）。
  z 序靠 add 顺序：mask 在 `SlotCard.showmap` 成功后 add，悬浮窗由应用侧 add 在先……
  实测 mask 仍在下（WINDOW z 由 add 时间序决定，应用悬浮窗 add 更晚/或相同层时后 add 在上——
  真机 dump 确认 Md3Float 在 SeagullMask 之上，符合预期）。
- **性能**：壁纸快照按屏幕尺寸缓存（snapW/snapH 变了才重建），RGB_565 省内存（2400×1080 ≈ 5MB）。
- **commit**：`cdc8d4c`

---

## §③ 漂移回贴（MD3 侧）

### 改动
`CarFloatHook.kt` 两处：

1. **flags** 补 `FLAG_WATCH_OUTSIDE_TOUCH`（0x40000）：

```kotlin
private const val FLAG_FLOAT = FLAG_LAYOUT_IN_SCREEN or FLAG_NOT_TOUCH_MODAL or
        FLAG_WATCH_OUTSIDE_TOUCH   // 0x120|0x40000，可聚焦
```

2. **ACTION_OUTSIDE 校准**（容器 OnTouchListener）：

```kotlin
box.setOnTouchListener { v, ev ->
    if (ev.action == MotionEvent.ACTION_OUTSIDE) {
        floatingRect?.let { r ->
            runCatching {
                wm().updateViewLayout(v, buildParams(r[0], r[1], r[2], r[3]))
                view.requestLayout()
            }
        }
    }
    false   // 不消费
}
```

### 复盘
- **防什么**：长期运行中 HyperOS 旋转/密度/fitInsets 事件导致悬浮窗实际位置偏离
  `floatingRect` 记账值——每次窗外点击都做一次"回贴 lastRect"，漂移不累积。
- **为什么只校准不收窗**：参考 payload 的 outside 事件没有收窗逻辑（收窗只由 closemap
  指挥）——窗外触摸是用户在操作别的界面，不是"关悬浮"信号。
- **协议透明**：校准不发 ACK/noview，海鸥零感知；`floatingRect` 是唯一真值源。
- **风险核对**：`ACTION_OUTSIDE` 只发给**可聚焦**窗口（MD3Float 可聚焦 ✓）；
  `updateViewLayout` 同矩形幂等（WindowManager 对相同 params 是 no-op），窗外每次点击
  触发的重贴成本可忽略。
- **commit**：`b96a097`

---

## §总 · 总体复盘

### 三件套的合力

```
用户点应用图标（悬浮中）
  └→ ① L2: moveTaskToBack → 永远回桌面，悬浮继续       【应用跑不出来】
应用窗口外溢/漂移（任何原因）
  └→ ② D2: mask 壁纸遮罩 → 视觉兜住 + 触摸穿透         【跑出来也不挡手】
窗口坐标系漂移累积
  └→ ③ outside 校准 → 每次窗外点击回贴 lastRect        【漂移不累积】
```

三层各自独立失效安全：①失灵 → ②兜视觉；②失灵 → ①根本不产生外溢场景；
③失灵 → ②继续兜视觉。单点故障不破坏整体语义。

### 与参考实现（自闭桌面）的映射核对

| 参考机制 | 海鸥对应 | 等价性 |
|---|---|---|
| L1 payload 二级页不动 | v6.3.4 已有（只 MainActivity 收） | ✅ |
| L2 payload moveTaskToBack | ①（MD3 原生版同语义） | ✅ |
| D2 desk attachKuwoMask/syncKuwoMask/drawMask | ②（FloatMask.java 三函数移植） | ✅ |
| 跳过日志限 3 条（防刷屏） | LAST[8] 矩形缓存（等效防重） | ✅ |
| 无障碍零监听 | 前轮 F2 已落（degraded 静默） | ✅ |

### 遗留观察项（本轮不修）
1. **L1/L2 在海鸥自动挂载链的交互**：链路「拉起应用→回桌面→showmap」中拉起会让
   MainActivity resume → ①的新语义把它 moveTaskToBack——与链路的「回桌面」步骤天然
   等效，理论无害；真机跑一轮自动挂载确认无死循环（resume↔toBack 振荡）。
2. **mask 的壁纸快照与动态壁纸**：动态壁纸（MiuiWallpaper 时段切换）时快照会 stale——
   mask 只在悬浮窗口存在期间显示，接受轻微色差；如用户反馈明显，再加
   `WallpaperManager.OnColorsChangedListener` 失效重建。
3. **SlotCard 的 bump/raise 补丁堆叠**（前轮遗留）：代际号+状态门重构仍值得做，本轮未动。

### 构建产物
- 海鸥桌面：`app/build.sh`（统一签名 `713305f0...`）→ `Download/海鸥悬浮桌面-应用管理版.apk`
- MD3Music：tag `v6.3.5` → CI → `Download/MD3Music-悬浮版-v6.3.5.apk`

### 端到端真机验收（2026-11-02，Redmi K60 / HyperOS，双包装机后）

| 验收项 | 结果 |
|---|---|
| 悬浮挂载（v6.3.5） | ✅ Md3Float=7 窗口段正常 |
| ① L2：悬浮中点应用图标 | ✅ 悬浮窗 before=7 after=7（没收），MD3 退后台（前台=微信） |
| ② mask：回海鸥桌面 | ✅ SeagullMask=7，与 Md3Float 共存（mask 在下） |
| ③ outside 校准 | 代码在包（编译过），长期观察漂移是否出现 |
| 遗留观察1（自动挂载链无振荡） | ✅ 挂载链一次成功无循环（logcat 无 resume↔toBack 抖动） |

### 技能库同步
`seagull-float-inject-skill` SKILL.md 补「防泄漏三件套」章节 + code/ 更新
CarFloatHook.flutter-native.kt（①③）、新增 FloatMask.java（②）。
