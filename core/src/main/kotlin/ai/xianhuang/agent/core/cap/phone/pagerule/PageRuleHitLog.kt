package ai.xianhuang.agent.core.cap.phone.pagerule

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File

/**
 * 页面规则命中的本地日志:每次真点了一下记一行(规则 id、包名、点的那个按钮的字、时间),不记屏幕上的其它内容。
 * 只留本机,最多 [maxLines] 行(超过时丢掉最早的一半)。
 */
class PageRuleHitLog(private val file: File, private val maxLines: Int = 2_000) {
    data class Hit(val ruleId: String, val packageName: String, val label: String, val atMs: Long)

    @Synchronized fun append(hit: Hit) {
        file.parentFile?.mkdirs()
        val line = buildJsonObject {
            put("rule", hit.ruleId)
            put("pkg", hit.packageName)
            put("label", hit.label.take(MAX_LABEL))
            put("at", hit.atMs)
        }.toString()
        file.appendText(line + "\n")
        if (++sinceTrim >= TRIM_EVERY) trim()
    }

    /** 最近的 [limit] 条,新的在前。 */
    @Synchronized fun recent(limit: Int = 50): List<Hit> {
        if (!file.isFile) return emptyList()
        return file.readLines().asReversed().asSequence().mapNotNull(::parse).take(limit).toList()
    }

    @Synchronized fun clear() { file.delete() }

    private var sinceTrim = 0

    private fun trim() {
        sinceTrim = 0
        val lines = file.readLines()
        if (lines.size <= maxLines) return
        val keep = lines.takeLast(maxLines / 2)
        val tmp = File(file.path + ".tmp")
        tmp.writeText(keep.joinToString("\n", postfix = "\n"))
        if (!tmp.renameTo(file)) { file.writeText(tmp.readText()); tmp.delete() }
    }

    private fun parse(line: String): Hit? = runCatching {
        val o: JsonObject = Json.parseToJsonElement(line).jsonObject
        fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
        Hit(s("rule")!!, s("pkg")!!, s("label").orEmpty(), (o["at"] as JsonPrimitive).longOrNull!!)
    }.getOrNull()

    companion object {
        private const val MAX_LABEL = 24
        private const val TRIM_EVERY = 100
    }
}
