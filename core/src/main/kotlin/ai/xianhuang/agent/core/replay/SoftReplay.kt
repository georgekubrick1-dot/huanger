package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionOutcome
import ai.xianhuang.agent.core.action.Origin
import ai.xianhuang.agent.core.decision.Decider
import ai.xianhuang.agent.core.decision.DecisionMode
import ai.xianhuang.agent.core.decision.DecisionPolicy
import ai.xianhuang.agent.core.decision.DecisionPrompts
import ai.xianhuang.agent.core.decision.DecisionQuestion
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.record.Redactor
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 软回放的结局:最后一次照路线走的结局 [outcome](done 是走完的路线步数),软回放做过的步骤 [steps](给模型看的说明,
 * 完整不截断),为什么停下 [reason](见 [SoftReplay] 的常量),决策模型是否认为目标已达成 [claimedDone]
 * (只作交还时的提示,结论仍由主模型看屏幕、再经完成核查)。
 */
data class SoftResult(val outcome: ReplayOutcome, val steps: List<String>, val reason: String, val claimedDone: Boolean = false)

/** 一次决策模型选择的材料:问题、候选、读的那一屏(候选编号在这一屏里有效)。 */
class SoftAsk internal constructor(
    val question: DecisionQuestion.Choice,
    val state: JsonObject,
    val candidates: List<SoftCandidate>,
    val snapshot: ScreenSnapshot,
    /** 路线下一步在这一屏上要点的元素;路线下一步不可做或不是点击时为 null。 */
    val routeTarget: UiElement?,
    val routeNextOffered: Boolean,
)

/**
 * 路书软回放:[Replayer] 对不上(或走完路线)时,不立刻整段交还主模型,而是读当前屏,在闭集候选里请决策模型选下一步
 * (路线下一步 / 屏上某个控件 / 返回 / 已达成 / 交还),选中的动作经同一个 [ActionExecutor] 执行(守卫、确认卡、
 * PaymentAuth、DeferredPay 照常生效)。只在 [Decider] 启用档([DecisionMode.On])时执行;影子档见 [shadowAsk]。
 *
 * 宿主先做确定性检查,不靠决策模型选「交还」:屏上有验证码、滑块、登录、密码、刷脸、支付、授权、手机号一类字样时直接交还
 * ([SoftReplayScreen.blocker]);领取、同意、授权一类按钮和执行入口会判成不可逆的控件从不进候选。决策模型不产生文字:
 * 输入只来自路线步骤里的槽值(路线下一步),候选只有点击和返回。
 *
 * 交还主模型:选了交还、没把握(按 [DecisionPolicy] 里 soft_replay 场景的门槛)、动作后画面连续 [MAX_NO_CHANGE] 次没变、
 * 软回放累计 [MAX_STEPS] 步、出错或超时、执行入口拒绝。选「已达成」也交还,由主模型看屏幕回答、经完成核查,不直接算办成。
 */
class SoftReplay(
    private val replayer: Replayer,
    private val tools: ToolDispatcher,
    private val executor: ActionExecutor,
    private val decider: Decider,
    private val gate: suspend () -> Unit,
    private val sink: RunSink,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var seq = 0

    /** 此刻执行软回放(软回放开着、启用档、决策模型可用)。 */
    val executes: Boolean get() = decider.policy.softReplay && decider.activeFor(ROLE) && decider.policy.modeFor(ROLE) == DecisionMode.On

    /** 此刻只做影子比对(软回放开着、影子档)。 */
    val shadows: Boolean get() = decider.policy.softReplay && decider.activeFor(ROLE) && decider.policy.modeFor(ROLE) == DecisionMode.Shadow

    /**
     * 从路线结局 [first] 接着做。[first] 是 [ReplayOutcome.StoppedForConfirmation] 时原样交还(不可逆的一步只交给主模型走确认)。
     */
    suspend fun run(goal: String, choice: RouteChoice, first: ReplayOutcome): SoftResult {
        val state = Progress(first)
        return try {
            loop(goal, choice, state)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 读屏、执行里意外出错:做过的照样交代,交还主模型
            end(state.out, state.steps, ERROR)
        }
    }

    private class Progress(var out: ReplayOutcome) { val steps = mutableListOf<String>() }

    private fun uncertainWrite(choice: RouteChoice, out: ReplayOutcome): Boolean =
        out is ReplayOutcome.Diverged && out.executed &&
            choice.route.steps.getOrNull(out.done)?.let { tools.declaredRisk(it.tool) != ai.xianhuang.agent.core.tool.Risk.Read } != false

    private suspend fun loop(goal: String, choice: RouteChoice, p: Progress): SoftResult {
        val steps = p.steps
        val tapped = mutableSetOf<Pair<String, String>>()
        var noChange = 0
        while (true) {
            if (p.out is ReplayOutcome.StoppedForConfirmation) return SoftResult(p.out, steps, if (steps.isEmpty()) NOT_STARTED else STOPPED_FOR_CONFIRMATION)
            // 没看到变化不等于没写入；保留 executed 交还主模型先查结果，不再次派发同一步。
            if (uncertainWrite(choice, p.out)) return end(p.out, steps, ACTION_FAILED)
            if (steps.size >= MAX_STEPS) return end(p.out, steps, STEP_LIMIT)
            val next = p.out.done
            gate()
            val snap = replayer.read() ?: return end(p.out, steps, UNREADABLE)
            SoftReplayScreen.blocker(snap)?.let { return end(p.out, steps, BLOCKED, "blocker" to it) }
            val ask = prepare(goal, choice, next, snap, steps, tapped)
            val c = decider.ask(ROLE, ask.state, mapOf(QUESTION to ask.question)) ?: return end(p.out, steps, DECISION_FAILED)
            val picked = c[QUESTION]?.choice
            if (picked == null || !c.adopt) {
                c.finish(adopted = false)
                return end(p.out, steps, NOT_CONFIDENT)
            }
            when (picked) {
                ESCALATE -> { c.finish(); return end(p.out, steps, ESCALATED) }
                // 已达成不直接采用:交还主模型看屏幕回答,照常经完成核查
                DONE -> { c.finish(adopted = false); return SoftResult(p.out, steps, CLAIMED_DONE, claimedDone = true).also { note(it) } }
                ROUTE_NEXT -> {
                    c.finish()
                    val desc = "route step ${next + 1}: ${Replayer.describe(choice.route.steps[next], choice.slots)}"
                    when (val r = replayer.runStep(choice, next)) {
                        null -> {
                            steps += "$desc (done)"
                            noChange = 0
                            p.out = replayer.run(choice, next + 1)
                            if (p.out is ReplayOutcome.Completed) return end(p.out, steps, ROUTE_COMPLETED)
                        }
                        is ReplayOutcome.Diverged -> {
                            p.out = r
                            if (!r.executed) { steps += "$desc (could not be done)"; return end(r, steps, ACTION_FAILED) }
                            steps += "$desc (no visible change)"
                            if (uncertainWrite(choice, r)) return end(r, steps, ACTION_FAILED)
                            if (++noChange >= MAX_NO_CHANGE) return end(r, steps, NO_CHANGE)
                        }
                        else -> return end(r, steps, if (r is ReplayOutcome.StoppedForConfirmation) STOPPED_FOR_CONFIRMATION else ACTION_FAILED)
                    }
                }
                else -> {
                    c.finish()
                    val (verb, args, desc) = if (picked == BACK) Triple(Verb.Back, JsonObject(emptyMap()), "press Back") else {
                        val cand = ask.candidates.firstOrNull { it.id == picked } ?: return end(p.out, steps, DECISION_FAILED)
                        tapped += cand.element.name.trim() to cand.where
                        Triple(Verb.Tap, JsonObject(mapOf("ref" to JsonPrimitive(cand.element.ref), "snapshotId" to JsonPrimitive(snap.snapshotId))),
                            "tap ${cand.what} (${cand.where})")
                    }
                    when (val r = act(verb, args)) {
                        Acted.Changed -> { steps += "$desc (screen changed)"; noChange = 0 }
                        Acted.Unchanged -> {
                            steps += "$desc (no visible change)"
                            if (++noChange >= MAX_NO_CHANGE) return end(p.out, steps, NO_CHANGE)
                        }
                        is Acted.Failed -> { steps += "$desc (${r.why})"; return end(p.out, steps, ACTION_FAILED) }
                    }
                    // 动了之后路线下一步又对得上(锚点都在):接着照路线确定性地走
                    val now = replayer.read()
                    if (now != null && next < choice.route.steps.size && replayer.fits(choice, next, now, strict = true)) {
                        p.out = replayer.run(choice, next)
                        if (p.out is ReplayOutcome.Completed) return end(p.out, steps, ROUTE_COMPLETED)
                    }
                }
            }
        }
    }

    /**
     * 为当前屏准备一次选择:候选控件(去掉做过的路书步骤的控件、这次点过的、路线下一步本身)、固定项,
     * 说明里写目标、路书剩下的步骤、屏幕关键文字;state 只放候选和历史。
     */
    fun prepare(goal: String, choice: RouteChoice, next: Int, snap: ScreenSnapshot, history: List<String>, tapped: Set<Pair<String, String>> = emptySet()): SoftAsk {
        val route = choice.route.steps
        val remaining = route.withIndex().drop(next).map { (i, st) -> "${i + 1}. ${Replayer.describe(st, choice.slots)}" }
        val routeNext = next < route.size && replayer.fits(choice, next, snap, strict = false)
        val routeTarget = if (routeNext) replayer.target(choice, next, snap) else null
        // 做过的路书步骤在这一屏上对应的控件:不再给,防止重复点
        val doneTargets = (0 until minOf(next, route.size)).mapNotNull { replayer.target(choice, it, snap) }
        val hints = remaining + goal
        val candidates = SoftReplayScreen.candidates(snap, hints) { e ->
            e === routeTarget || doneTargets.any { it === e } || (e.name.trim() to SoftReplayScreen.region(e)) in tapped
        }
        val vars = arrayOf<Pair<String, Any?>>(
            "goal" to Redactor.text(goal),
            "route" to remaining.joinToString("\n").ifEmpty { "(none)" },
            "app" to (snap.packageName ?: "unknown"),
            "screen" to SoftReplayScreen.keyTexts(snap, hints).ifEmpty { "(no text)" },
            "route_next" to (if (routeNext) Replayer.describe(route[next], choice.slots) else "-"),
        )
        val base = DecisionPrompts.choice(QUESTION_FILE, *vars)
        val template = DecisionPrompts.entries(QUESTION_FILE).getValue("candidate")
        val options = LinkedHashMap<String, String>()
        if (routeNext) options[ROUTE_NEXT] = base.options.getValue(ROUTE_NEXT)
        for (c in candidates) options[c.id] = Prompts.fill(template, mapOf("what" to c.what, "where" to c.where))
        for (k in listOf(BACK, DONE, ESCALATE)) options[k] = base.options.getValue(k)
        val state = buildJsonObject {
            put("candidates", JsonArray(candidates.map { c -> buildJsonObject { put("id", c.id); put("what", c.what); put("where", c.where) } }))
            put("history", JsonArray(history.map { JsonPrimitive(it) }))
        }
        return SoftAsk(DecisionQuestion.Choice(base.instructions, options), state, candidates, snap, routeTarget, routeNext)
    }

    /**
     * 影子档:路线对不上、交还主模型时,对交还读的那一屏 [snap] 问一次决策模型(不执行)。屏上有要交还的字样时不问(为 null)。
     * 返回的 [Shadow] 等主模型给出下一步后用 [Shadow.compare] 记一条比对。
     */
    suspend fun shadowAsk(goal: String, choice: RouteChoice, out: ReplayOutcome, snap: ScreenSnapshot): Shadow? {
        if (!shadows) return null
        if (SoftReplayScreen.blocker(snap) != null) return null
        val ask = prepare(goal, choice, out.done, snap, emptyList())
        val c = decider.ask(ROLE, ask.state, mapOf(QUESTION to ask.question)) ?: return null
        return Shadow(c, ask)
    }

    /** 一次影子问答,等主模型的下一步来比对。 */
    class Shadow internal constructor(private val consult: Decider.Consult, val ask: SoftAsk) {
        /** 决策模型选的。 */
        val choice: String? get() = consult[QUESTION]?.choice

        /** 记下主模型的选择(已换成同一套选项名,见 [llmChoice])。只记一次。 */
        fun compare(llm: String) = consult.finish(adopted = false, llmChoice = llm)
    }

    private sealed interface Acted {
        data object Changed : Acted
        data object Unchanged : Acted
        data class Failed(val why: String) : Acted
    }

    private suspend fun act(verb: Verb, args: JsonObject): Acted {
        val tool = tools.index.nameOf(verb, tools.surface) ?: return Acted.Failed("no such action here")
        return when (val o = executor.run(Part.ToolCall("soft-replay-${++seq}", tool, args.toString()), Origin.SoftReplay)) {
            is ActionOutcome.Refused -> Acted.Failed("not done: ${o.code}")
            is ActionOutcome.Cancelled -> Acted.Failed("cancelled")
            is ActionOutcome.Ran -> {
                val c = o.exec.content
                when {
                    o.exec.outcome != null || c["ok"] != JsonPrimitive(true) ->
                        Acted.Failed("failed" + ((c["error"] as? JsonPrimitive)?.contentOrNull?.let { ": $it" } ?: ""))
                    c["changed"] == JsonPrimitive(false) -> Acted.Unchanged
                    else -> Acted.Changed
                }
            }
        }
    }

    private fun end(out: ReplayOutcome, steps: List<String>, reason: String, detail: Pair<String, String>? = null): SoftResult =
        SoftResult(out, steps.toList(), reason).also { note(it, detail?.second) }

    private fun note(r: SoftResult, detail: String? = null) {
        val text = r.reason + " after ${r.steps.size} step(s)" + (detail?.let { ": $it" } ?: "")
        try { sink.event(RunEvent.State(clock(), "soft_replay_handback", RunEvent.clip(Redactor.text(text)))) }
        catch (e: CancellationException) { throw e } catch (e: Exception) { /* 记录失败不影响回放 */ }
    }

    companion object {
        const val ROLE = DecisionPolicy.SOFT_REPLAY
        const val QUESTION = "next"
        const val QUESTION_FILE = "soft_replay"
        const val ROUTE_NEXT = "route_next"
        const val BACK = "back"
        const val DONE = "done"
        const val ESCALATE = "escalate_to_llm"
        /** 主模型的下一步不在候选里(打字、滑动、点了不在候选里的控件……)。 */
        const val OTHER = "other"

        /** 软回放最多做几步(不含重新对上后照路线走的步)。 */
        const val MAX_STEPS = 8
        /** 动作后画面连续几次没变就交还。 */
        const val MAX_NO_CHANGE = 2

        // 交还原因(运行记录 soft_replay_handback、交还说明里用)
        const val NOT_STARTED = "not_started"
        const val BLOCKED = "blocked_screen"
        const val ESCALATED = "escalated"
        const val NOT_CONFIDENT = "not_confident"
        const val DECISION_FAILED = "decision_failed"
        const val CLAIMED_DONE = "claimed_done"
        const val NO_CHANGE = "no_change"
        const val STEP_LIMIT = "step_limit"
        const val ACTION_FAILED = "action_failed"
        const val UNREADABLE = "unreadable"
        const val STOPPED_FOR_CONFIRMATION = "stopped_for_confirmation"
        const val ROUTE_COMPLETED = "route_completed"
        const val ERROR = "error"

        /**
         * 主模型的下一步换成软回放的选项名(影子比对用):点了候选里的控件是它的 c 编号,点了路线下一步的控件是 route_next,
         * 返回是 back,不带调用(直接回答)是 done,追问、交给用户、确认、放弃是 escalate_to_llm,其余是 [OTHER]。
         */
        fun llmChoice(ask: SoftAsk, verb: Verb?, args: JsonObject?): String {
            if (verb == null) return DONE
            return when (verb) {
                Verb.Back -> BACK
                Verb.Tap -> {
                    val ref = (args?.get("ref") as? JsonPrimitive)?.contentOrNull
                    val sid = (args?.get("snapshotId") as? JsonPrimitive)?.contentOrNull
                    if (ref == null || sid != ask.snapshot.snapshotId) OTHER
                    else if (ask.routeNextOffered && ask.routeTarget?.ref == ref) ROUTE_NEXT
                    else ask.candidates.firstOrNull { it.element.ref == ref }?.id ?: OTHER
                }
                Verb.AskUser, Verb.HandToUser, Verb.RequestConfirmation, Verb.EndNotDone, Verb.HandleObstacle -> ESCALATE
                else -> OTHER
            }
        }
    }
}
