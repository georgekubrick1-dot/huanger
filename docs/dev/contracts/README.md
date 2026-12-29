# 行为合同

反复回归过的行为，每样一份合同：这个行为承诺什么、怎么复现、边界在哪、哪几个测试守着它、为什么会这样（相关提交和 issue）、改之前该先读谁。
**改下表「代码位置」里的代码之前，先读对应合同**；改了行为就在同一个提交里改合同和它引用的测试。

合同只写承诺和边界，不重复实现细节（实现以代码和 [architecture.md](../architecture.md) 为准）。新写一份照 [_template.md](_template.md)。

| 合同 | 代码位置（主要） |
| --- | --- |
| [锁屏暂停与自动恢复](lock-screen-pause.md) | `app/task/DeviceStateWatcher.kt`、`app/task/TaskGate.kt` |
| [任务被挪到主屏的暂停与挪回](task-moved-to-main.md) | `app/task/TaskGate.kt`、`app/task/MoveBack.kt`、`app/cap/phone/display/ScreenSwitch.kt`、`app/task/ComparisonHands.kt` |
| [接管暂停卡跟着谁走](takeover-pause-card.md) | `app/ui/TakeoverPause.kt`、`app/ui/CardLedger.kt` |
| [结果送达与定时任务连续失败计数](delivery-and-failure-streak.md) | `core/run/Outbox.kt`、`core/trigger/Triggers.kt`、`app/task/TaskService.kt` |
| [进程中断后的善后只告知一次](run-interruption-recovery.md) | `app/task/RunRecovery.kt`、`app/chat/ConversationStore.kt` |
| [定时计划开关判据](plan-toggle.md) | `core/trigger/Triggers.kt`、`app/ui/biz/ScheduledTasks.kt` |
| [沙箱重置与只读目录](sandbox-reset-readonly.md) | `app/cap/sandbox/RootfsInstaller.kt`、`core/workspace/WorkspaceFileGate.kt`、`core/cap/sandbox/RootfsExtractor.kt` |
| [胶囊展开收起的帧停兜底](capsule-overlay-frame-stall.md) | `app/capsule/CapsuleCardContent.kt` |
| [API Key 请求头校验](api-key-header.md) | `core/model/ApiKeyText.kt`、`app/ui/ModelSetupViewModel.kt` |
| [个人技能结果归属](skill-outcome-attribution.md) | `core/skills/SkillFollow.kt`、`app/task/RunLearning.kt` |
| [付款最后一步交给用户](payment-handoff.md) | `core/action/PaymentAuth.kt`、`core/action/DeferredPay.kt`、`core/action/PaymentAsk.kt` |
| [打电话：号码对得上才拨，同一号码只自动拨一次](phone-call-guard.md) | `core/action/CallGuard.kt`、`core/action/CallAsk.kt`、`core/action/ActionExecutor.kt` |
| [列表类答复交出前核对条目](list-answer-check.md) | `core/agent/ListAnswerGuard.kt`、`core/agent/AgentLoopAnswerGuards.kt`、`core/agent/TaskSpec.kt` |
| [看屏判分](run-judge.md) | `core/agent/RunJudge.kt`、`core/src/main/resources/prompts/roles/run_judge.md`、`core/src/main/resources/prompts/checks/closer-look.md` |
| [App 的提示条（Toast）写进动作结果](toast-in-result.md) | `app/cap/phone/a11y/ToastLog.kt`、`app/cap/phone/a11y/ScreenAccessibility.kt`、`core/uistate/ScreenSession.kt` |
| [提示词 sizes 金样](prompt-sizes-golden.md) | `core/src/main/resources/prompts/`、`core/src/test/resources/prompt-surface/sizes.txt` |

路径缩写同 [architecture.md](../architecture.md)：`core/…` = `core/src/main/kotlin/ai/xianhuang/agent/core/`，`app/…` = `app/src/main/java/ai/xianhuang/agent/`。

`ContractDocsTest` 检查每份合同有模板里的各节、「对应测试」里引用的 `测试文件#用例名` 真的存在；正文里的类名和路径另由 `DocsConsistencyTest` 检查。
