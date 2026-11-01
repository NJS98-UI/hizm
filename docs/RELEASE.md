# 发版流程（v1.0.545c0e8 起）

架构：**源码私有仓 `seagull-desktop`** + **公开发布仓 `seagull-apks`** + **官网 `canfunan.github.io`**。
源码永不出私有仓；外人只能从发布仓拿 APK。

## 仓库分工

| 仓库 | 可见性 | 内容 |
|---|---|---|
| `canfunan/seagull-desktop` | 私有 | 全部源码、构建脚本、内部文档 |
| `canfunan/seagull-apks` | 公开 | 仅 APK（main 分支）+ Release（下载入口） |
| `canfunan/canfunan.github.io` | 公开 | 官网（GitHub Pages） |

## 固定下载直链（永远指向最新 Release，页面上写死不用改）

- 桌面端：`https://github.com/canfunan/seagull-apks/releases/latest/download/SeagullLauncher.apk`
- 管理端：`https://github.com/canfunan/seagull-apks/releases/latest/download/SeagullLicAdmin.apk`

## 标准发版步骤

```bash
# 0. 一次性环境变量（PAT 需要 repo + workflow 权限；不要写进任何文件）
export GH_TOKEN=github_pat_xxx

# 1. 本地构建（versionName=1.0.<git短哈希>，versionCode=unix秒，见 BUILD-LOCAL.md）
bash tools/build-all.sh          # 或按 BUILD-LOCAL.md 手动两连
#    产物：app/out/SeagullLauncher.apk  admin/out/SeagullLicAdmin.apk

# 2. 打 tag（版本号规则：v1.0.<短哈希>）
git tag v1.0.$(git rev-parse --short HEAD)
git push origin v1.0.$(git rev-parse --short HEAD)

# 3. 一键发布：Release + APK 双资产 + 仓库内 APK 快照提交 + 官网版本号/日期同步
python3 scripts/publish-apks.py --tag v1.0.545c0e8 --site
```

`publish-apks.py` 幂等：同 tag 重复跑 = 替换资产重发；不加 `--tag` 自动用
`v1.0.$(git rev-parse --short HEAD)`；加 `--site` 会把官网 `download/index.html`
里第一处 `v1.0.*` 和第一处日期改成本次版本/当天（网站其余内容不动）。

## 官网自动链路

- 官网仓挂了 **link-guard** workflow（`.github/workflows/link-guard.yml`）：
  每次 push 自动把 `seagull-desktop/releases`、`caogenfunan123/seagull-desktop`
  开头的 APK 直链改写到 `seagull-apks/releases`，谁写错都会被自动纠正。
- 官网模板（hexo 源码在你本地）确保下载链接写的是：
  `https://github.com/canfunan/seagull-apks/releases/latest/download/<文件名>`，
  版本号写 `latest_version`，发版后由 `--site` 步骤或手动同步。

## 应用内更新检查

`SettingsSectionActivity.checkUpdate()` 打的是
`https://api.github.com/repos/canfunan/seagull-apks/releases/latest`（匿名可读），
取第一个 `.apk` 资产直下安装。改这个 URL 必须随包发版才生效。

## 红线

- 私有仓名/账号别写进公开仓任何文件；发布只走 `seagull-apks`。
- PAT 不入库、不进截图；泄露立即 revoke。
- Release 用 `releases/latest` 直链语义：**预发布（pre-release）不会成为 latest**，
  灰度包勾 pre-release 即可不影响官网下载。
