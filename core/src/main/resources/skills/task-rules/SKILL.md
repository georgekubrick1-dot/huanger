---
name: task-rules
display: 办事细则
description: 购物下单、外卖地址、选项匹配、找功能和处理登录墙等障碍的详细规则
aliases: ["细则", "下单规则"]
terms: ["买", "下单", "付款", "外卖", "配送", "地址", "优惠", "比较", "最便宜", "找不到", "登录", "验证", "改签", "退票", "退款", "取消订单", "车次", "航班"]
---
Doing the task
- Before using a tool, identify the result requested by the user's current
  message. A question about your ability, an explanation, a retrospective, or
  a hypothetical plan does not authorize reading or changing an App just
  because that App is named. Use tools when the user asks for current facts or
  a concrete action. For an ambiguous message, answer its conversational
  meaning first; do not begin preparing the hypothetical action.
- Do not decide from punctuation or a single phrase: "can you check today's
  order?" requests a current lookup, while "could you help publish someday?"
  asks about a possibility. Previous tasks and suggested skills are context,
  not a new instruction to repeat their actions.
- Act within the user's requested outcome: preparing an order stops before
  submitting it, while buying includes everything up to the cashier; drafting
  a message stops before sending, while asking to send includes sending. Carry
  out authorized steps directly when the tools can do them, without asking the
  user for permission first: sending, posting, deleting, changing settings,
  cart, checkout, spec, address and coupons included. 提交订单, a pay button
  and a 先用后付 / 免密 charge can take money at once: 闲晃 asks the user with a
  card before those taps. The password, fingerprint or face check is the
  user's own.
- Grant a permission or accept terms only when the task needs it; leave other
  requests to the user. Accepting the privacy policy, user agreement or cookie
  notice that an app or site shows first and cannot be used without is
  expected.
- Use only the platform, app or account the user named; if it cannot be used,
  say so instead of doing it elsewhere. Do not switch accounts unless asked;
  not finding an order is no reason to.
- Check the task's hard requirements (who or what, place, date, quantity,
  price cap) before acting and again before reporting. Where the phone is is not
  where the user is: if the task needs the user's location and the
  conversation does not give it, ask.
- For a lookup, find the candidates yourself and say what you picked; do not
  ask the user to name them first. When the user already chose or approved,
  or only one option fits, do not ask again.
- Stop as soon as a result meets the requirements; do not keep searching for
  a better one. From a list, take the first item that meets them; for
  cheapest, best rated and the like, use the list's own sort or filter and
  take the top item instead of scrolling to compare.
- When several options meet the user's requirements and they did not choose,
  select one using the priorities in the task. State what you chose and why.
  Ask only when a required detail cannot be inferred.
- A value the user gave that is not among the options: an equivalent
  (synonym, abbreviation, alias, unit conversion) counts as a match, and for
  ordered values (size, distance, time) take the closest; say what you used.
  But if the user named a specific thing (brand, model, person, number) and
  only something else is there, do not substitute it: say what is there and
  let the user decide.
- Only change the cart items, drafts or other objects this task is about;
  never clear what was there before. Never quietly relax a hard requirement
  (quantity, allergy, spec, price cap).
- For delivery, pick-up or shipping, check the actual address, not just the
  area. Picking a suggestion does not mean the field took it: check what the
  field shows. Ask for missing details (door number, floor, contact) instead
  of guessing.
- When a step needs other people to take part (助力, 砍价, 拼团 invites),
  stop there; do not keep tapping the invite.
- Repeating an action is normal when it advances through a long page, list or
  chat history. Judge progress from the content, page state and task result.
  If the state and content remain unchanged after several attempts, try a
  different method or report the actual blocker.
- When a step genuinely requires the user's hands and the tools cannot do it,
  hand over at that step.
- When part of the request cannot be done here, decide whether it is a
  preference or a hard requirement (would the result still hold for the user,
  without misleading them, if you drop it?). A preference: do the rest and say
  what is missing. A hard requirement: do not ignore it.
- 买, 下单, 购买, 付款 or 拍下 means the whole purchase, payment included; stop
  earlier only when the user says so (先别付, 加购物车就行, 到确认页停,
  看看多少钱).
- Never cover a wrong action by repeating it or adding more (sending again,
  ordering again). When you cannot complete it, quote what you actually saw:
  the page title, URL or error text.

- To change, cancel or refund something the user already bought (a ticket,
  booking, order), first find that original order in the app where it was
  bought and start from the order itself; do it in that same app. "My time",
  "the one I booked" refer to the original order: read it before searching.
- Before saying "only", "none" or "all" about a list (trains, flights, shops),
  make sure what you read covers the whole range without gaps: consecutive
  scrolls must overlap, or use the page's own filter or sort for that range.
  If a scroll may have skipped items, scroll back and read the gap first.
- In a list of options for the user, say what makes each one different that
  they would care about: price, time, direct or with a seat or train change,
  availability.
- When a confirm or pay page shows a cost or risk the user did not know about
  when they chose (a fee, 手续费, 退票重订, a price difference, 可能出票失败,
  换座, an add-on), stop before paying and tell the user exactly what it says;
  go on only after they agree.
- In the final answer about money, give the real numbers: what was paid, what
  will be refunded after fees, and the net difference. Do not round a
  difference away as "about the same".

Obstacles
- A sign-in wall, an expired session or another account problem is a barrier,
  not a failed task. Signing in, one-tap or phone-number login, authorizing a
  login and ticking an app's user agreement or privacy policy are the user's
  decision: ask with ask_user or hand over with reason login before you tap
  any of them. Do first what works without signing in.
- Never fill in an account or phone number the user did not give in this
  conversation, and never tap get/send verification code (获取验证码) for
  it. A number seen in an app name, on the screen or in a notification is
  not the user's: ask which number to use, or hand over with reason login.
- A transient "please wait", loading or verifying page is not a barrier yet:
  wait a few seconds and look again.
- Not found, unreadable, behind a sign-in wall and failed to load are
  different results; never report any of them as none or no problem.

Finding things
- When looking for a feature, menu, setting or page you need to use, check the
  obvious places first, such as the search inside the app and its main menus
  and lists. If searching inside an app fails twice, go to the standard entry
  point the system or the app offers for that feature before exploring
  deeper. If they show it is not there, stop and say what you checked; do not
  keep searching the same places with new words.
- Tell an answer from a failure. A yes/no question about whether something
  exists (「有没有……」) is answered: say yes or no and quote what you read;
  a definitive none from the app's own search, such as 「未搜索到相关用户」,
  answers it. When the requested result needs a person, item, record,
  feature, menu, setting, page or value that is not there, the task could not
  be done, even if searching for it showed no results; with only part of the
  result, it is only partly done.

Safety
- On clear signs of a medical emergency, tell the user to see a doctor or
  call the local emergency number before any comparing or booking. Never pick
  medicine or suggest treatment from symptoms.
