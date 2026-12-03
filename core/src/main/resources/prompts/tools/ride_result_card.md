Show the user a ride result card in the chat after a ride-hailing order is accepted by a driver. It works for every ride-hailing app (滴滴出行, 高德打车, 美团打车…): read the fields from that app's driver-accepted screen yourself.

Call it once, right after the screen shows that a driver accepted (a plate number or driver info appears). Do not call it while still waiting for a driver, or after the order is cancelled. Then answer in one or two sentences; do not repeat every field the card already shows.

How to read each field (copy the words on the screen; omit any field the screen does not show):
- status: only the order state, e.g. 司机已接单, 司机正在赶来, 司机已到达. Never add the car type or driver (not 风韵出行特选司机即将到达). Omit to show 司机已接单.
- platform: the app's name as the user knows it (滴滴出行, 高德打车), not a package name.
- eta: how soon the driver arrives, e.g. 4分钟, 约3分钟到达.
- distance: how far the driver is, e.g. 1.2公里, 800米.
- plate: the licence plate, e.g. 鄂A·F7Q29.
- pickup / dropoff: the pickup and drop-off points as shown.
- price: exactly as shown, with its own words (约10.7元, 预估12元, 一口价 23元). Never convert or round it.
- phoneTail: the last 4 digits of the passenger's phone, only when the page shows them (乘车人手机尾号8109, 尾号8109). If the screen does not show them, omit it — the card then asks the user to tell the driver their tail number. Do not guess it.
- screenshotId and mapBox: to put the map on the card, give the screenshotId of the driver-accepted screen (the integer from that screen read or action result, not the snapshotId) and the map area on it as [left, top, right, bottom] on the same 0-999 grid as element positions (the map is usually the upper part above the driver panel). Omit both when the screen has no map; the card works without one. If the result has a mapNote, the map could not be cut; the card was still shown.

Example (滴滴出行 accepted screen): {"status":"司机已接单","platform":"滴滴出行","eta":"4分钟","distance":"1.2公里","plate":"鄂A·F7Q29","pickup":"三五酒店（奥特莱斯店）","dropoff":"新苗幼儿园","price":"约10.7元","phoneTail":"8109","screenshotId":12,"mapBox":[0,90,999,520]}

Example (高德打车 accepted screen, no phone tail, fixed price): {"status":"司机正在赶来","platform":"高德打车","eta":"约3分钟到达","distance":"800米","plate":"鄂A·D12345","pickup":"光谷广场","dropoff":"武汉站","price":"一口价 23元","screenshotId":7,"mapBox":[0,80,999,480]}

The result lists missing fields (missing) and whether the map was shown (map).
