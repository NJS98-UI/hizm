#!/bin/bash
# 管理端自检：只编 Fmt（无 android 依赖）+ AdminCheck，纯 JVM 跑断言。
# 用法：bash admin/selfcheck/run.sh
set -e
P="$(cd "$(dirname "$0")/.." && pwd)"
OUT="${TMPDIR:-/tmp}/seagull-admin-check"
rm -rf "$OUT"; mkdir -p "$OUT"

javac -nowarn -encoding UTF-8 -d "$OUT" \
  "$P/src/com/seagull/licadmin/Fmt.java" \
  "$P/selfcheck/com/seagull/licadmin/AdminCheck.java"

java -ea -cp "$OUT" com.seagull.licadmin.AdminCheck
