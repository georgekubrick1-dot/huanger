# 结果送达与定时任务连续失败计数

> 结果、提问、通知先记下再发，同一个送达只送一次，发到一半不明的不自动重发；定时任务连着失败到 3 次起，通知标题写明连续失败了几次。

## 行为

- 送达经 `Outbox`：先记 Pending，再 Attempting，结束为 Delivered / Failed / Uncertain。同一个送达编号只送一次。
- 发到一半结果不明（进程被杀、渠道没回）标 Uncertain，**不**自动重发；进程重启后由善后提示「上次结果可能已送达」（见 [进程中断后的善后只告知一次](run-interruption-recovery.md)）。
- 记录落盘在 `outbox-v3.json`，Attempting 状态跨重启保留身份；先写盘再改内存，写盘失败时内存仍和盘上一致。
- 账本只留最近 500 条有结果（Delivered / Failed / Uncertain）的记录（`LEDGER_MAX_ENDED`，运行账本、子任务账本同一个上限），Pending / Attempting 一律保留。还没了结（不是 Ended）的运行善后要查的结果与提示记录（`RunRecovery.receiptsToKeep`）裁剪时也留着，免得重启后把结果不明的旧结果再发一遍。
- 定时任务这一次没成时，按这个计划自己的记录往前数紧挨着的失败：连上这次到了 `TaskService.FAILURE_STREAK_NOTICE`（3）次及以上，通知标题写「连续失败 N 次」并提示去暂停或修改。
- 定时任务可设最长运行时间（默认不限制），超时按失败（`FailKind.TimeLimit`）收尾，同样计入连续失败。

## 复现步骤

1. 建一个每分钟跑一次、注定失败的定时任务（例如打开一个没装的 App）。
2. 等它跑三次。
3. 期望：第三次的通知标题写明连续失败 3 次；中间有一次成功后重新从 1 数。
4. 送达：任务出结果的瞬间杀进程，重开后只看到一次「可能已送达」提示，不会收到两份结果。

## 边界条件

- 往前数时：条件没满足而跳过（Skipped）的、还没出结果的不算数也不打断；送达过（Delivered）或结果不明（Unknown）就停。
- 只数同一个计划、只数这一次之前的时段；认不出当前时段为 0。
- 查不到记录按没有连续失败算，不因此不发通知。
- 成功、用户取消不出连续失败标题。
- 渠道规则：付款确认只能在能确认的渠道上做（`Channel.confirms`）；渠道会话已死不发。

## 对应测试

- `core/src/test/kotlin/ai/xianhuang/agent/core/run/ChannelOutboxTest.kt#uncertainSendIsNeverBlindlyRetried` — 不明不重发。
- `core/src/test/kotlin/ai/xianhuang/agent/core/run/ChannelOutboxTest.kt#askReplyConfirmAndResultRoundTrip` — 提问、回答、确认、结果走一圈。
- `core/src/test/kotlin/ai/xianhuang/agent/core/run/ChannelOutboxTest.kt#deadSessionIsNotSentTo` — 死会话不发。
- `app/src/test/java/ai/xianhuang/agent/task/FileOutboxStoreTest.kt#attemptingDeliverySurvivesRestartWithoutLosingItsIdentity` — 重启后身份不丢。
- `app/src/test/java/ai/xianhuang/agent/task/FileOutboxStoreTest.kt#endedDeliveriesAreTrimmedToTheMostRecentWhileUnfinishedOnesStay` — 只裁有结果的。
- `app/src/test/java/ai/xianhuang/agent/task/FileOutboxStoreTest.kt#failedWriteLeavesMemoryAsOnDisk` — 写盘失败内存不变。
- `app/src/test/java/ai/xianhuang/agent/task/RunRecoveryTest.kt#trimmedOutboxDoesNotMakeAnUncertainResultSendAgain` — 裁剪不让不明结果重发。
- `core/src/test/kotlin/ai/xianhuang/agent/core/trigger/FailureStreakTest.kt#countsFailuresRightBeforeThisOne` — 跳过的不打断。
- `core/src/test/kotlin/ai/xianhuang/agent/core/trigger/FailureStreakTest.kt#successOrUnknownResultEndsTheStreak` — 成功或不明就停。
- `core/src/test/kotlin/ai/xianhuang/agent/core/trigger/FailureStreakTest.kt#onlyThisPlanAndOnlyEarlierRuns` — 只数本计划、只数之前。
- `app/src/test/java/ai/xianhuang/agent/settings/FeatureFlagsTriggerRunTest.kt#defaultsToNoLimitAndKeepsOnlyKnownChoices` — 最长运行时间默认不限。
- 待补：`TaskService` 里「≥3 次才换标题、成功和取消不换」没有单测（逻辑在 `failureStreak` 私有方法里）；超时转 `FailKind.TimeLimit` 没有单测。

## 相关提交与 issue

- `f385267a7` 定时任务可设最长运行时间，连续失败 3 次起通知写明次数（上游 #659）。
- 移植 Mika 3661afee5：送达账本、子任务账本只保留最近的已结束记录。
- 移植 Mika #1222：送达账本裁剪时留着未了结运行善后要查的回执。
- Outbox 的 Uncertain 不重发规则来自 0.3.8 初始导入，之后 `7fd6b6af9` 让善后与对话轮次对齐。

## 改动前必读

- 改 `core/run/Outbox.kt`、`app/task/FileOutboxStore.kt`、`app/task/LocalChannel.kt`、`core/trigger/Triggers.kt` 里的 `failureStreakBefore`、`TaskService` 的结果通知之前读这份。
- 知会：任务运行（task 包）负责人、定时任务负责人。
