package ai.xianhuang.agent.settings

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.action.AskFirst
import ai.xianhuang.agent.core.action.CodePrompt
import ai.xianhuang.agent.i18n.tr

/**
 * 验证卡(0.7.1.2)上的字:标题「验证码已发送」、哪个 App、发到哪个号,三个选项
 * 「填写验证码」「本次允许读短信」「以后都允许读短信」。[label] 把包名换成 App 名。
 */
class VerifyCodeCard(private val label: (String) -> String = { it }) : CodePrompt {
    override fun title(hit: AskFirst.Hit): String = tr(R.string.verify_card_title)

    override fun detail(hit: AskFirst.Hit): String {
        val app = hit.app?.let { if ('.' in it && ' ' !in it) label(it) else it } ?: tr(R.string.askfirst_app_unknown)
        return tr(R.string.verify_card_detail, app) + (if (hit.items.isEmpty()) "" else "\n" + hit.items.take(3).joinToString("\n") { "· $it" })
    }

    override val fill: String get() = tr(R.string.verify_card_fill)
    override val readOnce: String get() = tr(R.string.verify_card_read_once)
    override val readAlways: String get() = tr(R.string.verify_card_read_always)
    override val typeHint: String get() = tr(R.string.verify_card_type_hint)
}
