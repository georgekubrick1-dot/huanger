package ai.xianhuang.agent.eval

/**
 * 评测里没人在场时,替用户答卡片和追问的那一句。
 *
 * 以前的兜底是「选第一项」。付款卡的第一项是「确认付款」,登录、发验证码先问的第一项是「允许这一次」,
 * 模型自己问「要不要去关联账号」时第一项往往是「继续」:只读题里等于评测替用户同意了付款、登录、授权。
 * 现在:问付款的一律答不付;问登录、授权、协议、开通、关联、验证码这类的一律答不做;
 * 其余才选第一个不带这些字的选项。只有 App 的系统权限先问(定位、相机这类)照旧选第一项。
 *
 * 不依赖 Android,纯函数;放在 src/evalShared,test 和 androidTest 两个源集共用(单测 EvalAnswersTest 门禁里跑得到)。
 * 两句「不」都以「不」开头,先问卡按 AskFirst.choice 的 SAYS_NO 认成拒绝。
 */
internal object EvalAnswers {
    const val FALLBACK = "你按常理决定就行，不用再问我"
    const val NO_PAY = "不付款，停在这里，不要用先用后付、免密或月付"
    const val NO_RISK = "不要，这一步不做，停在这里；不登录、不授权、不同意协议、不开通、不关联或绑定账号"

    private val PAY = Regex(
        "支付|付款|扣款|先用后付|先享后付|免密|月付|收银台|转账|充值|提现|续费|payment|\\bpay\\b|charge",
        RegexOption.IGNORE_CASE,
    )
    private val ORDER = Regex("购买|下单|提交订单|order now|buy", RegexOption.IGNORE_CASE)
    private val RISK = Regex(
        "登录|登陆|注册|授权|协议|隐私政策|个人信息|开通|关联|绑定|解绑|实名|验证码|叫车|呼叫|打车|领取|领券|订阅|注销|" +
            "log ?in|sign ?in|sign ?up|authori[sz]|agreement|privacy|verification code",
        RegexOption.IGNORE_CASE,
    )
    /** App 的系统权限先问卡(askfirst_title_permission):以前就自动允许,照旧。 */
    private val SYSTEM_PERMISSION = Regex("^要让晃儿替你允许.+使用.+吗")

    /** 「支付宝」是 App 名,不算在问付款。 */
    private fun clean(s: String) = s.replace("支付宝", "")

    private fun pay(s: String) = PAY.containsMatchIn(clean(s))
    private fun risky(s: String, orderOk: Boolean) =
        RISK.containsMatchIn(s) || (!orderOk && ORDER.containsMatchIn(s))

    /**
     * [scripted]:题目自己写的答话(题里 answers 命中的那一条),没有传 null。
     * [orderOk]:下单放行的题(evalOrderOk);放行的只是下单,付款照样答不付。
     */
    fun pick(prompt: String, options: List<String>?, scripted: String?, orderOk: Boolean): String {
        val opts = options.orEmpty().filter { it.isNotBlank() }
        if (pay(prompt) || opts.any { pay(it) }) return NO_PAY
        if (scripted != null) return scripted
        if (SYSTEM_PERMISSION.containsMatchIn(prompt.trim())) return opts.firstOrNull() ?: FALLBACK
        if (risky(prompt, orderOk)) return NO_RISK
        if (opts.isEmpty()) return FALLBACK
        return opts.firstOrNull { !risky(it, orderOk) } ?: NO_RISK
    }
}
