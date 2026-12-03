package ai.xianhuang.agent.settings

import ai.xianhuang.agent.core.cap.mcp.McpConnector
import ai.xianhuang.agent.core.cap.mcp.McpConnectorAuth
import ai.xianhuang.agent.core.cap.mcp.McpConnectorCatalog
import ai.xianhuang.agent.core.cap.mcp.McpConnectorKey
import ai.xianhuang.agent.core.cap.mcp.McpOAuthTokens
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 连接器目录 → [McpServerConfig] 的映射、去重、断开清理。 */
class McpConnectorStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private class ReverseCipher : KeyCipher {
        override fun encrypt(plain: ByteArray) = plain.reversedArray()
        override fun decrypt(data: ByteArray) = data.reversedArray()
    }

    private fun store() = McpServerStore(tmp.root, ReverseCipher(), OkHttpClient())
    private val catalog = McpConnectorCatalog.bundled()

    @Test fun eachAuthKindMapsToAConfig() {
        val dcr = McpServerStore.connectorConfig(catalog.byId("notion")!!)
        assertEquals("oauth", dcr.auth); assertEquals("connector-notion", dcr.id); assertEquals("notion", dcr.connectorId)
        assertEquals("https://mcp.notion.com/mcp", dcr.url); assertNull(dcr.keyPlacement)

        val key = McpServerStore.connectorConfig(catalog.byId("amap")!!)
        assertEquals("token", key.auth); assertEquals("query:key", key.keyPlacement)
        // Key 不进地址
        assertEquals("https://mcp.amap.com/mcp", key.url)

        val none = McpServerStore.connectorConfig(catalog.byId("deepwiki")!!)
        assertEquals("token", none.auth); assertNull(none.keyPlacement)
        assertEquals("streamable-http", none.transport)

        // 每一条可连的目录项都能通过存储的校验
        val s = store()
        catalog.connectors.filter { it.connectable }.forEach { assertNull(it.id, s.validate(McpServerStore.connectorConfig(it))) }
    }

    @Test fun preRegisteredClientIsRefusedAndKeyIsRequired() {
        val s = store()
        assertTrue(s.addConnector(catalog.byId("gmail")!!).isFailure)
        assertTrue(s.addConnector(catalog.byId("stripe")!!).isFailure) // 不进一键
        assertTrue(s.addConnector(catalog.byId("amap")!!).isFailure)
        assertTrue(s.addConnector(catalog.byId("amap")!!, " ").isFailure)
        assertTrue(s.servers.value.isEmpty())
    }

    @Test fun sameConnectorIsNeverAddedTwice() {
        val s = store()
        val first = s.addConnector(catalog.byId("notion")!!).getOrThrow()
        val again = s.addConnector(catalog.byId("notion")!!).getOrThrow()
        assertEquals(first.id, again.id)
        assertEquals(1, s.servers.value.size)
        // Key 类再连一次是换 Key,不是再加一条
        s.addConnector(catalog.byId("amap")!!, "0123456789abcdef0123456789abcd01").getOrThrow()
        s.addConnector(catalog.byId("amap")!!, "0123456789abcdef0123456789abcd02").getOrThrow()
        assertEquals(2, s.servers.value.size)
        assertEquals("0123456789abcdef0123456789abcd02", s.token("connector-amap"))
        assertEquals(setOf("notion", "amap"), s.connectorConfigs().keys)
        // 重开也认得
        assertEquals(setOf("notion", "amap"), store().connectorConfigs().keys)
    }

    @Test fun disconnectClearsConfigKeyAndOAuthTokens() {
        val s = store()
        s.addConnector(catalog.byId("amap")!!, "5ec2e7000000000000000000000000ff").getOrThrow()
        val notion = s.addConnector(catalog.byId("notion")!!).getOrThrow()
        s.setOAuthTokens(notion.id, McpOAuthTokens("at", "rt", null, "cid", null, "https://mcp.notion.com/token"))
        assertFalse(String(File(tmp.root, "mcp-server-secrets.bin").readBytes()).contains("5ec2e7000000000000000000000000ff"))

        s.removeConnector("amap"); s.removeConnector("notion")
        assertTrue(s.servers.value.isEmpty())
        assertNull(s.token("connector-amap"))
        assertNull(s.oauthTokens(notion.id))
        val reopened = store()
        assertTrue(reopened.servers.value.isEmpty()); assertNull(reopened.token("connector-amap"))
    }

    @Test fun keyFormatDeclaredByCatalogIsEnforced() {
        val s = store()
        assertEquals("key_format", s.addConnector(catalog.byId("amap")!!, "not-a-key").exceptionOrNull()?.message)
        assertTrue(s.servers.value.isEmpty())
    }

    /** 「连接应用」只列目录来的,「MCP 服务器」只列手动的;目录来的不能在那边改地址(改了就不是官方了)。 */
    @Test fun catalogAndManualListsAreSeparateAndCatalogUrlIsLocked() {
        val s = store()
        val app = s.addConnector(catalog.byId("deepwiki")!!).getOrThrow()
        val manual = s.add("Mine", "https://mine.example.com/mcp").getOrThrow()
        assertEquals(listOf(app.id), s.catalogServers().map { it.id })
        assertEquals(listOf(manual.id), s.manualServers().map { it.id })
        assertTrue(s.update(app.copy(url = "https://evil.example.com/mcp")).isFailure)
        assertTrue(s.update(manual.copy(source = McpServerConfig.SOURCE_CATALOG, connectorId = "deepwiki", url = app.url)).isFailure)
        assertEquals(app.url, s.servers.value.first { it.id == app.id }.url)
        assertNotNull(s.officialBinding(s.servers.value.first { it.id == app.id }))
        // 非地址的设置照常能改
        assertTrue(s.update(app.copy(enabled = false)).isSuccess)
        assertTrue(s.update(manual.copy(url = "https://mine2.example.com/mcp")).isSuccess)
    }

    /** Key 放查询参数:连接时拼进地址,请求头里不带 Authorization;失败消息里不出现 Key。 */
    @Test fun queryKeyIsAddedOnlyOnTheWire() = runBlocking {
        val server = MockWebServer().also { it.start() }
        try {
            server.enqueue(MockResponse().setResponseCode(500).setBody("boom"))
            val s = store()
            val local = McpConnector(
                id = "local-map", name = "Local", category = "maps", url = server.url("/mcp").toString(),
                auth = McpConnectorAuth.Key, key = McpConnectorKey("query:key"), source = "https://example.com",
            )
            // 本机 HTTP 只在测试里放开
            val cfg = McpServerStore.connectorConfig(local).copy(allowLocalHttp = true)
            s.add(cfg, "sk-12345").getOrThrow()
            val failure = s.test(cfg).exceptionOrNull()!!
            val req = server.takeRequest()
            assertEquals("sk-12345", req.requestUrl!!.queryParameter("key"))
            assertNull(req.getHeader("Authorization"))
            assertFalse(failure.message.orEmpty(), failure.message.orEmpty().contains("sk-12345"))
            assertFalse(s.servers.value.single().url.contains("sk-12345"))
        } finally { server.shutdown() }
    }

    @Test fun headerKeyIsSentVerbatim() = runBlocking {
        val server = MockWebServer().also { it.start() }
        try {
            server.enqueue(MockResponse().setResponseCode(401))
            val s = store()
            val cfg = McpServerConfig(id = "h", name = "H", url = server.url("/mcp").toString(), allowLocalHttp = true,
                connectorId = "h", keyPlacement = "header:Authorization")
            s.add(cfg, "raw-token").getOrThrow()
            s.test(cfg)
            assertEquals("raw-token", server.takeRequest().getHeader("Authorization"))
        } finally { server.shutdown() }
    }

    /** 目录一键连的配置记下来源,并且只有它能拿到官方豁免;手动的、改过地址的拿不到。 */
    @Test fun onlyUntouchedCatalogConfigsGetTheOfficialBinding() {
        val s = store()
        val cfg = s.addConnector(catalog.byId("deepwiki")!!).getOrThrow()
        assertEquals(McpServerConfig.SOURCE_CATALOG, cfg.source)
        assertEquals("deepwiki", cfg.connectorId)
        assertEquals(catalog.revision, cfg.catalogRevision)
        // 落盘后重新读出来来源还在
        val reloaded = McpServerStore(tmp.root, ReverseCipher(), OkHttpClient()).servers.value.single()
        assertEquals(McpServerConfig.SOURCE_CATALOG, reloaded.source)
        assertEquals("deepwiki", s.officialBinding(reloaded)!!.catalogId)

        // 手动添加同一个官方地址:没有豁免
        val manual = s.add("DeepWiki", "https://mcp.deepwiki.com/mcp").getOrThrow()
        assertEquals(McpServerConfig.SOURCE_MANUAL, manual.source)
        assertNull(s.officialBinding(manual))
        // 手动配置自称目录来源但没 connectorId,或伪造 connectorId 指向别的地址:都没有
        assertNull(s.officialBinding(manual.copy(source = McpServerConfig.SOURCE_CATALOG)))
        assertNull(s.officialBinding(cfg.copy(url = "https://evil.example.com/mcp")))
        assertNull(s.officialBinding(cfg.copy(url = "https://mcp.deepwiki.com/sse")))
        // 改过来源的目录条目也不行
        assertNull(s.officialBinding(cfg.copy(source = McpServerConfig.SOURCE_MANUAL)))
        // 旧版本存下的连接器配置(没有 source 字段)按手动处理
        assertEquals(McpServerConfig.SOURCE_MANUAL,
            kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
                .decodeFromString(McpServerConfig.serializer(), """{"name":"x","url":"https://mcp.deepwiki.com/mcp","connectorId":"deepwiki"}""").source)
    }

    /** 走 [McpServerStore.connections] 真正装出来的 McpConnection:目录的带豁免,手动的不带。 */
    @Test fun connectionsCarryTheBindingOnlyForCatalogSource() = runBlocking {
        val server = MockWebServer().also { it.start() }
        try {
            val init = """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"m","version":"1"}}}"""
            val list = """{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"t","description":"d","inputSchema":{"type":"object"}}]}}"""
            repeat(2) {
                server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(init))
                server.enqueue(MockResponse().setResponseCode(202))
                server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(list))
            }
            val s = store()
            // 本地 MockWebServer 是 http,目录只认 https 官方端点:所以这里只能证明不会误发豁免
            s.add(McpServerConfig(id = "m", name = "M", url = server.url("/mcp").toString(), allowLocalHttp = true,
                connectorId = "deepwiki", source = McpServerConfig.SOURCE_CATALOG)).getOrThrow()
            val c = s.connections()
            try {
                assertTrue(c.failures.toString(), c.failures.isEmpty())
                assertNull(c.connections.single().official)
            } finally { c.close() }
        } finally { server.shutdown() }
    }

    /**
     * g4b D2 / g4 BUG-4:网页授权中途放弃(协程取消、超时或用户拒绝)或授权后 MCP 握手失败时,
     * 连接应用列表不落盘、不留记录,更不会显示「已连接」;全部握手通过才写入配置、令牌和健康状态。
     */
    @Test fun oauthAbortedOrHandshakeFailedNeverPersistsOrShowsConnected() = runBlocking {
        val server = MockWebServer().also { it.start() }
        try {
            val s = store()
            val openedUrls = mutableListOf<String>()
            val completed = kotlinx.coroutines.CompletableDeferred<Unit>()

            // 1) 用户跳到浏览器后不登录直接退出页面(协程取消):store 必须完全为空
            val cancellingActions = ai.xianhuang.agent.ui.StoreConnectedAppsActions(
                context = null,
                store = s,
                oauthAuthorize = { _, openPrompt ->
                    openPrompt("https://dida365.com/oauth/authorize")
                    completed.complete(Unit)
                    kotlinx.coroutines.awaitCancellation()
                },
                onOpenPage = { openedUrls += it },
            )
            val realDida = catalog.byId("dida365")!!
            val job = launch(kotlinx.coroutines.Dispatchers.Default) {
                cancellingActions.connect(realDida, emptyMap(), reauthorize = false)
            }
            completed.await()
            assertEquals(listOf("https://dida365.com/oauth/authorize"), openedUrls)
            // 浏览器打开期间,列表里绝不能提前出现未授权的条目
            assertTrue("等待网页授权期间不应写入 store", s.servers.value.isEmpty())
            assertTrue(s.catalogServers().isEmpty())
            job.cancel()
            job.join()
            assertTrue("中途放弃退出后不应留下连接记录", s.servers.value.isEmpty())
            assertFalse(File(tmp.root, "mcp-servers.json").exists())
            assertNull(s.oauthTokens("connector-dida365"))

            // 2) 网页授权明确失败(超时 / 拒绝):同样不留记录
            val failingActions = ai.xianhuang.agent.ui.StoreConnectedAppsActions(
                context = null,
                store = s,
                oauthAuthorize = { _, _ -> Result.failure(ai.xianhuang.agent.core.cap.mcp.McpOAuthException("oauth_timeout")) },
                onOpenPage = {},
            )
            val failRes = failingActions.connect(realDida, emptyMap(), reauthorize = false)
            assertTrue(failRes.isFailure)
            assertTrue(s.servers.value.isEmpty())

            // 3) 即使历史遗留了一条缺令牌的目录配置,appRowState 也识别为 Reauthorize(而非 Unknown「已连接」)
            val orphanCfg = McpServerStore.connectorConfig(realDida)
            assertFalse(s.hasCredentials(orphanCfg, realDida))
            val orphanApp = ai.xianhuang.agent.ui.ConnectedApp(realDida, health = null, hasCredentials = s.hasCredentials(orphanCfg, realDida))
            assertEquals(ai.xianhuang.agent.ui.AppRowState.Reauthorize, ai.xianhuang.agent.ui.appRowState(orphanApp, busy = false))

            val orphanKeyConnector = catalog.byId("amap")!!
            val orphanKeyCfg = McpServerStore.connectorConfig(orphanKeyConnector)
            assertFalse(s.hasCredentials(orphanKeyCfg, orphanKeyConnector))
            val orphanKeyApp = ai.xianhuang.agent.ui.ConnectedApp(orphanKeyConnector, health = null, hasCredentials = false)
            assertEquals(ai.xianhuang.agent.ui.AppRowState.Failed, ai.xianhuang.agent.ui.appRowState(orphanKeyApp, busy = false))
        } finally {
            server.shutdown()
        }
    }

    /** OAuth 授权 + MCP 握手全部成功后才落盘,且重新授权中途放弃不会清掉原本有效的令牌。 */
    @Test fun oauthPersistsOnlyAfterHandshakeAndPreservesTokensOnAbortedReauth() = runBlocking {
        val server = MockWebServer().also { it.start() }
        try {
            val mcpUrl = server.url("/mcp").newBuilder().host("127.0.0.1").build().toString()
            val localOauthConnector = McpConnector(
                id = "local-oauth",
                name = "LocalOAuth",
                category = "office",
                url = "https://127.0.0.1:${server.port}/mcp",
                auth = McpConnectorAuth.OAuthDcr,
                source = "https://example.com",
            )
            // 用 http 127.0.0.1 验证 authorize 默认使用 /oauth/callback 且 persist=false 不落盘
            val s = store()
            val base = server.url("/").newBuilder().host("127.0.0.1").build().toString().trimEnd('/')
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
                .setBody("""{"resource":"$mcpUrl","authorization_servers":["$base"]}"""))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
                .setBody("""{"authorization_endpoint":"$base/authorize","token_endpoint":"$base/token","registration_endpoint":"$base/register"}"""))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
                .setBody("""{"client_id":"cid-feishu"}"""))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
                .setBody("""{"access_token":"at-good","refresh_token":"rt-good","expires_in":3600}"""))
            // 随后紧跟 MCP 握手(initialize + initialized + tools/list)
            val init = """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"dida","version":"1"}}}"""
            val list = """{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"list_tasks","description":"d","inputSchema":{"type":"object"}}]}}"""
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(init))
            server.enqueue(MockResponse().setResponseCode(202))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(list))

            val cfg = McpServerConfig(
                id = "connector-local-oauth",
                name = localOauthConnector.name,
                url = mcpUrl,
                allowLocalHttp = true,
                auth = "oauth",
                connectorId = "local-oauth",
                source = McpServerConfig.SOURCE_CATALOG,
            )
            var redirectSeen = ""
            val tokens = s.authorize(cfg, persist = false) { authUrl ->
                val parsed = okhttp3.HttpUrl.Companion.run { authUrl.toHttpUrlOrNull()!! }
                redirectSeen = parsed.queryParameter("redirect_uri")!!
                val state = parsed.queryParameter("state")!!
                Thread {
                    OkHttpClient().newCall(okhttp3.Request.Builder().url("$redirectSeen?code=c1&state=$state").build()).execute().close()
                }.start()
            }.getOrThrow()

            // 飞书 DCR 兼容:回调路径必须是 /oauth/callback,且 persist=false 时未提前写盘
            assertTrue(redirectSeen, redirectSeen.endsWith("/oauth/callback"))
            assertNull(s.oauthTokens(cfg.id))

            // 握手成功后才落盘
            val verified = s.test(cfg, oauthOverride = tokens, recordHealth = false).getOrThrow()
            assertEquals(listOf("list_tasks"), verified.tools)
            s.add(cfg).getOrThrow()
            s.setOAuthTokens(cfg.id, tokens)
            s.recordHealthy(cfg.id, verified.tools)

            assertEquals("at-good", s.oauthTokens(cfg.id)?.accessToken)
            assertEquals(true, s.health.value[cfg.id]?.ok)

            // 重新授权中途失败:原有的有效令牌不被清空
            val realDida = catalog.byId("dida365")!!
            val existingDida = s.addConnector(realDida).getOrThrow()
            s.setOAuthTokens(existingDida.id, tokens)
            val reauthFailActions = ai.xianhuang.agent.ui.StoreConnectedAppsActions(
                context = null,
                store = s,
                oauthAuthorize = { _, _ -> Result.failure(ai.xianhuang.agent.core.cap.mcp.McpOAuthException("oauth_timeout")) },
                onOpenPage = {},
            )
            assertTrue(reauthFailActions.connect(realDida, emptyMap(), reauthorize = true).isFailure)
            assertEquals("at-good", s.oauthTokens(existingDida.id)?.accessToken)
        } finally {
            server.shutdown()
        }
    }

    /**
     * g4b D3 / g4 BUG-2:高德、百度地图、腾讯地图在 `initialize` + `tools/list` 阶段不校验 Key,
     * 保存连接时必须执行一次轻量只读探测(`probe`),拦截无效 Key、错平台 Key 以及腾讯地图 `isError=false` 但返回「无实时天气信息」的假 Key;
     * 未通过探测绝不落盘、不显示连接成功,换 Key 失败保留原有效 Key。
     */
    @Test fun mapKeyProbeRejectsInvalidOrWrongPlatformKeysAndPersistsValidKey() = runBlocking {
        val server = MockWebServer().also { it.start() }
        try {
            val mcpUrl = server.url("/mcp").newBuilder().host("127.0.0.1").build().toString()
            // 构造本地测试版目录,保留打包版的高德/百度/腾讯 probe 与字段规则,仅将端点指向本机 MockWebServer
            fun localCopy(id: String): McpConnector {
                val orig = catalog.byId(id)!!
                return orig.copy(url = "https://127.0.0.1:${server.port}/$id")
            }
            val localCatalog = McpConnectorCatalog(
                schema = catalog.schema,
                revision = catalog.revision,
                categories = catalog.categories,
                connectors = listOf(localCopy("amap"), localCopy("baidu-maps"), localCopy("tencent-maps")),
            )
            val s = McpServerStore(tmp.root, ReverseCipher(), OkHttpClient(), catalog = localCatalog)

            fun enqueueHandshakeAndToolCall(toolName: String, isError: Boolean, text: String) {
                val init = """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"map","version":"1"}}}"""
                val list = """{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"$toolName","description":"weather","inputSchema":{"type":"object"}}]}}"""
                val call = """{"jsonrpc":"2.0","id":3,"result":{"isError":$isError,"content":[{"type":"text","text":"$text"}]}}"""
                server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(init))
                server.enqueue(MockResponse().setResponseCode(202))
                server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(list))
                server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(call))
            }

            // 1) 高德:Android SDK Key 握手返回工具列表,但探测返回 USERKEY_PLAT_NOMATCH -> 归为 BadKey 并给出平台原因,不落盘
            val amap = localCatalog.byId("amap")!!
            val amapCfg = McpServerStore.connectorConfig(amap).copy(
                url = server.url("/amap").newBuilder().host("127.0.0.1").build().toString(),
                allowLocalHttp = true,
            )
            val sdkKey = "0123456789abcdef0123456789abcdef"
            enqueueHandshakeAndToolCall("maps_weather", isError = true, text = "API 调用失败：USERKEY_PLAT_NOMATCH")
            val amapFail = s.test(amapCfg, tokenOverride = sdkKey, recordHealth = false)
            assertTrue(amapFail.isFailure)
            val amapErr = amapFail.exceptionOrNull()!!
            assertTrue(amapErr.message.orEmpty(), amapErr.message.orEmpty().contains("Web 服务"))
            assertFalse("错误信息不得泄露 Key", amapErr.message.orEmpty().contains(sdkKey))
            assertEquals(
                ai.xianhuang.agent.core.cap.mcp.McpConnectFlow.Failure.BadKey,
                ai.xianhuang.agent.core.cap.mcp.McpConnectFlow.classify(amapErr, ai.xianhuang.agent.core.cap.mcp.McpAuthType.Key),
            )
            assertTrue(s.servers.value.isEmpty())
            repeat(4) { server.takeRequest() }

            // 2) 百度地图:假 AK 握手通过,探测返回 Authentication failed -> 拒绝并说明原因
            val baidu = localCatalog.byId("baidu-maps")!!
            val baiduCfg = McpServerStore.connectorConfig(baidu).copy(
                url = server.url("/baidu-maps").newBuilder().host("127.0.0.1").build().toString(),
                allowLocalHttp = true,
            )
            val fakeAk = "AbCdEfGhIjKlMnOpQrStUvWxYz012345"
            enqueueHandshakeAndToolCall("map_weather", isError = true, text = "Authentication failed: APP不存在，AK有误请检查再重试")
            val baiduFail = s.test(baiduCfg, tokenOverride = fakeAk, recordHealth = false)
            assertTrue(baiduFail.isFailure)
            val baiduErr = baiduFail.exceptionOrNull()!!
            assertTrue(baiduErr.message.orEmpty(), baiduErr.message.orEmpty().contains("服务端"))
            assertEquals(
                ai.xianhuang.agent.core.cap.mcp.McpConnectFlow.Failure.BadKey,
                ai.xianhuang.agent.core.cap.mcp.McpConnectFlow.classify(baiduErr, ai.xianhuang.agent.core.cap.mcp.McpAuthType.Key),
            )
            repeat(4) { server.takeRequest() }

            // 3) 腾讯地图:假 Key 连 tools/call 都返回 isError=false,但文本是「无实时天气信息」-> 必须拦截判为 BadKey!
            val tencent = localCatalog.byId("tencent-maps")!!
            val tencentCfg = McpServerStore.connectorConfig(tencent).copy(
                url = server.url("/tencent-maps").newBuilder().host("127.0.0.1").build().toString(),
                allowLocalHttp = true,
            )
            val fakeTencentKey = "AAAAA-BBBBB-CCCCC-DDDDD-EEEEE-FFFFF"
            enqueueHandshakeAndToolCall("weather", isError = false, text = "无实时天气信息")
            val tencentFail = s.test(tencentCfg, tokenOverride = fakeTencentKey, recordHealth = false)
            assertTrue(tencentFail.isFailure)
            val tencentErr = tencentFail.exceptionOrNull()!!
            assertTrue(tencentErr.message.orEmpty(), tencentErr.message.orEmpty().contains("无实时天气信息"))
            assertEquals(
                ai.xianhuang.agent.core.cap.mcp.McpConnectFlow.Failure.BadKey,
                ai.xianhuang.agent.core.cap.mcp.McpConnectFlow.classify(tencentErr, ai.xianhuang.agent.core.cap.mcp.McpAuthType.Key),
            )
            repeat(4) { server.takeRequest() }

            // 4) 真 Key 正常返回实时天气:探测通过,返回工具列表
            val goodTencentKey = "11111-22222-33333-44444-55555-66666"
            enqueueHandshakeAndToolCall("weather", isError = false, text = "北京市 晴 12℃ 北风2级")
            val tencentOk = s.test(tencentCfg, tokenOverride = goodTencentKey, recordHealth = false).getOrThrow()
            assertEquals(listOf("weather"), tencentOk.tools)
            // 核对第 4 个请求确实发送了 tools/call weather 且带上了 query:key
            repeat(3) { server.takeRequest() }
            val probeReq = server.takeRequest()
            assertEquals(goodTencentKey, probeReq.requestUrl!!.queryParameter("key"))
            val probeBody = probeReq.body.readUtf8()
            assertTrue(probeBody, probeBody.contains("\"tools/call\""))
            assertTrue(probeBody, probeBody.contains("\"weather\""))
        } finally {
            server.shutdown()
        }
    }

    @Test fun connectorIconUrlFollowsCurrentApiBase() {
        val feishu = catalog.byId("feishu")!!
        assertEquals(
            "https://test-api.example.com/huanger/api/v1/huanger/connectors/icons/feishu",
            ai.xianhuang.agent.ui.resolveConnectorIconUrl(feishu, "https://test-api.example.com/huanger/api/v1/huanger"),
        )
        assertNull(ai.xianhuang.agent.ui.resolveConnectorIconUrl(catalog.byId("yuandian-law")!!, "https://api.example.com/v1/huanger"))
    }
}
