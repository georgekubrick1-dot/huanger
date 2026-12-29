# tools/icons

会员图标(0.7.0.0 v2 勋章款)从设计稿 SVG 生成安卓矢量图,以及生成后的核对。

- `svg2vd.py`:SVG → VectorDrawable,渐变用 `aapt:attr` 内联,变换乘进坐标,虚线圆展开成弧段;
  同一形状既有渐变填充又有描边时拆成两条 path(否则描边在 API 36 上画不出)。
  依赖 `pip install svgelements`。
- `compare.py`:Chrome 无头渲染 SVG,与设备上画出的矢量图(`MemberTierIconShotTest.renderVectors` 存的 `vd-*.png`)
  逐像素比,并输出左右镜像差和并排对比图。依赖 Chrome、Pillow。

重新生成(设计稿目录在仓库外,按实际位置改):

```
D=/path/to/member-icons
for t in 1 2 3; do
  python3 tools/icons/svg2vd.py $D/v2-tier$t.svg app/src/main/res/drawable/ic_member_tier$t.xml 44
  python3 tools/icons/svg2vd.py $D/v2-tier$t-small.svg app/src/main/res/drawable/ic_member_tier${t}_small.xml 20
done
```

图标在界面上统一走 `MemberTierIcon`(`app/src/main/java/ai/xianhuang/agent/ui/components/MemberTierIcon.kt`)。
