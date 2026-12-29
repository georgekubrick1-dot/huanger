package ai.xianhuang.agent.core.tool

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ResultCapTest {
    private fun obj(vararg p: Pair<String, Any>) = JsonObject(p.associate { (k, v) -> k to (if (v is String) JsonPrimitive(v) else v as kotlinx.serialization.json.JsonElement) })

    @Test fun shortResultUntouched() {
        val c = obj("ok" to JsonPrimitive(true), "text" to "短")
        assertSame(c, ResultCap.cap(c, ResultCap.Store()))
    }

    @Test fun longTextCutAndReadable() {
        val store = ResultCap.Store()
        val body = "字".repeat(30_000)
        val c = obj("ok" to JsonPrimitive(true), "title" to "页面", "text" to body)
        val capped = ResultCap.cap(c, store)
        assertTrue(capped.toString().length < ResultCap.MAX_CHARS + 600)
        assertEquals("页面", capped["title"]!!.jsonPrimitive.content)
        assertEquals(true, capped["truncated"]!!.jsonPrimitive.content.toBoolean())
        val id = capped["resultId"]!!.jsonPrimitive.content
        val page = ResultCap.page(store, id, 0, 100_000)!!
        assertEquals(c.toString(), page["text"]!!.jsonPrimitive.content)
    }

    /** 截短和 read_result 分页的切点落在 emoji 中间时退一格,不以半个代理结尾,整个留给下一页。 */
    @Test fun cutsAndPagesDoNotSplitAnEmoji() {
        val store = ResultCap.Store()
        val c = obj("ok" to JsonPrimitive(true), "text" to "🎉".repeat(10_000))
        val capped = ResultCap.cap(c, store)
        val shown = capped["text"]!!.jsonPrimitive.content.removeSuffix(" …[cut]")
        assertTrue(shown.isNotEmpty() && !shown.last().isHighSurrogate())
        val id = capped["resultId"]!!.jsonPrimitive.content
        val full = c.toString()
        // 读到第一个 🎉 的两个代理中间为止
        val mid = full.indexOf("🎉") + 1
        val page = ResultCap.page(store, id, 0, mid)!!
        assertEquals(full.substring(0, mid - 1), page["text"]!!.jsonPrimitive.content)
        assertEquals(mid - 1, page["nextOffset"]!!.jsonPrimitive.content.toInt())
    }

    @Test fun manyShortItemsBecomePreview() {
        val store = ResultCap.Store()
        val c = obj("ok" to JsonPrimitive(true), "items" to JsonArray(List(2_000) { JsonPrimitive("条目$it") }))
        val capped = ResultCap.cap(c, store)
        assertTrue(capped.toString().length < ResultCap.MAX_CHARS + 600)
        assertTrue("preview" in capped)
    }

    @Test fun screenResultsNeverCut() {
        val c = obj("ok" to JsonPrimitive(true), "screen" to "屏".repeat(20_000))
        assertSame(c, ResultCap.cap(c, ResultCap.Store()))
    }
}
