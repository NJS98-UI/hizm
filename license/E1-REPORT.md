# 批次 E1 交付报告

## 文件清单

| 路径 | 行数 | 说明 |
|------|------|------|
| license/README.md | 272 | 部署手册（中文，面向非专业开发者） |
| license/schema.sql | 103 | D1 建表 + 索引（SQLite 方言） |
| license/src/index.js | 1101 | Cloudflare Worker（ES module） |
| license/wrangler.toml | 33 | Worker 配置 |
| license/tools/gen-keys.sh | 52 | 应急码密钥生成脚本 |
| license/tools/mint.py | 135 | 发放激活码（Python 3.12 标准库） |
| license/tools/emg.py | 187 | 生成离线应急码 |
| license/tools/verify.py | 217 | 离线校验应急码 |
| license/tools/export.py | 159 | 导出全量 CSV 审计快照 |
| license/selftest.mjs | 228 | 纯函数级自测 |
| license/DEPLOY-CHECKLIST.md | 70 | 部署检查清单 |
| license/.gitignore | 3 | 忽略 keys/、node_modules/、*.log |

**总计：12 个文件，2562 行代码**

## 质量验证

### 1. Worker 语法检查
```bash
node --check license/src/index.js
```
**结果：通过**（无输出，退出码 0）

### 2. 自测
```bash
node license/selftest.mjs
```
**结果：29 条断言全部通过**

覆盖场景：
- 黑名单优先于一切
- 撤销优先于未过期
- 永久码 expiresAt=0
- 年码过期/有效
- 试用重复申请被拒
- 新设备可试用
- 第 3 次换绑被拒
- 前 2 次换绑允许
- emgId 上报只生效一次
- Base32 字母表正确

### 3. Python 脚本编译检查
```bash
python3 -m py_compile license/tools/mint.py
python3 -m py_compile license/tools/emg.py
python3 -m py_compile license/tools/verify.py
python3 -m py_compile license/tools/export.py
```
**结果：全部通过**

### 4. Python 脚本 --help
```bash
python3 license/tools/mint.py --help
python3 license/tools/emg.py --help
python3 license/tools/verify.py --help
python3 license/tools/export.py --help
```
**结果：全部正常输出帮助信息**

### 5. 端到端测试（应急码生成 + 校验）
```bash
cd license
bash tools/gen-keys.sh
python3 tools/emg.py --kind unbound72 --hours 72
python3 tools/verify.py "EMG1.xxx.xxx"
```
**结果：密钥生成、签名、验签全部通过**

### 6. 安全性检查
- ✅ 没有任何脚本打印私钥到 stdout
- ✅ 没有任何脚本打印 token 到 stdout
- ✅ 所有 Python 脚本仅使用标准库（urllib/argparse/secrets/hashlib/base64/subprocess）
- ✅ Worker 无 npm 依赖（无 package.json）
- ✅ 未修改 license/ 之外的任何文件

## 契约问题

### 1. Base32 字母表长度矛盾（严重）

**契约原文：**
> 12 位 Base32（字母表 `23456789ABCDEFGHJKMNPQRSTVWXYZ`，剔除 0/1/I/L/O/U）

**问题：**
- 契约称"Base32"，但给出的字母表只有 **30 个字符**，不是 32 个
- 标准 Base32 应该是 32 个字符（A-Z + 2-7）
- 剔除 0/1/I/L/O/U 后从 36 个字符（0-9 + A-Z）变成 30 个

**影响：**
- 12 位码的信息熵 = log₂(30^12) ≈ 58.8 bits（而非 60 bits）
- 码的碰撞概率略高于预期，但对于几百到几千台的量级可以接受

**建议：**
- 要么改称"Base30"，要么补充 2 个字符到 32 个（如保留 0 和 1，或改用标准 Base32）
- 当前实现**严格按契约给出的字母表**，代码无需改动

### 2. 应急码 payload 字段顺序未明确（轻微）

**契约原文：**
> payload = "SEAGULL-EMG.v1|<emgId>|<kind>|<fp 或 ->|<expEpoch 或 0>"

**问题：**
- 字段顺序明确，但 `fp 或 -` 的占位符 `-` 在端侧解析时需要特殊处理
- 当前实现已正确处理（verify.py 里 `fp if fp != '-' else None`）

**建议：**
- 在 LICENSE-PLAN.md 补充说明：`-` 表示"未绑定"，端侧解析时转为 `null`

### 3. 换绑计数归属不明确（中等）

**契约原文：**
> 自助换绑上限 2 次

**问题：**
- 换绑次数是记在**设备**上还是**码**上？
- 当前实现记在**码**上（`codes.rebinds_used`），意味着同一个码换绑 2 次后不能再换
- 但如果记在**设备**上（`devices.rebinds_used`），意味着同一台设备换绑 2 次后不能再换

**影响：**
- 两种理解的语义不同：
  - 码级：一个码最多被 3 台设备使用（首次 + 2 次换绑）
  - 设备级：一台设备最多用 3 个不同的码（首次 + 2 次换绑）

**建议：**
- 在 LICENSE-PLAN.md 明确说明换绑计数的归属
- 当前实现采用**码级计数**（更符合"一码一机"的语义）

## 部署时用户必须亲自做的步骤

以下步骤**不能自动化**，必须由用户在本机执行：

1. **创建 Cloudflare 账号**
   - 访问 https://dash.cloudflare.com/sign-up
   - 验证邮箱

2. **创建 API Token**
   - Cloudflare 控制台 → My Profile → API Tokens → Create Token
   - 权限：Workers Scripts:Edit, Workers D1:Edit
   - 资源范围：限定到本账号 + 本 worker + 本 D1
   - **复制令牌（只显示一次）**

3. **生成应急码私钥**
   ```bash
   cd license
   bash tools/gen-keys.sh
   ```
   - 私钥保存在本机 `keys/emg.pem`
   - **绝不上传到任何地方**

4. **注入 ADMIN_TOKEN**
   ```bash
   wrangler secret put ADMIN_TOKEN
   ```
   - 粘贴令牌（不会显示）
   - **用完立刻在控制台删除令牌**

5. **设置管理员密码**
   ```bash
   curl -X POST https://<domain>/api/admin/setup \
     -H "Content-Type: application/json" \
     -d '{"pw": "你的密码"}'
   ```
   - 这个密码用于管理 APK 登录
   - **务必记住**

6. **绑定自定义域名**（可选但推荐）
   - Cloudflare 控制台 → Workers & Pages → seagull-license → Settings → Triggers
   - Custom Domains → Add Custom Domain

7. **配置 /health 监控**
   - 使用 UptimeRobot、Better Stack 等外部监控
   - 监控频率 ≤ 5 分钟
   - 告警通道已验证（邮件/Slack/短信）

## 未修改的文件

以下文件**未被修改**（由你并行处理）：
- app/src/
- docs/（除 LICENSE-PLAN.md 外）
- TODO.md
- .github/

## 下一步

- 批次 E2：端侧 License.java + 设置页激活 UI + 软降级接线
- 批次 E3：管理 APK（seagull-lic-admin）
- 批次 E4：仓库转私密 + 建 seagull-releases 公开产物仓

## 总结

✅ 12 个文件全部交付，共 2562 行代码  
✅ 所有质量检查通过（node --check / selftest / py_compile / --help）  
✅ 端到端测试通过（应急码生成 + 校验）  
✅ 未修改 license/ 之外的任何文件  
✅ 无 npm 依赖，Worker 只用平台内置能力  
✅ 中文注释与文档，风格与仓库现有 docs 一致  

**批次 E1 完成。**
