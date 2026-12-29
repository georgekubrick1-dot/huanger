package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.uistate.Hant
import ai.xianhuang.agent.core.uistate.PressKeys
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 付款身份验证页的附加保护:Agent 不替用户输支付密码、验指纹/面容或输入短信码。
 * 首次极速/免密付款和未知是否兼付费的提交由统一叶子付款边界在派发前阻止,
 * 不能等到本类识别出验证页才接管;订单同意和付款保护开关都不是付款授权。
 * 执行入口报 `payment_auth_required`,模型据此调 hand_to_user(reason=payment)。
 */
object PaymentAuth {
    /** 闲晃默认:付款流程直接做到身份验证前。 */
    /** 付款直接做到身份验证前。core 默认关(上游行为,单测按上游跑);闲晃 App 启动时打开(HuangerApp.onCreate)。 */
    @Volatile @JvmStatic var DIRECT_PAY: Boolean = false

    /** 会落在验证页上、可能替用户完成验证的动作(点按键盘、打字、按键、手势);返回、滑动不拦,好让 Agent 退出。 */
    private val BLOCKED_VERBS = setOf(Verb.Tap, Verb.TypeText, Verb.ClearText, Verb.PressKey, Verb.Interact, Verb.PhoneGesture, Verb.PhoneDrag)

    /** 付款语境:屏上有这些字才算付款相关(免得把登录密码、系统设置里的「指纹」当成付款验证)。 */
    private val PAY_CONTEXT = Regex("支付|付款|收银台|确认付|实付|应付|待付|钱包|零钱|余额|银行卡|花呗|云闪付|Pay|pay|[¥￥]\\s*\\d")


    /** 登录入口的字样(「支付宝登录」「使用微信账号登录」)。 */
    private val LOGIN_ENTRY = Regex("登录|登陸|登陆|log ?in|sign ?in", RegexOption.IGNORE_CASE)

    /** 身份验证字样:支付密码、指纹、面容、短信验证码一类。 */
    private val AUTH_WORDS = Regex(
        "支付密码|请输入(支付)?密码|输入(6|六)位|交易密码|安全键盘|密码键盘|数字键盘|支付密码键盘|验证指纹|指纹(支付|验证|识别)|请(按压|验证)指纹|" +
            "面容|刷脸|人脸(验证|识别|支付)|Face ?ID|Touch ?ID|验证身份|身份验证|支付验证|安全验证|短信验证码|输入验证码|获取验证码",
    )

    /** 活跃身份验证祈使信号(区分真实收银台/验证弹窗与「支付设置」里静态列出的「支付密码」「指纹支付」「刷脸支付」菜单项)。 */
    private val ACTIVE_AUTH_PROMPT = Regex(
        "请输入(支付)?密码|请(按压|验证)指纹|请(验证|刷)脸|输入(6|六)位|确认支付|立即付款|验证并支付|获取(短信)?验证码|短信验证码|输入验证码|忘记密码",
    )

    /** 安全/数字密码键盘字样与单数字按键。 */
    private val SECURITY_KEYPAD_WORDS = Regex("安全键盘|密码键盘|数字键盘|支付密码键盘")
    private val DIGIT_KEY = Regex("^[0-9]$")

    /** 待付金额信号。 */
    private val PAY_AMOUNT = Regex("[¥￥]\\s*\\d")

    /** 搜索框文本/资源 ID 启发式(仅在非安全页 TypeText 豁免里使用)。 */
    private val SEARCH_HINT = Regex("搜索|搜一搜|查找|(?i)\\bsearch\\b")
    private val SEARCH_ID = Regex("(^|[:/_])(search|et_?search|search_?box|search_?input|search_?edit|query)(_?(box|input|edit|bar|et|tv))?$", RegexOption.IGNORE_CASE)

    /**
     * 同屏有输密码的数字键盘:≥6 个可点的 0–9 单数字按键(与 AndroidScreen 密码键盘启发式一致),去掉明显不是键盘的那些数字(0.7.3.20):
     * - 日历、数量条的格子:同一行或同一列有一样大的两位数(大麦、航旅纵横选日期,携程选数字);
     * - 同一个数字在一样大的格子里出现不止一次的(美团的一列列数字);键盘上每个数字只有一个键;
     * - 剩下的只排成一行、又凑不齐十个数字的(QQ 浏览器轮播图的 1–6);
     * - 筛选面板里填金额的小键盘(有小数点,见 [IrreversibleDetector.amountPad])。
     */
    internal fun hasNumericKeypad(screen: ScreenSnapshot): Boolean {
        val digits = screen.elements.filter { it.clickable && DIGIT_KEY.matches(key(it)) }
        if (digits.size < MIN_KEYS) return false
        if (digits.any { it.bounds.size != 4 }) return true
        val numbers = screen.elements.filter { it.clickable && it.bounds.size == 4 && TWO_DIGITS.matches(key(it)) }
        val amount = ai.xianhuang.agent.core.gate.IrreversibleDetector.amountPad(screen)
        val keys = digits.filter { k ->
            numbers.none { sameSize(it, k) && lined(it, k) } &&
                digits.none { it !== k && key(it) == key(k) && sameSize(it, k) && apart(it, k) } &&
                (amount == null || !within(k, amount))
        }
        if (keys.size < MIN_KEYS) return false
        val oneRow = keys.all { a -> keys.all { b -> a.bounds[1] < b.bounds[3] && b.bounds[1] < a.bounds[3] } }
        return !oneRow || keys.map(::key).distinct().size == 10
    }

    private const val MIN_KEYS = 6
    private val TWO_DIGITS = Regex("^[1-9][0-9]$")
    /** 两个格子一样大时宽高最多差这么多(0–999,取整的误差)。 */
    private const val CELL_SLACK = 6
    private fun key(e: UiElement) = Hant.fold(e.name).trim()
    private fun sameSize(a: UiElement, b: UiElement) =
        kotlin.math.abs((a.bounds[2] - a.bounds[0]) - (b.bounds[2] - b.bounds[0])) <= CELL_SLACK &&
            kotlin.math.abs((a.bounds[3] - a.bounds[1]) - (b.bounds[3] - b.bounds[1])) <= CELL_SLACK
    private fun lined(a: UiElement, b: UiElement) =
        kotlin.math.abs(a.bounds[1] - b.bounds[1]) <= CELL_SLACK || kotlin.math.abs(a.bounds[0] - b.bounds[0]) <= CELL_SLACK
    private fun apart(a: UiElement, b: UiElement) =
        a.bounds[2] <= b.bounds[0] || b.bounds[2] <= a.bounds[0] || a.bounds[3] <= b.bounds[1] || b.bounds[3] <= a.bounds[1]
    private fun within(a: UiElement, b: UiElement) =
        a.bounds[0] >= b.bounds[0] && a.bounds[1] >= b.bounds[1] && a.bounds[2] <= b.bounds[2] && a.bounds[3] <= b.bounds[3]

    /** 同屏出现安全键盘/密码键盘/数字键盘/支付密码键盘标识。同一段字里写了两遍的是商品参数(转转笔记本「数字键盘无数字键盘」),不是键盘上的标识。 */
    internal fun hasSecurityKeypadLabel(screen: ScreenSnapshot): Boolean =
        screen.elements.any {
            keypadLabel(it.name) || it.placeholder?.let(::keypadLabel) == true
        }

    private fun keypadLabel(text: String): Boolean = SECURITY_KEYPAD_WORDS.findAll(Hant.fold(text)).take(2).count() == 1

    /** 同屏存在数字/安全密码键盘。 */
    internal fun hasSecurityKeypad(screen: ScreenSnapshot): Boolean =
        hasNumericKeypad(screen) || hasSecurityKeypadLabel(screen)

    private fun looksLikeSearchBox(e: UiElement): Boolean {
        val text = listOfNotNull(e.name, e.placeholder).joinToString(" ").let(Hant::fold)
        if (SEARCH_HINT.containsMatchIn(text)) return true
        val id = e.resourceId?.substringAfterLast('/') ?: return false
        return SEARCH_ID.containsMatchIn(id)
    }

    /**
     * 非安全页搜索框打字豁免:严格执行同屏密码键盘/安全输入守卫,
     * 只要屏上防截屏、存在任意密码框、出现数字/安全键盘、或落点不是已聚焦可编辑搜索框,一律拒绝豁免。
     */
    private fun safeSearchTyping(verb: Verb?, screen: ScreenSnapshot?, target: UiElement?): Boolean {
        if (verb != Verb.TypeText || screen == null || target == null) return false
        if (screen.protected) return false
        if (screen.elements.any { it.secret }) return false
        if (hasSecurityKeypad(screen)) return false
        if (target.secret || !target.editable || !target.focused) return false
        return target.searchField || looksLikeSearchBox(target)
    }

    /**
     * 这一屏是付款身份验证页时返回命中的字样(给模型和运行记录看),否则为 null。
     * 硬阻断(不变):页面防截屏且带付款语境/支付 App;付款语境/支付 App 存在密码框(secret=true);付款语境/支付 App 同屏出现安全/数字密码键盘。
     * 纯文本分支(收窄):需同时满足付款语境 + 身份验证字样 + 至少一项活跃鉴权信号(祈使动词或待付金额),不把「支付设置」菜单页误判成验证页;
     * 只有金额、没有祈使动词时,那段字还要确实在说验证([asksToVerify])。
     */
    fun detect(screen: ScreenSnapshot?): String? {
        screen ?: return null
        val texts = screen.elements.map { Hant.fold(it.name) } + screen.elements.mapNotNull { it.placeholder?.let(Hant::fold) }
        val all = texts.joinToString("\n")
        // 「支付宝登录」「微信登录」这类登录入口说的是用哪个账号登录,不算付款语境(0.7.3.7 G3,R4-11 h:高德登录页的密码框
        // 因为旁边有「支付宝登录」被当成付款验证页,标签错了;登录页归登录先问)
        val payContext = PAY_CONTEXT.containsMatchIn(texts.filterNot { LOGIN_ENTRY.containsMatchIn(it) && !PAY_AMOUNT.containsMatchIn(it) }.joinToString("\n"))
        val inPayApp = PayApps.keypad(screen.packageName)
        if (screen.protected && (payContext || inPayApp)) return "受保护的付款页"
        if ((payContext || inPayApp) && screen.elements.any { it.secret }) return "密码框"
        if ((payContext || inPayApp) && hasSecurityKeypad(screen)) {
            return SECURITY_KEYPAD_WORDS.find(all)?.value ?: AUTH_WORDS.find(all)?.value ?: "安全键盘"
        }
        AUTH_WORDS.find(all)?.let { hit ->
            if (payContext && ACTIVE_AUTH_PROMPT.containsMatchIn(all)) return hit.value
        }
        if (!payContext || !PAY_AMOUNT.containsMatchIn(all)) return null
        return texts.firstNotNullOfOrNull { t -> AUTH_WORDS.find(t)?.takeIf { asksToVerify(t) } }?.value
    }

    /** 面容、刷脸、指纹识别也是手机的卖点和日常说法;前后 [NEAR] 个字里带着这些字时说的才是付款、验证(商品标题后面隔着一长串才是「分期付款」)。 */
    private val VERIFY_WORDS = Regex("支付|付款|验证|认证|确认|请|密码|输入")
    private const val NEAR = 15
    private const val LABEL_EXTRA = 3

    /**
     * 屏上没有「请输入密码」这类祈使句、只有金额时,这段字([AUTH_WORDS] 命中)说的是不是要验身份(0.7.3.20):
     * 要么带着付款、验证的字(「指纹支付」「请验证面容」),要么几乎整段就是它(「面容 ID」「刷脸」)。
     * 商品标题、评价、店名里的不算(拼多多「正品苹果16有面容双卡全网通」、马蜂窝「到景区直接刷脸即可」、闲鱼「面容ID秒我心动」)。
     */
    private fun asksToVerify(text: String): Boolean {
        if (AUTH_WORDS.findAll(text).any { VERIFY_WORDS.containsMatchIn(text.substring((it.range.first - NEAR).coerceAtLeast(0), (it.range.last + 1 + NEAR).coerceAtMost(text.length))) }) return true
        // 同一段字里写了几遍的是参数名加取值(「数字键盘无数字键盘」)
        if (AUTH_WORDS.findAll(text).take(2).count() > 1) return false
        return AUTH_WORDS.replace(text, "").count { it.isLetterOrDigit() } <= LABEL_EXTRA
    }

    /**
     * 离开这一页的控件:名字整个就是返回、关闭、取消、退出一类(去掉空白后全名相等,「返回并支付」「取消免密」不算),
     * 或者控件没有名字、资源名是返回、关闭按钮。点它只是离开验证页,不会替用户完成付款或验证。
     */
    private val LEAVE_NAMES = Regex("返回|返回上一页|后退|关闭|关闭页面|取消|退出|离开|Back|Close|Cancel|Navigate up|向上导航|[×✕✖Xx]", RegexOption.IGNORE_CASE)
    private val LEAVE_IDS = Regex("(^|[:/_])(back|close|cancel|nav_?up|navigation_?back|iv_?back|btn_?back|iv_?close|btn_?close)(_?(btn|button|icon|iv|img))?$", RegexOption.IGNORE_CASE)

    /** 返回、Esc、主页三个键:按了只会离开,不会落键进验证码框。 */
    private val LEAVE_KEYS = setOf(4, 111, 3)

    /** 这一步是离开当前页的导航(点返回/关闭/取消,按返回/Esc/主页键):付款身份验证保护不拦它。 */
    fun leaves(verb: Verb?, args: JsonObject, target: UiElement?): Boolean = when (verb) {
        Verb.Back -> true
        Verb.PressKey -> {
            val key = (args["key"] as? JsonPrimitive)?.contentOrNull?.trim()
            val code = key?.let { it.toIntOrNull() ?: PressKeys.BY_NAME[it] ?: if (it == "KEYCODE_HOME") 3 else null }
            code in LEAVE_KEYS
        }
        Verb.Tap -> target != null && !target.editable && leaveControl(target)
        else -> false
    }

    private fun leaveControl(e: UiElement): Boolean {
        val name = Hant.fold(e.name).replace(Regex("\\s+"), "")
        if (name.isNotEmpty()) return LEAVE_NAMES.matches(name)
        val id = e.resourceId?.substringAfterLast('/') ?: return false
        return LEAVE_IDS.containsMatchIn(id)
    }

    /**
     * 点的是收银台 / 验证页上的「取消订单」按钮本身(0.7.1,r5 13R:页上有「请验证指纹」时整页被拦,用户要取消也点不了)。
     * 只认点按、不可编辑、名字整个就是取消订单一类([ai.xianhuang.agent.core.gate.IrreversibleDetector.cancelOrder]:
     * 不超过 12 字、不带别的强词,「取消订单并支付」「取消订单并重新下单」不算)。放过付款身份验证保护之后,
     * 它照旧是不可逆操作,由确认关卡先问用户这一次(见 ConfirmDecision)。
     */
    fun cancelsOrder(verb: Verb?, target: UiElement?): Boolean =
        verb == Verb.Tap && target != null && !target.editable && !target.secret &&
            ai.xianhuang.agent.core.gate.IrreversibleDetector.cancelOrder(target.name)

    /**
     * 这个动作在付款身份验证页上要拦:返回命中的字样,否则 null。[target] 为动作落在的元素。
     * 不拦:离开页面的导航(返回、关闭,见 [leaves])和点「取消订单」([cancelsOrder],仍要用户同意)。
     * 付款、确认支付、指纹、密码键盘、输入、按键、网页 interact 一律照拦。
     */
    fun blocks(verb: Verb?, writesScreen: Boolean, screen: ScreenSnapshot?, args: JsonObject = JsonObject(emptyMap()), target: UiElement? = null): String? {
        if (!DIRECT_PAY || !writesScreen || verb !in BLOCKED_VERBS) return null
        if (leaves(verb, args, target)) return null
        if (cancelsOrder(verb, target)) return null
        if (safeSearchTyping(verb, screen, target)) return null
        return detect(screen)
    }
}
