# 录制路书

用户在闲晃的副屏上亲手示范一遍，晃儿把这一遍记成路书草稿；之后在同一段对话里预览、route-v1 授权、分享。和「办成的任务记下的路线」（`RouteRecorder`）用同一种结构（`Route` / `RouteStep` / `Selector` / `Anchors`），分享走同一条脱敏、起名、判达成和上传的路（`RouteSharer`、`RouteShareFlow`），不另起数据格式。上游参考：Mika「教 Mika」的可见、可结束、离开即停这几条授权规则。

用户同意分享晃儿刚办成的任务时，沿用结果卡片的「分享成路书」，不调用 `record_route` 要求用户重做。工具说明明确区分这两种意图；正常预览、脱敏、用户授权和服务端审核仍然生效，没有提交成功或发布结果就不能声称已分享、已发布。

代码入口：

| 层 | 文件 | 做什么 |
|---|---|---|
| core | `core/.../general/RecordRoute.kt` | `record_route` 工具：认 App、拒敏感字、在对话里出确认卡片，确认后交给端口录 |
| core | `core/.../routebook/RouteRecordingPort.kt` | App 一侧要实现的端口和录制结果 `RecordingResult` |
| core | `core/.../routebook/RouteRecording.kt` | 目标 `RecordingBrief`、阶段 `RecordingPhase`、状态机 `RecordingMachine`、`RecordingSession` |
| core | `core/.../routebook/RecordingTape.kt` | 把录制中的操作（`RecordedInput`）记成 `RouteStep`；手势分类 |
| core | `core/.../routebook/RecordedRoute.kt` | 录完做成 `Route`、达成判定的材料、带 `source: "recorded"` 的草稿 |
| core | `core/.../routebook/BriefDialog.kt` | 按装着的 App 认 App 名（`BriefDialog.matchApp`）；`RecordedSkill`：把用户说的确认点写成待确认的个人技能草稿 |
| app | `app/.../task/TaskRun.kt` | `routeRecordingPort`：副屏上开 App、交给用户、交回即结束、做草稿、挂到这一轮 |
| app | `app/.../routebook/RecordedSkillOption.kt` | 结果卡片上默认不勾的「把确认点存成我的技能」：勾上起草、取消撤回 |
| app | `app/.../routebook/SecondScreenRecording.kt` | 一次录制在副屏上的那一段：触摸、无障碍事件、读屏、结束原因 |

## 流程

1. **入口**：侧栏「路书」大卡进路书页，「录制路书」一行（`RoutebookScreen` 的 `onRecord`）。点了新开一段真实的对话、回到对话页，替用户发出「我想录制一本路书」（`rec_kickoff`）。有任务在跑（并行关着）时只提示，不开。
3. **确认**：`record_route` 先认 App（认不出让模型再问）、查敏感字，然后经 `USER_PROMPT` 在对话里出一张确认卡片（`rec_confirm_card`）：要录的四项、「在闲晃的副屏上打开这个 App，你在副屏上自己操作」、输入不保存，以及「录制结束后点左上角『录完了』；录制是你亲手示范，晃儿不会接手；至少录 3 步」。选「开始录制」才往下走；选「再改改」或答别的，回到对话。
4. **录制**：端口在本任务的副屏上打开目标 App（`openApp`，第一次会接上手机、建副屏），打开亲手操作（`TaskRun.handControl`，对话页看到后把小窗拉满）。用户在小窗里的触摸先交给 `SecondScreenRecording.touch` 记，再注入副屏；副屏上的无障碍事件（输入、换页）交给它补输入和动作后的锚点。
   录制时 App 在接管屏上（`AgentDisplay.contentDisplayId`，dpi 比原屏多 1、能抢焦点），用户点输入框键盘直接弹出、字进副屏上的框；键盘 1.5 秒内没连上时兜底把 App 挪到主屏打字（提示「这个 App 需要在主屏打字…」），这期间不算离开 App（不记 `RecordingStop.AppLeft`），无障碍事件改从主屏读；点「录完了」时先挪回再结束录制。细节见 [architecture.md](architecture.md) 小画面一节「在小画面里亲手操作」。
5. **结束**：录制期间拉满的小窗左上角写「你在示范 · 已录 N 步」，旁边是「录完了」（`PipControl.Action.FinishRecording`，步数来自 `SecondScreenRecording.steps` → `TaskCenterState.recordingSteps`，和生成路书同一口径 `UiSteps`）；用户点「录完了」（`handControl(false)`）即录完。界面步数不到 `RoutebookRules.MIN_STEPS` 时先弹确认「才录了 N 步…现在结束不会生成」，默认继续录（0.6.11，用户反馈 XH4-003：原来按钮叫「交回」，用户以为是交给晃儿，一点就结束了）。录下的做成草稿（`RecordedRoute.build` → `RouteSharer` 脱敏、起名、`GoalJudge` 判达成，带 `source: "recorded"`），草稿放在内存里（`RoutebookUi.putRecorded`），`record_route` 把步数、到没到终点交回模型，模型在对话里说一两句。
6. **分享**：这一轮结束时（`TaskRun.settleOutcome`）把草稿的路线编号写进这一轮的 `shareRoute`，结果卡片下出现「录好了，分享成路书？」。之后和普通分享同一套 预览 → （第一次）route-v1 授权 → 提交，用的是这段对话真实的 conversationId / runId，所以分享状态记在这一轮上，「我分享的」也能对上；用户点「不了」或关掉弹层就不分享。

## 状态机（`RecordingMachine`）

```
Briefing ──confirm──▶ Ready ──start──▶ Recording ◀──resume── Paused
   ▲                    │                 │  ▲                  ▲
   └────reopenBrief─────┘                 │  └──pause───────────┘
                                          ├──lost(退到后台/无障碍关了/任务停下)──▶ Interrupted ──finish──▶ Finished
                                          └──finish(交回)──▶ Finished
```

- 目标没确认（没认出 App）不能开始：`StartRefusal.GoalNotConfirmed`。
- 开始要无障碍连着、副屏建好且闲晃在前台（画面在用户眼前）：否则 `StartRefusal.NoAccessibility` / `StartRefusal.NoScreen`。
- 只有 Recording 收事件（`RecordingMachine.collects`）。暂停在状态机里保留，这一版界面不提供暂停按钮。
- 闲晃退到后台（`AppForeground.visible` 变 false）、无障碍断开（`ScreenAccessibility.instance` 变 null）、任务被停下，立即进 Interrupted，不再记；停下前录到的照样收尾做草稿，到没到终点交给达成判定。不再有主屏上的「正在录制」浮层，也不再每秒查它：录制就在闲晃里的副屏画面上，左上角的「录完了」一直看得见。

## 记下什么

- 点一下：按点之前那一屏找控件（`RouteAnchors.elementAt`），存选择器和动作前锚点；认不出控件时只存 0–999 的位置。动作后的锚点等下一屏读到再补（`RouteAnchors.after`）。
- 滑一下：`phone_scroll` 加方向；开始时打开 App：`phone_launch_app`。
- 输入：来自副屏上的 `TYPE_VIEW_TEXT_CHANGED`，同一个框连着打合成一步，参数写成 `{n}`；打了又删光的这一步去掉。
- 长按记不下，只数一下（`skipped`）；超过步数上限（`MAX_ROUTE_STEPS`）后不再记（`truncated`）。
- 点了系统设置里的开关：另记设置名和拨之前、之后的样子（`RecordingSession.settings`），做草稿时交给达成判定核对开关最后是不是目标要的方向，拨反了不能分享（见[路书与技能](routebook-and-skills.md#系统设置开关照路书拨之前先问分享前核对方向)）。

## 隐私

- 输入的原文只在内存里（`RecordingTape.typedValues`），录完做草稿时用过即丢；会话、草稿里只有 `{n}`；锚点和控件名里夹着输入过的字的一律去掉。录制会话不落盘。
- 密码框（`isPassword`）或命中 `SensitiveFilter` 的输入记成空串并标 `secretInput`，这样的录制不能做成路书。`record_route` 的参数里像密码、验证码、卡号的字整次拒收。
- 付款这一步不记，口径同 `RouteRecorder`：示范里点过收银台上「确认支付 / 立即支付」一类按钮（`RouteRecorder.isPayButton`），整条录制不能做成路书。
- 只记录制用的那块副屏上的事件；主屏、闲晃自己的包上的一律丢掉，左上角「交回」本身不进路书。
- 做草稿和普通分享同一套（`RouteSharer.draft`、`RouteDraft`）：0.6.19.0 起上传原始控件树，输入过的字作为输入框的值（`DraftTarget` 的 `editable`、`value`，节点 `kind: input`）随树上传，本机先过 `Pii` 格式类遮盖，服务端整段遮盖、不入库（见[路书 v3](routebook-and-skills.md#路书-v3上传原始控件树服务端去隐私06190)）。
- 达成判定（`GoalJudge`）只拿目标、完成标志、最后几步和最后一屏的文字；最后一屏去掉输入框、密码框、输入过的字和敏感的字，不带截图。

## 和路书分享、技能的关系

- 上传体就是 `DraftBody`，`source: "recorded"`（`RecordedRoute.SOURCE`）；普通分享不写这个键。后端按它不按点数返点，只计贡献值和开路人积分（后端 ADR 0030），返回的 rebate 为 0。接口与普通分享相同（0.6.19.0 起 `PUT /routebook/drafts`）。
- 录制那一轮的分享入口、预览和授权说明里写「录制的路书不返点，会计入贡献值和开路人等级」（`rb_recorded_no_rebate`）；不给「以后自动分享」。录制的分享入口不受每天问几次的限制（是用户自己要录的）。0.7.0.1 起普通分享界面也不承诺返点，统一写计入贡献值、开路人等级与勋章（后端 ADR 0057）。
- 游戏这类只能按位置点的仍不做（0.6.19.0 起普通分享也不再提炼视觉路书）。
- 产出只进路书，不自动写技能（[路书与技能](routebook-and-skills.md#不做的事)）；用户在对话里主动要求时，晃儿照常可以用 `skill_save` 写。
- 录制时用户说的「停下确认的地方」是技能性质的内容，路书里用不上：说过的，录完在这一轮结果卡片的分享入口下面多一行默认不勾的「把确认点存成我的技能」（`rec_save_skill`）。勾上由 `RecordedSkill` 起草一份个人技能（只有目标、完成标志和停下确认的地方，不带录下的步骤和输入）放进技能页的「待确认」，用户收下才用；取消勾选撤回那份草稿。和分享与否无关；没说停下确认的地方不给这一行。
- 录制的路线（编号以 `recorded-` 开头）不进办成后记路线的那份分享底稿（`FileRouteStore`，开发者选项的回放也读它），只用来分享；这一轮也不再按运行记录另记路线。分享出去以后，它和别的路书一样经服务端下发、被参考（见[路书与技能](routebook-and-skills.md)）。

## 前台模式与跨任务（0.6.14 荣耀 S5）

- **前台模式下录制**：Agent 屏就是主屏（`AgentDisplay.foreground`，display 0），`openApp` 把目标 App 开在主屏上，闲晃理应退到后台。开录不再要求闲晃在前台（`RecordingStart.inFront`），闲晃在后台也不算 `RecordingStop.AppLeft`（`RecordingStart.watchesAppLeft`）。用户直接在主屏上示范：点按从主屏的 `TYPE_VIEW_CLICKED` 按控件中心记（`MainScreenTap`），输入照旧从 `TYPE_VIEW_TEXT_CHANGED` 记。以前一律报 `NoScreen cause=app_background`。
- **前台录制的胶囊（0.6.14 RC1 Play7T）**：录制中胶囊顶部是录制条「录制中 · 已录 N 步 | 不录了 | 录完了」（`CapsuleKind.Recording`，`CapsuleRun.recordingOnMain`），和对话小窗录制的说法一致，优先于前台亲手操作的接管条（`controllingMainScreen` → `CapsuleKind.HandedOver`「你来处理 / 处理好了」）。以前开录时 `handControl(true)` 让胶囊变成接管条，用户点「处理好了」就直接结束了录制、只录到 1 步。「录完了」步数不够时先在条上问一句（继续录 / 仍然结束，`CapsuleRecording.asksBeforeFinish`），同小窗 XH4-003。副屏录制和普通接管的胶囊不变（`CapsuleModelTest`）。
- **做不成路书时如实说明**：`RecordingResult.Rejected` 带 `cause`（`finished_by_user` 点了录完了、`app_left`、`accessibility_off`、`moved_to_main_for_typing`，见 `RecordingEnd`）和录到的 `steps`，提示词要求照实说步数和结束方式，不许说用户操作太快、跳了步骤或点早了。
- **跨任务后小窗照常转发、记步**：小窗转发的触摸带真实触屏的设备号（`TouchDevice`，同 `input tap`），设备号为 0 的注入有的系统页面不收（荣耀手机管家电池页）。点了之后最上面的窗口换了（跳进别的页面或任务）不再当成点了输入框、挪到主屏打字（`TypingOnMain.navigated`）；记着「挪到主屏打字」的任务其实不在主屏了就清掉（`TypingOnMain.stale`），以前这样会让之后小窗上的点一直不记步。设备测试 `TakeoverImeDeviceTest.s8`、`s9`。
- **录制中挪到主屏打字（0.6.14 荣耀 Play7T，Android 12）**：untrusted 虚拟屏上 `setDisplayImePolicy` 报 SecurityException，键盘弹不出，App 被挪到主屏打字。挪着的这段时间：主屏上的点按从 `TYPE_VIEW_CLICKED` 照常记步（`SecondScreenRecording.onMainNow`）；用户回到小窗按下就先把 App 挪回副屏（排在这一下投递之前，`TypingOnMain.returnsOnPipTouch`），这一下和之后的照常转发、记步；胶囊卡和对话里的暂停卡都给「做好了，交回」按钮（`CardCopy.handsBack`），点了挪回副屏、接着录。录不成时结果带 `cause=moved_to_main_for_typing`，提示词要求如实说明，不许归咎用户点「录完了」太早。小窗转发不看闲晃主窗口有没有焦点：按下时 `focusAndWait` 把焦点给接管屏再投递。以前挪到主屏后既不记步也没有交回按钮，小窗点了落在空屏上。设备测试 `TakeoverImeDeviceTest.s5c`。

## 已知限制

- 草稿只在内存里：App 进程被杀后，那一轮的分享入口点开会说路线不在了，只能重录。
- 只在副屏画面里操作（不挪到主屏）；截不到图的页面（支付、密码）在画面里是黑的，这类页面本来也不该录。
- 只记点、滑和输入；返回键、长按、多指手势、系统按键记不下（小窗里没有返回键）。
- 动作后的锚点靠下一次读屏补，动作太快时可能缺；缺的步骤回放时由模型看屏幕决定。
- 达成判定按最后一屏判，用户说的完成标志在最后一屏看不出来时，草稿标成没确认办成，分享后要别人验证才发布。
- 「把确认点存成我的技能」的选项只在内存里：App 进程被杀后这一行消失，已放进「待确认」的草稿还在。

## 录制对话的范围（0.6.11）

从「录制路书」入口开的对话，只有开头那几轮算录制（`RecordingKickoff.isRecordingConversation`），这几轮不给屏幕工具，系统提示词换成 `prompts/capabilities/recording-only.md`，如实告诉模型工具是故意不给的，不许说「手机没连上」。下面任一情况就退出录制，这一轮按普通任务做：之前录成过一次；之前有一轮被停下或没做成；kickoff 之后已经来回了 `MAX_FOLLOW_UPS`（2）轮。0.6.9～0.6.10 只看第一句，没录成就整段对话一直没有手机工具（用户反馈 XH2-006、XH3-002）。
