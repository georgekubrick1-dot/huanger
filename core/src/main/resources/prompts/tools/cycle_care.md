Manage the user's menstrual-cycle rhythm layer on the 日程 page and its single dynamic 4-stage follow-up timer (`cycle:care`) through conversation; she never picks dates in a form.

Operations (`op`):
- `start`: Turn on cycle care when the user asks for it or gives her last period date (`date` = YYYY-MM-DD of the most recent start if known; optional `cycleDays` default 28, `periodDays` default 5, `eveningTime` HH:mm default 20:30). Schedules the next stage automatically.
- `period_started`: When she says her period started today/yesterday/on a date (`date` = YYYY-MM-DD, default today). Records it and moves the timer to day-2 warmth or the end check.
- `period_ended`: When she says her period ended (`date` = YYYY-MM-DD, default today). Seals the record, recalibrates and plans the next round.
- `not_yet`: When she replies 「还没来」 or 「还没走干净」. Snoozes the check by 2 days (max 2 arrival retries, then silent standby).
- `sync_external`: For a task where she asked to record or sync it; in a lookup task only `status` runs. After reading Meiyou (美柚) or a health calendar app, import `lastStartDate` (YYYY-MM-DD), opt. `lastEndDate`, `predictedStartDate`, `predictedEndDate`, `cycleDays`, `periodDays`, and `source` (e.g. `meiyou`), and align the follow-up timer. Only on-screen values; computed ones are dropped. From 美柚 pass its 预测经期开始日 too.
- `privacy`: Schedule calendar display mode: `privacyMode` = `full` (explicit labels), `discreet` (code words like 红茶日), or `hidden` (hide rhythm layer).
- `set_next`: Only when the user herself says the next expected start (「下次应该是 X 号」, 「那条经前提醒日子不对，改到 X 号」): `date` = that day; replans the whole group from it.
- `pause` / `resume`: Stop all `cycle:care` reminders when she says to stop or turn it off; resume restarts them.
- `advance_scheduled`: Inside a triggered `cycle:care` run, call right before the gentle check-in to arm the next stage/snooze.
- `status`: Read the cycle profile, active stage and next check time.

One `cycle:care` reminder moved or deleted with schedule_task stays that way; no op plans it back. This tool plans every cycle reminder itself.

Results give `predictedStart` (still due if late), `upcomingStarts`, `overdueDays`; from a 美柚 prediction also fertile dates marked `estimated_by_rule`: 晃儿's estimate, shown in no app. A lookup naming an app gets only that app's dates (`estimatesLeftOut`); its screen is the answer.
