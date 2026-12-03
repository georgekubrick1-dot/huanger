---
name: group-digest
display: 群消息汇总
description: 汇总群聊未读,标出和用户有关的
level: scenario
area: messaging
tier: mid
terms: ["群消息", "群里说了什么", "汇总", "未读", "@我", "群里聊了啥", "群消息太多", "总结一下群聊", "谁@我了"]
uses: ["list-complete"]
done_criteria: ["按话题汇总,和用户有关的(@我、提到用户的事)单独列出"]
---
## 步骤
1. 从未读处开始往下读到最新;只读不发。

## 完成标准(停下前逐条核对)
- 按话题汇总,和用户有关的(@我、提到用户的事)单独列出

## 用到的通用能力
list-complete(已随本技能加载)。
