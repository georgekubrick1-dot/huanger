package ai.xianhuang.agent.core.replay

/**
 * 按模板把槽值从原话里抠出来:模板里 `{n}` 以外的固定文字逐字对上原话(比较时不看空白),每个 `{n}` 对应中间那一段,
 * 槽值取原话里那一段(去掉首尾空白,中间的空白保留)。同一个 `{n}` 出现几次要抠出同一段。
 *
 * **只认唯一的切法**:把所有能对上的切法都找出来,不止一种(「给{1}发{2}」对「给张发三发消息」可以切成
 * 张/三发消息,也可以切成 张发三/消息)就不猜,返回 null。对不上、有空槽、编号不连续(缺了 {1} 只有 {2})、
 * 原话或模板太长、切法多到数不完时也是 null——调用方交回大模型去抽。移植自上游 Mika RouteSlots(#367)。
 */
object TemplateSlots {
    private val SLOT_N = Regex("\\{(\\d+)\\}")
    const val MAX_CHARS = 2_000
    const val MAX_SLOTS = 8
    /** 搜索切法时最多试这么多个分支;超过按「数不完」处理,不猜。 */
    const val MAX_SEARCH = 256

    fun extract(template: String, goal: String): List<String>? = (bind(template, goal) as? Binding.Unique)?.values

    /** 模板和原话对得上的情况:唯一一种切法、对不上、有几种切法(或数不清、模板不合规)。 */
    sealed interface Binding {
        data class Unique(val values: List<String>) : Binding
        data object Mismatch : Binding
        data object Ambiguous : Binding
    }

    fun bind(template: String, goal: String): Binding {
        val found = splits(template, goal, limit = 2) ?: return Binding.Ambiguous
        return when (found.size) {
            0 -> Binding.Mismatch
            1 -> Binding.Unique(found.single())
            else -> Binding.Ambiguous
        }
    }

    /**
     * 最多 [limit] 种切法(每种是按 {1}、{2}… 排好的槽值);对不上为空列表,模板不合规或搜索超限为 null。
     * 给测试和 [extract] 用。
     */
    internal fun splits(template: String, goal: String, limit: Int): List<List<String>>? {
        if (template.length > MAX_CHARS || goal.length > MAX_CHARS) return null
        // 原话去掉空白后逐字比,同时记下每个字在原话里的位置,槽值从原话取
        val pos = goal.indices.filter { !goal[it].isWhitespace() }
        val g = String(CharArray(pos.size) { goal[pos[it]] })
        val t = template.filterNot { it.isWhitespace() }
        val holes = SLOT_N.findAll(t).toList()
        val ids = holes.map { it.groupValues[1].toIntOrNull() ?: return null }
        val count = ids.toSet().size
        if (count > MAX_SLOTS || ids.toSet() != (1..count).toSet()) return null
        val parts = SLOT_N.split(t)
        if (holes.isEmpty()) return if (t == g) listOf(emptyList()) else emptyList()
        // 两个槽挨着(「{1}{2}」)没有固定文字分界,怎么切都行,不猜
        if (parts.drop(1).dropLast(1).any { it.isEmpty() }) return null
        if (!g.startsWith(parts.first())) return emptyList()

        fun raw(from: Int, to: Int): String = goal.substring(pos[from], pos[to - 1] + 1).trim()

        val found = ArrayList<List<String>>()
        val ranges = arrayOfNulls<IntRange>(count)
        var searched = 0
        var exhausted = false
        fun visit(hole: Int, start: Int) {
            if (found.size >= limit || exhausted) return
            if (++searched > MAX_SEARCH) { exhausted = true; return }
            if (hole == holes.size) {
                if (start == g.length) {
                    val values = ranges.map { r -> raw(r!!.first, r.last + 1) }
                    if (values.none { it.isEmpty() } && values !in found) found += values
                }
                return
            }
            val n = ids[hole] - 1
            val next = parts[hole + 1]
            val earlier = ranges[n]
            // 同一个编号再次出现:只能是同一段
            val ends = if (earlier != null) {
                val len = earlier.last - earlier.first + 1
                if (start + len <= g.length && g.regionMatches(start, g, earlier.first, len)) sequenceOf(start + len) else emptySequence()
            } else if (next.isEmpty()) {
                // 只有最后一个槽后面会没有固定文字:吃到原话结尾
                sequenceOf(g.length)
            } else {
                generateSequence(g.indexOf(next, start + 1).takeIf { it >= 0 }) { e -> g.indexOf(next, e + 1).takeIf { it >= 0 } }
            }
            for (end in ends) {
                if (found.size >= limit || exhausted) break
                if (end <= start || !g.startsWith(next, end)) continue
                val set = earlier == null
                if (set) ranges[n] = start until end
                visit(hole + 1, end + next.length)
                if (set) ranges[n] = null
            }
        }
        visit(0, parts.first().length)
        return if (exhausted) null else found
    }
}
