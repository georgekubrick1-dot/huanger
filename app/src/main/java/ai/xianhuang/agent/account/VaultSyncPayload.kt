package ai.xianhuang.agent.account

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * `vault` 包的内层(契约 4.5)。条目的 `sealed` 是封给 VPK 的,后台同步只搬运,不解开。
 * 本机条目只有一个种类字段 `kind`([ai.xianhuang.agent.core.vault.VaultKind.wire]);云端是 `type`(`digits`/`text`)+ `category`,
 * 映射见 [toCloud]/[fromCloud]。
 */
internal data class VaultSyncPayload(val updatedAt: Long, val vkid: String, val entries: List<Entry>) {
    data class Entry(val name: String, val purpose: String?, val type: String?, val category: String?, val updatedAt: Long, val sealed: ByteArray?) {
        val deleted: Boolean get() = sealed == null
    }

    fun json(): JsonObject = buildJsonObject {
        put("v", 1); put("updatedAt", updatedAt); put("vkid", vkid)
        put("entries", JsonArray(entries.map { e -> buildJsonObject {
            put("name", e.name)
            if (e.sealed == null) { put("deleted", true); put("updatedAt", e.updatedAt) }
            else {
                e.purpose?.let { put("purpose", it) }; put("type", e.type ?: "digits"); e.category?.let { put("category", it) }
                put("updatedAt", e.updatedAt); put("sealed", E2eCodec.b64(e.sealed))
            }
        } }))
    }

    companion object {
        const val MAX_ENTRIES = 200
        private const val DIGITS = "digits"
        private const val TEXT = "text"

        /** 本机 kind → 云端 (type, category):数字密码是 `digits`、没有 category;其余是 `text` + 种类名。 */
        fun toCloud(kind: String?): Pair<String, String?> = if (kind == null || kind == DIGITS) DIGITS to null else TEXT to kind

        /** 云端 (type, category) → 本机 kind:有认得的 category 用它;`text` 没有 category 当字母密码;其余(含 `digits`)当数字密码。 */
        fun fromCloud(type: String?, category: String?): String {
            ai.xianhuang.agent.core.vault.VaultKind.of(category)?.let { return it.wire }
            return if (type == TEXT) ai.xianhuang.agent.core.vault.VaultKind.Password.wire else DIGITS
        }

        const val MAX_TOMBS = 500

        fun parse(text: String): VaultSyncPayload = parse(Json.parseToJsonElement(text).jsonObject)

        fun parse(o: JsonObject): VaultSyncPayload {
            if ((o["v"] as? JsonPrimitive)?.intOrNull != 1) throw E2eFormat("vault version")
            val at = (o["updatedAt"] as? JsonPrimitive)?.longOrNull ?: throw E2eFormat("vault updatedAt")
            val vkid = (o["vkid"] as? JsonPrimitive)?.contentOrNull ?: throw E2eFormat("vault vkid")
            val entries = (o["entries"] as? JsonArray).orEmpty().mapNotNull { el ->
                val e = el as? JsonObject ?: return@mapNotNull null
                fun s(k: String) = (e[k] as? JsonPrimitive)?.contentOrNull
                val name = s("name") ?: return@mapNotNull null
                val upd = (e["updatedAt"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
                if ((e["deleted"] as? JsonPrimitive)?.booleanOrNull == true) Entry(name, null, null, null, upd, null)
                else Entry(name, s("purpose"), s("type"), s("category"), upd, runCatching { E2eCodec.unb64(s("sealed")!!) }.getOrNull() ?: return@mapNotNull null)
            }
            return VaultSyncPayload(at, vkid, entries)
        }
    }
}
