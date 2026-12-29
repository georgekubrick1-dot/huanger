package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.Verb

/**
 * 撞步数上限时的一行画像(0.7.3.7 C7,R1-10、R6-10):撞上限的 5.8% 的运行花掉 22.4% 的 token,
 * 多页只读题每页「进入、读、返回」,返回靠一步一步 phone_back。先上报看清钱花在哪种步骤上,再定改法。
 *
 * 只从历史里的调用和结果数,不调模型、不改行为。detail 形如
 * `readonly=1;steps=35;back=9;observe=8;tap=10;scroll=3;other=5;failed=4;apps=2`。
 */
internal object StepLimitProfile {
    private val KINDS = linkedMapOf(
        "back" to setOf(Verb.Back),
        "observe" to setOf(Verb.Observe, Verb.ListElements),
        "tap" to setOf(Verb.Tap),
        "scroll" to setOf(Verb.Scroll, Verb.Swipe),
        "type" to setOf(Verb.TypeText),
        "launch" to setOf(Verb.LaunchApp),
    )
    private val APP = Regex(""""currentApp":"([^"]+)"""")
    private val FAILED = Regex(""""ok":false""")

    fun of(history: List<Message>, verbOf: (String) -> Verb?, readOnly: Boolean): String {
        val calls = history.flatMap { it.parts }.filterIsInstance<Part.ToolCall>()
        val results = history.flatMap { it.parts }.filterIsInstance<Part.ToolResult>()
        val counts = LinkedHashMap<String, Int>()
        var other = 0
        for (c in calls) {
            val kind = KINDS.entries.firstOrNull { verbOf(c.name) in it.value }?.key
            if (kind == null) other++ else counts[kind] = (counts[kind] ?: 0) + 1
        }
        val apps = results.flatMap { r -> APP.findAll(r.content).map { it.groupValues[1] }.toList() }.toSet()
        val failed = results.count { r -> r.isError || FAILED.containsMatchIn(r.content.take(40)) }
        return buildList {
            add("readonly=${if (readOnly) 1 else 0}")
            add("steps=${calls.size}")
            KINDS.keys.forEach { k -> counts[k]?.let { add("$k=$it") } }
            add("other=$other")
            add("failed=$failed")
            add("apps=${apps.size}")
        }.joinToString(";")
    }
}
