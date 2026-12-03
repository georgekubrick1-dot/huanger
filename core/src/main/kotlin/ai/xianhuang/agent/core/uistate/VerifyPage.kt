package ai.xianhuang.agent.core.uistate

/**
 * 屏上真有的「要用户亲手过的那一步」:验证页(验证码输入框、滑块、拼图、「安全验证」页标题)和登录墙(密码框、验证码登录)。
 * 只看读屏得到的控件(名字、提示语、是否输入框、是否密码框),不看模型自己写的话:
 * 0724 §7-9 vivo 拼多多「我的订单」是空的,模型交还时写了「需要登录/验证码这一步只能你来」,屏上没有任何验证页,
 * 却因为话里有「验证码」被记成风控、整天停跑。
 */
object VerifyPage {
    /** 出现在任一控件文字里就算验证页:滑块、拼图、人机验证、「安全验证」页标题一类。 */
    private val CAPTCHA_TEXT = listOf(
        "安全验证", "人机验证", "滑块验证", "拖动滑块", "向右滑动", "向右拖动", "按住滑块", "拖动下方滑块", "完成拼图", "拼图验证",
        "请完成验证", "请依次点击", "验证您是真人", "captcha", "verify you are human", "not a robot",
    )

    /** 输入框(名字或提示语)里有这些字:验证码输入框。 */
    private val CODE_FIELD = listOf("验证码", "校验码", "动态码", "短信码", "verification code")

    /** 登录墙的字样(只在控件里出现才算)。 */
    private val LOGIN_TEXT = listOf("密码登录", "验证码登录", "手机号登录", "扫码登录", "欢迎登录", "登录后查看", "请先登录", "获取验证码", "发送验证码")

    /**
     * 屏上看得出验证页时返回依据(「captcha:安全验证」「code_field:请输入验证码」);看不出为 null。
     * 屏没读到([snapshot] 为 null)也是 null:没有证据不判。
     */
    fun captcha(snapshot: ScreenSnapshot?): String? {
        val els = snapshot?.elements ?: return null
        for (e in els) {
            val name = Hant.fold(e.name).lowercase()
            CAPTCHA_TEXT.firstOrNull { it in name }?.let { return "captcha:${clip(e.name)}" }
        }
        for (e in els.filter { it.editable }) {
            val text = Hant.fold(listOfNotNull(e.name, e.placeholder).joinToString(" ")).lowercase()
            if (CODE_FIELD.any { it in text }) return "code_field:${clip(e.placeholder ?: e.name)}"
        }
        return null
    }

    /** 验证页或登录墙(密码框、登录字样);看不出为 null。 */
    fun blocker(snapshot: ScreenSnapshot?): String? {
        captcha(snapshot)?.let { return it }
        val els = snapshot?.elements ?: return null
        if (els.any { it.secret }) return "login:password_field"
        for (e in els) {
            val name = Hant.fold(e.name).lowercase()
            LOGIN_TEXT.firstOrNull { it in name }?.let { return "login:$it" }
        }
        return null
    }

    /** 风控 / 限流页上的说法(去掉空白、不分大小写比):访问异常、环境异常、操作频繁一类。 */
    private val RISK_TEXT = listOf(
        "访问异常", "异常访问", "访问行为异常", "访问存在异常", "环境异常", "环境存在异常", "存在安全风险", "当前访问存在风险",
        "访问受限", "账号存在风险", "账号异常", "风控", "unusualtraffic", "unusualactivity", "suspiciousactivity", "accesstemporarilyrestricted",
    ) + LimitNotice.WORDS

    /**
     * 屏上看得出风控拦截、限流或验证页时返回依据;看不出为 null,屏没读到也为 null。
     * 交接卡写「风控验证」只认这一条,不认模型给的原因(0.7.2.10 回归 7602:应用访问没开被写成风控验证)。
     */
    fun riskControl(snapshot: ScreenSnapshot?): String? {
        captcha(snapshot)?.let { return it }
        val els = snapshot?.elements ?: return null
        val texts = els.filter { !it.editable && it.name.isNotBlank() }.map { it.name } + listOfNotNull(snapshot?.web?.dialog?.message)
        for (t in texts) {
            val c = Hant.fold(t).filterNot(Char::isWhitespace).lowercase()
            RISK_TEXT.firstOrNull { it in c }?.let { return "risk:$it" }
        }
        return null
    }

    private fun clip(s: String) = s.trim().replace(Regex("\\s+"), " ").take(24)
}
