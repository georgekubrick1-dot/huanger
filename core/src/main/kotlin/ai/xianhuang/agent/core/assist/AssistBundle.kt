package ai.xianhuang.agent.core.assist

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * 服务端下发的四步法材料(`GET /v1/huanger/assist`,docs/dev/assist-materials.md「服务端下发」):和页面规则同一套做法,
 * App 打包一份([BundledAssistSource],manifest 里的 `revision`),后端下发 [revision] 更大的就换上;拉不到、解析不了、
 * 格式更新、修订号不更大都用打包的。
 *
 * 一份 JSON:`{format, revision, updated, routes: [AssistRoute…], skeletons: {包名: 骨架文本}}`。
 * 每条路书照 [AssistRoutes.parse] 校验,坏的单条丢掉;tap/type 的控件名命中 [SafetyRules](付款、删除、发送、授权)的整条丢掉。
 * 引擎照着点的每一步本来就还要再过一遍 [SafetyRules],下发的材料改不了这条。
 */
class AssistBundle(val revision: Int, val routes: List<AssistRoute>, val skeletons: Map<String, String>) : AssistSource {
    override fun routes(): List<AssistRoute> = routes
    override fun skeleton(packageName: String): String? = skeletons[packageName]

    companion object {
        /** App 认得的下发格式版本;更新的格式当没有(用打包的)。 */
        const val FORMAT = 1

        private val json = Json { ignoreUnknownKeys = true }

        /** 解析一份下发材料;整体不是 JSON 对象、格式版本不认得、修订号不对时返回 null。 */
        fun parse(text: String): AssistBundle? = runCatching {
            val o = json.parseToJsonElement(text) as? JsonObject ?: return null
            val format = (o["format"] as? JsonPrimitive)?.intOrNull ?: return null
            if (format < 1 || format > FORMAT) return null
            val revision = (o["revision"] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 1 } ?: return null
            val seen = HashSet<String>()
            val routes = (o["routes"] as? JsonArray).orEmpty().mapNotNull { e ->
                runCatching { AssistRoutes.parse(e.toString()) }.getOrNull()
                    ?.takeIf { safe(it) && seen.add(it.id) }
            }
            val skeletons = (o["skeletons"] as? JsonObject).orEmpty().mapNotNull { (pkg, v) ->
                (v as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && PACKAGE.matches(pkg) }?.let { pkg to it }
            }.toMap()
            AssistBundle(revision, routes, skeletons)
        }.getOrNull()

        /** 每个 tap/type 的控件名都不碰付款、删除、发送、授权。 */
        fun safe(r: AssistRoute): Boolean = r.steps.filter { it.action == "tap" || it.action == "type" }
            .none { s -> SafetyRules.hit(s.name ?: s.target) != null }

        /** 打包材料 manifest 里的修订号;没写为 0(老包,任何下发都更新)。 */
        fun bundledRevision(manifest: String?): Int = runCatching {
            ((json.parseToJsonElement(manifest!!) as JsonObject)["revision"] as? JsonPrimitive)?.intOrNull ?: 0
        }.getOrDefault(0)

        private val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
    }
}

/**
 * 下发的整份顶替打包的:[remote] 不为空(修订号比打包的大)时只用它的路书和骨架,否则用 [bundled]。
 * 和页面规则一样是整份换,不按条合并:下发里删掉的路书就是不要了。
 */
class RemoteOrBundledAssistSource(private val remote: () -> AssistBundle?, private val bundled: AssistSource) : AssistSource {
    override fun routes(): List<AssistRoute> = remote()?.routes ?: bundled.routes()
    override fun skeleton(packageName: String): String? = remote().let { r -> if (r != null) r.skeleton(packageName) else bundled.skeleton(packageName) }
}
