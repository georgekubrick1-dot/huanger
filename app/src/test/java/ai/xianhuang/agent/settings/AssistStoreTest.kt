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

    @Test fun etagFromOlderAppVersionIsNotSent() {
        val file = tmp.newFile("assist.json").also { it.delete() }
        java.io.File(file.path + ".etag").writeText("\"old\"\n0.7.2.5")
        server.enqueue(MockResponse().setResponseCode(304))
        store(file, version = "0.7.2.6").fetch()
        assertNull(server.takeRequest().getHeader("If-None-Match"))
    }
}
