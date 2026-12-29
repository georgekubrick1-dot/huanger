package ai.xianhuang.agent.im

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr

/** 发送失败时给界面的一句话(按后端错误码)。 */
object ChatErrors {
    fun describe(e: ChatError): String = when (e.code) {
        ChatError.PEER_UNAVAILABLE -> tr(R.string.im_peer_unavailable)
        ChatError.CONVERSATION_CLOSED -> tr(R.string.im_conversation_closed)
        else -> if (e.final && e.message?.isNotBlank() == true && e.status != 401) e.message!! else tr(R.string.im_send_failed)
    }
}
