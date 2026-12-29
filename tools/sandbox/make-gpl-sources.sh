#!/usr/bin/env bash
# 生成 GPL 对应源码包 huanger-<版本>-gpl-sources.tar.gz（tools/sandbox/README.md「发布 APK 时一起发布源码包」）：
#   sources.lock 里的源码包（逐个核对 SHA-256）、patches/、编译脚本、许可证，以及运行环境里每个 GPL/LGPL/MPL 软件包的
#   Alpine 构建配方与上游源码（runtime-sources.py 逐个核对 SHA-512）。生成后核对内容齐全，再打包。
# 用法（在仓库根目录）：
#   tools/sandbox/make-gpl-sources.sh            # 版本取 app/build.gradle.kts 的 versionName
#   VERSION=0.7.3.7 tools/sandbox/make-gpl-sources.sh
# 产物：build/gpl-sources/huanger-<版本>-gpl-sources.tar.gz 和同名 .sha256；最后一行打印包的路径。
# 下载缓存在 ${GPL_SOURCES_CACHE:-$HOME/.cache/huanger-release/gpl-sources}，按校验值存，用前重新核对。
set -euo pipefail
cd "$(dirname "$0")/../.."
VERSION="${VERSION:-$(sed -n 's/^ *versionName = "\([^"]*\)".*/\1/p' app/build.gradle.kts | head -1)}"
[ -n "$VERSION" ] || { echo "读不到 versionName"; exit 1; }
CACHE="${GPL_SOURCES_CACHE:-$HOME/.cache/huanger-release/gpl-sources}"
NAME="huanger-$VERSION-gpl-sources"
ROOT=build/gpl-sources
OUT="$ROOT/$NAME"
rm -rf "$OUT" "$ROOT/$NAME.tar.gz" "$ROOT/$NAME.tar.gz.sha256"
mkdir -p "$OUT" "$CACHE/lock"

echo "== $NAME：sources.lock 里的源码包"
while read -r name version url sum; do
  case "$name" in ''|'#'*) continue ;; esac
  c="$CACHE/lock/$sum"
  if ! { [ -f "$c" ] && echo "$sum  $c" | shasum -a 256 -c - >/dev/null 2>&1; }; then
    curl -fsSL --retry 3 --connect-timeout 30 "$url" -o "$c.part"
    echo "$sum  $c.part" | shasum -a 256 -c - >/dev/null || { echo "$name $version 的 SHA-256 不对：$url"; rm -f "$c.part"; exit 1; }
    mv "$c.part" "$c"
  fi
  cp "$c" "$OUT/$name-$version.tar.gz"
  echo "$sum  $OUT/$name-$version.tar.gz" | shasum -a 256 -c -
done < tools/sandbox/sources.lock
cp -R tools/sandbox/patches tools/sandbox/sources.lock tools/sandbox/build-native.sh tools/sandbox/README.md "$OUT/"
cp LICENSE NOTICE licenses/GPL-2.0.txt licenses/GPL-3.0.txt licenses/LGPL-3.0.txt "$OUT/"

echo "== 运行环境里的 GPL/LGPL/MPL 软件包（Alpine 构建配方 + 上游源码，逐个核对 SHA-512）"
python3 tools/sandbox/runtime-sources.py "$OUT/runtime" --cache "$CACHE/runtime"
cp tools/sandbox/build-runtime.py tools/sandbox/runtime-sources.py app/src/main/assets/runtime/packages.json "$OUT/runtime/"
cp -R tools/sandbox/runtime "$OUT/runtime/lock"

echo "== 核对内容齐全"
python3 - "$OUT" <<'PY'
import json, os, re, sys
out = sys.argv[1]
bad = []
for line in open("tools/sandbox/sources.lock", encoding="utf-8"):
    p = line.split()
    if p and not p[0].startswith("#") and not os.path.isfile(f"{out}/{p[0]}-{p[1]}.tar.gz"):
        bad.append(f"缺源码包 {p[0]}-{p[1]}.tar.gz")
for f in sorted(os.listdir("tools/sandbox/patches")):
    if not os.path.isfile(f"{out}/patches/{f}"):
        bad.append(f"缺补丁 {f}")
for f in ("sources.lock", "build-native.sh", "README.md", "LICENSE", "NOTICE", "GPL-2.0.txt", "GPL-3.0.txt", "LGPL-3.0.txt",
          "runtime/SOURCES.txt", "runtime/packages.json", "runtime/build-runtime.py", "runtime/runtime-sources.py",
          "runtime/lock/sources.lock"):
    if not os.path.isfile(f"{out}/{f}"):
        bad.append(f"缺 {f}")
m = json.load(open("app/src/main/assets/runtime/packages.json", encoding="utf-8"))
want = {}
for p in m["packages"]:
    if re.search(r"\b(L?GPL|MPL)", p["license"]):
        want.setdefault((p["origin"], p["commit"]), p["version"])
listed = open(f"{out}/runtime/SOURCES.txt", encoding="utf-8").read() if os.path.isfile(f"{out}/runtime/SOURCES.txt") else ""
for (origin, _), version in sorted(want.items()):
    d = f"{out}/runtime/{origin}-{version}"
    if not os.path.isfile(f"{d}/APKBUILD"):
        bad.append(f"缺 {origin}-{version}/APKBUILD")
        continue
    files = [l.split()[0] for l in listed.splitlines() if l.startswith(f"{origin}-{version}/")]
    missing = [f for f in files if not os.path.isfile(f"{out}/runtime/{f}")]
    if missing:
        bad.append(f"{origin}-{version} 缺 {', '.join(missing)}")
if bad:
    sys.exit("源码包不全：\n  " + "\n  ".join(bad))
print(f"齐全：{len(want)} 个 GPL/LGPL/MPL 运行环境软件包、{sum(1 for l in listed.splitlines() if l and not l.startswith('#'))} 个文件已核对")
PY

COPYFILE_DISABLE=1 tar -czf "$ROOT/$NAME.tar.gz" -C "$ROOT" "$NAME"
(cd "$ROOT" && shasum -a 256 "$NAME.tar.gz" > "$NAME.tar.gz.sha256")
echo "== $(du -h "$ROOT/$NAME.tar.gz" | cut -f1)  $(cut -d' ' -f1 "$ROOT/$NAME.tar.gz.sha256")"
echo "$ROOT/$NAME.tar.gz"
