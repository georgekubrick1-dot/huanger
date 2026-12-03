package ai.xianhuang.agent.settings

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.action.BlockedAppPrompt
import ai.xianhuang.agent.i18n.tr

/**
 * 任务要用的 App 在应用访问里被禁用时那张卡片(界面语言):写明哪个 App 被禁用了,两个按钮「开启权限」「不开」。
 * 选开启时在应用访问里放行这个 App(和设置页里点「允许」一样,顺带清掉单独的屏幕分享许可)。
 */
class BlockedAppCard(
    private val store: AppAccessStore,
    private val label: (String) -> String,
) : BlockedAppPrompt {
    override fun text(packageName: String): String = tr(R.string.appaccess_ask_blocked, label(packageName))
    override val allow: String get() = tr(R.string.appaccess_ask_allow)
    override val decline: String get() = tr(R.string.appaccess_ask_decline)
    override fun unblock(packageName: String) = store.setBlocked(packageName, false)

    // 0.7.2.7:新开通手机操作的用户默认不授权,打开还没授权的 App 时出这张决策卡
    override fun textNotAllowed(packageName: String): String = tr(R.string.appaccess_ask_new, label(packageName))
    override val allowOne: String get() = tr(R.string.appaccess_ask_allow_one)
    override val allowAll: String get() = tr(R.string.appaccess_ask_allow_all)
    override val cancel: String get() = tr(R.string.appaccess_ask_cancel)
    /** 等同安全中心 › 应用访问「全部允许」,并关掉默认不授权;在那里能改回。 */
    override fun allowEverything() = store.allowAll()
}
