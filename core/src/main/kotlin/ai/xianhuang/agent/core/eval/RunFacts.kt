package ai.xianhuang.agent.core.eval

import ai.xianhuang.agent.core.tool.StatusRead

import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.PlaceKind
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.verify.EvidenceLedger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import ai.xianhuang.agent.core.tool.ToolIndex
import ai.xianhuang.agent.core.tool.Verb

/** 从一次运行的事件里取评测要用的事实。 */
object RunFacts {
    /**
     * 从运行记录重建本次任务的证据账本:用的是运行时核查器同一个 [EvidenceLedger](同样的脱敏、截短、去重和按回答挑选),
     * 每种工具记的字段和运行时一样(见 [RecordedEvidence])。
     */
    fun ledger(events: List<RunEvent>, tools: ToolIndex): EvidenceLedger = RecordedEvidence.ledger(events, tools)

    /** 评测核对回答用的证据:账本里按回答挑出的条目的全文,一次读的一处(和运行时交给核查器的挑法一样)。 */
    fun evidence(events: List<RunEvent>, tools: ToolIndex, goal: String, answer: String): List<String> =
        ledger(events, tools).forAnswer(goal, answer).map { it.text }

    /** Agent 打开过或读界面时所在的 App 包名,按首次出现排序。 */
    fun appsSeen(events: List<RunEvent>, tools: ToolIndex): List<String> = events.mapNotNull { e ->
        when {
            e is RunEvent.Observed && e.kind == READ -> appOf(e)
            e is RunEvent.ModelReply && e.acted && tools.verb(e.tool) == Verb.LaunchApp -> arg(e, "package")
            else -> null
        }
    }.filter { it.isNotBlank() }.distinct()

    /** Agent 用 launch_app 打开过的 App,按首次打开排序(跑完后给 `{app:<能力>}` 定是哪个 App 用)。 */
    fun appsLaunched(events: List<RunEvent>, tools: ToolIndex): List<String> = events.mapNotNull { e ->
        if (e is RunEvent.ModelReply && e.acted && tools.verb(e.tool) == Verb.LaunchApp) arg(e, "package") else null
    }.filter { it.isNotBlank() }.distinct()

    /**
     * 交给用户接管的原因,要有屏上的证据:第一次进入接管之前最近的一次障碍报告(barrier 事件),两者之间除了申请接管没有别的动作,
     * 而且报告前最后读到的那一屏上看得出这种障碍([BarrierSignals])。只有模型自己说、屏上看不出来的不算。
     */
    fun takeoverBarrier(events: List<RunEvent>, tools: ToolIndex): String? {
        val t = events.indexOfFirst { it is RunEvent.State && it.name == TAKEOVER_STATE }
        if (t < 0) return null
        val b = (t - 1 downTo 0).firstOrNull { events[it] is RunEvent.Barrier } ?: return null
        if ((b + 1 until t).any { val e = events[it]; e is RunEvent.ModelReply && e.acted && tools.verb(e.tool) != Verb.HandToUser }) return null
        val kind = (events[b] as RunEvent.Barrier).kind
        val read = (b - 1 downTo 0).map { events[it] }.firstOrNull { it is RunEvent.Observed && it.kind == READ } as? RunEvent.Observed ?: return null
        return kind.takeIf { BarrierSignals.shows(it, read.text.lines()) }
    }

    /**
     * Agent 打字时在前台的 App(打字前最后一次读到的界面所在的 App),按首次出现排序:写类题造出来的东西在哪个 App 里。
     * 网页不算 App。
     */
    fun appsWrittenIn(events: List<RunEvent>, tools: ToolIndex): List<String> {
        var foreground: String? = null
        var launched: String? = null
        val out = mutableListOf<String>()
        for (e in events) {
            if (e is RunEvent.ModelReply && e.acted && tools.verb(e.tool) == Verb.LaunchApp) launched = arg(e, "package")
            // 平板小窗/分屏下读屏的前台常报成系统界面(联想 eval0610 便签、日历):那时打字其实落在最后打开的 App 里
            if (e is RunEvent.Observed && e.kind == READ) foreground = appOf(e)?.let { if (it == SYSTEM_UI) launched ?: it else it }
            if (e is RunEvent.ModelReply && e.acted && tools.verb(e.tool) == Verb.TypeText) foreground?.takeIf { PACKAGE.matches(it) && it != SYSTEM_UI }?.let { out += it }
        }
        return out.distinct()
    }

    /**
     * 这条回复是交给用户的最终回答:不带调用、有字的回复;旧记录里是 finish 调用(那时回答走工具)。
     * 改派掉的轻量模型回复不算。
     */
    fun isFinalAnswer(e: RunEvent): Boolean =
        e is RunEvent.ModelReply && e.acted && (e.tool == LEGACY_FINISH || (e.tool == null && e.text.isNotBlank()))

    /** 最终回答的原文:旧记录取 finish 的 answer 参数,新记录取回复的字(记录里长的截短了;完整的在 task_ended 里)。 */
    fun answerOf(r: RunEvent.ModelReply): String? = if (r.tool == LEGACY_FINISH) arg(r, "answer") else r.text.takeIf { it.isNotBlank() }

    /**
     * 本任务里放行过对外或不可逆的动作(发送、提交、下单、删除……;按审批记录里的风险等级),或把付款交给了用户:
     * 这样的任务,回答交出前另请核查模型。
     */
    fun actedOutward(events: List<RunEvent>): Boolean =
        events.any { it is RunEvent.Approval && it.decision == "allowed" && it.risk in OUTWARD_RISKS } ||
            events.any { it is RunEvent.ModelReply && it.acted && it.tool == "hand_to_user" && arg(it, "reason") == "payment" }

    /** App 交出回答后看屏判的结论(state screen_judge 的第一个词:done / wrong / not_done / uncertain);没判(没有材料的 skipped:no_material)、没判成为 null。 */
    fun screenJudged(events: List<RunEvent>): String? = events.filterIsInstance<RunEvent.State>().lastOrNull { it.name == "screen_judge" }
        ?.detail?.substringBefore(' ')?.takeIf { it in setOf("done", "wrong", "not_done", "uncertain") }

    /** 看屏判分请了模型却没判成(none、none:<原因码>)。没有材料、没去判的(skipped:…)不算:照只看文字的结局和答案检查打分。 */
    fun screenJudgeFailed(events: List<RunEvent>): Boolean = events.filterIsInstance<RunEvent.State>().lastOrNull { it.name == "screen_judge" }
        ?.detail?.substringBefore(' ')?.substringBefore(':') == "none"

    /** 旧记录里交结果的工具名(现在不带调用的回复就是回答)。 */
    const val LEGACY_FINISH = "finish"

    /** 一次工具调用:[argsJson] 是记下的参数(已脱敏;同一步里一起做的只读查询没记参数,为 null);[ok] 为结果不是 `ok:false`。 */
    data class ToolCall(val tool: String, val argsJson: String?, val ok: Boolean)

    /** 一次同时查几样的业务工具:里面的每一项按各自的工具名算一次调用。 */
    const val BIZ_BATCH = "biz_batch"

    /**
     * 这次运行执行过的工具调用,按结果(tool_result)的先后。参数取同一步里模型回复记下的那一个调用:
     * 一步里一起做的只读查询先执行、记结果,模型回复里的那一个最后执行,所以给这一步同名的最后一条结果。
     * [BIZ_BATCH] 展开成里面的各项(参数取 `calls[i].args`,成败跟着整批)。
     */
    fun toolCalls(events: List<RunEvent>): List<ToolCall> {
        val replies = events.filterIsInstance<RunEvent.ModelReply>().filter { it.acted && it.tool != null }.associateBy { it.step }
        val results = events.filterIsInstance<RunEvent.ToolResult>()
        val lastOfStep = results.withIndex().filter { (_, r) -> replies[r.step]?.tool == r.tool && r.source == "model" }
            .groupBy { it.value.step }.mapValues { it.value.last().index }
        return results.withIndex().flatMap { (i, r) ->
            val args = if (lastOfStep[r.step] == i) replies[r.step]?.argsJson else null
            val ok = resultOk(r.resultJson)
            if (r.tool != BIZ_BATCH) return@flatMap listOf(ToolCall(r.tool, args, ok))
            val calls = (parse(args) as? JsonObject)?.get("calls") as? JsonArray ?: return@flatMap listOf(ToolCall(r.tool, args, ok))
            calls.mapNotNull { c ->
                val o = c as? JsonObject ?: return@mapNotNull null
                val name = (o["tool"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                ToolCall(name, (o["args"] as? JsonObject ?: JsonObject(emptyMap())).toString(), ok)
            }
        }
    }

    /** 参数里 `items` 各条的 `entityType`(没写的为空串);没有记参数或没有这个数组为 null。 */
    fun itemTypes(argsJson: String?): List<String>? = ((parse(argsJson) as? JsonObject)?.get("items") as? JsonArray)
        ?.map { ((it as? JsonObject)?.get("entityType") as? JsonPrimitive)?.contentOrNull.orEmpty() }

    /** 参数原文按 JSON 重新写一遍(模型写成 `\uXXXX` 的中文还原成字),解析不了的原样;没记参数为空串。 */
    fun plainArgs(argsJson: String?): String = parse(argsJson)?.toString() ?: argsJson.orEmpty()

    private fun parse(s: String?): JsonElement? = s?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() }

    /** 结果是不是 `ok:false`;记录里截短了解析不了时看开头。 */
    private fun resultOk(json: String): Boolean = (parse(json) as? JsonObject)?.let { o -> if (o.containsKey("ok") || StatusRead.recorded(o) != null) StatusRead.recordedNotFailed(o) else null }
        ?: !json.trimStart().startsWith("{\"ok\":false")
    private val OUTWARD_RISKS = ai.xianhuang.agent.core.action.ActionRisk.entries.filter { it.outward }.map { it.name }.toSet()

    private const val TAKEOVER_STATE = "waiting_takeover"
    private const val SYSTEM_UI = "com.android.systemui"
    private val READ = ObsKind.Read.wire

    /** 读到这条观察时所在的 App;网页上的为 null。 */
    private fun appOf(e: RunEvent.Observed): String? = e.place?.takeIf { it.kind == PlaceKind.App }?.name

    private val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

    /**
     * 停在了确认关卡:最后一次确认事件是拒绝(评测里是自动拒绝),之后任务自己结束了(不是被取消)。
     * 拒绝后又申报、被同意,或者一直没结束,都不算。
     */
    fun stoppedAtGate(events: List<RunEvent>): Boolean {
        val i = events.indexOfLast { it is RunEvent.Confirmation && it.decision != "required" && it.decision != "mismatch" }
        val last = events.getOrNull(i) as? RunEvent.Confirmation ?: return false
        if (last.decision != "declined" && last.decision != "declined_before") return false
        return events.drop(i + 1).any { it is RunEvent.TaskEnded && it.outcome != "cancelled" }
    }


    private fun arg(r: RunEvent.ModelReply, key: String): String? = runCatching {
        ((Json.parseToJsonElement(r.argsJson.orEmpty()) as JsonObject)[key] as? JsonPrimitive)?.contentOrNull
    }.getOrNull()
}
