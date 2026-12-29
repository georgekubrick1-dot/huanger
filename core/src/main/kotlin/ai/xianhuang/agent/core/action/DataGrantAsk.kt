package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.Hant
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement

/**
 * 数据授权先问(0.7.2.2,提速评测 11-22 两次):App 里把用户的数据交给别的服务、或开通推送的弹框上,「同意 / 授权 / 允许 / 确定」
 * 是替用户做决定,晃儿先问用户,不自己点。
 * - 13r-t1-zfb-express-q0-A-072534:支付宝「我的快递」小程序「请授权我的快递为您同步淘宝、闲鱼、1688 平台订单信息…
 *   点击授权即已理解并同意《快递信息通知服务须知》」,模型点了「同意」(只读题,公司身份号)。
 * - pld-t1-didi-trips-q0-X1-071406:滴滴「个人信息处理授权」(头像、昵称、各业务线订单、位置含经纬度、支付信息),
 *   模型按坐标点了「同意」(只读题,用户本人的号;树里只有一个 WebView,字是 OCR 读的)。
 * 两次都没过任何关卡:系统授权框([AskFirst.permission])只认权限控制器的包,登录先问([LoginAsk])要屏上有「协议 / 隐私政策」的字。
 *
 * 认两样,都对上才问:
 * - 这一屏在要数据授权([asksForData]):屏上的字(树里的名字,树读不到时是 OCR)里有「个人信息处理授权」「请授权…」
 *   「授权后…」「点击授权即已理解并同意」「授权…获取 / 同步…订单 / 信息」「申请获取你的…」「开通…推送」一类;
 * - 落点是肯定类按钮([affirms]):「同意」「授权」「允许」「确定」「同意并继续」「立即授权」一类,整句相等。
 *   「再想想」「不同意」「取消」「拒绝」和看授权书的链接都不是,照常点。
 * 落点没有字(整块 WebView)时看落点处的 OCR 行和模型说的目标;一点旁证都没有的不问。
 * 系统授权框、登录按钮不归这里(各有各的先问)。
 *
 * 类别是 `data_grant:<包名>`:只有「允许这一次」「不允许」,每一次都问;不能记成以后都允许,解除限制放不开;
 * 无人值守、子任务、评测一律不做。纯判定,单测见 DataGrantAskTest。
 */
object DataGrantAsk {
    /** 类别前缀:`data_grant:<包名>`(读不到包名为 `data_grant:`)。 */
    const val CATEGORY = "data_grant:"

    private const val DATA = "信息|数据|订单|手机号|位置|头像|昵称|通讯录|账单|包裹|账号|账户|资料|记录"
    private val PROMPTS = listOf(
        // 标题、授权书
        Regex("个人信息(?:处理)?授权|(?:信息|数据|隐私)授权|授权(?:书|协议|须知|声明)"),
        // 请你授权 / 授权后会怎样
        Regex("请(?:您|你)?授权|(?:您|你)授权后|经(?:您|你)授权|授权后[,，]?(?:我们|将|即|可|会|闲鱼|淘宝|平台)"),
        // 点了就算同意
        Regex("点击(?:授权|同意|确定|允许|按钮)即(?:已|表示|代表|视为)?(?:您|你)?(?:已)?(?:理解|阅读|同意|知悉)|即已理解并同意|即(?:表示|代表|视为)(?:您|你)?(?:已)?(?:阅读并)?同意"),
        // 授权谁拿什么
        Regex("授权.{0,16}(?:获得|获取|同步|访问|使用|读取|查询|收集).{0,24}(?:$DATA)"),
        // 小程序的授权框:「申请获取你的昵称、头像」「申请发送一次以下消息」
        Regex("申请(?:获得|获取|使用)(?:您|你)的|申请.{0,6}发送.{0,8}消息"),
        // 开通推送
        Regex("开通.{0,10}(?:推送|通知服务|消息提醒|提醒服务)"),
    )
    /** 肯定类按钮,整句相等(去空白和标点后)。 */
    private val AFFIRM = Regex(
        "^(?:我)?(?:已阅读并)?(?:同意|授权|允许|确定|确认|接受)(?:协议)?(?:并(?:继续|授权|同意|开启|开通|使用|查询|进入))?$" +
            "|^(?:立即|一键|确认|同意|允许|继续)(?:授权|开通)$|^(?:好|好的|开通)$" +
            "|^(?:agree|iagree|allow|authori[sz]e|ok|accept|agreeandcontinue)$",
        RegexOption.IGNORE_CASE,
    )
    /** 模型描述落点的话(「弹窗中的深色『同意』按钮」)里的肯定字。 */
    private val SAID_AFFIRM = Regex("同意|授权|允许|确定|确认|agree|allow|authori[sz]e", RegexOption.IGNORE_CASE)
    /** 描述里有这些就不是肯定类:否定、关掉、只是看一眼授权书。 */
    private val SAID_NOT = Regex(
        "不同意|不允许|不授权|拒绝|取消|再想想|暂不|以后再说|稍后|关闭|返回|查看|阅读|详情|《|授权书|协议|须知|don'?t|deny|reject|cancel|notnow|close",
        RegexOption.IGNORE_CASE,
    )
    private const val MAX_BUTTON = 12
    private const val MAX_SAID = 60
    private const val MAX_ITEM = 60

    private fun squash(s: String) = Hant.fold(s).filterNot { it.isWhitespace() }
    private fun bare(s: String) = squash(s).filterNot { it in "“”\"'「」『』()（）:：。.!！>›》《" }

    /** 这一屏在要数据授权。[texts] 是屏上的字(树里的名字和 OCR 行)。 */
    fun asksForData(texts: List<String>): Boolean = prompt(texts) != null

    /** 屏上要授权的那句话(给卡片看的,截短);不是授权屏为 null。 */
    fun prompt(texts: List<String>): String? {
        val lines = texts.map(::squash).filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null
        lines.firstOrNull { l -> PROMPTS.any { it.containsMatchIn(l) } }?.let { return it.take(MAX_ITEM) }
        // OCR 把一句话拆成几行:接起来再认一遍
        val joined = lines.joinToString("")
        return PROMPTS.firstNotNullOfOrNull { it.find(joined)?.value }?.take(MAX_ITEM)
    }

    /** 按钮上的字是肯定类。 */
    fun affirms(name: String?): Boolean {
        val t = bare(name.orEmpty())
        return t.isNotEmpty() && t.length <= MAX_BUTTON && AFFIRM.matches(t)
    }

    /** 模型说的落点是肯定类(只在落点没有字时用)。 */
    fun saysAffirm(said: String?): Boolean {
        val t = squash(said.orEmpty())
        if (t.isEmpty() || t.length > MAX_SAID) return false
        return affirms(t) || (SAID_AFFIRM.containsMatchIn(t) && !SAID_NOT.containsMatchIn(t))
    }

    /**
     * 这一下是在数据授权弹框上点肯定类按钮时返回先问的命中;否则 null。
     * [target] 是落点元素(认不出为 null),[screen] 是那一屏,[ocr] 是那一屏树读不到时的屏上文字,
     * [under] 是落点处的 OCR 行,[said] 是模型给的 target / text / seen / element。
     */
    fun hit(target: UiElement?, screen: ScreenSnapshot?, ocr: List<String>, under: String?, said: List<String?>): AskFirst.Hit? {
        if (target?.editable == true) return null
        if (screen != null && AskFirst.isSystemPermissionScreen(screen, ocr)) return null
        val texts = screen?.elements.orEmpty().map { it.name } + ocr
        val asked = prompt(texts) ?: return null
        val name = target?.name?.takeIf { it.isNotBlank() }
        val subject = when {
            // 落点有字:只看它自己的字
            name != null -> name.takeIf(::affirms)
            affirms(under) -> under
            // 落点处的字是否定类(不同意、再想想):照常点,不看模型怎么说
            !under.isNullOrBlank() && SAID_NOT.containsMatchIn(squash(under)) -> null
            else -> said.firstOrNull(::saysAffirm)?.let { s -> s.takeIf(::affirms) ?: SAID_AFFIRM.find(squash(s))?.value }
        } ?: return null
        // 登录、授权登录归登录先问
        if (LoginAsk.logsIn(subject)) return null
        val pkg = screen?.packageName
        return AskFirst.Hit(AskFirst.Kind.DataGrant, CATEGORY + pkg.orEmpty(), bare(subject).take(MAX_BUTTON * 2), app = pkg, items = listOf(asked))
    }
}
