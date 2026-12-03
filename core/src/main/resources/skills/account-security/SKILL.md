---
name: account-security
display: 账号安全检查
description: 查登录设备、异常登录、改密码入口
level: scenario
area: phone
tier: mid
terms: ["账号安全", "被盗", "异地登录", "登录设备", "账号被盗", "改密码", "陌生设备", "冻结账号"]
uses: ["read-details"]
confirm_points: ["用户没要求时,是否下线设备或改密码"]
done_criteria: ["列出登录设备与最近登录记录"]
---
## 步骤
1. 读登录设备和最近登录记录列给用户;用户要下线设备、改密码的直接做,新密码由用户自己输入。

## 确认点(停下来问用户)
- 用户没要求时,是否下线设备或改密码

## 完成标准(停下前逐条核对)
- 列出登录设备与最近登录记录

## 用到的通用能力
read-details(已随本技能加载)。
