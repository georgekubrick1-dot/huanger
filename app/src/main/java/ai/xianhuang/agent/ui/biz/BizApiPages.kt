package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.core.biz.LevelLabel
import android.content.Context
import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.account.HuangerAccount
import ai.xianhuang.agent.biz.Biz
import ai.xianhuang.agent.core.biz.BizApi
import ai.xianhuang.agent.core.biz.BizApiError
import ai.xianhuang.agent.core.biz.BizCardItem
import ai.xianhuang.agent.core.biz.BizDestination
import ai.xianhuang.agent.core.biz.ImIds
import ai.xianhuang.agent.core.biz.MediaPurpose
import ai.xianhuang.agent.core.biz.TipDraft
import ai.xianhuang.agent.core.general.LocationResult
import ai.xianhuang.agent.core.geo.Gcj02
import ai.xianhuang.agent.im.ChatError
import ai.xianhuang.agent.im.ChatMessage
import ai.xianhuang.agent.im.ChatRepository
import ai.xianhuang.agent.location.AndroidLocationSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import ai.xianhuang.agent.core.biz.FavoriteType as WFav
import ai.xianhuang.agent.core.biz.PlaceSort as WSort
import ai.xianhuang.agent.core.biz.SpotType as WSpot
import ai.xianhuang.agent.core.biz.TipType as WTip

/** 把 F1a 的 `BizApi`、`BizCards` 与 F1b 的 `ChatRepository` 转成页面用的 [BizPages]。 */
internal object BizApiPages {
    @Volatile private var cached: Pair<Biz, BizPages>? = null

    fun of(context: Context): BizPages? {
        val app = context.applicationContext
        if (!HuangerAccount.get(app).signedIn) return null
        val biz = Biz.of(app)
        cached?.takeIf { it.first === biz }?.let { return it.second }
        return Adapter(app, biz, (app as HuangerApp).chatRepository).also { cached = biz to it }
    }

    private suspend fun <T> call(block: suspend () -> T): T = try {
        block()
    } catch (e: BizApiError) {
        throw BizError(e.status, e.code, e.message)
    } catch (e: ChatError) {
        throw BizError(e.status, e.code, e.message ?: "")
    }

    private class Adapter(private val context: Context, biz: Biz, private val chat: ChatRepository) : BizPages {
        private val api: BizApi = biz.api
        private val cards = biz.cards
        // 授权前说的用途:发现页、店铺页是「定城市、按远近排」;投稿取位置只说这一步要用位置
        private val location = AndroidLocationSource(context, purpose = ai.xianhuang.agent.location.LocationPurpose.Places)
        private val tipLocation = AndroidLocationSource(context, purpose = ai.xianhuang.agent.location.LocationPurpose.General)

        override val myAccountId: String? get() = HuangerAccount.get(context).user.value?.accountId

        override suspend fun cities(): List<City> = emptyList() // 后端还没有给 App 的城市列表接口,见报告
        override suspend fun location(): GeoPoint? = (location.current() as? LocationResult.Ok)?.location?.let { GeoPoint(it.latitude, it.longitude) }

        override suspend fun shops(city: String?, query: String?, sort: PlaceSort, at: GeoPoint?, cursor: String?, limit: Int) = call {
            api.places.shops(city, query, WSort.valueOf(sort.name), at?.lat, at?.lng, cursor, limit).let { p -> Page(p.items.map(::shop), p.nextCursor) }
        }
        override suspend fun shop(id: String) = call {
            val d = api.places.shop(id)
            ShopInfo(
                ShopItem(d.id, d.name, d.category, d.district, d.businessArea, d.address, null, d.avgPrice, d.rating, d.oneLiner, d.coverUrl, d.features, d.dealSummary),
                d.openingHours, d.tel, d.photos, d.profile,
                brand = d.brand, curationLists = d.curationLists.map { CurationRef(it.id, it.title) }, videoCount = d.videoCount,
            )
        }
        override suspend fun shopBranches(id: String, cursor: String?, limit: Int) = call { api.places.shopBranches(id, cursor, limit).let { Page(it.items.map(::shop), it.nextCursor) } }
        override suspend fun shopDeals(id: String, cursor: String?, limit: Int) = call {
            // 团购页另带 total(过滤前在售总数)、note
            api.places.shopDeals(id, cursor, limit).let { p -> Page(p.items.map { DealItem(it.id, it.title, it.sellPrice, it.originalPrice, it.validity, it.imageUrl, it.webUrl, it.appUrl) }, p.nextCursor, p.total, p.note) }
        }
        override suspend fun spots(type: SpotType, city: String?, query: String?, cursor: String?, limit: Int) = call {
            api.places.spots(wire(type), city, query, cursor = cursor, limit = limit).let { p ->
                // 每项都带 type(scenic / hotel),以它为准
                Page(p.items.map { SpotItem(spotType(it.type) ?: type, it.id, it.name, it.category ?: it.kind, it.level ?: it.brand, it.district ?: it.businessArea, it.address, it.rating, it.distanceM, it.coverUrl, it.isFree) }, p.nextCursor)
            }
        }
        override suspend fun spot(type: SpotType, id: String) = call {
            // GET /v1/places/spots/:type/:id;编号与类型不符 404
            val d = api.places.spot(wire(type), id)
            SpotInfo(SpotItem(spotType(d.type) ?: type, d.id, d.name, d.category ?: d.kind, d.level ?: d.brand, d.district ?: d.businessArea, d.address, d.rating, null, d.coverUrl, d.isFree),
                d.tel, d.openingHours, d.ticketNote, d.reservation, d.intro ?: d.profile, d.tags, d.photos)
        }
        // 卡片 {id,title,cityCode,shopCount,startsAt,endsAt};店铺另在 /curations/:listId/shops,项多 note
        override suspend fun curations(city: String, cursor: String?, limit: Int) = call {
            api.places.curations(city, cursor, limit).let { p -> Page(p.items.map { CurationItem(it.id, it.title, it.cityCode, it.shopCount ?: 0, it.startsAt, it.endsAt) }, p.nextCursor) }
        }
        override suspend fun curationShops(listId: String, cursor: String?, limit: Int) = call {
            api.places.curationShops(listId, cursor, limit).let { p -> Page(p.items.map { shop(it).copy(note = it.note) }, p.nextCursor) }
        }

        override suspend fun routes(city: String?, query: String?, cursor: String?, limit: Int) = call {
            api.routes.search(city, query, cursor = cursor, limit = limit).let { Page(it.items.map(::route), it.nextCursor) }
        }
        override suspend fun route(id: String) = call {
            val d = api.routes.detail(id)
            RouteInfo(
                route(d.route), d.viewer?.let { RouteViewer(it.actions, it.myApplication?.id, it.myApplication?.status, it.myRole) },
                d.summary?.let { RouteSummaryItem(it.durationMin, it.distanceKm, it.nodeCount) },
            )
        }
        override suspend fun deleteRoute(id: String) { call { api.routes.delete(id) } }
        override suspend fun routeMap(id: String) = call {
            val m = api.routes.map(id)
            RouteMapInfo(
                m.points.map { MapPoint(it.sortOrder, it.title, it.lat, it.lng) },
                m.path?.mapNotNull { p -> if (p.size >= 2) p[0] to p[1] else null },
                m.pathSource,
            )
        }
        override suspend fun routeMapImage(id: String, w: Int, h: Int) = call { api.routes.mapImage(id, w, h) }
        override suspend fun applyRoute(id: String, message: String?) { call { api.routes.apply(id, message) } }
        override suspend fun withdrawApplication(applicationId: String) { call { api.routes.withdraw(applicationId) } }
        override suspend fun publishRoute(id: String, form: PublishForm, idempotencyKey: String) {
            call {
                api.routes.publish(id, form.maxParticipants, form.meetingName, form.meetingLat, form.meetingLng, form.meetingAt, form.applyDeadlineAt,
                    form.requirements, form.requiresApproval, idempotencyKey)
            }
        }
        override suspend fun geocode(address: String, city: String?) = call { api.geocode(address, city)?.let { GeoPoint(it.lat, it.lng) } }
        override suspend fun cancelRoute(id: String, reason: String?) { call { api.routes.cancel(id, reason) } }
        override suspend fun leaveRoute(id: String) { call { api.routes.leave(id) } }
        override suspend fun applications(routeId: String, status: String?, cursor: String?, limit: Int) = call {
            api.routes.applications(routeId, status, cursor, limit).let { p ->
                Page(p.items.map { ApplicationItem(it.id, it.applicantId, it.applicantName, it.message, it.status, it.rejectReason, it.createdAt) }, p.nextCursor)
            }
        }
        override suspend fun approveApplication(applicationId: String) { call { api.routes.approve(applicationId) } }
        override suspend fun rejectApplication(applicationId: String, reason: String?) { call { api.routes.reject(applicationId, reason) } }
        override suspend fun members(routeId: String) = call { api.routes.members(routeId).map { MemberItem(it.accountId, it.displayName, it.role, it.joinedAt) } }
        override suspend fun removeMember(routeId: String, accountId: String) { call { api.routes.removeMember(routeId, accountId) } }
        override suspend fun report(targetType: String, targetId: String, reason: ReportReason, description: String?) {
            call { api.reports.report(targetType, targetId, reason.name, description) }
        }
        // {items, nextCursor?}:没有下一页时不给 nextCursor(反序列化默认 null)
        override suspend fun trips(cursor: String?, limit: Int) = call {
            api.routes.trips(cursor = cursor, limit = limit).let { p -> Page(p.items.map { TripItem(route(it.route), it.myRole, it.applicationStatus, it.isDraft) }, p.nextCursor) }
        }

        override suspend fun user(accountId: String) = call {
            val u = api.social.user(accountId)
            UserInfo(u.accountId, u.displayName, u.avatarUrl, u.signature, u.tags, u.level,
                Counts(u.counts.following, u.counts.followers, u.counts.friends), Relation(u.relation.following, u.relation.followedBy))
        }
        override suspend fun follow(accountId: String) { call { api.social.follow(accountId) } }
        override suspend fun unfollow(accountId: String) { call { api.social.unfollow(accountId) } }
        override suspend fun follows(kind: FollowKind, accountId: String, cursor: String?, limit: Int) = call {
            when (kind) {
                FollowKind.Following -> api.social.following(accountId, cursor, limit)
                FollowKind.Followers -> api.social.followers(accountId, cursor, limit)
                FollowKind.Friends -> api.social.friends(accountId, cursor, limit)
            }.let { Page(it.items.map(::userCard), it.nextCursor) }
        }
        override suspend fun users(query: String?, cursor: String?, limit: Int) = call { api.social.users(query, cursor, limit).let { Page(it.items.map(::userCard), it.nextCursor) } }
        override suspend fun updateProfile(displayName: String?, signature: String?, tags: List<String>?, avatarMediaId: String?) = call {
            api.account.updateMe(displayName = displayName, signature = signature, tags = tags, avatarMediaId = avatarMediaId)
            user("me")
        }
        override suspend fun uploadAvatar(bytes: ByteArray, mimeType: String) = call { api.media.uploadImage(MediaPurpose.AVATAR, bytes, mimeType) }

        override suspend fun favorites(type: FavoriteType, cursor: String?, limit: Int) = call {
            api.favorites.list(WFav.valueOf(type.name), cursor, limit).let { p -> Page(p.items.map { FavoriteItem(FavoriteType.valueOf(it.targetType.name), it.targetId, it.title, it.coverUrl) }, p.nextCursor) }
        }
        override suspend fun favoriteStatus(type: FavoriteType, id: String) = call { api.favorites.status(listOf(WFav.valueOf(type.name) to id))["${type.name}:$id"] == true }
        override suspend fun setFavorite(type: FavoriteType, id: String, on: Boolean, title: String?, coverUrl: String?) {
            call { if (on) api.favorites.add(WFav.valueOf(type.name), id, title, coverUrl) else api.favorites.remove(WFav.valueOf(type.name), id) }
        }

        override suspend fun conversations(cursor: String?, limit: Int) = call { chat.conversations(cursor, limit).let { Page(it.items.map(::conv), it.nextCursor) } }
        override suspend fun conversation(id: String) = call { conv(chat.conversation(id)) }
        override suspend fun openDirect(peerAccountId: String) = call { conv(chat.openDirect(peerAccountId)) }
        // 下面几个 REST 方法只在没有 ChatRepository 的默认实现里用;私聊页走 chatThread
        override suspend fun messages(conversationId: String, cursor: String?, limit: Int) = call {
            api.im.messages(conversationId, cursor, limit).let { p ->
                Page(p.items.map { MessageItem(it.id, it.clientMessageId, it.senderAccountId, it.sequence, it.text, it.image?.url, it.image?.mediaId, it.sentAt, it.juggleMessageId) }, p.nextCursor)
            }
        }
        override suspend fun sendText(conversationId: String, clientMessageId: String, text: String) = call {
            api.im.sendText(conversationId, clientMessageId, text).let { MessageItem(it.id, it.clientMessageId, it.senderAccountId, it.sequence, it.text, juggleMessageId = it.juggleMessageId) }
        }
        override suspend fun sendImage(conversationId: String, clientMessageId: String, bytes: ByteArray, mimeType: String) = call {
            val media = api.media.uploadImage(MediaPurpose.IM_IMAGE, bytes, mimeType)
            api.im.sendImage(conversationId, clientMessageId, media).let { MessageItem(it.id, it.clientMessageId, it.senderAccountId, it.sequence, it.text, it.image?.url, it.image?.mediaId, it.sentAt, it.juggleMessageId) }
        }
        override suspend fun markRead(conversationId: String, upToSequence: Long?) { call { api.im.markRead(conversationId, upToSequence) } }
        override fun incoming(conversationId: String): Flow<MessageItem> = emptyFlow()
        override val unreadTotal: StateFlow<Int> get() = chat.tabUnread
        override val conversationChanges: Flow<String> get() = chat.conversationChanges
        override fun newClientMessageId(): String = ImIds.newClientMessageId()
        override fun chatThread(conversationId: String, scope: CoroutineScope): ChatThreadView = ThreadAdapter(chat, conversationId, scope)

        override suspend fun inbox(cursor: String?, limit: Int) = call {
            api.inbox.list(cursor = cursor, limit = limit).let { p ->
                Page(p.items.map { InboxEntry(it.id, it.title, it.summary.ifBlank { null }, it.occurredAt, it.read, it.destination?.let(::page)) }, p.nextCursor)
            }
        }
        override suspend fun markInboxRead(id: String) { call { api.inbox.markRead(id) } }

        override suspend fun membership() = call { membershipInfo(api.membership.me()) }
        override suspend fun membershipUnits(track: String?, cursor: String?, limit: Int) = call {
            api.membership.units(track, cursor, limit).let { p ->
                Page(p.items.map { UnitItem(it.id, it.trackCode, it.points, it.status != "INVALID", it.reason, it.createdAt.ifBlank { null }) }, p.nextCursor)
            }
        }
        override suspend fun setFeaturedBadges(codes: List<String>?) = call { membershipInfo(api.membership.setFeatured(codes)) }

        override suspend fun tipOptions() = call {
            val o = api.tips.options()
            TipOptionsInfo(
                o.types.mapNotNull { t ->
                    TipKind.of(t.type)?.let { TipRule(it, t.title.ifBlank { it.slogan }, t.nameRequired, t.body.min, t.body.max, t.images.min, t.images.max) }
                },
                o.diningReasons.map { CodeName(it.code, it.name) }, o.maxDiningReasons, o.venueCategories.map { CodeName(it.code, it.name) },
            )
        }
        override suspend fun myTips(kind: TipKind?, cursor: String?, limit: Int) = call {
            api.tips.mine(kind?.let { WTip.valueOf(it.wire) }, cursor = cursor, limit = limit).let { p -> Page(p.items.map(::tipItem), p.nextCursor) }
        }
        override suspend fun tip(id: String) = call { tipItem(api.tips.detail(id)) }
        override suspend fun uploadTipImage(bytes: ByteArray, mimeType: String) = call { api.media.uploadImage(MediaPurpose.SHOP_TIP_IMAGE, bytes, mimeType) }
        override suspend fun submitTip(s: TipSubmission, idempotencyKey: String) = call {
            tipItem(api.tips.submit(TipDraft(WTip.valueOf(s.kind.wire), s.cityCode, s.name, s.spot.address, s.spot.lat, s.spot.lng, s.body,
                s.imageMediaIds, TipForms.detailsJson(s.kind, s.details), resubmissionOfId = s.resubmissionOfId), idempotencyKey))
        }
        override suspend fun tipSpot(): TipSpot? {
            val l = (tipLocation.current() as? LocationResult.Ok)?.location ?: return null
            // 手机给的是 WGS-84,后端与高德要 GCJ-02
            val (lat, lng) = Gcj02.fromWgs84(l.latitude, l.longitude)
            return TipSpot(lat, lng, l.address)
        }

        override fun batches(runId: String): RunCardBatches {
            val flow = cards.forRun(runId)
            fun items(list: List<ai.xianhuang.agent.core.biz.BizCardBatch>) =
                list.mapIndexed { i, b -> CardBatchItem(i, b.at, b.tool, b.items.map { card(it).copy(tool = b.tool) }) }
            return RunCardBatches({ items(flow.value) }, flow.map(::items))
        }

        override suspend fun cardImage(card: CardItem): String? = when (card.entityType) {
            "shop" -> shop(card.entityId).shop.coverUrl
            "scenic" -> spot(SpotType.Scenic, card.entityId).spot.coverUrl
            "hotel" -> spot(SpotType.Hotel, card.entityId).spot.coverUrl
            "route" -> coverOf(route(card.entityId).route)
            else -> null
        }

        private fun wire(t: SpotType) = if (t == SpotType.Hotel) WSpot.hotel else WSpot.scenic
        private fun spotType(t: WSpot?): SpotType? = when (t) { WSpot.hotel -> SpotType.Hotel; WSpot.scenic -> SpotType.Scenic; null -> null }
        private fun shop(s: ai.xianhuang.agent.core.biz.ShopSummary) = ShopItem(
            s.id, s.name, s.category, s.district, s.businessArea, s.address, s.distanceM, s.avgPrice, s.rating, s.oneLiner, s.coverUrl, s.matchedFeatures, s.dealSummary,
        )
        private fun route(r: ai.xianhuang.agent.core.biz.RouteView) = RouteItem(
            r.id, r.title, r.cityName.ifBlank { null }, r.date, r.description, r.status, r.recruitmentStatus, r.meeting?.name, r.maxParticipants, r.memberCount,
            r.applyDeadlineAt, r.requiresApproval, r.coverUrl,
            r.nodes.sortedBy { it.sortOrder }.map {
                RouteNodeItem(it.title, it.type, it.startAt, it.durationMin, it.note, it.transportMode, it.transportMin, it.coverUrl, it.lat, it.lng)
            },
            ownerId = r.ownerId.ifBlank { null }, departureAt = r.departureAt, estimatedEndAt = r.estimatedEndAt,
            requirements = r.requirements, publishedAt = r.publishedAt,
        )
        private fun userCard(u: ai.xianhuang.agent.core.biz.UserCard) = UserItem(u.accountId, u.displayName, u.avatarUrl, u.signature, u.level, Relation(u.relation.following, u.relation.followedBy))
        private fun tipItem(t: ai.xianhuang.agent.core.biz.Tip) = TipItem(
            t.id, TipKind.of(t.type), t.name, t.address, t.body, t.status, t.createdAt.ifBlank { null }, t.reviewNote, t.reviewedAt,
            t.canResubmit, t.resubmissionId, t.resubmissionOfId, t.images.map { TipImageItem(it.mediaId, it.url) },
            TipForms.details(t.details), t.cityCode.ifBlank { null }, TipSpot(t.location.lat, t.location.lng, t.address),
        )
        private fun card(c: BizCardItem) = CardItem(
            c.entityType, c.entityId, c.title, c.subtitle, c.imageUrl, badge = cardBadge(c.entityType),
            target = c.destination?.takeIf { it !is BizDestination.External }?.let(::page),
            external = (c.destination as? BizDestination.External)?.let { ExternalLink(it.webUrl, it.appUrl) },
            extra = c.extra,
        )
    }

    internal fun conv(c: ai.xianhuang.agent.im.ChatConversation) = ConversationItem(
        c.id, c.title.ifBlank { c.peerName ?: "私聊" }, c.peerAccountId, c.peerAvatarUrl, c.lastMessage?.text, c.lastMessageAt, c.unreadCount, c.canSend,
    )

    fun cardBadge(type: String): String? = when (type) {
        "shop" -> "店铺"; "scenic" -> "景区"; "hotel" -> "酒店"; "curation" -> "精选"; "route" -> "路线"; "deal" -> "团购"; "amap_link" -> "高德"
        else -> null
    }

    fun page(d: BizDestination): BizPage? = when (d) {
        is BizDestination.Shop -> BizPage.Shop(d.id)
        is BizDestination.Spot -> BizPage.Spot(if (d.type == WSpot.hotel) SpotType.Hotel else SpotType.Scenic, d.id)
        is BizDestination.Curation -> BizPage.Curation(d.listId, d.title)
        is BizDestination.Route -> BizPage.Route(d.id)
        is BizDestination.User -> BizPage.User(d.accountId)
        is BizDestination.Conversation -> BizPage.Conversation(d.conversationId)
        BizDestination.Inbox -> BizPage.Inbox
        is BizDestination.Tip -> BizPage.Tip(d.id)
        BizDestination.Membership -> BizPage.Membership
        is BizDestination.AppRelease -> BizPage.Release(d.versionName)
        is BizDestination.External -> null
    }

    /** 后端的会员数据转成页面用的;认不出的线也照样显示。 */
    fun membershipInfo(m: ai.xianhuang.agent.core.biz.Membership) = MembershipInfo(
        TrackInfo("TOTAL", "总等级", m.total.points, m.total.level, LevelLabel.normalize(m.total.display ?: LevelLabel.of(m.total.level)), m.total.nextGap, thresholds = m.total.thresholds, maxLevelAt = m.total.maxLevelAt),
        m.tracks.map { TrackInfo(it.code, TrackNames.display(it.code, it.name), it.points, it.level, LevelLabel.normalize(it.display ?: LevelLabel.of(it.level)), it.nextGap, it.active, it.thresholds, it.maxLevelAt) },
        m.certifications.map { CertInfo(it.code, it.name) },
        m.featuredBadges, m.featuredMode == "MANUAL",
    )

    /** F1b 的 `ChatThread` 套成私聊页的 [ChatThreadView]:合并、发送、重发都由它做,这里只转类型。 */
    private class ThreadAdapter(private val repo: ChatRepository, private val id: String, private val scope: CoroutineScope) : ChatThreadView {
        private val t = repo.thread(id)
        private val older = MutableStateFlow<BizError?>(null)
        private val _notice = MutableStateFlow<String?>(null)
        override val notice: StateFlow<String?> = _notice
        override fun noticeShown() { _notice.value = null }
        override val conversation: StateFlow<Loadable<ConversationItem>> = t.conversation.map { c ->
            c?.let { Loadable.Ready(conv(it)) } ?: Loadable.Loading
        }.stateIn(scope, SharingStarted.Eagerly, Loadable.Loading)
        override val bubbles: StateFlow<List<ChatBubble>> = t.messages.map { list -> list.map(::bubble) }.stateIn(scope, SharingStarted.Eagerly, emptyList())
        override val history: StateFlow<PageState<*>> = combine(t.messages, t.loadingOlder, t.hasOlder, older) { m, loading, has, err ->
            PageState(items = m, loading = loading, endReached = !has, error = err)
        }.stateIn(scope, SharingStarted.Eagerly, PageState<Any>(loading = true))
        override val canSend: StateFlow<Boolean> = t.canSend

        override fun load() { scope.launch { runCatching { t.refresh() }.onFailure { older.value = it.asBizError() } } }
        override fun loadOlder() { scope.launch { runCatching { t.loadOlder() }.onFailure { older.value = it.asBizError() } } }
        override fun retryHistory() { older.value = null; load() }
        override fun sendText(raw: String): Boolean {
            val text = raw.trim()
            if (text.isEmpty()) return false
            if (text.codePointCount(0, text.length) > ChatState.TEXT_MAX) { _notice.value = "一条消息最多 ${ChatState.TEXT_MAX} 个字"; return false }
            t.sendText(text); return true
        }
        override fun sendImage(image: PickedImage) = t.sendImage(image.uri)
        override fun retry(clientMessageId: String) = t.retry(clientMessageId)
        override fun markRead() { scope.launch { runCatching { t.markRead() } } }
        override fun viewing(on: Boolean) = repo.setViewing(if (on) id else null)

        private fun bubble(m: ChatMessage) = ChatBubble(
            MessageItem(m.id, m.clientMessageId, m.senderAccountId, m.sequence ?: Long.MAX_VALUE, m.text,
                m.image?.url, m.image?.mediaId, m.sentAt, m.juggleMessageId, m.card),
            mine = m.mine,
            send = when (m.status) { ChatMessage.Status.Sending -> SendStatus.Sending; ChatMessage.Status.Sent -> SendStatus.Sent; ChatMessage.Status.Failed -> SendStatus.Failed },
            failure = m.failure,
            stableKey = m.key,
        )
    }
}
