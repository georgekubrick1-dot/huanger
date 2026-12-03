---
name: after-sale
display: 退换货售后
description: 申请退货、换货、仅退款,选理由、寄回方式
level: scenario
area: shopping
tier: mid
terms: ["退货", "换货", "退款", "售后", "质量问题", "退了吧", "申请退款", "坏了", "不想要了", "换一个"]
uses: ["read-details", "form-fill", "confirm-before-pay", "verify-order"]
confirm_points: ["用户没说的售后类型和理由", "用户没提到的寄回运费", "上门取件的时间"]
done_criteria: ["售后申请已提交,写明售后单号状态和下一步"]
---
## 步骤
1. 从订单详情进「申请售后」,按用户说的选类型和理由;照片由用户提供。
2. 上门取件或自寄,写明地址与时限;提交后读售后单状态。

## 确认点(停下来问用户)
- 用户没说的售后类型和理由
- 用户没提到的寄回运费
- 上门取件的时间

## 完成标准(停下前逐条核对)
- 售后申请已提交,写明售后单号状态和下一步

## 用到的通用能力
read-details、form-fill、confirm-before-pay、verify-order(已随本技能加载)。
