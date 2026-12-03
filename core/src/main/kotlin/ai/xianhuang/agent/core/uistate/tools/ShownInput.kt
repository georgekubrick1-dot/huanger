package ai.xianhuang.agent.core.uistate.tools

import ai.xianhuang.agent.core.uistate.UiElement

/**
 * 运行过程里输入那一步给人看的部分(0.6.16):「输入文字 · 搜索框 · 杨枝甘露」。吊顶和运行过程页用同一份(记在活动里)。
 *
 * - 框的说法([field]):框上的提示字(placeholder)或名字;认不出为 null(界面只写「输入文字」)。
 * - 输入的字([text]):只有普通搜索框、文本框([allowed])才写,最多 [MAX] 个字,超出截断加「…」。
 *   密码框([UiElement.secret],安卓 isPassword、网页 type=password / 密码类 autocomplete),以及名字、提示、资源 ID 像是
 *   密码、验证码、支付密码、卡号、证件号的框一律不写;执行结果里端口说是密码框(`secret`)时也不写(见 ActivityRecord)。
 *   一长串数字(像验证码、卡号)也不写。
 */
object ShownInput {
    const val MAX = 12

    private val SENSITIVE = Regex(
        "(?i)(pass|pwd|passcode|\\bpin\\b|otp|captcha|verif|\\bcode\\b|sms|cvv|cvc|card|secret|token|idcard|id_?no|" +
            "密码|口令|验证码|校验码|动态码|短信码|支付|付款|银行卡|卡号|身份证|证件|安全码)",
    )
    private val DIGITS = Regex("""^[\d\s-]{4,}$""")

    fun field(e: UiElement): String? = (e.placeholder ?: e.name).trim().takeIf { it.isNotEmpty() }?.let(::clip)

    fun allowed(e: UiElement?): Boolean =
        e != null && e.editable && !e.secret && listOfNotNull(e.name, e.placeholder, e.resourceId).none { SENSITIVE.containsMatchIn(it) }

    fun text(t: String): String? = t.trim().takeIf { it.isNotEmpty() && !DIGITS.matches(it) }?.let(::clip)

    /** 按字(码点)截到 [MAX] 个,超出加「…」。 */
    fun clip(s: String): String {
        val n = s.codePointCount(0, s.length)
        if (n <= MAX) return s
        return s.substring(0, s.offsetByCodePoints(0, MAX)) + "…"
    }
}
