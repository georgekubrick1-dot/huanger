package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.Verb
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 先查再问(0.6.16.2,产品原则):问用户是最后一个迫不得已的事。
 *
 * 现场:赶车任务里晃儿直接出决策卡「发车时间大概几点?」,没读安排、记忆、之前几轮,也没去用户常用的携程看订单;
 * 叫车任务里出决策卡「外卖那单付款成功了吗?」,没去外卖 App 看订单状态、也没看支付通知。
 *
 * 问的是能自己查到的事([Kind])时,本任务里对应的信息源([Source])还没查过就先不发问,退回一次让模型去查;
 * 只退回一次(查过仍缺、或信息互相矛盾时,第二次照常问),退回记运行事件 `lookup_before_ask`。
 * 偏好不是订单证据:记忆里「常用携程买票」只说明去哪查,不能当作已买到票,也不能顶替读订单。
 */
internal object LookupBeforeAsk {
    /** 问题问的是什么。 */
    enum class Kind(val wire: String) {
        /** 已经发生的事:付款成功了没、订单状态、票出了没、到了没。 */
        Status("status"),
        /** 已订好的事的时间、地点:发车时间、车次、航班、出发站、入住。 */
        Booked("booked"),
        /** 一般的时间、地点:几点、哪天、哪个地址、在哪。 */
        Fact("fact"),
    }

    /** 提问前该查的信息源。 */
    enum class Source(val wire: String, val feedbackKey: String) {
        Agenda("agenda", "lookup.source.agenda"),
        Memory("memory", "lookup.source.memory"),
        History("history", "lookup.source.history"),
        Order("order", "lookup.source.order"),
    }

    /** 本任务里查过哪些信息源;每个任务开局清空。 */
    class Ledger {
        private val seen = HashSet<Source>()
        /** 记忆块已经放进本任务的上下文(全量或检索到的)。 */
        @Volatile var memoryInContext = false
        /** 本任务已经退回过一次。 */
        @Volatile var bounced = false
        /**
         * 循环刚因步数到上限让模型去问用户还要不要接着做(budget_exceeded):那一问是用户的选择,不是查得到的事,不退回。
         * 题干里照例带进度(「12月24日入住…列表价已经查到了…要继续吗」),常有「航班」「入住」这些字;农场 12-16 到 12-24 两批里
         * 「先查再问」退回的 31 次全是这一问(都在提醒的同一步),其中 20 次之后模型就没再问。只管紧接着的这一步:发问时用掉,这一步没问的循环下一步清掉。
         */
        @Volatile var budgetAsk = false

        @Synchronized fun note(s: Source) { seen += s }
        @Synchronized fun has(s: Source): Boolean = s in seen || (s == Source.Memory && memoryInContext)
        @Synchronized fun reset() { seen.clear(); memoryInContext = false; bounced = false; budgetAsk = false }

        /** 一次工具调用查了哪个信息源(只认成功的调用)。 */
        fun noted(verb: Verb?, args: JsonObject, ok: Boolean) {
            if (!ok) return
            val op = (args["op"] as? JsonPrimitive)?.content
            when (verb) {
                Verb.PlanAdd -> if (op == "list" || op == "list_all") note(Source.Agenda)
                Verb.ScheduleTask -> if (op == "list") note(Source.Agenda)
                Verb.ShowAlarms -> note(Source.Agenda)
                Verb.MemorySearch -> note(Source.Memory)
                Verb.HistoryRead, Verb.TaskMemorySearch, Verb.TaskMemoryRead -> note(Source.History)
                // 等通知(支付成功、出票通知)也算查过订单状态
                Verb.PhoneEvent -> note(Source.Order)
                else -> Unit
            }
        }
    }

    /** 问题属于哪一类;不是能自己查到的事(选哪个、要不要继续、确认花钱)为 null。 */
    fun kind(question: String): Kind? {
        val q = asked(question)
        return when {
            STATUS.containsMatchIn(q) -> Kind.Status
            // 问用户自己想要什么(提醒设几点、想哪天去):是他的选择,不是查得到的事
            CHOICE.containsMatchIn(q) -> null
            BOOKED.containsMatchIn(q) -> Kind.Booked
            FACT.containsMatchIn(q) -> Kind.Fact
            else -> null
        }
    }

    /**
     * 题干里真在问的那几小句:以问号结尾的句子里带疑问词的小句,和问号前最后一小句;一个问号也没有就是整段。
     * 交代查到了什么的那些不算问——「上午 6 点到 12 点发车的高铁共 15 个车次,需要我帮你订哪一班吗?」问的是订不订,
     * 车次早查完了(s23-ctrip-2-s3r30a2,0.7.3.20)。
     */
    private fun asked(text: String): String = QUESTION.findAll(text).flatMap { q ->
        val clauses = q.value.split(',', '，')
        clauses.filterIndexed { i, c -> i == clauses.lastIndex || INTERROGATIVE.containsMatchIn(c) }
    }.joinToString("\n").ifEmpty { text }

    private val QUESTION = Regex("[^。！!？?;；\\n]*[？?]")
    /** 疑问词是封闭的一类(几、哪、什么、多少、吗……),有它的小句才在问。 */
    private val INTERROGATIVE = Regex("几|哪|什么|多少|吗|呢|没有?$|是否|有没有|(?i)\\b(?:what|when|which|where|how|did|has|is|are)\\b")

    /**
     * 这一问之前还该查、却没查的信息源;为空表示可以问。只看本任务提供了的信息源:
     * 没有「安排」、没有记忆、没有之前几轮可读、没有能读 App 的工具时,那一项不要求。
     */
    fun unchecked(kind: Kind, ctx: ToolContext): List<Source> {
        val l = ctx.lookups
        val cfg = ctx.config
        val agenda = (cfg.agendaStore != null && cfg.conversationId != null) || cfg.scheduleAdmin != null
        val memory = cfg.memory != null && cfg.utterances != null
        val history = HistoryRead.available(ctx) || cfg.taskMemory != null
        val screens = ctx.tools.nameOf(Verb.Observe) != null || ctx.tools.nameOf(Verb.ReadPage) != null
        val wanted = when (kind) {
            // 已发生的事:先看订单或通知;之前几轮里可能就读过
            Kind.Status -> listOfNotNull(Source.History.takeIf { history }, Source.Order.takeIf { screens })
            Kind.Booked -> listOfNotNull(Source.Agenda.takeIf { agenda }, Source.Memory.takeIf { memory },
                Source.History.takeIf { history }, Source.Order.takeIf { screens })
            Kind.Fact -> listOfNotNull(Source.Agenda.takeIf { agenda }, Source.Memory.takeIf { memory }, Source.History.takeIf { history })
        }
        return wanted.filterNot { s -> l.has(s) || (s == Source.Order && orderRead(ctx)) }
    }

    /** 本任务里读到过订单、行程、支付或出票状态(订单页、行程页、支付通知……)。 */
    internal fun orderRead(ctx: ToolContext): Boolean =
        ctx.evidence.ledger.all.any { it.kind == ObsKind.Read && ORDER_EVIDENCE.containsMatchIn(it.text) }

    /**
     * ask_user 发问前的检查:该先查的没查、本任务还没退回过时,返回退回的结果(不问用户、不算失败);否则 null 照常问。
     */
    fun refusal(question: String, ctx: ToolContext): JsonObject? {
        if (ctx.lookups.budgetAsk) { ctx.lookups.budgetAsk = false; return null }
        if (ctx.lookups.bounced) return null
        val k = kind(question) ?: return null
        val missing = unchecked(k, ctx)
        if (missing.isEmpty()) return null
        ctx.lookups.bounced = true
        return buildJsonObject {
            put("ok", false); put("error", ERROR); put("executed", false); put("counts_as_failure", false); put("recoverable", true)
            put("kind", k.wire)
            put("unchecked", buildJsonArray { missing.forEach { add(JsonPrimitive(it.wire)) } })
            put("message", Feedback.format("ask_lookup_first", "sources" to missing.joinToString("; ") { Feedback[it.feedbackKey] }))
        }
    }

    const val ERROR = "lookup_first"

    // 已经发生的事:付款成功了吗、订单什么状态、票出了没、送到了没
    private val STATUS = Regex(
        "(?:付款|支付|付钱|付了|下单|订单|出票|发货|送达|到账|退款|改签|预约|挂号|买到|订到|抢到).{0,8}(?:成功|好了|完成|了吗|了没|没有|状态|出来)|" +
            "(?:已经|有没有|是否).{0,6}(?:付款|支付|付了|出票|下单|买到|订到|送到|到账)|票出(?:了|来)|(?:到|送到|到账)了(?:吗|没)|(?i)\\b(?:did|has).{0,20}\\b(?:pay|paid|payment|order|ticket)",
    )
    // 已订好的事的时间、地点
    private val BOOKED = Regex(
        "发车|开车时间|车次|几点的车|哪趟|哪班|航班|起飞|登机|检票|出发站|到达站|哪个(?:火车|高铁)?站|座位号|入住|退房|" +
            "(?i)\\b(?:train|flight|departure|depart)\\b",
    )
    // 一般的时间、地点
    private val FACT = Regex(
        "几点|什么时候|什么时间|哪天|几号|时间是|哪个地址|地址是|送到哪|在哪(?:里|儿)?|从哪(?:里|儿)?出发|(?i)\\b(?:what time|when|which address|where)\\b",
    )
    private val CHOICE = Regex(
        "提醒|闹钟|叫(?:你|醒)|(?:你|您)(?:想|希望|打算|要)|想(?:要|在|几|哪)|要不要|选哪|哪个(?:更|比较)|(?i)\\b(?:would you like|do you want|prefer)\\b",
    )
    // 订单、行程、支付、出票的状态(订单页、行程页、支付通知里才有;App 首页的「行程」「订单」入口不算)
    private val ORDER_EVIDENCE = Regex(
        "全部订单|我的订单|订单详情|订单号|待出行|已支付|支付成功|付款成功|待支付|待付款|已出票|出票中|出票成功|待发货|已发货|" +
            "配送中|骑手|已送达|商家已接单|已接单|退款中|已退款|检票口|(?i)\\b(?:order (?:no|number|details)|payment successful|ticket issued)\\b",
    )
}
