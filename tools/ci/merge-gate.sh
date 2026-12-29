#!/usr/bin/env bash
# 合版门禁:推 main 之前必须本机跑通,和 .github/workflows/ci.yml 的检查一致。任何一步失败都不许合版。
#   tools/ci/merge-gate.sh            # 全量
#   tools/ci/merge-gate.sh --release  # 跑完第 1–5 步(到 core 单测为止),发版脚本用
# 需要 Node 22.11+ 与 pnpm(RN 子工程 rn/,见 docs/dev/rn.md)。
set -euo pipefail
cd "$(dirname "$0")/../.."
if [ -z "${JAVA_HOME:-}" ] && [ -d /opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home ]; then
  export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
fi

step() { printf '\n== %s\n' "$1"; }





step "1/4 RN 业务页(rn/):依赖按锁文件装、tsc、lint(eslint + prettier)、jest"
(cd rn && pnpm install --frozen-lockfile && pnpm typecheck && pnpm lint && pnpm test)

step "2/4 core 单测(先快速失败:提示词指令检查与分层)"
./gradlew -q :core:test --tests '*PromptDirectiveLintTest*' --tests '*PromptLayoutTest*'
./gradlew -q :core:test

if [ "${1:-}" = "--release" ]; then
  echo; echo "合版门禁(1–5 步,发版用)通过"; exit 0
fi

step "3/4 App 单测 + debug 打包"
./gradlew -q :app:testDebugUnitTest :app:assembleDebug

step "4/4 debug 包里有 Hermes 字节码的 RN bundle 和各架构的 RN 原生库"
python3 tools/ci/check-rn-bundle.py --selftest
python3 tools/ci/check-rn-bundle.py app/build/outputs/apk/debug/app-debug.apk

echo; echo "合版门禁通过"
