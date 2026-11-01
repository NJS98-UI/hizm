# Seagull 授权服务端部署手册

> 面向非专业开发者，从零部署一遍。
> 所有命令可直接复制粘贴。

## 前置条件

- 一台能上网的电脑（Windows/Mac/Linux 均可）
- Cloudflare 账号（没有就去 https://dash.cloudflare.com/sign-up 注册）
- Node.js 18+（用于运行 wrangler）
- Python 3.12+（用于运行 tools/*.py）
- openssl（用于生成应急码密钥）

## 第一步：安装 wrangler

```bash
npm install -g wrangler
```

验证安装：

```bash
wrangler --version
```

## 第二步：登录 Cloudflare

```bash
wrangler login
```

浏览器会弹出授权页面，点击"Allow"。

## 第三步：创建 D1 数据库

```bash
wrangler d1 create seagull-license
```

输出会显示 `database_id`，类似：

```
✅ Successfully created DB 'seagull-license'
database_id = "xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx"
```

**记下这个 database_id，下一步要用。**

## 第四步：灌 schema

编辑 `license/wrangler.toml`，把 `database_id` 替换成刚才的值：

```toml
[[d1_databases]]
binding = "SEAGULL_LIC"
database_name = "seagull-license"
database_id = "xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx"  # ← 改成你的
```

然后执行：

```bash
cd license
wrangler d1 execute seagull-license --file=schema.sql
```

确认提示时输入 `y`。

## 第五步：设置管理员令牌

**令牌权限范围（在 Cloudflare 控制台 → My Profile → API Tokens → Create Token）：**

- Workers Scripts: Edit（限定到本 worker）
- Workers D1: Edit（限定到本 D1 数据库）
- Account 级范围限定到本账号

**明确禁止：**

- 把令牌写进任何文件
- 把令牌 commit 到 git
- 把令牌发给任何人

创建令牌后，注入到 Worker：

```bash
wrangler secret put ADMIN_TOKEN
```

粘贴令牌（不会显示），回车确认。

**用完立刻在 Cloudflare 控制台删除令牌。**

## 第六步：部署 Worker

```bash
wrangler deploy
```

输出会显示 Worker URL，类似：

```
Published seagull-license
  https://seagull-license.your-subdomain.workers.dev
```

**记下这个 URL，下一步要用。**

## 第七步：绑自定义域名（可选但推荐）

在 Cloudflare 控制台：

1. Workers & Pages → seagull-license → Settings → Triggers
2. Custom Domains → Add Custom Domain
3. 输入你的域名，如 `license.example.com`
4. 按提示添加 DNS 记录

绑定后，Worker URL 变成 `https://license.example.com`。

## 第八步：首次设置管理员密码

```bash
curl -X POST https://license.example.com/api/admin/setup \
  -H "Content-Type: application/json" \
  -d '{"pw": "你的管理员密码"}'
```

成功返回：

```json
{"ok":true,"data":{}}
```

**这个密码用于管理 APK 登录，务必记住。**

## 第九步：发放第一个激活码

设置环境变量：

```bash
export SEAGULL_ADMIN_TOKEN="你的令牌"
export SEAGULL_LIC_URL="https://license.example.com"
```

发放七天码 / 月码 / 年码 / 永久码（天数写死在工具里，与 Worker `daysFor()` 一致）：

```bash
python3 tools/mint.py week  --note "张三"
python3 tools/mint.py month --note "张三"
python3 tools/mint.py year  --days 365 --note "张三"
```

发放永久码：

```bash
python3 tools/mint.py perm --note "李四"
```

输出会显示：

```
发放成功：XXXX-XXXX-XXXX（year，365天）
已记录到 ../ledger/codes.csv
```

**把码告诉用户，用户在 APK 设置页输入即可激活。**

## 第十步：撤销一个码

```bash
curl -X POST https://license.example.com/api/admin/revoke \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer $SEAGULL_ADMIN_TOKEN" \
  -d '{"code": "XXXX-XXXX-XXXX"}'
```

成功返回：

```json
{"ok":true,"data":{"code":"XXXX-XXXX-XXXX","status":"revoked"}}
```

**撤销后，绑定该码的设备会立即降级（下次 verify 时生效）。**

## 验证部署

```bash
curl https://license.example.com/health
```

应返回：

```json
{"ok":true,"data":{"ts":1234567890,"devices":0,"codes":1}}
```

## 常见问题

### Q: 忘记管理员密码怎么办？

A: 直接操作 D1 数据库：

```bash
wrangler d1 execute seagull-license --command="DELETE FROM config WHERE key='admin_pw_sha256'"
```

然后重新调用 `/api/admin/setup`。

### Q: 令牌泄露了怎么办？

A: 立即在 Cloudflare 控制台删除令牌，然后重新生成并 `wrangler secret put ADMIN_TOKEN`。

### Q: 怎么查看设备列表？

A:

```bash
curl -X POST https://license.example.com/api/admin/list.devices \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer $SEAGULL_ADMIN_TOKEN" \
  -d '{}'
```

### Q: 怎么导出审计快照？

A:

```bash
python3 tools/export.py
```

会在 `ledger/` 目录生成 `devices-YYYYMMDD.csv` 和 `codes-YYYYMMDD.csv`。

建议配 cron 每天自动导出（见 `tools/export.py` 文件头注释）。

## 令牌权限范围（重要）

创建 API Token 时：

- **Permissions**: Workers Scripts:Edit, Workers D1:Edit
- **Account Resources**: 限定到本账号
- **Worker Resources**: 限定到 seagull-license
- **D1 Resources**: 限定到 seagull-license

**用完立刻删除令牌。** 绝不要把令牌写进任何文件、commit 或 APK。

## 应急码密钥生成

```bash
cd license
bash tools/gen-keys.sh
```

输出：

- `keys/emg.pem` —— 私钥（**只保存在本机，绝不上传**）
- `keys/emg-spki.b64` —— 公钥（嵌入 APK）

生成应急码：

```bash
python3 tools/emg.py --kind unbound72 --hours 72
```

校验应急码：

```bash
python3 tools/verify.py "EMG1.xxx.xxx"
```

## 下一步

- 部署管理 APK（批次 E3）
- 集成端侧授权逻辑（批次 E2）
- 配置 /health 监控（如 UptimeRobot）
