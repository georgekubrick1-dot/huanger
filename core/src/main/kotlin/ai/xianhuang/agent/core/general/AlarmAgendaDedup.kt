package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.agenda.AgendaBusinessKind
import ai.xianhuang.agent.core.agenda.AgendaItem
import ai.xianhuang.agent.core.agenda.AgendaReminder
import ai.xianhuang.agent.core.memory.Tokenize
import ai.xianhuang.agent.core.tool.ToolContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

/**
 * 同一件事已经有闲晃日程提醒,又定了闹钟(「改成闹钟」「要定个闹钟提醒」):闹钟设好后把那条日程连同它的提醒撤掉,不留两条重复提醒
 * (0.7.2 线上 c0a46013:14:58 日程和 15:00 闹钟都留着)。
 *
 * 只动这个对话里、没结束的待办类条目,提醒(没有提醒时按开始时间)和闹钟相差 [WINDOW_MS] 以内,标题和闹钟名称或用户这次的话对得上;
 * 用户说了「另外」「再加」「也留着」「两个都要」时不动。闹钟设成功以后才调,失败时原日程不动。
 */
internal object AlarmAgendaDedup {
    const val WINDOW_MS = 10 * 60_000L

    private val KEEP = Regex("另外|再加|额外|也留着|也保留|保留(?:原来|之前|那个)|两个都|都留着|都要留|日程也要|也记(?:到|在)?日程|(?i)\\b(?:as well|also keep|keep both)\\b")

    fun keepBoth(words: List<String>): Boolean = words.any { KEEP.containsMatchIn(it) }

    /** 闹钟 [hour]:[minute] 下一次响的时刻(按任务时区,从 [nowMs] 起)。 */
    fun nextRing(hour: Int, minute: Int, ctx: ToolContext, nowMs: Long = ctx.clock()): Long {
        val now = Instant.ofEpochMilli(nowMs).atZone(ctx.zone)
        var at = now.with(LocalTime.of(hour, minute))
        if (!at.isAfter(now)) at = at.plusDays(1)
        return at.toInstant().toEpochMilli()
    }

    /** 要撤掉的那条(找不到为 null)。 */
    fun match(ringMs: Long, label: String?, ctx: ToolContext): AgendaItem? {
        val store = ctx.config.agendaStore ?: return null
        val thread = ctx.config.conversationId ?: return null
        val words = ctx.config.utterances?.all.orEmpty()
        if (keepBoth(words)) return null
        val reminders = ctx.config.scheduleAdmin?.let { runCatching { AgendaReminder.times(it.all()) }.getOrDefault(emptyMap()) }.orEmpty()
        val about = terms(listOfNotNull(label) + words)
        return store.list(thread).filter { !it.deleted && !it.status.terminal && it.businessKind == AgendaBusinessKind.TASK }
            .mapNotNull { item ->
                val at = reminders[item.id] ?: item.atMs ?: return@mapNotNull null
                val gap = kotlin.math.abs(at - ringMs)
                if (gap > WINDOW_MS) return@mapNotNull null
                if (terms(listOf(item.title)).none { it in about }) return@mapNotNull null
                item to gap
            }.minByOrNull { it.second }?.first
    }

    /**
     * 模型没带 date 时的兜底:本对话里没结束的待办,标题对得上,提醒(没有提醒时按开始时间)的时:分正是 [hour]:[minute],
     * 日期却晚于闹钟下一次响的日期 [ringMs](「明天 9 点」的日程改闹钟,系统只能定到今天/最近的 9 点)。命中就不该定闹钟。
     * 用户说「另外」「也留着」也照样查:定错日期的闹钟两个都留也没用。
     */
    fun laterSameTime(hour: Int, minute: Int, ringMs: Long, label: String?, ctx: ToolContext): Pair<AgendaItem, LocalDate>? {
        val store = ctx.config.agendaStore ?: return null
        val thread = ctx.config.conversationId ?: return null
        val words = ctx.config.utterances?.all.orEmpty()
        val ringDay = Instant.ofEpochMilli(ringMs).atZone(ctx.zone).toLocalDate()
        val reminders = ctx.config.scheduleAdmin?.let { runCatching { AgendaReminder.times(it.all()) }.getOrDefault(emptyMap()) }.orEmpty()
        val about = terms(listOfNotNull(label) + words)
        return store.list(thread).filter { !it.deleted && !it.status.terminal && it.businessKind == AgendaBusinessKind.TASK }
            .firstNotNullOfOrNull { item ->
                val at = (reminders[item.id] ?: item.atMs)?.let { Instant.ofEpochMilli(it).atZone(ctx.zone) } ?: return@firstNotNullOfOrNull null
                val hit = at.hour == hour && at.minute == minute && at.toLocalDate().isAfter(ringDay) &&
                    terms(listOf(item.title)).any { it in about }
                if (hit) item to at.toLocalDate() else null
            }
    }

    /** 撤掉 [item] 和它的提醒;返回撤掉了没有。 */
    fun drop(item: AgendaItem, ctx: ToolContext): Boolean {
        val store = ctx.config.agendaStore ?: return false
        PlanAdd.dropReminder(item, ctx)
        return store.remove(item.id)
    }

    private fun terms(texts: List<String>): Set<String> =
        texts.flatMap { Tokenize.terms(it) }.filter { t -> t.length >= 2 || !Tokenize.isHan(t[0]) }.toSet()
}
