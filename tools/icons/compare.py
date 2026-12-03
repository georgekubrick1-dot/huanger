#!/usr/bin/env python3
"""
把设计稿 SVG 用 Chrome 无头渲染成 400×400 PNG,和真机/模拟器上 VectorDrawable 画出来的 vd-*.png 逐像素比,
再检查左右对称。输出每张的平均通道差、差 > 32 的像素占比、左右镜像差,以及并排对比图 compare-*.png。

用法:python3 tools/icons/compare.py <svg目录> <vd截图目录> <输出目录>
依赖:Google Chrome、Pillow
"""
import pathlib
import subprocess
import sys
import tempfile

from PIL import Image, ImageChops, ImageStat

CHROME = "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"
NAMES = ["tier1", "tier2", "tier3", "tier1-small", "tier2-small", "tier3-small"]


def render_svg(svg: pathlib.Path, out: pathlib.Path):
    html = pathlib.Path(tempfile.mkdtemp()) / "x.html"
    body = svg.read_text().replace('width="100" height="100"', 'width="400" height="400"', 1)
    html.write_text(f'<html><body style="margin:0;background:transparent">{body}</body></html>')
    subprocess.run([CHROME, "--headless=new", "--disable-gpu", "--hide-scrollbars", "--force-device-scale-factor=1",
                    "--default-background-color=00000000", f"--screenshot={out}", "--window-size=400,400", html.as_uri()],
                   check=True, capture_output=True)


def on_white(im):
    bg = Image.new("RGBA", im.size, (255, 255, 255, 255))
    return Image.alpha_composite(bg, im.convert("RGBA")).convert("RGB")


def main(svg_dir, vd_dir, out_dir):
    svg_dir, vd_dir, out_dir = map(pathlib.Path, (svg_dir, vd_dir, out_dir))
    out_dir.mkdir(parents=True, exist_ok=True)
    print(f"{'icon':14} {'meanDiff':>8} {'>32px%':>7} {'mirrorVD':>8} {'mirrorSVG':>9}")
    for n in NAMES:
        ref = out_dir / f"svg-{n}.png"
        render_svg(svg_dir / f"v2-{n}.svg", ref)
        a = on_white(Image.open(ref))
        b = on_white(Image.open(vd_dir / f"vd-{n}.png"))
        diff = ImageChops.difference(a, b)
        mean = sum(ImageStat.Stat(diff).mean) / 3
        gray = diff.convert("L")
        big = sum(1 for v in gray.getdata() if v > 32) / (400 * 400) * 100
        mir = lambda im: sum(ImageStat.Stat(ImageChops.difference(im, im.transpose(Image.FLIP_LEFT_RIGHT))).mean) / 3
        print(f"{n:14} {mean:8.2f} {big:7.2f} {mir(b):8.2f} {mir(a):9.2f}")
        sheet = Image.new("RGB", (1220, 400), "white")
        sheet.paste(a, (0, 0)); sheet.paste(b, (410, 0)); sheet.paste(ImageChops.invert(diff), (820, 0))
        sheet.save(out_dir / f"compare-{n}.png")


if __name__ == "__main__":
    main(*sys.argv[1:4])
