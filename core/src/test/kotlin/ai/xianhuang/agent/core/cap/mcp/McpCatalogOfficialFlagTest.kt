package ai.xianhuang.agent.core.cap.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 目录条目的 `official`(App / 服务官方自己出的 MCP):可选、缺省 false;商店包按它筛([McpConnectorCatalog.officialOnly])。 */
class McpCatalogOfficialFlagTest {
    private fun entry(id: String, official: String?, category: String = "效率") = """
        {"id":"$id","name":"$id","category":"$category","url":"https://mcp.$id.example.com/mcp","source":"https://$id.example.com/docs",
         "auth":{"methods":[{"type":"none"}]}${official?.let { ",\"official\":$it" } ?: ""},"someFutureField":{"x":1}}
    """.trimIndent()

    private val text = """{"schema":3,"revision":8,"unknownTopLevel":true,"connectors":[${entry("aaa", "true")},${entry("bbb", "false", "开发")},${entry("ccc", null, "开发")}]}"""

    @Test fun parsesOfficialAndIgnoresUnknownFields() {
        val c = McpConnectorCatalog.parse(text)!!
        assertEquals(listOf("aaa", "bbb", "ccc"), c.connectors.map { it.id })
        assertTrue(c.byId("aaa")!!.official)
        assertFalse(c.byId("bbb")!!.official)
        assertFalse("missing means false", c.byId("ccc")!!.official)
    }

    @Test fun officialOnlyKeepsOfficialEntriesAndTheirCategories() {
        val c = McpConnectorCatalog.parse(text)!!.officialOnly()
        assertEquals(listOf("aaa"), c.connectors.map { it.id })
        assertEquals(listOf("效率"), c.categories)
        assertEquals(8, c.revision)
    }
}
