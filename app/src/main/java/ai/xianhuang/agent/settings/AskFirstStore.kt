package ai.xianhuang.agent.settings

import ai.xianhuang.agent.core.action.AskFirst
import ai.xianhuang.agent.core.action.AskFirstGrants
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.*

/**
 * 「以后都允许」的记录(先问用户关卡,ADR 0030):按类别(`permission:location`、`toggle:bluetooth`、`delete_reminder`…)记,
 * 设置页「以后都允许的事」里看得到、能撤销。
 *
 * 每条记 [Entry.at](最后一次改动的时间)和 [Entry.granted];撤销留一条 granted=false 的记录(墓碑),
 * 云同步时按类别比 at,新的赢,这样一台手机撤销了,另一台不会再把它同步回来。
 */
class AskFirstStore(
    private val file: File,
    /** 晃儿替各应用点过的系统授权(「应用权限」页);只存本机,不上云。 */
    private val systemFile: File = File(file.parentFile, file.nameWithoutExtension + "-system.json"),
    private val now: () -> Long = System::currentTimeMillis,
    /**
     * 「允许晃儿智能授权」总开关(0.7.2.2,默认开):文件里是 `1` / `0`,没有文件就是开。只存本机、不上云
     * (和解除限制一样,是这台手机上的安全设置)。
     */
    private val smartFile: File = File(file.parentFile, file.nameWithoutExtension + "-smart"),
) : AskFirstGrants {
    data class Entry(val category: String, val granted: Boolean, val at: Long)

    /**
     * 一条系统授权记录:[app] 应用(读不出为空串)在系统层对 [permission] 拿到的档位 [scope];
     * [by] 是晃儿凭什么点的:`once` 允许点一次、`always` 以后都允许(旧版)、`unlocked` 解除限制、`smart` 智能授权(0.7.2.2)。同一应用同一权限只留最新一条。
     */
    data class SystemGrant(val app: String, val permission: String, val scope: AskFirst.GrantScope, val by: String, val at: Long) {
        val key: String get() = "$app|$permission"
    }

    private val system = MutableStateFlow(loadSystem())
    /** 系统授权记录,新的在前。 */
    val systemGrants = system.asStateFlow()

    @Synchronized override fun recordSystemGrant(app: String?, permission: String, scope: AskFirst.GrantScope, byHuanger: String) {
        val g = SystemGrant(app?.trim().orEmpty().take(30), permission.take(40), scope, byHuanger.take(16), now())
        val next = (listOf(g) + system.value.filter { it.key != g.key }).take(MAX_SYSTEM)
        runCatching {
            systemFile.parentFile?.mkdirs()
            val tmp = File(systemFile.parentFile, systemFile.name + ".tmp")
            tmp.writeText(encodeSystem(next).toString())
            Files.move(tmp.toPath(), systemFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
        system.value = next
    }

    private fun loadSystem(): List<SystemGrant> {
        if (!systemFile.exists()) return emptyList()
        return runCatching { decodeSystem(Json.parseToJsonElement(systemFile.readText())) }.getOrDefault(emptyList())
    }

    private val smart = MutableStateFlow(loadSmart())
    /** 「允许晃儿智能授权」此刻开没开。 */
    val smartGrantOn = smart.asStateFlow()

    override fun smartGrant(): Boolean = smart.value

    @Synchronized override fun setSmartGrant(on: Boolean) {
        if (smart.value == on && smartFile.exists()) return
        runCatching {
            smartFile.parentFile?.mkdirs()
            val tmp = File(smartFile.parentFile, smartFile.name + ".tmp")
            tmp.writeText(if (on) "1" else "0")
            Files.move(tmp.toPath(), smartFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
        smart.value = on
    }

    // 读不出(文件坏了)按关:多问一次,不因为文件坏了多放行
    private fun loadSmart(): Boolean =
        if (!smartFile.exists()) SMART_DEFAULT else runCatching { smartFile.readText().trim() == "1" }.getOrDefault(false)

    /**
     * 晃儿以后可以替 [app] 自动授予的权限类别(应用授权列表「以后允许智能授权的」):总开关开着时,
     * 按 App 场景的([ai.xianhuang.agent.core.action.SmartGrant]) + 旧版对所有应用选过「以后都允许」的权限类别;关着为空。
     */
    fun smartFor(app: String?): Set<String> = if (!smart.value) emptySet() else
        ai.xianhuang.agent.core.action.SmartGrant.permissionsFor(app) + grantedPermissions()

    /** 旧版「以后都允许晃儿替我点…权限」留下的权限类别(对所有应用,0.7.2.2 起并入智能授权,总开关开着才算数)。 */
    fun grantedPermissions(): Set<String> =
        mutable.value.values.filter { it.granted && it.category.startsWith("permission:") }.map { it.category.removePrefix("permission:") }.toSet()

    private val mutable = MutableStateFlow(load())
    /** 全部记录(含撤销的墓碑),按类别。 */
    val entries = mutable.asStateFlow()

    /** 现在算数的「以后都允许」,新的在前。 */
    fun grantedList(): List<Entry> = mutable.value.values.filter { it.granted }.sortedByDescending { it.at }

    override fun granted(category: String): Boolean = mutable.value[category]?.granted == true

    @Synchronized override fun grant(category: String) = set(category, true)

    @Synchronized fun revoke(category: String) { if (granted(category)) set(category, false) }

    @Synchronized fun revokeAll() {
        val t = now()
        persist(mutable.value.mapValues { (_, e) -> if (e.granted) e.copy(granted = false, at = t) else e })
    }

    /** 和云端那份合并:同一类别取时间新的那条。返回合并后有没有变。 */
    @Synchronized fun merge(remote: Collection<Entry>): Boolean {
        val next = merged(mutable.value, remote)
        if (next == mutable.value) return false
        persist(next)
        return true
    }

    private fun set(category: String, granted: Boolean) {
        persist(mutable.value + (category to Entry(category, granted, now())))
    }

    private fun persist(next: Map<String, Entry>) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(encode(next.values).toString())
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        mutable.value = next
    }

    private fun load(): Map<String, Entry> {
        if (!file.exists()) return emptyMap()
        // 读坏了当作什么都没允许过:每次都问,不会因为文件坏了多放行
        return runCatching { decode(Json.parseToJsonElement(file.readText())).associateBy { it.category } }.getOrDefault(emptyMap())
    }

    companion object {
        const val VERSION = 1
        const val MAX_SYSTEM = 200
        /** 「允许晃儿智能授权」默认开(0.7.2.2 用户要求)。 */
        const val SMART_DEFAULT = true

        fun encodeSystem(list: List<SystemGrant>): JsonObject = buildJsonObject {
            put("version", VERSION)
            put("items", JsonArray(list.map { g ->
                buildJsonObject { put("app", g.app); put("permission", g.permission); put("scope", g.scope.name); put("by", g.by); put("at", g.at) }
            }))
        }

        fun decodeSystem(json: JsonElement): List<SystemGrant> =
            json.jsonObject["items"]?.jsonArray.orEmpty().mapNotNull { e ->
                val x = e.jsonObject
                val scope = x["scope"]?.jsonPrimitive?.contentOrNull?.let { n -> AskFirst.GrantScope.entries.firstOrNull { it.name == n } } ?: return@mapNotNull null
                SystemGrant(x["app"]?.jsonPrimitive?.contentOrNull.orEmpty(), x["permission"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null,
                    scope, x["by"]?.jsonPrimitive?.contentOrNull.orEmpty(), x["at"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null)
            }.sortedByDescending { it.at }

        fun merged(local: Map<String, Entry>, remote: Collection<Entry>): Map<String, Entry> {
            val out = local.toMutableMap()
            for (r in remote) {
                val l = out[r.category]
                // 同一时刻两边不一样时取「没允许」:拿不准就多问一次
                if (l == null || r.at > l.at || (r.at == l.at && !r.granted)) out[r.category] = r
            }
            return out
        }

        fun encode(entries: Collection<Entry>): JsonObject = buildJsonObject {
            put("version", VERSION)
            put("items", JsonArray(entries.sortedBy { it.category }.map { e ->
                buildJsonObject { put("category", e.category); put("granted", e.granted); put("at", e.at) }
            }))
        }

        fun decode(json: JsonElement): List<Entry> {
            val o = json.jsonObject
            require((o["version"]?.jsonPrimitive?.intOrNull ?: VERSION) == VERSION)
            return o["items"]?.jsonArray.orEmpty().mapNotNull { e ->
                val x = e.jsonObject
                val c = x["category"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it.length <= 80 } ?: return@mapNotNull null
                Entry(c, x["granted"]?.jsonPrimitive?.booleanOrNull ?: return@mapNotNull null, x["at"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null)
            }
        }
    }
}
