package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.core.agenda.AgendaItem
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 日程页交给晃儿的话,集中在这里生成(纯函数,时区由调用方给,界面上用 [ZoneId.systemDefault])。
 * 说到某个具体日程时都带上时间(和地点),晃儿不用再反问「几点」;晃儿日程另带日程 id,方便找到同一条。
 */
internal object SuperAgendaPrompts {
    const val SYNC_MEIYOU = "帮我打开美柚日历看一眼最近一次经期开始结束日期和下次预测经期，同步到我的日程并排好经期关怀提醒"

    fun cycleCare(active: Boolean): String =
        if (active) "帮我看一下现在的经期关怀定时提醒安排，我想跟你说一下最近的生理期情况："
        else "帮我开启经期关怀定时提醒，我跟你说一下最近一次生理期大概是什么时候："

    /** 空档建议。 */
    fun freeGap(date: LocalDate, fromHm: String, toHm: String): String =
        "${date.monthValue}月${date.dayOfMonth}日 $fromHm 到 $toHm 我有空档，帮我推荐个附近轻松的去处或安排建议"

    /** 空的一天「交晃儿安排」。 */
    fun planDay(date: LocalDate, today: LocalDate): String =
        "帮我规划一下${if (date == today) "今天" else "${date.monthValue}月${date.dayOfMonth}日"}的安排："

    // ---- 手机系统日历里的事件 ----

    /** 「会前 15 分钟提醒我」。 */
    fun eventReminder(ev: SystemCalendarEvent, zone: ZoneId): String =
        "「${ev.title}」（${eventWhen(ev, zone)}${placePart(ev.location)}，来自手机日历）开始前 15 分钟提醒我准备"

    /** 「帮我准备议程要点」。 */
    fun eventPrep(ev: SystemCalendarEvent, zone: ZoneId): String =
        "我接下来有日程「${ev.title}」（${eventWhen(ev, zone)}${placePart(ev.location)}，来自手机日历），帮我梳理一份简短的会前准备清单"

    /** 「查去 xx 的路况」(只在有地点时出现)。 */
    fun eventRoute(ev: SystemCalendarEvent, zone: ZoneId): String =
        "帮我看看去「${ev.location.orEmpty().trim()}」参加「${ev.title}」（${eventWhen(ev, zone)}）要多久、几点出发合适"

    // ---- 晃儿日程 ----

    /** 日程项快捷句后面追加「（日程 id：…，时间 …，地点：…）」。 */
    fun withAgendaRef(prompt: String, item: AgendaItem, zone: ZoneId): String =
        "$prompt（日程 id：${item.id}，时间 ${agendaWhen(item, zone)}${placePart(item.place)}）"

    // ---- 格式化 ----

    /** 「11月21日 09:00–10:00」;跨天写出结束日期;全天「11月21日 全天」;结束不晚于开始只写开始。 */
    fun eventWhen(ev: SystemCalendarEvent, zone: ZoneId): String =
        span(ev.beginMs, ev.endMs.takeIf { it > ev.beginMs }, ev.allDay, zone)

    /** 「11月21日 09:00」;没定时间的写「待定」。 */
    fun agendaWhen(item: AgendaItem, zone: ZoneId): String = item.atMs?.let { span(it, null, false, zone) } ?: "待定"

    fun span(beginMs: Long, endMs: Long?, allDay: Boolean, zone: ZoneId): String {
        // 系统日历的全天事件按 UTC 零点存
        val z = if (allDay) ZoneId.of("UTC") else zone
        val s = Instant.ofEpochMilli(beginMs).atZone(z)
        val day = "${s.monthValue}月${s.dayOfMonth}日"
        if (allDay) return "$day 全天"
        val start = "$day ${hm(s.hour, s.minute)}"
        val e = endMs?.let { Instant.ofEpochMilli(it).atZone(zone) } ?: return start
        val sameDay = e.toLocalDate() == s.toLocalDate()
        return if (sameDay) "$start–${hm(e.hour, e.minute)}" else "$start–${e.monthValue}月${e.dayOfMonth}日 ${hm(e.hour, e.minute)}"
    }

    private fun hm(h: Int, m: Int) = "%02d:%02d".format(h, m)

    private fun placePart(place: String?): String = place?.trim()?.takeIf { it.isNotEmpty() }?.let { "，地点：$it" } ?: ""
}
