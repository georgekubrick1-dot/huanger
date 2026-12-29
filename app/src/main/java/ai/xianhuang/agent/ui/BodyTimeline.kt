package ai.xianhuang.agent.ui

import ai.xianhuang.agent.chat.BodyMessage
import ai.xianhuang.agent.chat.FOLLOWUP_AUTHOR
import ai.xianhuang.agent.ui.biz.CardBatchItem

/**
 * 正文全会话排序，不按轮次分桶；辅助卡片不能改变已发布消息的身份和次序。
 * 一行是四种之一:一条已发布的正文([message];[cards] 是插在这个气泡里的业务卡片批次)、
 * 一轮里的一张提问/确认/接管卡([exchangeIndex] + [interaction],按它被提出的时刻排)、
 * 一批找不到晃儿的话可放的业务卡片([exchangeIndex] + [cards],按出卡时刻排,自己画成一个晃儿气泡),
 * 一轮里一行过去了的系统提示([exchangeIndex] + [mark]:接管交回后的「你已交回，晃儿继续」、点过的旧暂停卡,按它发生的时刻排),
 * 或一轮剩下的部分([tail]:还能操作的卡、正在写的回答、结果下面的附属卡片;[cards] 画在正在写的回答里)。
 */
internal data class BodyRow(
    val message: BodyMessage? = null,
    val exchangeIndex: Int? = null,
    val at: Long,
    val interaction: Int? = null,
    val cards: List<CardBatchItem> = emptyList(),
    val tail: Boolean = false,
    val mark: BodyMark? = null,
)

/**
 * 一轮里一行系统提示(没有执行层来回记录,记在 CardLedger 里):[key] 认是哪一条(CardRecord.id),[at] 是它发生的时刻。
 * 0.6.18.1:原来画在一轮末尾([BodyRow.tail]),一轮还在跑时末尾永远是最底下,交回后晃儿的新回复、新卡片都排到它上面去了。
 */
internal data class BodyMark(val key: String, val at: Long)

/**
 * 按时间合成一列。提问卡按 [ai.xianhuang.agent.core.agent.Interaction.at] 单独成行:用户对它的回答(正文账本里按回答时刻发布)
 * 一定排在卡片之后,不会因为卡片挂在一轮末尾而跑到卡片上面去。
 * 业务卡片([batches] 按轮次下标给)画在晃儿的话的气泡里,不在气泡外单独一行,插在那段话里写了占位 `[card:N]` 的地方(见 [answerPieces]):
 * 每批放进同一轮里出卡时刻 [CardBatchItem.at] 及之后、写了它的占位的那段话;没有哪段写(模型漏写、旧记录)时等这一轮结束,放进出卡后晃儿的最后一段话,
 * 接在那段话最后。这一轮还在跑、还没有哪段话写它的占位时放进正在写的回答;这一轮已结束、后面也没有晃儿的话时才按出卡时刻自己成一个气泡。
 * 同一时刻:正文先于提问卡,提问卡先于卡片,卡片先于那一轮剩下的部分。
 * 正在等回答的那一问也在这里单列(能点的卡就画在这一行):卡片发出后就停在它被提出的时刻,不挂在一轮末尾跟着新消息往下走;
 * 有了结果(在卡上点了、在输入框回答了、任务停了)还是这一行、同一个 key,只是变成只读(见 [ChatTimeline.pendingIndex])。
 * 旧记录的提问没有时刻(0),按那一轮开始的时刻排;没有时刻的卡片批次同样。
 * [marks] 按轮次下标给的系统提示行(见 [BodyMark]),按各自的时刻排;同一时刻排在提问卡之后、卡片之前。
 */
internal fun bodyRows(
    messages: List<BodyMessage>, exchanges: List<Exchange>, batches: List<List<CardBatchItem>> = emptyList(),
    marks: List<List<BodyMark>> = emptyList(),
): List<BodyRow> {
    val sorted = messages.distinctBy { it.eventId }.sortedWith(BodyMessage.ORDER)
    val inBubble = mutableMapOf<String, MutableList<CardBatchItem>>()
    val inTail = mutableMapOf<Int, MutableList<CardBatchItem>>()
    val shelves = mutableListOf<BodyRow>()
    exchanges.forEachIndexed { index, ex ->
        batches.getOrNull(index).orEmpty().sortedWith(compareBy({ it.at }, { it.index })).forEach { b ->
            val at = b.at.takeIf { it > 0 } ?: ex.startedAt
            // 同一轮的话:运行编号相同;旧记录的编号可能对不上(迁移正文用 runKey),退而认下一轮开始之前的话
            val next = exchanges.getOrNull(index + 1)?.startedAt?.takeIf { it > 0 } ?: Long.MAX_VALUE
            val mine = sorted.filter { it.replyBubble && it.atMs >= at && (it.runId == ex.runId || it.atMs < next) }
            // 先认回答里写了这批卡片占位的那段话;没有哪段写时(模型漏写、旧记录)等这一轮结束再放进最后一段话(通常就是最终回答)。
            // 还在跑时先放进正在写的回答,不挂到途中说明上再挪走
            val host = mine.firstOrNull { citesAny(it.text, b) } ?: mine.lastOrNull().takeIf { !ex.status.active }
            when {
                host != null -> inBubble.getOrPut(host.eventId) { mutableListOf() } += b
                ex.status.active -> inTail.getOrPut(index) { mutableListOf() } += b
                else -> shelves += BodyRow(exchangeIndex = index, cards = listOf(b), at = at)
            }
        }
    }
    val body = sorted.map { BodyRow(message = it, at = it.atMs, cards = inBubble[it.eventId].orEmpty()) }
    val asks = exchanges.flatMapIndexed { index, ex ->
        ex.interactions.withIndex().filter { it.value.kind != "steer" }.map { (q, it) ->
            BodyRow(exchangeIndex = index, interaction = q, at = it.at.takeIf { at -> at > 0 } ?: ex.startedAt)
        }
    }
    val notes = exchanges.indices.flatMap { index ->
        marks.getOrNull(index).orEmpty().map { BodyRow(exchangeIndex = index, at = it.at, mark = it) }
    }
    val tails = exchanges.mapIndexed { index, ex ->
        BodyRow(exchangeIndex = index, at = if (ex.status.active) Long.MAX_VALUE else ex.endedAt.takeIf { it > 0 } ?: ex.startedAt,
            cards = inTail[index].orEmpty(), tail = true)
    }
    return (body + asks + notes + shelves + tails).sortedWith { a, b ->
        val time = a.at.compareTo(b.at)
        if (time != 0) return@sortedWith time
        val rank = a.rank.compareTo(b.rank)
        if (rank != 0) return@sortedWith rank
        when (a.rank) {
            0 -> BodyMessage.ORDER.compare(a.message!!, b.message!!)
            else -> compareValuesBy(a, b, { it.exchangeIndex }, { it.interaction ?: -1 }, { it.mark?.key }, { it.cards.firstOrNull()?.index ?: -1 })
        }
    }
}

/** 画成晃儿气泡(见 BodyMessageBubble)的正文:不是用户的话,也不是「晃儿帮你主动跟进」那一行。 */
private val BodyMessage.replyBubble: Boolean get() = author != "user" && author != FOLLOWUP_AUTHOR

private val BodyRow.rank: Int get() = when {
    message != null -> 0
    interaction != null -> 1
    mark != null -> 2
    !tail -> 3
    else -> 4
}

/**
 * 这一轮此刻要画的实时文字。执行层把它发布成正文(先)和把它从状态里撤下(后)走两条通道到界面(ADR 0031):
 * 正文先到的那一瞬间同一段字不画两份 —— 最新一条晃儿的正文已经是这段字时,实时文字不再画。
 */
internal fun liveDraft(ex: Exchange, body: List<BodyMessage>): String? {
    val draft = ex.draft?.takeIf(String::isNotBlank) ?: return null
    val latest = body.lastOrNull { it.author == "assistant" && it.atMs >= ex.startedAt }
    return draft.takeUnless { latest != null && latest.text.trim() == draft.trim() }
}

/**
 * 正在写的回答那一行画什么(0.6.18;0.7.1.2 起占位常驻):
 * - [Draft]:模型已经开始出字(或这一轮有要放进回答里的卡片),画字;
 * - [Thinking]:这一轮还在跑([ExchangeStatus.Working])、已经开始等过模型([Exchange.thinking])、此刻没有字也没有卡——画占位气泡
 *   (几个点的动效,见 [ThinkingBubble])。执行工具、出「进展」气泡时也不撤,不再在「等模型」和「执行工具」之间一闪一闪;
 *   这一行是一轮的末尾([BodyRow.tail]),永远在进展气泡下面;
 * - [None]:不画。这一轮结束(完成 / 出错 / 取消)且没有字和卡——兜底消失;停下来等你(决策卡 / 提问 / 花钱确认 / 接管)、
 *   暂停 / 排队 / 等解锁时卡片已经摆着等你操作,也不画,等任务继续跑(回到 Working)时恢复。还没等过模型时也不画。
 * 占位和字用同一个 key 的同一行,开始出字时在同一个气泡里替换,不新建气泡。纯逻辑,单测见 ThinkingRowTest。
 */
internal enum class DraftRow { None, Thinking, Draft }

internal fun draftRow(ex: Exchange, draft: String?, hasCards: Boolean): DraftRow = when {
    !draft.isNullOrBlank() || hasCards -> DraftRow.Draft
    ex.status == ExchangeStatus.Working && (ex.waitingForModel || ex.thinking) -> DraftRow.Thinking
    else -> DraftRow.None
}
