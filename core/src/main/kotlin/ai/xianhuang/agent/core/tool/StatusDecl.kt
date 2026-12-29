package ai.xianhuang.agent.core.tool

import ai.xianhuang.agent.core.agent.EffectKind
import ai.xianhuang.agent.core.risk.IrrevAction
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 工具结果里「这次不进写操作账本」的标记(F3/E B3):导航、切标签、留页、沙箱里的命令和写文件这类不是用户可见的写操作,
 * 或已由工具自己按不可逆判定记过账的调用。分发器据此跳过 noteEffect,并像 status 一样不给模型看(只进运行记录)。
 */
internal const val NO_LEDGER = "no_ledger"

/**
 * 给已经拼好的结果补上统一返回约定的字段(施工图 2.1):网页、沙箱工具的结果多由端口拼好,在外面补。
 * [ledger] 为 false 时加 [NO_LEDGER]。结果里已有的同名字段被覆盖。
 */
internal fun ToolExecution.declare(
    kind: ToolStatusKind, executed: Boolean = true, by: String? = null, what: String? = null,
    expect: JsonObject? = null, ledger: Boolean = true,
): ToolExecution = with(content = JsonObject(content + buildJsonObject {
    put(ToolStatus.STATUS, kind.wire); put(ToolStatus.EXECUTED, executed)
    if (by != null) put(ToolStatus.EVIDENCE, buildJsonObject { put("by", by); put("what", what.orEmpty().take(EVIDENCE_WHAT_LIMIT)) })
    expect?.let { put(ToolStatus.EXPECT, it) }
    if (!ledger) put(NO_LEDGER, true)
}))

/** 自核通过(效果有读回或工具自查的证据)。 */
internal fun ToolExecution.verified(by: String, what: String, expect: JsonObject? = null, ledger: Boolean = true) =
    declare(ToolStatusKind.DoneVerified, by = by, what = what, expect = expect, ledger = ledger)

/** 已派发、效果没核实。 */
internal fun ToolExecution.dispatched(expect: JsonObject? = null, ledger: Boolean = true) =
    declare(ToolStatusKind.Dispatched, expect = expect, ledger = ledger)

/**
 * 没做成的结果补上显式 status:已带 executed:false 且 counts_as_failure:false 的(安全闸门、新消息打断这类)为 refused,
 * 其余为 failed;executed 已写了的照旧,没写的取 [executed]。成功的、已显式声明过的原样返回。
 */
internal fun ToolExecution.failureDeclared(executed: Boolean = false, refusedCodes: Set<String> = emptySet()): ToolExecution {
    val c = content
    if (c["ok"] != JsonPrimitive(false) || ToolStatus.declared(c) != null) return this
    val error = (c["error"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    // 工具按参数、规则在派发前就拒了的错误码([refusedCodes]):refused、没执行;counts_as_failure 不改(守卫照旧)
    if (error != null && error in refusedCodes) return with(content = JsonObject(c + buildJsonObject {
        put(ToolStatus.STATUS, ToolStatusKind.Refused.wire); put(ToolStatus.EXECUTED, false)
    }))
    val ran = (c[ToolStatus.EXECUTED] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
    val counts = (c[ToolStatus.COUNTS_AS_FAILURE] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
    val kind = if (ran == false && counts == false) ToolStatusKind.Refused else ToolStatusKind.Failed
    return with(content = JsonObject(c + buildJsonObject { put(ToolStatus.STATUS, kind.wire); put(ToolStatus.EXECUTED, ran ?: executed) }))
}

/** 成功时交给 [onOk] 声明,没做成时按 [failureDeclared]。 */
internal inline fun ToolExecution.declaredBy(refusedCodes: Set<String> = emptySet(), onOk: (ToolExecution) -> ToolExecution): ToolExecution =
    if (content["ok"] == JsonPrimitive(true)) onOk(this) else failureDeclared(refusedCodes = refusedCodes)

/** 不可逆判定的动作类型 → 账本里的类型。 */
internal fun IrrevAction.effectKind(): EffectKind = when (this) {
    IrrevAction.send -> EffectKind.Send
    IrrevAction.pay -> EffectKind.Pay
    IrrevAction.delete -> EffectKind.Delete
    IrrevAction.order -> EffectKind.Order
    IrrevAction.submit -> EffectKind.Submit
    IrrevAction.other -> EffectKind.Other
}

private const val EVIDENCE_WHAT_LIMIT = 200

/**
 * 一次已经过分发器的调用的结果语义:影子档时工具显式写的 status 被挪进运行记录(`f3`),先认那里的;
 * 都没有时按 [ToolStatus.of] 推。组合工具(页面脚本)按子步汇总时用。
 */
internal fun ToolExecution.statusKind(readTool: Boolean = false): ToolStatusKind =
    ((record[STATUS_RECORD] as? JsonObject)?.get(ToolStatus.STATUS) as? JsonPrimitive)?.content?.let(ToolStatusKind::ofWire)
        ?: ToolStatus.of(content, readTool).kind
