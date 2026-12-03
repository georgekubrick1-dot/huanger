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
| `app/.../account/DecisionAccess.kt` | 这次运行用不用、用哪一档；进程里那一份客户端 |

## 后端契约

接口在后端仓库，以那边为准；这里是 App 对接的样子。

- `POST <晃儿根地址>/v1/huanger/decision`，带晃儿业务令牌（和官方模型 `/v1/huanger/llm` 同一个，经 `HuangerAccount.http` 的拦截器加上，401 时串行刷新）。
- 请求 `{state, questions, role}`：
  - `state` 是判断依据（JSON，屏幕文字摘要等）；
  - `questions` 的键是问题 id，值是三种之一——选择 `{type: "choice", instructions, criteria: {选项名: 描述}}`、是否 `{type: "noul", instructions, criteria?: {true: …, false: …}}`、打分 `{type: "score", instructions, criteria: [低→高各级描述]}`；
  - `role` 是调用场景（后端按它统计、选模型）。
- 回复 `{model, request_id, answers: {id: {type, choice?, noul?, score?, probabilities: {键: 概率}, confidence?}}, usage: {input_tokens}, latency_ms}`。每个问的 id 都要有回答、类型对得上、选项在给定的里面，否则算解析失败。
- 功能没开：404 且错误码 `decision_disabled`。App 记下后本进程内 `available` 为假、不再请求，直到重启。
- `GET <晃儿根地址>/v1/huanger/decision/status` → `{enabled, model, mode?, roles?}`。App 启动、登录、切回官方模型后各取一次，存在本机；没取到过（老后端、断网）按「可能开着」处理。`mode` / `roles` 是 0.6.12 起的按场景开关，见下节。

出错都映射成 `ModelError`（和官方模型同一套：401 是登录失效、429 限流、5xx 服务端出错、网关的使用规则拒绝照原话）；超时、断网是网络错误；功能没开是「用不了这个模型」。`Decider` 把这些都吞掉、记一条带错误码的事件，调用方拿到 null 就回落到大模型。协程取消照常抛出。

## 三档模式

开发者选项 ›「决策模型」，存在 `FeatureFlags.decisionModel`：

| 档 | 行为 |
| --- | --- |
| 关 | 不调用。正式包默认 |
| 影子 | 照常让大模型判断、按大模型的结论走；同时问一次决策模型，两边结论都记进运行记录，用来算一致率。Dev 包（`-PdevInstall`）默认 |
| 启用 | 决策模型有把握时直接用它的结论，省掉这次大模型调用；没把握或出错时问大模型 |

实际用不用还要过 `DecisionAccess.mode`：只有登录了、用晃儿官方模型、后端没说关时才按上面这档；用自己的模型（没有这个后端）、没登录、后端关着时一律是关。用自己的模型时开发者选项里不显示这一组。评测可经 `EvalHooks` 的 `decisionMode` / `decisionModel` 覆盖。

### 按场景开关（0.6.12）

后端 status 可以按场景下发档位，例如 `{"enabled":true,"model":"…","mode":"shadow","roles":{"message_route":"on","topic_shift":"off"}}`。每个场景实际的档是 `DecisionPolicy.modeFor(role)`：

- 后端没下发 `roles`（老后端）：所有场景都用上面这一档，和 0.6.11 一样。
- 下发了：列出的场景用列出的档，没列的用 `mode`（没下发或认不出为关）；再和开发者选项的选择取较低一档——开发者选项是上限。
- App 只认 `DecisionPolicy.KNOWN_ROLES` 里的场景（message_route、intent_gate、route_match、routebook_pick、topic_shift、soft_replay）；不认识的场景、认不出的档一律当关。新加场景要在那里登记。steer_relation 已在 0.6.12 删除。
- 所有场景都是关时这次运行不建决策模型客户端（`DecisionAccess.forRun`）。
- `Decider.activeFor(role)` / `ClosedJudgment.judge` / `SoftReplay.executes`·`shadows` 都按场景的档；运行记录里 `RunEvent.Decision.mode` 是这个场景的实际档。软回放另外还要 `DecisionPolicy.softReplay` 打开。
- 后端默认所有场景下发 `shadow`；`decision_disabled` 让整个进程停用的逻辑不变。

## 有把握的门槛

都在 `DecisionPolicy`，调用方不另写阈值：

- 选择题：最高概率（后端给了 `confidence` 就用它）≥ 0.75，**且**第一与第二的概率差（`DecisionAnswer.margin`）≥ 0.3；
- 是否题：「是」的概率 ≥ 0.85 或 ≤ 0.15；
- 打分题：最高那一级的概率 ≥ 0.75；
- 一次问几个问题、要一起成立时用 `adoptAll`：每个都有把握才采用。

- 按调用场景另定选择题门槛：`DecisionPolicy.roleChoice`（`DecisionPolicy.ChoiceThreshold`），调用方经 `Decider.ask` 的 `role` 自动按它判。目前只有路书软回放（`soft_replay`）更严：最高概率 ≥ 0.9 且领先 ≥ 0.4（离线测评里它选的是要执行的动作，0.8 的把握也会选错）。

门槛按影子模式的统计再调；改了在这里和代码里同时改。

## 给其他功能用：注入点

`TaskRun` 组装 `AgentLoop` 时经 `DecisionAccess.forRun` 拿到决策模型（或 null）与策略，传给 `AgentLoop` 的 `decisionModel`、`decisionPolicy`。功能代码只用 `AgentLoop.decider`（一个 `Decider`）：

```kotlin
val c = agent.decider.ask("intent_gate", state, mapOf("kind" to DecisionPrompts.choice("intent_kind")))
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

问法一律是 **state 写法**:场景说明在问题文件的 `scenario`,放进 state 的第一个字段,`instructions` 只写一句短问句,这一次的材料按字段放进 state。离线题集测评(rb-0610-dm-eval 分支的 eval/decision/)里这样明显更准:消息分流 100% 对 58%(场景写进 instructions 时大量误判成 answer),挑路书 90.9% 对 72.7%。消息分流与挑路书的问法和题集逐字一致,`WiredJudgmentsTest` 在题集存在时逐字比对。

| 判断 | 代码 | 问题文件 | state | 选项 | 启用档怎么用结论 |
| --- | --- | --- | --- | --- | --- |
| 消息分流 | `MessageRouter.route` | `message_route.md` | task、question(没在问为 "(none)")、options、message | answer / task / new | 直接用;没在提问却答 answer 的回落 |
| 话题是否换了 | `ConversationTitler.splitIfNewTopic` | `topic_shift.md` | current_topic、recent、message | same / new / unsure | 只采用 same;new 要起标题,仍问大模型 |
| 挑路书 | `RouteReference.choose` | `routebook_pick.md` | request、books(b1、b2… → {task 说法, slots 代码抽好的槽值, tools 用到的工具}) | 能唯一抽出槽值的候选 b1… + none | **先抽参数**:代码按说法从原话抽槽值(`TemplateSlots.bind`),切法不唯一或对不上的不进候选;一本都抽不出就不问决策模型、直接问大模型。none 采用为不给参考,选中的直接用抽好的槽值 |
| 经验回放选路线 | `RouteMatcher.choose` | `route_match.md` | request、routes(r1、r2… → {template, slots, tools}) | 能唯一抽出槽值的候选 r1… + none | 同上;大模型选了没进候选的路线时记录里写 `unbound` |

**槽值切分(`TemplateSlots`,0.6.17 起)**:比对时不看空白,槽值从原话取(去首尾空白、中间空白保留);把所有能拼回原话的切法都找出来,只有唯一一种才算抽出——「给{1}发{2}」对「给张发三发消息」有两种切法,不猜。两个槽紧挨着、原话或模板超过 2000 字、搜索超过 256 个分支时也按不唯一处理。参照上游 Mika #367 的参数切分做法。上游另有一问「这条路线能否完整办成这次请求」(是否题,≥0.85 才采用),我们只放在实验题集 `eval/decision-experimental/route_applicable.jsonl` 里离线比较,代码不接。
| 意图三分类 | `IntentGate.assess` | `intent_gate.md` | prior、message | discuss / read / act | 只采用 act、read;discuss 不论把握多高都回落大模型 |

意图三分类只采用 act 和 read(`IntentGate.adoptable`):把要现在去做的事误判成讨论,这轮就不会去做,代价远大于多问一次大模型;反过来把讨论判成 act / read 还有大模型后面的工具调用兜着。离线测评里旧问法(偏向「能当讨论就当讨论」)曾以 0.98–0.99 的把握把买东西、换店再试、关闹钟判成 discuss;问法改成中性定义后 12 道全对,这道保险照样保留,门槛不变。

消息分流的口径(和题集 mr 题一致):问着问题时叫停整个任务、把选项全否掉换成别的、问 A 却改了 B、改人数 / 时间 / 地点都算 task;选了选项顺带提新要求仍算 answer。

对话层的两个判断(分流、话题)不在 `AgentLoop` 里,经 `TaskRun.decider` 用这次运行的模型与策略;循环还没建好时记的事件先攒着,建好后补写进这次运行的记录。

没接的判断:

- **结局判定**(`OutcomeJudge`,outcome_judge):结局之外还要写一句给用户看的原因(`reason`,进运行记录和后续轮次的上下文),决策模型不生成文字。离线测评里同类的完成判定只有 80%,「停在付款前 / 叫车前停下」到了停止点仍判没完成,所以这类判定不接启用档;要接最多接影子档,接时把原因改成由代码按结局给。
- **路书达成判定**(`GoalJudge`,goal_judge):同样要写原因,还决定路书能不能发布(误判的代价是把半截路书给所有人);同上,不接启用档。
- **应用分类**(`AppClassifier`,app_classifier):一次分一批应用、每个还要写理由,不是单个闭集问题;一年也跑不了几次、不在关键路径上,接了省不下什么。

## 路书软回放（soft_replay）

**0.6.10 起默认关**（`DecisionPolicy.softReplay`，默认 `SOFT_REPLAY_ENABLED = false`）：关着时启用档不执行、影子档也不问，回放对不上照旧整段交还主模型。原因：真机上触发很少、一次也没采用，选错路线时还会多走步数。要再开先改这个默认值，并在评测里用影子档收数据。

经验回放（`Replayer`）对不上时，先让决策模型在闭集候选里选下一步，再决定要不要整段交还主模型。流程、交还条件和与大小模型分工的关系见[路书与技能](routebook-and-skills.md#软回放回放对不上时先在闭集候选里选下一步)；这里只记和决策模型有关的约定：

- 问题文件 `core/src/main/resources/prompts/decision/soft_replay.md`，**instructions 写法**：目标、路书剩下的步骤、前台 App、屏幕关键文字都填进说明；请求的 `state` 只放候选列表（`candidates`：编号、控件、位置）和这次已做的操作（`history`，完整不截断）。离线测评里这样写选屏幕下一步 76%，把屏幕放进 `state` 只有 61.5%，还会把没有弹窗的屏选成「领取」、把验证码选成「关闭弹窗」。
- 选项：`route_next`（路书下一步在屏上能做时才有）、`c1`…`cN`（屏上控件，最多 20 个，坐标和编号只在宿主）、`back`、`done`、`escalate_to_llm`。
- **不靠模型选交还**：验证码、滑块、登录、密码、刷脸、支付、授权手机号一类字样，宿主先查（`SoftReplayScreen.blocker`），命中直接交还，不发请求；领取、同意、授权一类和执行入口会判成不可逆的控件从不进候选。
- `done` 一律不采用（记录里 `adopted=false`），交还主模型看屏幕、走完成核查。
- 影子档：回放交还主模型时，对交还读的同一屏、同一套候选问一次，不执行、不等；主模型的第一个决定换成同一套选项名（`SoftReplay.llmChoice`：点候选是 `cN`、点路书下一步的控件是 `route_next`、返回是 `back`、直接回答是 `done`、追问 / 交给用户 / 确认 / 放弃是 `escalate_to_llm`，其余 `other`）写进 `llmChoice`。决策模型在任务结束前没回来就不记。

## 运行记录

每次问答记一条 `RunEvent.Decision`（`type` 为 decision）：调用场景、问题 id、每题的结论（选择题是选项名，是否题 yes / no，打分题是级别下标）和这个结论的概率、最低把握、耗时、输入 token、模式、是否采用、大模型的结论、出错时的错误码。`agrees` 给出两边是否一致，评测据此统计。

脱敏：**不记 `state` 原文和问题文字**，只记 id、结论与概率；错误只记错误码，不记服务端原话（可能回显请求内容）。

## 隐私

- `state` 只放判断需要的屏幕文字摘要和结构化信息，不放截图，不放密码框里的字、验证码、卡号这类内容（照运行记录的脱敏规则先过 `Redactor`）。
- 请求发往闲晃后端，再由后端调境内的阿里云百炼；和官方模型一样只经闲晃后端，App 不直连第三方。
- 只有用晃儿官方模型的用户会发；用自己模型的用户不发任何决策请求。

## 测评

离线题集(`eval/decision/`)和影子档运行记录的统计脚本、导出命令、口径见 eval/README.md「决策模型测评」。
