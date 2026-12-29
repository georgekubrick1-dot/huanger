package ai.xianhuang.agent.core.agenda

import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.trigger.Scheduled
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 晃儿「经期关怀定时任务」四段式动态跟进阶段:
 * 全程只用一条可自动改期的定时任务(`cycle:care#<stage>`)驱动,用户无需在界面手动选日期:
 * 1. [PrePeriodPrep]:预计日前 2 天早上 09:30 温和提醒少喝冰饮、问要不要备贴身用品;
 * 2. [ArrivalAsk]:预计日当天(或顺延 +2 天)晚上 20:30 轻问一句生理期来了吗(单周期最多轻问 [MAX_ARRIVAL_RETRIES] 次后转静默待命);
 * 3. [Day2Care]:确认来潮后第 2 天中午 11:30 贴心关怀(热红糖姜茶 / 调松日程);
 * 4. [EndAsk]:经期第 N 天(默认第 5 天,或顺延 +2 天)晚上 20:30 轻问差不多结束了吗;确认结束后校准周期并排入下一轮 [PrePeriodPrep]。
 */
@Serializable
enum class CycleCareStage(val wire: String) {
    @SerialName("pre_period_prep") PrePeriodPrep("pre_period_prep"),
    @SerialName("arrival_ask") ArrivalAsk("arrival_ask"),
    @SerialName("day2_care") Day2Care("day2_care"),
    @SerialName("end_ask") EndAsk("end_ask"),
    @SerialName("standby") Standby("standby"),
}

/** 经期关怀定时任务状态快照(随 [CycleProfile] 封存在本机账号数据中)。 */
@Serializable
data class CycleCareState(
    val active: Boolean = false,
    val stage: CycleCareStage = CycleCareStage.Standby,
    /** 当前活跃跟进所在的对话 id。 */
    val threadId: String? = null,
    /** 本轮锚定的预测来潮日或实测来潮起点(ISO yyyy-MM-dd)。 */
    val anchorDate: String? = null,
    /** 「来了没」已顺延追问次数(上限 [CycleCareFollowup.MAX_ARRIVAL_RETRIES])。 */
    val arrivalFollowupCount: Int = 0,
    /** 「结束了没」已顺延追问次数(上限 [CycleCareFollowup.MAX_END_RETRIES])。 */
    val endFollowupCount: Int = 0,
    /** 用户自定义的晚间轻问钟点(HH:mm,默认 20:30)。 */
    val eveningAskHm: String = "20:30",
    /** 用户手动改过时间或删掉的单条提醒(按这一轮的锚点 + 阶段记):重新推算时照用户的来,不按旧推算排回去。 */
    val overrides: List<CycleCareOverride> = emptyList(),
    /** 排这条跟进用的推算版本([CycleCareFollowup.ALGO_VERSION]);旧版本排的,升级后启动时重算一次。 */
    val plannedVersion: Int = 0,
)

/** 用户对某一轮([anchorDate])某个阶段那条提醒的手动改动:[atMs] 为改到的时刻,null 表示删掉了。 */
@Serializable
data class CycleCareOverride(
    val anchorDate: String,
    val stage: CycleCareStage,
    val atMs: Long? = null,
)

/**
 * 宿主向核心暴露的经期关怀端口(App 侧由 `SuperAgendaStore` + `TriggerRuntime` 实现):
 * 既支持用户在对话里随时一句话开启/报告「来了」「结束了」/改隐私/暂停,也支持定时任务到点后顺延到下一阶段。
 */
interface CycleCarePort {
    fun profile(): CycleProfile
    fun careState(): CycleCareState
    fun saveState(profile: CycleProfile, care: CycleCareState)
    fun schedule(trigger: TriggerDefinition): Scheduled
    fun allTriggers(): List<TriggerDefinition>
    fun removeGroup(group: String): Int
    fun enabledTriggerCount(): Int? = null
}

object CycleCareFollowup {
    const val GROUP = "cycle:care"
    const val GROUP_PREFIX = "cycle:"
    /** 用户亲口纠正的预测日记成的外部窗口来源。 */
    const val USER_SOURCE = "user"
    const val MAX_ARRIVAL_RETRIES = 2
    const val MAX_END_RETRIES = 1

    private val PREP_TIME = LocalTime.of(9, 30)
    private val DAY2_CARE_TIME = LocalTime.of(11, 30)
    private val DEFAULT_EVENING_TIME = LocalTime.of(20, 30)

    fun triggerId(stage: CycleCareStage): String = "$GROUP#${stage.wire}"

    /**
     * 推算版本:排跟进时记进 [CycleCareState.plannedVersion]。升到这个版本之前排的提醒,宿主在升级后启动时重算一次
     * (见 [CycleCareControl.recomputeIfStale])。2 = 0.7.1.2 推迟的一轮不跳月。
     */
    const val ALGO_VERSION = 2

    /** 用户改动最多留多久(按锚点):过了两个周期的不再有用。 */
    private const val OVERRIDE_KEEP_DAYS = 90L

    /**
     * 套上用户的手动改动([CycleCareState.overrides]),并记下推算版本:
     * - 这一轮这一阶段用户改过时间、且那个时刻还没到 → 用用户定的时刻;已经过了 → 照推算的(她改的那次已经发过);
     * - 用户删掉过这一阶段 → 跳过它:来潮轻问删了就这一轮不问(静默待命);收尾轻问删了就直接排下一轮;
     *   别的阶段按「已发过」推进到下一阶段。
     */
    fun applyOverrides(
        profile: CycleProfile,
        planned: Pair<CycleCareState, TriggerDefinition?>,
        threadId: String,
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        originRun: String? = null,
        maxSkips: Int = MAX_SKIPS,
    ): Pair<CycleCareState, TriggerDefinition?> {
        var (care, trigger) = planned
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        care = care.copy(
            plannedVersion = ALGO_VERSION,
            overrides = care.overrides.filter { o ->
                CycleCalculator.parseDate(o.anchorDate)?.isAfter(today.minusDays(OVERRIDE_KEEP_DAYS)) ?: false
            },
        )
        repeat(maxSkips) {
            val t = trigger ?: return care to null
            val o = care.overrides.firstOrNull { it.anchorDate == care.anchorDate && it.stage == care.stage }
                ?: return care to t
            if (o.atMs != null) {
                return care to (if (o.atMs > nowMs) t.copy(nextAtMs = o.atMs) else t)
            }
            val stepped = when (care.stage) {
                CycleCareStage.ArrivalAsk -> return care.copy(stage = CycleCareStage.Standby, threadId = threadId) to null
                CycleCareStage.EndAsk -> advanceAfterPromptOrDelay(profile, care.copy(endFollowupCount = MAX_END_RETRIES), threadId, nowMs, zone, originRun)
                else -> advanceAfterPromptOrDelay(profile, care, threadId, nowMs, zone, originRun)
            }
            care = stepped.first.copy(plannedVersion = ALGO_VERSION, overrides = care.overrides)
            trigger = stepped.second
        }
        // 推进满 maxSkips 次后得到的那条也要再核一次(T-24):还是用户删过的阶段就转待命,不排回去
        val t = trigger ?: return care to null
        val last = care.overrides.firstOrNull { it.anchorDate == care.anchorDate && it.stage == care.stage }
            ?: return care to t
        if (last.atMs != null) return care to (if (last.atMs > nowMs) t.copy(nextAtMs = last.atMs) else t)
        return care.copy(stage = CycleCareStage.Standby, threadId = threadId) to null
    }

    private const val MAX_SKIPS = 4

    fun isCycleFollowup(triggerIdOrWindowKey: String?): Boolean =
        triggerIdOrWindowKey?.startsWith(GROUP_PREFIX) == true

    fun stageLabel(triggerId: String): String = when {
        triggerId.endsWith("#pre_period_prep") -> "经前暖心预热"
        triggerId.endsWith("#arrival_ask") -> "经期来潮轻问"
        triggerId.endsWith("#day2_care") -> "经期第2天关怀"
        triggerId.endsWith("#end_ask") -> "经期结束收尾轻问"
        else -> "经期关怀跟进"
    }

    fun parseEveningTime(hm: String?): LocalTime {
        val parts = hm?.trim()?.split(':', '：') ?: return DEFAULT_EVENING_TIME
        val h = parts.getOrNull(0)?.toIntOrNull() ?: return DEFAULT_EVENING_TIME
        val m = parts.getOrNull(1)?.toIntOrNull() ?: 0
        return if (h in 0..23 && m in 0..59) LocalTime.of(h, m) else DEFAULT_EVENING_TIME
    }

    /**
     * 计算下一次跟进阶段与触发计划:
     * - 若当前正处于未封口的活跃实测经期内(今天距最近一次未填结束日、或结束日未到的起点在 `1..periodDays+2` 天内):
     *   - 第 1 天刚记下且还没过第 2 天 11:30 → 排 [CycleCareStage.Day2Care];
     *   - 否则排第 `periodDays` 天晚上的 [CycleCareStage.EndAsk](若当天已过则顺延到今晚/明晚)。
     * - 否则按最近实测起点 + 自适应周期长度算出下一轮预计来潮日 `predictedStart`:
     *   - 若距 `predictedStart - 2天 09:30` 还在未来 → 排 [CycleCareStage.PrePeriodPrep];
     *   - 否则排 `predictedStart` 当天(或今天)晚上的 [CycleCareStage.ArrivalAsk]。
     */
    fun planNext(
        profile: CycleProfile,
        care: CycleCareState,
        threadId: String,
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        originRun: String? = null,
    ): Pair<CycleCareState, TriggerDefinition?> {
        if (!profile.enabled || !care.active) {
            return care.copy(active = false, stage = CycleCareStage.Standby) to null
        }
        val nowZdt = Instant.ofEpochMilli(nowMs).atZone(zone)
        val today = nowZdt.toLocalDate()
        val cycleLen = CycleCalculator.effectiveCycleDays(profile)
        val periodLen = CycleCalculator.effectivePeriodDays(profile)
        val eveningTime = parseEveningTime(care.eveningAskHm)

        val latestRecord = profile.records
            .mapNotNull { r -> CycleCalculator.parseDate(r.startDate)?.let { it to r } }
            .maxByOrNull { it.first }

        if (latestRecord != null) {
            val (startDate, rec) = latestRecord
            val explicitEnd = CycleCalculator.parseDate(rec.endDate)
            val daysSinceStart = ChronoUnit.DAYS.between(startDate, today).toInt()
            // 正在本次经期中(尚未明确记录结束,且在合理经期跨度内)
            if (explicitEnd == null && daysSinceStart in 0..periodLen + 1) {
                val day2At = startDate.plusDays(1).atTime(DAY2_CARE_TIME).atZone(zone).toInstant().toEpochMilli()
                if (day2At > nowMs + 5 * 60_000L) {
                    val nextCare = care.copy(
                        active = true,
                        stage = CycleCareStage.Day2Care,
                        threadId = threadId,
                        anchorDate = startDate.toString(),
                        arrivalFollowupCount = 0,
                        endFollowupCount = 0,
                    )
                    return nextCare to buildTrigger(nextCare, day2At, cycleLen, periodLen, originRun)
                }
                val targetEndDay = startDate.plusDays((periodLen - 1).toLong()).coerceAtLeast(today)
                var endAskAt = targetEndDay.atTime(eveningTime).atZone(zone).toInstant().toEpochMilli()
                if (endAskAt <= nowMs + 5 * 60_000L) {
                    endAskAt = today.plusDays(1).atTime(eveningTime).atZone(zone).toInstant().toEpochMilli()
                }
                val nextCare = care.copy(
                    active = true,
                    stage = CycleCareStage.EndAsk,
                    threadId = threadId,
                    anchorDate = startDate.toString(),
                    arrivalFollowupCount = 0,
                )
                return nextCare to buildTrigger(nextCare, endAskAt, cycleLen, periodLen, originRun)
            }
        }

        // 计算下一轮预计来潮日。没有任何实测记录、也没有外部预测:不凭空按今天 + 周期排一条猜出来的提醒(6300:
        // 开启时还没读美柚就先排了一个 12 月的日子),静默待命,等用户说上次的日子或同步健康 App
        val predictedStart = nextPredictedStartDate(profile, today, cycleLen)
            ?: return care.copy(active = true, stage = CycleCareStage.Standby, threadId = threadId, anchorDate = null,
                arrivalFollowupCount = 0, endFollowupCount = 0) to null

        // 预计日已过、还没记下这一轮(推迟中):锚点停在推迟的这一轮,不跳到下个月(6300:10 月起的周期到 11-20 推迟 7 天,
        // 旧逻辑跳到 12 月,11 月这一轮在回答和提醒里都消失了)。轻问时刻照旧:今晚还来得及就今晚,否则明晚
        if (predictedStart.isBefore(today)) {
            var askAt = today.atTime(eveningTime).atZone(zone).toInstant().toEpochMilli()
            if (askAt <= nowMs + 5 * 60_000L) askAt = today.plusDays(1).atTime(eveningTime).atZone(zone).toInstant().toEpochMilli()
            val nextCare = care.copy(
                active = true,
                stage = CycleCareStage.ArrivalAsk,
                threadId = threadId,
                anchorDate = predictedStart.toString(),
                endFollowupCount = 0,
            )
            return nextCare to buildTrigger(nextCare, askAt, cycleLen, periodLen, originRun)
        }

        val prepAt = predictedStart.minusDays(2).atTime(PREP_TIME).atZone(zone).toInstant().toEpochMilli()
        if (prepAt > nowMs + 5 * 60_000L) {
            val nextCare = care.copy(
                active = true,
                stage = CycleCareStage.PrePeriodPrep,
                threadId = threadId,
                anchorDate = predictedStart.toString(),
                arrivalFollowupCount = 0,
                endFollowupCount = 0,
            )
            return nextCare to buildTrigger(nextCare, prepAt, cycleLen, periodLen, originRun)
        }

        val askDay = if (predictedStart.isBefore(today)) today else predictedStart
        var askAt = askDay.atTime(eveningTime).atZone(zone).toInstant().toEpochMilli()
        if (askAt <= nowMs + 5 * 60_000L) {
            askAt = askDay.plusDays(1).atTime(eveningTime).atZone(zone).toInstant().toEpochMilli()
        }
        val nextCare = care.copy(
            active = true,
            stage = CycleCareStage.ArrivalAsk,
            threadId = threadId,
            anchorDate = predictedStart.toString(),
            endFollowupCount = 0,
        )
        return nextCare to buildTrigger(nextCare, askAt, cycleLen, periodLen, originRun)
    }

    /**
     * 定时任务刚触发发问、或用户回答「还没来 / 还没走干净」时推进定时状态机:
     * - [CycleCareStage.PrePeriodPrep] 发完预热提醒后 → 自动排到预计日当晚 [CycleCareStage.ArrivalAsk];
     * - [CycleCareStage.Day2Care] 发完第 2 天关怀后 → 自动排到第 `periodDays` 天晚间 [CycleCareStage.EndAsk];
     * - [CycleCareStage.ArrivalAsk] 未收到来潮确认 → 顺延 2 天再问一次(最多顺延 [MAX_ARRIVAL_RETRIES] 次,超限进入 [CycleCareStage.Standby] 静默待命);
     * - [CycleCareStage.EndAsk] 未走干净 → 顺延 2 天再问一次(超限按默认周期自动转入下一轮 [CycleCareStage.PrePeriodPrep])。
     */
    fun advanceAfterPromptOrDelay(
        profile: CycleProfile,
        care: CycleCareState,
        threadId: String,
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        originRun: String? = null,
    ): Pair<CycleCareState, TriggerDefinition?> {
        if (!profile.enabled || !care.active) {
            return care.copy(active = false, stage = CycleCareStage.Standby) to null
        }
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val cycleLen = CycleCalculator.effectiveCycleDays(profile)
        val periodLen = CycleCalculator.effectivePeriodDays(profile)
        val eveningTime = parseEveningTime(care.eveningAskHm)
        val anchor = CycleCalculator.parseDate(care.anchorDate) ?: today

        return when (care.stage) {
            CycleCareStage.PrePeriodPrep -> {
                val askDay = anchor.coerceAtLeast(today)
                var askAt = askDay.atTime(eveningTime).atZone(zone).toInstant().toEpochMilli()
                if (askAt <= nowMs + 5 * 60_000L) {
                    askAt = today.plusDays(1).atTime(eveningTime).atZone(zone).toInstant().toEpochMilli()
                }
                val next = care.copy(stage = CycleCareStage.ArrivalAsk, threadId = threadId, arrivalFollowupCount = 0)
                next to buildTrigger(next, askAt, cycleLen, periodLen, originRun)
            }

            CycleCareStage.ArrivalAsk -> {
                if (care.arrivalFollowupCount >= MAX_ARRIVAL_RETRIES) {
                    // 绝不连环催问:转为静默待命,等用户下次主动说一句再来接上
                    care.copy(stage = CycleCareStage.Standby, threadId = threadId) to null
                } else {
                    val snoozeAt = today.plusDays(2).atTime(eveningTime).atZone(zone).toInstant().toEpochMilli()
                    val next = care.copy(
                        stage = CycleCareStage.ArrivalAsk,
                        threadId = threadId,
                        arrivalFollowupCount = care.arrivalFollowupCount + 1,
                    )
                    next to buildTrigger(next, snoozeAt, cycleLen, periodLen, originRun)
                }
            }

            CycleCareStage.Day2Care -> {
                val endDay = anchor.plusDays((periodLen - 1).toLong()).coerceAtLeast(today.plusDays(1))
                val endAt = endDay.atTime(eveningTime).atZone(zone).toInstant().toEpochMilli()
                val next = care.copy(stage = CycleCareStage.EndAsk, threadId = threadId, endFollowupCount = 0)
                next to buildTrigger(next, endAt, cycleLen, periodLen, originRun)
            }

            CycleCareStage.EndAsk -> {
                if (care.endFollowupCount < MAX_END_RETRIES) {
                    val snoozeAt = today.plusDays(2).atTime(eveningTime).atZone(zone).toInstant().toEpochMilli()
                    val next = care.copy(
                        stage = CycleCareStage.EndAsk,
                        threadId = threadId,
                        endFollowupCount = care.endFollowupCount + 1,
                    )
                    next to buildTrigger(next, snoozeAt, cycleLen, periodLen, originRun)
                } else {
                    // 默认闭合本轮并排入下一周期预热
                    val nextPred = anchor.plusDays(cycleLen.toLong()).coerceAtLeast(today.plusDays(7))
                    val prepAt = nextPred.minusDays(2).atTime(PREP_TIME).atZone(zone).toInstant().toEpochMilli()
                    val next = care.copy(
                        stage = CycleCareStage.PrePeriodPrep,
                        threadId = threadId,
                        anchorDate = nextPred.toString(),
                        arrivalFollowupCount = 0,
                        endFollowupCount = 0,
                    )
                    next to buildTrigger(next, prepAt, cycleLen, periodLen, originRun)
                }
            }

            CycleCareStage.Standby -> planNext(profile, care, threadId, nowMs, zone, originRun)
        }
    }

    /**
     * 下一轮(或正在推迟的这一轮)预计来潮日:最近实测起点之后的第一个预测日。
     * 预测日已过、但离它还不到一整个周期:这一轮在推迟,返回它本身(不跳过);
     * 晚了一整个周期以上(中间一轮没记)才逐轮往后推到最近的一轮。
     * 外部 App 同步的预测窗口晚于最近实测起点时优先用它。
     */
    fun nextPredictedStartDate(profile: CycleProfile, today: LocalDate, cycleLen: Int = CycleCalculator.effectiveCycleDays(profile)): LocalDate? {
        val lastStart = profile.records
            .mapNotNull { CycleCalculator.parseDate(it.startDate) }
            .maxOrNull()

        val windows = profile.externalWindows.filter { it.phase == CyclePhaseKind.PredictedPeriod }
        // 用户在对话里亲口纠正的下次日子(cycle_care set_next,source=user)优先于健康 App 的预测
        for (pool in listOf(windows.filter { it.source == USER_SOURCE }, windows)) pool
            .mapNotNull { CycleCalculator.parseDate(it.startDate) }
            // 健康 App 自己的预测(屏上读到的)只要在最近实测这次经期之后就用:App 的周期可能短于 21 天(荣耀 hhealth-2:11-14 起、
            // App 预测 11-29),按 21 天下限丢掉它,就会退回自己按平均周期推算(12-11),和屏上对不上
            .filter { lastStart == null || it.isAfter(lastStart.plusDays(CycleCalculator.effectivePeriodDays(profile) - 1L)) }
            .filter { !it.plusDays(cycleLen.toLong()).isBefore(today.plusDays(1)) }
            .minOrNull()
            ?.let { return it }

        lastStart ?: return null
        var candidate = lastStart.plusDays(cycleLen.toLong())
        while (!candidate.plusDays(cycleLen.toLong()).isAfter(today)) {
            candidate = candidate.plusDays(cycleLen.toLong())
        }
        return candidate
    }

    /** 预计日已过几天(推迟天数);没到或没有预测为 0。 */
    fun overdueDays(profile: CycleProfile, today: LocalDate): Int {
        val pred = nextPredictedStartDate(profile, today) ?: return 0
        return ChronoUnit.DAYS.between(pred, today).toInt().coerceAtLeast(0)
    }

    private fun buildTrigger(
        care: CycleCareState,
        atMs: Long,
        cycleDays: Int,
        periodDays: Int,
        originRun: String?,
    ): TriggerDefinition {
        val template = when (care.stage) {
            CycleCareStage.PrePeriodPrep -> "followup/cycle_pre_period.md"
            CycleCareStage.ArrivalAsk -> "followup/cycle_arrival_ask.md"
            CycleCareStage.Day2Care -> "followup/cycle_day2_care.md"
            CycleCareStage.EndAsk -> "followup/cycle_end_ask.md"
            CycleCareStage.Standby -> "followup/cycle_arrival_ask.md"
        }
        val goal = Prompts.fill(
            Prompts.read(template),
            mapOf(
                "anchor_date" to (care.anchorDate ?: "-"),
                "cycle_days" to cycleDays,
                "period_days" to periodDays,
                "retry" to care.arrivalFollowupCount,
            ),
        )
        return TriggerDefinition(
            id = triggerId(care.stage),
            threadId = care.threadId ?: "default",
            goal = goal,
            nextAtMs = atMs,
            enabled = true,
            group = GROUP,
            originRun = originRun,
        )
    }
}
