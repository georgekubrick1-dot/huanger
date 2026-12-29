---
name: mail-handle
display: 邮件处理
description: 收件箱分类、回复、附件下载
level: scenario
area: messaging
tier: mid
terms: ["邮件", "邮箱", "回邮件", "附件", "看邮件", "发邮件", "回复邮件", "Outlook", "邮件附件"]
uses: ["draft-and-send", "list-complete"]
confirm_points: ["用户没交代回复意思的邮件"]
done_criteria: ["要处理的邮件已回复或已列出"]
---
## 步骤
1. 按未读和重要程度读;用户交代了怎么回的直接回,回复后在「已发送」里核对。

## 确认点(停下来问用户)
- 用户没交代回复意思的邮件

## 完成标准(停下前逐条核对)
- 要处理的邮件已回复或已列出

## 用到的通用能力
draft-and-send、list-complete(已随本技能加载)。
