package ai.xianhuang.agent.task

import kotlinx.coroutines.delay

/**
 * 编辑桌面的任务(phone_home_screen 接管了主屏)结束、交还主屏之前:把它自己打开后留在最前面的 App 页面退掉,回到桌面。
 *
 * 为什么:这类任务从桌面出发,中途进过的页面(应用信息页、设置里的搜索页)不是用户要的结果,留在最前面下一个任务会撞上——
 * 13r 上卸载被拒后留下带「卸载」按钮的应用信息页,后面两个任务一点「设置」就回到它。
 * 用返回键一层层退(不是只按 HOME):HOME 只是把它压到后面,那个 App 下次打开还停在这一页。
 *
 * 不退的情形:最前面本来就是桌面或闲晃自己;模型按用户的话把这个 App 标了留着(phone_app_after_task keep,
 * 「帮我打开换壁纸的地方,先别换」);用户自己点了停止(停下之后不再替他动手)。全局「前台模式」的任务不走这里(那是用户要看着 App 办事)。
 * 纯判断 + 一个有上限的循环,读前台包、按键都由调用方给。
 */
internal object MainScreenHandBack {
    /** 最多按这么多次返回;还没到桌面就按一次 HOME 收尾。 */
    const val MAX_BACKS = 6
    const val SETTLE_MS = 500L

    /**
     * 哪些包算桌面。按 HOME 能解析到的不止桌面:系统设置也登记了一个 HOME 页面(开机时的 FallbackHome),
     * 照单全收的话停在设置的应用信息页会被当成「已经在桌面」(vivo 实测)。所以取用户当前默认的那一个([default]);
     * 没有默认的(解析到系统的选择框 `android`)才用全部([all]),并去掉系统设置。
     */
    fun launchers(default: String?, all: List<String>): Set<String> =
        if (default != null && default != "android" && default !in NOT_LAUNCHERS) setOf(default) else all.toSet() - NOT_LAUNCHERS

    private val NOT_LAUNCHERS = setOf("com.android.settings")

    fun needed(top: String?, launchers: Set<String>, own: String, keep: Set<String>, userStopped: Boolean): Boolean =
        !userStopped && top != null && top != own && top !in launchers && top !in keep

    enum class Outcome { NotNeeded, BackedOut, WentHome, Gave }

    /**
     * [top] 读主屏最前面的包(读不到为 null);[back] / [home] 各按一次键,返回有没有发出去。
     * 中途最前面变成闲晃自己、或标了留着的 App、或读不到了,就停手。
     */
    suspend fun run(
        top: suspend () -> String?, back: suspend () -> Boolean, home: suspend () -> Boolean,
        launchers: Set<String>, own: String, keep: Set<String>, userStopped: Boolean,
        maxBacks: Int = MAX_BACKS, settleMs: Long = SETTLE_MS,
    ): Outcome {
        if (!needed(top(), launchers, own, keep, userStopped)) return Outcome.NotNeeded
        repeat(maxBacks) {
            if (!back()) return Outcome.Gave
            delay(settleMs)
            val now = top() ?: return Outcome.Gave
            if (now in launchers) return Outcome.BackedOut
            if (!needed(now, launchers, own, keep, userStopped)) return Outcome.Gave
        }
        return if (home()) Outcome.WentHome else Outcome.Gave
    }
}
