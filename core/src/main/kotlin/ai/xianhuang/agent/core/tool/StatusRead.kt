package ai.xianhuang.agent.core.tool

import ai.xianhuang.agent.core.agent.EffectSwitches
import ai.xianhuang.agent.core.rules.Rules
import ai.xianhuang.agent.core.rules.Tier
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * 下游读工具结果的统一入口(F3/E B6)。下游不再直接读 `ok`。
 *
 * 档位跟 `f3.status_text`:
 * - on:按统一返回约定([ToolStatus])读——只有 failed 才算出错,派发了就算 executed,done_verified 才算办成;
 * - shadow / off:和迁移前逐字节一样(旧 ok 读法),影子档不改变行为。
 *
 * 运行记录里(评测、判分、回看、遥测)读 [recorded]:shadow 档 status 在 `f3` 段,on 档在顶层;都没有的旧记录按旧 ok 推导。
 */
object StatusRead {
    /** 测试注入;为 null 时读规则档位。 */
    @Volatile internal var tierOverride: Tier? = null

    fun on(): Boolean = (tierOverride ?: Rules.tier(EffectSwitches.STATUS_TEXT)) == Tier.On

    // ---- 旧读法(只在这里和 ToolStatus 里出现) ----
    /** 旧写法 `content["ok"] == true`(没有 ok 字段算 false)。 */
    fun okTrue(c: JsonObject?): Boolean = c?.get(OK) == JsonPrimitive(true)
    /** 旧写法 `ok == false`(没有 ok 字段算 false)。 */
    fun okFalse(c: JsonObject?): Boolean = (c?.get(OK) as? JsonPrimitive)?.booleanOrNull == false
    /** 旧的三态 ok(守卫用)。 */
    fun okFlag(c: JsonObject): Boolean? = (c[OK] as? JsonPrimitive)?.booleanOrNull

    /**
     * 守卫的三态 ok(连续失败计数):on 档 failed / refused 为 false(refused 自带 counts_as_failure:false 豁免),
     * 其余(done_verified / dispatched / partial)为 true——派发了没核实不算失败;shadow / off 照旧读 ok。
     */
    fun guardOk(c: JsonObject): Boolean? = if (on()) ToolStatus.of(c).notFailed else okFlag(c)

    // ---- 迁移后的读法 ----
    /** 给模型的结果算不算出错(isError 标、失败计数):on 只有 failed;否则旧 `ok == false`。 */
    fun isError(c: JsonObject): Boolean = if (on()) ToolStatus.of(c).failedHard else okFalse(c)

    /** 同上,但旧读法是 `ok != true`(没有 ok 也算出错)的那几处。 */
    fun isErrorStrict(c: JsonObject): Boolean = if (on()) ToolStatus.of(c).failedHard else !okTrue(c)

    /** 这次调用有没有真的对外动作(切屏、附屏、学路线、回放判一步):on 按 executed 且没失败;否则旧 `ok == true`。 */
    fun executed(c: JsonObject, readTool: Boolean = false): Boolean =
        if (on()) ToolStatus.of(c, readTool).let { it.executed && it.notFailed } else okTrue(c)

    /** 办成并核实(事实先搜、卡片选中、记忆保存事件这类「拿到了结果」):on 为 done_verified;否则旧 `ok == true`。 */
    fun succeeded(c: JsonObject, readTool: Boolean = false): Boolean =
        if (on()) ToolStatus.of(c, readTool).succeeded else okTrue(c)

    /** 有进展(收集进度、卡住建议):on 为 done_verified 或 partial;否则旧 `ok == true`。 */
    fun progressed(c: JsonObject, readTool: Boolean = true): Boolean =
        if (on()) ToolStatus.of(c, readTool).let { it.succeeded || it.kind == ToolStatusKind.Partial } else okTrue(c)

    /** 没失败(冻结后的 ok):on 按 status;否则旧 `ok != false`(没有 ok 算没失败)。 */
    fun notFailed(c: JsonObject): Boolean = if (on()) ToolStatus.of(c).notFailed else !okFalse(c)

    /** 批里、汇总里「这一步没成」:on 为 failed 或 refused(没执行);否则旧 `ok != true`。 */
    fun stopped(c: JsonObject): Boolean = if (on()) !ToolStatus.of(c).notFailed else !okTrue(c)

    /**
     * 运行记录里一次工具结果的结果语义:顶层声明了 status 的用它,shadow 档挪进 `f3` 段的用那一段,都没有为 null(旧记录)。
     */
    fun recorded(r: JsonObject): ToolStatus? {
        ToolStatus.declared(r)?.let { return ToolStatus.of(r) }
        val f3 = r[STATUS_RECORD] as? JsonObject ?: return null
        val kind = ToolStatusKind.ofWire((f3[ToolStatus.STATUS] as? JsonPrimitive)?.content) ?: return null
        val executed = (r[ToolStatus.EXECUTED] as? JsonPrimitive)?.booleanOrNull ?: (kind != ToolStatusKind.Failed && kind != ToolStatusKind.Refused)
        val inferred = (f3[ToolStatus.INFERRED] as? JsonPrimitive)?.booleanOrNull == true
        return ToolStatus(kind, executed, kind == ToolStatusKind.Failed, inferred)
    }

    /** 运行记录里的「成了」:有 status 的按没失败,旧记录按旧 `ok == true`(旧记录兼容,RecordedEvidence)。 */
    fun recordedOk(r: JsonObject): Boolean = recorded(r)?.notFailed ?: okTrue(r)

    /** 运行记录里的「出错」:有 status 的只认 failed,旧记录按旧 `ok == false`。 */
    fun recordedFailed(r: JsonObject): Boolean = recorded(r)?.failedHard ?: okFalse(r)

    /** 运行记录里的「没失败」:有 status 的按 status,旧记录按旧 `ok != false`。 */
    fun recordedNotFailed(r: JsonObject): Boolean = recorded(r)?.notFailed ?: !okFalse(r)

    /** 截断结果时必须原样保留的结果语义字段(ResultCap)。 */
    val KEEP_ON_CUT: List<String> = listOf(OK, ToolStatus.STATUS, ToolStatus.EXECUTED, ToolStatus.EVIDENCE)

    private const val OK = "ok"
}
