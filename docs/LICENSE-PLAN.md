# 授权体系设计（批次 E 系列）

> 状态：设计定稿，代码实现中。本文是服务端 / 端侧 / 管理端**唯一契约**，
> 任何一方改了字段必须同步改这里，否则真机上就是静默失效。

## 0. 一句话架构

在线验证为主（Cloudflare Worker + D1 是唯一真相源），本地缓存 + 离线宽限期兜底，
**永不因断网变砖**；离线应急长码用 ECDSA P-256 自签，作为"服务器彻底联系不上"时的后门，
但同样记账、可撤销。降级只做**软降级**（锁增强功能），绝不锁桌面。

## 1. 命名与标识

| 名称 | 定义 |
|---|---|
| `fp` | 设备指纹。SHA-256(`ANDROID_ID\|manufacturer\|model\|brand\|device\|product\|release`)，取 hex 前 16 位**大写**。不含位置/电话/应用列表 |
| `code` | 在线激活码。12 位，字母表 `23456789ABCDEFGHJKMNPQRSTVWXYZ`（**30 字符自定义表**，剔除 0/1/I/L/O/U；别叫它 base32，它不是），展示为 `XXXX-XXXX-XXXX` |
| `emg` | 离线应急长码。`EMG1.<payloadB32>.<sigB32>`（约 190 字符，**粘贴输入**，不手打）。这里才是 RFC 4648 Base32（无填充、大写），与 `tools/emg.py` 的 `base64.b32encode(...).rstrip('=')` 逐字节一致，`LicenseCheck` 用官方向量钉住 |
| `kind` | `trial` / `year` / `perm` |
| 时间 | 全部 **Unix 秒**（UTC）。以服务器 `server_ts` 为准，端侧只做相对推进 |

### 为什么应急码用 P-256 而不是 Ed25519

Ed25519 在 Android 上的 JCA 支持（`Signature.getInstance("Ed25519")`）要 API 33+ 才可靠，
本项目 `minSdk=29`，车机 ROM 更是参差不齐；授权路径不能依赖设备。
`SHA256withECDSA` 自 API 1 起在 Conscrypt/BC 里都有，openssl 一行就能出钥匙。
签名从 64B 变 ~71B（DER），应急码长一点，但它是粘贴的，无所谓。

## 2. 授权策略（已与用户确认的参数）

| | 试用 | 七天 | 月卡 | 年卡 | 永久 | 应急码（未绑定） | 应急码（已绑定） |
|---|---|---|---|---|---|---|---|
| 有效 | 3 天 | 7 天 | 30 天 | 365 天 | 永久 | 72 小时 | 见载荷 |
| 验证间隔 | 24 h | 24 h | 7 天 | 7 天 | 30 天 | 首次使用时上报 | 首次使用时上报 |
| 到期后宽限 | 3 天 | 3 天 | 7 天 | 30 天 | 30 天 | — | — |
| 绑定 | 指纹，重装不给第二次 | 一码一机 | 一码一机 | 一码一机 | 一码一机 | 不绑 | 绑 `fp` |
| 换绑 | — | 自助 2 次 | 自助 2 次 | 自助 2 次 | 自助 2 次 | — | 不可 |

- **宽限从「到期时刻」起算**（作者口径：「到期还不验证，宽限 3 天」）。端侧只看
  `expiresAt + graceSec` 与当前时间比，不依赖"上次验证是哪天"，用户能自己算清；
  代价是长期离线的机器也能顶满宽限——离线机器本来就拦不住，撤销/停用仍在下一次联网时一票否决。
- **换绑计数记在码上**（`codes.rebinds_used`），不是记在设备上：一台机器换过两条码不该互相扣额度。
- 应急码**不延长**已有授权，只在"当前无有效授权且服务器联系不上"时顶一下，过期后回到原状态。
- **心跳**：桌面存活时（30 秒 tick + `pingDue` 节流），距上次**发起**超过 `HEARTBEAT_SEC = 10 min`
  就静默再验一次。撤销/停用/直接授权的生效上限就是它；一台机器一天 144 次请求、约 40 KB。
  验证周期本身是 1~30 天，没有心跳的话「撤销 / 停用 / 直接授权」要等一个周期才生效。
  节流按**上次发起**而不是上次成功（`pingDue`），所以断网也只是一小时 6 个包，不会变成重试风暴。
  不设后台定时器，桌面 Activity 销毁即停。
- **联网核对的四个触发点**（缺一个就会漏落地）：①启动 / 回前台（`applyLicenseGate`）；
  ②桌面存活时每 10 分钟心跳（30 秒 tick 问 `pingDue`）；③进「设置 → 授权」自动核对一次
  （批次 E9，用 `refresh` 到点才发包）；④用户手点「立即验证」（`verifyNow`，无视间隔）。
- **验证失败要说清为什么**（E9）：`classifyFail` 把异常归成 `connect / timeout / html / empty / other`
  五类，`failReason` 翻译成人话；`html` 专门对应主域被 Cloudflare 网页质询挡住的样子。
  失败只作为提示上屏，**不参与判定**，文案里禁止出现「撤销 / 过期 / 失效 / 停用」。
- **提醒**：到期或欠验证时启动弹一次「该联网了」，`REMIND_GAP_SEC = 1 天` 本地节流。
- 时钟回拨检测：本地时间 < 上次记录时间 − 24 h ⇒ 判为可疑，强制要求在线验证，离线不放行。

## 3. 软降级范围（唯一允许的降级方式）

`License.degraded()` 为真时：

1. 画中画 / 镜像（`PipBoard`、`MirrorSlot`、`MirrorActivity`）拒绝挂载，给一条说明；
2. 右上卡片区 `PipCardDeck` 整体收起（含导航卡）；
3. 驻车页行车增强块（OBD / 行程）只读不刷新；
4. 设置页顶部出现常驻"未激活"横幅，点进去就是激活页。

**永不锁**：桌面、时钟、壁纸、应用列表、音乐、设置本身。
不弹窗、不退出、不抹数据 —— 用户随时能进设置把码输回来。

## 4. 端侧状态机

```
UNKNOWN ──首次启动──▶ TRIAL_PENDING ──/api/trial ok──▶ ACTIVE(trial)
                          │网络失败▼
                     OFFLINE_GRACE ──宽限内每次启动重试──▶ ACTIVE
                          │超期▼
                       DEGRADED ──任意一次验证成功──▶ ACTIVE / EXPIRED
```

持久化（`SharedPreferences("seagull_lic")`，与 `LauncherModel` 的 JSON 分开，互不污染）：

| key | 含义 |
|---|---|
| `code` | 用户输入的在线码（空 = 试用） |
| `kind` | 上次服务端裁决的类型 |
| `expiresAt` | 服务端下发的绝对到期秒（perm = 0） |
| `lastOkAt` | 最后一次**成功在线验证**的秒（心跳也会推进它） |
| `lastRemindAt` | 上次弹提醒的秒（一天最多一次） |
| `lastTickAt` | 最后一次观察到的本地秒（用于回拨检测与离线推进） |
| `verdict` | `active/expired/revoked/paused/none` |
| `emgUntil` | 应急码生效到的秒 |
| `server` | 服务器基址覆盖（调试用，默认常量） |

## 5. 服务器 API 契约

基址（主）`https://lic.caogenfunan.me/`，备用 `https://seagull-license.caogenfunan.workers.dev/`
（同一份 Worker，端侧主域失败/返回 HTML 时自动退到备用）。所有请求 `POST`，`Content-Type: application/json`，响应统一信封：

```json
{ "ok": true,  "data": { ... } }
{ "ok": false, "err": "REBIND_LIMIT", "msg": "这台设备已绑定过 2 次，请联系作者" }
```

**请求体一律走 `readBody()`**（E7 起）：坏 JSON 直接回 `err:"BAD_JSON"`，不再 `catch(() => ({}))`
吞掉。此前客户端把请求体拼坏时，服务端会把它当「没带参数」回 `MISSING_PARAMS`，把格式 bug
伪装成参数缺失，整整一轮排查都被带偏。空请求体仍算 `{}`，由各自的参数校验回 `MISSING_*` ——
「没传」和「传坏了」必须是两个错误码。端侧对 `BAD_JSON` 不改判（见 `License.applyJson`），
所以这条改动只影响排查，不会伤到已授权的机器。

公共端点（应用调用，无需鉴权，按 IP 限流 60 次/分钟）：

| 端点 | 请求 | 成功 `data` |
|---|---|---|
| `POST /api/trial` | `{fp, app, hw}` | `{verdict:"active", kind:"trial", expiresAt, serverTs, remaining}` |
| `POST /api/activate` | `{fp, code, app, hw}` | `{verdict:"active", kind, activatedAt, expiresAt, serverTs, rebindsUsed}` |
| `POST /api/verify` | `{fp, code?, app, emgId?}` | `{verdict, kind, expiresAt, serverTs, remaining, offlineDays, blacklist:0/1}` |
| `GET /health` | — | `{ok:true, ts, devices, codes}` |

`/api/activate` 的决策全在纯函数 `planActivate(device, codeRow, fp, now)` 里（`selftest.mjs` 逐条钉住）：

| 情况 | 动作 | 换绑计数 |
|---|---|---|
| 码没有主人（`bound_fp` 为空） | `bind` 首次绑定 | **不动** |
| 码本来就绑在这台机器（设备行丢了绑定） | `bind` 补绑定 | **不动** |
| 码绑在别的机器，且 `rebinds_used < 2` | `rebind` 自助换绑，旧机器立刻置 expired | +1 |
| 同上但额度用完 | `REBIND_LIMIT` | — |
| 同一台机器贴同一张码 | `noop` 幂等，**不重算到期时间** | 不动 |

`/api/verify` 的裁决优先级：`blacklist` > `revoked` > `paused`（作者停用，可恢复）> `expired` > `active`。
带 `emgId` 表示"我正在用某条应急码"，服务器把它标 `used` 并把 `usedBy/usedAt` 记下来 —— 这样
应急码不会因为离线而变成不可控后门。

管理端（`POST /api/admin/<action>`，鉴权二选一）：

- `Authorization: Bearer <ADMIN_TOKEN>` —— 给 `tools/*.py` 用（Cloudflare secret，不进 APK）；
- body `{pw: "<管理员密码>"}` —— 给管理 APK 用。Worker 比对 `sha256(pw)` 与 `config.admin_pw_sha256`；
  同一 IP 连错 5 次锁 15 分钟。**管理 APK 里绝对不含 Cloudflare 令牌。**

| action | body | data |
|---|---|---|
| `setup` | `{pw}` | 仅当未设置过密码时可用 |
| `setpw` | `{pw}` | **只认 `ADMIN_TOKEN`**；`setup` 是单向门，这是唯一改密通道 |
| `stats` | — | `{devices, active, expired, revoked, trials, byDay:[...]}` |
| `list.devices` | `{q?, status?, sort?, limit?, offset?}` | `[{fp,kind,code,status,activatedAt,expiresAt,lastSeen,offlineDays,app,hw,notes}]` |
| `list.codes` | `{q?, status?, kind?, limit?, offset?}` | `[{code,kind,status,boundFp,issuedAt,expiresAt,note}]` |
| `get.device` | `{fp}` | 设备详情 + 最近 20 条事件 |
| `issue` | `{kind:"week"\|"month"\|"year"\|"perm", days?, note?}` | `{code, kind, days}` |
| `grant` | `{fp, kind:"week"\|"month"\|"year"\|"perm", note?}` | `{fp, code, kind, days, expiresAt}`（**直接授权**：当场生成一张绑好这台机器的码，作者不用把码抄到车上） |
| `pause` | `{fp}` | `{fp, status:"paused"}`（停用：可恢复，码不动；设备最多一个心跳（10 分钟）内降级） |
| `resume` | `{fp}` | `{fp, status:"active"}`（恢复后由下一次 verify 按到期时间重新裁决） |
| `revoke` / `unrevoke` | `{code}` | `{code, status}` |
| `unbind` | `{code}` | `{code, prevFp}`（解绑后该码可再次 `activate`；**原设备同时被置为 expired**，否则「解绑→换台激活」等于两台都能用） |
| `blacklist` / `unblacklist` | `{fp}` | `{fp, blacklisted}` |
| `note` | `{fp, notes}` | — |
| `emg.record` | `{emgId, hash, kind, fp?, exp?}` | `{emgId}` |
| `emg.revoke` | `{emgId}` | `{emgId}` |
| `export` | — | 全量 CSV 文本（`tools/export.py` 落盘进私有 git 仓当审计备份） |

## 6. D1 schema（`license/schema.sql`）

`devices`（主表，按 `fp`）· `codes` · `events`（每次公共调用一条）· `emg` · `admin_fails` · `rl` · `config`。
字段见 `license/schema.sql` 注释，那边是唯一真相。

**为什么是 D1 不是 KV**：管理端要"谁离线了 / 试用还剩几天 / 按状态筛选 / 搜索"，KV 没有条件查询、
且最终一致（最长 60s），管理界面会读到脏状态；D1 是强一致的 SQL，查询随便写，
这个量级（几百到几千台）根本碰不到免费额度。

## 7. 离线应急码格式

```
payload = "SEAGULL-EMG.v1|<emgId>|<kind>|<fp 或 ->|<expEpoch 或 0>"   # UTF-8
sig     = ECDSA-P256-SHA256(payload) 的 DER，base32（无填充，大写）
emg     = "EMG1." + base32(payload UTF-8) + "." + sig
```

`kind ∈ {unbound72, boundTemp, boundPerm}`。端侧解析顺序：
拆两段 → base32 解 payload → 校验字段头 → 用**内嵌公钥**验签 → 检查 `fp` → 检查 `exp` → 记账落盘。
验签失败 = 直接拒绝，不做任何"格式对就先放行"的妥协。

## 8. 仓库与密钥边界

```
seagull-desktop        （转私密）APK 源码 —— 内含：License.java、内嵌应急码**公钥**
seagull-releases       （公开）只放 APK 产物与 Release 链接，保证现有下载页不失效
seagull-licenses       （私有）tools/*.py、schema.sql、ledger/*.csv（export 快照）、docs
  └ keys/  ← .gitignore，永不提交
       emg.pem          应急码私钥：**只在用户本机生成和保存**
       emg-spki.b64     公钥（base64 SPKI），这一份才进 APK
       admin.token      Worker 管理令牌，永不进 APK / 仓库
```

规则（写死，不接受"就这一次"）：

1. **私钥不在沙箱生成、不落沙箱磁盘、不进任何仓库。** 由用户本机 `tools/gen-keys.sh` 生成，
   只把公钥那一行给我。
2. Cloudflare 令牌只用于部署（wrangler 建 D1 / 上传 Worker / 绑域名），用完即在控制台删除；
   绝不写进 APK、绝不写进 Worker 代码或 `wrangler.toml`（走 `wrangler secret put`）。
3. 管理 APK 只持有管理员密码（用户输入、本地存哈希），**不含任何 Cloudflare 凭据**。
4. 公开仓不放"未发放的激活码清单"；`ledger/` 只存已发放与已撤销记录，且它在私有仓。

## 8.5 启用开关（批次 E4 已翻转）

端侧 `LicenseState.ENFORCED = true`（2026-10-27，批次 E4）。

翻转前逐条验过：Worker 上线、`/health` 有响应、trial/activate/verify 全部实测、
管理端能发码撤码、激活语义（首次绑定不吞额度 / 自助换绑 2 次 / 同码重贴不续期）
按契约走完并且服务端自检 78 条断言全绿。

**降级是本地立即生效的，服务端救不了已经降级的机器** —— 所以回滚只有一条路：
把常量改回 `false` 重新出包。这条写在这里，是为了下次动它之前先想清楚。

非 active 的机器：画中画不建屏（占位文案直接写「授权未激活 · 设置 → 授权」，
不挂黑面）、右上卡片区（含导航卡）收起、OBD 停止刷新。
桌面、时钟、壁纸、应用列表、音乐、设置**永远可用**。

已知取舍：`lastOkAt = 0`（从没联上过服务器）的机器没有宽限期，装完即降级。
联通一次之后才进入「试用 3 天 → 宽限 48h」的正轨。离线救援通道是应急码（§7）。

## 9. 批次拆分

| 批次 | 内容 | 交付 |
|---|---|---|
| E1 | Worker + D1 schema + `tools/`（gen-keys / mint / emg / export / verify） | 可部署的服务端，含本仓 `license/` 目录 |
| E2 | 端侧 `License.java` + `LicenseCheck` 自检 + 设置页激活 UI + 软降级接线 | APK |
| E3 | 管理 APK：本仓 `admin/`（包名 `com.seagull.licadmin`，纯命令行构建，CI 同 job 出包） | 单独 APK，见 `admin/README.md` |
| E4 | 仓库转私密 + 建 `seagull-releases` 公开产物仓 + CI 改指向 | 流程切换 |

E1/E2 可以并行（契约已锁死）；E4 必须最后做，且先把公开产物仓建好再转私密，
否则用户手上的更新链接会断。

## 10. 已部署实例（E2 上线，2026-10-27）

| 项 | 值 |
|---|---|
| 账户 | `e87e05e947af4da22176a33bcc75c55a` |
| 区域 | `caogenfunan.me` / `85de74148b8953c73ea80784e6891638`（Free） |
| D1 | `seagull-license` / `4d33771e-f6b5-49ac-bb4e-1c72f08aed7b`（APAC，17 条 schema 全部执行） |
| Worker | `seagull-license`，绑定 `SEAGULL_LIC` + `LICENSE_VERSION=E2-2026-10-27b`，secret `ADMIN_TOKEN` 已写 |
| 域名 | `lic.caogenfunan.me`（Worker custom domain，证书已签）+ `seagull-license.caogenfunan.workers.dev` |
| 管理密码 | 已通过 `setpw` 设定，`config.admin_pw_sha256` 有值；改密只走 `setpw` |
| 线上版本 | `LICENSE_VERSION=E7-2026-10-27`（E6：week/month、grant、pause/resume；E7：请求体严格化 `BAD_JSON`。均用 API 直传部署并实测） |

**已知坑：主域被 Cloudflare 托管质询挡着。** `curl https://lic.caogenfunan.me/health`
返回 403 + `cf-mitigated: challenge`（HTML），换 UA / HTTP1.1 / `Accept: application/json`
都一样；workers.dev 直连同路径返回正常 JSON。已加的 `http_request_firewall_custom`
skip 规则（`products=[bic,securityLevel,uaBlock,hot,rateLimit]`，`http.host eq lic...`）
**不生效** —— 免费版的 Bot Fight Mode 不吃 WAF skip。
所以端侧实现主域失败即退备用（见 `License.post`），并且两个都失败时算「本次离线」，
绝不因为网络问题锁桌面。要彻底消掉质询，只能在控制台关掉 Bot Fight Mode，
或把该 zone 的 Security Level 调到 Essentially Off（影响整个域名，需谨慎）。

### 8.6 生产应急公钥（已落地，2026-10-27）

| 项 | 值 |
|---|---|
| 位置 | `app/src/com/seagull/carlauncher/Emg.java` 的 `PUBLIC_KEY_SPKI`（`License.EMG_PUBLIC_KEY` 直接引用它，只此一份） |
| 算法 | ECDSA P-256 / SHA-256，X.509 SPKI DER 的 base64（91 字节 DER） |
| 指纹 | `SHA-256(DER) = 16d6474ae6ddce6fe06b374d8662ceb7810f7120da7ca94ccb74c4c1e221ebf8` |
| 私钥 | `license/keys/emg.pem`，只存在于作者本机（`keys/` 在 .gitignore 里） |
| 生成 | `bash license/tools/gen-keys.sh`（拒绝覆盖已存在的私钥） |

自检（`LicenseCheck.productionKey`，11 项）钉住：能解析、长度 91、SPKI 头部与两条 OID 正确、
指纹与登记值一致、`keyOf("")` 为 null，以及**临时密钥签的码用生产公钥必须验不过**。
换钥匙 = 改这一行 + 重新出包，旧应急码全部作废（服务端 `emg` 表里的历史记录不受影响）。
