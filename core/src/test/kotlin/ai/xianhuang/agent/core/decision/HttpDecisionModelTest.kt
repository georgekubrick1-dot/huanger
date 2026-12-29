package ai.xianhuang.agent.core.decision

import ai.xianhuang.agent.core.model.ModelError
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class HttpDecisionModelTest {
    private lateinit var server: MockWebServer
    private lateinit var model: HttpDecisionModel

    private val page = DecisionQuestion.Choice("Which page?", linkedMapOf("home" to "Home page", "search" to "Search page", "other" to "Else"))
    private val done = DecisionQuestion.Noul("Is it done?", yes = "Confirmed", no = null)
    private val level = DecisionQuestion.Score("How far?", listOf("none", "half", "all"))
    private val state = buildJsonObject { put("screen", "首页 搜索") }

    @Before fun start() {
        server = MockWebServer().apply { start() }
        model = HttpDecisionModel(server.url("/v1/huanger").toString(), { "tok" }, OkHttpClient(), mapOf("User-Agent" to "Huanger/test"))
    }

    @After fun stop() = server.shutdown()

    private fun ok(body: String) = server.enqueue(MockResponse().setBody(body).setHeader("Content-Type", "application/json"))

    private fun decide(vararg q: Pair<String, DecisionQuestion>) = runBlocking { model.decide("intent_gate", state, q.toMap()) }

    @Test fun sendsContractAndParsesAllThreeTypes() {
        ok("""{"model":"qwen-dm","request_id":"r1","answers":{
            "page":{"type":"choice","choice":"search","probabilities":{"home":0.1,"search":0.85,"other":0.05},"confidence":0.85},
            "done":{"type":"noul","noul":true,"probabilities":{"true":0.92,"false":0.08}},
            "level":{"type":"score","score":2,"probabilities":{"0":0.05,"1":0.15,"2":0.8}}},
            "usage":{"input_tokens":321},"latency_ms":140}""")
        val r = decide("page" to page, "done" to done, "level" to level)

        val req = server.takeRequest()
        assertEquals("/v1/huanger/decision", req.path)
        assertEquals("POST", req.method)
        assertEquals("Bearer tok", req.getHeader("Authorization"))
        assertEquals("Huanger/test", req.getHeader("User-Agent"))
        val body = Json.parseToJsonElement(req.body.readUtf8()).jsonObject
        assertEquals("intent_gate", body["role"]!!.jsonPrimitive.content)
        assertEquals(state, body["state"])
        val qs = body["questions"]!!.jsonObject
        assertEquals("choice", qs["page"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals(listOf("home", "search", "other"), qs["page"]!!.jsonObject["criteria"]!!.jsonObject.keys.toList())
        assertEquals("noul", qs["done"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals(setOf("true"), qs["done"]!!.jsonObject["criteria"]!!.jsonObject.keys)
        assertEquals(JsonPrimitive("half"), (qs["level"]!!.jsonObject["criteria"] as kotlinx.serialization.json.JsonArray)[1])

        assertEquals("qwen-dm", r.model)
        assertEquals("r1", r.requestId)
        assertEquals(321, r.inputTokens)
        assertEquals(140L, r.latencyMs)
        val a = r.answers.getValue("page")
        assertEquals("search", a.choice)
        assertEquals(0.75, a.margin, 1e-9)
        assertEquals(0.85, a.sureness, 1e-9)
        assertEquals(0.92, r.answers.getValue("done").pYes!!, 1e-9)
        assertEquals(true, r.answers.getValue("done").yes)
        assertEquals(2, r.answers.getValue("level").score)
    }

    /** TM-3:经 Decider 问时请求体带这个场景的档(后端记进 model_usages.mode);不带档的老入口不带这个键。 */
    @Test fun sendsModeOnlyWhenGiven() {
        val reply = """{"answers":{"page":{"type":"choice","choice":"home","confidence":0.9}}}"""
        ok(reply); ok(reply)
        runBlocking { model.decide("intent_gate", state, mapOf("page" to page), DecisionMode.Shadow) }
        assertEquals("shadow", Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject["mode"]!!.jsonPrimitive.content)
        decide("page" to page)
        assertFalse("mode" in Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject)
        // Decider 经带档的入口问
        ok(reply)
        runBlocking { Decider(model, DecisionPolicy.of(DecisionMode.On), ai.xianhuang.agent.core.record.RunSink.NONE).ask("intent_gate", state, mapOf("page" to page)) }
        assertEquals("on", Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject["mode"]!!.jsonPrimitive.content)
    }

    @Test fun noulWithoutCriteriaOmitsIt() {
        assertFalse("criteria" in DecisionQuestion.Noul("x").toJson())
    }

    @Test fun choiceFallsBackToMostLikelyWhenChoiceMissing() {
        ok("""{"answers":{"page":{"type":"choice","probabilities":{"home":0.6,"search":0.3,"other":0.1}}}}""")
        val r = decide("page" to page)
        assertEquals("home", r.answers.getValue("page").choice)
        assertEquals(0.6, r.answers.getValue("page").sureness, 1e-9)
        assertNull(r.inputTokens)
        assertTrue(r.latencyMs >= 0)
    }

    @Test fun missingAnswerUnknownOptionOrWrongTypeIsBadResponse() {
        ok("""{"answers":{}}""")
        assertThrows<ModelError.BadResponse> { decide("page" to page) }
        ok("""{"answers":{"page":{"type":"choice","choice":"cart","probabilities":{"cart":1}}}}""")
        assertThrows<ModelError.BadResponse> { decide("page" to page) }
        ok("""{"answers":{"page":{"type":"noul","noul":true}}}""")
        assertThrows<ModelError.BadResponse> { decide("page" to page) }
        ok("""{"answers":{"level":{"type":"score","score":7}}}""")
        assertThrows<ModelError.BadResponse> { decide("level" to level) }
        ok("not json")
        assertThrows<ModelError.BadResponse> { decide("page" to page) }
    }

    @Test fun httpErrorsMapToModelErrors() {
        server.enqueue(MockResponse().setResponseCode(401).setBody("{}"))
        assertThrows<ModelError.Auth> { decide("page" to page) }
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "2").setBody("""{"error":{"code":"rate_limited","message":"操作太快了"}}"""))
        val e = assertThrows<ModelError.RateLimited> { decide("page" to page) }
        assertEquals(2000L, e.retryAfterMs)
        server.enqueue(MockResponse().setResponseCode(503).setBody("{}"))
        assertThrows<ModelError.Server> { decide("page" to page) }
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"code":"banned","message":"账号已暂停"}}"""))
        assertThrows<ModelError.PolicyRefused> { decide("page" to page) }
        // 一般的 404 不算功能关闭,之后照样请求
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"code":"not_found"}}"""))
        assertThrows<ModelError.ModelNotFound> { decide("page" to page) }
        assertTrue(model.available)
    }

    @Test fun disabledIsRememberedForTheProcess() {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"code":"decision_disabled","message":"off"}}"""))
        val e = assertThrows<ModelError.ModelNotAvailable> { decide("page" to page) }
        assertTrue(HttpDecisionModel.isDisabled(e))
        assertFalse(model.available)
        assertThrows<ModelError.ModelNotAvailable> { decide("page" to page) }
        assertEquals(1, server.requestCount)
    }

    @Test fun slowReplyTimesOutAsNetworkErrorWithoutRetry() {
        server.enqueue(MockResponse().setBody("""{"answers":{}}""").setHeadersDelay(HttpDecisionModel.READ_TIMEOUT_MS + 1500, java.util.concurrent.TimeUnit.MILLISECONDS))
        val started = System.currentTimeMillis()
        assertThrows<ModelError.Network> { decide("page" to page) }
        assertTrue(System.currentTimeMillis() - started < HttpDecisionModel.CALL_TIMEOUT_MS + 1000)
        assertEquals(1, server.requestCount)
    }

    @Test fun droppedConnectionIsNetworkError() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        assertThrows<ModelError.Network> { decide("page" to page) }
        assertEquals(1, server.requestCount)
    }

    // 移植 Mika 3159f183e:令牌或头里有放不下的字符时不交给 OkHttp(它的异常信息会带出原文),也不发请求
    @Test fun illegalTokenOrHeaderFailsBeforeAnyRequest() {
        val secret = "tok\n密钥"
        val badToken = HttpDecisionModel(server.url("/v1/huanger").toString(), { secret }, OkHttpClient())
        val e1 = runCatching { runBlocking { badToken.decide("intent_gate", state, mapOf("done" to done)) } }.exceptionOrNull()
        assertTrue(e1.toString(), e1 is ModelError.IllegalHeader)
        assertFalse(e1!!.message.orEmpty().contains("密钥"))
        val badHeader = HttpDecisionModel(server.url("/v1/huanger").toString(), { "tok" }, OkHttpClient(), mapOf("X-Client" to "晃儿"))
        val e2 = runCatching { runBlocking { badHeader.decide("intent_gate", state, mapOf("done" to done)) } }.exceptionOrNull()
        assertTrue(e2.toString(), e2 is ModelError.IllegalHeader)
        assertEquals(0, server.requestCount)
    }

    @Test fun noTokenLeavesAuthorizationToInterceptor() {
        val m = HttpDecisionModel(server.url("/v1/huanger/").toString(), http = OkHttpClient())
        ok("""{"answers":{"done":{"type":"noul","noul":0.1}}}""")
        val r = runBlocking { m.decide("r", state, mapOf("done" to done)) }
        assertNull(server.takeRequest().getHeader("Authorization"))
        assertEquals(0.1, r.answers.getValue("done").pYes!!, 1e-9)
        assertEquals(false, r.answers.getValue("done").yes)
    }

    @Test fun parsesStatus() {
        assertEquals(DecisionStatus(true, "qwen-dm"), HttpDecisionModel.parseStatus("""{"enabled":true,"model":"qwen-dm"}"""))
        assertEquals(DecisionStatus(false, ""), HttpDecisionModel.parseStatus("""{"enabled":false}"""))
        assertNull(HttpDecisionModel.parseStatus("""{"model":"x"}"""))
        assertNull(HttpDecisionModel.parseStatus("<html>"))
    }

    private inline fun <reified T : Throwable> assertThrows(block: () -> Unit): T {
        try { block() } catch (t: Throwable) {
            if (t is T) return t
            throw AssertionError("expected ${T::class.simpleName}, got $t", t)
        }
        fail("expected ${T::class.simpleName}")
        throw IllegalStateException()
    }

    @Test fun parseStatusRoles() {
        val s = HttpDecisionModel.parseStatus(
            """{"enabled":true,"model":"m","mode":"shadow","roles":{"message_route":"ON","intent_gate":"shadow","topic_shift":"maybe","playway_match":null}}""",
        )!!
        assertEquals(DecisionMode.Shadow, s.mode)
        assertEquals(
            mapOf("message_route" to DecisionMode.On, "intent_gate" to DecisionMode.Shadow, "topic_shift" to DecisionMode.Off, "playway_match" to DecisionMode.Off),
            s.roles,
        )
        // 老后端:没有 mode / roles
        val old = HttpDecisionModel.parseStatus("""{"enabled":true,"model":"m"}""")!!
        assertNull(old.mode)
        assertNull(old.roles)
        // 档位认不出当关;roles 不是对象当没下发
        assertEquals(DecisionMode.Off, HttpDecisionModel.parseStatus("""{"enabled":true,"mode":"all"}""")!!.mode)
        assertNull(HttpDecisionModel.parseStatus("""{"enabled":true,"roles":[1]}""")!!.roles)
    }
}
