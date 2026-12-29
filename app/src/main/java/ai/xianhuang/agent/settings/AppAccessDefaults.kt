package ai.xianhuang.agent.settings

import android.content.Context

/**
 * 「新开通手机操作的用户,所有 App 默认不授权」(0.7.2.7)只对新开通的人生效:
 * 升级到这一版时已经配对过无线调试的算老用户,已有的每个 App 的授权保持不变;
 * 之前没开通过的,第一次开通(内置助手跑起来)时把应用访问切到默认不授权,只切一次。纯判断在 [decide]。
 */
class AppAccessDefaults(context: Context, private val store: AppAccessStore) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** [paired]:此刻配对过无线调试;[running]:内置助手在跑。每次手机操作状态变了调一次。 */
    @Synchronized fun observe(paired: Boolean, running: Boolean) {
        // 远程总闸关着:不记阶段也不切,开回来后按当时状态再判
        if (!runCatching { store.defaultDenyEnabled() }.getOrDefault(true)) return
        val next = decide(prefs.getString(KEY, null), paired, running)
        if (next.state != prefs.getString(KEY, null)) prefs.edit().putString(KEY, next.state).apply()
        if (next.applyDefaultDeny) runCatching { store.startDefaultDeny() }
    }

    data class Step(val state: String, val applyDefaultDeny: Boolean)

    companion object {
        const val PREFS = "app_access_defaults"
        const val KEY = "phase"
        /** 升级时已开通:老用户,不动。 */
        const val LEGACY = "legacy"
        /** 还没开通过:等第一次开通。 */
        const val FRESH = "fresh"
        /** 新用户第一次开通时已经切到默认不授权。 */
        const val APPLIED = "applied"

        fun decide(state: String?, paired: Boolean, running: Boolean): Step = when (state) {
            null -> if (paired || running) Step(LEGACY, false) else Step(FRESH, false)
            FRESH -> if (running) Step(APPLIED, true) else Step(FRESH, false)
            else -> Step(state, false)
        }
    }
}
