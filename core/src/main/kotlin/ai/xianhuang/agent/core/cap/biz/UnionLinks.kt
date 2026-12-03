package ai.xianhuang.agent.core.cap.biz

import ai.xianhuang.agent.core.cap.phone.PhoneCapability
import ai.xianhuang.agent.core.tool.LinkPolicy
import ai.xianhuang.agent.core.tool.ToolContext
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull

/**
 * 美团联盟副屏下单(母目录 docs/美团联盟副屏下单需求.md):购买需求先调 [TOOL],查到的联盟链接留给模型、自动放行给 phone_open_link,
 * 在副屏里打开。只有这个工具的结果保留 appUrl / webUrl,其他业务工具照旧删掉链接。
 *
 * 每条商品另加 `open`:装了美团([MEITUAN])用 appUrl(带包名),没装用 webUrl(不带包名,落到手机浏览器);
 * 模型照抄 `open` 调 phone_open_link 即可。只放行 `imeituan://` 和美团联盟 H5([LinkPolicy.UNION_WEB_HOSTS])。
 */
internal object UnionLinks {
    const val TOOL = "biz_union_search"
    const val MEITUAN = "com.sankuai.meituan"
    private const val APP_SCHEME = "imeituan://"

    /** 这个工具的结果要不要给模型保留 open 链接:清单 v19 起按 `keepLinks == true`,旧清单回退按名。 */
    fun isUnion(item: BizToolItem): Boolean = item.keepLinks == true || (item.keepLinks == null && item.name == TOOL)

    /** 手机上装没装美团(只问包管理器,不接手机);问不到按没装。 */
    suspend fun meituanInstalled(ctx: ToolContext): Boolean {
        val screen = ctx[PhoneCapability.KEY]?.screen ?: return false
        return try {
            screen.listApps().any { it.first == MEITUAN }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    /** 能放行的 App 唤起链接。 */
    fun isAppLink(uri: String?): Boolean = uri != null && uri.startsWith(APP_SCHEME) && LinkPolicy.check(null, uri, MEITUAN) == null

    /** 能放行的联盟 H5。 */
    fun isWebLink(uri: String?): Boolean = uri != null && LinkPolicy.isUnionWeb(uri) && LinkPolicy.check(null, uri, null) == null

    /**
     * 给每条商品加 `open`(打开哪个链接、用哪个 App),顶层加 `meituanInstalled`;两个链接都不合规的条目不给 `open`。
     * 同时把选中的链接登记进本任务的放行名单([ToolContext.allowedLinks]),不受提速开关 deepLinks 限制。
     */
    fun prepare(data: JsonObject, installed: Boolean, ctx: ToolContext?): JsonObject {
        val items = (data["items"] as? JsonArray) ?: return data
        val out = items.map { el ->
            val o = el as? JsonObject ?: return@map el
            val app = o.str("appUrl")?.takeIf(::isAppLink)
            val web = o.str("webUrl")?.takeIf(::isWebLink)
            val pick = when {
                installed && app != null -> app to MEITUAN
                web != null -> web to null
                // 没装美团又没有 H5:App 链接打不开,不给 open,模型走普通美团
                else -> null
            } ?: return@map JsonObject(o - "appUrl" - "webUrl")
            ctx?.allowedLinks?.add(pick)
            JsonObject(o + ("open" to buildJsonObject {
                put("uri", JsonPrimitive(pick.first))
                pick.second?.let { put("package", JsonPrimitive(it)) }
            }))
        }
        return JsonObject(data + ("items" to JsonArray(out)) + ("meituanInstalled" to JsonPrimitive(installed)))
    }

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }
}
