---
name: auto-reply
display: 代值守自动回复
description: 白名单范围内按口径代回消息
level: scenario
area: longrun
tier: ultra
terms: ["自动回复", "代回", "帮我盯着消息", "值守", "帮我回着", "有人找我就回", "不在的时候回复"]
uses: ["draft-and-send", "watch-later"]
confirm_points: ["白名单与回复口径", "涉及金额或承诺的消息"]
done_criteria: ["已设好值守规则(对象、口径、时段)"]
---
## 步骤
1. 只在用户给的白名单和口径内回复;超出范围的转告用户。

## 确认点(停下来问用户)
- 白名单与回复口径
- 涉及金额或承诺的消息

## 完成标准(停下前逐条核对)
- 已设好值守规则(对象、口径、时段)

## 用到的通用能力
draft-and-send、watch-later(已随本技能加载)。
