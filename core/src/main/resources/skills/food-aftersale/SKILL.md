---
name: food-aftersale
display: 外卖催单退款
description: 催单、联系骑手或商家、申请退款投诉
level: scenario
area: food
tier: quick
terms: ["催单", "外卖退款", "送错", "漏送", "超时", "外卖还没到", "外卖洒了", "少送了", "催一下外卖"]
uses: ["read-details", "verify-order"]
confirm_points: ["用户没说的退款理由和金额(部分退还是全退)"]
done_criteria: ["已提交催单或退款申请,回答写明进度"]
---
## 步骤
1. 从订单详情进;超时先看预计时间和骑手位置。
2. 退款按问题选理由,上传照片由用户提供。

## 确认点(停下来问用户)
- 用户没说的退款理由和金额(部分退还是全退)

## 完成标准(停下前逐条核对)
- 已提交催单或退款申请,回答写明进度

## 用到的通用能力
read-details、verify-order(已随本技能加载)。
