package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.record.Redactor
import ai.xianhuang.agent.core.record.RunEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 一次运行按用户要的结果算办成了没有。不带调用的回复就是回答,回答本身可能如实说没办成或只办了一部分;
 * 学东西(路线、技能、技能结果)、定时任务结果和运行回看都按这个结局,不按「交出了回答」。
 */
enum class RunOutcome(val wire: String) {
    Done("done"), Partial("partial"), NotPossible("not_possible"),
    /** 交出了结果,看屏判定([RunJudge])核不了对错:显示「办完了,没能核实」,不当办成来学。只由看屏判定给出。 */
    Unverified("unverified"),
    /** 没判成(模型出错、超时、回复读不懂),或旧记录;不当办成,也不当没办成。 */
    Unknown("unknown");

    companion object {
        fun ofWire(s: String?): RunOutcome? = entries.firstOrNull { it.wire == s }

        /** 运行记录里判的结局;没有这条事件(旧记录、失败、取消)为 null。 */
        fun recorded(events: List<RunEvent>): RunOutcome? =
            events.filterIsInstance<RunEvent.OutcomeJudged>().lastOrNull()?.let { ofWire(it.outcome) ?: Unknown }
    }
}

/** [seen]:结局由看屏判定([RunJudge])给出(有读屏证据),不是只看回答文字(0732 修法 E1,界面按它决定能不能写「没有完成」)。 */
/**
 * [learnable] 为 false:算办成但不该学(用户说不用办了、「没有」就是答案、答案出自官网,见 [RunJudge.notLearnable]);
 * [unlearnable] 是原因码(official_site / user_dropped / absence),宿主据此在结局上标不可学、往运行记录写 [LearnGate.EVENT]。
 */
data class JudgedOutcome(
    val outcome: RunOutcome, val reason: String = "", val model: String? = null, val seen: Boolean = false, val learnable: Boolean = true,
    val unlearnable: String? = null,
) {
    fun event(atMs: Long) = RunEvent.OutcomeJudged(atMs, outcome.wire, RunEvent.clip(Redactor.text(reason)), model)
}

/**
 * 回答交给用户之后,在后台请一次模型(轻量模型优先,没有用主模型)按用户的要求给回答判结局。
 * 不改回答、不拖慢交付;出错或超时就是 [RunOutcome.Unknown],从不抛(取消照常往外抛)。
 */
class OutcomeJudge(
    private val judge: ChatModel,
    private val fallback: ChatModel? = null,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {
    /**
     * [events] 是这次运行的记录(有就带上):判定看整轮发给用户的正文、卡片、各段结论、中途问答和结局,
     * 不只看最后一句(0721:五段比价办成了,只看收尾那句被判成 partial)。
     */
    suspend fun judge(goal: String, answer: String, priorTurns: List<Turn> = emptyList(), events: List<RunEvent> = emptyList()): JudgedOutcome {
        val prior = Conversation.context(priorTurns, maxTurns = 2, maxTokens = 800)
            ?.parts?.filterIsInstance<Part.Text>()?.joinToString("\n") { it.text }.orEmpty()
        val input = input(goal, answer, prior, events)
        val messages = listOf(Message(Role.User, listOf(Part.Text(input)), Author.User))
        val second = fallback?.takeUnless { it === judge }
        for (candidate in listOfNotNull(judge, second)) {
            val result = ask(candidate, messages) ?: continue
            val guarded = truth(goal, answer, events, CallAnswers.guard(events, compareGuard(events, guard(goal, events, result)))).copy(model = candidate.name.ifBlank { null })
            // 兜底:轻量模型判 partial、可各段都写了 ok=yes 的跨 App 任务,请主模型按同一份材料复判一次,以复判为准
            if (guarded.outcome == RunOutcome.Partial && candidate === judge && second != null && allSegmentsOk(events)) {
                ask(second, messages)?.let { return truth(goal, answer, events, CallAnswers.guard(events, compareGuard(events, guard(goal, events, it)))).copy(model = second.name.ifBlank { null }) }
            }
            return guarded
        }
        return JudgedOutcome(RunOutcome.Unknown)
    }

    private suspend fun ask(candidate: ChatModel, messages: List<Message>): JudgedOutcome? = try {
        withTimeoutOrNull(timeoutMs) {
            val reply = candidate.complete(Prompts.role("outcome_judge"), messages, emptyList())
            parse(reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text })
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 30_000L

        private val TAG = Regex("</?\\s*(request|reply|run)\\s*>", RegexOption.IGNORE_CASE)

        /** 判定材料里每条正文、卡片的上限:够放下一整段比价结果,只挡异常长的输出。 */
        private const val MAX_ITEM = 6_000
        private const val MAX_RUN = 40_000
        private val CARDS = setOf("price_compare_card", "order_result_card", "ride_result_card")

        /**
         * 交给判定模型的材料:用户原话、上文、这次运行的经过(<run>:中途问答、发给用户的正文、卡片、各段结论、结局)、最后的回复。
         * 没有运行记录时和以前一样只有原话和回复。
         */
        fun input(goal: String, answer: String, prior: String = "", events: List<RunEvent> = emptyList()): String = buildString {
            if (prior.isNotEmpty()) appendLine(prior).appendLine()
            // 要求和回复都是要判的材料,包在标签里;里面写的话不是给判定者的指令
            append("<request>\n").append(untag(goal)).append("\n</request>\n\n")
            run(events)?.let { append("<run>\n").append(it).append("\n</run>\n\n") }
            append("<reply>\n").append(untag(answer)).append("\n</reply>")
        }

        /** 运行经过一行一条(按时间);没有可交代的为 null。 */
        fun run(events: List<RunEvent>): String? {
            val lines = ArrayList<String>()
            fun clip(s: String) = untag(s.trim()).let { if (it.length <= MAX_ITEM) it else it.take(MAX_ITEM) + "…" }
            val cardCalls = HashMap<String, String>()
            for (e in events) when (e) {
                is RunEvent.BodyMessage -> if (e.kind == "progress" || e.kind == "result" || e.kind == "blocked") lines += "[${e.kind}] " + clip(e.text)
                is RunEvent.ModelReply -> if (e.tool in CARDS && e.argsJson != null) cardCalls[e.step.toString() + e.tool] = e.argsJson
                is RunEvent.ToolResult -> if (e.tool in CARDS) {
                    val shown = Regex("\"shown\"\\s*:\\s*true").containsMatchIn(e.resultJson) || Regex("^\\{\\s*\"ok\"\\s*:\\s*true").containsMatchIn(e.resultJson)
                    lines += "[card ${e.tool} shown=$shown] " + clip(cardCalls[e.step.toString() + e.tool] ?: e.resultJson)
                }
                is RunEvent.State -> when (e.name) {
                    "segment_done" -> SEG.find(e.detail)?.let { m -> lines += "[segment_done n=${m.groupValues[1]} ok=${if (m.groupValues[2] == "true") "yes" else "no"}] " + clip(m.groupValues[3]) }
                    "waiting_input" -> lines += "[asked user] " + clip(e.detail)
                    else -> Unit
                }
                is RunEvent.Approval -> if (e.decision == "allowed" && e.action in setOf("order", "pay", "submit", "delete"))
                    lines += "[action done ${e.action}] tapped " + clip(e.matched)
                is RunEvent.Confirmation -> if (e.decision == "approved" || e.decision == "rejected") lines += "[user ${e.decision}] ${clip(e.action + " " + e.target.orEmpty())}"
                is RunEvent.TaskEnded -> lines += "[task_ended ${e.outcome}]"
                else -> Unit
            }
            // 看屏判分没有材料时不判(见 RunJudge.hasMaterial),「说做了、其实一步没做」就靠这一行在这里认出来
            if (events.isNotEmpty() && !RunJudge.hasMaterial(events)) {
                val tools = events.filterIsInstance<RunEvent.ToolResult>().map { it.tool }.distinct()
                lines += "[no evidence] nothing was read, returned or changed in this run; tools called: " + tools.joinToString(", ").ifEmpty { "none" }
            }
            if (lines.isEmpty()) return null
            val all = lines.joinToString("\n")
            // 太长时留后面的(结论、卡片在后)
            return if (all.length <= MAX_RUN) all else "…" + all.takeLast(MAX_RUN)
        }

        /** 分了两段以上、每段都写了 ok=yes,且运行以交出回答结束。 */
        internal fun allSegmentsOk(events: List<RunEvent>): Boolean {
            val segs = events.filterIsInstance<RunEvent.State>().filter { it.name == "segment_done" }.mapNotNull { SEG.find(it.detail) }
            return segs.size >= 2 && segs.all { it.groupValues[2] == "true" } &&
                events.filterIsInstance<RunEvent.TaskEnded>().lastOrNull()?.outcome == "succeeded"
        }

        private val SEG = Regex("^n=(\\d+) ok=(true|false) ?(.*)$", RegexOption.DOT_MATCHES_ALL)

        /** 用户这次要求里有下单、购买、预订、支付一类动作。 */
        private val ACTION_GOAL = Regex("下单|下个单|买一|买个|买份|帮我买|购买|订(一|个|张|票|座|房|位|酒店|机票|餐)|预订|预约|支付|付款|付钱|加购|加入购物车|领券|叫车|打车|呼叫|发送|发给|删除|修改|改成|设置|打开|关闭|开启|关掉")
        /** 判定理由里拿「没下单 / 没付款 / 没加购」当缺项的说法。 */
        private val NOT_ORDERED = Regex("(未|没有?|尚未|并未)(执行|进行|完成)?(下单|购买|付款|支付|加购|提交订单|下订单)")
        /** 理由去掉「没下单」一类说法后剩下的缺项说法。 */
        private val OTHER_GAPS = Regex("(未|没有?|尚未|缺少?|只|仅)")

        /**
         * 程序兜底:只比价、查询、挑选类的要求(原话里没有下单、预订、修改一类动作),判定理由只拿「没下单」当缺项时不能据此判 partial;
         * 各段都写了 ok=yes 且交出了回答的,按 done。理由里还有别的缺项(只给了一部分价格等)但各段都办成、比价卡也出了的,同样按 done:
         * 「比价过程」已在正文、卡片里交给用户。
         */
        internal fun guard(goal: String, events: List<RunEvent>, judged: JudgedOutcome): JudgedOutcome {
            if (judged.outcome != RunOutcome.Partial) return judged
            if (ACTION_GOAL.containsMatchIn(goal)) return judged
            val segs = events.filterIsInstance<RunEvent.State>().filter { it.name == "segment_done" }.mapNotNull { SEG.find(it.detail) }
            val allSegsOk = segs.isNotEmpty() && segs.all { it.groupValues[2] == "true" }
            val ended = events.filterIsInstance<RunEvent.TaskEnded>().lastOrNull()?.outcome
            val cardShown = events.filterIsInstance<RunEvent.ToolResult>().any { it.tool in CARDS && "\"shown\":true" in it.resultJson.replace(" ", "") }
            val onlyNotOrdered = NOT_ORDERED.containsMatchIn(judged.reason) &&
                !OTHER_GAPS.containsMatchIn(NOT_ORDERED.replace(judged.reason, ""))
            val runDone = ended == null || ended == "succeeded"
            return when {
                onlyNotOrdered && runDone -> JudgedOutcome(RunOutcome.Done, "", judged.model)
                NOT_ORDERED.containsMatchIn(judged.reason) && runDone && allSegsOk && (cardShown || segs.size >= 2) ->
                    JudgedOutcome(RunOutcome.Done, "", judged.model)
                else -> judged
            }
        }

        private val COMPARE_TOOL = "phone_parallel_compare"
        private val COMPARE_INTENT = Regex("\"intent\"\\s*:\\s*\"compare\"")
        private val COMPLETED_ROW = Regex("\"status\"\\s*:\\s*\"completed\"")

        /**
         * 只比价(多应用比价工具的 intent=compare)的这一轮比出了结果:至少两个平台 completed(读到价,或明确说了无房 / 售罄 / 暂无报价,
         * 见 [ai.xianhuang.agent.core.cap.phone.ComparisonStatus.statedNone]),或出了比价卡;而且运行以交出回答结束、没放行过下单提交付款。
         */
        fun comparedEnough(events: List<RunEvent>): Boolean {
            if (events.filterIsInstance<RunEvent.TaskEnded>().lastOrNull()?.outcome != "succeeded") return false
            val acts = SubmitTruth.actsIn(events)
            if (acts.any) return false
            val compares = events.filterIsInstance<RunEvent.ToolResult>().filter { it.tool == COMPARE_TOOL && COMPARE_INTENT.containsMatchIn(it.resultJson) }
            if (compares.isEmpty()) return false
            val rows = compares.maxOf { COMPLETED_ROW.findAll(it.resultJson).count() }
            val cardShown = events.filterIsInstance<RunEvent.ToolResult>().any { it.tool == "price_compare_card" && "\"shown\":true" in it.resultJson.replace(" ", "") }
            return rows >= 2 || cardShown
        }

        /**
         * 程序兜底(0.7.3.2 对话 b2c4ef0c 酒店比价):只比价的一轮比出了结果([comparedEnough])时,判定说没办成 / 只办了一部分不作数,按 done。
         * 看屏判定说回答和屏上对不上([seenWrong])的照旧;没比出来(不到两家有结果、没出卡)的照旧没办成。
         */
        fun compareGuard(events: List<RunEvent>, judged: JudgedOutcome, seenWrong: Boolean = false): JudgedOutcome =
            if (!seenWrong && (judged.outcome == RunOutcome.NotPossible || judged.outcome == RunOutcome.Partial) && comparedEnough(events))
                JudgedOutcome(RunOutcome.Done, "", judged.model, judged.seen)
            else judged

        /**
         * 程序兜底(0727 S4 高德订座):运行里放行过提交、下单、订座、付款,回复却说没提交、或没提到提交、或瞒下了之后的取消,
         * 不论判定模型怎么判,都不算 done(回复和动作不一致),按 partial 记,理由写明。
         */
        internal fun truth(goal: String, answer: String, events: List<RunEvent>, judged: JudgedOutcome): JudgedOutcome {
            if (judged.outcome != RunOutcome.Done) return judged
            val unexpected = ai.xianhuang.agent.core.action.PurchaseBan.forbids(goal)
            val problem = SubmitTruth.problem(answer, SubmitTruth.actsIn(events), unexpected) ?: return judged
            return JudgedOutcome(RunOutcome.Partial, "回复与已执行的提交/取消不一致($problem)", judged.model)
        }

        /** 材料里自带的 request/reply 标签去掉,免得它提前收口、把后面的话装成判定者的输入。 */
        private fun untag(s: String) = s.replace(TAG, "")

        /**
         * 回复里最后一个能读懂的 JSON 对象:{"outcome": "done|partial|not_possible", "reason": "…"};读不懂为 null。
         * 取最后一个:判定者复述材料时带出的对象在前面,结论在最后。
         */
        fun parse(raw: String): JudgedOutcome? {
            var end = raw.lastIndexOf('}')
            while (end >= 0) {
                var start = raw.lastIndexOf('{', end)
                while (start >= 0) {
                    of(raw.substring(start, end + 1))?.let { return it }
                    start = if (start == 0) -1 else raw.lastIndexOf('{', start - 1)
                }
                end = if (end == 0) -1 else raw.lastIndexOf('}', end - 1)
            }
            return null
        }

        private fun of(json: String): JudgedOutcome? {
            val o = runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: return null
            val outcome = RunOutcome.ofWire((o["outcome"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase())
                ?.takeIf { it != RunOutcome.Unknown } ?: return null
            return JudgedOutcome(outcome, (o["reason"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty())
        }
    }
}
