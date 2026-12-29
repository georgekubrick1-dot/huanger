# 锁屏暂停与自动恢复

> 手机锁着时，要动屏幕的步骤停下等；用户一解锁，任务自己接着做，不需要再点什么。

## 行为

- 主屏熄屏，或设备被 PIN / 图案 / 密码锁着时，下一个会改动屏幕的步骤停在「等你解锁手机」；不碰屏幕的步骤（模型推理、读记录）照常。
- 用户亮屏解锁后，任务**自己**继续，不需要点「继续」，也不依赖系统一定发出 `SCREEN_ON` / `USER_PRESENT` 广播。
- 只有滑动解锁（无凭据）的锁屏不算「锁着」：任务可以自己滑开。
- 没有人在看锁屏状态时不轮询（不白耗电）。

## 复现步骤

1. 真机（重点：HyperOS / MIUI、部分国产 ROM），设了锁屏密码。
2. 发一个要操作 App 的任务，任务开始操作后按电源键锁屏。
3. 期望：任务停在「等你解锁手机」；亮屏解锁后 1 秒内（`DeviceStateWatcher.POLL_MS` 量级）任务自己继续。
4. 回归时的现象：解锁后任务一直停在「等你解锁手机」，只能取消重来。

## 边界条件

- **判据是 `deviceLocked`（`KeyguardManager.isDeviceLocked`）加 `interactive`，不是 `keyguardLocked`。** 部分 ROM 解锁后 `isKeyguardLocked` 仍报 true（#590）；还有的 ROM 锁屏界面先退下、设备解锁状态后变（#627）。`LockState.Reading.locked` = 熄屏 或 deviceLocked，判定和轮询都只看它；`keyguardLocked` 只留着排查用。
- **锁着就轮询，熄屏也算锁着。** 部分 ROM 会漏发亮屏 / 解锁广播（#638），只等广播会永远卡住。订阅刚开始先重读一次，别让停更的旧值多活一个周期。
- 没有订阅者时不读（`noReadsWithoutSubscribers`）。
- **后台屏跟着主屏一起灭的机型按主屏算。** 三星 S23（安卓 16）的后台屏带 `OWN_DISPLAY_GROUP` 标记，实际仍在 0 号显示组，主屏一熄它也进 OFF / DOZE，读屏和点按都落空。`OffMainDisplay.wentOutWithMain` 看两块屏此刻的显示状态；锁着且后台屏暗了时，已经接上后台屏的任务连读屏类步骤也等解锁（`TaskGate.passMovedAway` 的 `dark`）。红米 13r、vivo 的后台屏熄屏后仍亮，不受影响。
- 锁屏暂停与「任务被挪到主屏」「助手掉线」是同一道关卡 `TaskGate` 里的不同原因：锁屏这一种自己恢复，另两种要用户点「继续」。见 [任务被挪到主屏的暂停与挪回](task-moved-to-main.md)。
- 不做：替用户输入锁屏密码（设备解锁凭据另有 `DeviceAccess` 一套，有自己的测试）。

## 对应测试

- `app/src/test/java/ai/xianhuang/agent/task/LockStateTest.kt#unlockSeenWithoutAnotherBroadcast` — 解锁时广播只来一次、之后读数才变，仍能看到解锁。
- `app/src/test/java/ai/xianhuang/agent/task/LockStateTest.kt#screenOnAndUnlockSeenWithoutAnyBroadcast` — 一条广播都没有（#638）也能看到亮屏解锁。
- `app/src/test/java/ai/xianhuang/agent/task/LockStateTest.kt#unlockSeenWhenKeyguardClearsBeforeDevice` — 锁屏界面先退、设备后解锁时不提前停轮询（#627）。
- `app/src/test/java/ai/xianhuang/agent/task/LockStateTest.kt#staleLockedHealsOnSubscribe` — 订阅时重读，旧的「锁着」不残留。
- `app/src/test/java/ai/xianhuang/agent/task/LockStateTest.kt#noReadsWithoutSubscribers` — 没人看时不读。
- `app/src/test/java/ai/xianhuang/agent/task/TaskGateTest.kt#nonInteractiveWaitsForUnlockThenResumesByItself` — 关卡在锁屏时等、解锁后自己放行。
- `app/src/test/java/ai/xianhuang/agent/task/TaskGateTest.kt#backgroundDisplayThatWentOutWithTheMainScreenWaitsForUnlock`、`#readsWaitForUnlockWhenTheBackgroundDisplayWentDark` — 后台屏跟着主屏灭了时等解锁。
- 只能真机验：各 ROM 上 `isDeviceLocked` 与广播的实际时序。

## 相关提交与 issue

- `fdfb51fd7` 锁屏判定改用 isDeviceLocked（上游 #590）— HyperOS 解锁后 `isKeyguardLocked` 仍为 true，任务卡在等解锁。
- `d15e705ca` 锁屏轮询改看 deviceLocked（上游 #627）— 锁屏界面先退、设备未解锁时提前停了轮询。
- `1ebaff04f` 锁屏期间（含熄屏）持续轮询重读（上游 #638）— ROM 漏发亮屏 / 解锁广播时卡死。
- 同一行为三次回归，每次都是「换了判据或只靠广播」。

## 改动前必读

- 改 `app/task/DeviceStateWatcher.kt`（`LockState`）、`app/task/TaskGate.kt`、`TaskRun` 里装 `TaskGate` 的那段之前读这份。
- 换判据（尤其想改回 `keyguardLocked` 或去掉轮询）前，要有至少一台 HyperOS 和一台原生系统的真机结果。
- 知会：任务运行（task 包）负责人、做过锁屏真机回归的测试同学。
