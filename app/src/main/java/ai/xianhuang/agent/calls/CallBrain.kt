package ai.xianhuang.agent.calls

import ai.xianhuang.agent.core.cap.calls.PhoneCallTask
import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.model.StreamingChatModel
import ai.xianhuang.agent.core.prompt.Prompts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * 电话里负责「想」的模型:主模型流式回复,不带任何工具(它只能说话,动不了手机)。
 * 系统提示词是 `prompts/roles/call_voice.md`(英语通话用 `call_voice_en.md`)填上这通电话的目的、问题和背景;
 * 对方说的话作为普通对话内容给它。模型在道别句后写 [结束通话](英语 [END CALL])表示该挂了;记号(以及任何括号里的东西)不念出来。
 */
internal class CallBrain(private val model: ChatModel, task: PhoneCallTask, assistant: String = DEFAULT_NAME) : CallBrainPort {
    private val words = if (task.language == PhoneCallTask.LANG_EN) Words.EN else Words.ZH
    private val system = Prompts.fill(Prompts.role(words.role), mapOf(
        "assistant" to assistant.ifBlank { DEFAULT_NAME },
        "goal" to task.goal,
        "questions" to task.questions.mapIndexed { i, q -> "  ${i + 1}. $q" }.joinToString("\n"),
        "context" to task.context.ifBlank { words.noContext },
    ))
    private val lock = Any()
    private val history = mutableListOf(Message(Role.User, listOf(Part.Text(words.connected)), Author.Huanger))

    override fun remember(text: String) = synchronized(lock) { add(Role.Assistant, text) }

    override suspend fun reply(heard: String, say: suspend (String) -> Unit): Boolean {
        val messages = synchronized(lock) {
            add(Role.User, words.heard + heard)
            history.toList()
        }
        var spoken = ""
        var full = ""
        try {
            if (model is StreamingChatModel) coroutineScope {
                // onText 不是挂起函数、给的是到此刻的全文:经通道交给会说话的协程,只送新增的字
                val texts = Channel<String>(Channel.CONFLATED)
                val speaker = launch {
                    for (t in texts) {
                        val visible = speakable(t, done = false)
                        if (visible.length > spoken.length && visible.startsWith(spoken)) {
                            val delta = visible.substring(spoken.length)
                            spoken = visible
                            say(delta)
                        }
                    }
                }
                val reply = try {
                    model.completeStreaming(system, messages, emptyList()) { t -> full = t; texts.trySend(t) }
                } finally {
                    texts.close()
                }
                speaker.join()
                full = reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.ifBlank { full }
            } else {
                full = model.complete(system, messages, emptyList()).parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
            }
            val visible = speakable(full, done = true)
            if (visible.length > spoken.length && visible.startsWith(spoken)) {
                val delta = visible.substring(spoken.length)
                spoken = visible
                say(delta)
            }
            synchronized(lock) { add(Role.Assistant, full.ifBlank { words.silent }) }
            return ends(full)
        } catch (e: CancellationException) {
            // 被对方打断:说出口的那部分记下,让模型知道自己没说完
            synchronized(lock) { add(Role.Assistant, if (spoken.isBlank()) words.cutBefore else spoken + words.cutAfter) }
            throw e
        } catch (e: Exception) {
            synchronized(lock) { add(Role.Assistant, words.unsaid) }
            throw e
        }
    }

    /** 同一方连着的两条并成一条:多数模型接口要求用户、助手交替。 */
    private fun add(role: Role, text: String) {
        val last = history.lastOrNull()
        if (last != null && last.role == role) {
            val merged = last.parts.filterIsInstance<Part.Text>().joinToString("") { it.text } + "\n" + text
            history[history.lastIndex] = Message(role, listOf(Part.Text(merged)), Author.Huanger)
        } else history += Message(role, listOf(Part.Text(text)), Author.Huanger)
    }

    /** 写进对话历史的固定说明:和提示词同一种语言,模型才不会被带偏。括号里的东西不会念出来。 */
    private class Words(
        val role: String, val noContext: String, val connected: String, val heard: String,
        val silent: String, val cutBefore: String, val cutAfter: String, val unsaid: String,
    ) {
        companion object {
            val ZH = Words(
                role = "call_voice", noContext = "（没有提供；对方问到具体情况时说稍后由同事回复）", connected = "（电话接通了。）",
                heard = "对方说：", silent = "（没有说话）", cutBefore = "（还没开口就被对方打断）", cutAfter = "（说到这里被对方打断）",
                unsaid = "（这一句没能说出来）",
            )
            val EN = Words(
                role = "call_voice_en", noContext = "(None provided. If they ask for details, say someone from the team will get back to them.)",
                connected = "(The call has connected.)", heard = "The other person said: ", silent = "(said nothing)",
                cutBefore = "(interrupted by the other person before saying anything)", cutAfter = " (interrupted by the other person at this point)",
                unsaid = "(this sentence could not be spoken)",
            )
        }
    }

    companion object {
        /** 没给名字时提示词里的自称;正式取值见 CallRuntime.assistantName(字符串资源 calls_assistant_name / calls_assistant_name_en)。 */
        const val DEFAULT_NAME = "Huanger"
        private val END = Regex("[\\[【]\\s*(?:结束通话|END\\s*CALL)\\s*[\\]】]", RegexOption.IGNORE_CASE)
        private val BRACKETED = Regex("[\\[【(（][^\\]】)）]*[\\]】)）]")

        fun ends(text: String): Boolean = END.containsMatchIn(text)

        /**
         * 要念出来的字:去掉括号里的东西(结束记号、模型偶尔写的说明)。还在生成时([done] 为 false),
         * 最后一个没闭合的括号起的内容先不念,等它闭合。
         */
        fun speakable(text: String, done: Boolean): String {
            var t = BRACKETED.replace(text, "")
            val open = t.indexOfFirst { it == '[' || it == '【' || it == '(' || it == '（' }
            if (open >= 0) t = t.substring(0, open)
            return if (done) t.trim() else t.trimStart()
        }
    }
}
