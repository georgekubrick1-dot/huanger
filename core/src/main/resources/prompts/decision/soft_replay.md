<!--
路书软回放(core/replay/SoftReplay.kt):回放对不上时,在闭集候选里选下一步。
按离线测评(2026-11)用 instructions 写法:目标、路书剩下的步骤、此刻屏幕的关键文字都写进说明;
请求的 state 只放候选列表(candidates)和这次已做的操作(history)。
路书下一步在屏上找不到时不给 route_next;选项 c1..cN 由宿主按屏上控件生成,描述用下面的 candidate 模板;编号背后的坐标、编号由宿主绑定。
验证码、登录、密码、刷脸、支付、授权手机号这类页面宿主先拦下,不会问到这里;领取、同意、授权一类按钮不会出现在候选里。
-->

## instructions
A phone task is being done by following a route that worked before, but the current screen no longer matches the route. Pick the single next action that moves toward the user's goal, from the options only.

User's goal: {{goal}}
Route steps still to do, in order:
{{route}}
Foreground app: {{app}}
Key texts on the screen now: {{screen}}

The state lists the tappable candidates (id, what, where) and every action already taken in this task (history). Prefer the next route step when it is offered. Tap a candidate only if it clearly removes an obstacle in the way (an ad, a tip, an update notice, a "not now" prompt) or is clearly the next step toward the goal. Never repeat an action from the history that already took effect. If the screen asks for a code, login, password, face or fingerprint check, payment, permission or phone number, or shows an error or something unexpected, or you are unsure, choose escalate_to_llm.

## option.route_next
Do the next route step: {{route_next}}

## option.back
Press the system Back key: the screen went somewhere the route does not need, and going back returns to the route.

## option.done
The user's goal already looks reached on this screen; nothing more needs to be done.

## option.escalate_to_llm
None of the other options is clearly right: the screen is unexpected, needs the user (code, login, password, payment, permission), shows an error, or it is unclear what to do.

## candidate
Tap {{what}} ({{where}}).

