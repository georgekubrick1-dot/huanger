package ai.xianhuang.agent.settings

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.action.BlockedAppPrompt
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.ui.AppNames

/**
 * 任务要用的 App 在应用访问里被禁用时那张卡片(界面语言):写明哪个 App 被禁用了,两个按钮「开启权限」「不开」。
 * 选开启时在应用访问里放行这个 App(和设置页里点「允许」一样,顺带清掉单独的屏幕分享许可)。
 * App 名先在手机上查([label]),查不到用内置知识里登记的名字;都没有(多是没有名字的系统组件)时写「这个系统组件」,
 * 不露包名(0.7.3.8,R2-04 / D4 没做完的半条:卡上露过 com.coloros.securityguard、com.oplus.settings)。
 */
class BlockedAppCard(
    private val store: AppAccessStore,
    private val label: (String) -> String,
) : BlockedAppPrompt {
    /** 给人看的 App 名;查不到为 null(见 [AppNames.filterName])。 */
    private fun name(packageName: String): String? = AppNames.filterName(null, packageName, label)

    override fun text(packageName: String): String =
        name(packageName)?.let { tr(R.string.appaccess_ask_blocked, it) } ?: tr(R.string.appaccess_ask_blocked_unnamed)
    override val allow: String get() = tr(R.string.appaccess_ask_allow)
    override val decline: String get() = tr(R.string.appaccess_ask_decline)
    override fun unblock(packageName: String) = store.setBlocked(packageName, false)

    // 0.7.2.7:新开通手机操作的用户默认不授权,打开还没授权的 App 时出这张决策卡
    override fun textNotAllowed(packageName: String): String =
        name(packageName)?.let { tr(R.string.appaccess_ask_new, it) } ?: tr(R.string.appaccess_ask_new_unnamed)
    override val allowOne: String get() = tr(R.string.appaccess_ask_allow_one)
    override val allowAll: String get() = tr(R.string.appaccess_ask_allow_all)
    override val cancel: String get() = tr(R.string.appaccess_ask_cancel)
    /** 等同安全中心 › 应用访问「全部允许」,并关掉默认不授权;在那里能改回。 */
    override fun allowEverything() = store.allowAll()
}
