#!/usr/bin/env python3
"""霞鹜文楷 LXGW WenKai TC Bold 子集,给 RN 业务页的 Tag 和等级徽章用(见 docs/dev/rn.md#字体)。

字符集 = ASCII 可见字符(含「L0-9」)+ GB2312 一级常用字(3755 个)+ 常用中文标点。
用户自己写的标签里不在子集里的字,安卓按系统字体逐字回退。

用法(需要 fonttools:python3 -m pip install fonttools):
    python3 tools/fonts/subset-lxgw.py <LXGWWenKaiTC-Bold.ttf> [输出路径]
原字体来自设计库 design-library-rn 的 assets/fonts/(provenance.json 记了 Google Fonts 的下载地址),
脚本核对 SHA-256,换了版本要同时改下面的 SOURCE_SHA256 和 docs。
"""
import hashlib
import io
import sys
from pathlib import Path

from fontTools import subset

SOURCE_SHA256 = "5c9feadfd928f3ae3860e7d001ad3d0d0c55b0157fff08cd4d51b51aca677f23"
DEFAULT_OUT = Path(__file__).resolve().parents[2] / "app/src/main/assets/fonts/LXGWWenKaiTC_bold.ttf"
PUNCT = "，。、；：？！“”‘’（）《》〈〉【】「」『』—…·～￥　"


def charset() -> str:
    chars = {chr(c) for c in range(0x20, 0x7F)}
    for hi in range(0xB0, 0xD8):  # GB2312 一级字区 16-55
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
    opts = subset.Options()
    opts.layout_features = ["*"]
    opts.name_IDs = ["*"]  # 保留版权与 OFL 声明
    opts.name_languages = ["*"]
    opts.notdef_outline = True
    font = subset.load_font(str(src), opts)
    sub = subset.Subsetter(opts)
    chars = charset()
    sub.populate(unicodes=[ord(c) for c in chars])
    sub.subset(font)
    buf = io.BytesIO()
    subset.save_font(font, buf, opts)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_bytes(buf.getvalue())
    print(f"{out}: {len(chars)} 字, {len(buf.getvalue())} 字节")


if __name__ == "__main__":
    main()
