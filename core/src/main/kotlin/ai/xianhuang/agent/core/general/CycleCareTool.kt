package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.agenda.CycleCalculator
import ai.xianhuang.agent.core.agenda.CycleCareFollowup
import ai.xianhuang.agent.core.agenda.CycleCarePort
import ai.xianhuang.agent.core.agenda.CycleCareStage
import ai.xianhuang.agent.core.agenda.CycleCareState
import ai.xianhuang.agent.core.agenda.CyclePhaseKind
import ai.xianhuang.agent.core.agenda.CyclePredictionWindow
import ai.xianhuang.agent.core.agenda.CyclePrivacyMode
import ai.xianhuang.agent.core.agenda.CycleProfile
import ai.xianhuang.agent.core.agenda.CycleRecord
import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.ArgError
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.fail
import ai.xianhuang.agent.core.tool.int
import ai.xianhuang.agent.core.tool.ok
import ai.xianhuang.agent.core.tool.str
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.serialization.json.put

const val CYCLE_CARE = "cycle_care"

/**
 * 晃儿「经期关怀定时任务」对话驱动工具(0.7.1):
 * 用户无需在界面手动选日期,一切开启、来潮/结束确认、美柚同步、防社死隐私模式切换和暂停都由晃儿一句话完成,
 * 底层只维护一条按四段式状态机(`PrePeriodPrep -> ArrivalAsk -> Day2Care -> EndAsk`)自动改期的跟进任务 `cycle:care`。
 */
internal object CycleCareTool : AgentTool {
    override val verb = Verb.CycleCare
    override val label = "经期关怀"
    override val risk = Risk.Read
    override val offScreen = true
    override val logged = true

    override val def = ToolDef(
        CYCLE_CARE,
        Prompts.tool(CYCLE_CARE),
        mapOf(
            "op" to str(
                "start, period_started, period_ended, not_yet, sync_external, set_next, privacy, pause, resume, advance_scheduled, or status.",
                listOf("start", "period_started", "period_ended", "not_yet", "sync_external", "set_next", "privacy", "pause", "resume", "advance_scheduled", "status"),
            ),
            "date" to str("ISO date YYYY-MM-DD (for start's last period start, period_started, period_ended, or set_next's corrected next expected start). Defaults to today when omitted on period_started/period_ended."),
            "cycleDays" to int("Average cycle length in days (21..45, default 28)."),
            "periodDays" to int("Average period duration in days (2..10, default 5)."),
            "eveningTime" to str("Preferred evening check-in clock HH:mm (default 20:30)."),
            "privacyMode" to str("Schedule display mode: full, discreet, or hidden.", listOf("full", "discreet", "hidden")),
            "lastStartDate" to str("For sync_external: latest recorded period start YYYY-MM-DD."),
            "lastEndDate" to str("For sync_external: latest recorded period end YYYY-MM-DD."),
            "predictedStartDate" to str("For sync_external: next predicted period start YYYY-MM-DD."),
            "predictedEndDate" to str("For sync_external: next predicted period end YYYY-MM-DD."),
            "source" to str("For sync_external: source app code such as meiyou."),
            "quote" to str("For pause: user's words asking to pause or stop cycle follow-ups."),
        ),
        listOf("op"),
    )

    override fun available(ctx: ToolContext): Boolean =
        ctx.config.cycleCare != null && ctx.config.conversationId != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val port = ctx.config.cycleCare ?: return fail("unavailable", "Cycle care is not available in this task.")
        val thread = ctx.config.conversationId ?: return fail("no_thread", "This task has no conversation.")
        val unattended = ctx.config.runSpec?.provenance?.attendance == Attendance.Unattended
        val op = a.str("op") ?: throw ArgError("op", "required")
        if (unattended && op !in setOf("status", "advance_scheduled")) {
            return fail("not_in_scheduled_run", "Scheduled cycle runs may only call op=advance_scheduled or status.", recoverable = false)
        }
        val zone = ctx.zone
        val nowMs = System.currentTimeMillis()
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        // 只读题(查询、读外部 App):不写闲晃自己的经期记录,只给读状态和照屏上值的同步(0.7.2.4,§7-6)
        if (!unattended && ctx.readOnlyTask && op !in CycleCareGuard.READ_ONLY_OPS) {
            return fail("read_only_task", Feedback.format("cycle.read_only", "op" to op))
        }
        // 只读题里的同步也要用户这次(或前几轮)说了要同步、记下(0729 r2c 7604 美柚:只问「看看易孕期」,
        // 模型顺手 sync_external,把预测写进了闲晃日程和跟进提醒)
        if (!unattended && ctx.readOnlyTask && op == "sync_external" && !CycleCareGuard.askedToRecord(ctx.dayWords)) {
            return fail("read_only_task", Feedback.format("cycle.read_only", "op" to op))
        }

        return when (op) {
            "status" -> statusReply(port, today)

            "start" -> {
                var profile = port.profile().copy(enabled = true)
                a.int("cycleDays", CycleCalculator.MIN_CYCLE_DAYS, CycleCalculator.MAX_CYCLE_DAYS)?.let {
                    profile = profile.copy(cycleDays = it)
                }
                a.int("periodDays", CycleCalculator.MIN_PERIOD_DAYS, CycleCalculator.MAX_PERIOD_DAYS)?.let {
                    profile = profile.copy(periodDays = it)
                }
                a.str("date", max = 20)?.let { raw ->
                    val d = CycleCalculator.parseDate(raw) ?: return fail("invalid_date", "date must be YYYY-MM-DD.")
                    profile = upsertPeriodStart(profile, d, endDate = if (d.isBefore(today.minusDays(profile.periodDays.toLong()))) d.plusDays((profile.periodDays - 1).toLong()) else null, source = "huanger", nowMs = nowMs)
                }
                var care = port.careState().copy(active = true, threadId = thread)
                a.str("eveningTime", max = 10)?.let { hm ->
                    val parsed = CycleCareFollowup.parseEveningTime(hm)
                    care = care.copy(eveningAskHm = "%02d:%02d".format(parsed.hour, parsed.minute))
                }
                applyAndSchedule(port, ctx, profile, care, thread, nowMs, zone, advance = false)
            }

            "period_started" -> {
                val start = a.str("date", max = 20)?.let {
                    CycleCalculator.parseDate(it) ?: return fail("invalid_date", "date must be YYYY-MM-DD.")
                } ?: today
                val profile = upsertPeriodStart(port.profile().copy(enabled = true), start, endDate = null, source = "huanger", nowMs = nowMs)
                val care = port.careState().copy(
                    active = true,
                    threadId = thread,
                    anchorDate = start.toString(),
                    arrivalFollowupCount = 0,
                    endFollowupCount = 0,
                )
                applyAndSchedule(port, ctx, profile, care, thread, nowMs, zone, advance = false)
            }

            "period_ended" -> {
                val end = a.str("date", max = 20)?.let {
                    CycleCalculator.parseDate(it) ?: return fail("invalid_date", "date must be YYYY-MM-DD.")
                } ?: today
                val profile = sealLatestPeriodEnd(port.profile().copy(enabled = true), end, nowMs)
                val calibratedCycle = CycleCalculator.effectiveCycleDays(profile)
                val nextProfile = profile.copy(cycleDays = calibratedCycle)
                val care = port.careState().copy(
                    active = true,
                    threadId = thread,
                    arrivalFollowupCount = 0,
                    endFollowupCount = 0,
                )
                applyAndSchedule(port, ctx, nextProfile, care, thread, nowMs, zone, advance = false)
            }

            "not_yet" -> {
                val profile = port.profile()
                val care = port.careState().copy(active = true, threadId = thread)
                applyAndSchedule(port, ctx, profile, care, thread, nowMs, zone, advance = true)
            }

            "advance_scheduled" -> {
                val profile = port.profile()
                val care = port.careState()
                if (!care.active || !profile.enabled) {
                    port.removeGroup(CycleCareFollowup.GROUP)
                    return ok { put("active", false); put("stage", CycleCareStage.Standby.wire) }
                }
                applyAndSchedule(port, ctx, profile, care, care.threadId ?: thread, nowMs, zone, advance = true)
            }

            "sync_external" -> {
                val source = a.str("source", max = 40)?.trim()?.ifEmpty { "meiyou" } ?: "meiyou"
                var profile = port.profile().copy(
                    enabled = true,
                    lastSyncedApp = source,
                    lastSyncedAtMs = nowMs,
                )
                // 只写屏上读到的值(或用户自己说的):预计日、周期 / 经期天数在最近的读屏文字里找不到,是模型推算的,丢掉不写
                val seen = screenTexts(ctx) + ctx.dayWords
                val dropped = mutableListOf<String>()
                fun <T : Any> keep(field: String, v: T?, found: (T) -> Boolean): T? {
                    if (v == null) return null
                    if (found(v)) return v
                    dropped += field
                    return null
                }
                val cycleDays = keep("cycleDays", a.int("cycleDays", CycleCalculator.MIN_CYCLE_DAYS, CycleCalculator.MAX_CYCLE_DAYS)) { CycleCareGuard.daysOnScreen(seen, it) }
                val periodDays = keep("periodDays", a.int("periodDays", CycleCalculator.MIN_PERIOD_DAYS, CycleCalculator.MAX_PERIOD_DAYS)) { CycleCareGuard.daysOnScreen(seen, it) }
                cycleDays?.let { profile = profile.copy(cycleDays = it) }
                periodDays?.let { profile = profile.copy(periodDays = it) }
                val lastStart = a.str("lastStartDate", max = 20)?.let(CycleCalculator::parseDate)
                val lastEnd = a.str("lastEndDate", max = 20)?.let(CycleCalculator::parseDate)
                if (lastStart != null) {
                    profile = upsertPeriodStart(profile, lastStart, endDate = lastEnd, source = source, nowMs = nowMs)
                }
                val predStart = keep("predictedStartDate", a.str("predictedStartDate", max = 20)?.let(CycleCalculator::parseDate)) {
                    CycleCareGuard.dateOnScreen(seen, it, today)
                }
                val predEndGiven = keep("predictedEndDate", a.str("predictedEndDate", max = 20)?.let(CycleCalculator::parseDate)) {
                    predStart != null && CycleCareGuard.dateOnScreen(seen, it, today)
                }
                if (dropped.isNotEmpty() && lastStart == null && predStart == null && cycleDays == null && periodDays == null) {
                    // 一样屏上的值都没有:什么都不写,只告诉模型
                    return fail("not_on_screen", Feedback.format("cycle.sync_dropped", "fields" to dropped.joinToString(", ")))
                }
                if (predStart != null) {
                    val predEnd = predEndGiven
                        ?: predStart.plusDays((CycleCalculator.effectivePeriodDays(profile) - 1).toLong())
                    val win = CyclePredictionWindow(
                        startDate = predStart.toString(),
                        endDate = predEnd.coerceAtLeast(predStart).toString(),
                        phase = CyclePhaseKind.PredictedPeriod,
                        source = source,
                    )
                    profile = profile.copy(
                        externalWindows = profile.externalWindows.filterNot { it.source == source && it.phase == CyclePhaseKind.PredictedPeriod } + win,
                    )
                }
                val care = port.careState().copy(active = true, threadId = thread, arrivalFollowupCount = 0, endFollowupCount = 0)
                val r = applyAndSchedule(port, ctx, profile, care, thread, nowMs, zone, advance = false)
                if (dropped.isEmpty()) r else r.with(content = kotlinx.serialization.json.JsonObject(r.content + mapOf(
                    "dropped" to kotlinx.serialization.json.JsonArray(dropped.map { kotlinx.serialization.json.JsonPrimitive(it) }),
                    "droppedNote" to kotlinx.serialization.json.JsonPrimitive(Feedback.format("cycle.sync_dropped", "fields" to dropped.joinToString(", "))),
                )))
            }

            "privacy" -> {
                val raw = a.str("privacyMode", max = 20)?.lowercase() ?: throw ArgError("privacyMode", "required")
                val mode = when (raw) {
                    "full" -> CyclePrivacyMode.Full
                    "discreet" -> CyclePrivacyMode.Discreet
                    "hidden" -> CyclePrivacyMode.Hidden
                    else -> throw ArgError("privacyMode", "must be full, discreet, or hidden")
                }
                val nextProfile = port.profile().copy(privacy = mode)
                port.saveState(nextProfile, port.careState())
                ok {
                    put("updated", true)
                    put("privacyMode", raw)
                }
            }

            "set_next" -> {
                // 用户亲口纠正下次预计的日子(「下次应该是 X 号」「那条经前提醒日子不对,改到 X 号」):按她说的日子重新推算整组
                val d = a.str("date", max = 20)?.let(CycleCalculator::parseDate)
                    ?: return fail("invalid_date", "date (the corrected next expected start, YYYY-MM-DD) is required.")
                if (d.isBefore(today.minusDays(CycleCalculator.MAX_CYCLE_DAYS.toLong())) || d.isAfter(today.plusDays(CycleCalculator.MAX_CYCLE_DAYS * 2L)))
                    return fail("invalid_date", "date is too far from today for a next expected start.")
                // 写的是优先级最高的用户纠正:这一天要是用户本人这次说的(或说的相对日子算得到),模型推算的不写
                if (!CycleCareGuard.userSaid(ctx.dayWords, d, today)) {
                    return fail("date_not_from_user", Feedback.format("cycle.set_next_not_said", "date" to d.toString()))
                }
                val base = port.profile().copy(enabled = true)
                val win = CyclePredictionWindow(
                    startDate = d.toString(),
                    endDate = d.plusDays((CycleCalculator.effectivePeriodDays(base) - 1).toLong()).toString(),
                    phase = CyclePhaseKind.PredictedPeriod,
                    source = CycleCareFollowup.USER_SOURCE,
                )
                val profile = base.copy(externalWindows = base.externalWindows.filterNot {
                    it.source == CycleCareFollowup.USER_SOURCE && it.phase == CyclePhaseKind.PredictedPeriod
                } + win)
                // 换了锚点:旧推算排的阶段和顺延次数都不算数
                val care = port.careState().copy(active = true, threadId = thread, stage = CycleCareStage.Standby, anchorDate = null,
                    arrivalFollowupCount = 0, endFollowupCount = 0)
                applyAndSchedule(port, ctx, profile, care, thread, nowMs, zone, advance = false)
            }

            "resume" -> {
                val care = port.careState().copy(active = true, threadId = thread, stage = CycleCareStage.Standby, anchorDate = null,
                    arrivalFollowupCount = 0, endFollowupCount = 0)
                applyAndSchedule(port, ctx, port.profile().copy(enabled = true), care, thread, nowMs, zone, advance = false)
            }

            "pause" -> {
                val removed = port.removeGroup(CycleCareFollowup.GROUP)
                val nextCare = port.careState().copy(
                    active = false,
                    stage = CycleCareStage.Standby,
                    arrivalFollowupCount = 0,
                    endFollowupCount = 0,
                )
                port.saveState(port.profile(), nextCare)
                ok {
                    put("active", false)
                    put("removedTriggers", removed)
                }
            }

            else -> throw ArgError("op", "unsupported op: $op")
        }
    }

    private fun applyAndSchedule(
        port: CycleCarePort,
        ctx: ToolContext,
        profile: CycleProfile,
        care: CycleCareState,
        threadId: String,
        nowMs: Long,
        zone: ZoneId,
        advance: Boolean,
    ): ToolExecution {
        val existingInGroup = port.allTriggers().count { it.enabled && it.group == CycleCareFollowup.GROUP }
        val totalEnabled = port.enabledTriggerCount()
        val maxSchedules = ctx.config.scheduleLimits.maxSchedules
        if (totalEnabled != null && (totalEnabled - existingInGroup + 1) > maxSchedules) {
            port.saveState(profile, care)
            return ok {
                put("scheduled", false)
                put("reason", "too_many_schedules")
                put("maxSchedules", maxSchedules)
            }
        }

        port.removeGroup(CycleCareFollowup.GROUP)
        val originRun = ctx.config.runSpec?.id?.value
        val planned = if (advance) {
            CycleCareFollowup.advanceAfterPromptOrDelay(profile, care, threadId, nowMs, zone, originRun)
        } else {
            CycleCareFollowup.planNext(profile, care, threadId, nowMs, zone, originRun)
        }
        // 用户手动改过或删掉的那条:照她的来,不按推算排回去
        val (nextCare, trigger) = CycleCareFollowup.applyOverrides(profile, planned, threadId, nowMs, zone, originRun)
        port.saveState(profile, nextCare)
        val saved = trigger?.let { port.schedule(it) }

        return ok {
            put("active", nextCare.active)
            put("stage", nextCare.stage.wire)
            put("cycleDays", CycleCalculator.effectiveCycleDays(profile))
            put("periodDays", CycleCalculator.effectivePeriodDays(profile))
            put("privacyMode", profile.privacy.name.lowercase())
            nextCare.anchorDate?.let { put("anchorDate", it) }
            putForecast(profile, Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate())
            if (trigger != null) {
                put("nextTriggerId", trigger.id)
                put("nextCheckAt", Instant.ofEpochMilli(trigger.nextAtMs).atZone(zone).toString())
                if (saved != null && !saved.onTime) put("exactAlarm", false)
            } else {
                put("standby", true)
                if (profile.records.isEmpty() && profile.externalWindows.isEmpty()) put("needs", "last_period_start")
            }
        }
    }

    /**
     * 推算的说明(6300):接下来逐轮的几次预计日(不再只给一个跳过中间一轮的日子)、这一轮推迟了几天,
     * 以及回答的语气指引。没有任何记录时不给日子。
     */
    private fun kotlinx.serialization.json.JsonObjectBuilder.putForecast(profile: CycleProfile, today: LocalDate) {
        val cycleLen = CycleCalculator.effectiveCycleDays(profile)
        val next = CycleCareFollowup.nextPredictedStartDate(profile, today, cycleLen) ?: return
        put("predictedStart", next.toString())
        put("upcomingStarts", kotlinx.serialization.json.JsonArray((0 until UPCOMING).map {
            kotlinx.serialization.json.JsonPrimitive(next.plusDays(it.toLong() * cycleLen).toString())
        }))
        fertileWindow(profile, next)?.let { (ov, from, to) ->
            put("ovulationDay", ov.toString())
            put("fertileStart", from.toString())
            put("fertileEnd", to.toString())
            put("fertileNote", Feedback.format("cycle.fertile", "ovulation" to ov.toString(), "from" to from.toString(), "to" to to.toString(), "next" to ov.plusDays(14).toString()))
        }
        val late = CycleCareFollowup.overdueDays(profile, today)
        if (late > 0) {
            put("overdueDays", late)
            put("note", ai.xianhuang.agent.core.prompt.Feedback.format("cycle.overdue", "predicted" to next.toString(), "days" to late))
        }
        put("replyTone", ai.xianhuang.agent.core.prompt.Feedback["cycle.reply_tone"])
    }

    /**
     * 美柚的易孕期(排卵期)按它自己的规则从屏上读到的预测经期开始日算(0727 gap7 s4-meiyou-4):排卵日 = 下次经期前 14 天,
     * 易孕期 = 排卵日前 5 天到后 4 天(美柚「名词解释」页)。日历上的紫色数字靠截图认色,9 次里读出 6 种范围,不再让模型数颜色。
     * 只按美柚同步来的预测经期日(屏上读到的)算;别的 App 的规则不一样,不套。
     */
    internal fun fertileWindow(profile: CycleProfile, next: LocalDate): Triple<LocalDate, LocalDate, LocalDate>? {
        // 用美柚自己的预测日,不用 [next]:同一台机上留着的旧 set_next(source=user)窗口会盖过美柚,next 就不是美柚的日子
        // (PLD g7.3 r40a1/a2:美柚预测 12-11,next 却是 11-24,易孕期没给出,模型又回去认颜色)
        // 取美柚预测里晚于最近一次经期开始的最早那个;没有经期记录时退回到不早于 next 的最早那个
        val lastStart = profile.records.mapNotNull { CycleCalculator.parseDate(it.startDate) }.maxOrNull()
        val pred = profile.externalWindows
            .filter { it.phase == CyclePhaseKind.PredictedPeriod && isMeiyou(it.source) }
            .mapNotNull { CycleCalculator.parseDate(it.startDate) }
            .filter { if (lastStart != null) it.isAfter(lastStart) else !it.isBefore(next) }
            .minOrNull() ?: return null
        val ov = pred.minusDays(MEIYOU_LUTEAL_DAYS)
        return Triple(ov, ov.minusDays(MEIYOU_FERTILE_BEFORE), ov.plusDays(MEIYOU_FERTILE_AFTER))
    }

    internal fun isMeiyou(source: String?): Boolean =
        source != null && listOf("meiyou", "美柚", "seeyou").any { source.contains(it, ignoreCase = true) }

    private const val MEIYOU_LUTEAL_DAYS = 14L
    private const val MEIYOU_FERTILE_BEFORE = 5L
    private const val MEIYOU_FERTILE_AFTER = 4L

    /** 最近几次读到的屏(界面、网页、截图看到的字):sync_external 的值要在这里面找得到。 */
    private fun screenTexts(ctx: ToolContext): List<String> =
        ctx.evidence.ledger.all.filter { it.kind == ObsKind.Read || it.kind == ObsKind.Fact || it.kind == ObsKind.Attachment }
            .takeLast(CycleCareGuard.RECENT_READS).map { it.text }

    /** 结果里列出接下来几次预计日。 */
    private const val UPCOMING = 3

    private fun statusReply(port: CycleCarePort, today: LocalDate): ToolExecution {
        val profile = port.profile()
        val care = port.careState()
        val next = port.allTriggers().filter { it.enabled && it.group == CycleCareFollowup.GROUP }.minByOrNull { it.nextAtMs }
        return ok {
            put("enabled", profile.enabled)
            put("active", care.active)
            put("stage", care.stage.wire)
            put("cycleDays", CycleCalculator.effectiveCycleDays(profile))
            put("periodDays", CycleCalculator.effectivePeriodDays(profile))
            put("privacyMode", profile.privacy.name.lowercase())
            put("recordedCount", profile.records.size)
            profile.records.maxByOrNull { it.startDate }?.let { rec ->
                put("latestStartDate", rec.startDate)
                rec.endDate?.let { put("latestEndDate", it) }
            }
            next?.let {
                put("nextTriggerId", it.id)
                put("nextCheckAt", Instant.ofEpochMilli(it.nextAtMs).toString())
            }
            putForecast(profile, today)
        }
    }

    private fun upsertPeriodStart(
        profile: CycleProfile,
        startDate: LocalDate,
        endDate: LocalDate?,
        source: String,
        nowMs: Long,
    ): CycleProfile {
        val filtered = profile.records.filterNot { r ->
            val existing = CycleCalculator.parseDate(r.startDate) ?: return@filterNot false
            kotlin.math.abs(java.time.temporal.ChronoUnit.DAYS.between(existing, startDate)) <= 3
        }
        val rec = CycleRecord(
            id = "cyc_${UUID.randomUUID()}",
            startDate = startDate.toString(),
            endDate = endDate?.takeIf { !it.isBefore(startDate) }?.toString(),
            source = source,
            updatedAtMs = nowMs,
        )
        return profile.copy(records = (filtered + rec).sortedBy { it.startDate }.takeLast(36))
    }

    private fun sealLatestPeriodEnd(profile: CycleProfile, endDate: LocalDate, nowMs: Long): CycleProfile {
        val latest = profile.records
            .mapNotNull { r -> CycleCalculator.parseDate(r.startDate)?.let { it to r } }
            .filter { !it.first.isAfter(endDate) }
            .maxByOrNull { it.first }

        return if (latest != null && java.time.temporal.ChronoUnit.DAYS.between(latest.first, endDate) <= 14) {
            val updated = latest.second.copy(endDate = endDate.toString(), updatedAtMs = nowMs)
            val span = (java.time.temporal.ChronoUnit.DAYS.between(latest.first, endDate).toInt() + 1)
                .coerceIn(CycleCalculator.MIN_PERIOD_DAYS, CycleCalculator.MAX_PERIOD_DAYS)
            profile.copy(
                periodDays = span,
                records = profile.records.map { if (it.id == updated.id) updated else it },
            )
        } else {
            val inferredStart = endDate.minusDays((CycleCalculator.effectivePeriodDays(profile) - 1).toLong())
            upsertPeriodStart(profile, inferredStart, endDate = endDate, source = "huanger", nowMs = nowMs)
        }
    }
}
