---
name: health-data
display: 运动健康数据
description: 读步数睡眠心率体重趋势
level: scenario
area: home
tier: quick
terms: ["步数", "睡眠", "心率", "体重", "运动记录", "走了多少步", "睡得怎么样", "运动数据", "健康 App"]
uses: ["read-details"]
done_criteria: ["写明所问时间段的数据与趋势"]
---
## 步骤
1. 只读,不做医疗判断。

## 完成标准(停下前逐条核对)
- 写明所问时间段的数据与趋势

## 用到的通用能力
read-details(已随本技能加载)。
