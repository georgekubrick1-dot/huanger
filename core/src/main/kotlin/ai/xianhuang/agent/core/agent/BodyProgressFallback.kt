package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.record.BodyMessagePublisher
import ai.xianhuang.agent.core.record.Redactor
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink

/**
 * 运行中正文进展的执行层兜底(docs/decisions/0612-run-body-messages.md「修订 0.6.14.2」「修订 0.7.3.8」):
 * 一轮里连续 [STEPS] 步或 [QUIET_MS] 都没有正文进展(模型的 `<body_message>` 或上一次兜底),就把最近一步做成了的动作
 * 模型自己写的用意(调用的 reason 参数,界面上也当这一步的说法,见 [noteReason])发成一条「进展」。
 * 不调模型、不拼模板句(0.7.3.8 D5,上轮 R2-10:「进展：做了「点击 · 高德地图」。」一类动作级句子占了三成);
 * 没写用意、用意不是回答用的语言、动作没做成时不说。eventKey 按步数取,发布者按 key 去重,同一句话也不连着发两遍。
 */
internal class BodyProgressFallback(
    private val publisher: BodyMessagePublisher,
    startedAt: Long,
) : RunSink {
    private var lastBodyStep = 0
    private var lastBodyAt = startedAt
    private var latest: RunEvent.Activity? = null
    private var lastText: String? = null
    private var currentStep = 0
    /** 第几步 → 那一步调用里模型写的用意。 */
    private val reasons = HashMap<Int, String>()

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
            // 一次多步里的每一步(source = batch)和它所在那一步同一个用意
            is RunEvent.Activity -> if ((e.source == "model" || e.source == "batch") && describe(e) != null) latest = e
            else -> Unit
        }
    }

    /** 第 [step] 步的调用里模型写的用意(reason 参数;已按回答用的语言筛过)。在这一步执行之前给。 */
    @Synchronized fun noteReason(step: Int, reason: String) {
        reasons[step] = reason
    }

    /**
     * 一段话已经显示给用户、只是先不发成正文(见 [FollowUpDraft]):和发了一条进展一样重新数,不为这一会儿补兜底句
     * (它之后要么照旧发出来,要么被重写后的回答接替)。
     */
    @Synchronized fun noteShown(now: Long) {
        lastBodyAt = maxOf(lastBodyAt, now)
        lastBodyStep = maxOf(lastBodyStep, currentStep)
        latest = null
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

    /** 做成了的动作那一步的用意;没写、太长、带标记的不说。 */
    private fun describe(a: RunEvent.Activity): String? {
        if (a.failed) return null
        return reasons[a.step]?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_CHARS && '<' !in it }?.let(Redactor::text)
    }

    companion object {
        /** 连着这么多步没有正文进展就兜底一条。 */
        const val STEPS = 8
        /** 离上一条正文进展这么久就兜底一条(只在步与步之间看,不打断正在做的一步;R2-10 要每 20 秒有一条)。 */
        const val QUIET_MS = 20_000L
        /** 用意超过这么多字就不当进展说(多半不是一句话)。 */
        private const val MAX_CHARS = 60
        /** 算作「正文进展」的种类:模型的进展、计划变化、障碍,以及更正。用户输入的回执不算。 */
        val PROGRESS_KINDS = setOf("progress", "plan_changed", "blocked", "correction")
    }
}
