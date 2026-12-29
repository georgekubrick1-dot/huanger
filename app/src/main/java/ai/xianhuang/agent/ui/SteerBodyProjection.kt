package ai.xianhuang.agent.ui

import ai.xianhuang.agent.chat.BodyMessage
import ai.xianhuang.agent.chat.steerBodyId
import ai.xianhuang.agent.task.unconsumed

/** 尚未checkpoint的用户原话只作临时投影，不生产晃儿回声。持久正文优先，同id只一条。 */
internal fun displayedBody(ui: ChatUi): List<BodyMessage> {
    val conversation = ui.conversationId ?: return ui.bodyMessages
    val pending = ui.exchanges.flatMapIndexed { index, ex ->
        ex.steers.filter { it.state.unconsumed || ex.status.active }.map { note ->
            BodyMessage(steerBodyId(note.id), note.at, 0, conversation, "pending-$index", "user_input", note.text,
                author = "user", sourceEventId = note.id)
        }
    }
    return (ui.bodyMessages + pending).distinctBy { it.eventId }
        .filterNot { it.eventId in ui.hiddenBodyIds }.sortedWith(BodyMessage.ORDER)
}
