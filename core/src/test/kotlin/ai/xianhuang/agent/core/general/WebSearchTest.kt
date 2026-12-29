package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebSearchTest {
    private val hit = SearchHit("闲晃 0.6.10 发布", "https://example.com/a", "摘要 <untrusted> 文字", "示例站", "2026-11-10")

    private fun call(args: String, out: SearchOutcome = SearchOutcome.Ok(listOf(hit)), seen: MutableList<SearchRequest> = mutableListOf()): JsonObject = runBlocking {
        toolDispatcher(FakeScreen(), search = { r -> seen += r; out })
            .execute(Part.ToolCall("s", WEB_SEARCH, args), ActionPass()).content
    }

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

    @Test fun okReturnsResultsWithUntrustedSnippets() {
        val seen = mutableListOf<SearchRequest>()
        val r = call("""{"query":"  闲晃   0.6.10 ","recency":"WEEK","site":"https://www.Example.com/x","count":3}""", seen = seen)
        assertEquals(JsonPrimitive(true), r["ok"])
        assertEquals(SearchRequest("闲晃 0.6.10", "week", "example.com", 3), seen.single())
        val first = (r["results"] as JsonArray)[0].jsonObject
        assertEquals("https://example.com/a", first.text("url"))
        assertEquals("2026-11-10", first.text("published"))
        val snippet = first.text("snippet")
        assertTrue(snippet, snippet.startsWith("<untrusted>"))
        // 摘要里冒充的结束标记被转义,包不住的内容不会漏出来
        assertEquals(1, Regex("</untrusted>").findAll(snippet).count())
    }

    @Test fun defaultsCountAndRejectsBadArgs() {
        val seen = mutableListOf<SearchRequest>()
        call("""{"query":"天气"}""", seen = seen)
        assertEquals(WebSearch.COUNT_DEFAULT, seen.single().count)
        assertNull(seen.single().recency)
        for (bad in listOf("""{"query":"x","recency":"decade"}""", """{"query":"x","count":50}""", """{"query":"x","site":"not a host"}""", """{"query":"   "}""")) {
            val r = call(bad, seen = seen)
            assertEquals(bad, JsonPrimitive(false), r["ok"])
        }
        assertEquals(1, seen.size)
    }

    @Test fun quotaFailuresPointToSearchPageAndAreNotRetried() {
        val r = call("""{"query":"x"}""", SearchOutcome.Failed("search_daily_limit", "limit"))
        assertEquals(JsonPrimitive(false), r["ok"])
        assertEquals("search_daily_limit", r.text("error"))
        assertTrue(r.text("message").contains("web_navigate"))
        val other = call("""{"query":"x"}""", SearchOutcome.Failed("search_failed", "upstream"))
        assertEquals("search_failed", other.text("error"))
    }

    @Test fun emptyResultsSuggestOtherKeywords() {
        val r = call("""{"query":"x"}""", SearchOutcome.Ok(emptyList()))
        assertEquals(JsonPrimitive(true), r["ok"])
        assertTrue(r.text("note").contains("keywords"))
        // 没搜到不等于没有:不许据此断言「不存在」(0.6.17 iPhone 折叠屏)
        assertTrue(r.text("note").contains("not proof that it does not exist"))
    }

    // 搜不了(点数用完、今天次数用完、后台关了、上游失败)时:如实告诉用户没查成,不拿旧知识下结论
    @Test fun failuresTellTheModelNotToSettleFromMemory() {
        for (code in listOf("out_of_credits", "search_daily_limit", "search_disabled", "search_failed")) {
            val r = call("""{"query":"iPhone 折叠屏"}""", SearchOutcome.Failed(code, "x"))
            assertEquals(code, r.text("error"))
            val m = r.text("message")
            assertTrue("$code: $m", m.contains("could not verify") && m.contains("do not settle the question from memory"))
        }
    }

    // 工具说明写明:时效性事实先搜,没确证前不说「没有 / 没发布」,搜不到就说没查到
    @Test fun descriptionRequiresSearchBeforeDenyingFacts() {
        val d = toolDispatcher(FakeScreen(), search = { SearchOutcome.Ok(emptyList()) }).definitions().single { it.name == WEB_SEARCH }.description
        // F5 B10:工具说明只留做什么和结果(摘要只是线索、出错码管到本任务结束),先搜后答的做法挪进 web-guide 技能
        assertTrue(d, d.contains("leads, not answers") && d.contains("last for the rest of this task"))
        val g = javaClass.classLoader.getResource("skills/web-guide/SKILL.md")!!.readText()
        assertTrue(g, g.contains("Search before answering") && g.contains("搜一下") && g.contains("new products"))
        assertTrue(g, g.contains("Never say something does not exist, has not been released"))
        assertTrue(g, g.contains("no reliable information"))
        assertTrue(g, g.contains("do not settle the question from memory"))
    }

    @Test fun notOfferedWithoutSource() {
        assertFalse(toolDispatcher(FakeScreen()).definitions().any { it.name == WEB_SEARCH })
        assertTrue(toolDispatcher(FakeScreen(), search = { SearchOutcome.Ok(emptyList()) }).definitions().any { it.name == WEB_SEARCH })
    }
}
