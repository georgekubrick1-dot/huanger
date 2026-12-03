package ai.xianhuang.agent.routebook

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.action.SettingPrompt
import ai.xianhuang.agent.core.action.SettingToggle
import ai.xianhuang.agent.i18n.tr

/** 照别人分享的路书拨系统开关前那张卡片(问话和两个按钮,界面语言)。 */
object SettingCard : SettingPrompt {
    override fun text(hit: SettingToggle.Hit): String =
        tr(if (hit.turnsOn) R.string.rb_setting_confirm_on else R.string.rb_setting_confirm_off, hit.label)
    override val yes: String get() = tr(R.string.rb_setting_confirm_yes)
    override val no: String get() = tr(R.string.rb_setting_confirm_no)
}
