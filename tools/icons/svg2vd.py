#!/usr/bin/env python3
"""
把会员图标设计稿 SVG转成安卓 VectorDrawable。

只认设计稿用到的子集:<linearGradient>/<radialGradient>(objectBoundingBox)、<g transform>、
<path>/<circle>/<ellipse>/<rect>,fill/stroke(纯色或渐变)、opacity/fill-opacity/stroke-opacity、
stroke-width/linecap/linejoin、stroke-dasharray(只用在圆上,展开成一段段弧)。
变换(translate/scale/rotate,都是相似变换)直接乘进路径坐标和渐变端点,不留 <group>;
objectBoundingBox 的线性渐变按包围盒换算成用户坐标(非正方形包围盒下等值线方向也一致)。

用法:python3 tools/icons/svg2vd.py <in.svg> <out.xml> <宽dp>
依赖:pip install svgelements
"""
import math
import re
import sys
import xml.etree.ElementTree as ET

from svgelements import Arc, Matrix, Move, Path, Point

NS = "{http://www.w3.org/2000/svg}"


def num(v, d=0.0):
    return float(v) if v not in (None, "") else d


def color(c, alpha=1.0):
    c = c.strip()
    if c.lower() in ("#fff", "white"):
        c = "#FFFFFF"
    if c.lower() in ("#000", "black"):
        c = "#000000"
    if len(c) == 4:
        c = "#" + "".join(ch * 2 for ch in c[1:])
    a = max(0, min(255, round(alpha * 255)))
    return ("#%02X" % a + c[1:].upper()) if a < 255 else c.upper()


def fmt(x):
    s = ("%.3f" % x).rstrip("0").rstrip(".")
    return "0" if s in ("-0", "") else s


def parse_transform(t):
    m = Matrix()
    if not t:
        return m
    ops = re.findall(r"(\w+)\(([^)]*)\)", t)
    # SVG:从左往右嵌套,点先经最右边的变换
    for name, args in ops:
        a = [float(x) for x in re.split(r"[ ,]+", args.strip()) if x]
        if name == "translate":
            step = Matrix.translate(a[0], a[1] if len(a) > 1 else 0)
        elif name == "scale":
            step = Matrix.scale(a[0], a[1] if len(a) > 1 else a[0])
        elif name == "rotate":
            ang = math.radians(a[0])
            if len(a) == 3:
                step = Matrix.translate(-a[1], -a[2]) * Matrix.rotate(ang) * Matrix.translate(a[1], a[2])
            else:
                step = Matrix.rotate(ang)
        else:
            raise ValueError("unsupported transform " + name)
        # svgelements:A * B 表示先 A 后 B;嵌套时内层先作用
        m = step * m
    return m


def shape_path(el):
    tag = el.tag.replace(NS, "")
    if tag == "path":
        return el.get("d")
    if tag == "circle":
        cx, cy, r = num(el.get("cx")), num(el.get("cy")), num(el.get("r"))
        return f"M{cx - r} {cy} A{r} {r} 0 1 0 {cx + r} {cy} A{r} {r} 0 1 0 {cx - r} {cy} Z"
    if tag == "ellipse":
        cx, cy, rx, ry = (num(el.get(k)) for k in ("cx", "cy", "rx", "ry"))
        return f"M{cx - rx} {cy} A{rx} {ry} 0 1 0 {cx + rx} {cy} A{rx} {ry} 0 1 0 {cx - rx} {cy} Z"
    if tag == "rect":
        x, y, w, h = (num(el.get(k)) for k in ("x", "y", "width", "height"))
        r = num(el.get("rx"), num(el.get("ry")))
        if r <= 0:
            return f"M{x} {y} H{x + w} V{y + h} H{x} Z"
        r = min(r, w / 2, h / 2)
        return (f"M{x + r} {y} H{x + w - r} A{r} {r} 0 0 1 {x + w} {y + r} V{y + h - r} "
                f"A{r} {r} 0 0 1 {x + w - r} {y + h} H{x + r} A{r} {r} 0 0 1 {x} {y + h - r} "
                f"V{y + r} A{r} {r} 0 0 1 {x + r} {y} Z")
    raise ValueError("unsupported element " + tag)


def dashed_circle(el, dash):
    cx, cy, r = num(el.get("cx")), num(el.get("cy")), num(el.get("r"))
    circ = 2 * math.pi * r
    on, off = dash
    parts, s = [], 0.0
    # 起点和 SVG 一致:圆从 (cx+r, cy) 开始顺时针
    while s < circ - 1e-6:
        e = min(s + on, circ)
        a0, a1 = s / r, e / r
        x0, y0 = cx + r * math.cos(a0), cy + r * math.sin(a0)
        x1, y1 = cx + r * math.cos(a1), cy + r * math.sin(a1)
        parts.append(f"M{x0:.4f} {y0:.4f} A{r} {r} 0 0 1 {x1:.4f} {y1:.4f}")
        s += on + off
    return " ".join(parts)


def gradient_xml(grad, bbox, m, attr, opacity):
    x0, y0, x1, y1 = bbox
    w, h = max(x1 - x0, 1e-6), max(y1 - y0, 1e-6)
    stops = []
    for st in grad.findall(NS + "stop"):
        off = num(st.get("offset"))
        a = num(st.get("stop-opacity"), 1.0) * opacity
        stops.append((off, color(st.get("stop-color"), a)))
    tag = grad.tag.replace(NS, "")
    if tag == "linearGradient":
        q1 = (num(grad.get("x1"), 0), num(grad.get("y1"), 0))
        q2 = (num(grad.get("x2"), 1), num(grad.get("y2"), 0))
        D = (q2[0] - q1[0], q2[1] - q1[1])
        dd = D[0] ** 2 + D[1] ** 2
        v = (D[0] / w / dd, D[1] / h / dd)
        vv = v[0] ** 2 + v[1] ** 2
        p1 = Point(x0 + w * q1[0], y0 + h * q1[1])
        p2 = Point(p1.x + v[0] / vv, p1.y + v[1] / vv)
        p1, p2 = m.point_in_matrix_space(p1), m.point_in_matrix_space(p2)
        head = (f'<gradient android:type="linear" android:startX="{fmt(p1.x)}" android:startY="{fmt(p1.y)}" '
                f'android:endX="{fmt(p2.x)}" android:endY="{fmt(p2.y)}">')
    else:
        if abs(w - h) > 1e-3:
            raise ValueError("radial gradient on non-square bbox")
        c = Point(x0 + w * num(grad.get("cx"), .5), y0 + h * num(grad.get("cy"), .5))
        r = w * num(grad.get("r"), .5)
        c = m.point_in_matrix_space(c)
        sc = math.sqrt(abs(m.a * m.d - m.b * m.c))
        head = (f'<gradient android:type="radial" android:centerX="{fmt(c.x)}" android:centerY="{fmt(c.y)}" '
                f'android:gradientRadius="{fmt(r * sc)}">')
    items = "".join(f'\n                <item android:offset="{fmt(o)}" android:color="{col}"/>' for o, col in stops)
    return (f'\n        <aapt:attr name="android:{attr}">\n            {head}{items}\n            </gradient>\n'
            f'        </aapt:attr>')


def convert(src, dst, size_dp):
    root = ET.parse(src).getroot()
    vb = [float(x) for x in root.get("viewBox").split()]
    grads = {g.get("id"): g for g in root.iter() if g.tag in (NS + "linearGradient", NS + "radialGradient")}
    out = []

    def walk(el, m):
        tag = el.tag.replace(NS, "")
        if tag == "defs":
            return
        mm = parse_transform(el.get("transform")) * m
        if tag in ("svg", "g"):
            if el.get("opacity"):
                raise ValueError("group opacity unsupported")
            for ch in el:
                walk(ch, mm)
            return
        dash = el.get("stroke-dasharray")
        if dash:
            if tag != "circle":
                raise ValueError("dash only on circle")
            d_local = dashed_circle(el, [float(x) for x in dash.split()])
        else:
            d_local = shape_path(el)
        local = Path(d_local)
        bbox = local.bbox()
        path = Path(d_local) * mm
        sc = math.sqrt(abs(mm.a * mm.d - mm.b * mm.c))
        op = num(el.get("opacity"), 1.0)
        fill = el.get("fill")
        stroke = el.get("stroke")
        # 没写 fill 的只有两点直线(SVG 默认黑填充,但面积为 0,画不出东西)
        if fill is None:
            if any(isinstance(s, Arc) for s in local) or len([s for s in local if not isinstance(s, Move)]) > 1:
                raise ValueError("implicit fill on non-trivial path")
            fill = "none"
        attrs, inner, fill_inner, stroke_inner = [f'android:pathData="{path.d()}"'], "", "", ""
        if fill != "none":
            fo = op * num(el.get("fill-opacity"), 1.0)
            if fill.startswith("url("):
                fill_inner = gradient_xml(grads[fill[5:-1]], bbox, mm, "fillColor", fo)
                inner += fill_inner
            else:
                attrs.append(f'android:fillColor="{color(fill, fo)}"')
        if stroke and stroke != "none":
            so = op * num(el.get("stroke-opacity"), 1.0)
            if stroke.startswith("url("):
                stroke_inner = gradient_xml(grads[stroke[5:-1]], bbox, mm, "strokeColor", so)
                inner += stroke_inner
            else:
                attrs.append(f'android:strokeColor="{color(stroke, so)}"')
            attrs.append(f'android:strokeWidth="{fmt(num(el.get("stroke-width"), 1.0) * sc)}"')
            if el.get("stroke-linecap"):
                attrs.append(f'android:strokeLineCap="{el.get("stroke-linecap")}"')
            if el.get("stroke-linejoin"):
                attrs.append(f'android:strokeLineJoin="{el.get("stroke-linejoin")}"')
        body = "\n        ".join(attrs)
        # 同一条 path 既有渐变填充又有描边时,API 36 模拟器上描边画不出来(畅享皇冠的 #7A5114 轮廓丢了):
        # 拆成「先填充、后描边」两条 path,画法与 SVG 相同
        if inner and fill != "none" and stroke and stroke != "none":
            fill_attrs = [a for a in attrs if not a.startswith("android:stroke")]
            stroke_attrs = [a for a in attrs if a.startswith("android:pathData") or a.startswith("android:stroke")]
            for at, inn in ((fill_attrs, fill_inner), (stroke_attrs, stroke_inner)):
                b = "\n        ".join(at)
                out.append(f"    <path\n        {b}>{inn}\n    </path>" if inn else f"    <path\n        {b}/>")
            return
        if inner:
            out.append(f"    <path\n        {body}>{inner}\n    </path>")
        else:
            out.append(f"    <path\n        {body}/>")

    walk(root, Matrix())
    name = src.rsplit("/", 1)[-1]
    xml = (f'<?xml version="1.0" encoding="utf-8"?>\n'
           f'<!-- 由 tools/icons/svg2vd.py 从设计稿 {name} 生成,不要手改;改稿后重新生成。 -->\n'
           f'<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
           f'    xmlns:aapt="http://schemas.android.com/aapt"\n'
           f'    android:width="{size_dp}dp"\n    android:height="{size_dp}dp"\n'
           f'    android:viewportWidth="{fmt(vb[2])}"\n    android:viewportHeight="{fmt(vb[3])}">\n'
           + "\n".join(out) + "\n</vector>\n")
    with open(dst, "w", newline="\n") as f:
        f.write(xml)


if __name__ == "__main__":
    convert(sys.argv[1], sys.argv[2], sys.argv[3])
