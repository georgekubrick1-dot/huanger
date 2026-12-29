package ai.xianhuang.agent.ui.biz

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow

/** 单测用的假数据源:各接口按需替换成 lambda,记下调用。 */
class FakePages(override val myAccountId: String? = "me-id") : BizPages {
    // 每个测试一份新的假数据:业务页内存缓存(进程里一份)也从空开始
    init { BizMemo.clear() }
    val calls = mutableListOf<String>()
    var shopsFn: (String?, String?, PlaceSort, GeoPoint?, String?, Int) -> Page<ShopItem> = { _, _, _, _, _, _ -> Page(emptyList(), null) }
    var locationFn: () -> GeoPoint? = { null }
    var routeFn: (String) -> RouteInfo = { RouteInfo(RouteItem(it, "r"), null) }
    var userFn: (String) -> UserInfo = { UserInfo(it, "u") }
    var followFn: (String, Boolean) -> Unit = { _, _ -> }
    var favoritesFn: (FavoriteType, String?, Int) -> Page<FavoriteItem> = { _, _, _ -> Page(emptyList(), null) }
    var setFavoriteFn: (FavoriteType, String, Boolean) -> Unit = { _, _, _ -> }
    var favoriteStatusFn: (FavoriteType, String) -> Boolean = { _, _ -> false }
    var messagesFn: (String?) -> Page<MessageItem> = { Page(emptyList(), null) }
    var sendTextFn: (String, String) -> MessageItem = { cid, text -> MessageItem("srv-$cid", cid, myAccountId, 10, text) }
    var updateFn: (String?, String?, List<String>?, String?) -> UserInfo = { n, s, t, _ -> UserInfo("me-id", n ?: "", signature = s, tags = t ?: emptyList()) }
    var applyFn: (String, String?) -> Unit = { _, _ -> }
    val live = MutableSharedFlow<MessageItem>(extraBufferCapacity = 8)
    private var cid = 0

    override suspend fun cities() = listOf(City("wuhan", "武汉"))
    override suspend fun location() = locationFn()
    override suspend fun shops(city: String?, query: String?, sort: PlaceSort, at: GeoPoint?, cursor: String?, limit: Int): Page<ShopItem> {
        calls += "shops:$city:$query:${sort.wire}:${at != null}:$cursor"
        return shopsFn(city, query, sort, at, cursor, limit)
    }
    override suspend fun shop(id: String) = ShopInfo(ShopItem(id, "店"))
    override suspend fun shopBranches(id: String, cursor: String?, limit: Int) = Page<ShopItem>(emptyList(), null)
    var dealsFn: (String?) -> Page<DealItem> = { Page(emptyList(), null) }
    override suspend fun shopDeals(id: String, cursor: String?, limit: Int) = dealsFn(cursor)
    override suspend fun spots(type: SpotType, city: String?, query: String?, cursor: String?, limit: Int) = Page<SpotItem>(emptyList(), null)
    override suspend fun spot(type: SpotType, id: String) = SpotInfo(SpotItem(type, id, "点"))
    override suspend fun curations(city: String, cursor: String?, limit: Int): Page<CurationItem> { calls += "curations:$city"; return Page(emptyList(), null) }
    override suspend fun curationShops(listId: String, cursor: String?, limit: Int) = Page<ShopItem>(emptyList(), null)
    override suspend fun routes(city: String?, query: String?, cursor: String?, limit: Int): Page<RouteItem> {
        calls += "routes:$city:$query"
        return Page(emptyList(), null)
    }
    override suspend fun route(id: String): RouteInfo { calls += "route:$id"; return routeFn(id) }
    override suspend fun applyRoute(id: String, message: String?) { calls += "apply:$id:$message"; applyFn(id, message) }
    override suspend fun withdrawApplication(applicationId: String) { calls += "withdraw:$applicationId" }
    var deleteFn: (String) -> Unit = {}
    override suspend fun deleteRoute(id: String) { calls += "delete:$id"; deleteFn(id) }
    var mapFn: (String) -> RouteMapInfo = { RouteMapInfo(emptyList(), null, null) }
    override suspend fun routeMap(id: String) = mapFn(id)
    var mapImageFn: (String, Int, Int) -> ByteArray = { _, _, _ -> ByteArray(1) }
    override suspend fun routeMapImage(id: String, w: Int, h: Int): ByteArray { calls += "mapImage:$id:${w}x$h"; return mapImageFn(id, w, h) }
    var tripsFn: (String?) -> Page<TripItem> = { Page(emptyList(), null) }
    override suspend fun trips(cursor: String?, limit: Int) = tripsFn(cursor)
    override suspend fun user(accountId: String) = userFn(accountId)
    override suspend fun follow(accountId: String) { calls += "follow:$accountId"; followFn(accountId, true) }
    override suspend fun unfollow(accountId: String) { calls += "unfollow:$accountId"; followFn(accountId, false) }
    override suspend fun follows(kind: FollowKind, accountId: String, cursor: String?, limit: Int) = Page<UserItem>(emptyList(), null)
    override suspend fun users(query: String?, cursor: String?, limit: Int): Page<UserItem> { calls += "users:$query"; return Page(emptyList(), null) }
    override suspend fun updateProfile(displayName: String?, signature: String?, tags: List<String>?, avatarMediaId: String?): UserInfo {
        calls += "update:$displayName:$signature:$tags:$avatarMediaId"
        return updateFn(displayName, signature, tags, avatarMediaId)
    }
    override suspend fun uploadAvatar(bytes: ByteArray, mimeType: String) = "media-1"
    override suspend fun favorites(type: FavoriteType, cursor: String?, limit: Int): Page<FavoriteItem> {
        calls += "fav:${type.name}:$cursor"
        return favoritesFn(type, cursor, limit)
    }
    override suspend fun favoriteStatus(type: FavoriteType, id: String) = favoriteStatusFn(type, id)
    override suspend fun setFavorite(type: FavoriteType, id: String, on: Boolean, title: String?, coverUrl: String?) {
        calls += "setFav:${type.name}:$id:$on"
        setFavoriteFn(type, id, on)
    }
    override suspend fun conversations(cursor: String?, limit: Int) = Page<ConversationItem>(emptyList(), null)
    override suspend fun conversation(id: String) = ConversationItem(id, "对方", "peer")
    override suspend fun openDirect(peerAccountId: String) = ConversationItem("c-$peerAccountId", "对方", peerAccountId)
    override suspend fun messages(conversationId: String, cursor: String?, limit: Int) = messagesFn(cursor)
    override suspend fun sendText(conversationId: String, clientMessageId: String, text: String): MessageItem {
        calls += "send:$clientMessageId:$text"
        return sendTextFn(clientMessageId, text)
    }
    override suspend fun sendImage(conversationId: String, clientMessageId: String, bytes: ByteArray, mimeType: String): MessageItem {
        calls += "sendImage:$clientMessageId"
        return MessageItem("srv-$clientMessageId", clientMessageId, myAccountId, 11, "[图片]", imageUrl = "https://x/i.jpg", imageMediaId = "m")
    }
    override suspend fun markRead(conversationId: String, upToSequence: Long?) { calls += "read:$upToSequence" }
    override fun incoming(conversationId: String): Flow<MessageItem> = live
    override fun newClientMessageId() = "cid-${++cid}"
    override suspend fun inbox(cursor: String?, limit: Int) = Page<InboxEntry>(emptyList(), null)
    override suspend fun markInboxRead(id: String) { calls += "inboxRead:$id" }

    var membershipFn: () -> MembershipInfo = { MembershipInfo(TrackInfo("TOTAL", "总等级", 0, 0, "LV0", 10), emptyList()) }
    var unitsFn: (String?, String?) -> Page<UnitItem> = { _, _ -> Page(emptyList(), null) }
    var featuredFn: (List<String>?) -> MembershipInfo = { membershipFn().copy(featured = it.orEmpty(), featuredManual = it != null) }
    override suspend fun membership() = membershipFn()
    override suspend fun membershipUnits(track: String?, cursor: String?, limit: Int): Page<UnitItem> { calls += "units:$track:$cursor"; return unitsFn(track, cursor) }
    override suspend fun setFeaturedBadges(codes: List<String>?): MembershipInfo { calls += "featured:$codes"; return featuredFn(codes) }

    var tipOptionsFn: () -> TipOptionsInfo = {
        TipOptionsInfo(
            listOf(TipRule(TipKind.Dining, "推荐宝藏店铺", true, 30, 500, 1, 9), TipRule(TipKind.Fun, "推荐好玩去处", true, 30, 500, 1, 9),
                TipRule(TipKind.Photo, "分享我的机位", false, 10, 200, 1, 3)),
            listOf(CodeName("AUTHENTIC_TASTE", "味道正宗地道"), CodeName("LOCAL_FAVORITE", "本地人常去")), 5,
            listOf(CodeName("PARK", "公园绿地")),
        )
    }
    var myTipsFn: (TipKind?, String?) -> Page<TipItem> = { _, _ -> Page(emptyList(), null) }
    var tipFn: (String) -> TipItem = { TipItem(it, TipKind.Dining, "店", null, "x", "SUBMITTED") }
    var uploadTipFn: (ByteArray) -> String = { "tm-${it.size}" }
    var submitTipFn: (TipSubmission, String) -> TipItem = { s, _ -> TipItem("new", s.kind, s.name, null, s.body, "SUBMITTED") }
    var tipSpotFn: () -> TipSpot? = { TipSpot(30.5, 114.3, "武汉市江汉路") }
    private var key = 0
    override suspend fun tipOptions() = tipOptionsFn()
    override suspend fun myTips(kind: TipKind?, cursor: String?, limit: Int): Page<TipItem> { calls += "tips:${kind?.wire}:$cursor"; return myTipsFn(kind, cursor) }
    override suspend fun tip(id: String) = tipFn(id)
    override suspend fun uploadTipImage(bytes: ByteArray, mimeType: String): String { calls += "uploadTip"; return uploadTipFn(bytes) }
    override suspend fun submitTip(s: TipSubmission, idempotencyKey: String): TipItem { calls += "submit:$idempotencyKey"; return submitTipFn(s, idempotencyKey) }
    override suspend fun tipSpot() = tipSpotFn()
    override fun newIdempotencyKey() = "k${++key}"
    var publishFn: (String, PublishForm, String) -> Unit = { _, _, _ -> }
    var geocodeFn: (String, String?) -> GeoPoint? = { _, _ -> null }
    var applicationsFn: (String?, String?) -> Page<ApplicationItem> = { _, _ -> Page(emptyList(), null) }
    var decideFn: (String) -> Unit = {}
    var membersFn: () -> List<MemberItem> = { emptyList() }
    override suspend fun publishRoute(id: String, form: PublishForm, idempotencyKey: String) { calls += "publish:$id:$idempotencyKey"; publishFn(id, form, idempotencyKey) }
    override suspend fun geocode(address: String, city: String?): GeoPoint? { calls += "geocode:$address:$city"; return geocodeFn(address, city) }
    override suspend fun cancelRoute(id: String, reason: String?) { calls += "cancel:$id:$reason" }
    override suspend fun leaveRoute(id: String) { calls += "leave:$id" }
    override suspend fun applications(routeId: String, status: String?, cursor: String?, limit: Int): Page<ApplicationItem> { calls += "apps:$routeId:$status:$cursor"; return applicationsFn(status, cursor) }
    override suspend fun approveApplication(applicationId: String) { calls += "approve:$applicationId"; decideFn(applicationId) }
    override suspend fun rejectApplication(applicationId: String, reason: String?) { calls += "reject:$applicationId:$reason"; decideFn(applicationId) }
    override suspend fun members(routeId: String): List<MemberItem> { calls += "members:$routeId"; return membersFn() }
    override suspend fun removeMember(routeId: String, accountId: String) { calls += "removeMember:$routeId:$accountId" }
    override suspend fun report(targetType: String, targetId: String, reason: ReportReason, description: String?) { calls += "report:$targetType:$targetId:${reason.name}:$description" }
}
