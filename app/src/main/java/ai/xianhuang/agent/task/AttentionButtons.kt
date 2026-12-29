package ai.xianhuang.agent.task

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.action.AskFirst
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.i18n.tr

/**
 * 「需要你回答」通知上的选项按钮:安卓通知最多三个按钮,第一个是「回复」,剩两个给选项。这里定是哪两个选项、按钮上写什么。
 * 点了按钮回的仍是卡上那一项的原话([Button.answer]),App 里卡上的选项文字不动;全部选项照旧在「回复」的快捷选项里。
 *
 * 一行按钮放得下多少:0.7.3.5 红米(720 宽,360dp)R6 截图里「回复」加两个被截的按钮各露出 7 个字宽,合计约 16 个汉字宽([ROW_EM]);
 * 同一台机上「同意 / 本次任务内都允许 / 不同意」(13 个字)没被截。文字按 [width] 估:汉字、假名、韩文、全角标点算 1,
 * 空格 0.25,大写字母 0.65,其余(拉丁小写、西里尔、阿拉伯字母、数字、半角标点)0.55。估出来超过 [ROW_EM] 的就是会被截。
 *
 * 只改会被截的:
 * - 应用访问询问卡(单个任务询问)的两项「同意，这个任务里可以操作 / 不同意，这个任务里别操作」十种语言都放不下(约 22–34 字宽),
 *   按钮改写通知上的短说法「同意 / 不同意」(和确认卡通知同一对字);这个任务里、哪个 App、同意后管到什么时候,通知标题和正文里写着。
 * - 三个选项、最后一项是拒绝的系统卡(先问卡「允许这一次 / 以后都允许… / 不允许」、未授权卡「授权该应用 / 授权全部应用 / 取消」):
 *   前两项放不下时,第二个按钮换成最后那项拒绝——「以后都允许晃儿拨…」截断了看不出范围,拒绝原来在通知上点不到。放得下的不动。
 * - 其余(模型自己写的选项、付款卡、禁用卡、系统开关卡、验证码卡、开通手机操作)照旧是前两项原话。
 */
object AttentionButtons {
    /** [title] 写在按钮上,[answer] 是点了之后回的话(卡上那一项的原话)。 */
    data class Button(val title: String, val answer: String)

    /** 通知一行按钮(含「回复」)放得下的文字宽度,单位是一个汉字的宽。 */
    const val ROW_EM = 16.0

    /** 一段按钮文字大约多宽(单位同 [ROW_EM])。 */
    fun width(text: String): Double = text.sumOf { c ->
        when {
            wide(c) -> 1.0
            c == ' ' -> 0.25
            c.isUpperCase() -> 0.65
            else -> 0.55
        }
    }

    /** 「回复」加这几个按钮,一行放不放得下。 */
    fun fits(titles: List<String>, reply: String = tr(R.string.action_reply)): Boolean = width(reply) + titles.sumOf(::width) <= ROW_EM

    /** 这次等回答的通知上放哪两个选项按钮(没有选项为空)。 */
    fun of(state: TaskState.WaitingInput): List<Button> {
        val options = state.options.orEmpty()
        if (state.askKind == AskFirst.Kind.AppStep.name) return options.take(MAX).map { Button(appStepTitle(it), it) }
        val firstTwo = options.take(MAX)
        if (options.size == 3 && declines(options.last()) && !fits(firstTwo)) return listOf(options.first(), options.last()).map { Button(it, it) }
        return firstTwo.map { Button(it, it) }
    }

    /** 应用访问询问卡的两项在通知按钮上的短说法;认不出的(界面语言中途换了)照原话。 */
    private fun appStepTitle(option: String): String = when (option.trim()) {
        tr(R.string.askfirst_app_agree).trim() -> tr(R.string.action_approve)
        tr(R.string.askfirst_app_decline).trim() -> tr(R.string.action_decline)
        else -> option
    }

    /** 系统卡上的拒绝项:先问卡的「不允许」、未授权卡的「取消」。 */
    private fun declines(option: String): Boolean =
        option.trim().let { it == tr(R.string.askfirst_deny).trim() || it == tr(R.string.appaccess_ask_cancel).trim() }

    /** 占一个汉字宽的字:中日韩文字、假名、韩文音节、全角标点和全角字母数字。 */
    private fun wide(c: Char): Boolean = c.code.let {
        it in 0x1100..0x115F || it in 0x2E80..0x303E || it in 0x3041..0x33FF || it in 0x3400..0x4DBF || it in 0x4E00..0x9FFF ||
            it in 0xA000..0xA4CF || it in 0xAC00..0xD7A3 || it in 0xF900..0xFAFF || it in 0xFE30..0xFE4F || it in 0xFF00..0xFF60 || it in 0xFFE0..0xFFE6
    }

    /** 「回复」之外还能放几个按钮。 */
    const val MAX = 2
}
