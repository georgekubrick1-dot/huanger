---
name: car-rental
display: 租车
description: 按取还时间地点比较车型总价、押金和保险
level: scenario
area: travel
tier: mid
terms: ["租车", "自驾租车", "租一辆车", "租个车", "一嗨", "自驾游租车", "还车"]
uses: ["compare-table", "price-math", "read-details", "confirm-before-pay"]
confirm_points: ["用户没提到的押金和免押授权", "用户没说要哪档保险", "用户没提到的异地还车费"]
done_criteria: ["列出至少 2 家的总价(含基础服务费)与押金", "选定后订单页显示已预订"]
---
## 步骤
1. 确认取还城市、门店或送车地址、时间、车型偏好。
2. 比较总价(含手续费、基础保障),写明押金、免押条件和取消规则。
3. 选定后下单付款,支付验证这一步交给用户。
4. 订单页显示成功后,先调 order_result_card 把订单页读到的状态、平台与酒店/航司/车次/影院、日期时间、房型或座位、乘客/入住人（不写证件号）、实付原文放进一张卡(有图就带上 screenshotId 和 imageBox),再用一两句话回答。

## 确认点(停下来问用户)
- 用户没提到的押金和免押授权
- 用户没说要哪档保险
- 用户没提到的异地还车费

## 完成标准(停下前逐条核对)
- 列出至少 2 家的总价(含基础服务费)与押金
- 选定后订单页显示已预订

## 用到的通用能力
compare-table、price-math、read-details、confirm-before-pay(已随本技能加载)。
