package ai.xianhuang.agent.core.cap.phone.pagerule

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * 页面流(DESIGN §2.6):带槽的小路书,按页面卡片跳转,由引擎一口气跑完。规则文件 `apps[].flows[]`。
 *
 * 每步 `on` 是卡片 id(或卡片 type),`do` 是 tap / input / pick / back / stop;`expect` 是做完要落到的卡片 id/type。
 * 引擎在当前页找 `on` 等于此页的那一步做(不按步骤序号对齐,已经在后面的页上就从那一步接着做)。
 */
data class RuleFlow(
    val id: String,
    val packageName: String,
    val intent: String,
    val slots: List<String>,
    val steps: List<FlowStep>,
    val maxSteps: Int,
    val timeoutMs: Long,
    /** 服务端可按流关掉(场景不达标时)。 */
    val enabled: Boolean,
    /** 同一流两次动作的最小间隔(gkd actionCd;美团风控,下限写死 [MIN_CD_MS])。 */
    val actionCdMs: Long,
    /** 引擎推意图用的额外关键词(见 [FlowIntent]);内置表之外每个流可以再加。 */
    val keywords: List<String> = emptyList(),
    /**
     * 可选槽(规则文件 `optional`):给了值才做用它的步骤(步骤上 `when` 写槽名),没给时这些步骤视而不见,流照原样走。
     * 引擎推意图时可选槽抽得到就带上,抽不到也照推(和必填的 [slots] 不同)。
     */
    val optional: List<String> = emptyList(),
    /**
     * 交还前要模型在屏上核对的槽(规则文件 `verify`,如打车的 origin、destination)。引擎没填的那几个会在交还说明里如实写
     * 「没动过、是 App 自己的默认值」,停在读结果处时也不再叫模型照屏直接作答,先核对(见 [RuleFlowRunner.handbackText])。
     * 引擎推意图时,原话里明确说了其中某个槽、流却填不了它,就不推(见 [FlowIntent.infer]):宁可不接手,也不半接手。
     */
    val verify: List<String> = emptyList(),
    /**
     * 认页重读、重试前每次等多久(默认 [RuleFlowRunner.SETTLE_MS])。等的总时长不变,间隔小就多读几次:
     * 页面一落定就接着做,不白等满一个大间隔(0.7.1.2 S2 高德打车)。
     */
    val settleMs: Long = DEFAULT_SETTLE_MS,
    /** 同 App 同意图有几条流时的显式优先级(大的先),在页面匹配度和关键词命中之后比,见 [FlowPick]。默认 0。 */
    val priority: Int = 0,
) {
    /** 第一个 `on` 认得这一页的步骤。 */
    fun stepFor(card: PageCard): FlowStep? = stepFor(card) { true }

    /** 第一个 `on` 认得这一页、且 [active] 放行的步骤(带 `when` 的步骤由执行器按槽值和进度决定要不要做)。 */
    fun stepFor(card: PageCard, active: (FlowStep) -> Boolean): FlowStep? =
        steps.firstOrNull { (it.on == card.id || it.on == card.type) && active(it) }

    /** 有步骤会往这个槽里填值(input / link 用到它,或 pick 按它逐字挑)。 */
    fun fills(slot: String): Boolean = steps.any { st ->
        (st.slot == slot && (st.action == "input" || st.action == "link")) || st.match == "slot:$slot"
    }

    companion object {
        const val DEFAULT_SETTLE_MS = 1_200L
        const val MIN_SETTLE_MS = 250L
        const val MAX_SETTLE_MS = 3_000L
        const val MAX_STEPS = 20
        const val DEFAULT_STEPS = 10
        const val DEFAULT_TIMEOUT_MS = 30_000L
        const val MIN_CD_MS = 600L
        const val MAX_KEYWORDS = 16
        const val MAX_PRIORITY = 100
        val ACTIONS = setOf("tap", "input", "pick", "back", "link", "scroll", "stop")
        private val ID = Regex("^[a-z0-9][a-z0-9._-]{2,63}$")
        private val NAME = Regex("^[a-z][a-z0-9_.]{1,31}$")

        fun parse(pkg: String, raw: JsonElement): Result<RuleFlow> = runCatching {
            val o = raw as? JsonObject ?: error("not an object")
            fun s(k: String, src: JsonObject = o) = (src[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val id = s("id")?.takeIf(ID::matches) ?: error("bad id")
            val intent = s("intent")?.takeIf(NAME::matches) ?: error("bad intent")
            val slots = (o["slots"] as? JsonArray).orEmpty().map { (it as JsonPrimitive).content }
            fun names(k: String) = (o[k] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.takeIf(NAME::matches) }.distinct()
            val optional = names("optional").filter { it !in slots }
            val verify = names("verify")
            val known = slots + optional
            val steps = (o["steps"] as? JsonArray).orEmpty().mapIndexed { i, e ->
                val st = e as? JsonObject ?: error("steps[$i] not an object")
                val on = s("on", st) ?: error("steps[$i] missing on")
                val act = s("do", st)?.takeIf { it in ACTIONS } ?: error("steps[$i] bad do")
                val slot = s("slot", st)
                if (slot != null) require(slot in known) { "steps[$i] unknown slot $slot" }
                val whenSlot = s("when", st)
                if (whenSlot != null) require(whenSlot in optional) { "steps[$i] when needs an optional slot" }
                if (act == "tap" || act == "input") require(s("control", st) != null) { "steps[$i] missing control" }
                if (act == "input") require(slot != null || s("text", st) != null) { "steps[$i] input needs slot or text" }
                if (act == "link") require(s("uri", st)?.contains("{keyword}") == true && s("package", st)?.let { p -> PageRuleSet.PACKAGE.matches(p) } == true && slot != null) {
                    "steps[$i] link needs uri with {keyword}, package and slot"
                }
                if (act == "pick") require(s("list", st) != null && s("match", st) != null) { "steps[$i] pick needs list and match" }
                FlowStep(on, act, s("control", st), slot, s("text", st), s("list", st), s("match", st), s("expect", st), s("reason", st),
                    (st["submit"] as? JsonPrimitive)?.contentOrNull == "true", s("read", st)?.let(Selector::parse), s("uri", st), s("package", st), whenSlot,
                    steady = (st["steady"] as? JsonPrimitive)?.contentOrNull == "true")
            }
            require(steps.isNotEmpty()) { "no steps" }
            require(steps.size <= MAX_STEPS) { "too many steps" }
            RuleFlow(id, pkg, intent, slots, steps,
                ((o["maxSteps"] as? JsonPrimitive)?.intOrNull ?: DEFAULT_STEPS).coerceIn(1, MAX_STEPS),
                ((o["timeoutMs"] as? JsonPrimitive)?.longOrNull ?: DEFAULT_TIMEOUT_MS).coerceIn(1_000, 120_000),
                (o["enabled"] as? JsonPrimitive)?.contentOrNull != "false",
                ((o["actionCd"] as? JsonPrimitive)?.longOrNull ?: MIN_CD_MS).coerceAtLeast(MIN_CD_MS),
                (o["keywords"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim()?.takeIf { k -> k.length in 1..16 } }.take(MAX_KEYWORDS),
                optional, verify,
                ((o["settleMs"] as? JsonPrimitive)?.longOrNull ?: DEFAULT_SETTLE_MS).coerceIn(MIN_SETTLE_MS, MAX_SETTLE_MS),
                ((o["priority"] as? JsonPrimitive)?.intOrNull ?: 0).coerceIn(-MAX_PRIORITY, MAX_PRIORITY))
        }
    }
}

/**
 * 页面流的一步。[match] 是 pick 的选项条件:`slot:<名>`(文字和槽值逐字一致)或 `first`(排第一);不做语义挑选。
 * [submit] 输入后按回车提交。
 * `link`:经 phone_open_link 打开直达搜索链接 [uri](带 `{keyword}`,填槽 [slot] 的值),由 [linkPackage] 这个 App 打开;
 * 用于首页搜索框读不到树的 App(淘宝闪购首页在 TMS 容器里、抖音首页全屏视频)。可以跨 App(淘宝 → 淘宝闪购)。
 */
data class FlowStep(
    val on: String, val action: String, val control: String?, val slot: String?, val text: String?,
    val list: String?, val match: String?, val expect: String?, val reason: String?, val submit: Boolean = false,
    /** 只读:动手之前把这页上满足这个选择器的元素文字抄进交还说明(省得模型为读一个值专门绕回这页)。 */
    val read: Selector? = null,
    val uri: String? = null, val linkPackage: String? = null,
    /** 只在可选槽 [whenSlot] 给了值、且本次接手还没把它填进去时才做这一步(规则文件 `when`);没给值时这一步像不存在。 */
    val whenSlot: String? = null,
    /**
     * 动手前等这一页停稳:连读两屏元素(名字+位置)一样才做,最多等 [RuleFlowRunner.STEADY_BUDGET_MS]。
     * 给落页后还在过渡、叠广告的页(高德打车页:点早了被吞或 ref_expired)。
     */
    val steady: Boolean = false,
)
