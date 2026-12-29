package ai.xianhuang.agent.settings

import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.core.cap.mcp.HttpMcpEndpoint
import ai.xianhuang.agent.core.cap.mcp.LegacySseMcpEndpoint
import ai.xianhuang.agent.core.cap.mcp.McpEndpoint
import ai.xianhuang.agent.core.cap.mcp.McpRpcEndpoint
import ai.xianhuang.agent.core.cap.mcp.ResilientMcpEndpoint
import ai.xianhuang.agent.core.cap.mcp.McpOAuth
import ai.xianhuang.agent.core.cap.mcp.McpOAuthException
import ai.xianhuang.agent.core.cap.mcp.McpOAuthTokens
import ai.xianhuang.agent.core.cap.mcp.McpStdioLauncher
import ai.xianhuang.agent.core.cap.mcp.StdioMcpEndpoint
import ai.xianhuang.agent.core.cap.mcp.parseStdioCommand
import ai.xianhuang.agent.core.cap.mcp.McpClientException
import ai.xianhuang.agent.core.cap.mcp.McpConnection
import ai.xianhuang.agent.core.cap.mcp.McpTrust
import ai.xianhuang.agent.core.cap.mcp.McpConnector
import ai.xianhuang.agent.core.cap.mcp.McpConnectorAuth
import ai.xianhuang.agent.core.cap.mcp.McpKeyPlacement
import ai.xianhuang.agent.core.cap.mcp.McpCatalogBinding
import ai.xianhuang.agent.core.cap.mcp.McpConnectorCatalog
import ai.xianhuang.agent.core.net.NetProxy
import ai.xianhuang.agent.core.oauth.LoopbackCallback
import ai.xianhuang.agent.core.resource.ResourceScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.Closeable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** 外部 MCP server 的一条配置;token 不在这个对象里,单独加密存。 */
@Serializable
data class McpServerConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val url: String,
    val enabled: Boolean = true,
    /** restricted | trust-annotations */
    val trust: String = "restricted",
    val timeoutSec: Int = 60,
    val previewChars: Int = 4000,
    val maxCostUnits: Long? = null,
    val allowLocalHttp: Boolean = false,
    /** streamable-http | http-sse(2024-11-05 旧版) | stdio(沙箱里的本地进程) */
    val transport: String = "streamable-http",
    /** stdio 的命令行;不经过 shell,按 argv 直接执行。 */
    val command: String = "",
    /** token | oauth(token 是手动 Bearer/自定义头;oauth 走 OAuth 2.1 登录) */
    val auth: String = "token",
    /** 只暴露这些工具;null 表示全部。 */
    val allowedTools: List<String>? = null,
    /** 非密的自定义请求头;Authorization 另存。 */
    val headers: Map<String, String> = emptyMap(),
    /** 从「连接器」目录加的:目录里的 id;手动添加的为 null。同一个 id 只会有一条。 */
    val connectorId: String? = null,
    /**
     * token 放在请求的哪里(见 [McpKeyPlacement]):null 或 `bearer` 为 `Authorization: Bearer`;
     * `header:<名>` 原样放进这个头;`query:<参数>` 连接时拼进地址(地址本身不存 Key)。
     */
    val keyPlacement: String? = null,
    /**
     * 这条配置从哪来:`manual`(手动添加)| `catalog`(连接器目录一键连)。只有 `catalog` 且
     * [connectorId] 和地址都和目录官方端点对得上的,工具才免 non-payment 合约(见 [McpConnectorCatalog.officialBinding])。
     */
    val source: String = SOURCE_MANUAL,
    /** 连接时目录的修订号;只作来源记录,豁免按当前目录重新核对。 */
    val catalogRevision: Int? = null,
    /** 接入表单里填的非密字段(端点模板、地区等);密钥不在这里。 */
    val connectorFields: Map<String, String> = emptyMap(),
) {
    companion object {
        const val SOURCE_MANUAL = "manual"
        const val SOURCE_CATALOG = "catalog"
    }
}

data class McpHealth(val ok: Boolean, val message: String?, val tools: List<String>, val atMs: Long)

data class McpConnections(
    val connections: List<McpConnection>,
    val close: () -> Unit,
    val failures: List<Pair<String, String>> = emptyList(),
)

data class McpTestResult(val serverName: String?, val instructions: String?, val tools: List<String>)

/**
 * 外部 MCP server 的设置:配置存 `files/settings/mcp-servers.json`,token 用 [KeyCipher] 加密另存。
 * [connectionsFor] 在任务开始时连接所有启用项(整段有总时限),失败、超时的不影响其他任务/其他 server。
 */
class McpServerStore(
    private val dir: File,
    private val cipher: KeyCipher,
    private val http: OkHttpClient = NetProxy.shared.client(
        OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(70, TimeUnit.SECONDS),
    ),
    /** stdio server 只能由沙箱启动;为 null 时 stdio 配置会报不可用。 */
    private val stdio: McpStdioLauncher? = null,
    /** 连接器目录;签发官方服务豁免时以它为准。 */
    private val catalog: McpConnectorCatalog = McpConnectorCatalog.bundled(),
    /** 远程目录([ConnectorCatalogStore]);给了时每次取最新的那份,否则用 [catalog]。 */
    private val catalogSource: (() -> McpConnectorCatalog)? = null,
    /**
     * 应用商店精简包:「连接应用」目录只认官方自己出的条目([McpConnector.official]);目录里非官方的条目不列、不连。
     * 用户在「MCP 服务器」里手动添加的远程服务照常能连(用户 2026-11-19 定),stdio 的没有沙箱、一律不连。
     */
    private val officialOnly: Boolean = false,
) {
    /** 当前生效的目录(远程更新过就是远程那份;[officialOnly] 时只剩官方条目)。 */
    fun catalog(): McpConnectorCatalog = (catalogSource?.invoke() ?: catalog).let { if (officialOnly) it.officialOnly() else it }

    /**
     * 任务里会去连的配置:启用的;[officialOnly] 时,从目录接入的要是官方条目、地址核得上(见 [officialBinding]),
     * 手动添加的照常连,stdio 的不连(商店包没有沙箱)。
     */
    fun connectable(all: List<McpServerConfig> = _servers.value): List<McpServerConfig> =
        all.filter { it.enabled && (!officialOnly || storeConnectable(it)) }

    private fun storeConnectable(config: McpServerConfig): Boolean = when {
        config.transport == "stdio" -> false
        config.source == McpServerConfig.SOURCE_CATALOG || config.connectorId != null -> officialBinding(config) != null
        else -> true
    }

    /** 这个构建能不能起 stdio server(要沙箱;应用商店精简包没有)。 */
    val stdioAvailable: Boolean get() = stdio != null

    private val file = File(dir, "mcp-servers.json")
    private val secretsFile = File(dir, "mcp-server-secrets.bin")
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }
    private val _servers = MutableStateFlow(loadServers())
    val servers: StateFlow<List<McpServerConfig>> = _servers.asStateFlow()
    private val _savedTokenIds = MutableStateFlow(tokenIdsFrom(loadSecrets()))
    /** 当前在本机加密存储里保存了访问令牌的 server id 集合(不含 OAuth 令牌)。 */
    val savedTokenIds: StateFlow<Set<String>> = _savedTokenIds.asStateFlow()
    private val oauth = McpOAuth(http)
    private val tokenJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _health = MutableStateFlow<Map<String, McpHealth>>(emptyMap())
    /** 最近一次连接/测试的结果;只在进程内,不落盘。 */
    val health: StateFlow<Map<String, McpHealth>> = _health.asStateFlow()

    @Synchronized fun add(name: String, url: String, token: String? = null): Result<McpServerConfig> =
        add(McpServerConfig(name = name.trim(), url = url.trim()), token)

    @Synchronized fun add(config: McpServerConfig, token: String? = null): Result<McpServerConfig> {
        validate(config)?.let { return Result.failure(IllegalArgumentException(it)) }
        val next = _servers.value + config
        saveConfigs(next)
        _servers.value = next
        if (!token.isNullOrBlank()) setToken(config.id, token)
        return Result.success(config)
    }

    /**
     * 改一条手动添加的配置。目录里来的(source=catalog)不能在这里改地址、来源或连接器:
     * 地址一改就不是官方端点了,要改走 [addConnector](按目录字段重新生成)。
     */
    @Synchronized fun update(config: McpServerConfig): Result<McpServerConfig> {
        val old = _servers.value.firstOrNull { it.id == config.id }
        if (old != null && (old.source == McpServerConfig.SOURCE_CATALOG || config.source == McpServerConfig.SOURCE_CATALOG) &&
            (old.url != config.url || old.source != config.source || old.connectorId != config.connectorId || old.transport != config.transport)) {
            return Result.failure(IllegalArgumentException("catalog_connection_is_managed_by_connected_apps"))
        }
        return replace(config)
    }

    @Synchronized private fun replace(config: McpServerConfig): Result<McpServerConfig> {
        validate(config)?.let { return Result.failure(IllegalArgumentException(it)) }
        val next = _servers.value.map { if (it.id == config.id) config else it }
        saveConfigs(next)
        _servers.value = next
        return Result.success(config)
    }

    @Synchronized fun remove(id: String) {
        val next = _servers.value.filterNot { it.id == id }
        saveConfigs(next)
        _servers.value = next
        val secrets = loadSecrets().toMutableMap()
        val hadToken = secrets.remove(id) != null
        val hadOAuth = secrets.remove("oauth:$id") != null
        if (hadToken || hadOAuth) saveSecrets(secrets)
    }

    @Synchronized fun setEnabled(id: String, enabled: Boolean) {
        val next = _servers.value.map { if (it.id == id) it.copy(enabled = enabled) else it }
        saveConfigs(next)
        _servers.value = next
    }

    @Synchronized fun token(id: String): String? = loadSecrets()[id]?.takeIf { it.isNotBlank() }

    @Synchronized fun hasToken(id: String): Boolean = id in _savedTokenIds.value

    @Synchronized fun setToken(id: String, token: String?) {
        val secrets = loadSecrets().toMutableMap()
        val normalized = token?.trim()?.takeIf { it.isNotEmpty() }
        val changed = if (normalized == null) {
            secrets.remove(id) != null
        } else {
            secrets.put(id, normalized) != normalized
        }
        // 令牌变了,之前的连接健康状态不再作数
        if (changed) {
            saveSecrets(secrets)
            _health.update { it - id }
        }
    }

    /** 清空指定外部 MCP server 已保存的访问令牌,并清除过期的连接健康缓存。 */
    @Synchronized fun clearToken(id: String) = setToken(id, null)

    fun validate(config: McpServerConfig): String? {
        if (config.name.isBlank()) return "name is required"
        if (config.transport == "stdio") {
            if (stdio == null && officialOnly) return "stdio MCP servers are not available on this build"
            if (config.command.isBlank()) return "command is required"
            if (config.command.length > 4000) return "command is too long"
            if (config.command.any { it == '\n' || it == '\u0000' }) return "command must be one line"
            return null
        }
        val url = config.url.toHttpUrlOrNull() ?: return "invalid URL"
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return "URL must not contain user info"
        if (isBlockedHost(url.host)) return "this host is not allowed"
        if (url.scheme == "http") {
            if (!config.allowLocalHttp) return "HTTP is only allowed for local/private servers after enabling it"
            if (!isLocalHost(url.host)) return "HTTP is only allowed for local/private hosts"
        } else if (url.scheme != "https") {
            return "URL must be https (or http for a local server)"
        }
        return null
    }

    suspend fun test(
        config: McpServerConfig,
        workspace: String = SETTINGS_WORKSPACE,
        tokenOverride: String? = null,
        oauthOverride: McpOAuthTokens? = null,
        recordHealth: Boolean = true,
    ): Result<McpTestResult> {
        validate(config)?.let { return Result.failure(IllegalArgumentException(it)) }
        val headers = try {
            authHeaders(config, tokenOverride, oauthOverride, persistRefresh = recordHealth && oauthOverride == null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (recordHealth) _health.update { it + (config.id to healthFailure(e)) }
            return Result.failure(e)
        }
        val endpoint = open(config, headers, workspace, tokenOverride).getOrElse { e ->
            if (recordHealth) _health.update { it + (config.id to healthFailure(e)) }
            return Result.failure(e)
        }
        return try {
            val name = when (endpoint) {
                is HttpMcpEndpoint -> endpoint.serverName
                is LegacySseMcpEndpoint -> endpoint.serverName
                is StdioMcpEndpoint -> endpoint.serverName
                else -> null
            }
            val instructions = when (endpoint) {
                is HttpMcpEndpoint -> endpoint.instructions
                is LegacySseMcpEndpoint -> endpoint.instructions
                is StdioMcpEndpoint -> endpoint.instructions
                else -> null
            }
            config.connectorId?.let { catalog().byId(it) }?.let { connector ->
                ai.xianhuang.agent.core.cap.mcp.McpConnectFlow.verifyKeyProbe(connector, endpoint)
            }
            val result = McpTestResult(name, instructions, endpoint.tools().map { it.name })
            if (recordHealth) {
                _health.update { it + (config.id to McpHealth(true, null, result.tools, System.currentTimeMillis())) }
            }
            Result.success(result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val scrubbed = scrub(config, e, tokenOverride)
            if (recordHealth) _health.update { it + (config.id to healthFailure(scrubbed)) }
            Result.failure(scrubbed)
        } finally {
            (endpoint as? Closeable)?.close()
        }
    }

    /** 刷新所有启用 server 的状态(并行)。 */
    suspend fun testAll() = coroutineScope {
        _servers.value.filter { it.enabled }.map { config -> async { test(config) } }.awaitAll()
    }

    /**
     * 任务开头用:连上的归 [owner](任务的 [ResourceScope]),任务收尾关作用域时一起关掉;
     * 取消落在连接中途或刚连上、还没交回时也不漏(stdio server 的进程和沙箱租约跟着放掉)。
     */
    suspend fun connectionsFor(
        owner: ResourceScope,
        resultStore: ai.xianhuang.agent.core.cap.mcp.McpResultStore? = null,
        workspace: String = SETTINGS_WORKSPACE,
        budgetMs: Long = CONNECT_BUDGET_MS,
        task: List<String>? = null,
    ): McpConnections = owner.acquire(Dispatchers.IO, { c: McpConnections -> c.close() }) { connections(resultStore, workspace, budgetMs, task) }

    /**
     * 并行连接所有启用项;单个失败只记录,不抛。整段最多等 [budgetMs]:到点还没连上的这次不接,
     * 记成失败(健康状态里写明超时),不拖住任务开头;已经连上的照常用。被取消时连上的也关掉再抛。
     * [task] 给了(这次的话和前几轮用户的话)时只连和任务对得上的(见 [relevantTo]),对不上的这次不连、不算失败。
     */
    suspend fun connections(
        resultStore: ai.xianhuang.agent.core.cap.mcp.McpResultStore? = null,
        workspace: String = SETTINGS_WORKSPACE,
        budgetMs: Long = CONNECT_BUDGET_MS,
        task: List<String>? = null,
    ): McpConnections {
        val enabled = connectable().let { all -> if (task == null) all else all.filter { relevantTo(task, it) } }
        val done = ConcurrentHashMap<String, Result<McpConnection>>()
        try {
            withTimeoutOrNull(budgetMs) {
                coroutineScope {
                    enabled.map { config -> async { done[config.id] = attempt(config, resultStore, workspace) } }.awaitAll()
                }
            }
        } catch (e: Throwable) {
            done.values.forEach { r -> r.getOrNull()?.let { (it.endpoint as? Closeable)?.let { c -> runCatching { c.close() } } } }
            throw e
        }
        val late = "did not connect within ${(budgetMs + 999) / 1000} s; skipped for this task"
        val attempts = enabled.map { config ->
            config to (done[config.id] ?: Result.failure<McpConnection>(McpClientException(late)).also {
                _health.update { h -> h + (config.id to McpHealth(false, late, emptyList(), System.currentTimeMillis())) }
            })
        }
        val connected = attempts.mapNotNull { (c, r) -> r.getOrNull()?.let { c to it } }
        val failures = attempts.mapNotNull { (c, r) -> r.exceptionOrNull()?.let { c.id to (it.message ?: it.javaClass.simpleName) } }
        val closed = java.util.concurrent.atomic.AtomicBoolean(false)
        return McpConnections(
            connections = connected.map { it.second },
            // 任务收尾和它的 ResourceScope 都会关;只关一次
            close = {
                if (closed.compareAndSet(false, true)) connected.forEach { (it.second.endpoint as? Closeable)?.let { c -> runCatching { c.close() } } }
            },
            failures = failures,
        )
    }

    /** 连一个 server 并记下健康状态。 */
    private suspend fun attempt(
        config: McpServerConfig,
        resultStore: ai.xianhuang.agent.core.cap.mcp.McpResultStore?,
        workspace: String,
    ): Result<McpConnection> {
        val result = try {
            openForTask(config, workspace)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
        val connection: Result<McpConnection> = result.map { endpoint ->
            McpConnection(
                endpoint = endpoint,
                resultStore = resultStore,
                maxCostUnits = config.maxCostUnits,
                previewChars = config.previewChars,
                trust = if (config.trust == "trust-annotations") McpTrust.TrustAnnotations else McpTrust.Restricted,
                allowedTools = config.allowedTools?.toSet(),
                official = officialBinding(config),
                // 用户自己在「MCP 服务器」里填地址加的远程服务:调用放行(用户 2026-11-19 定),审批照常
                userAdded = config.source != McpServerConfig.SOURCE_CATALOG && config.connectorId == null && config.transport != "stdio",
                displayName = config.name,
            )
        }
        _health.update {
            it + (config.id to connection.fold(
                onSuccess = { c -> McpHealth(true, null, c.endpoint.tools().map { t -> t.name }, System.currentTimeMillis()) },
                onFailure = { e -> McpHealth(false, e.message ?: e.javaClass.simpleName, emptyList(), System.currentTimeMillis()) },
            ))
        }
        return connection
    }

    /**
     * 任务里用的连接:连接中途断了(SSE 流断、stdio 进程退出、会话 404)时下一次调用先重新连接握手,
     * 不让之后每次调用都等满超时。HTTP 两种传输的请求头(含 OAuth 令牌)每次请求时现取,过期按已有逻辑刷新。
     */
    private suspend fun openForTask(config: McpServerConfig, workspace: String): Result<McpEndpoint> {
        val headerSource: (suspend () -> Map<String, String>)? =
            if (config.transport == "stdio") null else ({ authHeaders(config) })
        suspend fun once() = open(config, emptyMap(), workspace, headerSource = headerSource)
        return once().map { first -> ResilientMcpEndpoint(first) { once().getOrThrow() } }
    }

    private suspend fun open(
        config: McpServerConfig,
        headers: Map<String, String>,
        workspace: String,
        tokenOverride: String? = null,
        headerSource: (suspend () -> Map<String, String>)? = null,
    ): Result<McpRpcEndpoint> =
        openRaw(config, headers, workspace, tokenOverride, headerSource)
            .let { r -> r.exceptionOrNull()?.let { Result.failure(scrub(config, it, tokenOverride)) } ?: r }

    private suspend fun openRaw(
        config: McpServerConfig,
        headers: Map<String, String>,
        workspace: String,
        tokenOverride: String? = null,
        headerSource: (suspend () -> Map<String, String>)? = null,
    ): Result<McpRpcEndpoint> = try {
        when (config.transport) {
            "stdio" -> {
                val launcher = stdio ?: throw IllegalStateException("stdio MCP servers are not available on this build")
                val argv = parseStdioCommand(config.command)
                StdioMcpEndpoint.connect(
                    serverId = config.id, command = argv, launcher = launcher, workspace = workspace,
                    timeoutSec = config.timeoutSec,
                    clientName = "Huanger", clientVersion = BuildConfig.VERSION_NAME,
                ).map { it as McpRpcEndpoint }
            }
            "http-sse" -> LegacySseMcpEndpoint.connect(
                serverId = config.id, url = effectiveUrl(config, tokenOverride), http = http,
                headers = headers, timeoutSec = config.timeoutSec,
                clientName = "Huanger", clientVersion = BuildConfig.VERSION_NAME,
                headerSource = headerSource,
            ).map { it as McpRpcEndpoint }
            else -> HttpMcpEndpoint.connect(
                serverId = config.id, url = effectiveUrl(config, tokenOverride), http = http,
                headers = headers, timeoutSec = config.timeoutSec,
                clientName = "Huanger", clientVersion = BuildConfig.VERSION_NAME,
                headerSource = headerSource,
            ).map { it as McpRpcEndpoint }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private suspend fun authHeaders(
        config: McpServerConfig,
        tokenOverride: String? = null,
        oauthOverride: McpOAuthTokens? = null,
        persistRefresh: Boolean = true,
    ): Map<String, String> {
        if (config.transport == "stdio") return emptyMap()
        return buildMap {
            putAll(config.headers)
            if (config.auth == "oauth") {
                var tokens = oauthOverride ?: oauthTokens(config.id) ?: throw McpOAuthException("oauth_login_required")
                if (!tokens.isFresh()) {
                    tokens = oauth.refresh(tokens)
                    if (persistRefresh) setOAuthTokens(config.id, tokens)
                }
                put("Authorization", "Bearer ${tokens.accessToken}")
            } else {
                (tokenOverride ?: token(config.id))?.let { key ->
                    when (val p = McpKeyPlacement.parse(config.keyPlacement) ?: McpKeyPlacement.Bearer) {
                        is McpKeyPlacement.Query -> Unit // 拼在地址里,见 [effectiveUrl]
                        else -> putAll(p.apply(config.url, key).second)
                    }
                }
            }
        }
    }

    /** 实际连接的地址:Key 放在查询参数里的,连接时才拼上;配置和健康状态里都不出现 Key。 */
    private fun effectiveUrl(config: McpServerConfig, tokenOverride: String? = null): String {
        val p = McpKeyPlacement.parse(config.keyPlacement) as? McpKeyPlacement.Query ?: return config.url
        val key = (tokenOverride ?: token(config.id))?.takeIf { it.isNotBlank() } ?: throw McpClientException("key_required")
        return p.apply(config.url, key).first
    }

    /** 错误消息里不能带上拼了 Key 的地址。 */
    private fun scrub(config: McpServerConfig, e: Throwable, tokenOverride: String? = null): Throwable {
        val key = (tokenOverride ?: token(config.id))?.takeIf { it.length >= 4 } ?: return e
        val msg = e.message ?: return e
        return if (msg.contains(key)) McpClientException(msg.replace(key, "***")) else e
    }

    /**
     * 目录官方服务的豁免:只给 source=catalog、目录里能一键连、地址(host+path)和目录端点完全一致的配置。
     * 手动添加的、改过地址的返回 null,工具照旧要 non-payment 合约(payment_auth_required)。
     */
    fun officialBinding(config: McpServerConfig): McpCatalogBinding? =
        if (config.source != McpServerConfig.SOURCE_CATALOG || config.transport == "stdio") null
        else catalog().officialBinding(config.connectorId, config.url)

    /**
     * 这条配置和任务对得上没有(上报 1a70953a:比价任务开局连了腾讯文档,没连上还在任务卡片报失败)。
     * 目录接入的按目录条目判断(见 [ai.xianhuang.agent.core.cap.mcp.McpTaskScope]);手动添加的看不出能做什么,照旧连。
     */
    fun relevantTo(task: List<String>, config: McpServerConfig): Boolean =
        ai.xianhuang.agent.core.cap.mcp.McpTaskScope.relevant(task, config.connectorId?.let { catalog().byId(it) }, config.name)

    /** 「MCP 服务器」页列的:手动添加的。 */
    fun manualServers(all: List<McpServerConfig> = _servers.value): List<McpServerConfig> =
        all.filter { it.source != McpServerConfig.SOURCE_CATALOG && it.connectorId == null }

    /** 「连接应用」页列的:从目录接入的。 */
    fun catalogServers(all: List<McpServerConfig> = _servers.value): List<McpServerConfig> =
        all.filter { it.source == McpServerConfig.SOURCE_CATALOG && it.connectorId != null }

    /** 已从目录加过的连接器:connectorId → 配置。 */
    fun connectorConfigs(): Map<String, McpServerConfig> =
        _servers.value.mapNotNull { c -> c.connectorId?.let { it to c } }.toMap()

    /**
     * 校验目录连接器字段并构造候选 [McpServerConfig],不落盘、不写密钥。
     * 用于接入流程先完成 OAuth 授权和 MCP 握手校验,全部通过后再落盘。
     */
    @Synchronized fun prepareConnector(
        connector: McpConnector,
        key: String? = null,
        fields: Map<String, String> = emptyMap(),
    ): Result<McpServerConfig> {
        if (!connector.connectable) return Result.failure(IllegalArgumentException("connector_not_supported"))
        if (connector.auth == McpConnectorAuth.Key && key.isNullOrBlank()) return Result.failure(IllegalArgumentException("key_required"))
        val method = connector.methods.first { it.usable }
        val values = method.fields.filter { it.type != ai.xianhuang.agent.core.cap.mcp.McpFieldType.Secret }
            .associate { f -> f.id to (fields[f.id]?.trim()?.takeIf { it.isNotEmpty() } ?: f.default) }
        method.fields.filter { it.type != ai.xianhuang.agent.core.cap.mcp.McpFieldType.Secret }.forEach { f ->
            f.check(values[f.id].orEmpty())?.let { return Result.failure(IllegalArgumentException("field_${f.id}_$it")) }
        }
        method.secretField?.let { f -> f.check(key.orEmpty())?.let { return Result.failure(IllegalArgumentException("key_$it")) } }
        val fresh = connectorConfig(connector, catalog().revision, values)
        val existing = _servers.value.firstOrNull { it.connectorId == connector.id }
        val candidate = existing?.copy(url = fresh.url, connectorFields = values) ?: fresh
        validate(candidate)?.let { return Result.failure(IllegalArgumentException(it)) }
        return Result.success(candidate)
    }

    /** 这条目录连接是否已存有所需凭据(免鉴权的恒为 true;OAuth 看令牌;Key 看密钥)。 */
    @Synchronized fun hasCredentials(config: McpServerConfig, connector: McpConnector): Boolean = when (connector.auth) {
        McpConnectorAuth.None -> true
        McpConnectorAuth.Key -> !token(config.id).isNullOrBlank()
        McpConnectorAuth.OAuthDcr, McpConnectorAuth.OAuthClient -> oauthTokens(config.id) != null
    }

    /** 记录一条已验证成功的健康状态(先验后存时在落盘后写入)。 */
    fun recordHealthy(id: String, tools: List<String>) {
        _health.update { it + (id to McpHealth(true, null, tools, System.currentTimeMillis())) }
    }

    /**
     * 从目录加一个连接器。同一个连接器已经加过时不再加第二条,返回已有的那条(Key 类会换成新填的 Key,
     * 字段改了地址跟着改)。即将支持/隐藏的不能加;Key 类必须给 [key];[fields] 是表单里的非密字段,
     * 按目录声明校验(没填的取默认值)。
     */
    @Synchronized fun addConnector(
        connector: McpConnector,
        key: String? = null,
        fields: Map<String, String> = emptyMap(),
    ): Result<McpServerConfig> {
        val candidate = prepareConnector(connector, key, fields).getOrElse { return Result.failure(it) }
        _servers.value.firstOrNull { it.connectorId == connector.id }?.let { existing ->
            if (connector.auth == McpConnectorAuth.Key) setToken(existing.id, key)
            if (existing.url != candidate.url || existing.connectorFields != candidate.connectorFields) {
                return replace(existing.copy(url = candidate.url, connectorFields = candidate.connectorFields))
            }
            return Result.success(existing)
        }
        return add(candidate, key?.takeIf { connector.auth == McpConnectorAuth.Key })
    }

    /** 接入/换 Key 没验证通过时恢复原来那条(配置和 Key 都回到改之前)。 */
    @Synchronized fun restoreConnector(previous: McpServerConfig, token: String?) {
        replace(previous)
        setToken(previous.id, token)
    }

    /** 断开连接器:删配置,连同 Key 和 OAuth 令牌。 */
    @Synchronized fun removeConnector(connectorId: String) {
        _servers.value.filter { it.connectorId == connectorId }.forEach { remove(it.id) }
        _health.update { h -> h.filterKeys { id -> _servers.value.any { it.id == id } } }
    }

    companion object Connectors {
        /**
         * Tailscale 这类组网工具给设备分的 CGNAT 网段 100.64.0.0/10(100.64.x.x–100.127.x.x),也认 IPv4 映射写法 `::ffff:`。
         * 流量在组网层已经加密,用户勾了「允许本地 http」时按私有地址放行(移植上游 Mika #635)。
         */
        internal fun isMeshHost(host: String): Boolean {
            val h = host.trim().removePrefix("[").removeSuffix("]").lowercase().removePrefix("::ffff:")
            val parts = h.split('.')
            if (parts.size != 4) return false
            val n = parts.map { p -> p.takeIf { it.isNotEmpty() && it.length <= 3 && it.all(Char::isDigit) }?.toInt()?.takeIf { it <= 255 } ?: return false }
            return n[0] == 100 && n[1] in 64..127
        }

        /** 目录条目 → 配置;id 由目录 id 派生,跨重装稳定。 */
        fun connectorConfig(
            connector: McpConnector,
            catalogRevision: Int = 0,
            fields: Map<String, String> = emptyMap(),
        ): McpServerConfig = McpServerConfig(
            id = "connector-${connector.id}",
            name = connector.name,
            url = connector.resolveUrl(defaultFields(connector) + fields) ?: connector.url,
            transport = connector.transport,
            auth = if (connector.auth == McpConnectorAuth.OAuthDcr) "oauth" else "token",
            allowedTools = connector.allowedTools,
            connectorId = connector.id,
            keyPlacement = connector.key?.placement,
            headers = connector.headers,
            source = McpServerConfig.SOURCE_CATALOG,
            catalogRevision = catalogRevision,
            connectorFields = fields,
        )

        private fun defaultFields(connector: McpConnector): Map<String, String> =
            connector.methods.flatMap { it.fields }.filter { it.default.isNotEmpty() }.associate { it.id to it.default }

        /** 设置页测试 stdio server 时用的沙箱工作区;任务里用对话 ID。 */
        const val SETTINGS_WORKSPACE = "mcp-settings"
        /**
         * 任务开头连接外部 server 最多等这么久(所有 server 一起算)。单个 server 自己的超时可以长到几分钟,
         * 那是给工具调用的;开头只是握手,慢的这次先不接,不让任务一直停在「准备中」。沙箱里的 stdio server 要起 PRoot,留得宽一点。
         */
        const val CONNECT_BUDGET_MS = 15_000L
    }

    @Synchronized fun oauthTokens(id: String): McpOAuthTokens? =
        loadSecrets()["oauth:$id"]?.let { runCatching { tokenJson.decodeFromString<McpOAuthTokens>(it) }.getOrNull() }

    @Synchronized fun setOAuthTokens(id: String, tokens: McpOAuthTokens) {
        val secrets = loadSecrets().toMutableMap()
        secrets["oauth:$id"] = tokenJson.encodeToString(tokens)
        saveSecrets(secrets)
    }

    @Synchronized fun clearOAuth(id: String) {
        val secrets = loadSecrets().toMutableMap()
        if (secrets.remove("oauth:$id") != null) saveSecrets(secrets)
    }

    /**
     * OAuth 2.1 登录:发现授权服务器 → 动态注册本机回调 → 打开浏览器 → 等回调换令牌。
     * [openBrowser] 在登录开始时调用一次(由 UI 打开系统浏览器);整个流程最多等 5 分钟。
     * [persist] 为 false 时只返回换到的令牌,由调用方在后续 MCP 握手成功后统一落盘。
     */
    suspend fun authorize(
        config: McpServerConfig,
        persist: Boolean = true,
        openBrowser: (String) -> Unit,
    ): Result<McpOAuthTokens> {
        validate(config)?.let { return Result.failure(IllegalArgumentException(it)) }
        val serverUrl = config.url.toHttpUrlOrNull() ?: return Result.failure(IllegalArgumentException("invalid URL"))
        return try {
            // 用 /oauth/callback(飞书等国内 DCR 接受 /oauth/callback、拒绝 /auth/callback)
            Result.success(LoopbackCallback.open(path = LoopbackCallback.OAUTH_PATH).use { callback ->
                val server = oauth.discover(serverUrl)
                val redirect = callback.redirectUri(LoopbackCallback.HOST)
                // 目录给了预注册 client 的用它,否则动态注册
                val client = config.connectorId?.let { catalog().byId(it) }?.methods
                    ?.firstOrNull { (it.type == ai.xianhuang.agent.core.cap.mcp.McpAuthType.App || it.type == ai.xianhuang.agent.core.cap.mcp.McpAuthType.OAuth) && !it.dcr && !it.clientId.isNullOrBlank() }
                val registration = client?.let { ai.xianhuang.agent.core.cap.mcp.McpOAuthRegistration(it.clientId!!, null) }
                    ?: oauth.register(server, redirect)
                val attempt = oauth.newAttempt(redirect)
                openBrowser(oauth.authorizeUrl(server, registration, attempt, server.resource))
                var tokens: McpOAuthTokens? = null
                var failure: Exception? = null
                callback.await(
                    timeoutMs = 5 * 60_000L,
                    accept = { it["state"] == attempt.state },
                ) { params ->
                    try {
                        val error = oauth.readCallbackError(params, attempt)
                        if (error != null) {
                            failure = error
                            oauthPage(false)
                        } else {
                            tokens = oauth.exchange(server, registration, oauth.readCode(params, attempt), attempt, server.resource)
                            if (persist) tokens?.let { setOAuthTokens(config.id, it) }
                            oauthPage(true)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failure = e
                        oauthPage(false)
                    }
                } ?: throw McpOAuthException("oauth_timeout")
                failure?.let { throw it }
                tokens ?: throw McpOAuthException("oauth_no_token")
            })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun healthFailure(e: Throwable): McpHealth =
        McpHealth(false, e.message ?: e.javaClass.simpleName, emptyList(), System.currentTimeMillis())

    private fun oauthPage(ok: Boolean): String {
        // 回到闲晃:自定义 scheme 只把界面拉回前台(MainActivity 的 intent-filter),不带任何数据
        val back = "${BuildConfig.APPLICATION_ID}.connect://done"
        val head = "<html><head><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"></head>" +
            "<body style=\"font-family:sans-serif;padding:24px\">"
        val link = "<p><a href=\"$back\" style=\"display:inline-block;padding:12px 20px;background:#1f6feb;color:#fff;" +
            "border-radius:10px;text-decoration:none\">返回闲晃 / Back to Huanger</a></p>" +
            "<script>setTimeout(function(){location.href='$back'},600)</script></body></html>"
        return if (ok) "$head<h3>授权成功</h3><p>Sign-in complete.</p>$link"
        else "$head<h3>授权没有完成</h3><p>Sign-in failed. Return to Huanger and try again.</p>$link"
    }

    private fun loadServers(): List<McpServerConfig> = runCatching {
        if (!file.isFile) emptyList()
        else json.decodeFromString<List<McpServerConfig>>(file.readText())
    }.getOrDefault(emptyList())

    private fun saveConfigs(configs: List<McpServerConfig>) = atomicWrite(file) { json.encodeToString(configs) }

    private fun loadSecrets(): Map<String, String> = runCatching {
        if (!secretsFile.isFile) emptyMap()
        else {
            val text = String(cipher.decrypt(secretsFile.readBytes()), Charsets.UTF_8)
            val obj = Json.parseToJsonElement(text).jsonObject
            obj.entries.associate { (k, v) -> k to v.jsonPrimitive.content }
        }
    }.getOrDefault(emptyMap())

    private fun saveSecrets(secrets: Map<String, String>) {
        val text = JsonObject(secrets.mapValues { JsonPrimitive(it.value) }).toString()
        atomicWriteBytes(secretsFile) { cipher.encrypt(text.toByteArray(Charsets.UTF_8)) }
        _savedTokenIds.value = tokenIdsFrom(secrets)
    }

    private fun tokenIdsFrom(secrets: Map<String, String>): Set<String> =
        secrets.entries
            .filter { (k, v) -> !k.startsWith("oauth:") && v.isNotBlank() }
            .mapTo(mutableSetOf()) { it.key }

    private fun atomicWrite(target: File, text: () -> String) {
        atomicWriteBytes(target) { text().toByteArray(Charsets.UTF_8) }
    }

    private fun atomicWriteBytes(target: File, bytes: () -> ByteArray) {
        dir.mkdirs()
        val tmp = File(target.path + ".tmp")
        tmp.writeBytes(bytes())
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private fun isLocalHost(host: String): Boolean =
        host == "localhost" || host == "127.0.0.1" || host == "::1" ||
            host.startsWith("10.") || host.startsWith("192.168.") ||
            Regex("^172\\.(1[6-9]|2[0-9]|3[01])\\.").containsMatchIn(host) ||
            isMeshHost(host)

    private fun isBlockedHost(host: String): Boolean =
        host == "169.254.169.254" || host == "metadata.google.internal" ||
            host.startsWith("169.254.") || host == "0.0.0.0" || host == "::" || host == "[::]" ||
            host.startsWith("fd00:ec2:") || host.startsWith("fe80:")
}
