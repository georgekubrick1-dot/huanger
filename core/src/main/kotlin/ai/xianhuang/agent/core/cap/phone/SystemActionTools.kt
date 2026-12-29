package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.Observation
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.rules.Rules
import ai.xianhuang.agent.core.tool.ArgError
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.Entry
import ai.xianhuang.agent.core.tool.EvidenceLog
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.bool
import ai.xianhuang.agent.core.tool.fail
import ai.xianhuang.agent.core.tool.int
import ai.xianhuang.agent.core.tool.str
import ai.xianhuang.agent.core.tool.strArray
import ai.xianhuang.agent.core.tool.markDispatched
import ai.xianhuang.agent.core.tool.markNotOk
import ai.xianhuang.agent.core.tool.markRead
import ai.xianhuang.agent.core.tool.markVerified
import ai.xianhuang.agent.core.tool.unledgered
import ai.xianhuang.agent.core.agent.EffectEvidence
import ai.xianhuang.agent.core.agent.EffectExpect
import ai.xianhuang.agent.core.agent.EffectKind
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.SystemAction
import ai.xianhuang.agent.core.uistate.SystemActionResult
import ai.xianhuang.agent.core.uistate.action
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalDate
import ai.xianhuang.agent.core.general.AlarmDay
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/*
 * 闹钟、计时器、日程:经安卓的标准接口交给手机上的时钟、日历 App,不去一格一格操作它们的界面。
 * 没有 App 接时报 not_supported,模型退回去操作界面。只改手机上的东西、不花钱:风险同打开 App。
 */

/** 一周七天在参数里的写法 → java.util.Calendar 的星期(周日 = 1)。 */
private val WEEKDAYS = listOf("SUN", "MON", "TUE", "WED", "THU", "FRI", "SAT")

/** 结果里写给模型看的本地时间。 */
private val LOCAL_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

internal object SetAlarm : PhoneTool {
    override val verb = Verb.SetAlarm
    override val label = "设闹钟"
    override val risk = Risk.Write
    override val entry = Entry.Alone
    override val logged = true
    override val def = ToolDef("phone_set_alarm", Prompts.tool("phone_set_alarm"), mapOf(
        "hour" to int("Hour of day, 0-23 (24-hour clock).", 0, 23),
        "minute" to int("Minute, 0-59.", 0, 59),
        "label" to str("Label shown with the alarm: only words the user gave for it (e.g. 起床 when they said so); leave it out otherwise."),
        "days" to strArray("Optional repeat days: MON, TUE, WED, THU, FRI, SAT, SUN. Omit for a one-time alarm.", 7),
        "vibrate" to bool("Optional: vibrate when it rings."),
        "date" to str("Local date YYYY-MM-DD this one-time alarm is for. Required when the user named a day " +
            "(明天, 后天, 周一, 11月23日). The clock can only ring at the next hh:mm, so another day is refused."),
    ), listOf("hour", "minute"))

    /** 系统闹钟只能定「下一个 hh:mm」:用户要的是更晚的哪天,就不定,原日程不动(0.7.2.1 回归:明天 9 点的提醒改闹钟,响在今天 9 点)。 */
    internal const val WRONG_DAY = "alarm_wrong_day"
    /** 用户没说要重复,模型却带了 days:不定(见 feedback/tools.md 的 alarm.repeat_not_asked)。 */
    internal const val REPEAT_NOT_ASKED = "alarm_repeat_not_asked"

    /** 这台手机没有 App 接闹钟意图:说明在 feedback/tools.md 的 failure.alarm_not_supported。 */
    internal const val NOT_SUPPORTED = "alarm_not_supported"

    /**
     * F3/E B1:系统报的下一个闹钟就是它(check=verified)为 done_verified;更早的挡着、没报出、时钟开了新建页都只是派发了(dispatched)。
     * 期望:时钟 App 里读到这个时刻。不对的日子、没要的重复是拒绝(refused);续跑时上一次已经设好的不再进账。
     */
    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val r = setAlarm(a, ctx)
        if (r.content["ok"] != JsonPrimitive(true)) return r.markNotOk(setOf(WRONG_DAY, REPEAT_NOT_ASKED))
        val time = time(r) ?: return r.markDispatched(null)
        if (r.content["alreadySet"] == JsonPrimitive(true)) return r.markDispatched(null).unledgered()
        // 期望是一个时刻:时钟上写「凌晨3:42」「3:42 AM」也算读到(0.7.3.4 荣耀回归:逐字找「03:42」永远对不上)
        val expect = EffectExpect.Present(time, (r.content["handledBy"] as? JsonPrimitive)?.contentOrNull, clock = true).toJson(EffectKind.Create)
        val check = (r.content["check"] as? JsonPrimitive)?.contentOrNull
        return if (check == AlarmCheck.Status.VERIFIED.wire && r.content["screenOpened"] != JsonPrimitive(true))
            r.markVerified(EffectEvidence.PROVIDER, "系统的下一个闹钟 $time", expect)
        else r.markDispatched(expect)
    }

    private suspend fun setAlarm(a: Args, ctx: ToolContext): ToolExecution {
        val hour = a.int("hour", 0, 23)!!
        val minute = a.int("minute", 0, 59)!!
        val days = a.strList("days", 1, 7)?.map { d ->
            WEEKDAYS.indexOf(d.trim().uppercase().take(3)).takeIf { it >= 0 }?.plus(1)
                ?: throw ArgError("days", "items must be MON, TUE, WED, THU, FRI, SAT or SUN")
        }?.distinct()?.sorted().orEmpty()
        val label = a.str("label", max = 100)
        val vibrate = a.o["vibrate"]?.let { a.bool("vibrate", false) }
        // 用户要的是一次性的(「明天 9 点」「改成闹钟」),却带了重复的星期:不拿重复闹钟凑日期(0.7.2.1 荣耀回归问题 8:定成每周一)
        if (days.isNotEmpty() && ctx.dayWords.isNotEmpty() && !AlarmDay.repeatAsked(ctx.dayWords)) return fail(REPEAT_NOT_ASKED, Feedback["alarm.repeat_not_asked"])
        val given = a.str("date", max = 20)?.let {
            runCatching { LocalDate.parse(it.trim()) }.getOrNull() ?: throw ArgError("date", "must look like 2026-11-23")
        }
        // 模型没带 date、用户却说过「明天 / 后天」:按用户原话补上(0.7.2.1 魅族回归:「改成闹钟吧」没带 date,日期修复没触发)
        val date = given ?: if (days.isEmpty()) runCatching {
            AlarmDay.said(ctx.dayWords, Instant.ofEpochMilli(ctx.clock()).atZone(ctx.zone).toLocalDate())
        }.getOrNull() else null
        // 续跑:被打断的那次已经设好了同一个闹钟(运行记录里读的),不再交给时钟,免得两条(0.7.2.9 r2 A5)
        val dayNames = days.map { WEEKDAYS[it - 1] }
        ctx.resumedAlarms.firstOrNull { it.same(hour, minute, label, dayNames) }?.let { done ->
            ctx.alarmsSet += done.time
            done.label?.let { ctx.alarmsSet += it }
            return ToolExecution(buildJsonObject {
                put("ok", true)
                put("alreadySet", true)
                put("requested", buildJsonObject { put("time", done.time); done.label?.let { put("label", it) } })
                put("hint", Feedback.format("alarm.already_set_before_resume", "time" to done.time))
            })
        }
        val dedup = ai.xianhuang.agent.core.general.AlarmAgendaDedup
        if (days.isEmpty()) {
            val ring = dedup.nextRing(hour, minute, ctx)
            val ringDay = Instant.ofEpochMilli(ring).atZone(ctx.zone).toLocalDate()
            // 带了 date:对不上下一个 hh:mm 就不定;没带:同一件事、同一时刻、更晚日期的日程在,也不定(不调系统,日程不动)
            val wanted = when {
                date != null -> date.takeIf { it != ringDay }
                else -> runCatching { dedup.laterSameTime(hour, minute, ring, label, ctx) }.getOrNull()?.second
            }
            if (wanted != null) return wrongDay(hour, minute, ring, wanted, ctx)
        }
        val res = ctx.phone.screen.systemAction(SystemAction.SetAlarm(hour, minute, label, days, vibrate))
        // 时钟没悄悄设好、而是开了自己的新建页(Flyme 不认 SKIP_UI):不去拨轮盘、点日期,说明见 alarm.screen_opened
        if (res.result is ActionResult.Ok && res.showing) {
            return systemResult(ctx, res) {
                put("requested", buildJsonObject { put("time", "%02d:%02d".format(hour, minute)); label?.let { put("label", it) } })
                put("check", AlarmCheck.Status.NOT_SEEN.wire)
                put("hint", Feedback.format("alarm.screen_opened", "time" to "%02d:%02d".format(hour, minute)))
            }
        }
        // 没有时钟接闹钟(0.7.2.1 回归 rm/pk):单给一个码,说明里叫模型记到闲晃日程或开时钟,不去系统日历、要说清楚
        if ((res.result as? ActionResult.Failed)?.reason == SystemActionResult.NOT_SUPPORTED) {
            return systemResult(ctx, SystemActionResult(ActionResult.Failed(NOT_SUPPORTED))) {}
        }
        if (res.result is ActionResult.Ok) {
            ctx.alarmsSet += "%02d:%02d".format(hour, minute)
            label?.takeIf { it.isNotBlank() }?.let { ctx.alarmsSet += it.trim() }
            // 同一对话下一轮说「把刚才设的闹钟删掉」也认得出是本对话刚设的(见 RecentAlarms、ConfirmDecision.ownFreshAlarm)
            ai.xianhuang.agent.core.action.RecentAlarms.record(ctx.config.conversationId, "%02d:%02d".format(hour, minute), label, ctx.clock())
        }
        // 一次性闹钟设好了:同一件事的闲晃日程只报出来,不替用户删(0732 修法 F6:工具不做用户没点头的删除;删不删由模型按用户的话走 plan_add delete)
        val sameAgenda = if (res.result is ActionResult.Ok && days.isEmpty()) {
            runCatching { dedup.match(dedup.nextRing(hour, minute, ctx), label, ctx) }.getOrNull()
        } else null
        val check = AlarmCheck.of(hour, minute, res)
        val out = systemResult(ctx, res) {
            put("requested", buildJsonObject {
                put("time", "%02d:%02d".format(hour, minute))
                label?.let { put("label", it) }
                if (days.isNotEmpty()) put("days", JsonArray(days.map { JsonPrimitive(WEEKDAYS[it - 1]) }))
            })
            sameAgenda?.let { item ->
                put("sameAgenda", buildJsonObject {
                    put("id", item.id); put("title", item.title)
                    item.atMs?.let { put("atLocal", ai.xianhuang.agent.core.general.PlanAdd.localText(it, ctx.zone)) }
                    put("removed", false)
                    put("note", Feedback["alarm.same_agenda"])
                })
            }
            put("check", check.wire)
            hint(this, when (check) {
                AlarmCheck.Status.VERIFIED -> null
                AlarmCheck.Status.NOT_SEEN, AlarmCheck.Status.UNKNOWN -> Feedback["alarm.unconfirmed"]
            }, res, silent = true)
        }
        // 0.7.3.1(ecd2aa94):读到的下一个闹钟和登记者只进运行记录,不发给模型(F2),下次误判能直接查
        if (!res.alarmReadable) return out
        return out.with(record = JsonObject(out.record + ("alarmRead" to buildJsonObject {
            res.nextAlarmBefore?.let { put("before", local(it)) }
            res.nextAlarmAfter?.let { put("after", local(it)) }
            res.nextAlarmCreator?.let { put("creator", it) }
        })))
    }

    private fun wrongDay(hour: Int, minute: Int, ring: Long, wanted: LocalDate, ctx: ToolContext): ToolExecution {
        val en = java.util.Locale.ENGLISH
        val msg = Feedback.format("alarm.wrong_day", "time" to "%02d:%02d".format(hour, minute),
            "ring" to Instant.ofEpochMilli(ring).atZone(ctx.zone).format(DateTimeFormatter.ofPattern("yyyy-MM-dd EEE HH:mm", en)),
            "wanted" to wanted.format(DateTimeFormatter.ofPattern("yyyy-MM-dd EEE", en)))
        return fail(WRONG_DAY, msg)
    }

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext): String? = time(r)

    private fun time(r: ToolExecution): String? =
        ((r.content["requested"] as? JsonObject)?.get("time") as? JsonPrimitive)?.contentOrNull

    override fun observations(o: JsonObject, r: ToolExecution, log: EvidenceLog): List<Observation> {
        if (r.content["ok"] != JsonPrimitive(true)) return emptyList()
        val time = time(r) ?: return emptyList()
        if (r.content["alreadySet"] == JsonPrimitive(true)) return listOf(Observation(ObsKind.Fact, "$name: $time 的闹钟在被打断的上一次已经设好,这次没有再设", source = PHONE))
        val check = (r.content["check"] as? JsonPrimitive)?.contentOrNull
        val by = (r.content["handledBy"] as? JsonPrimitive)?.contentOrNull
        val tail = when (check) {
            AlarmCheck.Status.VERIFIED.wire -> ",系统报的下一个闹钟就是它"
            else -> ",系统没报出它(未核实)"
        }
        val same = (r.content["sameAgenda"] as? JsonObject)?.let { j ->
            val title = (j["title"] as? JsonPrimitive)?.contentOrNull
            val at = (j["atLocal"] as? JsonPrimitive)?.contentOrNull
            "；同一件事的日程「$title」${at?.let { " $it" }.orEmpty()}还在(没有删)"
        }.orEmpty()
        return listOf(Observation(ObsKind.Fact, "$name 把 $time 的闹钟交给了 ${by ?: "时钟 App"}$tail$same", source = PHONE))
    }
}

internal object SetTimer : PhoneTool {
    override val verb = Verb.SetTimer
    override val label = "设计时器"
    override val risk = Risk.Write
    override val entry = Entry.Alone
    override val logged = true
    override val def = ToolDef("phone_set_timer", Prompts.tool("phone_set_timer"), mapOf(
        "seconds" to int("Length of the timer in seconds, 1-86400.", 1, 86400),
        "label" to str("Optional label shown with the timer."),
    ), listOf("seconds"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val seconds = a.int("seconds", 1, 86400)!!
        val label = a.str("label", max = 100)
        val res = ctx.phone.screen.systemAction(SystemAction.SetTimer(seconds, label))
        val earlier = ctx.timersSet
        if (res.result is ActionResult.Ok) ctx.timersSet = earlier + 1
        // F3/E B1:只派发、不读回。期望按剩余时长比(EffectExpect.Countdown):计时页只显示剩余「00:09:58」,荣耀不显示标签,
        // 以前期望写标签,设好了也标「没能确认」,标签恰好是「10分钟」时空闲页上的预设按钮又会被当成设上了(0.7.3.7 R1 问题 3)
        return systemResult(ctx, res) {
            // 试用规则 M7-02(TM-5):原样回带请求的参数;降档时不带
            if (Rules.fires("tool.timer_result", true)) put("requested", buildJsonObject { put("seconds", seconds); label?.let { put("label", it) } })
            // S5:时钟开了自己的计时页(荣耀只能有一个计时),页上可能已经有计时在跑。这一次之前本任务交给时钟的计时个数作为事实带上:
            // 0 就是说页上已经在跑的那个不是本任务启动的。替换还是先问用户由模型按语境定,这里不拦。
            // 0.7.3.8 R1:只给一个数,模型 10 次里 5 次照样点了「重置」——通用提示「点那一页的保存才算数」把它推着去操作,
            // 数字的意思又要绕到知识里去对。所以本任务之前没设过计时时,把事实直接写在结果里(页上在跑的不是本任务的、
            // 重置或暂停会让它没了),不再给那句通用提示;先问用户的做法在技能 alarm-clock 里
            if (res.showing) put("timersSetEarlierThisTask", earlier)
            if (res.showing && earlier == 0) put("hint", Feedback["timer.page_not_this_task"]) else hint(this, null, res, silent = true)
        }.markNotOk().markDispatched(JsonObject(EffectExpect.Countdown(seconds, res.handledBy).toJson(EffectKind.Create) +
            (EffectExpect.TARGET to JsonPrimitive("计时器 " + EffectExpect.span(seconds)))))
    }

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext): String? = seconds(o)

    private fun seconds(o: JsonObject): String? = (o["seconds"] as? JsonPrimitive)?.contentOrNull?.let { "$it s" }

    override fun observations(o: JsonObject, r: ToolExecution, log: EvidenceLog): List<Observation> {
        if (r.content["ok"] != JsonPrimitive(true)) return emptyList()
        val by = (r.content["handledBy"] as? JsonPrimitive)?.contentOrNull
        // 试用规则 M8-02(TM-5):没回读也记一条「交给了时钟 App」的事实;降档时不记
        if (!Rules.fires("tool.timer_unverified", true)) return emptyList()
        return listOf(Observation(ObsKind.Fact, "$name 把 ${seconds(o)} 的计时器交给了 ${by ?: "时钟 App"}", source = PHONE))
    }
}

/** 在 Huanger 的屏上打开时钟的闹钟列表:核对、删除、改闹钟都在那一页上操作。 */
internal object ShowAlarms : PhoneTool {
    override val deferred = true
    override val verb = Verb.ShowAlarms
    override val label = "查看闹钟"
    override val risk = Risk.Write
    override val showsScreenAfter = true
    override val logged = true
    override val def = ToolDef("phone_show_alarms", Prompts.tool("phone_show_alarms"), emptyMap(), emptyList())

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        ctx.refusedPay = null
        val res = ctx.phone.screen.systemAction(SystemAction.ShowAlarms)
        if (res.result is ActionResult.Ok) ctx.appOpened = true
        // F3/E B1:打开列表页本身就是全部效果(导航),done_verified,不进账
        return systemResult(ctx, res) { hint(this, Feedback["alarms.opened"], res, silent = false) }
            .markNotOk().markRead("screen_after", res.handledBy ?: "alarms", executed = true)
    }

    override val ledgerFree = true

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext): String? = (r.content["handledBy"] as? JsonPrimitive)?.contentOrNull
}

/** 打开日历预填好的新日程页:保存由模型在那一页上点,这里不存任何东西;不要日历权限。 */
internal object AddCalendarEvent : PhoneTool {
    override val verb = Verb.AddCalendarEvent
    override val label = "添加日程"
    override val risk = Risk.Write
    override val entry = Entry.Opens
    override val showsScreenAfter = true
    override val logged = true
    override val def = ToolDef("phone_add_calendar_event", Prompts.tool("phone_add_calendar_event"), mapOf(
        "title" to str("Event title."),
        "start" to str("Start as local date-time yyyy-MM-ddTHH:mm (e.g. 2026-11-02T14:30) with no offset and no Z (this one tool takes the phone's local time as it is), or a date yyyy-MM-dd with allDay=true."),
        "end" to str("Optional end, same format as start (no offset, no Z). Defaults to one hour after start (one day for all-day events)."),
        "allDay" to bool("All-day event (default false)."),
        "location" to str("Optional location."),
        "description" to str("Optional notes."),
    ), listOf("title", "start"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val event = calendarEvent(a, ZoneId.systemDefault(), utcAllDay = false)
        ctx.refusedPay = null
        val res = ctx.phone.screen.systemAction(event)
        if (res.result is ActionResult.Ok) ctx.appOpened = true
        return systemResult(ctx, res) {
            put("requested", buildJsonObject {
                put("title", event.title); put("start", local(event.beginMs))
                event.endMs?.let { put("end", local(it)) }
                if (event.allDay) put("allDay", true)
            })
            // 试用规则 M8-03(TM-5):打开成功时附 calendar.opened 的说明;降档时不附
            hint(this, Feedback["calendar.opened"].takeIf { res.result !is ActionResult.Ok || Rules.fires("tool.calendar_opened", true) }, res, silent = false)
        }.markNotOk().markDispatched(EffectExpect.Present(event.title, res.handledBy).toJson(EffectKind.Create))
    }

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext): String? = (o["title"] as? JsonPrimitive)?.contentOrNull

    override fun observations(o: JsonObject, r: ToolExecution, log: EvidenceLog): List<Observation> {
        if (r.content["ok"] != JsonPrimitive(true)) return emptyList()
        val by = (r.content["handledBy"] as? JsonPrimitive)?.contentOrNull ?: return emptyList()
        return listOf(Observation(ObsKind.Fact, "$name 打开了 $by 的新日程页(还没保存)", source = PHONE))
    }
}

/** Android SMS 编辑页；没有发送回执就永远不报 sent。 */
internal object ComposeSms : PhoneTool {
    override val verb = Verb.ComposeSms
    override val label = "编辑短信"
    override val risk = Risk.Write
    override val entry = Entry.Opens
    override val showsScreenAfter = true
    override val logged = true
    override val def = ToolDef("phone_compose_sms", Prompts.tool("phone_compose_sms"), mapOf(
        "recipient" to str("One phone number explicitly provided by the user, including optional country code."),
        "body" to str("The exact message body authorized by the user, up to 2000 characters."),
    ), listOf("recipient", "body"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val recipient = a.str("recipient", max = 40)!!.replace(" ", "").replace("-", "")
        if (!Regex("\\+?[0-9]{3,20}").matches(recipient)) throw ArgError("recipient", "one numeric phone number required")
        val body = a.str("body", max = 2000)!!
        if (body.isBlank()) throw ArgError("body", "message must not be blank")
        val res = ctx.phone.screen.systemAction(SystemAction.ComposeSms(recipient, body))
        if (res.result is ActionResult.Ok) ctx.appOpened = true
        // F3/E B1:草稿页打开了,发没发出要在会话里读到;原来的 status=draft_opened 改叫 draft=opened,status 让给统一返回约定
        return systemResult(ctx, res) {
            put("draft", if (res.result is ActionResult.Ok) "opened" else "not_opened")
            put("sent", false)
            put("delivered", false)
            hint(this, Feedback["sms.draft"], res, silent = false)
        }.markNotOk().markDispatched(EffectExpect.Present(body.trim().take(EXPECT_TEXT_MAX), res.handledBy).toJson(EffectKind.Send))
    }

    /** 期望里只取正文前这么多字:气泡里够认出是这一条。 */
    private const val EXPECT_TEXT_MAX = 40

    override fun observations(o: JsonObject, r: ToolExecution, log: EvidenceLog): List<Observation> =
        if (r.content["ok"] == JsonPrimitive(true)) listOf(Observation(ObsKind.Fact, "打开系统短信草稿，尚未发送、无送达回执", source = PHONE)) else emptyList()
}

/**
 * 一次经日历提供方写入 1–100 条日程。整批先解析完才碰手机；全天按 UTC 日期边界，
 * 避免本地午夜在批量提供方那里被挪到另一天。这里不弹权限框，也不操作日历界面。
 */
internal object BulkAddCalendarEvents : PhoneTool {
    override val verb = Verb.BulkAddCalendarEvents
    override val label = "批量添加日程"
    override val risk = Risk.Write
    override val entry = Entry.Alone
    override val offScreen = true
    override val logged = true
    override val def = ToolDef("phone_calendar_bulk_insert", Prompts.tool("phone_calendar_bulk_insert"), mapOf(
        "events" to buildJsonObject {
            put("type", "array")
            put("description", "Events to insert, 1-100 items. All items are validated before anything is written.")
            put("minItems", 1)
            put("maxItems", 100)
            put("items", buildJsonObject {
                put("type", "object")
                put("properties", JsonObject(AddCalendarEvent.def.props))
                put("required", JsonArray(AddCalendarEvent.def.required.map(::JsonPrimitive)))
                put("additionalProperties", false)
            })
        },
    ), listOf("events"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val raw = a.o["events"] as? JsonArray ?: throw ArgError("events", "must be an array")
        if (raw.size !in 1..100) throw ArgError("events", "must have 1-100 items")
        val zone = ZoneId.systemDefault()
        val events = raw.mapIndexed { i, item ->
            val o = item as? JsonObject ?: throw ArgError("events[$i]", "must be an object")
            try {
                calendarEvent(Args(AddCalendarEvent.def, o), zone, utcAllDay = true)
            } catch (e: ArgError) {
                throw ArgError("events[$i]", e.message ?: "invalid event")
            }
        }
        ctx.refusedPay = null
        var res = ctx.phone.screen.bulkCalendarInsert(events)
        // 批量直写不可用(端口没接日历提供方):什么都没写,退回单条预填的新日程页,不改去日历界面里手点
        if ((res.result as? ActionResult.Failed)?.reason == SystemActionResult.NOT_SUPPORTED) {
            res = SystemActionResult(ActionResult.Failed(BULK_UNSUPPORTED))
        }
        if (res.result is ActionResult.Ok &&
            (res.eventUris.size != events.size || res.eventUris.any { eventId(it) == null })
        ) {
            // 提供方已开始写入后才拿到的坏结果不能当成“没写”，也不能自动重试。
            res = SystemActionResult(ActionResult.Failed("calendar_write_unconfirmed"))
        }
        // F3/E B1:提供方逐条返回了编号才算写进(tool_check);写到一半才出错的是 failed 且 executed(可能写进了几条)
        val ids = res.eventUris.mapNotNull(::eventId)
        return systemResult(ctx, res) {
            put("inserted", events.size)
            put("eventIds", JsonArray(ids.map(::JsonPrimitive)))
        }.markNotOk(executed = (res.result as? ActionResult.Failed)?.reason == "calendar_write_unconfirmed")
            .markVerified(EffectEvidence.PROVIDER, "日历提供方返回 ${ids.size} 条编号:" + ids.joinToString(","),
                EffectExpect.Present(events.first().title).toJson(EffectKind.Create))
    }

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext): String? {
        val events = o["events"] as? JsonArray ?: return null
        val first = (events.firstOrNull() as? JsonObject)?.get("title")?.let {
            (it as? JsonPrimitive)?.contentOrNull
        }
        return listOfNotNull("${events.size} 条", first).joinToString(" · ")
    }

    override fun observations(o: JsonObject, r: ToolExecution, log: EvidenceLog): List<Observation> {
        if (r.content["ok"] != JsonPrimitive(true)) return emptyList()
        val count = (r.content["inserted"] as? JsonPrimitive)?.contentOrNull ?: return emptyList()
        return listOf(Observation(ObsKind.Fact, "日历提供方已确认保存 $count 条日程", source = PHONE))
    }

    private fun eventId(uri: String): String? =
        uri.takeIf { it.startsWith("content://") }?.substringAfterLast('/')
            ?.takeIf { it.toLongOrNull()?.let { id -> id > 0 } == true }

    /** 批量直写不可用时的错误码:说明里让模型逐条用 phone_add_calendar_event(feedback/tools.md 的 failure.*)。 */
    internal const val BULK_UNSUPPORTED = "calendar_bulk_unsupported"
}

/** 单条界面预填和批量直写共用字段校验；批量全天用 UTC，单条界面保持原来的本地日期行为。 */
private fun calendarEvent(a: Args, zone: ZoneId, utcAllDay: Boolean): SystemAction.AddCalendarEvent {
    val title = a.str("title", max = 200)!!
    val allDay = a.bool("allDay", false)
    val begin = CalendarTime.parse(a.str("start")!!, allDay, zone, utcAllDay)
        ?: throw ArgError("start", "must look like 2026-11-02T14:30 (or 2026-11-02 with allDay=true)")
    val end = a.str("end")?.let {
        CalendarTime.parse(it, allDay, zone, utcAllDay) ?: throw ArgError("end", "must use the same format as start")
    }
    if (end != null && end < begin) throw ArgError("end", "must not be before start")
    return SystemAction.AddCalendarEvent(
        title, begin, end ?: CalendarTime.defaultEnd(begin, allDay), allDay,
        a.str("location", max = 200), a.str("description", max = 2000),
    )
}

/** 结果:端口的动作结果照常转(失败按错误码给说明),成功时加上接手的 App 和 [more]。 */
private fun systemResult(ctx: ToolContext, res: SystemActionResult, more: JsonObjectBuilder.() -> Unit): ToolExecution {
    val r = ctx.action(res.result)
    if (r.content["ok"] != JsonPrimitive(true)) return r
    val extra = buildJsonObject {
        res.handledBy?.let { put("handledBy", it) }
        if (res.showing) put("screenOpened", true)
        more()
    }
    // 端口给的提示(被切走、开到主屏上……)排在前面,这里的说明接在后面
    val hints = listOfNotNull((r.content["hint"] as? JsonPrimitive)?.content, (extra["hint"] as? JsonPrimitive)?.content)
    val merged = r.content + extra + (if (hints.isEmpty()) emptyMap() else mapOf("hint" to JsonPrimitive(hints.joinToString(" "))))
    return ToolExecution(JsonObject(merged), changed = r.changed)
}

/** 这一类结果的说明:本该悄悄设好的([silent])却开了界面时说这个,否则用 [normal]。 */
private fun hint(b: JsonObjectBuilder, normal: String?, res: SystemActionResult, silent: Boolean) {
    (if (silent && res.showing) Feedback["system_action.screen_opened"] else normal)?.let { b.put("hint", it) }
}

private fun local(ms: Long): String = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(LOCAL_TIME)

/** 系统报的下一个闹钟和要设的对不对得上。 */
internal object AlarmCheck {
    enum class Status(val wire: String) {
        /** 系统报的下一个闹钟就是这个时刻。 */
        VERIFIED("verified"),
        /** 系统没报出它(没有下一个闹钟,或者下一个不是它)。 */
        NOT_SEEN("not_seen"),
        /** 读不到系统的下一个闹钟。 */
        UNKNOWN("unknown"),
    }

    fun of(hour: Int, minute: Int, res: SystemActionResult, zone: ZoneId = ZoneId.systemDefault()): Status {
        if (!res.alarmReadable) return Status.UNKNOWN
        val next = res.nextAlarmAfter ?: return Status.NOT_SEEN
        val at = Instant.ofEpochMilli(next).atZone(zone)
        return if (at.hour == hour && at.minute == minute) Status.VERIFIED else Status.NOT_SEEN
    }
}

/** 日程的时间:本地日期时间(或只有日期的全天),带时区偏移的也认。 */
internal object CalendarTime {
    fun parse(s: String, allDay: Boolean, zone: ZoneId, utcAllDay: Boolean = false): Long? {
        val t = s.trim()
        runCatching { return OffsetDateTime.parse(t).toInstant().toEpochMilli() }
        runCatching { return LocalDateTime.parse(t).atZone(zone).toInstant().toEpochMilli() }
        runCatching { return LocalDateTime.parse("${t}:00").atZone(zone).toInstant().toEpochMilli() }
        if (allDay) runCatching {
            return LocalDate.parse(t).atStartOfDay(if (utcAllDay) ZoneOffset.UTC else zone).toInstant().toEpochMilli()
        }
        return null
    }

    fun defaultEnd(begin: Long, allDay: Boolean): Long = begin + if (allDay) 24 * 3_600_000L else 3_600_000L
}

