---
name: order-tracking
display: 查订单和物流
description: 查订单状态和物流位置、预计送达
level: scenario
area: shopping
tier: quick
terms: ["物流", "快递到哪", "发货了吗", "订单状态", "查快递", "快递到哪了", "物流信息", "什么时候到", "包裹"]
uses: ["read-details", "list-complete"]
done_criteria: ["写明订单商品、当前物流状态与最新一条轨迹(时间、地点)"]
---
## 步骤
1. 在用户说的平台「我的订单」找;没说平台时按最近购物的平台找,找不到再问。
2. 读物流最新轨迹,不要只看状态标签。

## 完成标准(停下前逐条核对)
- 写明订单商品、当前物流状态与最新一条轨迹(时间、地点)

## 用到的通用能力
read-details、list-complete(已随本技能加载)。
