package ai.xianhuang.agent.core.tool

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/*
 * F3/E B1:在工具已有的结果上补统一返回约定的字段(构造函数见 ToolResults.kt)。
 * 原有字段不动,status / executed / evidence / expect 接在后面;`f3.status_text` 不在 on 档时分发器把 status、evidence、expect
 * 挪进运行记录,模型看到的和以前一样。已经声明过 status 的结果原样返回;ok 对不上(给失败结果标已核实之类)也原样返回。
 */

private val ToolExecution.okTrue: Boolean get() = content["ok"] == JsonPrimitive(true)
private val ToolExecution.okFalse: Boolean get() = content["ok"] == JsonPrimitive(false)
private val ToolExecution.declared: Boolean get() = ToolStatus.declared(content) != null

private fun ToolExecution.plus(extra: JsonObject): ToolExecution = with(content = JsonObject(content + extra))

/** 结果里的错误码;没有为 null。 */
internal val ToolExecution.errorCode: String? get() = (content["error"] as? JsonPrimitive)?.contentOrNull

/** 效果达成并有读回([verifiedObj]);写类工具要给 [expect],交回答前账本按它再读一次。 */
internal fun ToolExecution.markVerified(by: String, what: String, expect: JsonObject? = null): ToolExecution =
    if (!okTrue || declared) this else plus(verifiedObj(by, what, expect))

/** 已派发、效果没核实([dispatchedObj]);[expect] 为 null 时账本只能记成无法读回。 */
internal fun ToolExecution.markDispatched(expect: JsonObject?): ToolExecution =
    if (!okTrue || declared) this else plus(dispatchedObj(expect))

/** 只读到、没有对外动作(诊断、只看弹窗、登记意图):done_verified,executed=false,账本不记。 */
internal fun ToolExecution.markRead(by: String, what: String, executed: Boolean = false): ToolExecution =
    if (!okTrue || declared) this else plus(buildJsonObject {
        put(ToolStatus.STATUS, ToolStatusKind.DoneVerified.wire); put(ToolStatus.EXECUTED, executed)
        put(ToolStatus.EVIDENCE, buildJsonObject { put("by", by); put("what", what.take(200)) })
    })

/**
 * 一部分达成并核实、一部分没有([partialObj] 的字段)。ok 照旧不改(比价没比全时 ok 本来就是 false,这里只补结果语义,
 * 不借机改守卫的失败计数)。
 */
internal fun ToolExecution.markPartial(done: List<String>, missing: List<String>, executed: Boolean = true): ToolExecution =
    if (declared) this else plus(buildJsonObject {
        put(ToolStatus.STATUS, ToolStatusKind.Partial.wire); put(ToolStatus.EXECUTED, executed)
        put("done", JsonArray(done.map(::JsonPrimitive)))
        put("missing", JsonArray(missing.map(::JsonPrimitive)))
    })

/** 没做成;[executed] 为 true 表示动作已经派发出去(或写了一部分)才报的错。counts_as_failure 照旧。 */
internal fun ToolExecution.markFailed(executed: Boolean): ToolExecution =
    if (!okFalse || declared) this else plus(buildJsonObject {
        put(ToolStatus.STATUS, ToolStatusKind.Failed.wire); put(ToolStatus.EXECUTED, executed)
    })

/** 按规则、用户或参数拒绝,没有执行。counts_as_failure 照旧(不借机改守卫的失败计数)。 */
internal fun ToolExecution.markRefused(): ToolExecution =
    if (!okFalse || declared) this else plus(buildJsonObject {
        put(ToolStatus.STATUS, ToolStatusKind.Refused.wire); put(ToolStatus.EXECUTED, false)
    })

/** 失败结果:错误码在 [refusedCodes] 里的记 refused(没执行),其余记 failed([executed])。成功的原样返回。 */
internal fun ToolExecution.markNotOk(refusedCodes: Set<String> = emptySet(), executed: Boolean = false): ToolExecution =
    if (errorCode in refusedCodes) markRefused() else markFailed(executed)

/**
 * 这一次结果不进写操作账本(只写进运行记录的标记,不给模型):续跑时上一次已经做过、只是核对的,
 * 或者只读的系统命令这类说不清改没改东西的。整类工具都不进账的用 [AgentTool.ledgerFree]。
 */
internal fun ToolExecution.unledgered(): ToolExecution = with(record = JsonObject(record + (NO_LEDGER_RECORD to JsonPrimitive(true))))

internal val ToolExecution.isUnledgered: Boolean get() = record[NO_LEDGER_RECORD] == JsonPrimitive(true)

internal const val NO_LEDGER_RECORD = "no_ledger"

/**
 * F3 统一返回约定的「就地标注」(F3E B4):已有的 `ok { … }` / `okObj { … }` 结果里补上 status / executed / evidence / expect,
 * 不改原有字段,和 [verifiedObj] / [dispatchedObj] / [partialObj] 写出来的一样(见 [ToolStatus.declared])。
 * `f3.status_text` 不在 on 档时分发器把 status / evidence / expect 挪进运行记录,模型看到的只多一个 executed。
 *
 * 注意:结果里本来就有别的含义的 `status` 字段的工具(memory_save、skill_save、spawn_agent、业务错误)不能用这些标注,
 * 会盖掉它们给模型看的 status。
 */

/** 效果达成并有动作之后的读回([by] = readback | tool_check | store_id | screen_after)。 */
internal fun JsonObjectBuilder.markVerified(by: String, what: String, expect: JsonObject? = null) {
    put(ToolStatus.STATUS, ToolStatusKind.DoneVerified.wire); put(ToolStatus.EXECUTED, true)
    put(ToolStatus.EVIDENCE, buildJsonObject { put("by", by); put("what", what.take(MARK_WHAT_MAX)) })
    expect?.let { put(ToolStatus.EXPECT, it) }
}

/** 已派发、效果没核实。 */
internal fun JsonObjectBuilder.markDispatched(expect: JsonObject?) {
    put(ToolStatus.STATUS, ToolStatusKind.Dispatched.wire); put(ToolStatus.EXECUTED, true)
    expect?.let { put(ToolStatus.EXPECT, it) }
}

/** 一部分达成并核实,一部分没有;[evidence] 写达成的那部分怎么核实的。 */
internal fun JsonObjectBuilder.markPartial(done: List<String>, missing: List<String>, by: String? = null, what: String? = null, expect: JsonObject? = null) {
    put(ToolStatus.STATUS, ToolStatusKind.Partial.wire); put(ToolStatus.EXECUTED, true)
    put("done", JsonArray(done.map(::JsonPrimitive)))
    put("missing", JsonArray(missing.map(::JsonPrimitive)))
    if (by != null) put(ToolStatus.EVIDENCE, buildJsonObject { put("by", by); put("what", what.orEmpty().take(MARK_WHAT_MAX)) })
    expect?.let { put(ToolStatus.EXPECT, it) }
}

/**
 * 只显示、只读、只记在本次任务里的结果(卡片发出、读到状态):done_verified,但 executed=false——对外没动作,不进写操作账本。
 * [what] 写显示了什么或读到了什么。
 */
internal fun JsonObjectBuilder.markShown(what: String) {
    put(ToolStatus.STATUS, ToolStatusKind.DoneVerified.wire); put(ToolStatus.EXECUTED, false)
    put(ToolStatus.EVIDENCE, buildJsonObject { put("by", "tool_check"); put("what", what.take(MARK_WHAT_MAX)) })
}

/** 按规则、用户或参数拒绝,没执行(配 [notDoneObj] 用,它已带 executed=false、counts_as_failure=false)。 */
internal fun JsonObjectBuilder.markRefused() { put(ToolStatus.STATUS, ToolStatusKind.Refused.wire) }

private const val MARK_WHAT_MAX = 200
