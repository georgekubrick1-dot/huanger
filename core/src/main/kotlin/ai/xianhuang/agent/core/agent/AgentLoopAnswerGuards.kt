package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.followup.DeliveryFollowup
import ai.xianhuang.agent.core.general.PriceTableCheck
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.order.CompareCardCheck
import ai.xianhuang.agent.core.order.DeliveryResult
import ai.xianhuang.agent.core.order.OrderCardCheck
import ai.xianhuang.agent.core.order.PriceCompareResult
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.record.Redactor
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.run.RunInbox
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.tool.ResultHandoff
import ai.xianhuang.agent.core.tool.ToolDispatcher

/** Result of evaluating a plain-text (no-tool) model reply. */
internal sealed interface TextReplyOutcome {
    data object Continue : TextReplyOutcome
    data class Finish(val state: TaskState) : TextReplyOutcome
}

/**
 * Per-run plain-text (no-tool) reply guard state & validation pipeline extracted from [AgentLoop.loop].
 * Preserves the exact guard sequence and single-bounce semantics, and hosts [segmentGuard] (S1-P1).
 */
internal class AgentLoopAnswerGuards(
    private val tools: ToolDispatcher,
    private val provenance: RunProvenance,
    private val readOnlyRun: Boolean,
    private val reviewFinalAnswer: Boolean,
    private val threadHadAgenda: Boolean,
    private val beforeAccept: suspend (String) -> BeforeAccept,
    private val emit: (RunEvent) -> Unit,
    private val now: () -> Long,
) {
    var emptyNudged = false
    var followUpNudged = false
    var resultReadNudged = false
    var languageNudged = false
    var rawOutputNudged = false
    var reminderReplyNudged = false
    var agendaClaimNudged = false
    var alarmClaimNudged = false
    var rememberNudged = false
    var steerReportNudged = false
    var rememberClaimChecked = false
    var priceTableNudged = false
    var followupNudged = false
    var orderCardNudged = false
    var compareCardNudged = false
    var leakNudged = false
    var announcedNudges = 0
    var segmentGuard: AgentLoopSegmentGuard? = null
    /** 没办完关卡(0.7.3.11);没有目标核对模型时为 null。 */
    var unfinishedGuard: UnfinishedGuard? = null
    /** 列表类答复交出前的条目核对(见 [ListAnswerGuard])。 */
    var listGuard: ListAnswerGuard? = null

    /** Resets per-turn leak/empty nudge flags once the model executes a real tool call ([tool] is the one that runs). */
    fun onActionCall(tool: String? = null) {
        emptyNudged = false
        leakNudged = false
        unfinishedGuard?.onAction(read = tool != null && tools.parallelRead(tool))
    }

    data class Callbacks(
        val ctx: ContextBuilder,
        val cardActNudged: () -> Boolean,
        val markCardActNudged: () -> Unit,
        val keepFinished: suspend (MutableList<Message>, RunInbox?) -> Boolean,
        val owedFollowUp: (String?) -> String?,
        val readNudgeLive: (Boolean) -> Boolean,
        val clearShownDraft: () -> Unit,
        val rule: (String, Boolean) -> Boolean,
        val ruledAgenda: (String?) -> String?,
        val retiredReminder: (Boolean) -> Boolean,
        val retiredAlarm: (Boolean) -> Boolean,
        val alarmSet: () -> Boolean,
        val liveAgenda: () -> Pair<List<String>, Int>,
        val rememberCheck: (String, Boolean, Boolean) -> RememberCheck?,
        /** 本轮并进来的插话里,这份回答几乎没提到的那些(见 [SteerReport]);没有为空。 */
        val steersOwed: (String) -> List<String> = { emptyList() },
        val conclude: suspend (String, String, Int, ReviewFacts, MutableList<Message>) -> TaskState?,
        /** 被「补一件事」的提醒退回的回答留着,交出时一起出(见 [AnswerCarry]);其他退回不留。 */
        val carry: AnswerCarry = AnswerCarry(),
        /** 留住时调:这份不再单独发成过程气泡。 */
        val onHeld: () -> Unit = {},
        /** 不再留时调:[AnswerCarry.drop] 交回的那份照旧发成过程气泡。 */
        val onDropped: (String) -> Unit = {},
        /** 被「回答了却什么也没做」的提醒退回时调:这段话先不发成过程气泡,等下一条回复定(见 [FollowUpDraft])。 */
        val deferDraft: () -> Unit = {},
        /** 这段文字交出前要按目标核对时,给出核对看的读屏证据;不核对(不是要动手办事的任务等)为 null(见 [UnfinishedGuard])。 */
        val goalEvidence: suspend (List<Message>) -> String? = { null },
        /** 这段文字是在答用户中途顺口的一问(见 [TaskSpec.sideQuestion]):被核对退回去接着办时,答的这段照样留给用户看。 */
        val answersAside: () -> Boolean = { false },
        /** 这段答复是查到的一串条目时,用户要哪一类、几个;不是列表、不该核对为 null。 */
        val listAsk: () -> ListAsk? = { null },
        /** 只读的查询任务:答复里自己写的总数和条目要不要数(见 [ListAnswerGuard])。 */
        val countsList: () -> Boolean = { listAsk() != null },
    )

    /**
     * 处理一次不带调用的回复。退回(Continue)时:是留回答的那几类([keep] 留过)就留着,
     * 别的退回不留(要求改写的,改写后的回答单独交出)。
     */
    suspend fun handle(
        task: String, text: String, step: Int, reply: ModelReply, history: MutableList<Message>, inbox: RunInbox?,
        specs: List<ToolSpec>, everything: List<ToolSpec>, toolless: Boolean, cardHint: CardDisposition?, answered: String?,
        acted: Boolean, paymentHandedOver: Boolean, followupCalled: Boolean, orderCardShown: Boolean, compareCardShown: Boolean,
        pickedSkills: List<String>, handoff: ResultHandoff, currentFacts: ReviewFacts, latestWords: String, userDeclined: Boolean,
        segmentOutcomes: Map<Int, Boolean>, cb: Callbacks,
    ): TextReplyOutcome {
        val holds = cb.carry.holds
        val out = handleText(task, text, step, reply, history, inbox, specs, everything, toolless, cardHint, answered, acted,
            paymentHandedOver, followupCalled, orderCardShown, compareCardShown, pickedSkills, handoff, currentFacts, latestWords,
            userDeclined, segmentOutcomes, cb)
        if (out is TextReplyOutcome.Continue && cb.carry.holds == holds) cb.carry.drop()?.let(cb.onDropped)
        return out
    }

    /** 补跟进、出结果卡这类退回:被退回的回答留着(见 [AnswerCarry])。 */
    private fun keep(cb: Callbacks, text: String) { if (cb.carry.hold(text)) cb.onHeld() }

    private suspend fun handleText(
        task: String,
        text: String,
        step: Int,
        reply: ModelReply,
        history: MutableList<Message>,
        inbox: RunInbox?,
        specs: List<ToolSpec>,
        everything: List<ToolSpec>,
        toolless: Boolean,
        cardHint: CardDisposition?,
        answered: String?,
        acted: Boolean,
        paymentHandedOver: Boolean,
        followupCalled: Boolean,
        orderCardShown: Boolean,
        compareCardShown: Boolean,
        pickedSkills: List<String>,
        handoff: ResultHandoff,
        currentFacts: ReviewFacts,
        latestWords: String,
        userDeclined: Boolean,
        segmentOutcomes: Map<Int, Boolean>,
        cb: Callbacks,
    ): TextReplyOutcome {
        val ctx = cb.ctx
        // 已经给出一段完整的最终回答时,在途的插话不再塞进这一轮(否则这一轮只答了前一句,插的那句没人管):
        // 交出这个回答,插话留在收件箱里,收尾时交给下一轮(见 RunInbox.close)。不是完整回答时照旧收下接着做。
        val complete = text.isNotEmpty() && reply.stopReason != StopReason.MaxTokens
        if (!complete && cb.keepFinished(history, inbox)) return TextReplyOutcome.Continue
        // 空回复、被输出上限截断的半截话不是回答:提醒一次,再这样就结束
        if (text.isEmpty() || reply.stopReason == StopReason.MaxTokens) {
            val n = TurnPolicy.afterEmpty(emptyNudged, truncated = text.isNotEmpty()) ?: return TextReplyOutcome.Finish(StopRules.noAnswer())
            emptyNudged = true
            history += ctx.notice(n.source, n.text)
            return TextReplyOutcome.Continue
        }
        emptyNudged = false
        // 决策卡悬置时用户提了新的可执行需求(规则建议作废/生效),模型却只回一句、没有动作:退回一次去做(大莲花 2026-11-14)
        if (!cb.cardActNudged() && !toolless && specs.isNotEmpty() && cardHint != null &&
            (cardHint.action == CardAction.Void || cardHint.action == CardAction.Choose)
        ) {
            cb.markCardActNudged()
            emit(RunEvent.State(now(), "decision_card_act_nudge", cardHint.cardId))
            history += ctx.notice("decision_card", Feedback["decision_card_act"])
            return TextReplyOutcome.Continue
        }
        // 工具调用原样漏成了文字(服务端没解析成调用):不是回答。退回一次,经工具接口重新调用;
        // 紧接着又漏就结束,不把原样的标记交给用户
        val leaked = LeakedToolCall.find(text, everything.map { it.name })
        if (leaked != null) {
            if (leakNudged) return TextReplyOutcome.Finish(StopRules.toolCallAsText())
            leakNudged = true
            emit(RunEvent.State(now(), "tool_call_as_text", RunEvent.clip(leaked)))
            TurnPolicy.leakedToolCall(leaked).let { history += ctx.notice(it.source, it.text) }
            return TextReplyOutcome.Continue
        }
        // 用户刚同意或回答了什么、之后却什么也没做:先提醒一次照做或说明为什么不做;之后照常核对
        // (这时嘴上说「我现在去发送」也由这条更具体的提醒管,不再另提)
        val owed = cb.owedFollowUp(answered).takeIf { !followUpNudged }
        if (owed != null) {
            followUpNudged = true
            TurnPolicy.followUp(owed).let { history += ctx.notice(it.source, it.text) }
            // 模型多半只是把同样的意思再写一遍(0.7.3.5:卡上选了「算了」,连回两段一样的收尾话):这段先不发成过程气泡,
            // 下一条回复覆盖了它就不留。更早留着的那份回答先照旧发掉,顺序不变。
            // 末尾说「我先看看……」这类马上要动手的,接下来多半真去做:照原样当场留下,不动
            cb.carry.drop()?.let(cb.onDropped)
            if (LeakedToolCall.announced(text) == null) cb.deferDraft()
            return TextReplyOutcome.Continue
        }
        // S1-P1 (#89): 多段任务还有未执行/未访问的必需段、模型却发了纯文字(如段间过渡句)且未说明无法继续或交还用户:
        // 退回一次提醒继续剩余段(每个未完成段集至多一次、全程硬上限 MAX_NUDGES,不死循环)
        if (!readOnlyRun) {
            val segBounce = segmentGuard?.check(
                text = text,
                outcomes = segmentOutcomes,
                acted = acted,
                toolless = toolless,
                hasTools = specs.isNotEmpty(),
                userDeclined = userDeclined,
            )
            if (segBounce != null) {
                emit(RunEvent.State(now(), AgentLoopSegmentGuard.EVENT, RunEvent.clip(segBounce.detail)))
                history += ctx.notice(AgentLoopSegmentGuard.SOURCE, segBounce.notice)
                return TextReplyOutcome.Continue
            }
        }
        // 和漏成文字同一类的没调成:末尾说「我再点一下」却没调用。退回让它真的调用或说明不做;
        // 整个任务最多 ANNOUNCED_LIMIT 次,到了就放行照常核对。只回答的那一轮(没给工具)不追问
        val announced = if (!toolless && specs.isNotEmpty() && announcedNudges < LeakedToolCall.ANNOUNCED_LIMIT)
            LeakedToolCall.announced(text) else null
        if (announced != null) {
            announcedNudges++
            emit(RunEvent.State(now(), "tool_call_announced", RunEvent.clip(Redactor.text(announced))))
            TurnPolicy.announcedToolCall(announced).let { history += ctx.notice(it.source, it.text) }
            return TextReplyOutcome.Continue
        }
        // 有候选价格表时,回答要写出表里的最低价,不能写被更正掉的旧价;不对退回一次(确定性,不调模型)
        if (!priceTableNudged) {
            val off = PriceTableCheck.mismatch(text, tools.ctx.priceTable, tools.ctx.purchaseBudget)
            if (off != null) {
                priceTableNudged = true
                emit(RunEvent.State(now(), "price_table_mismatch", RunEvent.clip(Redactor.text(off))))
                history += ctx.notice("price_table", off)
                return TextReplyOutcome.Continue
            }
        }
        // 下了外卖单却没建跟进:收下回答前提醒一次(开关关着时工具不建,模型照实收尾即可)
        if (!followupNudged && tools.ctx.config.followup?.enabled() == true && tools.definitions().any { it.name == "order_followup" } &&
            DeliveryFollowup.shouldNudge(task, text, paymentHandedOver, followupCalled)
        ) {
            followupNudged = true
            emit(RunEvent.State(now(), "delivery_followup_nudge", ""))
            history += ctx.notice("delivery_followup", Feedback["delivery_followup_nudge"])
            keep(cb, text)
            return TextReplyOutcome.Continue
        }
        // 下单类任务说下好了单却没出订单结果卡:收下回答前提醒一次(工具没加载就先加载上)
        // 0.7.1.2 问题 3:看事实(点过下单或付款、确认卡同意过、用户接手付了款),不看回答怎么说
        if (!orderCardNudged && OrderCardCheck.shouldNudge(tools.ctx.orderFacts, orderCardShown) &&
            (tools.loadOrderCard() || tools.definitions().any { it.name == DeliveryResult.TOOL })
        ) {
            orderCardNudged = true
            emit(RunEvent.State(now(), "order_card_nudge", ""))
            history += ctx.notice("order_result_card", Feedback["order_result_card_nudge"])
            keep(cb, text)
            return TextReplyOutcome.Continue
        }
        // 比价任务回答里比了两家以上的价却没出比价卡:收下回答前提醒一次(工具没加载就先加载上)
        if (!compareCardNudged && CompareCardCheck.shouldNudge(task, text, compareCardShown, pickedSkills) &&
            (tools.loadCompareCard() || tools.definitions().any { it.name == PriceCompareResult.TOOL })
        ) {
            compareCardNudged = true
            emit(RunEvent.State(now(), "compare_card_nudge", ""))
            history += ctx.notice("price_compare_card", Feedback["price_compare_card_nudge"])
            keep(cb, text)
            return TextReplyOutcome.Continue
        }
        val before = beforeAccept(text)
        if (before is BeforeAccept.Continue) {
            history += ctx.notice(Feedback["before_accept_source"], before.note)
            return TextReplyOutcome.Continue
        }
        // 这里只看结构化结果是否已获交付许可，不把成稿再送去目标核对。
        if (handoff.holdsAnswer(acted)) {
            history += ctx.notice("results", Feedback["results_required"])
            return TextReplyOutcome.Continue
        }
        if (!reviewFinalAnswer && cb.readNudgeLive(currentFacts.unreadChange) && !resultReadNudged) {
            resultReadNudged = true
            history += ctx.notice("operation_result", "The result of the last action has not been read yet. Look at the current screen first to confirm the actual state, then answer; if it cannot be read, say so plainly.")
            return TextReplyOutcome.Continue
        }
        // 回答的正文不是用户最近那句的语言:退回一次整段改写;改写后还不对照样交出
        if (!languageNudged) {
            val mismatch = ReplyLanguage.mismatch(latestWords, text)
            if (mismatch != null) {
                languageNudged = true
                // 同一份回答整段改写成另一种语言,旧语言那份不留成过程气泡(0.7.0.0 回归 g5-C:中英两段重复回答)
                cb.clearShownDraft()
                TurnPolicy.language(mismatch).let { history += ctx.notice(it.source, it.text) }
                return TextReplyOutcome.Continue
            }
        }
        // 回答是原样的 JSON 或界面元素(外卖跟进把条件检查的格式抄给了用户):退回一次整理成自然语言。
        // 只读的条件检查、子任务本来就该输出 JSON,不查;用户自己要 JSON、代码时也不查
        if (!rawOutputNudged && provenance.origin != RunOrigin.Child && !readOnlyRun &&
            !RawOutput.userAsked(latestWords) && RawOutput.looksRaw(text)
        ) {
            rawOutputNudged = true
            cb.clearShownDraft()
            emit(RunEvent.State(now(), "raw_output_nudged", ""))
            TurnPolicy.rawOutput().let { history += ctx.notice(it.source, it.text) }
            return TextReplyOutcome.Continue
        }
        // 本次新建了提醒,回答却写成「核对过了/仍在生效」(像在说一条已有的):退回一次改成「已经建好、几点提醒」
        if (!reminderReplyNudged && cb.rule("reply.agenda_claim", cb.retiredReminder(ReminderReply.misstated(text, tools.ctx.schedulesCreated, tools.ctx.scheduleExisted)))) {
            reminderReplyNudged = true
            emit(RunEvent.State(now(), "reminder_reply_nudged", ""))
            history += ctx.notice(Feedback["reminder_reply_source"], Feedback["reminder_reply_nudge"])
            return TextReplyOutcome.Continue
        }
        // 回答说「改成闹钟了」,本轮系统闹钟却没设成(0.7.2.1 荣耀问题 8):退回一次照实改
        if (!alarmClaimNudged && provenance.origin != RunOrigin.Child && cb.rule("reply.alarm_claim", cb.retiredAlarm(ClockAlarmGuard.claimsAlarm(text, cb.alarmSet())))) {
            alarmClaimNudged = true
            cb.clearShownDraft()
            emit(RunEvent.State(now(), "alarm_claim_nudged", ""))
            history += ctx.notice(Feedback["alarm_claim_source"], Feedback["alarm_claim_nudge"])
            return TextReplyOutcome.Continue
        }
        // 回答说某条日程、提醒「还在」,可它此刻已经不在了(用户自己删了):退回一次照此刻的日程页改
        if (!agendaClaimNudged && provenance.origin != RunOrigin.Child) {
            val (titles, mine) = cb.liveAgenda()
            val wrong = cb.ruledAgenda(AgendaClaim.misstated(text, titles, mine, threadHadAgenda))
            if (wrong != null) {
                agendaClaimNudged = true
                cb.clearShownDraft()
                emit(RunEvent.State(now(), "agenda_claim_nudged", RunEvent.clip(wrong)))
                history += ctx.notice(
                    Feedback["agenda_claim_source"],
                    Feedback.format("agenda_claim_nudge", "sentence" to wrong, "live" to titles.take(8).joinToString("、").ifEmpty { "(none)" }),
                )
                return TextReplyOutcome.Continue
            }
        }
        // 任务中途并进来的另一件事(0.7.3.5 F-08):做了却没在回答里交代。收下回答前提醒一次,下一条回复整份交出。
        // 不走「留着回答、补的接在后面」(AnswerCarry):补的那段够长时会被当成整段重写,原来那份回答就整个丢了
        if (!steerReportNudged && provenance.origin != RunOrigin.Child) {
            val owed = cb.steersOwed(text)
            if (owed.isNotEmpty()) {
                steerReportNudged = true
                emit(RunEvent.State(now(), "steer_report_nudge", owed.size.toString()))
                history += ctx.notice(Feedback["before_accept_source"],
                    Feedback.format("steer_report_nudge", "items" to owed.joinToString("; ") { "「${it.take(STEER_CLIP)}」" }))
                return TextReplyOutcome.Continue
            }
        }
        // 用户明说要记住(0.6.16.1):没存成先提醒一次去存;还没存成却说「记住了」,按原话补存,补存不成就退回改口
        if (!readOnlyRun && provenance.origin != RunOrigin.Child) {
            val check = cb.rememberCheck(text, rememberNudged, rememberClaimChecked)
            if (check != null) {
                when (check) {
                    RememberCheck.Nudge -> rememberNudged = true
                    else -> rememberClaimChecked = true
                }
                emit(RunEvent.State(now(), "remember_check", check.name.lowercase()))
                val key = when (check) {
                    RememberCheck.Nudge -> "remember_nudge"
                    RememberCheck.MemoryOff -> "remember_memory_off"
                    RememberCheck.NotSaved -> "remember_not_saved"
                }
                history += ctx.notice(Feedback["remember_source"], Feedback[key])
                return TextReplyOutcome.Continue
            }
        }
        // 要动手办事的任务(0.7.3.11,ADR 0076):这段文字交出前按目标核对一次办成了没有。还差、模型自己还能做就告诉它差什么、接着做;
        // 催过仍不做或到了上限,请它照实收尾,结局标成没办完。问答类不走这里(goalEvidence 为 null),只回答的那一轮、用户拒了的也不核对。
        // 放在最后:前面那些不调模型的提醒先走,这里只核对本来就要交出的那一段
        val unfinished = unfinishedGuard?.takeIf { !toolless && specs.isNotEmpty() && !readOnlyRun && !userDeclined }
        val read = unfinished?.takeIf { it.closing == null }?.let { cb.goalEvidence(history) }
        if (unfinished != null && read != null) {
            val gate = unfinished.check(text, read)
            if (gate is UnfinishedGuard.Gate.Bounce) {
                history += ctx.notice(gate.notice.source, gate.notice.text)
                // 被退回的这段(多半是「都办好了」或「接下来我会……」)先不发成过程气泡,下一条回复覆盖了它就不留(见 FollowUpDraft);
                // 末尾宣布马上要动手的照原样当场留下
                cb.carry.drop()?.let(cb.onDropped)
                if (LeakedToolCall.announced(text) == null && !cb.answersAside()) cb.deferDraft()
                return TextReplyOutcome.Continue
            }
        }
        // 列表类答复(0.7.3.16,ADR 0083):列出的条数和它写的总数、用户要的个数对不上,退回一次;清单只写在前面、答复里没有的也退回一次。
        // 只由代码数;不是只读任务的 countsList 为 false
        val lists = listGuard?.takeIf { !it.done && !toolless && specs.isNotEmpty() && !readOnlyRun && !userDeclined }
        val off = lists?.takeIf { cb.countsList() }?.check(cb.listAsk(), text, saidBefore(history, text))
        if (off != null) {
            history += ctx.notice(off.source, off.text)
            cb.carry.drop()?.let(cb.onDropped)
            if (LeakedToolCall.announced(text) == null) cb.deferDraft()
            return TextReplyOutcome.Continue
        }
        // 不带调用的回复就是最终回答；产品路径只整理来源。
        val result = cb.conclude(task, text, step, currentFacts, history)
        if (result != null) {
            // 交出回答就此收尾:还没交给模型的插话随收件箱关上转成下一轮,之后的话也是下一件事
            if (inbox?.hasSteers() == true) emit(RunEvent.State(now(), "steer_deferred_to_next_turn", ""))
            inbox?.close()
            return TextReplyOutcome.Finish(unfinished?.settle(result) ?: result)
        }
        return TextReplyOutcome.Continue
    }
}

/** 用户最近一次说话之后模型写过的话,从新到旧;不含要交出的 [answer] 自己。 */
private fun saidBefore(history: List<Message>, answer: String): Sequence<String> = history.asReversed().asSequence()
    .takeWhile { it.role != Role.User || it.author != Author.User }
    .filter { it.role == Role.Assistant }.map { m -> m.parts.filterIsInstance<Part.Text>().joinToString("\n") { it.text } }.filter { it.isNotBlank() && it.trim() != answer.trim() }

/** 「并进来的事还没交代」那条提醒里,每句插话原话最多引这么长。 */
private const val STEER_CLIP = 120
