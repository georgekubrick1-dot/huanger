---
name: transit-route
display: 公交地铁路线
description: 查公交地铁换乘方案、首末班车和步行距离
level: scenario
area: travel
tier: quick
terms: ["公交", "地铁", "怎么去", "路线", "末班车", "换乘"]
uses: ["read-details", "compare-table"]
confirm_points: ["用户没说的起点(手机定位不一定是用户位置)"]
done_criteria: ["给出 1–3 个方案,写明换乘次数、总时长、步行距离与末班车"]
---
## 步骤
1. 用地图的公交地铁路线;起点按用户说的,没说时问,不默认手机定位。
2. 列出最快和最少换乘两个方案;晚上注意末班车提示。

## 确认点(停下来问用户)
- 用户没说的起点(手机定位不一定是用户位置)

## 完成标准(停下前逐条核对)
- 给出 1–3 个方案,写明换乘次数、总时长、步行距离与末班车

## 用到的通用能力
read-details、compare-table(已随本技能加载)。
