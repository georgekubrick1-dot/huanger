package ai.xianhuang.agent.core.cap.biz

import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.UserPrompt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 路线需求确认卡(需求 24,工具 `biz_route_brief`):后端把模型整理的出行信息原样回来,这里在对话里列成一张「出行信息」卡,
 * 用户点「就这样」确认,或直接打字说要改什么。结果交回模型:确认了按这些值规划;改了就按用户的话改完再规划(必要时再调一次)。
 */
internal object RouteBrief {
    const val TOOL = "biz_route_brief"
    const val OK = "就这样"

    /** 这个工具要不要走出行信息确认卡:清单 v19 起按 `interaction == "brief_card"`,旧清单回退按名。 */
    fun isBrief(item: BizToolItem): Boolean =
        item.interaction == "brief_card" || (item.interaction == null && item.name == TOOL)

    /** 卡片上的字段顺序和中文名;没填的写「未定」。 */
    private val FIELDS = listOf(
        "city" to "城市", "date" to "日期", "startTime" to "开始时间", "endTime" to "结束时间", "partySize" to "人数",
        "meetingPlace" to "集合地点", "budgetYuan" to "人均预算（元）", "maxWalkingKm" to "最多步行（公里）", "diet" to "饮食",
        "visibility" to "公开/私密", "requirements" to "要求", "wishes" to "想去",
        "companions" to "跟谁去", "pets" to "带宠物", "likes" to "喜欢什么", "durationHours" to "玩多久",
    )

    /** 跟谁去(`companions`)的取值与说法,和后端 routeBriefParams 一致。 */
    private val COMPANIONS = mapOf("friends" to "朋友", "couple" to "情侣", "family" to "家人", "kids" to "带娃", "solo" to "一个人")

    /** 喜欢什么(`likes`,多选)的取值与说法。 */
    private val LIKES = mapOf(
        "food" to "吃漂亮饭", "photo" to "拍照", "shopping" to "逛街", "arts" to "文艺", "outdoor" to "户外", "nightlife" to "夜生活",
    )

    fun values(data: JsonObject): JsonObject {
        val item = (data["items"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return JsonObject(emptyMap())
        return JsonObject(item.filterKeys { k -> FIELDS.any { it.first == k } })
    }

    fun card(values: JsonObject): String = buildString {
        append("出行信息，帮你确认一下：\n")
        FIELDS.forEach { (k, label) -> append("· ").append(label).append("：").append(show(k, values[k])).append('\n') }
        append("\n没问题点「").append(OK).append("」；要改直接告诉我，比如「人数改成 3 个，不吃辣」。")
    }

    private fun show(key: String, v: JsonElement?): String = when {
        v == null -> "未定"
        key == "visibility" -> if ((v as? JsonPrimitive)?.contentOrNull == "public") "公开（别人可报名）" else "私密（只有自己）"
        key == "companions" -> (v as? JsonPrimitive)?.contentOrNull?.let { COMPANIONS[it] ?: it } ?: "未定"
        key == "pets" -> when ((v as? JsonPrimitive)?.contentOrNull) { "true" -> "带"; "false" -> "不带"; else -> "未定" }
        key == "likes" && v is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.let { k -> LIKES[k] ?: k } }.joinToString("、").ifEmpty { "未定" }
        key == "durationHours" -> (v as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.let { hours(it) } ?: "未定"
        v is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.joinToString("、").ifEmpty { "未定" }
        v is JsonPrimitive -> v.contentOrNull?.ifBlank { null } ?: "未定"
        else -> v.toString()
    }

    private fun hours(h: Double): String = (if (h % 1.0 == 0.0) h.toLong().toString() else h.toString()) + " 小时"

    suspend fun confirm(data: JsonObject, prompt: UserPrompt?): ToolExecution {
        val values = values(data)
        if (prompt == null) return ToolExecution(buildJsonObject {
            put("ok", true); put("confirmed", false); put("values", values)
            put("message", "Nobody can confirm right now; read these back to the user before planning.")
        })
        val answer = prompt.ask(card(values), listOf(OK))?.trim()
        return ToolExecution(buildJsonObject {
            put("ok", true)
            put("values", values)
            when {
                answer == null -> { put("confirmed", false); put("message", "The user did not answer. Do not plan yet; ask again briefly.") }
                answer == OK -> { put("confirmed", true); put("message", "The user confirmed. Plan with exactly these values.") }
                else -> {
                    put("confirmed", false); put("userChanges", answer)
                    put("message", "The user wants changes. Apply userChanges to values; if anything is still unclear call biz_route_brief again, otherwise plan.")
                }
            }
        })
    }
}
