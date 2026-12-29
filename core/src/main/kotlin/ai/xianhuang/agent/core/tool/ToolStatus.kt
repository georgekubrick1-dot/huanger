package ai.xianhuang.agent.core.tool

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * 工具结果的统一结果语义(F3)。
 *
 * - [DoneVerified]:效果达成,而且有动作之后的读回证据;读类工具成功读到东西也是它。
 * - [Dispatched]:已经派发或提交,效果还没核实。工具没声明时默认是它(宁可少报成功)。
 * - [Partial]:一部分达成并核实,一部分没有。
 * - [Failed]:没做成,或做了但报错。
 * - [Refused]:按规则、用户或参数拒绝,没有执行(原来的 notDoneObj)。
 *
 * 旧字段 `ok` 冻结为「没失败」:`ok = status ∈ {done_verified, dispatched, partial}`([notFailed])。
 */
enum class ToolStatusKind(val wire: String) {
    DoneVerified("done_verified"), Dispatched("dispatched"), Partial("partial"), Failed("failed"), Refused("refused");

    companion object {
        private val byWire = entries.associateBy { it.wire }
        fun ofWire(s: String?): ToolStatusKind? = s?.let(byWire::get)
    }
}

/**
 * 一次工具结果的结果语义。下游一律经 [ToolStatus.of] 读,不再直接读 `ok`(B6 迁移)。
 * [inferred] 为 true 表示工具自己没声明,按 [ToolStatus.infer] 推出来的。
 */
data class ToolStatus(
    val kind: ToolStatusKind,
    /** 这次调用有没有真的对外动作(派发、写入)。推导时和旧 ok 一致(失败默认 false),所以按它切屏和按 ok 切屏一样。 */
    val executed: Boolean,
    val countsAsFailure: Boolean,
    val inferred: Boolean,
) {
    /** = done_verified。 */
    val succeeded: Boolean get() = kind == ToolStatusKind.DoneVerified
    /** = failed。 */
    val failedHard: Boolean get() = kind == ToolStatusKind.Failed
    /** = dispatched 或 partial:做了,还没完全核实。 */
    val pending: Boolean get() = kind == ToolStatusKind.Dispatched || kind == ToolStatusKind.Partial
    /** 冻结后的 ok:没失败(done_verified / dispatched / partial)。 */
    val notFailed: Boolean get() = kind != ToolStatusKind.Failed && kind != ToolStatusKind.Refused

    companion object {
        const val STATUS = "status"
        const val EXECUTED = "executed"
        const val EVIDENCE = "evidence"
        const val EXPECT = "expect"
        const val COUNTS_AS_FAILURE = "counts_as_failure"
        /** 运行记录里标「status 是推出来的」。 */
        const val INFERRED = "status_inferred"

        /**
         * 按效果其实写了持久状态、却声明成 Risk.Read 的工具(清点表 F3E-工具清点.tsv 第 6 列为 W):推导时不能按读工具算成 done_verified。
         * B4 给它们加上显式 status 后,这张表只剩兜底作用。
         */
        val WRITES_DESPITE_READ: Set<String> = setOf(
            "memory_save", "memory_forget", "skill_save", "vault_save", "profile_edit", "plan_add", "cycle_care", "order_followup", "biz_batch",
        )

        /**
         * 工具自己声明的 status:值是五个之一,而且同时带了 `executed`(本约定的构造函数都会带)。
         * 这样别的含义的 status 字段(子任务的 phase、业务错误的 UNAVAILABLE、草稿 draft_opened……)不会被当成结果语义。
         */
        fun declared(content: JsonObject): ToolStatusKind? {
            if (content[EXECUTED] !is JsonPrimitive) return null
            return ToolStatusKind.ofWire((content[STATUS] as? JsonPrimitive)?.takeIf { it.isString }?.content)
        }

        /**
         * 推导顺序(施工图 2.2):ok:false 且 executed:false → refused;ok:false → failed;
         * verified:true、verification=match、check=verified → done_verified;读工具([readTool])→ done_verified;其余 → dispatched。
         * 没有 ok 字段(不是工具结果的旧记录)按没失败算。
         */
        fun infer(content: JsonObject, readTool: Boolean = false): ToolStatusKind {
            val ok = bool(content["ok"])
            if (ok == false) return if (bool(content[EXECUTED]) == false) ToolStatusKind.Refused else ToolStatusKind.Failed
            if (bool(content["verified"]) == true || str(content["verification"]) == "match" || str(content["check"]) == "verified")
                return ToolStatusKind.DoneVerified
            if (readTool) return ToolStatusKind.DoneVerified
            return ToolStatusKind.Dispatched
        }

        /** 工具结果的结果语义:声明了用声明的,否则推导。[readTool] 见 [readTool]。 */
        fun of(content: JsonObject, readTool: Boolean = false): ToolStatus {
            val declared = declared(content)
            val kind = declared ?: infer(content, readTool)
            val executed = bool(content[EXECUTED]) ?: (kind != ToolStatusKind.Failed && kind != ToolStatusKind.Refused)
            val counts = bool(content[COUNTS_AS_FAILURE]) ?: (kind == ToolStatusKind.Failed)
            return ToolStatus(kind, executed, counts, inferred = declared == null)
        }

        /** 推导时算不算读工具:声明 Risk.Read、不是页面脚本、也不在 [WRITES_DESPITE_READ] 里。 */
        internal fun readTool(tool: AgentTool?): Boolean =
            tool != null && tool.risk == Risk.Read && !tool.composite && tool.name !in WRITES_DESPITE_READ

        private fun bool(e: Any?): Boolean? = (e as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
        private fun str(e: Any?): String? = (e as? JsonPrimitive)?.contentOrNull
    }
}
