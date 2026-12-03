---
name: transcribe-summary
display: 转文字与摘要
description: 视频播客文章转文字并写摘要
level: scenario
area: content
tier: mid
terms: ["转文字", "总结", "摘要", "这个视频讲了什么", "文字稿", "视频讲了啥", "总结一下这个视频", "录音转文字", "会议纪要"]
uses: ["read-details"]
done_criteria: ["给出摘要和要点,长内容附时间轴或分段"]
---
## 步骤
1. 优先用平台自带字幕或文字稿;没有时按 content-transcribe 技能处理。

## 完成标准(停下前逐条核对)
- 给出摘要和要点,长内容附时间轴或分段

## 用到的通用能力
read-details(已随本技能加载)。
