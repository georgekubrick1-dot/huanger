# 进程中断后的善后只告知一次

> 进程被杀或任务服务被销毁时，没告知过用户的运行恰好告知一次；对话里始终只有一轮；从不从中间续跑。

## 行为

- 两个时机：进程重启后 `HuangerApp.onCreate` 调 `RunRecovery.recover`；服务被销毁而进程还在时 `TaskService.onDestroy` 当场善后。两者撞上也只告知一次。
- 回复已存但没送达的补送一次（注明是恢复的）；送达状态不明的不重发，只提示「上次结果可能已送达」；没回复的发「运行中断」通知，并把对话里那一轮改成中断（附已确认进度）。
- 用户发出时就已落盘的进行中那一轮就地改成中断，原话、插话、来回都留着；不另补一轮。
- 「已告知」看送达账本里的提示记录，不另设字段。
- 不恢复等用户回答的任务，不放行上次排着的任务。

## 复现步骤

1. 发一个长任务，任务进行中在系统设置里强行停止闲晃。
2. 重开闲晃。
3. 期望：一条「运行中断，可在对话里重新发起」通知；对话里那一轮显示中断（不是两轮）；再杀一次重开不再提示。

## 边界条件

- 此刻还在跑的运行（`live`）不算中断。
- 已按记录编号、`interrupted:<运行>` 或运行账本编号记过一轮的不再补；还留着进行中的那条就去掉。
- 0.6.8 以前开始的运行没有进行中那条，才照旧补一轮。
- 通知文字短，进度只写进对话。
- 送达规则见 [结果送达与定时任务连续失败计数](delivery-and-failure-streak.md)。

## 对应测试

- `app/src/test/java/ai/xianhuang/agent/task/RunRecoveryTest.kt#appStartMarksUnfinishedRunsInterruptedAndTellsUser` — 启动善后。
- `app/src/test/java/ai/xianhuang/agent/task/RunRecoveryTest.kt#secondTriggerDoesNothing` — 第二次调用什么都不做。
- `app/src/test/java/ai/xianhuang/agent/task/RunRecoveryTest.kt#runInterruptedByServiceDestroyIsToldExactlyOnce` — 服务销毁只告知一次。
- `app/src/test/java/ai/xianhuang/agent/task/RunRecoveryTest.kt#redeliversSavedReplyOnlyOnce` — 补送只一次。
- `app/src/test/java/ai/xianhuang/agent/task/RunRecoveryTest.kt#liveRunsAreNotInterrupted` — 在跑的不动。
- `app/src/test/java/ai/xianhuang/agent/task/RunRecoveryTest.kt#runningTurnBecomesInterruptedInsteadOfSecondTurn` — 就地改、不出第二轮。
- `app/src/test/java/ai/xianhuang/agent/task/RunRecoveryTest.kt#leftoverRunningTurnIsDroppedWhenAlreadyWritten` — 已记过就去掉残留。
- `app/src/test/java/ai/xianhuang/agent/task/RunRecoveryTest.kt#interruptionIncludesPersistedProgressButNotificationStaysShort` — 进度进对话、通知短。

## 相关提交与 issue

- `0ece2ab81` 运行账本记详细记录编号，中断后按落盘事件补交代（移植 Mika 断点继续）。
- `7e580703f` 中断补记的一轮指向运行记录。
- `7fd6b6af9` 对话里的一轮发出时先落盘为进行中，结束与中断都改写同一条（之前会出两轮）。

## 改动前必读

- 改 `app/task/RunRecovery.kt`、`ConversationStore` 的 `startTurn` / `finishTurn` / `updateRunning`、`TaskService.onDestroy`、`HuangerApp.onCreate` 的恢复调用之前读这份。
- 数据层改动同时看 `AGENTS.md`「数据」一节：运行日志不等于可重放检查点。
- 知会：任务运行负责人、备份（`/records`）负责人。
