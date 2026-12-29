package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.tool.ToolIndex

/**
 * 多应用并行(phone_parallel_compare / phone_parallel_run)的子任务各记一条路书(0.7.2.2)。
 *
 * 每个子任务有自己的一份运行记录(事件和单屏任务同一种,开头、结局、动作目标、回执、确认、付款拦截都在里面),
 * 按子任务自己的那句目标([Child.goal],父任务交给这块屏的那句)和这份记录走 [RouteRecorder.record]:
 * 付款页、付款验证被拦、点了「确认支付」、防截屏、密码框、要用户出手的,和单屏任务一样整条不记。
 * 只有这块屏办成了的([Child.completed]:比价读到了价、同时办正常做完)才记;没比完、出错、被打断的不记。
 * 父任务与子任务互相记着对方的运行号([PARENT_EVENT]、[CHILD_EVENT]),排查和分享时据此追溯。
 */
object ChildRoutes {
    /** 父任务记录里每个子任务一条:`run=<子任务运行号> pkg=<包名> status=<completed|not_done|…>`。 */
    const val CHILD_EVENT = "parallel_child"
    /** 子任务记录里一条:`run=<父任务运行号> pkg=<包名>`。 */
    const val PARENT_EVENT = "parent_run"

    /** 一个并行子任务:自己的运行号、负责的 App、交给它的那句目标、这块屏有没有办成。 */
    data class Child(val runId: String, val packageName: String, val goal: String, val completed: Boolean)

    fun childDetail(child: Child, status: String): String = "run=${child.runId} pkg=${child.packageName} status=$status"
    fun parentDetail(parentRunId: String, packageName: String): String = "run=$parentRunId pkg=$packageName"

    /** 这个子任务记成的路线;没办成、记不下(付款、敏感页、要用户出手、步数为零)为 null。路线只含这块屏的 App。 */
    fun record(child: Child, events: List<RunEvent>, nowMs: Long, tools: ToolIndex, appVersion: (String) -> String? = { null },
               why: ((String) -> Unit)? = null): Route? {
        if (!child.completed) return null.also { why?.invoke("not_done") }
        if (events.isEmpty()) return null.also { why?.invoke("no_record") }
        // 子任务的目标是父任务模型写给这块屏的说明,搜索词常写好几遍:同一个词每处都记成同一个槽(见 RouteRecorder.record repeatedSlots)
        val route = RouteRecorder.record(child.goal, events, nowMs, tools, allowAsk = false, appVersion = appVersion, repeatedSlots = true, why = why) ?: return null
        // 子任务的屏只许开它负责的 App:别的包混进来说明记录串了,不记
        return route.takeIf { r -> r.packages.all { it == child.packageName } } ?: null.also { why?.invoke("foreign_package") }
    }

    /**
     * 父任务自己那一轮要分享的路线里,去掉已由子任务各自记下的 App 那几条(并进父任务记录的同一段动作,不重复分享)。
     * 跨好几个 App 的场景路书([Route.packages] 两个以上)也去掉:子任务已各自成书。
     */
    fun <T> withoutChildApps(parent: List<Pair<Route, T>>, childRoutes: List<Route>): List<Pair<Route, T>> {
        if (childRoutes.isEmpty()) return parent
        val covered = childRoutes.flatMap { it.packages }.toSet()
        return parent.filter { (r, _) -> r.packages.size < 2 && r.packages.none { it in covered } }
    }
}
