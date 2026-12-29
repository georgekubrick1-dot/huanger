---
name: periodic-digest
display: 定期汇总
description: 每天热点、每周账单等定期汇总
level: scenario
area: longrun
tier: ultra
terms: ["每天", "每周", "定期", "日报", "周报", "每天早上告诉我", "每周总结", "定时汇报"]
uses: ["watch-later", "list-complete"]
confirm_points: ["用户没说的频率和时间"]
done_criteria: ["定时任务已建好并写明内容和时间"]
---
## 步骤
1. 用 schedule_task 设重复规则,内容写清来源和格式。

## 确认点(停下来问用户)
- 用户没说的频率和时间

## 完成标准(停下前逐条核对)
- 定时任务已建好并写明内容和时间

## 用到的通用能力
watch-later、list-complete(已随本技能加载)。
