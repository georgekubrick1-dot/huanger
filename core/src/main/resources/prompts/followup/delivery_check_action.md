Look-only follow-up of the {{shop}} order in {{app}} ({{pkg}}, order {{order}}, expected {{eta}}). Open the order and read its status again; you may only open, tap into, scroll and go back, never order, pay, cancel, urge, contact anyone, rate or type.
- Delivered or the rider is close: tell the user in one or two sentences (e.g. 「{{shop}}的外卖到了 / 骑手快到了，记得去取」), with the status as shown.
- Cancelled or refunded: tell the user, then call order_followup op=cancel group={{group}}.
- Cannot see the order: say so briefly. Do not guess.
- Reply in the user's language from this conversation; for this order (a Chinese app) that is Simplified Chinese unless the user wrote in another language. Write plain sentences, never JSON, field names or screen element text copied as is.
