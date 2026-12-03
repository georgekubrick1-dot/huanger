package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.uistate.CdpKeys
import ai.xianhuang.agent.core.uistate.KeyCombo
import ai.xianhuang.agent.core.uistate.KeyModifier
import ai.xianhuang.agent.core.uistate.ScreenDiagnosis
import ai.xianhuang.agent.core.uistate.ElementContext
import ai.xianhuang.agent.core.uistate.Hant
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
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

    /** 改动前的强词判定:取消订单仍算下单。只给「同屏上下文」用,保持原来的判定不变。 */
    private fun strongOrCancel(label: String): IrrevAction? =
        strong(label) ?: if (cancelOrder(label)) IrrevAction.order else null
    private val STATUS_PREFIXES = listOf('待', '已')
    val STATUS_SUFFIXES = listOf("成功", "记录", "售后", "明细", "方式", "列表", "中心", "入口", "码")

    /** 这些付款词只认按钮本身,或前面是「立即」「确认」「去」(「充值中心」「话费充值」「优惠买单」是入口,不算)。 */
    val EXACT_PAY = listOf("收银台", "买单", "充值", "储值", "提现", "转出", "打赏", "缴费", "捐赠", "捐款")
    private val EXACT_PAY_PREFIXES = listOf("", "立即", "确认", "去")

    /** 红包只认按钮上的这几种说法(「微信红包」一类是聊天里的气泡)。 */
    val RED_PACKET = listOf("红包", "发红包", "塞钱进红包")

    /** 中文:等于词,或以词开头且只多出几个字(如「发送(1)」)。 */
    val PREFIX_WORDS: Map<IrrevAction, List<String>> = linkedMapOf(
        IrrevAction.send to listOf("发送", "传送", "发布", "发表"),
        IrrevAction.delete to listOf("清空", "移除", "注销", "退出群聊"),
        IrrevAction.order to listOf("提交订单"),
    )
    private const val PREFIX_SLACK = 4
    /** 订单提交组合按钮，不泛化「确认」、查看订单或提交说明。前后可带金额(拼多多「提交订单 ¥27999」,0727 cmpcard)。 */
    private val ORDER_COMMIT = Regex("(?:[¥￥]?\\d+(?:\\.\\d{1,2})?元?)?(?:确认(?:并)?|同意并)?提交订单(?:并(?:支付|付款)|并确认(?:支付|付款))?[。！!]?(?:[¥￥]\\d+(?:\\.\\d{1,2})?|\\d+(?:\\.\\d{1,2})?元)?" )

    /** 等于词,或后面只跟标点(「评论(23)」「回复 3」是入口和计数,不算)。 */
    val PUNCT_WORDS: Map<IrrevAction, List<String>> = linkedMapOf(IrrevAction.send to listOf("评论", "回复"))

    /** 领券、看券的商品页入口:只领券、开规格面板,不提交订单(名字已去空白、转小写)。 */
    internal val COUPON_ENTRY = Regex("^(?:领券|用券|券后|领劵)(?:购买|购)[。！!]?$")

    /**
     * 订座、订位、预订的提交键(0727 S4 高德:底栏整条按钮叫「2人，今日15:00，大厅 · 立即订座」,词表里没有,
     * 点下去订座就提交了,没过关卡、也没留审批记录,回复说「没有提交」)。只认「立即 / 确认 / 提交 / 马上」开头的这几种说法,
     * 前面可带一段用「·」「|」「，」隔开的人数、时间、区域摘要,后面可带金额;店铺页的「在线订座」「订座」入口只是打开选时段的面板,不算。
     */
    private val BOOKING_COMMIT = Regex("^(?:.{0,40}[·•|｜，,:：])?(?:立即|确认|提交|马上)(?:订座|订位|预订|预定)(?:[¥￥]\\d+(?:\\.\\d{1,2})?)?[。！!]?$")

    /** 等于词,或前面是「立即」「确认」。 */
    val BOOKING_WORDS = listOf("预约", "报名")
    private val BOOKING_PREFIXES = listOf("", "立即", "确认")

    /** 只认完全相等:「提交搜索」一类不拦。 */
    val SUBMIT_WORDS = listOf("提交", "确认提交", "送出", "submit")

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

    /**
     * 商品卡片上的销量说法(「3万+人付款」「1000+人购买」「200人已下单」「已售」):是页面内容,不是按钮。
     * 真机 XH2-013:点淘宝搜索结果卡片「维达…5.01元 3万+人付款」被判成付款,子任务进不了商品页。
     */
    internal val SALES_COUNT = Regex("\\d+(?:\\.\\d+)?[万千百wW]?\\+?\\s*人(?:已|在)?(?:付款|购买|下单|支付|买过|结算)")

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

    /** 输入框明确是搜索框才不算发送:其余输入框里回车一律按发送拦。提示语里找这些字,资源 ID 里按单词找 search。 */
    private val SEARCH_FIELD = listOf("search", "搜索", "搜寻")
    private val SEARCH_BUTTONS = setOf("搜索", "搜寻", "search")

    private const val KEY_ENTER = 66
    private const val KEY_NUMPAD_ENTER = 160
    private const val KEY_DPAD_CENTER = 23
    private const val KEY_SPACE = 62
    private const val KEY_DEL = 67
    private const val KEY_FORWARD_DEL = 112
    private val ACTIVATING_KEYS = setOf(KEY_ENTER, KEY_NUMPAD_ENTER, KEY_DPAD_CENTER, KEY_SPACE)

    /** 横滑超过屏宽这个比例(0–999)、从列表行上起手,按「滑动删除」算。 */
    private const val SWIPE_DELETE_MIN = 400
    /** 宽度超过这个(0–999)的可点元素算列表行。 */
    private const val ROW_MIN_WIDTH = 600
    /** 比这高(0–999)的元素不算「同一行」(容器、大段文字)。 */
    private const val ROW_MAX_HEIGHT = 150
    /** 比这矮(0–999)的可滚动区按轮播算。 */
    private const val CAROUSEL_MAX_HEIGHT = 400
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

    /** null = 不是不可逆操作。 */
    fun classify(target: GateTarget?, args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot? = null): Irreversible? {
        if (!needsCheck(target, args)) return null
        return when (target) {
            GateTarget.Tap, GateTarget.FileControl -> tapHit(args, snapshot, fresh)
            GateTarget.Enter -> (if (atPoint(args)) tapHit(args, snapshot, fresh) else null)
                ?: if (bool(args, "pressEnter")) enterHit(args, snapshot, fresh ?: snapshot, KEY_ENTER) else null
            GateTarget.Key -> enterHit(args, snapshot, fresh ?: snapshot, key(args)!!)
            GateTarget.Swipe -> swipeHit(args, fresh ?: snapshot)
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
            .sortedBy { c -> center(c)?.let { (x, y) -> abs(x - on.centerX).toLong() + abs(y - on.centerY) } ?: Long.MAX_VALUE }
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
            .sortedBy { c -> center(c)?.let { (x, y) -> abs(x - on.centerX).toLong() + abs(y - on.centerY) } ?: Long.MAX_VALUE }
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
        if (ORDER_COMMIT.matches(n)) return if (n.contains("支付") || n.contains("付款")) IrrevAction.pay else IrrevAction.order
        if (n in SUBMIT_WORDS) return IrrevAction.submit
        if (contacts(raw)) return IrrevAction.submit
        if (n in RED_PACKET) return IrrevAction.pay
        if (EXACT_PAY.any { w -> EXACT_PAY_PREFIXES.any { n == it + w } }) return IrrevAction.pay
        // 领券、看券的入口(淘宝详情页「领券购买」):领券并打开规格面板,还没提交订单,不算下单付款(1a70953a)。
        // 领不领券归「用户说没说」那道闸([ai.xianhuang.agent.core.action.UserAsked]);提交订单、去支付照常拦
        if (COUPON_ENTRY.matches(n)) return null
        strong(raw)?.let { return it }
        if (cancelOrder(raw)) return IrrevAction.delete
        for ((action, words) in PREFIX_WORDS) for (w in words) {
            if (action == IrrevAction.order) continue // ORDER_COMMIT handles bounded order labels above.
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
            if (hit != null && filterSheetConfirm(hit, screen)) return null
            if (searchConditionSheet(screen)) return null
            if (hit != null && datePickerConfirm(hit, screen)) return null
            return contextAction(screen, hit)
        }
        return null
    }

    /** 筛选面板底部「重置 | 完成/确定」里的那个确认:只是收起面板套用筛选,不提交任何东西。 */
    private val RESET_WORDS = setOf("重置", "清空筛选", "重置筛选", "reset")

    /**
     * 被点的通用确认键同一行有「重置」(筛选、排序面板的标准底栏):是套用筛选。
     * 真机 XH2-013:淘宝筛选面板填了价格区间点「完成」,背后商品卡片的「价格为3元」被当成金额,判成下单拦下。
     */
    private fun filterSheetConfirm(hit: UiElement, s: ScreenSnapshot): Boolean {
        if (hit.bounds.size != 4) return false
        val cy = (hit.bounds[1] + hit.bounds[3]) / 2
        return s.elements.any { r ->
            r !== hit && r.bounds.size == 4 && cy in r.bounds[1]..r.bounds[3] &&
                Hant.fold(r.name).filterNot(Char::isWhitespace).lowercase() in RESET_WORDS
        }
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
    /** 滚轮的无障碍项(支付宝/H5 滚轮:「当前选择的是：10」「选择上一项：9」「选择下一项：11」)。 */
    private val PICKER_WHEEL = Regex("^(?:当前选择的是|选择上一项|选择下一项|當前選擇的是)[：:]")
    /** 真正成交、验密、收银台的字样:有任何一个就不按时间选择器放行(不含「先用后付」「分期付款」这类统计标签)。 */
    private val PICKER_DEAL_WORDS = Regex("合计|实付|应付|总计|提交订单|去支付|立即支付|确认支付|确认付款|立即付款|支付方式|付款方式|收银台|支付密码|输入密码|免密支付|下单")

    /**
     * 时间选择器(年月滚轮)弹层:标题是「选择时间/日期/月份」,屏上有滚轮项(「当前选择的是：N」),
     * 没有收银台、实付、去支付、提交订单一类成交字样,也没有付款/下单强词按钮。只改查询区间,不扣钱。
     */
    fun datePickerSheet(s: ScreenSnapshot): Boolean {
        val texts = s.elements.map { Hant.fold(it.name).filterNot(Char::isWhitespace) }.filter { it.isNotEmpty() }
        if (texts.none { PICKER_TITLE.matches(it) }) return false
        if (texts.count { PICKER_WHEEL.containsMatchIn(it) } < 1) return false
        if (texts.any { PICKER_DEAL_WORDS.containsMatchIn(it) }) return false
        if (s.elements.any { e -> strongOrCancel(e.name).let { it == IrrevAction.pay || it == IrrevAction.order } }) return false
        return ScreenDiagnosis.paymentText(s.elements.map { it.name }) == null
    }

    /**
     * 被点的通用确认键是时间选择器弹层标题栏上的那个(和「选择时间」同一行)。
     * G5 11-24 真机 13r-zfb-11:支付宝收支分析切月份的「确定」被当成付款拦下(页面上有「494.16元」「先用后付 0」)。
     */
    private fun datePickerConfirm(hit: UiElement, s: ScreenSnapshot): Boolean {
        if (hit.bounds.size != 4 || !datePickerSheet(s)) return false
        val cy = (hit.bounds[1] + hit.bounds[3]) / 2
        return s.elements.any { t ->
            t !== hit && t.bounds.size == 4 && cy in t.bounds[1]..t.bounds[3] && PICKER_TITLE.matches(Hant.fold(t.name).filterNot(Char::isWhitespace))
        }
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

    /** 短名字整体、或拼起来的名字的每一段里出现强词;先去掉职业里的业务词、付款方式一类的词。 */
    private fun strong(label: String): IrrevAction? {
        val folded = withoutFinancialJobTerms(Hant.fold(label))
        for (p in listOf(folded) + folded.split(Regex("\\s+"))) {
            var t = p.filterNot(Char::isWhitespace).replace(PAYMENT_ADS, "").replace(SALES_COUNT, "")
            EXCLUDED.forEach { t = t.replace(it, "") }
            if (t.isEmpty() || t.length > STRONG_MAX_LEN) continue
            STRONG.entries.firstOrNull { (w, _) -> occurrences(t, w).any { actionAt(t, w, it) } }?.let { return it.value }
        }
        return null
    }

    private fun occurrences(t: String, w: String) = generateSequence(t.indexOf(w).takeIf { it >= 0 }) { i -> t.indexOf(w, i + 1).takeIf { it >= 0 } }

    /** 这一处是动作,不是状态:前面不是「待」「已」,后面(跳过标点)不是状态词。 */
    private fun actionAt(t: String, w: String, i: Int): Boolean {
        if (i > 0 && t[i - 1] in STATUS_PREFIXES) return false
        val rest = t.substring(i + w.length).dropWhile { !it.isLetterOrDigit() }
        return STATUS_SUFFIXES.none { rest.startsWith(it) }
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
        val found = screen.elements.mapNotNull { strongOrCancel(it.name) }
        if (IrrevAction.pay in found) return IrrevAction.pay
        found.firstOrNull { it != IrrevAction.order }?.let { return it }
        val shown = screen.elements.filter { !it.editable && !it.hint }
        val scrollables = screen.elements.filter { it.scrollable }
        val amount = shown.any { e ->
            // 合计一类字样总算(金额可能拆在后面几段里,也可能还没加载出数);别的按整行拼起来认金额
            TOTAL_LABELS.any { it in Hant.fold(e.name) } ||
                (AMOUNT.containsMatchIn(rowText(e, shown)) && scrollables.none { s -> inside(e, s) && hit != null && !inside(hit, s) })
        }
        if (amount && paySheet(shown)) return IrrevAction.pay
        return if (IrrevAction.order in found || amount) IrrevAction.order else null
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

    private fun matchResource(id: String): IrrevAction? = resourceWords(id).firstNotNullOfOrNull { RESOURCE_WORDS[it] }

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
        // 框里没名字的小图标(清空 ×、语音):资源 ID 也说不出是发送一类时才算编辑;有名字的按钮(网页编辑区里的「发送」)照常判
        val bareIcon = n.isEmpty() && e.resourceId?.let(::matchResource) == null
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

    private fun elementHit(e: UiElement, s: ScreenSnapshot): Irreversible? {
        val badged = badgedEntry(e, s)
        for (x in withChildren(e, s)) {
            if (editsField(x, s)) continue
            if (badged && x !== e && badgeWord(x.name)) continue
            matchName(x.name, s, x)?.let { return Irreversible(it, x.name.trim()) }
            x.resourceId?.let { r -> matchResource(r)?.let { return Irreversible(it, r) } }
        }
        bottomBarBuy(e, s)?.let { return it }
        return null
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
                matchName(a.name) == null && a.resourceId?.let(::matchResource) == null
        }
    }

    /** 只认整词的付款词(红包、充值、买单……):角标上常见。 */
    private fun badgeWord(name: String): Boolean {
        val n = Hant.fold(name).filterNot(Char::isWhitespace).lowercase()
        return n in RED_PACKET || n in EXACT_PAY
    }

    private fun tapHit(args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot?): Irreversible? {
        val targets = tapTargets(args, snapshot, fresh)
        // 点的是输入框或它的清空键:编辑,不看模型写的 target(「清空搜索框」)
        if (targets.isNotEmpty() && targets.all { (e, s) -> editsField(e, s) }) return null
        // 筛选条的「清空 / 重置」(携程「以上是符合条件的酒店,修改可重新查询 … 清空」):清掉筛选条件,不删东西(farm s23-ctrip-hotel)
        if (targets.isNotEmpty() && targets.all { (e, s) -> clearsFilter(e, s) }) return null
        // 键盘(输入法或 App 自绘的数字键盘)上的退格键:删的是打进去的字(farm s23-t1-r12306:「键盘右下删除键(⊠)」)
        if (str(args, "ref") == null && listOf("target", "text", "seen").any { k -> str(args, k)?.let { KEYBOARD_BACKSPACE.containsMatchIn(it) } == true } &&
            targets.all { (e, _) -> e.name.isBlank() || KEYBOARD_BACKSPACE.containsMatchIn(e.name) }) return null
        for ((e, s) in targets) elementHit(e, s)?.let { return it }
        // 坐标点上没有带名字的元素(自绘界面、没名字的图标,看图找到的点常这样):按同一行的文字判
        if (str(args, "ref") == null && targets.all { (e, s) -> withChildren(e, s).all { it.name.isBlank() } }) {
            val s = fresh ?: snapshot
            val y = num(args, "y")
            if (s != null && y != null) rowHit(s, y)?.let { return it }
        }
        // 元素找不到、或是没有文字的图标时,模型自己写的 target 也算数;
        // 看图找到的点另带找的原文(text)和模型看到的字(seen),一样判
        return listOf("target", "text", "seen").firstNotNullOfOrNull { k ->
            str(args, k)?.let { t -> matchName(t, fresh ?: snapshot)?.let { Irreversible(it, t.trim()) } }
        }
    }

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
        if (n !in FILTER_CLEAR_WORDS || e.bounds.size != 4) return false
        val cy = (e.bounds[1] + e.bounds[3]) / 2
        val row = s.elements.filter { it.bounds.size == 4 && cy in it.bounds[1]..it.bounds[3] && height(it) <= ROW_MAX_HEIGHT }
        val words = row.flatMap { listOfNotNull(Hant.fold(it.name), it.resourceId?.lowercase()) }
        if (words.any { w -> FILTER_NOT.any { it in w } }) return false
        if (words.any { w -> FILTER_CONTEXT.any { it in w } }) return true
        return n in PANEL_CLEAR_WORDS && filterPanelFooter(e, row, s)
    }

    /**
     * 筛选面板底栏「清空 | 确定」(0.7.2.10 回归 7602 携程火车票高级筛选):那一行只有这两个字,
     * 说筛选的是面板标题「筛选」。认法:同一行有「确定 / 完成 / 查看结果」,屏上有名字就是「筛选」一类的标题,
     * 而且屏上没有购物车、记录、历史这类要删的东西。
     */
    private fun filterPanelFooter(e: UiElement, row: List<UiElement>, s: ScreenSnapshot): Boolean {
        val confirm = row.any { it !== e && Hant.fold(it.name).filterNot(Char::isWhitespace).let { n -> n in PANEL_CONFIRM_WORDS || n.startsWith("查看") && n.endsWith("结果") } }
        if (!confirm) return false
        val names = s.elements.map { Hant.fold(it.name).filterNot(Char::isWhitespace) }
        if (names.any { w -> FILTER_NOT.any { it in w } }) return false
        return names.any { it in PANEL_TITLES }
    }

    /** 纵向跨过 [y] 的矮元素(一行里的文字、按钮)的名字里有没有不可逆的词。 */
    private fun rowHit(s: ScreenSnapshot, y: Int): Irreversible? =
        rowElements(s, y).filterNot { editsField(it, s) }.firstNotNullOfOrNull { e -> matchName(e.name, s, e)?.let { Irreversible(it, e.name.trim()) } }

    private fun rowElements(s: ScreenSnapshot, y: Int) = s.elements
        .filter { it.name.isNotBlank() && !it.editable && it.bounds.size == 4 && y in it.bounds[1]..it.bounds[3] && height(it) <= ROW_MAX_HEIGHT }

    private fun at(s: ScreenSnapshot, x: Int, y: Int): UiElement? {
        val under = s.elements.filter { contains(it, x, y) }
        return under.filter { it.clickable }.minByOrNull(::area) ?: under.minByOrNull(::area)
    }

    /** 没有名字的可点容器连同落在它里面、不可点的文字子元素一起判;不可点的空白节点(如整屏的根)不展开。 */
    private fun withChildren(e: UiElement, s: ScreenSnapshot): List<UiElement> {
        if (e.name.isNotBlank() || !e.clickable) return listOf(e)
        return listOf(e) + s.elements.filter { it !== e && !it.clickable && it.name.isNotBlank() && inside(it, e) }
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
     * 按元素自己的语义认搜索框:端口认出的搜索框控件、角色里有 search(网页 searchbox,安卓的搜索框控件类)、
     * 提示语(打了字也还在的那份,或此刻显示的)或资源 ID 里有搜索字样,或同一行有可点的「搜索」按钮。
     * 输入框里有字时名字就是打进去的字(「帮我搜索一下」是消息),只有提示语才看名字。在搜索框里回车是查找,可以撤回,不是发送。
     */
    private fun isSearch(e: UiElement, s: ScreenSnapshot?): Boolean {
        // 同一行有发送一类的按钮:是发消息的框(「搜索或提问」的聊天框),提示语说搜索也照样按发送判
        if (s != null && ElementContext.row(e, s).any { b -> b.clickable && !b.editable && sendLike(b.name) }) return false
        if (e.searchField || "search" in e.role.lowercase()) return true
        val hint = Hant.fold(listOfNotNull(e.name.takeIf { e.hint }, e.placeholder).joinToString(" ")).lowercase()
        if (SEARCH_FIELD.any { it in hint } || e.resourceId?.let { "search" in resourceWords(it) } == true) return true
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
        return PREFIX_WORDS.getValue(IrrevAction.send).any { n.startsWith(it) && n.length <= it.length + PREFIX_SLACK } || n == "send" || n == "post"
    }

    /**
     * 横滑够长、起手点在列表行(宽的可点元素,本身不可滚动)上:很多 App 的列表这样删除一行。
     * 读屏里没有容器方向信息:只认出矮的可滚动区(轮播);整屏高的横向容器上的长滑仍会被拦(提示词里让模型改用短滑)。
     */
    private fun swipeHit(args: JsonObject, s: ScreenSnapshot?): Irreversible? {
        val (sx, sy) = horizontal(args) ?: return null
        s ?: return null
        // 起手点在矮的可滚动区里(横向轮播一类),是翻页不是删除
        if (s.elements.any { it.scrollable && contains(it, sx, sy) && height(it) < CAROUSEL_MAX_HEIGHT }) return null
        // 起手点所在最里层的可滚动区是不满屏的翻页容器(日历、ViewPager、轮播):横滑是翻月、翻页,不是删一行。
        // 美柚记录页日历 CalendarViewPager 高 467,上面盖一层同大小、可点、没名字的 View,旧判法把那层当列表行
        // (farm pld-meiyou-4 s3r9 a1/a3/a4/a5「swipe on @e52」)。只看最里层(同样大的都得是翻页容器),
        // 且不满屏:整屏 ViewPager 里套的消息列表、整屏 ViewPager 直接放的列表行照样拦。
        val scrollers = s.elements.filter { it.scrollable && contains(it, sx, sy) }
        val innermost = scrollers.minOfOrNull(::area)?.let { a -> scrollers.filter { area(it) == a } }.orEmpty()
        if (innermost.isNotEmpty() && innermost.all { pagerLike(it) && height(it) < PAGER_MAX_HEIGHT }) return null
        // 起手在屏幕最上面的标题栏(高德的起点/终点栏):那里不是能滑动删除的列表(farm pld-t1-amap-transit)
        if (sy < SWIPE_HEADER_MAX_Y) return null
        val row = s.elements.filter { contains(it, sx, sy) && it.clickable && !it.scrollable && width(it) >= ROW_MIN_WIDTH }
            .minByOrNull(::area) ?: return null
        // 横滑的是一排分类标签(「网约车 未选中 出租车 未选中 青桔骑行 已选中…」):翻标签,不是删一行(farm pld-t1-didi-invoice)
        if (TAB_STATE.findAll(row.name).count() >= 2) return null
        return Irreversible(IrrevAction.delete, "swipe on ${label(row)}")
    }

    /** 控件类名或资源 ID 说明是横向翻页的容器(ViewPager、日历、轮播、横向滚动区)。 */
    private fun pagerLike(e: UiElement): Boolean {
        val words = (e.role + " " + (e.resourceId ?: "")).lowercase()
        return PAGER_WORDS.any { it in words }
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
