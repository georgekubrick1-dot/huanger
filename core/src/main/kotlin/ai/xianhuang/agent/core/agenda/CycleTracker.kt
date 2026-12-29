package ai.xianhuang.agent.core.agenda

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** 生理周期隐私显示模式:完整显示、隐晦防社死代号、彻底隐藏。 */
@Serializable
enum class CyclePrivacyMode {
    @SerialName("full") Full,
    @SerialName("discreet") Discreet,
    @SerialName("hidden") Hidden;

    fun next(): CyclePrivacyMode = when (this) {
        Full -> Discreet
        Discreet -> Hidden
        Hidden -> Full
    }
}

/** 一次实测经期记录(ISO yyyy-MM-dd)。[endDate] 为空时按 [CycleProfile.periodDays] 推算实测经期窗口。 */
@Serializable
data class CycleRecord(
    val id: String,
    val startDate: String,
    val endDate: String? = null,
    val source: String = "manual",
    val note: String? = null,
    val updatedAtMs: Long = 0L,
)

/** 外部健康/经期 App(如美柚、小米运动健康)同步进来的显式预测区间。 */
@Serializable
data class CyclePredictionWindow(
    val startDate: String,
    val endDate: String,
    val phase: CyclePhaseKind = CyclePhaseKind.PredictedPeriod,
    val source: String = "meiyou",
)

@Serializable
enum class CyclePhaseKind {
    @SerialName("recorded_period") RecordedPeriod,
    @SerialName("predicted_period") PredictedPeriod,
    @SerialName("ovulation_window") OvulationWindow,
    @SerialName("ovulation_day") OvulationDay,
    @SerialName("pms_care") PmsCare,
    @SerialName("safe_window") SafeWindow,
}

/** 用户生理周期档案与设置(随账号封存在 files/super-agenda-v1.json)。 */
@Serializable
data class CycleProfile(
    val enabled: Boolean = true,
    val cycleDays: Int = 28,
    val periodDays: Int = 5,
    val privacy: CyclePrivacyMode = CyclePrivacyMode.Full,
    val records: List<CycleRecord> = emptyList(),
    val externalWindows: List<CyclePredictionWindow> = emptyList(),
    val lastSyncedApp: String? = null,
    val lastSyncedAtMs: Long? = null,
)

/** 某一天的生理节律计算结果。 */
data class DayCycleState(
    val date: LocalDate,
    val kind: CyclePhaseKind,
    /** 周期内第几天(1-based);超出合理推算范围时为 null。 */
    val dayOfCycle: Int?,
    /** 实测或预测经期内的第几天(1-based)。 */
    val dayOfPeriod: Int? = null,
    /** 距离下一次预测经期还有几天(0 表示当天预测开始)。 */
    val daysUntilNextPeriod: Int? = null,
    val sourceLabel: String? = null,
)

/**
 * 纯函数生理周期引擎(融合 Clue 克制科学推算与美柚本地/同步区间):
 * 1. 实测记录优先([CyclePhaseKind.RecordedPeriod]);
 * 2. 外部同步的显式预测窗口其次;
 * 3. 基于最近实测起点 + 自适应平均周期长度推算未来与邻近周期的预测经期、排卵日(下次经期前 14 天)、
 *    排卵窗口(排卵日前 4 天至后 1 天)、经前关怀期(下次经期前 3 天)及安全期。
 */
object CycleCalculator {
    const val MIN_CYCLE_DAYS = 21
    const val MAX_CYCLE_DAYS = 45
    const val MIN_PERIOD_DAYS = 2
    const val MAX_PERIOD_DAYS = 10

    fun parseDate(iso: String?): LocalDate? = iso?.trim()?.takeIf { it.isNotEmpty() }?.let {
        runCatching { LocalDate.parse(it) }.getOrNull()
    }

    /** 根据历史记录自适应计算有效周期天数(最近最多 4 个间隔的均值,落在合理区间内,否则回退设定值)。 */
    fun effectiveCycleDays(profile: CycleProfile): Int {
        val starts = profile.records.mapNotNull { parseDate(it.startDate) }.distinct().sorted()
        if (starts.size >= 2) {
            val diffs = starts.zipWithNext { a, b -> ChronoUnit.DAYS.between(a, b).toInt() }
                .filter { it in MIN_CYCLE_DAYS..MAX_CYCLE_DAYS }
                .takeLast(4)
            if (diffs.isNotEmpty()) return Math.round(diffs.average()).toInt().coerceIn(MIN_CYCLE_DAYS, MAX_CYCLE_DAYS)
        }
        return profile.cycleDays.coerceIn(MIN_CYCLE_DAYS, MAX_CYCLE_DAYS)
    }

    fun effectivePeriodDays(profile: CycleProfile): Int =
        profile.periodDays.coerceIn(MIN_PERIOD_DAYS, MAX_PERIOD_DAYS)

    /** 计算 [date] 当天的周期状态;未启用、彻底隐藏或没有任何记录/外部窗口时返回 null。 */
    fun evaluate(profile: CycleProfile, date: LocalDate): DayCycleState? {
        if (!profile.enabled || profile.privacy == CyclePrivacyMode.Hidden) return null
        val periodLen = effectivePeriodDays(profile)
        val cycleLen = effectiveCycleDays(profile)

        // 1. 实测经期优先
        val parsedRecords = profile.records.mapNotNull { r ->
            val s = parseDate(r.startDate) ?: return@mapNotNull null
            val e = parseDate(r.endDate)?.takeIf { !it.isBefore(s) } ?: s.plusDays((periodLen - 1).toLong())
            Triple(s, e, r)
        }.sortedBy { it.first }

        parsedRecords.lastOrNull { (s, e, _) -> !date.isBefore(s) && !date.isAfter(e) }?.let { (s, _, r) ->
            val dPeriod = ChronoUnit.DAYS.between(s, date).toInt() + 1
            return DayCycleState(
                date = date,
                kind = CyclePhaseKind.RecordedPeriod,
                dayOfCycle = dPeriod,
                dayOfPeriod = dPeriod,
                daysUntilNextPeriod = (cycleLen - dPeriod + 1).coerceAtLeast(1),
                sourceLabel = r.source,
            )
        }

        // 2. 外部导入显式窗口(如美柚预测)
        profile.externalWindows.firstOrNull { w ->
            val s = parseDate(w.startDate) ?: return@firstOrNull false
            val e = parseDate(w.endDate) ?: return@firstOrNull false
            !date.isBefore(s) && !date.isAfter(e)
        }?.let { w ->
            val s = parseDate(w.startDate)!!
            val offset = ChronoUnit.DAYS.between(s, date).toInt() + 1
            return DayCycleState(
                date = date,
                kind = w.phase,
                dayOfCycle = null,
                dayOfPeriod = if (w.phase == CyclePhaseKind.PredictedPeriod) offset else null,
                sourceLabel = w.source,
            )
        }

        val anchor = parsedRecords.lastOrNull { !it.first.isAfter(date) }?.first
            ?: parsedRecords.firstOrNull()?.first
            ?: return null

        val diffFromAnchor = ChronoUnit.DAYS.between(anchor, date).toInt()
        // 超过前后 6 个周期不再强行外推
        if (kotlin.math.abs(diffFromAnchor) > cycleLen * 6) return null

        val cycleIndex = Math.floorMod(diffFromAnchor, cycleLen) // 0 .. cycleLen-1
        val dayInCycle = cycleIndex + 1
        val daysToNext = cycleLen - cycleIndex
        val ovulationIndex = (cycleLen - 14).coerceIn(periodLen + 1, cycleLen - 5) // 0-based index
        val ovulStart = (ovulationIndex - 4).coerceAtLeast(periodLen)
        val ovulEnd = (ovulationIndex + 1).coerceAtMost(cycleLen - 2)
        val pmsStart = (cycleLen - 3).coerceAtLeast(ovulEnd + 1)

        val kind = when {
            diffFromAnchor >= cycleLen && cycleIndex < periodLen -> CyclePhaseKind.PredictedPeriod
            diffFromAnchor < 0 && cycleIndex < periodLen -> CyclePhaseKind.PredictedPeriod
            cycleIndex == ovulationIndex -> CyclePhaseKind.OvulationDay
            cycleIndex in ovulStart..ovulEnd -> CyclePhaseKind.OvulationWindow
            cycleIndex >= pmsStart -> CyclePhaseKind.PmsCare
            else -> CyclePhaseKind.SafeWindow
        }

        return DayCycleState(
            date = date,
            kind = kind,
            dayOfCycle = dayInCycle,
            dayOfPeriod = if (kind == CyclePhaseKind.PredictedPeriod) dayInCycle else null,
            daysUntilNextPeriod = if (kind == CyclePhaseKind.PredictedPeriod) 0 else daysToNext,
            sourceLabel = profile.lastSyncedApp,
        )
    }

    /** 批量计算一段日期的周期状态(供周/月历头渲染细带)。 */
    fun range(profile: CycleProfile, start: LocalDate, end: LocalDate): Map<LocalDate, DayCycleState> {
        if (!profile.enabled || profile.privacy == CyclePrivacyMode.Hidden || end.isBefore(start)) return emptyMap()
        val out = LinkedHashMap<LocalDate, DayCycleState>()
        var cur = start
        while (!cur.isAfter(end)) {
            evaluate(profile, cur)?.let { out[cur] = it }
            cur = cur.plusDays(1)
        }
        return out
    }

    /** 当日是否有值得温和提示的晃儿联动关怀(仅实测经期前 2 天、预测经期第 1 天或经前 2 天)。 */
    fun carePrompt(state: DayCycleState?, privacy: CyclePrivacyMode): CycleCareSuggestion? {
        if (state == null || privacy == CyclePrivacyMode.Hidden) return null
        return when {
            state.kind == CyclePhaseKind.RecordedPeriod && (state.dayOfPeriod ?: 99) <= 2 -> CycleCareSuggestion(
                discreet = privacy == CyclePrivacyMode.Discreet,
                code = CycleCareCode.PeriodWarmth,
            )
            state.kind == CyclePhaseKind.PredictedPeriod && (state.dayOfPeriod ?: 99) == 1 -> CycleCareSuggestion(
                discreet = privacy == CyclePrivacyMode.Discreet,
                code = CycleCareCode.PredictedArrival,
            )
            state.kind == CyclePhaseKind.PmsCare && (state.daysUntilNextPeriod ?: 99) <= 2 -> CycleCareSuggestion(
                discreet = privacy == CyclePrivacyMode.Discreet,
                code = CycleCareCode.PrePeriodPrep,
            )
            else -> null
        }
    }
}

enum class CycleCareCode { PeriodWarmth, PredictedArrival, PrePeriodPrep }

data class CycleCareSuggestion(val discreet: Boolean, val code: CycleCareCode)
