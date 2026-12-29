package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.agent.Interaction
import ai.xianhuang.agent.task.SteerNote
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * 一问一答里按时间排好的正文:模型途中写给用户的话(进度说明和给用户的回复)、用户中途主动发的话(插话)、
 * 模型的提问/确认/接管和用户的回答。
 * 各自原本的先后不变;不知道时刻的(旧记录,时刻为 0)跟在它同一类的前一条后面,不打乱。不碰界面,单测直接测。
 */
sealed interface TimelineEntry {
    /** 毫秒;不知道为 0。 */
    val at: Long

    data class Narration(val index: Int, val text: String, override val at: Long) : TimelineEntry
    data class Steer(val note: SteerNote) : TimelineEntry { override val at get() = note.at }
    data class Ask(val index: Int, val q: Interaction) : TimelineEntry { override val at get() = q.at }
    /** 给用户的回复(答他中途问的、回应他的选择):和回答一样的样式、全文显示。 */
    data class Reply(val index: Int, val text: String, override val at: Long) : TimelineEntry
}

object ChatTimeline {
    /**
     * [ex] 的正文条目,按时间合并。[narrations] 默认是这一轮全部的途中说明(在跑时由调用方去掉已在进度行里的那句);
     * [steers] 默认是这一轮全部的插话。
     */
    fun entries(
        ex: Exchange,
        narrations: List<String> = ex.narrations,
        steers: List<SteerNote> = ex.steers,
    ): List<TimelineEntry> {
        // 后来认作回复的那段(提问时一并提上来的)不再作为淡色的途中说明重复一遍
        val replied = ex.replies.mapTo(HashSet()) { it.text.trim() }
        val n = narrations.mapIndexed { i, t -> TimelineEntry.Narration(i, t, ex.narrationTimes.getOrElse(i) { 0L }) }
            .filterNot { it.text.trim() in replied }
        // 当回答用的那句已经显示在问答对里,不再单独一个气泡
        val s = steers.filterNot { it.asAnswer }.map { TimelineEntry.Steer(it) }
        // 正在等回答的那一问底部已有能点的卡(StatusCard 的 NeedCard),正文里先不画,回答后再画问答对(XH2-002)
        val pending = pendingIndex(ex)
        val q = ex.interactions.withIndex().filter { it.value.kind != "steer" && it.index != pending }.map { TimelineEntry.Ask(it.index, it.value) }
        val r = ex.replies.mapIndexed { i, b -> TimelineEntry.Reply(i, b.text, b.at) }
        return merge(listOf(n, s, q, r))
    }

    /**
     * 这一轮正停在提问/确认/接管上(状态是 NeedsInput / NeedsConfirmation / NeedsTakeover)、
     * 且最后一条提问类来回(ask/confirm/takeover)和它同类又还没回答时,给出它在 [Exchange.interactions] 里的下标;否则 -1。
     * 这一问底部已有一张能操作的卡,正文里的问答卡片(选项不能点)不再重复画。
     */
    fun pendingIndex(ex: Exchange): Int {
        val kind = when (ex.status) {
            is ExchangeStatus.NeedsInput -> "ask"
            is ExchangeStatus.NeedsConfirmation -> "confirm"
            is ExchangeStatus.NeedsTakeover -> "takeover"
            else -> return -1
        }
        val i = ex.interactions.indexOfLast { it.kind != "steer" }
        val last = ex.interactions.getOrNull(i) ?: return -1
        // 接管点了「我来操作」时这一条已记下回答,但任务仍停在接管上、底部那张卡还在(接手中):照样算正在等的这一条
        val open = last.answer == null || kind == "takeover"
        return if (last.kind == kind && open) i else -1
    }

    /**
     * 问答对右边用户那一侧的字:点的是给的选项时显式写「你选了：X」(卡片上的勾容易看漏),自己打的回答原样;没回答为 null。
     */
    fun answerLine(q: Interaction): String? {
        val a = q.answer?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (q.kind == "confirm") return confirmLabel(a)
        return if (q.kind == "ask" && q.options.any { it.trim() == a }) ai.xianhuang.agent.i18n.tr(ai.xianhuang.agent.R.string.chat_you_picked, a) else a
    }

    /**
     * 确认卡的回答在气泡里照卡上那一项的字写(界面语言):「允许这一次」「本次任务内都允许」「拒绝」。
     * 记下的回答是写死的「同意这一次 / 不同意 / 本次任务内都允许」([DecidedAnswer],和界面语言无关,旧记录也是这几个字),只在显示时换;
     * 0.7.3.4 真机 F-04:卡上选的是「拒绝」,气泡却写「不同意」。认不出的(用户自己打的字)原样。
     */
    fun confirmLabel(answer: String): String = when (answer.trim()) {
        DecidedAnswer.CONFIRM_APPROVED -> ai.xianhuang.agent.i18n.tr(ai.xianhuang.agent.R.string.chat_allow_once)
        DecidedAnswer.CONFIRM_APPROVED_TASK -> ai.xianhuang.agent.i18n.tr(ai.xianhuang.agent.R.string.confirm_allow_task)
        DecidedAnswer.CONFIRM_DECLINED -> ai.xianhuang.agent.i18n.tr(ai.xianhuang.agent.R.string.chat_refuse)
        else -> answer
    }

    /** 几列各自有序的条目合成一列:每次取各列开头里时刻最早的;开头时刻不知道(0)的直接取,保住同一列里的先后。 */
    fun merge(lists: List<List<TimelineEntry>>): List<TimelineEntry> {
        val heads = IntArray(lists.size)
        val out = ArrayList<TimelineEntry>(lists.sumOf { it.size })
        while (true) {
            var pick = -1
            for (i in lists.indices) {
                val e = lists[i].getOrNull(heads[i]) ?: continue
                if (e.at <= 0L) { pick = i; break }
                if (pick < 0 || e.at < lists[pick][heads[pick]].at) pick = i
            }
            if (pick < 0) return out
            out += lists[pick][heads[pick]]
            heads[pick]++
        }
    }
}

/**
 * 微信式的时间:和上一条隔了 [GAP_MS] 以上(或是第一条)时,在消息上方居中写一个灰色时间。
 * 今天「14:05」,昨天「昨天 14:05」,一周内「星期三 14:05」,今年「11月2日 14:05」,更早「2025年11月2日 14:05」。
 */
object ChatTime {
    const val GAP_MS = 5 * 60_000L

    /** 时刻 [at] 前要不要写时间;[previous] 是上一条写过或显示过的时刻,没有为 0。不知道时刻的不写。 */
    fun needsLabel(previous: Long, at: Long): Boolean = at > 0 && (previous <= 0 || at - previous >= GAP_MS)

    fun label(at: Long, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
        val t = Instant.ofEpochMilli(at).atZone(zone)
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val day: LocalDate = t.toLocalDate()
        val hm = t.format(HM)
        val days = ChronoUnit.DAYS.between(day, today)
        return when {
            days <= 0L -> hm
            days == 1L -> "昨天 $hm"
            days < 7L -> "${WEEK[t.dayOfWeek.value - 1]} $hm"
            day.year == today.year -> "${day.monthValue}月${day.dayOfMonth}日 $hm"
            else -> "${day.year}年${day.monthValue}月${day.dayOfMonth}日 $hm"
        }
    }

    private val HM = DateTimeFormatter.ofPattern("HH:mm")
    private val WEEK = listOf("星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日")
}

/** 顶部「工作进度」区里一条插话去向的摘要(见 [WorkPanel.feed])。 */
data class ProcessNote(val label: String, val text: String, val at: Long)
