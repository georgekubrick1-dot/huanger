package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.tool.Verb
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 事实先搜关卡(0.7.2.0 线上「iPhone 没有折叠屏」第二次出现):程序上拦,不只靠提示词。
 *
 * 现场(开发者上报 467408fc,运行 20261121-174807-xay27a):多 App 比价任务第一步就调 ask_user,卡题「iPhone 没有折叠屏机型…」,
 * 正文「苹果到现在也没出过折叠屏手机」。web_search 在工具集里,系统提示词里也有 0.6.17 加的「never deny from memory」,
 * 但 ask_user 属于讨论也放行的调用、[LookupBeforeAsk] 只管状态、预订、时间地点这三类,没有任何一处看卡片内容是否在否认、
 * 本任务搜过没有。
 *
 * 规则:准备发给用户的字(正文、决策卡的题目、选项和说明、交给用户的说明、子任务的回答)里否认某个产品、型号或事件存在、发布,
 * 而本任务还没有成功的 web_search / 读网页原文时,退回一次:能搜就先搜,搜不了(没开、额度用完、搜索失败)就改成「没能联网核实」。
 * 只退回一次(退回后照常放行,不卡死),退回记运行事件 [EVENT]。
 */
internal object FactCheckGate {
    const val EVENT = "fact_check_bounce"
    const val ERROR = "fact_check_first"
    /** 这一步就是去搜,随调用写的旁白却先否认了:搜索照常,旁白不显示。 */
    const val MUTED = "fact_check_muted"

    /** 本任务的搜索情况;每个任务开局清空。 */
    class Ledger {
        /** 成功搜过或读过网页原文。 */
        @Volatile var searched = false
        /** 搜索调过但失败(额度用完、关了、出错)。 */
        @Volatile var searchFailed = false
        /** 本任务已经退回过一次。 */
        @Volatile var bounced = false

        fun reset() { searched = false; searchFailed = false; bounced = false }

        /** 一次工具调用之后记下:成功的 web_search / 读网页原文算核实过;失败的 web_search 记搜不了。 */
        fun noted(verb: Verb?, ok: Boolean) {
            when (verb) {
                Verb.WebSearch -> if (ok) searched = true else searchFailed = true
                Verb.ReadPage -> if (ok) searched = true
                else -> Unit
            }
        }
    }

    /** 退回的种类:能搜就先搜([Search]);搜不了就改口([Unverified])。 */
    enum class Kind(val wire: String) { Search("deny"), Unverified("unverified") }

    /** 一次退回:种类、否认的那句、给模型的提醒。 */
    data class Bounce(val kind: Kind, val where: String, val claim: String) {
        val detail: String get() = "${kind.wire}:$where|${claim.take(80)}"
    }

    /**
     * 这段要发出的字该不该退回;不退回为 null。[canSearch] 本任务此刻有能用的 web_search(提供了、没失败过)。
     * 退回时把账本标成已退回(每个任务只退回一次)。
     */
    fun check(text: String, where: String, ledger: Ledger, canSearch: Boolean): Bounce? {
        if (ledger.bounced || ledger.searched) return null
        val claim = denial(text) ?: return null
        ledger.bounced = true
        return Bounce(if (canSearch && !ledger.searchFailed) Kind.Search else Kind.Unverified, where, claim)
    }

    /** 决策卡、交给用户这类调用里会给用户看的字(题目、选项、说明)。 */
    fun shownText(args: JsonObject): String = listOf("prompt", "message", "question", "title", "summary", "details", "item")
        .mapNotNull { (args[it] as? JsonPrimitive)?.content }
        .plus((args["options"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty())
        .joinToString("\n")

    /**
     * 文字里否认某个产品、型号或事件存在、发布的那一句;没有为 null。纯函数。
     * 要同时有:否认的说法([DENY_ZH] / [DENY_EN]),和同一句里一个像产品、型号、品牌的实体([ENTITY])。
     * 「没能联网核实 / 据我所知 / 可能」这类已经说明没核实的句子不算;用户自己的状态(没设闹钟、没登录)、
     * 找不到订单、店里没货、页面搜不到这类读到的事实不算。
     */
    fun denial(text: String): String? = sentences(text).firstOrNull { s ->
        !HEDGED.containsMatchIn(s) && !NOT_A_CLAIM.containsMatchIn(s) &&
            (DENY_ZH.containsMatchIn(s) || DENY_EN.containsMatchIn(s)) && ENTITY.containsMatchIn(s)
    }

    private fun sentences(text: String): List<String> =
        text.split(Regex("[。！？!?\\n；;]|(?<=[a-z0-9])\\.(?=\\s|$)")).map { it.trim() }.filter { it.isNotEmpty() }

    // 中文否认:没有出过 / 还没出 / 没有…机型 / 不存在 / 并未发布 / 目前没有 / 尚未推出
    private val DENY_ZH = Regex(
        "(?:从来|到现在|至今|目前|现在|还|也|都|并|尚)?(?:没|未)(?:有)?(?:出过|出|发布|推出|上市|发售|生产|做过|做)(?:过)?|" +
            // L-3:「没有 eSIM 版本 / 1TB 的蓝色款」说的是某款产品的配置、颜色,不是否认它存在
            "没有(?:任何)?(?![^，,。]{0,16}?(?:(?i:e?SIM)|\\d+\\s*(?:G|GB|TB|T|mAh|W|Hz|寸|英寸)|[红橙黄绿青蓝紫黑白灰粉金银]色))[^，,。]{0,16}(?:机型|型号|版本|款|产品|手机|这款|这个型号|这种)|" +
            // L-3:说成「谣言 / 假消息」也是否认存在
            "是(?:个)?(?:谣言|假消息|假新闻)|" +
            "(?:并|根本|压根)?不存在|并(?:不|没有)(?:存在|这款|这个)|(?:不是|并非)真(?:的|实)?(?:存在|产品)|" +
            "目前(?:还)?没有|尚未(?:发布|推出|上市|发售)|还没(?:有)?(?:发布|推出|上市|出)",
    )
    // 英文否认
    private val DENY_EN = Regex(
        "(?i)\\b(?:does(?:n't| not) exist|do(?:n't| not) exist|(?:has|have)(?:n't| not)(?: yet)? (?:been )?(?:released|launched|announced|made|produced)|" +
            "(?:was|were)(?:n't| not) (?:released|launched)|there (?:is|are) no|no such (?:product|model|device|phone)|never (?:released|launched|made))\\b",
    )
    // 产品、型号、品牌一类的实体:品牌名、带型号数字的拉丁词、手机/机型一类的品类词
    private val ENTITY = Regex(
        "(?i)iPhone|iPad|Mac|Apple|苹果|华为|Huawei|小米|Xiaomi|三星|Samsung|OPPO|vivo|荣耀|Honor|Pixel|Google|谷歌|一加|OnePlus|魅族|索尼|Sony|特斯拉|Tesla|" +
            "折叠屏|机型|型号|手机|平板|笔记本|耳机|手表|新品|新款|产品|发布会|\\b[A-Z][A-Za-z]*\\s?\\d{1,4}[A-Za-z]*\\b|\\b(?:Fold|Flip|Duo|Pro|Max|Ultra)\\b",
    )
    // 已经说明没核实、或只是推测:不算否认事实
    private val HEDGED = Regex("没能(?:联网)?(?:核实|确认|查)|无法(?:联网)?(?:核实|确认)|未(?:能)?核实|没(?:有)?核实|据我所知|可能|也许|不确定|(?i)\\b(?:could not|couldn't|cannot|can't) (?:verify|check|confirm)|not verified|unverified|as far as I know|might|may not")
    // 读到的事实或用户自己的状态:没找到订单、店里没货、搜不到、没登录、没设闹钟、售罄
    private val NOT_A_CLAIM = Regex(
        "(?:你|您)(?:还)?(?:没|没有|未)|没找到|找不到|搜不到|没搜到|没查到|没有(?:找到|搜到|结果|库存|现货|货|订单|消息|提醒|闹钟|日程|记录)|" +
            "(?:没|无)(?:货|库存|现货)|售罄|缺货|下架|页面上|结果里|(?:店|店铺|商家)(?:里)?(?:没|没有)|" +
            "(?i)\\byou (?:don't|do not|haven't|have not)\\b|\\bno (?:order|result|results|alarm|stock)s?\\b|out of stock|not found",
    )
}
