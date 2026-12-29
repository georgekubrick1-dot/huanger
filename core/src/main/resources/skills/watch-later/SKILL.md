---
name: watch-later
display: 到点再查
description: 定时提醒、到点再查(放票、降价、物流到达)
level: ability
terms: ["提醒", "到点", "监控", "定时"]
---
## 做法
- 以后的「提醒我」用 plan_add 记日程带提醒(重复的用 schedule_task,reminder 写提醒的话),不去时钟 App 一格格点;闹钟、叫醒、几十分钟内要准点的即时提醒,或记忆里说过要定闹钟的,用 phone_set_alarm。要到点去 App 里看的也用 schedule_task(不写 reminder)。
- 写清:什么时候查、查什么、看到什么就通知、最多查几次、什么时候停。
- 监控类任务的频率和截止时间用户没说时先问;说清了就直接建。
