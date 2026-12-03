#!/usr/bin/env python3
"""
检查安装包里带着 React Native 业务页(docs/dev/rn.md):JS bundle 已编成 Hermes 字节码打进 APK,
RN 的原生库在包里每个架构目录下都齐。任一不对退出码 1。发版脚本、发版校验、合版门禁都调它。

  python3 tools/ci/check-rn-bundle.py <apk> [<apk> ...]
  python3 tools/ci/check-rn-bundle.py --selftest

检查:
  - assets/index.android.bundle 存在、不为空,开头是 Hermes 字节码的魔数(不是明文 JS:那说明没走 Hermes 编译,
    或者打进去的是要连 Metro 的开发包);
  - lib/ 下每个架构目录(只要那个目录里有任何 .so)都带着 libreactnative.so、libhermesvm.so、libappmodules.so:
    缺了的架构上一打开 RN 页就会崩。
"""
import sys
import zipfile

BUNDLE = "assets/index.android.bundle"
# Hermes 字节码文件头的魔数(小端 uint64 0x1F1903C103BC1FC6)
HERMES_MAGIC = bytes.fromhex("c61fbc03c103191f")
RN_LIBS = ("libreactnative.so", "libhermesvm.so", "libappmodules.so")


def check(names, read_head):
    """names: 包里的文件名;read_head(name, n) 取开头 n 字节。返回问题列表(空 = 通过)。"""
    bad = []
    if BUNDLE not in names:
        bad.append(f"缺 {BUNDLE}(JS bundle 没打进 APK)")
    else:
        head = read_head(BUNDLE, 8)
        if len(head) < 8:
            bad.append(f"{BUNDLE} 是空的")
        elif head != HERMES_MAGIC:
            bad.append(f"{BUNDLE} 不是 Hermes 字节码(开头 {head.hex()}),多半是明文 JS")
    abis = sorted({n.split("/")[1] for n in names if n.startswith("lib/") and n.endswith(".so") and n.count("/") == 2})
    if not abis:
        bad.append("lib/ 下没有任何原生库")
    for abi in abis:
        missing = [lib for lib in RN_LIBS if f"lib/{abi}/{lib}" not in names]
        if missing:
            bad.append(f"lib/{abi}/ 缺 {', '.join(missing)}")
    return bad, abis


def check_apk(path):
    with zipfile.ZipFile(path) as z:
        names = set(z.namelist())

        def head(name, n):
            with z.open(name) as f:
                return f.read(n)

        bad, abis = check(names, head)
        size = z.getinfo(BUNDLE).file_size if BUNDLE in names else 0
    return bad, abis, size


def selftest():
    good = {BUNDLE, "lib/arm64-v8a/libreactnative.so", "lib/arm64-v8a/libhermesvm.so", "lib/arm64-v8a/libappmodules.so"}
    heads = {BUNDLE: HERMES_MAGIC + b"rest"}
    rh = lambda n, k: heads[n][:k]
    assert check(good, rh)[0] == [], check(good, rh)
    assert "多半是明文 JS" in check(good, lambda n, k: b"var __BUNDLE"[:k])[0][0]
    assert "缺 assets" in check(good - {BUNDLE}, rh)[0][0]
    partial = good | {"lib/x86/libmlkit.so"}
    assert check(partial, rh)[0] == ["lib/x86/ 缺 libreactnative.so, libhermesvm.so, libappmodules.so"], check(partial, rh)
    print("check-rn-bundle selftest ok")
    return 0


def main(argv):
    if argv == ["--selftest"]:
        return selftest()
    if not argv:
        print(__doc__)
        return 2
    failed = False
    for apk in argv:
        try:
            bad, abis, size = check_apk(apk)
        except (OSError, zipfile.BadZipFile) as e:
            bad, abis, size = [f"读不了:{e}"], [], 0
        if bad:
            failed = True
            print(f"!! {apk}: RN bundle 检查不通过")
            for b in bad:
                print("   - " + b)
        else:
            print(f"{apk}: Hermes bundle {size} 字节,RN 原生库齐({', '.join(abis)})")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
