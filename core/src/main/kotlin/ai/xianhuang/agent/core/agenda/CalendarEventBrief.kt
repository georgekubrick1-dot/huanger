package ai.xianhuang.agent.core.agenda

/**
 * 手机系统日历里的一件事(只读,给 plan_add op=list_all 一起列出来):用户问「我这周有什么日程」时,
 * 闲晃日程页、提醒和手机日历要一起答。宿主只在已有读日历权限时提供,不为此弹授权。
 */
data class CalendarEventBrief(
    val title: String,
    val beginMs: Long,
    val endMs: Long,
    val allDay: Boolean = false,
    val location: String? = null,
)

/** 读手机日历 [fromMs, toMs) 之间的事;没有权限或读不到时宿主不给这个端口(为 null)。 */
typealias CalendarEventsPort = (fromMs: Long, toMs: Long) -> List<CalendarEventBrief>
