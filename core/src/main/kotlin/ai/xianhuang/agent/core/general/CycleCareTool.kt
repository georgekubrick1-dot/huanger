package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.tool.markDispatched
import ai.xianhuang.agent.core.tool.markPartial
import ai.xianhuang.agent.core.tool.markShown
import ai.xianhuang.agent.core.tool.markVerified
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
            "quote" to str("Required for pause: the user's exact words in this conversation asking to pause or stop cycle follow-ups."),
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
        // 只读题(查询、读外部 App):不写闲晃自己的经期记录,只给读状态(0.7.2.4 §7-6;0.7.3.7 S1 同步也不写)。
        // 是查还是记看任务规格的判断(整句话和上下文),工具不再按词表猜;想记的,回答末尾提一句,用户说了再记
        if (!unattended && ctx.readOnlyTask && op !in CycleCareGuard.READ_ONLY_OPS) {
            return fail("read_only_task", Feedback.format("cycle.read_only", "op" to op))
        }

        return when (op) {
            "status" -> statusReply(port, ctx, today, unattended)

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
                    return ok { markShown("care inactive; group cleared"); put("active", false); put("stage", CycleCareStage.Standby.wire) }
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
                // 部分写入(T-19):顶层标 partial,模型不能只看 ok 就说「已同步」
                if (dropped.isEmpty()) r else r.with(content = kotlinx.serialization.json.JsonObject(r.content + syncPartial(r.content, dropped) + mapOf(
                    "partial" to kotlinx.serialization.json.JsonPrimitive(true),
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
                    // F3E B4:写完读回档案里的显示模式
                    val back = port.profile().privacy
                    val x = ai.xianhuang.agent.core.agent.EffectExpect.StoreId(STORE, "privacy=$raw").toJson(ai.xianhuang.agent.core.agent.EffectKind.Set)
                    if (back == mode) markVerified("store_id", "privacy=$raw", x) else markDispatched(x)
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
                // 整组停掉要有用户本次的原话撑着:模型自己觉得她嫌烦不算(T-17,同 order_followup 的 quoted)
                quotedPause(a, ctx)?.let { return it }
                val removed = port.removeGroup(CycleCareFollowup.GROUP)
                val nextCare = port.careState().copy(
                    active = false,
                    stage = CycleCareStage.Standby,
                    arrivalFollowupCount = 0,
                    endFollowupCount = 0,
                )
                port.saveState(port.profile(), nextCare)
                ok {
                    // F3E B4(T-17):读回关怀状态和这一组剩下的提醒;evidence 列出撤掉了几条
                    val left = port.allTriggers().count { it.group == CycleCareFollowup.GROUP && it.enabled }
                    val x = ai.xianhuang.agent.core.agent.EffectExpect.StoreId(STORE, "${CycleCareFollowup.GROUP} paused").toJson(ai.xianhuang.agent.core.agent.EffectKind.Set)
                    if (!port.careState().active && left == 0) markVerified("store_id", "paused; removedTriggers=$removed", x) else markDispatched(x)
                    put("active", false)
                    put("removedTriggers", removed)
                }
            }

            else -> throw ArgError("op", "unsupported op: $op")
        }
    }

    /** pause 的 quote 要是用户这次对话里的原话;缺了或对不上返回失败,否则 null。 */
    private fun quotedPause(a: Args, ctx: ToolContext): ToolExecution? {
        val quote = a.str("quote", max = 1000)?.trim()?.takeIf { it.isNotEmpty() }
            ?: return fail("quote_required", Feedback["cycle.pause_quote"], recoverable = false)
        val utterances = ctx.config.utterances
        return if (utterances != null && utterances.contains(quote)) null
            else fail("quote_not_from_user", Feedback["cycle.pause_quote"], recoverable = false)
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
                // 档案记下了,提醒没排上(定时任务满了)
                markPartial(listOf("profile"), listOf("reminder: too_many_schedules"), "store_id", "profile saved",
                    ai.xianhuang.agent.core.agent.EffectExpect.StoreId(STORE, "profile").toJson(ai.xianhuang.agent.core.agent.EffectKind.Edit))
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
            // F3E B4:读回关怀状态和计划库:要排的那条在库里才算核实;没有要排的(待命)看状态写进去没有
            val stored = port.careState().stage == nextCare.stage && (trigger == null || port.allTriggers().any { it.id == trigger.id })
            val x = ai.xianhuang.agent.core.agent.EffectExpect.StoreId(STORE, trigger?.id ?: "profile").toJson(ai.xianhuang.agent.core.agent.EffectKind.Edit)
            if (stored) markVerified("store_id", trigger?.let { "scheduled ${it.id}" } ?: "standby; stage=${nextCare.stage.wire}", x) else markDispatched(x)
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
     * 推算的事实(6300、T-18):接下来逐轮的几次预计日、这一轮推迟了几天、能算出时美柚规则下的易孕期。
     * 只给事实和依据,不夹带回答指令:说不说易孕期、怎么说、什么语气,由模型按技能(cycle-care)决定。
     * 没有任何记录时不给日子。
     *
     * [shownOnly]:问的是某个 App 上显示什么(0.7.3.20)。只给从 App 同步来的和用户说过的日子,按规则推算的不给,用一句话写明没列哪些。
     * 光标「估算」管不住:美柚日历上排卵日标在 12-10,模型没认出来,拿推算的 11-27 答成了「美柚日历上」(农场 12-24 两次)。
     */
    private fun kotlinx.serialization.json.JsonObjectBuilder.putForecast(
        profile: CycleProfile, today: LocalDate, fertile: Boolean = false, shownOnly: Boolean = false,
    ) {
        val cycleLen = CycleCalculator.effectiveCycleDays(profile)
        val next = CycleCareFollowup.nextPredictedStartDate(profile, today, cycleLen) ?: return
        val startBasis = predictedBasis(profile, next)
        val startEstimated = startBasis.startsWith(ESTIMATED)
        if (shownOnly) {
            if (!startEstimated) {
                put("predictedStart", next.toString())
                put("predictedStartBasis", startBasis)
                CycleCareFollowup.overdueDays(profile, today).takeIf { it > 0 }?.let { put("overdueDays", it) }
            }
            if (fertile) fertileWindowWithBasis(profile, next)?.takeIf { it.basis != ESTIMATED }?.let { fw ->
                put("ovulationDay", fw.ovulationDay.toString())
                put("fertileStart", fw.fertileStart.toString())
                put("fertileEnd", fw.fertileEnd.toString())
                put("fertileBasis", fw.basis)
            }
            put("estimatesLeftOut", Feedback["cycle.estimates_left_out"])
            return
        }
        put("predictedStart", next.toString())
        put("predictedStartBasis", startBasis)
        if (startEstimated) {
            put("predictedStartEstimated", true)
            put("predictedStartLabel", "估算")
        }
        put("upcomingStarts", kotlinx.serialization.json.JsonArray((0 until UPCOMING).map {
            kotlinx.serialization.json.JsonPrimitive(next.plusDays(it.toLong() * cycleLen).toString())
        }))
        // 往后几轮都是按平均周期往后推的(T-20 / TL-6),不是确定的日子,明确标注「估算」
        put("upcomingStartsBasis", "$ESTIMATED（估算）: predictedStart + n x cycleDays ($cycleLen)")
        put("upcomingStartsEstimated", true)
        var anyEstimated = startEstimated || true
        // T-18 + D-5 + TL-6: 易孕期只在查询(status)时给;若外部日历已明确同步排卵期/易孕期窗口,直接采用屏上日期(app_prediction)绝不用美柚估算覆盖
        if (fertile) fertileWindowWithBasis(profile, next)?.let { fw ->
            put("ovulationDay", fw.ovulationDay.toString())
            put("fertileStart", fw.fertileStart.toString())
            put("fertileEnd", fw.fertileEnd.toString())
            put("fertileBasis", fw.basis)
            if (fw.basis == ESTIMATED) {
                anyEstimated = true
                put("fertileEstimated", true)
                put("fertileLabel", "估算")
                val rawNote = Feedback.format("cycle.fertile", "ovulation" to fw.ovulationDay.toString(), "from" to fw.fertileStart.toString(), "to" to fw.fertileEnd.toString(), "next" to fw.ovulationDay.plusDays(14).toString())
                put("fertileNote", "【估算】$rawNote")
            }
        }
        if (anyEstimated) {
            put("estimatedNote", "标着「估算」的日子是晃儿按平均周期或公开规则推算的，不是哪个 App 上显示的。")
        }
        val late = CycleCareFollowup.overdueDays(profile, today)
        if (late > 0) put("overdueDays", late)
    }

    /** predictedStart 从哪来:用户亲口说的、健康 App 屏上读到的预测,还是按最近记录加平均周期推算的。 */
    private fun predictedBasis(profile: CycleProfile, next: LocalDate): String {
        val w = profile.externalWindows.filter { it.phase == CyclePhaseKind.PredictedPeriod && CycleCalculator.parseDate(it.startDate) == next }
        return when {
            w.any { it.source == CycleCareFollowup.USER_SOURCE } -> "user_said"
            w.isNotEmpty() -> "app_prediction:${w.first().source}"
            else -> "$ESTIMATED（估算）: latest recorded start + average cycle"
        }
    }

    /** 账本里经期关怀的存储名(本应用存储,交回答前不用再读)。 */
    private const val STORE = "cycle_care"

    /**
     * sync_external 只写进去一部分(T-19):统一返回约定里是 partial,done 是写进去的字段,missing 是屏上找不到、丢掉的字段。
     * 带上原结果的 evidence / expect(写进去的那部分是按读回核实的)。
     */
    private fun syncPartial(c: kotlinx.serialization.json.JsonObject, dropped: List<String>): Map<String, kotlinx.serialization.json.JsonElement> =
        kotlinx.serialization.json.buildJsonObject {
            val ev = c[ai.xianhuang.agent.core.tool.ToolStatus.EVIDENCE] as? kotlinx.serialization.json.JsonObject
            markPartial(listOf("synced"), dropped,
                (ev?.get("by") as? kotlinx.serialization.json.JsonPrimitive)?.content, (ev?.get("what") as? kotlinx.serialization.json.JsonPrimitive)?.content,
                c[ai.xianhuang.agent.core.tool.ToolStatus.EXPECT] as? kotlinx.serialization.json.JsonObject)
        }

    /** 推算值的统一标注(T-18/T-20):不是屏上读到的,也不是用户说的,是按规则算的。 */
    private const val ESTIMATED = "estimated_by_rule"

    internal data class FertileWindowResult(
        val ovulationDay: LocalDate,
        val fertileStart: LocalDate,
        val fertileEnd: LocalDate,
        val basis: String,
    )

    /**
     * 易孕期(排卵期)窗口(D-5):
     * 1. 优先采用外部日历明确同步的 [CyclePhaseKind.OvulationWindow] / [CyclePhaseKind.OvulationDay](屏上明确日期),
     *    绝不用美柚 `-14 / -5..+4` 估算覆盖已同步的屏上日历窗口;
     * 2. 仅当无屏上排卵期/易孕期窗口、且存在美柚同步来的预测经期开始日时,回退到美柚规则估算(标明 [ESTIMATED])。
     */
    internal fun fertileWindowWithBasis(profile: CycleProfile, next: LocalDate): FertileWindowResult? {
        val lastStart = profile.records.mapNotNull { CycleCalculator.parseDate(it.startDate) }.maxOrNull()
        val explicitWindow = profile.externalWindows
            .filter { it.phase == CyclePhaseKind.OvulationWindow }
            .mapNotNull { w ->
                val s = CycleCalculator.parseDate(w.startDate) ?: return@mapNotNull null
                val e = CycleCalculator.parseDate(w.endDate) ?: return@mapNotNull null
                if (e.isBefore(s)) return@mapNotNull null
                if (lastStart != null && e.isBefore(lastStart)) return@mapNotNull null
                Triple(s, e, w.source)
            }
            .minByOrNull { it.first }
        val explicitDay = profile.externalWindows
            .filter { it.phase == CyclePhaseKind.OvulationDay }
            .mapNotNull { w ->
                val d = CycleCalculator.parseDate(w.startDate) ?: return@mapNotNull null
                if (lastStart != null && d.isBefore(lastStart)) return@mapNotNull null
                d to w.source
            }
            .minByOrNull { it.first }
        if (explicitWindow != null) {
            val (from, to, src) = explicitWindow
            val ov = explicitDay?.first?.takeIf { !it.isBefore(from) && !it.isAfter(to) }
                ?: from.plusDays(java.time.temporal.ChronoUnit.DAYS.between(from, to) / 2)
            return FertileWindowResult(ov, from, to, "app_prediction:$src")
        }
        if (explicitDay != null) {
            val (ov, src) = explicitDay
            return FertileWindowResult(ov, ov, ov, "app_prediction:$src")
        }
        // 回退:无屏上明确排卵期/易孕期窗口时,按美柚预测经期开始日估算(标明 estimated_by_rule)
        val pred = profile.externalWindows
            .filter { it.phase == CyclePhaseKind.PredictedPeriod && isMeiyou(it.source) }
            .mapNotNull { CycleCalculator.parseDate(it.startDate) }
            .filter { if (lastStart != null) it.isAfter(lastStart) else !it.isBefore(next) }
            .minOrNull() ?: return null
        val ov = pred.minusDays(MEIYOU_LUTEAL_DAYS)
        return FertileWindowResult(ov, ov.minusDays(MEIYOU_FERTILE_BEFORE), ov.plusDays(MEIYOU_FERTILE_AFTER), ESTIMATED)
    }

    internal fun fertileWindow(profile: CycleProfile, next: LocalDate): Triple<LocalDate, LocalDate, LocalDate>? =
        fertileWindowWithBasis(profile, next)?.let { Triple(it.ovulationDay, it.fertileStart, it.fertileEnd) }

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

    private fun statusReply(port: CycleCarePort, ctx: ToolContext, today: LocalDate, unattended: Boolean): ToolExecution {
        val requestedApp = CycleCareGuard.requestedAppSource(ctx.dayWords)
        // TL-6: 读类题若用户指定了外部经期/健康 App,须先读屏再查本地经期工具,避免跳过读屏直接拿旧缓存回答
        if (!unattended && ctx.readOnlyTask && requestedApp != null && screenTexts(ctx).isEmpty()) {
            return fail(
                "read_screen_first",
                "这是查询外部应用（$requestedApp）的问题，请先打开该应用并读屏查看屏上实际记录，再调用 cycle_care，不要在未读屏前直接拿本地缓存作答。",
            )
        }
        val profile = port.profile()
        val care = port.careState()
        val next = port.allTriggers().filter { it.enabled && it.group == CycleCareFollowup.GROUP }.minByOrNull { it.nextAtMs }
        // TL-6: 用户点名某个外部 App 时,禁止借用其他 App(如美柚)同步来的预测窗口或他源记录回答本题
        val foreignSources = if (requestedApp != null) {
            profile.externalWindows
                .filter { it.source != CycleCareFollowup.USER_SOURCE && !CycleCareGuard.sameAppSource(it.source, requestedApp) }
                .map { it.source }
                .distinct()
        } else emptyList()
        val forecastProfile = if (requestedApp != null) {
            profile.copy(
                externalWindows = profile.externalWindows.filter {
                    it.source == CycleCareFollowup.USER_SOURCE || CycleCareGuard.sameAppSource(it.source, requestedApp)
                },
                records = profile.records.filter {
                    val src = CycleCareGuard.normalizeAppSource(it.source)
                    src == null || src == requestedApp
                },
            )
        } else profile
        return ok {
            markShown("cycle status")
            put("enabled", profile.enabled)
            put("active", care.active)
            put("stage", care.stage.wire)
            put("cycleDays", CycleCalculator.effectiveCycleDays(forecastProfile))
            put("periodDays", CycleCalculator.effectivePeriodDays(forecastProfile))
            put("privacyMode", profile.privacy.name.lowercase())
            put("recordedCount", forecastProfile.records.size)
            forecastProfile.records.maxByOrNull { it.startDate }?.let { rec ->
                put("latestStartDate", rec.startDate)
                rec.endDate?.let { put("latestEndDate", it) }
            }
            next?.let {
                put("nextTriggerId", it.id)
                put("nextCheckAt", Instant.ofEpochMilli(it.nextAtMs).toString())
            }
            if (requestedApp != null) {
                put("requestedApp", requestedApp)
                if (foreignSources.isNotEmpty()) {
                    put("crossAppPredictionExcluded", true)
                    put("excludedSources", kotlinx.serialization.json.JsonArray(foreignSources.map { kotlinx.serialization.json.JsonPrimitive(it) }))
                    put("crossAppNote", "已过滤其他应用（${foreignSources.joinToString("、")}）的同步预测，禁止借用其他应用的预测回答 $requestedApp 的问题，请以 $requestedApp 屏上实际显示为准。")
                }
            }
            // 这一轮的话里点了名才算问那个 App 上显示什么;前几轮提过的不算
            val asksWhatIsShown = !unattended && ctx.readOnlyTask &&
                CycleCareGuard.requestedAppSource(ctx.config.utterances?.all.orEmpty()) != null
            putForecast(forecastProfile, today, fertile = true, shownOnly = asksWhatIsShown)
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
