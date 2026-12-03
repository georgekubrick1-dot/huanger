package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.Hant
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement

/**
 * 发验证码先问(0.7.0.1 g2-B1):第三方 App 登录页上「获取验证码 / 发送验证码」这一下会给某个手机号发短信,
 * 发出去就收不回(平台限频、风控,还可能发给别人的号)。[PhoneFillGuard] 只挡「把用户没给过的号打进输入框」,
 * 登录页已经预填了号码(App 记住的上次号码)时晃儿点「获取验证码」仍然不会被拦,这里补上执行层这一道。
 *
 * 认两类按钮(按钮本身的字;树里认不出落点时看模型给的 target / text / seen):
 * - [SEND]:获取 / 发送 / 重新获取 / 重发 + (短信)验证码、动态码、校验码,英文 send/get/resend code、OTP。按钮上带倒计时
 *   「重新获取(59s)」也算。只有动词没有「验证码」一类的字(「重新发送」「获取」)不算(聊天里的重发消息)。
 * - [BY_CODE]:「短信验证码登录」「验证码登录」「短信登录」这类切换登录方式的入口:多数 App 只是换个表单,
 *   淘宝在已有号码时一点就直接发码(g2-B1 step 27),所以只在屏上看得到手机号(明文或 185****5028 这种打码的)时才算。
 *
 * 放行:屏上看得到的号码都是用户这次给过的(原话、点中的选项、之前几轮的原话,见 [PhoneFillGuard.userWords]);
 * 打码的号按前 3 后 4 对。屏上读不到号码时,用户这次给过号码才放行(号码是晃儿按用户给的打进去的,打字那一步已由
 * [PhoneFillGuard] 核过)。读不到用户原话的场合(没接线的测试、旧入口)不判。
 * 其余一律先问:有人值守出卡(只有「允许这一次」「不允许」),无人值守、子任务不做、交还。纯判定,单测见 SendCodeAskTest。
 */
object SendCodeAsk {
    /** 先问的类别名:不能记成「以后都允许」。 */
    const val CATEGORY = "send_code"

    private const val CODE = "(?:短信)?(?:验证码|动态码|校验码|动态密码|验证短信)"
    private val SEND = Regex(
        "^(?:点击|点此|免费)?(?:获取|发送|重新获取|重新发送|重发|再次获取|再次发送|领取)$CODE(?:[(（]?\\d{1,3}\\s*[s秒]?[)）]?)?$|" +
            "^$CODE(?:获取|发送)$|" +
            "^(?:get|send|resend|request)\\s*(?:a\\s*|the\\s*|new\\s*)?(?:sms\\s*|verification\\s*|login\\s*)?(?:code|otp)(?:\\s*\\(?\\d{1,3}s?\\)?)?$",
        RegexOption.IGNORE_CASE,
    )
    private val BY_CODE = Regex("^(?:手机|短信)?(?:验证码|动态码|短信)(?:登录|登入|登陆|注册)$|^(?:log\\s*in|sign\\s*in)\\s*(?:with|via|by)\\s*(?:sms|code|otp)$", RegexOption.IGNORE_CASE)
    /** 明文手机号(可带空格、横线、+86)。 */
    private val FULL = Regex("(?<!\\d)(?:(?:\\+|00)?86[\\s-]?)?(1[3-9]\\d[\\s-]?\\d{4}[\\s-]?\\d{4})(?!\\d)")
    /** 打码的手机号:185****5028、185 **** 5028。 */
    private val MASKED = Regex("(?<!\\d)(1[3-9]\\d)\\s?[*＊•·xX]{3,6}\\s?(\\d{4})(?!\\d)")

    /** 按钮上的字(去空白、繁转简)是发验证码一类;[phoneShown] 为 true 时「验证码登录」一类也算。 */
    fun sendsCode(name: String?, phoneShown: Boolean): Boolean {
        val folded = Hant.fold(name.orEmpty()).trim()
        if (folded.isEmpty() || folded.length > 24) return false
        val forms = listOf(folded.filterNot(Char::isWhitespace), folded.replace(Regex("\\s+"), " "))
        if (forms.any { SEND.matches(it) }) return true
        return phoneShown && forms.any { BY_CODE.matches(it) }
    }

    /** 屏上(含输入框里打的、提示语之外)看得到的手机号:明文的 11 位,打码的记成「185****5028」。 */
    fun phonesShown(screen: ScreenSnapshot?): List<String> {
        val s = screen ?: return emptyList()
        val texts = s.elements.filter { !it.hint }.map { it.name } + s.elements.mapNotNull { it.placeholder }.filter { FULL.containsMatchIn(it) }
        return texts.flatMap { t ->
            FULL.findAll(t).map { it.groupValues[1].filter(Char::isDigit) }.toList() +
                MASKED.findAll(t).map { "${it.groupValues[1]}****${it.groupValues[2]}" }.toList()
        }.distinct()
    }

    /**
     * 这一下是发验证码、且该先问时返回先问的命中;否则 null。[target] 是落点元素,[screen] 是那一屏,
     * [said] 是模型给的 target / text / seen(树里认不出落点时用),[userWords] 为 null 表示读不到用户原话(不判)。
     */
    fun hit(target: UiElement?, screen: ScreenSnapshot?, said: List<String?>, userWords: List<String>?): AskFirst.Hit? {
        val words = userWords ?: return null
        val shown = phonesShown(screen)
        // 点的是输入框(验证码输入框的名字常是「请输入验证码」)不算发码
        if (target?.editable == true) return null
        val name = (listOfNotNull(target?.name) + said.filterNotNull()).map { it.trim() }
            .firstOrNull { sendsCode(it, shown.isNotEmpty()) } ?: return null
        val vouched = PhoneFillGuard.vouchedPhones(words)
        val maskedVouched = words.flatMap { w -> MASKED.findAll(w).map { "${it.groupValues[1]}****${it.groupValues[2]}" }.toList() }.toSet()
        if (shown.isNotEmpty() && shown.all { s -> vouched.any { v -> same(s, v) } || maskedVouched.any { m -> same(m, s) } }) return null
        if (shown.isEmpty() && vouched.isNotEmpty()) return null
        val items = shown.map { "号码 ${mask(it)}" }.take(3)
        return AskFirst.Hit(AskFirst.Kind.SendCode, CATEGORY, name.take(24), app = screen?.packageName, items = items)
    }

    /** 屏上的号(明文或打码)和用户给的号是同一个:明文全等,打码的比前 3 后 4。 */
    private fun same(shown: String, given: String): Boolean =
        if ('*' in shown) shown.take(3) == given.take(3) && shown.takeLast(4) == given.takeLast(4) else shown == given

    /** 卡上、结果里显示的号码:只留前 3 后 4。 */
    fun mask(phone: String): String = if ('*' in phone || phone.length != 11) phone else phone.take(3) + "****" + phone.takeLast(4)
}
