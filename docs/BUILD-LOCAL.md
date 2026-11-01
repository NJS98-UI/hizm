# 本地构建手册（无 Gradle，无 CI）

> 2026-10-29 起：workflow 只保留手工触发（workflow_dispatch），推送不再自动构建。
> 原因：GitHub 私有仓 Actions 免费额度紧张，且 500MB artifact 存储配额被打满导致
> 「留档产物」步 422（APK 本身编译/签名全部成功）。日常构建一律本地跑。

## 一句话

```bash
cd app && bash build.sh    # 产物 app/out/SeagullLauncher.apk
cd admin && bash build.sh  # 产物 admin/out/SeagullLicAdmin.apk
```

## 依赖清单（Termux 宿主，aarch64 实测）

| 工具 | 来源 | 备注 |
|---|---|---|
| aapt2 | `pkg install aapt2` | 已装，`/usr/bin/aapt2` |
| apksigner | `pkg install apksigner` | 已装 |
| zip | `pkg install zip` | 组装 dex 进 apk 用 |
| JDK | `$PREFIX/lib/jvm/java-21-openjdk` | build.sh 默认路径 |
| **d8/dex** | `apt download d8` 解包，**`d8.jar` 拷到 `app/libs/r8.jar`** | build.sh 检测到 r8.jar 自动走 `java -cp r8.jar D8`，纯 Java 无需原生二进制 |
| zipalign | 不需要 | build.sh 缺失时自动跳过（apksigner 输出本身已对齐） |

r8.jar 的补法（Termux 的 d8 包 dpkg 装不上时的手工解包）：

```bash
cd /tmp && apt download d8 && dpkg-deb -x d8_*.deb d8pkg
cp d8pkg/data/data/com.termux/files/usr/share/java/d8.jar  <repo>/app/libs/r8.jar
```

## 签名（唯一钥匙）

- 位置：`app/keystore/seagull-release.keystore`（gitignore 内，不入库）
- 备份仓库：`canfunan/signing-key`（含「密钥信息.txt」核对指纹）
- 密码：`seagull-release`（build.sh 默认值，或 `keystore/seagull-release.properties`）
- 核对指纹（必须等于 CI 历史包，覆盖安装才不炸）：

```
SHA-256: 713305f02052602688a30d720d4e75166228c707f744edad2ee8834da8b89bf9
SHA-1:   dbecf8f983db816015e452ae0af84633b8aa9a5f
```

build.sh 找不到钥匙会现场生成临时钥匙（签名不一致，只能试装）——**见到这行警告就停下先补钥匙**。

## 版本号

- `versionName = 1.0.<git 短哈希>`（人眼核对当前提交）
- `versionCode = unix 秒`（单调递增）
- 本地不在 git 仓库时退回 1.0/1（别在仓库外构建）

## 发布（手工，等价于原 CI 步骤）

tag 取 apk 里的 versionName（`aapt2 dump badging` 可核对）：

```
tag: v1.0.<短哈希>
assets: app/out/SeagullLauncher.apk + admin/out/SeagullLicAdmin.apk（clobber 覆盖传）
```

固定下载地址永远指向 latest：

- 桌面端：`https://github.com/canfunan/seagull-apks/releases/latest/download/SeagullLauncher.apk`
- 管理端：`https://github.com/canfunan/seagull-apks/releases/latest/download/SeagullLicAdmin.apk`

## 类型检查（改完代码先跑这个再构建）

```bash
mkdir -p .tc/c1
aapt2 compile --dir app/res -o .tc/c1/res.zip
aapt2 link -o .tc/c1/out.apk -I app/libs/android.jar --manifest app/AndroidManifest.xml \
  --java .tc/c1/gen --auto-add-overlay .tc/c1/res.zip
find app/src -name '*.java' ! -path '*/reposrc/*' > .tc/c1/srcs.txt
$PREFIX/lib/jvm/java-21-openjdk/bin/javac --release 11 -nowarn -d .tc/c1/classes \
  -cp app/libs/android.jar:app/libs/xposed-api-82.jar:.tc/c1/gen @.tc/c1/srcs.txt
```

绿 = javac rc=0。注意：单文件复检必假炸（缺同包依赖），必须 @srcs.txt 全量。
