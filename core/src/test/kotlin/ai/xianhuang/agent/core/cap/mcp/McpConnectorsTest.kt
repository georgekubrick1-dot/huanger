package ai.xianhuang.agent.core.cap.mcp

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpConnectorsTest {
    private val bundled = McpConnectorCatalog.bundled()

    @Test fun bundledCatalogParsesAndEveryEntryIsValid() {
        assertTrue(bundled.connectors.size >= 98)
        val raw = McpConnectorCatalog::class.java.getResourceAsStream(McpConnectorCatalog.RESOURCE)!!.readBytes().toString(Charsets.UTF_8)
        val count = (kotlinx.serialization.json.Json.parseToJsonElement(raw) as kotlinx.serialization.json.JsonObject)["connectors"]!!
            .let { it as kotlinx.serialization.json.JsonArray }.size
        // 打包的那份一条都不能被丢:被丢说明数据写错了
        assertEquals(count, bundled.connectors.size)
        bundled.connectors.forEach { assertNull(it.id, it.problem()) }
        assertEquals(bundled.connectors.size, bundled.connectors.map { it.id }.toSet().size)
        assertEquals(bundled.connectors.size, bundled.connectors.map { it.url }.toSet().size)
        // 每个分类都有条目,每个条目的分类都登记过
        assertEquals(bundled.categories.toSet(), bundled.connectors.map { it.category }.toSet())
    }

    @Test fun keyConnectorsSayWhereTheKeyGoes() {
        val amap = bundled.byId("amap")!!
        assertEquals(McpConnectorAuth.Key, amap.auth)
        assertEquals(McpKeyPlacement.Query("key"), McpKeyPlacement.parse(amap.key!!.placement))
        assertEquals(McpKeyPlacement.Query("ak"), McpKeyPlacement.parse(bundled.byId("baidu-maps")!!.key!!.placement))
        bundled.connectors.filter { it.auth == McpConnectorAuth.Key }.forEach {
            assertTrue(it.id, it.key!!.helpUrl.startsWith("https://"))
            assertTrue(it.id, it.key!!.label.zh.isNotBlank() && it.key!!.label.en.isNotBlank())
        }
    }

    @Test fun preRegisteredClientsAreNotConnectable() {
        val gmail = bundled.byId("gmail")!!
        assertEquals(McpConnectorAuth.OAuthClient, gmail.auth)
        assertFalse(gmail.connectable)
        assertTrue(bundled.byId("notion")!!.connectable)
        // 收付款类不进一键
        listOf("stripe", "square", "paypal").forEach { assertFalse(it, bundled.byId(it)!!.oneTap) }
    }

    @Test fun badEntriesAreDroppedOneByOne() {
        val text = """
            {"schema":1,"revision":3,"categories":["a"],"futureField":1,"connectors":[
              {"id":"ok","name":"Ok","category":"a","url":"https://ok.example/mcp","auth":"none","source":"https://ok.example/docs"},
              {"id":"ok","name":"Dup","category":"a","url":"https://dup.example/mcp","auth":"none","source":"https://ok.example/docs"},
              {"id":"http","name":"Http","category":"a","url":"http://plain.example/mcp","auth":"none","source":"https://ok.example/docs"},
              {"id":"nokey","name":"NoKey","category":"a","url":"https://k.example/mcp","auth":"key","source":"https://ok.example/docs"},
              {"id":"badkey","name":"BadKey","category":"a","url":"https://k.example/mcp","auth":"key","key":{"placement":"cookie:x"},"source":"https://ok.example/docs"},
              {"id":"nosrc","name":"NoSrc","category":"a","url":"https://n.example/mcp","auth":"none","source":""},
              {"id":"userinfo","name":"U","category":"a","url":"https://u:p@u.example/mcp","auth":"none","source":"https://ok.example/docs"},
              {"id":"weird","name":"W","category":"b","url":"https://w.example/mcp","auth":"none","transport":"stdio","source":"https://ok.example/docs"}
            ]}
        """.trimIndent()
        val c = McpConnectorCatalog.parse(text)!!
        assertEquals(listOf("ok"), c.connectors.map { it.id })
        assertEquals("Ok", c.connectors.single().name)
        assertEquals(listOf("a"), c.categories)
    }

    @Test fun newerSchemaOrGarbageFallsBackToBundled() {
        assertNull(McpConnectorCatalog.parse("""{"schema":99,"connectors":[]}"""))
        assertNull(McpConnectorCatalog.parse("not json"))
        assertEquals(bundled, McpConnectorCatalog.newer(bundled, "not json"))
        assertEquals(bundled, McpConnectorCatalog.newer(bundled, null))
        val older = """{"schema":1,"revision":0,"connectors":[{"id":"x1","name":"X","category":"a","url":"https://x.example/mcp","auth":"none","source":"https://x.example"}]}"""
        assertEquals(bundled, McpConnectorCatalog.newer(bundled, older))
        val newer = older.replace("\"revision\":0", "\"revision\":${bundled.revision + 1}")
        assertEquals(listOf("x1"), McpConnectorCatalog.newer(bundled, newer).connectors.map { it.id })
    }

    @Test fun filterByCategoryAndQuery() {
        assertEquals(listOf("amap", "baidu-maps", "tencent-maps", "google-maps"), bundled.filter("maps", "").map { it.id })
        assertEquals(listOf("amap", "baidu-maps", "tencent-maps"), bundled.filter("maps", "", McpConnectorRegion.Cn).map { it.id })
        assertTrue(bundled.filter(null, "飞书").any { it.id == "feishu" })
        assertTrue(bundled.filter(null, "钉钉").any { it.id == "dingtalk-docs" })
        assertTrue(bundled.filter(null, "NOTION").any { it.id == "notion" })
        assertTrue(bundled.filter("maps", "notion").isEmpty())
    }

    /** 0.7.0.3「第三方 MCP」筛选:只出非官方的,官方的一个不混进来;不限提供方时两种都有。 */
    @Test fun filterByProvider() {
        val community = bundled.filter(null, "", provider = McpConnectorProvider.Community)
        assertTrue(community.isNotEmpty())
        assertTrue(community.all { it.isCommunity })
        assertTrue(bundled.filter(null, "", provider = McpConnectorProvider.Official).none { it.isCommunity })
        assertEquals(bundled.connectors.size, bundled.filter(null, "").size)
    }

    @Test fun keyPlacementApplies() {
        assertEquals("https://mcp.amap.com/mcp?key=k1" to emptyMap<String, String>(),
            McpKeyPlacement.Query("key").apply("https://mcp.amap.com/mcp", "k1"))
        // 已有同名参数时替换,不重复
        assertEquals("https://a.example/mcp?x=1&key=k2", McpKeyPlacement.Query("key").apply("https://a.example/mcp?x=1&key=old", "k2").first)
        assertEquals(mapOf("Authorization" to "Bearer t"), McpKeyPlacement.Bearer.apply("https://a.example/mcp", "t").second)
        assertEquals(mapOf("Authorization" to "t"), McpKeyPlacement.Header("Authorization").apply("https://a.example/mcp", "t").second)
        assertNull(McpKeyPlacement.parse("header:bad name"))
        assertNull(McpKeyPlacement.parse("query:"))
        listOf("bearer", "header:X-Api-Key", "query:ak").forEach { assertEquals(it, McpKeyPlacement.parse(it)!!.encode()) }
    }

    @Test fun authServerMetadataUrlsInsertThePath() {
        val oauth = McpOAuth(okhttp3.OkHttpClient())
        assertEquals(
            listOf(
                "https://access.stripe.com/.well-known/oauth-authorization-server/mcp",
                "https://access.stripe.com/.well-known/openid-configuration/mcp",
                "https://access.stripe.com/mcp/.well-known/openid-configuration",
                "https://access.stripe.com/mcp/.well-known/oauth-authorization-server",
                "https://access.stripe.com/.well-known/oauth-authorization-server",
            ),
            oauth.authServerMetadataUrls("https://access.stripe.com/mcp".toHttpUrl()).map { it.toString() },
        )
        assertEquals(
            listOf("https://mcp.notion.com/.well-known/oauth-authorization-server", "https://mcp.notion.com/.well-known/openid-configuration"),
            oauth.authServerMetadataUrls("https://mcp.notion.com".toHttpUrl()).map { it.toString() },
        )
        assertNotNull(oauth)
    }

    /** 0.7.0.2 目录:场景分类不超过 10 个、每条都有地区,国内官方服务都在,只有收付款类隐藏。 */
    @Test fun sceneCategoriesRegionsAndDomesticEntries() {
        val bundled = McpConnectorCatalog.bundled()
        assertEquals(4, bundled.schema)
        assertTrue(bundled.revision >= 6)
        assertTrue(bundled.categories.size <= 10)
        assertEquals(listOf("life", "travel", "office", "docs", "search", "finance", "dev", "design", "maps"), bundled.categories)
        bundled.connectors.forEach { assertNull(it.id, it.problem()) }
        val cn = bundled.filter(null, "", McpConnectorRegion.Cn).map { it.id }.toSet()
        listOf("didi", "tuniu-hotel", "luckin", "mcdonalds", "tencent-meeting", "weiyun", "jinshuju", "wenjuan", "pixso", "modao",
            "lexiang", "h3yun", "metaso", "baidu-ai-search", "zhipu-search", "zhipu-reader", "tianyancha", "qcc-company", "aihot",
            "longbridge", "xuangubao", "kling", "hyper3d", "yunxiao", "feishu", "amap",
            "dingtalk-docs", "dingtalk-sheets", "dingtalk-notable", "dingtalk-todo", "dingtalk-calendar", "dingtalk-bot",
            "wecom", "yuanbao-search").forEach { assertTrue(it, it in cn) }
        assertTrue(bundled.filter(null, "", McpConnectorRegion.Intl).none { it.id in cn })
        // 用户已定:国内能动钱的照收进一键,只有 Stripe/Square/PayPal 隐藏
        assertEquals(setOf("stripe", "square", "paypal"), bundled.connectors.filter { !it.oneTap }.map { it.id }.toSet())
        listOf("longbridge", "qcc-company", "didi", "luckin").forEach { assertTrue(it, bundled.byId(it)!!.oneTap) }
        assertTrue(bundled.byId("longbridge")!!.trading)
        assertTrue(bundled.byId("futu")!!.trading)
        assertEquals(2, bundled.connectors.count { it.trading })
        // 腾讯会议:Token 放自定义头,另带官方要求的版本头
        val meeting = bundled.byId("tencent-meeting")!!
        assertEquals(McpKeyPlacement.Header("X-Tencent-Meeting-Token"), McpKeyPlacement.parse(meeting.key!!.placement))
        assertEquals(mapOf("X-Skill-Version" to "v1.0.11"), meeting.headers)
        assertEquals(McpKeyPlacement.Query("key"), McpKeyPlacement.parse(bundled.byId("didi")!!.key!!.placement))
        assertEquals(McpKeyPlacement.Header("API-Key"), McpKeyPlacement.parse(bundled.byId("wenjuan")!!.key!!.placement))
        // 需预注册 client 的照旧灰显
        assertTrue(!bundled.byId("wps-docs")!!.connectable)
    }

    @Test fun fixedHeadersMayNotCarryAuthorization() {
        val bad = McpConnector(id = "h1", name = "H", category = "a", url = "https://h.example/mcp", auth = McpConnectorAuth.None,
            source = "https://h.example", headers = mapOf("Authorization" to "Bearer x"))
        assertEquals("bad header", bad.problem())
    }
}
