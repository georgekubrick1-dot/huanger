# 安排与对话的关系

0.6.17 起，一条安排到点之后在哪里执行、发什么通知、点通知跳到哪里，统一由纯函数 `PlanRouting.route`（`core/src/main/kotlin/ai/xianhuang/agent/core/trigger/PlanRouting.kt`）决定。到点触发、立即执行、条件计划满足后派发动作、进程重启后补送，所有入口都调用它（`TriggerRuntime.dispatch`），不再各自判断。规则和边界情况的单测在 `PlanRoutingTest`。

## 规则表

| | 一次性 | 周期性（每天、每周、每 N 分钟） |
| --- | --- | --- |
| **不跑任务**（只发提醒文字，不扣点数） | 只发晃儿通知：进晃儿通知列表，有权限时同时弹出系统通知。不开对话，也不往任何对话里插消息。点通知回到建这条提醒的那条消息并定位 | 同左 |
| **跑任务**（会扣点数） | **在原对话里执行**，例如外卖、快递、订单跟进，或「明早 8 点帮我查下航班」。跑完发系统通知，点通知定位到原对话里这一次执行 | **每次新开一个对话**，标题为「安排名 · 日期」，原对话不插任何消息。跑完发系统通知，点通知打开这个新对话。安排详情里会列出它历次生成的对话 |

绑在原对话里一件进行中事情上的跟进（`TriggerDefinition.group` 不为空，例如外卖的 `delivery:…`），即使设了间隔，也按一次性的短期跟进处理，留在原对话里执行。

## 判断依据

| 维度 | 看哪个字段 | 取值 |
| --- | --- | --- |
| 要不要跑任务（会不会扣点数） | `TriggerDefinition.reminderText` | 不为空：只是提醒文字（`PlanRouting.Work.Reminder`）；为空：要跑任务（`Work.Task`） |
| 一次性还是周期性 | `TriggerDefinition.intervalMs`、`TriggerDefinition.calendarTime` | 任意一个不为空就是周期性（`Cadence.Recurring`），否则是一次性 |
| 是否绑在原对话的进行中任务上 | `TriggerDefinition.group` | 不为空就绑定，按短期跟进处理 |
| 原对话还在不在 | `ConversationStore` 里这个对话还有内容 | 到点那一刻由 `TriggerRuntime.facts` 查询 |
| 点数是否用完 | `/me` 的 points：`enforced` 为真，并且 `remaining` 和 `weeklyRemaining` 都 ≤ 0 | 只有确定用完才算；不确定时照常执行，后端会拒绝并说明 |

到点时按安排**当时的定义**判断。用户把一次性改成周期性，下一次就新开对话；改回一次性，就回到原对话执行。把任务改成提醒文字后，到点只发通知。

## 边界情况

| 情况 | 处理 |
| --- | --- |
| 「每天提醒我喝水」 | 只有提醒文字，属于不跑任务：只发晃儿通知，不开对话 |
| 一次性任务的原对话已被删除 | 改为新开一个对话执行（`NewWhy.OriginDeleted`），点通知打开这个新对话 |
| 提醒的原对话已被删除 | 只发晃儿通知，点通知打开安排页「重复的」（`Target.PlanDetail`） |
| 跑到一半需要用户处理 | 用「需要你」频道（`CHANNEL_ATTENTION`），点通知打开正在执行的那个对话（周期任务就是新开的那个） |
| 没有通知权限 | 不跑任务的通知只进晃儿通知列表；跑任务的结果本来就在对话里（`PlanRouting.delivery`） |
| 点数不足 | 只发通知说明没有执行（`Route.OutOfPoints`），不开空对话、不插消息；这一次记为失败，可以在晃儿通知列表里找到 |
| 条件计划 | 只读检查在原对话的编号下进行（不记轮次、不插消息），条件满足后派发的动作照上表执行；周期性条件计划的检查失败时也不往原对话写 |
| 同一时段重复派发、进程重启 | 新开的对话按时段（`TriggerWindow.key`）只开一次；晃儿通知按时段只记一次 |
| 周期任务启动失败或结果不明 | 写进这一次新开的对话；还没来得及开对话就只发通知，点通知打开安排页 |

## 点通知跳到哪里

`PlanRouting.Target` 是唯一的跳转目标，系统通知和晃儿通知列表共用（`TriggerRuntime.targetIntent`）：

| 目标 | Intent |
| --- | --- |
| `OriginMessage(threadId, runKey)`：回到原对话的那一轮 | `MainActivity.EXTRA_OPEN_CONVERSATION` = threadId，`MainActivity.EXTRA_FOCUS_RUN` = runKey。提醒使用建它那一轮的 `originRun`；一次性任务使用这一次执行的 `TaskRun.key`（`Delivery.Result.focusRun`）。定位和闪烁由 feat/0617-plan-jump-filter 实现 |
| `Conversation(threadId)`：打开新开的对话 | 只带 `EXTRA_OPEN_CONVERSATION` |
| `PlanDetail(triggerId)`：没有来源对话时 | `EXTRA_OPEN_BIZ` = `schedules`，打开安排页「重复的」 |

通知频道：成功和失败用任务结果频道（`TaskService.CHANNEL_RESULT`），需要用户处理时用「需要你」频道（`CHANNEL_ATTENTION`）。两个频道都是 `IMPORTANCE_HIGH`，有权限时以悬浮方式弹出（`PlanRouting.channel`）。不跑任务的纯提醒（第 1 类）走 release-0.6.17 已合入的「安排提醒」频道（`CHANNEL_AGENDA` = `agenda_reminder`，悬浮开关由 `AgendaHeadsUp` 管）；点数不足的通知走任务结果频道。

## 和晃儿通知列表的关系

- 不进任何对话的通知（提醒文字、因点数不足没有执行）记在 `PlanLedger`（`files/plan-notices.json`，按时段去重），晃儿通知列表从这里读取：Compose 页面用 `ReminderFeed.merge` 的 `notices`，RN 页面用桥接方法 `getDeliveredReminders`（`RnReminders`，多了 `originRun` 字段）。`threadId` 为空表示原对话已删除，点击后打开安排页。
- 跑任务的结果在它所在的对话里，不进晃儿通知列表。
- 0.6.17 之前写进对话的提醒轮次（`runId = reminder:…`）仍然可以通过 `RnReminders.fromTurns` 读回来，旧记录不会丢失。

## 新开的对话从哪里来

新开的对话记在 `PlanLedger`（`files/plan-chats.json`，`PlanChat`：对话、来源 triggerId、时段、标题），每条安排保留最近 `PlanChats.MAX_KEEP` 条。安排页的操作面板（Compose 的 `app/src/main/java/ai/xianhuang/agent/ui/biz/ScheduledTasks.kt`，RN 的 `rn/src/pages/plan/PlanPage.tsx`）列出最近几次生成的对话，点击即可打开；删除安排时会同时删除这些来源记录，对话本身保留。
