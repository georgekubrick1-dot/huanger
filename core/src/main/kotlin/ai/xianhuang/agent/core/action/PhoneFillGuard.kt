package ai.xianhuang.agent.core.action

/**
 * 不自己填手机号(0.7.0.1 B1):晃儿从应用名、屏幕文字、通知里「看到」的手机号不是用户给的登录手机号,
 * 不能拿去填进输入框再点发验证码。往输入框里打的整段字就是一个大陆手机号时,这个号必须在用户这次说的话、
 * 之前几轮的原话或他点中的选项(决策卡)里出现过;否则不打,让晃儿先问用户。
 */
internal object PhoneFillGuard {
    private val MOBILE = Regex("(?<!\\d)1[3-9]\\d{9}(?!\\d)")
    private val SEPARATORS = Regex("[\\s\\-\\u00A0()（）]")
    private val COUNTRY = Regex("^(\\+|00)?86(?=1[3-9]\\d{9}$)")
    private val LONG_DIGITS = Regex("\\d{7,}")

    /** [text] 整段就是一个手机号(可带 +86、空格、横线)时给出 11 位号码;夹在一句话里的不算填号。 */
    fun typedPhone(text: String): String? {
        val bare = COUNTRY.replace(SEPARATORS.replace(text.trim(), ""), "")
        return bare.takeIf { MOBILE.matches(it) }
    }

    /** 要打的字是手机号、而 [userWords](用户原话和他点的选项)里都没有这个号时,给出这个号;否则 null。 */
    fun unvouched(text: String, userWords: List<String>): String? {
        val phone = typedPhone(text) ?: return null
        return phone.takeIf { phone !in vouchedPhones(userWords) }
    }

    /**
     * 「用户的话」:本次原话和他点中的选项(决策卡确认、ask_user 的回答)、任务目标、之前几轮的原话和插话、子任务转交的原话。
     * 两样都读不到(没接线的测试、旧入口 `RunId("legacy")`)时为 null,调用方据此不拦。
     */
    fun userWords(said: ai.xianhuang.agent.core.memory.UserUtterances?, spec: ai.xianhuang.agent.core.run.RunSpec?): List<String>? {
        val realSpec = spec?.takeUnless { it.id.value == "legacy" && it.goal == "legacy" && it.threadId == "legacy" }
        if (said == null && realSpec == null) return null
        return said?.asked.orEmpty() + listOfNotNull(realSpec?.goal) + realSpec?.userWords.orEmpty() + realSpec?.priorTurns.orEmpty().flatMap { listOf(it.userText) + it.steers }
    }

    /** [userWords] 里出现过的大陆手机号(11 位,去掉分隔和 +86)。 */
    fun vouchedPhones(userWords: List<String>): Set<String> =
        userWords.flatMap { w -> MOBILE.findAll(COUNTRY_IN_TEXT.replace(SEPARATORS.replace(w, ""), "")).map { it.value }.toList() }.toSet()

    private val COUNTRY_IN_TEXT = Regex("(\\+|00)?86(?=1[3-9]\\d{9}(?!\\d))")

    /** 给模型看的应用名里,7 位以上的连续数字只留前 3 后 2(「185******90短信转发」):名字还认得出,号码拿不走。 */
    fun maskLabel(label: String): String = LONG_DIGITS.replace(label) { m ->
        val d = m.value
        d.take(3) + "*".repeat(d.length - 5) + d.takeLast(2)
    }
}
