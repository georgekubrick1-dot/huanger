package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.biz.BizCardMarkers
import ai.xianhuang.agent.core.biz.BizCardRules
import ai.xianhuang.agent.ui.biz.CardBatchItem

/** 一段带业务卡片的回答切成的一块:一段文字,或插在那里的一排卡片。 */
internal sealed interface AnswerPiece {
    data class Text(val text: String) : AnswerPiece
    /** 一排卡片;[batch] 的序号、时刻取这排第一张卡所在的批次。 */
    data class Cards(val batch: CardBatchItem) : AnswerPiece
}

/**
 * 回答里卡片插在哪(docs/dev/chat-biz-cards.md 第一节):模型在提到某个推荐的那句后面写 `[card:N]`,
 * N 是 biz_show_cards 给这张卡的编号(`extra[marker]`),卡片就插在那一行后面;同一行、相邻几行的挨成一排。
 * - 占位引用的编号不在 [batches] 里(写错了、卡片放进了别的气泡):占位去掉,不插。
 * - 没被引用的卡片:回答里一个有效占位都没写(模型漏写、旧对话的批次没有编号)时,回答写完([finished])后按批次接在最后;
 *   还在写时先不显示,免得回答变长时被一路往下推,写完后也就不会再动。回答里写了占位,就只显示写到的那些:
 *   没写到的是模型换掉了的(例如核对目标后重写回答、改推别家),不再补在最后;只有替模型补上的卡([BizCardRules.AUTO])照样接在最后。
 * - 还在写时,结尾写到一半的占位先藏起来。
 */
internal fun answerPieces(text: String, batches: List<CardBatchItem>, finished: Boolean): List<AnswerPiece> {
    val shown = if (finished) text else BizCardMarkers.trimPartial(text)
    val byNumber = HashMap<Int, Pair<CardBatchItem, ai.xianhuang.agent.ui.biz.CardItem>>()
    batches.forEach { b -> b.cards.forEach { c -> c.extra[BizCardRules.MARKER]?.toIntOrNull()?.let { byNumber.putIfAbsent(it, b to c) } } }
    val used = HashSet<Pair<String, String>>()
    val pieces = mutableListOf<AnswerPiece>()
    BizCardMarkers.split(shown).forEach { part ->
        when (part) {
            is BizCardMarkers.Part.Text -> if (part.text.isNotBlank()) pieces += AnswerPiece.Text(part.text.trimEnd())
            is BizCardMarkers.Part.Cards -> {
                val hits = part.numbers.mapNotNull(byNumber::get).filter { (_, c) -> used.add(c.entityType to c.entityId) }
                if (hits.isNotEmpty()) pieces += AnswerPiece.Cards(hits.first().first.copy(cards = hits.map { it.second }))
            }
        }
    }
    if (finished && used.isEmpty()) batches.forEach { b ->
        val rest = b.cards.filter { used.add(it.entityType to it.entityId) }
        if (rest.isNotEmpty()) pieces += AnswerPiece.Cards(b.copy(cards = rest))
    } else if (finished) batches.forEach { b ->
        // 替模型补上的卡(存好的路线、店铺的团购)回答没引用:也接在最后,不丢
        val rest = b.cards.filter { it.extra[BizCardRules.AUTO] == "1" && used.add(it.entityType to it.entityId) }
        if (rest.isNotEmpty()) pieces += AnswerPiece.Cards(b.copy(cards = rest))
    }
    return pieces
}

/** 这段回答引用了 [batch] 里的卡片(写了它们的占位)。 */
internal fun citesAny(text: String, batch: CardBatchItem): Boolean {
    val marks = batch.cards.mapNotNull { it.extra[BizCardRules.MARKER]?.toIntOrNull() }.toSet()
    return marks.isNotEmpty() && BizCardMarkers.numbers(text).any(marks::contains)
}
