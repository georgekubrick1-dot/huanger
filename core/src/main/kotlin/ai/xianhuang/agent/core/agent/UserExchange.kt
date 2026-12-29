package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.run.byUser
import ai.xianhuang.agent.core.action.ConfirmChoice
import ai.xianhuang.agent.core.action.Refusals
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.gate.DeclareResult
import ai.xianhuang.agent.core.general.PriceTable
import ai.xianhuang.agent.core.general.RequestConfirmation
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.record.Redactor
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.tool.HandBack
import ai.xianhuang.agent.core.tool.HandBackOutcome
import ai.xianhuang.agent.core.tool.Outcome
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.Delivery
import ai.xianhuang.agent.core.run.DeliveryState
import ai.xianhuang.agent.core.run.Interaction
import ai.xianhuang.agent.core.run.LocalInteraction
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.RunProvenance
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

/**
 * 等用户:回答追问、交回接管、回答确认。等待期间对外显示等待的状态,等完换回 [running](由调用方给);
 * 用户的决定(或超时、跳过)做成这次调用的工具结果。界面经 [answerInput] 一类方法把用户的回答交进来。
 */
internal class UserExchange(
    private val tools: ToolDispatcher,
    private val confirmations: ConfirmationGate?,
    /** 等用户回答确认的时限,到时按不同意;为 null 时一直等。 */
    private val confirmTimeoutMs: Long?,
    private val inputTimeoutMs: Long,
    /** 用户本次说的话(memory_save 的引文校验用);不收集时为 null。 */
    private val utterances: () -> UserUtterances?,
    private val setState: (TaskState) -> Unit,
    private val emit: (RunEvent) -> Unit,
    private val now: () -> Long,
    /** 确认卡超时按取消(0.7.1):给了时限时,确认卡、先问卡到时没人选就按取消,只作废这一张;null 照旧等。每次弹卡时读。 */
    val cardExpiryMs: () -> Long? = { null },
    /** 到时没人选时按任务取消(用户不在收尾),不是只作废这一张卡。 */
    val cardExpiryCancelsTask: () -> Boolean = { false },
) {
    private var threadId = "local"
    private var provenance = RunProvenance()
    private var interaction: Interaction = LocalInteraction
    @Volatile var activeAsk: Delivery.Ask? = null
        private set
    @Volatile private var takeoverReply: CompletableDeferred<HandBack>? = null
    @Volatile private var inputReply: CompletableDeferred<String>? = null
    @Volatile private var confirmationReply: CompletableDeferred<ConfirmChoice>? = null
    /**
     * 上一次等用户(追问、接管、确认)到时限没人理:循环据此收尾(见 Closeout.UserAbsent),不再接着问、不再挡着别的任务。
     * 每次开始等时清掉。
     */
    @Volatile var timedOut = false
        private set

    /** 这次没人答是卡片按「超时按取消」作废的,不是用户走开了:不按用户不在收尾。 */
    fun expiredCard() { timedOut = false }
    /** 回答换成给模型的样子(带着用户屏幕时换成说明,见 [UserScreenTurns.asText]);默认原样。 */
    var answerText: suspend (String) -> String = { it }

    /**
     * 本次运行里用户在登录接管上点了「跳过」的 App(包名):对同一个 App 再交给用户登录时不再弹卡,直接按已跳过回给模型。
     * 用户中途又发话(可能改口要登录)时清掉,见 [userSpoke]。
     */
    private val skippedLogins = mutableSetOf<String>()

    fun begin(thread: String, run: RunProvenance, channel: Interaction = LocalInteraction) {
        threadId = thread
        provenance = run
        interaction = channel
        activeAsk = null
        inputSuperseded = false
        supersededText = null
        confirmationSuperseded = false
        confirmationText = null
        skippedLogins.clear()
    }

    /**
     * 用户在小窗里亲手操作过屏幕、交还了(见 [AgentLoop.noteUserOperated]),或接手付款时屏上看到了付款成功:
     * 之后的确认卡结果不再当成「用户同意了」交给模型,只告诉它用户自己操作完了、请看当前页面(0.7.1.2 问题 7)。
     */
    @Volatile private var operated = false
    fun noteUserOperated() { operated = true }
    /** 用户接手付款、交回时屏上看到付款成功(或说自己付完了):下一张确认卡不再弹,按用户自己操作完了交给模型。只管下一张。 */
    @Volatile private var paidByUser = false
    /**
     * 上一次接管交回时用户付了款:屏上看到的金额(「¥3.33」,看到成功但没对上金额为空串);没付为 null。
     * 循环取走它记成「已经付过一笔」(防重复下单、订单卡提醒),见 [takePaid]。
     */
    @Volatile private var paid: String? = null
    fun takePaid(): String? = paid.also { paid = null }

    /** 用户自己操作完了这一句(只发这一条,不再补「确认卡已同意」)。 */
    private fun userDidIt() = ToolExecution(buildJsonObject {
        put("ok", false); put("outcome", USER_OPERATED); put("approved", false)
        put("message", Feedback["user_operated_done"]); put("recoverable", true); put("counts_as_failure", false)
    })

    /** 用户中途发了新的话:之前跳过的登录不再拦(用户可能改口要登录)。 */
    fun userSpoke() { skippedLogins.clear() }

    private fun ask(kind: Delivery.Ask.Kind, text: String): Delivery.Ask =
        Delivery.Ask(UUID.randomUUID().toString(), threadId, UUID.randomUUID().toString(), kind, text)

    private suspend fun announce(ask: Delivery.Ask): DeliveryState {
        activeAsk = ask
        return interaction.publish(ask)
    }

    private fun resolve(ask: Delivery.Ask) {
        if (activeAsk?.askId == ask.askId) activeAsk = null
        interaction.resolved(ask.askId)
    }

    private fun matches(id: String?): Boolean = id == null || activeAsk?.askId == id

    fun resumeAfterTakeover(result: HandBack, askId: String? = null): Boolean =
        if (matches(askId)) takeoverReply?.complete(result) ?: false else false

    var bodyMessages: ai.xianhuang.agent.core.record.BodyMessagePublisher? = null
    private var inputOptions: List<String>? = null
    /** 正在等的这张卡上哪几项是拒绝(系统自己出的卡由出卡的一方给,见 [awaitAnswer]);回执按它说「这一步不做了」。 */
    private var inputDeclines: Set<String> = emptySet()

    /**
     * Accept and publish before unblocking execution; duplicate replies do not emit.
     * [unsure]:界面的分流没判断出这句是不是在回答这一问(0.7.3.7 D1),ask_user 的结果里如实带一句(见 [input])。
     */
    @Synchronized fun answerInput(text: String, askId: String? = null, unsure: Boolean = false): Boolean {
        val pending = inputReply ?: return false
        val ask = activeAsk ?: return false
        if (!matches(askId) || pending.isCompleted) return false
        answerRouteUnsure = unsure
        if (isPresetOption(text, inputOptions)) bodyMessages?.received(ask.askId, text, option = true,
            declined = text.trim() in inputDeclines || ai.xianhuang.agent.core.record.BodyMessagePublisher.declines(text))
        else bodyMessages?.privateAnswer(ask.askId, sensitive = asksSecret(ask.text))
        return pending.complete(text)
    }

    @Synchronized fun answerConfirmation(choice: ConfirmChoice, askId: String? = null): Boolean {
        val pending = confirmationReply ?: return false
        val ask = activeAsk ?: return false
        if (!matches(askId) || pending.isCompleted) return false
        // 卡上没给「本次任务内都允许」时界面万一传回 Task,关卡只按这一次算(ConfirmationGate.decide),回执也照这一次说
        bodyMessages?.confirmation(ask.askId, choice.approved, taskWide = choice == ConfirmChoice.Task && confirmationTaskWide)
        return pending.complete(choice)
    }

    /** 正在等的那张确认卡上有没有「本次任务内都允许」这一项(见 [ConfirmationGate.taskWide]);回执按它说。 */
    @Volatile private var confirmationTaskWide = false

    @Volatile private var confirmationSuperseded = false
    @Volatile private var inputSuperseded = false
    /** 这一问收到的回答是分流没判断出来、照回答交的(见 [answerInput]);每次新等回答前清掉。 */
    @Volatile private var answerRouteUnsure = false

    /**
     * 提问卡挂着时用户发了新的话(0.6.17 决策卡生命周期):不再干等这张卡,这次提问以「被新消息打断」交回模型,
     * 卡本身保持悬置,由模型在下一步按 [DecisionCardBlock] 作废/生效/更新/保持。没在等提问时返回 false。
     */
    @Synchronized fun supersedeInput(text: String? = null): Boolean {
        val pending = inputReply ?: return false
        if (pending.isCompleted) return false
        inputSuperseded = true
        supersededText = text
        return pending.complete(SUPERSEDED_ANSWER).also { if (!it) { inputSuperseded = false; supersededText = null } }
    }

    /** 卡挂着时插的那句话(见 [supersedeInput]);先问卡、付款卡据此交模型判断。没被插话打断为 null(取走即清)。 */
    fun takeSupersededInput(): String? {
        if (!inputSuperseded) return null
        inputSuperseded = false
        return (supersededText ?: "").also { supersededText = null }
    }

    @Volatile private var supersededText: String? = null

    /**
     * 卡上自己打的字交模型判断同意/拒绝/无关(见 [CardReplyJudge]);由 [AgentLoop] 接上。
     * 参数:卡的问题、选项、用户原话。
     */
    var cardJudge: suspend (String, List<String>, String) -> CardReplyJudge.Result = { _, _, _ -> CardReplyJudge.Result(CardReplyJudge.Verdict.Unsure, "no_judge") }

    /**
     * 等确认时用户发了话:不再干等;这句话交模型按原话判断(0.7.2.12 c-money,L-4/L-22):同意按同意,拒绝按不同意,
     * 无关或判断不了不算拒绝(不记进拒绝过的名单),交回模型先照这句话办。没有在等确认时返回 false。
     */
    @Synchronized fun supersedeConfirmation(text: String? = null): Boolean {
        val pending = confirmationReply ?: return false
        if (pending.isCompleted) return false
        confirmationSuperseded = true
        confirmationText = text
        return pending.complete(ConfirmChoice.Deny).also { if (!it) { confirmationSuperseded = false; confirmationText = null } }
    }

    @Volatile private var confirmationText: String? = null

    /** 任务结束:不再等任何回答。 */
    fun clear() {
        takeoverReply = null
        inputReply = null
        confirmationReply = null
        activeAsk = null
        inputSuperseded = false
        supersededText = null
        confirmationSuperseded = false
        confirmationText = null
    }

    /** 等用户回答追问,最多 [inputTimeoutMs](给了 [timeoutMs] 就按它);超时返回 null。用户的回答可能是验证码一类,不记。 */
    suspend fun awaitAnswer(
        prompt: String, options: List<String>?, confirm: Boolean = false, timeoutMs: Long? = null,
        payCard: ai.xianhuang.agent.core.action.PayCard? = null, payApp: String? = null, askKind: String? = null,
        inquiry: ai.xianhuang.agent.core.inquiry.Inquiry? = null,
        /** 选项里哪几项是拒绝(界面语言的原话):回执不靠字面猜。模型自己写的选项不给,照旧按字面认。 */
        declineOptions: Set<String> = emptySet(),
    ): String? {
        timedOut = false
        // 每次新等卡片前清掉上一次可能未被消费的插话标志(如应用访问禁用/未授权卡被插话顶掉后不调 takeSupersededInput),
        // 防止残留标志污染下一张「单个任务询问」卡或追问卡的正常作答(APP-8)。
        inputSuperseded = false
        supersededText = null
        answerRouteUnsure = false
        if (provenance.attendance == Attendance.Unattended) return null
        inputOptions = options
        inputDeclines = declineOptions.mapTo(HashSet()) { it.trim() }
        val pending = CompletableDeferred<String>().also { inputReply = it }
        val ask = ask(Delivery.Ask.Kind.Input, prompt)
        activeAsk = ask
        setState(TaskState.WaitingInput(prompt, options, confirm, payCard, payApp, askKind, inquiry))
        emit(RunEvent.State(now(), "waiting_input", detail(prompt)))
        return try {
            if (announce(ask) == DeliveryState.Failed) null
            else withTimeoutOrNull(timeoutMs ?: inputTimeoutMs) { pending.await() }.also { if (it == null) timedOut = true }
        } finally {
            inputReply = null
            resolve(ask)
        }.also {
            if (it == null) emit(RunEvent.State(now(), "no_answer", detail(prompt)))
            else if (inputSuperseded) Unit
            else {
                val words = UserWords.said(ai.xianhuang.agent.core.userscreen.UserScreenMessage.parse(it).words, tools)
                // 点的是 Huanger 自己写的选项(「别动，原票保留」):这是这一次的选择,不是用户的原话,不能拿来记成长期偏好,
                // 也不能拿来解除「别下单」(K12s S6:点中晃儿写的「登录后下单」选项不算用户要买)
                if (!isPresetOption(words, options)) { utterances()?.add(words); tools.ctx.purchaseBan.userSaid(words) }
                else utterances()?.addChoice(words)
            }
        }?.let { if (inputSuperseded) it else answerText(it) }
    }


    suspend fun input(o: Outcome.Input, running: TaskState): ToolExecution {
        inputSuperseded = false
        val answer = awaitAnswer(o.prompt, o.options, inquiry = o.inquiry)
        if (inputSuperseded) {
            inputSuperseded = false
            setState(running)
            emit(RunEvent.State(now(), "input_superseded", detail(o.prompt)))
            return ToolExecution(buildJsonObject {
                put("ok", false); put("error", "input_superseded"); put("card", "pending")
                put("message", Feedback["decision_card_superseded"]); put("recoverable", true); put("counts_as_failure", false)
            })
        }
        // 用户在任务里给的事实也是核查的依据
        answer?.let { tools.noteUserAnswer(o.prompt, it); userSpoke() }
        setState(running)
        // 多选一的题,回答却是「是/好/嗯」这类对不上任何选项的应答(语音、打字一样):不当成任何一个选项,让模型重新问(见 AnswerMatch)
        val words = answer?.let { ai.xianhuang.agent.core.userscreen.UserScreenMessage.parse(it).words }
        if (answer != null && words != null && AnswerMatch.vague(o.prompt, o.options, words)) {
            emit(RunEvent.State(now(), "answer_ambiguous", detail(words)))
            return ToolExecution(buildJsonObject {
                put("ok", false); put("error", "ambiguous_answer"); put("user_said", words.take(200))
                o.options?.let { put("options", kotlinx.serialization.json.JsonArray(it.map(::JsonPrimitive))) }
                put("message", Feedback["ambiguous_answer"]); put("recoverable", true); put("counts_as_failure", false)
            })
        }
        val unsure = answer != null && answerRouteUnsure
        answerRouteUnsure = false
        if (unsure) emit(RunEvent.State(now(), "answer_route_unsure", ""))
        return ToolExecution(buildJsonObject {
            if (answer != null) { put("ok", true); put("answer", answer); if (unsure) put("routing", Feedback["answer_route_unsure"]) }
            else { put("ok", false); put("error", "no_answer"); put("message", INPUT_TIMEOUT_MESSAGE); put("recoverable", true); put("counts_as_failure", false) }
        })
    }

    /**
     * 等用户交回;只有用户主动取消任务(aborted)时返回 null。等待不超时,避免仍需用户处理时丢掉任务现场。
     * 无人在场、子任务或没送达时返回 [TAKEOVER_UNAVAILABLE],让模型换个办法或说明卡在哪(移植 Mika #1543)。
     */
    suspend fun takeover(o: Outcome.Takeover, running: TaskState): ToolExecution? {
        timedOut = false
        if (provenance.attendance == Attendance.Unattended || provenance.origin == RunOrigin.Child)
            return unavailableTakeover(o, running, Feedback["takeover_unattended"], durationMs = 0L)
        // 用户在这个 App 上已经跳过一次登录:不再弹卡,直接按已跳过回给模型
        if (o.reason == LOGIN && o.app != null && o.app in skippedLogins) {
            emit(RunEvent.State(now(), "takeover_already_skipped", detail(o.app)))
            return ToolExecution(buildJsonObject {
                put("ok", false); put("outcome", HandBackOutcome.skipped.name); put("reason", "takeover_skipped")
                put("skippedByUser", true); put("alreadySkipped", true); put("app", o.app)
                put("counts_as_failure", false); put("note", SKIPPED_AGAIN_NOTE)
            })
        }
        val pending = CompletableDeferred<HandBack>().also { takeoverReply = it }
        val ask = ask(Delivery.Ask.Kind.Takeover, o.message)
        activeAsk = ask
        setState(TaskState.WaitingTakeover(o.reason, o.message, o.item, o.amount, o.address, o.permission))
        // 交出那一刻屏上有没有验证页 / 登录墙(VerifyPage):风控判定只认这一条,不认模型写的话(0724 §7-9)
        emit(RunEvent.State(now(), TAKEOVER_SCREEN, o.screen ?: NO_BLOCKER))
        val since = now()
        val back = try {
            // 没送达,但这期间已经有了结局(副屏上看到付款成功、用户在别处交回):以那个结局为准
            if (announce(ask) == DeliveryState.Failed && !pending.isCompleted) null
            else {
                emit(RunEvent.State(now(), "waiting_takeover", detail(o.message)))
                // 付款交到用户手里了:这笔订单的同意到此为止(下一单重新算)
                if (o.reason == "payment") confirmations?.closeOrder()
                pending.await()
            }
        } finally { takeoverReply = null; resolve(ask) }
            ?: return unavailableTakeover(o, running, Feedback["takeover_undelivered"], durationMs = now() - since)
        if (back.superseded) {
            // 用户在等接管时发了新指令:以它为准。新指令在收件箱里,下一步就交给模型
            emit(RunEvent.Takeover(now(), o.reason, "superseded", now() - since, null))
            setState(running)
            return ToolExecution(buildJsonObject {
                put("ok", false); put("outcome", "superseded"); put("reason", "new_instruction")
                put("counts_as_failure", false); put("note", SUPERSEDED_NOTE)
            })
        }
        back.note?.let { utterances()?.add(it) }
        // 交回的结果本身就是「用户操作完了,请看页面」:不再另补一条亲手操作的提醒;付了款的,之后的确认卡不再当成同意
        operated = false
        paidByUser = back.outcome == HandBackOutcome.complete && (back.paidAmount != null || (o.reason == "payment" && back.userFinished))
        paid = if (paidByUser) back.paidAmount.orEmpty() else null
        if (back.outcome == HandBackOutcome.timeout) timedOut = true
        tools.noteTakeover(o.reason, back)
        val outcome = when {
            back.paidAmount != null && back.outcome == HandBackOutcome.complete -> "payment_seen"
            back.userFinished && back.outcome == HandBackOutcome.complete -> "user_finished"
            else -> back.outcome.name
        }
        emit(RunEvent.Takeover(now(), o.reason, outcome, back.durationMs ?: (now() - since), back.inputCount))
        if (back.outcome == HandBackOutcome.aborted) return null
        if (back.outcome == HandBackOutcome.skipped && o.reason == LOGIN) o.app?.let { skippedLogins += it }
        setState(running)
        return ToolExecution(buildJsonObject {
            put("outcome", back.outcome.name)
            if (back.outcome == HandBackOutcome.complete) {
                put("ok", back.appReturnFailure == null)
                put("durationMs", back.durationMs ?: (now() - since))
                back.inputCount?.let { put("inputCount", it) }
                back.stoppedAt?.let { put("stoppedAt", it) }
                put("note", HANDBACK_NOTE)
                if (back.pageRefreshed) {
                    put("pageRefreshed", true)
                    if (back.pageBefore.isNotEmpty()) put("pageBefore", kotlinx.serialization.json.JsonArray(back.pageBefore.map(::JsonPrimitive)))
                    put("pageRefreshedNote", PAGE_REFRESHED_NOTE)
                }
                if (back.userFinished) { put("userFinished", true); put("instruction", USER_FINISHED_PROMPT) }
                back.paidAmount?.let { amount ->
                    put("paymentSeen", true)
                    put("seenOnScreen", listOfNotNull(back.paidPhrase, amount).joinToString(" "))
                    put("instruction", Feedback.format("payment_seen_prompt", "amount" to amount))
                }
                back.note?.takeIf { it.isNotBlank() }?.let { put("userNote", it) }
            } else if (back.outcome == HandBackOutcome.skipped) {
                // 用户点「跳过」是明确不要这一步,和没人理(超时)不同:登录、付款不能换个法子再做(XH1-001:跳过登录后又去试微信登录、重发验证码);
                // 人机验证、被拦这类只是跳过这一步,不是放弃任务:先看屏(可能已经过了),能换路就接着做(0.6.14 S6:跳过美团验证后直接收尾)
                put("ok", false); put("reason", "takeover_skipped"); put("skippedByUser", true)
                put("counts_as_failure", false)
                put("note", if (o.reason == LOGIN || o.reason == "payment") SKIPPED_NOTE else SKIPPED_STEP_NOTE)
            } else {
                put("ok", false); put("reason", "takeover_timeout")
                put("counts_as_failure", false)
                put("note", NO_HANDBACK_NOTE)
            }
            // 用户已经交回,但目标 App 没能回到晃儿的屏:照实告诉模型,让它重开或换路,不算失败(Mika #840)
            back.appReturnFailure?.let {
                put("error", ai.xianhuang.agent.core.gate.TargetAppRestoreFailed.CODE)
                put("message", it)
                put("recoverable", true)
                put("counts_as_failure", false)
            }
        })
    }

    /** 接管没能送到用户手里(无人在场、子任务、送达失败):不取消任务,把原因告诉模型。 */
    private fun unavailableTakeover(o: Outcome.Takeover, running: TaskState, message: String, durationMs: Long): ToolExecution {
        tools.noteTakeoverUnavailable(o.reason)
        emit(RunEvent.Takeover(now(), o.reason, "unavailable", durationMs, null))
        setState(running)
        return ToolExecution(buildJsonObject {
            put("ok", false); put("outcome", "unavailable"); put("error", TAKEOVER_UNAVAILABLE); put("reason", TAKEOVER_UNAVAILABLE)
            put("message", message); put("recoverable", false); put("counts_as_failure", false); put("note", NO_HANDBACK_NOTE)
        })
    }

    /** 申报和前台对得上就等用户回答(到时限按不同意,可取消);工具结果就是用户的决定。 */
    suspend fun confirm(o: Outcome.Confirm, step: Int, running: TaskState): ToolExecution {
        val g = confirmations ?: return ToolExecution(buildJsonObject {
            put("ok", false); put("error", "unknown_tool"); put("tool", RequestConfirmation.name)
            put("message", Feedback["confirmation_unavailable"]); put("recoverable", true)
        })
        val r = o.request
        // 正在放行的同一笔订单(收银台、选卡时又申报了一次):不再问用户,也不在运行过程里再记一条
        if (g.sameOrder(r)) return ToolExecution(buildJsonObject {
            put("ok", true); put("approved", true); put("message", Feedback["confirmation_same_order"])
        })
        fun event(decision: String?) = RunEvent.Confirmation(now(), r.action.name, detail(r.target), detail(r.content), r.amount?.let(::detail), decision)
        // 用户刚自己接手操作过(付了款、改了页面):不再弹卡问「同意吗」,只告诉模型用户自己操作完了、请看当前页面
        if (paidByUser) {
            paidByUser = false
            emit(event(USER_OPERATED))
            return userDidIt()
        }
        fun error(code: String, message: String, recoverable: Boolean) = ToolExecution(buildJsonObject {
            put("ok", false); put("error", code); put("message", message)
            put("recoverable", recoverable); put("counts_as_failure", false)
        })
        fun turns() = utterances()?.events?.size ?: 0
        // 不花钱的删除卡上多给「本次任务内都允许」(ADR 0062);花钱的、取消订单、解约这类没有
        val taskWide = ai.xianhuang.agent.core.gate.ConfirmationGate.taskWide(r)
        when (g.declare(r, o.foregroundApp, step, turns(), taskWide)) {
            // 同一对象的删除刚同意过(那次同意因对象写法对不上屏幕作废):沿用,不再弹卡(0.7.2.9 r2 A6)
            DeclareResult.Reused -> {
                emit(event("reused"))
                return ToolExecution(buildJsonObject {
                    put("ok", true); put("approved", true); put("message", CONFIRMATION_APPROVED)
                })
            }
            DeclareResult.Mismatch -> {
                emit(event("mismatch"))
                return ToolExecution(buildJsonObject {
                    put("ok", false); put("error", "confirmation_mismatch")
                    put("message", Feedback.format("confirm_app_mismatch", "app" to r.app, "foreground" to (o.foregroundApp ?: "unknown")))
                    put("recoverable", true)
                })
            }
            DeclareResult.Declined -> {
                emit(event("declined_before"))
                return error("confirmation_declined", CONFIRMATION_DECLINED, recoverable = false)
            }
            DeclareResult.Expired -> {
                emit(event("timed_out_before"))
                return error(CONFIRMATION_TIMED_OUT_CODE, CONFIRMATION_TIMED_OUT, recoverable = true)
            }
            DeclareResult.Unsupported -> return error("payment_requires_takeover", Refusals.PAYMENT_TAKEOVER, recoverable = true)
            DeclareResult.Pending -> Unit
        }
        if (provenance.attendance == Attendance.Unattended || provenance.origin == RunOrigin.Child) {
            g.decide(ConfirmChoice.Deny, step)
            emit(event("declined_unattended"))
            return error("confirmation_declined", CONFIRMATION_DECLINED, recoverable = false)
        }
        // 付款只在手机上同意:渠道、定时、MCP 发起的任务不问
        if (!provenance.origin.byUser) {
            g.decide(ConfirmChoice.Deny, step)
            emit(event("declined_remote"))
            return error("confirmation_declined", CONFIRMATION_DECLINED, recoverable = false)
        }
        timedOut = false
        operated = false
        confirmationTaskWide = taskWide
        val pending = CompletableDeferred<ConfirmChoice>().also { confirmationReply = it }
        val ask = ask(Delivery.Ask.Kind.Confirm, "${r.action.name}: ${r.target} ${r.content}")
        activeAsk = ask
        setState(TaskState.WaitingConfirmation(r, taskWide))
        emit(event(null))
        // 没人回答(不在手机旁)就按不同意,绝不自动同意;开着「确认卡超时按取消」时按它的时限,只作废这一张卡
        val expiry = cardExpiryMs()
        val timeout = expiry ?: if (provenance.attendance == Attendance.Reachable) confirmTimeoutMs ?: AgentLoop.USER_WAIT_LIMIT_MS else confirmTimeoutMs
        val answer = try {
            if (announce(ask) == DeliveryState.Failed) null
            else if (timeout == null) pending.await() else withTimeoutOrNull(timeout) { pending.await() }
        } finally { confirmationReply = null; resolve(ask) }
        // 卡挂着时用户没在卡上点、自己接手操作了(0.7.1.1 美团:自己付完后又补成「用户同意了」,晃儿答了两遍):
        // 这张卡不算同意,只告诉模型用户自己操作完了、请看当前页面
        if (operated || paidByUser) {
            operated = false
            paidByUser = false
            timedOut = false
            g.decide(ConfirmChoice.Deny, step)
            setState(running)
            emit(event(USER_OPERATED))
            return userDidIt()
        }
        // 卡挂着时用户打了字(插话):交模型按原话判断,不再一律记成不同意(0.7.2.12 c-money,L-4/L-22)
        var judged: CardReplyJudge.Verdict? = null
        if (confirmationSuperseded) {
            val words = confirmationText?.trim().orEmpty()
            confirmationText = null
            if (words.isNotEmpty()) {
                val q = "${r.action.name}: ${r.target} ${r.content} ${r.amount.orEmpty()}".trim()
                val j = cardJudge(q, listOf("同意这一次", "不同意"), words)
                emit(RunEvent.State(now(), "card_reply_judged", detail(j.detail(words))))
                judged = j.verdict
            }
        }
        if (judged == CardReplyJudge.Verdict.Agree || judged == CardReplyJudge.Verdict.Refuse) confirmationSuperseded = false
        val choice = if (judged == CardReplyJudge.Verdict.Agree) ConfirmChoice.Once else answer ?: ConfirmChoice.Deny
        val superseded = confirmationSuperseded
        if (answer == null && !superseded && judged == null && (expiry == null || cardExpiryCancelsTask())) timedOut = true
        // 没人答(超时)不是拒绝(0.7.2.9 13R A3:记录是 timed_out,模型却收到 declined,对用户说「你选择了不同意」)
        val unanswered = answer == null && !confirmationSuperseded && judged == null
        // 插话判成无关、判断不了:不记成拒绝;按「没答」记,用户说过话后再申报会重新弹卡
        g.decide(choice, step, timedOut = unanswered || superseded, userTurns = turns())
        setState(running)
        // 卡上的选择按原因码计数(规则遥测,只有码和次数;见 core/rules/CardReasons.kt)。插话判成同意/拒绝按同意/取消计,判不了按改口计
        ai.xianhuang.agent.core.rules.CardReasons.answered(when {
            superseded -> ai.xianhuang.agent.core.rules.CardReasons.Choice.Rephrase
            choice.approved -> ai.xianhuang.agent.core.rules.CardReasons.Choice.Continue
            answer == null && judged == null -> ai.xianhuang.agent.core.rules.CardReasons.Choice.Timeout
            else -> ai.xianhuang.agent.core.rules.CardReasons.Choice.Cancel
        }, r.action.name)
        if (superseded) {
            confirmationSuperseded = false
            emit(event("superseded"))
            return error("confirmation_superseded", Feedback["confirmation_superseded"], recoverable = true)
        }
        emit(event(when {
            judged == CardReplyJudge.Verdict.Agree -> "approved"
            judged == CardReplyJudge.Verdict.Refuse -> "declined"
            answer == null -> "timed_out"
            choice.approved -> "approved"
            else -> "declined"
        }))
        // 确认卡上写了价格变化(见 PriceTable.change):结果里也带上,模型据此说清是按哪个价同意或不同意的
        val changed = r.priceChange?.let { c ->
            "${PriceTable.time(c.beforeAt, tools.ctx.zone)} ${PriceTable.fmt(c.before)} → ${PriceTable.fmt(c.now)}"
        }
        return if (choice.approved) ToolExecution(buildJsonObject {
            put("ok", true); put("approved", true)
            put("message", if (g.orderOpen) Feedback["confirmation_approved_order"] else CONFIRMATION_APPROVED)
            // 拨号的同意:结果里写明电话还没拨、下一步是哪个工具(真机上模型拿到通用的那句后去查状态,把上一通的结果当成了这一通)
            if (r.app == ai.xianhuang.agent.core.action.ConfirmDecision.CALL_CONFIRM) {
                put("dialed", false); put("next", ai.xianhuang.agent.core.action.ConfirmDecision.CALL_DIAL_TOOL)
            }
            changed?.let { put("priceChange", it) }
        })
        else if (unanswered) ToolExecution(buildJsonObject {
            put("ok", false); put("error", CONFIRMATION_TIMED_OUT_CODE); put("message", CONFIRMATION_TIMED_OUT)
            put("recoverable", true); put("counts_as_failure", false)
            changed?.let { put("priceChange", it) }
        })
        // 用户在卡上选了拒绝(或卡挂着时说的话判成拒绝):说明写清拒绝的是这件事本身,换一条路、让用户代做都算同一件事(0.7.3.4 真机 F-04)
        else ToolExecution(buildJsonObject {
            put("ok", false); put("error", "confirmation_declined"); put("message", CONFIRMATION_DECLINED_BY_USER)
            put("recoverable", false); put("counts_as_failure", false)
            changed?.let { put("priceChange", it) }
        })
    }

    private fun detail(s: String) = RunEvent.clip(Redactor.text(s))

    companion object {
        /** 接管没送到用户手里时工具结果的 error。 */
        const val TAKEOVER_UNAVAILABLE = "takeover_unavailable"
        val INPUT_TIMEOUT_MESSAGE: String get() = Feedback["no_answer_message"]
        val HANDBACK_NOTE: String get() = Feedback["handback_note"]
        val NO_HANDBACK_NOTE: String get() = Feedback["no_handback_note"]
        /** 换屏时页面被系统重建过(色域不同):交回后先回到用户停下的那页。 */
        val PAGE_REFRESHED_NOTE: String get() = Feedback["takeover_page_refreshed"]
        val SKIPPED_NOTE: String get() = Feedback["takeover_skipped_note"]
        val SKIPPED_STEP_NOTE: String get() = Feedback["takeover_skipped_step"]
        val SKIPPED_AGAIN_NOTE: String get() = Feedback["takeover_skipped_again"]
        private const val LOGIN = "login"
        /** 进入接管时记一条:detail 是屏上看得出的验证页 / 登录墙依据,看不出写 [NO_BLOCKER]。评测风控停跑只认它。 */
        const val TAKEOVER_SCREEN = "takeover_screen"
        const val NO_BLOCKER = "none"
        /** 确认卡挂着时用户自己接手操作了:结果里的 outcome。 */
        const val USER_OPERATED = "user_operated"
        /** [supersedeInput] 交给等待中的提问的占位回答;只在本类里认。 */
        private const val SUPERSEDED_ANSWER = "\u0000superseded"
        val SUPERSEDED_NOTE: String get() = Feedback["takeover_superseded"]
        val USER_FINISHED_PROMPT: String get() = Feedback["user_finished_prompt"]
        val CONFIRMATION_DECLINED: String get() = Feedback["confirmation_declined"]
        /** 用户在确认卡上选了拒绝(这一张卡真的给用户看了、用户说了不):拒绝的是这件事本身,见 feedback/loop.md 同名条。 */
        val CONFIRMATION_DECLINED_BY_USER: String get() = Feedback["confirmation_declined.by_user"]
        /** 确认卡到时没人答:这一步没做,但不是用户拒绝;用户再说话后可以重新问。 */
        const val CONFIRMATION_TIMED_OUT_CODE = "confirmation_timed_out"
        val CONFIRMATION_TIMED_OUT: String get() = Feedback["confirmation_timed_out"]
        val CONFIRMATION_APPROVED: String get() = Feedback["confirmation_approved"]

        private val SECRET_ASK = Regex("密码|口令|验证码|校验码|动态码|短信码|身份证|证件号|银行卡|卡号|CVV|安全码|password|passcode|verification code|otp", RegexOption.IGNORE_CASE)

        /** 这张提问卡问的是不是敏感输入(密码、验证码、证件、卡号):是才在回执里说不复述。 */
        internal fun asksSecret(prompt: String): Boolean = SECRET_ASK.containsMatchIn(prompt)

        /** 回答和某个预设选项一字不差(去首尾空白、全半角统一后)。 */
        internal fun isPresetOption(answer: String, options: List<String>?): Boolean {
            if (options.isNullOrEmpty()) return false
            fun n(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC).trim()
            val a = n(answer)
            return options.any { n(it) == a }
        }
    }
}
