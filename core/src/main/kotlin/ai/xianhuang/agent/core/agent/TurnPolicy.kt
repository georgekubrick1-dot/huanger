package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.tool.Verb

/** 循环发给模型的一条提醒:来源标签和正文(由 [ContextBuilder.notice] 包成上下文)。 */
internal data class Notice(val source: String, val text: String)

/** 回合策略看的快照:第几步、步数上限。 */
internal data class TurnSnapshot(val step: Int, val maxSteps: Int)

/** 和基础提示词同一条规则:要的结果缺了要用的功能、条目或值是做不成;只有问「有没有」时,App 的搜索明确说没有才是答案。 */
internal val ANSWER_OR_FAILURE: String get() = Feedback["answer_or_failure"]

/** 为什么禁止继续操作、只给最后一次收尾机会。 */
internal enum class Closeout {
    StepLimit, Completed, NoNewData,
    /** 只读任务的预算用完、已经问过用户一次:不再问,拿已读到的收尾汇报。 */
    Budget,
    /** 等用户回答或接手超时没人理:说明停在哪一步、做了什么,结束任务。 */
    UserAbsent,
    /** 干活总时长到了兜底上限(见 AgentLoop.HARD_LIMIT_MINUTES):不管做到哪,停在两步之间收尾。 */
    HardLimit,
    /** 本任务已报告的 Token 用到了用户设的上限(见 RunUsageTally):停在两步之间,拿已有的收尾汇报。 */
    TokenLimit,
    /**
     * 0.7.1(待修清单第 9 节):下单类连接工具已挂单 / 等接单,或同一个查询连续几次结果没变(见 OrderSettle):
     * 结果卡已出,不再轮询,拿当前状态收尾。
     */
    Settled,
    /** 路书分段取:前一段没办成(模型写了 ok="no"),停下交给用户,不带着错的结果去办下一段。 */
    SegmentFailed,
    /** 0732 修法 H3:操作守卫叫停(反复无效、来回打转等):不再操作,只许写一次小结,说清做了什么、停在哪、为什么停。 */
    Guard,
    /** 0732 修法 H3 续:宿主的兜底(单步停滞、请模型次数上限)到了,见 AgentLoop.requestCloseout:只许写一次小结。 */
    HostLimit,
}

/**
 * 回合策略:每步开头要不要先提醒(中途自查)、回复是空的(或被输出上限截断)时提醒还是结束、核对没对上时怎么提醒、
 * 步数用完后最后一轮说什么、给哪些工具。纯函数,只看传进来的东西。
 * 不带调用的回复本身就是回答,这里不管;只有空回复会被提醒,而且只提醒一次。
 */
internal object TurnPolicy {
    /** 中途自查:步数用到这些比例时提醒一次,找遍了就如实放弃。步数太少的任务不提醒。 */
    private val PROGRESS_CHECKS = listOf(0.5, 0.75)
    private const val PROGRESS_CHECK_MIN_STEPS = 10
    /** 步数用完后的最后一轮只给放弃这一个工具,回答用文字写。 */
    val FINAL_VERBS = setOf(Verb.EndNotDone)

    /** 这一步发给模型之前先加的提醒;没有为 null。 */
    fun beforeStep(s: TurnSnapshot): Notice? {
        if (s.maxSteps < PROGRESS_CHECK_MIN_STEPS) return null
        val used = s.step - 1
        if (PROGRESS_CHECKS.none { (s.maxSteps * it).toInt() == used }) return null
        return Notice(Feedback["progress_source"],
            Feedback.format("progress_check", "used" to used, "max" to s.maxSteps, "answer_or_failure" to ANSWER_OR_FAILURE))
    }

    /**
     * 回复里没有调用也没有字([truncated]:字被输出上限截断了,不是完整的回答)。[already] 为 true 表示这样的回复刚提醒过一次:
     * 这次不再提醒,返回 null,任务就此结束。
     */
    fun afterEmpty(already: Boolean, truncated: Boolean): Notice? =
        if (already) null else Notice(Feedback["nudge_source"], Feedback[if (truncated) "truncated_reply" else "empty_reply"])

    /**
     * 回答核对没对上,退回一次时的提醒:[gaps] 是读到的材料里找不到的那几处,[objections] 是核查模型判没做成的理由,分开说。
     */
    fun unconfirmed(gaps: List<String>, objections: List<String> = emptyList()): Notice {
        val findings = listOfNotNull(
            gaps.takeIf { it.isNotEmpty() }?.let { Feedback.format("unconfirmed_gaps", "items" to it.joinToString("\n") { g -> "- $g" }) },
            objections.takeIf { it.isNotEmpty() }?.let { Feedback.format("unconfirmed_objection", "reasons" to it.joinToString("\n") { o -> "- $o" }) },
        ).joinToString("\n")
        return Notice(Feedback["unconfirmed_source"], Feedback.format("unconfirmed_nudge", "findings" to findings))
    }

    /** 回答的正文不是用户那句的语言([m] 是两边的语族,见 [ReplyLanguage]):退回一次,整段改写成用户的语言;用户点名了语言([ReplyLanguage.Mismatch.asked])就改写成点名的那种。 */
    fun language(m: ReplyLanguage.Mismatch): Notice =
        Notice(Feedback["language_source"], Feedback.format(if (m.asked) "language_asked_nudge" else "language_nudge", "answer" to m.answer.display, "user" to m.user.display))

    /** 回答是原样的结构化输出(见 [RawOutput]):退回一次,整理成用户看得懂的话。 */
    fun rawOutput(): Notice = Notice(Feedback["raw_output_source"], Feedback["raw_output_nudge"])

    /** 回复正文里漏出了对 [tool] 的调用(见 [LeakedToolCall]):退回一次,经工具接口重新调用,或用文字回答。 */
    fun leakedToolCall(tool: String): Notice =
        Notice(Feedback["leaked_call_source"], Feedback.format("leaked_call_nudge", "tool" to tool))

    /** 回复末尾宣布要动手([said],见 [LeakedToolCall.announced])却没有调用:和漏成文字的调用同一类,同一个来源标签,退回让它真的调用或说明不做。 */
    fun announcedToolCall(said: String): Notice =
        Notice(Feedback["leaked_call_source"], Feedback.format("announced_call_nudge", "said" to said))

    /** 用户同意了、或回答了([what]),之后却什么也没做就要交回答:提醒一次照做,或说清为什么不做。 */
    fun followUp(what: String): Notice = Notice(Feedback["followup_source"], Feedback.format("followup_nudge", "what" to what))

    /** 步数用完后最后一轮之前的提醒。 */
    fun finalTurn(): Notice = Notice(Feedback["final_source"], Feedback["final_turn"])

    /** 完成或连续无新数据后的收尾:不再给操作工具,但仍可交出结果或如实报告部分完成。 */
    fun closeout(reason: Closeout, progress: String? = null, why: String? = null): Notice {
        val confirmed = progress?.takeIf { it.isNotBlank() }?.let { "\nLatest confirmed progress: $it" }.orEmpty()
        return when (reason) {
            Closeout.StepLimit -> finalTurn()
            Closeout.Completed -> Notice(Feedback["closeout_source"], Feedback.format("completed_closeout", "progress" to confirmed))
            Closeout.NoNewData -> Notice(Feedback["closeout_source"],
                Feedback.format("no_new_data_closeout", "count" to NewDataTracker.LIMIT, "progress" to confirmed))
            Closeout.Budget -> Notice(Feedback["closeout_source"], Feedback.format("budget_closeout", "progress" to confirmed))
            Closeout.UserAbsent -> Notice(Feedback["closeout_source"], Feedback.format("user_absent_closeout", "progress" to confirmed))
            Closeout.HardLimit -> Notice(Feedback["closeout_source"], Feedback.format("hard_limit_closeout", "progress" to confirmed))
            Closeout.TokenLimit -> Notice(Feedback["closeout_source"], Feedback.format("token_limit_closeout", "progress" to confirmed))
            Closeout.Settled -> Notice(Feedback["closeout_source"], Feedback.format("order_settled_closeout", "progress" to confirmed))
            Closeout.SegmentFailed -> Notice(Feedback["closeout_source"], Feedback.format("segment_stop_closeout", "progress" to confirmed))
            Closeout.Guard -> Notice(Feedback["closeout_source"], Feedback.format("guard_closeout", "why" to why.orEmpty(), "progress" to confirmed))
            Closeout.HostLimit -> Notice(Feedback["closeout_source"], Feedback.format("host_limit_closeout", "why" to why.orEmpty(), "progress" to confirmed))
        }
    }

    /** 最后一轮给模型的工具:只有放弃;做完了就直接用文字回答。 */
    fun finalTools(specs: List<ToolSpec>, verbOf: (String) -> Verb?): List<ToolSpec> = specs.filter { verbOf(it.name) in FINAL_VERBS }
}
