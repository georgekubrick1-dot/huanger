package ai.xianhuang.agent.core.memory

import kotlinx.serialization.Serializable

/**
 * 用户只说过一次、没说以后都这样的喜好或做法(「语气再活泼一点」「用系统自带的日历」)。
 * [conversationId] 是说这句话的对话;[atMs] 是说的时间,过了 [MemoryCandidates.KEEP_MS] 就过期。
 */
@Serializable
data class MemoryCandidate(
    val id: String,
    val kind: MemoryKind,
    val content: String,
    val keywords: List<String> = emptyList(),
    val quote: String,
    val conversationId: String? = null,
    val atMs: Long,
)

/** 整份读写;加密落盘由 app 层实现(`files/memory/` 下,随记忆一起封存、清除)。 */
interface CandidatePersistence {
    fun load(): List<MemoryCandidate>
    fun save(items: List<MemoryCandidate>)
}

/**
 * 只出现过一次的要求(0.7.3.7 T2,用户定:默认只当这一次,不问;同样的要求第二次出现再记成长期,并告诉用户一句)。
 *
 * - 只存本机:不进提示词([MemoryContext] 只读 [MemoryStore])、不上云、不出结果卡片下的提示行,也不问用户。
 * - [KEEP_MS] 里没再出现就过期,读写时顺手丢掉;最多留 [LIMIT] 条,多了丢最旧的。
 * - 同样的要求再出现时由 [MemoryExtractor] 转成长期记忆、从这里删掉。
 * - 记忆的「待批准」状态会在卡片下问「要我以后都这样做吗?」,不能拿来记「出现过一次」,所以单独放这里。
 * 读不出(密钥库一时不可用)时当空的用、不写,免得用空表盖掉文件。
 */
class MemoryCandidates(
    private val persistence: CandidatePersistence?,
    val clock: () -> Long,
    private val ids: () -> String,
    private val keepMs: Long = KEEP_MS,
    private val limit: Int = LIMIT,
) {
    private val lock = Any()
    private var loaded = false
    private var items: List<MemoryCandidate> = emptyList()

    private fun ensure(): Boolean {
        if (loaded) return true
        items = try { persistence?.load() ?: emptyList() } catch (e: Exception) { return false }
        loaded = true
        return true
    }

    private fun fresh(list: List<MemoryCandidate>, now: Long) = list.filter { now - it.atMs in 0 until keepMs }

    /** 还没过期的。 */
    fun live(): List<MemoryCandidate> = synchronized(lock) {
        if (!ensure()) return emptyList()
        fresh(items, clock())
    }

    /** 记一条只说过一次的;内容一样的旧候选换成这条(时间和对话按这次算)。敏感内容、读不出文件时不记,返回 null。 */
    fun add(kind: MemoryKind, content: String, keywords: List<String>, quote: String, conversationId: String?): MemoryCandidate? = synchronized(lock) {
        if (!ensure()) return null
        val text = clean(content)
        if (text.isEmpty() || text.length > MemoryStore.MAX_CONTENT) return null
        val kws = keywords.map(::clean).filter { it.isNotEmpty() }.distinct().take(MemoryStore.MAX_KEYWORDS)
        if ((listOf(text, quote) + kws).any { SensitiveFilter.hit(it) != null }) return null
        val now = clock()
        val c = MemoryCandidate(ids(), kind, text, kws, quote, conversationId, now)
        commit((fresh(items, now).filter { it.content != text } + c).takeLast(limit))
        c
    }

    /** 转成长期记忆后删掉;不在了返回 false。 */
    fun remove(id: String): Boolean = synchronized(lock) {
        if (!ensure() || items.none { it.id == id }) return false
        commit(fresh(items.filter { it.id != id }, clock()))
        true
    }

    /** 「全部清除」记忆时一起清。 */
    fun clear(): Unit = synchronized(lock) {
        loaded = true
        commit(emptyList())
    }

    private fun commit(next: List<MemoryCandidate>) {
        persistence?.save(next)
        items = next
    }

    private fun clean(s: String) = WHITESPACE.replace(s.trim(), " ")

    companion object {
        /** 30 天里没再说就算了。 */
        const val KEEP_MS = 30L * 24 * 60 * 60 * 1000
        const val LIMIT = 100
        private val WHITESPACE = Regex("\\s+")
    }
}
