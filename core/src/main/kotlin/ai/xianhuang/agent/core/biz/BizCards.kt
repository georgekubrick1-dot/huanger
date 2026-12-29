package ai.xianhuang.agent.core.biz

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 对话里的一张业务卡片(双列卡):业务工具结果 `items` 里的一条,基础层整理好交给界面。
 * [extra] 放界面可能用到的零散字段(都转成字符串):rating、avgPrice、distanceM、dealSummary、category、date、
 * memberCount、maxParticipants、status、stopCount(路线节点数)、webUrl、appUrl、page、pageParams.<键>…;
 * 后端多给的标量字段也都在里面。
 */
@Serializable
data class BizCardItem(
    val entityType: String,
    val entityId: String,
    val title: String,
    val subtitle: String? = null,
    val imageUrl: String? = null,
    val extra: Map<String, String> = emptyMap(),
) {
    /** 点开去哪;不跳转的(place、weather、transit…)为 null。 */
    val destination: BizDestination? get() = BizDestination.ofCard(this)

    companion object {
        /** 工具结果里的一条 → 卡片;缺 entityType / entityId / title 的不算。 */
        fun of(item: JsonObject): BizCardItem? {
            val type = item.str("entityType") ?: return null
            val id = item.str("entityId") ?: return null
            val title = item.str("title") ?: return null
            val extra = buildMap {
                item.forEach { (k, v) ->
                    if (k in SKIP) return@forEach
                    (v as? JsonPrimitive)?.contentOrNull?.let { put(k, it) }
                    if (k == "features" && v is JsonArray) put("features", v.toString())
                    // 路线的节点名列表只留个数(路线卡写「N 个地点」)
                    if (k == "stops" && v is JsonArray) put("stopCount", v.size.toString())
                    if (k == "pageTarget" && v is JsonObject) {
                        v.str("page")?.let { put("page", it) }
                        (v["params"] as? JsonObject)?.forEach { (pk, pv) -> (pv as? JsonPrimitive)?.contentOrNull?.let { put("pageParams.$pk", it) } }
                    }
                }
            }
            return BizCardItem(type, id, title, subtitleOf(type, item), item.str("coverUrl") ?: item.str("imageUrl"), extra)
        }

        private val SKIP = setOf("entityType", "entityId", "title", "coverUrl", "imageUrl")

        /** 每类一行副信息。 */
        internal fun subtitleOf(type: String, o: JsonObject): String? {
            fun price(k: String) = o.str(k)?.toDoubleOrNull()?.let { "¥" + if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() }
            val parts = when (type) {
                "shop" -> listOf(o.str("category"), o.str("businessArea") ?: o.str("district"), price("avgPrice")?.let { "$it/人" })
                "scenic" -> listOf(o.str("level"), o.str("category"), o.str("district"))
                "hotel" -> listOf(o.str("brand"), o.str("businessArea") ?: o.str("district"))
                "deal" -> listOf(price("price") ?: price("sellPrice"), price("originalPrice")?.let { "原价$it" })
                "curation" -> listOf(o.str("description"))
                "route" -> listOf(o.str("cityName"), o.str("date"),
                    o.str("memberCount")?.let { m -> o.str("maxParticipants")?.let { "已报 $m/$it" } ?: "已报 $m" })
                else -> listOf(o.str("summary"), o.str("address"))
            }
            return parts.filterNotNull().filter { it.isNotBlank() }.joinToString(" · ").ifEmpty { o.str("oneLiner") ?: o.str("dealSummary") }
        }
    }
}

/** 一次工具调用产出的一批卡片:[runId] 是那次运行(对话里一轮的 `Turn.runId`)。 */
@Serializable
data class BizCardBatch(val runId: String, val tool: String, val items: List<BizCardItem>, val at: Long)

/**
 * 对话里出卡的约定(docs/dev/chat-biz-cards.md 第四节),core 与 app 共用:
 * 只有能点开的这几类条目能成为卡片(白名单);卡片只在模型调用 [SHOW_TOOL] 时发出,
 * 每张卡的 `extra[SOURCE_TOOL]` 是查到它的那个业务工具(路线卡的「发布」按它判断是不是这一轮存好的)。
 */
object BizCardRules {
    val TYPES: Set<String> = setOf("shop", "scenic", "hotel", "curation", "route", DEAL, AMAP)
    /** 团购券卡:点开只用我们返回的链接(appUrl 优先、webUrl 兜底),没有链接不可点。 */
    const val DEAL = "deal"
    /** 打车/导航卡(biz_amap_open,后端 ADR 0051):点开用返回的高德唤端链接(appUrl),没装高德时导航用 webUrl。 */
    const val AMAP = "amap_link"
    const val SHOW_TOOL = "biz_show_cards"
    const val SOURCE_TOOL = "sourceTool"
    /** 卡片在这一轮里的编号(`extra` 里的键,值是十进制数字);回答里写 [BizCardMarkers.of] 引用它。 */
    const val MARKER = "marker"
    /** biz_show_cards 替模型补上的卡(这一轮存好的路线、店铺站点的团购),`extra` 里值为 "1";回答没引用时界面接在最后。 */
    const val AUTO = "auto"
    /** 一次展示的上限。 */
    const val MAX = 6
}

/**
 * 回答里的卡片占位(docs/dev/chat-biz-cards.md 第一节):模型在提到某个推荐的那一行写 `[card:N]`,
 * 界面在那一行后面插上编号 N 的卡片;显示文字、复制、搜索、通知里都去掉占位。
 */
object BizCardMarkers {
    private val MARKER = Regex("""\[card:(\d{1,3})]""")
    /** 写到一半的占位(流式回答的结尾):显示时先藏起来,写完再认。 */
    private val PARTIAL = Regex("""\[(c(a(r(d(:\d{0,3})?)?)?)?)?$""")

    fun of(number: Int): String = "[card:$number]"

    /** 文字里引用到的编号,按出现顺序、去重。 */
    fun numbers(text: String): List<Int> = MARKER.findAll(text).mapNotNull { it.groupValues[1].toIntOrNull() }.distinct().toList()

    /** 去掉占位;占位独占的行整行去掉,行内的占位连同前面多出的空格去掉。 */
    fun strip(text: String): String {
        if ("[card:" !in text) return text
        return text.lines().mapNotNull { line ->
            if (!MARKER.containsMatchIn(line)) line else MARKER.replace(line, "").trimEnd().takeIf(String::isNotBlank)
        }.joinToString("\n")
    }

    /** 流式回答显示前:去掉结尾写到一半的占位。 */
    fun trimPartial(text: String): String = PARTIAL.find(text)?.takeIf { it.value.isNotEmpty() }?.let { text.substring(0, it.range.first) } ?: text

    /** 一段文字按占位切开:[Part.Text] 是不含占位的文字,[Part.Cards] 是插在那一行后面的编号(同一行的几张挨在一起)。 */
    fun split(text: String): List<Part> {
        if ("[card:" !in text) return listOf(Part.Text(text))
        val parts = mutableListOf<Part>()
        val buf = StringBuilder()
        for (line in text.lines()) {
            val nums = MARKER.findAll(line).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()
            if (nums.isEmpty()) { buf.append(line).append('\n'); continue }
            val rest = MARKER.replace(line, "").trimEnd()
            if (rest.isNotBlank()) buf.append(rest).append('\n')
            if (buf.isNotBlank()) parts += Part.Text(buf.toString().trimEnd('\n'))
            buf.clear()
            val last = parts.lastOrNull()
            if (last is Part.Cards) parts[parts.lastIndex] = Part.Cards((last.numbers + nums).distinct()) else parts += Part.Cards(nums.distinct())
        }
        if (buf.isNotBlank()) parts += Part.Text(buf.toString().trimEnd('\n'))
        return parts
    }

    sealed interface Part {
        data class Text(val text: String) : Part
        data class Cards(val numbers: List<Int>) : Part
    }
}

/** 业务工具调用后把卡片交给界面;App 实现(见 app 侧 BizCards)。 */
fun interface BizCardSink {
    fun publish(batch: BizCardBatch)
}

/** 从业务工具结果的 `data.items` 取卡片。 */
fun bizCardsOf(items: JsonArray?): List<BizCardItem> = items.orEmpty().mapNotNull { (it as? JsonObject)?.let(BizCardItem::of) }

/** 点开一张卡片、一条消息进 App 里的哪个页面。 */
sealed interface BizDestination {
    /** 店铺详情页 */
    data class Shop(val id: String) : BizDestination
    /** 地点详情页(景区、酒店共用) */
    data class Spot(val type: SpotType, val id: String) : BizDestination
    /** 精选列表页 */
    data class Curation(val listId: String, val title: String? = null) : BizDestination
    /** 路线详情页(含报名) */
    data class Route(val id: String) : BizDestination
    /** 团购、打车/导航:优先拉起美团/高德 App,没有装时开网页 */
    data class External(val webUrl: String?, val appUrl: String?) : BizDestination
    /** 用户主页 */
    data class User(val accountId: String) : BizDestination
    /** 私聊页 */
    data class Conversation(val conversationId: String) : BizDestination
    /** 消息盒子 */
    data object Inbox : BizDestination
    /** 我的一条情报投稿 */
    data class Tip(val id: String) : BizDestination
    /** 会员中心 */
    data object Membership : BizDestination
    /** 「闲晃有新版本」:App 拉起版本更新浮层(0.6.17,消息盒子 targetType=APP_RELEASE,targetId=版本名) */
    data class AppRelease(val versionName: String) : BizDestination

    companion object {
        fun ofCard(c: BizCardItem): BizDestination? = when (c.entityType) {
            "shop" -> Shop(c.entityId)
            "scenic" -> Spot(SpotType.scenic, c.entityId)
            "hotel" -> Spot(SpotType.hotel, c.entityId)
            "curation" -> Curation(c.extra["pageParams.id"] ?: c.entityId, c.title)
            "route" -> Route(c.entityId)
            "deal", BizCardRules.AMAP -> (c.extra["pageParams.webUrl"] ?: c.extra["webUrl"]).let { web ->
                val app = c.extra["pageParams.appUrl"] ?: c.extra["appUrl"]
                if (web == null && app == null) null else External(web, app)
            }
            "conversation" -> Conversation(c.extra["pageParams.id"] ?: c.entityId)
            "notification" -> Inbox
            else -> null
        }

        /** 消息盒子条目的 targetType / targetId。 */
        fun ofInbox(targetType: String?, targetId: String?): BizDestination? = when (targetType?.uppercase()) {
            null -> null
            "ROUTE", "ROUTE_APPLICATION" -> targetId?.let(::Route)
            "IM_CONVERSATION", "CONVERSATION" -> targetId?.let(::Conversation)
            "SHOP" -> targetId?.let(::Shop)
            "SCENIC" -> targetId?.let { Spot(SpotType.scenic, it) }
            "HOTEL" -> targetId?.let { Spot(SpotType.hotel, it) }
            "USER", "ACCOUNT" -> targetId?.let(::User)
            "TIP" -> targetId?.let(::Tip)
            "MEMBERSHIP" -> Membership
            "APP_RELEASE" -> targetId?.takeIf { it.isNotBlank() }?.let(::AppRelease)
            else -> null
        }

        /** 收藏项点开去哪。 */
        fun ofFavorite(f: Favorite): BizDestination = when (f.targetType) {
            FavoriteType.SHOP -> Shop(f.targetId)
            FavoriteType.SCENIC -> Spot(SpotType.scenic, f.targetId)
            FavoriteType.HOTEL -> Spot(SpotType.hotel, f.targetId)
            FavoriteType.ROUTE -> Route(f.targetId)
        }
    }
}

internal fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
