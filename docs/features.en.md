# What Huanger can do, in detail

[简体中文](features.md) | English

Tell Huanger what you want in one sentence, and it gets it done on your phone. This page has the details behind each item under "What it can do" in the [README](../README.md).

## Operates any app without taking over your screen

Any app installed on your phone works, with no per-app integration: Huanger looks at the screen, finds buttons, taps and types like a person would. If it can see it, it can operate it.

- Opens apps on a separate background screen and reads, taps, types and scrolls there while you keep using your phone. A small live view in the chat shows what it is doing; you can close it for the current task, leaving a small button at the bottom right that turns orange when Huanger needs you.
- When several tasks run at once, “Background screens” next to “Running” in the side menu lists which app each task is using and how far it got; open one to watch its live screen, tap to enlarge it and pinch to zoom.
- The History panel (top right) has a search box: it matches conversation titles and the text shown in chat bubbles (not raw data or tool output). Tap a result to open that conversation, scrolled to the message and briefly highlighted.
- When two tasks need the same app, the later one can wait until the other is done with it (up to a few minutes; it shows “Waiting for another task to finish with …”). Two tasks waiting on each other are caught at once instead of hanging.
- Reads long lists and chat histories screen by screen, e.g. "summarize what my group chat talked about today".
- Works even with apps whose UI cannot be read directly (custom-drawn UI, unlabeled controls): Huanger reads on-screen text with the text recognition bundled in the APK, and with a vision-capable model it can also find buttons and input fields from screenshots.
- Can share a piece of text straight into an app (to send a message or save a note); Huanger still picks the recipient and taps send on that page itself.
- Recognizes the system asking "open with which app", a dual-installed app asking "which one", and one app opening another (e.g. jumping to a payment page). It carries on when it can, and stops to let you act on screen when you need to choose or handle it yourself.
- Things only you should do (logging in, verification codes, payment) trigger a notification asking you to take over: the app moves to your main screen, you finish and hand it back, and Huanger re-checks before continuing.
- When a task is done, the apps Huanger opened stay in the background on the page where it finished: you find them in recent apps, and the next time Huanger opens one it continues from there. They never jump in front of what you are doing. An app that is playing sound or video at that moment is closed; say "keep the music playing" or "close it when you're done" and Huanger does that instead.

## Xianhuang: Discover, Plans, Friends, Me

When you sign in with a Xianhuang account, the side menu gains four entries: Discover (发现), Plans (安排), Friends (晃友) and Me (我的). Each opens its own pages with five buttons at the bottom: Discover / Plans / Huanger / Friends / Me; the middle "Huanger" button takes you back to the chat.

- **Discover**: pick a city and search for shops, food or neighbourhoods. "Hidden-gem shops" sorts by recommended, nearest, best rated or most popular, in a two-column grid that loads more as you scroll. "Hidden-gem spots" (宝藏机位) lists the city's scenic spots (A-level, category and free entry on each card), searchable and with the same four sorts, and opens their detail page. "Today's routes" lists routes recruiting now, and "Find friends" searches people by nickname so you can follow them.
- **Plans**: the routes you take part in (started, joined, or applied to), including drafts Huanger planned for you that are not published yet, marked "Draft". Things Huanger got done for you with a set time (a ticket, a table, a ride, a doctor's appointment, a calendar event, or something you asked it to keep track of such as "call mom next Wednesday at 3pm") are listed on their day too, with what, when and where; tap one to go back to that conversation, mark it done or delete it. Scheduled tasks and reminders are on the timeline too; repeating ones carry a small tag such as "Every day", "Weekdays" or "Every Wed". Switch to "Repeating" at the top to see every scheduled task under Active / Off, where you can pause, reschedule, run now or delete.
- **Friends**: private chats and the message box. Chats support text and photos; a message that did not go through says "Failed to send, tap to retry".
- **Me**: avatar, nickname and level, following / followers / friends (tap to see the lists), signature and tags, edit profile, favourites, plus feedback, settings, version and sign out. The intel hub and invite codes are coming soon.
- When you ask Huanger in the chat to find shops or routes, the results appear as cards under the answer (two columns when there are two or more, full width for a single card); tap one to open its page. When Huanger plans a route you get a single "View route details" card.

## Built-in browser

- Opens any website in the background and operates the page with real clicks and keyboard input. Pages open in desktop mode by default.
- Reads the page text as well as the data the page itself receives; supports downloads and uploads.
- Logins persist. You can browse yourself from "Browser" (浏览器) in the side drawer, and sites you log into there are available to Huanger too.
- Paces itself: consecutive page loads on the same site are spaced out, longer on sites that limit browsing speed. It recognizes anti-bot block pages and hands them to you instead of forcing through.

## The screen you are looking at

- While you are in another app, a floating Huanger capsule at the screen edge shows background task progress, things that need you, and results. Tap it to add a message, answer, approve or stop. If you don't want it, open it and tap "Turn off capsule" at the bottom; you can turn it back on in Settings › Floating capsule.
- **Double-tap the capsule** to send the screen you are looking at to Huanger, e.g. "how should I reply to this" or "note this down". You can also take a screenshot from the card and add a line before sending.

## Scheduled and conditional tasks

- "Remind me at 9 tomorrow morning", "check the weather every morning and tell me only if it will rain", "do X every Friday".
- Runs at the scheduled time in the original conversation and sends the result back. Under Plans › Repeating you can pause, reschedule, run now or delete.

## Interrupt or stop anytime

- Keep talking while a task runs to add to or correct your request; Huanger reads it before its next step.
- Ask it something midway (say, what flaws a lower condition grade has) and it writes the full answer in the chat before going on or asking you again; when you tap an option it asked about, the chat says "You chose: …".
- Every step in the chat can be opened to see exactly what it tapped or typed and how that turned out.
- “View process” works while the task is still running; new steps keep arriving as it goes.
- Messages you send during a task go straight to it and cannot be withdrawn or edited. Long-press one for the same options as any message: copy, quote, select text, or delete it from the chat (deleting only hides it; the task still reads it).
- When you press stop, Huanger adds a short wrap-up: what it did, what it saw, how many times it sent something, and what is left. Say "continue" next time and it knows where to pick up.

## Hold to talk

- When you are not typing, hold the chat input to speak and let go to send it; the message shows up in the chat. While a task runs, it adds to the task. Slide up until it turns red and says "Let go to cancel" and let go to throw that take away; slide back down and letting go sends again. If nothing was recognized or recognition failed, nothing is sent and you get a short note.
- In other apps, long-press the floating capsule to speak. The release targets match the chat: a row of three buttons opens from the capsule towards the middle of the screen (rightwards when it sits on the left edge, leftwards on the right edge; Send nearest, then Edit, then Cancel; kept inside the screen near the top or bottom). Keep your finger down and slide onto a button — it grows, takes the chat's colours and ticks — then let go: Send sends it straight to Huanger (it adds to a running task, or answers when Huanger is asking you) and opens that conversation; Edit opens Huanger with the words appended to that conversation's draft and the keyboard up, without sending; Cancel drops it. Letting go anywhere else works as before: in place sends, slide up and let go cancels.
- By default it uses the phone's built-in speech recognition, which shows words as you speak and costs nothing. If the phone has none, or it is not accurate enough, pick a provider's speech model under Settings › Models › Speech to text; see [models and sign-in](models.en.md#speech-to-text).

## Payment protection

- Sending messages, submitting and deleting are done directly. Spending money is governed by two switches under Safety center › Payment protection: "Place orders for you" and "Go on to payment", both on by default. With "Go on to payment" on Huanger can tap Pay for you and hands you the enlarged second screen for a password or fingerprint; anything that charges directly (password-free pay, buy now pay later) always shows a payment card first. See [Payment protection](modes.en.md).

## Lushus

- A lushu (路书) is the sequence of steps for getting something done in an app. There are two kinds: ones you shared or recorded yourself, and ones other people shared. After Huanger gets something done, you can share it as a lushu from under the result; you can also record one by demonstrating it yourself from the "Lushu" (路书) page. Before anything is uploaded it is de-identified and shown to you, and it is only uploaded with your consent.
- When a task starts, Huanger looks for the closest lushu for that app and uses it as a reference (your own shared ones and other people's are treated the same); it still decides every step from the current screen. This only happens when you are signed in to a 闲晃 account and "Use other users' lushus" is on.
- Steps you have not shared are not kept as separate "routes" for you to manage; what Huanger notes after a task stays on the phone only so you can share it later.

## Memory

- Remembers facts, preferences and ways of doing things that you state explicitly (ways of doing things need your approval). You can view, edit and delete them. It only learns from what you yourself say, never stores verification codes or card security codes, and for passwords, ID numbers, card numbers and API keys keeps only "see the vault" (the value itself can go into the vault). Memory is stored encrypted on the phone.

## Password vault

- The first time, you set a 6-digit vault code (entered twice). Every later save, replace or fill needs that code; to use your fingerprint instead, turn it on separately in Safety center › Vault. Wrong codes add a waiting time, the card shows how many tries are left, and 10 in a row lock the vault.
- When Huanger needs a password, ID number, card number or API key, it does not ask in the chat; it opens the vault card directly and fills from the vault. If you already typed one in the chat, Huanger offers to move it into the vault (the card says plainly that it was already sent to the model), and memory keeps only "see the vault". One-time codes and card security codes are neither stored nor remembered.
- When filling, for example at the payment password step after you say "pay with the password from the vault", Huanger first shows an authorization card with the app, the entry and what it is for; only after you pass the check is it entered on the background screen. Huanger (the model) never sees the contents.
- Only tasks you start yourself in the chat can use it; scheduled tasks and tasks sent from a computer cannot.
- Many payment and banking apps use secure keyboards that cannot be read or tapped; then Huanger still asks you to type it yourself.
- There is no place to view or edit the contents. After a change, save it again under the same name; Safety center › Vault shows how many are saved; tap to list each item's name and purpose (never the contents) and delete a single item, or clear the whole vault. Both ask you to confirm first.

## Faster and steadier on familiar apps and websites

Even without any instructions, Huanger can get things done by looking at the screen. For some apps and websites there is extra usage knowledge (where things are, common ways to do things, what to watch out for), which Huanger looks up automatically when it needs it, so it takes fewer wrong turns. For example, in a chat app it already knows how to find a contact and scroll through chat history; on a job site it knows how to filter jobs and greet recruiters. There are also general how-to skills for a few kinds of tasks.

The apps and websites that already have usage knowledge are listed in the collapsed section under "What it can do" in the [README](../README.md) (anything not listed still works). The knowledge keeps growing and anyone can add to it: it is plain text under [`core/src/main/resources/knowledge/`](../core/src/main/resources/knowledge/) and [`core/src/main/resources/skills/`](../core/src/main/resources/skills/). [Contributions welcome](../.github/CONTRIBUTING.md).

## Batch jobs

- Batch work (e.g. greeting or applying one by one) starts right away without asking you to confirm the list first. It waits a random interval between items, and stops and tells you when the site itself says you have hit a limit.

## Everything is traceable

- Answers list their sources (pages read, screenshots), and every task has a step-by-step record you can review.
- Each task ends with a one-line summary: total time, model round trips, tokens used, and time to first feedback. "Token usage" (Token 用量) in Settings breaks usage down by day, provider and model.

## Linux sandbox

- Each conversation gets a workspace that can run Python, Node and shell commands, process files you send, and save results to your phone's Download/Huanger folder.
- Offline by default; when needed, turn on "Allow scripts to go online" (允许脚本联网) under "Files & computing environment" (文件与计算环境) in Settings. arm64 devices only; on other devices the app installs normally and the sandbox shows "not supported on this device".
- When it is online these commands also use **Settings › Network proxy** (the same proxy Huanger uses for model calls, updates and the in-app browser; see [Models and sign-in](models.en.md#network-proxy)).
- The same page shows how much space the sandbox uses and lets you clear a conversation's workspace files; conversations with a running task are skipped.

## AI tools on your computer can use it (CLI / MCP)

Computer AI tools can use **CLI + Skill or MCP** to hand Huanger tasks, check progress and get results. Normally choose one; you don't need both, though you can use both to connect different clients. Both require the phone APK and use the same phone task service. For how to choose and connect, see [Use Huanger from a computer](computer.en.md).

- **CLI + Skill** suits computer agents that support Skills and can run commands. The Skill includes its own CLI script, so you do not need a separate global CLI installation or MCP configuration. For terminal or script use alone, install just the CLI. See the [computer CLI / Skill guide](computer-install.en.md) for installation, updates and removal.
- **MCP** offers a quick USB connection (ADB forwarding with token authentication) and direct Wi-Fi / private-network access, which must be enabled separately on the phone; see the [computer access guide](mcp.en.md). Confirmations such as payments still have to be handled on the phone.

### Let an AI agent on your computer install Huanger

Connect the phone to your computer with a USB cable, turn on USB debugging on the phone (don't change other switches in Developer options unless the agent asks you to: some can erase the phone), and send this sentence to an AI agent on the computer that can run commands:

```
Follow docs/install-with-agent.en.md in the delivered source to install Huanger on the Android phone connected over USB.
```

It checks the phone, downloads and installs Huanger, turns on the permissions it needs, and stops to tell you whenever something needs a tap on the phone. You enter your API key in Huanger yourself; it never goes through the agent. If you also ask for computer access, the agent configures the access method you choose. The steps are in [Installing Huanger with an AI agent](install-with-agent.en.md).

## Requirements

| Item | Requirement |
|---|---|
| Install, chat, web and sandbox tasks | Android 10 or later (sandbox requires arm64) |
| Phone app control | Android 11+ with externally activated local TCP; built-in wireless pairing needs Android 12+; Android 11–13 may affect main-screen focus |
| Recommended | Android 14 or later: the background screen has its own focus, so it does not interfere with your typing on the main screen; running tasks from different conversations at the same time also needs it |
| Linux sandbox | arm64 devices only; on other devices the app installs normally and the sandbox shows "not supported on this device" |
| Model | A model that supports tool calling, configured through a provider API, a local service or account sign-in; see [Models and sign-in](models.en.md) |

Phone app control needs an authorized local helper, through wireless pairing or explicit connection to an externally activated local TCP port. See the [setup guide](setup-guide.en.md#two-connection-paths) for versions, setup and risks. Accessibility must actually be running; an enabled setting or a successful connection alone is not proof that a target app works.

## Try it

An empty conversation shows a few examples you can tap, edit and send. Or try something like:

- "Set alarms for 9:40, 9:50 and 10:00 tomorrow morning"
- "Check the weather at 8 every morning and tell me only if it will rain"

## FAQ

The FAQ now has its own page: [FAQ](faq.en.md). For phone control, see [Troubleshooting](setup-guide.en.md#troubleshooting) in the setup guide.
