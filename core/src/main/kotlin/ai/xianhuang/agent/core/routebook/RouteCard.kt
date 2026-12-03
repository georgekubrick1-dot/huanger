package ai.xianhuang.agent.core.routebook

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * 路书卡片 card v1(0.7.2):服务端生成,App 只读。
 * 字段全按可选解析(未知键忽略),服务端加字段不影响本版本。
 * 卡片只带 money 标记(卡片级和每段),不带任何付款保护设置:执行时一律按安全中心的 PaySwitches 走(契约 §1.5,决定 13)。
 */

/** 取值常量(和服务端 routebook-card.ts 一致)。 */
object CardWire {
    const val VERSION = 1
    const val ACHIEVED = "achieved"
    const val FAILED = "failed"
    const val ORIGIN_USER = "user"
    const val ORIGIN_OFFICIAL = "official"

    const val MONEY_NONE = "none"
    const val MONEY_ORDER = "order"
    const val MONEY_PAY_ENTRY = "pay_entry"

    const val KIND_READ = "read"
    const val KIND_WRITE = "write"
    const val KIND_COMMIT = "commit"
    const val KIND_NOTIFY = "notify"

    const val TRIGGER_NOW = "now"
    const val TRIGGER_AT = "at"
    const val TRIGGER_RECURRING = "recurring"
    const val TRIGGER_CONDITION = "condition"
    const val TRIGGER_AFTER = "after"

    const val SOURCE_ASK = "ask"
    const val SOURCE_CONTEXT = "context"
    const val WHEN_ALWAYS = "always"
    const val WHEN_AMBIGUOUS = "only_if_ambiguous"

    const val P0 = "P0"
    const val P1 = "P1"
    const val P2 = "P2"

    /** 卡片 id(就是分享行 id)。 */
    val SHARE_ID = Regex("^rs_[0-9a-f]{16}$")
    /** App 知识里的路径 id(knowledgeRefs、prefer=)。 */
    val PATH_ID = Regex("^rp_[0-9a-f]{16}$")
    /** 段输出、asks 的键名。 */
    val KEY = Regex("^[a-z][A-Za-z0-9]{0,23}$")

    /** money 由轻到重。 */
    fun moneyRank(m: String): Int = when (m) { MONEY_PAY_ENTRY -> 2; MONEY_ORDER -> 1; else -> 0 }
    fun heavier(a: String, b: String): String = if (moneyRank(b) > moneyRank(a)) b else a
}

/** 段结果(上传的 segments[].result 与卡片 steps[].result)。 */
object StepResult {
    const val OK = "ok"
    const val FAILED = "failed"
    const val PAY_STOP = "pay_stop"
    const val WAIT_USER = "wait_user"
    const val NOT_REACHED = "not_reached"
    val ALL = setOf(OK, FAILED, PAY_STOP, WAIT_USER, NOT_REACHED)
}

/** 卡住的原因码(Failure.stuckReason、回报的 stuckReason)。 */
object StuckReason {
    const val LOGIN_WALL = "login_wall"
    const val RISK_CONTROL = "risk_control"
    const val PAGE_UNKNOWN = "page_unknown"
    const val ELEMENT_MISSING = "element_missing"
    const val SLOT_INVALID = "slot_invalid"
    const val TIMEOUT = "timeout"
    const val MODEL_GAVE_UP = "model_gave_up"
    /** 用户主动停止或拒绝:不出卡、不计分,分享入口也不给(契约 §2.5)。 */
    const val USER_CANCEL = "user_cancel"
    val ALL = setOf(LOGIN_WALL, RISK_CONTROL, PAGE_UNKNOWN, ELEMENT_MISSING, SLOT_INVALID, TIMEOUT, MODEL_GAVE_UP, USER_CANCEL)
}

@Serializable
data class CardApp(val `package`: String = "", val name: String = "") {
    /** 包名(界面用的别名)。 */
    val packageName: String get() = `package`
}

@Serializable
data class CardOutput(val key: String = "", val type: String = "text")

@Serializable
data class TriggerWindow(val notBefore: String? = null, val notAfter: String? = null)

/** 卡片上的触发(服务端粗化过,契约 §1.1 Trigger)。 */
@Serializable
data class CardTrigger(
    val kind: String = CardWire.TRIGGER_NOW,
    val label: String = "",
    val dayPart: String? = null,
    /** "daily" / "weekdays" / "weekends",或周几的数组(周一 1 … 周日 7):原样留成 JSON,用 [dayList] 读。 */
    val days: kotlinx.serialization.json.JsonElement? = null,
    val timeOfDay: String? = null,
    val anchor: String? = null,
    val offset: String? = null,
    val window: TriggerWindow? = null,
    val describe: String? = null,
) {
    /** [days] 是数组时的周几;是字符串或没有为 null。 */
    val dayList: List<Int>? get() = (days as? kotlinx.serialization.json.JsonArray)?.mapNotNull {
        (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull()
    }
    /** [days] 是字符串时的取值(daily / weekdays / weekends)。 */
    val dayWord: String? get() = (days as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
}

/** 步骤链的一段(一段 = 一个 App)。 */
@Serializable
data class CardStep(
    val n: Int = 0,
    val app: CardApp = CardApp(),
    val kind: String = CardWire.KIND_READ,
    val goal: String = "",
    /** "ask:<key>" 或 "s<n>.<outputKey>"。 */
    val inputs: List<String> = emptyList(),
    val outputs: List<CardOutput> = emptyList(),
    val money: String = CardWire.MONEY_NONE,
    val result: String = StepResult.OK,
    /** 路径 id rp_…:执行这一段时作为 prefer= 交给回放参考(界面不显示;详情投影里没有)。 */
    val knowledgeRefs: List<String> = emptyList(),
) {
    /** 这一段要用的 asks 键。 */
    val askKeys: List<String> get() = inputs.filter { it.startsWith("ask:") }.map { it.removePrefix("ask:") }
    /** 这一段用到前面第几段的输出(「用第 1 步的发车时间」)。 */
    val usesSteps: List<Int> get() = inputs.mapNotNull { STEP_REF.find(it)?.groupValues?.get(1)?.toIntOrNull() }.distinct()
}

private val STEP_REF = Regex("^s(\\d+)\\.")

/** 用的人需要告诉晃儿的一项。 */
@Serializable
data class CardAsk(
    val key: String = "",
    val label: String = "",
    val type: String = "text",
    val privacy: String = CardWire.P1,
    /** context = 晃儿先从本机取(城市、常用地址、已装 App),取不到再问。 */
    val source: String = CardWire.SOURCE_ASK,
    val `when`: String = CardWire.WHEN_ALWAYS,
    val default: String? = null,
    val options: List<String> = emptyList(),
) {
    val fromContext: Boolean get() = source == CardWire.SOURCE_CONTEXT
    val onlyIfAmbiguous: Boolean get() = `when` == CardWire.WHEN_AMBIGUOUS
}

@Serializable
data class CardFailure(
    val stuckStep: Int = 0,
    val stuckReason: String = StuckReason.PAGE_UNKNOWN,
    val stuckApp: String = "",
    val appVersion: String? = null,
)

/** 全局固定执行策略(卡片上不让改)。 */
@Serializable
data class CardPolicy(
    val onFail: String = "stop_card",
    val undo: String = "never",
    val retryReadOnly: Int = 1,
    val resume: String = "from_failed_step",
)

@Serializable
data class CardVersions(val engine: String = "", val apps: Map<String, String> = emptyMap())

/** 列表里失败卡片的「卡在第 N 步 · App」(CardItem 投影)。 */
@Serializable
data class CardStuck(val step: Int = 0, val app: String = "", val appName: String? = null)

/** 列表、详情上的使用统计(服务端算)。 */
@Serializable
data class CardStats(val uses: Int = 0, val usesOk: Int = 0, val okRate: Double? = null, val likes: Int = 0)

/** 分享人(只有昵称和线上的等级;设置里关了「显示昵称」时 nick 为空)。 */
@Serializable
data class CardAuthor(val nick: String = "", val official: Boolean = false, val track: String? = null, val level: Int? = null)

/**
 * 完整卡片(CardForRun 投影:「用这个」回包、对话里的卡片消息;CardDetail 投影少 knowledgeRefs,形状相同)。
 */
@Serializable
data class RouteCard(
    val cardVersion: Int = CardWire.VERSION,
    val shareId: String = "",
    val origin: String = CardWire.ORIGIN_USER,
    val outcome: String = CardWire.ACHIEVED,
    val createdAt: Long = 0,
    val title: String = "",
    val utterance: String = "",
    val scene: String = "other",
    val scenes2: List<String> = emptyList(),
    val sceneConfidence: Double = 0.0,
    val trigger: CardTrigger = CardTrigger(),
    val steps: List<CardStep> = emptyList(),
    val asks: List<CardAsk> = emptyList(),
    val money: String = CardWire.MONEY_NONE,
    val failure: CardFailure? = null,
    val policy: CardPolicy = CardPolicy(),
    val versions: CardVersions = CardVersions(),
    // ---- 列表(CardItem)、详情(CardDetail)、我的路书投影才有的字段;执行不看 ----
    /** 列表给的 App 链(列表没有 steps);读 [appChain]。 */
    @kotlinx.serialization.SerialName("appChain") val chain: List<CardApp> = emptyList(),
    val stuck: CardStuck? = null,
    val stats: CardStats = CardStats(),
    val author: CardAuthor? = null,
    val sharedAt: Long? = null,
    val similar: Int = 0,
    val likedByMe: Boolean = false,
    val usedByMe: Boolean = false,
    /** live / withdrawn / removed(详情、我用过的),见 account.CardState。 */
    val state: String? = null,
    val minEngine: String? = null,
    /** 我分享的:上架状态、审核状态。 */
    val status: String? = null,
    val moderation: String? = null,
    /** 我用过的:最近一次用的时刻和结局。 */
    val lastUsedAt: Long? = null,
    val lastResult: String? = null,
) {
    val achieved: Boolean get() = outcome == CardWire.ACHIEVED
    val official: Boolean get() = origin == CardWire.ORIGIN_OFFICIAL || author?.official == true
    /** 界面用的 App 链([appChain] 的别名)。 */
    val apps: List<CardApp> get() = appChain
    /** 卡在第几步、哪个 App:列表的 stuck,详情的 failure。 */
    val stuckStep: Int? get() = stuck?.step ?: failure?.stuckStep
    val stuckAppName: String? get() = stuck?.let { it.appName ?: it.app }
        ?: failure?.let { f -> steps.firstOrNull { it.n == f.stuckStep }?.app?.name ?: f.stuckApp }
    val hasMoney: Boolean get() = money != CardWire.MONEY_NONE
    val removed: Boolean get() = state == "removed"
    val withdrawn: Boolean get() = state == "withdrawn"
    /** 能不能「用这个」:办成的、没被下架。卡住的只给「看看卡在哪」(决定 11·A)。 */
    val usable: Boolean get() = achieved && !removed
    /** 引用号 shareId@cardVersion(对话里的卡片消息)。 */
    val ref: String get() = "$shareId@$cardVersion"
    /** 本版本能执行:格式版本认得、是办成的卡、有步骤。 */
    val runnable: Boolean get() = cardVersion in 1..CardWire.VERSION && achieved && steps.isNotEmpty()
    /** 相邻去重的 App 链(界面、appChain)。 */
    val appChain: List<CardApp> get() = chain.ifEmpty {
        steps.map { it.app }.fold(mutableListOf<CardApp>()) { acc, a -> if (acc.lastOrNull()?.`package` != a.`package`) acc += a; acc }
    }.take(8)
    fun ask(key: String): CardAsk? = asks.firstOrNull { it.key == key }

    companion object {
        val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false; encodeDefaults = true }
        fun parse(text: String): RouteCard? = runCatching { json.decodeFromString(serializer(), text) }.getOrNull()
        fun encode(card: RouteCard): String = json.encodeToString(serializer(), card)
    }
}
