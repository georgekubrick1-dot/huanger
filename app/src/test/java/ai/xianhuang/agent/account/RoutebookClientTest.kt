package ai.xianhuang.agent.account

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class RoutebookClientTest {
    private val server = MockWebServer()
    private var token: String? = "tok"
    private lateinit var client: RoutebookClient

    @Before fun start() {
        server.start()
        val api = HuangerApi({ server.url("/v1/huanger/").toString() }, { token }, { mapOf("User-Agent" to "Huanger/test", DeviceContext.HEADER to "dev") })
        client = RoutebookClient(api)
    }

    @After fun stop() = server.shutdown()

    private fun reply(body: String, code: Int = 200) = server.enqueue(MockResponse().setResponseCode(code).setBody(body))

    private val route = buildJsonObject {
        put("consent", ROUTE_CONSENT_VERSION)
        put("task", "在携程改签火车票")
        put("session", "sess-1")
        putJsonObject("goal") { put("achieved", true); put("judge", "m") }
        putJsonObject("tree") {
            putJsonArray("packages") { add(kotlinx.serialization.json.JsonPrimitive("ctrip.android.view")) }
            putJsonObject("appVersions") {}; putJsonArray("steps") {}
        }
    }

    @Test fun shareSendsConsentSessionAndAuth() = runTest {
        reply("""{"created":true,"shareId":"rs_0123456789abcdef","bookId":"rb_0123456789abcdef","lifecycle":"pending","status":"candidate","rebate":12.5,"reason":null,"extra":1}""")
        val r = client.share(route)
        assertEquals("rs_0123456789abcdef", r.shareId)
        assertEquals("rb_0123456789abcdef", r.bookId)
        assertTrue(r.created); assertEquals("pending", r.lifecycle); assertEquals("pending", r.visible); assertEquals(12.5, r.rebate, 0.0); assertNull(r.reason)
        val req = server.takeRequest()
        assertEquals("PUT", req.method)
        assertEquals("/v1/huanger/routebook/drafts", req.path)
        assertEquals("Bearer tok", req.getHeader("Authorization"))
        assertEquals("sess-1", req.getHeader(HuangerAccount.SESSION_HEADER))
        assertEquals("dev", req.getHeader(DeviceContext.HEADER))
        val sent = Json.parseToJsonElement(req.body.readUtf8()).jsonObject
        assertEquals(ROUTE_CONSENT_VERSION, sent["consent"]!!.jsonPrimitive.content)
        assertEquals("sess-1", sent["session"]!!.jsonPrimitive.content)
    }

    @Test fun shareRejectedCarriesUserMessage() = runTest {
        reply("""{"error":{"code":"invalid_route","message":"路线里有疑似个人信息，未收","requestId":"r1"}}""", 400)
        try { client.share(route); fail() } catch (e: RoutebookRejected) {
            assertEquals("路线里有疑似个人信息，未收", e.message)
            assertEquals("invalid_route", e.code)
        }
    }

    /** XH5-003:格式错误时 details.field 带出错字段路径,只留在异常里打日志,给用户的话不变。 */
    @Test fun shareFormatErrorKeepsFieldOutOfUserMessage() = runTest {
        reply("""{"error":{"code":"invalid_request","message":"路书格式不对","details":{"field":"route.steps.0.target"}}}""", 400)
        try { client.share(route); fail() } catch (e: RoutebookRejected) {
            assertEquals("路书格式不对", e.message)
            assertEquals("route.steps.0.target", e.field)
            assertFalse("route.steps" in e.message!!)
        }
    }

    @Test fun shareServerErrorIsNotRejection() = runTest {
        reply("oops", 503)
        try { client.share(route); fail() } catch (e: HuangerError) { assertEquals(503, e.status) }
    }

    @Test fun notSignedInFailsWithoutRequest() = runTest {
        token = null
        try { client.mine(); fail() } catch (e: HuangerError) { assertEquals(401, e.status) }
        assertEquals(0, server.requestCount)
    }

    @Test fun downloadParsesBooksAndKeepsStepsRaw() = runTest {
        reply("""{"books":[{"id":"rb_1","task":"点外卖{1}","slots":1,"packages":["com.sankuai.meituan"],"appVersions":{"com.sankuai.meituan":"12.1"},
            "steps":[{"tool":"tap","argsJson":"{}","target":null,"before":{"packageName":"com.sankuai.meituan","texts":["首页"]},"after":{"packageName":null,"texts":[]}}],
            "contributors":3,"successRate":null,"status":"published","future":true}]}""")
        val books = client.download(listOf("com.sankuai.meituan", " com.sankuai.meituan ", "a.b"))
        assertEquals(1, books.size)
        val b = books[0]
        assertEquals("rb_1", b.id); assertEquals(1, b.slots); assertEquals(3, b.contributors); assertNull(b.successRate)
        assertEquals("12.1", b.appVersions["com.sankuai.meituan"])
        assertEquals("tap", b.steps[0].jsonObject["tool"]!!.jsonPrimitive.content)
        assertEquals("/v1/huanger/routebook?packages=com.sankuai.meituan%2Ca.b", server.takeRequest().path)
    }

    @Test fun downloadWithoutPackagesSkipsRequest() = runTest {
        assertEquals(emptyList<SharedBook>(), client.download(listOf(" ")))
        assertEquals(0, server.requestCount)
    }

    @Test fun reportWithoutPathIsSkipped() = runTest {
        assertNull(client.report("rb_1", null, false, 7))
        assertEquals(0, server.requestCount)
    }

    /** 一本路书多条路径:回报到那条路径;返回体形状不定,读不出也不算失败。 */
    @Test fun reportToPath() = runTest {
        reply("""{"path":{"id":"p 2","steps":4,"uses":3,"successRate":67}}""")
        assertEquals(3, client.report("rb_1", "p 2", true, 4)!!.uses)
        val req = server.takeRequest()
        assertEquals("POST", req.method); assertEquals("/v1/huanger/routebook/rb_1/paths/p%202/result", req.path)
    }

    @Test fun reportUnknownBookIs404() = runTest {
        reply("""{"error":{"code":"not_found","message":"路书不存在"}}""", 404)
        try { client.report("rb_x", "p1", true, null); fail() } catch (e: HuangerError) { assertEquals(404, e.status); assertEquals("路书不存在", e.message) }
    }

    @Test fun mineParsesOldAndNewShapes() = runTest {
        reply("""{"items":[{"id":"rs_1","at":5,"task":"t","package":"a.b","steps":4,"rebate":1.5,"status":"shared","sharedAt":6,"uses":2,"role":"pioneer","source":"run"}],
            "summary":{"total":1,"pending":0,"shared":1,"helped":2,"rebate":1.5,"pioneer":1,"contribution":3},"badges":[{"id":"x"}]}""")
        val old = client.mine()
        assertEquals("shared", old.items[0].status); assertTrue(old.items[0].isPioneer); assertEquals(2, old.summary.helped)
        assertEquals(1, old.summary.total); assertEquals(6L, old.items[0].sharedAt)
        assertNull(old.pioneerLevel)
        reply("""{"items":[{"id":"rs_2","status":"pending","role":"contributor","pathId":"p1","steps":5}],"summary":{},
            "pioneerLevel":{"code":"PIONEER","name":"开路人","level":2,"points":12,"next":{"points":30}}}""")
        val now = client.mine()
        assertTrue(now.items[0].pending); assertFalse(now.items[0].isPioneer); assertEquals("p1", now.items[0].pathId)
        assertEquals(2, now.pioneerLevel!!.level); assertEquals(30.0, now.pioneerLevel!!.nextPoints!!, 0.0)
        reply("""{"items":[],"pioneerLevel":{}}""")
        assertNull(client.mine().pioneerLevel!!.level)
        assertEquals("/v1/huanger/me/routes", server.takeRequest().path)
    }

    @Test fun shareParsesRoleMatchAndPath() = runTest {
        reply("""{"shareId":"rs_1","bookId":"rb_1","pathId":"p3","role":"contributor","match":"new_path","percent":25,"reason":"比已有路径短","rebate":40,"rebateNote":"本月返点已到上限"}""")
        val r = client.share(route)
        assertEquals("p3", r.pathId); assertEquals("new_path", r.kind); assertFalse(r.pioneer)
        assertEquals(25, r.percent); assertEquals("比已有路径短", r.reason); assertEquals("本月返点已到上限", r.rebateNote)
    }

    @Test fun withdrawOneAndAll() = runTest {
        reply("""{"withdrawn":1}"""); reply("""{"withdrawn":4}""")
        assertEquals(1, client.withdraw("rs_0123456789abcdef"))
        assertEquals(4, client.withdraw("*"))
        val one = server.takeRequest(); val all = server.takeRequest()
        assertEquals("DELETE", one.method); assertEquals("/v1/huanger/me/routes/rs_0123456789abcdef", one.path)
        assertEquals("/v1/huanger/me/routes/*", all.path)
    }

    @Test fun plazaQueryAndLenientParse() = runTest {
        reply("""{"items":[{"id":"rb_1","task":"t","package":"a.b","appName":"美团","steps":5,"contributors":2,"uses":30,"successRate":0.9,"pioneer":"小明","publishedAt":7},
            {"id":"rb_2"}],"next":"c2"}""")
        val page = client.plaza(packageName = "a.b", query = "外卖 券", sort = PlazaSort.New, cursor = "c1")
        assertEquals(2, page.items.size); assertEquals("美团", page.items[0].appName); assertEquals("c2", page.next)
        assertNull(page.items[1].packageName); assertEquals(0, page.items[1].uses)
        assertEquals("/v1/huanger/routebook/plaza?package=a.b&q=%E5%A4%96%E5%8D%96%20%E5%88%B8&sort=new&cursor=c1", server.takeRequest().path)
        reply("""{"items":[]}""")
        assertNull(client.plaza().next)
        assertEquals("/v1/huanger/routebook/plaza?sort=hot", server.takeRequest().path)
    }

    @Test fun plazaDetailWithPaths() = runTest {
        // 服务端最终形状:路径在 book.pathList 里,每条带 stepList
        reply("""{"book":{"id":"rb_1","task":"t","pioneer":"晃**","contributors":3,"paths":2,"shortestSteps":4,"slots":1,
            "pathList":[{"id":"p1","steps":4,"successRate":90,"uses":7,"stepList":[{"action":"tap","label":"点「去结算」"},{"label":"等待"}]},{"id":"p2","steps":6,"uses":0,"successRate":null,"stepList":[]}]}}""")
        val d = client.plazaDetail("rb_1")
        assertEquals("rb_1", d.book.id); assertEquals(4, d.book.shownSteps)
        assertEquals("点「去结算」", d.shownSteps[0].label); assertEquals("", d.shownSteps[1].action)
        assertEquals(listOf(4, 6), d.allPaths.map { it.stepCount }); assertEquals(90.0, d.allPaths[0].successRate!!, 0.0)
        assertEquals("/v1/huanger/routebook/plaza/rb_1", server.takeRequest().path)
        reply("""{"book":{"id":"rb_2"}}""")
        assertTrue(client.plazaDetail("rb_2").allPaths.isEmpty())
    }

    @Test fun downloadByPackagesOnly() = runTest {
        reply("""{"books":[]}""")
        client.download(listOf("a.b", " a.b ", "c.d"))
        assertEquals("/v1/huanger/routebook?packages=a.b%2Cc.d", server.takeRequest().path)
    }

    @Test fun createdFalseAndGeneratedAreNotVisible() = runTest {
        reply("""{"created":false,"shareId":null,"bookId":null,"lifecycle":null,"rebate":0,"publish":{"qualified":false,"achieved":false,"steps":3,"minSteps":6,"missing":["goal_not_achieved","too_few_steps"]}}""")
        val no = client.share(route)
        assertFalse(no.created); assertNull(no.visible); assertNull(no.shareId)
        assertEquals(listOf("goal_not_achieved", "too_few_steps"), no.publish!!.missing)
        reply("""{"created":true,"shareId":"rs_1","bookId":"rb_1","lifecycle":"generated","rebate":10}""")
        assertNull(client.share(route).visible)
        reply("""{"created":true,"shareId":"rs_2","bookId":"rb_2","lifecycle":"shared","rebate":10}""")
        assertEquals("shared", client.share(route).visible)
    }

    @Test fun shareMinePostsAndParsesItem() = runTest {
        reply("""{"item":{"id":"rs_1","task":"t","status":"shared","sharedAt":5}}""")
        val s = client.shareMine("rs_1")!!
        assertEquals("shared", s.status); assertTrue(s.shared); assertEquals(5L, s.sharedAt)
        val req = server.takeRequest()
        assertEquals("POST", req.method); assertEquals("/v1/huanger/me/routes/rs_1/share", req.path)
        reply("""{"error":{"code":"not_pending","message":"已经分享过了"}}""", 409)
        try { client.shareMine("rs_1"); fail() } catch (e: HuangerError) { assertEquals(409, e.status); assertEquals("not_pending", e.code) }
    }

    @Test fun nullsForNonNullFieldsFallBackToDefaults() = runTest {
        reply("""{"books":[{"id":"rb_1","task":null,"contributors":null,"steps":[]}]}""")
        val b = client.download(listOf("a.b"))[0]
        assertEquals("", b.task); assertEquals(0, b.contributors); assertFalse(b.steps.isNotEmpty())
    }

    /** 0.6.15:brand 参数、新字段解析(老服务端没有时为 null)、nextCursor;可选品牌接口老服务端 404 → null。 */
    @Test fun plazaBrandFieldsAndBrandsDegrade() = runTest {
        reply("""{"items":[{"id":"rb_1","brand":"honor","model":"AGI-AN00","osVersion":"14 (SDK 34)","brands":["honor","vivo"]},{"id":"rb_2"}],"nextCursor":"bzoyMA"}""")
        val page = client.plaza(brand = "honor")
        assertEquals("/v1/huanger/routebook/plaza?brand=honor&sort=hot", server.takeRequest().path)
        assertEquals("honor", page.items[0].brand); assertEquals("AGI-AN00", page.items[0].model)
        assertEquals(listOf("honor", "vivo"), page.items[0].brands)
        assertNull(page.items[1].brand); assertFalse(page.items[1].systemRelated)
        assertEquals("bzoyMA", page.cursor)
        reply("""{"book":{"id":"rb_1","systemRelated":true,"brand":"oppo","pathList":[{"id":"rp_1","steps":6,"brand":"oppo","model":"PLD110"}]}}""")
        val d = client.plazaDetail("rb_1")
        assertTrue(d.book.systemRelated); assertEquals("PLD110", d.allPaths[0].model)
        server.takeRequest()
        reply("""{"brands":[{"brand":"vivo","label":"vivo","count":2}]}""")
        assertEquals(2, client.plazaBrands()!![0].count)
        assertEquals("/v1/huanger/routebook/plaza/brands", server.takeRequest().path)
        reply("""{"error":{"code":"not_found","message":"路书不存在或未发布"}}""", 404)
        assertNull(client.plazaBrands())
        reply("""{"items":[{"id":"rs_1","brand":"unknown"},{"id":"rs_2"}]}""")
        server.takeRequest()
        val mine = client.mine()
        assertEquals("unknown", mine.items[0].brand); assertNull(mine.items[1].brand)
    }
}
