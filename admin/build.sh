#!/usr/bin/env bash
# 海鸥授权管理端 — 纯命令行 APK 构建（与桌面端同一套工具链，无 Gradle）
#   SEAGULL_SDK         SDK 根目录（需含 build-tools/<ver>/）
#   SEAGULL_ANDROID_JAR android.jar 路径
#   SEAGULL_JAVA_HOME   JDK 路径
set -e

P="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$P/.." && pwd)"
SDK="${SEAGULL_SDK:-$HOME/.dsh/ubuntu-rootfs/root/opt/android-sdk}"
BT="$SDK/build-tools/34.0.0"
[ -x "$BT/aapt2" ] || BT="$(ls -d "$SDK"/build-tools/*/ 2>/dev/null | tail -1)"
ANDROID_JAR="${SEAGULL_ANDROID_JAR:-$ROOT/app/libs/android.jar}"
JAVA_HOME="${SEAGULL_JAVA_HOME:-/data/data/com.dsharnessmobile.shell/files/usr/lib/jvm/java-21-openjdk}"
export PATH="$BT:$JAVA_HOME/bin:$PATH"

MIN_API=24
TARGET_API=33

# 版本号与桌面端同规则：versionName 带 git 短哈希，versionCode 用 unix 秒。
VERSION_NAME="1.0"
if git -C "$ROOT" rev-parse --short HEAD >/dev/null 2>&1; then
  VERSION_NAME="1.0.$(git -C "$ROOT" rev-parse --short HEAD)"
fi
VERSION_CODE="$(date +%s)"
echo "版本：$VERSION_NAME ($VERSION_CODE)"

# 与桌面端同一把签名密钥（覆盖安装不冲突）；管理端包名不同，与桌面共存。
KS_PASS="${SEAGULL_KS_PASS:-}"
for D in "$ROOT/keystore" "$ROOT/app/keystore"; do
  if [ -z "$KS_PASS" ] && [ -f "$D/seagull-release.properties" ]; then
    KS_PASS="$(grep '^ksPass=' "$D/seagull-release.properties" | head -1 | cut -d= -f2-)"
  fi
  if [ -z "$KS" ] && [ -f "$D/seagull-release.keystore" ]; then KS="$D/seagull-release.keystore"; fi
done
[ -n "$KS" ] || KS="$ROOT/keystore/seagull-release.keystore"
KS_ALIAS=seagull-release
[ -n "$KS_PASS" ] || KS_PASS=seagull-release

OUT="$P/out"
STAMP="$(date +%Y%m%d-%H%M%S)"
GEN="$OUT/gen-$STAMP"
CLASSES="$OUT/classes-$STAMP"
DEX="$OUT/dex-$STAMP"
mkdir -p "$GEN" "$CLASSES" "$DEX"

echo "== 1/6 链接 manifest（本工程无 res/） =="
aapt2 link -o "$OUT/base-$STAMP.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$P/AndroidManifest.xml" \
  --java "$GEN" \
  --min-sdk-version $MIN_API \
  --target-sdk-version $TARGET_API \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME"

echo "== 2/6 javac =="
find "$P/src" "$GEN" -name '*.java' > "$OUT/sources-$STAMP.txt"
"$JAVA_HOME/bin/javac" -encoding UTF-8 --release 11 -nowarn -Xlint:-options \
  -classpath "$ANDROID_JAR" \
  -d "$CLASSES" @"$OUT/sources-$STAMP.txt" 2>&1 | grep -v 'bootstrap class path\|deprecat\|obsolete' > "$OUT/javac-$STAMP.log" || true
if grep -q 'error:' "$OUT/javac-$STAMP.log"; then echo "javac 失败："; cat "$OUT/javac-$STAMP.log"; exit 1; fi

echo "== 3/6 d8 (dex) =="
if [ -f "$ROOT/app/libs/r8.jar" ]; then
  "$JAVA_HOME/bin/java" -cp "$ROOT/app/libs/r8.jar" com.android.tools.r8.D8 \
    --min-api $MIN_API --lib "$ANDROID_JAR" --output "$DEX" \
    $(find "$CLASSES" -name '*.class')
else
  d8 --min-api $MIN_API --lib "$ANDROID_JAR" --output "$DEX" \
    $(find "$CLASSES" -name '*.class')
fi

echo "== 4/6 组装 apk =="
cd "$DEX"
zip -q -X "$OUT/base-$STAMP.apk" classes*.dex
cd "$P"

echo "== 5/6 zipalign =="
if command -v zipalign >/dev/null 2>&1; then
  zipalign -f -p 4 "$OUT/base-$STAMP.apk" "$OUT/aligned-$STAMP.apk" && mv "$OUT/aligned-$STAMP.apk" "$OUT/base-$STAMP.apk"
fi

echo "== 6/6 签名 =="
if [ ! -f "$KS" ]; then
  echo "   未找到统一签名密钥，现场生成一把（仅本次有效）"
  mkdir -p "$(dirname "$KS")"
  "$JAVA_HOME/bin/keytool" -genkeypair -keystore "$KS" -alias "$KS_ALIAS" \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$KS_PASS" -keypass "$KS_PASS" \
    -dname "CN=SeagullLicAdmin, O=Local, C=CN"
fi
apksigner sign --ks "$KS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --ks-key-alias "$KS_ALIAS" --out "$OUT/SeagullLicAdmin.apk" "$OUT/base-$STAMP.apk"

apksigner verify --print-certs "$OUT/SeagullLicAdmin.apk" | head -3
ls -l "$OUT/SeagullLicAdmin.apk"
echo "BUILD OK -> $OUT/SeagullLicAdmin.apk"
