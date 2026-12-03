package ai.xianhuang.agent.core.inquiry

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 询问卡(0.7.2.7):样式和决策卡一样、比决策卡轻的一种卡片,问开不开手机操作、生理期来没来这类轻量确认或补充信息。
 * 卡头叫「询问」,按钮的字和点了做什么都由这里的数据定,不固定写「提交决定」。有后果的拍板仍然用决策卡。
 *
 * 每个按钮是一个 [InquiryAction],动作三种:
 * - [NAVIGATE] 跳到 App 里的一页([target] 是 [TARGETS] 里的一个);给了 [InquiryAction.reply] 时同时把这句回给晃儿;
 * - [REPLY] 把一句话回给晃儿([InquiryAction.reply],不给就用按钮上的字);
 * - [DISMISS] 关掉卡片(等着回答的任务收到按钮上的字,知道用户没接这个茬)。
 */
@Serializable
data class InquiryAction(
    val label: String,
    val kind: String = REPLY,
    val target: String? = null,
    val reply: String? = null,
) {
    /** 点了以后回给晃儿的话;只跳页面、不回话的为 null。 */
    val answer: String? get() = when (kind) {
        NAVIGATE -> reply
        DISMISS -> label
        else -> reply ?: label
    }

    companion object {
        const val NAVIGATE = "navigate"
        const val REPLY = "reply"
        const val DISMISS = "dismiss"
        val KINDS = listOf(NAVIGATE, REPLY, DISMISS)

        /** 手机操作权限引导页(Route.PhoneSetup)。 */
        const val PHONE_SETUP = "phone_setup"
        /** 安全中心。 */
        const val SAFETY_CENTER = "safety_center"
        /** 安全中心 › 应用权限 › 应用访问。 */
        const val APP_ACCESS = "app_access"
        val TARGETS = listOf(PHONE_SETUP, SAFETY_CENTER, APP_ACCESS)
    }
}

/** 一张询问卡的按钮;第一个是主按钮(画在最右)。 */
@Serializable
data class Inquiry(val actions: List<InquiryAction>) {
    val labels: List<String> get() = actions.map { it.label }

    /** 按钮上的字 → 那个按钮;对不上为 null。 */
    fun action(label: String): InquiryAction? = actions.firstOrNull { it.label == label }

    companion object {
        /** 对话里非阻塞询问卡的实体类型和出卡工具(经期关怀这类定时任务里发,按钮回一句话当作用户的新消息)。 */
        const val TYPE = "inquiry"
        const val TOOL = "inquiry_card"
        const val K_QUESTION = "question"
        const val K_DETAIL = "detail"
        const val K_ACTIONS = "actions"

        /** 只回话的询问卡:[options] 每个都是「回一句话」按钮。 */
        fun replies(options: List<String>): Inquiry = Inquiry(options.map { InquiryAction(it, InquiryAction.REPLY) })

        /**
         * 模型给的按钮(`actions` 参数)。认不出的动作、跳到没开放的页面、空字都不收;返回 null 时由调用方报参数错。
         */
        fun parse(raw: JsonArray?): List<InquiryAction>? = raw?.map { el ->
            val o = el as? JsonObject ?: return null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            val label = s("label")?.take(MAX_LABEL) ?: return null
            val kind = s("kind") ?: InquiryAction.REPLY
            if (kind !in InquiryAction.KINDS) return null
            val target = s("target")
            if (kind == InquiryAction.NAVIGATE && target !in InquiryAction.TARGETS) return null
            InquiryAction(label, kind, target.takeIf { kind == InquiryAction.NAVIGATE }, s("reply")?.take(MAX_REPLY))
        }

        /** 存进对话卡片(BizCardItem.extra 只收字符串)时的按钮编码。 */
        fun encode(actions: List<InquiryAction>): String = json.encodeToString(kotlinx.serialization.builtins.ListSerializer(InquiryAction.serializer()), actions)

        fun decode(raw: String?): List<InquiryAction>? = raw?.let {
            runCatching { json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(InquiryAction.serializer()), it) }.getOrNull()
        }

        private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        const val MAX_LABEL = 20
        const val MAX_REPLY = 200
    }
}

/** 不等回答的询问卡的宿主一侧:这一轮的运行编号和把卡片交给对话界面(和业务卡片一样按运行存)。 */
interface InquiryCardPort {
    fun runId(): String?
    fun publish(batch: ai.xianhuang.agent.core.biz.BizCardBatch)
}
