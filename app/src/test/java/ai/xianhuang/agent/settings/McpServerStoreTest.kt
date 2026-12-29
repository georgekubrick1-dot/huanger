package ai.xianhuang.agent.settings

import ai.xianhuang.agent.core.cap.mcp.McpOAuthTokens
import ai.xianhuang.agent.core.cap.mcp.McpStdioLauncher
import ai.xianhuang.agent.core.cap.mcp.McpStdioProcess
import ai.xianhuang.agent.core.resource.ResourceScope
import ai.xianhuang.agent.core.workspace.SandboxTree
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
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
import java.io.ByteArrayInputStream
import java.io.File
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class McpServerStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    /** 只反转字节;用来确认 secret 文件不是明文。 */
    private class ReverseCipher : KeyCipher {
        override fun encrypt(plain: ByteArray) = plain.reversedArray()
        override fun decrypt(data: ByteArray) = data.reversedArray()
    }

    private fun store() = McpServerStore(tmp.root, ReverseCipher(), OkHttpClient())

    /**
     * 应用商店精简包(officialOnly,没有 stdio):目录里官方条目照连、非官方条目(lava 等)不连,
     * 用户手动添加的远程 MCP 照连(用户 2026-11-19 定),stdio 的不连也不让添加。
     */
    @Test fun storeBuildConnectsOfficialAndCustomRemoteButNotUnofficialCatalogOrStdio() {
        val s = McpServerStore(tmp.root, ReverseCipher(), OkHttpClient(), officialOnly = true)
        val official = McpServerConfig(id = "a", name = "DeepWiki", url = "https://mcp.deepwiki.com/mcp",
            source = McpServerConfig.SOURCE_CATALOG, connectorId = "deepwiki")
        val unofficial = McpServerConfig(id = "b", name = "熔岩", url = "https://lava.ai-dolphin.com/subscribe/v1/mcp",
            source = McpServerConfig.SOURCE_CATALOG, connectorId = "lava")
        val custom = McpServerConfig(id = "c", name = "我的服务", url = "https://mcp.example.com/mcp")
        val stdio = McpServerConfig(id = "d", name = "本地", url = "", transport = "stdio", command = "node server.js")
        assertEquals(listOf("a", "c"), s.connectable(listOf(official, unofficial, custom, stdio)).map { it.id })
        assertTrue(s.catalog().byId("lava") == null && s.catalog().byId("aihot") == null && s.catalog().byId("deepwiki") != null)
        assertFalse(s.stdioAvailable)
        assertNotNull(s.validate(stdio))
        assertEquals(null, s.validate(custom))
    }
    /**
     * 上报 1a70953a:比价任务开局只连和任务对得上的连接应用;对不上的(腾讯文档)这次不连,也就不会在任务卡片报连接失败。
     * 要文档的任务照连,手动添加的照连。
     */
    @Test fun connectionsSkipCatalogAppsTheTaskDoesNotNeed() = runBlocking {
        val s = store()
        s.add(McpServerConfig(id = "docs", name = "腾讯文档", url = "https://docs.qq.com/openapi/mcp",
            source = McpServerConfig.SOURCE_CATALOG, connectorId = "tencent-docs", auth = "oauth")).getOrThrow()
        s.add(McpServerConfig(id = "mine", name = "我的服务", url = "https://127.0.0.1:1/mcp", allowLocalHttp = true)).getOrThrow()
        val compare = listOf("去淘宝、京东、拼多多比一下iPhone的折叠屏，谁家的更便宜？我要512G的。")
        assertEquals(listOf("mine"), s.connectable().filter { s.relevantTo(compare, it) }.map { it.id })
        // 腾讯文档没登录,连了必失败:比价任务里它不该出现在失败列表
        val shopping = s.connections(budgetMs = 3_000, task = compare)
        assertEquals(listOf("mine"), shopping.failures.map { it.first })
        shopping.close()
        val docs = s.connections(budgetMs = 3_000, task = listOf("把这三家的价格整理到腾讯文档里"))
        assertEquals(setOf("docs", "mine"), docs.failures.map { it.first }.toSet())
        docs.close()
        // 不给任务(设置页、旧调用)照旧全连
        assertEquals(setOf("docs", "mine"), s.connections(budgetMs = 3_000).also { it.close() }.failures.map { it.first }.toSet())
    }

    @Test fun addsKeepsAndEncryptsToken() {
        val s = store()
        val added = s.add("Demo", "https://mcp.example.com/mcp", "secret-token").getOrThrow()
        assertEquals(listOf("Demo"), s.servers.value.map { it.name })
        assertEquals("secret-token", s.token(added.id))

        val secrets = File(tmp.root, "mcp-server-secrets.bin").readBytes()
        assertFalse(String(secrets, Charsets.UTF_8).contains("secret-token"))

        val reopened = store()
        assertEquals("Demo", reopened.servers.value.single().name)
        assertEquals("secret-token", reopened.token(added.id))
    }

    @Test fun enableUpdateAndRemove() {
        val s = store()
        val added = s.add("A", "https://a.example/mcp").getOrThrow()
        s.setEnabled(added.id, false)
        assertFalse(s.servers.value.single().enabled)
        s.update(s.servers.value.single().copy(name = "B")).getOrThrow()
        assertEquals("B", s.servers.value.single().name)
        s.setToken(added.id, "t")
        assertNotNull(s.token(added.id))
        s.remove(added.id)
        assertTrue(s.servers.value.isEmpty())
        assertEquals(null, s.token(added.id))
    }

    @Test fun rejectsUnsafeUrls() {
        val s = store()
        assertTrue(s.add("x", "http://example.com/mcp").isFailure)
        assertTrue(s.add("x", "http://localhost:1234/mcp").isFailure) // 需要显式 allowLocalHttp
        assertTrue(s.add("x", "https://user:pw@example.com/mcp").isFailure)
        assertTrue(s.add("x", "http://169.254.169.254/mcp").isFailure)
        assertTrue(s.add("x", "https://169.254.169.254/mcp").isFailure)
        assertTrue(s.add("x", "https://0.0.0.0/mcp").isFailure)
        assertTrue(s.add("x", "not a url").isFailure)
        assertNotNull(s.add("x", "https://example.com/mcp").getOrNull())
    }

    @Test fun localHttpIsAllowedOnlyWhenOptedIn() {
        val s = store()
        val added = s.add("local", "http://localhost:1/mcp").let { it.exceptionOrNull() }
        assertNotNull(added)
        val ok = s.add("local", "https://localhost/mcp").getOrThrow().let {
            s.update(it.copy(allowLocalHttp = true)).getOrThrow()
        }
        assertEquals(true, ok.allowLocalHttp)
        // 改成 http 的本地地址后可以通过
        assertEquals(null, s.validate(ok.copy(url = "http://localhost:1/mcp")))
    }

    @Test fun cgnatMeshHostCountsAsPrivateForHttp() {
        val s = store()
        fun config(url: String, allowLocalHttp: Boolean) = McpServerConfig(name = "m", url = url, allowLocalHttp = allowLocalHttp)
        // Tailscale 等组网工具用的 100.64/10:勾选允许本地 http 后按私有地址放行(上游 #635)
        assertEquals(null, s.validate(config("http://100.64.0.1:8080/mcp", allowLocalHttp = true)))
        assertEquals(null, s.validate(config("http://100.127.255.254/mcp", allowLocalHttp = true)))
        // 没勾选仍然不放行 http
        assertNotNull(s.validate(config("http://100.64.0.1:8080/mcp", allowLocalHttp = false)))
        // 网段外、公网地址即使勾选也不放行
        assertNotNull(s.validate(config("http://100.63.255.255/mcp", allowLocalHttp = true)))
        assertNotNull(s.validate(config("http://100.128.0.1/mcp", allowLocalHttp = true)))
        assertNotNull(s.validate(config("http://8.8.8.8/mcp", allowLocalHttp = true)))
    }

    @Test fun meshHostParsesIpv4Strictly() {
        listOf("100.64.0.1", "100.100.1.2", "100.127.255.254", "::ffff:100.64.0.1", "[::ffff:100.64.0.1]")
            .forEach { assertTrue(it, McpServerStore.isMeshHost(it)) }
        listOf("100.63.255.255", "100.128.0.0", "100.64.0", "100.64.0.1.2", "100.64.0.256", "100.64.x.1", "100.64.example.com", "1000.64.0.1", "")
            .forEach { assertFalse(it, McpServerStore.isMeshHost(it)) }
    }

    @Test fun connectionsConnectsEnabledServersAndReportsFailures() = runBlocking {
        val server = MockWebServer().also { it.start() }
        try {
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(
                """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-03-26","serverInfo":{"name":"demo"}}}"""
            ))
            server.enqueue(MockResponse().setResponseCode(202))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(
                """{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"search","description":"s","inputSchema":{"type":"object"}}]}}"""
            ))
            val s = McpServerStore(tmp.root, ReverseCipher(), OkHttpClient())
            val added = s.add("demo", "https://localhost/mcp").getOrThrow()
            val url = server.url("/mcp").newBuilder().host("127.0.0.1").build().toString()
            s.update(added.copy(url = url, allowLocalHttp = true)).getOrThrow()
            val connections = s.connections()
            assertEquals(0, connections.failures.size)
            assertEquals(1, connections.connections.size)
            assertEquals(listOf("search"), connections.connections.single().endpoint.tools().map { it.name })
            connections.close()
        } finally {
            server.shutdown()
        }
    }

    /** 假的 stdio server:只回答 initialize 和 tools/list,用来验证 store 的启动与接入。 */
    private fun stdioLauncher(): McpStdioLauncher = McpStdioLauncher { _, _ ->
        val toServer = PipedOutputStream()
        val fromClient = PipedInputStream(toServer)
        val fromServer = PipedOutputStream()
        val toClient = PipedInputStream(fromServer)
        val json = Json { ignoreUnknownKeys = true }
        thread(isDaemon = true, name = "fake-store-stdio") {
            runCatching {
                val reader = fromClient.bufferedReader(Charsets.UTF_8)
                while (true) {
                    val line = reader.readLine() ?: break
                    val message = json.parseToJsonElement(line).jsonObject
                    val id = (message["id"] as? JsonPrimitive)?.contentOrNull ?: continue
                    val method = (message["method"] as? JsonPrimitive)?.contentOrNull ?: continue
                    val result = when (method) {
                        "initialize" -> buildJsonObject {
                            put("protocolVersion", "2025-03-26")
                            put("serverInfo", buildJsonObject { put("name", "local") })
                        }
                        "tools/list" -> buildJsonObject {
                            put("tools", JsonArray(listOf(buildJsonObject {
                                put("name", "search")
                                put("description", "Search")
                                put("inputSchema", buildJsonObject { put("type", "object") })
                            })))
                        }
                        else -> continue
                    }
                    val response = buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", id.toLong())
                        put("result", result)
                    }
                    synchronized(fromServer) {
                        fromServer.write((response.toString() + "\n").toByteArray())
                        fromServer.flush()
                    }
                }
            }
        }
        object : McpStdioProcess {
            override val stdin = toServer
            override val stdout = toClient
            override val stderr = ByteArrayInputStream(ByteArray(0))
            override fun close() {
                runCatching { toServer.close() }
                runCatching { fromServer.close() }
                runCatching { fromClient.close() }
                runCatching { toClient.close() }
            }
        }
    }

    @Test fun stdioConnectionsGoThroughTheSandboxLauncher() = runBlocking {
        val s = McpServerStore(tmp.root, ReverseCipher(), OkHttpClient(), stdio = stdioLauncher())
        s.add(McpServerConfig(name = "local", url = "", transport = "stdio", command = "fake-server")).getOrThrow()
        val connections = s.connections(workspace = "ws")
        assertEquals(0, connections.failures.size)
        assertEquals(listOf("search"), connections.connections.single().endpoint.tools().map { it.name })
        connections.close()
    }

    /** 不回话的 stdio server:握手一直等不到回答。 */
    private fun silentProcess(): McpStdioProcess {
        val toServer = PipedOutputStream()
        val fromClient = PipedInputStream(toServer, 1 shl 16)
        val fromServer = PipedOutputStream()
        val toClient = PipedInputStream(fromServer)
        return object : McpStdioProcess {
            override val stdin = toServer
            override val stdout = toClient
            override val stderr = ByteArrayInputStream(ByteArray(0))
            override fun close() {
                runCatching { toServer.close() }
                runCatching { fromServer.close() }
                runCatching { fromClient.close() }
                runCatching { toClient.close() }
            }
        }
    }

    /** 像沙箱那样:进程活着时拿着树的租约,关掉时交还;被独占的收回时停进程、记进 [revokes]。命令是 silent 的不回话。 */
    private fun leasingLauncher(tree: SandboxTree, closes: AtomicInteger, revokes: AtomicInteger = AtomicInteger()): McpStdioLauncher {
        val inner = stdioLauncher()
        return McpStdioLauncher { ws, argv ->
            val p = if (argv.first() == "silent") silentProcess() else inner.launch(ws, argv)
            val lease = tree.lease { revokes.incrementAndGet(); p.close() }
            object : McpStdioProcess by p {
                override fun close() {
                    closes.incrementAndGet()
                    p.close()
                    lease.close()
                }
            }
        }
    }

    /** 任务收尾关它的 ResourceScope(TaskRun 的 finally,含取消、失败):连上的 server 关掉,沙箱的许可放掉,独占的不再被挡。 */
    @Test fun taskScopeCloseClosesConnectionsAndFreesThePermit() = runBlocking {
        val tree = SandboxTree()
        val closes = AtomicInteger()
        val s = McpServerStore(tmp.root, ReverseCipher(), OkHttpClient(), stdio = leasingLauncher(tree, closes))
        s.add(McpServerConfig(name = "local", url = "", transport = "stdio", command = "fake-server")).getOrThrow()
        val resources = ResourceScope()
        val connections = s.connectionsFor(resources, workspace = "ws")
        assertEquals(1, connections.connections.size)
        // 任务里还开着:普通的独占要用时收回租约(停进程),不会等上整个任务
        resources.close()
        assertEquals(1, closes.get())
        connections.close() // 收尾里再关一次不重复
        assertEquals(1, closes.get())
        withTimeout(5_000) { tree.exclusive { } }
        // 任务早就结束:没有租约,独占的直接拿到,不调收回
        assertEquals(1, closes.get())
    }

    /** 任务开着时换运行环境:独占的收回租约,停掉 server,不等任务结束。 */
    @Test fun exclusiveStopsALongLivedServerInsteadOfWaiting() = runBlocking {
        val tree = SandboxTree()
        val closes = AtomicInteger()
        val revokes = AtomicInteger()
        val s = McpServerStore(tmp.root, ReverseCipher(), OkHttpClient(), stdio = leasingLauncher(tree, closes, revokes))
        s.add(McpServerConfig(name = "local", url = "", transport = "stdio", command = "fake-server")).getOrThrow()
        val resources = ResourceScope()
        s.connectionsFor(resources, workspace = "ws")
        withTimeout(5_000) { tree.exclusive { } }
        assertEquals(1, revokes.get())
        resources.close()
    }

    /** 任务被取消在连接中途:已经连上的也关掉、许可放掉。 */
    @Test fun cancelDuringConnectClosesWhatConnected() = runBlocking {
        val tree = SandboxTree()
        val closes = AtomicInteger()
        val s = McpServerStore(tmp.root, ReverseCipher(), OkHttpClient(), stdio = leasingLauncher(tree, closes))
        val ok = s.add(McpServerConfig(name = "local", url = "", transport = "stdio", command = "fake-server")).getOrThrow()
        s.add(McpServerConfig(name = "silent", url = "", transport = "stdio", command = "silent")).getOrThrow()
        val resources = ResourceScope()
        val job = launch(Dispatchers.IO) { s.connectionsFor(resources, workspace = "ws") }
        withTimeout(5_000) { while (s.health.value[ok.id] == null) delay(20) } // 回话的那个先连上
        job.cancelAndJoin()
        resources.close()
        assertEquals(2, closes.get()) // 连上的那个关掉,连到一半的那个也关掉
        withTimeout(5_000) { tree.exclusive { } }
    }

    /** 一个慢 server 不拖住任务开头:到总时限就跳过它(关掉)、记成失败,连上的照常用。 */
    @Test fun slowServerIsSkippedAfterTheBudget() = runBlocking {
        val fast = MockWebServer().also { it.start() }
        try {
            scriptTools(fast, "search")
            val tree = SandboxTree()
            val closes = AtomicInteger()
            val s = McpServerStore(tmp.root, ReverseCipher(), OkHttpClient(), stdio = leasingLauncher(tree, closes))
            val cf = s.add("fast", "https://localhost/a").getOrThrow()
            s.update(cf.copy(url = fast.url("/mcp").newBuilder().host("127.0.0.1").build().toString(), allowLocalHttp = true)).getOrThrow()
            val cs = s.add(McpServerConfig(name = "silent", url = "", transport = "stdio", command = "silent", timeoutSec = 600)).getOrThrow()
            val started = System.nanoTime()
            val connections = s.connections(budgetMs = 1_500)
            val tookMs = (System.nanoTime() - started) / 1_000_000
            assertTrue("took $tookMs ms", tookMs < 5_000)
            assertEquals(listOf(cf.id), connections.connections.map { it.endpoint.serverId })
            assertEquals(listOf(cs.id), connections.failures.map { it.first })
            assertFalse(s.health.value.getValue(cs.id).ok)
            assertTrue(s.health.value.getValue(cs.id).message.orEmpty().contains("skipped"))
            assertTrue(s.health.value.getValue(cf.id).ok)
            assertEquals(1, closes.get()) // 跳过的那个进程已经关掉
            withTimeout(5_000) { tree.exclusive { } }
            connections.close()
        } finally {
            fast.shutdown()
        }
    }

    @Test fun stdioConfigNeedsOnlyACommand() {
        val s = store()
        assertTrue(s.add(McpServerConfig(name = "local", url = "", transport = "stdio", command = "python3 /root/server.py")).isSuccess)
        assertTrue(s.add(McpServerConfig(name = "bad", url = "", transport = "stdio", command = " ")).isFailure)
        assertTrue(s.add(McpServerConfig(name = "bad", url = "", transport = "stdio", command = "a\nb")).isFailure)
    }

    @Test fun oauthTokensAreEncryptedAndSurviveRestart() {
        val s = store()
        val added = s.add("oauth", "https://oauth.example/mcp").getOrThrow()
        val tokens = McpOAuthTokens(
            accessToken = "at-secret",
            refreshToken = "rt-secret",
            expiresAtMs = System.currentTimeMillis() + 3_600_000,
            clientId = "cid",
            tokenEndpoint = "https://oauth.example/token",
        )
        s.setOAuthTokens(added.id, tokens)
        assertEquals(tokens.accessToken, s.oauthTokens(added.id)?.accessToken)

        val secrets = File(tmp.root, "mcp-server-secrets.bin").readBytes()
        assertFalse(String(secrets, Charsets.UTF_8).contains("at-secret"))
        val reopened = store()
        assertEquals("at-secret", reopened.oauthTokens(added.id)?.accessToken)
        assertEquals("cid", reopened.oauthTokens(added.id)?.clientId)

        s.remove(added.id)
        assertEquals(null, s.oauthTokens(added.id))
    }

    @Test fun connectionsUseOAuthAccessToken() = runBlocking {
        val server = MockWebServer().also { it.start() }
        try {
            scriptTools(server, "search")
            val s = store()
            val added = s.add("oauth", "https://localhost/mcp").getOrThrow()
            val config = added.copy(
                url = server.url("/mcp").newBuilder().host("127.0.0.1").build().toString(),
                allowLocalHttp = true,
                auth = "oauth",
            )
            s.update(config).getOrThrow()
            s.setOAuthTokens(
                added.id,
                McpOAuthTokens("at", null, null, "cid", null,
                    server.url("/token").newBuilder().host("127.0.0.1").build().toString()),
            )
            val connections = s.connections()
            assertEquals(0, connections.failures.size)
            assertEquals(listOf("search"), connections.connections.single().endpoint.tools().map { it.name })
            assertEquals("Bearer at", server.takeRequest().getHeader("Authorization"))
            connections.close()
        } finally {
            server.shutdown()
        }
    }

    @Test fun expiredOAuthTokenIsRefreshedBeforeConnecting() = runBlocking {
        val server = MockWebServer().also { it.start() }
        try {
            val tokenUrl = server.url("/token").newBuilder().host("127.0.0.1").build().toString()
            server.enqueue(
                MockResponse().setHeader("Content-Type", "application/json")
                    .setBody("""{"access_token":"new-at","expires_in":3600}"""),
            )
            scriptTools(server, "search")
            val s = store()
            val added = s.add("oauth", "https://localhost/mcp").getOrThrow()
            s.update(
                added.copy(
                    url = server.url("/mcp").newBuilder().host("127.0.0.1").build().toString(),
                    allowLocalHttp = true,
                    auth = "oauth",
                ),
            ).getOrThrow()
            s.setOAuthTokens(
                added.id,
                McpOAuthTokens("old-at", "rt", 0L, "cid", null, tokenUrl),
            )

            val connections = s.connections()
            assertEquals(0, connections.failures.size)
            val refresh = server.takeRequest()
            assertEquals("/token", refresh.path)
            assertTrue(refresh.body.readUtf8().contains("grant_type=refresh_token"))
            val init = server.takeRequest()
            assertEquals("/mcp", init.path)
            assertEquals("Bearer new-at", init.getHeader("Authorization"))
            assertEquals("new-at", s.oauthTokens(added.id)?.accessToken)
            assertEquals("rt", s.oauthTokens(added.id)?.refreshToken)
            connections.close()
        } finally {
            server.shutdown()
        }
    }

    private fun scriptTools(server: MockWebServer, vararg tools: String) {
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(
            """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-03-26","serverInfo":{"name":"demo"}}}"""
        ))
        server.enqueue(MockResponse().setResponseCode(202))
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(
            """{"jsonrpc":"2.0","id":2,"result":{"tools":[""" +
                tools.joinToString(",") { """{"name":"$it","description":"","inputSchema":{"type":"object"}}""" } + "]}}"
        ))
    }

    @Test fun connectionsConnectAllEnabledServersAndRecordHealth() = runBlocking {
        val a = MockWebServer().also { it.start() }
        val b = MockWebServer().also { it.start() }
        try {
            scriptTools(a, "search")
            scriptTools(b, "send")
            val s = store()
            val ca = s.add("a", "https://localhost/a").getOrThrow()
            val cb = s.add("b", "https://localhost/b").getOrThrow()
            s.update(ca.copy(url = a.url("/mcp").newBuilder().host("127.0.0.1").build().toString(), allowLocalHttp = true)).getOrThrow()
            s.update(cb.copy(url = b.url("/mcp").newBuilder().host("127.0.0.1").build().toString(), allowLocalHttp = true, allowedTools = listOf("send"))).getOrThrow()

            val connections = s.connections()
            assertEquals(0, connections.failures.size)
            assertEquals(2, connections.connections.size)
            assertEquals(null, connections.connections.single { it.endpoint.serverId == ca.id }.allowedTools)
            assertEquals(setOf("send"), connections.connections.single { it.endpoint.serverId == cb.id }.allowedTools)
            assertEquals(listOf("search"), s.health.value.getValue(ca.id).tools)
            assertTrue(s.health.value.getValue(cb.id).ok)
            connections.close()
        } finally {
            a.shutdown()
            b.shutdown()
        }
    }

    @Test fun failedConnectionIsReportedAndDoesNotThrow() = runBlocking {
        val server = MockWebServer().also { it.start() }
        try {
            server.enqueue(MockResponse().setResponseCode(500))
            val s = store()
            val added = s.add("dead", "https://localhost/mcp").getOrThrow()
            s.update(added.copy(url = server.url("/mcp").newBuilder().host("127.0.0.1").build().toString(), allowLocalHttp = true)).getOrThrow()
            val connections = s.connections()
            assertEquals(0, connections.connections.size)
            assertEquals(listOf(added.id), connections.failures.map { it.first })
            assertFalse(s.health.value.getValue(added.id).ok)
        } finally {
            server.shutdown()
        }
    }

    @Test fun testAllRefreshesHealthOfEnabledServers() = runBlocking {
        val server = MockWebServer().also { it.start() }
        try {
            scriptTools(server, "a")
            val s = store()
            val added = s.add("demo", "https://localhost/mcp").getOrThrow()
            s.update(added.copy(url = server.url("/mcp").newBuilder().host("127.0.0.1").build().toString(), allowLocalHttp = true)).getOrThrow()
            val results = s.testAll()
            assertEquals(1, results.size)
            assertTrue(results.single().isSuccess)
            assertTrue(s.health.value.getValue(added.id).ok)
            assertEquals(listOf("a"), s.health.value.getValue(added.id).tools)
        } finally {
            server.shutdown()
        }
    }

    @Test fun testConnectionReturnsServerInfo() = runBlocking {
        val server = MockWebServer().also { it.start() }
        try {
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(
                """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-03-26","serverInfo":{"name":"demo"},"instructions":"hi"}}"""
            ))
            server.enqueue(MockResponse().setResponseCode(202))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(
                """{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"a","description":"","inputSchema":{"type":"object"}}]}}"""
            ))
            val s = McpServerStore(tmp.root, ReverseCipher(), OkHttpClient())
            val added = s.add("demo", "https://localhost/mcp").getOrThrow()
            val config = added.copy(url = server.url("/mcp").newBuilder().host("127.0.0.1").build().toString(), allowLocalHttp = true)
            s.update(config).getOrThrow()
            val result = s.test(config).getOrThrow()
            assertEquals("demo", result.serverName)
            assertEquals("hi", result.instructions)
            assertEquals(listOf("a"), result.tools)
        } finally {
            server.shutdown()
        }
    }

    @Test fun clearTokenRemovesTokenClearsHealthAndStopsAuthHeader() = runBlocking {
        val server = MockWebServer().also { it.start() }
        try {
            val s = store()
            val addedA = s.add("Demo", "https://localhost/mcp", "secret-token").getOrThrow()
            val addedB = s.add("Other", "https://other.example/mcp", "other-token").getOrThrow()
            val configA = addedA.copy(
                url = server.url("/mcp").newBuilder().host("127.0.0.1").build().toString(),
                allowLocalHttp = true,
            )
            s.update(configA).getOrThrow()
            assertTrue(s.hasToken(addedA.id))
            assertEquals("secret-token", s.token(addedA.id))
            assertTrue(addedA.id in s.savedTokenIds.value)
            assertTrue(addedB.id in s.savedTokenIds.value)

            scriptTools(server, "private_tool")
            val before = s.test(configA).getOrThrow()
            assertEquals(listOf("private_tool"), before.tools)
            repeat(3) {
                assertEquals("Bearer secret-token", server.takeRequest().getHeader("Authorization"))
            }
            assertTrue(s.health.value.getValue(addedA.id).ok)
            assertEquals(listOf("private_tool"), s.health.value.getValue(addedA.id).tools)

            s.setToken(addedA.id, "rotated-token")
            assertEquals("rotated-token", s.token(addedA.id))
            assertTrue(s.hasToken(addedA.id))
            assertNull(s.health.value[addedA.id])

            scriptTools(server, "rotated_tool")
            s.test(configA).getOrThrow()
            repeat(3) {
                assertEquals("Bearer rotated-token", server.takeRequest().getHeader("Authorization"))
            }
            assertNotNull(s.health.value[addedA.id])

            s.clearToken(addedA.id)
            assertNull(s.token(addedA.id))
            assertFalse(s.hasToken(addedA.id))
            assertFalse(addedA.id in s.savedTokenIds.value)
            assertNull(s.health.value[addedA.id])
            assertEquals("other-token", s.token(addedB.id))
            assertTrue(s.hasToken(addedB.id))

            val secretsBytes = File(tmp.root, "mcp-server-secrets.bin").readBytes()
            assertFalse(String(secretsBytes, Charsets.UTF_8).contains("rotated-token"))

            val reopened = store()
            assertNull(reopened.token(addedA.id))
            assertFalse(reopened.hasToken(addedA.id))
            assertFalse(addedA.id in reopened.savedTokenIds.value)
            assertEquals("other-token", reopened.token(addedB.id))
            assertTrue(addedB.id in reopened.savedTokenIds.value)

            scriptTools(server, "public_tool")
            val after = reopened.test(configA).getOrThrow()
            assertEquals(listOf("public_tool"), after.tools)
            repeat(3) {
                assertNull(server.takeRequest().getHeader("Authorization"))
            }

            reopened.remove(addedB.id)
            assertFalse(addedB.id in reopened.savedTokenIds.value)
        } finally {
            server.shutdown()
        }
    }

    @Test fun clearTokenAndSavedTokenIdsIgnoreOAuthSecrets() {
        val s = store()
        val custom = s.add("Custom", "https://custom.example/mcp").getOrThrow()

        val oauthServer = s.add(McpServerConfig(name = "OAuth", url = "https://oauth.example/mcp", auth = "oauth")).getOrThrow()
        s.setOAuthTokens(
            oauthServer.id,
            McpOAuthTokens(accessToken = "oauth-at", clientId = "cid", tokenEndpoint = "https://oauth.example/token"),
        )

        assertFalse(s.hasToken(oauthServer.id))
        assertFalse(oauthServer.id in s.savedTokenIds.value)

        s.setToken(custom.id, "first")
        assertTrue(s.hasToken(custom.id))
        assertTrue(custom.id in s.savedTokenIds.value)

        s.setToken(custom.id, "   ")
        assertNull(s.token(custom.id))
        assertFalse(s.hasToken(custom.id))
        assertFalse(custom.id in s.savedTokenIds.value)

        s.clearToken(oauthServer.id)
        assertEquals("oauth-at", s.oauthTokens(oauthServer.id)?.accessToken)
    }
}
