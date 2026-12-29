package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.uistate.Hant

/**
 * 副屏提速 · 引擎自己从任务原话推出页面流的意图(0.7.1.0 engine2):不再等模型自愿调 phone_intent。
 *
 * 0.7.1.0 rules 评测:B 组滴滴 4 次、荣耀 4 次,模型 0 次调 phone_intent,引擎一步没接手。所以 act 档默认由引擎看
 * 「这一屏的 App 有哪些流 + 原话里的关键词」定意图,能定下来就接手;定不下来(两个专门意图都沾边、没有关键词)什么都不做。
 *
 * 规则(纯函数,可单测):
 * - 每个意图的关键词 = 内置表 [KEYWORDS] ∪ 流自己声明的 `keywords`。原话(繁简归一、去空白)里出现几个就算几分。
 * - 专门意图(打车、经期……)只要有分就压过通用的 [GENERIC](搜索);专门意图之间同分即不确定,返回 null。
 * - 槽值只从原话里逐字抽([slot]),绝不编;流要的槽抽不全就不推(返回 null)。模型声明的意图缺槽时,流走到输入步停下交还(`need_slot:<名>`)。
 * - 流的可选槽([RuleFlow.optional])抽得到就带上,抽不到照推。
 * - 原话里说了流要核对([RuleFlow.verify])、流却填不了的槽(典型:「从光谷广场打车去武汉站」的起点,滴滴流只会填终点),不推:
 *   引擎宁可不接手,也不按 App 默认值(设备定位)一路做到报价页。说的是不是「当前位置」不由引擎判断,一律交给模型。
 *
 * 推出来的意图比模型声明的更保守:宿主不放常规外卖的「提交订单」条件可点(见 [RuleFlowRunner.run] 的 strict)。
 */
object FlowIntent {
    data class Inferred(val intent: String, val slots: Map<String, String>, val hits: List<String>)

    /** 内置关键词(场景通用说法);规则文件里流的 `keywords` 在此之上追加。 */
    val KEYWORDS: Map<String, List<String>> = mapOf(
        "search" to listOf("搜", "查", "找", "最低", "价格", "到手价", "比价", "多少钱", "团购", "外卖", "店"),
        "ride_to" to listOf("打车", "叫车", "打个车", "快车", "专车", "出租车", "网约车", "接驾"),
        "read_period" to listOf("经期", "月经", "生理期", "生理周期", "大姨妈", "姨妈"),
        "route" to listOf("路线", "怎么去", "公交", "地铁", "导航", "开车", "驾车", "自驾"),
    )

    /**
     * 出行方式的说法。原话点了某种方式、这个意图的流自己的词([RuleFlow.keywords])里却没有它时不推:
     * 驾车流只接驾车的问法,「坐地铁去武汉站要多久」不能开成驾车链接(2026-11-22 pld-t1-amap-transit-q0-X1,209 秒 40 步)。
     * 内置词里的「公交」「地铁」只说明这是问路线,不说明哪条流会走这种方式。
     */
    val TRAVEL_MODES: Map<String, List<String>> = mapOf(
        "drive" to listOf("开车", "驾车", "自驾"),
        "transit" to listOf("地铁", "公交", "公共交通", "轻轨", "坐车"),
        "walk" to listOf("步行", "走路", "走过去"),
        "ride" to listOf("骑车", "骑行", "骑电动车", "骑自行车"),
        "taxi" to listOf("打车", "叫车", "网约车", "出租车"),
    )

    /** 原话点到的出行方式里,[flows] 自己的词一种都对不上的那几种;空 = 没点方式,或流都接得住。 */
    internal fun unservedModes(goal: String, flows: List<RuleFlow>): List<String> {
        val g = norm(goal)
        val own = flows.flatMap { it.keywords }.map(::norm).toSet()
        return TRAVEL_MODES.filter { (_, words) -> words.any { g.contains(it) } && words.none { it in own } }.keys.toList()
    }

    /** 通用意图:只有没有专门意图沾边时才用。 */
    val GENERIC = setOf("search")

    internal fun norm(s: String) = Hant.fold(s).filterNot(Char::isWhitespace).lowercase()

    /**
     * 从原话 [goal] 和这一屏 App 开着的流 [flows] 推意图;推不出或不确定为 null。
     * [flows] 应只含这个 App、enabled 的流。
     */
    fun infer(goal: String, flows: List<RuleFlow>): Inferred? {
        if (goal.isBlank() || flows.isEmpty()) return null
        val g = norm(goal)
        val scored = flows.groupBy { it.intent }.map { (intent, fs) ->
            val words = (KEYWORDS[intent].orEmpty() + fs.flatMap { it.keywords }).map(::norm).filter { it.isNotEmpty() }.distinct()
            intent to words.filter { g.contains(it) }
        }.filter { it.second.isNotEmpty() }
        if (scored.isEmpty()) return null
        val specific = scored.filter { it.first !in GENERIC }
        val pool = specific.ifEmpty { scored }
        val best = pool.maxOf { it.second.size }
        val top = pool.filter { it.second.size == best }
        if (top.size != 1) return null
        val (intent, hits) = top.single()
        val mine = flows.filter { it.intent == intent }
        // 原话点了出行方式、这个意图的流却不是走这种方式的:不推(驾车流不接地铁、公交的题)
        if (intent == "route" && unservedModes(goal, mine).isNotEmpty()) return null
        val slotNames = mine.flatMap { it.slots }.distinct()
        val slots = slotNames.mapNotNull { n -> slot(n, goal)?.let { n to it } }.toMap()
        // 槽值抽不全就不推:引擎宁可不接手,也不拿半截意图去点(搜索框点开了却没词可输,只会打乱模型)
        if (slots.size != slotNames.size) return null
        // 原话说了要核对的槽、流却填不了:不推(半接手会按 App 默认值做到底,见类注释)
        if (mine.any { f -> f.verify.any { v -> !f.fills(v) && slot(v, goal) != null } }) return null
        val extra = mine.flatMap { it.optional }.distinct().filter { it !in slots }.mapNotNull { n -> slot(n, goal)?.let { n to it } }
        return Inferred(intent, slots + extra, hits)
    }

    private const val STOP = "，,。！？!?；;\n"
    private const val MAX_SLOT = 30
    private val DEST_SLOTS = setOf("destination", "to", "dest")
    private val QUOTED = Regex("[「『“\"]([^」』”\"]{1,40})[」』”\"]")
    // 「搜(一下)(附近的)黄焖鸡米饭」到标点或「的最低/价格…」为止
    private val SEARCH_VERB = Regex("(?:搜索|搜一下|搜|查一下|查找|找一下|找找)(?:一下)?(?:附近的?|一家)?\\s*([^$STOP]{1,40}?)(?=[$STOP]|的(?:最低|价格|到手价|报价|团购|双人|评分)|$)")
    // 「淘宝上 AirPods Pro 2 的最低到手价」
    private val ON_APP = Regex("(?:上|里)\\s*的?\\s*([^${STOP}上里]{1,40}?)\\s*的(?:最低|价格|到手价|报价|团购|双人|评分)")
    private val RIDE_TO = Regex("(?:打车|叫车|叫个车|打个车|坐车)\\s*(?:到|去)\\s*([^$STOP]{2,40}?)(?=[$STOP]|$)")
    // 「从光谷广场打车去…」「从这儿到…」:只认「从 X + 出行动词/到/去」这一个通用句式,不列地名、不列指代词
    private val FROM = Regex("从\\s*([^$STOP]{1,30}?)\\s*(?:出发|打车|叫车|叫个车|打个车|坐车|到|去)")
    private val GO_TO = Regex("(?:到|去)\\s*([^$STOP]{2,40}?)(?=[$STOP]|$)")
    // 「在抖音和高德上比比附近火锅的双人团购」:ON_APP 抽到「比比附近火锅」,「比比」是比价的动词不是搜索词
    // (2026-11-30 14U S3:抖音按「比比附近火锅」搜出店名带「比比」的上海店)。开头的比价动词和「附近」可叠在一起,一并去掉
    private val LEADING = Regex("^(?:比一比|比比看|比比|比较一下|比较|对比一下|对比|一下|一家|附近的?|看看|下)+")
    // 「开车到黄鹤楼要多久、多少公里」:目的地后面的提问不算地名(0.7.1.2 scenes 高德驾车)
    /** 「公司接上小王再去机场」「机场之前先去趟银行」「家开车」「了以后开车去趟医院」:不是一个地名。 */
    private val NOT_A_PLACE = Regex("接上|接一下|接人|再去|再到|然后|之前|之后|以后|先去|顺路|顺便|去趟|开车|驾车|打车|坐车|步行|骑车|^了")
    /** 「有没有便宜点」「有什么好吃的」:是问句,不是搜索词。 */
    private val NOT_A_QUERY = Regex("^(?:有没有|有什么|有啥|哪家|哪个|哪里|什么|便宜点|好吃的)")
    // APP-6:目的地后面跟着问价、问时长、问接驾等尾巴（「大概多少钱、价格、贵不贵、多久能接到」等）全部截断
    private val DEST_TAIL = Regex(
        "(?:大概|大约|预计|预估|约|估计|一般|通常)?(?:要|需要|得|能|会)?(?:花|用|收)?" +
            "(?:多少钱|多少块|多少元|多少|价格|车费|打车费|费用|贵不贵|便不便宜|多久(?:能接到)?|多长时间|多少分钟|几分钟|多远|多少公里|怎么走|怎么去|的路线|路线|的费用|的价格|的车费).*$|" +
            "(?:大概|大约|预计|预估|多少).*$",
    )

    /**
     * 从原话逐字抽槽值:query(搜索词)、destination(目的地)、origin(起点,「从 X 打车/到/去」);其余槽名不抽。
     * 抽到的值一定逐字出现在原话里。origin 抽到「当前位置」一类也照样返回:是不是设备所在地由模型判断。
     */
    fun slot(name: String, goal: String): String? {
        val raw = when (name) {
            "query", "keyword", "shop" ->
                SEARCH_VERB.find(goal)?.groupValues?.get(1)
                    ?: QUOTED.find(goal)?.groupValues?.get(1)
                    ?: ON_APP.find(goal)?.groupValues?.get(1)
            "destination", "to", "dest" ->
                RIDE_TO.find(goal)?.groupValues?.get(1)
                    ?: GO_TO.find(goal)?.groupValues?.get(1)
            "origin", "from", "start" -> FROM.find(goal)?.groupValues?.get(1)
            else -> null
        } ?: return null
        val v = raw.trim().replace(LEADING, "").let { if (name in DEST_SLOTS) it.replace(DEST_TAIL, "") else it }.trim()
        if (v.isEmpty() || v.length > MAX_SLOT) return null
        // 0.7.2.12 c-money(M1-12):槽值必须是一个完整的地名/搜索词;夹着下一步动作、先后词、出行方式或疑问的是整串,抽不准就不给
        if (name in DEST_SLOTS && NOT_A_PLACE.containsMatchIn(v)) return null
        if (name in setOf("query", "keyword", "shop") && NOT_A_QUERY.containsMatchIn(v)) return null
        if (!goal.contains(v)) return null
        return v
    }
}
