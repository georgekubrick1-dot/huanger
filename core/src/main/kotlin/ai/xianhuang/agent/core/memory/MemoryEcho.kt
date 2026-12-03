package ai.xianhuang.agent.core.memory

/**
 * 记忆外泄的提醒:往 App 里打的字(要发给别人看的聊天、评论、表单)里出现了记忆里的事实
 * (同行人、过敏、住址这类),而这次用户自己的话里没提到。记忆是给 Huanger 办事参考的,
 * 不是让它替用户往外说的;对上了就在这一步的结果里提醒模型,发出去之前先想清楚是否真需要。
 * 学的是 QwenPaw 修过的「记忆被发到聊天渠道」那个问题。只提醒,不拦:填收货地址这类正当用法照常。
 */
object MemoryEcho {
    /** 关键词至少这么长才算(两个字的「北京」「花生」也算,一个字的不算)。 */
    private const val MIN_LEN = 2

    /** 在 [typed] 里出现、[userWords] 里没出现的记忆关键词,每条记忆最多算一次;只看事实类。 */
    fun leaked(typed: String, items: List<MemoryItem>, userWords: String): List<MemoryItem> {
        if (typed.isBlank()) return emptyList()
        val t = norm(typed); val u = norm(userWords)
        return items.filter { it.status == MemoryStatus.active && it.kind == MemoryKind.fact }.filter { m ->
            m.keywords.map(::norm).any { k -> k.length >= MIN_LEN && k in t && k !in u }
        }
    }

    private fun norm(s: String) = s.lowercase().filterNot { it.isWhitespace() }
}
