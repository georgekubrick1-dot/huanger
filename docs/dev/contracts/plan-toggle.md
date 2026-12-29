# 定时计划开关判据

> 计划页的开关能不能拨，和引擎实际能不能启用用同一个判据：开着的总能停；停着的看这一时段跑过没有。

## 行为

- 开着的计划，开关总能拨到关。
- 停着的计划，这一时段（下次触发时刻）还没跑过就能重新打开。
- 一次性计划这一时段已经跑过的不能再开（要再跑得改时间或「立即执行」）。
- 手动「立即执行」只记在别的时段，不占用计划自己的时段：一次性计划手动跑过之后仍能重新打开。
- 循环计划跑完一次后时段前进，始终能拨。
- 原生计划页和 RN 计划页给出的 `canToggle` 一致。

## 复现步骤

1. 建一个明天 9 点的一次性计划，先关掉。
2. 在计划详情里点「立即执行」，等它跑完。
3. 期望：开关仍可点，打开后明天 9 点照样触发；回归时开关灰掉、无法再启用。

## 边界条件

- 判据只有一处：`TriggerDefinition.canToggle`（`core/trigger/Triggers.kt`），内部是 `slotTaken`，和 `TriggerEngine` 认领时段用的一致。界面层（`ScheduleCopy.canToggle`、RN 的 `canToggle` 字段）只转调，不另写规则。
- 曾经的界面规则「循环的、或从没跑过的才能拨」看的是最近一次运行，不是时段，手动执行会误占。
- 不在这里管「最多开几个计划」的限额（`ScheduleAdmin.enabledCount`）。

## 对应测试

- `core/src/test/kotlin/ai/xianhuang/agent/core/trigger/TriggerToggleTest.kt#manualRunDoesNotBlockResumingAOneShot` — 手动执行后仍能重开（#614）。
- `core/src/test/kotlin/ai/xianhuang/agent/core/trigger/TriggerToggleTest.kt#aOneShotThatUsedItsOwnSlotCannotBeResumed` — 自己时段跑过的一次性不能重开。
- `core/src/test/kotlin/ai/xianhuang/agent/core/trigger/TriggerToggleTest.kt#enabledPlansCanAlwaysBePaused` — 开着的总能停。
- `core/src/test/kotlin/ai/xianhuang/agent/core/trigger/TriggerToggleTest.kt#repeatingPlansStayToggleable` — 循环计划始终能拨。
- `app/src/test/java/ai/xianhuang/agent/ui/biz/ScheduleCopyTest.kt#finishedOneShotCannotBeTurnedBackOn` — 界面层转调的结果与引擎一致。
- 待补：RN 计划页拿到的 `canToggle` 字段（`RnPlans`）没有单测。

## 相关提交与 issue

- `5c3a69ab3` 计划开关与引擎同一判据，一次性计划手动运行后仍可重新启用（上游 #614）。

## 改动前必读

- 改 `core/trigger/Triggers.kt` 的 `slotTaken` / `canToggle` / 认领时段逻辑、`app/ui/biz/ScheduledTasks.kt`、`app/ui/biz/RnPlans.kt`、RN 计划页之前读这份。
- 知会：定时任务负责人、RN 计划页负责人。
