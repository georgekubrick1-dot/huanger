package ai.xianhuang.agent.account

import kotlinx.serialization.json.*

/**
 * 一次服务端确认接收的「上报问题」结果:非空上报号与匹配的会话 id 才能保存成功标记。
 * 部分上传回执由独立 journal 保存,不构造成功结果;分析、修复仍在服务端异步进行。
 * 是否走云端副本([cloud] 假 = 单次上传开发者副本,[receipt] 是上传回执)。
 */
data class DevReport(val reportId: String?, val conversation: String, val cloud: Boolean, val receipt: String?)

/** 「上报问题」的纯逻辑(请求体、回包解析、通知识别),后端契约见 api 仓库 docs/huanger-dev-reports.md。 */
object DevReports {
    /** 后端站内消息的事件类型:上报的问题已修复并发布。 */
    const val RELEASED_EVENT = "dev_report.released"
    const val DESCRIPTION_MAX = 500
    private val VERSION = Regex("""\d{1,4}\.\d{1,4}\.\d{1,4}""")

    fun body(conversation: String, description: String, appVersion: String, clientKey: String, recordId: String?): JsonObject = buildJsonObject {
        put("conversation", conversation)
        description.trim().takeIf { it.isNotEmpty() }?.let { put("description", it.take(DESCRIPTION_MAX)) }
        // 后端只收 x.y.z;beta/调试后缀去掉,认不出就不带
        VERSION.find(appVersion)?.value?.let { put("appVersion", it) }
        put("clientKey", clientKey)
        recordId?.let { put("recordId", it) }
    }

    /** 解析 `{report:{id, conversation, …}}`。 */
    fun parse(res: JsonObject, cloud: Boolean, receipt: String?): DevReport {
        val r = requireNotNull(res["report"] as? JsonObject) { "上报回包缺少 report" }
        return DevReport(
            reportId = requireNotNull((r["id"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }) { "上报回包缺少 id" },
            conversation = requireNotNull((r["conversation"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }) { "上报回包缺少会话 id" },
            cloud = cloud,
            receipt = receipt,
        )
    }

    /** 这条站内消息要不要弹「已修复并发布」系统通知。 */
    fun isReleased(eventType: String, notify: Boolean): Boolean = notify && eventType == RELEASED_EVENT
}
