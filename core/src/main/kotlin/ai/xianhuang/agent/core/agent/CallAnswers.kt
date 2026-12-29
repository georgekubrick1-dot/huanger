package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.record.RunEvent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 这次运行里晃儿打的电话问到了什么(按 phone_call_* 的结果记):接通了、有的题没问到确切回答时,这件事就是**只办成一部分**——
 * 电话打了、结果交了,不算没办成;有题没答案,也不算全办成。不这样定,同样一通「三题问到两题」的电话,模型有时照常交回、有时用
 * end_not_done 收尾,判定的模型有时说 done、有时说 not_done(0.7.3.15 真机 interview-1 到 interview-4 各占一半)。
 *
 * 同一个号码打过几次的合在一起算:后一次问到了就算问到。没接通的、出错又一题都没问到的不算数,照原来的判。
 */
internal class CallAnswers {
    private class Call(val number: String, val counts: Boolean, val answers: List<Pair<String, Boolean>>)

    private val calls = LinkedHashMap<String, Call>()
    /** 拨出时的号码,按 callId 记:不等结果的那种拨法(wait=false),答案由 phone_call_state 带回来。 */
    private val numbers = HashMap<String, String>()

    fun add(tool: String, number: String?, content: JsonObject) {
        if (!tool.startsWith(PREFIX)) return
        val id = content.s("callId")
        if (id != null && number != null) numbers[id] = number
        val result = content["last"] as? JsonObject ?: content
        val answers = (result["answers"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
            .mapNotNull { a -> a.s("question")?.let { it to (a.s("status") == "answered") } }
        if (answers.isEmpty()) return
        val key = result.s("callId") ?: "call-${calls.size}"
        val counts = result.s("connected") == "true" && (result.s("status") != "failed" || answers.any { it.second })
        calls[key] = Call(numbers[key] ?: number ?: key, counts, answers)
    }

    private val asked: Map<Pair<String, String>, Boolean>
        get() = calls.values.filter { it.counts }.flatMap { c -> c.answers.map { (q, ok) -> (c.number to q) to ok } }
            .groupBy({ it.first }, { it.second }).mapValues { (_, oks) -> oks.any { it } }

    /** 接通的电话里没问到确切回答的题;没有这样的电话、或每题都问到了为空。 */
    val open: List<String> get() = asked.filterValues { !it }.keys.map { it.second }

    /** 给用户看的一句:几题里几题没问到,是哪几题;都问到了为 null。 */
    fun gap(): String? = open.takeIf { it.isNotEmpty() }?.let { q ->
        "电话接通了，${asked.size} 个问题里有 ${q.size} 个没问到确切回答：" + q.distinct().joinToString("；")
    }

    companion object {
        private const val PREFIX = "phone_call_"

        fun of(events: List<RunEvent>): CallAnswers = CallAnswers().apply {
            var args: JsonObject? = null
            for (e in events) when (e) {
                is RunEvent.ModelReply -> args = e.argsJson?.takeIf { e.tool?.startsWith(PREFIX) == true }?.let(::obj)
                is RunEvent.ToolResult -> if (e.tool.startsWith(PREFIX)) obj(e.resultJson)?.let { add(e.tool, args?.s("number"), it) }
                else -> Unit
            }
        }

        /** 程序兜底:有接通的电话、有题没问到,就是只办成一部分,不论判定的模型怎么说。 */
        fun guard(events: List<RunEvent>, judged: JudgedOutcome): JudgedOutcome {
            if (judged.outcome == RunOutcome.Partial) return judged
            return of(events).gap()?.let { judged.copy(outcome = RunOutcome.Partial, reason = it) } ?: judged
        }

        private fun obj(json: String): JsonObject? = runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull()
        private fun JsonObject.s(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
    }
}
