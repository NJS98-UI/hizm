#!/usr/bin/env bash
# gen-keys.sh —— 生成应急码 ECDSA P-256 密钥对
# 用户本机运行，私钥永不离开本机
#
# 用法：bash tools/gen-keys.sh
# 输出：keys/emg.pem（私钥）、keys/emg-spki.b64（公钥，嵌入 APK）

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
KEYS_DIR="$SCRIPT_DIR/../keys"

mkdir -p "$KEYS_DIR"

# 检查私钥是否已存在（拒绝覆盖）
if [ -f "$KEYS_DIR/emg.pem" ]; then
  echo "错误：keys/emg.pem 已存在，拒绝覆盖。"
  echo "如果确实需要重新生成，请先手动备份并删除旧文件。"
  exit 1
fi

echo "==> 生成 ECDSA P-256 私钥..."
openssl ecparam -name prime256v1 -genkey -noout -out "$KEYS_DIR/emg.pem"
chmod 600 "$KEYS_DIR/emg.pem"
echo "    私钥已写入 $KEYS_DIR/emg.pem（权限 600）"

echo "==> 导出 SPKI 公钥（base64 单行）..."
openssl ec -in "$KEYS_DIR/emg.pem" -pubout -outform DER 2>/dev/null \
  | base64 -w 0 \
  > "$KEYS_DIR/emg-spki.b64"
chmod 600 "$KEYS_DIR/emg-spki.b64"

echo ""
echo "公钥（base64 SPKI，嵌入 APK 用）："
cat "$KEYS_DIR/emg-spki.b64"
echo ""
echo ""

echo "==> 验证密钥对..."
echo "test" | openssl dgst -sha256 -sign "$KEYS_DIR/emg.pem" > /tmp/emg-test.sig
openssl ec -in "$KEYS_DIR/emg.pem" -pubout -out /tmp/emg-test-pub.pem 2>/dev/null
echo "test" | openssl dgst -sha256 -verify /tmp/emg-test-pub.pem -signature /tmp/emg-test.sig
rm -f /tmp/emg-test.sig /tmp/emg-test-pub.pem
echo "    密钥对验证通过"

echo ""
echo "=========================================="
echo "接下来做什么："
echo "  1. 把 emg-spki.b64 的内容嵌入 APK（License.java 里的 EMG_PUB_KEY_B64 常量）"
echo "  2. 私钥（emg.pem）只保存在本机，绝不上传到任何地方"
echo "  3. 用 tools/emg.py 生成应急码"
echo "=========================================="
