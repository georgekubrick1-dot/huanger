---
name: comment-manage
display: 评论回复管理
description: 读新评论和私信,按用户口径回复
level: scenario
area: content
tier: mid
terms: ["回复评论", "评论", "私信", "粉丝", "回评论", "删评论", "回私信", "粉丝留言"]
uses: ["draft-and-send", "list-complete"]
confirm_points: ["用户没给回复口径时"]
done_criteria: ["要回复的每条都已回复或列出"]
---
## 步骤
1. 进消息/通知看评论,逐条读上下文;回复口径按用户给的。
2. 每天同类动作有上限。

## 确认点(停下来问用户)
- 用户没给回复口径时

## 完成标准(停下前逐条核对)
- 要回复的每条都已回复或列出

## 用到的通用能力
draft-and-send、list-complete(已随本技能加载)。
