package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.access.AppAccessDenied
import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionOutcome
import ai.xianhuang.agent.core.action.ActionRecorder
import ai.xianhuang.agent.core.action.FollowUp
import ai.xianhuang.agent.core.action.Origin
import ai.xianhuang.agent.core.action.Presented
import ai.xianhuang.agent.core.action.Refusals
import ai.xianhuang.agent.core.general.LookupBeforeAsk
import ai.xianhuang.agent.core.guard.DIAGNOSTIC_VERBS
import ai.xianhuang.agent.core.guard.GuardVerdict
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.guard.elementsHash
import ai.xianhuang.agent.core.knowledge.KnowledgeEntry
import ai.xianhuang.agent.core.knowledge.KnowledgeStore
import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.observation.Place
import ai.xianhuang.agent.core.observation.PlaceKind
import ai.xianhuang.agent.core.observation.tag
import ai.xianhuang.agent.core.order.OrderCardCheck
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.record.Redactor
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.ride.OrderSettle
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.run.RunInbox
import ai.xianhuang.agent.core.run.ScreenQueueWait
import ai.xianhuang.agent.core.tool.Outcome
import ai.xianhuang.agent.core.tool.ResultHandoff
import ai.xianhuang.agent.core.tool.StatusRead
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.uistate.Rebound
import ai.xianhuang.agent.core.userscreen.UserScreenMessage
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlin.coroutines.coroutineContext

/** Control-flow outcome of executing a single model-proposed tool step. */
internal sealed interface ToolStepOutcome {
    data object Continue : ToolStepOutcome
    data class Close(val reason: Closeout) : ToolStepOutcome
    data object GuardBreak : ToolStepOutcome
    data class Finish(val state: TaskState) : ToolStepOutcome
    /** 只读题报了没办成:它写的说明就是给用户的答复,照一条文字回复那样核对、交出。 */
    data class Answer(val text: String) : ToolStepOutcome
}

/**
 * Per-run tool execution, user-interaction follow-up, and post-action guard tracking extracted
 * from [AgentLoop.loop]. Holds the action-step mutable trackers so [AgentLoop.loop] stays concise
 * and far below the JVM 64KB per-method bytecode ceiling.
 */
internal class AgentLoopToolStep(
    task: String,
    private val tools: ToolDispatcher,
    private val guards: OperationGuards,
    private val knowledge: KnowledgeStore?,
    private val user: UserExchange,
    private val decisions: DecisionLedger,
    private val replyToUser: ReplyToUser,
    private val cost: CostTrace?,
    private val cardExpiryMs: () -> Long?,
    private val emit: (RunEvent) -> Unit,
    private val now: () -> Long,
) {
    var place: Place? = null
    /** 最近一次成功动过、读过 App 界面的是第几步;收尾时据此看最后那一屏存没存过图(见 AgentLoop 的 keepLastScreen)。 */
    var lookedAt = 0
        private set
    var paymentHandedOver = false
    var followupCalled = false
    var orderCardShown = false
    var compareCardShown = false
    /** 这次打的电话问到了什么:有题没问到时模型用 end_not_done 收尾,按交出结果算(见下面 call_settled)。 */
    private val callAnswers = CallAnswers()
    var alarmSetThisRun = false
    var answered: String? = null
    var userWaitMs = 0L
    var lastCheckMark = tools.ledgerMark()

    private val visitedSites = mutableSetOf<String>()
    private val permissionTaps = PermissionPageTaps()
    private val clockSteps = ClockScreenSteps(deleting = ClockScreenSteps.deletes(task))
    private val loginWalls = HashMap<String, Int>()
    private var loginWallNudged = false
    private var handedToUser = false
    private var handoffNudged = false
    /**
     * 用户刚答了一张提问卡、模型还没去做别的:这时模型 end_not_done 是它读了用户的回答后决定收尾(桌面编辑复验:
     * 选了「先停下，我自己看看桌面」,收尾被「可以交给用户」那条提醒退回,接着又被推着动手),不再提醒它转交。
     */
    private var answeredLast = false
    private var stuck = StuckState()
    private var lastProgressVersion = guards.progressVersion
    private val newData = NewDataTracker()
    private val settle = OrderSettle()
    private val refRetry = RefRetry(tools, emit, now)

    fun stuckAdvice(verdicts: List<GuardVerdict>, typed: String?): String? {
        val version = guards.progressVersion
        val (next, advice) = StuckAdvice.next(stuck, StuckInput(verdicts, typed, place?.name, version != lastProgressVersion))
        lastProgressVersion = version
        stuck = next
        return advice
    }

    fun facts(acted: Boolean, recorder: ActionRecorder): ReviewFacts =
        ReviewFacts(acted, paymentHandedOver || recorder.outwardActs > 0, recorder.lastChangeMark?.let { !tools.readSince(it) } == true)

    data class Hooks(
        val ctx: ContextBuilder,
        val readOnlyTask: () -> Boolean,
        /** 只读题报没办成时写的说明能不能当答复:用户要的是一串条目时,说明里至少列了一条。 */
        val answers: (String) -> Boolean,
        val readOnlyHandoffHeld: (Outcome.Takeover) -> Boolean,
        val markReadOnlyHandoffNudged: () -> Unit,
        val clearUserOperated: () -> Unit,
        val setGateState: (TaskState) -> Unit,
        val nextCardId: () -> String,
        val shown: (String) -> String,
        val rule: (String, Boolean) -> Boolean,
        val goals: () -> GoalTracker?,
        val memoryEcho: (String) -> String?,
        val noteDeclined: (Any?) -> Unit,
        /** 用户在本任务里明确拒绝过(确认卡拒绝、先问卡不允许、禁用卡不开……,见 AgentLoop.USER_DECLINED_CODES)。 */
        val userDeclined: () -> Boolean,
        val feeStopped: (String) -> TaskState.Failed,
        val holdGuardStop: (GuardVerdict) -> Unit,
        val holdGuard: (GuardVerdict?, TaskState?) -> Boolean,
        val noteResultEvents: (Verb?, JsonObject) -> Unit,
        val publishLimitNote: (Int, JsonObject) -> Unit,
        val clockHandback: (Boolean, Int, String?, Int) -> TaskState,
        val publishSettledCard: (OrderSettle.Settled) -> Unit,
        val saveMedia: (Int, ByteArray, Int, Place?) -> Unit,
        val settleDeclined: (TaskState?, Boolean) -> TaskState?,
        /** 用户刚在决策卡上答了整句「不做了」(true);模型接着做了别的、或这次答的不是(false)。见 AgentLoop.droppedOnCard。 */
        val cardDrop: (Boolean) -> Unit,
        val appendSteers: suspend (MutableList<Message>, RunInbox?) -> Boolean,
        val injectKnowledge: (MutableList<Message>, KnowledgeEntry?) -> Unit,
        val onSegmentProgress: (RunProgress) -> Unit,
        val completionComplete: () -> Boolean,
        val completedNoticed: () -> Boolean,
        val markCompletedNoticed: (MutableList<Message>) -> Unit,
    )

    suspend fun execute(
        first: Part.ToolCall,
        calls: ReplyCalls,
        skipped: List<Part.ToolResult>,
        args: JsonObject,
        step: Int,
        note: String,
        tool: String?,
        reason: String?,
        narration: String?,
        toUser: Boolean,
        progress: RunProgress?,
        hasMetric: Boolean,
        recordReply: (String?) -> Unit,
        history: MutableList<Message>,
        inbox: RunInbox?,
        executor: ActionExecutor,
        track: StepTrack,
        rules: RuleTakeover,
        segs: SegmentHandoff?,
        segmentGuard: AgentLoopSegmentGuard?,
        labels: Map<String, String>,
        budget: TierBudget?,
        handoff: ResultHandoff,
        hooks: Hooks,
    ): ToolStepOutcome {
        val verb = tools.verb(first.name)
        val offScreen = tools.offScreen(first.name)
        val running = TaskState.Running(step, note, tool, progress = progress, reason = reason, narration = narration, reply = toUser)
        hooks.setGateState(running)
        var advice: String? = null
        var waitsForUser = false
        // 这次调用等过用户(追问、接管、确认);到时限没人理时下面收尾
        var waitedForUser = false
        val queuedBefore = coroutineContext[ScreenQueueWait]?.ms ?: 0L
        // 编号过期、目标还在此刻的屏上而且认得准:先不交给模型,照它再走一遍执行入口(0.7.3.20,见 RefRetry);只重做一次
        var rebound: Rebound? = null
        var redo = false
        val followUp = object : FollowUp {
            override suspend fun resolve(exec: ToolExecution): ToolExecution? {
                val waitStarted = now()
                try {
                    return resolveWithUser(exec)
                } finally {
                    val waited = now() - waitStarted
                    budget?.exclude(waited)
                    userWaitMs += waited
                    cost?.userWait(waited)
                }
            }

            suspend fun resolveWithUser(exec: ToolExecution): ToolExecution? {
                var e = exec
                waitedForUser = e.outcome is Outcome.Confirm || e.outcome is Outcome.Input || e.outcome is Outcome.Takeover
                (e.outcome as? Outcome.Confirm)?.let { c ->
                    e = user.confirm(c, step, running)
                    // 确认卡上同意了下单或付款:收尾前提醒出订单卡看这个事实(0.7.1.2 问题 3)
                    if (e.content["approved"] == JsonPrimitive(true) && c.request.action in STEP_ORDER_ACTIONS) {
                        tools.ctx.orderFacts += OrderCardCheck.APPROVED
                    }
                }
                // 要等用户的(追问、接管):等之前先记下这次回复,等待中取消任务,运行记录里也留得住
                waitsForUser = e.outcome is Outcome.Input || e.outcome is Outcome.Takeover
                if (waitsForUser) recordReply(Redactor.reply(tools.verb(first.name), first.argsJson))
                // 追问的回答(或超时)就是这次调用的工具结果,调用与结果配对
                (e.outcome as? Outcome.Input)?.let { asked ->
                    val o = asked.copy(prompt = hooks.shown(asked.prompt))
                    // 有选项的提问就是一张决策卡:记进账本(还悬置的旧卡算被它替换)
                    val card = o.options?.takeIf { it.size >= 2 }?.let { decisions.open(hooks.nextCardId(), o.prompt, it, now()) }
                    e = user.input(o, running)
                    if (card != null) {
                        val picked = (e.content["answer"] as? JsonPrimitive)?.contentOrNull
                        if (StatusRead.executed(e.content) && picked != null) {
                            val words = UserScreenMessage.parse(picked).words
                            val option = DecisionRules.matchedOption(card, words)
                            // 点了选项或话里就是某个选项:生效;回的是别的话(补条件、新需求):作废,原话作为回答照常交给模型
                            if (option != null) decisions.chosen(card.id, option)
                            else decisions.apply(DecisionRules.suggest(card, words).takeIf { it.action != CardAction.Keep } ?: CardDisposition(card.id, CardAction.Void))
                        }
                        e = e.with(content = JsonObject(e.content + ("cardId" to JsonPrimitive(card.id))))
                    }
                    // 禁购时去掉的选项和说明也带给模型(用户的回答之外)
                    exec.content["droppedOptions"]?.takeIf { hooks.rule("tool.ask_user_ban_note", true) }?.let { dropped -> // 试用规则 M7-06(TM-5)
                        e = e.with(content = JsonObject(e.content + ("droppedOptions" to dropped) + listOfNotNull(exec.content["note"]?.let { "purchaseNote" to it })))
                    }
                    if (StatusRead.executed(e.content)) {
                        val said = (e.content["answer"] as? JsonPrimitive)?.contentOrNull
                            ?.let { UserScreenMessage.parse(it).words }
                        // 0.7.3.5 小米 P6:卡上答的整句是「不做了」——选了晃儿拟的「算了，先不查了」,或「其他」里写的——记一笔:
                        // 模型紧接着 end_not_done 收尾时算用户的决定,不记成没做完、不弹恢复卡。只记不收尾,结不结束仍由模型定;
                        // 这次答的不是就清掉。r-registry 第6项:词表判定经 rule("loop.abandon_words") 登记,每个回答只判一次
                        val drops = said != null && hooks.rule("loop.abandon_words", AbandonWords.dropsOnCard(said))
                        hooks.cardDrop(drops)
                        // 卡上「其他」写的是「不用了 / 放弃 / 结束」(不是哪个选项):这件事到此为止,停在这一步收尾,不再追问
                        // 0.7.2.12 c-money(修法B):只作废这一张卡(上面已作废),原话照常交模型,附一句提示,不再由客户端结束任务。
                        // 给不给这句提示的条件没变(不是选项、abandons 认的那些话)
                        if (drops && said != null && !AgentLoop.picksOption(said, o.options) && AbandonWords.abandons(said)) {
                            e = e.with(content = JsonObject(e.content + ("hint" to JsonPrimitive(Feedback["abandon_card_hint"]))))
                            emit(RunEvent.State(now(), "abandon_words_hint", "card"))
                        }
                        // 用户答的就是「不用了，先这样」:没有欠着没做的事,收尾的回答直接收下。0.7.3.20 农场 honor-zz-2:步数到上限问要不要继续,
                        // 答了不要,列全 11 单的回答仍被催了一次,用户最后拿到的是一段「上一条里列出的这些」
                        answered = o.prompt.takeUnless { AbandonWords.nothingOwed(said) }
                        answeredLast = true
                        replyToUser.userSpoke()
                        // 回答、选项也是这个话题的要求
                        val words = (e.content["answer"] as? JsonPrimitive)?.contentOrNull ?: (e.content["choice"] as? JsonPrimitive)?.contentOrNull
                        hooks.goals()?.add(words)
                        // 预算只认用户自己打的字、说的话:点的是卡上晃儿写的选项(「最多人选择 10包¥8.6」)不算预算(0.7.1.2 问题 5)
                        words?.takeUnless { w -> AgentLoop.picksOption(w, o.options) }?.let { tools.ctx.purchaseBudget.update(it) }
                    }
                }
                // 只读题、屏上没有验证页或登录墙:先不转交,让模型按读到的直接回答(只拦一次;付款、权限框照旧,0724 §7-5/§7-9)
                (e.outcome as? Outcome.Takeover)?.takeIf { hooks.readOnlyHandoffHeld(it) }?.let { t ->
                    hooks.markReadOnlyHandoffNudged()
                    waitsForUser = false
                    emit(RunEvent.State(now(), "read_only_handoff_held", RunEvent.clip(t.reason)))
                    return ToolExecution(buildJsonObject {
                        put("ok", false); put("error", "answer_first"); put("handedOver", false)
                        put("message", Feedback["read_only_answer_first"]); put("recoverable", true); put("counts_as_failure", false)
                    })
                }
                // 等到交回,交回的结局就是这次调用的工具结果;取消任务就此结束
                (e.outcome as? Outcome.Takeover)?.let {
                    e = user.takeover(it.copy(message = hooks.shown(it.message)), running) ?: return null
                    // 交回结果本身就是「用户操作完了,请看当前页面」:亲手操作的提醒不再另发一条(0.7.1.2 问题 7)
                    hooks.clearUserOperated()
                    // 用户接手付了款:按事实记成已经付过一笔(防重复下单的确认卡、订单卡提醒都看它)
                    user.takePaid()?.let { amount ->
                        executor.notePaid(amount.ifBlank { null })
                        tools.ctx.orderFacts += OrderCardCheck.TAKEOVER_PAID
                        emit(RunEvent.State(now(), "takeover_paid", amount))
                    }
                }
                return e
            }

            override suspend fun present(exec: ToolExecution, verdicts: List<GuardVerdict>): Presented {
                if (rebound == null && refRetry.expired(exec.content)) {
                    rebound = refRetry.rebind(first.name, first.argsJson)
                    if (rebound != null) { redo = true; return Presented(exec, exec.content) }
                }
                val e = rebound?.let { exec.with(content = refRetry.noted(exec.content, it)) } ?: exec
                val typed = StuckAdvice.typedText(verb, args, e.content)
                val a = stuckAdvice(verdicts, typed)
                advice = listOfNotNull(a, typed?.let(hooks.memoryEcho)).joinToString(" ").ifEmpty { null }
                val content = if (verdicts.isEmpty() && advice == null) e.content
                else JsonObject(
                    e.content +
                        (if (verdicts.isEmpty()) emptyMap() else mapOf("guard" to JsonArray(verdicts.map { it.toJson() }))) +
                        (advice?.let { mapOf("advice" to JsonPrimitive(it)) } ?: emptyMap()),
                )
                val isError = StatusRead.isError(e.content)
                history += calls.results(Part.ToolResult(first.id, content.toString(), isError, e.observations.map { it.tag }), skipped)
                // 端口明确说是密码框才遮(0721 前是「明确说不是才记原文」)
                val secret = (e.content["secret"] as? JsonPrimitive)?.booleanOrNull == true
                if (!waitsForUser) recordReply(Redactor.reply(tools.verb(first.name), first.argsJson, secret))
                return Presented(e, content)
            }

            override fun refused(content: JsonObject) {
                history += calls.results(Part.ToolResult(first.id, content.toString(), isError = true), skipped)
                recordReply(Redactor.reply(tools.verb(first.name), first.argsJson))
            }
        }
        var action = executor.run(first, Origin.Model(step), followUp)
        if (redo && action is ActionOutcome.Ran) {
            action = executor.run(first.copy(argsJson = rebound!!.args.toString()), Origin.Model(step), followUp)
        }
        // 这一步在等屏上排过队:目标预算的用时同样扣掉
        budget?.exclude((coroutineContext[ScreenQueueWait]?.ms ?: 0L) - queuedBefore)
        val ran = when (action) {
            is ActionOutcome.Cancelled -> return ToolStepOutcome.Finish(TaskState.Cancelled)
            is ActionOutcome.Refused -> return handleRefused(action, first, executor, track, recordReply, hooks)
            is ActionOutcome.Ran -> action
        }
        return handleRan(
            ran = ran,
            first = first,
            verb = verb,
            offScreen = offScreen,
            args = rebound?.args ?: args,
            step = step,
            advice = advice,
            waitedForUser = waitedForUser,
            hasMetric = hasMetric,
            history = history,
            inbox = inbox,
            executor = executor,
            track = track,
            rules = rules,
            segs = segs,
            segmentGuard = segmentGuard,
            labels = labels,
            handoff = handoff,
            hooks = hooks,
        )
    }

    private fun handleRefused(
        action: ActionOutcome.Refused,
        first: Part.ToolCall,
        executor: ActionExecutor,
        track: StepTrack,
        recordReply: (String?) -> Unit,
        hooks: Hooks,
    ): ToolStepOutcome {
        // 模型去做别的了(被拦下也算):卡上那句「不做了」只管到这里
        hooks.cardDrop(false)
        answeredLast = false
        hooks.noteDeclined(action.code)
        executor.feeStop?.let { return ToolStepOutcome.Finish(hooks.feeStopped(it)) }
        if (guards.stop != null) {
            recordReply(Redactor.reply(tools.verb(first.name), first.argsJson))
            hooks.holdGuardStop(guards.stop!!)
            return ToolStepOutcome.GuardBreak
        }
        // 应用权限拒绝、付款验证页、费用/只读/禁购/先问/不请自来等拒绝已作为工具结果交给模型,不结束任务
        if (AppAccessDenied.isAppAccessCode(action.code) || action.code == "payment_auth_required" ||
            action.code == Refusals.NEW_FEE || action.code == Refusals.LOOK_ONLY ||
            action.code == Refusals.READ_ONLY_SWITCH ||
            action.code == Refusals.PURCHASE_BANNED ||
            action.code == Refusals.TARGET_COVERED ||
            action.code == "target_unresolved" || action.code in Refusals.SETTING_CODES ||
            action.code == Refusals.SETTING_ALREADY ||
            action.code in Refusals.ASK_FIRST_CODES ||
            action.code == Refusals.NOT_ASKED ||
            action.code in Refusals.HANDED_TO_MODEL
        ) {
            track.after(tools.verb(first.name), ok = false, guard = false, changed = null, recovery = false, app = null)
            return ToolStepOutcome.Continue
        }
        // L-18:没登记的拒绝码不再 check 抛异常让任务以「任务异常中断」收场:拒绝说明已作为工具结果交给模型,记一笔事件照常继续
        if (unregisteredRefusal(action.code, action.hit != null)) {
            emit(RunEvent.State(now(), "unregistered_refusal", RunEvent.clip("${action.code} ${first.name}")))
        }
        // 被确认关卡拦下:不计入失败熔断,交给模型走确认流程
        track.after(tools.verb(first.name), ok = false, guard = action.before.isNotEmpty(), changed = null, recovery = false, app = null)
        return ToolStepOutcome.Continue
    }

    private suspend fun handleRan(
        ran: ActionOutcome.Ran,
        first: Part.ToolCall,
        verb: Verb?,
        offScreen: Boolean,
        args: JsonObject,
        step: Int,
        advice: String?,
        waitedForUser: Boolean,
        hasMetric: Boolean,
        history: MutableList<Message>,
        inbox: RunInbox?,
        executor: ActionExecutor,
        track: StepTrack,
        rules: RuleTakeover,
        segs: SegmentHandoff?,
        segmentGuard: AgentLoopSegmentGuard?,
        labels: Map<String, String>,
        handoff: ResultHandoff,
        hooks: Hooks,
    ): ToolStepOutcome {
        val ctx = hooks.ctx
        val exec = ran.exec
        if (tools.ctx.tools[first.name]?.deliversResults == true && handoff.ready) lastCheckMark = tools.ledgerMark()
        hooks.noteDeclined(exec.content["error"])
        // 用户在卡上说了「不做了」之后,模型又去做了别的(不是再问一张卡、不是 end_not_done):那句话只管到这里,
        // 之后再做不成就是真没做完(再问的那张卡按它的回答重新记,见上面 execute 里)
        if (verb != Verb.AskUser && exec.outcome !is Outcome.Failure) hooks.cardDrop(false)
        if (verb != Verb.AskUser && exec.outcome !is Outcome.Failure) answeredLast = false
        // 等用户到时限没人理:不再接着做、不再问,收尾交代停在哪一步(用户刚插了话时照常接着做)
        if (waitedForUser && user.timedOut && inbox?.hasSteers() != true) {
            emit(RunEvent.State(now(), "user_absent", ((cardExpiryMs() ?: AgentLoop.USER_WAIT_LIMIT_MS) / 60_000).coerceAtLeast(1).toString()))
            return ToolStepOutcome.Close(Closeout.UserAbsent)
        }
        // 只在模型申报了采集/计数进度时算:等页面加载时连着读同一屏不是「翻不出新内容」,那归卡住检测管
        val noNewData = hasMetric && newData.after(verb, exec)
        if (noNewData) emit(RunEvent.State(now(), "no_new_data", NewDataTracker.LIMIT.toString()))
        // 没送到用户手里的接管不算把付款交出去了
        val handedOver = verb == Verb.HandToUser && (exec.content["error"] as? JsonPrimitive)?.contentOrNull != UserExchange.TAKEOVER_UNAVAILABLE
        if (handedOver && (args["reason"] as? JsonPrimitive)?.contentOrNull == STEP_PAYMENT) paymentHandedOver = true
        if (verb == Verb.DeliveryFollowup) followupCalled = true
        if (verb == Verb.OrderResultCard && exec.content["shown"]?.let { (it as? JsonPrimitive)?.contentOrNull } == "true") orderCardShown = true
        callAnswers.add(first.name, (args["number"] as? JsonPrimitive)?.contentOrNull, exec.content)
        if (verb == Verb.PriceCompareCard && exec.content["shown"]?.let { (it as? JsonPrimitive)?.contentOrNull } == "true") compareCardShown = true
        // 只管下面那条「先请用户处理」的提示:没送到也算试过,再提示只会让模型对着没人的那头又交一次
        if (verb == Verb.HandToUser) handedToUser = true
        // 先查再问:提问被退回去先查(只退回一次),记一笔运行事件,真机记录里能对上
        if (verb == Verb.AskUser && (exec.content["error"] as? JsonPrimitive)?.contentOrNull == LookupBeforeAsk.ERROR) {
            val unchecked = (exec.content["unchecked"] as? JsonArray)?.joinToString(",") { (it as JsonPrimitive).content }.orEmpty()
            emit(RunEvent.State(now(), "lookup_before_ask", RunEvent.clip("${(exec.content["kind"] as? JsonPrimitive)?.contentOrNull}:$unchecked")))
        }
        // 在 App 或网页里试了很多次还是做不成:先别只回一句「做不到」,请用户亲手处理那一步(我来处理 → 处理好了 → 交回)。
        // 只拦一次;没打开过屏幕、设备不可用、用户已经接手过,都照常结束。
        // 用户在本任务里明确拒绝过(确认卡选了拒绝等):收尾是用户的决定,不再提示「这一步可以交给用户」——
        // 0.7.3.4 真机 F-04:删除确认卡上选了「拒绝」,模型如实收尾时被这条提示推着出了「请你处理」卡,让用户自己去点删除
        val giveUp = ran.exec.outcome as? Outcome.Failure
        if (giveUp != null && !handedToUser && !handoffNudged && !hooks.userDeclined() && !answeredLast && tools.appOpened &&
            tools.definitions().any { it.name == "hand_to_user" } && giveUp.subtype !in STEP_NO_HANDOFF_SUBTYPES
        ) {
            handoffNudged = true
            // 只读题做不成多半是没开通、没数据,它写的说明就是答复(0.7.3.20):照文字回复交出,不再请它原样重写一遍。
            // 12-24、12-25 两天这样退回 59 次,55 次下一轮只是把同一段话再写成文字。用户要的是一串条目、说明里一条也没列的
            // (「已读出前 4 个的价格」却没写是哪 4 个)不算答了,照旧请它写出来
            if (hooks.readOnlyTask() && hooks.answers(giveUp.message)) {
                emit(RunEvent.State(now(), "give_up_answered", RunEvent.clip(giveUp.subtype)))
                track.after(verb, ok = false, guard = false, changed = null, recovery = false, app = null)
                return ToolStepOutcome.Answer(giveUp.message)
            }
            // 按只读题直接回答,不改成转交用户(0724 §7-5)
            val key = if (hooks.readOnlyTask()) "read_only_answer_instead" else "handoff_before_giving_up"
            history += ctx.notice(key, Feedback[key])
            emit(RunEvent.State(now(), "handoff_nudged", RunEvent.clip(giveUp.subtype)))
            track.after(verb, ok = false, guard = false, changed = null, recovery = false, app = null)
            return ToolStepOutcome.Continue
        }
        val isError = StatusRead.isError(exec.content)
        if (verb == Verb.SetAlarm && alarmTookEffect(isError, exec.content)) alarmSetThisRun = true
        hooks.noteResultEvents(verb, exec.content)
        hooks.publishLimitNote(step, exec.content)
        exec.place?.let {
            place = it
            if (!isError && it.kind == PlaceKind.App) lookedAt = step
        }
        // 同一个 App/网站反复撞上登录墙:提醒一次就此停下,报告要登录才能看全什么(不要绕一百多步)
        if (LoginWall.hit(exec.content)) {
            val where = place?.name ?: "-"
            val n = (loginWalls[where] ?: 0) + 1
            loginWalls[where] = n
            if (n >= LoginWall.STOP_AFTER && !loginWallNudged) {
                loginWallNudged = true
                history += ctx.notice("login_wall", Feedback.format("login_wall_stop", "place" to (place?.let { labels[it.name] ?: it.name } ?: "this site"), "times" to n))
                emit(RunEvent.State(now(), "login_wall_stop", RunEvent.clip(where)))
            }
        }
        // 系统权限控制器页上连着点了没效果:提醒一次交给用户亲手点,不再一路试到 no_progress(见 PermissionPageTaps)
        if (permissionTaps.after(exec.place?.name ?: place?.name, exec.content)) {
            history += ctx.notice("permission_page_no_effect", Feedback.format("permission_page_no_effect", "times" to PermissionPageTaps.LIMIT))
            emit(RunEvent.State(now(), "permission_page_no_effect", RunEvent.clip(exec.place?.name ?: place?.name ?: "-")))
        }
        // 在系统时钟的界面里一格一格操作:到上限先提醒停下,再多就交还用户(0.7.2.1 魅族拨轮盘 51 步、冒烟日期选择器 9 分钟)
        when (clockSteps.after(exec.place?.name ?: place?.name)) {
            ClockScreenSteps.Verdict.Nudge -> {
                history += ctx.notice("clock_screen_steps", Feedback.format(if (clockSteps.deleting) "clock_screen_steps_delete" else "clock_screen_steps", "steps" to clockSteps.nudgeAt))
                emit(RunEvent.State(now(), "clock_screen_steps", "nudge"))
            }
            ClockScreenSteps.Verdict.HandBack -> {
                emit(RunEvent.State(now(), "clock_screen_steps", "handback"))
                return ToolStepOutcome.Finish(hooks.clockHandback(clockSteps.deleting, clockSteps.handBackAt, (exec.place ?: place)?.name, step))
            }
            ClockScreenSteps.Verdict.None -> Unit
        }
        val readStep = !isError && tools.verb(first.name) in DIAGNOSTIC_VERBS
        track.after(
            tools.verb(first.name), !isError, ran.verdicts.isNotEmpty() || advice != null, exec.changed, false, exec.place?.name,
            read = readStep, screenHash = if (readStep) elementsHash(exec.content["elements"] as? JsonArray) else null,
        )
        val settled = if (isError) null else settle.after(first.name, tools.ctx.tools[first.name], offScreen, args, exec.content)
        if (settled != null) {
            hooks.publishSettledCard(settled)
            emit(RunEvent.State(now(), "order_settled", RunEvent.clip("${settled.why.name}:${settled.tool}:${settled.state}")))
            // 只说了「已提交」、看不出挂单(0732 M2-23):卡上写待确认,不收尾
            if (settled.why != OrderSettle.Why.Unconfirmed && inbox?.hasSteers() != true) {
                return ToolStepOutcome.Close(Closeout.Settled)
            }
        }
        val picture = ran.picture
        val shotId = ran.shotId
        if (picture != null && shotId != null) hooks.saveMedia(shotId, picture, step, place)

        val stopNow = guards.stop ?: executor.offScreenStop
        val end = StopRules.afterAction(exec.outcome, stopNow).let { e ->
            // 比价卡已经出了、模型又用 end_not_done 收尾(某一步被拦、某家没比成):比价结果用户已经拿到,不记成失败,
            // 按办成交出(不打核实标),结局由事后判定写「只办成一部分」一类(0727 cmpcard)
            if (e is TaskState.Failed && e.kind == FailKind.GaveUp && stopNow == null && (hooks.rule("compare.card_counts_done", compareCardShown) and hooks.rule("compare.abandon_counts_done", compareCardShown))) { // 试用规则 M6-08 / M8-06(TM-5),两键同降
                emit(RunEvent.State(now(), "compare_card_settled", "end_not_done"))
                TaskState.Succeeded(e.reason, verified = false, reviewed = false)
            } else if (e is TaskState.Failed && e.kind == FailKind.GaveUp && stopNow == null && callAnswers.open.isNotEmpty()) {
                // 电话接通了、有的题没问到,模型用 end_not_done 收尾:问到的已经交给用户,不记成失败;结局判「只办成一部分」
                emit(RunEvent.State(now(), "call_settled", "end_not_done"))
                TaskState.Succeeded(e.reason, verified = false, reviewed = false)
            } else hooks.settleDeclined(e, stopNow == null)
        }
        if (end != null) {
            // 模型自己说做不成(end_not_done)时用户刚补了话:不收尾,带着这句话接着做;守卫叫停照样结束
            if (stopNow == null && exec.outcome is Outcome.Failure && inbox?.closeUnlessSteered() == false) {
                hooks.appendSteers(history, inbox)
                return ToolStepOutcome.Continue
            }
            // 守卫叫停(0732 修法 H3):不直接结束,给一次只许写小结的收尾机会
            if (hooks.holdGuard(stopNow, end)) return ToolStepOutcome.GuardBreak
            return ToolStepOutcome.Finish(end)
        }

        if (exec.images.isNotEmpty()) {
            // 读到的图片文件不是屏幕画面,不带 screenshotId;但订单结果卡补图提醒附回的是留底屏幕截图,保留各自的 screenshotId
            history += Message(
                Role.User,
                listOf(Part.Text(NoticePolicy.imageNote(verb, offScreen))) +
                    exec.images.mapIndexed { i, img -> tools.modelImage(img, if (offScreen && verb != Verb.OrderResultCard) null else exec.imageIds.getOrNull(i)) },
                Author.Huanger,
            )
        }
        // 此刻前台 App:这一步结果给的地方;结果没带地方时,打开 App / 直达链接成功就是它要打开的那个包(不用上一步留下的旧地方)
        val launched = if (verb == Verb.LaunchApp || verb == Verb.OpenLink) {
            (args["package"] as? JsonPrimitive)?.contentOrNull
                ?: (exec.content["package"] as? JsonPrimitive)?.contentOrNull
                ?: (if (verb == Verb.LaunchApp) (args["app"] as? JsonPrimitive)?.contentOrNull?.let { knowledge?.packageFor(it) } else null)
        } else null
        val hasCurrentApp = (exec.content["currentApp"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() } != null ||
            ((exec.content["screen"] as? JsonObject)?.get("currentApp") as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() } != null
        for (lookup in NoticePolicy.knowledgeAfter(verb, exec.place, !isError, launchedPkg = launched, hasCurrentApp = hasCurrentApp)) when (lookup) {
            is KnowledgeLookup.App -> knowledge?.byPackage(lookup.pkg).let { hooks.injectKnowledge(history, it) }
            // 同一份知识不会重复注入
            is KnowledgeLookup.Site -> if (visitedSites.add(lookup.host)) knowledge?.byDomain(lookup.host).let { hooks.injectKnowledge(history, it) }
        }
        // L3 → L2(回接):模型这一步做完,引擎认出页面流的页就接着做;经过和当前屏追加在这次结果(和画面)之后
        // 路书分段取:前台到了下一段的 App,先交接(收结果、撤上一段参考、缩旧屏、回放这一段的路线),再由引擎接手,最后换上这一段的路书
        val fg = exec.place?.takeIf { it.kind == PlaceKind.App }?.name
            ?: launched ?: place?.takeIf { it.kind == PlaceKind.App }?.name
        if (!isError) segs?.noteResult(exec.content.toString())
        segmentGuard?.noteToolResult(verb, fg, exec.content, isError)
        val entered = if (isError) null else segs?.enter(fg, history, executor, track)
        if (entered != null) {
            segmentGuard?.noteSegment(entered.n)
            segs?.let { hooks.onSegmentProgress(it.progress()) }
        }
        val ruled = !isError && rules.maybeRun(history)
        if (ruled) track.markRecovery()
        entered?.let { segs?.afterRules(it, history, ruled) }
        // 插话在途时不收尾:用户刚补的话可能改了要做的事
        if (inbox?.hasSteers() != true) {
            if (hooks.completionComplete()) {
                if (hooks.completedNoticed()) return ToolStepOutcome.Close(Closeout.Completed)
                hooks.markCompletedNoticed(history)
            } else if (noNewData) {
                return ToolStepOutcome.Close(Closeout.NoNewData)
            }
        }
        return ToolStepOutcome.Continue
    }

    companion object {
        private const val STEP_PAYMENT = "payment"
        private val STEP_ORDER_ACTIONS = setOf(IrrevAction.order, IrrevAction.pay, IrrevAction.submit)
        private val STEP_NO_HANDOFF_SUBTYPES = setOf("device_unavailable", "login_incomplete", "captcha_incomplete")
    }
}
