---
name: invoice-request
display: 发票申请
description: 在订单里申请或下载电子发票
level: scenario
area: shopping
tier: quick
terms: ["发票", "开票", "报销凭证", "开发票", "要发票", "电子发票", "抬头", "税号"]
uses: ["form-fill", "verify-order"]
confirm_points: ["记忆里没有、用户也没给的抬头与税号"]
done_criteria: ["发票已申请或已下载,写明抬头与金额"]
---
## 步骤
1. 从订单详情找「发票」;抬头税号用记忆里的,没有时问用户;申请后读发票状态。

## 确认点(停下来问用户)
- 记忆里没有、用户也没给的抬头与税号

## 完成标准(停下前逐条核对)
- 发票已申请或已下载,写明抬头与金额

## 用到的通用能力
form-fill、verify-order(已随本技能加载)。
