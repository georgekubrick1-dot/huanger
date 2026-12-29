package ai.xianhuang.agent.settings

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AssistStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()

    @After fun tearDown() = server.shutdown()

    private fun body(rev: Int, id: String = "r$rev") =
        """{"format":1,"revision":$rev,"routes":[{"id":"$id","template":"t","packageName":"com.a.b","steps":[{"action":"launch"},{"action":"tap","target":"我的"}]}],"skeletons":{"com.a.b":"骨架$rev"}}"""

    private fun store(file: java.io.File, bundled: Int = 29, version: String = "0.7.2.6") =
        AssistStore(file, baseUrl = { server.url("/v1/huanger").toString() }, bundledRevision = bundled, versionName = version)

    @Test fun takesNewerRevisionPersistsAndSendsEtagNextTime() {
        val file = tmp.newFile("assist.json").also { it.delete() }
        server.enqueue(MockResponse().setBody(body(30)).setHeader("ETag", "\"e30\""))
        server.enqueue(MockResponse().setResponseCode(304))
        val s = store(file)
        assertNull(s.current())
        assertTrue(s.fetch())
        assertEquals(30, s.current()!!.revision)
        assertEquals("骨架30", s.current()!!.skeleton("com.a.b"))
        val first = server.takeRequest()
        assertEquals("/v1/huanger/assist?format=1", first.path)
        assertEquals("Huanger/0.7.2.6", first.getHeader("User-Agent"))
        assertNull(first.getHeader("If-None-Match"))
        assertFalse(s.fetch())
        assertEquals("\"e30\"", server.takeRequest().getHeader("If-None-Match"))
        // 重启先用落盘的
        assertEquals(30, store(file).current()!!.revision)
    }

    @Test fun ignoresNotNewerThanBundledOrCurrent() {
        val file = tmp.newFile("assist.json").also { it.delete() }
        val s = store(file, bundled = 29)
        server.enqueue(MockResponse().setBody(body(29)))
        assertFalse(s.fetch())
        assertNull(s.current())
        server.enqueue(MockResponse().setBody(body(31)))
        assertTrue(s.fetch())
        server.enqueue(MockResponse().setBody(body(30)))
        assertFalse(s.fetch())
        assertEquals(31, s.current()!!.revision)
    }

    @Test fun badResponsesKeepCurrentAndDoNotStoreEtag() {
        val file = tmp.newFile("assist.json").also { it.delete() }
        val s = store(file)
        server.enqueue(MockResponse().setBody("""{"format":9,"revision":99}""").setHeader("ETag", "\"bad\""))
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setBody(body(30)))
        assertFalse(s.fetch())
        assertFalse(s.fetch())
        assertNull(s.current())
        assertTrue(s.fetch())
        server.takeRequest(); server.takeRequest()
        assertNull(server.takeRequest().getHeader("If-None-Match"))
    }

    @Test fun persistedOlderThanNewBundleIsIgnoredAfterUpgrade() {
        val file = tmp.newFile("assist.json")
        file.writeText(body(30))
        assertNull(store(file, bundled = 35).current())
        assertEquals(30, store(file, bundled = 29).current()!!.revision)
    }

    /** 登录态可变的 store:[who] 为 null 表示没登录;令牌是 `t-<账号>`。 */
    private class Login(var who: String? = null)

    private fun signedStore(file: java.io.File, login: Login, bundled: Int = 29) = AssistStore(
        file, baseUrl = { server.url("/v1/huanger").toString() }, bundledRevision = bundled, versionName = "0.7.3.6",
        accountId = { login.who }, accessToken = { login.who?.let { "t-$it" } },
    )

    @Test fun signedInSendsTheLoginHeaderSignedOutSendsNone() {
        val file = tmp.newFile("assist.json").also { it.delete() }
        val login = Login("acc-a")
        val s = signedStore(file, login)
        server.enqueue(MockResponse().setBody(body(30)))
        server.enqueue(MockResponse().setBody(body(30)))
        s.fetch()
        assertEquals("Bearer t-acc-a", server.takeRequest().getHeader("Authorization"))
        login.who = null
        s.fetch()
        assertNull(server.takeRequest().getHeader("Authorization"))
        // 默认(没接登录态)也不带
        server.enqueue(MockResponse().setBody(body(30)))
        store(tmp.newFile("other.json").also { it.delete() }).fetch()
        assertNull(server.takeRequest().getHeader("Authorization"))
    }

    @Test fun accountSwitchReusesNeitherTheEtagNorTheMaterials() {
        val file = tmp.newFile("assist.json").also { it.delete() }
        val login = Login("acc-a")
        val s = signedStore(file, login)
        // A 在灰度里,拿到候选 47
        server.enqueue(MockResponse().setBody(body(47)).setHeader("ETag", "\"cand\""))
        assertTrue(s.fetch())
        server.takeRequest()
        assertEquals(47, s.current()!!.revision)
        // 换成 B:拉到之前不用 A 的材料;拉的时候不带 A 的 ETag;B 拿稳定 46,修订号小也换上
        login.who = "acc-b"
        assertNull(s.current())
        server.enqueue(MockResponse().setBody(body(46)).setHeader("ETag", "\"stable\""))
        assertTrue(s.fetch())
        val b = server.takeRequest()
        assertNull(b.getHeader("If-None-Match"))
        assertEquals("Bearer t-acc-b", b.getHeader("Authorization"))
        assertEquals(46, s.current()!!.revision)
        // B 自己下次带自己的 ETag
        server.enqueue(MockResponse().setResponseCode(304))
        assertFalse(s.fetch())
        assertEquals("\"stable\"", server.takeRequest().getHeader("If-None-Match"))
        // 退出登录:不带 B 的 ETag 和登录头,也不用 B 的材料
        login.who = null
        assertNull(s.current())
        server.enqueue(MockResponse().setResponseCode(500))
        assertFalse(s.fetch())
        val anon = server.takeRequest()
        assertNull(anon.getHeader("If-None-Match"))
        assertNull(anon.getHeader("Authorization"))
        // 重启后落盘的材料和 ETag 仍只给拉它的 B;账号 id 不原样落盘
        login.who = "acc-b"
        assertEquals(46, signedStore(file, login).current()!!.revision)
        assertNull(signedStore(file, Login("acc-a")).current())
        assertFalse(java.io.File(file.path + ".etag").readText().contains("acc-b"))
    }

    @Test fun materialsFetchedBeforeThisVersionCountAsSignedOut() {
        val file = tmp.newFile("assist.json")
        file.writeText(body(30))
        java.io.File(file.path + ".etag").writeText("\"old\"\n0.7.3.6")
        assertEquals(30, signedStore(file, Login()).current()!!.revision)
        assertNull(signedStore(file, Login("acc-a")).current())
        server.enqueue(MockResponse().setResponseCode(304))
        signedStore(file, Login("acc-a")).fetch()
        assertNull(server.takeRequest().getHeader("If-None-Match"))
    }

    @Test fun tokenFromAnotherAccountIsNotSent() {
        val file = tmp.newFile("assist.json").also { it.delete() }
        val login = Login("acc-a")
        // 取令牌的时候换了账号
        val s = AssistStore(file, baseUrl = { server.url("/v1/huanger").toString() }, bundledRevision = 29,
            accountId = { login.who }, accessToken = { login.who = "acc-b"; "t-acc-b" })
        assertFalse(s.fetch())
        assertEquals(0, server.requestCount)
    }

    @Test fun etagFromOlderAppVersionIsNotSent() {
        val file = tmp.newFile("assist.json").also { it.delete() }
        java.io.File(file.path + ".etag").writeText("\"old\"\n0.7.2.5")
        server.enqueue(MockResponse().setResponseCode(304))
        store(file, version = "0.7.2.6").fetch()
        assertNull(server.takeRequest().getHeader("If-None-Match"))
    }
}
