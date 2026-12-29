package ai.xianhuang.agent.settings

import ai.xianhuang.agent.account.HuangerError
import ai.xianhuang.agent.core.cap.phone.pagerule.RuleHit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * 任务结束时把这次任务的规则命中报给后端(`POST /page-rules/hits`,0.7.2.2;服务端按天聚合,用来看哪条规则、哪条流在哪个品牌和版本上不行)。
 * 只有包名、该 App 版本号、手机品牌、规则或流的编号、原因码和次数([RuleHit]);没有屏幕文字、输入、任务原话、路线编号。
 *
 * - [enabled] 为 false(服务端没下发 `report.hits = true`,默认就是这样)时什么都不做:不读运行事件,也不发请求。
 * - 没有命中不发;失败静默、不重试、不落盘。
 * - 后端没有这个接口(404)或回 `recorded:false`(运营开关关了、超了每日上限)后本进程不再报,直到 [resume](下次收到开关)。
 */
class RuleHitReporter(
    private val scope: CoroutineScope,
    private val enabled: () -> Boolean,
    private val brand: () -> String,
    /** 取这次任务的条目(读运行事件,在后台线程调)。 */
    private val collect: suspend (runId: String, cancelled: Boolean) -> List<RuleHit>,
    /** 发请求;没登录返回 null(不发)。 */
    private val post: suspend (JsonObject) -> JsonObject?,
) {
    @Volatile private var paused = false

    /** 收到新的服务端开关:之前因为 404 / recorded:false 停下的可以再试。 */
    fun resume() { paused = false }

    /** 任务结束时调;返回有没有去取数据(开关关着、已停报时为 false,此时一个请求都不会发)。 */
    fun taskEnded(runId: String, cancelled: Boolean): Boolean {
        if (paused || !runCatching(enabled).getOrDefault(false)) return false
        scope.launch { runCatching { send(runId, cancelled) }.onFailure { if (it is CancellationException) throw it } }
        return true
    }

    internal suspend fun send(runId: String, cancelled: Boolean): Boolean {
        val items = collect(runId, cancelled)
        if (items.isEmpty() || paused || !enabled()) return false
        try {
            val r = post(RuleHit.body(brand(), items)) ?: return false
            if ((r["recorded"] as? JsonPrimitive)?.booleanOrNull == false) paused = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: HuangerError) {
            if (e.status == 404) paused = true
        } catch (_: Exception) {
            // 统计而已:网络错误、限流静默丢弃
        }
        return true
    }
}
