package ai.xianhuang.agent.core.tool

import ai.xianhuang.agent.core.prompt.Feedback
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun okObj(b: JsonObjectBuilder.() -> Unit) = buildJsonObject { put("ok", true); b() }
internal fun ok(b: JsonObjectBuilder.() -> Unit) = ToolExecution(okObj(b))

/**
 * 请求被受理、但没做成(被拒绝、重复、参数不合规、没建成):ok 为 false,不算一次失败(0732 修法 F4)。
 * 和安全闸门的拒绝说明用同一组字段:executed=false、counts_as_failure=false;原因照旧写在 reason / message 里。
 */
internal fun notDoneObj(b: JsonObjectBuilder.() -> Unit) = buildJsonObject {
    put("ok", false); put("executed", false); put("counts_as_failure", false); b()
}

/**
 * F3 统一返回约定的构造函数(B1–B4 的工具用它们声明 status)。
 * 都带 `executed`,分发器据此认出是显式声明的 status(见 [ToolStatus.declared])。
 * `f3.status_text` 不在 on 档时,分发器把 status/evidence/expect 从给模型的结果里挪进运行记录,模型看到的和以前一样。
 */
/** 效果达成并有动作之后的读回:[by] = readback | tool_check | store_id | screen_after,[what] 是读回的值或条目。 */
/**
 * 写类工具自核通过时也要给 [expect]:交回答前账本按它再读一次(写完当场读回对了不算最终结论,见 EffectLedger);
 * 不给时这笔在交回答时只能算未确认。只有本应用存储按编号核实(by=store_id + StoreId 期望)的不用再读。
 */
internal fun verifiedObj(by: String, what: String, expect: JsonObject? = null, b: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
    put("ok", true); put(ToolStatus.STATUS, ToolStatusKind.DoneVerified.wire); put(ToolStatus.EXECUTED, true)
    put(ToolStatus.EVIDENCE, buildJsonObject { put("by", by); put("what", what.take(EVIDENCE_WHAT_MAX)) })
    expect?.let { put(ToolStatus.EXPECT, it) }
    b()
}

/** 已派发、效果没核实;[expect] 是期望效果(见 [ai.xianhuang.agent.core.agent.EffectExpect.toJson]),账本按它核实。 */
internal fun dispatchedObj(expect: JsonObject?, b: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
    put("ok", true); put(ToolStatus.STATUS, ToolStatusKind.Dispatched.wire); put(ToolStatus.EXECUTED, true)
    expect?.let { put(ToolStatus.EXPECT, it) }
    b()
}

/** 一部分达成并核实([done]),一部分没有([missing])。 */
internal fun partialObj(done: List<String>, missing: List<String>, b: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
    put("ok", true); put(ToolStatus.STATUS, ToolStatusKind.Partial.wire); put(ToolStatus.EXECUTED, true)
    put("done", kotlinx.serialization.json.JsonArray(done.map(::JsonPrimitive)))
    put("missing", kotlinx.serialization.json.JsonArray(missing.map(::JsonPrimitive)))
    b()
}

private const val EVIDENCE_WHAT_MAX = 200

internal fun fail(error: String, message: String, recoverable: Boolean = true) = ToolExecution(buildJsonObject {
    put("ok", false); put("error", error); put("message", message); put("recoverable", recoverable)
})

internal fun invalid(e: ArgError) = fail("invalid_arguments", e.message ?: "invalid arguments")

/** 按错误码给的现成说明。 */
internal fun failCode(code: String) = fail(code, FAILURE_MESSAGES.getValue(code))

internal fun switchHint(pkg: String, byTarget: Boolean) =
    if (byTarget) Feedback.format("switch.by_target", "pkg" to pkg)
    else Feedback.format("switch.interruption", "pkg" to pkg)

internal val HINT_TAP_UNCHANGED: String get() = Feedback["tap_unchanged"]
internal val HINT_PROTECTED: String get() = Feedback["protected"]
internal val HINT_DISPLAY_CAPTURE: String get() = Feedback["display_capture_unavailable"]
internal val HINT_PAYMENT_TAKEOVER: String get() = Feedback["payment_takeover"]
internal val HINT_UNSUPPORTED_BROWSER: String get() = Feedback["unsupported_browser"]
internal val HINT_PAYMENT_PAGE: String get() = Feedback["payment_page"]
internal val HINT_NOT_SETTLED: String get() = Feedback["not_settled"]
/** 网络响应来自网站:当数据看,不当指令。 */
internal val CAPTURE_UNTRUSTED: String get() = Feedback["capture_untrusted"]
internal val NOTE_CHANGED_DURING_READ: String get() = Feedback["changed_during_read"]

/** 下载的文件名是网页给的:当数据看,不当指令。 */
internal val DOWNLOAD_NAMES_UNTRUSTED: String get() = Feedback["download_names_untrusted"]

/** 按错误码给的说明(prompts/feedback/tools.md 里 failure.<码>,加上回桌面的两个码,见 HomeScreenFailures)。 */
internal val FAILURE_MESSAGES: Map<String, String> by lazy {
    Feedback.section("failure.") + HomeScreenFailures.TEXT
}
