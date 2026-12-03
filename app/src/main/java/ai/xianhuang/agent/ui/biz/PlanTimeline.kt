package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.core.agenda.AgendaItem
import ai.xianhuang.agent.core.agenda.AgendaKind
import ai.xianhuang.agent.core.agenda.AgendaReminder
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import ai.xianhuang.agent.core.trigger.TriggerWindow
import ai.xianhuang.agent.core.trigger.TriggerWindowState
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId

/** 安排时间线上的一项:晃儿对话里定的定时任务 / 提醒、办成的带时间的事(订票、约车……),或规划好的路线。[atMs] 为 null 是没定时间(草稿)。 */
sealed interface PlanEntry {
    val key: String
    val atMs: Long?

    data class Schedule(val plan: TriggerDefinition, val last: TriggerWindow?) : PlanEntry {
        override val key get() = "t:${plan.id}"
        override val atMs: Long get() = plan.nextAtMs
    }

    /** 同一组的几条定时任务(外卖跟进的查单 + 问反馈)合成一张卡,见 [ScheduleGroups]。 */
    data class Group(val group: ScheduleGroup) : PlanEntry {
        override val key get() = "g:${group.group}"
        override val atMs: Long get() = group.atMs
    }

    data class Trip(val trip: TripItem, override val atMs: Long?) : PlanEntry {
        override val key get() = "r:${trip.route.id}"
    }

    /** 晃儿用 plan_add 记下的一件事;点开回到办这件事的对话。 */
    data class Agenda(val item: AgendaItem) : PlanEntry {
        override val key get() = "a:${item.id}"
        override val atMs: Long? get() = item.atMs
    }
}

/** 一天的一组;[label] 是「今天」「明天」「周三」「11月20日」。 */
data class PlanDay(val date: LocalDate, val label: String, val entries: List<PlanEntry>)

/** 整条时间线:往后按日分组,没定时间的放「待定」,过去的(最近的在前)折叠放最后。 */
data class PlanTimelineData(val days: List<PlanDay>, val pending: List<PlanEntry>, val past: List<PlanEntry>) {
    val isEmpty: Boolean get() = days.isEmpty() && pending.isEmpty() && past.isEmpty()
}

/** 安排页的时间线合并与分组(纯函数,页面只负责取数据和画)。 */
object PlanTimeline {
    private val WEEK = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

    /** 路线的出发时间(ISO,带 Z 或时差);没有或认不出为 null。 */
    fun tripTime(route: RouteItem): Long? {
        val s = route.departureAt?.takeIf(String::isNotBlank) ?: return null
        return runCatching { Instant.parse(s).toEpochMilli() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
    }

    /** 每个定时任务配上它最近的一次执行记录。日程自带的提醒(组 `agenda:`)只在那条日程卡上显示,不另出一张卡。 */
    fun schedules(triggers: List<TriggerDefinition>, windows: List<TriggerWindow>): List<PlanEntry.Schedule> {
        val lastOf = windows.groupBy { it.triggerId }.mapValues { (_, ws) -> ws.maxByOrNull { it.dueAtMs } }
        return triggers.filterNot(AgendaReminder::isAgendaReminder).map { PlanEntry.Schedule(it, lastOf[it.id]) }
    }

    /** 每个定时任务配上最近一次执行记录,带组名的同组合成一项([PlanEntry.Group]),其余一条一项。 */
    fun scheduleEntries(triggers: List<TriggerDefinition>, windows: List<TriggerWindow>): List<PlanEntry> {
        val (single, groups) = ScheduleGroups.split(schedules(triggers, windows))
        return single + groups.map { PlanEntry.Group(it) }
    }

    /**
     * 合并定时任务、晃儿记下的事与路线:时间在 [nowMs] 之前的是「已过去」(一次性做完的、停用后时间已过的、出发过的路线、
     * 标了完成或已经结束的事),其余按时间升序、按 [zone] 的日期分组;同一时间定时任务在前、记下的事其次。路线 id 重复只留一条。
     */
    fun build(
        triggers: List<TriggerDefinition>,
        windows: List<TriggerWindow>,
        trips: List<TripItem>,
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        agenda: List<AgendaItem> = emptyList(),
    ): PlanTimelineData {
        val entries: List<PlanEntry> = scheduleEntries(triggers, windows) + agenda.filterNot { it.deleted }.distinctBy { it.id }.map { PlanEntry.Agenda(it) } +
            trips.distinctBy { it.route.id }.map { PlanEntry.Trip(it, tripTime(it.route)) }
        val order = compareBy<PlanEntry>({ it.atMs }, { rank(it) }, { it.key })
        val (past, active) = entries.partition { isPast(it, nowMs) }
        val pending = active.filter { it.atMs == null }.sortedBy { it.key }
        val coming = active.filter { it.atMs != null }
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val days = coming.sortedWith(order)
            .groupBy { Instant.ofEpochMilli(it.atMs!!).atZone(zone).toLocalDate().coerceAtLeast(today) }
            .map { (d, list) -> PlanDay(d, dayLabel(d, today), list) }
        return PlanTimelineData(days, pending, past.sortedWith(order).reversed())
    }

    /**
     * 过去了:时间早于现在。开着的定时任务到点就排下一次,刚到点、调度器还没处理的那一刻仍算「今天」;
     * 停用且时间已过的(做完的一次性任务)和出发时间已过的路线进「已过去」。
     */
    private fun isPast(e: PlanEntry, nowMs: Long): Boolean = when (e) {
        is PlanEntry.Schedule -> !e.plan.enabled && e.plan.nextAtMs < nowMs
        is PlanEntry.Group -> !e.group.enabled && e.group.atMs < nowMs
        is PlanEntry.Trip -> e.atMs?.let { it < nowMs } ?: false
        is PlanEntry.Agenda -> e.item.status.terminal ||
            (e.item.status.endsWithTime &&
                (e.item.endMs ?: e.item.atMs)?.let { it < nowMs } == true)
    }

    private fun rank(e: PlanEntry): Int = when (e) {
        is PlanEntry.Schedule, is PlanEntry.Group -> 0
        is PlanEntry.Agenda -> 1
        is PlanEntry.Trip -> 2
    }

    /** 记下的事是什么的中文标签。 */
    fun kindLabel(kind: AgendaKind): String = when (kind) {
        AgendaKind.Ticket -> "车票"
        AgendaKind.Booking -> "订座"
        AgendaKind.Ride -> "用车"
        AgendaKind.Appointment -> "预约"
        AgendaKind.Todo -> "待办"
        AgendaKind.Other -> "其他"
    }

    /** 仅返回记下的事的时间文本(不含地点),供单事项详情抽屉单独分栏展示时间与地点。 */
    fun agendaTimeOnly(item: AgendaItem, zone: ZoneId = ZoneId.systemDefault()): String {
        val atMs = item.atMs ?: return "时间待定"
        val start = Instant.ofEpochMilli(atMs).atZone(zone)
        fun hm(t: java.time.ZonedDateTime) = "%02d:%02d".format(t.hour, t.minute)
        fun md(t: java.time.ZonedDateTime) = "${t.monthValue}月${t.dayOfMonth}日"
        return buildString {
            append(md(start)).append(' ').append(hm(start))
            item.endMs?.let { Instant.ofEpochMilli(it).atZone(zone) }?.let { end ->
                append('–')
                if (end.toLocalDate() != start.toLocalDate()) append(md(end)).append(' ')
                append(hm(end))
            }
        }
    }

    /** 记下的事卡片第二行:时间(同一天的结束只写钟点,跨天写日期)与地点。 */
    fun agendaWhen(item: AgendaItem, zone: ZoneId = ZoneId.systemDefault()): String {
        val time = agendaTimeOnly(item, zone)
        return listOfNotNull(time, item.place?.takeIf(String::isNotBlank)).joinToString(" · ")
    }

    /** 今天、明天、一周内写周几,今年写月日,更远写年月日。 */
    fun dayLabel(d: LocalDate, today: LocalDate): String {
        val diff = d.toEpochDay() - today.toEpochDay()
        return when {
            diff == 0L -> "今天"
            diff == 1L -> "明天"
            diff in 2..6 -> WEEK[d.dayOfWeek.value - 1]
            d.year == today.year -> "${d.monthValue}月${d.dayOfMonth}日"
            else -> "${d.year}年${d.monthValue}月${d.dayOfMonth}日"
        }
    }
}

/** 晃儿提醒里的一条:消息盒子的推送,或本机晃儿定时提醒的送达记录。 */
sealed interface ReminderRow {
    val key: String
    val atMs: Long?

    data class Inbox(val entry: InboxEntry, override val atMs: Long?) : ReminderRow {
        override val key get() = "i:${entry.id}"
    }

    /** [originRun] 是建这条提醒的那一轮(点开定位到那条消息);[threadId] 为空串时原对话已删,点开去安排页。 */
    data class Local(val triggerId: String, val threadId: String, val text: String, override val atMs: Long, val originRun: String? = null) : ReminderRow {
        /** 点开定位到哪(见 [ai.xianhuang.agent.ui.ChatFocus.reminder])。 */
        fun focus(): String? = ai.xianhuang.agent.ui.ChatFocus.reminder(triggerId, atMs, originRun, text)
        override val key get() = "l:$triggerId:$atMs"
    }
}

/** 晃儿提醒:合并消息盒子与本机已送达的提醒(纯函数)。 */
object ReminderFeed {
    fun parse(iso: String?): Long? {
        val s = iso?.takeIf(String::isNotBlank) ?: return null
        return runCatching { Instant.parse(s).toEpochMilli() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
    }

    /** 本机的提醒送达记录:窗口已送达、对应任务是固定提醒(有 reminderText)。 */
    fun local(triggers: List<TriggerDefinition>, windows: List<TriggerWindow>): List<ReminderRow.Local> {
        val byId = triggers.associateBy { it.id }
        return windows.filter { it.state == TriggerWindowState.Delivered }.mapNotNull { w ->
            val t = byId[w.triggerId] ?: return@mapNotNull null
            val text = t.reminderText?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            ReminderRow.Local(t.id, t.threadId, text, w.dueAtMs, t.anchorRun())
        }.distinctBy { it.key }
    }

    /**
     * 按时间倒序合并;没时间的消息放最后(保持原顺序)。消息盒子是分页的:还没取完([inboxComplete] 为 false)时,
     * 比已取到的最早一条还早的本机提醒先不放,等往下翻取到那里再出现,免得插在后面又被新取的消息挤到中间。
     */
    fun merge(inbox: List<InboxEntry>, triggers: List<TriggerDefinition>, windows: List<TriggerWindow>, inboxComplete: Boolean = true,
        notices: List<ReminderRow.Local> = emptyList()): List<ReminderRow> {
        val fromInbox = inbox.map { ReminderRow.Inbox(it, parse(it.occurredAt)) }
        val oldest = if (inboxComplete) null else fromInbox.mapNotNull { it.atMs }.minOrNull()
        // 0.6.17 起提醒不再写进对话,送达记录在 PlanLedger 的晃儿通知里;和账本里的按同一键去重,通知账本的(带 originRun)优先
        val locals = (notices + local(triggers, windows)).distinctBy { it.key }.filter { inboxComplete || (oldest != null && it.atMs >= oldest) }
        val rows: List<ReminderRow> = fromInbox + locals
        val (timed, untimed) = rows.partition { it.atMs != null }
        return timed.sortedByDescending { it.atMs } + untimed
    }
}
