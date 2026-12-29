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
import java.io.File

class RemoteKnowledgeStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()

    @After fun tearDown() = server.shutdown()

    private fun app(note: String, link: String = "搜索 | taobao://s.taobao.com/search?q={keyword} | com.taobao.taobao") =
        "---\\nname: taobao\\ndisplay: 淘宝\\npackages: [\\\"com.taobao.taobao\\\"]\\nopen: 淘宝\\ndescription: 网购\\nlinks: [\\\"$link\\\"]\\n---\\n## 界面\\n- $note"

    private fun body(rev: Int, entryRev: Int = rev, note: String = "下发$rev", link: String? = null) =
        """{"format":1,"revision":$rev,"entries":[{"kind":"app","name":"taobao","revision":$entryRev,"text":"${if (link == null) app(note) else app(note, link)}"}]}"""

    private var clock = 1_000_000L
    private fun store(file: File, bundled: Int = 1, version: String = "0.7.3.7") =
        RemoteKnowledgeStore(file, baseUrl = { server.url("/v1/huanger").toString() }, bundledRevision = bundled, versionName = version, now = { clock })

    private fun newFile() = tmp.newFile("knowledge.json").also { it.delete() }
    private val none: (String) -> Long? = { null }

    @Test fun fetchesPersistsAndSendsEtagNextTime() {
        val file = newFile()
        server.enqueue(MockResponse().setBody(body(3)).setHeader("ETag", "\"k3\""))
        server.enqueue(MockResponse().setResponseCode(304))
        val s = store(file)
        assertNull(s.current())
        assertTrue(s.usable(none).isEmpty())
        assertTrue(s.fetch())
        assertEquals(3, s.current()!!.revision)
        assertTrue(s.usable(none).single().entry.body!!.contains("下发3"))
        val first = server.takeRequest()
        assertEquals("/v1/huanger/knowledge?format=1", first.path)
        assertEquals("Huanger/0.7.3.7", first.getHeader("User-Agent"))
        assertNull(first.getHeader("Authorization"))
        assertNull(first.getHeader("If-None-Match"))
        assertFalse(s.fetch())
        assertEquals("\"k3\"", server.takeRequest().getHeader("If-None-Match"))
        assertEquals(3, s.current()!!.revision)
        // 重启先用落盘的
        assertEquals(3, store(file).current()!!.revision)
    }

    @Test fun eachValid200ReplacesWholeCopySoRollbackWorks() {
        val file = newFile()
        val s = store(file)
        server.enqueue(MockResponse().setBody(body(5)))
        assertTrue(s.fetch())
        // 服务端撤掉这一条:整份换成空的,用回包里的
        server.enqueue(MockResponse().setBody("""{"format":1,"revision":6,"entries":[]}"""))
        assertTrue(s.fetch())
        assertTrue(s.usable(none).isEmpty())
        // 修订号比上次小也照收(回滚)
        server.enqueue(MockResponse().setBody(body(4)))
        assertTrue(s.fetch())
        assertEquals(4, s.usable(none).single().revision)
    }

    @Test fun badResponsesKeepLastGoodCopy() {
        val file = newFile()
        val s = store(file)
        server.enqueue(MockResponse().setBody(body(3)).setHeader("ETag", "\"k3\""))
        assertTrue(s.fetch())
        server.takeRequest()
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setBody("{not json"))
        server.enqueue(MockResponse().setBody("""{"format":2,"revision":9,"entries":[]}"""))
        server.enqueue(MockResponse().setBody("x".repeat(ai.xianhuang.agent.core.knowledge.RemoteKnowledge.MAX_BYTES + 10)))
        repeat(4) { assertFalse(s.fetch()) }
        assertEquals(3, s.current()!!.revision)
        assertTrue(s.usable(none).single().entry.body!!.contains("下发3"))
        repeat(4) { assertEquals("\"k3\"", server.takeRequest().getHeader("If-None-Match")) }
    }

    @Test fun badLinkFallsBackToBundledForThatApp() {
        val file = newFile()
        val s = store(file)
        server.enqueue(MockResponse().setBody(body(3, link = "付款 | alipays://platformapi/startapp | com.taobao.taobao")))
        assertTrue(s.fetch())
        assertEquals(1, s.current()!!.problems.size)
        assertTrue(s.usable(none).isEmpty())
    }

    @Test fun upgradeIgnoresCacheNotNewerThanBundleAndDropsEtag() {
        val file = newFile()
        server.enqueue(MockResponse().setBody(body(3)).setHeader("ETag", "\"k3\""))
        assertTrue(store(file).fetch())
        server.takeRequest()
        // 新版本的包里已经收进了修订 3:缓存里的那条不再用,第一次拉取不带旧 ETag
        val upgraded = store(file, bundled = 3, version = "0.7.3.9")
        assertEquals(3, upgraded.current()!!.revision)
        assertTrue(upgraded.usable(none).isEmpty())
        server.enqueue(MockResponse().setResponseCode(304))
        assertFalse(upgraded.fetch())
        assertNull(server.takeRequest().getHeader("If-None-Match"))
    }

    @Test fun coldStartChecksOnlyAfterFiveMinutes() {
        val file = newFile()
        server.enqueue(MockResponse().setResponseCode(304))
        val s = store(file)
        assertTrue(s.refreshOnColdStart())
        server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)
        // 下次进程:不到 5 分钟不查,过了再查
        clock += RemoteKnowledgeStore.COLD_START_MS - 1
        // 检查时间在发请求前就记下了
        assertTrue(File(file.path + ".checked").isFile)
        assertFalse(store(file).refreshOnColdStart())
        clock += 2
        server.enqueue(MockResponse().setResponseCode(304))
        assertTrue(store(file).refreshOnColdStart())
    }

    @Test fun signedInSendsTokenAndOtherAccountsDoNotReuseTheCopy() {
        var id: String? = "u1"
        val file = newFile()
        fun store() = RemoteKnowledgeStore(file, baseUrl = { server.url("/v1/huanger").toString() }, bundledRevision = 1, versionName = "0.7.3.7",
            now = { clock }, accountId = { id }, accessToken = { id?.let { "tok-$it" } })
        val s = store()
        server.enqueue(MockResponse().setBody(body(3)).setHeader("ETag", "\"k3\""))
        assertTrue(s.fetch())
        assertEquals("Bearer tok-u1", server.takeRequest().getHeader("Authorization"))
        assertEquals(3, s.current()!!.revision)
        // 换账号:上个账号拉的那份不用(用包里的),也不带它的 ETag
        id = "u2"
        assertNull(s.current())
        assertTrue(s.usable(none).isEmpty())
        server.enqueue(MockResponse().setResponseCode(304))
        assertFalse(s.fetch())
        server.takeRequest().let { assertNull(it.getHeader("If-None-Match")); assertEquals("Bearer tok-u2", it.getHeader("Authorization")) }
        server.enqueue(MockResponse().setBody(body(4)).setHeader("ETag", "\"k4\""))
        assertTrue(s.fetch())
        server.takeRequest()
        assertEquals(4, s.current()!!.revision)
        // 重启后仍记得是谁拉的
        assertEquals(4, store().current()!!.revision)
        id = "u1"
        assertNull(store().current())
        // 退出登录:不带登录头,也不用登录时拉的那份
        id = null
        assertNull(store().current())
        server.enqueue(MockResponse().setResponseCode(304))
        assertFalse(store().fetch())
        server.takeRequest().let { assertNull(it.getHeader("Authorization")); assertNull(it.getHeader("If-None-Match")) }
    }

    @Test fun refreshIfStaleThrottles() {
        val s = store(newFile())
        server.enqueue(MockResponse().setResponseCode(304))
        assertTrue(s.refreshIfStale())
        assertFalse(s.refreshIfStale())
        clock += PageRuleStore.MIN_REFRESH_MS
        server.enqueue(MockResponse().setResponseCode(304))
        assertTrue(s.refreshIfStale())
    }
}
