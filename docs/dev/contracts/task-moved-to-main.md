# 任务被挪到主屏的暂停与挪回

> App 被用户（或接管）挪到主屏时，晃儿不在用户手上的那份 App 上继续点；用户点「继续 / 交回」后把 App 挪回晃儿的屏再接着做，挪不回就照实说。

## 行为

- 任务在晃儿的虚拟屏上操作的 App，被挪到主屏最上面、且不在虚拟屏最上面时，认作「被挪走」：下一个改动屏幕的步骤之前停下，读当前屏一类的步骤（读屏、列元素、截图、描述、诊断）也停下（晃儿的屏这时是黑的，0.7.3.8 β；锁屏、助手掉线照旧不挡读屏），界面立即显示暂停（不等下一个工具）。
- 用户点「继续」后，先把 App 挪回晃儿的屏，挪成了才放行；挪不成就保持暂停并说明原因，不在用户手上那份 App 上操作。
- 挪回依次尝试：记下的任务号 → 按包名找主屏上的任务（用户从桌面重新打开的那份）并改认它 → App 已不在主屏时在晃儿屏上重开。还在主屏却挪不动时**不**另开一份。
- 接管、交回、拉到主屏、拉回副屏都只按任务号挪任务，不改密度、不冷启动 App，黑帧不等于要重开。
- 多屏比价时「拉到主屏」只停这一块屏的子任务，别的屏照常；同一时间只能拉一块；正在做的那一步做完才挪；交回后等挪回原屏才放子任务走，子任务先重新读屏。

## 复现步骤

1. 真机发一个操作 App 的任务（或多屏比价任务）。
2. 任务进行中，从最近任务把那个 App 拖到主屏 / 从桌面再点开同一个 App / 在小窗点「拉到主屏」。
3. 期望：任务显示暂停；点「继续」或「交回」后 App 回到晃儿屏，任务接着做。
4. 回归时的现象：一直报「没能把 App 挪回闲晃的屏幕」；交回后 App 被冷启动、状态丢失；多屏拉一块停了全部。

## 边界条件

- 「被挪走」的判据只看两块屏最上面的任务（`DeviceStateWatcher.isMovedAway`）：任务号无效（< 0）不算；查询失败这一轮跳过，不算挪走也不算挪回。
- 在发现挪走之后、关卡生效之前点的「继续」照样算数（不丢点击）；点过之后暂停卡不再挂着，到关卡时也不再显示一次，直接挪回（0.7.3.8 β）。
- 挪回失败的每一步原因写进运行记录（`move_back`），不对用户说成用户的错。
- 读不出任务列表时不放屏、不重开。
- 和「接管暂停卡」的显示是两件事：关卡管能不能动，卡片显示见 [接管暂停卡跟着谁走](takeover-pause-card.md)。
- 锁屏、助手掉线的暂停见 [锁屏暂停与自动恢复](lock-screen-pause.md)。

## 对应测试

- `app/src/test/java/ai/xianhuang/agent/task/TaskGateTest.kt#movedAwayMeansOnMainAndNotOnAgentDisplay` — 「挪走」的判据。
- `app/src/test/java/ai/xianhuang/agent/task/TaskGateTest.kt#movedAwayPausesUntilUserContinuesThenMovesBack` — 挪走后停到用户点继续、再挪回。
- `app/src/test/java/ai/xianhuang/agent/task/TaskGateTest.kt#failedMoveBackStaysPaused` — 挪不回保持暂停。
- `app/src/test/java/ai/xianhuang/agent/task/TaskGateTest.kt#continueTappedAfterMoveDetectedButBeforeGateCounts` — 不丢早点的「继续」。
- `app/src/test/java/ai/xianhuang/agent/task/TaskGateTest.kt#exposesPendingMoveForImmediateNotice` — 立即显示暂停。
- `app/src/test/java/ai/xianhuang/agent/task/TaskGateTest.kt#continueTappedBeforeTheGateDoesNotShowThePauseAgain` — 早点的「继续」之后不再显示暂停。
- `app/src/test/java/ai/xianhuang/agent/task/TaskGateTest.kt#readsWaitOnlyWhileMovedAway` — 读屏只在被挪走时停。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/ReadingStepGateTest.kt#readsPassTheGateMarkedAsReadsWhenTheHostAsks` — 读屏一类的步骤过关卡时带标记。
- `app/src/test/java/ai/xianhuang/agent/task/TaskGateTest.kt#shellAndMovedAwayOnlyCheckedForPhoneSteps` — 只拦手机步骤。
- `app/src/test/java/ai/xianhuang/agent/task/MoveBackTest.kt#userOpenedFromLauncherMovesTheNewTaskOnMainAndAdoptsIt` — 从桌面重开的那份挪回并改认。
- `app/src/test/java/ai/xianhuang/agent/task/MoveBackTest.kt#appGoneFromMainIsReopenedOnHuangerScreen` — 已划掉就在晃儿屏重开。
- `app/src/test/java/ai/xianhuang/agent/task/MoveBackTest.kt#stillOnMainButStuckNeverOpensASecondCopy` — 不开第二份。
- `app/src/test/java/ai/xianhuang/agent/cap/phone/display/ScreenSwitchTest.kt#pullToMainAndBackUseTheSameTaskId` — 拉到主屏 / 拉回同一个任务号。
- `app/src/test/java/ai/xianhuang/agent/cap/phone/display/ScreenSwitchTest.kt#blackFramesNeverMeanReopeningTheApp` — 黑帧不重开。
- `app/src/test/java/ai/xianhuang/agent/task/ComparisonGrabTest.kt#拉到主屏只暂停这一屏_别的屏照常` — 多屏只停一块。
- `app/src/test/java/ai/xianhuang/agent/task/ComparisonGrabTest.kt#交回后等挪回原屏才继续_等过的要重新读屏` — 挪回才放行、重新读屏。
- `app/src/test/java/ai/xianhuang/agent/task/ComparisonGrabTest.kt#正在做的一步做完才挪_不在动作做一半时拉走` — 不在动作中途拉走。
- 只能真机验：各 ROM 的 `moveTask` 是否成功、挪回后首帧是否到。

## 相关提交与 issue

- `028487c97` 换屏不重开：只按任务号挪任务（0.6.18 真机：交回后 App 被冷启动）。
- `8705f3553` 交回挪不动时按包名找用户从桌面打开的任务（0.6.18.4 真机反馈）。
- `27c862af5`、`dbd8a042d`、`48475b0b7` 多屏拉到主屏只停这一屏、一次一块、挪回再继续（XIAN-451）。

## 改动前必读

- 改 `app/task/TaskGate.kt`、`app/task/MoveBack.kt`、`app/cap/phone/display/ScreenSwitch.kt`、`app/task/ComparisonHands.kt`、`DeviceStateWatcher.taskMovedAway` 之前读这份。
- 知会：手机能力 / 虚拟屏负责人；多屏比价相关改动知会比价模块负责人。
