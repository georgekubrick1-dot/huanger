package ai.xianhuang.agent.settings

import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.core.cap.mcp.McpConnectorCatalog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 「连接应用」目录:打包的一份 + 后端 `GET /v1/huanger/connectors/catalog` 下发的一份,取修订号大的
 * ([McpConnectorCatalog.newer])。App 启动时拉一次,拿到能解析、修订号更高的就落盘并换上;
 * 失败、格式更新(App 不认)、比打包的旧都用打包的。新增一个 MCP 只改后端的目录 JSON,不发版。
 */
class ConnectorCatalogStore(
    private val file: File,
    private val baseUrl: () -> String,
    private val http: OkHttpClient = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build(),
    private val bundled: McpConnectorCatalog = McpConnectorCatalog.bundled(),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _catalog = MutableStateFlow(McpConnectorCatalog.newer(bundled, runCatching { file.takeIf { it.isFile }?.readText() }.getOrNull()))
    val catalog: StateFlow<McpConnectorCatalog> = _catalog.asStateFlow()

    fun current(): McpConnectorCatalog = _catalog.value

    fun refresh() {
        scope.launch { runCatching { fetch() } }
    }

    /** 拉一次远程目录;换上了返回 true。 */
    internal fun fetch(): Boolean {
        val req = Request.Builder().url(baseUrl() + PATH)
            .header("User-Agent", "Huanger/${BuildConfig.VERSION_NAME}")
            .header("Accept", "application/json").get().build()
        val text = http.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null } ?: return false
        return accept(text)
    }

    /** 收下一份远程目录文本:比现在用的修订号更高才换,并落盘(下次启动先用它)。 */
    @Synchronized internal fun accept(text: String): Boolean {
        val next = McpConnectorCatalog.newer(bundled, text)
        if (next === bundled || next.revision <= _catalog.value.revision) return false
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) { file.writeText(text); tmp.delete() }
        _catalog.value = next
        return true
    }

    companion object {
        /** 相对 [ai.xianhuang.agent.account.HuangerAccount] 的 base(`…/v1/huanger`)。 */
        const val PATH = "/connectors/catalog"
    }
}
