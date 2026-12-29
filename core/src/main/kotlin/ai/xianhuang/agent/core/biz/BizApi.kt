package ai.xianhuang.agent.core.biz

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.UUID

/**
 * 业务接口客户端:按后端 `docs/product/v1/App联调方案.md` 的接口约定封装成挂起函数。失败抛 [BizApiError]。
 * 列表都是游标分页(`cursor`、`limit`,limit 最大 50)。令牌由 [BizHttp] 的客户端统一带。
 */
class BizApi(val http: BizHttp) {
    val account = Account()
    val social = Social()
    val favorites = Favorites()
    val places = Places()
    val routes = Routes()
    val im = Im()
    val inbox = Inbox()
    val membership = Memberships()
    val tips = Tips()
    val media = Media()
    val reports = Reports()

    private fun <T> page(item: kotlinx.serialization.KSerializer<T>) = Page.serializer(item)
    private fun seg(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    private fun lim(limit: Int) = limit.coerceIn(1, MAX_LIMIT)

    inner class Account {
        suspend fun me(): Profile = http.get("/account/me", Profile.serializer())

        /** 只发非 null 的字段;[tags] 给空列表即清空。 */
        suspend fun updateMe(
            displayName: String? = null, bio: String? = null, signature: String? = null,
            tags: List<String>? = null, avatarMediaId: String? = null,
        ): Profile = http.sendJson("PATCH", "/account/me", buildJsonObject {
            displayName?.let { put("displayName", it) }
            bio?.let { put("bio", it) }
            signature?.let { put("signature", it) }
            tags?.let { t -> putJsonArray("tags") { t.forEach { add(JsonPrimitive(it)) } } }
            avatarMediaId?.let { put("avatarMediaId", it) }
        }, Profile.serializer())
    }

    inner class Social {
        suspend fun user(accountId: String = ME): UserProfile = http.get("/v1/social/users/${seg(accountId)}", UserProfile.serializer())
        suspend fun follow(accountId: String) = http.call("POST", "/v1/social/follows/${seg(accountId)}")
        suspend fun unfollow(accountId: String) = http.call("DELETE", "/v1/social/follows/${seg(accountId)}")
        suspend fun following(accountId: String = ME, cursor: String? = null, limit: Int = DEFAULT_LIMIT) = list(accountId, "following", cursor, limit)
        suspend fun followers(accountId: String = ME, cursor: String? = null, limit: Int = DEFAULT_LIMIT) = list(accountId, "followers", cursor, limit)
        suspend fun friends(accountId: String = ME, cursor: String? = null, limit: Int = DEFAULT_LIMIT) = list(accountId, "friends", cursor, limit)

        /** 找晃友。 */
        suspend fun users(query: String? = null, cursor: String? = null, limit: Int = DEFAULT_LIMIT): Page<UserCard> =
            http.get("/v1/social/users", page(UserCard.serializer()), mapOf("query" to query?.takeIf { it.isNotBlank() }, "cursor" to cursor, "limit" to lim(limit)))

        private suspend fun list(accountId: String, kind: String, cursor: String?, limit: Int): Page<UserCard> =
            http.get("/v1/social/users/${seg(accountId)}/$kind", page(UserCard.serializer()), mapOf("cursor" to cursor, "limit" to lim(limit)))
    }

    inner class Favorites {
        suspend fun add(targetType: FavoriteType, targetId: String, title: String? = null, coverUrl: String? = null) =
            http.call("PUT", "/v1/favorites", buildJsonObject {
                put("targetType", targetType.name); put("targetId", targetId)
                title?.let { put("title", it) }; coverUrl?.let { put("coverUrl", it) }
            })

        suspend fun remove(targetType: FavoriteType, targetId: String) = http.call("DELETE", "/v1/favorites/${targetType.name}/${seg(targetId)}")

        suspend fun list(targetType: FavoriteType? = null, cursor: String? = null, limit: Int = DEFAULT_LIMIT): Page<Favorite> =
            http.get("/v1/favorites", page(Favorite.serializer()), mapOf("targetType" to targetType?.name, "cursor" to cursor, "limit" to lim(limit)))

        /** 键是 `"SHOP:id"`。 */
        suspend fun status(targets: List<Pair<FavoriteType, String>>): Map<String, Boolean> {
            if (targets.isEmpty()) return emptyMap()
            return http.get("/v1/favorites/status", MapSerializer(String.serializer(), Boolean.serializer()),
                mapOf("targets" to targets.joinToString(",") { (t, id) -> "${t.name}:$id" }))
        }
    }

    /** 地点页面接口(后端 docs/place.md)。sort=Distance 时必须给 lat、lng(否则 400)。 */
    inner class Places {
        suspend fun shops(
            city: String? = null, query: String? = null, sort: PlaceSort = PlaceSort.Recommend,
            lat: Double? = null, lng: Double? = null, cursor: String? = null, limit: Int = DEFAULT_LIMIT,
        ): Page<ShopSummary> = http.get("/v1/places/shops", page(ShopSummary.serializer()),
            mapOf("city" to city, "query" to query?.takeIf { it.isNotBlank() }, "sort" to sort.wire, "lat" to lat, "lng" to lng, "cursor" to cursor, "limit" to lim(limit)))

        suspend fun shop(id: String): ShopDetail = http.get("/v1/places/shops/${seg(id)}", ShopDetail.serializer())

        /** 同品牌其他分店,按离参考位置([lat]、[lng],不给为原店)由近到远。 */
        suspend fun shopBranches(id: String, cursor: String? = null, limit: Int = DEFAULT_LIMIT, lat: Double? = null, lng: Double? = null): Page<ShopSummary> =
            http.get("/v1/places/shops/${seg(id)}/branches", page(ShopSummary.serializer()),
                mapOf("lat" to lat, "lng" to lng, "cursor" to cursor, "limit" to lim(limit)))

        /** 团购;[DealPage] 还带 total、note。给 Pager 用时取 `.page`。 */
        suspend fun shopDeals(id: String, cursor: String? = null, limit: Int = DEFAULT_LIMIT, partySize: Int? = null, maxPrice: Double? = null): DealPage =
            http.get("/v1/places/shops/${seg(id)}/deals", DealPage.serializer(),
                mapOf("partySize" to partySize, "maxPrice" to maxPrice, "cursor" to cursor, "limit" to lim(limit)))

        suspend fun spots(
            type: SpotType, city: String? = null, query: String? = null, sort: PlaceSort = PlaceSort.Recommend,
            lat: Double? = null, lng: Double? = null, cursor: String? = null, limit: Int = DEFAULT_LIMIT,
        ): Page<SpotSummary> = http.get("/v1/places/spots", page(SpotSummary.serializer()),
            mapOf("type" to type.name, "city" to city, "query" to query?.takeIf { it.isNotBlank() }, "sort" to sort.wire,
                "lat" to lat, "lng" to lng, "cursor" to cursor, "limit" to lim(limit)))

        suspend fun spot(type: SpotType, id: String): SpotDetail = http.get("/v1/places/spots/${type.name}/${seg(id)}", SpotDetail.serializer())

        /** 城市当前生效的官方精选榜单([city] 必填)。 */
        suspend fun curations(city: String, cursor: String? = null, limit: Int = DEFAULT_LIMIT): Page<Curation> =
            http.get("/v1/places/curations", page(Curation.serializer()), mapOf("city" to city, "cursor" to cursor, "limit" to lim(limit)))

        suspend fun curationShops(listId: String, cursor: String? = null, limit: Int = DEFAULT_LIMIT): Page<ShopSummary> =
            http.get("/v1/places/curations/${seg(listId)}/shops", page(ShopSummary.serializer()), mapOf("cursor" to cursor, "limit" to lim(limit)))
    }

    /** 路线(后端 `docs/route.md`)。 */
    inner class Routes {
        suspend fun search(
            city: String? = null, query: String? = null, dateFrom: String? = null, dateTo: String? = null,
            partySize: Int? = null, cursor: String? = null, limit: Int = DEFAULT_LIMIT,
        ): Page<RouteView> = http.get("/v1/routes", RouteSearchWire.serializer(),
            mapOf("city" to city, "query" to query?.takeIf { it.isNotBlank() }, "dateFrom" to dateFrom, "dateTo" to dateTo,
                "partySize" to partySize, "cursor" to cursor, "limit" to lim(limit))).let { w -> Page(w.items.map { it.route }, w.nextCursor) }

        suspend fun detail(id: String): RouteDetail = http.get("/v1/routes/${seg(id)}", RouteDetail.serializer())

        /** 地图数据:有坐标的节点和整条路径(后端 B4)。 */
        suspend fun map(id: String): RouteMap = http.get("/v1/routes/${seg(id)}/map", RouteMap.serializer())

        /**
         * 后端用高德静态图生成的路线图(PNG 字节)。[w]、[h] 是像素,后端只收 200–1024,这里先夹到范围内。
         * 请求经业务客户端,拦截器带令牌;高德不可用 503、没有坐标 404,都抛 [BizApiError]。
         */
        suspend fun mapImage(id: String, w: Int, h: Int): ByteArray {
            val url = http.url("/v1/routes/${seg(id)}/map/image", mapOf("w" to w.coerceIn(MAP_MIN, MAP_MAX), "h" to h.coerceIn(MAP_MIN, MAP_MAX)))
            return http.sendBytes(http.request(url).header("Accept", "image/png").get().build())
        }

        /** 删草稿(只有草稿和已保存的能删;已发布的 409)。 */
        suspend fun delete(id: String) = http.call("DELETE", "/v1/routes/${seg(id)}")

        /** 报名;[idempotencyKey] 每次点击生成一次,网络重试用同一个。 */
        suspend fun apply(id: String, message: String? = null, idempotencyKey: String = BizHttp.idempotencyKey()): RouteApplication =
            http.sendJson("POST", "/v1/routes/${seg(id)}/applications", buildJsonObject { message?.takeIf { it.isNotBlank() }?.let { put("message", it) } },
                RouteApplication.serializer(), mapOf(IDEMPOTENCY_HEADER to idempotencyKey))

        /** 撤回报名(报名人)。 */
        suspend fun withdraw(applicationId: String): RouteApplication =
            http.sendJson("POST", "/v1/routes/applications/${seg(applicationId)}/withdraw", JsonObject(emptyMap()), RouteApplication.serializer())

        suspend fun application(applicationId: String): RouteApplication =
            http.get("/v1/routes/applications/${seg(applicationId)}", RouteApplication.serializer())

        /** 成员退出。 */
        suspend fun leave(id: String) = http.call("POST", "/v1/routes/${seg(id)}/leave")

        /**
         * 发布草稿(用户在发布页点「发布」就是确认)。集合地点给名称和坐标(GCJ-02);[meetingAt]、[applyDeadlineAt] 是带时区的 ISO 时间。
         * [idempotencyKey] 每次点击生成一次,网络重试用同一个。
         */
        suspend fun publish(
            id: String, maxParticipants: Int, meetingName: String, meetingLat: Double, meetingLng: Double,
            meetingAt: String, applyDeadlineAt: String, requirements: String? = null, requiresApproval: Boolean = true,
            idempotencyKey: String = BizHttp.idempotencyKey(),
        ) = http.call("POST", "/v1/routes/${seg(id)}/publish", buildJsonObject {
            put("maxParticipants", maxParticipants)
            put("meetingPlace", buildJsonObject {
                put("name", meetingName)
                put("location", buildJsonObject { put("lat", meetingLat); put("lng", meetingLng) })
            })
            put("meetingAt", meetingAt); put("applyDeadlineAt", applyDeadlineAt)
            requirements?.takeIf { it.isNotBlank() }?.let { put("requirements", it.trim()) }
            put("requiresApproval", requiresApproval)
        }, mapOf(IDEMPOTENCY_HEADER to idempotencyKey))

        /** 发起人取消招募中的路线。 */
        suspend fun cancel(id: String, reason: String? = null) =
            http.call("POST", "/v1/routes/${seg(id)}/cancel", buildJsonObject { reason?.takeIf { it.isNotBlank() }?.let { put("reason", it.trim()) } })

        /** 发起人看报名;[status] 是 PENDING / APPROVED / REJECTED …,不给为全部。 */
        suspend fun applications(id: String, status: String? = null, cursor: String? = null, limit: Int = DEFAULT_LIMIT): Page<RouteApplication> =
            http.get("/v1/routes/${seg(id)}/applications", page(RouteApplication.serializer()), mapOf("status" to status, "cursor" to cursor, "limit" to lim(limit)))

        suspend fun approve(applicationId: String): RouteApplication =
            http.sendJson("POST", "/v1/routes/applications/${seg(applicationId)}/approve", JsonObject(emptyMap()), RouteApplication.serializer())

        suspend fun reject(applicationId: String, reason: String? = null): RouteApplication =
            http.sendJson("POST", "/v1/routes/applications/${seg(applicationId)}/reject",
                buildJsonObject { reason?.takeIf { it.isNotBlank() }?.let { put("reason", it.trim()) } }, RouteApplication.serializer())

        /** 成员名单(发起人与成员可看)。 */
        suspend fun members(id: String): List<RouteMember> = http.get("/v1/routes/${seg(id)}/members", ListSerializer(RouteMember.serializer()))

        /** 发起人移出一名成员。 */
        suspend fun removeMember(id: String, accountId: String) = http.call("DELETE", "/v1/routes/${seg(id)}/members/${seg(accountId)}")

        /** 我的行程:发起的、参加的、报名中的(默认今天起 30 天),游标分页(没有下一页时后端省略 nextCursor)。 */
        suspend fun trips(dateFrom: String? = null, dateTo: String? = null, cursor: String? = null, limit: Int = DEFAULT_LIMIT): Page<Trip> =
            http.get("/v1/routes/trips", page(Trip.serializer()),
                mapOf("dateFrom" to dateFrom, "dateTo" to dateTo, "cursor" to cursor, "limit" to lim(limit)))

        /** 我发起的路线;[status] 是 draft / saved / published / closed。 */
        suspend fun mine(status: String? = null, cursor: String? = null, limit: Int = DEFAULT_LIMIT): Page<RouteView> =
            http.get("/v1/routes/mine", page(RouteView.serializer()), mapOf("status" to status, "cursor" to cursor, "limit" to lim(limit)))
    }

    /** 私聊 REST(后端代发,ADR 0022;不经 SDK 发送),见后端 `docs/messaging-mobile.md`。 */
    inner class Im {
        suspend fun session(): ImSession = http.sendJson("POST", "/v1/im/session", JsonObject(emptyMap()), ImSession.serializer())

        suspend fun conversations(cursor: String? = null, limit: Int = DEFAULT_LIMIT): Page<ImConversation> =
            http.get("/v1/im/conversations", page(ImConversation.serializer()), mapOf("cursor" to cursor, "limit" to lim(limit)))

        suspend fun conversation(id: String): ImConversation = http.get("/v1/im/conversations/${seg(id)}", ImConversation.serializer())

        suspend fun openDirect(peerAccountId: String, idempotencyKey: String = BizHttp.idempotencyKey()): ImConversation =
            http.sendJson("POST", "/v1/im/conversations/direct", buildJsonObject { put("peerAccountId", peerAccountId) },
                ImConversation.serializer(), mapOf(IDEMPOTENCY_HEADER to idempotencyKey))

        suspend fun messages(conversationId: String, cursor: String? = null, limit: Int = DEFAULT_LIMIT): Page<ImMessage> =
            http.get("/v1/im/conversations/${seg(conversationId)}/messages", page(ImMessage.serializer()), mapOf("cursor" to cursor, "limit" to lim(limit)))

        /** 发文字;重试必须用同一个 [clientMessageId]。503 时消息已标失败,可重试。 */
        suspend fun sendText(conversationId: String, clientMessageId: String, text: String): ImMessage =
            http.sendJson("POST", "/v1/im/conversations/${seg(conversationId)}/messages",
                buildJsonObject { put("clientMessageId", clientMessageId); put("type", "text"); put("text", text) }, ImMessage.serializer())

        /** 发图片([mediaId] 由 [Media.uploadImage] 以 IM_IMAGE 用途上传得到)。 */
        suspend fun sendImage(conversationId: String, clientMessageId: String, mediaId: String): ImMessage =
            http.sendJson("POST", "/v1/im/conversations/${seg(conversationId)}/messages",
                buildJsonObject { put("clientMessageId", clientMessageId); put("type", "image"); put("mediaId", mediaId) }, ImMessage.serializer())

        /** 标已读,返回这个会话剩下的未读数。 */
        suspend fun markRead(conversationId: String, upToSequence: Long? = null): Int =
            http.sendJson("POST", "/v1/im/conversations/${seg(conversationId)}/read",
                buildJsonObject { upToSequence?.let { put("upToSequence", it) } }, UnreadWire.serializer()).unreadCount

        suspend fun unreadCount(): Int = http.get("/v1/im/unread-count", TotalWire.serializer()).total
    }

    /** 站内消息盒子。 */
    inner class Inbox {
        suspend fun list(category: String? = null, unreadOnly: Boolean? = null, cursor: String? = null, limit: Int = DEFAULT_LIMIT): Page<InboxItem> =
            http.get("/v1/inbox", page(InboxItem.serializer()),
                mapOf("category" to category, "unreadOnly" to unreadOnly, "cursor" to cursor, "limit" to lim(limit)))

        suspend fun unreadCount(): InboxUnread = http.get("/v1/inbox/unread-count", InboxUnread.serializer())
        suspend fun markRead(id: String): InboxItem = http.sendJson("POST", "/v1/inbox/${seg(id)}/read", JsonObject(emptyMap()), InboxItem.serializer())
        suspend fun markAllRead(category: String? = null) = http.call("POST", "/v1/inbox/read-all", buildJsonObject { category?.let { put("category", it) } })
    }

    /** 会员成长与勋章(后端 `docs/membership.md`)。 */
    inner class Memberships {
        suspend fun me(): Membership = http.get("/v1/membership/me", Membership.serializer())

        /** 我的贡献记录,按首次计分时间倒序;[track] 为成长线 code。 */
        suspend fun units(track: String? = null, cursor: String? = null, limit: Int = DEFAULT_LIMIT): Page<MembershipUnit> =
            http.get("/v1/membership/me/units", page(MembershipUnit.serializer()), mapOf("track" to track, "cursor" to cursor, "limit" to lim(limit)))

        /** App 回到前台时调:当天第一次计一个活跃日;返回的升级可直接弹庆祝。 */
        suspend fun activeDay(): ActiveDayResult =
            http.sendJson("POST", "/v1/membership/me/active-day", JsonObject(emptyMap()), ActiveDayResult.serializer())

        /** 佩戴:[codes] 为 null 回到默认规则;空列表是主动清空。最多 3 个。 */
        suspend fun setFeatured(codes: List<String>?): Membership = http.sendJson("PUT", "/v1/membership/me/featured-badges",
            if (codes == null) buildJsonObject { put("mode", "DEFAULT") }
            else buildJsonObject { put("mode", "MANUAL"); putJsonArray("codes") { codes.forEach { add(JsonPrimitive(it)) } } },
            Membership.serializer())
    }

    /** 情报投稿(后端 `docs/tips.md`):规则读 [options],不写死。 */
    inner class Tips {
        suspend fun options(): TipOptions = http.get("/v1/tips/options", TipOptions.serializer())

        /** 提交;[idempotencyKey] 每次点「提交」生成一次,网络重试用同一个。 */
        suspend fun submit(d: TipDraft, idempotencyKey: String = BizHttp.idempotencyKey()): Tip =
            http.sendJson("POST", "/v1/tips", buildJsonObject {
                put("type", d.type.name); put("cityCode", d.cityCode)
                d.name?.takeIf { it.isNotBlank() }?.let { put("name", it.trim()) }
                d.address?.takeIf { it.isNotBlank() }?.let { put("address", it.trim()) }
                put("location", buildJsonObject { put("lat", d.lat); put("lng", d.lng) })
                d.mapPoiId?.let { put("mapPoiId", it) }
                put("body", d.body.trim())
                putJsonArray("imageMediaIds") { d.imageMediaIds.forEach { add(JsonPrimitive(it)) } }
                put("details", d.details)
                d.resubmissionOfId?.let { put("resubmissionOfId", it) }
            }, Tip.serializer(), mapOf(IDEMPOTENCY_HEADER to idempotencyKey))

        suspend fun mine(type: TipType? = null, status: String? = null, cursor: String? = null, limit: Int = DEFAULT_LIMIT): Page<Tip> =
            http.get("/v1/tips/mine", page(Tip.serializer()), mapOf("type" to type?.name, "status" to status, "cursor" to cursor, "limit" to lim(limit)))

        suspend fun detail(id: String): Tip = http.get("/v1/tips/${seg(id)}", Tip.serializer())
    }

    /** 举报(后端 `POST /reports`):[targetType] 是 ROUTE / IM_MESSAGE / USER,[reason] 是 SPAM / PORN / ABUSE / FRAUD / ILLEGAL / OTHER。 */
    inner class Reports {
        suspend fun report(targetType: String, targetId: String, reason: String, description: String? = null) =
            http.call("POST", "/reports", buildJsonObject {
                put("targetType", targetType); put("targetId", targetId); put("reason", reason)
                description?.takeIf { it.isNotBlank() }?.let { put("description", it.trim().take(500)) }
            })
    }

    /** 地名转坐标(经业务工具 `biz_geocode`,高德);找不到为 null。 */
    suspend fun geocode(address: String, city: String? = null): GeoHit? {
        val res = http.sendJson("POST", "/v1/tools/biz_geocode", buildJsonObject {
            put("address", address.trim().take(100)); city?.takeIf { it.isNotBlank() }?.let { put("city", it.take(20)) }
        }, GeocodeWire.serializer(), mapOf("X-Invoke-Mode" to "chat"))
        return res.data.items.firstOrNull()?.let { it.location?.let { l -> GeoHit(it.title, l.lat, l.lng) } }
    }

    /** 媒体:申请直传凭证 → 表单直传 OSS → 确认。 */
    inner class Media {
        suspend fun uploadImage(purpose: MediaPurpose, bytes: ByteArray, mimeType: String): String {
            val ticket = http.sendJson("POST", "/media/uploads", buildJsonObject { put("purpose", purpose.name); put("mimeType", mimeType) }, UploadTicket.serializer())
            require(ticket.mediaId.isNotEmpty() && ticket.upload.url.isNotEmpty()) { "上传凭证不完整" }
            val form = MultipartBody.Builder().setType(MultipartBody.FORM).apply {
                ticket.upload.fields.forEach { (k, v) -> addFormDataPart(k, v) }
                addFormDataPart("file", "upload", bytes.toRequestBody(mimeType.toMediaTypeOrNull()))
            }.build()
            // 直传地址不是业务后端,拦截器不带令牌
            http.send(http.request(ticket.upload.url).post(form).build())
            http.call("POST", "/media/${seg(ticket.mediaId)}/confirm", JsonObject(emptyMap()))
            return ticket.mediaId
        }

        suspend fun url(mediaId: String): String = http.get("/media/${seg(mediaId)}/url", MediaUrl.serializer()).url
    }

    @kotlinx.serialization.Serializable
    internal data class GeocodeWire(val data: GeocodeData = GeocodeData())
    @kotlinx.serialization.Serializable
    internal data class GeocodeData(val items: List<GeocodeItem> = emptyList())
    @kotlinx.serialization.Serializable
    internal data class GeocodeItem(val title: String = "", val location: GeoLatLng? = null)
    @kotlinx.serialization.Serializable
    internal data class GeoLatLng(val lat: Double = 0.0, val lng: Double = 0.0)
    @kotlinx.serialization.Serializable
    internal data class UnreadWire(val unreadCount: Int = 0)
    @kotlinx.serialization.Serializable
    internal data class TotalWire(val total: Int = 0)

    companion object {
        const val ME = "me"
        const val DEFAULT_LIMIT = Pager.DEFAULT_LIMIT
        const val MAX_LIMIT = 50
        const val IDEMPOTENCY_HEADER = "Idempotency-Key"
        /** 路线图片接口收的像素范围。 */
        const val MAP_MIN = 200
        const val MAP_MAX = 1024
    }
}

/** 私聊的客户端消息编号(8–64 位字母数字、`-`、`_`):点发送时生成一次,重试用同一个。 */
object ImIds {
    fun newClientMessageId(): String = UUID.randomUUID().toString().replace("-", "")
}

