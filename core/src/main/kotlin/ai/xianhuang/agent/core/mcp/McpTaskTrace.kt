package ai.xianhuang.agent.core.mcp

import ai.xianhuang.agent.core.remote.RunRecordExport
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * `huanger_task_trace` 的取证视图:从 [RunRecordExport] 已脱敏的导出(同一份 JSON,不再自己读原始事件)压成
 * 头信息 + 判定(结局、看结果判定、方向核对 GoalJudge)+ 记路线 / 分享的全部 State + 一条按时间排的事件流。
 *
 * - 工具结果([STEP])按调用编号并上动作目标:工具名、目标控件、输入的字(导出里已脱敏)、结果摘要;
 * - 截图(media)不出,只计数;读屏文字、长字段截短;
 * - 事件流按 [kinds] 过滤后从 [offset] 取至多 maxEvents 条、总长不超过 [MAX_CHARS],没取完给 `truncated` 和 `next`。
 * 判定和路线两块不分页,每次都给全。
 */
internal object McpTaskTrace {
    const val STEP = "step"
    const val DEFAULT_MAX = 400
    const val MAX_MAX = 2000
    const val MAX_KINDS = 32
    /** 一次返回的事件流总字数上限(JSON 文本),防止一次把几万字读屏塞给对面的模型。 */
    const val MAX_CHARS = 120_000
    private const val FIELD = 500
    private const val SHORT = 300
    val KIND = Regex("[a-z][a-z0-9_]{0,39}")

    private val VERDICT_STATES = setOf("direction_check")
    private fun routeState(name: String) = (name.startsWith("lushu_") || name.startsWith("playway_")) || name in VERDICT_STATES

    fun build(payload: RunRecordExport.Payload, maxEvents: Int, kinds: Set<String>?, offset: Int): JsonObject {
        val root = payload.json
        val events = (root["events"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val run = root["run"] as? JsonObject
        val items = timeline(events)
        val media = events.count { it.str("type") == "media" }
        val filtered = if (kinds == null) items else items.filter { it.str("kind") in kinds }
        val page = mutableListOf<JsonObject>()
        var chars = 0
        for (item in filtered.drop(offset)) {
            if (page.size >= maxEvents) break
            val n = item.toString().length
            if (page.isNotEmpty() && chars + n > MAX_CHARS) break
            page += item; chars += n
        }
        val next = offset + page.size
        val truncated = next < filtered.size
        return buildJsonObject {
            put("task_id", root["task_id"] ?: JsonNull)
            put("conversation", root["conversation_id"] ?: JsonNull)
            put("run_id", root["run_id"] ?: JsonNull)
            put("partial", root["partial"] ?: JsonPrimitive(true))
            put("includes_screenshots", false)
            run?.let { r ->
                r.str("goal")?.let { put("goal", clip(it, FIELD)) }
                r["model"]?.let { put("model", it) }
                r["origin"]?.let { put("origin", it) }
                r["startedAtMs"]?.let { put("started_at_ms", it) }
                r["endedAtMs"]?.let { put("ended_at_ms", it) }
                r["steps"]?.let { put("steps", it) }
            }
            put("verdict", verdict(events, run))
            putJsonArray("route") {
                events.filter { it.str("type") == "state" && routeState(it.str("name").orEmpty()) }.forEach { e ->
                    add(buildJsonObject {
                        put("name", e.str("name")); put("detail", clip(e.str("detail").orEmpty(), FIELD)); put("at_ms", e["atMs"] ?: JsonNull)
                    })
                }
            }
            put("screenshots_omitted", media)
            kinds?.let { k -> putJsonArray("kinds") { k.sorted().forEach { add(JsonPrimitive(it)) } } }
            put("total", filtered.size)
            put("offset", offset)
            put("returned", page.size)
            put("truncated", truncated)
            put("next", if (truncated) JsonPrimitive(next) else JsonNull)
            put("events", JsonArray(page))
        }
    }

    /** 结局(task_ended)、交出回答后的结局判定(outcome)、核查(verifier)、方向核对(GoalJudge,direction_check)各取最后一条。 */
    private fun verdict(events: List<JsonObject>, run: JsonObject?) = buildJsonObject {
        events.lastOrNull { it.str("type") == "task_ended" }?.let { e ->
            putJsonObject("ended") {
                put("outcome", e.str("outcome")); put("reason", clip(e.str("answerOrReason").orEmpty(), FIELD))
                e.str("kind")?.let { put("kind", it) }
            }
        }
        events.lastOrNull { it.str("type") == "outcome" }?.let { e ->
            putJsonObject("judged") {
                put("outcome", e.str("outcome")); put("reason", clip(e.str("reason").orEmpty(), FIELD))
                e.str("model")?.let { put("model", it) }
            }
        }
        events.lastOrNull { it.str("type") == "verifier" }?.let { e -> put("verifier", e.str("verdict")) }
        events.lastOrNull { it.str("type") == "state" && it.str("name") == "direction_check" }?.let { e ->
            val d = e.str("detail").orEmpty()
            putJsonObject("goal_judge") {
                put("stage", d.substringBefore(':'))
                put("achieved", d.substringAfter(':', "").toBooleanStrictOrNull()?.let(::JsonPrimitive) ?: JsonNull)
                put("raw", d)
            }
        }
        run?.str("judged")?.let { put("summary_judged", it) }
        run?.str("verdict")?.let { put("summary_verdict", it) }
    }

    /** 一条按时间排的事件流:工具结果并上动作目标成为一步,截图不出,其余事件逐条压缩。 */
    private fun timeline(events: List<JsonObject>): List<JsonObject> {
        val resultCalls = events.filter { it.str("type") == "tool_result" }.mapNotNull { it.str("callId") }.toSet()
        val targets = events.filter { it.str("type") == "action_target" }
        val byCall = targets.filter { it.str("callId") != null }.associateBy { it.str("callId")!! }
        val replyArgs = HashMap<Pair<String?, String?>, String>()
        events.filter { it.str("type") == "model_reply" }.forEach { r ->
            val tool = r.str("tool") ?: return@forEach
            r.str("argsJson")?.let { replyArgs[r["step"]?.toString() to tool] = it }
        }
        val out = mutableListOf<JsonObject>()
        for (e in events) {
            when (e.str("type")) {
                "media" -> Unit
                "tool_result" -> {
                    val call = e.str("callId")
                    val target = call?.let(byCall::get)
                        ?: targets.lastOrNull { it.str("callId") == null && it["step"] == e["step"] && it.str("tool") == e.str("tool") }
                    out += step(target, e, target?.str("argsJson") ?: replyArgs[e["step"]?.toString() to e.str("tool")])
                }
                "action_target" -> if (e.str("callId")?.let { it in resultCalls } != true &&
                    events.none { r -> r.str("type") == "tool_result" && r.str("callId") == null && r["step"] == e["step"] && r.str("tool") == e.str("tool") })
                    out += step(e, null, e.str("argsJson"))
                "model_reply" -> out += buildJsonObject {
                    put("kind", "model_reply"); put("at_ms", e["atMs"] ?: JsonNull); put("step", e["step"] ?: JsonNull)
                    e.str("tool")?.let { put("tool", it) }
                    e.str("role")?.let { put("role", it) }
                    e.str("text")?.takeIf { it.isNotBlank() }?.let { put("text", clip(it, SHORT)) }
                }
                "observed" -> out += buildJsonObject {
                    put("kind", "observed"); put("at_ms", e["atMs"] ?: JsonNull); put("step", e["step"] ?: JsonNull)
                    e.str("source")?.let { put("source", it) }
                    put("text", clip(e.str("text").orEmpty(), SHORT))
                }
                else -> out += generic(e)
            }
        }
        return out
    }

    private fun step(target: JsonObject?, result: JsonObject?, argsJson: String?): JsonObject = buildJsonObject {
        val src = result ?: target!!
        put("kind", STEP)
        put("at_ms", src["atMs"] ?: JsonNull)
        put("step", src["step"] ?: JsonNull)
        put("tool", src.str("tool"))
        val args = argsJson?.let(::parse)
        args?.str("text")?.let { put("input", clip(it, FIELD)) }
        args?.let { a ->
            val rest = a.filterKeys { it != "text" && it != "ref" && it != "snapshotId" }
            if (rest.isNotEmpty()) put("args", clip(JsonObject(rest).toString(), FIELD))
        }
        target?.let { t ->
            (t["target"] as? JsonObject)?.let { s ->
                putJsonObject("target") {
                    s.str("role")?.let { put("role", it) }
                    s.str("name")?.takeIf { it.isNotEmpty() }?.let { put("name", clip(it, SHORT)) }
                    s.str("resourceId")?.let { put("resource_id", it) }
                }
            }
            (t["before"] as? JsonObject)?.str("packageName")?.let { put("package", it) }
            (t["after"] as? JsonObject)?.str("packageName")?.let { put("package_after", it) }
            t.str("page")?.let { put("page", it) }
            t.str("toPage")?.let { put("to_page", it) }
            put("effective", t["effective"] ?: JsonNull)
            if ((t["protected"] as? JsonPrimitive)?.contentOrNull == "true") put("protected", true)
        }
        result?.let { r ->
            r.str("source")?.let { put("source", it) }
            r["durationMs"]?.let { put("duration_ms", it) }
            put("result", summary(r.str("resultJson").orEmpty()))
        }
    }

    /** 结果摘要:常见的几个字段;认不出的 JSON 截短原样给。 */
    private fun summary(raw: String): JsonElement {
        val o = parse(raw) ?: return JsonPrimitive(clip(raw, SHORT))
        val keys = listOf("ok", "error", "reason", "message", "changed", "verification", "state", "currentApp", "note")
        val picked = keys.mapNotNull { k -> o[k]?.let { v -> k to (if (v is JsonPrimitive && v.isString) JsonPrimitive(clip(v.content, SHORT)) else v) } }
            .filter { (_, v) -> v is JsonPrimitive || v is JsonNull }
        return if (picked.isEmpty()) JsonPrimitive(clip(raw, SHORT)) else JsonObject(picked.toMap())
    }

    private fun generic(e: JsonObject): JsonObject = buildJsonObject {
        put("kind", e.str("type") ?: "unknown")
        e.forEach { (k, v) ->
            if (k == "type") return@forEach
            val key = if (k == "atMs") "at_ms" else k
            put(key, shrink(v))
        }
    }

    private fun shrink(v: JsonElement): JsonElement = when (v) {
        is JsonPrimitive -> if (v.isString) JsonPrimitive(clip(v.content, FIELD)) else v
        is JsonArray -> if (v.toString().length <= FIELD) v else JsonPrimitive(clip(v.toString(), FIELD))
        is JsonObject -> if (v.toString().length <= FIELD) v else JsonPrimitive(clip(v.toString(), FIELD))
    }

    fun clip(s: String, max: Int) = if (s.length <= max) s else s.take(max) + "…(+${s.length - max})"

    private fun parse(s: String): JsonObject? = runCatching { Json.parseToJsonElement(s) as? JsonObject }.getOrNull()
    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
}
