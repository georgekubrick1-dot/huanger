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
        "安全验证", "人机验证", "滑块验证", "滑动验证", "滑块拼图", "拖动滑块", "按住滑块", "拖动下方滑块", "完成拼图", "拼图验证",
        "请完成验证", "请依次点击", "验证您是真人", "captcha", "verify you are human", "not a robot", "slide to verify",
    )

    /** 方向词单独出现易误中图表/轮播无障碍说明(如三星健康「用两根手指向左或向右滑动」),须同屏存在验证语境且非无障碍手势说明才算。 */
    private val SLIDE_DIRECTION_TEXT = listOf("向右滑动", "向右拖动")
    /** 0.7.3.7 第十节:宽的「安全」收窄成「安全验证」「安全检查」(屏上带「安全」二字的图表页、设置页不算验证语境)。 */
    private val SLIDE_VERIFY_CONTEXT = listOf("验证", "拼图", "滑块", "人机", "安全验证", "安全检查", "拖动下方", "captcha", "verify", "robot")
    private val SLIDE_A11Y_EXCLUSIONS = listOf("向左或向右", "用两根手指", "双指", "滑动以获得", "滑动以浏览", "滑动以查看", "滑动浏览", "滑动切换")

    /** 输入框(名字或提示语)里有这些字:验证码输入框。 */
    private val CODE_FIELD = listOf("验证码", "校验码", "动态码", "短信码", "verification code")

    /** 登录墙的字样(只在控件里出现才算)。 */
    private val LOGIN_TEXT = listOf("密码登录", "验证码登录", "手机号登录", "扫码登录", "欢迎登录", "登录后查看", "请先登录", "获取验证码", "发送验证码")

    private fun screenContext(snapshot: ScreenSnapshot): String = buildString {
        for (e in snapshot.elements) {
            if (e.name.isNotBlank()) append(Hant.fold(e.name).lowercase()).append('\n')
        }
        for (w in snapshot.windows) {
            w.title?.takeIf { it.isNotBlank() }?.let { append(Hant.fold(it).lowercase()).append('\n') }
        }
        snapshot.web?.dialog?.message?.takeIf { it.isNotBlank() }?.let { append(Hant.fold(it).lowercase()).append('\n') }
    }

    private fun matchCaptchaText(raw: String, ctx: String): String? {
        val folded = Hant.fold(raw).lowercase()
        if (CAPTCHA_TEXT.any { it in folded }) return clip(raw)
        if (SLIDE_DIRECTION_TEXT.any { it in folded }) {
            if (SLIDE_A11Y_EXCLUSIONS.any { it in folded }) return null
            if (SLIDE_VERIFY_CONTEXT.any { it in ctx }) return clip(raw)
        }
        return null
    }

    /**
     * GD-6: 屏上是人机验证 / 滑块拼图 / 安全验证挑战页(不含单纯的短信验证码输入框):返回命中文字,否则 null。
     */
    fun captchaChallenge(snapshot: ScreenSnapshot?): String? {
        snapshot ?: return null
        val ctx = screenContext(snapshot)
        for (e in snapshot.elements) {
            matchCaptchaText(e.name, ctx)?.let { return it }
        }
        for (w in snapshot.windows) {
            val title = w.title ?: continue
            matchCaptchaText(title, ctx)?.let { return it }
        }
        snapshot.web?.dialog?.message?.let { msg ->
            matchCaptchaText(msg, ctx)?.let { return it }
        }
        return null
    }

    /**
     * 屏上看得出验证页时返回依据(「captcha:安全验证」「code_field:请输入验证码」);看不出为 null。
     * 屏没读到([snapshot] 为 null)也是 null:没有证据不判。
     */
    fun captcha(snapshot: ScreenSnapshot?): String? {
        val els = snapshot?.elements ?: return null
        val ctx = screenContext(snapshot)
        for (e in els) {
            matchCaptchaText(e.name, ctx)?.let { return "captcha:$it" }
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
