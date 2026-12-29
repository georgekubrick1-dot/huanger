package ai.xianhuang.agent.core.lushu

import ai.xianhuang.agent.core.agent.IntentGate
import ai.xianhuang.agent.core.agent.TaskSegment
import ai.xianhuang.agent.core.knowledge.KnowledgeStore
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.replay.RouteRecorder

/**
 * 按路书卡片执行(0.7.2 方案 §3.3、§3.4;契约 §3.4、§3.5)。纯函数,可单测:
 *
 * - [goal]:对话里卡片消息交给晃儿的本次目标(卡片的 utterance,前面标明这是别人分享的玩法);
 * - [segments]:卡片的步骤链直接作为段计划,一段一个 App(相邻同一 App 也各成一段,和卡片段号一一对应),
 *   交给 [ai.xianhuang.agent.core.agent.SegmentHandoff];每段的 [preferIds] 是这一段的 knowledgeRefs;
 * - [context]:写进上下文的卡片说明。规则(方案 §0 第 4 条):写明了的步骤直接做,不问;
 *   asks 里 source=context 的先从本机取(城市、常用地址、已装 App、记忆),取不到才问;only_if_ambiguous 的只在有几个都说得通时才问;
 *   要问的一次合问。卡片不扩大权限:发消息、付款照现有规则先问,付款只有本人能做,下单、去付款照安全中心的付款保护开关;
 * - [report]:收尾时从运行记录拼执行回报(段结果、规则与回放命中),不带原话和读到的值。
 *
 * 卡片里没有、也不读任何付款保护字段(决定 13):money 只是告诉用户「含下单」。
 */
object CardRun {
    /** 一段的执行计划:段、这一段卡片上的 knowledgeRefs。 */
    data class Plan(val card: LushuCard, val segments: List<TaskSegment>) {
        fun preferIds(n: Int): List<String> = card.steps.firstOrNull { it.n == n }?.knowledgeRefs.orEmpty()
    }

    /** 本次目标:卡片的 utterance(原话那样一句话);没有时用 title。 */
    fun goal(card: LushuCard): String = card.utterance.ifBlank { card.title }.trim()

    /**
     * 按这张卡片执行的意图(用户点了「用这个」,不是在讨论):每一步都是读([CardWire.KIND_READ])且不涉及钱时为
     * [IntentGate.Intent.Read],否则为 [IntentGate.Intent.Act]。AgentLoop 用它替掉判成讨论的结果。
     */
    internal fun intent(card: LushuCard): IntentGate.Intent =
        if (card.steps.isNotEmpty() && card.steps.all { it.kind == CardWire.KIND_READ && it.money == CardWire.MONEY_NONE }) IntentGate.Intent.Read
        else IntentGate.Intent.Act

    /** 段计划;卡片不能执行(格式版本不认得、失败卡、没步骤)为 null。只有一段时也返回(这时不拆段,见 [ai.xianhuang.agent.core.agent.AgentLoop])。 */
    fun plan(card: LushuCard, knowledge: KnowledgeStore? = null): Plan? {
        if (!card.runnable) return null
        val steps = card.steps.sortedBy { it.n }.filter { it.app.`package`.isNotBlank() }
        if (steps.isEmpty()) return null
        val segs = steps.mapIndexed { i, s ->
            val entry = knowledge?.byPackage(s.app.`package`)
            TaskSegment(
                index = i + 1,
                app = entry?.name ?: s.app.`package`,
                display = s.app.name.ifBlank { entry?.display ?: s.app.`package` },
                packages = (listOf(s.app.`package`) + entry?.packages.orEmpty()).distinct(),
                clause = s.goal.ifBlank { card.title },
            )
        }
        // 段号按卡片的 n 重排成 1..N;knowledgeRefs 按新段号取
        val renumbered = card.copy(steps = steps.mapIndexed { i, s -> s.copy(n = i + 1) })
        return Plan(renumbered, segs)
    }

    /**
     * 写进上下文的卡片说明([ai.xianhuang.agent.core.agent.ContextBuilder.notice] 的 lushu_card)。
     * [installed] 已装 App 的包名:卡片里的 App 没装时说一句先告诉用户。
     */
    fun context(card: LushuCard, installed: Set<String> = emptySet()): String {
        val steps = card.steps.sortedBy { it.n }.joinToString("\n") { s ->
            val inputs = s.inputs.joinToString(", ").ifEmpty { "-" }
            val outs = s.outputs.joinToString(", ") { it.key }.ifEmpty { "-" }
            Feedback.format("lushu_card_step", "n" to s.n, "app" to s.app.name.ifBlank { s.app.`package` }, "goal" to s.goal,
                "inputs" to inputs, "outputs" to outs, "money" to moneyWord(s.money))
        }
        val (fromPhone, toAsk) = card.asks.partition { it.fromContext }
        // 卡片给了默认值的(只在照常问的项上;only_if_ambiguous 的按 App 上列出的几个问)带上它,问的时候当一个选项
        fun cardAskLine(a: CardAsk): String {
            val suggested = a.default?.trim()?.takeIf { it.isNotEmpty() && !a.onlyIfAmbiguous }
            val key = when {
                a.onlyIfAmbiguous -> "lushu_card_ask_ambiguous"
                suggested != null -> "lushu_card_ask_suggested"
                else -> "lushu_card_ask"
            }
            return Feedback.format(key, "key" to a.key, "label" to a.label, "type" to a.type, "value" to (suggested ?: ""),
                "options" to if (a.options.isEmpty()) "" else " (" + a.options.joinToString(" / ") + ")")
        }
        val missing = card.steps.map { it.app }.filter { installed.isNotEmpty() && it.`package` !in installed }.distinctBy { it.`package` }
        return Feedback.format("lushu_card",
            "title" to card.title,
            "utterance" to goal(card),
            "steps" to steps,
            "context_asks" to fromPhone.joinToString("\n", transform = ::cardAskLine).ifEmpty { "-" },
            "user_asks" to toAsk.joinToString("\n", transform = ::cardAskLine).ifEmpty { "-" },
            "trigger" to (card.trigger.label.ifBlank { card.trigger.kind }),
            "missing" to if (missing.isEmpty()) "" else Feedback.format("lushu_card_missing", "apps" to missing.joinToString("、") { it.name.ifBlank { it.`package` } }),
        )
    }

    private fun moneyWord(m: String) = when (m) {
        CardWire.MONEY_ORDER -> "places an order"
        CardWire.MONEY_PAY_ENTRY -> "goes to the cashier"
        else -> "no money"
    }

    /**
     * 执行回报。[events] 是这次的运行记录,[segments] 是按 [plan] 跑的段,[ended] TaskEnded 的 outcome,
     * [kind] 失败来源,[segmentOk] 模型写的段结果(段号 → 办成没有),[appVersion] 包名 → 版本,[engine] 闲晃版本。
     * 用户主动停止、拒绝的报 user_cancel(服务端不计成败);停在付款保护前报 pay_stop;等用户的报 wait_user。
     */
    fun report(
        useId: String, trigger: String, events: List<RunEvent>, segments: List<TaskSegment>, ended: String?, kind: String?,
        segmentOk: Map<Int, Boolean>, achieved: Boolean, appVersion: (String) -> String? = { null }, engine: String? = null,
    ): CardReportBody {
        val switchStop = events.any { it is RunEvent.State && it.name == "pay_switch" && it.detail.startsWith("pay_switch_") }
        val waiting = events.lastOrNull { it is RunEvent.State && it.name in WAIT_STATES } != null && !achieved
        val firstFailed = segments.firstOrNull { segmentOk[it.index] == false }?.index
        val reachedMax = reached(events, segments.size)
        val outcome = when {
            ended == "cancelled" || ShareTrace.stuckReason(ended, kind, events) == StuckReason.USER_CANCEL -> OUTCOME_USER_CANCEL
            switchStop -> StepResult.PAY_STOP
            achieved && firstFailed == null -> CardWire.ACHIEVED
            waiting && firstFailed == null -> StepResult.WAIT_USER
            else -> CardWire.FAILED
        }
        val stuck = if (outcome == CardWire.FAILED) firstFailed ?: reachedMax.coerceAtLeast(1) else null
        val segs = segments.map { s ->
            val pkg = s.packages.first()
            val seen = s.index <= reachedMax
            val result = when {
                outcome == CardWire.FAILED && stuck != null && s.index == stuck -> StepResult.FAILED
                outcome == CardWire.FAILED && stuck != null && s.index > stuck -> StepResult.NOT_REACHED
                !seen && outcome != CardWire.ACHIEVED -> StepResult.NOT_REACHED
                outcome == StepResult.PAY_STOP && s.index == reachedMax -> StepResult.PAY_STOP
                outcome == StepResult.WAIT_USER && s.index == reachedMax -> StepResult.WAIT_USER
                outcome == OUTCOME_USER_CANCEL && s.index == reachedMax -> StepResult.FAILED
                else -> StepResult.OK
            }
            val window = RouteRecorder.segmentEvents(events, s.index, s.packages)
            CardReportBody.Segment(s.index, pkg, appVersion(pkg), result,
                ruleHit = handoff(events, s.index)?.contains("rules=true") == true ||
                    window.any { it is RunEvent.State && (it.name == RULE_LAUNCH || it.name == RULE_KICKOFF && it.detail != "failed") },
                replayHit = handoff(events, s.index)?.contains("replay=true") == true,
                steps = window.count { it is RunEvent.ActionTarget })
        }
        return CardReportBody(useId, outcome, trigger, stuck, if (stuck != null) ShareTrace.stuckReason(ended, kind, events) else null, segs, engine)
    }

    /** 走到了第几段(按交接事件;没有交接事件算第 1 段)。 */
    private fun reached(events: List<RunEvent>, total: Int): Int =
        events.filterIsInstance<RunEvent.State>().filter { it.name == RouteRecorder.SEGMENT_EVENT }
            .mapNotNull { SEG_N.find(it.detail)?.groupValues?.get(1)?.toIntOrNull() }.maxOrNull()?.coerceAtMost(total) ?: 1

    private fun handoff(events: List<RunEvent>, n: Int): String? = events.filterIsInstance<RunEvent.State>()
        .firstOrNull { it.name == RouteRecorder.SEGMENT_EVENT && it.detail.startsWith("n=$n ") }?.detail

    private val SEG_N = Regex("^n=(\\d+)")
    private const val RULE_LAUNCH = ai.xianhuang.agent.core.agent.RuleTakeover.EVENT_LAUNCH
    private const val RULE_KICKOFF = ai.xianhuang.agent.core.agent.RuleTakeover.EVENT_KICKOFF
    private val WAIT_STATES = setOf("waiting_input", "waiting_takeover", "waiting_confirmation")
    const val OUTCOME_USER_CANCEL = "user_cancel"
    const val TRIGGER_MANUAL = "manual"
    const val TRIGGER_SCHEDULED = "scheduled"
}

/**
 * 执行回报请求体(契约 §3.5;App 层的 CardRunReport 与它同形)。放在 core 是为了 [CardRun.report] 可单测。
 */
data class CardReportBody(
    val useId: String,
    val outcome: String,
    val trigger: String,
    val stuckStep: Int?,
    val stuckReason: String?,
    val segments: List<Segment>,
    val engine: String?,
) {
    data class Segment(val n: Int, val packageName: String, val appVersion: String?, val result: String,
        val ruleHit: Boolean, val replayHit: Boolean, val steps: Int)
}
