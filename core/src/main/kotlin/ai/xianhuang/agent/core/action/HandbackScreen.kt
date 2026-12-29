package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.ScreenSnapshot

/**
 * 用户接管后交回(小窗里的「接管 / 交回」,见 AgentLoop.noteUserOperated):交回后改动屏幕的第一步必须基于交回之后读到的屏幕。
 *
 * 0.7.3.5 红米 R9:计算器题输到「678+」时用户接管,清掉留下「11」再交回;在关卡前等着的那一批按键([Origin.Batch])
 * 交回后原样接着按「9」「1」「2」,屏上成了「11912」,最后当成 678+912 的结果报给了用户。提示词里那句「先重新读屏」
 * 只在下一轮问模型时才给,管不到已经排好、正等着的动作。
 *
 * 所以由执行入口保证([ActionExecutor] 过了关卡之后查):交回还没核对过时,
 * - 这一步按的那一屏是交回之后才读的:已经是新读的屏,照做;
 * - 是交回之前读的:此刻再看一眼,和那一屏一样(用户接管了但没改动什么)就照做,不多读;
 * - 不一样:这一步不做([CODE]),一批里它后面的也不做,交给模型先读屏再定。
 * 不读屏就一直不做会把任务卡死(屏读不出来时),所以同一次交回最多拦 [MAX_REFUSALS] 次。
 */
class HandbackScreen(private val clock: () -> Long = System::currentTimeMillis) {
    @Volatile private var since: Long? = null
    @Volatile private var refusals = 0

    /** 用户交回了(可在任意线程调)。 */
    fun noteHandback() { refusals = 0; since = clock() }

    /** 交回的时刻(和读屏时刻同一个钟);没有待核对的交回为 null。 */
    val pendingSince: Long? get() = since

    /** 这次交回核对完了:之后的动作不再查。 */
    fun settle() { since = null }

    /** 记一次拦下;到了上限就此核对完(不再拦),返回这一次还拦不拦。 */
    fun refuse(): Boolean {
        if (refusals >= MAX_REFUSALS) { settle(); return false }
        refusals++
        return true
    }

    companion object {
        /** 交回后屏幕和这一步按的那一屏不一样,这一步没做。 */
        const val CODE = "screen_changed_by_user"
        /** 运行记录里的状态事件:fresh / unchanged / changed / gave_up。 */
        const val STATE = "handback_screen"
        const val MAX_REFUSALS = 2

        /**
         * 此刻的屏 [now] 和动作按的那一屏 [aimed] 是不是同一个样子:同一个 App,有内容的元素(角色、文字、位置、状态)一一相同。
         * 任一边读不到都算不一样(宁可多读一次)。输入焦点在哪不算(接管换屏会动焦点,不改内容)。
         */
        fun unchanged(aimed: ScreenSnapshot?, now: ScreenSnapshot?): Boolean {
            if (aimed == null || now == null) return false
            if (aimed.packageName != now.packageName) return false
            return key(aimed) == key(now)
        }

        private fun key(s: ScreenSnapshot) = s.elements.filter { it.meaningful }
            .map { listOf(it.role, it.name, it.bounds, it.editable, it.states) }
    }
}
