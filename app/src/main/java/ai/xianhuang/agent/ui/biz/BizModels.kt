package ai.xianhuang.agent.ui.biz

import kotlinx.coroutines.flow.Flow

/*
 * 业务页面看到的数据。页面只认这里的类型和 [BizPages] 接口;接口客户端(F1a 的 `BizApi`)、
 * 私聊仓库(F1b 的 `ChatRepository`)由 `BizWiring.kt` 一处转过来,页面不直接碰它们。
 * 字段沿用后端 `place.types.ts`、`route.common.ts`、`im.service.ts` 与 F-CONTRACT 的命名。
 */

/**
 * 一页:后端统一的 `{items, nextCursor}`(没有下一页时 `nextCursor` 为 null 或干脆不给)。
 * 团购列表另带 [total](过滤前在售总数)和 [note](如「价格以美团实时为准」),其余列表没有。
 */
data class Page<T>(val items: List<T>, val nextCursor: String?, val total: Int? = null, val note: String? = null)

/** 接口出错:`code` 是后端的大写错误码,网络不通是 `NETWORK`;`message` 可直接给用户看。 */
class BizError(val status: Int, val code: String, override val message: String) : Exception(message)

/** 发现页的四种排序。 */
enum class PlaceSort(val wire: String, val label: String) {
    Recommend("recommend", "推荐"),
    Distance("distance", "离我最近"),
    Rating("rating", "口碑最好"),
    Popular("popular", "人气最高"),
}

/** 地点详情页、景区/酒店列表共用的类型。 */
enum class SpotType(val label: String) { Scenic("景区"), Hotel("酒店") }

/** 收藏的对象。 */
enum class FavoriteType { SHOP, SCENIC, HOTEL, ROUTE }

data class GeoPoint(val lat: Double, val lng: Double)

data class City(val code: String, val name: String)

data class ShopItem(
    val id: String,
    val name: String,
    val category: String? = null,
    val district: String? = null,
    val businessArea: String? = null,
    val address: String? = null,
    val distanceM: Double? = null,
    val avgPrice: Double? = null,
    val rating: Double? = null,
    val oneLiner: String? = null,
    val coverUrl: String? = null,
    val features: List<String> = emptyList(),
    val dealSummary: String? = null,
    /** 精选榜单里运营写的推荐语;别的列表没有。 */
    val note: String? = null,
)

data class ShopInfo(
    val shop: ShopItem,
    val openingHours: String? = null,
    val tel: String? = null,
    val photos: List<String> = emptyList(),
    val profile: String? = null,
    /** 品牌名(有品牌才有分店)。 */
    val brand: String? = null,
    /** 在哪些生效的官方精选榜单里。 */
    val curationLists: List<CurationRef> = emptyList(),
    /** 已发布的探店视频数。 */
    val videoCount: Int = 0,
)

data class CurationRef(val id: String, val title: String)

data class DealItem(
    val id: String,
    val title: String,
    val sellPrice: Double? = null,
    val originalPrice: Double? = null,
    val validity: String? = null,
    val imageUrl: String? = null,
    val webUrl: String? = null,
    val appUrl: String? = null,
)

data class SpotItem(
    val type: SpotType,
    val id: String,
    val name: String,
    val category: String? = null,
    /** 景区 A 级(5A)或酒店品牌。 */
    val level: String? = null,
    val district: String? = null,
    val address: String? = null,
    val rating: Double? = null,
    val distanceM: Double? = null,
    val coverUrl: String? = null,
    val isFree: Boolean? = null,
)

data class SpotInfo(
    val spot: SpotItem,
    val tel: String? = null,
    val openingHours: String? = null,
    val ticketNote: String? = null,
    /** 景区的预约要求。 */
    val reservation: String? = null,
    val intro: String? = null,
    val tags: List<String> = emptyList(),
    val photos: List<String> = emptyList(),
)

/** 精选榜单卡片(`CurationSummary`)。[shopCount] 含可能已下线的店;起止时间是 ISO。 */
data class CurationItem(
    val id: String,
    val title: String,
    val cityCode: String? = null,
    val shopCount: Int = 0,
    val startsAt: String? = null,
    val endsAt: String? = null,
)

/** 路线的一个节点。[transportMode] / [transportMin] 是从上一个节点过来的方式(walk / transit / drive / ride)和用时。 */
data class RouteNodeItem(
    val title: String,
    val type: String? = null,
    val startAt: String? = null,
    val durationMin: Int? = null,
    val note: String? = null,
    val transportMode: String? = null,
    val transportMin: Int? = null,
    /** 地点封面(只有详情接口给)。 */
    val coverUrl: String? = null,
    val lat: Double? = null,
    val lng: Double? = null,
)

data class RouteItem(
    val id: String,
    val title: String,
    val cityName: String? = null,
    val date: String? = null,
    val description: String? = null,
    val status: String? = null,
    val recruitmentStatus: String? = null,
    val meetingName: String? = null,
    val maxParticipants: Int? = null,
    val memberCount: Int = 0,
    val applyDeadlineAt: String? = null,
    val requiresApproval: Boolean = false,
    val coverUrl: String? = null,
    val nodes: List<RouteNodeItem> = emptyList(),
    val ownerId: String? = null,
    /** 集合 / 出发时间(ISO);草稿可能没有。 */
    val departureAt: String? = null,
    val estimatedEndAt: String? = null,
    /** 发起人写的参与要求。 */
    val requirements: String? = null,
    val publishedAt: String? = null,
) {
    /** 还没发布:AI 生成或保存的草稿。 */
    val isDraft: Boolean get() = status == "DRAFT" || status == "SAVED"
}

/** 路线详情里当前用户能做什么(`viewer`);没登录为 null。 */
data class RouteViewer(val actions: List<String>, val applicationId: String? = null, val applicationStatus: String? = null, val role: String? = null)

/** 详情页的汇总(后端 B4):时长(分钟)、相邻节点直线距离之和(公里)、节点数;算不出的为 null。 */
data class RouteSummaryItem(val durationMin: Int? = null, val distanceKm: Double? = null, val nodeCount: Int = 0)

data class RouteInfo(val route: RouteItem, val viewer: RouteViewer?, val summary: RouteSummaryItem? = null)

/** 地图上的一个点(有坐标的节点,按顺序);静态地图上的序号就是它在列表里的位置。 */
data class MapPoint(val sortOrder: Int, val title: String, val lat: Double, val lng: Double)

/** 路线地图数据(`GET /v1/routes/:id/map`);[path] 是 [lng, lat] 折线,没有时为 null。 */
data class RouteMapInfo(val points: List<MapPoint>, val path: List<Pair<Double, Double>>?, val pathSource: String?)

/** 一条报名(发起人在报名管理里看);[status] 是 PENDING / APPROVED / REJECTED / WITHDRAWN / EXPIRED / CANCELLED。 */
data class ApplicationItem(
    val id: String,
    val applicantId: String,
    val applicantName: String,
    val message: String? = null,
    val status: String = "",
    val rejectReason: String? = null,
    val createdAt: String? = null,
)

/** 路线成员;[role] 是 OWNER / MEMBER。 */
data class MemberItem(val accountId: String, val displayName: String, val role: String = "MEMBER", val joinedAt: String? = null)

/** 发布页填的内容。集合地点是名称 + 坐标(GCJ-02);时间是带时区的 ISO。 */
data class PublishForm(
    val maxParticipants: Int,
    val meetingName: String,
    val meetingLat: Double,
    val meetingLng: Double,
    val meetingAt: String,
    val applyDeadlineAt: String,
    val requirements: String? = null,
    val requiresApproval: Boolean = true,
)

/** 举报理由(后端 REPORT_REASONS)。 */
enum class ReportReason(val label: String) { SPAM("垃圾广告"), PORN("色情低俗"), ABUSE("辱骂骚扰"), FRAUD("诈骗"), ILLEGAL("违法违规"), OTHER("其他") }

data class TripItem(val route: RouteItem, val role: String, val applicationStatus: String? = null, val draft: Boolean = false)

data class Counts(val following: Int = 0, val followers: Int = 0, val friends: Int = 0)

data class Relation(val following: Boolean = false, val followedBy: Boolean = false) {
    val friends: Boolean get() = following && followedBy
}

/** 用户主页(`GET /v1/social/users/:id`,`me` 是自己)。 */
data class UserInfo(
    val accountId: String,
    val displayName: String,
    val avatarUrl: String? = null,
    val signature: String? = null,
    val tags: List<String> = emptyList(),
    val level: Int? = null,
    val counts: Counts = Counts(),
    val relation: Relation = Relation(),
)

/** 列表里的一个用户。 */
data class UserItem(
    val accountId: String,
    val displayName: String,
    val avatarUrl: String? = null,
    val signature: String? = null,
    val level: Int? = null,
    val relation: Relation = Relation(),
)

data class FavoriteItem(val type: FavoriteType, val targetId: String, val title: String?, val coverUrl: String?)

data class ConversationItem(
    val id: String,
    val title: String,
    val peerAccountId: String? = null,
    val avatarUrl: String? = null,
    val preview: String? = null,
    val lastAt: String? = null,
    val unread: Int = 0,
    val canSend: Boolean = true,
)

/** 私聊页要的那一份会话:消息(从早到晚,带发送状态)、往上翻、发文字和图片、失败重发、已读。 */
interface ChatThreadView {
    val conversation: kotlinx.coroutines.flow.StateFlow<Loadable<ConversationItem>>
    val bubbles: kotlinx.coroutines.flow.StateFlow<List<ChatBubble>>
    /** 更早的历史:加载中、出错、到顶。 */
    val history: kotlinx.coroutines.flow.StateFlow<PageState<*>>
    /** 一次性提示(不能重试的发送失败等)。 */
    val notice: kotlinx.coroutines.flow.StateFlow<String?>
    fun noticeShown()
    fun load()
    fun loadOlder()
    fun retryHistory()
    /** 返回 false 表示没发(空的、太长)。 */
    fun sendText(raw: String): Boolean
    fun sendImage(image: PickedImage)
    /** 只对发送失败的那条:用同一个 clientMessageId 重发。 */
    fun retry(clientMessageId: String)
    fun markRead()
    /** 私聊页看得见([on])/离开:正在看的会话不弹通知。默认什么也不做。 */
    fun viewing(on: Boolean) {}
    /** 能不能发(对方停用、会话关闭后为 false);默认看会话本身的 canSend。 */
    val canSend: kotlinx.coroutines.flow.StateFlow<Boolean>? get() = null
}

/** 选好的一张图:系统给的地址和已经压好的 JPEG。 */
class PickedImage(val uri: String, val bytes: ByteArray, val mimeType: String)

/** 一条私聊。本地刚发出、还没回来的那条 [id] 为 null,按 [clientMessageId] 对上。 */
data class MessageItem(
    val id: String?,
    val clientMessageId: String?,
    val senderAccountId: String?,
    val sequence: Long,
    val text: String,
    val imageUrl: String? = null,
    val imageMediaId: String? = null,
    val sentAt: String? = null,
    /** 后端的 `juggleMessageId`:SDK 实时消息按它和历史合并。 */
    val juggleMessageId: String? = null,
    /** 个人名片消息的名片;其他消息为 null。 */
    val card: ai.xianhuang.agent.im.ChatContactCard? = null,
)

data class InboxEntry(
    val id: String,
    val title: String,
    val summary: String? = null,
    val occurredAt: String? = null,
    val read: Boolean = false,
    /** 点开去哪;不跳转的为 null。 */
    val target: BizPage? = null,
)

/** 对话里工具结果的一张卡(F1a 的 `BizCardItem` 转过来)。[target] 为 null 不跳转;[external] 是团购的美团链接。 */
data class CardItem(
    val entityType: String,
    val entityId: String,
    val title: String,
    val subtitle: String? = null,
    val imageUrl: String? = null,
    val badge: String? = null,
    val target: BizPage? = null,
    val external: ExternalLink? = null,
    /** 路线卡要的零散字段:cityName、date、status、stopCount(节点数)。 */
    val extra: Map<String, String> = emptyMap(),
    /**
     * 产出这批卡的工具:新批次是 `biz_show_cards`,查到它的业务工具在 `extra[BizCardRules.SOURCE_TOOL]`;
     * 旧对话里自动发的批次这里就是业务工具本身(如 `biz_route_save`)。
     */
    val tool: String? = null,
)

/**
 * 对话里一轮的一批卡片(一次 `biz_show_cards` 调用,旧对话里是一次业务工具调用):
 * [index] 是它在这一轮里的序号(只追加,列表键用它),[at] 是出卡时刻,按它排进对话流。
 */
data class CardBatchItem(val index: Int, val at: Long, val tool: String, val cards: List<CardItem>)

/** 一轮(运行)的卡片批次:[current] 是此刻已有的(第一帧就画,不先画空),[updates] 之后的变化。 */
class RunCardBatches(val current: () -> List<CardBatchItem>, val updates: Flow<List<CardBatchItem>>) {
    companion object {
        val Empty = RunCardBatches({ emptyList() }, kotlinx.coroutines.flow.flowOf(emptyList()))
    }
}

data class ExternalLink(val webUrl: String?, val appUrl: String?)

// ---------- 会员中心 ----------

/**
 * 一条成长线(或总等级):[display] 是后端给的「L3」(老后端「LV3」,取到时已规范成 L3)「顶级·2」;[nextGap] 为 null 表示已到顶。
 * 可序列化:路书页按账号把上次取到的成长线存进本机文件(0.7.1,冷启动第一次进页不闪)。
 */
@kotlinx.serialization.Serializable
data class TrackInfo(
    val code: String,
    val name: String,
    val points: Int,
    val level: Int,
    val display: String,
    val nextGap: Int? = null,
    /** 已下线的线:照样展示、可佩戴,只是不再计分。 */
    val active: Boolean = true,
    /** L1–L7 累计门槛;为空时进度只能按 [nextGap] 估。 */
    val thresholds: List<Int> = emptyList(),
    /** 最近一次升级时间(ISO)。 */
    val maxLevelAt: String? = null,
)

data class CertInfo(val code: String, val name: String)

/** `GET /v1/membership/me`。[featured] 是正在佩戴的勋章 code(成长线或认证),[featuredManual] 是自己选过的。 */
data class MembershipInfo(
    val total: TrackInfo,
    val tracks: List<TrackInfo>,
    val certifications: List<CertInfo> = emptyList(),
    val featured: List<String> = emptyList(),
    val featuredManual: Boolean = false,
) {
    /** 能佩戴的:展示等级到 1 级的线和有效认证。 */
    val wearable: List<String> get() = tracks.filter { it.level >= 1 }.map { it.code } + certifications.map { it.code }
    fun nameOf(code: String): String = tracks.firstOrNull { it.code == code }?.name ?: certifications.firstOrNull { it.code == code }?.name ?: code
}

/** 一条贡献记录(计分单位)。[valid] 为 false 是撤销了的。 */
data class UnitItem(val id: String, val trackCode: String, val points: Int, val valid: Boolean, val reason: String, val createdAt: String?)

/** 一次升级(庆祝弹窗用);[code] 为 null 是总等级。 */
data class UpgradeItem(val code: String?, val name: String, val toLevel: Int)

/**
 * 成长线在 App 里叫什么(0.6.17):后端的活跃天数线名字是「闲晃 X 天」(`membership.rules.ts`),App 一律显示成「闲晃天数」,
 * 天数照旧在等级、进度那些原来放数值的地方显示。别的线用后端给的名字;后端改了名(不再是「闲晃 X 天」)也照用后端的。
 * 同 RN `rn/src/biz/membership.ts` 的 `trackName`。
 */
object TrackNames {
    const val ACTIVE_DAYS = "ACTIVE_DAYS"
    const val ACTIVE_DAYS_NAME = "闲晃天数"
    private val OLD = Regex("""^闲晃\s*[xX×]\s*天$""")

    fun display(code: String?, name: String): String =
        if (code == ACTIVE_DAYS && (name.isBlank() || OLD.matches(name.trim()))) ACTIVE_DAYS_NAME else name
}

// ---------- 情报站 ----------

/** 三种投稿;[wire] 是后端的 type,也是会员成长线 code。 */
enum class TipKind(val wire: String, val label: String, val slogan: String) {
    Dining("DINING_RADAR", "干饭雷达", "推荐宝藏店铺"),
    Fun("FUN_DETECTIVE", "乐子侦探", "推荐好玩去处"),
    Photo("PHOTO_SPOT_HUNTER", "机位猎手", "分享我的机位");

    companion object {
        fun of(wire: String?): TipKind? = entries.firstOrNull { it.wire == wire }
    }
}

/** 一种投稿的表单规则(取自 `GET /v1/tips/options`,不写死)。 */
data class TipRule(
    val kind: TipKind,
    val title: String,
    val nameRequired: Boolean,
    val bodyMin: Int,
    val bodyMax: Int,
    val imagesMin: Int,
    val imagesMax: Int,
)

data class CodeName(val code: String, val name: String)

data class TipOptionsInfo(
    val rules: List<TipRule>,
    val reasons: List<CodeName>,
    val maxReasons: Int,
    val categories: List<CodeName>,
) {
    fun rule(kind: TipKind): TipRule? = rules.firstOrNull { it.kind == kind }
}

/** 投稿的位置:GCJ-02 坐标和一行地址(可能没有)。 */
data class TipSpot(val lat: Double, val lng: Double, val address: String? = null)

/** 投稿里随类型变化的字段;用不到的为空。金额单位是分。 */
data class TipDetails(
    val reasonCodes: List<String> = emptyList(),
    val perPersonCents: Int? = null,
    val recommendedDishes: String? = null,
    val categoryCode: String? = null,
    val ticketCents: Int? = null,
    val bestTime: String? = null,
)

data class TipImageItem(val mediaId: String, val url: String?)

/** 我的一条投稿。[status] 是后端的 SUBMITTED / REVIEWING / ADOPTED / REJECTED / DUPLICATE。 */
data class TipItem(
    val id: String,
    val kind: TipKind?,
    val name: String?,
    val address: String?,
    val body: String,
    val status: String,
    val createdAt: String? = null,
    val reviewNote: String? = null,
    val reviewedAt: String? = null,
    val canResubmit: Boolean = false,
    /** 已经重提过:重提出来的那条的 id。 */
    val resubmissionId: String? = null,
    val resubmissionOfId: String? = null,
    val images: List<TipImageItem> = emptyList(),
    val details: TipDetails = TipDetails(),
    val cityCode: String? = null,
    val spot: TipSpot? = null,
)

/** 提交的一条投稿(已经通过页面上的检查)。 */
data class TipSubmission(
    val kind: TipKind,
    val cityCode: String,
    val name: String?,
    val spot: TipSpot,
    val body: String,
    val imageMediaIds: List<String>,
    val details: TipDetails,
    val resubmissionOfId: String? = null,
)

/**
 * 业务页面要的全部数据。实现是 `BizWiring.kt` 里转接 F1a/F1b 的那一个;单测和预览用假的。
 * 所有函数可能抛 [BizError]。
 */
interface BizPages {
    /** 自己的账号 id;私聊里分左右用。 */
    val myAccountId: String?

    suspend fun cities(): List<City>
    /** 「离我最近」要的位置;没权限、定不到为 null。 */
    suspend fun location(): GeoPoint?

    suspend fun shops(city: String?, query: String?, sort: PlaceSort, at: GeoPoint?, cursor: String?, limit: Int): Page<ShopItem>
    suspend fun shop(id: String): ShopInfo
    suspend fun shopBranches(id: String, cursor: String?, limit: Int): Page<ShopItem>
    suspend fun shopDeals(id: String, cursor: String?, limit: Int): Page<DealItem>
    suspend fun spots(type: SpotType, city: String?, query: String?, cursor: String?, limit: Int): Page<SpotItem>
    suspend fun spot(type: SpotType, id: String): SpotInfo
    /** 城市当前生效的精选榜单;[city] 后端必填。 */
    suspend fun curations(city: String, cursor: String?, limit: Int): Page<CurationItem>
    suspend fun curationShops(listId: String, cursor: String?, limit: Int): Page<ShopItem>

    suspend fun routes(city: String?, query: String?, cursor: String?, limit: Int): Page<RouteItem>
    suspend fun route(id: String): RouteInfo
    suspend fun applyRoute(id: String, message: String?)
    suspend fun withdrawApplication(applicationId: String)
    /** 删掉自己的草稿。 */
    suspend fun deleteRoute(id: String)
    /** 路线地图的点和路径。 */
    suspend fun routeMap(id: String): RouteMapInfo
    /** 后端生成的路线静态地图(PNG 字节),[w]×[h] 像素。 */
    suspend fun routeMapImage(id: String, w: Int, h: Int): ByteArray
    /** 发布本人草稿;[idempotencyKey] 同一次点击的重试用同一个。 */
    suspend fun publishRoute(id: String, form: PublishForm, idempotencyKey: String) {}
    /** 地名转坐标(发布页手填集合地点时用);找不到为 null。 */
    suspend fun geocode(address: String, city: String?): GeoPoint? = null
    /** 发起人取消招募。 */
    suspend fun cancelRoute(id: String, reason: String?) {}
    /** 成员退出。 */
    suspend fun leaveRoute(id: String) {}
    /** 发起人看报名;[status] 为 null 是全部。 */
    suspend fun applications(routeId: String, status: String?, cursor: String?, limit: Int): Page<ApplicationItem> = Page(emptyList(), null)
    suspend fun approveApplication(applicationId: String) {}
    suspend fun rejectApplication(applicationId: String, reason: String?) {}
    suspend fun members(routeId: String): List<MemberItem> = emptyList()
    suspend fun removeMember(routeId: String, accountId: String) {}
    /** 举报;[targetType] 是 ROUTE / USER / IM_MESSAGE。 */
    suspend fun report(targetType: String, targetId: String, reason: ReportReason, description: String?) {}
    /** 我的行程(含本人草稿),按出发时间分页,没日期的草稿排在后面。 */
    suspend fun trips(cursor: String?, limit: Int): Page<TripItem>

    suspend fun user(accountId: String): UserInfo
    suspend fun follow(accountId: String)
    suspend fun unfollow(accountId: String)
    suspend fun follows(kind: FollowKind, accountId: String, cursor: String?, limit: Int): Page<UserItem>
    suspend fun users(query: String?, cursor: String?, limit: Int): Page<UserItem>
    suspend fun updateProfile(displayName: String?, signature: String?, tags: List<String>?, avatarMediaId: String?): UserInfo
    suspend fun uploadAvatar(bytes: ByteArray, mimeType: String): String

    suspend fun favorites(type: FavoriteType, cursor: String?, limit: Int): Page<FavoriteItem>
    suspend fun favoriteStatus(type: FavoriteType, id: String): Boolean
    suspend fun setFavorite(type: FavoriteType, id: String, on: Boolean, title: String?, coverUrl: String?)

    suspend fun conversations(cursor: String?, limit: Int): Page<ConversationItem>
    suspend fun conversation(id: String): ConversationItem
    suspend fun openDirect(peerAccountId: String): ConversationItem
    /** 历史:新的在前,游标往更早翻。 */
    suspend fun messages(conversationId: String, cursor: String?, limit: Int): Page<MessageItem>
    /** 后端代发(ADR 0022);重试必须带同一个 [clientMessageId]。 */
    suspend fun sendText(conversationId: String, clientMessageId: String, text: String): MessageItem
    suspend fun sendImage(conversationId: String, clientMessageId: String, bytes: ByteArray, mimeType: String): MessageItem
    suspend fun markRead(conversationId: String, upToSequence: Long?)
    /** 这个会话实时进来的消息(F1b 的 JuggleIM / WebSocket 合并后);没接上时是空流。 */
    fun incoming(conversationId: String): Flow<MessageItem>
    fun newClientMessageId(): String

    /**
     * 一个私聊页的数据与发送。默认实现 [ChatState] 直接用上面几个 REST 方法;
     * 接上 F1b 的 `ChatRepository` 后由接线层换成它的 `ChatThread`(合并了 JuggleIM 实时消息和通知)。
     */
    fun chatThread(conversationId: String, scope: kotlinx.coroutines.CoroutineScope): ChatThreadView = ChatState(this, scope, conversationId)

    /** 晃友 Tab 的点:私聊未读 + 「晃儿通知」未读(本机晃儿提醒不算);没接上实时层时恒为 0。 */
    val unreadTotal: kotlinx.coroutines.flow.StateFlow<Int> get() = NoUnread
    /** 有变化的会话 id(新消息、已读、重连补齐);会话列表据此刷新。 */
    val conversationChanges: Flow<String> get() = kotlinx.coroutines.flow.emptyFlow()

    suspend fun inbox(cursor: String?, limit: Int): Page<InboxEntry>
    suspend fun markInboxRead(id: String)

    suspend fun membership(): MembershipInfo
    /** 贡献记录;[track] 为 null 是全部。 */
    suspend fun membershipUnits(track: String?, cursor: String?, limit: Int): Page<UnitItem>
    /** 佩戴:[codes] 为 null 回到默认(按等级自动选),空列表是都不戴。 */
    suspend fun setFeaturedBadges(codes: List<String>?): MembershipInfo

    suspend fun tipOptions(): TipOptionsInfo
    suspend fun myTips(kind: TipKind?, cursor: String?, limit: Int): Page<TipItem>
    suspend fun tip(id: String): TipItem
    /** 上传一张投稿图片,返回 mediaId。 */
    suspend fun uploadTipImage(bytes: ByteArray, mimeType: String): String
    /** 提交;[idempotencyKey] 同一份内容重试时用同一个。 */
    suspend fun submitTip(s: TipSubmission, idempotencyKey: String): TipItem
    /** 投稿要的当前位置(GCJ-02)和地址;没权限、定不到为 null。 */
    suspend fun tipSpot(): TipSpot?
    fun newIdempotencyKey(): String = java.util.UUID.randomUUID().toString()

    /** 对话里某一轮(运行)的卡片批次,按出卡先后。 */
    fun batches(runId: String): RunCardBatches = RunCardBatches.Empty

    /**
     * 卡片封面的新地址:卡片存下来时带的是 15 分钟有效的签名地址,过期后取不到图,按实体重新问一次。
     * 不认识的类型、没有图为 null。
     */
    suspend fun cardImage(card: CardItem): String? = null
}

private val NoUnread: kotlinx.coroutines.flow.StateFlow<Int> = kotlinx.coroutines.flow.MutableStateFlow(0)

enum class FollowKind(val label: String) { Following("关注"), Followers("粉丝"), Friends("晃友") }

/**
 * 首次加载占位用的「空数据」:页面按真内容的样子画一遍但看不见([GhostState]),只用来量尺寸,不显示、不当真数据用。
 * 同 RN `rn/src/biz/placeholders.ts`。
 */
object BizPlaceholders {
    private fun track(code: String) = TrackInfo(code, "\u3000\u3000\u3000\u3000", 0, 0, "L0", nextGap = 1, thresholds = listOf(1, 2, 3))
    val MEMBERSHIP = MembershipInfo(
        total = track("TOTAL"),
        tracks = (MembershipLook.CONTRIBUTION + MembershipLook.BEHAVIOR).map(::track),
    )
    val USER = UserInfo(accountId = "", displayName = " ")
}
