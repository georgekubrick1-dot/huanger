package ai.xianhuang.agent.account.cardui

import ai.xianhuang.agent.account.HuangerAccount
import ai.xianhuang.agent.account.HuangerApi
import ai.xianhuang.agent.account.LikeState
import ai.xianhuang.agent.account.PioneerLevel
import ai.xianhuang.agent.account.LushuClient

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put
import java.net.URLEncoder

/*
 * 路书卡片(0.7.2)。
 * 广场、详情、「用这个」、我的路书都按卡片走;老的 /lushu/plaza* 对新 App 废弃(契约 I-5)。
 * 卡片模型已合成一套(core LushuCard);这里是列表分页、场景、我的路书、使用、举报的回包和卡片接口客户端。
 * 全部字段可选、忽略未知键;卡片里只有 money 标记,没有任何付款保护字段(决定 13,付款按安全中心 PaySwitches 走)。
 */

/** 卡片结果:办成(广场只列办成的)。 */
object CardOutcome {
    const val ACHIEVED = "achieved"
}

/** 卡片级、每段的花钱标记:none / order / pay_entry。 */
object CardMoney {
    const val NONE = "none"
    const val ORDER = "order"
    const val PAY_ENTRY = "pay_entry"
}

/*
 * 卡片本身和里面的步骤、asks、触发、失败点都用 :core 的类型(契约 v1 唯一一套,core 为准);
 * 这里只起别名,界面代码照旧按 cardui.LushuCard 等名字用。
 */
typealias CardApp = ai.xianhuang.agent.core.lushu.CardApp
typealias CardTrigger = ai.xianhuang.agent.core.lushu.CardTrigger
typealias CardOutput = ai.xianhuang.agent.core.lushu.CardOutput
typealias CardStep = ai.xianhuang.agent.core.lushu.CardStep
typealias CardAsk = ai.xianhuang.agent.core.lushu.CardAsk
typealias CardFailure = ai.xianhuang.agent.core.lushu.CardFailure
typealias CardStuck = ai.xianhuang.agent.core.lushu.CardStuck
typealias CardStats = ai.xianhuang.agent.core.lushu.CardStats
typealias CardAuthor = ai.xianhuang.agent.core.lushu.CardAuthor
typealias CardVersions = ai.xianhuang.agent.core.lushu.CardVersions
typealias LushuCard = ai.xianhuang.agent.core.lushu.LushuCard

@Serializable
data class CardPage(val items: List<LushuCard> = emptyList(), val nextCursor: String? = null)

@Serializable
data class SceneItem(val code: String = "", val name: String = "", val count: Int = 0)

@Serializable
data class SceneGroup(val code: String = "", val name: String = "", val scenes: List<SceneItem> = emptyList())

@Serializable
data class SceneList(val version: Int = 0, val groups: List<SceneGroup> = emptyList()) {
    val scenes: List<SceneItem> get() = groups.flatMap { it.scenes }
    fun nameOf(code: String): String? = scenes.firstOrNull { it.code == code }?.name
}

/** 开路人那条线的等级(与 [PioneerLevel] 同形);服务端还会给 fixer,忽略。 */
@Serializable
data class CardLines(val pioneer: PioneerLevel? = null)

@Serializable
data class MyCardsSummary(val total: Int = 0, val pending: Int = 0, val shared: Int = 0, val achieved: Int = 0, val failed: Int = 0, val usedByOthers: Int = 0)

@Serializable
data class MyCardsPage(
    val items: List<LushuCard> = emptyList(),
    val nextCursor: String? = null,
    val summary: MyCardsSummary = MyCardsSummary(),
    val lines: CardLines? = null,
)

/** POST /lushu/cards/:id/use 回包:[useId] 回报时带上,[card] 是 CardForRun 快照(对话里的卡片消息存它)。 */
@Serializable
data class CardUse(val useId: String = "", val card: LushuCard = LushuCard(), val state: String = "live", val stats: CardStats = CardStats())

@Serializable
private data class CardDetailResponse(val card: LushuCard = LushuCard())

@Serializable
data class ReportView(val id: String = "", val status: String = "", val created: Boolean = true)

/** 举报理由(后端 REPORT_REASONS)。 */
enum class CardReportReason(val wire: String) { Spam("SPAM"), Porn("PORN"), Abuse("ABUSE"), Fraud("FRAUD"), Illegal("ILLEGAL"), Other("OTHER") }

/** 广场排序。 */
enum class CardSort(val wire: String) { Hot("hot"), New("new"), Likes("likes") }

/** 广场筛选:场景(场景或组 code)、App(≤5 个包名)、排序;结果固定只看办成的(0.7.2.12)。 */
data class CardQuery(
    val scene: String? = null,
    val apps: List<String> = emptyList(),
    val sort: CardSort = CardSort.Hot,
    val q: String? = null,
) {
    fun params(cursor: String?): String = buildList {
        scene?.takeIf { it.isNotBlank() }?.let { add("scene=" + enc(it)) }
        apps.take(MAX_APPS).takeIf { it.isNotEmpty() }?.let { add("app=" + enc(it.joinToString(","))) }
        add("outcome=" + CardOutcome.ACHIEVED)
        add("sort=" + sort.wire)
        q?.trim()?.takeIf { it.isNotEmpty() }?.let { add("q=" + enc(it.take(40))) }
        cursor?.takeIf { it.isNotBlank() }?.let { add("cursor=" + enc(it)) }
    }.joinToString("&")

    companion object {
        const val MAX_APPS = 5
        internal fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    }
}

/** 卡片接口(契约 §3、§4),基址同 [LushuClient]。 */
class LushuCardClient internal constructor(private val api: HuangerApi) {
    constructor(account: HuangerAccount) : this(account.lushuApi)

    private val json get() = LushuClient.json
    private fun id(s: String) = CardQuery.enc(s)

    suspend fun cards(query: CardQuery, cursor: String? = null): CardPage = json.decodeFromJsonElement(api.get("/lushu/cards?" + query.params(cursor)))
    suspend fun detail(shareId: String): LushuCard = json.decodeFromJsonElement<CardDetailResponse>(api.get("/lushu/cards/${id(shareId)}")).card
    suspend fun like(shareId: String, on: Boolean): LikeState {
        val p = "/lushu/cards/${id(shareId)}/like"
        return json.decodeFromJsonElement(if (on) api.put(p, JsonObject(emptyMap())) else api.delete(p))
    }
    suspend fun use(shareId: String): CardUse = json.decodeFromJsonElement(api.post("/lushu/cards/${id(shareId)}/use", JsonObject(emptyMap())))
    suspend fun report(shareId: String, reason: CardReportReason, description: String?): ReportView =
        json.decodeFromJsonElement(api.post("/lushu/cards/${id(shareId)}/report", buildJsonObject {
            put("reason", reason.wire); description?.trim()?.takeIf { it.isNotEmpty() }?.let { put("description", it.take(500)) }
        }))
    suspend fun scenes(): SceneList = json.decodeFromJsonElement(api.get("/lushu/scenes"))
    suspend fun mine(cursor: String? = null): MyCardsPage =
        json.decodeFromJsonElement(api.get("/lushu/me/cards" + (cursor?.let { "?cursor=" + id(it) } ?: "")))
    suspend fun used(cursor: String? = null): CardPage =
        json.decodeFromJsonElement(api.get("/lushu/me/used" + (cursor?.let { "?cursor=" + id(it) } ?: "")))

    /** 「发布时显示昵称」(GET /lushu/settings 的 showNick,没设过按 true)。 */
    suspend fun showNick(): Boolean = (api.get("/lushu/settings")["showNick"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: true
    suspend fun putShowNick(on: Boolean): Boolean =
        (api.put("/lushu/settings", buildJsonObject { put("showNick", on) })["showNick"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: on
}
