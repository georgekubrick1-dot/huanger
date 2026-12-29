package ai.xianhuang.agent.core.biz

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.put

class BizEndpointsTest {
    @Test fun joinsFullPathsOnTheRoot() {
        val e = BizEndpoints("https://example.com/huanger/api/")
        assertEquals("https://example.com/huanger/api", e.root)
        assertEquals("https://example.com/huanger/api/v1/huanger/auth/login", e.huanger("/auth/login"))
        assertEquals("https://example.com/huanger/api/v1/huanger/llm", e.llm)
        assertEquals("https://example.com/huanger/api/v1/places/shops", e.api("/v1/places/shops"))
        assertEquals("https://example.com/huanger/api/account/me", e.api("account/me"))
        assertEquals("wss://example.com/huanger/api/v1/huanger/asr/stream", e.ws("/v1/huanger/asr/stream"))
        assertEquals("wss://example.com/huanger/api/ws", e.ws(BizEndpoints.REALTIME_WS))

        // 正式服独立域名挂在根上,没有路径前缀
        for (root in listOf("https://api.example.com", "https://api.example.com/", " https://api.example.com ")) {
            val p = BizEndpoints(root)
            assertEquals("https://api.example.com", p.root)
            assertEquals("https://api.example.com/v1/huanger/auth/login", p.huanger("/auth/login"))
            assertEquals("https://api.example.com/v1/huanger", p.huanger(""))
            assertEquals("https://api.example.com/v1/huanger/app/latest", p.huanger("/app/latest"))
            assertEquals("https://api.example.com/v1/huanger/llm", p.llm)
            assertEquals("https://api.example.com/v1/places/shops?x=1", p.api("/v1/places/shops?x=1"))
            assertEquals("https://api.example.com/account/me", p.api("account/me"))
            assertEquals("https://api.example.com/auth/logout", p.api("/auth/logout"))
            assertEquals("wss://api.example.com/ws", p.ws(BizEndpoints.REALTIME_WS))
            assertEquals("wss://api.example.com/v1/huanger/asr/stream", p.ws("/v1/huanger/asr/stream"))
        }
        assertEquals("ws://10.0.2.2:3000/ws", BizEndpoints("http://10.0.2.2:3000").ws("/ws"))
    }

    @Test fun queryParametersSkipNulls() {
        val http = BizHttp(BizEndpoints("https://h.test/huanger/api"), OkHttpClient())
        assertEquals("https://h.test/huanger/api/v1/places/shops?city=wuhan&limit=20",
            http.url("/v1/places/shops", mapOf("city" to "wuhan", "query" to null, "limit" to 20)))
    }
}

private class MemoryTokens(var t: BizTokens?) : BizTokenStore {
    override fun load() = t
    override fun save(tokens: BizTokens) { t = tokens }
    override fun clear() { t = null }
}

class BizSessionTest {
    private val server = MockWebServer()
    private lateinit var endpoints: BizEndpoints
    private val refreshes = AtomicInteger()
    @Volatile private var refreshStatus = 200
    @Volatile private var refreshBody: String? = null

    @Before fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                val auth = request.getHeader("Authorization")
                return when {
                    path.endsWith("/auth/refresh") -> {
                        refreshes.incrementAndGet()
                        Thread.sleep(150)
                        if (refreshStatus != 200) MockResponse().setResponseCode(refreshStatus).setBody(refreshBody ?: """{"error":{"code":"REFRESH_TOKEN_INVALID","message":"x"}}""")
                        else MockResponse().setBody("""{"accessToken":"new","accessTokenExpiresIn":900,"refreshToken":"r2","refreshTokenExpiresAt":"2099-01-01T00:00:00Z"}""")
                    }
                    auth == "Bearer new" -> MockResponse().setBody("""{"id":"a1","displayName":"晃友","tags":["咖啡"],"unknownField":1}""")
                    else -> MockResponse().setResponseCode(401).setBody("""{"error":{"code":"ACCESS_TOKEN_EXPIRED","message":"过期","requestId":"q"}}""")
                }
            }
        }
        server.start()
        endpoints = BizEndpoints(server.url("/huanger/api").toString())
    }

    @After fun tearDown() = server.shutdown()

    private fun session(signedOut: () -> Unit = {}) = BizSession(endpoints,
        MemoryTokens(BizTokens("old", Long.MAX_VALUE, "r1")), OkHttpClient(), onSignedOut = signedOut)

    private fun api(s: BizSession) = BizApi(BizHttp(endpoints, OkHttpClient.Builder().addInterceptor(BizAuthInterceptor(endpoints, s)).build()))

    @Test fun concurrent401sRefreshOnlyOnceAndRetry() = runBlocking {
        val s = session()
        val a = api(s)
        val profiles = (1..8).map { async(Dispatchers.IO) { a.account.me() } }.awaitAll()
        assertEquals(1, refreshes.get())
        assertEquals(1, s.refreshCount)
        assertTrue(profiles.all { it.displayName == "晃友" && it.tags == listOf("咖啡") })
        assertEquals("new", s.peekAccessToken())
    }

    @Test fun refreshRejectedSignsOut() = runBlocking {
        refreshStatus = 401
        var out = 0
        val s = session { out++ }
        val a = api(s)
        val errors = (1..4).map { async(Dispatchers.IO) { runCatching { a.account.me() }.exceptionOrNull() } }.awaitAll()
        assertEquals(1, refreshes.get())
        assertEquals(1, out)
        assertFalse(s.signedIn)
        assertTrue(errors.all { (it as BizApiError).status == 401 && it.code == "ACCESS_TOKEN_EXPIRED" && it.requestId == "q" })
    }

    /** 0.6.16.1 B5:被同时在线上限挤下线的续期被拒带 details.reason=device_limit,退出时记下原因;老后端不带为 null。 */
    @Test fun deviceLimitReasonIsKeptForTheLoginPage() = runBlocking {
        refreshStatus = 401
        refreshBody = """{"error":{"code":"REFRESH_TOKEN_INVALID","message":"x","details":{"reason":"device_limit"}}}"""
        var seen: String? = "unset"
        lateinit var s: BizSession
        s = session { seen = s.signedOutReason }
        assertNull(s.refreshAfter("old"))
        assertEquals(BizSession.REASON_DEVICE_LIMIT, seen)
        refreshBody = null
        var plain: String? = "unset"
        lateinit var s2: BizSession
        s2 = session { plain = s2.signedOutReason }
        assertNull(s2.refreshAfter("old"))
        assertNull(plain)
    }

    /** #24:强制升级拦的是版本,不是登录;续期回 upgrade_required 时不能清掉登录态(顺带删掉官方模型)。 */
    @Test fun upgradeRequiredOnRefreshKeepsSession() = runBlocking {
        for (body in listOf("""{"error":{"code":"upgrade_required","message":"请升级"}}""", """{"error":{"code":"UPGRADE_REQUIRED","message":"请升级"}}""")) {
            refreshStatus = 403
            refreshBody = body
            var out = 0
            val s = session { out++ }
            assertNull(s.refreshAfter("old"))
            assertEquals(0, out)
            assertTrue(s.signedIn)
            assertEquals("old", s.peekAccessToken())
        }
        // 别的 403(账号停用等)照旧退出
        refreshBody = """{"error":{"code":"ACCOUNT_DISABLED","message":"x"}}"""
        var out = 0
        val s = session { out++ }
        assertNull(s.refreshAfter("old"))
        assertEquals(1, out)
        assertFalse(s.signedIn)
    }

    @Test fun modelBearerRefreshesWhenRejected() = runBlocking {
        val s = session()
        assertEquals("old", s.bearer.get(false))
        assertEquals("new", s.bearer.get(true))
        assertEquals(1, refreshes.get())
        assertTrue(s.bearer.refreshable)
    }

    @Test fun tokenPairParsesExpiry() {
        val t = BizJson.decodeFromString(TokenPairWire.serializer(),
            """{"accessToken":"a","accessTokenExpiresIn":60,"refreshToken":"r","refreshTokenExpiresAt":"2030-01-01T00:00:00Z","extra":1}""").toTokens(1_000)!!
        assertEquals(61_000, t.accessTokenExpiresAt)
        assertEquals(java.time.Instant.parse("2030-01-01T00:00:00Z").toEpochMilli(), t.refreshTokenExpiresAt)
        assertNull(TokenPairWire().toTokens(0))
    }

    @Test fun pagesAcceptMissingOrNullCursor() {
        val ser = Page.serializer(Trip.serializer())
        assertNull(BizJson.decodeFromString(ser, """{"items":[{"route":{"id":"R1","title":"t"},"myRole":"MEMBER"}]}""").nextCursor)
        assertNull(BizJson.decodeFromString(ser, """{"items":[],"nextCursor":null}""").nextCursor)
        assertEquals("c", BizJson.decodeFromString(ser, """{"items":[],"nextCursor":"c"}""").nextCursor)
        val deals = BizJson.decodeFromString(DealPage.serializer(), """{"items":[{"id":"d","title":"套餐","sellPrice":88}],"nextCursor":null,"total":3,"note":"以美团为准"}""")
        assertEquals(3, deals.total); assertEquals(88.0, deals.page.items.single().sellPrice!!, 0.0)
    }

    @Test fun errorEnvelopeIsParsed() {
        val e = BizApiError.of(409, """{"error":{"code":"ROUTE_FULL","message":"满员了","requestId":"r1","details":{"n":1}}}""")
        assertEquals("ROUTE_FULL", e.code); assertEquals("满员了", e.message); assertEquals("r1", e.requestId)
        assertEquals("NOT_FOUND", BizApiError.of(404, "<html>").code)
    }
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PagerTest {
    @Test fun loadsPagesUntilTheEnd() = runTest {
        val calls = mutableListOf<String?>()
        val p = Pager(this, 2) { c, _ ->
            calls += c
            when (c) { null -> Page(listOf(1, 2), "c1"); "c1" -> Page(listOf(3, 4), "c2"); else -> Page(listOf(5), null) }
        }
        p.loadMore(); p.loadMore() // 加载中再调不重复发
        advanceUntilIdle()
        assertEquals(listOf(1, 2), p.state.value.items)
        p.loadMore(); advanceUntilIdle()
        p.loadMore(); advanceUntilIdle()
        assertTrue(p.state.value.endReached)
        p.loadMore(); advanceUntilIdle()
        assertEquals(listOf(null, "c1", "c2"), calls)
        assertEquals(listOf(1, 2, 3, 4, 5), p.state.value.items)
        assertFalse(p.state.value.loading)
    }

    @Test fun errorThenRetrySamePage() = runTest {
        var fail = true
        val calls = mutableListOf<String?>()
        val p = Pager(this, 2) { c, _ ->
            calls += c
            if (c == "c1" && fail) throw BizApiError(0, BizApiError.NETWORK, "断网")
            if (c == null) Page(listOf(1, 2), "c1") else Page(listOf(3), null)
        }
        p.loadMore(); advanceUntilIdle()
        p.loadMore(); advanceUntilIdle()
        assertEquals("断网", p.state.value.error?.message)
        p.loadMore(); advanceUntilIdle() // 出错时不自动再发
        assertEquals(2, calls.size)
        fail = false
        p.retry(); advanceUntilIdle()
        assertEquals(listOf(null, "c1", "c1"), calls)
        assertEquals(listOf(1, 2, 3), p.state.value.items)
        assertTrue(p.state.value.endReached)
    }

    @Test fun refreshResetsFromFirstPage() = runTest {
        var round = 0
        val p = Pager(this, 2) { c, _ -> if (c == null) Page(listOf(round * 10 + 1), "c1") else Page(listOf(round * 10 + 2), null) }
        p.loadMore(); advanceUntilIdle(); p.loadMore(); advanceUntilIdle()
        assertEquals(listOf(1, 2), p.state.value.items)
        round = 1
        p.refresh()
        assertTrue(p.state.value.refreshing)
        advanceUntilIdle()
        assertEquals(listOf(11), p.state.value.items)
        assertFalse(p.state.value.endReached)
        assertFalse(p.state.value.refreshing)
    }

    @Test fun emptyFirstPageIsEmpty() = runTest {
        val p = Pager<Int>(this) { _, _ -> Page(emptyList(), null) }
        p.loadMore(); advanceUntilIdle()
        assertTrue(p.state.value.empty)
    }

}

/** 后端 B4 的路线详情汇总、地图、行程草稿与地图图片(F3-CONTRACT「后端 B4」)。 */
class RouteB4Test {
    @Test fun detailSummaryMapAndDraftTripParse() {
        val d = BizJson.decodeFromString(RouteDetail.serializer(), """{"route":{"id":"R","title":"t","status":"DRAFT",
            "nodes":[{"sortOrder":1,"type":"SCENIC","title":"黄鹤楼","lat":30.5,"lng":114.3,"coverUrl":"https://x/a.jpg","transportMode":"walk","transportMin":12}]},
            "viewer":{"actions":["edit","publish","delete"],"myRole":"OWNER"},
            "summary":{"durationMin":150,"distanceKm":3.2,"distanceKind":"straight","nodeCount":1}}""")
        assertEquals(150, d.summary!!.durationMin); assertEquals(3.2, d.summary!!.distanceKm!!, 0.0)
        assertEquals("https://x/a.jpg", d.route.nodes.single().coverUrl)
        assertNull(BizJson.decodeFromString(RouteDetail.serializer(), """{"route":{"id":"R"}}""").summary)
        val m = BizJson.decodeFromString(RouteMap.serializer(), """{"points":[{"sortOrder":1,"lat":30.5,"lng":114.3,"title":"a"}],
            "path":[[114.3,30.5],[114.4,30.6]],"pathSource":"straight","legs":[{"fromSortOrder":1,"toSortOrder":2,"source":"straight"}]}""")
        assertEquals(2, m.path!!.size); assertEquals(114.3, m.path!![0][0], 0.0)
        assertNull(BizJson.decodeFromString(RouteMap.serializer(), """{"points":[],"path":null,"pathSource":null,"legs":[]}""").path)
        val trip = BizJson.decodeFromString(Trip.serializer(), """{"route":{"id":"R","status":"SAVED"},"myRole":"OWNER","applicationStatus":null,"draft":true}""")
        assertTrue(trip.isDraft)
        // 老后端不给 draft 时按 status 判断
        assertTrue(BizJson.decodeFromString(Trip.serializer(), """{"route":{"id":"R","status":"DRAFT"},"myRole":"OWNER"}""").isDraft)
        assertFalse(BizJson.decodeFromString(Trip.serializer(), """{"route":{"id":"R","status":"PUBLISHED"},"myRole":"MEMBER"}""").isDraft)
    }

    @Test fun routeCardCountsStops() {
        val item = BizJson.parseToJsonElement("""{"entityType":"route","entityId":"R","title":"t","status":"DRAFT","stops":["a","b","c"]}""")
        val c = BizCardItem.of(item as kotlinx.serialization.json.JsonObject)!!
        assertEquals("3", c.extra["stopCount"]); assertEquals("DRAFT", c.extra["status"])
    }

    @Test fun mapImageSendsSizeAndClamps() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setHeader("Content-Type", "image/png").setBody(okio.Buffer().write(byteArrayOf(-119, 80, 78, 71))))
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"code":"DEPENDENCY_UNAVAILABLE","message":"地图暂不可用"}}"""))
        server.start()
        try {
            val api = BizApi(BizHttp(BizEndpoints(server.url("/huanger/api").toString()), OkHttpClient()))
            val bytes = api.routes.mapImage("R 1", 2000, 100)
            assertEquals(4, bytes.size)
            assertEquals("/huanger/api/v1/routes/R%201/map/image?w=1024&h=200", server.takeRequest().path)
            val e = runCatching { api.routes.mapImage("R", 690, 360) }.exceptionOrNull() as BizApiError
            assertEquals(503, e.status); assertEquals("DEPENDENCY_UNAVAILABLE", e.code)
        } finally {
            server.shutdown()
        }
    }

    @Test fun searchUnwrapsHits() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("""{"items":[{"route":{"id":"R1","title":"a"},"distance":null,"keywordHit":false,"seatsLeft":1},
            {"route":{"id":"R2","title":"b"},"distance":1.2,"keywordHit":true,"seatsLeft":0}],"nextCursor":"c2","mode":"keyword"}"""))
        server.start()
        try {
            val p = BizApi(BizHttp(BizEndpoints(server.url("/huanger/api").toString()), OkHttpClient())).routes.search(city = "wuhan", limit = 2)
            assertEquals(listOf("R1", "R2"), p.items.map { it.id }); assertEquals("c2", p.nextCursor)
        } finally {
            server.shutdown()
        }
    }
}

class TipsAndMembershipApiTest {
    @Test fun submitSendsBodyAndIdempotencyKey() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"id":"t1","type":"DINING_RADAR","status":"SUBMITTED","canResubmit":false,
            "location":{"lat":30.5,"lng":114.3},"details":{"reasonCodes":["A"]},"images":[{"mediaId":"m1","url":"https://x/1.jpg"}]}"""))
        server.enqueue(MockResponse().setBody("""{"tracks":[{"code":"DINING_RADAR","name":"干饭雷达","level":1,"overflow":0,"maxLevelAt":"2026-11-07T02:00:00.000Z"}],
            "total":{"points":3,"level":0,"nextGap":7,"display":"LV0","maxLevelAt":null},"featuredBadges":["DINING_RADAR"],"featuredMode":"MANUAL","certifications":[]}"""))
        server.enqueue(MockResponse().setBody("""{"counted":true,"upgrades":[{"kind":"TOTAL","code":null,"name":"总等级","fromLevel":0,"toLevel":1}]}"""))
        server.start()
        try {
            val api = BizApi(BizHttp(BizEndpoints(server.url("/huanger/api").toString()), OkHttpClient()))
            val tip = api.tips.submit(TipDraft(TipType.DINING_RADAR, "wuhan", " 老汉口 ", null, 30.5, 114.3, " 好吃 ", listOf("m1"),
                kotlinx.serialization.json.buildJsonObject { put("reasonCodes", kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("A")))) }), "key-1")
            assertEquals("t1", tip.id); assertEquals("https://x/1.jpg", tip.images.single().url)
            val r = server.takeRequest()
            assertEquals("POST", r.method); assertEquals("/huanger/api/v1/tips", r.path); assertEquals("key-1", r.getHeader("Idempotency-Key"))
            assertEquals("""{"type":"DINING_RADAR","cityCode":"wuhan","name":"老汉口","location":{"lat":30.5,"lng":114.3},"body":"好吃","imageMediaIds":["m1"],"details":{"reasonCodes":["A"]}}""",
                r.body.readUtf8())
            val m = api.membership.setFeatured(listOf("DINING_RADAR"))
            assertEquals("MANUAL", m.featuredMode); assertEquals(7, m.total.nextGap)
            val put = server.takeRequest()
            assertEquals("PUT", put.method); assertEquals("""{"mode":"MANUAL","codes":["DINING_RADAR"]}""", put.body.readUtf8())
            val d = api.membership.activeDay()
            assertTrue(d.counted); assertNull(d.upgrades.single().code)
            assertEquals("/huanger/api/v1/membership/me/active-day", server.takeRequest().path)
        } finally {
            server.shutdown()
        }
    }

    @Test fun inboxTargets() {
        assertEquals(BizDestination.Tip("t1"), BizDestination.ofInbox("TIP", "t1"))
        assertEquals(BizDestination.Membership, BizDestination.ofInbox("MEMBERSHIP", null))
        assertEquals(BizDestination.AppRelease("0.6.17"), BizDestination.ofInbox("APP_RELEASE", "0.6.17"))
        assertEquals(null, BizDestination.ofInbox("APP_RELEASE", null))
    }
}
