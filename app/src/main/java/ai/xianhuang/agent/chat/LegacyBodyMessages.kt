package ai.xianhuang.agent.chat

import ai.xianhuang.agent.core.agent.Turn

/** 晃儿替用户发起的一轮开头那一行的作者(见 [Turn.systemNote]):界面用弱化样式,不是用户气泡。 */
internal const val FOLLOWUP_AUTHOR = "huanger_followup"

/** 只迁移已完成的旧正文，不把流式草稿或每一步过程提升成永久消息。 */
internal fun legacyBodyMessages(conversationId: String, turn: Turn, hasPublishedBody: Boolean): List<BodyMessage> {
    val legacyKey = java.util.UUID.nameUUIDFromBytes("${turn.at}:${turn.userText}".toByteArray(Charsets.UTF_8))
    val run = turn.runKey ?: turn.runId ?: "legacy-$legacyKey"
    fun message(id: String, text: String, at: Long, sequence: Long, author: String = "assistant") =
        BodyMessage("$run:$id", at, sequence, conversationId, run, "legacy", text, author)
    return buildList {
        // 晃儿替用户发起的一轮(定时、外卖跟进):不显示内部指令原文,换成「晃儿帮你主动跟进」那一行。
        // 定时到点的轮次(XH2-012 的 scheduled)没记跟进说明时也不冒充用户气泡,用原话当这一行的说明
        val note = turn.systemNote?.takeIf(String::isNotBlank)
            ?: turn.userText.takeIf { turn.scheduled && it.isNotBlank() }
        if (note != null) add(message("user", note, turn.at, -1, FOLLOWUP_AUTHOR))
        else if (turn.userText.isNotBlank()) add(message("user", turn.userText, turn.at, -1, "user"))
        val replies = turn.replies.toSet()
        if (!turn.running && !hasPublishedBody) {
            turn.narrations.forEachIndexed { i, text ->
                if (text.isNotBlank() && text !in replies) add(message("narration-$i", text, turn.narrationTimes.getOrElse(i) { turn.at }, i.toLong()))
            }
            turn.replies.forEachIndexed { i, text ->
                if (text.isNotBlank()) add(message("reply-$i", text, turn.replyTimes.getOrElse(i) { turn.at }, 10000L + i))
            }
        }
        val steerInteractions = turn.interactions.filter { it.kind == "steer" }
        val steers = when {
            steerInteractions.isNotEmpty() -> steerInteractions.map { it.answer.orEmpty() }
            turn.interactions.any { it.messageId != null } -> emptyList()
            else -> turn.steers
        }
        steers.forEachIndexed { i, text ->
            if (text.isNotBlank()) {
                val interaction = steerInteractions.getOrNull(i)
                val body = message("steer-$i", text, interaction?.answeredAt ?: interaction?.at ?: turn.at, 20000L + i, "user")
                add(interaction?.messageId?.let { body.copy(eventId = steerBodyId(it), sourceEventId = it) } ?: body)
            }
        }
        turn.interactions.filter { it.kind != "steer" }.forEachIndexed { i, interaction ->
            // 自己抢屏记的那一行是系统灰字(见 TakeoverNotes.SELF_KIND),不是你的回答;下标照数,别的回答的编号不变
            if (ai.xianhuang.agent.task.TakeoverNotes.isSelf(interaction)) return@forEachIndexed
            interaction.answer?.takeIf { it.isNotBlank() }?.let { answer ->
                val body = message("answer-$i", answer, interaction.answeredAt ?: interaction.at, 30000L + i, "user")
                add(interaction.messageId?.let { body.copy(eventId = steerBodyId(it), sourceEventId = it) } ?: body)
            }
        }
        if (!turn.running && !hasPublishedBody && turn.outcome.isNotBlank() && turn.outcome !in replies)
            add(message("result", turn.outcome, turn.endedAt.takeIf { it > 0 } ?: turn.at, 40000L))
    }
}
