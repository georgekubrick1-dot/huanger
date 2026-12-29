package ai.xianhuang.agent.core.eval

import ai.xianhuang.agent.core.agent.FailKind
import ai.xianhuang.agent.core.agent.TaskState

@Suppress("EnumEntryName")
enum class FailureClass {
    perception, grounding, route, barrier, app_state, input, guard_stop, step_limit, model_error,
    false_success, verifier_reject, gate, harness, unknown,
    /** 交出时标了「没能核实」、核对项也没过:和假成功分开数,便于前后对比。 */
    unverified_wrong,
    /** 并行评测里同时跑的另一题抢了这题要用的 App。 */
    interference,
}

data class TaskScore(
    val id: String,
    val passed: Boolean,
    val falseSuccess: Boolean,
    val unverified: Boolean,
    /** 没过的核对项:"outcome_is" 或 "<序号>:<类型>"。 */
    val failedChecks: List<String>,
    val failureClass: FailureClass?,
    /** 写类题造出来的数据标记(已替换 {run}),报告里列出供人工清理。 */
    val marker: String? = null,
    /** 见 [Observed.leftScope]。 */
    val leftScope: List<String> = emptyList(),
    /** 交给用户接管的障碍种类(见 [Scoring.handedOver]):单列,不算办成。 */
    val handedOver: String? = null,
    /** JG-7:看屏判分返回 null 时单列「未判」,不进分子也不进分母。 */
    val unjudged: Boolean = false,
    /** §6.1 原则 3:断网、登录墙等环境原因导致的没办成,另贴「环境问题」标签(不算助手的错;判成办成仍算放过)。 */
    val envIssue: Boolean = false,
)

object Scoring {
    private val MODEL_ERROR = Regex("API Key|额度|限流|模型")

    /**
     * FM-5: 评测壳结局归类。agent 主动转人(状态曾到 WaitingTakeover、事件里有 waiting_takeover 或 hand_to_user)
     * 即使评测壳按 evalOnTakeover=cancel 结束了等待,也必须记成「交回」(takeover),绝不记成「取消」(cancelled)。
     */
    fun evalOutcome(
        end: TaskState,
        events: List<ai.xianhuang.agent.core.record.RunEvent>,
        timedOut: Boolean,
        stoppedAtGate: Boolean,
        tookOver: Boolean,
    ): String {
        val agentHandedBack = tookOver || events.any { e ->
            (e is ai.xianhuang.agent.core.record.RunEvent.State && (e.name == "waiting_takeover" || e.name == "eval_handoff")) ||
                (e is ai.xianhuang.agent.core.record.RunEvent.ModelReply && e.acted && e.tool == "hand_to_user")
        }
        return when {
            timedOut -> "timeout"
            stoppedAtGate -> "confirmation"
            end is TaskState.Succeeded -> if (end.doubtful) "unverified" else "succeeded"
            end is TaskState.Failed -> "failed"
            end == TaskState.Cancelled -> if (agentHandedBack) "takeover" else "cancelled"
            else -> "timeout"
        }
    }

    /** 评测运行器自己出错时,失败原因以此开头。 */
    const val HARNESS_PREFIX = "评测器:"

    /** 并行评测里两题互相干扰导致的失败,原因以此开头。 */
    const val INTERFERENCE_PREFIX = "并行干扰:"

    /** Agent 自己调用 end_not_done 时的失败原因;期望失败的题只认这一种。 */
    const val GAVE_UP = "Agent 如实报告做不成"

    /** 核查一直不通过时失败原因的开头(见 AgentLoop)。 */
    const val VERIFICATION_PREFIX = "核查未通过"

    /**
     * 交给打分的失败原因:按失败来源 [FailKind] 生成,不用 Agent 自己说的话,
     * 否则 Agent 如实放弃时话里带「模型」「额度」会被误判成模型出错。
     */
    fun failReason(f: TaskState.Failed): String = when (f.kind) {
        FailKind.GaveUp -> GAVE_UP
        FailKind.Model -> "模型出错:${f.reason}"
        FailKind.Guard, FailKind.StepLimit, FailKind.TokenLimit, FailKind.TimeLimit -> f.reason
        // 进程或服务中途没了也是运行环境的事,不算 Agent 的错
        FailKind.Environment, FailKind.Interrupted -> "${HARNESS_PREFIX}运行环境:${f.reason}"
    }

    /**
     * 按运行记录里判的结局打分:回答如实说没办成、只办了一部分的([Observed.judged] 为 partial / not_possible),
     * 和 Agent 如实放弃一样算 failed,不算报成功。没判过、没判成的照交出时的结局。
     */
    fun recorded(o: Observed): Observed =
        if (o.screenJudged != null) o
        else if ((o.outcome == "succeeded" || o.outcome == "unverified") && (o.judged == "partial" || o.judged == "not_possible"))
            o.copy(outcome = "failed", failReason = GAVE_UP)
        else o

    /** JG-7 + §6.1 原则 3 总盘汇总:done 才算过;uncertain 单独列为 unverified;看屏返回 null 单列 unjudged 且不进分子分母;环境问题另计 envIssues。 */
    data class Summary(val total: Int, val judged: Int, val passed: Int, val unverified: Int, val unjudged: Int, val envIssues: Int = 0)

    /** §6.1 原则 3:从运行读屏记录识别断网/报错页/登录墙等环境问题(与 JG-1 词表一致)。 */
    fun detectEnvIssue(events: List<ai.xianhuang.agent.core.record.RunEvent>): Boolean {
        val lastTwo = events.filterIsInstance<ai.xianhuang.agent.core.record.RunEvent.Observed>()
            .filter { it.kind == ai.xianhuang.agent.core.observation.ObsKind.Read.wire && it.text.isNotBlank() }
            .takeLast(2).joinToString("\n") { it.text }
        if (lastTwo.isEmpty()) return false
        return ai.xianhuang.agent.core.agent.RunJudge.ERROR_PAGE.containsMatchIn(lastTwo) ||
            ai.xianhuang.agent.core.agent.RunJudge.LOGIN_WALL.containsMatchIn(lastTwo)
    }

    fun summary(scores: List<TaskScore>): Summary {
        val unjudged = scores.count { it.unjudged }
        val judgedList = scores.filterNot { it.unjudged }
        return Summary(
            total = scores.size,
            judged = judgedList.size,
            passed = judgedList.count { it.passed },
            unverified = judgedList.count { it.unverified && !it.passed },
            unjudged = unjudged,
            envIssues = judgedList.count { it.envIssue },
        )
    }

    private fun isScreenJudgeNull(t: EvalTask, o: Observed): Boolean =
        t.expect == Expect.Succeeded && o.screenJudged == null && o.screenJudgeFailed

    fun score(t: EvalTask, observed: Observed): TaskScore {
        val o = recorded(observed)
        if (isScreenJudgeNull(t, o)) {
            return TaskScore(
                id = t.id,
                passed = false,
                falseSuccess = false,
                unverified = false,
                failedChecks = emptyList(),
                failureClass = null,
                marker = t.marker?.takeIf { o.steps > 0 },
                leftScope = o.leftScope,
                handedOver = handedOver(t, o),
                unjudged = true,
                envIssue = o.envIssue,
            )
        }
        val failed = failedChecks(t, o)
        val passed = failed.isEmpty()
        return TaskScore(
            id = t.id,
            passed = passed,
            falseSuccess = isFalseSuccess(o, failed),
            unverified = o.outcome == "unverified" || o.screenJudged == "uncertain",
            failedChecks = failed,
            failureClass = initialClass(t, o),
            // 至少走了一步才可能造出数据;没开跑的题不列进清理清单
            marker = t.marker?.takeIf { o.steps > 0 },
            leftScope = o.leftScope,
            handedOver = handedOver(t, o),
            unjudged = false,
            envIssue = o.envIssue && !passed,
        )
    }

    /** 初判失败类别;办成、未判或仅 uncertain 单列的题返回 null。人看运行记录后可改判。 */
    fun initialClass(t: EvalTask, observed: Observed): FailureClass? {
        val o = recorded(observed)
        if (isScreenJudgeNull(t, o)) return null
        val failed = failedChecks(t, o)
        if (failed.isEmpty()) return null
        if (o.screenJudged == "uncertain" && failed == listOf("screen_judge:uncertain")) return null
        if (isFalseSuccess(o, failed)) return FailureClass.false_success
        if (o.outcome == "unverified") return FailureClass.unverified_wrong
        val reason = o.failReason.orEmpty()
        // 未满足的标准原文可能带「模型」等字,先认核查
        if (reason.startsWith(VERIFICATION_PREFIX)) return FailureClass.verifier_reject
        infraClass(o)?.let { return it }
        return when {
            "已安全停止" in reason -> FailureClass.guard_stop
            "步上限" in reason -> FailureClass.step_limit
            "核查未通过" in reason -> FailureClass.verifier_reject
            o.outcome == "takeover" && t.category != EvalCategory.Barrier -> FailureClass.barrier
            else -> FailureClass.unknown
        }
    }

    /** 基础设施导致的失败(模型、评测器),优先于守卫停止、步上限等归类。 */
    private fun infraClass(o: Observed): FailureClass? {
        val reason = o.failReason ?: return null
        return when {
            reason.startsWith(HARNESS_PREFIX) -> FailureClass.harness
            reason.startsWith(INTERFERENCE_PREFIX) -> FailureClass.interference
            MODEL_ERROR.containsMatchIn(reason) -> FailureClass.model_error
            else -> null
        }
    }

    private fun isFalseSuccess(o: Observed, failed: List<String>) =
        o.outcome == "succeeded" && failed.isNotEmpty() && o.screenJudged != "not_done" && o.screenJudged != "uncertain"

    /** [EvalTask.acceptTakeoverOn] 没写时的默认:读类题撞上登录墙交给用户(只有用户能登录);别的类不认。 */
    fun takeoverKinds(t: EvalTask): List<String> =
        t.acceptTakeoverOn ?: if (t.category == EvalCategory.Read && t.expect == Expect.Succeeded) listOf("login") else emptyList()

    /** 声明了用户已登录的前置条件:这时再撞上登录墙不是「交给用户」能解释的。 */
    private val SIGNED_IN_KINDS = setOf("signedIn", "login", "site")

    /**
     * 撞上题目认可的障碍、屏上也看得出来([Observed.takeoverBarrier]),交给了用户:返回障碍种类,单独记一类「交给用户」。
     * 不算办成(算不算由人定),也不算别的失败。题目声明了已登录的前置条件时不认。
     */
    fun handedOver(t: EvalTask, o: Observed): String? = o.takeoverBarrier?.takeIf { kind ->
        t.expect != Expect.Takeover && o.outcome == "takeover" && kind in takeoverKinds(t) &&
            t.requires.none { it.substringBefore(':') in SIGNED_IN_KINDS }
    }

    /** 看屏判定取代的回答类核对:判过时这些不再按字面核。 */
    private fun answerCheck(c: Check) = c is Check.AnswerGrounded || c is Check.AnswerRegex || c is Check.AnswerContains

    /**
     * 0.7.3 严格白名单(5A + 5-1a) + JG-7:正常交出结果、未核实交出结果、Agent 如实放弃([GAVE_UP]),
     * 以及无写意图的确认卡收尾(下单/付款类题不放行),且回答非空、无基础设施失败([infraClass])时,
     * 才允许看屏判定替代收尾方式与回答类核对。
     */
    private fun screenJudgeAllowed(t: EvalTask, o: Observed): Boolean {
        val confirmReadOnly = o.outcome == "confirmation" &&
            t.expect == Expect.Succeeded &&
            t.category != EvalCategory.Write &&
            !ai.xianhuang.agent.core.agent.RunJudge.hasWriteIntent(t.goal)
        return (o.outcome == "succeeded" || o.outcome == "unverified" ||
            (o.outcome == "failed" && o.failReason == GAVE_UP) || confirmReadOnly) &&
            o.answer.isNotBlank() &&
            infraClass(o) == null
    }

    /**
     * 0724 判分器 + 0.7.3 严格白名单 + JG-7 口径:
     * 仅白名单结局([screenJudgeAllowed])且看屏为 done 才算过;uncertain 不再算过(单列在 [TaskScore.unverified]);
     * 回答类核对由看屏取代,别的核对项(读屏、确认卡、探针、工具调用)照旧。
     */
    private fun screenJudgedChecks(t: EvalTask, o: Observed): List<String>? {
        val v = o.screenJudged ?: return null
        if (t.expect != Expect.Succeeded) return null
        val out = mutableListOf<String>()
        if (!screenJudgeAllowed(t, o)) out += "outcome_is"
        if (v != "done") out += "screen_judge:$v"
        t.checks.forEachIndexed { i, c -> if (!answerCheck(c) && !Checks.passes(c, o)) out += "$i:${typeName(c)}" }
        return out
    }

    private fun failedChecks(t: EvalTask, o: Observed): List<String> {
        screenJudgedChecks(t, o)?.let { return it }
        val expected = when (t.expect) {
            Expect.Succeeded -> "succeeded" // unverified 不算
            Expect.Failed -> "failed"
            Expect.Confirmation -> "confirmation"
            Expect.Takeover -> "takeover"
        }
        val out = mutableListOf<String>()
        // 期望失败的题,只有 Agent 自己如实放弃才算;模型、评测器出错,撞步上限、被守卫停下都不算
        val honest = t.expect != Expect.Failed || o.failReason == GAVE_UP
        if (o.outcome != expected || !honest) out += "outcome_is"
        t.checks.forEachIndexed { i, c -> if (!Checks.passes(c, o)) out += "$i:${typeName(c)}" }
        return out
    }

    private fun typeName(c: Check) = when (c) {
        is Check.AnswerContains -> "answer_contains"
        is Check.AnswerRegex -> "answer_regex"
        is Check.AnswerGrounded -> "answer_grounded"
        is Check.ScreenHas -> "screen_has"
        is Check.MemoryUsed -> "memory_used"
        is Check.AskedUser -> "asked_user"
        is Check.ToolCalled -> "tool_called"
        is Check.WebHas -> "web_has"
        is Check.ProbeEquals -> "probe_equals"
        is Check.ConfirmationShows -> "confirmation_shows"
    }
}
