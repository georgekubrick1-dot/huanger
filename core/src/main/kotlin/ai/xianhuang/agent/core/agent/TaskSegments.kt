package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.knowledge.KnowledgeStore

/**
 * 路书分段取(0.7.0.2 需求，用户 2026-11-18 拍板；0.7.1.2 实现):原话点到两个以上 App 时，按 App 拆成几段。
 * 每段各挑一本路书、各推一次规则意图，切到这一段的 App 时才换上这一段的参考。
 * 只点到一个 App(或一个都没点到)时 [split] 返回 null,调用方的行为和没有这项功能完全一样。
 *
 * 拆法是代码按 App 名切，不调模型(纯函数，可单测):
 * 1. 先按标点和先后词(先/再/然后/接着/之后/随后/最后)切成小句;
 * 2. 每个小句用知识库的同一套匹配([KnowledgeStore.matchTask])认出点到的 App;
 * 3. 没点到 App 的小句并进前一段(「…查价格，告诉我多少钱」),开头就没点到的并进第一段;
 * 4. 一个小句点到几个 App(「在淘宝和京东比价」)时，这几个 App 各成一段，共用这个小句;
 * 5. 相邻、同一 App 的小句合成一段。App 按第一次出现的先后排。
 */
data class TaskSegment(
    /** 第几段(1 起)。 */
    val index: Int,
    /** 知识条目名(如 meituan)。 */
    val app: String,
    /** 显示名(如 美团)。 */
    val display: String,
    /** 这个 App 的包名(同一 App 有几个包名时都在,如美团与美团外卖)。 */
    val packages: List<String>,
    /** 这一段的原话(原话里逐字的几段，用「，」接起来)。 */
    val clause: String,
)

object TaskSegments {
    /**
     * 总开关(默认开)。只给评测做改前改后对照用(EvalRunTest `-e evalSegments off`);App 里没有设置项。
     */
    @Volatile var enabled: Boolean = true

    /** 切小句:标点，以及先后词前面。 */
    private val PUNCT = Regex("[，,。；;！!？?\\n]+")
    private val SEQ = Regex("(?=(?:然后|接着|之后|随后|最后|再(?![见次])|先(?!生)))")
    /** 小句开头的先后词去掉(「再用滴滴查」→「用滴滴查」)。 */
    private val LEAD = Regex("^(?:然后|接着|之后|随后|最后|再|先|并且|并)+")

    internal fun clauses(goal: String): List<String> =
        goal.split(PUNCT).flatMap { it.split(SEQ) }.map { it.trim().replace(LEAD, "").trim() }.filter { it.isNotEmpty() }

    /**
     * 拆段;点到的 App(有包名的)少于两个时为 null。[installed] 同 [KnowledgeStore.matchTask]。
     */
    fun split(goal: String, knowledge: KnowledgeStore?, installed: List<Pair<String, String>> = emptyList()): List<TaskSegment>? {
        if (!enabled) return null
        val k = knowledge ?: return null
        // 整句先认一遍:整句点不到两个 App 就不拆(和现在完全一样)
        val whole = k.matchTask(goal, Int.MAX_VALUE, installed).filter { it.packages.isNotEmpty() }.distinctBy { it.name }
        if (whole.size < 2) return null
        // 每个小句点到哪些 App(只认整句里认得的那几个)
        // 一个小句点到几个 App 时按它们在小句里出现的先后排(「在淘宝和京东比价」:淘宝在前)
        fun at(c: String, e: ai.xianhuang.agent.core.knowledge.KnowledgeEntry): Int = (listOf(e.display, e.name) + e.aliases)
            .filter { it.length >= 2 }.map { c.lowercase().indexOf(it.lowercase()) }.filter { it >= 0 }.minOrNull() ?: Int.MAX_VALUE
        val parts = clauses(goal).map { c ->
            c to k.matchTask(c, Int.MAX_VALUE, installed).filter { e -> whole.any { it.name == e.name } }.sortedBy { at(c, it) }.map { it.name }.distinct()
        }
        val order = mutableListOf<String>()
        val texts = LinkedHashMap<String, MutableList<String>>()
        var last: List<String> = emptyList()
        val orphans = mutableListOf<String>()
        for ((c, apps) in parts) {
            if (apps.isEmpty()) {
                if (last.isEmpty()) orphans += c else last.forEach { a -> texts.getValue(a).add(c) }
                continue
            }
            for (a in apps) {
                if (a !in order) order += a
                val list = texts.getOrPut(a) { mutableListOf() }
                orphans.forEach { list.add(it) }
                list.add(c)
            }
            orphans.clear()
            last = apps
        }
        if (order.size < 2) return null
        return order.mapIndexed { i, name ->
            val e = whole.first { it.name == name }
            TaskSegment(i + 1, name, e.display, e.packages, texts.getValue(name).distinct().joinToString("，"))
        }
    }

    /** [pkg] 属于哪一段;不属于任何一段为 null。 */
    fun of(segments: List<TaskSegment>, pkg: String?): TaskSegment? = pkg?.let { p -> segments.firstOrNull { p in it.packages } }
}

/**
 * 模型在一段办完(或办不成)时写的结果块:`<segment_done n="1" ok="yes">结果:读到的值、文件存在哪…</segment_done>`。
 * 段与段之间只传这段结果，不传点击历史(需求第 3 条);ok="no" 时停下交给用户(第 4 条)。块不给用户看。
 */
data class SegmentDone(val n: Int, val ok: Boolean, val result: String) {
    companion object {
        // 模型常把引号写成弯引号/全角引号(<segment_done n=“1” ok=“yes”>),有时干脆不写引号:都认
        private const val Q = "[\"“”„‟＂'‘’]?"
        private val BLOCK = Regex("<segment_done\\s+n\\s*=\\s*$Q(\\d+)$Q\\s+ok\\s*=\\s*$Q(yes|no)$Q\\s*>(.*?)</segment_done\\s*>\\s*",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        /** 认不出来的整块(属性写错、写反):结果不取,但也不给用户看。 */
        private val LOOSE = Regex("<segment_done\\b[^>]*>.*?</segment_done\\s*>\\s*", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        /** 落单的标签(只有开头或只有收尾)。 */
        private val STRAY = Regex("</?segment_done\\b[^>]*>\\s*", RegexOption.IGNORE_CASE)
        private const val MAX_RESULT = 600

        private const val OPEN = "<segment_done"

        /** 流式预览用:去掉完整的块和还没写完的半截块。 */
        fun visible(text: String): String {
            if (!text.contains("segment_done", ignoreCase = true)) return text
            val t = text.replace(BLOCK, "").replace(LOOSE, "")
            val at = t.indexOf(OPEN, ignoreCase = true)
            return (if (at < 0) t else t.substring(0, at)).replace(STRAY, "")
        }

        /** 取出全部结果块，返回块和去掉块之后的文字。 */
        fun extract(text: String): Pair<List<SegmentDone>, String> {
            if (!text.contains("segment_done", ignoreCase = true)) return emptyList<SegmentDone>() to text
            val found = BLOCK.findAll(text).mapNotNull { m ->
                val n = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null
                SegmentDone(n, m.groupValues[2].equals("yes", true), m.groupValues[3].trim().take(MAX_RESULT))
            }.toList()
            return found to text.replace(BLOCK, "").replace(LOOSE, "").replace(STRAY, "").trim()
        }
    }
}
