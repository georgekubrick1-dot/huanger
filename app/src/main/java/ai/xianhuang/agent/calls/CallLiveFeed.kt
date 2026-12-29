package ai.xianhuang.agent.calls

/** 通话中这张卡上的一行:[final] 为 false 是对方还在说、识别还会变的那一句(灰显)。 */
data class CallFeedLine(val role: String, val text: String, val final: Boolean = true)

/**
 * 正在打的这一通在对话里显示的内容:双方已经说定的话,加上对方正在说的那一句。
 * 只放通话语言的原文,不翻译。电话结束后这张卡改从通话记录([CallRecord.transcript])画,内容相同。
 */
data class CallFeed(
    val id: String,
    val conversationId: String?,
    val language: String,
    val phase: CallRuntime.Phase,
    val startedAt: Long,
    val connectedAt: Long?,
    val lines: List<CallFeedLine> = emptyList(),
)

/**
 * 一通电话的转写:晃儿一段话里的几句并成一行,对方的每句一行;另记着对方正在说、还没定稿的那一句。
 * 语音会话的事件([CallVoiceEvent])按到达顺序喂进来;不是线程安全的,调用方自己串行(通话运行时都在主线程上喂)。
 */
internal class CallTranscript(private val maxLines: Int, private val maxLength: Int, private val now: () -> Long = System::currentTimeMillis) {
    private val lines = mutableListOf<CallLine>()
    private var newAiLine = true
    private var pending = ""

    /** 已经定稿的行(存进通话记录的就是它)。 */
    fun lines(): List<CallLine> = lines.toList()

    /** 卡片上画的:定稿的行,最后跟着对方正在说的那一句。 */
    fun feed(): List<CallFeedLine> =
        lines.map { CallFeedLine(it.role, it.text) } + listOfNotNull(pending.takeIf { it.isNotEmpty() }?.let { CallFeedLine(CallLine.OTHER, it, final = false) })

    /** 对方正在说的这一句的识别结果变了;空串表示这一句作废(被当成杂音丢了、没听清)。 */
    fun partial(text: String) {
        pending = text.trim().take(maxLength)
    }

    /** 对方的一句定稿:顶掉正在说的那一句。返回记下的文字,空的不记。 */
    fun heard(text: String): String? {
        pending = ""
        newAiLine = true
        return add(CallLine.OTHER, text)
    }

    /** 晃儿新起一段话:后面的句子另起一行。 */
    fun aiTurn() {
        newAiLine = true
    }

    /** 晃儿开始播的一句。返回记下的文字。 */
    fun said(text: String): String? = add(CallLine.AI, text).also { if (it != null) newAiLine = false }

    private fun add(role: String, text: String): String? {
        val clean = text.trim().take(maxLength)
        if (clean.isEmpty()) return null
        val last = lines.lastOrNull()
        if (role == CallLine.AI && !newAiLine && last?.role == CallLine.AI) {
            // 英语的两句之间补一个空格;中文直接接上
            val gap = if (last.text.last().code < CJK_START && clean.first().code < CJK_START) " " else ""
            lines[lines.lastIndex] = last.copy(text = (last.text + gap + clean).take(maxLength))
        } else if (lines.size < maxLines) {
            lines += CallLine(role, clean, now())
        }
        return clean
    }

    private companion object {
        const val CJK_START = 0x2E80
    }
}
