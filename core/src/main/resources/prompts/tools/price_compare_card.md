Show a 3-column price comparison result card in the chat after comparing the same item across platforms.

Call it ONCE right before your final comparison answer (after recording each platform's final price in price_table). Then reply in one or two short sentences instead of repeating the full markdown table.

Fields:
- product: item name and spec compared, e.g. iPhone 16 128G 黑色.
- rows: 2–5 platforms ordered with the lowest/recommended final price FIRST (row 1 is highlighted). Each row has platform (拼多多, 京东, 淘宝), price exactly as read (¥4,799), and optional note (百亿补贴, 次日达, 需领店铺券). Omit rows to build automatically from price_table.
- conclusion: one-sentence takeaway shown below the table.

The card automatically shows 我再想想 and 帮我下单 at the bottom (hidden only when an order has already been placed or handed off for payment in this task); tapping 帮我下单 only sends a user message in chat and never places an order directly.
