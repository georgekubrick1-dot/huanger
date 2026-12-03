---
name: hotel-change
display: 酒店改期/取消
description: 从订单取消或改期,先读取消政策与罚金
level: scenario
area: lodging
tier: quick
terms: ["取消酒店", "改期", "退房费", "酒店退款", "退酒店", "改入住日期", "取消订单", "延住"]
uses: ["read-details", "confirm-before-pay", "verify-order"]
confirm_points: ["用户不知道的取消罚金或改期差价"]
done_criteria: ["订单页显示已取消或新日期,回答写明退款金额"]
---
## 步骤
1. 从原平台订单进;先读取消政策和截止时间。
2. 有用户不知道的罚金或差价先告诉用户;用户要取消或改期的,提交后看订单状态和退款。

## 确认点(停下来问用户)
- 用户不知道的取消罚金或改期差价

## 完成标准(停下前逐条核对)
- 订单页显示已取消或新日期,回答写明退款金额

## 用到的通用能力
read-details、confirm-before-pay、verify-order(已随本技能加载)。
