---
name: bill-pay
display: 生活缴费
description: 查并缴纳话费、水电燃气
level: scenario
area: local
tier: quick
terms: ["缴费", "话费", "电费", "水费", "燃气费", "充值"]
uses: ["read-details", "confirm-before-pay", "verify-order"]
confirm_points: ["用户没说缴多少时的缴费金额", "用户只让查余额或账单时,是否缴费"]
done_criteria: ["写明账户、欠费或余额", "缴费后账单显示已缴"]
---
## 步骤
1. 先查余额或账单;用户没说缴多少时问一句。
2. 用户要缴费的直接缴,只在支付验证(密码、指纹、人脸、短信码)这一步交给用户。

## 确认点(停下来问用户)
- 用户没说缴多少时的缴费金额
- 用户只让查余额或账单时,是否缴费

## 完成标准(停下前逐条核对)
- 写明账户、欠费或余额
- 缴费后账单显示已缴

## 用到的通用能力
read-details、confirm-before-pay、verify-order(已随本技能加载)。
