#!/usr/bin/env python3
"""思源黑体 Noto Sans SC 四个字重的子集,给 RN 业务页里设计库 2.0(`@xianhuang/design-rn/v2`)的文字用(见 docs/dev/rn.md#字体)。

设计库 2.0 不打包字体,要宿主放 Noto Sans SC 400 / 500 / 700 / 900(设计库交付说明 §6)。
原字体是 Google Fonts `ofl/notosanssc` 的可变字体 NotoSansSC[wght].ttf,脚本核对 SHA-256,
用 fontTools 的 instancer 切出四个静态字重,再按字符集取子集。

字符集 = ASCII 可见字符 + GB2312 全部汉字(一、二级共 6763 个)+ 常用中文标点和符号。
用户写的内容里子集没有的字,安卓按系统字体逐字回退。

RN 安卓按「家族名 + _bold」在 assets/fonts/ 里找文件,而且只分常规 / 粗体两档,所以每个字重是一个家族:
  NotoSansSC.ttf(400)、NotoSansSCMedium.ttf(500)、NotoSansSCBold_bold.ttf(700)、NotoSansSCBlack_bold.ttf(900)。
家族名在 rn/src/fonts.ts 里登记给 configureV2Fonts。

用法(需要 fonttools:python3 -m pip install fonttools):
    python3 tools/fonts/subset-noto.py <NotoSansSC[wght].ttf> [输出目录]
"""
import hashlib
import io
import sys
from pathlib import Path

from fontTools import subset
from fontTools.ttLib import TTFont
from fontTools.varLib import instancer

SOURCE_SHA256 = "a3041811a78c361b1de50f953c805e0244951c21c5bd412f7232ef0d899af0da"
DEFAULT_OUT = Path(__file__).resolve().parents[2] / "app/src/main/assets/fonts"
PUNCT = "，。、；：？！“”‘’（）《》〈〉【】「」『』—…·～￥　％＋－×÷＝＜＞／→←↑↓°℃№"
# 字重 → 文件名(见模块说明)
WEIGHTS = {
    400: "NotoSansSC.ttf",
    500: "NotoSansSCMedium.ttf",
    700: "NotoSansSCBold_bold.ttf",
    900: "NotoSansSCBlack_bold.ttf",
}


def charset() -> str:
    chars = {chr(c) for c in range(0x20, 0x7F)}
    for hi in range(0xB0, 0xF8):  # GB2312 汉字区 16-87(一级 16-55、二级 56-87)
        for lo in range(0xA1, 0xFF):
            try:
                chars.add(bytes([hi, lo]).decode("gb2312"))
            except UnicodeDecodeError:
                pass
    chars.update(PUNCT)
    return "".join(sorted(chars))


def main() -> None:
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    src = Path(sys.argv[1])
    out = Path(sys.argv[2]) if len(sys.argv) > 2 else DEFAULT_OUT
    digest = hashlib.sha256(src.read_bytes()).hexdigest()
    if digest != SOURCE_SHA256:
        sys.exit(f"原字体 SHA-256 不符:{digest}")
    chars = charset()
    out.mkdir(parents=True, exist_ok=True)
    for weight, name in WEIGHTS.items():
        font = instancer.instantiateVariableFont(TTFont(str(src)), {"wght": weight}, updateFontNames=True)
        opts = subset.Options()
        opts.layout_features = ["*"]
        opts.name_IDs = ["*"]  # 保留版权与 OFL 声明
        opts.name_languages = ["*"]
        opts.notdef_outline = True
        opts.hinting = False
        sub = subset.Subsetter(opts)
        sub.populate(unicodes=[ord(c) for c in chars])
        sub.subset(font)
        buf = io.BytesIO()
        font.save(buf)
        (out / name).write_bytes(buf.getvalue())
        print(f"{out / name}: {weight}, {len(chars)} 字, {len(buf.getvalue())} 字节")


if __name__ == "__main__":
    main()
