package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.access.AppAccessPolicy
import ai.xianhuang.agent.core.access.AppAccessState

/**
 * 预览画面(任务小窗、胶囊小画面、「后台屏」)上此刻是不是用户禁用的 App:是就不送真画面,小窗改成一块占位,
 * 写「这是你禁用的「X」」。只管预览:截屏照常、不加 FLAG_SECURE;晃儿不读、不点被禁用 App 仍由 [ai.xianhuang.agent.core.uistate.AppAccessScreenPort] 管。
 *
 * 窗口归属用和应用访问同一个只读探针 [packages](只读根节点包名,不读内容);给了 [windowToken] 时,
 * 窗口没变、名单没变且不超过 [TTL_MS] 就沿用上一次的结果,预览不必每一帧都问窗口。
 * 名单为空、应用访问不可用(那时工具全停,预览照旧)或认不出归属时不下「被禁用」的结论。
 */
class BlockedPreview(
    private val policy: AppAccessPolicy,
    private val packages: suspend () -> List<String?>,
    private val windowToken: (() -> Long)? = null,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private class Seen(val token: Long, val revision: Long, val at: Long, val blocked: String?)

    @Volatile private var seen: Seen? = null

    /** 预览上此刻看得见的被禁用 App 的包名;没有为 null。 */
    suspend fun blockedPackage(): String? {
        val state = policy.current()
        if (!state.available || state.blocked.isEmpty()) { seen = null; return null }
        val token = windowToken?.invoke()
        seen?.let { s -> if (token != null && s.token == token && s.revision == state.revision && clock() - s.at <= TTL_MS) return s.blocked }
        val found = blockedIn(state, runCatching { packages() }.getOrDefault(emptyList()))
        seen = token?.let { Seen(it, state.revision, clock(), found) }
        return found
    }

    /**
     * 占位放回真画面的那一下:从「是禁用的 App」变成「不是」时为 true,这时要按最后一帧马上重出一张预览。
     * 静止的页面不会再来新帧,只把占位前的旧帧放回去不够(那张可能早被换掉、或停在占位前的样子);
     * 0.6.14 RC0 荣耀 X60 GT:重新允许京东后小窗一直空白,副屏上其实有画面。
     */
    class Release {
        private var blocked = false
        fun next(blockedPackage: String?): Boolean {
            val released = blocked && blockedPackage == null
            blocked = blockedPackage != null
            return released
        }
    }

    companion object {
        /** 窗口没变时结果最多沿用多久;兜住窗口事件来晚的那一小段。 */
        const val TTL_MS = 1_000L

        /** [packages] 里第一个被禁用的包名;认不出归属(null)的不算。 */
        fun blockedIn(state: AppAccessState, packages: List<String?>): String? =
            if (!state.available) null else packages.firstOrNull { !it.isNullOrBlank() && it in state.blocked }
    }
}
