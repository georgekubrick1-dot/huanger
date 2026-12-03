package ai.xianhuang.agent.routebook

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class SharedRouteStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private var now = 1_000_000L
    private val asked = mutableListOf<List<String>>()
    private var offline = false

    private fun body(vararg books: Pair<String, String>) = Json.parseToJsonElement(
        books.joinToString(",", """{"books":[""", "]}") { (id, pkg) ->
            """{"id":"$id","task":"在{1}里做$id","slots":1,"packages":["$pkg"],"appVersions":{},"steps":["打开"],"contributors":2,"successRate":0.5,"status":"active"}"""
        }) as JsonObject

    private fun store(file: File = File(tmp.root, "shared.json"), max: Int = SharedRouteStore.MAX_BOOKS, reply: (List<String>) -> JsonObject = { p -> body(*p.map { "book-$it" to it }.toTypedArray()) }) =
        SharedRouteStore(file, fetch = { p -> asked += p; if (offline) throw IOException("offline") else reply(p) }, clock = { now }, max = max)

    @Test fun fetchesOnceWithinTtl() = runTest {
        val s = store()
        assertEquals(listOf("book-com.a"), s.books(listOf("com.a")).map { it.id })
        now += SharedRouteStore.TTL_MS - 1
        assertEquals(listOf("book-com.a"), s.books(listOf("com.a")).map { it.id })
        assertEquals(1, asked.size)
        // 只去取过期或没取过的包名
        s.books(listOf("com.a", "com.b"))
        assertEquals(listOf("com.b"), asked.last())
        now += 2
        s.books(listOf("com.a"))
        assertEquals(listOf("com.a"), asked.last())
        assertEquals(3, asked.size)
    }

    @Test fun emptyResultIsRefetchedSooner() = runTest {
        // 真机:分享前取过一次(空),刚分享的路书 6 小时内都取不到
        var has = false
        val s = store { p -> if (has) body(*p.map { "book-$it" to it }.toTypedArray()) else body() }
        assertTrue(s.books(listOf("com.a")).isEmpty())
        has = true
        now += SharedRouteStore.EMPTY_TTL_MS - 1
        assertTrue(s.books(listOf("com.a")).isEmpty())
        assertEquals(1, asked.size)
        now += 2
        assertEquals(listOf("book-com.a"), s.books(listOf("com.a")).map { it.id })
        assertEquals(2, asked.size)
    }

    @Test fun offlineUsesOldCacheAcrossInstances() = runTest {
        val file = File(tmp.root, "c/shared.json")
        store(file).books(listOf("com.a"))
        now += SharedRouteStore.TTL_MS * 10
        offline = true
        // 新实例(进程重启)、没网、缓存过期:照样给旧的
        assertEquals(listOf("book-com.a"), store(file).books(listOf("com.a")).map { it.id })
        // 从没取到过的包名:空
        assertTrue(store(file).books(listOf("com.z")).isEmpty())
    }

    @Test fun keepsAtMostMaxBooks() = runTest {
        val file = File(tmp.root, "m.json")
        val s = store(file, max = 2)
        s.books(listOf("com.a")); now += 1
        s.books(listOf("com.b")); now += 1
        s.books(listOf("com.c"))
        // 最早取到的先丢
        assertTrue(s.books(listOf("com.a")).isEmpty())
        assertEquals(listOf("book-com.b", "book-com.c"), s.books(listOf("com.b", "com.c")).map { it.id })
    }

    @Test fun emptyPackagesNoFetchAndCorruptCacheIgnored() = runTest {
        val file = File(tmp.root, "bad.json").apply { writeText("{not json") }
        val s = store(file)
        assertTrue(s.books(emptyList()).isEmpty())
        assertTrue(asked.isEmpty())
        assertEquals(listOf("book-com.a"), s.books(listOf("com.a")).map { it.id })
    }

    @Test fun outcomesAreReportedWithPath() = runTest {
        val sent = mutableListOf<String>()
        val r = Routebooks(tmp.root, fetch = null, upload = { id, path, _, _ -> sent += "$id/$path" })
        assertEquals(null, r.source)
        r.report("srv-1", "p2", false, 4)
        r.report("srv-old", null, true, 4)
        assertEquals(listOf("srv-1/p2", "srv-old/null"), sent)
        // 上报出错忽略
        Routebooks(tmp.root, fetch = null, upload = { _, _, _, _ -> throw IOException("down") }).report("srv-2", "p", true, 1)
    }

    /** 0.6.18 的缓存里按标签取的那几组(键以 \u0001 开头)读进来时丢掉;旧的本机标签文件启动时删掉。 */
    @Test fun oldLabelGroupsAndLabelFileAreDropped() = runTest {
        val f = File(tmp.root, "shared.json")
        f.writeText("""{"books":[],"packages":{"\u0001在{1}里查车票|com.a":{"at":$now,"ids":["x"]},"com.a":{"at":$now,"ids":[]}}}""")
        val s = store(f)
        s.books(listOf("com.a"))
        assertTrue("com.a 还在有效期内,不重取", asked.isEmpty())
        val labels = File(tmp.root, "routebook/labels.json").apply { parentFile.mkdirs(); writeText("{}") }
        Routebooks(tmp.root, fetch = null, upload = { _, _, _, _ -> })
        assertTrue(!labels.exists())
    }
}
