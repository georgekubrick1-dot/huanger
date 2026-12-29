package ai.xianhuang.agent.core.biz

import kotlinx.serialization.Serializable

// 业务接口的数据类。字段名照后端;都可空或有默认值(后端并行开发,多给的忽略、少给的不报错)。

// ---------- 账号 ----------

@Serializable
data class Profile(
    val id: String = "",
    val displayName: String = "",
    val bio: String? = null,
    val avatarMediaId: String? = null,
    val avatarUrl: String? = null,
    val phoneMask: String? = null,
    val signature: String? = null,
    val tags: List<String> = emptyList(),
    val level: Int? = null,
    val roles: List<String> = emptyList(),
)

// ---------- 社交 ----------

@Serializable
data class Relation(val following: Boolean = false, val followedBy: Boolean = false) {
    /** 互相关注 = 晃友。 */
    val friends: Boolean get() = following && followedBy
}

@Serializable
data class SocialCounts(val following: Int = 0, val followers: Int = 0, val friends: Int = 0)

@Serializable
data class UserProfile(
    val accountId: String = "",
    val displayName: String = "",
    val avatarUrl: String? = null,
    val signature: String? = null,
    val tags: List<String> = emptyList(),
    val level: Int? = null,
    val counts: SocialCounts = SocialCounts(),
    val relation: Relation = Relation(),
)

@Serializable
data class UserCard(
    val accountId: String = "",
    val displayName: String = "",
    val avatarUrl: String? = null,
    val signature: String? = null,
    val level: Int? = null,
    val relation: Relation = Relation(),
)

// ---------- 收藏 ----------

@Serializable
enum class FavoriteType { SHOP, SCENIC, HOTEL, ROUTE }

@Serializable
data class Favorite(
    val targetType: FavoriteType = FavoriteType.SHOP,
    val targetId: String = "",
    val title: String? = null,
    val coverUrl: String? = null,
    val createdAt: String? = null,
)

// ---------- 地点 ----------

@Serializable
data class LatLng(val lat: Double = 0.0, val lng: Double = 0.0)

enum class PlaceSort(val wire: String) { Recommend("recommend"), Distance("distance"), Rating("rating"), Popular("popular") }

@Suppress("EnumEntryName")
@Serializable
enum class SpotType { scenic, hotel }

@Serializable
data class ShopSummary(
    val id: String = "",
    val name: String = "",
    val location: LatLng? = null,
    val address: String? = null,
    val district: String? = null,
    val businessArea: String? = null,
    val category: String? = null,
    val distanceM: Double? = null,
    val avgPrice: Double? = null,
    val rating: Double? = null,
    val oneLiner: String? = null,
    val coverUrl: String? = null,
    val matchedFeatures: List<String> = emptyList(),
    val dealSummary: String? = null,
    val hasProfile: Boolean = false,
    /** 精选榜单里的店:运营推荐语。 */
    val note: String? = null,
)

@Serializable
data class CurationRef(val id: String = "", val title: String = "")

@Serializable
data class ShopDetail(
    val id: String = "",
    val name: String = "",
    val location: LatLng? = null,
    val address: String? = null,
    val district: String? = null,
    val businessArea: String? = null,
    val category: String? = null,
    val avgPrice: Double? = null,
    val rating: Double? = null,
    val oneLiner: String? = null,
    val coverUrl: String? = null,
    val dealSummary: String? = null,
    val hasProfile: Boolean = false,
    val openingHours: String? = null,
    val tel: String? = null,
    val photos: List<String> = emptyList(),
    val profile: String? = null,
    val features: List<String> = emptyList(),
    val brand: String? = null,
    /** 在哪些生效的官方精选里 */
    val curationLists: List<CurationRef> = emptyList(),
    /** 已发布的探店视频数 */
    val videoCount: Int = 0,
)

/** 团购列表的一页:另带过滤前在售总数 [total] 和说明 [note](如「价格以美团实时为准」)。 */
@Serializable
data class DealPage(val items: List<Deal> = emptyList(), val nextCursor: String? = null, val total: Int? = null, val note: String? = null) {
    val page: Page<Deal> get() = Page(items, nextCursor)
}

@Serializable
data class Deal(
    val id: String = "",
    val title: String = "",
    val kind: String? = null,
    val sellPrice: Double? = null,
    val originalPrice: Double? = null,
    val perPerson: Double? = null,
    val partyMin: Int? = null,
    val partyMax: Int? = null,
    val validity: String? = null,
    val timeRules: List<String> = emptyList(),
    val useLimit: String? = null,
    val imageUrl: String? = null,
    val webUrl: String? = null,
    val appUrl: String? = null,
    val scope: String? = null,
)

/** 景区与酒店共用的列表项(两者字段的并集)。 */
@Serializable
data class SpotSummary(
    /** scenic / hotel(认不出的为 null) */
    val type: SpotType? = null,
    val id: String = "",
    val name: String = "",
    /** 酒店:hotel / homestay / apartment / hostel */
    val kind: String? = null,
    val category: String? = null,
    /** 景区 A 级 */
    val level: String? = null,
    val brand: String? = null,
    val district: String? = null,
    val businessArea: String? = null,
    val address: String? = null,
    val location: LatLng? = null,
    val distanceM: Double? = null,
    val rating: Double? = null,
    val isFree: Boolean? = null,
    val visitMinutes: Int? = null,
    val openOnDate: Boolean? = null,
    val coverUrl: String? = null,
)

@Serializable
data class ScenicSpotPoint(val name: String = "", val kind: String? = null, val location: LatLng? = null, val tip: String? = null)

@Serializable
data class SpotDetail(
    val type: SpotType? = null,
    val id: String = "",
    val name: String = "",
    val kind: String? = null,
    val category: String? = null,
    val level: String? = null,
    val brand: String? = null,
    val district: String? = null,
    val businessArea: String? = null,
    val address: String? = null,
    val location: LatLng? = null,
    val rating: Double? = null,
    val isFree: Boolean? = null,
    val visitMinutes: Int? = null,
    val coverUrl: String? = null,
    val tel: String? = null,
    val openingHours: String? = null,
    val ticketNote: String? = null,
    val reservation: String? = null,
    val intro: String? = null,
    val profile: String? = null,
    val tags: List<String> = emptyList(),
    val photos: List<String> = emptyList(),
    val spots: List<ScenicSpotPoint> = emptyList(),
)

@Serializable
data class Curation(
    val id: String = "",
    val title: String = "",
    val cityCode: String? = null,
    /** 榜单条目数(含可能已下线的店) */
    val shopCount: Int? = null,
    val startsAt: String? = null,
    val endsAt: String? = null,
)

// ---------- 路线 ----------

@Serializable
data class RouteMeeting(val name: String? = null, val lat: Double? = null, val lng: Double? = null)

@Serializable
data class RouteNode(
    val sortOrder: Int = 0,
    val type: String = "",
    val placeId: String? = null,
    val title: String = "",
    val lat: Double? = null,
    val lng: Double? = null,
    val openingHours: String? = null,
    val startAt: String? = null,
    val durationMin: Int? = null,
    val transportMode: String? = null,
    val transportMin: Int? = null,
    val note: String? = null,
    /** 地点封面(签名链接,约 15 分钟有效;只有详情接口给,不缓存链接)。 */
    val coverUrl: String? = null,
)

@Serializable
data class RouteView(
    val id: String = "",
    val ownerId: String = "",
    val title: String = "",
    val city: String = "",
    val cityName: String = "",
    val date: String? = null,
    val description: String? = null,
    val status: String = "",
    val recruitmentStatus: String = "",
    val departureAt: String? = null,
    val estimatedEndAt: String? = null,
    val meeting: RouteMeeting? = null,
    val maxParticipants: Int? = null,
    val memberCount: Int = 0,
    val applyDeadlineAt: String? = null,
    val requiresApproval: Boolean = false,
    val requirements: String? = null,
    val publishedAt: String? = null,
    val revision: Int = 0,
    val coverUrl: String? = null,
    val nodes: List<RouteNode> = emptyList(),
)

@Serializable
data class RouteMyApplication(val id: String = "", val status: String = "")

@Serializable
data class RouteViewer(
    /** edit / publish / delete / cancel / manage_applications / apply / withdraw / leave … */
    val actions: List<String> = emptyList(),
    val myApplication: RouteMyApplication? = null,
    val myRole: String? = null,
)

/** 详情页的汇总(B4):时长、直线距离、节点数;算不出的为 null。 */
@Serializable
data class RouteSummary(
    val durationMin: Int? = null,
    val distanceKm: Double? = null,
    /** 恒为 straight(直线距离之和)。 */
    val distanceKind: String? = null,
    val nodeCount: Int = 0,
)

@Serializable
data class RouteDetail(val route: RouteView = RouteView(), val viewer: RouteViewer? = null, val summary: RouteSummary? = null)

/** 地图上的一个点:有坐标的节点,按顺序。 */
@Serializable
data class RouteMapPoint(val sortOrder: Int = 0, val lat: Double = 0.0, val lng: Double = 0.0, val title: String = "")

@Serializable
data class RouteMapLeg(val fromSortOrder: Int = 0, val toSortOrder: Int = 0, val source: String = "")

/**
 * `GET /v1/routes/:id/map`:点、整条折线 [path](`[[lng, lat], …]`,有坐标节点不足两个时为 null)、
 * 路径来源(高德步行/驾车/公交/骑行、直线或混合)。
 */
@Serializable
data class RouteMap(
    val points: List<RouteMapPoint> = emptyList(),
    val path: List<List<Double>>? = null,
    val pathSource: String? = null,
    val legs: List<RouteMapLeg> = emptyList(),
)

@Serializable
data class RouteApplication(
    val id: String = "",
    val routeId: String = "",
    val applicantId: String = "",
    val applicantName: String = "",
    val message: String? = null,
    val status: String = "",
    val rejectReason: String? = null,
    val createdAt: String? = null,
    val decidedAt: String? = null,
)

/** 路线成员(`GET /v1/routes/:id/members`);[role] 是 OWNER / MEMBER。 */
@Serializable
data class RouteMember(val accountId: String = "", val displayName: String = "", val role: String = "", val joinedAt: String? = null)

/** 地名转坐标的结果(GCJ-02)。 */
data class GeoHit(val address: String, val lat: Double, val lng: Double)

@Serializable
data class Trip(
    val route: RouteView = RouteView(),
    /** OWNER / MEMBER / APPLICANT */
    val myRole: String = "",
    val applicationStatus: String? = null,
    val memberStatus: String? = null,
    /** 本人的草稿(DRAFT / SAVED);老后端不给时按 route.status 判断,见 [isDraft]。 */
    val draft: Boolean = false,
) {
    val isDraft: Boolean get() = draft || route.status == "DRAFT" || route.status == "SAVED"
}

/** 路线公开搜索:每条是 `{route, distance, keywordHit, seatsLeft}`,外面多包一层,另带检索方式 [mode]。 */
@Serializable
internal data class RouteSearchWire(val items: List<RouteHitWire> = emptyList(), val nextCursor: String? = null, val mode: String? = null)

@Serializable
internal data class RouteHitWire(val route: RouteView = RouteView())

// ---------- 私聊 ----------

@Serializable
/** `POST /v1/im/session`:连 JuggleIM 用(只收消息)。[navAddr] 导航地址,[wsAddr] 长连接地址。 */
data class ImSession(val userId: String = "", val token: String = "", val appKey: String = "", val navAddr: String? = null, val wsAddr: String? = null)

@Serializable
data class ImPeer(val accountId: String = "", val displayName: String = "", val avatarUrl: String? = null)

@Serializable
data class ImImage(
    val mediaId: String? = null,
    val url: String = "",
    val expiresAt: String? = null,
    val width: Int? = null,
    val height: Int? = null,
)

@Serializable
data class ImMessage(
    val id: String = "",
    val conversationId: String = "",
    val sequence: Long = 0,
    val senderAccountId: String? = null,
    val clientMessageId: String? = null,
    /** text / image / system */
    val kind: String = "",
    val text: String = "",
    val image: ImImage? = null,
    val status: String = "",
    val juggleMessageId: String? = null,
    val sentAt: String = "",
)

@Serializable
data class ImConversation(
    val id: String = "",
    val type: String = "",
    val routeId: String? = null,
    val title: String = "",
    val peer: ImPeer? = null,
    val status: String = "",
    val canSend: Boolean = true,
    val unreadCount: Int = 0,
    val lastMessage: ImMessage? = null,
    val lastMessageAt: String? = null,
)

// ---------- 消息盒子 ----------

@Serializable
data class InboxItem(
    val id: String = "",
    val category: String = "",
    val eventType: String = "",
    val title: String = "",
    val summary: String = "",
    val targetType: String? = null,
    val targetId: String? = null,
    val occurredAt: String = "",
    val read: Boolean = false,
) {
    val destination: BizDestination? get() = BizDestination.ofInbox(targetType, targetId)
}

/** `GET /v1/inbox/unread-count`:总数,另按类别(后端给什么都留着)。 */
@Serializable
data class InboxUnread(val total: Int = 0, val byCategory: Map<String, Int> = emptyMap())

// ---------- 会员 ----------

@Serializable
data class MembershipTrack(
    val code: String = "",
    val name: String = "",
    val iconKey: String? = null,
    val active: Boolean = false,
    val points: Int = 0,
    val level: Int = 0,
    /** 超过最高门槛的部分(「顶级·N」的 N)。 */
    val overflow: Int = 0,
    val nextGap: Int? = null,
    val display: String? = null,
    /** 最近一次升级时间(ISO);离线错过的升级按它补弹。 */
    val maxLevelAt: String? = null,
    /** L1–L7 累计门槛;老后端没有这个字段时为空。 */
    val thresholds: List<Int> = emptyList(),
)

@Serializable
data class MembershipTotal(
    val points: Int = 0,
    val level: Int = 0,
    val nextGap: Int? = null,
    val display: String? = null,
    val maxLevelAt: String? = null,
    val thresholds: List<Int> = emptyList(),
)

@Serializable
data class Certification(val code: String = "", val name: String = "", val iconKey: String? = null)

/** `GET /v1/membership/me`(后端 docs/membership.md)。 */
@Serializable
data class Membership(
    val tracks: List<MembershipTrack> = emptyList(),
    val total: MembershipTotal = MembershipTotal(),
    val featuredBadges: List<String> = emptyList(),
    /** DEFAULT(按等级自动选)或 MANUAL(自己选的)。 */
    val featuredMode: String = "DEFAULT",
    val certifications: List<Certification> = emptyList(),
    val updatedAt: String? = null,
)

/** 一条贡献记录(计分单位):`GET /v1/membership/me/units`。 */
@Serializable
data class MembershipUnit(
    val id: String = "",
    val trackCode: String = "",
    val unitType: String = "",
    /** VALID / INVALID(撤销后)。 */
    val status: String = "",
    val points: Int = 0,
    val reason: String = "",
    val createdAt: String = "",
    val updatedAt: String = "",
)

/** `POST /v1/membership/me/active-day`。 */
@Serializable
data class ActiveDayResult(val counted: Boolean = false, val upgrades: List<MembershipUpgrade> = emptyList())

/** 一次升级:[kind] 是 TRACK(成长线,[code] 为线)或 TOTAL(总等级,[code] 为 null)。 */
@Serializable
data class MembershipUpgrade(val kind: String = "", val code: String? = null, val name: String = "", val fromLevel: Int = 0, val toLevel: Int = 0)

// ---------- 情报投稿 ----------

/** 三种投稿;code 与会员成长线相同。 */
enum class TipType { DINING_RADAR, FUN_DETECTIVE, PHOTO_SPOT_HUNTER }

@Serializable
data class TipRange(val min: Int = 0, val max: Int = 0)

@Serializable
data class TipTypeOption(
    val type: String = "",
    val name: String = "",
    val title: String = "",
    val nameRequired: Boolean = false,
    val body: TipRange = TipRange(),
    val images: TipRange = TipRange(),
)

@Serializable
data class TipCodeName(val code: String = "", val name: String = "")

/** `GET /v1/tips/options`:表单规则以后端为准,App 不写死。 */
@Serializable
data class TipOptions(
    val types: List<TipTypeOption> = emptyList(),
    val diningReasons: List<TipCodeName> = emptyList(),
    val maxDiningReasons: Int = 5,
    val venueCategories: List<TipCodeName> = emptyList(),
)

@Serializable
data class TipLocation(val lat: Double = 0.0, val lng: Double = 0.0)

@Serializable
data class TipImage(val mediaId: String = "", val url: String? = null)

/** 一条投稿(本人的)。[details] 各类型字段不同,原样留着。 */
@Serializable
data class Tip(
    val id: String = "",
    val type: String = "",
    val cityCode: String = "",
    val name: String? = null,
    val address: String? = null,
    val location: TipLocation = TipLocation(),
    val mapPoiId: String? = null,
    val body: String = "",
    val details: kotlinx.serialization.json.JsonObject = kotlinx.serialization.json.JsonObject(emptyMap()),
    /** SUBMITTED / REVIEWING / ADOPTED / REJECTED / DUPLICATE。 */
    val status: String = "",
    val reviewNote: String? = null,
    val reviewedAt: String? = null,
    val resubmissionOfId: String? = null,
    val resubmissionId: String? = null,
    val canResubmit: Boolean = false,
    val images: List<TipImage> = emptyList(),
    val imageUrlExpiresAt: String? = null,
    val createdAt: String = "",
)

/** 提交一条投稿([resubmissionOfId] 不为空时是驳回后重提)。坐标是 GCJ-02。 */
data class TipDraft(
    val type: TipType,
    val cityCode: String,
    val name: String?,
    val address: String?,
    val lat: Double,
    val lng: Double,
    val body: String,
    val imageMediaIds: List<String>,
    val details: kotlinx.serialization.json.JsonObject,
    val mapPoiId: String? = null,
    val resubmissionOfId: String? = null,
)

// ---------- 媒体 ----------

enum class MediaPurpose { AVATAR, PROFILE_COVER, ROUTE_COVER, IM_IMAGE, FEEDBACK_ATTACHMENT, SHOP_TIP_IMAGE, PERSONA_FACE }

@Serializable
internal data class UploadPolicy(val url: String = "", val fields: Map<String, String> = emptyMap())

@Serializable
internal data class UploadTicket(val mediaId: String = "", val objectKey: String? = null, val maxBytes: Long? = null, val upload: UploadPolicy = UploadPolicy())

@Serializable
internal data class MediaUrl(val url: String = "", val expiresAt: String? = null)
