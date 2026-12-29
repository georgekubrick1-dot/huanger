package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part

/** 一次请求里去掉每步接在末尾的运行时状态,便于按旧的位置看工具结果与提示。 */
internal fun List<Message>.withoutRuntime(): List<Message> = map(ContextBuilder::withoutRuntimeState).filter { it.parts.isNotEmpty() && !isOpenedNote(it) }

/** 中途展开工具组时接进历史的那段说明(见 AgentLoop.refreshOffer):不是运行状态,但多数断言只关心工具结果。 */
internal fun isOpenedNote(m: Message): Boolean = m.parts.filterIsInstance<ai.xianhuang.agent.core.model.Part.Text>().any { it.text.contains("source=\"tools_opened\"") || it.text.contains("tools_opened") }

/** 消息的文字(不含运行时状态):上下文拆掉外壳只留正文,其余原样。 */
internal fun Message.plainText(): String = ContextBuilder.withoutRuntimeState(this).let { m ->
    ContextBuilder.bodyOf(m) ?: m.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
}

/** 某种上下文的正文,按出现顺序。 */
internal fun List<Message>.contextBodies(vararg kinds: ContextKind): List<String> =
    withoutRuntime().filter { ContextBuilder.kindOf(it) in kinds }.mapNotNull { ContextBuilder.bodyOf(it) }

/** 一次请求里的运行时状态正文,按出现顺序。 */
internal fun List<Message>.runtimeStates(): List<String> = flatMap { it.parts }.filterIsInstance<Part.Text>()
    .filter { ContextBuilder.kindOf(it.text) == ContextKind.RuntimeState }
    .map { ContextBuilder.bodyOf(ai.xianhuang.agent.core.model.Message(ai.xianhuang.agent.core.model.Role.User, listOf(it), ai.xianhuang.agent.core.model.Author.Huanger))!! }

/**
 * 模型此刻看到的「说明」全文:开局定下的系统提示词,接上中途展开工具组时作为消息接进来的各段(去掉消息外壳)。
 * 和以前「展开后重拼的系统提示词」等价,只是位置挪到了历史里(为了缓存前缀不变)。
 */
internal fun FakeModel.seenPrompt(): String {
    val notes = requests.lastOrNull().orEmpty().filter(::isOpenedNote).map { m ->
        val t = (m.parts.first() as ai.xianhuang.agent.core.model.Part.Text).text
        openedRules(t.substringAfter('\n').substringBeforeLast('\n').trim())
    }
    return (listOf(system!!) + notes).joinToString("\n\n")
}

/** 中途展开一组时补发的说明去掉固定的开头(feedback/loop.md 的 tools_opened_rules),只剩各段原文。 */
internal fun openedRules(body: String): String =
    body.removePrefix(ai.xianhuang.agent.core.prompt.Feedback.format("tools_opened_rules", "rules" to "").trim()).trim()

/** 系统提示词开头那几层(身份、准则、通用)按本任务的工具筛过的样子;[offered] 是本任务有的工具(含按需加载的)。 */
internal fun gatedIdentity(offered: Set<String> = emptySet()): String =
    ai.xianhuang.agent.core.capability.PromptEnv(offered, false).gate(SystemPrompt.identity())
