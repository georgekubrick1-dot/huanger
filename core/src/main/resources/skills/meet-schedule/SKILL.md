---
name: meet-schedule
display: 约人与日程
description: 协调时间发起会议并写进日程
level: scenario
area: messaging
tier: mid
terms: ["约", "开会", "约个时间", "会议", "日程", "约个饭", "定个时间", "拉个会", "日历"]
uses: ["draft-and-send", "form-fill"]
confirm_points: ["用户没定的时间和参与人"]
done_criteria: ["会议或日程已建好,写明时间、参与人与会议链接"]
---
## 步骤
1. 时间不定时先给用户 2–3 个候选;时间定了要记下的会、约,用 plan_add 记到闲晃的日程页(kind=TASK,at 带时区,同一次带会前提醒,一般 remindBeforeMinutes=15,不另调 schedule_task),不依赖无障碍;用户明确要写进手机日历、系统日历时才用 phone_add_calendar_event,它接不上手机就改用 plan_add 并说明,不打开日历 App 手填,工具失败才走日历界面并说明;要发会议邀请、会议链接时用会议 App。

## 确认点(停下来问用户)
- 用户没定的时间和参与人

## 完成标准(停下前逐条核对)
- 会议或日程已建好,写明时间、参与人与会议链接

## 用到的通用能力
draft-and-send、form-fill(已随本技能加载)。
