# 决策模型（System One）

晃儿干活时有很多「是不是 / 选哪个」的判断：这一屏是不是目标页、该走哪条渠道、路书这一步对不对得上。以前这些都让大模型写一段回复再解析，慢、贵，结论还要防它写跑题。决策模型是专做这件事的一层：**只在给定的选项里选、给出每个选项的概率，不生成文字**。它不替代大模型办事，只接手闭集判断；没把握或出错时一律回落到大模型。

取舍原因（为什么用百炼、为什么先影子再启用）见 [ADR 0011](../decisions/0011-引入决策模型中间层.md)。

## 代码在哪

| 位置 | 内容 |
| --- | --- |
| `core/.../decision/DecisionModel.kt` | 接口 `DecisionModel`，问题 `DecisionQuestion`（选择 / 是否 / 打分），回答 `DecisionAnswer`，结果 `DecisionResult` |
| `core/.../decision/HttpDecisionModel.kt` | 后端客户端：读超时 3 秒、不重试，后端说没开后本进程不再请求 |
| `core/.../decision/DecisionPolicy.kt` | 三档模式 `DecisionMode` 与「有把握」的门槛，集中一处 |
| `core/.../decision/Decider.kt` | 调用方用的入口：按策略问、出错回落、记运行记录 |
| `core/.../decision/DecisionPrompts.kt` | 读 `core/src/main/resources/prompts/decision/` 下的问题文字,拼 state 写法的请求材料 |
| `core/.../decision/ClosedJudgment.kt` | 闭集判断接决策模型的统一做法(三档、限时、回落、影子不阻塞) |
| `core/src/testFixtures/.../decision/FakeDecisionModel.kt` | 测试替身（core、app 的测试都能用） |
| `app/.../account/DecisionAccess.kt` | 这次运行用不用、每个场景用哪一档（上限 `DecisionCap` 经账号与后端状态收窄）；「跟着后端」的判断；进程里那一份客户端 |

## 后端契约

接口在后端仓库，以那边为准；这里是 App 对接的样子。

- `POST <晃儿根地址>/v1/huanger/decision`，带晃儿业务令牌（和官方模型 `/v1/huanger/llm` 同一个，经 `HuangerAccount.http` 的拦截器加上，401 时串行刷新）。
- 请求 `{state, questions, role}`：
  - `state` 是判断依据（JSON，屏幕文字摘要等）；
  - `questions` 的键是问题 id，值是三种之一——选择 `{type: "choice", instructions, criteria: {选项名: 描述}}`、是否 `{type: "noul", instructions, criteria?: {true: …, false: …}}`、打分 `{type: "score", instructions, criteria: [低→高各级描述]}`；
  - `role` 是调用场景（后端按它统计、选模型）。
- 回复 `{model, request_id, answers: {id: {type, choice?, noul?, score?, probabilities: {键: 概率}, confidence?}}, usage: {input_tokens}, latency_ms}`。每个问的 id 都要有回答、类型对得上、选项在给定的里面，否则算解析失败。
- 功能没开：404 且错误码 `decision_disabled`。App 记下后本进程内 `available` 为假、不再请求，直到重启。
- `GET <晃儿根地址>/v1/huanger/decision/status` → `{enabled, model, mode?, roles?}`。App 启动、登录、切回官方模型后各取一次，存在本机；没取到过（老后端、断网）按「可能开着」处理（正式包默认的「跟着后端」例外：没取到过就是关，见「正式包默认」）。`mode` / `roles` 是 0.6.12 起的按场景开关，见下节。

出错都映射成 `ModelError`（和官方模型同一套：401 是登录失效、429 限流、5xx 服务端出错、网关的使用规则拒绝照原话）；超时、断网是网络错误；功能没开是「用不了这个模型」。`Decider` 把这些都吞掉、记一条带错误码的事件，调用方拿到 null 就回落到大模型。协程取消照常抛出。

## 三档模式

开发者选项 ›「决策模型」，存在 `FeatureFlags.decisionModel`：

| 档 | 行为 |
| --- | --- |
| 关 | 不调用 |
| 影子 | 照常让大模型判断、按大模型的结论走；同时问一次决策模型，两边结论都记进运行记录，用来算一致率。Dev 包（`-PdevInstall`）默认 |
| 启用 | 决策模型有把握时直接用它的结论，省掉这次大模型调用；没把握或出错时问大模型 |

实际用不用还要过 `DecisionAccess`（`policyFor`）：只有登录了、用晃儿官方模型、后端没说关时才按上面这档；用自己的模型（没有这个后端）、没登录、后端关着时一律是关。用自己的模型时开发者选项里不显示这一组。评测可经 `EvalHooks` 的 `decisionMode` / `decisionModel` 覆盖。

### 正式包默认：跟着后端（0.7.3.5）

开发者选项这一档是每个场景的上限（`FeatureFlags.decisionCap()`，任务运行用它）。没手动设过时的默认按包分：

| 包 | 上限 | 每个场景实际的档 |
| --- | --- | --- |
| Dev 包（`-PdevInstall`） | 影子 | 后端下发的档与影子取较低的；状态没取到、老后端没下发 `roles` 时都按影子（和以前一样） |
| 正式包（其余的包） | 启用，**跟着后端** | 后端给这个场景明确下发的档（off / shadow / on）；拿不准就是关 |
| 手动设过开发者选项（任何包，包括选了关）、评测钩子 `decisionMode` | 选的那一档 | 后端下发的档与它取较低的；状态没取到时按「可能开着」（和以前一样） |

0.7.3.5 之前正式包的默认上限是关，后端怎么配都不调用。现在正式包（开发者选项页只有 debug / perf 包有，正式包用户改不了这一档）的各个场景都由后端的 `decision.roles` 决定（0.7.3.6 起 App 只认 `message_route`、`topic_shift`，见「已删的场景」），开关一个场景只改后端配置、不用再发 App：

| 后端给这个场景下发的 | 正式包实际 |
| --- | --- |
| `on` | 启用 |
| `shadow` | 影子 |
| `off`、认不出的写法 | 关 |
| 没列这个场景（后端名单还没加）、没下发 `roles`（老后端） | 关，不拿整体档 `mode` 顶替 |

跟着后端的这一档没有人选过，**拿不准就是关、不发决策请求**（`DecisionAccess.followed`，单测 `BackendLedDecisionTest`），对每个场景都一样：

- 后端状态还没取到（刚装好、断网、老后端没有 status 接口）：关。这和人选的档不同——那边没取到时按「可能开着」。
- 存着的状态不是这个版本、这个账号自己取到的（升级前存下的、别的账号留下的）：当没取到，关（`HuangerAccount.decisionStatusFetchedHere`）。所以升级到新版本后，头一次取到状态之前每个场景都是关，旧缓存里的档不会带过来。
- 后端没下发 `roles`（老后端），或 `roles` 里没有这个场景：关。
- 后端 `enabled` 为 false、没登录、用自己的模型：关。
- 账号不在灰度比例里：后端把所有场景下发成 off，自然是关。

生效时机：App 启动、登录或切回官方模型时取一次状态，后端改了某个场景的档（开或关）要到那时才生效；要立刻全部停掉用 `decision.enabled`（下一次决策请求收到 `decision_disabled`，本进程不再请求）。

### 按场景开关（0.6.12）

后端 status 可以按场景下发档位，例如 `{"enabled":true,"model":"…","mode":"shadow","roles":{"message_route":"on","topic_shift":"off"}}`。每个场景实际的档是 `DecisionPolicy.modeFor(role)`：

- 后端没下发 `roles`（老后端）：所有场景都用上面这一档，和 0.6.11 一样。
- 下发了：列出的场景用列出的档，没列的用 `mode`（没下发或认不出为关）；再和开发者选项的选择取较低一档——开发者选项是上限。
- 正式包没手动设过开发者选项时（0.7.3.5）跟着后端：每个场景只认后端给它明确列出的档——没下发 `roles`、没列它、状态没取到都是关（上面两条「老后端都用这一档」「没列的用 `mode`」对它不适用）。见「正式包默认」。
- App 只认 `DecisionPolicy.KNOWN_ROLES` 里的场景（`message_route`、`topic_shift`）；不认识的场景、认不出的档一律当关。新加场景要在那里登记。`steer_relation` 已在 0.6.12 删除，`intent_gate`、`playway_match`、`lushu_pick`、`message_react`、`soft_replay` 在 0.7.3.6 删除（见「已删的场景」）。
- 所有场景都是关时这次运行不建决策模型客户端（`DecisionAccess.forRun`）。
- `Decider.activeFor(role)` / `ClosedJudgment.judge` 都按场景的档；运行记录里 `RunEvent.Decision.mode` 是这个场景的实际档。
- 后端默认所有场景下发 `shadow`（运行开关 `decision.roles` 没保存过时的默认值）；`decision_disabled` 让整个进程停用的逻辑不变。0.7.3.5 起正式包跟着后端，这个默认值和后端名单里新加的场景会直接在正式包生效：不想开的场景要在 `decision.roles` 里明确配成 off。

## 有把握的门槛

都在 `DecisionPolicy`，调用方不另写阈值：

- 选择题：最高概率（后端给了 `confidence` 就用它）≥ 0.75，**且**第一与第二的概率差（`DecisionAnswer.margin`）≥ 0.3；
- 是否题：「是」的概率 ≥ 0.85 或 ≤ 0.15；
- 打分题：最高那一级的概率 ≥ 0.75；
- 一次问几个问题、要一起成立时用 `adoptAll`：每个都有把握才采用。

- 按调用场景另定选择题门槛：`DecisionPolicy.roleChoice`（`DecisionPolicy.ChoiceThreshold`），调用方经 `Decider.ask` 的 `role` 自动按它判；当前默认表为空，所有保留场景走统一门槛。

门槛按影子模式的统计再调；改了在这里和代码里同时改。

## 给其他功能用：注入点

`TaskRun` 组装 `AgentLoop` 时经 `DecisionAccess.forRun` 拿到决策模型（或 null）与策略，传给 `AgentLoop` 的 `decisionModel`、`decisionPolicy`。功能代码只用 `AgentLoop.decider`（一个 `Decider`）：

```kotlin
val c = agent.decider.ask("message_route", state, mapOf("route" to DecisionPrompts.choice("message_route")))
if (c != null && c.adopt) { 用 c["kind"]!!.choice; c.finish() }            // 启用且有把握
else { val llm = 问大模型(); c?.finish(llmChoice = llm) }                  // 影子、没把握、出错
```

- 每次 `ask` 得到的结果都要 `finish` 一次才写进记录；`llmChoice` 是大模型对同一问题的结论（几个问题时写成 `id=结论,id=结论`），用来算一致率。
- 不在 `AgentLoop` 里的组件（比如路书回放）由 `AgentLoop` 把 `decider` 传进去，不要自己建 `HttpDecisionModel`。
- 不要在决策模型调用上重试：失败就回落，重试只会让这一步更慢。

## 问题文字放哪里

说明和选项描述是模型看到的固定文字，按 `AGENTS.md`「提示词」一节只能放资源目录：`core/src/main/resources/prompts/decision/<名字>.md`，一份一个问题，格式见那里的 `README.md`，经 `DecisionPrompts.choice` / `noul` / `score` 读成问题，`{{占位符}}` 由调用方填。每次会变的内容（屏上的字、用户的话）放进请求的 `state`，不进问题文字。

## 已接入的判断

原来让轻量大模型「回一个词」的闭集判断经 `ClosedJudgment` 接上决策模型:

- **关**:只问大模型,和没接时完全一样。
- **影子**:照旧问大模型、按它走;决策模型在后台作用域里同时问(最多等 5 秒,不在关键路径上,大模型先回来就不等),回来后把两边结论记成一条 decision 事件。
- **启用**:先问决策模型,最多等 1.5 秒(`DecisionPolicy.onTimeoutMs`);有把握且结论能直接用就不问大模型;没把握、出错、超时、结论不能直接用都回落到大模型,同样记下大模型的结论。

问法一律是 **state 写法**:场景说明在问题文件的 `scenario`,放进 state 的第一个字段,`instructions` 只写一句短问句,这一次的材料按字段放进 state。离线题集测评(rb-0610-dm-eval 分支的 eval/decision/)里这样明显更准:消息分流 100% 对 58%(场景写进 instructions 时大量误判成 answer),挑路书 90.9% 对 72.7%。消息分流、话题的问法和题集逐字一致,`WiredJudgmentsTest` 在题集存在时逐字比对(挑路书 0.7.3.6 已删)。

| 判断 | 代码 | 问题文件 | state | 选项 | 启用档怎么用结论 |
| --- | --- | --- | --- | --- | --- |
| 消息分流 | `MessageRouter.route` | `message_route.md` | task、question(没在问为 "(none)")、options、message | answer / task / new | 直接用;没在提问却答 answer 的回落 |
| 话题是否换了 | `ConversationTitler.splitIfNewTopic` | `topic_shift.md` | current_topic、recent、message | same / new / unsure | 只采用 same;new 要起标题,仍问大模型 |

**槽值切分(`TemplateSlots`,0.6.17 起;0.7.3.6 删掉选路线、挑路书的决策模型路之后,只剩经验回放「只有一条、不带参数」那条捷径在用)**:比对时不看空白,槽值从原话取(去首尾空白、中间空白保留);把所有能拼回原话的切法都找出来,只有唯一一种才算抽出——「给{1}发{2}」对「给张发三发消息」有两种切法,不猜。两个槽紧挨着、原话或模板超过 2000 字、搜索超过 256 个分支时也按不唯一处理。参照上游 Mika #367 的参数切分做法。上游另有一问「这条路线能否完整办成这次请求」(是否题,≥0.85 才采用),我们只放在实验题集 `eval/decision-experimental/route_applicable.jsonl` 里离线比较,代码不接。

消息分流的口径(和题集 mr 题一致):问着问题时叫停整个任务、把选项全否掉换成别的、问 A 却改了 B、改人数 / 时间 / 地点都算 task;选了选项顺带提新要求仍算 answer。

对话层的两个判断(分流、话题)不在 `AgentLoop` 里,经 `TaskRun.decider` 用这次运行的模型与策略;循环还没建好时记的事件先攒着,建好后补写进这次运行的记录。

已删的场景(0.7.3.6,用户看过 0.7.3.5 的测评判无效,删掉决策模型这条路,一个场景一个提交):

- **意图三分类**(`IntentGate.assess`,intent_gate):只问大模型,和以前的关档一样;问题文件 `decision/intent_gate.md` 删了,大模型的提示词 `roles/intent_gate.md` 照旧。
- **经验回放选路线**(`RouteMatcher.choose`,playway_match):只问大模型;「只有一条能唯一抽出槽值、没有参数、模板逐字就是原话时不问模型」这条照旧(关档本来就这样)。问题文件 `decision/playway_match.md` 删了,`roles/playway_match.md` 照旧。
- **挑路书**(`LushuReference.choose`,lushu_pick;单路书 `AgentLoopOpening`、分段 `SegmentHandoff` 两处调用):只问大模型;以前「先抽槽值再交给决策模型」那一步(`bindable`、state、选项)一起删了。问题文件 `decision/lushu_pick.md` 删了,`roles/lushu_pick.md` 照旧。
- **消息表情**(`MessageReaction.pick`,message_react;0.7.3.4 接入):dm-eval 拿真机记录对 50 句人标,决策模型挑的表情只有约 21% 一致(直接采用、用户看到的 25.6%),大模型 66–77%;近一半选了标准里从不用的 salute。正式服 12-11 已把这个场景配成 off。现在 `pick` 只问轻量大模型,不收 `Decider`;`HuangerApp.reactionDecider`、logcat 那一行、按北京日攒计数换天上报(`DecisionStats.DailyTally`、`source=react`)一起删了,表情清单只剩 `MessageReaction.ALLOWED`(和 `roles/message_react.md` 逐项一致,`MessageReactionTest` 核对)。问题文件 `decision/message_react.md` 删了,点表情这个功能和它的开关照旧。

删掉的场景从 `KNOWN_ROLES` 里去掉:后端 `decision.roles` 的名单照旧列着(老 App 还在用),新 App 认不出就是关,不会因为它们去建决策模型客户端,遥测(TM-3)也不再报它们(后端照旧收 `source=react`,新 App 不再发)。`RemovedDecisionScenesTest` 固定:决策模型开在哪一档、后端列没列,这几处都只问大模型。

没接的判断:

- **结局判定**(`OutcomeJudge`,outcome_judge):结局之外还要写一句给用户看的原因(`reason`,进运行记录和后续轮次的上下文),决策模型不生成文字。离线测评里同类的完成判定只有 80%,「停在付款前 / 叫车前停下」到了停止点仍判没完成,所以这类判定不接启用档;要接最多接影子档,接时把原因改成由代码按结局给。
- **路书达成判定**(`GoalJudge`,goal_judge):同样要写原因,还决定路书能不能发布(误判的代价是把半截路书给所有人);同上,不接启用档。
- **应用分类**(`AppClassifier`,app_classifier):一次分一批应用、每个还要写理由,不是单个闭集问题;一年也跑不了几次、不在关键路径上,接了省不下什么。

## 路书软回放（soft_replay，0.7.3.6 已删除）

0.7.3.6 真机三机评估（`s23` 27 + `pld` 24 + `13r` 9 = 60 次影子比对 + `13r` 30 轮启用组）：影子总一致率仅 **15.0%（9/60）**，`conf≥0.70` 误判占比 **13.3%（8/60）**，达 0.90 采纳线 **0/60**，真启用组 17 次调用 **0% 采纳**（全部 0 步交还）。按评估口径判定无效，已彻底删除路书软回放代码、提示词及开关；后端 `decision.roles` 即使照旧列着 `soft_replay`，0.7.3.6 也一律按未知场景忽略。确定性回放对不上时直接整段交还主模型。

## 运行记录

每次问答记一条 `RunEvent.Decision`（`type` 为 decision）：调用场景、问题 id、每题的结论（选择题是选项名，是否题 yes / no，打分题是级别下标）和这个结论的概率、最低把握、耗时、输入 token、模式、是否采用、大模型的结论、出错时的错误码。`agrees` 给出两边是否一致，评测据此统计。

脱敏：**不记 `state` 原文和问题文字**，只记 id、结论与概率；错误只记错误码，不记服务端原话（可能回显请求内容）。

## 隐私

- `state` 只放判断需要的屏幕文字摘要和结构化信息，不放截图，不放密码框里的字、验证码、卡号这类内容（照运行记录的脱敏规则先过 `Redactor`）。
- 请求发往闲晃后端，再由后端调境内的阿里云百炼；和官方模型一样只经闲晃后端，App 不直连第三方。
- 只有用晃儿官方模型的用户会发；用自己模型的用户不发任何决策请求。

## 测评

离线题集(`eval/decision/`)和影子档运行记录的统计脚本、导出命令、口径见 eval/README.md「决策模型测评」。
