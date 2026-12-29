package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.core.agenda.AgendaItem
import ai.xianhuang.agent.core.agenda.AgendaKind
import ai.xianhuang.agent.core.agenda.CycleCalculator
import ai.xianhuang.agent.core.agenda.CyclePhaseKind
import ai.xianhuang.agent.core.agenda.CycleProfile
import ai.xianhuang.agent.core.agenda.DayCycleState
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import ai.xianhuang.agent.core.trigger.TriggerWindow
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** 超级日程图层筛选器(对标飞书/Fantastical Calendar Sets + 闲晃专属双核心)。 */
enum class SuperAgendaLayer {
    All, Work, Personal, Cycle, HuangerAuto
}

/** 日历格子上的彩色语义圆点类别。 */
enum class DayDotTone {
    Brand, Work, Personal, Auto
}

/** 日历头(周视图 7 格 / 月视图 35~42 格)里的单日投影。 */
data class CalendarDayCell(
    val date: LocalDate,
    val inCurrentMonth: Boolean,
    val isToday: Boolean,
    val isSelected: Boolean,
    /** 日历数字下方的简短副标(如「今」「初一/节气/假日」或月份首日)。 */
    val subtitle: String?,
    val dots: List<DayDotTone>,
    val cycle: DayCycleState?,
    /** 与前一天同属连续实测/预测经期或排卵窗口时左端连通,画出丝滑胶囊连带。 */
    val connectCycleStart: Boolean = false,
    val connectCycleEnd: Boolean = false,
    val isPast: Boolean = false,
)

internal fun canHandOffDay(date: LocalDate, today: LocalDate): Boolean = !date.isBefore(today)

/** 当日纵向时间流里的单元:要不是一条真实日程项,要不是两件事之间 ≥90 分钟的呼吸留白提示。 */
sealed interface SuperDaySlot {
    val key: String

    data class FreeGap(
        override val key: String,
        val minutes: Int,
        val fromHm: String,
        val toHm: String,
    ) : SuperDaySlot

    data class Item(
        val node: SuperTimelineNode,
    ) : SuperDaySlot {
        override val key: String get() = node.key
    }
}

/** 融合五路数据源后的统一事项节点。 */
sealed interface SuperTimelineNode {
    val key: String
    val startMs: Long?
    val endMs: Long?
    val allDay: Boolean
    val layer: SuperAgendaLayer
    val isPast: Boolean

    data class SystemEvent(
        val event: SystemCalendarEvent,
        override val isPast: Boolean,
    ) : SuperTimelineNode {
        override val key: String get() = event.instanceKey
        override val startMs: Long get() = event.beginMs
        override val endMs: Long get() = event.endMs
        override val allDay: Boolean get() = event.allDay
        override val layer: SuperAgendaLayer
            get() = if (event.isWorkLayer) SuperAgendaLayer.Work else SuperAgendaLayer.Personal
    }

    data class Agenda(
        val item: AgendaItem,
        override val isPast: Boolean,
        /** 这条日程自带的提醒时刻(见 AgendaReminder);没有提醒为 null。 */
        val remindAtMs: Long? = null,
    ) : SuperTimelineNode {
        override val key: String get() = "a:${item.id}"
        override val startMs: Long? get() = item.atMs
        override val endMs: Long? get() = item.endMs
        override val allDay: Boolean get() = false
        override val layer: SuperAgendaLayer
            get() = if (isWorkApp(item.sourceApp)) SuperAgendaLayer.Work else SuperAgendaLayer.Personal
    }

    data class Schedule(
        val plan: TriggerDefinition,
        val last: TriggerWindow?,
        /** 若是每日/每周循环任务投射在未来某天的虚拟时刻,给出当天投影时间戳。 */
        val projectedAtMs: Long,
        override val isPast: Boolean,
    ) : SuperTimelineNode {
        override val key: String get() = "t:${plan.id}:$projectedAtMs"
        override val startMs: Long get() = projectedAtMs
        override val endMs: Long? get() = null
        override val allDay: Boolean get() = false
        override val layer: SuperAgendaLayer get() = SuperAgendaLayer.HuangerAuto
    }

    data class Group(
        val group: ScheduleGroup,
        override val isPast: Boolean,
    ) : SuperTimelineNode {
        override val key: String get() = "g:${group.group}"
        override val startMs: Long get() = group.atMs
        override val endMs: Long? get() = null
        override val allDay: Boolean get() = false
        override val layer: SuperAgendaLayer get() = SuperAgendaLayer.HuangerAuto
    }

    data class Trip(
        val trip: TripItem,
        override val startMs: Long?,
        override val isPast: Boolean,
    ) : SuperTimelineNode {
        override val key: String get() = "r:${trip.route.id}"
        override val endMs: Long? get() = null
        override val allDay: Boolean get() = false
        override val layer: SuperAgendaLayer get() = SuperAgendaLayer.Personal
    }

    companion object {
        fun isWorkApp(sourceApp: String?): Boolean {
            val s = sourceApp?.lowercase() ?: return false
            return s.contains("钉钉") || s.contains("ding") || s.contains("飞书") ||
                s.contains("feishu") || s.contains("lark") || s.contains("企业微信") ||
                s.contains("wework") || s.contains("邮箱") || s.contains("mail") || s.contains("腾讯会议")
        }
    }
}

/** 车票/航班双站点富卡片解析结果(如「G1234 上海虹桥 → 北京南 12车05F」)。 */
data class TransitBadgeInfo(
    val code: String?,
    val fromStation: String,
    val toStation: String,
    val seatOrGate: String?,
)

/** 单日视图完整组装结果。 */
data class SuperDayProjection(
    val date: LocalDate,
    val allDayItems: List<SuperTimelineNode>,
    val slots: List<SuperDaySlot>,
    val undecidedItems: List<SuperTimelineNode>,
    val pastCount: Int,
    val activeCount: Int,
    val cycleState: DayCycleState?,
)

/**
 * 超级日程纯逻辑融合引擎(无 Android Context 依赖,100% JVM 单测可测):
 * - 周/月日历网格生成 + 多源事件圆点聚合 + Clue 连续生理带左右连通判定;
 * - 周期性定时任务(`calendarTime`)跨日期投影(点未来周三也能看见每周三的晃儿自动巡检!);
 * - 系统日历与 `AgendaStore` 同名同刻日程智能去重(晃儿刚写入系统日历又记了 `plan_add` 时不显示双份);
 * - Structured 式 ≥90 分钟空闲呼吸留白计算;
 * - 车票/航班结构化解析。
 */
object SuperAgendaModel {
    const val FREE_GAP_THRESHOLD_MINUTES = 90

    private val TRANSIT_CODE_REGEX = Regex("""\b([GDZTKCA]\d{1,4}|[A-Z0-9]{2}\d{3,4})\b""", RegexOption.IGNORE_CASE)
    private val STATION_ARROW_REGEX = Regex("""([\u4e00-\u9fa5A-Za-z]{2,10})\s*(?:->|→|—|至|到|-)\s*([\u4e00-\u9fa5A-Za-z]{2,10})""")
    private val SEAT_REGEX = Regex("""(\d{1,2}车\d{1,2}[A-DFa-df]?号?|无座|[一二特商]等座|经济舱|公务舱|\d{1,2}[A-HJ-K]座?)""")

    /** 解析标题/规格中的车次/航班与起止站,命中时渲染高质感行程票面富卡片。 */
    fun parseTransit(item: AgendaItem): TransitBadgeInfo? {
        if (item.kind != AgendaKind.Ticket && !item.title.contains("→") && !item.title.contains("航班") && !item.title.contains("高铁")) {
            return null
        }
        val combined = listOfNotNull(item.title, item.spec, item.note).joinToString(" ")
        val stations = STATION_ARROW_REGEX.find(combined) ?: return null
        val from = stations.groupValues[1].trim()
        val to = stations.groupValues[2].trim()
        if (from.isEmpty() || to.isEmpty() || from == to) return null
        val code = TRANSIT_CODE_REGEX.find(combined)?.groupValues?.get(1)?.uppercase()
        val seat = SEAT_REGEX.find(combined)?.groupValues?.get(1) ?: item.spec?.takeIf { it.length <= 20 }
        return TransitBadgeInfo(code = code, fromStation = from, toStation = to, seatOrGate = seat)
    }

    /** 以周一为一周起点,生成所选日期所在周的 7 天,或所在月的完整对齐网格(35 或 42 天)。 */
    fun calendarGrid(
        selected: LocalDate,
        today: LocalDate,
        monthExpanded: Boolean,
        layer: SuperAgendaLayer,
        triggers: List<TriggerDefinition>,
        windows: List<TriggerWindow>,
        agenda: List<AgendaItem>,
        trips: List<TripItem>,
        systemEvents: List<SystemCalendarEvent>,
        hiddenSystemKeys: Set<String>,
        cycleProfile: CycleProfile,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<CalendarDayCell> {
        val dates: List<LocalDate> = if (!monthExpanded) {
            val monday = selected.with(DayOfWeek.MONDAY)
            (0L until 7L).map { monday.plusDays(it) }
        } else {
            val ym = YearMonth.from(selected)
            val firstOfMonth = ym.atDay(1)
            val start = firstOfMonth.with(DayOfWeek.MONDAY)
            val lastOfMonth = ym.atEndOfMonth()
            val end = lastOfMonth.with(DayOfWeek.SUNDAY)
            val count = ChronoUnit.DAYS.between(start, end).toInt() + 1
            (0 until count).map { start.plusDays(it.toLong()) }
        }

        val cycleMap = if (layer == SuperAgendaLayer.Work || layer == SuperAgendaLayer.HuangerAuto) {
            emptyMap()
        } else {
            // 多算前后各 1 天以判断行首/行尾的连续带圆角连通
            CycleCalculator.range(cycleProfile, dates.first().minusDays(1), dates.last().plusDays(1))
        }

        val dotsByDate = collectDotsByDate(
            dates = dates,
            layer = layer,
            triggers = triggers,
            windows = windows,
            agenda = agenda,
            trips = trips,
            systemEvents = systemEvents.filterNot { it.instanceKey in hiddenSystemKeys },
            zone = zone,
        )

        val currentYm = YearMonth.from(selected)
        return dates.mapIndexed { idx, d ->
            val cyc = cycleMap[d]
            val prevCyc = cycleMap[d.minusDays(1)]
            val nextCyc = cycleMap[d.plusDays(1)]
            val rowCol = idx % 7
            val connectLeft = rowCol > 0 && sameBandGroup(prevCyc?.kind, cyc?.kind)
            val connectRight = rowCol < 6 && sameBandGroup(cyc?.kind, nextCyc?.kind)
            CalendarDayCell(
                date = d,
                inCurrentMonth = YearMonth.from(d) == currentYm || !monthExpanded,
                isToday = d == today,
                isPast = d.isBefore(today),
                isSelected = d == selected,
                subtitle = shortDaySubtitle(d, today),
                dots = dotsByDate[d].orEmpty().take(3),
                cycle = cyc,
                connectCycleStart = connectLeft,
                connectCycleEnd = connectRight,
            )
        }
    }

    private fun sameBandGroup(a: CyclePhaseKind?, b: CyclePhaseKind?): Boolean {
        if (a == null || b == null) return false
        fun group(k: CyclePhaseKind): Int = when (k) {
            CyclePhaseKind.RecordedPeriod -> 1
            CyclePhaseKind.PredictedPeriod -> 2
            CyclePhaseKind.OvulationWindow, CyclePhaseKind.OvulationDay -> 3
            CyclePhaseKind.PmsCare -> 4
            CyclePhaseKind.SafeWindow -> 0
        }
        val ga = group(a)
        return ga > 0 && ga == group(b)
    }

    private fun shortDaySubtitle(d: LocalDate, today: LocalDate): String? = when {
        d == today -> "今"
        d.monthValue == 1 && d.dayOfMonth == 1 -> "元旦"
        d.monthValue == 5 && d.dayOfMonth == 1 -> "劳动"
        d.monthValue == 10 && d.dayOfMonth == 1 -> "国庆"
        d.dayOfMonth == 1 -> "${d.monthValue}月"
        else -> null
    }

    /** 组装选中那一天([selectedDate])的全天项、纵向呼吸时间流与待定项。 */
    fun projectDay(
        selectedDate: LocalDate,
        nowMs: Long,
        layer: SuperAgendaLayer,
        triggers: List<TriggerDefinition>,
        windows: List<TriggerWindow>,
        agenda: List<AgendaItem>,
        trips: List<TripItem>,
        systemEvents: List<SystemCalendarEvent>,
        hiddenSystemKeys: Set<String>,
        cycleProfile: CycleProfile,
        zone: ZoneId = ZoneId.systemDefault(),
    ): SuperDayProjection {
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val cycleState = CycleCalculator.evaluate(cycleProfile, selectedDate)
        if (layer == SuperAgendaLayer.Cycle) {
            return SuperDayProjection(
                date = selectedDate,
                allDayItems = emptyList(),
                slots = emptyList(),
                undecidedItems = emptyList(),
                pastCount = 0,
                activeCount = 0,
                cycleState = cycleState,
            )
        }

        val activeAgenda = agenda.filterNot { it.deleted }.distinctBy { it.id }
        val dayAgenda = activeAgenda.filter { item ->
            val ms = item.atMs ?: return@filter false
            val itemDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
            itemDate == selectedDate
        }
        // 与 Agenda 同标题且开始时间相差 5 分钟内的系统日历事件自动去重(避免双重卡片)
        val filteredSys = systemEvents
            .filterNot { it.instanceKey in hiddenSystemKeys }
            .filter { ev -> eventCoversDate(ev, selectedDate, zone) }
            .filterNot { ev ->
                dayAgenda.any { ag ->
                    val agAt = ag.atMs
                    ag.title.trim().equals(ev.title.trim(), ignoreCase = true) &&
                        agAt != null && kotlin.math.abs(agAt - ev.beginMs) <= 300_000L
                }
            }

        val nodes = ArrayList<SuperTimelineNode>()
        val reminders = ai.xianhuang.agent.core.agenda.AgendaReminder.times(triggers)

        // 1. 系统日历
        filteredSys.forEach { ev ->
            val past = !ev.allDay && ev.endMs < nowMs
            val node = SuperTimelineNode.SystemEvent(ev, isPast = past)
            if (matchesLayer(node, layer)) nodes += node
        }

        // 2. Agenda 记下的事
        dayAgenda.forEach { item ->
            val past = item.status.terminal ||
                (item.status.endsWithTime && (item.endMs ?: item.atMs ?: Long.MAX_VALUE) < nowMs)
            val node = SuperTimelineNode.Agenda(item, isPast = past, remindAtMs = reminders[item.id])
            if (matchesLayer(node, layer)) nodes += node
        }

        // 3. 路线 Trips
        trips.distinctBy { it.route.id }.forEach { t ->
            val ms = PlanTimeline.tripTime(t.route)
            if (ms != null && Instant.ofEpochMilli(ms).atZone(zone).toLocalDate() == selectedDate) {
                val node = SuperTimelineNode.Trip(t, ms, isPast = ms < nowMs)
                if (matchesLayer(node, layer)) nodes += node
            }
        }

        // 4. 晃儿定时任务与外卖跟进组(支持按日历规则投影到所选日期!)
        val (singles, groups) = ScheduleGroups.split(PlanTimeline.schedules(triggers, windows))
        singles.forEach { s ->
            projectTriggerTimesOnDate(s.plan, selectedDate, today, zone).forEach { projMs ->
                val past = (!s.plan.enabled && projMs < nowMs) || (selectedDate.isBefore(today))
                val node = SuperTimelineNode.Schedule(s.plan, s.last, projMs, isPast = past)
                if (matchesLayer(node, layer)) nodes += node
            }
        }
        groups.forEach { g ->
            val gDate = Instant.ofEpochMilli(g.atMs).atZone(zone).toLocalDate()
            if (gDate == selectedDate) {
                val node = SuperTimelineNode.Group(g, isPast = !g.enabled && g.atMs < nowMs)
                if (matchesLayer(node, layer)) nodes += node
            }
        }

        val (allDay, timed) = nodes.partition { it.allDay }
        val sortedTimed = timed.sortedWith(
            compareBy<SuperTimelineNode>({ it.startMs ?: Long.MAX_VALUE }, { nodeRank(it) }, { it.key }),
        )

        val slots = buildBreathingSlots(sortedTimed, zone)

        // 待定事项仅在看「今天」时展示在底部,避免污染每一天
        val undecided = if (selectedDate == today) {
            val pendingAgenda = activeAgenda.filter { it.atMs == null && !it.status.terminal }
                .map { SuperTimelineNode.Agenda(it, isPast = false, remindAtMs = reminders[it.id]) }
            val pendingTrips = trips.distinctBy { it.route.id }
                .filter { PlanTimeline.tripTime(it.route) == null && it.draft }
                .map { SuperTimelineNode.Trip(it, null, isPast = false) }
            (pendingAgenda + pendingTrips).filter { matchesLayer(it, layer) }
        } else emptyList()

        val pastCount = nodes.count { it.isPast }
        val activeCount = nodes.size - pastCount

        return SuperDayProjection(
            date = selectedDate,
            allDayItems = allDay,
            slots = slots,
            undecidedItems = undecided,
            pastCount = pastCount,
            activeCount = activeCount,
            cycleState = cycleState,
        )
    }

    private fun matchesLayer(node: SuperTimelineNode, layer: SuperAgendaLayer): Boolean = when (layer) {
        SuperAgendaLayer.All -> true
        SuperAgendaLayer.Work -> node.layer == SuperAgendaLayer.Work
        SuperAgendaLayer.Personal -> node.layer == SuperAgendaLayer.Personal
        SuperAgendaLayer.HuangerAuto -> node.layer == SuperAgendaLayer.HuangerAuto
        SuperAgendaLayer.Cycle -> false
    }

    private fun nodeRank(n: SuperTimelineNode): Int = when (n) {
        is SuperTimelineNode.Schedule, is SuperTimelineNode.Group -> 0
        is SuperTimelineNode.SystemEvent -> 1
        is SuperTimelineNode.Agenda -> 2
        is SuperTimelineNode.Trip -> 3
    }

    /** 计算相邻两件有时间事项之间的呼吸留白(≥90 分钟生成一条极简留白线)。 */
    internal fun buildBreathingSlots(
        sortedTimed: List<SuperTimelineNode>,
        zone: ZoneId,
    ): List<SuperDaySlot> {
        if (sortedTimed.isEmpty()) return emptyList()
        val out = ArrayList<SuperDaySlot>(sortedTimed.size * 2)
        var prevEndMs: Long? = null
        for (node in sortedTimed) {
            val start = node.startMs
            if (prevEndMs != null && start != null && start > prevEndMs) {
                val gapMin = ((start - prevEndMs) / 60_000L).toInt()
                if (gapMin >= FREE_GAP_THRESHOLD_MINUTES) {
                    out += SuperDaySlot.FreeGap(
                        key = "gap:$prevEndMs:$start",
                        minutes = gapMin,
                        fromHm = formatHm(prevEndMs, zone),
                        toHm = formatHm(start, zone),
                    )
                }
            }
            out += SuperDaySlot.Item(node)
            if (start != null) {
                val effectiveEnd = (node.endMs ?: (start + 1_800_000L)).coerceAtLeast(start)
                prevEndMs = if (prevEndMs == null) effectiveEnd else maxOf(prevEndMs, effectiveEnd)
            }
        }
        return out
    }

    fun formatHm(ms: Long, zone: ZoneId): String {
        val z = Instant.ofEpochMilli(ms).atZone(zone)
        return "%02d:%02d".format(z.hour, z.minute)
    }

    private fun eventCoversDate(ev: SystemCalendarEvent, date: LocalDate, zone: ZoneId): Boolean {
        if (ev.allDay) {
            // Android CalendarContract 全天事件以 UTC 零点存储
            val utcZone = ZoneId.of("UTC")
            val startD = Instant.ofEpochMilli(ev.beginMs).atZone(utcZone).toLocalDate()
            val endExclusive = Instant.ofEpochMilli(ev.endMs).atZone(utcZone).toLocalDate()
            val lastInclusive = if (endExclusive.isAfter(startD)) endExclusive.minusDays(1) else startD
            return !date.isBefore(startD) && !date.isAfter(lastInclusive)
        }
        val startD = Instant.ofEpochMilli(ev.beginMs).atZone(zone).toLocalDate()
        val endD = Instant.ofEpochMilli((ev.endMs - 1L).coerceAtLeast(ev.beginMs)).atZone(zone).toLocalDate()
        return !date.isBefore(startD) && !date.isAfter(endD)
    }

    /** 将定时任务投影到某一天:一次性任务只在其 nextAtMs 那天出现;开着的日历循环任务在匹配的未来日期也投射时刻。 */
    private fun projectTriggerTimesOnDate(
        plan: TriggerDefinition,
        date: LocalDate,
        today: LocalDate,
        zone: ZoneId,
    ): List<Long> {
        val nextDate = Instant.ofEpochMilli(plan.nextAtMs).atZone(zone).toLocalDate()
        if (nextDate == date) return listOf(plan.nextAtMs)
        if (!plan.enabled || date.isBefore(today)) return emptyList()
        val calTime = plan.calendarTime
        if (calTime != null) {
            val allowedDays = plan.calendarDays
            if (allowedDays.isNotEmpty() && date.dayOfWeek.value !in allowedDays) return emptyList()
            val planZone = runCatching { ZoneId.of(plan.calendarZone ?: zone.id) }.getOrDefault(zone)
            return plan.calendarClocks().mapNotNull { hm ->
                val parts = hm.split(':')
                val h = parts.getOrNull(0)?.toIntOrNull() ?: return@mapNotNull null
                val m = parts.getOrNull(1)?.toIntOrNull() ?: return@mapNotNull null
                if (h !in 0..23 || m !in 0..59) return@mapNotNull null
                date.atTime(LocalTime.of(h, m)).atZone(planZone).toInstant().toEpochMilli()
            }
        }
        return emptyList()
    }

    private fun collectDotsByDate(
        dates: List<LocalDate>,
        layer: SuperAgendaLayer,
        triggers: List<TriggerDefinition>,
        windows: List<TriggerWindow>,
        agenda: List<AgendaItem>,
        trips: List<TripItem>,
        systemEvents: List<SystemCalendarEvent>,
        zone: ZoneId,
    ): Map<LocalDate, List<DayDotTone>> {
        if (layer == SuperAgendaLayer.Cycle) return emptyMap()
        val dateSet = dates.toSet()
        val map = HashMap<LocalDate, LinkedHashSet<DayDotTone>>()
        fun addDot(d: LocalDate, tone: DayDotTone) {
            if (d !in dateSet) return
            map.getOrPut(d) { LinkedHashSet() }.add(tone)
        }

        if (layer == SuperAgendaLayer.All || layer == SuperAgendaLayer.Work || layer == SuperAgendaLayer.Personal) {
            for (ev in systemEvents) {
                if (layer == SuperAgendaLayer.Work && !ev.isWorkLayer) continue
                if (layer == SuperAgendaLayer.Personal && ev.isWorkLayer) continue
                val tone = if (ev.isWorkLayer) DayDotTone.Work else DayDotTone.Personal
                for (d in dates) {
                    if (eventCoversDate(ev, d, zone)) addDot(d, tone)
                }
            }
            for (ag in agenda.filterNot { it.deleted }) {
                val ms = ag.atMs ?: continue
                val isWork = SuperTimelineNode.isWorkApp(ag.sourceApp)
                if (layer == SuperAgendaLayer.Work && !isWork) continue
                if (layer == SuperAgendaLayer.Personal && isWork) continue
                val d = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
                addDot(d, if (isWork) DayDotTone.Work else DayDotTone.Brand)
            }
            if (layer != SuperAgendaLayer.Work) {
                for (t in trips) {
                    val ms = PlanTimeline.tripTime(t.route) ?: continue
                    val d = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
                    addDot(d, DayDotTone.Personal)
                }
            }
        }

        if (layer == SuperAgendaLayer.All || layer == SuperAgendaLayer.HuangerAuto) {
            val today = LocalDate.now(zone)
            val (singles, groups) = ScheduleGroups.split(PlanTimeline.schedules(triggers, windows))
            for (s in singles) {
                for (d in dates) {
                    if (projectTriggerTimesOnDate(s.plan, d, today, zone).isNotEmpty()) {
                        addDot(d, DayDotTone.Auto)
                    }
                }
            }
            for (g in groups) {
                val d = Instant.ofEpochMilli(g.atMs).atZone(zone).toLocalDate()
                addDot(d, DayDotTone.Auto)
            }
        }

        return map.mapValues { it.value.toList() }
    }
}
