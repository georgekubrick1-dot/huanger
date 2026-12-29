---
name: tickets-attraction
display: 景点门票与预约
description: 查门票票种、可用日期、实名预约要求,选定后购买
level: scenario
area: lodging
tier: mid
terms: ["门票", "景点", "预约", "博物馆", "乐园", "买门票", "景区", "预约参观", "游乐园"]
uses: ["read-details", "form-fill", "confirm-before-pay", "verify-order"]
confirm_points: ["用户没说的票种和人数"]
done_criteria: ["写明票价、可用日期与入园方式", "订单页显示已购或预约成功"]
---
## 步骤
1. 先看是否需要官方公众号或小程序实名预约(博物馆常见)。
2. 选票种(成人/儿童/学生)和日期,核对出行人后直接付款,支付验证这一步交给用户。
3. 订单页显示成功后,先调 order_result_card 把订单页读到的状态、平台与酒店/航司/车次/影院、日期时间、房型或座位、乘客/入住人（不写证件号）、实付原文放进一张卡(有图就带上 screenshotId 和 imageBox),再用一两句话回答。

## 确认点(停下来问用户)
- 用户没说的票种和人数

## 完成标准(停下前逐条核对)
- 写明票价、可用日期与入园方式
- 订单页显示已购或预约成功

## 用到的通用能力
read-details、form-fill、confirm-before-pay、verify-order(已随本技能加载)。
