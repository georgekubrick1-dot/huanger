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

    /** 会落在验证页上、可能替用户完成验证的动作(点按键盘、打字、按键);返回、滑动不拦,好让 Agent 退出。 */
    private val BLOCKED_VERBS = setOf(Verb.Tap, Verb.TypeText, Verb.ClearText, Verb.PressKey, Verb.Interact)

    /** 付款语境:屏上有这些字才算付款相关(免得把登录密码、系统设置里的「指纹」当成付款验证)。 */
    private val PAY_CONTEXT = Regex("支付|付款|收银台|确认付|实付|应付|待付|钱包|零钱|余额|银行卡|花呗|云闪付|Pay|pay|[¥￥]\\s*\\d")

    /** 收银台 App:它们的密码键盘页常常防截屏、读不到字。 */
    private val PAY_APPS = setOf("com.eg.android.AlipayGphone", "com.unionpay", "com.android.bankabc", "com.chinamworld.main", "cmb.pb")

    /** 身份验证字样:支付密码、指纹、面容、短信验证码一类。 */
    private val AUTH_WORDS = Regex(
        "支付密码|请输入(支付)?密码|输入(6|六)位|交易密码|安全键盘|密码键盘|验证指纹|指纹(支付|验证|识别)|请(按压|验证)指纹|" +
            "面容|刷脸|人脸(验证|识别|支付)|Face ?ID|Touch ?ID|验证身份|身份验证|支付验证|安全验证|短信验证码|输入验证码|获取验证码",
    )

    /**
     * 这一屏是付款身份验证页时返回命中的字样(给模型和运行记录看),否则为 null。
     * 判据(任一):有密码框且在付款语境里;付款语境里出现身份验证字样;页面防截屏(收银台的密码键盘大多如此)且带付款字样。
     */
    fun detect(screen: ScreenSnapshot?): String? {
        screen ?: return null
        val texts = screen.elements.map { Hant.fold(it.name) } + screen.elements.mapNotNull { it.placeholder?.let(Hant::fold) }
        val all = texts.joinToString("\n")
        val payContext = PAY_CONTEXT.containsMatchIn(all)
        AUTH_WORDS.find(all)?.let { if (payContext) return it.value }
        if (payContext && screen.elements.any { it.secret }) return "密码框"
        if (screen.protected && (payContext || screen.packageName in PAY_APPS)) return "受保护的付款页"
        return null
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
        return detect(screen)
    }
}
