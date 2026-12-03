package ai.xianhuang.agent.routebook

import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.replay.Route
import ai.xianhuang.agent.core.replay.RouteRecorder
import ai.xianhuang.agent.core.routebook.RecordedRoute
import ai.xianhuang.agent.core.routebook.RouteSharer
import ai.xianhuang.agent.core.tool.ToolIndex
import java.util.concurrent.ConcurrentHashMap

/**
 * 「我的路书」列表加载时的预判:这一轮点开后做不做得成草稿。只用本机的东西(运行记录、本机路线、录制的草稿),
 * 不调模型、不联网;起任务名、判达成要模型,还是点开时才做。做不成的不列进「待分享」(见 [checker]、[PendingShares.from])。
 *
 * 结束时没记下路线的轮([PendingShare.routeId] 为 null)要从运行记录现记一次路线(同 RoutebookUi.draft 里的
 * [RouteRecorder.record] allowAsk=true):运行记录读出来就不再变,结果按运行编号缓存([cache]),列表再加载不重算。
 * 记下了路线的轮按路线编号查本机路线库(路线会被替换、清掉,不缓存)。都在调用方的 IO 线程上做。
 */
class PendingCheck(
    /** 运行记录;读不到(已清理)为空。 */
    private val events: (runId: String) -> List<RunEvent>,
    /** 分享底稿(FileRouteStore)此刻的全部路线(每次加载列表读一次)。 */
    private val routes: () -> List<Route>,
    /** 录制的路书:草稿还在内存里。 */
    private val recordedDraft: (routeId: String) -> Boolean,
    private val tools: () -> ToolIndex,
) {
    enum class Verdict { Ok, Missing, TooShort, Unrecordable, Rejected }

    private val cache = ConcurrentHashMap<String, Verdict>()
    private val sharer = RouteSharer(null)

    /** 一次列表加载用的预判:本机路线库只在用到时读一次。只问能不能分享。 */
    fun checker(): (PendingShare) -> Boolean {
        val local by lazy { runCatching { routes() }.getOrDefault(emptyList()).associateBy { it.id } }
        return { p -> runCatching { verdict(p) { id -> local[id] } == Verdict.Ok }.getOrDefault(false) }
    }

    fun verdict(p: PendingShare, route: (routeId: String) -> Route?): Verdict {
        val id = p.routeId
        if (id != null) {
            if (RecordedRoute.isRecorded(id)) return if (recordedDraft(id)) Verdict.Ok else Verdict.Missing
            // 底稿已被删掉(路线库只留最近几十条):和点开时 RoutebookUi.draft 一样从运行记录现记
            val r = route(id) ?: return cache.getOrPut(p.runId + "\u0000" + p.goal) { late(p) }
            return offline(p, r)
        }
        // 同一轮的原话(并上的回答)不会变,运行记录也不会变:按运行编号和原话缓存
        return cache.getOrPut(p.runId + "\u0000" + p.goal) { late(p) }
    }

    private fun late(p: PendingShare): Verdict {
        val ev = events(p.runId)
        if (ev.isEmpty()) return Verdict.Missing
        val r = RouteRecorder.record(p.goal, ev, 0, tools(), allowAsk = true) ?: return Verdict.Unrecordable
        if (!RouteShareOffer.eligible(r)) return Verdict.TooShort
        return offline(p, r)
    }

    private fun offline(p: PendingShare, r: Route): Verdict {
        return if (sharer.offlineBlock(r, p.goal) == null) Verdict.Ok else Verdict.Rejected
    }
}
