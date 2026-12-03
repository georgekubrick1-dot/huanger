---
name: show-ticket
display: 电影演出购票
description: 选影院场次座位或演出票档,购票
level: scenario
area: local
tier: mid
terms: ["电影票", "看电影", "演唱会", "话剧", "演出", "选座"]
uses: ["read-details", "compare-table", "confirm-before-pay", "verify-order"]
confirm_points: ["用户没定的场次和座位", "观演人不在已保存的实名列表里"]
done_criteria: ["写明影院/场馆、场次、座位/票档、价格", "订单页显示出票"]
---
## 步骤
1. 电影:影片 → 影院(按距离)→ 场次 → 座位(中间偏后);核对后直接付款,支付验证这一步交给用户。
2. 演出:看开售时间,未开售可设提醒。
3. 订单页显示成功后,先调 order_result_card 把订单页读到的状态、平台与酒店/航司/车次/影院、日期时间、房型或座位、乘客/入住人（不写证件号）、实付原文放进一张卡(有图就带上 screenshotId 和 imageBox),再用一两句话回答。

## 确认点(停下来问用户)
- 用户没定的场次和座位
- 观演人不在已保存的实名列表里

## 完成标准(停下前逐条核对)
- 写明影院/场馆、场次、座位/票档、价格
- 订单页显示出票

## 用到的通用能力
read-details、compare-table、confirm-before-pay、verify-order(已随本技能加载)。
