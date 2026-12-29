---
name: market-quote
display: 行情查询
description: 股票基金汇率行情只读查询
level: scenario
area: info
tier: quick
terms: ["股票", "股价", "基金", "汇率", "行情", "涨了吗"]
uses: ["read-details"]
done_criteria: ["写明代码、价格、涨跌和时间"]
---
## 步骤
1. 只读;行情有延迟时注明。不做买卖建议。

## 完成标准(停下前逐条核对)
- 写明代码、价格、涨跌和时间

## 用到的通用能力
read-details(已随本技能加载)。
