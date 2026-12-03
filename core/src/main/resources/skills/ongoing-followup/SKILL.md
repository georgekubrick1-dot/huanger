---
name: ongoing-followup
display: 持续跟进
description: 定期查退款物流售后进度,有变化通知
level: scenario
area: longrun
tier: ultra
terms: ["跟进", "盯着", "退款进度", "有消息告诉我", "持续关注", "帮我盯着", "有进展告诉我", "跟进一下"]
uses: ["watch-later", "verify-order"]
confirm_points: ["用户没说的查询频率与截止时间"]
done_criteria: ["已设好定时检查(写明频率、截止和通知条件)"]
---
## 步骤
1. 写清查什么、多久查一次、什么变化通知、何时停;用 schedule_task。

## 确认点(停下来问用户)
- 用户没说的查询频率与截止时间

## 完成标准(停下前逐条核对)
- 已设好定时检查(写明频率、截止和通知条件)

## 用到的通用能力
watch-later、verify-order(已随本技能加载)。
