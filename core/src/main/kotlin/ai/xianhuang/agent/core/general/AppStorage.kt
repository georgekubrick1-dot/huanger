package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.action.PhoneFillGuard
import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.Observation
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.fail
import ai.xianhuang.agent.core.tool.int
import ai.xianhuang.agent.core.tool.okObj
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 一个应用的存储占用;[dataBytes] 已包含 [cacheBytes],所以总量是安装包加数据,缓存不重复计。
 * [system] 是不是系统自带的(含更新过的系统 App),读不到为 null。
 */
data class StorageRow(
    val pkg: String, val app: String, val appBytes: Long, val dataBytes: Long, val cacheBytes: Long, val system: Boolean? = null,
) {
    val totalBytes get() = appBytes + dataBytes
}

/** 读不了应用存储占用的原因([code] 是给模型的错误码),不是「没读到东西」。 */
class AppStorageUnavailable(val code: String, message: String) : Exception(message)

/** 一个包没查到占用;[kind] 是原因的简名(异常类名一类),记进结果的 failures。 */
class StorageQueryFailed(val kind: String) : Exception(kind)

/**
 * App 一侧读已装应用存储占用的入口:返回 [storageReport] 的结果。
 * 整个读不了时抛 [AppStorageUnavailable];系统不让读时抛 [SecurityException]。
 */
fun interface AppStorageSource {
    suspend fun read(limit: Int): JsonObject
}

/** 和手机「设置 › 存储」一样按 10 的幂算:1 GB = 10^9 字节。 */
fun storageSize(bytes: Long): String = when {
    bytes >= 1_000_000_000L -> "${Math.round(bytes / 1e8) / 10.0} GB"
    bytes >= 1_000_000L -> "${Math.round(bytes / 1e6)} MB"
    else -> "${Math.round(bytes / 1e3)} KB"
}

/**
 * 已装应用列表里只看得到自己时不算读到:任何安卓上至少还有系统组件(android、系统界面等)。
 * 抛 [SecurityException],工具据此报 permission_missing,不把只有自己的列表当结果。(移植 Mika #1330)
 */
fun <T> requireOtherApps(installed: List<T>, ownPackage: String, name: (T) -> String): List<T> {
    if (installed.none { name(it) != ownPackage }) throw SecurityException(
        "Android shows only 闲晃 itself in the installed-apps list: reading the app list is not allowed on this phone.",
    )
    return installed
}

/**
 * 逐个查已装应用的存储占用,按总量倒序取前 [limit] 项;[describe] 只对取出来的这几项补应用名等(逐个包取名字慢)。
 * 查某个包被系统拒绝([SecurityException])时直接抛出,由工具报 permission_missing,不返回残缺的列表;
 * 别的失败记下来照常往下。几百个包各一次调用,每个之前看一眼任务是否已取消。(移植 Mika #1295)
 */
suspend fun <T> storageReport(
    installed: List<T>,
    limit: Int,
    name: (T) -> String,
    describe: suspend (StorageRow) -> StorageRow = { it },
    query: suspend (T) -> StorageRow,
): JsonObject {
    val rows = ArrayList<StorageRow>(installed.size)
    val failures = mutableListOf<JsonObject>()
    for (info in installed) {
        currentCoroutineContext().ensureActive()
        try {
            rows += retryStorageQuery { query(info) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            throw e
        } catch (e: AppStorageUnavailable) {
            throw e
        } catch (e: Exception) {
            failures += buildJsonObject {
                put("package", name(info))
                put("error", (e as? StorageQueryFailed)?.kind ?: e.javaClass.simpleName)
            }
        }
    }
    val ranked = rows.sortedByDescending { it.totalBytes }.take(limit).map {
        currentCoroutineContext().ensureActive()
        describe(it)
    }
    return okObj {
        put("scanned_packages", installed.size)
        put("readable_packages", rows.size)
        put("failed_packages", failures.size)
        put("returned", ranked.size)
        put("apps", JsonArray(ranked.map { r ->
            buildJsonObject {
                put("package", r.pkg)
                put("app", PhoneFillGuard.maskLabel(r.app))
                r.system?.let { put("system", it) }
                put("total", storageSize(r.totalBytes))
                put("app_size", storageSize(r.appBytes))
                put("data", storageSize(r.dataBytes))
                put("cache", storageSize(r.cacheBytes))
                put("total_bytes", r.totalBytes)
            }
        }))
        if (failures.isNotEmpty()) put("failures", JsonArray(failures.take(3)))
        put("unit", "GB = 10^9 bytes, as the phone's Settings shows; total = app_size + data, and data already includes cache")
    }
}

/** 系统存储统计初始化期间,第一次查询包可能暂时失败,最多重试一次;被系统拒绝、整个读不了、已取消的重试也没用,直接抛出。 */
inline fun <T> retryStorageQuery(query: () -> T): T = try {
    query()
} catch (e: CancellationException) {
    throw e
} catch (e: SecurityException) {
    throw e
} catch (e: AppStorageUnavailable) {
    throw e
} catch (_: Exception) {
    query()
}

const val APP_STORAGE = "system_app_storage"

/**
 * 读已装应用各占多少存储,按总占用从大到小:「哪个 App 最占空间」「怎么腾空间」「该卸哪个」这类问题直接读系统的统计,
 * 不去设置里一页页翻。只读、不动屏幕;不卸载、不清缓存。
 */
internal object AppStorage : AgentTool {
    override val verb = Verb.AppStorage
    override val label = "读应用存储占用"
    override val risk = Risk.Read
    override val def = ToolDef(
        APP_STORAGE, Prompts.tool(APP_STORAGE),
        mapOf("limit" to int("How many of the largest apps to return (default $DEFAULT_LIMIT).", 1, MAX_LIMIT)),
        emptyList(),
    )

    override fun available(ctx: ToolContext) = ctx.config.appStorage != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val limit = a.int("limit", 1, MAX_LIMIT) ?: DEFAULT_LIMIT
        return try {
            ToolExecution(ctx.config.appStorage!!.read(limit))
        } catch (e: CancellationException) {
            throw e
        } catch (e: AppStorageUnavailable) {
            fail(e.code, e.message.orEmpty())
        } catch (e: SecurityException) {
            fail("permission_missing", "The system refused to give per-app storage figures (${e.message.orEmpty().take(200)}). No app storage was read; the phone's Settings › Storage page still shows it.")
        }
    }

    override fun observations(o: JsonObject, r: ToolExecution, log: ai.xianhuang.agent.core.tool.EvidenceLog): List<Observation> {
        if (!ai.xianhuang.agent.core.tool.StatusRead.okTrue(r.content)) return emptyList()
        val c = r.content
        fun JsonObject.v(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
        // 证据按用户看到的说法写(「微信:总占用 12.3 GB」),核查按「名字 + 数值」对得上回答;整数 GB 两种写法各给一份
        fun size(s: String?) = s?.let { if (it.endsWith(".0 GB")) "${it.removeSuffix(".0 GB")} GB($it)" else it }
        val lines = (c["apps"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map { a ->
            val system = when ((a["system"] as? JsonPrimitive)?.booleanOrNull) { true -> ",系统自带"; else -> "" }
            "${a.v("app")}(${a.v("package")}$system):总占用 ${size(a.v("total"))},安装包 ${size(a.v("app_size"))},数据 ${size(a.v("data"))}(其中缓存 ${size(a.v("cache"))})"
        }
        val head = "应用存储占用(按总占用从大到小,列出 ${c.v("returned")} 个;共 ${c.v("scanned_packages")} 个包,读到 ${c.v("readable_packages")} 个)"
        return listOf(Observation(ObsKind.Fact, (listOf(head) + lines).joinToString("\n"), source = "device"))
    }

    const val DEFAULT_LIMIT = 50
    const val MAX_LIMIT = 200
}
