package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.uistate.Hant
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiStates

/**
 * 不经身份验证就会扣钱的付款:先用后付、先享后付、免密支付、信用付、月付、分期、0 元下单等。
 *
 * 此类付款没有后续验密边界,不能等收银台或身份验证页才停。
 * 检测结果供统一叶子付款边界在首次实际派发前要求本人接管;
 * 历史审批分类仍可读此信号,但普通订单同意/付款保护开关不得绕过付款接管。
 *
 * 只按两样判:点的按钮本身带这些字(「先用后付」「开通并支付」「免密支付 ¥19.9」),
 * 或按钮是确认、支付、下单一类,同一屏上有这些字且没有被说成「不使用 / 关闭」。商品介绍里顺带写的「支持先用后付」不算。
 */
object DeferredPay {
    /** 免验证扣款的方式。 */
    private val WORDS = Regex(
        "先用后付|先享后付|先体验后付|用后付|极速支付|极速付|一键支付|免密支付|免密付|小额免密|自动扣款|自动续费|代扣|信用付|月付|分期付|花呗分期|分期免息|" +
            "抖音月付|美团月付|京东白条|白条|买单吧|0元下单|0元购|免押金?|芝麻先享|微信支付分|支付分",
    )

    /**
     * 收银台、商品页上常作为「可选的付款方式」或广告出现的方式(花呗分期、月付、白条、信用付……):
     * 列在那里不等于这一单用它,而且这些在收银台上照样要验密码、指纹。只有按钮本身写着、或这一行说明已选中它
     * (「已选:抖音月付」、选中状态)时才算。
     */
    private val OPTION_WORDS = Regex("信用付|月付|分期付|花呗分期|分期免息|白条|买单吧")
    private val CHOSEN = Regex("已选|已选择|当前(使用|方式)|使用中|本单使用")
    /** 介绍分期的广告:「分期付款 低至¥50/期」「最高12期免息」。 */
    private val PROMO = Regex("低至|最高\\d*期|期免息|/期|每期")
    /** 「分期付款」「分期支付」标签整词(不是「确认分期付款」这类按钮:前面有确认/立即时保留)。 */
    private val INSTALLMENT_TAG = Regex("(?<!确认|立即|去)分期(付款|支付)")

    /** 确认、下单、开通、支付一类的按钮(点下去就成交或开通扣款)。 */
    private val COMMIT = Regex("确认|确定|同意|开通|立即|提交|下单|支付|付款|购买|领取|使用|启用|授权|签约|继续")

    /**
     * 前面是「待」「已」的是状态,不是动作(「待付款」「待支付(2)」「已付款」「待使用」):和不可逆判定([ai.xianhuang.agent.core.gate.IrreversibleDetector])
     * 同一认法。0.7.3.10:拼多多个人中心「待付款」入口、订单列表筛选 tab 同屏有先用后付字样时被当成确认/支付按钮先问(G5 11-24 真机)。
     */
    private val STATUS = Regex("[待已](?:" + COMMIT.pattern + ")")

    /**
     * 「领取 / 使用 / 继续 / 启用」一类普通按钮(没有确认、支付、下单字样):同屏横幅、介绍里的「先用后付」「免密支付」
     * 不算这一步在用它,只有那一行已选中才算(I-12:横幅加「领取」不能转本人接管)。
     */
    private val SOFT_COMMIT = Regex("领取|使用|继续|启用")
    private val HARD_COMMIT = Regex("确认|确定|同意|开通|提交|下单|支付|付款|购买|授权|签约")

    /** 只是介绍、关掉或换别的方式的字样:不算这一步在用它。 */
    private val NEGATED = Regex("(不使用|不用|关闭|取消|暂不|换|其他)(先用后付|先享后付|免密|月付|分期|白条|信用付|自动续费|自动扣款|代扣)")

    /** 商品页、规格页上的介绍:「支持先用后付」「可用月付」。 */
    private val ADVERT = Regex("(支持|可用|可享|享受?)(先用后付|先享后付|月付|分期|白条|免押)")

    /** 也常见于只读设置菜单/搜索联想/签约列表的词:单独点按不等于扣款,需带明确提交动词或同屏处于活跃结账上下文。 */
    private val SETTINGS_AMBIGUOUS = Regex("免密支付|免密付|小额免密|自动扣款|自动续费|代扣")

    /** 明确的开通/签约/确认/付款动作词(剔除 SETTINGS_AMBIGUOUS 后再匹配,避免「免密支付」自命中「支付」)。 */
    private val EXPLICIT_COMMIT = Regex("开通|签约|确认|支付|付款|下单|提交|立即|同意|授权|购买")

    /** 活跃结账上下文:待付金额或收银台/确认订单/提交订单/去支付。 */
    private val CHECKOUT_CONTEXT = Regex("[¥￥]\\s*\\d|收银台|确认订单|提交订单|去支付|实付|应付|待付|合计\\s*[¥￥]?\\s*\\d")

    /** App 自己的名字「支付宝」后面还跟着别的字(「支付宝会员」):里头的「支付」是名字的一部分,不是动作;「支付宝支付」后面的「支付」照算(0.7.3.20)。
     * 同一段里写着钱的不去掉(UC 开通会员页「支付宝限时专享折扣,低至¥7.8」)。 */
    private val BRAND = Regex("支付宝(?=\\p{IsHan})")
    private val PRICE = Regex("[¥￥]\\s*\\d|\\d元")

    /** 免押金服务的入口至少几个并排才算服务目录(见 [depositFreeCatalog])。 */
    private const val CATALOG_MIN = 3

    /**
     * 这一屏是免押服务的目录:名字里带「免押」、又没有确认、下单这类字的项目有好几个不同的(支付宝芝麻信用「免押住酒店 / 免押租车 / 免押手机长租 …」)。
     * 点其中一个是进那项服务,不是免押下单(0.7.3.20)。真要免押下单的页上只有一个这样的按钮,照旧先问。
     */
    private fun depositFreeCatalog(screen: ScreenSnapshot?): Boolean = screen?.elements.orEmpty()
        .map { Hant.fold(it.name).filterNot(Char::isWhitespace) }
        .filter { DEPOSIT_FREE.containsMatchIn(it) && it.length > 3 && !COMMIT.containsMatchIn(it) }.distinct().size >= CATALOG_MIN
    private val DEPOSIT_FREE = Regex("免押")

    /** 金额(「¥ 1.0」「19.9元」)和标点、空白:数一段字里「别的内容」有多长时不算。 */
    private val AMOUNT_OR_PUNCT = Regex("[¥￥]?\\s*\\d+(?:\\.\\d+)?元?|[\\s\\p{P}\\p{S}]")
    /** 一个按钮上除了付款方式、金额,顶多再有这么几个字;再长就是商品标题、销量这类内容。 */
    private const val ITEM_TEXT = 10

    /**
     * 这段字是内容项(商品卡、列表行),付款方式只是它上面的一个标签(0.7.3.10 真机 P4:拼多多搜索结果里的商品卡,
     * 名字是「商品标题 先用后付 ¥1.0 …」,点它是打开这件商品,却被当成先用后付扣款弹了付款卡)。
     * 认法:去掉付款方式的字和金额后,还剩一长段别的内容,而且通篇没有确认、开通、下单、支付这类动作词。
     * 按钮本身(「先用后付 确认下单」「免密支付 ¥19.9」「开通免密支付并付款」)去掉这些后几乎不剩字,或带动作词,不算内容项。
     */
    internal fun tagOnItem(text: String): Boolean {
        val name = Hant.fold(text)
        if (!WORDS.containsMatchIn(name)) return false
        val rest = AMOUNT_OR_PUNCT.replace(WORDS.replace(name, ""), "")
        return rest.length >= ITEM_TEXT && !HARD_COMMIT.containsMatchIn(rest) && !EXPLICIT_COMMIT.containsMatchIn(rest)
    }

    private fun hasCheckoutContext(name: String, screen: ScreenSnapshot?): Boolean {
        if (CHECKOUT_CONTEXT.containsMatchIn(name)) return true
        return screen?.elements.orEmpty().any { e -> CHECKOUT_CONTEXT.containsMatchIn(Hant.fold(e.name)) }
    }

    /** 这一行说明本单用的就是它:写着已选,或控件是选中状态;分期广告不算。 */
    private fun chosen(e: UiElement, text: String): Boolean =
        !PROMO.containsMatchIn(text) && (CHOSEN.containsMatchIn(text) || UiStates.CHECKED in e.states || UiStates.SELECTED in e.states)

    /**
     * 这一步是免验证扣款时返回命中的字样,否则 null。[target] 是动作落在的元素(找不到为 null),[screen] 是那一屏,[verb] 是动作动词(向后兼容可空)。
     * [landed] 是落点上的字([Landing.text]):落点元素没名字或是整块容器时(自绘界面,字只在屏上文字里),按钮的字按它认
     * (0.7.3.10 P1:淘宝规格面板「免密支付 ¥6.8」落点是空名字的整屏 FrameLayout)。
     */
    fun detect(target: UiElement?, screen: ScreenSnapshot?, verb: Verb? = null, landed: String? = null): String? {
        if (verb == Verb.TypeText || verb == Verb.ClearText || target?.editable == true) return null
        // 点的是选择、筛选弹层自己的「确定 / 完成」(切月份、选时间、套用筛选):只看弹层自己,不扫背后页面上的「先用后付 0」统计卡(0.7.3.7 G1);
        // 弹层里自己写着先用后付一类(选付款方式的弹层)照旧按下面的规则判
        if (target != null && screen != null) ai.xianhuang.agent.core.gate.IrreversibleDetector.selectionSheet(target, screen)?.let { sheet ->
            if (sheet.none { WORDS.containsMatchIn(Hant.fold(it.name)) }) return null
        }
        val name = Hant.fold(Landing.label(target, landed))
        // 点的是带付款方式标签的内容项(商品卡):是打开这件商品,不是用这种方式付款
        if (tagOnItem(name)) return null
        // 支付设置、自动续费 / 免密支付管理页上的页签和进下一页的一行:不是扣款(0.7.3.20,和不可逆判定同一个认法)
        if (ai.xianhuang.agent.core.gate.IrreversibleDetector.paySettingsNav(name, screen, target)) return null
        val strippedName = SETTINGS_AMBIGUOUS.replace(name, "")
        // 商品卡、标签上的「分期付款」是付款方式介绍:它里头的「付款」不算确认/支付按钮(0.7.2.4 真机拼多多商品卡被拦)
        val actionName = strippedName.replace(INSTALLMENT_TAG, "").filterNot(Char::isWhitespace).replace(STATUS, "")
            .let { if (PRICE.containsMatchIn(it)) it else it.replace(BRAND, "") }
        val commit = COMMIT.containsMatchIn(actionName)
        WORDS.find(name)?.let { m ->
            // 点「花呗分期」「白条」一行只是选付款方式(之后照样验身份),不是扣款
            val picksOption = OPTION_WORDS.containsMatchIn(m.value) && !commit
            // 设置菜单/搜索联想/只读列表里的「免密支付/自动扣款」「自动续费」「代扣」不是扣款,须带明确提交动词或活跃结账上下文
            val ambiguousNav = SETTINGS_AMBIGUOUS.matches(m.value) &&
                !EXPLICIT_COMMIT.containsMatchIn(strippedName) &&
                !hasCheckoutContext(name, screen)
            // 免押服务目录里的一项(「免押租车」「免押住酒店」):进那项服务
            val catalogEntry = DEPOSIT_FREE.containsMatchIn(m.value) && !commit && depositFreeCatalog(screen)
            if (!picksOption && !ambiguousNav && !catalogEntry && !NEGATED.containsMatchIn(name) && !ADVERT.containsMatchIn(name) && !PROMO.containsMatchIn(name)) return m.value
        }
        if (!commit) return null
        val soft = SOFT_COMMIT.containsMatchIn(actionName) && !HARD_COMMIT.containsMatchIn(actionName)
        // 同一屏上被选中 / 正说明本次要用的方式:去掉否定和介绍后还剩;可选方式一类只认已选中的
        for (e in screen?.elements.orEmpty()) {
            val t = Hant.fold(e.name)
            if (NEGATED.containsMatchIn(t) || PurchaseDispatchBoundary.isManualPaymentDisclosure(t)) continue
            val m = WORDS.find(ADVERT.replace(t, "")) ?: continue
            if ((soft || OPTION_WORDS.containsMatchIn(m.value)) && !chosen(e, t)) continue
            return m.value
        }
        return null
    }
}
