package ai.xianhuang.agent.core.biz

import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

class AgendaTokenOwnershipTest {
    private class Store : BizTokenStore {
        var value: BizTokens? = null
        override fun load() = value
        override fun save(tokens: BizTokens) { value = tokens }
        override fun clear() { value = null }
    }
    @Test fun legacyUpgradeVerifiesServerOwnerAndPersistsAcrossRefresh() {
        okhttp3.mockwebserver.MockWebServer().use { server ->
            val store = Store().apply { value = BizTokens("old", 0, "refresh") }
            val session = BizSession(BizEndpoints(server.url("/").toString()), store, OkHttpClient(), now = { 0 })
            server.enqueue(okhttp3.mockwebserver.MockResponse().setBody("""{"accessToken":"fresh","accessTokenExpiresIn":3600,"refreshToken":"r2"}"""))
            server.enqueue(okhttp3.mockwebserver.MockResponse().setBody("""{"id":"B"}"""))
            assertNull(session.accountAccessToken("A"))
            assertEquals("B", store.value!!.accountId)
            assertEquals("fresh", session.accountAccessToken("B"))
            assertEquals("/auth/refresh", server.takeRequest().path)
            val me = server.takeRequest()
            assertEquals("/account/me", me.path)
            assertEquals("Bearer fresh", me.getHeader("Authorization"))
            assertEquals("fresh", BizSession(BizEndpoints(server.url("/").toString()), store, OkHttpClient(), now = { 0 }).accountAccessToken("B"))
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun concurrentLoginWaitsForExactLegacyCredentialVerification() {
        okhttp3.mockwebserver.MockWebServer().use { server ->
            val entered = java.util.concurrent.CountDownLatch(1)
            val release = java.util.concurrent.CountDownLatch(1)
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): okhttp3.mockwebserver.MockResponse {
                    assertEquals("Bearer legacy-A", request.getHeader("Authorization"))
                    entered.countDown()
                    check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                    return okhttp3.mockwebserver.MockResponse().setBody("""{"id":"A"}""")
                }
            }
            val store = Store().apply { value = BizTokens("legacy-A", Long.MAX_VALUE, "r") }
            val session = BizSession(BizEndpoints(server.url("/").toString()), store, OkHttpClient(), now = { 0 })
            val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
            try {
                val migrated = pool.submit<String?> { session.accountAccessToken("A") }
                assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
                val login = pool.submit { session.start(BizTokens("B-token", Long.MAX_VALUE, "rB", accountId = "B")) }
                release.countDown()
                assertEquals("legacy-A", migrated.get(5, java.util.concurrent.TimeUnit.SECONDS))
                login.get(5, java.util.concurrent.TimeUnit.SECONDS)
                assertNull(session.accountAccessToken("A"))
                assertEquals("B-token", session.accountAccessToken("B"))
                assertEquals("B", store.value!!.accountId)
            } finally { release.countDown(); pool.shutdownNow() }
        }
    }

    @Test fun newAccountTokenCannotUploadPreviousAccountEvenBeforeUserFlowChanges() {
        val store = Store()
        val session = BizSession(BizEndpoints("https://example.invalid"), store, OkHttpClient(), now = { 0 })
        session.start(BizTokens("A-token", Long.MAX_VALUE, "A-refresh", accountId = "A"))
        assertEquals("A-token", session.accountAccessToken("A"))
        // finishLogin installs B's session before user flow publishes B.
        session.start(BizTokens("B-token", Long.MAX_VALUE, "B-refresh", accountId = "B"))
        assertNull(session.accountAccessToken("A"))
        assertEquals("B-token", session.accountAccessToken("B"))
        session.clear()
        assertNull(session.accountAccessToken("A"))
    }
}
