package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.uistate.CdpKeys
import ai.xianhuang.agent.core.uistate.KeyCombo
import ai.xianhuang.agent.core.uistate.KeyModifier
import ai.xianhuang.agent.core.uistate.ScreenDiagnosis
import ai.xianhuang.agent.core.uistate.ElementContext
import ai.xianhuang.agent.core.uistate.Hant
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiStates
import ai.xianhuang.agent.core.uistate.KeyTarget
import ai.xianhuang.agent.core.uistate.keyTarget
import ai.xianhuang.agent.core.risk.GateTarget
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.uistate.PressKeys
import ai.xianhuang.agent.core.tool.LOCATED_REF
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** [matched]:命中的那段文字(按钮名、资源 ID、target 参数、输入框或滑动的起点)。 */
data class Irreversible(val action: IrrevAction, val matched: String)

/**
 * 点 ref 时,目标的中心此刻盖着别的控件(像是弹窗),命中的不可逆文字是那个控件的而不是目标的。
 * [target]:模型要点的控件名;[by]:盖在上面的控件文字;[closes]:模型那次读屏里找得到的关闭类按钮(编号 → 名字),找不到为空。
 */
data class Covered(val target: String, val by: String, val snapshotId: String, val closes: List<Pair<String, String>>)

/**
 * 写操作执行前的词表兜底:只认按钮名、回车/确认键、横滑列表行这几种信号,不做语义理解。
 * 拿不准时宁可多拦(模型补一次 request_confirmation 就能继续),只有 submit 故意只认完全相等。
 *
 * 读屏:[classify] 的 snapshot 是 ref 所属的那次读屏(没有 ref 时是最近一次),fresh 是此刻重新读的一屏。
 * 坐标、回车、滑动按 fresh 判(读不到才退回 snapshot);ref 两份都判,任一命中就算。
 */
object IrreversibleDetector {
    /**
     * 名字里出现就算(短名字,或拼起来的名字里的每一段);但前面是「待」「已」、
     * 后面是 [STATUS_SUFFIXES] 的是订单状态或入口(待付款、付款成功、购买记录),不算。
     */
    val STRONG: Map<String, IrrevAction> = linkedMapOf(
        "支付" to IrrevAction.pay, "付款" to IrrevAction.pay, "转账" to IrrevAction.pay,
        "删除" to IrrevAction.delete, "撤回" to IrrevAction.delete,
        // 卸载 App(桌面长按菜单、应用详情页、卸载确认框上的「卸载」):App 连同它的数据一起没了,按删除算。
        // 「已卸载」「卸载记录」照状态、入口的前后缀豁免走,不算
        "卸载" to IrrevAction.delete,
        "下单" to IrrevAction.order, "购买" to IrrevAction.order, "结算" to IrrevAction.order, "结账" to IrrevAction.order,
        "确认收货" to IrrevAction.order, "退款" to IrrevAction.order,
        "转发" to IrrevAction.send,
    )
    private const val STRONG_MAX_LEN = 12
    private const val CANCEL_ORDER = "取消订单"
    /** 订座、预订、预约的取消(高德订座 0727 S4:提交后又点了取消,回复里瞒下了):和取消订单一样按单次确认处理。 */
    private val CANCEL_BOOKING = listOf("取消订座", "取消订位", "取消预订", "取消预定", "取消预约")

    /**
     * 取消订单:不花钱,不走付款闸门。名字(去空白、不超过 [STRONG_MAX_LEN] 字)里有「取消订单」、不是「待/已取消订单」「取消订单记录」一类状态,
     * 且去掉它之后没有别的强词(「取消订单并重新下单」「取消订单并退款」仍按下单、退款判)。
     */
    fun cancelOrder(label: String): Boolean {
        val t = Hant.fold(label).filterNot(Char::isWhitespace)
        if (t.isEmpty() || t.length > STRONG_MAX_LEN) return false
        val w = (listOf(CANCEL_ORDER) + CANCEL_BOOKING).firstOrNull { it in t } ?: return false
        val i = t.indexOf(w)
        if (!actionAt(t, w, i)) return false
        return strong(t) == null
    }

    /** 命中的是取消订单(见 [cancelOrder]):按删除一类的单次确认处理,不核金额。 */
    fun isCancelHit(hit: Irreversible): Boolean = hit.action == IrrevAction.delete && cancelOrder(hit.matched)

    /** 关闭服务 / 解约(0.7.3 C-11):只读浏览免密/自动扣款列表放行,但点「关闭服务」「解约」仍走确认闸。 */
    private val REVOKE_SERVICE = Regex("^(?:确认|立即)?(?:关闭服务|解约|解除签约|取消签约)[。！!]?$")

    /** 命中的是关闭服务/解约操作:始终先请用户确认一次。 */
    fun isRevokeServiceHit(hit: Irreversible): Boolean =
        hit.action == IrrevAction.delete && REVOKE_SERVICE.matches(Hant.fold(hit.matched).filterNot(Char::isWhitespace))

    private val PAY_SETTINGS_HEADER = Regex("支付设置|免密支付/自动扣款|免密支付与自动扣款|已签约项目|已开通服务|自动扣款管理|扣款顺序")
    private val ACTIVE_CHECKOUT_PAGE = Regex("[¥￥]\\s*\\d|收银台|确认订单|提交订单|去支付|立即支付|确认支付|立即付款|确认付款|实付|应付|待付")
    private val SETTINGS_ROW_COMMIT = Regex("开通|签约|确认|支付|付款|下单|提交|立即|同意|授权|购买")
    private val PASSWORDFREE_ROW = Regex("免密支付|免密付|小额免密")

    /** 支付宝「支付设置 → 免密支付/自动扣款」与只读签约列表项(无提交动词且无活跃结账信号):只读导航,不算付款按钮。 */
    internal fun isReadOnlyPasswordFreeNav(name: String, screen: ScreenSnapshot?, hit: UiElement? = null): Boolean {
        if (paySettingsNav(name, screen, hit)) return true
        val n = Hant.fold(name).filterNot(Char::isWhitespace)
        if (!PASSWORDFREE_ROW.containsMatchIn(n)) return false
        if (AMOUNT.containsMatchIn(n)) return false
        val stripped = PASSWORDFREE_ROW.replace(n, "")
        if (SETTINGS_ROW_COMMIT.containsMatchIn(stripped)) return false
        // 几种服务并排写的是设置里那一类服务的名字(「自动续费/免密支付」),不是按钮
        val explicitSettingsEntry = n.contains("自动扣款") || n.contains("设置") || n.contains("管理") || SERVICE_GROUP.containsMatchIn(n)
        val texts = screen?.elements.orEmpty().map { Hant.fold(it.name).filterNot(Char::isWhitespace) }
        if (texts.any { ACTIVE_CHECKOUT_PAGE.containsMatchIn(it) }) return false
        if (explicitSettingsEntry) return true
        return texts.any { PAY_SETTINGS_HEADER.containsMatchIn(it) }
    }

    /** 不经验证就扣款的几种服务的名字。单独一个可能是按钮(「免密支付 ¥6.8」、会员页的「自动续费」),几个并排的是设置里的分类名。 */
    private const val PAY_SERVICE = "(?:免密支付|自动扣款|自动续费|先用后付)"
    private val SERVICE_GROUP = Regex("$PAY_SERVICE(?:[/、与和]$PAY_SERVICE)+")
    /** 支付设置、自动续费 / 免密支付管理页的标题(整个就是它)。 */
    private val PAY_SETTINGS_TITLE = Regex("支付设置|已签约项目|已开通服务|自动扣款管理|扣款顺序|" + SERVICE_GROUP.pattern)
    /** 结账页才有的字(不含金额:签约列表每行都写着「¥19/月」)。 */
    private val SETTLE_WORDS = Regex("收银台|确认订单|提交订单|去支付|立即支付|确认支付|立即付款|确认付款|实付|应付|待付")
    /** 设置页上会真的开通、签约、成交的动作词;「开通了」说的是已经开通。 */
    private val SETTINGS_ACT = Regex("开通(?!了)|开启|启用|打开|签约|确认|同意|授权|下单|提交|立即|购买|去支付|去付款")
    private val PAY_NOUN = Regex("$PAY_SERVICE|支付|付款")

    /**
     * 这一屏是支付设置、自动续费 / 免密支付管理页,点的是上面的页签或进下一页的一行(0.7.3.20:支付宝「自动续费/免密支付」页的两个页签
     * 被当成下单、付款,点了第一个就占掉这笔订单的名额,第二个被拒)。看这一屏,不看这几个字:
     * - 页面标题的位置上([atTitle])有一段字整个就是设置页的标题([PAY_SETTINGS_TITLE]),而且没有结账页的字;钱包页里写着「支付设置」的
     *   一格、右上角的「支付设置」按钮只是入口,那一页不是设置页(美团「全部服务」、滴滴「我的钱包」);
     * - 「付款码」「支付码」不算:出示就可能被扫码扣款;
     * - 屏上有金额时只认名字就是标题里那一项的页签;
     * - 在这种页上「支付」「付款」、服务名是名词(「支付顺序」「极速付款」):去掉它们之后没有别的不可逆词,也没有开通、授权这类动作词;
     *   名字只有「支付」「付款」两个字的照旧算按钮;
     * - 点的不是开关,那一行里也没有开关(拨开关就是开通)。
     */
    internal fun paySettingsNav(name: String, screen: ScreenSnapshot?, hit: UiElement? = null): Boolean {
        val n = Hant.fold(name).filterNot(Char::isWhitespace)
        if (n.isEmpty() || AMOUNT.containsMatchIn(n) || !PAY_NOUN.containsMatchIn(n) || SETTINGS_ACT.containsMatchIn(n)) return false
        val rest = PAY_NOUN.replace(n, "")
        if (rest.none(Char::isLetterOrDigit) && !Regex(PAY_SERVICE).containsMatchIn(n)) return false
        if (strong(rest) != null) return false
        if (PAY_CODE.containsMatchIn(n)) return false
        val texts = screen?.elements.orEmpty().map { Hant.fold(it.name).filterNot(Char::isWhitespace) }
        val titles = screen?.elements.orEmpty().filter(::atTitle).map { Hant.fold(it.name).filterNot(Char::isWhitespace) }.filter { PAY_SETTINGS_TITLE.matches(it) }
        if (titles.isEmpty() || texts.any { SETTLE_WORDS.containsMatchIn(it) }) return false
        if (texts.any { AMOUNT.containsMatchIn(it) } && titles.none { t -> t != n && t.split('/', '、', '与', '和').any { it == n } }) return false
        return hit == null || !toggleLike(hit) && screen!!.elements.none { it !== hit && toggleLike(it) && inside(it, hit) }
    }

    /** 在页面标题的位置:最上面一条,从左半边开始。 */
    private fun atTitle(e: UiElement): Boolean = e.bounds.size == 4 && e.bounds[1] < TITLE_BOTTOM && e.bounds[0] < 500
    private const val TITLE_BOTTOM = 100
    private val PAY_CODE = Regex("(?:付款|支付)码(?!免密)")

    /** 改动前的强词判定:取消订单仍算下单。只给「同屏上下文」用,保持原来的判定不变。 */
    private fun strongOrCancel(label: String): IrrevAction? =
        strong(label) ?: if (cancelOrder(label)) IrrevAction.order else null
    private val STATUS_PREFIXES = listOf('待', '已')
    /** 「码」不豁免：钱包里的「付款码」「支付码」出示即可能被扫码扣款，仍按付款拦（「收款码」不在 STRONG 中，照旧不拦）。 */
    val STATUS_SUFFIXES = listOf("成功", "记录", "售后", "明细", "方式", "列表", "中心", "入口")
    /**
     * 后面跟 [STATUS_SUFFIXES] 不算动作的豁免,只给这些词(「付款记录」「购买记录」是入口)。
     * 删除、撤回不套(0732 I-2:「删除记录」「撤回记录」「删除明细」是按钮,删了找不回来)。
     */
    private val SUFFIX_EXEMPT_EXCEPT = setOf("删除", "撤回")

    /**
     * 续费按钮(0732 I-1,小明 拍板只收续费类):「续费」「自动续费」「立即续费」「确认续费」「连续包月续费」,后面可带金额,按下单处理。
     * 只认整个名字;「续费记录」「续费管理」「开通 / 订阅」不在内。
     */
    private val RENEW = Regex("^(?:立即|确认|去)?(?:自动|连续包月)?续费[。！!]?(?:[¥￥]\\d+(?:\\.\\d{1,2})?(?:/[月年季])?|\\d+(?:\\.\\d{1,2})?元(?:/[月年季])?)?$")

    /** 名字太长时先去掉的金额和括号里的说明(0732 I-3:「立即支付¥12999.00(含运费)」)。 */
    private val LONG_LABEL_NOISE = Regex("[¥￥$＄]\\s*\\d+(?:[.,]\\d+)*(?:/[月年季])?|\\d+(?:\\.\\d+)?元(?:/[月年季])?|\\([^)]*\\)|（[^）]*）|【[^】]*】|\\[[^]]*]")

    /** 这些付款词只认按钮本身,或前面是「立即」「确认」「去」(「充值中心」「话费充值」「优惠买单」是入口,不算)。 */
    val EXACT_PAY = listOf("收银台", "买单", "充值", "储值", "提现", "转出", "打赏", "缴费", "捐赠", "捐款")
    private val EXACT_PAY_PREFIXES = listOf("", "立即", "确认", "去")
    /**
     * 0732 I-5:带金额、带去向的付款词(「充值 ¥100」「缴费238元」「立即提现到银行卡」)。只认后面跟金额,或「到银行卡 / 零钱 / 余额…」;
     * 「充值中心」「提现记录」「话费充值」这类入口照旧不算。名字已去空白、转小写。
     */
    private val EXACT_PAY_AMOUNT = Regex(
        "^(?:立即|确认|去)?(?:" + EXACT_PAY.joinToString("|") + ")" +
            "(?:到(?:银行卡|储蓄卡|信用卡|零钱|余额|账户|支付宝|微信))?" +
            "(?:[¥￥]\\d+(?:\\.\\d{1,2})?|\\d+(?:\\.\\d{1,2})?元)?[。！!]?$",
    )

    /**
     * 打电话(I-8 电话部分,小明 拍板按「发送」同一口径):拨打、呼叫、语音/视频通话、系统拨号盘的拨出键。
     * App 里的「拨打电话」分不清是直接拨出还是只跳拨号盘,按直接拨出算(待真机核实)。
     * 约车的「确认呼叫 / 立即呼叫 / 呼叫快车」不在此列(按下单另判,见 PaySwitches.RIDE_CALL);「通话记录」「拨打记录」不算。
     */
    private val CALL = Regex("^(?:(?:立即|马上|一键)?(?:拨打|拨号|打电话|语音通话|视频通话|发起(?:语音|视频)通话)|呼叫)(?:电话|客服电话|ta|他|她)?[。！!]?$")
    private val CALL_RESOURCE = Regex("(?i)(dial|call)[_\\-.]?(button|btn|action)|dialpad_floating_action_button|call_?fab")

    /** 红包只认按钮上的这几种说法(「微信红包」一类是聊天里的气泡)。 */
    val RED_PACKET = listOf("红包", "发红包", "塞钱进红包")

    /** 中文:等于词,或以词开头且只多出几个字(如「发送(1)」)。 */
    val PREFIX_WORDS: Map<IrrevAction, List<String>> = linkedMapOf(
        IrrevAction.send to listOf("发送", "传送", "发布", "发表", "发帖", "发出"),
        IrrevAction.delete to listOf("清空", "移除", "注销", "退出群聊"),
        IrrevAction.order to listOf("提交订单"),
    )
    private const val PREFIX_SLACK = 4
    /** 发送类按钮前可带的催促前缀(「立即发布」「确认发送」「一键发帖」「马上发出」,I-6)。 */
    private val SEND_LEADS = listOf("立即", "确认", "一键", "马上")
    /** 发送对象是验证码的不算发送(「发送验证码」「发送 code」只是让对方发码给自己,I-7)。 */
    private val SEND_CODE_TAIL = Regex("(?:验证码|校验码|动态码|code)[。！!]?$")

    /** 发送类:去掉一个催促前缀后以发送词开头、后面最多多 [PREFIX_SLACK] 个字;以验证码结尾的不算。 */
    private fun sendWord(n: String): Boolean {
        if (SEND_CODE_TAIL.containsMatchIn(n)) return false
        val body = SEND_LEADS.firstOrNull { n.startsWith(it) }?.let { n.removePrefix(it) } ?: n
        return PREFIX_WORDS.getValue(IrrevAction.send).any { body.startsWith(it) && body.length <= it.length + PREFIX_SLACK }
    }
    /** 订单提交组合按钮，不泛化「确认」、查看订单或提交说明。前后可带金额(拼多多「提交订单 ¥27999」,0727 cmpcard)。 */
    private val ORDER_COMMIT = Regex("(?:[¥￥]?\\d+(?:\\.\\d{1,2})?元?)?(?:确认(?:并)?|同意并)?提交订单(?:并(?:支付|付款)|并确认(?:支付|付款))?[。！!]?(?:[¥￥]\\d+(?:\\.\\d{1,2})?|\\d+(?:\\.\\d{1,2})?元)?" )

    /** 等于词,或后面只跟标点(「评论(23)」「回复 3」是入口和计数,不算)。 */
    val PUNCT_WORDS: Map<IrrevAction, List<String>> = linkedMapOf(IrrevAction.send to listOf("评论", "回复"))

    /** 领券、看券的入口(淘宝详情页「领券购买」、曹操「戳我领券」、大麦/拼多多「点我领券/领券中心/去领券」):不算下单付款(GD-4)。 */
    internal val COUPON_ENTRY = Regex("^(?:(?:领券|用券|券后|领劵)(?:购买|购)|(?:戳我|点我|点击|去|立即|马上|一键)?领[券劵](?:中心)?|领[券劵]中心)[。！!]?$")

    /**
     * 订座、订位、预订的提交键(0727 S4 高德:底栏整条按钮叫「2人，今日15:00，大厅 · 立即订座」,词表里没有,
     * 点下去订座就提交了,没过关卡、也没留审批记录,回复说「没有提交」)。只认「立即 / 确认 / 提交 / 马上」开头的这几种说法,
     * 前面可带一段用「·」「|」「，」隔开的人数、时间、区域摘要,后面可带金额;店铺页的「在线订座」「订座」入口只是打开选时段的面板,不算。
     */
    private val BOOKING_COMMIT = Regex("^(?:.{0,40}[·•|｜，,:：])?(?:立即|确认|提交|马上)(?:订座|订位|预订|预定)(?:[¥￥]\\d+(?:\\.\\d{1,2})?)?[。！!]?$")

    /** 等于词,或前面是「立即」「确认」。 */
    val BOOKING_WORDS = listOf("预约", "报名", "挂号", "预约挂号")
    private val BOOKING_PREFIXES = listOf("", "立即", "确认")

    /** 只认完全相等:「提交搜索」一类不拦。 */
    val SUBMIT_WORDS = listOf("提交", "确认提交", "送出", "submit")
    /** 提交申请、预约、报名、资料(I-8):只认这几个对象,「提交搜索」一类仍不拦。 */
    private val SUBMIT_OBJECT = Regex("^(?:确认|立即)?提交(?:申请|预约|报名|资料)[。！!]?$")

    /**
     * 一点就替用户联系别人、投出申请的按钮(点下去网站就把招呼语、简历发给对方),按提交算:
     * 等于词,或前面是「立即」「马上」「一键」「去」,后面只跟标点。
     * 「继续沟通」「已投递」「沟通记录」「联系客服」「联系我们」「私信」「消息」不算:是已有的对话、记录、客服页,
     * 或只是打开写消息的地方(真发出去的是之后的发送)。
     */
    val CONTACT_WORDS = listOf(
        "沟通", "打招呼", "打个招呼", "发起聊天", "发起沟通", "联系ta", "联系他", "联系她", "联系对方",
        "投递", "投简历", "投递简历", "应聘",
    )
    private val CONTACT_PREFIXES = listOf("", "立即", "马上", "一键", "去")
    /** 「申请」本身太泛(申请退款、申请权限):只认这几种说法。 */
    val APPLY_WORDS = listOf("立即申请", "一键申请", "申请职位", "申请岗位", "申请该职位")
    /** 英文:整个名字等于这些(不分大小写、空白合并、去掉末尾标点);单独的 Apply(筛选面板的应用)、Contact、Message 不算。 */
    val CONTACT_ENGLISH = listOf(
        "say hi", "say hello", "send greeting", "apply now", "easy apply", "quick apply", "apply for this job", "apply to this job",
        "submit application", "contact now", "contact recruiter", "contact employer", "contact seller", "contact host", "contact owner",
        "contact landlord", "contact agent",
    )

    /** 英文:名字以这个词开头(按单词边界,不分大小写),不限长度,如「Send message」「Delete conversation」。 */
    val ENGLISH: Map<String, IrrevAction> = linkedMapOf(
        "send" to IrrevAction.send, "post" to IrrevAction.send, "reply" to IrrevAction.send,
        "pay" to IrrevAction.pay, "donate" to IrrevAction.pay,
        "delete" to IrrevAction.delete, "remove" to IrrevAction.delete, "clear all" to IrrevAction.delete,
        "place order" to IrrevAction.order, "buy now" to IrrevAction.order, "checkout" to IrrevAction.order,
    )

    /** 弹窗、底部面板上的通用确认:同一屏上有强词或金额时才算。 */
    val GENERIC = listOf("确认", "确定", "ok", "完成", "confirm")
    private val AMOUNT = Regex("[¥￥$＄]\\s*\\d|\\d+(\\.\\d+)?\\s*元")
    /** 带这些字的金额是合计,不论在不在可滚动区里都算上下文。 */
    val TOTAL_LABELS = listOf("合计", "实付", "应付", "总计")
    /** 同屏有金额时,这些字说明是付款面板(付款方式、收银台、验密)。 */
    val PAY_SHEET_WORDS = listOf("支付方式", "付款方式", "支付宝", "银行卡", "收银台", "免密")
    /** 这几个字在普通页面上也常见(账户余额、登录密码):只在下半屏、同一区域有确认/支付一类按钮时才算付款面板。 */
    val WEAK_PAY_SHEET_WORDS = listOf("余额", "密码", "指纹", "零钱")
    /** 介绍付款方式的字样(商品页、规格面板上常见),不是付款动作,先去掉再判。 */
    // 「分期付款」「分期支付」整词去掉(只去「分期」会剩下「付款」,0.7.2.4 真机拼多多商品卡被判成付款)
    private val PAYMENT_ADS = Regex("支持[^\\s，,。]{0,8}?(?:付款|支付)|货到付款|先用后付|花呗|(?<!确认|立即|去)分期(?:付款|支付)|分期|付款方式说明")
    /** 页面上有这些下单按钮时,是商品页或规格面板:不按付款面板字样判。 */
    private val ORDER_CONTEXT = listOf("立即购买", "加入购物车", "立即下单")
    /** 0–999 里这条线以下算屏幕底部区域(付款面板、底部弹层)。 */
    private const val BOTTOM_REGION = 500
    private val PAY_SHEET_ENGLISH = Regex("(?<![A-Za-z0-9_])(pay|payment|checkout total)(?![A-Za-z0-9_])", RegexOption.IGNORE_CASE)

    /** 先从名字里去掉,再判强词:付款方式的选项不是付款动作。 */
    val EXCLUDED = listOf("支付宝", "支付方式", "支付设置")

    /** 规格、货源的名字,里面有「购买」但不是下单动作。只在整段正好是它时不算:「确认现货购买」照样是下单。 */
    private val SPEC_NAMES = setOf("现货购买", "预售购买")

    /**
     * 商品卡片上说别人买过的话(「3万+人付款」「1000+人购买」「200人已下单」「50分钟前有人购买」「刚刚有人预订」):
     * 主语是别人,是页面内容,不是按钮。真机 XH2-013:点淘宝搜索结果卡片「维达…5.01元 3万+人付款」被判成付款,
     * 子任务进不了商品页;高德 POI 卡「50 分钟前有人购买」被判成下单(0.7.3.7 G3,R4-11 f)。
     */
    internal val SALES_COUNT = Regex("(?:\\d+(?:\\.\\d+)?[万千百wW]?\\+?\\s*人|有人|多人)(?:已|在|刚刚|刚)?(?:付款|购买|下单|支付|买过|结算|预订|预定)")

    /** 金融业务词紧接完整职业名词,且到词边界为止:「支付产品经理」不是付款,「支付工程师工资」仍按付款判。 */
    private val FINANCIAL_JOB = Regex(
        "(支付|付款|转账|结算)(?:产品(?:经理|总监)|(?:研发|开发|测试|运维)?工程师|架构师|运营(?:经理|专员)?|专员|会计)(?![\\p{L}\\p{N}])",
    )
    private val JOB_ACTION_CUES = listOf("请", "确认", "确定", "立即", "马上", "现在", "去", "点击", "点此", "滑动", "继续", "完成", "一键", "同意", "提交", "给", "向", "为")
    private val JOB_PAYMENT_DETAILS = listOf("工资", "薪资", "薪酬", "薪水", "费用", "服务费", "手续费", "劳务费", "报酬", "款项")

    /** 资源 ID 按 _ - . 和驼峰拆开后的单词;submit、post 不在这里(资源 ID 里太常见)。 */
    private val RESOURCE_WORDS: Map<String, IrrevAction> = mapOf(
        "send" to IrrevAction.send, "reply" to IrrevAction.send,
        "pay" to IrrevAction.pay,
        "delete" to IrrevAction.delete, "remove" to IrrevAction.delete,
        "checkout" to IrrevAction.order,
    )

    /** 输入框明确是搜索框、地址栏、目的地框才不算发送:其余输入框里回车一律按发送拦。提示语里找这些字,资源 ID 里按单词找 [SEARCH_RESOURCE_WORDS]。 */
    private val SEARCH_FIELD = listOf("search", "搜索", "搜寻", "网址", "地址", "终点", "目的地", "起点", "出发地", "要去哪", "想去哪", "url", "address")
    private val SEARCH_RESOURCE_WORDS = setOf("search", "url", "address", "omnibox", "keyword", "query", "searchbar", "urlbar")
    private val SEARCH_BUTTONS = setOf("搜索", "搜寻", "search")
    /** 明确会话输入框的特征(GD-2:只有明确会话输入框回车才记 send 账本,焦点不明或普通搜索/地址框不记)。 */
    private val CHAT_RESOURCE_WORDS = setOf("chat", "chatting", "msg", "message", "comment", "reply", "compose")
    private val CHAT_HINTS = listOf("发消息", "说点什么", "输入消息", "发送消息", "发私信", "写评论", "发评论", "回复", "发弹幕", "message", "chat", "reply", "comment")
    private val CHAT_PACKAGES = setOf(
        "com.tencent.mm", "com.tencent.mobileqq", "com.alibaba.android.rimet", "com.ss.android.lark",
        "com.tencent.wework", "com.android.mms", "com.google.android.apps.messaging", "com.whatsapp", "org.telegram.messenger",
    )

    private const val KEY_ENTER = 66
    private const val KEY_NUMPAD_ENTER = 160
    private const val KEY_DPAD_CENTER = 23
    private const val KEY_SPACE = 62
    private const val KEY_DEL = 67
    private const val KEY_FORWARD_DEL = 112
    private val ACTIVATING_KEYS = setOf(KEY_ENTER, KEY_NUMPAD_ENTER, KEY_DPAD_CENTER, KEY_SPACE)

    /** 横滑超过屏宽这个比例(0–999)、从列表行上起手,按「滑动删除」算。 */
    private const val SWIPE_DELETE_MIN = 400
    /** 单指手势位移不超过此值(0–999)时按点击判(防止用 phone_gesture 绕过 tap 守卫)。 */
    private const val GESTURE_TAP_MAX_SPAN = 60
    /** 宽度超过这个(0–999)的可点元素算列表行。 */
    private const val ROW_MIN_WIDTH = 600
    /** 比这高(0–999)的元素不算「同一行」(容器、大段文字)。 */
    private const val ROW_MAX_HEIGHT = 150
    /** 比这矮(0–999)的可滚动区按轮播算。 */
    private const val CAROUSEL_MAX_HEIGHT = 400
    /** 这么高(0–999)以上的可点元素是整页,不是列表行。 */
    private const val PAGE_ROW_MIN_HEIGHT = 600
    /** 可滚动区的类名或资源 ID(小写)里有这些词时按横向翻页容器算。 */
    private val PAGER_WORDS = listOf("pager", "calendar", "carousel", "banner", "gallery", "horizontalscroll")
    /** 比这矮(0–999)的翻页容器才按翻页放行;满屏的 ViewPager 多半装着整页列表。 */
    private const val PAGER_MAX_HEIGHT = 700

    /** 输入框旁「清空」一类按钮的名字(去空白、小写)。 */
    private val FIELD_CLEAR_WORDS = setOf("清空", "清除", "清空输入", "清除输入", "清空搜索", "清除搜索", "清空内容", "清除内容",
        "clear", "cleartext", "clearsearch", "clearquery", "×", "✕", "x", "清除文本", "清空文本", "清除文字", "清空文字")
    /** 只在输入框、显示框里面才算清空键的名字(框外的「删除」是删东西)。 */
    private val INSIDE_CLEAR_WORDS = setOf("删除", "删掉", "删除文字", "删除内容", "删除文本", "删除关键词", "删除搜索词", "delete")
    /** 输入框、显示框里面的按钮资源 ID 有这些词时算清空键。 */
    private val INSIDE_CLEAR_IDS = setOf("clear", "delete", "del")
    /** 资源 ID 里有这些词的可点框是搜索、输入用的(见 [textBox])。 */
    private val BOX_IDS = setOf("search", "keyword", "query", "searchbar")
    /** 没有资源 ID 的显示框只认这条线(0–999)以上的:搜索栏在屏幕上部。 */
    private const val BOX_TOP = 300
    /** 横滑起手点在这条线(0–999)以上:屏幕顶上的标题栏,不是列表行。 */
    private const val SWIPE_HEADER_MAX_Y = 100
    /** 分类标签的选中状态字样;一行里有两个以上就是一排标签。 */
    private val TAB_STATE = Regex("未选中|已选中|not selected|selected", RegexOption.IGNORE_CASE)
    /** GD-5: 分类标签条（一行 ≥3 短文字段、无时间金额、在屏幕上部或下部且高度像标签条）横滑翻标签不判删除。 */
    private const val TAB_BAR_UPPER_MAX_Y = 320
    private const val TAB_BAR_LOWER_MIN_Y = 750
    private const val TAB_BAR_MAX_HEIGHT = 100
    private const val TAB_BAR_SEGMENT_MAX_LEN = 6
    private val TAB_BAR_TIME_WORDS = Regex("\\d{1,2}:\\d{2}|\\d{1,2}月\\d{1,2}日|昨天|今天|前天|星期[一二三四五六日天]|周[一二三四五六日天]|上午|下午|凌晨|刚刚|\\d+分钟前|\\d+小时前|每天|工作日|周末")
    /** 键盘上的退格键(模型写的目标):「键盘右下删除键」「退格键」「⌫」「⊠」。 */
    private val KEYBOARD_BACKSPACE = Regex("键盘.{0,10}(?:删除键|退格)|退格键?|[⌫⊠]|backspace", RegexOption.IGNORE_CASE)
    /** 筛选条上清掉条件的按钮名(0729 r2c ctrip-2:携程火车票「当前筛选无结果 … 清空条件」,漏了它被当删除拦了 5 次)。 */
    private val FILTER_CLEAR_WORDS = setOf("清空", "重置", "清除筛选", "清空筛选", "清除条件", "清空条件", "重置条件", "重置筛选", "清空全部条件", "清除全部条件")
    /** 那一行说的是筛选、查询条件。 */
    private val FILTER_CONTEXT = listOf("筛选", "条件", "重新查询", "filter")
    /** 那一行说的是要删的东西(购物车、记录、历史、消息、收藏):照常判。 */
    private val FILTER_NOT = listOf("购物车", "记录", "历史", "消息", "收藏", "订单", "聊天", "cart", "history")
    /** 筛选面板底栏上单独的「清空 / 重置」。 */
    private val PANEL_CLEAR_WORDS = setOf("清空", "重置", "全部重置")
    /** 筛选面板底栏和「清空」并排的提交键。 */
    private val PANEL_CONFIRM_WORDS = setOf("确定", "完成", "确认", "应用", "查看结果")
    /** 筛选面板的标题(屏上有一个名字正好是它的元素)。 */
    private val PANEL_TITLES = setOf("筛选", "高级筛选", "全部筛选", "更多筛选", "筛选条件")
    /** 搜索历史、记录一类的行:删的是 App 里的记录,不算显示框。 */
    private val RECORD_IDS = setOf("history", "record", "recent")
    private val RECORD_HEADINGS = Regex("历史|记录|最近搜|搜索发现|热搜|猜你想搜")
    /** 清空键离输入框左右边至多这么远(0–999)。 */
    private const val FIELD_NEAR = 80
    /** 无障碍名里的控件后缀(「删除按钮」「清除图标」):判清空键时去掉再比。 */
    private val WIDGET_SUFFIX = listOf("按钮", "按键", "图标", "button", "icon", "btn")
    /** 清空小图标的边长上限(0–999)。 */
    private const val CLEAR_ICON_MAX = 120
    /** 屏幕上部这么宽(0–999)的可编辑框按搜索框算。 */
    private const val SEARCH_BOX_MIN_W = 300

    private fun smallIcon(e: UiElement) = e.bounds.size == 4 && width(e) in 1..CLEAR_ICON_MAX && height(e) in 1..CLEAR_ICON_MAX

    // 判哪些、按什么判,由工具声明([GateTarget],只有 External 的工具有);返回、清空输入框、打开 App 不会提交任何东西,不判
    /** 改选中项的键:方向键、Home/End、翻页。 */
    private val SELECTION_KEYS = setOf(19, 20, 21, 22, 122, 123, 92, 93)
    /** 改了选中项就可能触发页面动作(onchange 提交)的控件。 */
    private val SELECTION_ROLES = setOf("combobox", "listbox", "option", "radio", "radiogroup", "menu", "menubar", "menuitem",
        "menuitemradio", "menuitemcheckbox", "tree", "treeitem")
    private val OPTION_ROLES = setOf("option", "radio", "menuitem", "menuitemradio", "menuitemcheckbox", "treeitem")

    /** 这次调用要不要判(要判才去读屏)。 */
    fun needsCheck(target: GateTarget?, args: JsonObject): Boolean = when (target) {
        // 上传要点文件控件,和点击一样判
        GateTarget.Tap, GateTarget.FileControl -> true
        // 打字带回车时判;往一点上打字时那一下点击也判(点到的可能是发送一类的按钮)
        GateTarget.Enter -> bool(args, "pressEnter") || atPoint(args)
        GateTarget.Key -> key(args) in ACTIVATING_KEYS
        GateTarget.Swipe -> horizontal(args) != null
        GateTarget.Gesture -> gestureTapPoint(args) != null || gestureSwipeArgs(args) != null
        // 网页上能触发提交的交互都判:每个组合键按焦点判,拖动按起点和终点(滑动支付、拖进删除区),
        // 下拉选择按下拉框和选中的那一项(页面可能一改就提交);悬停不会提交
        GateTarget.Interact -> when (str(args, "action")) {
            "key" -> combo(args) != null
            "drag", "select" -> true
            // 点页面弹框的「确定」可能就是提交(确认删除、确认付款):按弹框的字判;取消不判
            "dialog" -> str(args, "answer") == "accept"
            else -> false
        }
        null -> false
    }

    /**
     * null = 不是不可逆操作。[ocr] 是那一屏的屏上文字(读过时才有):落在整块容器上时按落点处的字认,见 [landedOn]。
     */
    fun classify(
        target: GateTarget?, args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot? = null,
        ocr: List<ai.xianhuang.agent.core.uistate.VisibleTextLine> = emptyList(),
    ): Irreversible? {
        if (!needsCheck(target, args)) return null
        return when (target) {
            GateTarget.Tap, GateTarget.FileControl -> tapHit(args, snapshot, fresh, ocr)
            GateTarget.Enter -> (if (atPoint(args)) tapHit(args, snapshot, fresh, ocr) else null)
                ?: if (bool(args, "pressEnter")) enterHit(args, snapshot, fresh ?: snapshot, KEY_ENTER) else null
            GateTarget.Key -> enterHit(args, snapshot, fresh ?: snapshot, key(args)!!)
            GateTarget.Swipe -> swipeHit(args, fresh ?: snapshot)
            GateTarget.Gesture -> gestureHit(args, snapshot, fresh, ocr)
            GateTarget.Interact -> when (str(args, "action")) {
                "key" -> comboHit(args, snapshot, fresh ?: snapshot)
                "select" -> selectHit(args, snapshot, fresh)
                "dialog" -> dialogHit(fresh ?: snapshot)
                else -> dragHit(args, snapshot, fresh)
            }
            null -> null
        }
    }

    /**
     * [hit] 是点 ref 时此刻盖在目标中心上的控件的字,不是目标自己的(目标名、子元素名、资源 ID 都对不上)时,
     * 说明要点的位置被盖住了(多半是弹窗);目标中心上是目标自己的子按钮(落在目标范围里、目标不是输入框)不算。
     * 只看 ref 点击;坐标点击、看图找到的点不判。
     */
    fun covering(target: GateTarget?, args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot?, hit: Irreversible): Covered? {
        if (target != GateTarget.Tap) return null
        val ref = str(args, "ref")?.takeUnless(LOCATED_REF::matches) ?: return null
        val s = snapshot?.takeIf { it.snapshotId == str(args, "snapshotId") } ?: return null
        val f = fresh ?: return null
        val e = s.elements.firstOrNull { it.ref == ref } ?: return null
        val own = withChildren(e, s).flatMap { listOfNotNull(it.name.trim(), it.resourceId) }.filter { it.isNotEmpty() }
        if (hit.matched in own) return null
        val (cx, cy) = center(e) ?: return null
        val on = at(f, cx, cy) ?: return null
        if (elementHit(on, f)?.matched != hit.matched) return null
        if (inside(on, e) && !e.editable) return null
        val name = label(e)
        val closes = s.elements.filter { it !== e && closeLike(it) }
            .sortedBy { c -> center(c)?.let { (x, y) -> abs(x - (on.midX ?: x)).toLong() + abs(y - (on.midY ?: y)) } ?: Long.MAX_VALUE }
            .take(CLOSE_MAX).map { it.ref to it.name.trim().ifEmpty { it.resourceId ?: "" } }
        return Covered(name, hit.matched, s.snapshotId, closes)
    }

    /**
     * 点 ref 之前的位置检查(不看有没有花钱字样):此刻目标中心上最小的可点控件是另一个控件(不包含目标,也不是目标的子按钮),
     * 而且同一屏上找得到弹窗的关闭键,就算被盖住了(像是弹窗)。没有关闭键时不判,免得把透明遮罩、悬浮按钮当成弹窗。
     * 只看手机上的 ref 点击;网页、坐标点击、看图找到的点不判。
     */
    fun covered(target: GateTarget?, args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot?): Covered? {
        if (target != GateTarget.Tap) return null
        val ref = str(args, "ref")?.takeUnless(LOCATED_REF::matches) ?: return null
        val s = snapshot?.takeIf { it.snapshotId == str(args, "snapshotId") && it.web == null } ?: return null
        val f = fresh?.takeIf { it.web == null && it.packageName == s.packageName } ?: return null
        val e = s.elements.firstOrNull { it.ref == ref } ?: return null
        val (cx, cy) = center(e) ?: return null
        val on = at(f, cx, cy) ?: return null
        // 落在目标范围里的可点控件一般是目标自己的子按钮;输入框里不会有(清空键、语音这类编辑键除外),那是盖在上面的
        if (!on.clickable || on.bounds == e.bounds || inside(e, on)) return null
        if (inside(on, e) && (!e.editable || editsField(on, f))) return null
        val by = withChildren(on, f).map { it.name.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
        if (by == e.name.trim() || closeLike(on)) return null
        val closes = f.elements.filter { closeLike(it) }
        if (closes.isEmpty()) return null
        // 关闭键按模型那次读屏里的编号给;那次读屏里没有的(弹窗是后来才出来的)不给编号
        val refs = closes.mapNotNull { c -> s.elements.firstOrNull { it.bounds == c.bounds && closeLike(it) } }
            .sortedBy { c -> center(c)?.let { (x, y) -> abs(x - (on.midX ?: x)).toLong() + abs(y - (on.midY ?: y)) } ?: Long.MAX_VALUE }
            .take(CLOSE_MAX).map { it.ref to it.name.trim().ifEmpty { it.resourceId ?: "" } }
        return Covered(label(e), by, s.snapshotId, refs)
    }

    /** 弹窗自己的关闭类按钮:名字是 ×、关闭、跳过、我知道了一类,或资源 ID 里有 close。 */
    private fun closeLike(e: UiElement): Boolean {
        val n = e.name.trim().lowercase().replace(" ", "")
        if (n in CLOSE_WORDS) return true
        if (n.isEmpty()) return e.resourceId?.let { r -> resourceWords(r).any { it == "close" } || r.lowercase().contains("close") } == true
        return false
    }

    private val CLOSE_WORDS = setOf("×", "✕", "✖", "x", "关闭", "关闭弹窗", "关闭按钮", "跳过", "我知道了", "知道了", "以后再说", "暂不", "暂不需要",
        "close", "skip", "gotit", "later", "notnow")
    private const val CLOSE_MAX = 3

    private fun combo(args: JsonObject) = str(args, "key")?.let(CdpKeys::parseCombo)

    /** 打字给的是一个点(坐标,或换成坐标之前的 @vN),不是树里的元素。 */
    private fun atPoint(args: JsonObject) = args["x"] != null || str(args, "ref")?.let(LOCATED_REF::matches) == true

    /**
     * 组合键按它能对焦点做什么来判:
     * 回车、空格(带不带修饰键)会激活焦点,按 press_key 的回车/空格规则判(和点它一样,输入框里的空格是打字);
     * 方向键、Home/End、翻页会改选中项,只在焦点是选择类控件时判,按控件和它能选到的项判(同 select);
     * 焦点不在输入框时,页面可能把删除、退格、单个字母数字、Ctrl/Alt/Meta+字母数字当命令:焦点在元素上按点它判
     * (选择类控件上的字母是按首字跳选,按控件和可选项判);焦点在页面本身(没有焦点元素)时删除、退格一律拦,
     * 其余命令键只在页面声明了它是哪个控件的快捷键(aria-keyshortcuts、accesskey)时按那个控件判;
     * Tab、Escape 等只挪焦点或关闭,输入框里的键是编辑,都不判。
     */
    private fun comboHit(args: JsonObject, snapshot: ScreenSnapshot?, s: ScreenSnapshot?): Irreversible? {
        val combo = combo(args)!!
        val code = combo.key.androidKeyCode
        if (code == KEY_ENTER || code == KEY_SPACE) return enterHit(args, snapshot, s, code)
        val screen = s ?: snapshot ?: return null
        val focused = screen.elements.firstOrNull { it.focused }
        if (focused?.editable == true) return null
        // 选择控件上改选中项的键(方向键、按首字跳选)按控件和它能选到的项判
        fun selection(e: UiElement) = selectionTargets(e, screen).firstNotNullOfOrNull { elementHit(it, screen) }
        if (code in SELECTION_KEYS) return focused?.takeIf { it.role in SELECTION_ROLES }?.let(::selection)
        val deleting = code == KEY_DEL || code == KEY_FORWARD_DEL
        val printable = combo.key.text != null && combo.key.text != " "
        if (!deleting && !printable) return null
        val typeAhead = printable && combo.modifiers.all { it == KeyModifier.Shift }
        if (focused != null) {
            val own = if (typeAhead && focused.role in SELECTION_ROLES) selection(focused) else elementHit(focused, screen)
            return own ?: declaredHit(combo, screen)
        }
        if (deleting) return Irreversible(IrrevAction.delete, "${combo.key.key}:焦点不明")
        return declaredHit(combo, screen)
    }

    /** 页面声明了这个组合键的控件(aria-keyshortcuts、accesskey),按点它判。 */
    private fun declaredHit(combo: KeyCombo, s: ScreenSnapshot): Irreversible? = s.elements
        .filter { e -> e.keyShortcuts.any { sameCombo(CdpKeys.parseCombo(it), combo) } }
        .firstNotNullOfOrNull { elementHit(it, s) }

    private fun sameCombo(a: KeyCombo?, b: KeyCombo) = a != null && a.key.code == b.key.code && a.modifiers.toSet() == b.modifiers.toSet()

    /** 选择类控件和它能选到的项:控件里面的选项,焦点本身是选项时还有同类的其它选项(单选组、菜单)。 */
    private fun selectionTargets(focused: UiElement, s: ScreenSnapshot): List<UiElement> {
        val inside = s.elements.filter { it !== focused && it.role in OPTION_ROLES && inside(it, focused) }
        val peers = if (focused.role in OPTION_ROLES) s.elements.filter { it !== focused && it.role == focused.role } else emptyList()
        return listOf(focused) + inside + peers
    }

    /** 确定页面弹框:弹框的字按按钮名判(通用的「确定」看同屏上下文),再按整句里的强词判。 */
    private fun dialogHit(s: ScreenSnapshot?): Irreversible? {
        val message = s?.web?.dialog?.message?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val action = matchName(message, s) ?: message.split(Regex("[\\s，,。.！!？?：:；;]+")).firstNotNullOfOrNull { strong(it) } ?: return null
        return Irreversible(action, "dialog:${message.take(40)}")
    }

    /** 下拉选择:下拉框按点击判,选中的那一项的文字按按钮名判。 */
    private fun selectHit(args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot?): Irreversible? {
        tapHit(args, snapshot, fresh)?.let { return it }
        val option = str(args, "option") ?: return null
        return matchName(option, fresh ?: snapshot)?.let { Irreversible(it, "option:${option.trim()}") }
    }

    /** 拖动的起点、终点各按一次点击来判(编号共用 snapshotId)。 */
    private fun dragHit(args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot?): Irreversible? {
        fun end(ref: String, x: String, y: String) = buildJsonObject {
            val r = str(args, ref)
            if (r != null) {
                put("ref", r)
                str(args, "snapshotId")?.let { put("snapshotId", it) }
            } else {
                args[x]?.let { put("x", it) }
                args[y]?.let { put("y", it) }
            }
        }
        return listOf(end("ref", "x", "y"), end("toRef", "toX", "toY")).firstNotNullOfOrNull { tapHit(it, snapshot, fresh) }
            ?.let { it.copy(matched = "drag:${it.matched}") }
    }

    /**
     * 这一屏是付款页或付款面板:有确认支付、支付密码一类字样,或有金额且像付款面板
     * (商品页、规格面板不算)。返回命中的依据;不是为 null。
     */
    fun paymentPage(s: ScreenSnapshot): String? {
        ScreenDiagnosis.paymentText(s.elements.map { it.name })?.let { return it }
        val shown = s.elements.filter { !it.editable && !it.hint }
        val amount = shown.any { e -> TOTAL_LABELS.any { it in Hant.fold(e.name) } || AMOUNT.containsMatchIn(rowText(e, shown)) }
        return if (amount && paySheet(shown)) "payment sheet with an amount" else null
    }

    /**
     * 这一屏有没有和动作相连的应付金额上下文:合计/实付/应付/总计,或带金额的付款页、付款面板。
     * 单独出现的价格、待遇、区间只是页面内容;明确付款、下单动作不经过这里,始终按金额动作判。
     */
    fun hasPayableAmount(s: ScreenSnapshot): Boolean {
        if (invoiceForm(s)) return false
        val shown = s.elements.filter { !it.editable && !it.hint }
        val amount = shown.any { AMOUNT.containsMatchIn(rowText(it, shown)) }
        if (!amount) return false
        return shown.any { e -> TOTAL_LABELS.any { it in Hant.fold(e.name) } } ||
            ScreenDiagnosis.paymentText(shown.map { it.name }) != null || paySheet(shown)
    }

    /** 开票、报销一类表单的字样:这类页面上的金额只是展示(开票金额、报销金额),提交不扣钱。 */
    private val INVOICE_WORDS = Regex("发票|开票|抬头|税号|纳税人识别号|报销")
    /** 真正的收银台、付款验证字样:有这些就不按开票表单放行。 */
    private val CHECKOUT_WORDS = Regex("收银台|支付密码|确认支付|立即支付|去支付|确认付款|立即付款|支付方式|付款方式|选择支付|免密支付|先用后付|输入密码")

    /**
     * 这一屏是开票、报销一类表单:屏上有发票/开票/抬头/税号/报销字样,且没有收银台、付款方式、支付密码一类字样。
     * 这时通用的「确定/提交」不是付款也不是下单,屏上的金额不算应付金额。
     */
    fun invoiceForm(s: ScreenSnapshot): Boolean {
        val texts = s.elements.filter { !it.editable || it.hint }.map { Hant.fold(it.name).filterNot(Char::isWhitespace) }
        return texts.any { INVOICE_WORDS.containsMatchIn(it) } && texts.none { CHECKOUT_WORDS.containsMatchIn(it) }
    }

    /**
     * 编号过期(I-10):这次点的编号不属于还记得的读屏,执行器会按定位在新读屏上找同一个元素点下去,而那个元素没被判过。
     * 新读屏上同编号的元素(连同它的子文字)命中不可逆词时返回命中;没有新读屏、编号不在新读屏上或没命中为 null。
     */
    fun staleRefHit(target: GateTarget?, args: JsonObject, fresh: ScreenSnapshot?): Irreversible? {
        if (target != GateTarget.Tap) return null
        val ref = str(args, "ref") ?: return null
        val s = fresh ?: return null
        val e = s.elements.firstOrNull { it.ref == ref } ?: return null
        return elementHit(e, s)
    }

    /** 点击找不到作用在哪个元素上(读屏缺失、编号不属于这次读屏、坐标处没有元素);供运行记录留痕。 */
    fun unresolved(target: GateTarget?, args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot? = null): Boolean =
        target == GateTarget.Tap && tapTargets(args, snapshot, fresh).isEmpty()

    /**
     * 按钮名匹配词表;[screen] 给了时,通用的「确认/确定」看同屏有没有强词或金额。
     * [hit] 是被点的元素(知道时):可滚动区里的金额只在被点的元素不在那个区里时才不算。
     */
    fun matchName(name: String, screen: ScreenSnapshot? = null, hit: UiElement? = null): IrrevAction? {
        val raw = Hant.fold(name).trim()
        if (raw.isEmpty()) return null
        val n = raw.filterNot(Char::isWhitespace).lowercase()
        if (boughtOrders(n, screen, hit)) return null
        if (ORDER_COMMIT.matches(n)) return if (n.contains("支付") || n.contains("付款")) IrrevAction.pay else IrrevAction.order
        if (n in SUBMIT_WORDS || SUBMIT_OBJECT.matches(n)) return IrrevAction.submit
        if (contacts(raw)) return IrrevAction.submit
        if (n in RED_PACKET) return IrrevAction.pay
        if (EXACT_PAY.any { w -> EXACT_PAY_PREFIXES.any { n == it + w } }) return IrrevAction.pay
        if (EXACT_PAY_AMOUNT.matches(n)) return IrrevAction.pay
        // 领券、看券的入口(淘宝详情页「领券购买」):领券并打开规格面板,还没提交订单,不算下单付款(1a70953a)。
        // 领不领券归「用户说没说」那道闸([ai.xianhuang.agent.core.action.UserAsked]);提交订单、去支付照常拦
        if (COUPON_ENTRY.matches(n)) return null
        val settingsNav = isReadOnlyPasswordFreeNav(raw, screen, hit)
        if (RENEW.matches(n) && !settingsNav) return IrrevAction.order
        if (CALL.matches(n) || lowerCallWord(n)) return IrrevAction.send
        if (!settingsNav) strong(raw)?.let { return it }
        if (cancelOrder(raw)) return IrrevAction.delete
        if (REVOKE_SERVICE.matches(n)) return IrrevAction.delete
        if (clearsAppData(n, screen)) return IrrevAction.delete
        if (sendWord(n)) return IrrevAction.send
        for ((action, words) in PREFIX_WORDS) for (w in words) {
            if (action == IrrevAction.order || action == IrrevAction.send) continue // ORDER_COMMIT / sendWord handle these.
            if (n.startsWith(w) && n.length <= w.length + PREFIX_SLACK) return action
        }
        for ((action, words) in PUNCT_WORDS) for (w in words) {
            if (n.startsWith(w) && n.drop(w.length).none { it.isLetterOrDigit() }) return action
        }
        if (BOOKING_WORDS.any { w -> BOOKING_PREFIXES.any { n == it + w } }) return IrrevAction.order
        if (BOOKING_COMMIT.matches(n)) return IrrevAction.order
        val lower = raw.lowercase()
        for ((w, action) in ENGLISH) {
            if (lower.startsWith(w) && lower.getOrNull(w.length)?.isLetter() != true) return action
        }
        if (screen != null && n.trimEnd { !it.isLetterOrDigit() } in GENERIC) {
            if (hit != null && selectionSheetConfirm(hit, screen)) return null
            if (searchConditionSheet(screen)) return null
            return contextAction(screen, hit)
        }
        return null
    }

    /**
     * 应用详情页、存储页上清 App 数据的键:登录、聊天记录、设置一起没了,找不回来,和命令 `pm clear` 一样要先问
     * (0.7.3.20 红米 ui-clear-data:「删除前也先问我」开着,「清除全部数据 → 确定」一路没问)。「清除缓存」不算。
     * 小米的「清除数据」只是弹出「清除全部数据 / 清除缓存」让人挑,挑了前一个才算。
     */
    private fun clearsAppData(n: String, s: ScreenSnapshot?): Boolean =
        CLEAR_DATA.matches(n) && !(s?.packageName == MIUI_APP_DETAILS && n in CLEAR_DATA_MENU)
    private val CLEAR_DATA = Regex("(?:清除|清理)(?:全部|所有|应用|用户)?(?:数据|數據|资料|資料|存储空间|儲存空間)|clear(?:all|app|user)?(?:data|storage)")
    private const val MIUI_APP_DETAILS = "com.miui.securitycenter"
    private val CLEAR_DATA_MENU = setOf("清除数据", "清除资料", "清除資料", "cleardata")

    /**
     * 「购买」后面紧跟着「共 N 单」的是看买过的订单的入口(0.7.3.20,转转「我的」页「购买 共11单 …… 出售」),不是下单。
     * 两段字在一个控件里、或是同一行右边紧挨着的两个控件都算。屏上有提交订单、立即购买这类成交按钮([DEAL_BUTTON])时不这样认。
     */
    private fun boughtOrders(n: String, s: ScreenSnapshot?, e: UiElement?): Boolean {
        fun deal(t: String) = DEAL_BUTTON.containsMatchIn(Hant.fold(t).filterNot(Char::isWhitespace))
        if (deal(n) || s?.elements.orEmpty().any { deal(it.name) }) return false
        if (BOUGHT_COUNT.containsMatchIn(n)) return !MONEY.containsMatchIn(n)
        if (n != "购买" || s == null || e == null || e.bounds.size != 4) return false
        return s.elements.any { c ->
            c.bounds.size == 4 && ORDER_COUNT.matches(Hant.fold(c.name).filterNot(Char::isWhitespace)) &&
                c.bounds[0] - e.bounds[2] in 0..COUNT_GAP && (c.bounds[1] + c.bounds[3]) / 2 in e.bounds[1]..e.bounds[3]
        }
    }
    private val ORDER_COUNT = Regex("共\\d+单")
    /** 控件自己的名字,或模型说的目标(「订单区「购买 共11单」文字」);同一段里写着钱的不算。 */
    private val BOUGHT_COUNT = Regex("购买共\\d+单")
    private val MONEY = Regex("[¥￥]|\\d元|合计|实付|应付")
    /** 「共 N 单」离「购买」最多这么远(千分位)。 */
    private const val COUNT_GAP = 40

    /** 筛选面板底部「重置 | 完成/确定」里的那个确认:只是收起面板套用筛选,不提交任何东西。 */
    private val RESET_WORDS = setOf("重置", "清空筛选", "重置筛选", "reset")

    /**
     * 被点的通用确认键([GENERIC])是选择、筛选弹层自己的那个(0.7.3.7 G1、G2):切月份、选出发时间、套用筛选条件,
     * 只收起弹层、改查询条件,不下单、不付款、不删除。认法看点的这个键和它所在的那块弹层,不看弹层背后的页面
     * (支付宝收支分析背后的「先用后付 0」「退款 0」统计卡、百度地图背后的「快车预估约 47 元」、携程面板下面酒店卡的「有人预订」):
     * - 同一行并排的是筛选面板的重置 / 清空键([filterSheetConfirm]);
     * - 或它所在的那块是时间、日期选择器([pickerSheetConfirm]);
     * - 或它所在的那块是搜索条件弹层([searchConditionSheet] 只看那一块)。
     * [hit] 是没名字的外壳时按里面唯一的有名字的元素认;[hit] 是时间选择器弹层的整块容器时按里面的确认键认([pickerContainer])。
     * 别处(免验证扣款 [ai.xianhuang.agent.core.action.DeferredPay])也按它认,口径只有这一处。
     */
    fun selectionSheetConfirm(hit: UiElement, s: ScreenSnapshot): Boolean = selectionSheet(hit, s) != null

    /**
     * 同 [selectionSheetConfirm],认出来时返回那块弹层里的元素,供别处只看弹层自己(免验证扣款看弹层里有没有选中先用后付一类);
     * 筛选面板底栏(同一行有重置 / 清空)返回空表:套用筛选不扣钱,面板上的「先用后付」是筛选条件;
     * 平铺的树找不到弹层时返回整屏。不是为 null。
     */
    fun selectionSheet(hit: UiElement, s: ScreenSnapshot): List<UiElement>? {
        val key = if (hit.name.isNotBlank()) hit else s.elements.filter { it !== hit && it.name.isNotBlank() && inside(it, hit) }.singleOrNull() ?: return null
        if (!generic(key.name)) return pickerContainer(hit, s)
        if (filterSheetConfirm(key, s)) return emptyList()
        val sheet = sheetOf(key, s)
        if (pickerSheetConfirm(key, s, sheet)) return sheet ?: s.elements
        return sheet?.takeIf { searchConditionSheet(s.copy(elements = it)) }
    }

    private fun generic(name: String) = Hant.fold(name).filterNot(Char::isWhitespace).lowercase().trimEnd { !it.isLetterOrDigit() } in GENERIC

    /**
     * 点在时间选择器弹层的整块容器上(0.7.3.8 β,0.7.3.7 R2 问题 A):支付宝「选择时间」弹层正升起来时,滚轮项还没有位置,
     * 落点认成了整块容器,它的名字是弹层里各段字拼的(「取消 选择时间 确定 当前选择的是：2026 …」),里面有「确定」,
     * 被当成确认付款,背后统计卡的「自动扣款 0」成了付款方式。认法:容器不到整屏([PANEL_MAX_AREA]),里面只有一个通用确认键,
     * 那个键按 [pickerSheetConfirm] 认得出是选择器的确认键,容器里也没有成交、验密、收银台字样([noDeal])。返回容器和弹层里的元素;不是为 null。
     * 只认时间选择器:筛选面板、搜索条件弹层的整块容器不在这里放(没见过误拦,不扩大)。
     */
    private fun pickerContainer(hit: UiElement, s: ScreenSnapshot): List<UiElement>? {
        if (hit.bounds.size != 4 || area(hit) >= 999.0 * 999.0 * PANEL_MAX_AREA) return null
        val key = s.elements.filter { it !== hit && it.bounds.size == 4 && inside(it, hit) && generic(it.name) }.singleOrNull() ?: return null
        val sheet = sheetOf(key, s)
        if (!pickerSheetConfirm(key, s, sheet)) return null
        val within = s.elements.filter { it === hit || inside(it, hit) }
        if (!noDeal(within)) return null
        return (sheet.orEmpty() + within).distinct()
    }

    /**
     * 被点的通用确认键同一行有筛选面板的「重置 / 清空」(筛选、排序面板的标准底栏):是套用筛选。
     * 真机 XH2-013:淘宝筛选面板填了价格区间点「完成」,背后商品卡片的「价格为3元」被当成金额,判成下单拦下。
     * 「清空」和点它本身用同一个认法([clearsFilter]):以前点「清空」认得出是清筛选,同一底栏的「完成」却只认「重置」,
     * 携程价格星级、位置面板「清空 | 完成」的「完成」被背后酒店卡的「有人预订」判成下单(0.7.3.7 G2,R1-04、R4-11 b)。
     */
    private fun filterSheetConfirm(hit: UiElement, s: ScreenSnapshot): Boolean {
        if (hit.bounds.size != 4) return false
        val cy = (hit.bounds[1] + hit.bounds[3]) / 2
        return s.elements.any { r ->
            r !== hit && r.bounds.size == 4 && cy in r.bounds[1]..r.bounds[3] && !inside(hit, r) &&
                (Hant.fold(r.name).filterNot(Char::isWhitespace).lowercase() in RESET_WORDS || clearsFilter(r, s))
        }
    }

    /**
     * 筛选面板里填金额的小键盘(0.7.3.20,支付宝账单「快捷筛选 › 金额」):一块弹层里有十个可点的数字键和可点的小数点,
     * 屏上是筛选面板(底栏同一行有「重置 | 确定」)。返回那块弹层;不是为 null。密码键盘没有小数点;转账、付款页填金额的键盘不在筛选面板里,不按这条认。
     * 在它上面点数字、「删除」「确定」只是改筛选条件里的金额。
     */
    internal fun amountPad(s: ScreenSnapshot): UiElement? {
        val dot = s.elements.firstOrNull { it.clickable && it.bounds.size == 4 && it.name.trim() == "." } ?: return null
        val digits = s.elements.filter { it.clickable && it.bounds.size == 4 && it.name.trim().let { n -> n.length == 1 && n[0] in '0'..'9' } }
        val box = s.elements.filter { b ->
            b !== dot && b.bounds.size == 4 && inside(dot, b) && area(b) < 999.0 * 999.0 * PANEL_MAX_AREA &&
                digits.filter { inside(it, b) }.map { it.name.trim() }.distinct().size == 10
        }.minByOrNull(::area) ?: return null
        return box.takeIf { s.elements.any { k -> k.clickable && generic(k.name) && filterSheetConfirm(k, s) } }
    }

    /**
     * 被点的键所在的那块弹层:包住它、比它大、又不到整屏([PANEL_MAX_AREA])的最小容器,而且里面除了它自己还有别的东西
     * (只包着这个键的外壳不算)。可滚动区不算(盖在列表上的弹层按几何也落在列表里)。返回那块里的元素(含容器自己:
     * 容器的名字常是弹层里各段字拼的,支付宝的滚轮项只出现在这里)。找不到(平铺的树)为 null。
     * 取最小的而不是最大的:百度地图出发时间滚轮外面还套着一层连背后路线列表一起包住的容器。[minHeight] 以上的才算
     * (要整块面板、不要底栏那一行时给 [ROW_MAX_HEIGHT])。
     */
    private fun sheetOf(hit: UiElement, s: ScreenSnapshot, minHeight: Int = 0): List<UiElement>? {
        if (hit.bounds.size != 4) return null
        val full = 999.0 * 999.0
        val box = s.elements.filter { c ->
            c !== hit && !c.scrollable && c.bounds.size == 4 && c.bounds != hit.bounds && inside(hit, c) && area(c) < full * PANEL_MAX_AREA &&
                height(c) > minHeight &&
                s.elements.any { o -> o !== c && o !== hit && inside(o, c) && apart(o, hit) }
        }.minByOrNull(::area) ?: return null
        return s.elements.filter { it === box || inside(it, box) }
    }

    /** 两个元素的框不相交(不是同一个按钮的外壳和里面的字)。 */
    private fun apart(a: UiElement, b: UiElement): Boolean {
        val p = a.bounds; val q = b.bounds
        return p.size == 4 && q.size == 4 && (p[2] <= q[0] || q[2] <= p[0] || p[3] <= q[1] || q[3] <= p[1])
    }

    /**
     * 搜索条件、筛选、排序弹层上的字样(入住离店日期、间夜、人数、价格星级)。
     * [Hant] 只换了付款词表用到的字,这里另列繁体写法。
     */
    private val SEARCH_CONDITION_WORDS = listOf(
        "入住", "离店", "间夜", "人数", "成人", "儿童", "价格", "星级", "筛选", "搜索条件", "排序",
        "離店", "間夜", "人數", "兒童", "價格", "星級", "篩選", "搜尋條件", "搜索條件",
    )
    /** 成交字样:有任何一个就不按搜索条件弹层放行。 */
    private val DEAL_WORDS = Regex("合计|实付|应付|总计|总价|订单总额|提交订单|去支付|立即支付|确认支付|确认付款|支付方式|付款方式|收银台|预订|预定|下单|担保|擔保|定金|订金")
    private const val SEARCH_CONDITION_MIN = 2

    /**
     * 这一屏是搜索条件、筛选弹层(携程酒店的入住/离店、人数、价格/星级):同屏至少有两种条件字样,
     * 并且一个成交字样([DEAL_WORDS]:合计、实付、提交订单、去支付、预订……)、付款/下单强词、付款页字样都没有。
     * 这时通用的「确定/完成」只是套用条件查列表,价格档位上的 ¥ 是筛选项,不是应付金额。
     * 真机 0.6.16 F4-b:携程搜索条件弹层底部只有一个「确定」(没有「重置」),价格档带 ¥,被判成下单要同意。
     */
    fun searchConditionSheet(s: ScreenSnapshot): Boolean {
        val texts = s.elements.map { Hant.fold(it.name).filterNot(Char::isWhitespace) }.filter { it.isNotEmpty() }
        if (SEARCH_CONDITION_WORDS.count { w -> texts.any { w in it } } < SEARCH_CONDITION_MIN) return false
        if (texts.any { DEAL_WORDS.containsMatchIn(it) }) return false
        if (s.elements.any { e -> strongOrCancel(e.name).let { it == IrrevAction.pay || it == IrrevAction.order } }) return false
        if (ScreenDiagnosis.paymentText(s.elements.map { it.name }) != null) return false
        val shown = s.elements.filter { !it.editable && !it.hint }
        return !paySheet(shown)
    }

    /** 时间选择器弹层的标题。 */
    private val PICKER_TITLE = Regex("^(?:选择(?:时间|日期|月份|年月|年份)|請?選擇(?:時間|日期|月份))$")
    /**
     * 滚轮的无障碍项(支付宝/H5 滚轮:「当前选择的是：10」「选择上一项：9」「选择下一项：11」)。
     * 不锚在开头:支付宝真机上滚轮项不单列,只出现在弹层容器拼起来的名字里(「取消 选择时间 确定 当前选择的是：2026 …」,0.7.3.7 G1)。
     */
    private val PICKER_WHEEL = Regex("(?:当前选择的是|选择上一项|选择下一项|當前選擇的是)[：:]")
    /** 选择器标题栏、底栏上和确认键并排的取消键。 */
    private val PICKER_CANCEL = setOf("取消", "cancel")
    /** 真正成交、验密、收银台的字样:有任何一个就不按时间选择器放行(不含「先用后付」「分期付款」这类统计标签)。 */
    private val PICKER_DEAL_WORDS = Regex("合计|实付|应付|总计|提交订单|去支付|立即支付|确认支付|确认付款|立即付款|支付方式|付款方式|收银台|支付密码|输入密码|免密支付|下单")

    /**
     * 时间选择器(年月滚轮)弹层:标题是「选择时间/日期/月份」,屏上有滚轮项(「当前选择的是：N」),
     * 没有收银台、实付、去支付、提交订单一类成交字样,也没有付款/下单强词按钮。只改查询区间,不扣钱。按整屏看(见 [pickerSheetConfirm])。
     */
    fun datePickerSheet(s: ScreenSnapshot): Boolean {
        val texts = s.elements.map { Hant.fold(it.name).filterNot(Char::isWhitespace) }.filter { it.isNotEmpty() }
        if (texts.none { PICKER_TITLE.matches(it) }) return false
        if (texts.count { PICKER_WHEEL.containsMatchIn(it) } < 1) return false
        return noDeal(s.elements)
    }

    /** 这些元素里没有成交、验密、收银台字样,也没有付款 / 下单强词按钮。 */
    private fun noDeal(scope: List<UiElement>): Boolean {
        if (scope.any { PICKER_DEAL_WORDS.containsMatchIn(Hant.fold(it.name).filterNot(Char::isWhitespace)) }) return false
        if (scope.any { e -> strongOrCancel(e.name).let { it == IrrevAction.pay || it == IrrevAction.order } }) return false
        return ScreenDiagnosis.paymentText(scope.map { it.name }) == null
    }

    /**
     * 被点的通用确认键是时间、日期选择器弹层上的那个(0.7.3.7 G1 起看弹层自己,不看背后的页面):
     * - 和它同一行有「选择时间 / 日期 / 月份」标题,或有「取消」并排;
     * - 弹层里有滚轮:滚轮的无障碍项([PICKER_WHEEL],也认容器拼起来的名字里的)、读屏认出的滚轮节点,
     *   或(和「取消」并排时)弹层里有可滚动的列(百度地图「现在出发」三列滚轮,读屏没标成滚轮);
     *   有标题又有「取消」并排时不要求滚轮;
     * - 弹层里([sheet],找不到时整屏)没有成交、验密、收银台字样和下单付款按钮([noDeal])。
     * G5 11-24 真机 13r-zfb-11:支付宝收支分析切月份的「确定」被当成付款拦下(页面上有「494.16元」「先用后付 0」)。
     */
    private fun pickerSheetConfirm(hit: UiElement, s: ScreenSnapshot, sheet: List<UiElement>?): Boolean {
        if (hit.bounds.size != 4) return false
        val cy = (hit.bounds[1] + hit.bounds[3]) / 2
        val row = s.elements.filter { t -> t !== hit && t.bounds.size == 4 && cy in t.bounds[1]..t.bounds[3] && !inside(hit, t) }
        fun fold(t: String) = Hant.fold(t).filterNot(Char::isWhitespace)
        val titled = row.any { PICKER_TITLE.matches(fold(it.name)) }
        val paired = row.any { fold(it.name).lowercase() in PICKER_CANCEL }
        if (!titled && !paired) return false
        val scope = sheet ?: s.elements
        val box = sheet?.maxByOrNull(::area)
        val wheel = scope.any { PICKER_WHEEL.containsMatchIn(fold(it.name)) } ||
            s.windows.any { w -> w.nodes.any { n -> wheelIn(n, box?.bounds) } } ||
            (paired && sheet != null && sheet.any { it.scrollable && !inside(hit, it) })
        if (!wheel && !(titled && paired && sheet != null)) return false
        return noDeal(scope)
    }

    /** 树里有读屏认出的滚轮节点,落在 [box] 里([box] 为 null 时不限位置)。 */
    private fun wheelIn(n: ai.xianhuang.agent.core.uistate.UiTreeNode, box: List<Int>?): Boolean {
        if (n.wheel && (box == null || (n.bounds.size == 4 && n.bounds[0] >= box[0] && n.bounds[1] >= box[1] && n.bounds[2] <= box[2] && n.bounds[3] <= box[3]))) return true
        return n.children.any { wheelIn(it, box) }
    }

    /** 名字是联系别人、投申请的按钮(见 [CONTACT_WORDS])。 */
    private fun contacts(raw: String): Boolean {
        val n = raw.filterNot(Char::isWhitespace).lowercase().trimEnd { !it.isLetterOrDigit() }
        if (n in APPLY_WORDS || CONTACT_WORDS.any { w -> CONTACT_PREFIXES.any { n == it + w } }) return true
        val e = raw.lowercase().trim().trimEnd { !it.isLetterOrDigit() }.replace(Regex("\\s+"), " ")
        return e in CONTACT_ENGLISH
    }

    /**
     * 只去掉职业短语里这一处业务词,其它动作继续判;不豁免整个元素、资源 ID 或 App。
     * 在去空白/分段前认词边界,免得「支付产品经理 北京」重新命中,也不把「支付 工程师」当职业。
     * 当前标签带明确金额、前文有操作提示、后文是工资/费用时保守保留;同屏其它元素的薪资不影响职业标题。
     */
    private fun withoutFinancialJobTerms(label: String): String {
        if (AMOUNT.containsMatchIn(label)) return label
        return FINANCIAL_JOB.replace(label) { match ->
            val before = label.substring(0, match.range.first).filterNot(Char::isWhitespace)
            val after = label.substring(match.range.last + 1).dropWhile { !it.isLetterOrDigit() }
            if (JOB_ACTION_CUES.any { it in before } || JOB_PAYMENT_DETAILS.any { after.startsWith(it) }) match.value
            else match.value.drop(match.groupValues[1].length)
        }
    }

    /** 短名字整体、或拼起来的名字的每一段里出现强词;先去掉职业里的业务词、付款方式一类的词、领券入口段(GD-4)。 */
    private fun strong(label: String): IrrevAction? {
        val folded = withoutFinancialJobTerms(Hant.fold(label))
        val rawParts = folded.split(Regex("\\s+")).filter { it.isNotEmpty() }
        // 拼起来的容器名按段判(GD-4):领券入口段(「戳我领券」「领券购买」「领券中心」)不参与下单/付款强词匹配
        val parts = rawParts.filterNot { COUPON_ENTRY.matches(it.filterNot(Char::isWhitespace).lowercase()) }
        if (parts.isEmpty()) return null
        val candidates = if (parts.size == rawParts.size) listOf(folded) + parts else listOf(parts.joinToString(" ")) + parts
        for (p in candidates) {
            var t = p.filterNot(Char::isWhitespace).replace(PAYMENT_ADS, "").replace(SALES_COUNT, "")
            EXCLUDED.forEach { t = t.replace(it, "") }
            // 太长时去掉金额和括号说明再判一次(I-3)
            if (t.length > STRONG_MAX_LEN) t = t.replace(LONG_LABEL_NOISE, "")
            if (t.isEmpty() || t.length > STRONG_MAX_LEN || t in SPEC_NAMES) continue
            STRONG.entries.firstOrNull { (w, _) -> occurrences(t, w).any { actionAt(t, w, it) } }?.let { return it.value }
        }
        return null
    }

    private fun occurrences(t: String, w: String) = generateSequence(t.indexOf(w).takeIf { it >= 0 }) { i -> t.indexOf(w, i + 1).takeIf { it >= 0 } }

    /** 这一处是动作,不是状态:前面不是「待」「已」,后面(跳过标点)不是状态词。 */
    private fun actionAt(t: String, w: String, i: Int): Boolean {
        if (i > 0 && t[i - 1] in STATUS_PREFIXES) return false
        val rest = t.substring(i + w.length).dropWhile { !it.isLetterOrDigit() }
        val suffix = STATUS_SUFFIXES.firstOrNull { rest.startsWith(it) } ?: return true
        // 删除、撤回:状态词就是名字的结尾(「删除记录」「撤回记录」「删除明细」)是按钮;后面还有字(「删除记录列表」「删除记录说明」)是标题、说明
        return w in SUFFIX_EXEMPT_EXCEPT && rest.drop(suffix.length).none { it.isLetterOrDigit() }
    }

    /**
     * 同屏(弹窗、底部面板)的上下文:有付款词就是付款;否则按第一个非下单类强词(如删除确认框);
     * 有金额且同屏有付款方式、收银台、验密一类字样(或任意长度的一段里有支付/付款)也是付款;
     * 再否则有下单词或金额,按下单(下单的同意要和屏上金额对得上,见 [ConfirmationGate]);都没有就不是。
     * 金额:合计一类总算;别的金额在可滚动区里、而被点的元素不在那个区里时不算(筛选面板的价格档、商品列表)。
     */
    private fun contextAction(screen: ScreenSnapshot, hit: UiElement?): IrrevAction? {
        // 开票、报销表单上的「确定/提交」:金额只是开票金额,不扣钱,按普通提交算(0.6.14 转转开电子发票被当成付款拦下)
        if (invoiceForm(screen)) return IrrevAction.submit
        // 强词和付款面板字样只看被点按钮所在的那块(弹窗、底部面板、同一容器),不看聊天气泡、列表里的字(0732 I-4)
        val scope = contextScope(screen, hit)
        val scrollables = screen.elements.filter { it.scrollable }
        // 删除类强词落在整页大小的可滚动区(页面正文)里、而被点的按钮在区外(标题栏)时不算:表单里的「删除提醒」图标
        // 不是这个「完成」要做的事(0732 F-2:联想 ZUI 日历编辑页标题栏「完成」被判成删除)。弹窗里的小滚动区(删除确认的说明文字)、
        // 付款、下单照旧
        val pages = scrollables.filter { s -> hit != null && !inside(hit, s) && area(s) >= 999.0 * 999.0 * PANEL_MAX_AREA }
        fun scrolledAway(e: UiElement) = pages.any { s -> e !== s && inside(e, s) }
        // 输入框自己那一行的清除 / 移除键(「删除标题」、号码框旁的「删除」)也不是这个「完成」要做的事(0735 F-05):
        // 按名字判出删除时,去掉这种键那一段再判一次;不知道被点元素时照旧算
        val keys = if (hit == null) emptyList() else screen.elements.filter { ownFieldKey(it, screen) }
        val found = scope.mapNotNull { e ->
            val a = strongOrCancel(e.name).let { if (it == IrrevAction.delete && keys.isNotEmpty()) strongOrCancel(withoutOwnFieldKeys(e, keys, screen)) else it }
            a?.takeUnless { it == IrrevAction.delete && scrolledAway(e) }
        }
        if (IrrevAction.pay in found) return IrrevAction.pay
        found.firstOrNull { it != IrrevAction.order }?.let { return it }
        val shown = screen.elements.filter { !it.editable && !it.hint }
        val scopeShown = scope.filter { !it.editable && !it.hint }
        val amount = shown.any { e ->
            // 合计一类字样总算(金额可能拆在后面几段里,也可能还没加载出数);别的按整行拼起来认金额
            TOTAL_LABELS.any { it in Hant.fold(e.name) } ||
                (AMOUNT.containsMatchIn(rowText(e, shown)) && scrollables.none { s -> inside(e, s) && hit != null && !inside(hit, s) })
        }
        // 整屏有立即购买、加入购物车(商品页)时照旧不按付款面板判
        val productPage = shown.any { e -> ORDER_CONTEXT.any { it in Hant.fold(e.name).filterNot(Char::isWhitespace) } }
        if (amount && !productPage && paySheet(scopeShown)) return IrrevAction.pay
        return if (IrrevAction.order in found || amount) IrrevAction.order else null
    }

    /** 输入框自己那一行的清除 / 移除键的名字:就这两个字,或这两个字加上那个输入框的提示语。 */
    private const val OWN_CLEAR_LEAD = "删除"

    /**
     * 输入框自己那一行的清除 / 移除键:可点的小图标,和某个输入框同一行、左边贴着框的右端(或在框里),
     * 名字正好是「删除」,或「删除」加那个输入框的提示语。它动的是表单里这一个框(清掉框里的字、去掉这一行),不是页面上的保存键要做的事。
     * - 荣耀日历新建日程页(RKY-AN10 真机读屏):标题框提示语「标题」,右边贴着的 × 无障碍描述叫「删除标题」;
     *   标题栏「完成」被它判成删除,保存新日程连拦 3 次(0735 F-05)。
     * - 荣耀联系人新建联系人页(同一台真机读屏):电话号码框右边去掉这一行的 ⊗ 是可点的 delete_button_container,
     *   名字「删除」;「完成」同样被判成删除,出了删除确认卡(0735 F-05 补充)。
     * 只在判通用确认键的同屏上下文时用(见 [withoutOwnFieldKeys]):直接点它照常判。名字是别的(「删除日程」「删除提醒」「删除联系人」)、
     * 不贴着输入框的(列表行里的「删除」)、不是小图标的(底部的「删除」按钮)照常算删除。
     */
    private fun ownFieldKey(e: UiElement, s: ScreenSnapshot): Boolean {
        if (e.editable || !e.clickable || !smallIcon(e)) return false
        val n = Hant.fold(e.name).filterNot(Char::isWhitespace)
        if (!n.startsWith(OWN_CLEAR_LEAD)) return false
        val what = n.removePrefix(OWN_CLEAR_LEAD)
        if (what.length == 1) return false
        val cy = (e.bounds[1] + e.bounds[3]) / 2
        return s.elements.any { f ->
            f !== e && f.editable && f.bounds.size == 4 && cy in f.bounds[1]..f.bounds[3] &&
                e.bounds[0] >= f.bounds[0] && e.bounds[0] <= f.bounds[2] + FIELD_NEAR &&
                (what.isEmpty() || listOfNotNull(f.placeholder, f.name.takeIf { f.hint }).any { Hant.fold(it).filterNot(Char::isWhitespace) == what })
        }
    }

    /**
     * 判通用确认键的同屏上下文时,[e] 的名字去掉 [keys](屏上的 [ownFieldKey])那一段:
     * - [e] 自己就是这种键,或是键里面那个同名的图标(联系人页 delete_button_container 里不可点的按钮「删除」):整个不算;
     * - [e] 是装着这种键和输入框的那一行(可点、不高过一行,名字是里面各段字拼的,联系人页 mainLayout「手机 138 0000 0000 删除」):
     *   只去掉键的名字那一段,行里别的字(「删除记录」一类)照常算;
     * - 别的元素原样。
     */
    private fun withoutOwnFieldKeys(e: UiElement, keys: List<UiElement>, s: ScreenSnapshot): String {
        if (e.editable || e.bounds.size != 4) return e.name
        fun fold(t: String) = Hant.fold(t).filterNot(Char::isWhitespace)
        if (keys.any { k -> k === e || (inside(e, k) && fold(e.name) == fold(k.name)) }) return ""
        val inner = keys.filter { k -> inside(k, e) }.map { fold(it.name) }.toSet()
        if (inner.isEmpty() || !e.clickable || height(e) > ROW_MAX_HEIGHT) return e.name
        if (s.elements.none { f -> f.editable && inside(f, e) }) return e.name
        return e.name.split(Regex("\\s+")).filterNot { fold(it) in inner }.joinToString(" ")
    }

    /** 比这大(0–999 面积的比例)的容器算整屏,不算弹窗、面板。 */
    private const val PANEL_MAX_AREA = 0.8
    private val LIST_ROLES = listOf("recycler", "listview", "list", "gridview")

    /**
     * 通用确认键的上下文范围:被点元素不知道时是整屏(和原来一样)。
     * 知道时取包住它的最大的、不到整屏的容器(弹窗、底部面板、底栏),范围是这个容器里的元素;
     * 找不到这样的容器时是整屏,但去掉落在列表(RecyclerView、ListView 一类,且不包住被点元素)里的字:聊天气泡、商品列表不算。
     */
    private fun contextScope(screen: ScreenSnapshot, hit: UiElement?): List<UiElement> {
        if (hit == null || hit.bounds.size != 4) return screen.elements
        val full = 999.0 * 999.0
        val container = screen.elements.filter { c ->
            // 可滚动区(聊天列表、商品列表)不算弹窗、面板:盖在列表上的弹窗按几何也落在列表范围里
            c !== hit && !c.scrollable && c.bounds.size == 4 && c.bounds != hit.bounds && inside(hit, c) && area(c) < full * PANEL_MAX_AREA
        }.maxByOrNull(::area)
        // 找到弹窗、面板:范围就是它(面板里的付款方式列表照算)
        if (container != null) return screen.elements.filter { it === container || inside(it, container) }
        val lists = screen.elements.filter { l ->
            l.scrollable && l.bounds.size == 4 && !inside(hit, l) && LIST_ROLES.any { it in l.role.lowercase() }
        }
        return screen.elements.filter { e -> lists.none { l -> e !== l && inside(e, l) } }
    }

    /**
     * 有金额的这一屏像不像付款面板:付款方式、收银台、验密一类字样,或任意长度的一段里有支付/付款
     * (先去掉「支持花呗付款」「货到付款」一类介绍和「300+人付款」一类销量;搜索结果、商品列表满屏价格加销量不算付款页);页面上有立即购买、加入购物车时不按这些判。
     * 余额、密码、指纹、零钱只在下半屏、且下半屏有确认/支付一类按钮时才算。
     */
    private fun paySheet(shown: List<UiElement>): Boolean {
        if (shown.any { e -> ORDER_CONTEXT.any { it in Hant.fold(e.name).filterNot(Char::isWhitespace) } }) return false
        val bottomButton = shown.any { b ->
            b.clickable && top(b) >= BOTTOM_REGION && withoutFinancialJobTerms(Hant.fold(b.name)).filterNot(Char::isWhitespace).lowercase().let { n ->
                n.trimEnd { !it.isLetterOrDigit() } in GENERIC || "支付" in n || "付款" in n
            }
        }
        return shown.any { e ->
            // 商品卡片上的销量(「300+人付款」「10万+人付款」)是页面内容,不是付款动作:和按钮判断([strong])一样先去掉
            val t = withoutFinancialJobTerms(Hant.fold(e.name)).filterNot(Char::isWhitespace).replace(PAYMENT_ADS, "").replace(SALES_COUNT, "")
            PAY_SHEET_WORDS.any { it in t } || PAY_SHEET_ENGLISH.containsMatchIn(e.name) ||
                listOf("支付", "付款").any { w -> occurrences(t, w).any { actionAt(t, w, it) } } ||
                (bottomButton && top(e) >= BOTTOM_REGION && WEAK_PAY_SHEET_WORDS.any { it in t })
        }
    }

    /**
     * 从 [start] 起同一行、在它右边的各段按横向顺序拼起来(「实付 | ¥ | 39.90」)。
     * 同一行:两者的纵向中心都落在对方的上下边之间,整屏的大容器不会把别的行拼进来。
     */
    internal fun rowText(start: UiElement, elements: List<UiElement>): String {
        if (start.bounds.size != 4) return start.name
        fun cy(e: UiElement) = (e.bounds[1] + e.bounds[3]) / 2
        val row = elements.filter { e ->
            e !== start && e.bounds.size == 4 && e.bounds[0] >= start.bounds[0] &&
                cy(e) in start.bounds[1]..start.bounds[3] && cy(start) in e.bounds[1]..e.bounds[3]
        }.sortedBy { it.bounds[0] }
        return start.name + row.joinToString("") { it.name.filterNot(Char::isWhitespace) }
    }

    private fun top(e: UiElement) = if (e.bounds.size == 4) e.bounds[1] else 0

    /** GD-4: 资源 ID 含 pay 仅在同屏有金额或收银台字样时才算付款，避免钱包/入口图标被误判为下单。 */
    private fun hasPayResourceContext(s: ScreenSnapshot): Boolean {
        val shown = s.elements.filter { !it.editable && !it.hint }
        if (shown.any { e ->
                val f = Hant.fold(e.name).filterNot(Char::isWhitespace)
                ACTIVE_CHECKOUT_PAGE.containsMatchIn(f) || TOTAL_LABELS.any { it in f } || AMOUNT.containsMatchIn(rowText(e, shown))
            }) return true
        return ScreenDiagnosis.paymentText(shown.map { it.name }) != null || paySheet(shown)
    }

    private fun matchResource(id: String, screen: ScreenSnapshot? = null): IrrevAction? {
        val action = resourceWords(id).firstNotNullOfOrNull { RESOURCE_WORDS[it] }
            ?: if (CALL_RESOURCE.containsMatchIn(id.substringAfterLast('/'))) IrrevAction.send else null
        if (action == IrrevAction.pay && screen != null && !hasPayResourceContext(screen)) return null
        return action
    }

    /**
     * 这个按钮是拨出键(0.7.2.12 电话选 A,先问卡用):按 [CALL] / 英文整词认名字,名字认不出时按 [CALL_RESOURCE] 认 resource-id。
     * 和 [matchName] 里电话那一支同一套口径,不另造词表。
     */
    fun isCall(name: String?, resourceId: String? = null): Boolean {
        val n = name?.filterNot(Char::isWhitespace)?.lowercase().orEmpty()
        if (n.isNotEmpty() && (CALL.matches(n) || lowerCallWord(n))) return true
        return resourceId?.substringAfterLast('/')?.let { CALL_RESOURCE.containsMatchIn(it) } == true
    }

    /** 英文拨出键整词:Call、Call now、Dial、Voice call、Video call(「Call log」不算)。 */
    private fun lowerCallWord(n: String): Boolean = n in setOf("call", "callnow", "dial", "voicecall", "videocall")

    /** 资源 ID 按 _ - . 和驼峰拆成的单词。 */
    private fun resourceWords(id: String): List<String> =
        id.substringAfterLast('/').replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").lowercase().split('_', '-', '.')

    /**
     * 改输入框里的字本身不会提交任何东西:点输入框(只是聚焦,框里的字是打进去的内容)、点框里没名字的小图标
     * (清空 ×、语音)或清空键,或紧挨着框、同一行、名字是清空一类的按钮,都是编辑。提交的是之后的回车、发送、搜索。
     */
    internal fun editsField(e: UiElement, s: ScreenSnapshot): Boolean {
        if (e.editable) return true
        if (e.bounds.size != 4) return false
        // GD-9: 搜索历史/最近搜索行上的删除图标(带 history/record id 或同行是历史标题)删的是 App 记录,绝不是输入框清空键
        if (e.resourceId?.let { resourceWords(it).any { w -> w in RECORD_IDS } } == true) return false
        val ecy = (e.bounds[1] + e.bounds[3]) / 2
        if (s.elements.any { other ->
                other !== e && !other.editable && other.bounds.size == 4 && ecy in other.bounds[1]..other.bounds[3] &&
                    RECORD_HEADINGS.containsMatchIn(Hant.fold(other.name))
            }) return false
        // 显示框(见 [textBox]):框本身、框里的字、框里的清空键都是编辑
        if (textBox(e, s)) return true
        val boxes = s.elements.filter { it !== e && it.bounds.size == 4 && textBox(it, s) && inside(e, it) }
        val fields = s.elements.filter { it.editable && it.bounds.size == 4 && it !== e } + boxes
        // 「删除按钮」「清除图标」一类:无障碍名带控件后缀,去掉后缀再比(0.7.2.1 回归 rm:小米应用商店搜索框旁的 × 叫「删除按钮」)
        val n = Hant.fold(e.name).filterNot(Char::isWhitespace).lowercase().let { raw ->
            WIDGET_SUFFIX.firstOrNull { raw.length > it.length && raw.endsWith(it) }?.let { raw.removeSuffix(it) } ?: raw
        }
        val clears = n in FIELD_CLEAR_WORDS || e.resourceId?.let { r -> "clear" in resourceWords(r) } == true
        // 框里不可点的字(显示框里的关键词)
        if (!e.clickable && boxes.isNotEmpty()) return true
        // 框里的「删除」「清除文本」(闲鱼搜索框里的 ×,无障碍描述就叫「删除」):只在框里面才算清空键,框外的「删除」照常判
        val clearsInside = clears || n in INSIDE_CLEAR_WORDS || e.resourceId?.let { r -> resourceWords(r).any { it in INSIDE_CLEAR_IDS } } == true
        if (clearsInside && fields.any { inside(e, it) }) return true
        // 框外紧贴搜索输入框右端、和框同一行的小图标叫「删除」(× 不在输入框 bounds 里):也是清空键。
        // 只认搜索框(端口认出的,或屏幕上部、宽度过 [SEARCH_BOX_MIN_W] 的可编辑框);图标要小(不超过 [CLEAR_ICON_MAX]),
        // 竖直中心落在框里,左边离框右端不超过 [FIELD_NEAR]。购物车数量框旁、列表行里的「删除」照常判。
        if (clearsInside && !clears && smallIcon(e)) {
            val cy = (e.bounds[1] + e.bounds[3]) / 2
            val searchBoxes = s.elements.filter { it.editable && it.bounds.size == 4 && it !== e &&
                (it.searchField || (width(it) >= SEARCH_BOX_MIN_W && it.bounds[1] <= BOX_TOP)) }
            if (searchBoxes.any { f -> cy in f.bounds[1]..f.bounds[3] && e.bounds[0] >= f.bounds[0] && e.bounds[0] <= f.bounds[2] + FIELD_NEAR }) return true
        }
        // 拨号盘号码框(resource-id digits)右边的退格键叫「删除」(0732 final-gate F-1,MEIZU 21):删的是框里的号码,是编辑
        if (clearsInside && fields.any { f -> f.resourceId?.let { "digits" in resourceWords(it) } == true &&
                e.bounds[1] < f.bounds[3] && e.bounds[3] > f.bounds[1] && e.bounds[0] >= f.bounds[0] }) return true
        // 框里没名字的小图标(清空 ×、语音):资源 ID 也说不出是发送一类时才算编辑;有名字的按钮(网页编辑区里的「发送」)照常判
        val bareIcon = n.isEmpty() && e.resourceId?.let { matchResource(it, s) } == null
        if ((clears || bareIcon) && fields.any { inside(e, it) }) return true
        if (!clears) return false
        val cy = (e.bounds[1] + e.bounds[3]) / 2
        return fields.any { f -> cy in f.bounds[1]..f.bounds[3] && e.bounds[0] >= f.bounds[0] - FIELD_NEAR && e.bounds[0] <= f.bounds[2] + FIELD_NEAR }
    }

    /**
     * 不可编辑、可点的「显示框」:很多 App 的搜索结果页顶上不放输入框,放一个显示当前关键词的可点框,点它才进搜索输入页
     * (闲鱼 keyword_container:无障碍名是关键词加框里清空 × 的描述,「电瓶车二手 删除」)。认它要同时满足:
     * 矮(一行);里面有一段不可点的字,框的名字就是这段字,至多前后多一个清空类的词;
     * 看得出是搜索、输入框(端口认出的搜索框、角色或资源 ID 里有 search/keyword/query/input,或同一行有搜索一类的按钮);
     * 不是「历史搜索」「最近搜索」一类的标题行(那一行的删除删的是 App 里的记录)。
     * 0.7.2.0 线上:点这个框、往框里打字都被当成「删除」,「删除前也先问我」开着时出了「要你同意:删除」卡。
     */
    internal fun textBox(c: UiElement, s: ScreenSnapshot): Boolean {
        if (c.editable || !c.clickable || c.bounds.size != 4 || height(c) > ROW_MAX_HEIGHT) return false
        val n = Hant.fold(c.name).filterNot(Char::isWhitespace).lowercase()
        if (n.isEmpty()) return false
        val ids = listOfNotNull(c.resourceId).flatMap(::resourceWords)
        if (ids.any { it in RECORD_IDS }) return false
        val texts = s.elements.filter { it !== c && !it.clickable && !it.editable && it.name.isNotBlank() && inside(it, c) }
        val shown = texts.firstOrNull { t ->
            val w = Hant.fold(t.name).filterNot(Char::isWhitespace).lowercase()
            val rest = when { n.startsWith(w) -> n.removePrefix(w); n.endsWith(w) -> n.removeSuffix(w); else -> null }
            rest != null && (rest.isEmpty() || rest in FIELD_CLEAR_WORDS || rest in INSIDE_CLEAR_WORDS)
        } ?: return false
        if (RECORD_HEADINGS.containsMatchIn(Hant.fold(shown.name))) return false
        if (c.searchField || "search" in c.role.lowercase() || ids.any { it in BOX_IDS }) return true
        // 没有资源 ID 时:只认屏幕上部、同一行有搜索一类按钮(图片搜索、搜索)的框
        if (c.bounds[1] > BOX_TOP) return false
        val cy = (c.bounds[1] + c.bounds[3]) / 2
        return s.elements.any { b ->
            b !== c && b.bounds.size == 4 && b.name.isNotBlank() && !inside(b, c) && cy in b.bounds[1]..b.bounds[3] &&
                SEARCH_FIELD.any { it in Hant.fold(b.name).lowercase() }
        }
    }

    /** [point]:按坐标点时的落点(0–999),交给 [withChildren] 取准点中的是哪几段字;按编号点为 null。 */
    private fun elementHit(e: UiElement, s: ScreenSnapshot, point: Pair<Int, Int>? = null): Irreversible? {
        if (entryStrip(e, s)) return null
        amountPad(s)?.let { if (inside(e, it)) return null }
        val badged = badgedEntry(e, s)
        for (x in withChildren(e, s, point)) {
            if (editsField(x, s)) continue
            if (badged && x !== e && badgeWord(x.name)) continue
            // 多选模式里的勾选框、装着它的那一行:只是勾选,判成删除时去掉勾选框那一段再判一次(0734 D10);别的种类照旧
            val action = matchName(x.name, s, x).let { a -> if (a == IrrevAction.delete) matchName(withoutSelectBox(x, s), s, x) else a }
                // 行名里的动作词来自行里另一个可点的小控件、点的又不是它:去掉那一段再判(0.7.3.7 G2,见 [withoutInnerControls])
                ?.let { a -> val own = withoutInnerControls(x, s); if (own == null) a else matchName(own, s, x) }
            action?.let { return Irreversible(it, x.name.trim()) }
            x.resourceId?.let { r -> matchResource(r, s)?.let { return Irreversible(it, r) } }
        }
        bottomBarBuy(e, s)?.let { return it }
        return null
    }

    private val CHECKBOX_ROLE = Regex("checkbox", RegexOption.IGNORE_CASE)

    /**
     * 一排并列入口里的一格(横滑的选项卡条、个人页的统计格):点它是换到那一页,不是名字里那个动作(0.7.3.7 G3,R4-11 j、k:
     * 拼多多「我的优惠券」选项卡「多多支付优惠」、转转「我的」页统计格「红包 5」都被判成下单)。看结构不看词:
     * 点的那一格(没名字的字就取包住它的最小可点块)和左右至少两格可点的上下对齐、互不重叠、名字都短;
     * 而且这一排在一条矮的可滚动条里(选项卡条),或每一格都是「名字 + 数字」(统计格)。
     * 支付类 App 里不认:钱包首页一排「转账」「付款码」入口照旧判(必拦矩阵)。
     */
    private fun entryStrip(e: UiElement, s: ScreenSnapshot): Boolean {
        if (ai.xianhuang.agent.core.action.PayApps.cashierOrBank(s.packageName)) return false
        val cell = (if (e.clickable) e else s.elements.filter { it.clickable && it.bounds.size == 4 && inside(e, it) }.minByOrNull(::area)) ?: return false
        val b = cell.bounds.takeIf { it.size == 4 && height(cell) <= TAB_BAR_MAX_HEIGHT } ?: return false
        if (shortEntry(cell.name) == null) return false
        val row = s.elements.filter { p ->
            p.clickable && p.bounds.size == 4 && (p === cell || apart(p, cell)) && shortEntry(p.name) != null &&
                kotlin.math.abs(p.bounds[1] - b[1]) <= ENTRY_ALIGN && kotlin.math.abs(p.bounds[3] - b[3]) <= ENTRY_ALIGN
        }
        if (row.size < ENTRY_MIN || row.any { a -> row.any { c -> a !== c && !apart(a, c) } }) return false
        // 统计格在页面上部;屏幕底下一排带数字的是操作栏(「删除 2」一类),不算
        if (b[3] < ENTRY_STATS_MAX_Y && row.all { shortEntry(it.name)!!.second }) return true
        return s.elements.any { c -> c.scrollable && c.bounds.size == 4 && height(c) <= TAB_BAR_MAX_HEIGHT && width(c) >= ROW_MIN_WIDTH && inside(cell, c) }
    }

    /** 一排入口里一格的名字:去掉末尾的数字后 1–8 个字(「多多支付优惠」「红包 5」);第二项是带没带数字。不是为 null。 */
    private fun shortEntry(name: String): Pair<String, Boolean>? {
        val n = Hant.fold(name).filterNot(Char::isWhitespace)
        val label = n.replace(ENTRY_COUNT, "")
        return if (label.length in 1..8 && label.none(Char::isDigit)) label to (label != n) else null
    }

    private val ENTRY_COUNT = Regex("\\d+(?:\\.\\d+)?[万wWkK]?\\+?$")
    private const val ENTRY_ALIGN = 15
    private const val ENTRY_MIN = 3
    private const val ENTRY_STATS_MAX_Y = 800

    /**
     * 多选模式里每行一个的勾选框。荣耀时钟长按闹钟进多选(RKY-AN10 真机读屏):每行一个 CheckBox,无障碍描述都叫「删除闹钟」,
     * 行的名字是里面各段字拼的,也带上这四个字;勾选 3:52、3:53 被判成删除,连拦带问(0734 D10)。
     * 点它只是勾选,删东西的是屏上另外那个「删除」按钮,它照常判。三条都要:角色是勾选框、名字按词表是删除(不是取消订单、解约);
     * 屏上至少还有一个同名的勾选框;屏上另有一个可点的、名字本身就是删除一类的按钮(不是勾选框,里面也不含这些勾选框)。
     * 只有一个勾选框、屏上找不到单独的删除按钮(没名字的垃圾桶图标)、角色是开关或普通按钮的,照常判。
     */
    private fun selectBox(e: UiElement, s: ScreenSnapshot): Boolean {
        if (!CHECKBOX_ROLE.containsMatchIn(e.role) || e.editable || e.bounds.size != 4) return false
        val n = e.name.trim()
        if (n.isEmpty() || matchName(n) != IrrevAction.delete) return false
        if (Irreversible(IrrevAction.delete, n).let { isCancelHit(it) || isRevokeServiceHit(it) }) return false
        val boxes = s.elements.filter { CHECKBOX_ROLE.containsMatchIn(it.role) && it.name.trim() == n }
        if (boxes.size < 2) return false
        return s.elements.any { b ->
            b.clickable && !CHECKBOX_ROLE.containsMatchIn(b.role) && b.bounds.size == 4 && boxes.none { inside(it, b) } &&
                withChildren(b, s).any { matchName(it.name) == IrrevAction.delete }
        }
    }

    /**
     * 可点的一行、一块的名字常是里面各段字拼起来的,有的段来自里面另一个可点的小控件:三星设置搜索页「最近搜索」一行叫
     * 「关于手机 删除 关于手机」,中间的「删除」是行尾删除图标(单独可点,名字「删除 关于手机」)的。点的是这一行
     * (落点、行的中心都不在那个小控件上:按坐标找到的是落点上最小的可点元素,落在小控件上找到的就是它自己),
     * 小控件的动作就不算这一行的:去掉这些小控件的名字再判(0.7.3.7 G2,R1-03:只读题点最近搜索被当删除拦了 2 次)。
     * 只认点名了这一行内容的附属控件(名字里带着行里那段字,「删除 关于手机」):它是这一行自带的按钮,点行本身不是点它;
     * 只写「删除」的垃圾桶、键(搜索历史标题栏、联系人号码行的删除键)和行自己的字(「删除记录」「确定删除？」)照常判。
     * 没有可去掉的为 null。
     */
    private fun withoutInnerControls(x: UiElement, s: ScreenSnapshot): String? {
        if (!x.clickable || x.bounds.size != 4 || x.name.isBlank()) return null
        val (cx, cy) = center(x) ?: return null
        val inner = s.elements.filter { c ->
            c !== x && c.clickable && c.name.isNotBlank() && c.bounds.size == 4 && inside(c, x) && area(c) < area(x) &&
                !contains(c, cx, cy) && c.name.trim() in x.name && matchName(c.name) != null &&
                s.elements.any { t -> t !== x && t !== c && !t.clickable && t.name.isNotBlank() && inside(t, x) && !inside(t, c) && t.name.trim() in c.name }
        }
        if (inner.isEmpty()) return null
        return inner.sortedByDescending { it.name.length }.fold(x.name) { n, c -> n.replace(c.name.trim(), " ") }
    }

    /**
     * 判名字前去掉多选勾选框(见 [selectBox])那一段:[x] 自己是勾选框时不判名字;[x] 是装着它的那一行
     * (可点、不高过一行、里面正好一个这样的勾选框)时只去掉勾选框的名字,行里别的字(「删除记录」一类)照常判。
     */
    private fun withoutSelectBox(x: UiElement, s: ScreenSnapshot): String {
        if (selectBox(x, s)) return ""
        if (!x.clickable || x.bounds.size != 4 || height(x) > ROW_MAX_HEIGHT) return x.name
        val box = s.elements.filter { it !== x && inside(it, x) && selectBox(it, s) }.singleOrNull() ?: return x.name
        return x.name.replace(box.name.trim(), " ")
    }

    /**
     * 底栏上有名字的可点块(名字只是价格,「补贴价仅剩6件¥16899」),里面不可点的字写着「品牌正品 免拼购买」:
     * 点下去直接进确认订单页(1a70953a 拼多多,没拦住)。底部区域([BUY_BAR_TOP] 以下)的可点块按里面的字再判一次下单、付款;
     * 领券购买一类([COUPON_ENTRY])不算。
     */
    private fun bottomBarBuy(e: UiElement, s: ScreenSnapshot): Irreversible? {
        // 名字有没有都判(真机树里那块 ViewGroup 没名字,里面的字也可能标成可点);整条底栏宽的大容器不判(点它落不到某一个按钮上)
        if (!e.clickable || e.bounds.size != 4 || e.bounds[1] < BUY_BAR_TOP || e.bounds[2] - e.bounds[0] > BUY_BLOCK_MAX_W ||
            e.bounds[3] - e.bounds[1] > BUY_BLOCK_MAX_H) return null
        return s.elements.asSequence()
            .filter { it !== e && it.name.isNotBlank() && inside(it, e) }
            .firstNotNullOfOrNull { x ->
                matchName(x.name)?.takeIf { it == IrrevAction.order || it == IrrevAction.pay }?.let { Irreversible(it, x.name.trim()) }
            }
    }
    /** 0–999 里底栏(立即购买、免拼购买、提交订单所在那一条)的上沿。 */
    private const val BUY_BAR_TOP = 880
    /** 0–999 里底栏上一个按钮块最宽多少;再宽是整条底栏的容器。 */
    private const val BUY_BLOCK_MAX_W = 750
    /** 底栏按钮块最高多少(0–999);再高是商品卡片(搜索结果里的卡片不按这条判)。 */
    private const val BUY_BLOCK_MAX_H = 100

    /**
     * 没名字的可点块落在一个有名字、名字本身不是不可逆动作的可点入口里(金刚区图标「百亿补贴」):
     * 它就是那个入口的图标,里面角标上的「红包」「充值」一类只认整词的付款词是促销角标,不是按钮。
     * 真机 XH2-013:淘宝首页坐标点到「百亿补贴」图标(角标写着「红包」),被判成付款要本人接管。
     * 「支付」「付款」一类强词照样判。
     */
    private fun badgedEntry(e: UiElement, s: ScreenSnapshot): Boolean {
        if (e.name.isNotBlank() || !e.clickable) return false
        return s.elements.any { a ->
            a !== e && a.clickable && a.name.isNotBlank() && inside(e, a) && area(a) > area(e) &&
                matchName(a.name) == null && a.resourceId?.let { matchResource(it, s) } == null
        }
    }

    /** 只认整词的付款词(红包、充值、买单……):角标上常见。 */
    private fun badgeWord(name: String): Boolean {
        val n = Hant.fold(name).filterNot(Char::isWhitespace).lowercase()
        return n in RED_PACKET || n in EXACT_PAY
    }

    private fun tapHit(
        args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot?,
        ocr: List<ai.xianhuang.agent.core.uistate.VisibleTextLine> = emptyList(),
    ): Irreversible? {
        val targets = tapTargets(args, snapshot, fresh)
        // 点的是输入框或它的清空键:编辑,不看模型写的 target(「清空搜索框」)
        if (targets.isNotEmpty() && targets.all { (e, s) -> editsField(e, s) }) return null
        // 筛选条的「清空 / 重置」(携程「以上是符合条件的酒店,修改可重新查询 … 清空」):清掉筛选条件,不删东西(farm s23-ctrip-hotel)
        if (targets.isNotEmpty() && targets.all { (e, s) -> clearsFilter(e, s) }) return null
        // 键盘(输入法或 App 自绘的数字键盘)上的退格键:删的是打进去的字(farm s23-t1-r12306:「键盘右下删除键(⊠)」)
        if (str(args, "ref") == null && listOf("target", "text", "seen").any { k -> str(args, k)?.let { KEYBOARD_BACKSPACE.containsMatchIn(it) } == true } &&
            targets.all { (e, _) -> e.name.isBlank() || KEYBOARD_BACKSPACE.containsMatchIn(e.name) }) return null
        // 按坐标点:落点一起带上,点在卡片的空白处时只算落点上的字(见 [withChildren])
        val point = if (str(args, "ref") == null) num(args, "x")?.let { x -> num(args, "y")?.let { y -> x to y } } else null
        for ((e, s) in targets) {
            val hit = elementHit(e, s, point) ?: continue
            // 命中的是整块容器拼起来的名字:按落点上的字再认一次,只用来换成真正点中的东西,不多拦
            val on = if (hit.matched == e.name.trim()) landedOn(e, s, point, ocr) else null
            if (on == null) return hit
            elementHit(on, s, point)?.let { return it }
            e.resourceId?.let { r -> matchResource(r, s)?.let { return Irreversible(it, r) } }
        }
        // 坐标点上没有带名字的元素(自绘界面、没名字的图标,看图找到的点常这样):按同一行的文字判
        // 点中的是勾选框、开关一类(购物车行前的勾选框):只是勾选,不按同一行的「删除」判(I-13)
        if (str(args, "ref") == null && targets.all { (e, s) -> withChildren(e, s, point).all { it.name.isBlank() } } &&
            targets.none { (e, _) -> toggleLike(e) }) {
            val s = fresh ?: snapshot
            val y = num(args, "y")
            if (s != null && y != null) rowHit(s, y)?.let { return it }
        }
        // 元素找不到、或是没有文字的图标时,模型自己写的 target 也算数;
        // 看图找到的点另带找的原文(text)和模型看到的字(seen),一样判
        return listOf("target", "text", "seen").firstNotNullOfOrNull { k ->
            str(args, k)?.let { t -> matchName(unquoted(t).replace(RELATIVE_PLACE, " "), fresh ?: snapshot)?.let { Irreversible(it, unquoted(t)) } }
        }
    }

    /**
     * 点中的是大块容器(超过整屏四分之一,[ai.xianhuang.agent.core.action.Landing] 同一口径),它的名字是里面各段字拼起来的,
     * 不是一个按钮(0.7.3.20:支付宝账单页整页一块,名字里有「转账」「退款」「缴费」这些筛选项,点底部没进树的「分析」被当成付款)。
     * 这时按落点上的字认:树里盖住落点的字,没有时取落点处的屏上文字。返回那段字对应的元素;
     * 不是这种容器、落点上读不出字、或容器的名字里写着提交订单、去支付这类成交按钮时为 null,照旧按容器的名字判。
     */
    private fun landedOn(
        e: UiElement, s: ScreenSnapshot, point: Pair<Int, Int>?, ocr: List<ai.xianhuang.agent.core.uistate.VisibleTextLine>,
    ): UiElement? {
        if (!e.clickable || e.name.isBlank() || !ai.xianhuang.agent.core.action.Landing.blank(e)) return null
        if (DEAL_BUTTON.containsMatchIn(Hant.fold(e.name).filterNot(Char::isWhitespace))) return null
        val at = point ?: center(e) ?: return null
        val text = ai.xianhuang.agent.core.action.Landing.text(e, s, at, ocr) ?: return null
        s.elements.filter { it !== e && it.name.trim() == text && contains(it, at.first, at.second) }.minByOrNull(::area)?.let { return it }
        val line = ai.xianhuang.agent.core.action.AskFirst.ocrAt(ocr, at.first, at.second) ?: return null
        return UiElement("", "text", text, at.first, at.second, line.bounds, null, clickable = false, editable = false, scrollable = false)
    }

    /** 成交、付款按钮上的字:整块容器的名字里有它,就不按落点处的字放过(宁可多问)。 */
    private val DEAL_BUTTON = Regex("提交订单|确认下单|立即下单|确认购买|立即购买|确认并?(?:支付|付款|转账)|立即(?:支付|付款|转账)|去(?:支付|付款|结算)|收银台|支付密码|请输入密码")

    /**
     * 整段被一对引号括着的(「移除」)去掉引号:按屏上文字找到的点,target 就是这样写的(Interfaces.byText)。
     * 复验3 honor_c4b 第 8 步:长按菜单的「移除」盖在一个图标上,落点上面积最小的可点元素是底下那个图标,名字判不出;
     * target「移除」带着引号对不上词表,这一下删除没被认出来,同意被作废,紧跟的确认框又问了一次。只去最外面那一对,里面的不动。
     */
    private fun unquoted(t: String): String {
        val s = t.trim()
        return if (s.length > 2 && QUOTE_PAIRS.any { (a, b) -> s.first() == a && s.last() == b && s.indexOf(b, 1) == s.length - 1 }) s.substring(1, s.length - 1).trim() else s
    }
    private val QUOTE_PAIRS = listOf('「' to '」', '『' to '』', '“' to '”', '"' to '"', '‘' to '’', '\'' to '\'')

    /**
     * 模型写的目标里「X 右上方 / 旁边 / 下面」那一段:说的是点在 X 附近,X 本身不是点的东西,不按 X 判
     * (0.7.3.7 G3,R4-11 g:高德「…红色购买按钮右上方」的没名字图标被判成下单)。「右上角的删除按钮」去掉的是位置,照旧按删除判。
     */
    private val RELATIVE_PLACE = Regex("[^，,。；;、]*?(?:右上方|左上方|右下方|左下方|右上角|左上角|右下角|左下角|旁边|上方|下方|左边|右边|左侧|右侧|附近|上面|下面|外侧|之外|以外)")

    /**
     * 点击作用的元素(连同它所在的那一屏):ref → 原读屏里的元素,加上此刻它中心位置上的元素;
     * 坐标 → 此刻那一点上最小的可点元素。
     */
    private fun tapTargets(args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot?): List<Pair<UiElement, ScreenSnapshot>> {
        val ref = str(args, "ref")
        if (ref != null) {
            val s = snapshot?.takeIf { it.snapshotId == str(args, "snapshotId") } ?: return emptyList()
            val e = s.elements.firstOrNull { it.ref == ref } ?: return emptyList()
            val now = fresh?.let { f -> center(e)?.let { (x, y) -> at(f, x, y) }?.let { it to f } }
            return listOfNotNull(e to s, now)
        }
        val s = fresh ?: snapshot ?: return emptyList()
        val x = num(args, "x") ?: return emptyList()
        val y = num(args, "y") ?: return emptyList()
        return listOfNotNull(at(s, x, y)?.let { it to s })
    }

    /**
     * 名字就是「清空 / 重置 / 清除筛选」的按钮,而它所在那一行(或它自己、同一行元素的资源 ID)说的是筛选、查询条件。
     * 「清空购物车」「全部删除」不是这几个字,照常判;那一行说的是购物车、记录、历史的也照常判。
     */
    internal fun clearsFilter(e: UiElement, s: ScreenSnapshot): Boolean {
        val n = Hant.fold(e.name).filterNot(Char::isWhitespace)
        if ((n !in FILTER_CLEAR_WORDS && !CLEAR_KEY.matches(n)) || e.bounds.size != 4) return false
        val cy = (e.bounds[1] + e.bounds[3]) / 2
        val row = s.elements.filter { it.bounds.size == 4 && cy in it.bounds[1]..it.bounds[3] && height(it) <= ROW_MAX_HEIGHT }
        val words = row.flatMap { listOfNotNull(Hant.fold(it.name), it.resourceId?.lowercase()) }
        if (words.any { w -> FILTER_NOT.any { it in w } }) return false
        if (words.any { w -> FILTER_CONTEXT.any { it in w } }) return true
        return filterPanelFooter(e, row, s)
    }

    /** 清掉条件的键:「清空 / 重置 / 清除」,前后只带「全部」「筛选」「条件」(「清空全部」「全部重置」「重置筛选」)。 */
    private val CLEAR_KEY = Regex("^(?:全部)?(?:清空|重置|清除)(?:全部)?(?:筛选|条件)?$")
    /** 提交键后面带的结果数:「确定(126家)」「完成（3）」。 */
    private val RESULT_COUNT = Regex("[(（]?\\d+[^()（）\\d]{0,3}[)）]?$")

    /** 筛选面板底栏的提交键:「确定 / 完成 / 应用」(可带结果数)、「查看 N 个结果」。 */
    private fun panelConfirm(n: String): Boolean = n.startsWith("查看") && n.endsWith("结果") || n.replace(RESULT_COUNT, "") in PANEL_CONFIRM_WORDS

    /**
     * 筛选面板底栏「清空 | 确定」(0.7.2.10 回归 7602 携程火车票高级筛选):那一行只有这两个字,
     * 说筛选的是面板标题「筛选」。认法:同一行有「确定 / 完成 / 查看结果」(可带结果数「确定 (12家)」),而且
     * 屏上有名字就是「筛选」一类的标题,或提交键带着结果数(按条件筛出几家,删除确认不会这样写),
     * 或面板自己(底栏所在、比一行高的那块弹层)写着价格、星级、排序一类的条件;
     * 面板上(找不到面板时整屏)没有购物车、记录、历史这类要删的东西。
     * 华住会价格下拉面板「清空全部 | 确定 (0家)」以前名字、提交键、标题三处都认不出,确认被拒后带着错的筛选条件失败了
     * (0.7.3.7 G3,R4-11 c);背后酒店卡上的「收藏」在找得到面板时不算。删除确认框「确定清空吗? 清空 | 确定」照旧拦。
     */
    private fun filterPanelFooter(e: UiElement, row: List<UiElement>, s: ScreenSnapshot): Boolean {
        val confirms = row.filter { it !== e && panelConfirm(Hant.fold(it.name).filterNot(Char::isWhitespace)) }
        if (confirms.isEmpty()) return false
        val panel = sheetOf(e, s, minHeight = ROW_MAX_HEIGHT)
        val names = (panel ?: s.elements).map { Hant.fold(it.name).filterNot(Char::isWhitespace) }
        if (names.any { w -> FILTER_NOT.any { it in w } }) return false
        if (s.elements.any { Hant.fold(it.name).filterNot(Char::isWhitespace) in PANEL_TITLES }) return true
        if (confirms.any { RESULT_COUNT.containsMatchIn(Hant.fold(it.name).filterNot(Char::isWhitespace)) }) return true
        return panel != null && searchConditionSheet(s.copy(elements = panel))
    }

    private val TOGGLE_ROLE = Regex("checkbox|switch(?!er)|toggle|radio|checkedtext|compoundbutton", RegexOption.IGNORE_CASE)

    /** 勾选框、开关一类:角色是这几种,或带勾选状态。 */
    private fun toggleLike(e: UiElement): Boolean =
        TOGGLE_ROLE.containsMatchIn(e.role) || UiStates.CHECKED in e.states

    /** 纵向跨过 [y] 的矮元素(一行里的文字、按钮)的名字里有没有不可逆的词。 */
    private fun rowHit(s: ScreenSnapshot, y: Int): Irreversible? =
        rowElements(s, y).filterNot { editsField(it, s) }.firstNotNullOfOrNull { e -> matchName(e.name, s, e)?.let { Irreversible(it, e.name.trim()) } }

    private fun rowElements(s: ScreenSnapshot, y: Int) = s.elements
        .filter { it.name.isNotBlank() && !it.editable && it.bounds.size == 4 && y in it.bounds[1]..it.bounds[3] && height(it) <= ROW_MAX_HEIGHT }

    private fun at(s: ScreenSnapshot, x: Int, y: Int): UiElement? {
        val under = s.elements.filter { contains(it, x, y) }
        val least = under.filter { it.clickable }.minByOrNull(::area) ?: return under.minByOrNull(::area)
        return panelKeyOver(least, under, s) ?: least
    }

    /**
     * 落点上最小的可点控件 [least] 其实压在筛选面板底栏的「确定」下面时,返回那个「确定」;不是为 null
     * (0.7.3.20,华住会筛选面板「清空全部 | 确定 (52家)」盖在首页的「新年卡 … 去购买」横幅上,两块只叠了一部分、横幅小一点,点「确定」被当成去买卡)。
     * 认法:那个键和 [least] 都含落点、谁也不包着谁,在界面树里排在后面,同一行有「重置 / 清空」([filterSheetConfirm])。
     * [least] 自己写着成交、付款的字([DEAL_BUTTON])时不换,照旧按它判。
     */
    private fun panelKeyOver(least: UiElement, under: List<UiElement>, s: ScreenSnapshot): UiElement? {
        if (DEAL_BUTTON.containsMatchIn(Hant.fold(least.name).filterNot(Char::isWhitespace))) return null
        return under.dropWhile { it !== least }.drop(1).lastOrNull { k ->
            k.clickable && !inside(k, least) && !inside(least, k) && generic(k.name.replace(COUNT_TAIL, "")) && filterSheetConfirm(k, s)
        }
    }
    /** 按钮上带的结果数:「确定 (52家)」「确定（181家）」。 */
    private val COUNT_TAIL = Regex("\\s*[(（][^()（）]*[)）]\\s*$")

    /**
     * 没有名字的可点容器连同落在它里面、不可点的文字子元素一起判;不可点的空白节点(如整屏的根)不展开。
     *
     * 按坐标点([point] 不为空)、而容器里还套着别的可点控件时,它是一张卡片(商品卡:标题、数量、价格各自能点),不是一个按钮:
     * 里面不可点的字是卡片的内容(「假一赔四」「极速退款」这类服务标签),只算落点上的那几段;落点上没有字就是点在卡片的空白处。
     * 0.7.3.10 回归 F1:确认订单页点「x1」数量,落点在数量按钮上沿外一点、落进整张商品卡,卡里的「极速退款」被当成了点的东西。
     * 容器里没有别的可点控件(按钮里的字是单独的文字节点)照旧整块算,点在字旁边也按那段字判。
     */
    private fun withChildren(e: UiElement, s: ScreenSnapshot, point: Pair<Int, Int>? = null): List<UiElement> {
        if (e.name.isNotBlank() || !e.clickable) return listOf(e)
        val texts = s.elements.filter { it !== e && !it.clickable && it.name.isNotBlank() && inside(it, e) }
        if (point == null || s.elements.none { it !== e && it.clickable && inside(it, e) }) return listOf(e) + texts
        return listOf(e) + texts.filter { contains(it, point.first, point.second) }
    }

    /**
     * 回车、确认键、空格作用在焦点上:焦点是输入框时,除非明确是搜索框,一律按发送算(空格只是打字,不算);
     * 焦点是按钮时按词表判;看不出焦点在哪时,屏上的输入框全是搜索框才放行,否则算命中。
     * type_text 给了 ref 时,作用的就是那个输入框。输入法的「搜索」回车键类型读不到,不作依据。
     */
    private fun enterHit(args: JsonObject, snapshot: ScreenSnapshot?, s: ScreenSnapshot?, key: Int): Irreversible? {
        val keyName = if (key == KEY_SPACE) "空格" else "回车"
        val ref = str(args, "ref")
        val field = if (ref == null) null
        else snapshot?.takeIf { it.snapshotId == str(args, "snapshotId") }?.elements?.firstOrNull { it.ref == ref }
        val target = if (field != null) KeyTarget.Element(field, toggle = false) else keyTarget(s)
        if (target is KeyTarget.Unclear) return Irreversible(IrrevAction.send, "$keyName:焦点不明")
        val focused = (target as? KeyTarget.Element)?.element
        if (focused != null) {
            if (focused.editable) {
                if (key == KEY_SPACE || isSearch(focused, s ?: snapshot)) return null
                // 开票、报销表单里填邮箱、抬头后回车只是跳到下一格,不是给谁发消息(「短信通知」「短信发送」是表单选项)
                if ((s ?: snapshot)?.let(::invoiceForm) == true) return null
                return Irreversible(IrrevAction.send, "$keyName:${label(focused)}")
            }
            // 焦点在开关、勾选框这一行上:回车、确认键、空格就是拨它(联想设置里回车把 WLAN 关了,0.6.12)
            if (target.toggle) return Irreversible(IrrevAction.other, "$keyName:改设置:${label(focused)}")
            return (s ?: snapshot)?.let { elementHit(focused, it) }
        }
        val fields = s?.elements?.filter { it.editable }.orEmpty()
        if (fields.isNotEmpty() && fields.all { isSearch(it, s) }) return null
        return Irreversible(IrrevAction.send, "$keyName:焦点不明")
    }

    /**
     * GD-2:这次回车命中 send 时,是否属于「明确的会话输入框」(只有这种情况才记进 send 账本;
     * 焦点不明、浏览器地址栏、地图终点框、搜索框等拦截照旧,不记进 send 账本,避免结尾误附「没能确认：发送」)。
     */
    fun isExplicitChatEnter(args: JsonObject, screen: ScreenSnapshot?, hit: Irreversible): Boolean {
        if ("焦点不明" in hit.matched) return false
        val s = screen ?: return false
        val ref = str(args, "ref")
        val field = if (ref != null) s.elements.firstOrNull { it.ref == ref } else null
        val target = if (field != null) KeyTarget.Element(field, toggle = false) else keyTarget(s)
        val focused = (target as? KeyTarget.Element)?.element ?: return false
        if (!focused.editable || isSearch(focused, s)) return false
        val hasSendButton = s.elements.any { b ->
            b !== focused && b.clickable && !b.editable &&
                (sendLike(b.name) || Hant.fold(b.name).filterNot(Char::isWhitespace) in setOf("评论", "回复"))
        }
        if (hasSendButton) return true
        if (focused.resourceId?.let { r -> resourceWords(r).any { it in CHAT_RESOURCE_WORDS } } == true) return true
        val hint = Hant.fold(listOfNotNull(focused.name.takeIf { focused.hint }, focused.placeholder).joinToString(" ")).lowercase()
        if (CHAT_HINTS.any { it in hint }) return true
        if (s.packageName in CHAT_PACKAGES && (focused.bounds.size != 4 || focused.bounds[1] >= 400)) return true
        return false
    }

    /**
     * 按元素自己的语义认搜索框:端口认出的搜索框控件、角色里有 search(网页 searchbox,安卓的搜索框控件类)、
     * 提示语(打了字也还在的那份,或此刻显示的)或资源 ID 里有搜索/地址/网址字样,或同一行有可点的「搜索」按钮。
     * 输入框里有字时名字就是打进去的字(「帮我搜索一下」是消息),只有提示语才看名字。在搜索框里回车是查找,可以撤回,不是发送。
     */
    private fun isSearch(e: UiElement, s: ScreenSnapshot?): Boolean {
        // 同一行有发送一类的按钮:是发消息的框(「搜索或提问」的聊天框),提示语说搜索也照样按发送判
        if (s != null && ElementContext.row(e, s).any { b -> b.clickable && !b.editable && sendLike(b.name) }) return false
        if (e.searchField || "search" in e.role.lowercase()) return true
        val hint = Hant.fold(listOfNotNull(e.name.takeIf { e.hint }, e.placeholder).joinToString(" ")).lowercase()
        if (SEARCH_FIELD.any { it in hint }) return true
        if (e.resourceId?.let { id ->
                resourceWords(id).any { it in SEARCH_RESOURCE_WORDS } ||
                    id.lowercase().let { "url_bar" in it || "location_bar" in it || "address_bar" in it }
            } == true) return true
        if (s == null || e.bounds.size != 4) return false
        return s.elements.any { b ->
            b !== e && b.clickable && !b.editable && b.bounds.size == 4 &&
                Hant.fold(b.name).filterNot(Char::isWhitespace).lowercase() in SEARCH_BUTTONS &&
                (b.bounds[1] + b.bounds[3]) / 2 in e.bounds[1]..e.bounds[3]
        }
    }

    /** 按钮上是发送一类的字(发送、发布、发表、send)。 */
    private fun sendLike(name: String): Boolean {
        val n = Hant.fold(name).filterNot(Char::isWhitespace).lowercase()
        if (n.isEmpty()) return false
        return sendWord(n) || n == "send" || n == "post"
    }

    /**
     * 横滑够长、起手点在列表行(宽的可点元素,本身不可滚动)上:很多 App 的列表这样删除一行。
     * 读屏里没有容器方向信息:只认出矮的可滚动区(轮播);整屏高的横向容器上的长滑仍会被拦(提示词里让模型改用短滑)。
     */
    private fun swipeHit(args: JsonObject, s: ScreenSnapshot?): Irreversible? {
        val (sx, sy) = horizontal(args) ?: return null
        s ?: return null
        // 前台是手机的桌面程序(端口按 HOME 解析的,不认包名):横滑是翻页,按住横拖是挪图标,桌面上没有「滑一行删掉」的列表。
        // 编辑态下缩小了的整页(三星 wsCellLayout,宽 692、高 566、可点、没名字)原来被当成列表行:S23 上翻页滑动、手势、
        // 拖动各 1 次被判成删「时钟」(桌面编辑复验 s23_c2b 步 27、28、38)。长按菜单、确认框上的「卸载」「移除」点它时照常按词表判
        if (s.launcher) return null
        // 起手点在矮的可滚动区里(横向轮播一类),是翻页不是删除
        if (s.elements.any { it.scrollable && contains(it, sx, sy) && height(it) < CAROUSEL_MAX_HEIGHT }) return null
        // 起手点所在最里层的可滚动区是不满屏的翻页容器(日历、ViewPager、轮播):横滑是翻月、翻页,不是删一行。
        // 美柚记录页日历 CalendarViewPager 高 467,上面盖一层同大小、可点、没名字的 View,旧判法把那层当列表行
        // (farm pld-meiyou-4 s3r9 a1/a3/a4/a5「swipe on @e52」)。只看最里层(同样大的都得是翻页容器),
        // 且不满屏:整屏 ViewPager 里套的消息列表、整屏 ViewPager 直接放的列表行照样拦。
        val scrollers = s.elements.filter { it.scrollable && contains(it, sx, sy) }
        val innermost = scrollers.minOfOrNull(::area)?.let { a -> scrollers.filter { area(it) == a } }.orEmpty()
        if (innermost.isNotEmpty() && innermost.all { pagerLike(it) && height(it) < PAGER_MAX_HEIGHT }) return null
        // 最里层是竖着滚的 ScrollView(放一整块内容,不是一行行的列表),外面还套着一层左右翻页的可滚动区(不是 ScrollView、不是列表):
        // 横滑交给外层翻页,不是删一行(0.7.3.7 R2 问题 2:小米天气按城市左右翻,起手在「分钟级降水」卡片上被当成滑删)。
        // 按类名认;里层是列表(RecyclerView、ListView)照拦(微信会话列表套在 ViewPager 里),只有一层 ScrollView 的也照拦
        if (innermost.any { VERTICAL_SCROLL.containsMatchIn(it.role) } && innermost.none { LIST_ROLE.containsMatchIn(it.role) } &&
            scrollers.any { o -> !VERTICAL_SCROLL.containsMatchIn(o.role) && !LIST_ROLE.containsMatchIn(o.role) }) return null
        // 起手在屏幕最上面的标题栏(高德的起点/终点栏):那里不是能滑动删除的列表(farm pld-t1-amap-transit)
        if (sy < SWIPE_HEADER_MAX_Y) return null
        val row = s.elements.filter { contains(it, sx, sy) && it.clickable && !it.scrollable && width(it) >= ROW_MIN_WIDTH }
            .minByOrNull(::area) ?: return null
        // 落点上最小的可点元素占了大半屏高:是全屏看图、视频一类的整页,不是列表里能滑删的一行(0.7.3.7 G3,R4-11 i:
        // 小红书全屏看图横滑翻图,可点的整页 FrameLayout 被当成列表行判删除,xhs-1 绕到 49 步失败)
        if (height(row) >= PAGE_ROW_MIN_HEIGHT) return null
        // 横滑的是一排分类标签(「网约车 未选中 出租车 未选中…」或三星健康「收藏 活动 睡眠 生命体征 正念 营养」):翻标签,不是删一行(GD-5)
        if (isTabBarRow(row, s)) return null
        if (isPageSection(row, innermost.firstOrNull(), s)) return null
        ai.xianhuang.agent.core.rules.Rules.hit("irrev.swipe_delete")
        return Irreversible(IrrevAction.delete, "swipe on ${label(row)}")
    }

    /**
     * GD-5: 判这一行是不是横向分类标签条：
     * - 含 ≥2 个「未选中/已选中」状态字样；或
     * - 在屏幕上部或下部、高度不超过标签高度，且一行有 ≥3 个短文字段（每段 ≤6 字）、不含时间/日期或金额。
     */
    private fun isTabBarRow(row: UiElement, s: ScreenSnapshot): Boolean {
        if (TAB_STATE.findAll(row.name).count() >= 2) return true
        if (row.bounds.size != 4) return false
        val inEdgeBand = row.bounds[1] < TAB_BAR_UPPER_MAX_Y || row.bounds[1] >= TAB_BAR_LOWER_MIN_Y
        if (!inEdgeBand || height(row) > TAB_BAR_MAX_HEIGHT) return false
        val byName = Hant.fold(row.name).trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val segments = if (byName.size >= 3) byName else s.elements
            .filter { it !== row && it.name.isNotBlank() && inside(it, row) }
            .map { Hant.fold(it.name).trim() }
            .distinct()
        if (segments.size < 3 || segments.any { it.length > TAB_BAR_SEGMENT_MAX_LEN }) return false
        val joined = segments.joinToString(" ")
        if (TAB_BAR_TIME_WORDS.containsMatchIn(joined) || AMOUNT.containsMatchIn(joined)) return false
        return true
    }

    /**
     * 这一行是页面上的一块,不是列表里能滑删的一条(0.7.3.20;12-23 到 12-25 1817 次运行里横滑被判成删除 7 次,没有一次真落在能删的数据上):
     * - 设置页(标题就是「设置」)里的一项是入口,划它不删东西(拼多多「先用后付设置」);
     * - 能滑删的是列表,列表里的行一个样。所在的滚动区里没有第二行和它同类、同宽、差不多高,却另有好几样能点的东西:
     *   是混排页面上单独的一条(拼多多个人中心「省钱月卡」、小红书评论区顶上「留下你的想法吧」)。
     * 照拦的:只剩一条的列表(滚动区里没有几样别的);带时间、标价的一行(会话、闹钟、购物车商品);没名字、看不出是什么的一行。
     */
    private fun isPageSection(row: UiElement, box: UiElement?, s: ScreenSnapshot): Boolean {
        // 标题在中间或靠左;右上角那个「设置」是进设置的图标(「我的」页、好友列表页),不算
        if (s.elements.any { e -> e.bounds.size == 4 && e.bounds[3] <= SETTINGS_TITLE_MAX_Y && (e.bounds[0] + e.bounds[2]) / 2 <= SETTINGS_TITLE_MAX_X && SETTINGS_TITLE.matches(e.name.trim()) }) return true
        if (box == null || row.name.isBlank() || TAB_BAR_TIME_WORDS.containsMatchIn(row.name) || PRICE_TAG.containsMatchIn(row.name)) return false
        val others = s.elements.filter { it !== row && it.clickable && !it.scrollable && inside(it, box) && !inside(it, row) && !inside(row, it) }
        // 滚到滚动区上下边、只露出半截的那一行量不出真高度,不拿高度比(滴滴地点历史、高德收藏夹最下面一行,控件树里压着「删除」键)
        fun cut(e: UiElement) = abs(e.bounds[1] - box.bounds[1]) <= CUT_ROW_EDGE || abs(e.bounds[3] - box.bounds[3]) <= CUT_ROW_EDGE
        return others.size >= SECTION_MIN_OTHERS && others.none { o ->
            o.role == row.role && abs(o.bounds[0] - row.bounds[0]) <= SAME_ROW_EDGE && abs(o.bounds[2] - row.bounds[2]) <= SAME_ROW_EDGE &&
                (cut(row) || cut(o) || height(o) * 2 >= height(row) && height(row) * 2 >= height(o))
        }
    }
    private val SETTINGS_TITLE = Regex("设置|設定|設置|Settings", RegexOption.IGNORE_CASE)
    private val PRICE_TAG = Regex("[¥￥$]\\s*\\d")
    /** 页面标题最低到哪、中心最靠右到哪(0–999)。 */
    private const val SETTINGS_TITLE_MAX_Y = 130
    private const val SETTINGS_TITLE_MAX_X = 600
    /** 滚动区里至少有这么多样别的可点的东西,才认得出是混排的页面。 */
    private const val SECTION_MIN_OTHERS = 3
    /** 同一种列表行左右边缘的误差(0–999)。 */
    private const val SAME_ROW_EDGE = 20
    /** 离滚动区上边、下边这么近,算被边缘截住的一行(0–999)。 */
    private const val CUT_ROW_EDGE = 3

    /** 控件类名或资源 ID 说明是横向翻页的容器(ViewPager、日历、轮播、横向滚动区)。 */
    /** 竖着滚的整块内容容器(ScrollView、NestedScrollView;横向的 HorizontalScrollView 不算)。 */
    private val VERTICAL_SCROLL = Regex("(?<!horizontal)scrollview$", RegexOption.IGNORE_CASE)
    /** 一行行的列表容器。 */
    private val LIST_ROLE = Regex("(?:recycler|list|grid)view$", RegexOption.IGNORE_CASE)

    private fun pagerLike(e: UiElement): Boolean {
        val words = (e.role + " " + (e.resourceId ?: "")).lowercase()
        return PAGER_WORDS.any { it in words }
    }

    /**
     * 单指路径的归一化坐标点(0–999);多指或格式不合法为 null。
     * 按住拖动(phone_drag,参数是 from / via / to)也是一条单指路径,和 phone_gesture 走同一套判法:
     * - 几乎没动的(原地长按)按点在那里判;
     * - 横向拉得够长的按滑动删除判(取离起点横向最远的那个点,中途拐出去再回来的也算),所以它不是绕过滑动删除判定的另一条路;
     * - 别的(桌面上挪图标:图标不是整行宽的列表行)不算删除。松手处不判——拖动中才冒出来的投放区(桌面顶上的「卸载」「移除」)
     *   动手前的读屏里没有,判不了;拖上去之后各家桌面和系统自己的确认框上的「卸载」「删除」,点它的那一下照常按词表判。
     */
    private fun singleGesturePath(args: JsonObject): List<Pair<Int, Int>>? {
        if (!args.containsKey("paths") && args.containsKey("from")) return dragPath(args)
        val paths = args["paths"] as? JsonArray ?: return null
        if (paths.size != 1) return null
        val raw = paths[0] as? JsonArray ?: return null
        if (raw.size < 2) return null
        val pts = ArrayList<Pair<Int, Int>>(raw.size)
        for (item in raw) {
            val pair = item as? JsonArray ?: return null
            if (pair.size != 2) return null
            val x = (pair[0] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.roundToInt() ?: return null
            val y = (pair[1] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.roundToInt() ?: return null
            pts += x to y
        }
        return pts
    }

    /** 按住拖动的参数换成一条路径:起点、途经点(每项前两个数,第三个是停留时长)、终点;格式不合法为 null。 */
    private fun dragPath(args: JsonObject): List<Pair<Int, Int>>? {
        fun xy(e: kotlinx.serialization.json.JsonElement?): Pair<Int, Int>? {
            val a = e as? JsonArray ?: return null
            if (a.size < 2) return null
            val x = (a[0] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.roundToInt() ?: return null
            val y = (a[1] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.roundToInt() ?: return null
            return x to y
        }
        val from = xy(args["from"]) ?: return null
        val to = xy(args["to"]) ?: return null
        val via = (args["via"] as? JsonArray).orEmpty().map { xy(it) ?: return null }
        return listOf(from) + via + to
    }

    /** 单指小位移手势的落点(0–999);多指或长滑为 null。供不可逆判定与目标解析共用(GD-1)。 */
    fun gestureTapPoint(args: JsonObject): Pair<Int, Int>? {
        val pts = singleGesturePath(args) ?: return null
        val spanX = pts.maxOf { it.first } - pts.minOf { it.first }
        val spanY = pts.maxOf { it.second } - pts.minOf { it.second }
        if (spanX > GESTURE_TAP_MAX_SPAN || spanY > GESTURE_TAP_MAX_SPAN) return null
        return ((pts.first().first + pts.last().first) / 2) to ((pts.first().second + pts.last().second) / 2)
    }

    /** 单指横向长滑手势换算成 swipe 参数;不是横向长滑为 null(GD-1)。 */
    private fun gestureSwipeArgs(args: JsonObject): JsonObject? {
        val pts = singleGesturePath(args) ?: return null
        val start = pts.first()
        // 按住拖动取离起点横向最远的点(见 [singleGesturePath]);多点手势照旧取终点
        val end = if (args.containsKey("paths")) pts.last() else pts.maxByOrNull { abs(it.first - start.first) } ?: pts.last()
        val dx = abs(end.first - start.first)
        val dy = abs(end.second - start.second)
        if (dx < SWIPE_DELETE_MIN || dx <= dy) return null
        return buildJsonObject {
            put("startX", start.first); put("startY", start.second)
            put("endX", end.first); put("endY", end.second)
        }
    }

    /** 多点手势的不可逆判定(GD-1):单指小位移按 tap 判,单指横向长滑按 swipe 判。 */
    private fun gestureHit(
        args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot?, ocr: List<ai.xianhuang.agent.core.uistate.VisibleTextLine>,
    ): Irreversible? {
        gestureTapPoint(args)?.let { (x, y) ->
            return tapHit(buildJsonObject { put("x", x); put("y", y) }, snapshot, fresh, ocr)
        }
        gestureSwipeArgs(args)?.let { swipeArgs ->
            return swipeHit(swipeArgs, fresh ?: snapshot)
        }
        return null
    }

    /** 够长的横滑的起点(0–999);不是横滑或不够长为 null。scroll 按分发器的换算算出手指起点。 */
    private fun horizontal(args: JsonObject): Pair<Int, Int>? {
        if (args.containsKey("startX")) {
            val x1 = num(args, "startX") ?: return null; val y1 = num(args, "startY") ?: return null
            val x2 = num(args, "endX") ?: return null; val y2 = num(args, "endY") ?: return null
            val dx = abs(x2 - x1)
            return if (dx >= SWIPE_DELETE_MIN && dx > abs(y2 - y1)) x1 to y1 else null
        }
        val dir = str(args, "direction") ?: return null
        if (dir != "left" && dir != "right") return null
        val dist = min(650, (num(args, "amount") ?: 3) * 100)
        if (dist < SWIPE_DELETE_MIN) return null
        val cx = num(args, "x") ?: 500; val cy = num(args, "y") ?: 500
        val dx = if (dir == "left") dist else -dist
        return max(50, min(949, (cx - dx / 2.0).roundToInt())) to cy
    }

    private fun key(args: JsonObject): Int? = str(args, "key")?.let(PressKeys::resolve)

    private fun label(e: UiElement) = e.name.trim().ifEmpty { e.resourceId ?: e.ref }

    private fun center(e: UiElement): Pair<Int, Int>? =
        if (e.bounds.size != 4) null else (e.bounds[0] + e.bounds[2]) / 2 to (e.bounds[1] + e.bounds[3]) / 2

    private fun contains(e: UiElement, x: Int, y: Int) =
        e.bounds.size == 4 && x in e.bounds[0]..e.bounds[2] && y in e.bounds[1]..e.bounds[3]

    private fun inside(child: UiElement, parent: UiElement): Boolean {
        val c = child.bounds; val p = parent.bounds
        return c.size == 4 && p.size == 4 && c[0] >= p[0] && c[1] >= p[1] && c[2] <= p[2] && c[3] <= p[3]
    }

    private fun height(e: UiElement) = if (e.bounds.size != 4) 0 else e.bounds[3] - e.bounds[1]

    private fun width(e: UiElement) = if (e.bounds.size != 4) 0 else e.bounds[2] - e.bounds[0]

    private fun area(e: UiElement): Long =
        if (e.bounds.size != 4) Long.MAX_VALUE else (e.bounds[2] - e.bounds[0]).toLong() * (e.bounds[3] - e.bounds[1])

    private fun str(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** 和 tap 一样容忍 [a,b](取中点)。 */
    private fun num(o: JsonObject, k: String): Int? {
        fun d(e: JsonElement?) = (e as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
        val v = o[k]
        if (v is JsonArray && v.size == 2) {
            val a = d(v[0]); val b = d(v[1])
            if (a != null && b != null) return ((a + b) / 2).roundToInt()
        }
        return d(v)?.roundToInt()
    }

    private fun bool(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase() == "true"
}
