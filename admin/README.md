# 海鸥授权管理端（批次 E3）

作者自用的小后台。包名 `com.seagull.licadmin`，与桌面端**不同包、可共存**，
但签名同一把（`keystore/seagull-release.keystore`）。

**它里面没有任何 Cloudflare 凭据。** 只有两样东西存在手机上：
服务器地址 + 管理员密码（`SharedPreferences`，`MODE_PRIVATE`）。
Cloudflare API 令牌、D1、R2 一律不出现（见 `docs/LICENSE-PLAN.md` §8）。

## 构建

```bash
bash admin/build.sh          # 产物 admin/out/SeagullLicAdmin.apk
bash admin/selfcheck/run.sh  # 纯逻辑自检（Fmt，59 项）
```

CI（`.github/workflows/build-apk.yml`）在推 main 时和桌面端一起编，
两个 APK 挂在同一个 release：

- 桌面端 `releases/latest/download/SeagullLauncher.apk`
- 管理端 `releases/latest/download/SeagullLicAdmin.apk`

## 第一次用

1. 打开 App，看到登录页：**服务器地址**（默认 `https://lic.caogenfunan.me`，
   主域被拦时会自动退到 `seagull-license.caogenfunan.workers.dev`）+ **管理员密码**。
2. 输入密码点「登录」。密码错同一 IP 连错 5 次会锁 15 分钟。
3. 登录成功后密码存在本机，下次直接进工作台。

密码是服务端 `config.admin_pw_sha256` 里的那个；忘记只能在电脑上用
`ADMIN_TOKEN` 调 `/api/admin/setpw` 重建（`tools/*.py` 里没有现成脚本，
一条 curl 就够）：

```bash
curl -X POST https://seagull-license.caogenfunan.workers.dev/api/admin/setpw \
  -H "Authorization: Bearer $ADMIN_TOKEN" \
  -H 'Content-Type: application/json' -d '{"pw":"新密码至少8位"}'
```

## 工作台能做什么

- **统计条**：设备 / 活跃 / 试用 / 过期 / 撤销 总数。
- **设备页**：每台机器三行 —— 指纹、`类型 · 状态 · 剩余 · 最近在线`、`硬件 · 绑定码 · 备注`。
  点开可：复制指纹、撤销该设备的码、解绑、拉黑 / 解除、改备注、看最近 20 条事件。
- **激活码页**：码、类型、状态、绑了谁、换绑次数。点开可复制 / 撤销 / 恢复 / 解绑。
- **发码**：选年卡（默认 365 天，可改）或永久，填备注，生成后直接复制。
- **搜索**：指纹 / 激活码 / 备注模糊匹配；右上角 Spinner 按状态过滤。
- **⋯ 菜单**：导出 CSV（整份台账，写进应用外部目录并复制到剪贴板）、
  复制服务器地址、更换服务器 / 重新登录。

## 几条口径（和服务端一致）

- 试用 3 天，从**第一次** `/api/trial` 起算，重装不会再来一次（认指纹）。
- 一条码只绑一台机器；自助换绑 2 次，记在**码**上（`codes.rebinds_used`），不记在设备上。
- 撤销是**强否决**：被撤销的码，端侧下一次在线验证立刻降级，
  离线靠宽限期顶（试用 48h / 年卡 14d / 永久 60d），应急码也救不回来。
- 永久码 `expiresAt = 0`；管理端把它显示成「永久」而不是「剩 -1 天」。

## 验收清单（真机）

1. 登录 → 统计条有数字，设备页至少一条记录（装过桌面端的机器）。
2. 发一条年卡 → 弹窗显示 `XXXX-XXXX-XXXX` → 复制 → 桌面「设置 → 授权 → 输入激活码」→
   状态行变成「年卡 · 剩 365 天」。
3. 该设备点「撤销这个码」→ 桌面点「立即验证」→ 立刻显示已撤销并软降级。
4. 解绑 → 码回到「未使用」，可再激活到另一台机器（计 1 次换绑）。
5. 拉黑 / 解除、改备注、看事件都能回写成功。
6. 导出 CSV 有内容（表头 `fp,kind,code,status,...`）。
