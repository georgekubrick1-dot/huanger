package ai.xianhuang.agent.ui

/**
 * 输入框的字一边往上交给 ViewModel([sent]),一边等 ViewModel 的字再传回来;这两头不同步:快速输入时,传回来的常常是前面几次交上去的旧字。
 * 以前传回来的字和输入框里的不一样就当成「外面改了」,把输入框整个换成传回来的字,输入法刚打进去的几个字就被吞了(0.7.0.2 真机回归:任务完成页快速输入丢字)。
 * 现在传回来的字如果就是自己前面交上去、还没等到回声的某一次(或是打字之前外面和输入框一致的那份旧字),算旧回声,不动输入框;只有真的是别处改的(说完填进来、点了示例、发出去后清空)才换。
 * 纯逻辑,不依赖 Compose;[adopt] 在组合里可能被反复调用,重复调用结果一样。
 */
internal class ComposerEcho(initial: String = "") {
    private val inflight = ArrayDeque<String>()

    /** 上一次外面和输入框对上的字:输入框领先、回声还没到时,外面传回来的常常还是它。 */
    private var synced = initial

    /** 输入框里的字变了,交给了外面。 */
    fun sent(text: String) {
        inflight.addLast(text)
        while (inflight.size > MAX_INFLIGHT) inflight.removeFirst()
    }

    /** 发出去了:外面马上会清空输入框,这之后传回来的字都是真的修改,不再当旧回声。 */
    fun reset() { inflight.clear(); synced = "\u0000" }

    /** [fieldText] 是输入框里现在的字,[outside] 是外面传回来的字;返回 true 表示外面真的改了,输入框要换成 [outside]。 */
    fun adopt(fieldText: String, outside: String): Boolean {
        if (outside == fieldText) { inflight.clear(); synced = outside; return false }
        if (inflight.isNotEmpty() && (outside in inflight || outside == synced)) return false
        inflight.clear()
        synced = outside
        return true
    }

    private companion object { const val MAX_INFLIGHT = 64 }
}
