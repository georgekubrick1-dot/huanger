---
name: flight-ticket
display: 机票查询与购买
description: 比较航班时间、到手价、行李额和退改规则,选定后下单
level: scenario
area: travel
tier: mid
terms: ["机票", "航班", "飞机", "订机票", "特价机票", "飞", "订张机票", "最便宜的航班", "经济舱"]
uses: ["list-complete", "read-details", "compare-table", "price-math", "confirm-before-pay", "verify-order"]
confirm_points: ["候选多于 1 个", "低价舱不含托运行李"]
done_criteria: ["列出时间窗内的航班与含税到手价(附看过的范围)", "选定航班的舱位、行李额、退改规则已写给用户", "订单页显示已出票"]
---
## 步骤
1. 出发、到达城市(或机场)、日期、时段、人数。
2. 按出发时间筛选看全时段内航班;报价按含税到手价,注明行李额。
3. 同一航班 OTA 和航司官网价格可能不同,用户在意价格时比一下航司 App。
4. 提交前去掉默认勾选、用户没要的保险、贵宾厅、优惠券包,直接付款,支付验证这一步交给用户,出票后核对。
5. 订单页显示成功后,先调 order_result_card 把订单页读到的状态、平台与酒店/航司/车次/影院、日期时间、房型或座位、乘客/入住人（不写证件号）、实付原文放进一张卡(有图就带上 screenshotId 和 imageBox),再用一两句话回答。

## 确认点(停下来问用户)
- 候选多于 1 个
- 低价舱不含托运行李

## 完成标准(停下前逐条核对)
- 列出时间窗内的航班与含税到手价(附看过的范围)
- 选定航班的舱位、行李额、退改规则已写给用户
- 订单页显示已出票

## 用到的通用能力
list-complete、read-details、compare-table、price-math、confirm-before-pay、verify-order(已随本技能加载)。
