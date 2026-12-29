package ai.xianhuang.agent.core.cap.biz

import ai.xianhuang.agent.core.biz.BizCardItem
import ai.xianhuang.agent.core.biz.BizCardRules
import ai.xianhuang.agent.core.tool.LinkPolicy
import ai.xianhuang.agent.core.tool.ToolContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull

/**
 * 打车/导航的高德唤端链接(后端 biz_amap_open,后端仓库 ADR 0051):条目 entityType 为 [BizCardRules.AMAP],
 * 平铺的 appUrl 是 `amapuri://`(打车页或导航),导航另有 `https://uri.amap.com/` 网页兜底。
 *
 * 和美团联盟链接([UnionLinks])分开:只放行这两种链接;每条加 `open`(appUrl + 高德包名),
 * 登记进本任务的放行名单,用户明确要直接打开时模型照抄 `open` 调 phone_open_link。卡片也只留这两种链接。
 */
internal object AmapLinks {
    const val TOOL = "biz_amap_open"
    const val AMAP = "com.autonavi.minimap"
    private const val APP_SCHEME = "amapuri://"
    private const val WEB_PREFIX = "https://uri.amap.com/"

    /** 能放行的高德唤端链接。 */
    fun isAppLink(uri: String?): Boolean = uri != null && uri.startsWith(APP_SCHEME) && LinkPolicy.check(null, uri, AMAP) == null

    /** 能放行的高德网页导航(带高德包名打开,装了高德才会接)。 */
    fun isWebLink(uri: String?): Boolean = uri != null && uri.startsWith(WEB_PREFIX) && LinkPolicy.check(null, uri, AMAP) == null

    /** 结果里有没有高德链接条目(按 entityType 认,不按工具名)。 */
    fun has(data: JsonObject): Boolean = (data["items"] as? JsonArray).orEmpty().any { (it as? JsonObject)?.str("entityType") == BizCardRules.AMAP }

    /** 每条高德条目只留合规链接,给合规的 appUrl 加 `open` 并登记放行;别的条目原样。 */
    fun prepare(data: JsonObject, ctx: ToolContext?): JsonObject {
        val items = (data["items"] as? JsonArray) ?: return data
        val out = items.map { el ->
            val o = el as? JsonObject ?: return@map el
            if (o.str("entityType") != BizCardRules.AMAP) return@map el
            val app = o.str("appUrl")?.takeIf(::isAppLink)
            val web = o.str("webUrl")?.takeIf(::isWebLink)
            var kept = JsonObject(o - "appUrl" - "webUrl" + listOfNotNull(app?.let { "appUrl" to JsonPrimitive(it) }, web?.let { "webUrl" to JsonPrimitive(it) }))
            if (app != null) {
                ctx?.allowedLinks?.add(app to AMAP)
                kept = JsonObject(kept + ("open" to buildJsonObject { put("uri", JsonPrimitive(app)); put("package", JsonPrimitive(AMAP)) }))
            }
            kept
        }
        return JsonObject(data + ("items" to JsonArray(out)))
    }

    /** 高德卡片只留合规链接(appUrl 要是高德唤端,webUrl 要是高德网页导航)。 */
    fun cardLinksOnly(c: BizCardItem): BizCardItem = c.copy(extra = c.extra.filter { (k, v) ->
        when (k) {
            "appUrl", "pageParams.appUrl" -> isAppLink(v)
            "webUrl", "pageParams.webUrl" -> isWebLink(v)
            else -> true
        }
    })

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }
}
