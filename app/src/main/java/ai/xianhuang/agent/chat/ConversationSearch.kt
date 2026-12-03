package ai.xianhuang.agent.chat

import ai.xianhuang.agent.core.agent.AttachmentLines
import ai.xianhuang.agent.core.agent.QuoteMessage
import ai.xianhuang.agent.core.cap.web.AttachedPage
import ai.xianhuang.agent.core.cap.web.WebUrlPolicy
import ai.xianhuang.agent.core.userscreen.UserScreenMessage
import ai.xianhuang.agent.ui.AttachmentMessage
import ai.xianhuang.agent.ui.MarkdownModel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * 历史记录搜索的一个候选对话。[titles] 是历史记录里能看到的名字:第一项是对话标题,后面是各个话题的名字,
 * 都已经去掉附件行、网页说明(和行上显示的一样)。
 */
data class SearchCandidate(val id: String, val titles: List<String>, val pinned: Boolean = false, val updatedAt: Long = 0L)

/**
 * 一条命中。[title] 是要显示的名字(命中了哪个话题名就用哪个);片段取自正文,没有合适的正文片段时为 null。
 * [eventId] 是正文命中的那条消息(对话页里的 `body-<eventId>` 那一行),只有名字命中时为 null。
 */
data class ConversationHit(
    val id: String,
    val title: String,
    val inTitle: Boolean,
    val snippet: String?,
    val score: Int,
    val eventId: String? = null,
)

/** 一次正文搜索的结果;[truncated] 为真表示还有更多命中没返回。 */
data class SearchResult(val hits: List<ConversationHit>, val truncated: Boolean = false)

/**
 * 历史记录搜索:查对话的标题、话题名,和对话页上显示出来的正文(见 [segmentsOf])。
 * 移植自上游 Mika #459 / #494 / #566;晃儿的正文在独立账本里(见 [BodyMessageLedger]),所以按账本里的消息搜,
 * 命中带上消息编号,点结果能跳回那一条。
 *
 * 正文按 [stampOf](对话文件和正文账本里较晚的修改时间)缓存:没变就不再解析。读正文走 [bodyOf],
 * 不拿对话存储的锁,后台任务收尾往对话里补写时不会被搜索挡住。
 */
class ConversationSearch(
    private val stampOf: (String) -> Long,
    private val bodyOf: (String) -> List<BodyMessage>,
) {
    /** 一段看得见的文字,和它属于哪一条正文消息。 */
    private data class Segment(val text: String, val eventId: String)

    private data class Body(val segments: List<Segment>, val firstUser: String?)

    private data class Entry(val stamp: Long, val body: Body)

    private val lock = Any()
    private val cache = HashMap<String, Entry>()

    /**
     * 只查名字(纯内存),输入时立刻显示。所有词都在同一个名字里才算命中;
     * 有词只在正文里的先不显示,等 [search] 扫完正文再说。
     */
    fun titleMatches(query: String, candidates: List<SearchCandidate>): List<ConversationHit> {
        val terms = termsOf(query)
        if (terms.isEmpty()) return emptyList()
        val hits = candidates.mapNotNull { c ->
            val title = c.titles.firstOrNull { t -> terms.all { t.contains(it, ignoreCase = true) } } ?: return@mapNotNull null
            ConversationHit(
                c.id, title, inTitle = true, snippet = null,
                score = score(titleAll = true, bodyAll = false, titleCount = terms.size, titlePrefix = prefix(title, terms.first())),
            )
        }
        return ranked(hits, candidates).take(MAX_HITS)
    }

    /** 查名字和正文。在 IO 线程调用;读完每个对话检查一次取消,输入变了就早点停。 */
    suspend fun search(query: String, candidates: List<SearchCandidate>): SearchResult {
        val terms = termsOf(query)
        if (terms.isEmpty()) return SearchResult(emptyList())
        val hits = ArrayList<ConversationHit>(candidates.size)
        val alive = HashSet<String>(candidates.size)
        for (c in candidates) {
            currentCoroutineContext().ensureActive()
            alive += c.id
            val body = body(c.id)
            val title = bestTitle(c.titles, terms)
            val inTitle = terms.map { title.contains(it, ignoreCase = true) }
            val inBody = terms.map { t -> body.segments.any { it.text.contains(t, ignoreCase = true) } }
            // 每个词至少出现在名字或正文的一处
            if (inTitle.indices.any { !inTitle[it] && !inBody[it] }) continue
            val titleAll = inTitle.all { it }
            val best = bestSegment(body.segments, terms)
            // 名字就是第一句话(或只发了一个文件时就是文件名)、而且名字已经命中时,不再把同一句话当片段重复一遍
            val repeat = best != null && titleAll && (best.text == body.firstUser || best.text == title)
            hits += ConversationHit(
                c.id, title, inTitle = inTitle.any { it },
                snippet = best?.takeUnless { repeat }?.let(::window),
                score = score(titleAll, inBody.all { it }, inTitle.count { it }, prefix(title, terms.first())),
                // 名字已经全中、片段又是重复的:点开照常回到对话末尾,不跳到第一句
                eventId = best?.takeUnless { repeat }?.eventId,
            )
        }
        synchronized(lock) { cache.keys.retainAll(alive) }
        val sorted = ranked(hits, candidates)
        return SearchResult(sorted.take(MAX_HITS), truncated = sorted.size > MAX_HITS)
    }

    /** 丢掉一个对话的正文缓存:隐藏正文等改动可能落在同一个文件时间戳内,不能只靠 [stampOf] 判断变没变。 */
    fun forget(id: String) {
        synchronized(lock) { cache.remove(id) }
    }

    /** 清空正文缓存;历史记录关掉时调用,免得一次搜索过后一直占着所有对话的正文。 */
    fun clear() {
        synchronized(lock) { cache.clear() }
    }

    private fun body(id: String): Body {
        val stamp = runCatching { stampOf(id) }.getOrDefault(0L)
        val cached = synchronized(lock) { cache[id] }
        if (cached != null && cached.stamp == stamp) return cached.body
        val messages = runCatching { bodyOf(id) }.getOrNull().orEmpty()
        val segments = messages.flatMap { m -> segmentsOf(m).filter(String::isNotBlank).distinct().map { Segment(it, m.eventId) } }
        val firstUser = messages.firstOrNull { it.author == "user" }?.let { shown(it.text).first() }?.takeIf(String::isNotBlank)
        val body = Body(segments, firstUser)
        synchronized(lock) { cache[id] = Entry(stamp, body) }
        return body
    }

    /** 几个名字里命中词最多的那个;一样多取前面的(对话标题在最前)。 */
    private fun bestTitle(titles: List<String>, terms: List<String>): String =
        titles.maxByOrNull { t -> terms.count { t.contains(it, ignoreCase = true) } }?.takeIf { t ->
            terms.any { t.contains(it, ignoreCase = true) }
        } ?: titles.firstOrNull().orEmpty()

    /** 命中词最多的一段;一样多时取命中位置靠前的。 */
    private data class Best(val text: String, val eventId: String, val index: Int, val length: Int)

    private fun bestSegment(segments: List<Segment>, terms: List<String>): Best? {
        var best: Best? = null
        var bestCount = 0
        for (seg in segments) {
            var count = 0
            var first = -1
            var firstLength = 0
            for (term in terms) {
                val i = seg.text.indexOf(term, ignoreCase = true)
                if (i < 0) continue
                count++
                if (first < 0 || i < first) {
                    first = i
                    firstLength = term.length
                }
            }
            if (count == 0) continue
            if (count > bestCount || (count == bestCount && (best == null || first < best.index))) {
                best = Best(seg.text, seg.eventId, first, firstLength)
                bestCount = count
            }
        }
        return best
    }

    /** 命中处前后各留一段,换行压成空格;截断处加省略号。 */
    private fun window(best: Best): String {
        val text = best.text
        val start = (best.index - SNIPPET_BEFORE).coerceAtLeast(0)
        val end = (best.index + best.length + SNIPPET_AFTER).coerceAtMost(text.length)
        val head = if (start > 0) "…" else ""
        val tail = if (end < text.length) "…" else ""
        val piece = text.substring(safeStart(text, start), safeEnd(text, end)).replace(SPACE, " ").trim()
        return head + piece + tail
    }

    /** 别把 emoji 的代理对截成半个:起点落在低位代理上时往前挪一位。 */
    private fun safeStart(text: String, index: Int): Int {
        var i = index.coerceIn(0, text.length)
        if (i in 1 until text.length && Character.isLowSurrogate(text[i]) && Character.isHighSurrogate(text[i - 1])) i--
        return i
    }

    /** 终点落在低位代理上时往后挪一位,把这一对留全。 */
    private fun safeEnd(text: String, index: Int): Int {
        var i = index.coerceIn(0, text.length)
        if (i in 1 until text.length && Character.isLowSurrogate(text[i]) && Character.isHighSurrogate(text[i - 1])) i++
        return i
    }

    private fun score(titleAll: Boolean, bodyAll: Boolean, titleCount: Int, titlePrefix: Boolean): Int =
        (if (titleAll) 100 else if (titleCount > 0) 40 else 0) +
            (if (bodyAll) 30 else 0) +
            titleCount * 5 +
            (if (titlePrefix) 15 else 0)

    private fun prefix(title: String, term: String): Boolean = title.startsWith(term, ignoreCase = true)

    /** 分高的在前;同分时置顶的在前,再按最近改过的排。 */
    private fun ranked(hits: List<ConversationHit>, candidates: List<SearchCandidate>): List<ConversationHit> {
        val byId = candidates.associateBy { it.id }
        return hits.sortedWith(
            compareByDescending<ConversationHit> { it.score }
                .thenByDescending { byId[it.id]?.pinned == true }
                .thenByDescending { byId[it.id]?.updatedAt ?: 0L }
                .thenBy { it.id },
        )
    }

    companion object {
        /** 一次最多返回多少条;再多就只显示前这么多。 */
        const val MAX_HITS = 100

        private const val MAX_TERMS = 8
        private const val SNIPPET_BEFORE = 24
        private const val SNIPPET_AFTER = 48
        // Java 的 \s 只认 ASCII 空白,中文输入法的全角空格和粘贴来的 NBSP 也要算分隔
        private val SPACE = Regex("[\\s\\u3000\\u00A0]+")

        /** 查询切成关键词:空白分隔,空的和重复的不算,最多 8 个。 */
        fun termsOf(query: String): List<String> =
            query.trim().split(SPACE).filter(String::isNotEmpty).distinct().take(MAX_TERMS)

        /**
         * 一条正文在对话页上显示出来的字,和 `BodyMessageBubble` 的画法一一对应:
         * - 用户的话按气泡拆开(见 [shown]);
         * - 「晃儿帮你主动跟进」那一行只有它后面那句说明,替用户发的内部指令原文不显示也不搜;
         * - 晃儿的回答去掉 Markdown 符号,只留显示出来的字(链接留文字不留网址)。
         * 运行过程、工具输出不在正文账本里,本来就搜不到。
         */
        internal fun segmentsOf(m: BodyMessage): List<String> = when (m.author) {
            "user" -> shown(m.text)
            FOLLOWUP_AUTHOR -> listOf(m.text)
            else -> listOf(runCatching { MarkdownModel.toPlainText(m.text) }.getOrDefault(m.text))
        }

        /**
         * 用户的一句话在气泡上显示出来的字,拆法和气泡一样:网页显示网站和选中的字,引用显示引的那段,
         * 文件卡片显示文件名(照片只显示图),屏幕显示截图。页面说明那几行、引用的头、附件行里的路径和大小、屏幕那一行不显示,
         * 不拿来搜(免得搜「workspace」「KB」命中每个带附件的对话)。第一项是用户这次打的字,可能是空串。
         */
        internal fun shown(text: String): List<String> {
            val paged = AttachedPage.parse(text)
            val quoted = QuoteMessage.parse(paged.words)
            val attached = AttachmentLines.parse(quoted.words)
            val words = UserScreenMessage.parse(attached.words).words
            val page = paged.page
            val files = attached.files.map { (path, _) -> path.substringAfterLast('/') }.filterNot(AttachmentMessage::isPhoto)
            return listOf(words) + listOfNotNull(page?.let { WebUrlPolicy.host(it.url) ?: it.url }, page?.selection, quoted.quote?.text) + files
        }
    }
}
