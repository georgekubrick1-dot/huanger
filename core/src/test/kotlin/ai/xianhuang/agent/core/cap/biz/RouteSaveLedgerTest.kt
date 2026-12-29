package ai.xianhuang.agent.core.cap.biz

import ai.xianhuang.agent.core.agent.EffectKind
import ai.xianhuang.agent.core.agent.EffectLedger
import ai.xianhuang.agent.core.agent.EffectStatus
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.biz.BizEndpoints
import ai.xianhuang.agent.core.biz.BizHttp
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 0732 存储路线 bug(任务 da028ae7):biz_route_save 一次任务调了 83 次,被拒 40 多次,结尾「没能确认」列了几十条「提交 biz_route_save」。
 * 修法:返回了 routeId + revision 的保存按编号核实(store_id),同一 routeId 只算一笔;同一路线参数连续被拒 2 次后不再发请求。
 */
class RouteSaveLedgerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val saveSchema = checkNotNull(javaClass.getResourceAsStream("/contracts/biz_route_save-v1.json")).bufferedReader().use { it.readText() }
    private val manifest = """{"data":{"manifestVersion":18,"tools":[
        {"name":"biz_route_save","version":1,"group":"biz_route","description":"Save draft","parameters":$saveSchema,"kind":"mutation","risk":"self_change","needLogin":true,"confirm":false},
        {"name":"biz_route_apply","version":1,"group":"biz_route","description":"Apply","parameters":{"type":"object","properties":{"routeId":{"type":"string"},"message":{"type":"string"}},"required":["routeId"]},"kind":"mutation","risk":"self_change","needLogin":true,"confirm":false,"payment":"none"},
        {"name":"biz_route_decide","version":1,"group":"biz_route","description":"Decide","parameters":{"type":"object","properties":{"applicationId":{"type":"string"},"decision":{"type":"string"}},"required":["applicationId","decision"]},"kind":"mutation","risk":"self_change","needLogin":true,"confirm":false,"payment":"none"}
    ]}}"""
    /** 保存以外的写操作发出去的请求(一律按参数不合拒绝)。 */
    private val others = CopyOnWriteArrayList<RecordedRequest>()
    /** 下一次保存的回答:true = 成功(带 routeId、revision),false = VALIDATION_FAILED,null = 服务不通(DEPENDENCY_UNAVAILABLE);排空后都成功。 */
    private val answers = ArrayDeque<Boolean?>()
    private var revision = 0

    @Before fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.endsWith("/v1/tools") -> MockResponse().setBody(manifest)
                    path.endsWith("/v1/tools/biz_route_save") -> {
                        requests += request
                        when (if (answers.isEmpty()) true else answers.removeFirst()) {
                            true -> MockResponse().setBody(
                                """{"data":{"items":[{"entityType":"route","entityId":"R1","title":"武汉自驾黄山 第一天","status":"DRAFT","revision":${++revision}}]},"meta":{"manifestVersion":18}}""")
                            false -> MockResponse().setResponseCode(400).setBody(
                                """{"error":{"code":"VALIDATION_FAILED","message":"nodes.1.durationMin 行程不能跨过当天"}}""")
                            null -> MockResponse().setResponseCode(503).setBody(
                                """{"error":{"code":"DEPENDENCY_UNAVAILABLE","message":"GeoService fetch failed"}}""")
                        }
                    }
                    path.contains("/v1/tools/biz_route_") -> {
                        others += request
                        MockResponse().setResponseCode(400).setBody("""{"error":{"code":"VALIDATION_FAILED","message":"decision 不合"}}""")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    @After fun tearDown() = server.shutdown()

    private fun dispatcher() = runBlocking {
        val http = BizHttp(BizEndpoints(server.url("/huanger/api").toString()), OkHttpClient())
        val cat = BizToolCatalog(http, tmp.root.resolve("m.json"), "1.0.0").also { it.refresh() }
        val delegate = HttpBizToolPort(http, "1.0.0")
        val port = object : BizToolPort by delegate {
            override fun verifiedNonPayment(item: BizToolItem, args: kotlinx.serialization.json.JsonObject) =
                RouteNonPaymentContract.accepts("https://api.example.com", item, args)
        }
        toolDispatcher(FakeScreen(), runSpec = RunSpec(RunId("r"), "goal", "conv"),
            bizTools = BizTools(port, { cat.manifest.value }, { true }, cat::noteVersion, identity = { "test-account" }))
    }

    private fun save(title: String = "武汉自驾黄山 第一天", routeId: String? = null) =
        """{"title":"$title","city":"武汉","date":"2026-12-20","nodes":[{"place":{"entityType":"shop","entityId":"S1"},"startTime":"09:00","durationMin":30}]""" +
            (routeId?.let { ""","routeId":"$it","revision":$revision""" } ?: "") + "}"

    @Test fun savesWithRouteIdAreVerifiedAndCountOnce() = runBlocking {
        val d = dispatcher()
        val first = d.execute(Part.ToolCall("s1", "biz_route_save", save()), ActionPass())
        assertEquals(JsonPrimitive(true), first.content["ok"])
        repeat(3) { d.execute(Part.ToolCall("s${it + 2}", "biz_route_save", save(routeId = "R1")), ActionPass()) }
        val live = d.ctx.effects.all.filter { it.status != EffectStatus.Superseded }
        assertEquals(1, live.size)
        val e = live.single()
        assertEquals(EffectStatus.DoneVerified, e.status)
        assertEquals(EffectKind.Service, e.kind)
        assertEquals("store_id", e.evidence?.by)
        assertTrue(e.evidence!!.text.contains("revision 4"))
        assertEquals("保存路线「武汉自驾黄山 第一天」", e.what)
        assertFalse("内部工具名不给人看", e.what.contains("biz_"))
        // 按编号核实过:交回答前不退回、不标未确认
        assertTrue(d.ctx.effects.unsettled().isEmpty())
        assertTrue(d.ctx.effects.noExpect().isEmpty())
        assertEquals(4, d.ctx.effects.all.size)
    }

    @Test fun repeatedValidationFailuresStopSending() = runBlocking {
        val d = dispatcher()
        repeat(2) { answers.addLast(false) }
        val r1 = d.execute(Part.ToolCall("a", "biz_route_save", save()), ActionPass())
        assertEquals("VALIDATION_FAILED", (r1.content["error"] as JsonPrimitive).content)
        d.execute(Part.ToolCall("b", "biz_route_save", save()), ActionPass())
        assertEquals(2, requests.size)
        val r3 = d.execute(Part.ToolCall("c", "biz_route_save", save()), ActionPass())
        assertEquals(RemoteBizTool.REJECT_LIMIT, (r3.content["error"] as JsonPrimitive).content)
        assertEquals("第三次不再发请求", 2, requests.size)
        assertTrue((r3.content["message"] as JsonPrimitive).content.contains("one route per day"))
        // 换一条路线(另一天)照常发
        val other = d.execute(Part.ToolCall("d", "biz_route_save", save(title = "武汉自驾黄山 第二天")), ActionPass())
        assertEquals(JsonPrimitive(true), other.content["ok"])
        assertEquals(3, requests.size)
    }

    /** 0732 那次任务里被拒中间夹着几次 GeoService 不通:服务不通说明不了参数对不对,不清零,第二次被拒之后照样不再发。 */
    @Test fun outageBetweenRejectsDoesNotResetTheCount() = runBlocking {
        val d = dispatcher()
        answers.addLast(false); answers.addLast(null); answers.addLast(false)
        val codes = (0..2).map { (d.execute(Part.ToolCall("o$it", "biz_route_save", save()), ActionPass()).content["error"] as JsonPrimitive).content }
        assertEquals(listOf("VALIDATION_FAILED", "DEPENDENCY_UNAVAILABLE", "VALIDATION_FAILED"), codes)
        val blocked = d.execute(Part.ToolCall("o3", "biz_route_save", save()), ActionPass())
        assertEquals(RemoteBizTool.REJECT_LIMIT, (blocked.content["error"] as JsonPrimitive).content)
        assertEquals(3, requests.size)
    }

    @Test fun oneRejectThenSuccessResetsTheCount() = runBlocking {
        val d = dispatcher()
        answers.addLast(false); answers.addLast(true); answers.addLast(false)
        repeat(3) { d.execute(Part.ToolCall("x$it", "biz_route_save", save()), ActionPass()) }
        val again = d.execute(Part.ToolCall("y", "biz_route_save", save()), ActionPass())
        assertEquals(JsonPrimitive(true), again.content["ok"])
        assertEquals(4, requests.size)
    }

    /** 别的路线写操作同样有上限,但说法里不带「一天一条」;参数里认不出是哪条路线的(审核报名)不设上限。 */
    @Test fun limitFollowsTheRouteAndOnlySaveMentionsOneDay() = runBlocking {
        val d = dispatcher()
        repeat(2) { d.execute(Part.ToolCall("p$it", "biz_route_apply", """{"routeId":"R9","message":"hi $it"}"""), ActionPass()) }
        val blocked = d.execute(Part.ToolCall("p2", "biz_route_apply", """{"routeId":"R9"}"""), ActionPass())
        assertEquals(RemoteBizTool.REJECT_LIMIT, (blocked.content["error"] as JsonPrimitive).content)
        val said = (blocked.content["message"] as JsonPrimitive).content
        assertTrue(said, said.contains("not sent") && !said.contains("one route per day"))
        assertEquals(2, others.size)
        // 另一条路线照常发
        d.execute(Part.ToolCall("p3", "biz_route_apply", """{"routeId":"R10"}"""), ActionPass())
        assertEquals(3, others.size)
        repeat(3) { d.execute(Part.ToolCall("q$it", "biz_route_decide", """{"applicationId":"A$it","decision":"maybe"}"""), ActionPass()) }
        assertEquals("认不出路线的不拦", 6, others.size)
        // 被拒、被拦的都不进账本
        assertTrue(d.ctx.effects.isEmpty)
    }

    @Test fun writeNamesMatchAppLabels() {
        assertEquals("保存路线", BIZ_WRITE_NAMES["biz_route_save"])
        assertEquals("保存路线", writeSubject("biz_route_save", kotlinx.serialization.json.JsonObject(emptyMap())))
        assertEquals("业务操作", writeSubject("biz_unknown", kotlinx.serialization.json.JsonObject(emptyMap())))
        assertTrue(EffectLedger.MAX_LISTED == 3)
    }
}
