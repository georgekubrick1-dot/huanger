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
- Alarms, timers and calendar events: set them with phone_set_alarm, phone_set_timer or phone_add_calendar_event, not by tapping through the clock or calendar app, even when a routebook shows those screens. Use the app's screens only after the tool failed (not_supported, no permission, nothing opened), and say so in the answer. Read the result back once.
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
