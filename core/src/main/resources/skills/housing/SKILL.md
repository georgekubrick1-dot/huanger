---
name: housing
display: 找房租房
description: 按区域预算户型找房源,看小区均价成交
level: scenario
area: local
tier: long
terms: ["租房", "买房", "二手房", "房价", "小区", "找房子", "租个房", "贝壳", "房租"]
uses: ["search-and-filter", "list-complete", "compare-table", "read-details"]
confirm_points: ["用户只让找房时,是否联系经纪人或预约看房"]
done_criteria: ["列出符合条件的房源或小区均价,写明来源与读取时间"]
---
## 步骤
1. 按区域、价格、户型筛选;读房源详情和小区成交。
2. 用户要联系经纪人或约看房的直接联系;只让找房时先列房源,问要不要联系。

## 确认点(停下来问用户)
- 用户只让找房时,是否联系经纪人或预约看房

## 完成标准(停下前逐条核对)
- 列出符合条件的房源或小区均价,写明来源与读取时间

## 用到的通用能力
search-and-filter、list-complete、compare-table、read-details(已随本技能加载)。
