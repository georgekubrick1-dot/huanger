package ai.xianhuang.agent.settings

import ai.xianhuang.agent.core.eta.EtaTable
import ai.xianhuang.agent.core.eta.EtaTracker
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EtaStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()

    @After fun tearDown() = server.shutdown()

    /** 包里那张真表,换个修订号当下发的用。 */
    private val real = File("../core/src/main/resources/${EtaTable.RESOURCE}").readText()
    private val shipped = EtaTable.parse(real)!!.revision
    private fun table(revision: Int) = real.replaceFirst(Regex("\"revision\":\\s*$shipped"), "\"revision\":$revision")

    private var clock = 1_000_000L
    private val dir by lazy { tmp.newFolder("settings") }
    private fun store(version: String = "0.7.3.20", bundled: EtaTable? = EtaTable.parse(real)) = EtaStore(File(dir, "eta-table.json"), File(dir, "eta-device.json"),
        baseUrl = { server.url("/v1/huanger").toString() }, versionName = version, now = { clock }, bundled = { bundled })

    @Test fun newerTableIsUsedAndKept() {
        server.enqueue(MockResponse().setBody(table(shipped + 1)).setHeader("ETag", "\"e1\""))
        server.enqueue(MockResponse().setResponseCode(304))
        val s = store()
        assertEquals(shipped, s.table()!!.revision)
        assertTrue(s.fetch())
        assertEquals(shipped + 1, s.table()!!.revision)
        val first = server.takeRequest()
        assertEquals("/v1/huanger/eta-table?format=1", first.path)
        assertNull(first.getHeader("Authorization"))
        assertNull(first.getHeader("If-None-Match"))
        // 没变:304,接着用
        assertFalse(s.fetch())
        assertEquals("\"e1\"", server.takeRequest().getHeader("If-None-Match"))
        // 重启先用落盘的;升级后包里更新的那份盖过旧缓存,头一次不带上次的 ETag
        assertEquals(shipped + 1, store().table()!!.revision)
        assertEquals(shipped + 2, store(bundled = EtaTable.parse(table(shipped + 2))).table()!!.revision)
        server.enqueue(MockResponse().setResponseCode(204))
        assertFalse(store(version = "0.7.3.21").fetch())
        assertNull(server.takeRequest().getHeader("If-None-Match"))
    }

    /** 服务端还没有这个接口、回了读不懂的、太大的、断网:都接着用包里的,不出错。 */
    @Test fun anythingElseKeepsTheBundledTable() {
        val s = store()
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":"not found"}"""))
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setBody("<html>"))
        server.enqueue(MockResponse().setBody(table(shipped + 1).replaceFirst(Regex("\"format\":\\s*1"), "\"format\":2")))
        server.enqueue(MockResponse().setBody(Buffer().write(ByteArray(EtaTable.MAX_BYTES + 1) { ' '.code.toByte() })))
        repeat(5) { assertFalse(s.fetch()); assertEquals(shipped, s.table()!!.revision) }
        assertFalse(File(dir, "eta-table.json").exists())
        // 服务端的比包里旧:用包里的
        server.enqueue(MockResponse().setBody(table(shipped - 1)))
        s.fetch()
        assertEquals(shipped, s.table()!!.revision)
        // 落盘的坏了
        File(dir, "eta-table.json").writeText("{oops")
        assertEquals(shipped, store().table()!!.revision)
        // 一张表都没有:不显示估算
        assertNull(EtaStore(File(dir, "none.json"), File(dir, "d.json"), { "" }, bundled = { null }).tracker(0) {})
    }

    @Test fun whatThisPhoneLearnedSurvivesARestart() {
        val s = store()
        assertNotNull(s.tracker(clock) {})
        val before = s.device()
        assertEquals(0, before.count)
        repeat(5) { s.learn(s.table()!!, EtaTracker.Done("打开设置看看蓝牙开没开", null, 4, 400_000)) }
        val again = store().device()
        assertEquals(5, again.count)
        assertTrue("慢的手机,往慢里调", again.pace > 0.2)
        // 不留原话
        assertFalse("设置" in File(dir, "eta-device.json").readText())
        // 坏了从头学
        File(dir, "eta-device.json").writeText("not json")
        assertEquals(0, store().device().count)
    }

    @Test fun coldStartChecksAtMostEveryFiveMinutes() {
        server.enqueue(MockResponse().setResponseCode(404))
        val s = store()
        s.fetch()
        clock += 60_000
        assertFalse(store().refreshOnColdStart())
        assertFalse(s.refreshIfStale())
    }
}
