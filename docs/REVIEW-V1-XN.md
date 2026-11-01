# 批次 V1 + XN 总复盘（用户真机验收前）

> 范围：`b1650f1..HEAD`（批次 V1 视觉改造 + 批次 XN 信源仲裁）
> 状态：本地已提交（`f6cf800` / `a34e9b7`），**未推送**——用户真机测试通过后再推。
> 验证：每步 + 收口共 6 次 aapt2+javac typecheck，全绿。

## 一、两批改了什么

| 批次 | 主题 | 文件 | 量 |
|------|------|------|-----|
| V1 | 导航卡片毛玻璃 / 默认增大 / 画中画2高度联动 | GlassDrawable / NavCard / PipBoard / PipCardDeck | +175/−31 |
| XN | 导航信源仲裁（画中画1择源转发手机版高德） | NavSource(新) / NavCard / LauncherModel / HomeActivity / PipBoard / PipCardDeck / SettingsSectionActivity | +229/−5 |

用户原始诉求对应关系：

1. 「纯黑不美观，要底栏毛玻璃」→ V1-① NavCard 换 GlassDrawable，玻璃度接主题包「玻璃」旋钮；
2. 「默认太小」→ V1-② 字号档 26/20/13/32 → 30/24/15/40，另加高度自适应（1.0~1.6）；
3. 「画中画2变大变小卡片没变化（固定死了）」→ V1-③ deck/导航卡高度 WRAP→MATCH，拖竖 splitter 实时联动；
4. 「画中画1是哪个地图在导航就转发哪个」→ XN NavSource 仲裁 + 设置页开关「导航信源跟随画中画1」。

## 二、每步复盘与修复记录

### V1-① 毛玻璃

- 修潜伏 bug：`GlassDrawable.setAlpha` 直接覆盖 fill alpha——玻璃度 <100 时任何
  setAlpha 调用会把玻璃度冲回 100。改为按构造基值等比缩放（当前无外部调用方，
  预防性修正，DockBar/键条视觉逐字节不变）。
- 设计取舍：底色恒深 `0x121216` 不吃 `Skin.card`——亮色主题下 card 是浅色，
  卡片文字恒白/黄会瞎。玻璃度（透明度）跟主题走，颜色不跟。
- 构造签名 1参→2参：全仓唯一构造点 PipCardDeck（grep 实证），无遗漏。
- 刷新链：`skinSignature()` 含 themeGlass（HomeActivity:378）→ 拖滑杆整树重建
  → 构造重读，无需新增监听。

### V1-② 字号

- 最大坑提前绕开：fit 自适应若在 WRAP 高度下激活 →「字号↑→高度↑→再放大」
  正反馈自激。加 `heightLocked` 闸：只有 deck MATCH（V1-③）才开。
- 收敛性：natural 基准只由用户档位 scale 决定，fit 单次计算收敛；死区 0.05
  防拖 splitter 字号频跳；只调字号不重建视图。
- 观察点：极矮 navHost + 大字号极端组合可能裁字（applyVSplitRatio 已有
  240px 最小像素夹取缓解，真机再调）。

### V1-③ 高度联动

- 根因一行：`attachNavCard` 高度 WRAP_CONTENT——卡片只按内容排版，navHost
  变化与它无关。改 MATCH 后联动链：navHost weight → deck → 卡片 → onSizeChanged。
- 原计划加 navHost weight 下限，复盘发现 240px 夹取已存在（lo≥15），不重复造。
- 其余三张卡（车况/行程/相册）保持 WRAP：相册按 4:3 取景设计，拉满变形。

### XN-② 仲裁

- 修存量 bug：deck 长按菜单「收起卡片区」只 setEnabled(false)，AN binder 照挂
  （onResume 不重跑）白耗连接 → 统一走 NavSource.apply。
- 修自写 bug ×2：① NavSource 单槽 onChange Runnable 被「旧卡 detach 晚于新卡
  注册」时序擦除 → CopyOnWriteArrayList 多播（同项目 sink 纪律）；②
  `this::applyNavGate` 方法引用每次求值出新实例、remove 摘不掉 → 提字段 gateCb。
- NC 不做服务级停启：消费端门闩即等效关闭，避开 NC 复盘里 bind 失败永久卡死
  的回归面；AN 启停走 AmapNavClient（start:129 幂等短路实证，频繁 apply 零开销）。
- legacy 等价性：navFollowPip=false 时 HomeActivity K4 段 4 行 if/else 换
  NavSource.apply，语义逐行等价（navEnabled→start(navPkg)/stop）。

### XN-③ 设置页

- 单进程实证（manifest 无 android:process）：设置页拨闩即桌面静态态生效。
- toggleRow 自带 flip→save→render，无需额外落盘代码。

## 三、跨批交互核查（总体复盘重点）

| 交互点 | 结论 |
|--------|------|
| XN `stop()`→`deliver(null)`→`onNavState(null)` | 在门闩判断之前，showQuick 清态正确——切源/关卡时卡片立即回车速态 |
| V1 MATCH 高度 × XN 门闩清态 | showQuick/applyVisibility 只动显隐与订阅，不动布局参数，互不干扰 |
| NavSource.apply 高频调用 × AmapNavClient.start | start 对 bound 状态短路（AmapNavClient:129），无重复 bind |
| GlassDrawable 双参构造 × 既有调用点 | 1参委托 0x121216×80%，DockBar/键条口径不变 |
| setHeightLocked(true) 在 addCard(nav) 之后 | addCard 先落 MATCH LayoutParams 再开闸，onSizeChanged 首帧即按 MATCH 口径计算 |

## 四、已知限制与真机测试清单

已知限制（设计如此，不是缺陷）：
- 仅画中画1（槽1）参与择源——用户原话只提画中画1；
- 其他地图（百度/腾讯）未接，`isPhoneNavPkg` 白名单是扩展点；
- vivo NB 通道本机死（无 com.vivo.car.networking），门闩仍归 PHONE 组。

真机测试清单：
1. 毛玻璃：卡片透出壁纸、描边+顶部高光与底栏同语言；设置→主题→玻璃滑杆拖动回桌面，透光度变化；
2. 字号：默认比之前大一圈；拖竖 splitter 拉高画中画2上方区域 → 卡片变高、字号自适应变大；拖矮 → 回落；
3. 卡片区切到车况/行程/相册卡 → 三卡仍按内容高，不跟着涨（预期行为）；
4. 亮壁纸下卡片文字读清度；
5. XN：设置开「导航信源跟随画中画1」→ 槽1 挂手机高德导航 → 卡片出导航信息；切车机高德 → NC 数据；挂非地图应用 → 卡片回车速态；
6. 回归：关「导航信源跟随画中画1」（默认）→ 行为与升级前一致；关「右上卡片区」→ AN 停绑（logcat 无 binder）。

## 五、遗留

- 极矮+大字号裁字观察点（V1-②）；
- vivo 通道转向图标 bounds 30dp 未随字号缩（通道死，低优）；
- 二期候选：真·壁纸模糊（MapGlass 路子）；大模式两行排版；datas type 5/8/12/14/21 扩展消费；百度/腾讯接入。
