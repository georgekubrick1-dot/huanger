package ai.xianhuang.agent.settings

import ai.xianhuang.agent.core.cap.mcp.McpConnectorCatalog
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeUnit

/**
 * 连真实的公开端点握手(initialize + tools/list),走和 App 一样的 [McpServerStore] 路径。要联网,默认不跑:
 * `HUANGER_MCP_LIVE=1 ./gradlew …`;Key 类端点另给环境变量
 * `HUANGER_AMAP_KEY`(没有就跳过)。
 */
class McpConnectorLiveTest {
    @get:Rule val tmp = TemporaryFolder()

    private class PlainCipher : KeyCipher {
        override fun encrypt(plain: ByteArray) = plain
        override fun decrypt(data: ByteArray) = data
    }

    private val live = System.getProperty("mcp.live") == "1" || System.getenv("HUANGER_MCP_LIVE") == "1"
    private val catalog = McpConnectorCatalog.bundled()
    private fun store() = McpServerStore(tmp.root, PlainCipher(),
        OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS).build())

    private fun handshake(id: String, key: String? = null): Int = runBlocking {
        val s = store()
        val cfg = s.addConnector(catalog.byId(id)!!, key).getOrThrow()
        val result = s.test(cfg).getOrThrow()
        println("LIVE $id server=${result.serverName} tools=${result.tools.size} ${result.tools.take(5)}")
        s.removeConnector(id)
        assertTrue(s.servers.value.isEmpty())
        result.tools.size
    }

    @Test fun deepwiki() { assumeTrue(live); assertTrue(handshake("deepwiki") > 0) }
    @Test fun context7() { assumeTrue(live); assertTrue(handshake("context7") > 0) }
    @Test fun microsoftLearn() { assumeTrue(live); assertTrue(handshake("microsoft-learn") > 0) }

    @Test fun amapWithKey() {
        assumeTrue(live)
        val key = System.getenv("HUANGER_AMAP_KEY")
        assumeTrue("HUANGER_AMAP_KEY not set", !key.isNullOrBlank())
        assertTrue(handshake("amap", key) > 0)
    }

    /**
     * 目录官方服务的真实 tools/call:按 App 任务开头的同一条路径([McpServerStore.connections])装工具,
     * 经工具派发器调用,确认不再被 payment_auth_required 拦下、拿到服务端的真实结果。
     */
    private fun realCall(id: String, key: String?, tool: String, args: String, mustSucceed: Boolean = true): String = runBlocking {
        val s = store()
        s.addConnector(catalog.byId(id)!!, key).getOrThrow()
        val c = s.connections(budgetMs = 60_000)
        try {
            assertTrue(c.failures.toString(), c.failures.isEmpty())
            val conn = c.connections.single()
            assertEquals("$id", conn.official?.catalogId)
            // 和任务里一样经执行入口(守卫、记录)派发,不自己造 ActionPass
            val r = ai.xianhuang.agent.core.cap.mcp.executeMcpFixture(c.connections, args, tool)
            val text = r.content.toString()
            println("LIVE call $id/$tool -> ${text.take(400)}")
            assertFalse(text, text.contains("payment_auth_required"))
            assertTrue(text, text.contains("<untrusted>")) // 结果来自服务端,没被本地拦下
            if (mustSucceed) assertEquals(text, kotlinx.serialization.json.JsonPrimitive(true), r.content["ok"])
            text
        } finally {
            c.close()
            s.removeConnector(id)
        }
    }

    @Test fun deepwikiToolsCall() {
        assumeTrue(live)
        realCall("deepwiki", null, "read_wiki_structure", """{"repoName":"modelcontextprotocol/modelcontextprotocol"}""")
    }

    @Test fun amapToolsCall() {
        assumeTrue(live)
        val key = System.getenv("HUANGER_AMAP_KEY")
        assumeTrue("HUANGER_AMAP_KEY not set", !key.isNullOrBlank())
        // 高德要「Web 服务」类 Key;只有 Android SDK Key 时服务端回 USERKEY_PLAT_NOMATCH,
        // 这里只要求调用真的派发到了高德(不被 payment_auth_required 拦),成功与否看 Key 类型
        val text = realCall("amap", key, "maps_weather", """{"city":"北京"}""", mustSucceed = false)
        assertFalse("key leaked", text.contains(key!!))
    }

    /** OAuth(DCR)端点:不带令牌时能发现授权服务器并动态注册出 client(登录本身要人在浏览器里点)。 */
    @Test fun oauthDiscoveryAndRegistration() = runBlocking {
        assumeTrue(live)
        val oauth = ai.xianhuang.agent.core.cap.mcp.McpOAuth(OkHttpClient())
        for (id in listOf("notion", "linear", "feishu", "dida365")) {
            val url = catalog.byId(id)!!.url.toHttpUrl()
            val server = oauth.discover(url)
            val reg = oauth.register(server, "http://127.0.0.1:43210/callback")
            println("LIVE oauth $id auth=${server.authorizationEndpoint.host} client=${reg.clientId.take(6)}…")
            assertTrue(reg.clientId.isNotBlank())
        }
    }

    /** 国内 OAuth(DCR)条目:发现授权服务器并真实动态注册(走 App 的 McpOAuth),不登录。 */
    @Test fun domesticOauthDiscoveryAndRegistration() = runBlocking {
        assumeTrue(live)
        val oauth = ai.xianhuang.agent.core.cap.mcp.McpOAuth(OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build())
        val failed = mutableListOf<String>()
        val ids = catalog.connectors.filter { it.region == ai.xianhuang.agent.core.cap.mcp.McpConnectorRegion.Cn &&
            it.auth == ai.xianhuang.agent.core.cap.mcp.McpConnectorAuth.OAuthDcr }.map { it.id }
        for (id in ids) {
            runCatching {
                val server = oauth.discover(catalog.byId(id)!!.url.toHttpUrl())
                val reg = oauth.register(server, "http://127.0.0.1:43210/callback")
                println("LIVE cn-oauth $id auth=${server.authorizationEndpoint.host} client=${reg.clientId.take(6)}…")
            }.onFailure { println("LIVE cn-oauth $id FAILED ${it.message}"); failed += id }
        }
        assertTrue("failed: $failed", failed.isEmpty())
    }

    /** 国内免登录或假 Key 也能握手的:initialize + tools/list 走 App 同一路径。 */
    @Test fun domesticHandshakes() {
        assumeTrue(live)
        assertTrue(handshake("aihot") > 0)
        // 这几家 initialize/tools/list 不校验 Key(调用工具时才校验)
        assertTrue(handshake("tencent-meeting", "not-a-real-token") > 0)
        assertTrue(handshake("wenjuan", "not-a-real-key") > 0)
        assertTrue(handshake("variflight", "not-a-real-key") > 0)
    }

    /** 免 Key 的国内服务实调一个只读工具。 */
    @Test fun aihotToolsCall() {
        assumeTrue(live)
        realCall("aihot", null, "aihot_get_hot_topics", "{}")
    }

    /** 百炼联网搜索:有 Key 时实调(HUANGER_BAILIAN_KEY)。 */
    @Test fun bailianSearchToolsCall() {
        assumeTrue(live)
        val key = System.getenv("HUANGER_BAILIAN_KEY")
        assumeTrue(!key.isNullOrBlank())
        val text = realCall("bailian-web-search", key, "bailian_web_search", """{"query":"杭州 今天 天气","count":3}""")
        assertFalse("key leaked", text.contains(key!!))
    }

    /**
     * 0.7.0.2 新增连接器实网核实:
     * - 企业微信(wecom)、腾讯元宝搜索(yuanbao-search)、Google 地图、Google 开发者文档、Shopify:真实握手 + tools/list;
     * - 钉钉(dingtalk-docs):走同一路径模板解析,不填真实 Key 时服务端真实返回 initialize 200 并在 tools/list 拒绝假实例;
     * - 第三方社区 n8n-mcp:真实请求返回 401 Bearer 鉴权提示,且 Store 连接绝不签发官方豁免凭据。
     */
    @Test fun rev6NewConnectorsLiveEndpoints() = runBlocking {
        assumeTrue(live)
        val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()

        // 1. 企业微信:解析粘贴地址 -> initialize + tools/list 真实返回工具列表,假 Key 被探测拦下
        val wecom = catalog.byId("wecom")!!
        val parsedWecom = ai.xianhuang.agent.core.cap.mcp.McpConnectFlow.parsePastedUrl(
            wecom,
            "https://qyapi.weixin.qq.com/mcp/v2/bot/doc?apikey=dummy_test_key_12345",
        ) as ai.xianhuang.agent.core.cap.mcp.McpConnectFlow.PasteUrlResult.Ok
        val s = store()
        val wecomKey = parsedWecom.values.getValue("key")
        val wecomPrepared = s.prepareConnector(wecom, wecomKey, mapOf("capability" to parsedWecom.values.getValue("capability"))).getOrThrow()
        val wecomTest = s.test(wecomPrepared, tokenOverride = wecomKey, recordHealth = false)
        println("LIVE wecom probe result=${wecomTest.exceptionOrNull()?.message}")
        assertTrue(wecomTest.isFailure)
        assertTrue(wecomTest.exceptionOrNull()!!.message!!.contains("850001"))

        // 2. 腾讯元宝搜索:initialize + tools/list 真实返回 SearchPro,假 Key 被探测拦下
        val yuanbao = catalog.byId("yuanbao-search")!!
        val ybKey = "dummy_wsa_key_1234567890"
        val ybPrepared = s.prepareConnector(yuanbao, ybKey).getOrThrow()
        val ybTest = s.test(ybPrepared, tokenOverride = ybKey, recordHealth = false)
        println("LIVE yuanbao-search probe result=${ybTest.exceptionOrNull()?.message}")
        assertTrue(ybTest.isFailure)
        assertTrue(ybTest.exceptionOrNull()!!.message!!.contains("UnauthorizedOperation", ignoreCase = true))

        // 3. 钉钉:真实网关握手返回「未找到MCP实例」,不填任何真实 Key
        val dt = catalog.byId("dingtalk-docs")!!
        val parsedDt = ai.xianhuang.agent.core.cap.mcp.McpConnectFlow.parsePastedUrl(
            dt,
            "https://mcp-gw.dingtalk.com/server/probe_nonexistent?key=probe_dummy_key",
        ) as ai.xianhuang.agent.core.cap.mcp.McpConnectFlow.PasteUrlResult.Ok
        val dtKey = parsedDt.values.getValue("key")
        val dtPrepared = s.prepareConnector(dt, dtKey, mapOf("doc_server" to parsedDt.values.getValue("doc_server"))).getOrThrow()
        val dtTest = s.test(dtPrepared, tokenOverride = dtKey, recordHealth = false)
        println("LIVE dingtalk-docs result=${dtTest.exceptionOrNull()?.message}")
        assertTrue(dtTest.isFailure)
        assertTrue(dtTest.exceptionOrNull()!!.message!!.contains("未找到MCP实例"))

        // 4. Google Maps & Google Developer Knowledge:真实握手并列出工具,假 Key 被探测拦下
        val gDummyKey = "AIzaSyDummyKeyForProbeCheck000000000000"
        for (gid in listOf("google-maps", "google-dev-docs")) {
            val gc = catalog.byId(gid)!!
            val gPrepared = s.prepareConnector(gc, gDummyKey).getOrThrow()
            val gTest = s.test(gPrepared, tokenOverride = gDummyKey, recordHealth = false)
            println("LIVE $gid probe result=${gTest.exceptionOrNull()?.message}")
            assertTrue("$gid expected probe failure with dummy key", gTest.isFailure)
        }

        // 5. Shopify:真实 initialize + tools/list 返回工具(status=soon 因无 RFC 7591 registration_endpoint)
        val shopifyCfg = McpServerConfig(
            id = "shopify-live-check",
            name = "Shopify",
            url = catalog.byId("shopify")!!.url,
            transport = "streamable-http",
            auth = "none",
        )
        val shopifyRes = s.test(shopifyCfg, recordHealth = false).getOrThrow()
        println("LIVE shopify server=${shopifyRes.serverName} tools=${shopifyRes.tools.size}")
        assertTrue(shopifyRes.tools.isNotEmpty())

        // 6. 第三方开源 n8n-mcp:真实端点要求 Bearer Key 返回 HTTP 401,且 Store 绝不签发官方豁免
        val n8n = catalog.byId("n8n-mcp")!!
        val n8nKey = "nmcp_dummy0123456789abcdef"
        val n8nPrepared = s.prepareConnector(n8n, n8nKey).getOrThrow()
        val n8nTest = s.test(n8nPrepared, tokenOverride = n8nKey, recordHealth = false)
        println("LIVE n8n-mcp dummy key result=${n8nTest.exceptionOrNull()?.message}")
        assertTrue(n8nTest.isFailure)
        assertTrue(n8nTest.exceptionOrNull()!!.message!!.contains("401"))
        assertEquals(null, catalog.officialBinding("n8n-mcp", n8n.url))
        assertEquals(null, s.officialBinding(n8nPrepared))
    }
}
