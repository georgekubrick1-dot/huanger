package ai.xianhuang.agent.core.cap.phone.pagerule

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 0.7.3 D-2: 随包生产 `core/src/main/resources/page-rules/page-rules.json` 已剥离全部 47 条 `enabled: false` 禁用流
 * (仅保留 7 条启用流, 与后端 rev 30 对齐)。此处仅在测试侧按需合并归档的 47 条提示/历史流, 供 `AssistExport` 导出既有
 * `followable=false` 提示路书与既有离线流单测使用, 绝不打进生产包。
 */
internal object LegacyPageRules {
    private const val RESOURCE = "/page-rules-legacy/page-rules-legacy-flows.json"
    private val json = Json { prettyPrint = false }

    private fun legacyFlowsByPackage(): Map<String, List<JsonObject>> {
        val text = requireNotNull(LegacyPageRules::class.java.getResource(RESOURCE)?.readText()) {
            "missing test fixture $RESOURCE"
        }
        val root = json.parseToJsonElement(text).jsonObject
        return root["apps"]?.jsonArray.orEmpty().associate { appEl ->
            val obj = appEl.jsonObject
            obj["package"]!!.jsonPrimitive.content to obj["flows"]?.jsonArray.orEmpty().map { it.jsonObject }
        }
    }

    /** 将归档的 47 条禁用流合入给定的 `page-rules.json` 原文, 供 `AssistExport` 与测试解析。 */
    fun mergedJson(bundledRulesText: String): String {
        val extra = legacyFlowsByPackage()
        val root = json.parseToJsonElement(bundledRulesText).jsonObject
        val mergedApps = root["apps"]?.jsonArray.orEmpty().map { appEl ->
            val obj = appEl.jsonObject
            val pkg = obj["package"]!!.jsonPrimitive.content
            val added = extra[pkg].orEmpty()
            if (added.isEmpty()) appEl
            else {
                val existing = obj["flows"]?.jsonArray.orEmpty()
                val existingIds = existing.mapNotNull { (it.jsonObject["id"] as? JsonPrimitive)?.content }.toSet()
                val combined = existing + added.filter { (it["id"] as? JsonPrimitive)?.content !in existingIds }
                buildJsonObject {
                    for ((k, v) in obj) {
                        if (k != "flows") put(k, v)
                    }
                    put("flows", JsonArray(combined))
                }
            }
        }
        val mergedRoot = buildJsonObject {
            for ((k, v) in root) {
                if (k != "apps") put(k, v)
            }
            put("apps", JsonArray(mergedApps))
        }
        return mergedRoot.toString()
    }

    private val cached: PageRuleSet by lazy {
        val bundledText = requireNotNull(PageRuleSet::class.java.getResource("/page-rules/page-rules.json")?.readText()) {
            "missing bundled page-rules.json"
        }
        requireNotNull(PageRuleSet.parse(mergedJson(bundledText))) { "failed to parse merged legacy page-rules" }
    }

    /** 生产 7 条启用流 + 测试归档 47 条历史流组成的完整集合(仅测试用)。 */
    fun set(): PageRuleSet = cached
}
