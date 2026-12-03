---
name: credit-card
display: 信用卡还款提醒
description: 读本期账单、最低还款和还款日,设提醒
level: scenario
area: finance
tier: quick
terms: ["信用卡", "还款", "账单日", "还款日", "信用卡账单", "还信用卡", "最低还款", "分期还款"]
uses: ["read-details", "watch-later"]
confirm_points: ["用户只让查账单时,是否还款"]
done_criteria: ["写明本期应还、最低还款与还款日"]
---
## 步骤
1. 读本期应还、最低还款和还款日;用户要还款时直接去还,只在支付验证这一步交给用户;要提醒就设日程或闹钟。

## 确认点(停下来问用户)
- 用户只让查账单时,是否还款

## 完成标准(停下前逐条核对)
- 写明本期应还、最低还款与还款日

## 用到的通用能力
read-details、watch-later(已随本技能加载)。
