package ai.xianhuang.agent.core.biz

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * 0.7.3.8:续期不再轻易把人登出(13r 14:16 续期途中进程被杀,新进程拿旧令牌续期被拒,整个登录态被清)。
 * 后端 `6e42576` 起,轮换后 60 秒内旧刷新令牌第一次再来回同一组(ADR 0070);App 这边:
 * 1. 只有本服务的错误回包、错误码说会话已死(`REFRESH_TOKEN_INVALID`、`ACCOUNT_DISABLED`,后端 docs/account.md「刷新」)才退出,
 *    网关 404 / 5xx、网页认证 Wi-Fi 的网页、2xx 解析不了都只算这次没续上;
 * 2. 发出去没拿到回包(断网、超时、进程在途中被杀)时 60 秒内用同一旧令牌再续;被拒之后绝不再用它;
 * 3. 退出前留一条诊断(HTTP 码、错误码、离上次拿到令牌多久),不带令牌。
 */
class RefreshKeepsLoginTest {
    private val endpoints = BizEndpoints("https://api.test")
    private var now = 1_000_000_000L
    private val scheduled = ArrayDeque<Pair<Long, () -> Unit>>()
    /** 每次续期发出去的刷新令牌和发出的时刻。 */
    private val sent = mutableListOf<Pair<String, Long>>()
    /** 下一次续期怎么回:给回包,或抛 IOException(发出去了、没拿到回包)。 */
    private val replies = ArrayDeque<(Request) -> Response>()
    private var onSend: () -> Unit = {}

    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val req = chain.request()
        check(req.url.encodedPath.endsWith("/auth/refresh")) { req.url.toString() }
        val body = Buffer().also { req.body!!.writeTo(it) }.readUtf8()
        sent += Regex("\"refreshToken\":\"([^\"]+)\"").find(body)!!.groupValues[1] to now
        onSend()
        (replies.removeFirstOrNull() ?: error("没备回包"))(req)
    }.build()

    private fun reply(code: Int, body: String, type: String = "application/json"): (Request) -> Response = { req ->
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("x")
            .body(body.toResponseBody(type.toMediaType())).build()
    }
    private val noReply: (Request) -> Response = { throw IOException("timeout") }
    private val ok = reply(200, """{"accessToken":"new","accessTokenExpiresIn":900,"refreshToken":"r2","refreshTokenExpiresAt":"2099-01-01T00:00:00Z"}""")
    private val invalid = reply(401, """{"error":{"code":"REFRESH_TOKEN_INVALID","message":"x","requestId":"q"}}""")

    private class Tokens(var t: BizTokens?) : BizTokenStore {
        override fun load() = t
        override fun save(tokens: BizTokens) { t = tokens }
        override fun clear() { t = null }
    }

    private fun tokens(issuedAt: Long? = now - 14 * 60_000L) = BizTokens("old", now + 10_000, "r1", Long.MAX_VALUE, "acc", issuedAt = issuedAt)

    private fun session(store: BizTokenStore, out: () -> Unit = {}) =
        BizSession(endpoints, store, client, now = { now }, onSignedOut = out, schedule = { d, task -> scheduled += d to task })

    /** 跑到点的那一个排着的续期:时钟走到它的时刻。 */
    private fun runNext() {
        val (d, task) = scheduled.removeFirst()
        now += d
        task()
    }

    // ---------- 1. 只有会话真死了才退出 ----------

    @Test fun onlyOurDeadSessionCodesSignOut() {
        val keep = mapOf(
            "网关 404(部署切换)" to reply(404, "<html><body><h1>404 Not Found</h1><hr>nginx</body></html>", "text/html"),
            "网页认证 Wi-Fi 的 403 网页" to reply(403, "<html><form action=\"/login\">请登录 Wi-Fi</form></html>", "text/html"),
            "非 JSON 的 401" to reply(401, "Unauthorized", "text/plain"),
            "不是本服务信封的 JSON 404" to reply(404, """{"message":"Not Found","statusCode":404}"""),
            "本服务的 400(请求格式)" to reply(400, """{"error":{"code":"VALIDATION_FAILED","message":"x"}}"""),
            "空回包 413" to reply(413, ""),
            "网关 502" to reply(502, "<html>Bad Gateway</html>", "text/html"),
            "网页认证 Wi-Fi 回 200 网页" to reply(200, "<html>欢迎使用免费 Wi-Fi</html>", "text/html"),
            "2xx 但没有刷新令牌" to reply(200, """{"accessToken":"a"}"""),
        )
        for ((why, r) in keep) {
            replies.clear(); replies += r; scheduled.clear()
            val store = Tokens(tokens())
            var out = 0
            val s = session(store) { out++ }
            assertNull(why, s.refreshAfter("old"))
            assertEquals(why, 0, out)
            assertTrue(why, s.signedIn)
            assertEquals(why, "r1", store.t?.refreshToken)
            assertNull(why, s.lastSignOut)
        }
        for ((why, r) in mapOf("续期令牌无效" to invalid, "账号停用 / 注销中" to reply(403, """{"error":{"code":"ACCOUNT_DISABLED","message":"x"}}"""))) {
            replies.clear(); replies += r; scheduled.clear()
            val store = Tokens(tokens())
            var out = 0
            val s = session(store) { out++ }
            assertNull(why, s.refreshAfter("old"))
            assertEquals(why, 1, out)
            assertFalse(why, s.signedIn)
            assertNull(why, store.t)
            assertTrue(why, scheduled.isEmpty())
        }
    }

    // ---------- 2. 没拿到回包:60 秒内用同一旧令牌再续 ----------

    @Test fun noReplyIsRetriedWithTheSameOldTokenWithinTheReplayWindow() {
        val store = Tokens(tokens())
        val s = session(store)
        replies += noReply
        assertNull(s.refreshAfter("old"))
        assertTrue(s.signedIn)
        assertEquals(1, scheduled.size)
        assertTrue(scheduled.first().first in 0 until BizSession.REPLAY_WINDOW_MS)
        replies += ok
        runNext()
        assertEquals(listOf("r1", "r1"), sent.map { it.first })
        assertEquals("new", s.peekAccessToken())
        assertEquals("r2", store.t?.refreshToken)
        assertNull("续上了就不再算没结果", store.t?.refreshSentAt)
        assertTrue(scheduled.isEmpty())
    }

    /** 回了 2xx 却解析不了、网关 5xx:服务端可能已经轮换了,和没拿到回包一样处理。 */
    @Test fun unreadableReplyCountsAsNoReply() {
        for (r in listOf(reply(200, "<html>ok</html>", "text/html"), reply(504, "<html>Gateway Timeout</html>", "text/html"))) {
            replies.clear(); scheduled.clear(); sent.clear()
            val s = session(Tokens(tokens()))
            replies += r
            assertNull(s.refreshAfter("old"))
            replies += ok
            runNext()
            assertEquals(listOf("r1", "r1"), sent.map { it.first })
            assertEquals("new", s.peekAccessToken())
        }
    }

    /** 一直没回包:重试都在第一次发出后 60 秒内,过了就不再排(等下一次自然续期),登录态留着。 */
    @Test fun retriesStayInsideTheWindowThenStop() {
        val s = session(Tokens(tokens()))
        replies += noReply
        s.refreshAfter("old")
        while (scheduled.isNotEmpty()) { replies += noReply; runNext() }
        val first = sent.first().second
        assertTrue(sent.toString(), sent.size >= 3)
        assertTrue(sent.toString(), sent.all { it.first == "r1" && it.second - first < BizSession.REPLAY_WINDOW_MS })
        assertTrue(s.signedIn)
        // 过了几分钟自然续期又没回包:从这一次重新算 60 秒,照样排再续
        now = first + 5 * 60_000L
        replies += noReply
        assertNull(s.refreshAfter("old"))
        assertEquals(1, scheduled.size)
        replies += ok
        runNext()
        assertEquals("new", s.peekAccessToken())
        assertTrue(sent.last().second - (first + 5 * 60_000L) < BizSession.REPLAY_WINDOW_MS)
    }

    /** 13r:续期发出去、回包到之前进程被杀;下次启动发现上次没结果,马上用同一旧令牌续(后端宽限内回同一组)。 */
    @Test fun aRefreshCutOffByProcessDeathIsResumedOnStart() {
        val store = Tokens(tokens())
        val dead = session(store)
        var markedBeforeSend: Long? = null
        onSend = { markedBeforeSend = store.t?.refreshSentAt }
        replies += noReply
        dead.refreshAfter("old")
        assertEquals("发出之前就记下了", sent.first().second, markedBeforeSend)
        onSend = {}
        scheduled.clear()  // 进程没了,排着的也没了
        now += 3_000
        val again = session(store)
        assertEquals(1, scheduled.size)
        assertEquals(0L, scheduled.first().first)
        replies += ok
        runNext()
        assertEquals(listOf("r1", "r1"), sent.map { it.first })
        assertEquals("new", again.peekAccessToken())
        // 反例:上次续期有结果的,启动时不续
        scheduled.clear()
        session(Tokens(tokens()))
        assertTrue(scheduled.isEmpty())
    }

    /** 拿到 REFRESH_TOKEN_INVALID 之后,同一旧令牌一次也不再发:排着的重试、启动时的续接都不发。 */
    @Test fun invalidIsNeverRetriedWithTheSameToken() {
        val store = Tokens(tokens())
        val s = session(store)
        replies += noReply
        s.refreshAfter("old")
        replies += invalid
        runNext()
        assertFalse(s.signedIn)
        assertEquals(2, sent.size)
        while (scheduled.isNotEmpty()) runNext()
        assertNull(s.refreshAfter("old"))
        session(store)
        while (scheduled.isNotEmpty()) runNext()
        assertEquals(2, sent.size)

        // 启动时排了续接、还没跑,先被别的请求续期拿到 INVALID:续接不再发
        sent.clear(); scheduled.clear()
        val pending = Tokens(tokens().copy(refreshSentAt = now - 2_000))
        val t = session(pending)
        assertEquals(1, scheduled.size)
        replies += invalid
        assertNull(t.refreshAfter("old"))
        runNext()
        assertEquals(1, sent.size)
    }

    // ---------- 3. 退出前留诊断 ----------

    @Test fun signOutLeavesADiagnosticWithoutTokens() {
        val store = Tokens(tokens(issuedAt = now - 14 * 60_000L))
        var seen: BizSession.SignOutDiag? = null
        lateinit var s: BizSession
        s = session(store) { seen = s.lastSignOut }
        replies += noReply
        s.refreshAfter("old")
        replies += reply(401, """{"error":{"code":"REFRESH_TOKEN_INVALID","message":"x","details":{"reason":"device_limit"}}}""")
        runNext()
        assertNotNull(seen)
        val d = seen!!
        assertEquals(401, d.httpStatus)
        assertEquals("REFRESH_TOKEN_INVALID", d.errorCode)
        assertEquals("device_limit", d.reason)
        assertEquals(14 * 60_000L + scheduledGap(), d.sinceIssuedMs)
        assertEquals(scheduledGap(), d.unansweredForMs)
        val line = d.line()
        listOf("old", "r1", "new", "r2").forEach { assertFalse(line, Regex("\\b$it\\b").containsMatchIn(line)) }
        assertTrue(line, line.contains("401") && line.contains("REFRESH_TOKEN_INVALID") && line.contains("device_limit"))

        // 本机算出刷新令牌已过期:不发请求,诊断写明是本机判的
        sent.clear()
        var local: BizSession.SignOutDiag? = null
        lateinit var e: BizSession
        e = session(Tokens(tokens().copy(refreshTokenExpiresAt = now - 1))) { local = e.lastSignOut }
        assertNull(e.refreshAfter("old"))
        assertTrue(sent.isEmpty())
        assertEquals(BizSession.SignOutDiag.LOCAL_EXPIRY, local?.cause)
        assertNull(local?.httpStatus)
    }

    private var gap: Long? = null
    private fun scheduledGap(): Long = gap ?: (sent[1].second - sent[0].second).also { gap = it }
}
