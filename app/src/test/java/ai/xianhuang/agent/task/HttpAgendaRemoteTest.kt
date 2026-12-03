package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.agenda.*
import ai.xianhuang.agent.core.biz.BizEndpoints
import ai.xianhuang.agent.core.biz.BizHttp
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class HttpAgendaRemoteTest {
    @Test fun testDeploymentPrefixSurvivesRealRequestConstruction() = runBlocking {
        val deployed = BizHttp(BizEndpoints("https://test-api.example.com/huanger/api"), OkHttpClient())
        assertEquals("https://test-api.example.com/huanger/api/v1/agenda", deployed.url("/v1/agenda"))
        MockWebServer().use { server ->
            val http = BizHttp(BizEndpoints(server.url("/huanger/api").toString()), OkHttpClient())
            val remote = HttpAgendaRemote(http, { "a" }, { "fixture-token" })
            val view = """{"id":"s1","clientId":"c1","threadId":"t1","kind":"TASK","status":"READY_TO_USE","title":"fixture","startAt":null,"createdAt":"2026-11-11T00:00:00.000Z","version":1,"deleted":false}"""
            server.enqueue(MockResponse().setBody(view))
            val created = remote.create("a", AgendaItem("c1", "t1", title = "fixture", createdAtMs = 1))
            val post = server.takeRequest()
            assertEquals("POST", post.method)
            assertEquals("/huanger/api/v1/agenda", post.path)
            server.enqueue(MockResponse().setBody(view))
            remote.update("a", created)
            val patch = server.takeRequest()
            assertEquals("PATCH", patch.method)
            assertEquals("/huanger/api/v1/agenda/s1", patch.path)
            server.enqueue(MockResponse().setBody("""{"items":[],"nextCursor":null}"""))
            remote.page("a", null)
            val get = server.takeRequest()
            assertEquals("GET", get.method)
            assertEquals("/huanger/api/v1/agenda", get.requestUrl!!.encodedPath)
            assertEquals("1970-01-01T00:00:00.000Z", get.requestUrl!!.queryParameter("updatedSince"))
            server.enqueue(MockResponse().setResponseCode(204))
            remote.delete("a", created)
            val delete = server.takeRequest()
            assertEquals("DELETE", delete.method)
            assertEquals("/huanger/api/v1/agenda/s1", delete.path)
        }
    }

    @Test fun exactWireNullsCasAndNoSharedIdempotencyHeader() = runBlocking {
        MockWebServer().use { server ->
            val remote = HttpAgendaRemote(BizHttp(BizEndpoints(server.url("/").toString()), OkHttpClient()), { "a" }, { "test-token" })
            val view = """{"id":"s1","clientId":"c1","threadId":"t1","kind":"ORDER","status":"READY_TO_USE","title":"券","startAt":null,"expiresAt":"2026-12-01T00:00:00.000Z","createdAt":"2026-11-11T00:00:00.000Z","version":4,"deleted":false}"""
            server.enqueue(MockResponse().setBody(view))
            val item = AgendaItem("c1", "t1", title = "券", createdAtMs = 1, businessKind = AgendaBusinessKind.ORDER, status = AgendaStatus.READY_TO_USE)
            val created = remote.create("a", item)
            val post = server.takeRequest()
            assertEquals("/v1/agenda", post.path)
            assertEquals("Bearer test-token", post.getHeader("Authorization"))
            assertNull(post.getHeader("Idempotency-Key"))
            val body = Json.parseToJsonElement(post.body.readUtf8()).jsonObject
            assertEquals(JsonNull, body["startAt"])
            assertFalse("accountId" in body)
            assertFalse("version" in body)
            assertEquals(4, created.serverVersion)
            assertNull(created.atMs)
            assertFalse(created.done)
            server.enqueue(MockResponse().setBody(view))
            remote.update("a", created)
            val patch = server.takeRequest()
            assertEquals("PATCH", patch.method)
            assertEquals("/v1/agenda/s1", patch.path)
            val delta = Json.parseToJsonElement(patch.body.readUtf8()).jsonObject
            assertEquals(JsonPrimitive(4), delta["expectedVersion"])
            assertFalse("clientId" in delta)
            server.enqueue(MockResponse().setBody("""{"items":[$view],"nextCursor":"opaque-cursor"}"""))
            assertEquals("opaque-cursor", remote.page("a", "previous").second)
            val get = server.takeRequest()
            assertEquals("1970-01-01T00:00:00.000Z", get.requestUrl!!.queryParameter("updatedSince"))
            assertEquals("previous", get.requestUrl!!.queryParameter("cursor"))
        }
    }
    @Test fun noAuthenticationOrWrongAccountNeverConnects() = runBlocking {
        MockWebServer().use { server ->
            val http = BizHttp(BizEndpoints(server.url("/").toString()), OkHttpClient())
            val remote = HttpAgendaRemote(http, { "a" }, { null })
            assertTrue(runCatching { remote.page("a", null) }.isFailure)
            assertTrue(runCatching { remote.page("b", null) }.isFailure)
            assertEquals(0, server.requestCount)
            val session = ai.xianhuang.agent.core.biz.BizSession(BizEndpoints(server.url("/").toString()), object : ai.xianhuang.agent.core.biz.BizTokenStore {
                override fun load(): ai.xianhuang.agent.core.biz.BizTokens? = null
                override fun save(tokens: ai.xianhuang.agent.core.biz.BizTokens) = Unit
                override fun clear() = Unit
            }, OkHttpClient(), now = { 0 })
            session.start(ai.xianhuang.agent.core.biz.BizTokens("B-token", Long.MAX_VALUE, "refresh", accountId = "b"))
            val staleOwner = HttpAgendaRemote(http, { "a" }, session::accountAccessToken)
            val oldRow = AgendaItem("old", "thread", title = "A的安排", createdAtMs = 0)
            assertTrue(runCatching { staleOwner.create("a", oldRow) }.isFailure)
            assertEquals(0, server.requestCount)
        }
    }
}
