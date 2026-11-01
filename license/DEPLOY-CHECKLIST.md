# 部署检查清单

上线前逐项确认，全部打勾后再开放给用户。

## 密钥与令牌

- [ ] 私钥（`keys/emg.pem`）从未进过沙箱/仓库/云端
- [ ] 私钥文件权限 600（`chmod 600 keys/emg.pem`）
- [ ] 公钥（`keys/emg-spki.b64`）已嵌入 APK
- [ ] ADMIN_TOKEN 已通过 `wrangler secret put` 注入
- [ ] ADMIN_TOKEN 从未写进任何文件（wrangler.toml / .env / git）
- [ ] 创建令牌时权限范围已限定到本 worker + D1
- [ ] 令牌已删除（用完即删）

## 数据库

- [ ] D1 数据库已创建
- [ ] schema.sql 已执行（`wrangler d1 execute --file=schema.sql`）
- [ ] `wrangler.toml` 里的 `database_id` 已替换成实际值

## Worker

- [ ] Worker 已部署（`wrangler deploy`）
- [ ] `/health` 返回正常（`curl https://<domain>/health`）
- [ ] `/api/admin/setup` 已调用，管理员密码已设置
- [ ] CORS 预检正常（OPTIONS 请求返回 204）

## 管理 APK

- [ ] 管理 APK 无 Cloudflare 凭据（无 ADMIN_TOKEN，无 API Token）
- [ ] 管理 APK 只持有管理员密码（用户输入，本地存哈希）
- [ ] 管理 APK 能成功调用 `/api/admin/stats`

## 功能验证

- [ ] 发放一个七天码/月码/年码各一个并激活（`tools/mint.py week|month|year`）
- [ ] 发放一个永久码并激活（`tools/mint.py perm`）
- [ ] 管理端「直接授权」点一下，设备一个心跳周期（≤10 分钟）内变 active
- [ ] 管理端「停用」→ 设备 ≤10 分钟降级；「恢复」→ 自动恢复
- [ ] 撤销一条码并确认端侧降级（`/api/admin/revoke`）
- [ ] 试用设备重装后不给第二次试用
- [ ] 换绑第 3 次被拒
- [ ] 黑名单设备 verify 返回 blacklisted
- [ ] 应急码生成并校验通过（`tools/emg.py` + `tools/verify.py`）

## 监控

- [ ] `/health` 已配外部监控（如 UptimeRobot、Better Stack）
- [ ] 监控频率 ≤ 5 分钟
- [ ] 告警通道已验证（邮件/Slack/短信）

## 审计

- [ ] `tools/export.py` 能成功导出 CSV
- [ ] ledger/ 目录已加入 .gitignore（如果是私有仓则不忽略）
- [ ] 建议配 cron 每天自动导出（见 `tools/export.py` 文件头）

## 文档

- [ ] README.md 已通读，所有命令可复制执行
- [ ] LICENSE-PLAN.md 契约无改动（或已同步更新）
- [ ] DEPLOY-CHECKLIST.md 本清单全部打勾

---

**确认全部完成后，可以开放给用户。**

如有问题，回滚步骤：

1. 删除 Worker：`wrangler delete`
2. 删除 D1：`wrangler d1 delete seagull-license`
3. 删除 API Token：Cloudflare 控制台 → My Profile → API Tokens → Revoke
