package ai.xianhuang.agent.core.assist

import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.record.RunEvent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.io.File

/** 四步法的材料从哪来:精简路书和压缩骨架。 */
interface AssistSource {
    fun routes(): List<AssistRoute>
    /** 这个包压缩后的骨架文本;没有为 null。 */
    fun skeleton(packageName: String): String?
}

/**
 * 从一个目录读(评测时 adb push 到 App 外部文件目录 s4assist/):routes 目录下的 json(每份一条 [AssistRoute])、
 * `skeleton/<包名>.txt`。读坏的单份跳过。
 */
class DirAssistSource(private val dir: File) : AssistSource {
    override fun routes(): List<AssistRoute> = File(dir, "playways").listFiles { f -> f.name.endsWith(".json") }.orEmpty().sortedBy { it.name }
        .mapNotNull { f -> runCatching { AssistRoutes.parse(f.readText()) }.getOrNull() }

    override fun skeleton(packageName: String): String? =
        File(dir, "skeleton/$packageName.txt").takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() }
}

/**
 * 打包进 App 的正式材料(app/src/main/assets/assist/,由 AssistExport 从正式来源导出,见 docs/dev/assist-materials.md):
 * `manifest.json` 列出路书和骨架,[read] 按相对路径读一个文件(读不到为 null)。清单读坏了当没有材料,不抛。
 */
class BundledAssistSource(private val read: (String) -> String?) : AssistSource {
    private val manifest: kotlinx.serialization.json.JsonObject? by lazy {
        runCatching { kotlinx.serialization.json.Json.parseToJsonElement(read("manifest.json")!!) as kotlinx.serialization.json.JsonObject }.getOrNull()
    }
    private fun names(k: String): List<String> = (manifest?.get(k) as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    private val routes: List<AssistRoute> by lazy {
        names("routes").mapNotNull { id -> runCatching { AssistRoutes.parse(read("playways/$id.json")!!) }.getOrNull() }
    }
    override fun routes(): List<AssistRoute> = routes
    override fun skeleton(packageName: String): String? =
        if (packageName !in names("skeletons")) null else runCatching { read("skeleton/$packageName.txt") }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
}

/**
 * 外部目录覆盖打包材料(评测 adb push 到 s4assist/ 的那份):外部有的路书按 id 顶掉、有的骨架按包名顶掉,其余用打包的。
 */
class LayeredAssistSource(private val override: AssistSource?, private val base: AssistSource) : AssistSource {
    override fun routes(): List<AssistRoute> {
        val o = runCatching { override?.routes() }.getOrNull().orEmpty()
        val ids = o.map { it.id }.toSet()
        return o + base.routes().filter { it.id !in ids }
    }
    override fun skeleton(packageName: String): String? = runCatching { override?.skeleton(packageName) }.getOrNull() ?: base.skeleton(packageName)
}

/**
 * 模型可调的两件工具(开关 playwayHint):playway_follow(让引擎照可以照着点的路书点)、rule_run(让抄近路的规则在当前页接手)。
 * 安全规则不在这里:它一直开着,不由模型选(见 [SafetyRules])。
 */
object AssistTools {
    const val FOLLOW = "playway_follow"
    const val RULE = "rule_run"
    val NAMES = setOf(FOLLOW, RULE)

    /** 事件名:给了模型什么、模型用了什么、安全规则拦了什么。 */
    const val GIVEN = "assist_given"
    const val USED = "assist_used"
    const val SAFETY = "assist_safety"

    fun followSpec(): ToolSpec = ToolSpec(FOLLOW,
        "Let the engine tap the followable short path you were given, step by step without calling you, until the first mismatch or the end. " +
            "Pass the values of its variables for THIS request. Payment, delete, send and authorize taps are never done by the engine. " +
            "You get back how far it got and where it stopped; then read the screen and continue yourself.",
        buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("values", buildJsonObject { put("type", "object"); put("description", "variable name → value for this request"); put("additionalProperties", buildJsonObject { put("type", "string") }) })
                put("fromStep", buildJsonObject { put("type", "integer"); put("description", "1-based step to start from (default 1)") })
            })
        }.toString())

    fun ruleSpec(): ToolSpec = ToolSpec(RULE,
        "Ask the shortcut rule engine to take over from the current page if it recognizes a page flow for this request " +
            "(e.g. a search or quote flow). It acts without calling you and hands back with the current screen. If it does not recognize the page, nothing happens.",
        buildJsonObject { put("type", "object"); put("properties", buildJsonObject {}) }.toString())

    fun values(args: JsonObject): Map<String, String> = (args["values"] as? JsonObject)?.mapNotNull { (k, v) ->
        (v as? JsonPrimitive)?.contentOrNull?.let { k to it }
    }?.toMap().orEmpty()

    /** 一条「给了什么」的记录:kind=knowledge|skeleton|route|rules,后面是 id、字节数等。 */
    fun given(atMs: Long, kind: String, detail: String) = RunEvent.State(atMs, GIVEN, RunEvent.clip("$kind $detail"))
    fun used(atMs: Long, kind: String, detail: String) = RunEvent.State(atMs, USED, RunEvent.clip("$kind $detail"))

    /**
     * [readOnly]:这次是只读题(只查不办)。安全规则拦下的是开通 / 授权 / 付款页时,多给一句「按只读题直接告诉用户没开通 / 没有数据」
     * (0724 §7-5:支付宝余额宝被拦在开通页,模型转交用户收尾,没答「没开通」)。
     */
    fun followResult(r: FollowResult, readOnly: Boolean = false): JsonObject = buildJsonObject {
        put("ok", r.stop == null)
        put("done", r.done); put("total", r.total)
        r.stop?.let { put("stoppedAt", it) }
        put("steps", JsonArray(r.steps.map(::JsonPrimitive)))
        put("message", if (r.stop == null) "The engine walked the whole path. Read the screen, check the values, then answer."
            else "The engine stopped (${r.stop}). Steps before that were really done; do not repeat them. Read the screen and continue yourself.")
        if (readOnly && r.safety != null) put("readOnlyNote", ai.xianhuang.agent.core.prompt.Feedback["assist_safety_read_only"])
    }
}
