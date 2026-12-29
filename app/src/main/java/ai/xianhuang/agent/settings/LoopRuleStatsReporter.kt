package ai.xianhuang.agent.settings

import ai.xianhuang.agent.account.HuangerError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * 任务结束时把这次任务的主循环规则级统计报给后端(`POST /loop-rules/stats`,0.7.2.12)。
 * 只有规则键名和次数、写操作核实计数、放弃后重发次数和任务结局([ai.xianhuang.agent.core.rules.LoopRuleStats]);没有原话、屏幕文字。
 *
 * - [enabled] 为 false(服务端没下发 `loopRules.report = true`,默认就是这样)时什么都不做,一个请求都不发。
 * - 没有可报的不发;失败静默、不重试、不落盘。
 * - 后端没有这个接口(404)、不认字段(400)或回 `recorded:false` 后本进程不再报,直到 [resume](下次收到开关)。
 *
 * 使用统计(`POST /loop-rules/usage`,[ai.xianhuang.agent.core.rules.UsageStats])用的是另一个实例:停报状态各管各的,
 * 一边被后端拒了不影响另一边。决策模型遥测(`POST /decision/usage`,0.7.3.6 TM-3)也是一个实例。
 */
class LoopRuleStatsReporter(
    private val scope: CoroutineScope,
    private val enabled: () -> Boolean,
    /** 取这次任务的请求体(读运行事件,在后台线程调);没有可报的返回 null。 */
    private val collect: suspend (runId: String) -> JsonObject?,
    /** 发请求;没登录返回 null(不发)。 */
    private val post: suspend (JsonObject) -> JsonObject?,
    /**
     * 任务结束时另外要通知的(不论这一份开没开、停没停报):决策模型遥测([ai.xianhuang.agent.core.decision.DecisionStats])
     * 经使用统计这一份的任务结束挂上去,不另改 TaskService。
     */
    private val alsoOnTaskEnd: (runId: String) -> Unit = {},
) {
    @Volatile private var paused = false

    fun resume() { paused = false }

    fun taskEnded(runId: String): Boolean {
        runCatching { alsoOnTaskEnd(runId) }
        if (paused || !runCatching(enabled).getOrDefault(false)) return false
        scope.launch { runCatching { send(runId) }.onFailure { if (it is CancellationException) throw it } }
        return true
    }

    internal suspend fun send(runId: String): Boolean {
        val body = collect(runId) ?: return false
        if (paused || !enabled()) return false
        try {
            val r = post(body) ?: return false
            if ((r["recorded"] as? JsonPrimitive)?.booleanOrNull == false) paused = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: HuangerError) {
            if (e.status == 404 || e.status == 400) paused = true
        } catch (_: Exception) {
            // 统计而已:网络错误、限流静默丢弃
        }
        return true
    }
}
