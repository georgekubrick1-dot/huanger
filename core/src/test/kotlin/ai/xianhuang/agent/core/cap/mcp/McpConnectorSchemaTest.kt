package ai.xianhuang.agent.core.cap.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** schema 3:授权方式按优先级、字段由数据声明、端点模板;旧格式照读。 */
class McpConnectorSchemaTest {
    private val bundled = McpConnectorCatalog.bundled()

    @Test fun everyEntryDeclaresMethodsInPriorityOrder() {
        bundled.connectors.forEach { c ->
            assertTrue(c.id, c.methods.isNotEmpty())
            // 拉端一定排在网页授权前面,并且后面跟着可降级的网页授权
            val types = c.methods.map { it.type }
            if (McpAuthType.App in types) {
                assertEquals(c.id, McpAuthType.App, types.first())
                assertTrue(c.id, McpAuthType.OAuth in types)
            }
        }
        val feishu = bundled.byId("feishu")!!
        assertEquals(listOf(McpAuthType.App, McpAuthType.OAuth), feishu.methods.map { it.type })
        assertEquals(listOf("com.ss.android.lark"), feishu.methods.first().packages)
        assertEquals(McpConnectorAuth.OAuthDcr, feishu.auth)
    }

    @Test fun keyMethodCarriesDeepLinkStepsAndFormat() {
        val metaso = bundled.byId("metaso")!!
        val m = metaso.methods.single()
        assertEquals(McpAuthType.Key, m.type)
        assertTrue(m.keyUrl.startsWith("https://metaso.cn/"))
        assertTrue(m.steps.size >= 2)
        val f = m.secretField!!
        assertEquals("format", f.check("not-a-key"))
        assertEquals("required", f.check("  "))
        assertNull(f.check("mk-ABCDEF0123456789abcd"))
        // 旧代码看到的 key 仍然对
        assertEquals("bearer", metaso.key!!.placement)
        bundled.connectors.filter { it.auth == McpConnectorAuth.Key }.forEach {
            val km = it.methods.first { m -> m.type == McpAuthType.Key }
            assertTrue(it.id, km.keyUrl.startsWith("https://"))
            assertTrue(it.id, km.steps.isNotEmpty())
        }
    }

    @Test fun legacySchemaTwoIsUpgraded() {
        val v2 = """{"schema":2,"revision":5,"categories":["a"],"connectors":[
            {"id":"k1","name":"K","category":"a","url":"https://k.example/mcp","auth":"key","key":{"placement":"query:ak","label":{"zh":"钥","en":"Key"},"helpUrl":"https://k.example/key"},"source":"https://k.example","region":"cn","trading":true},
            {"id":"o1","name":"O","category":"a","url":"https://o.example/mcp","auth":"oauth-client","source":"https://o.example"},
            {"id":"h1","name":"H","category":"a","url":"https://h.example/mcp","auth":"none","oneTap":false,"source":"https://h.example"},
            {"id":"x1","name":"X","category":"a","url":"https://x.example/mcp","auth":"carrier-pigeon","source":"https://x.example"}
        ]}"""
        val c = McpConnectorCatalog.parse(v2)!!
        assertEquals(listOf("k1", "o1", "h1"), c.connectors.map { it.id })
        val k = c.byId("k1")!!
        assertEquals(McpConnectorAuth.Key, k.auth)
        assertEquals(McpKeyPlacement.Query("ak"), McpKeyPlacement.parse(k.key!!.placement))
        assertTrue(k.trading)
        assertEquals(McpConnectorRegion.Cn, k.region)
        assertEquals(McpConnectorStatus.Soon, c.byId("o1")!!.status)
        assertFalse(c.byId("o1")!!.connectable)
        assertFalse(c.byId("h1")!!.oneTap)
    }

    @Test fun preRegisteredClientMakesOauthUsable() {
        val text = """{"schema":3,"revision":9,"connectors":[
            {"id":"p1","name":"P","category":"a","url":"https://p.example/mcp","source":"https://p.example",
             "auth":{"methods":[{"type":"oauth","dcr":false,"clientId":"abc"}]}},
            {"id":"p2","name":"P2","category":"a","url":"https://p2.example/mcp","source":"https://p.example",
             "auth":{"methods":[{"type":"oauth","dcr":false}]},"status":"soon"}
        ]}"""
        val c = McpConnectorCatalog.parse(text)!!
        assertTrue(c.byId("p1")!!.connectable)
        assertEquals(McpConnectorAuth.OAuthDcr, c.byId("p1")!!.auth)
        assertFalse(c.byId("p2")!!.connectable)
    }

    @Test fun endpointTemplateFillsFromFieldsAndKeepsBinding() {
        val text = """{"schema":3,"revision":9,"connectors":[
            {"id":"t1","name":"T","category":"a","url":"https://api.t.example/{site}/mcp","source":"https://t.example",
             "auth":{"methods":[{"type":"key","keyUrl":"https://t.example/keys","fields":[
               {"id":"site","type":"region","default":"cn","options":[{"value":"cn"},{"value":"sg"}]},
               {"id":"key","type":"secret","placement":"bearer"}]}]}},
            {"id":"t2","name":"T2","category":"a","url":"https://{host}.t.example/mcp","source":"https://t.example",
             "auth":{"methods":[{"type":"none","fields":[{"id":"host"}]}]}}
        ]}"""
        val c = McpConnectorCatalog.parse(text)!!
        assertEquals(listOf("t1"), c.connectors.map { it.id }) // host 里有模板的整条丢弃
        val t = c.byId("t1")!!
        assertEquals("https://api.t.example/sg/mcp", t.resolveUrl(mapOf("site" to "sg")))
        assertNull(t.resolveUrl(mapOf("site" to "../evil")))
        assertEquals("option", t.methods.single().fields.first().check("us"))
        assertNotNull(c.officialBinding("t1", "https://api.t.example/sg/mcp"))
        assertNull(c.officialBinding("t1", "https://api.t.example/sg/extra/mcp"))
        assertNull(c.officialBinding("t1", "https://evil.example/sg/mcp"))
    }

    @Test fun badMethodsAreRejected() {
        fun one(auth: String) = McpConnectorCatalog.parse(
            """{"schema":3,"connectors":[{"id":"b1","name":"B","category":"a","url":"https://b.example/mcp","source":"https://b.example","auth":$auth}]}""",
        )!!.connectors
        assertTrue(one("""{"methods":[]}""").isEmpty())
        assertTrue(one("""{"methods":[{"type":"key","fields":[]}]}""").isEmpty())
        assertTrue(one("""{"methods":[{"type":"app","packages":["not a package"]},{"type":"oauth"}]}""").isEmpty())
        assertTrue(one("""{"methods":[{"type":"oauth","fields":[{"id":"key","type":"secret","placement":"bearer"}]}]}""").isEmpty())
        assertTrue(one("""{"methods":[{"type":"key","fields":[{"id":"key","type":"secret","placement":"bearer","pattern":"(["}]}]}""").isEmpty())
        assertTrue(one("""{"methods":[{"type":"key","fields":[{"id":"key","type":"secret","placement":"bearer"}],"probe":{"tool":"bad tool!"}}]}""").isEmpty())
        assertTrue(one("""{"methods":[{"type":"oauth","probe":{"tool":"maps_weather"}}]}""").isEmpty())
        assertEquals(1, one("""{"methods":[{"type":"app","packages":["com.example.app"]},{"type":"oauth"}]}""").size)
    }

    @Test fun mapConnectorsDeclareLightweightKeyProbes() {
        for (id in listOf("amap", "baidu-maps", "tencent-maps")) {
            val probe = bundled.byId(id)!!.methods.first { it.type == McpAuthType.Key }.probe
            assertNotNull("$id missing probe", probe)
            assertTrue(id, probe!!.tool.isNotBlank())
            assertTrue(id, probe.rejectIfContains.isNotEmpty())
        }
    }

    @Test fun bundledCatalogCarriesOfficialIconUrlsAndRejectsNonHttpsIcon() {
        assertTrue(bundled.revision >= 6)
        val withIcons = bundled.connectors.filter { it.resolvedIconUrl != null }
        assertEquals(96, withIcons.size)
        assertEquals("https://api.example.com/v1/huanger/connectors/icons/feishu", bundled.byId("feishu")!!.resolvedIconUrl)
        assertEquals("https://api.example.com/v1/huanger/connectors/icons/dingtalk-docs", bundled.byId("dingtalk-docs")!!.resolvedIconUrl)
        assertNull(bundled.byId("yuandian-law")!!.resolvedIconUrl)
        val bad = McpConnectorCatalog.parse(
            """{"schema":4,"revision":6,"connectors":[{"id":"bad","name":"B","iconUrl":"http://plain.example/a.png","category":"dev","region":"cn","url":"https://b.example/mcp","source":"https://b.example","auth":{"methods":[{"type":"none"}]}}]}""",
        )!!
        assertTrue(bad.connectors.isEmpty())
    }

    @Test fun pasteUrlParsesDingTalkAndWeComFullUrlsAndRejectsMismatches() {
        val dt = bundled.byId("dingtalk-docs")!!
        assertTrue(McpConnectFlow.usesPasteUrl(dt))
        val okDt = McpConnectFlow.parsePastedUrl(dt, "  https://mcp-gw.dingtalk.com/server/srv_abc123?key=sec_789xyz  ")
        assertEquals(McpConnectFlow.PasteUrlResult.Ok(mapOf("doc_server" to "srv_abc123", "key" to "sec_789xyz")), okDt)
        assertEquals(
            "https://mcp-gw.dingtalk.com/server/srv_abc123",
            dt.resolveUrl((okDt as McpConnectFlow.PasteUrlResult.Ok).values),
        )
        assertEquals(McpConnectFlow.PasteUrlResult.Invalid("required"), McpConnectFlow.parsePastedUrl(dt, "   "))
        assertEquals(McpConnectFlow.PasteUrlResult.Invalid("format"), McpConnectFlow.parsePastedUrl(dt, "http://mcp-gw.dingtalk.com/server/srv_abc123?key=sec_789xyz"))
        assertEquals(McpConnectFlow.PasteUrlResult.Invalid("format"), McpConnectFlow.parsePastedUrl(dt, "https://evil.example.com/server/srv_abc123?key=sec_789xyz"))
        assertEquals(McpConnectFlow.PasteUrlResult.Invalid("format"), McpConnectFlow.parsePastedUrl(dt, "https://mcp-gw.dingtalk.com/other/srv_abc123?key=sec_789xyz"))
        assertEquals(McpConnectFlow.PasteUrlResult.Invalid("format"), McpConnectFlow.parsePastedUrl(dt, "https://mcp-gw.dingtalk.com/server/srv_abc123/extra?key=sec_789xyz"))
        assertEquals(McpConnectFlow.PasteUrlResult.Invalid("format"), McpConnectFlow.parsePastedUrl(dt, "https://mcp-gw.dingtalk.com/server/srv_abc123"))
        // 钉钉机器人消息不标可下单交易
        assertFalse(bundled.byId("dingtalk-bot")!!.trading)

        val wecom = bundled.byId("wecom")!!
        assertTrue(McpConnectFlow.usesPasteUrl(wecom))
        val okWecom = McpConnectFlow.parsePastedUrl(wecom, "https://qyapi.weixin.qq.com/mcp/v2/bot/todo?apikey=wk_secret_123456")
        assertEquals(McpConnectFlow.PasteUrlResult.Ok(mapOf("capability" to "todo", "key" to "wk_secret_123456")), okWecom)
        // 不在枚举里的能力路径段被拒绝
        assertEquals(
            McpConnectFlow.PasteUrlResult.Invalid("format"),
            McpConnectFlow.parsePastedUrl(wecom, "https://qyapi.weixin.qq.com/mcp/v2/bot/unknown?apikey=wk_secret_123456"),
        )
    }

    @Test fun communityProviderRequiresGitHubRepoAndStarsAndOnlyOneBundled() {
        val communities = bundled.connectors.filter { it.isCommunity }
        assertEquals(listOf("n8n-mcp", "china-rail-12306"), communities.map { it.id })
        // 12306 社区版:魔搭托管,服务 ID 填进路径、令牌走 Bearer,只查询不购票
        val rail = bundled.byId("china-rail-12306")!!
        assertEquals("https://github.com/Joooook/12306-mcp", rail.repo)
        assertEquals("12306", rail.upstreamAppName(true))
        assertEquals(null, rail.problem())
        assertFalse(rail.trading)
        assertEquals("https://mcp.api-inference.modelscope.net/abc123def/mcp", rail.resolveUrl(mapOf("server_id" to "abc123def")))
        val n8n = bundled.byId("n8n-mcp")!!
        assertEquals("https://github.com/czlonkowski/n8n-mcp", n8n.repo)
        assertTrue((n8n.stars ?: 0) > 20_000)
        assertEquals("n8n", n8n.upstreamAppName(true))
        assertEquals("n8n", n8n.upstreamAppName(false))
        assertTrue(n8n.description.zh.contains("第三方") && n8n.description.zh.contains("不承诺安全"))
        assertTrue(n8n.description.en.contains("Third-party") && n8n.description.en.contains("security not guaranteed"))

        val bad = McpConnectorCatalog.parse(
            """{"schema":4,"revision":6,"connectors":[
                {"id":"c1","name":"C1","category":"dev","url":"https://c1.example/mcp","source":"https://github.com/a/b","provider":"community","auth":{"methods":[{"type":"none"}]}},
                {"id":"c2","name":"C2","category":"dev","url":"https://c2.example/mcp","source":"https://github.com/a/b","provider":"community","repo":"https://gitlab.com/a/b","stars":100,"auth":{"methods":[{"type":"none"}]}}
            ]}""",
        )!!
        assertTrue(bad.connectors.isEmpty())
    }

    @Test fun oauthProtocolFailuresDoNotExposeRawErrorCodes() {
        assertEquals(
            McpConnectFlow.Failure.OAuthProtocol,
            McpConnectFlow.classify(McpOAuthException("oauth_registration_http_400"), McpAuthType.OAuth),
        )
        assertEquals(
            McpConnectFlow.Failure.Cancelled,
            McpConnectFlow.classify(McpOAuthException("oauth_denied_access_denied"), McpAuthType.OAuth),
        )
    }
}
