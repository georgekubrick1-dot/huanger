# 登录页标题图 app/src/main/res/drawable-nodpi/onboard_login_title.webp 的生成脚本。
#
# 0.6.18 整张矢量重绘:撕纸奶油色条 + 「嗨，我是晃儿」同色同粗同字体 + 右上三道闪线。
# 0.7.0.1 文字按纸条斜度旋转贴合纸条:纸条左低右高,文字原先水平,看着没贴在纸条上。
#   倾角 = 纸条上沿、下沿各自线性拟合角度的平均(从画好的纸条蒙版量,与从成图量一致);
#   只旋转文字,以纸条中心(纸条蒙版质心)为轴;纸条形状颜色、闪线、字号字色都不变。
#
# 字体:Resource Han Rounded CN Heavy(思源黑体衍生圆体,SIL OFL 1.1,可商用),
#   体积大不进仓库,从 https://github.com/CyanoHao/Resource-Han-Rounded 的 release 下载。
#
# 用法(仓库根目录):
#   python3 tools/art/onboard_login_title.py --font <ResourceHanRoundedCN-Heavy.ttf> \
#       [--out app/src/main/res/drawable-nodpi/onboard_login_title.webp] [--png preview.png] [--no-tilt]
# 依赖 Pillow、numpy。纸条撕口用固定随机种子,重复运行逐像素一致。
import argparse
import math
import random

import numpy as np
from PIL import Image, ImageDraw, ImageFont

W, H = 781, 231
S = 4  # 超采样
CREAM = (253, 242, 228, 255)
INK = (35, 35, 33, 255)
FLASH = (250, 214, 188, 255)
TEXT = "嗨，我是晃儿"


def edge(y0, y1, x0, x1, jitter, step):
    pts = []
    x = x0
    while x <= x1:
        t = (x - x0) / (x1 - x0)
        y = y0 + (y1 - y0) * t + random.uniform(-jitter, jitter)
        pts.append((x, y))
        x += random.uniform(step * 0.5, step * 1.5)
    pts.append((x1, y1 + random.uniform(-jitter, jitter)))
    return pts


def strip_tilt(mask, x0=15, x1=665):
    """纸条上下沿线性拟合的倾角(度,左低右高为正)取平均,和纸条质心(1x 像素坐标)。"""
    a = np.asarray(mask) > 128
    xs, tops, bots = [], [], []
    for x in range(x0, x1):
        ys = np.nonzero(a[:, x])[0]
        if len(ys):
            xs.append(x)
            tops.append(ys[0])
            bots.append(ys[-1])
    kt = np.polyfit(xs, tops, 1)[0]
    kb = np.polyfit(xs, bots, 1)[0]
    top_deg = math.degrees(math.atan(-kt))
    bot_deg = math.degrees(math.atan(-kb))
    yy, xx = np.nonzero(a[:, :682])  # 只取纸条,不含右上闪线
    return top_deg, bot_deg, (top_deg + bot_deg) / 2, (xx.mean(), yy.mean())


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--font", required=True)
    ap.add_argument("--out", default="app/src/main/res/drawable-nodpi/onboard_login_title.webp")
    ap.add_argument("--png")
    ap.add_argument("--no-tilt", action="store_true", help="文字保持水平(0.6.18 原版)")
    args = ap.parse_args()

    random.seed(618)
    img = Image.new("RGBA", (W * S, H * S), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)

    # 纸条:左低右高的斜条(原图上沿 x40→97、x640→60;下沿 221→200),上下沿撕口抖动
    top = edge(96, 60, 4, 680, 4.5, 9)
    bot = edge(224, 198, 4, 680, 4.5, 9)
    right = [(680 + random.uniform(-4, 3), 60 + (198 - 60) * k / 8) for k in range(1, 8)]
    left = [(4 + random.uniform(-3, 4), 224 - (224 - 96) * k / 8) for k in range(1, 8)]
    poly = top + right + bot[::-1] + left
    d.polygon([(x * S, y * S) for x, y in poly], fill=CREAM)

    strip_mask = img.getchannel("A").resize((W, H), Image.LANCZOS)
    top_deg, bot_deg, tilt, (cx, cy) = strip_tilt(strip_mask)
    if args.no_tilt:
        tilt = 0.0

    # 文字:整句一次排版,同一字体、字号、颜色;先在单独图层水平排好,再绕纸条中心旋转贴上
    layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    ld = ImageDraw.Draw(layer)
    font = ImageFont.truetype(args.font, 118 * S)
    box = ld.textbbox((0, 0), TEXT, font=font)
    tw, th = box[2] - box[0], box[3] - box[1]
    tx0, ty0, tx1, ty1 = 36, 87, 670, 205  # 原图文字外框
    scale = min((tx1 - tx0) * S / tw, (ty1 - ty0) * S / th)
    font = ImageFont.truetype(args.font, int(118 * S * scale))
    box = ld.textbbox((0, 0), TEXT, font=font)
    tw, th = box[2] - box[0], box[3] - box[1]
    ox = (tx0 + tx1) / 2 * S - tw / 2 - box[0]
    oy = (ty0 + ty1) / 2 * S - th / 2 - box[1]
    ld.text((ox, oy), TEXT, font=font, fill=INK)
    if tilt:
        # PIL rotate 的正角度是逆时针,正好是左低右高
        layer = layer.rotate(tilt, resample=Image.BICUBIC, center=(cx * S, cy * S))
    img.alpha_composite(layer)

    # 右上闪线:三道圆头短线,从文字右上角向外放射(位置不随文字旋转)
    fx, fy = 668, 104
    for ang, r0, r1, w in ((-72, 62, 100, 8), (-45, 60, 92, 8), (-18, 66, 96, 7)):
        a = math.radians(ang)
        p0 = (fx + r0 * math.cos(a), fy + r0 * math.sin(a))
        p1 = (fx + r1 * math.cos(a), fy + r1 * math.sin(a))
        d.line([(p0[0] * S, p0[1] * S), (p1[0] * S, p1[1] * S)], fill=FLASH, width=w * S)
        for p in (p0, p1):
            d.ellipse([p[0] * S - w * S / 2, p[1] * S - w * S / 2, p[0] * S + w * S / 2, p[1] * S + w * S / 2], fill=FLASH)

    out = img.resize((W, H), Image.LANCZOS)
    if args.png:
        out.save(args.png)
    out.save(args.out, "WEBP", lossless=True, quality=100, method=6)

    ink = np.asarray(out)
    dark = (ink[:, :, 3] > 128) & (ink[:, :, 0] < 120)
    yy, xx = np.nonzero(dark)
    print(f"font size {int(118 * scale)}  strip top {top_deg:.3f}°  bottom {bot_deg:.3f}°  "
          f"tilt {tilt:.3f}°  pivot ({cx:.1f}, {cy:.1f})  "
          f"text bbox [{xx.min()}, {yy.min()}, {xx.max()}, {yy.max()}] in {W}x{H}")


if __name__ == "__main__":
    main()
