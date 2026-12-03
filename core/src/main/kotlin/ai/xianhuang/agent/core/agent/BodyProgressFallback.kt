package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.record.BodyMessagePublisher
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.ToolIndex

/**
 * 运行中正文进展的执行层兜底(docs/decisions/0612-run-body-messages.md「修订 0.6.14.2」):
 * 一轮里连续 [STEPS] 步或 [QUIET_MS] 都没有正文进展(模型的 `<body_message>` 或上一次兜底),就用最近一件实际做过的事
 * (运行记录里的 [RunEvent.Activity]:工具的界面说法 + 对象 + 读到的页面标题,和步骤列表 StepRow.title 同源)合成一条「进展」。
 * 不调模型;eventKey 按步数取,发布者按 key 去重,同一句话也不连着发两遍。只说已经发生的事,不说意图、不说完成。
 */
internal class BodyProgressFallback(
    private val publisher: BodyMessagePublisher,
    private val tools: ToolIndex,
    startedAt: Long,
) : RunSink {
    /** 包名 → App 名(装了的);认不出的包名不写进正文。 */
    var appLabel: (String) -> String? = { null }

    private var lastBodyStep = 0
    private var lastBodyAt = startedAt
    private var latest: RunEvent.Activity? = null
    private var latestStep = 0
    private var lastText: String? = null
    private var currentStep = 0

    @Synchronized override fun event(e: RunEvent) {
        when (e) {
            is RunEvent.BodyMessage -> if (e.kind in PROGRESS_KINDS) {
                lastBodyAt = e.atMs
                // 模型在第 N 步写的正文:从第 N 步之后重新数
                lastBodyStep = maxOf(lastBodyStep, currentStep)
                latest = null
            } else if (e.kind == "received") {
                // 刚收下用户的话(等回答的时间不算「久不说话」):只重新计时,步数照算
                lastBodyAt = maxOf(lastBodyAt, e.atMs)
            }
            is RunEvent.Activity -> if (e.source == "model" && describe(e) != null) {
                latest = e
                latestStep = maxOf(latestStep, e.step)
            }
            else -> Unit
        }
    }

    /**
     * 第 [step] 步开始前看一次:已做完的 step-1 步里自上一条正文起满 [STEPS] 步,或离上一条满 [QUIET_MS],
     * 且这期间有能说的新动作时发一条。返回发出的那条,没发为 null。
     */
    @Synchronized fun beforeStep(step: Int, now: Long): RunEvent.BodyMessage? {
        val done = step - 1
        currentStep = step
        val activity = latest ?: return null
        if (done - lastBodyStep < STEPS && now - lastBodyAt < QUIET_MS) return null
        val text = describe(activity) ?: return null
        if (text == lastText) { latest = null; return null }
        val published = publisher.publish("progress", text, eventKey = "fallback:$done")
        lastText = text
        // 发布者会把这条再送回 event(),这里先记下,不依赖订阅顺序
        lastBodyStep = maxOf(lastBodyStep, done)
        lastBodyAt = now
        latest = null
        return published
    }

    private fun describe(a: RunEvent.Activity): String? {
        val where = a.target?.let(::where)
        val part = a.title?.trim()?.takeIf { it.isNotEmpty() && it.length <= 40 && '<' !in it }
        if (a.kind == "observe") {
            if (where == null || a.failed) return null
            return if (part != null) fill("fallback_viewed_part", "where" to where, "part" to part) else fill("fallback_viewed", "where" to where)
        }
        val label = tools[a.label]?.label ?: return null
        val action = listOfNotNull(label, where).joinToString(" · ")
        return when {
            a.failed -> fill("fallback_failed", "action" to action)
            part != null -> fill("fallback_acted_part", "action" to action, "part" to part)
            else -> fill("fallback_acted", "action" to action)
        }
    }

    /** 对象的说法:网站原样,包名换成 App 名,认不出的包名不写。 */
    private fun where(target: String): String? {
        val t = target.trim().takeIf { it.isNotEmpty() } ?: return null
        if (t.startsWith("网站 ")) return t
        appLabel(t)?.let { return it }
        return t.takeUnless { PACKAGE.matches(it) || t.startsWith("/") || t.contains("://") }
    }

    private fun fill(name: String, vararg vars: Pair<String, Any?>) = Prompts.fill(Prompts.read("body/$name.md"), vars.toMap())

    companion object {
        /** 连着这么多步没有正文进展就兜底一条。 */
        const val STEPS = 8
        /** 离上一条正文进展这么久就兜底一条(只在步与步之间看,不打断正在做的一步)。 */
        const val QUIET_MS = 90_000L
        /** 算作「正文进展」的种类:模型的进展、计划变化、障碍,以及更正。用户输入的回执不算。 */
        val PROGRESS_KINDS = setOf("progress", "plan_changed", "blocked", "correction")
        private val PACKAGE = Regex("[a-zA-Z][\\w]*(\\.[\\w]+)+")
    }
}
