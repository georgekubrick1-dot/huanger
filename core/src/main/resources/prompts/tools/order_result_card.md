Show a completed order result card in chat after a food-delivery, e-commerce, group-deal, or travel order is placed and confirmed.

Call ONCE on the completed order / voucher page (status shows 已下单, 商家已接单, 已付款, 待发货, 团购已出券, 预订成功, 已出票). NEVER call on a cart, checkout confirmation, unpaid cashier (待付款 / 等待支付), or cancelled screen. Payment happens on the app's cashier with the user; this card only summarizes an already completed order. Then reply in 1-2 sentences without repeating every field.

Fields (copy exact words from the screen; omit any field not shown — the card hides it):
- kind: judge by what the order page shows. "food": delivered to the address within tens of minutes, with rider / 预计几点送达 / 商家接单出餐 (meals, instant delivery, groceries, errands). "deal": used in store, with voucher code / validity / usable stores / redemption, or table booking / queue number. "shop": parcel shipping with 发货 / tracking / arrival in days. "travel": check-in/out dates, train or flight, passengers; also movie/show/attraction tickets and car rental (dates, seats into eta/itemDetail). The same platform (美团, 淘宝闪购, 饿了么, 抖音…) can have every kind; decide from the order page, not the app or skill.
- status: order state as on the order page, e.g. 商家已接单, 已发货, 团购已出券; checked for completion and shown on the item line. The card writes its own title.
- merchant: shop, store, or platform · store name, e.g. 老乡鸡, 拼多多 · 官方旗舰店.
- distance: store distance when shown, e.g. 1.8 公里.
- eta: delivery/shipping/validity badge, kept short, e.g. 15:53前送达, 约 30 分钟送达, 预计明天送达, 购买后 90 天内有效.
- itemTitle: main dish, product, or package title, e.g. 农家小炒肉套餐 + 鸡汤.
- itemDetail: count, spec, discount, or booking note, e.g. 共 2 件 · 已用满减券省 8 元, 黑色 128G × 1.
- price: paid amount as shown (¥36.8, 实付 ¥36.8). Never convert or round.
- address: delivery, store, or venue address, e.g. 光谷软件园 C3 栋 6 楼.
- orderTail: last 4 chars of order number or voucher code (never full voucher code).
- rider: courier/rider status when shown, e.g. 骑手王师傅正赶往商家.
- screenshotId and imageBox: screenshotId and [left, top, right, bottom] (0-999 fractions of the whole screenshot, not pixels) of the item/store thumbnail to crop. Prefer the order detail page's item picture, else this order's item page main picture seen earlier; never a spec panel or promo page. Cover the whole picture; the box snaps to the real picture. Any kind can carry one.
