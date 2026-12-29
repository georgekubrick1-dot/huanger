package ai.xianhuang.agent.chat

import ai.xianhuang.agent.core.agent.TopicScope
import ai.xianhuang.agent.core.cap.web.AttachedPage
import ai.xianhuang.agent.core.decision.ClosedJudgment
import ai.xianhuang.agent.core.decision.Decider
import ai.xianhuang.agent.core.decision.DecisionPrompts
import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.userscreen.UserScreenMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * 对话的标题:第一句话发出时请模型起一次,之后不再改。模型只拿到第一句话的文字(不带屏幕、历史和别的内容);
 * 起不出来(没模型、出错、超时、回得不像标题)就什么都不记,界面照旧用第一句话。
 */
object ConversationTitler {
    const val TIMEOUT_MS = 8_000L
    private const val MAX_TITLE = 16
    private const val MAX_INPUT = 400

    /**
     * 对话 [id] 还没有标题、也还没存过任何一轮时,按 [first] 起一个记下。[models] 依次试(轻量模型在前,主模型兜底)。
     * 只发了屏幕、没有文字时不起。从不抛(取消照常往外抛)。
     */
    suspend fun ensure(store: ConversationStore, id: String, first: String, models: () -> List<ChatModel>) {
        if (store.title(id) != null || store.turns(id).isNotEmpty()) return
        val title = generate(models(), first) ?: return
        store.setTitle(id, title)
    }

    suspend fun generate(models: List<ChatModel>, first: String, timeoutMs: Long = TIMEOUT_MS): String? {
        // 网页说明不算第一句话;只带着选中的字、没写话时按选中的字起
        val page = AttachedPage.parse(first)
        val said = page.words.ifBlank { page.page?.selection.orEmpty() }
        val words = UserScreenMessage.parse(said).words.take(MAX_INPUT)
        if (words.isBlank()) return null
        val input = "<message>\n" + words.replace(TAG, "") + "\n</message>"
        val messages = listOf(Message(Role.User, listOf(Part.Text(input)), Author.User))
        for (m in models.distinct()) {
            val title = try {
                withTimeoutOrNull(timeoutMs) {
                    val reply = m.complete(Prompts.role("conversation_title"), messages, emptyList())
                    clean(reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text })
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (title != null) return title
        }
        return null
    }

    private val TAG = Regex("</?\\s*(message|current_topic|earlier_topics|topic|recent)(\\s[^>]*)?>", RegexOption.IGNORE_CASE)

    /** 每个话题给模型看最近几句用户的话。 */
    private const val RECENT_PER_TOPIC = 3
    /** 最多列几个别的话题(最近出现的在后)。 */
    const val MAX_EARLIER = 6
    /** 话题判断(开跑前同步等)的总上限:到点按接着当前话题算。 */
    const val JUDGE_TIMEOUT_MS = 8_000L

    /**
     * 同一个对话里来了第 [turnIndex] 轮(0 起)的新的一句 [message]:判断它接着当前话题、回到之前的某个话题,还是全新的话题,
     * 并记下来(新话题从这一轮起记一个话题;这一轮属于哪个话题记进 turn-topics)。返回交给任务挑之前几轮用的结论:
     * - 判不准、出错、超时、太短:[TopicScope.Verdict.Same](照旧交出全部之前几轮,和没有这个功能时一样);
     * - 接着的是之前回到过的旧话题(不是最近开的那个):按回到它算([TopicScope.Verdict.Back]);
     * - 回到旧话题:[TopicScope.Verdict.Back];全新话题:[TopicScope.Verdict.New]。
     * 决策模型只采用有把握的 same 和回到哪一个;新话题的标题要写字,仍由大模型起。从不抛(取消照常往外抛)。
     */
    suspend fun judgeTopic(
        store: ConversationStore, id: String, turnIndex: Int, message: String, models: () -> List<ChatModel>,
        decider: Decider = Decider.NONE, timeoutMs: Long = JUDGE_TIMEOUT_MS,
    ): TopicScope.Verdict {
        if (turnIndex <= 0) return TopicScope.Verdict.Same
        val turns = store.turns(id).take(turnIndex)
        if (turns.isEmpty()) return TopicScope.Verdict.Same
        val topics = store.topics(id)
        val owner = store.owners(id, turns.size)
        val currentStart = owner.last()
        val latestStart = topics.maxOf { it.start }
        // 接着当前话题时的结论:当前话题是回到过的旧话题时,只交它自己的轮次
        val same = if (currentStart != latestStart) TopicScope.Verdict.Back(currentStart) else TopicScope.Verdict.Same
        val recentOf = { start: Int ->
            turns.indices.filter { owner[it] == start && !TopicScope.notUserTurn(turns[it]) }.takeLast(RECENT_PER_TOPIC).map { turns[it].userText.take(200) }
        }
        val current = topics.firstOrNull { it.start == currentStart } ?: topics.last()
        val recent = recentOf(current.start)
        val words = UserScreenMessage.parse(AttachedPage.parse(message).words).words.take(MAX_INPUT)
        // 太短的(好的、嗯、继续)一定是接着说的
        if (recent.isEmpty() || words.isBlank() || words.trim().length < 6) return remember(store, id, turnIndex, currentStart, same)
        // 上一轮没办成(失败、未核实、取消):下一句多半是在纠正、教做法或催这件事,一律接着当前话题(0.7.2.8 8b93 第 10 轮被切成新话题、丢了上下文)
        val lastUser = turns.lastOrNull { !TopicScope.notUserTurn(it) }
        if (lastUser != null && lastUser.status != "succeeded") return remember(store, id, turnIndex, currentStart, same)
        // 别的话题:按最近出现的先后,最多 MAX_EARLIER 个,且至少有一句用户的话
        val lastSeen = topics.associate { t -> t.start to owner.indexOfLast { it == t.start } }
        val earlier = topics.filter { it.start != current.start && (lastSeen[it.start] ?: -1) >= 0 }
            .sortedBy { lastSeen[it.start] }.takeLast(MAX_EARLIER)
            .map { it to recentOf(it.start) }.filter { it.second.isNotEmpty() }
        val options = earlier.indices.map { "t${it + 1}" }
        val shift = withTimeoutOrNull(timeoutMs) {
            ClosedJudgment.judge<TopicShift?>(
                decider, TOPIC_ROLE,
                state = { DecisionPrompts.state(TOPIC_ROLE, buildJsonObject {
                    put("current_topic", buildJsonObject { put("title", current.title); putJsonArray("recent") { recent.forEach { add(it) } } })
                    put("earlier_topics", buildJsonObject {
                        earlier.forEachIndexed { i, (t, r) -> put(options[i], buildJsonObject { put("title", t.title); putJsonArray("recent") { r.forEach { add(it) } } }) }
                    })
                    put("message", words)
                }) },
                questions = { mapOf(TOPIC_QUESTION to DecisionPrompts.candidates(TOPIC_ROLE, options.map { it to mapOf("option" to it) })) },
                adopt = ClosedJudgment.single(TOPIC_QUESTION) { c ->
                    when {
                        c == "same" -> ClosedJudgment.Adopted(TopicShift.Same)
                        c in options -> ClosedJudgment.Adopted(TopicShift.Back(earlier[options.indexOf(c)].first.start))
                        else -> null
                    }
                },
                label = { s -> when (s) {
                    null -> "unsure"
                    is TopicShift.Back -> earlier.indexOfFirst { it.first.start == s.start }.takeIf { it >= 0 }?.let { options[it] } ?: "unsure"
                    else -> s.label
                } },
            ) { askTopicShift(current.title, recent, earlier.map { (t, r) -> t.title to r }, words, models())?.let { s ->
                if (s is TopicShift.BackIndex) earlier.getOrNull(s.index - 1)?.let { TopicShift.Back(it.first.start) } else s
            } }
        }
        return when (shift) {
            is TopicShift.New -> if (store.addTopic(id, turnIndex, shift.title)) TopicScope.Verdict.New(shift.title)
                else remember(store, id, turnIndex, currentStart, same)
            is TopicShift.Back -> { store.setTurnTopic(id, turnIndex, shift.start); TopicScope.Verdict.Back(shift.start) }
            TopicShift.Same -> remember(store, id, turnIndex, currentStart, same)
            // 判不准:归到当前话题,但之前几轮照旧全交
            else -> { remember(store, id, turnIndex, currentStart, same); TopicScope.Verdict.Same }
        }
    }

    /** 这一轮接着从 [start] 起的话题:和按区间推出的不一样时(当前是回到过的旧话题)才记。 */
    private fun remember(store: ConversationStore, id: String, turnIndex: Int, start: Int, verdict: TopicScope.Verdict): TopicScope.Verdict {
        val inferred = store.topics(id).map { it.start }.filter { it <= turnIndex }.maxOrNull() ?: 0
        if (inferred != start) store.setTurnTopic(id, turnIndex, start)
        return verdict
    }

    /** 旧入口:只记下话题,不要结论。 */
    suspend fun splitIfNewTopic(
        store: ConversationStore, id: String, turnIndex: Int, message: String, models: () -> List<ChatModel>,
        decider: Decider = Decider.NONE,
    ) {
        judgeTopic(store, id, turnIndex, message, models, decider)
    }

    /** 话题判断的结论:同一个,回到之前的话题,或新话题和它的标题。 */
    sealed interface TopicShift {
        val label: String
        data object Same : TopicShift { override val label = "same" }
        data class New(val title: String) : TopicShift { override val label = "new" }
        /** 回到从第 [start] 轮起的话题。 */
        data class Back(val start: Int) : TopicShift { override val label = "back" }
        /** 大模型答的 BACK: <序号>(1 起),换成 [Back] 之前的样子。 */
        data class BackIndex(val index: Int) : TopicShift { override val label = "back" }
    }

    private suspend fun askTopicShift(
        title: String, recent: List<String>, earlier: List<Pair<String, List<String>>>, words: String, models: List<ChatModel>,
    ): TopicShift? {
        val strip = { s: String -> s.replace(TAG, "") }
        val input = "<current_topic>\n${strip(title)}\n<recent>\n" + recent.joinToString("\n") { "- " + strip(it) } + "\n</recent>\n</current_topic>\n" +
            "<earlier_topics>\n" + earlier.mapIndexed { i, (t, r) ->
                "<topic number=\"${i + 1}\">\n${strip(t)}\n<recent>\n" + r.joinToString("\n") { "- " + strip(it) } + "\n</recent>\n</topic>"
            }.joinToString("\n") + (if (earlier.isEmpty()) "" else "\n") + "</earlier_topics>\n<message>\n" + strip(words) + "\n</message>"
        val messages = listOf(Message(Role.User, listOf(Part.Text(input)), Author.User))
        for (m in models.distinct()) {
            val reply = try {
                withTimeoutOrNull(TIMEOUT_MS) {
                    m.complete(Prompts.role("topic_shift"), messages, emptyList()).parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } ?: continue
            val line = reply.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: continue
            val up = line.uppercase()
            if (up.startsWith("SAME")) return TopicShift.Same
            if (up.startsWith("BACK")) {
                val n = Regex("\\d+").find(line.substringAfter(':', line.substringAfter('：', "")))?.value?.toIntOrNull()
                return if (n != null && n in 1..earlier.size) TopicShift.BackIndex(n) else null
            }
            if (up.startsWith("NEW")) {
                return clean(line.substringAfter(':', line.substringAfter('：', "")).ifBlank { words })?.let { TopicShift.New(it) }
            }
        }
        return null
    }
    /** 决策模型的调用场景与问题文件(prompts/decision/topic_shift.md)。 */
    const val TOPIC_ROLE = "topic_shift"
    const val TOPIC_QUESTION = "topic"

    private val WRAP = "\"'“”‘’「」『』《》`*#".toSet()
    private val TAIL = "。.!！?？,，;；:：、 ".toSet()

    /** 回复里第一行有字的当标题:去掉两头的引号和结尾标点、「标题:」前缀,过长截断;空的为 null。 */
    fun clean(raw: String): String? {
        var t = raw.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
        t = t.replace(Regex("^(标题|title)\\s*[:：]\\s*", RegexOption.IGNORE_CASE), "")
        t = t.trim { it in WRAP || it.isWhitespace() }.trimEnd { it in TAIL }.trim { it in WRAP || it.isWhitespace() }
        return t.take(MAX_TITLE).takeIf(String::isNotBlank)
    }
}
