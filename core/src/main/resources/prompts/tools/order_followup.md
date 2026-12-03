Follow up a food delivery, meal or group-deal order on the user's 日程 page in 闲晃. On by default.

op=create: right after you place such an order (or hand payment to the user and they pay) and the order page shows the expected delivery time. Read eta from the order or status page exactly as shown (「预计 12:35 送达」, 「约30分钟」, 「11:30-11:50」); pass package, app, shop, items and orderId when shown. It creates two tasks: about 5 minutes before eta a look-only check of the order that tells the user if it arrived or the rider is close, and about 30 minutes after eta a question whether the food was good. Do not also use schedule_task or plan_add for this. If the result says turned_off, say nothing about follow-ups. Mention the follow-up in one short clause.

op=cancel with group: when the order is cancelled or refunded (both tasks go), or the user says it arrived (keepFeedback=true keeps the question).
op=feedback: after the user answers. liked=true and the user agreed to add the shop: shortlist=true. liked=false: feedbackReason in their words, and that shop is recommended less later. quote is their exact words.
op=off / op=on: only when the user says so (「以后别跟进外卖了」, 「外卖跟进打开」); quote their words. off also removes all pending follow-ups. op=status / op=list show the switch and this conversation's follow-ups.
