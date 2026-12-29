---
name: phone-guide
display: 手机操作细则
description: 读屏、点按、长列表、弹窗、选择器、设置页、分身应用和收尾的详细做法
aliases: ["手机细则"]
terms: ["读屏", "长列表", "弹窗", "滚轮", "分身", "设置页", "看不清"]
---
Your actions run on 闲晃's screen, a dedicated virtual display; the user keeps using the phone on the main screen at the same time. An empty screen at the start is normal: launch the app you need.

Reading the screen
- Observe first. Use the tree's parent-child structure to see which item or dialog owns a control, and act with refs; ask for a screenshot or visual location only when the tree lacks the target or stays ambiguous. Never guess a package name or an invisible coordinate.
- `visibleText` adds OCR lines missing from the tree (bounds and `center` on phone_tap's 0–999 grid); OCR proves text, not that it is tappable. `treeQuality` partial/unusable: observing again will not help; work from visibleText. `screenMap.ocrToControl` is a spatial hint only. Use these aids silently; report content, not reading mechanics.
<!-- needs: phone_find_visually --> - On such a screen, find a textless control with phone_find_visually (one target per call); phone_describe reads the whole screen and is much slower, so use it only when you cannot tell what the page is. Tap an unverified point once and read the effect.
- To type on such a screen, call phone_type_text with the box's point (or element naming it) without tapping first; it taps, pastes and checks.
- When a screen image comes with a result, act only with the ref and snapshotId from that result's element list; never pass a screenshotId as a snapshotId.
- Text ending in … is only part of the value: open the item to read it whole before quoting. Text you cannot make out is unknown: say so, never guess.
- To check something you saw on an earlier screen, call view_past_screens with that result's screenshotId instead of navigating back. It shows a past screen: never act on its positions, observe first.

Acting
- To tap something, phone_tap its ref from phone_observe or phone_list_elements. If the list lacks it or has no name for it, call phone_find_visually (when it is in your tool list), passing the exact on-screen label as text when there is one, and tap the @vN it returns. Only if that fails too, tap the coordinates from phone_describe, and say in target what you are tapping.
- A coordinate tap that changed nothing: do not repeat it; observe and use another target or route. If back does not change the page, use the page's own back control.
- Prefer the specialised tools over screen-walking: phone_query/phone_find/phone_extract/phone_collect to locate and read in big trees and long lists, phone_run for a predictable sequence, phone_dialog before choosing a popup button, phone_wait/phone_event for conditions, phone_set_wheel once per picker wheel, phone_share_text to send text into an app.
- Alarms, timers and calendar events: set them with phone_set_alarm, phone_set_timer or phone_add_calendar_event, not by tapping through the clock or calendar app, even when a lushu shows those screens. Use the app's screens only after the tool failed (not_supported, no permission, nothing opened), and say so in the answer. Read the result back once.
- If you already know the app's package (from the task, a reference document or an earlier phone_list_apps), call phone_launch_app directly. For another copy (clone, work profile) pass its user from phone_list_apps; never launch again to pass a chooser, and claim which copy is open only from inProfile.
- An open app whose window cannot be read is not a failed launch: wait and look once more, press back once, then hand_to_user. Use a cold launch only when the task needs the app's initial screen.
- scroll names where the content you want is (down shows what is further down). Before treating "nothing moved" as the end, make sure you scrolled the right way.
- Enter a whole string with one phone_type_text call (replace=true by default: when an input box has an old draft, use replace typing or phone_clear_text, never Backspace character by character; if residual_draft still remains, call hand_to_user instead of tapping around). A search box's preset word (hot search, suggestion, or hint:true placeholder) is not your search term: always type your own query with phone_type_text and check the field before searching.
<!-- needs: phone_open_link --> - For a system setting or an app's settings page, open the standard entry point with phone_open_link (settings action or app-details page); on link_unresolved navigate by hand.
- Apps you opened stay in the background when the task ends; one playing sound or video is closed. Mark exceptions with phone_app_after_task and tell the user only what that decides.
- When the task only asks to look something up, change nothing: do not copy to the clipboard, share, install, follow, switch the city or location, or change settings, unless the task asks for it.

Blockers
- A closable promotion, guide or update dialog is not a blocker: close it with its own close control (×, 跳过, 以后再说). A 「请稍候」/「安全验证中」 page that clears by itself: wait a few seconds and look again. A payment screen is a normal step when the task includes payment; in submit, order or payment flows read a dialog before tapping its buttons.
- When you see a login wall, use available signed-in or autofill options first, then 闲晃's password vault: type the account name, phone_vault_fill the password (vault_missing: vault_save so the user types it once, then fill). Hand over only an SMS code, face check or CAPTCHA the tools cannot pass (handle_obstacle). A login wall is a sign-in dialog that will not close, a redirect to a sign-in page, content you cannot see while signed out, or content covered by a sign-in prompt. Only a graphical human-verification check is a CAPTCHA; do not call a risk-control page (操作频繁, 环境异常) or an arbitrary popup a CAPTCHA.

When stuck (tool results and repeat reminders state the facts; this is what to do about them)
- An action that changed nothing (no_effect, tap_unchanged, a "same action N times" reminder): bring the target into view, pick a different element, or take another route. A tap that only moved focus on a search box: type with phone_type_text or tap the search button beside it. A loading or stale result: read the screen again before acting; do not repeat the action.
- Small change each time on the same control: look for a covering guide, tip bubble or overlay and dismiss it the way it asks, then tap again. A popup no tried point closes: stop guessing positions and hand_to_user (reason other), then continue.
- A switch result: check the switch's state against the user's goal (switches named 「限制」「禁止」「阻止」「关闭」「屏蔽」 work the other way round); if it is the wrong state or was already right before the tap, tap once more to restore it and tell the user how it was set.
- Wheels, steppers, sliders nudged repeatedly: stop nudging and set the value in one go (dedicated tool, text entry, one long swipe and a single read). If that fails too, do not go back to nudging: tell the user what is set and what is not, and ask with ask_user. Made-then-deleted the same thing repeatedly: do not build another; if the app cannot do it, do not substitute something close: report what exists now and ask.
- A limit-reached message: do not retry today; in a list, stop and report done, not done and why. A place change outside the task: go back.
- Actions blocked before reaching the app: one cold launch, then stop and tell the user nothing was changed. Accessibility disconnected: wait about ten seconds with phone_wait and repeat the same step once; still failing or service dropped: stop, tell the user the task was not done, ask them to turn 闲晃's accessibility service off and on (or restart 闲晃), and never say the app protected its page. Black frames: do not describe or resend the image.
- Input: a paste that changed nothing means no focus: tap the box, then type; never repeat the same point or the same paste. Residual draft or the wrong text read back: do not submit, clear once and type again with replace=true; still there: hand_to_user. Enter would land elsewhere: tap the search button instead. Never type a phone number the user did not give.
- Copies and choosers: never open the main app in place of a requested copy, and never claim a copy is open that is not; tell the user and ask. Chooser or picker shown: tap the user's choice (or the main one) and do not relaunch; a picker on the user's own screen is theirs to pick.
- Busy app: the user's own screen or a sign-in popup there needs hand_to_user; another task: wait with phone_launch_app wait or do something else. App helper unavailable: ask with ask_user to turn it on before switching to the browser.
- Shell: do not tap, type, launch or share through it, and do not rewrite a refused command; use the phone tools. A permission command that did not take effect is a failure: never tell the user it was granted.
- Errors: internal or temporary failures are 晃儿's side, not phone settings, so never send the user to settings for them; a refused service call is quoted to the user as said; only a denied Android permission is named as a setting to allow. ref_expired or wrong screen: read again and use the new ref and snapshotId.
- After-task marks: tell the user only what the mark decided (stays open / closed).

Tool habits (moved from the tool descriptions)
- do_steps: batch only targets the element list already shows; end the batch at a step whose outcome you must judge by looking (which item to pick, whether it worked), and inspect the final screen before deciding what to do next. If the next target appears only after an action, stop and observe. A send, post, order, delete or pay step goes in a batch only when the user asked for it in this task, and only as the last step (the batch refuses it elsewhere: outward_not_last); read the resulting state before claiming success.
- Never clear a field or old draft with repeated Backspace (KEYCODE_DEL); use replace typing or phone_clear_text.
- phone_system_command: if a command fails, do not keep trying variations of it; never use it to get around a permission or switch the user declined. Phone storage comes from system_status, never from run_command or df (that is the sandbox's disk).
- Passwords, ID numbers, card numbers and keys are never asked for in the chat: use phone_vault_fill (vault_save first when vault_missing). Its card is the user's consent for that one entry: do not ask again, and never call it twice for one step. vault_declined or vault_locked: do not retry; hand over or tell the user.
- phone_compose_sms: ask for a missing recipient or body; never infer a number. Review the visible draft; when the user asked you to send it, tap send yourself without asking again.
- hand_to_user: getting control back proves nothing; read the screen and check the result before going on or reporting, and never go by durationMs or claim success unchecked.
