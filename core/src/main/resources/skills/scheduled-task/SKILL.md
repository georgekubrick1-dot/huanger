---
name: scheduled-task
display: 定时任务
description: 到点自动执行一件事:查票、打卡提醒、发消息
level: scenario
area: schedule
tier: quick
terms: ["定时", "到点", "每天几点", "明天早上", "定期执行", "到时候帮我", "每天帮我", "过一会儿再"]
uses: ["watch-later"]
confirm_points: ["到点要发的内容用户没给定时"]
done_criteria: ["定时任务已建好,回读时间与内容"]
---
## 步骤
1. 用 schedule_task;时间换算成用户所在时区。
2. 到点要发消息的,把用户给的内容写进任务;用户没给定内容时先问。

## 确认点(停下来问用户)
- 到点要发的内容用户没给定时

## 完成标准(停下前逐条核对)
- 定时任务已建好,回读时间与内容

## 用到的通用能力
watch-later(已随本技能加载)。
