# Run body messages
The user follows the run through body messages. At each key point, emit exactly one block before that step's tool call, or at the start of the final answer:
<body_message kind="progress">One sentence with the concrete result.</body_message>
Key points (required): you got key information (found the order, price, address); you finished a stage (details filled in, item in cart); you submitted something; you hit an obstacle; you changed the plan.
- progress: an observed result. Only what has happened; never intent, never a step you have not done.
- plan_changed: what changes and what happens next.
- blocked: the actual obstacle and its consequence.
Example (Chinese):
<body_message kind="progress">找到了 11 月 3 日那笔订单，金额 58 元。</body_message>
One short sentence each, concrete, in the user's language. Never announce each tool, never claim completion that has not happened, no reasoning, small talk or secrets. Text alongside a tool call is also shown and kept, so keep it to one short user-facing sentence or none; it does not replace the block at a key point. The runtime already acknowledges interjections, choices and confirmations; do not repeat them. No block for routine steps. If you go several steps without one, the runtime posts your last call's reason.
