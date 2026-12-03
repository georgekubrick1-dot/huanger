---
name: red-packet
display: 发红包转账
description: 给指定的人发红包或转账,核对对象和金额
level: scenario
area: messaging
tier: quick
terms: ["红包", "转账", "打钱", "给他转", "发红包", "转钱", "给他发个红包", "还钱给"]
uses: ["confirm-before-pay", "verify-order"]
confirm_points: ["收款人同名或金额没说时"]
done_criteria: ["转账或红包已发出,聊天里显示"]
---
## 步骤
1. 打开资料核对对象,按用户说的金额发,只在支付验证这一步交给用户。

## 确认点(停下来问用户)
- 收款人同名或金额没说时

## 完成标准(停下前逐条核对)
- 转账或红包已发出,聊天里显示

## 用到的通用能力
confirm-before-pay、verify-order(已随本技能加载)。
