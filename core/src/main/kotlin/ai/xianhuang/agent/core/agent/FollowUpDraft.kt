package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.record.BodyMessagePublisher
import ai.xianhuang.agent.core.record.Redactor

/**
 * 被「回答了却什么也没做」的提醒(`followup_nudge`)退回的那段话,先不留成过程气泡(0.7.3.5,小米 mi-F3c、荣耀 hn-B7)。
 *
 * 用户在决策卡上选了「算了」(或自己打字取消),模型直接用文字收尾;这段收尾话被提醒退回一次,模型多半只是把同样的意思再写一遍。
 * 旧稿原来在下一步开头就发成过程气泡([AgentLoop] 的 `draft:<步号>`),重写的那段作为结果交出,用户连着看到两段几乎一样的话。
 *
 * 做法(确定性,不调模型、不改提示词、不靠取消词表判断用户是不是取消了,提醒照发):
 * - 退回时 [defer]:旧稿交给 [BodyMessagePublisher.defer] 先不发。末尾说「我先看看……」这类马上要动手的旧稿
 *   ([LeakedToolCall.announced])不走这里,照原样在下一步开头当场留下——它接下来多半真去做,不是重写。
 * - 紧接着的下一条回复到了 [settle]:它仍是不带调用的一段完整文字、并且覆盖了旧稿(口径同 [AnswerCarry.covers])
 *   → 旧稿不再发,用户只看到重写后的那一段;否则(去调用工具了、只补了一句短的、被截断、不是紧接着的那一步)照旧把旧稿发成过程气泡,
 *   排在这条回复之前——宁可重复,不丢内容。旧稿从不拼进交出的回答。
 * - 这期间只要有别的正文要发(插话的回执、进展、终态……),发布者先把旧稿补发出去,顺序和原来一样;任务就此停下、失败时也照旧留下。
 */
internal class FollowUpDraft {
    /** 旧稿是第几步写的;没有先不发的为 -1。 */
    private var step = -1

    fun reset() { step = -1 }

    /**
     * 第 [step] 步的回复 [draft] 被提醒退回:先不发。返回是否留住了(是的话调用方不再把它当成下一步开头要发的旧稿)。
     * 空的、和上一条正文同文的本来就不发,不留。
     */
    fun defer(publisher: BodyMessagePublisher, draft: String?, step: Int): Boolean {
        val kept = Redactor.text(draft?.trim().orEmpty()).trim()
        if (kept.isEmpty() || publisher.snapshot().lastOrNull()?.text == kept) return false
        publisher.defer("progress", kept, eventKey = "draft:$step")
        this.step = step
        return true
    }

    /**
     * 第 [step] 步的回复到了:[next] 是它给用户看的文字,只在它是不带调用的一段完整文字时给,其余为 null。
     * 返回旧稿是不是被它覆盖、不再发了;没有先不发的旧稿、或旧稿照旧发了,返回 false。
     */
    fun settle(publisher: BodyMessagePublisher, next: String?, step: Int): Boolean {
        if (!publisher.hasDeferred) return false
        val rewrite = next?.takeIf { step == this.step + 1 }?.let { Redactor.text(it.trim()) }
        this.step = -1
        return publisher.settleDeferred { old -> rewrite != null && AnswerCarry.covers(rewrite, old) }
    }
}
