package ai.xianhuang.agent.ui.components

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * 日期时间选择器([XhDateTimePicker])的纯逻辑:日期列表、分钟档位、按步长取整、最低时间钳制、各处的文字。
 * 界面只按这里算出的列表画滚轮;单测见 DateTimePickTest。时间一律是毫秒时间戳,换算按传入的 [ZoneId]。
 */
object DateTimePick {
    /** 默认往后能选多少天(含今天)。 */
    const val DEFAULT_DAYS = 60

    /** 分钟档位:0 起每 [step] 分钟一档;[extra] 是不在档位上的初始分钟(改一个 10:07 的计划时保留 07,不偷偷改成 10:10)。 */
    fun minutes(step: Int, extra: Int? = null): List<Int> {
        val s = step.coerceIn(1, 60)
        val grid = (0 until 60 step s).toList()
        return if (extra == null || extra !in 0..59 || extra in grid) grid else (grid + extra).sorted()
    }

    /**
     * 往上取到下一个档位:秒、毫秒不为零或分钟不在 [step] 的整数倍上时进到下一档(10:52:46 → 10:55,10:55:00 不动)。
     * 跨小时、跨天按本地时间进位。
     */
    fun ceilToStep(ms: Long, step: Int, zone: ZoneId): Long {
        val s = step.coerceIn(1, 60)
        val t = Instant.ofEpochMilli(ms).atZone(zone)
        val minute = t.truncatedTo(ChronoUnit.MINUTES)
        val exact = minute.toInstant().toEpochMilli() == ms
        val m = minute.minute
        val up = if (exact && m % s == 0) 0 else s - m % s
        return minute.plusMinutes(up.toLong()).toInstant().toEpochMilli()
    }

    /** 不早于 [minMs]:早了就取 [minMs] 往上的下一个档位;[minMs] 为 null 表示不限。 */
    fun clamp(ms: Long, minMs: Long?, step: Int, zone: ZoneId): Long =
        if (minMs == null || ms >= minMs) ms else ceilToStep(minMs, step, zone)

    /**
     * 能选的日期:从 [minMs] 那天(没有下限时从 [nowMs] 那天)起 [days] 天;[valueMs] 落在更早或更晚时也把它那天包进来,
     * 保证当前值总能显示在滚轮上。
     */
    fun dates(nowMs: Long, minMs: Long?, valueMs: Long, zone: ZoneId, days: Int = DEFAULT_DAYS): List<LocalDate> {
        val start0 = day(minMs ?: nowMs, zone)
        val v = day(valueMs, zone)
        val start = minOf(start0, v)
        val end = maxOf(start0.plusDays((days.coerceAtLeast(1) - 1).toLong()), v)
        return generateSequence(start) { it.plusDays(1) }.takeWhile { !it.isAfter(end) }.toList()
    }

    fun day(ms: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

    fun time(ms: Long, zone: ZoneId): LocalTime = Instant.ofEpochMilli(ms).atZone(zone).toLocalTime()

    /** 某天某时某分的时间戳(夏令时缺的那一小时按 java.time 的规则往后挪)。 */
    fun compose(date: LocalDate, hour: Int, minute: Int, zone: ZoneId): Long =
        ZonedDateTime.of(date, LocalTime.of(hour.coerceIn(0, 23), minute.coerceIn(0, 59)), zone).toInstant().toEpochMilli()

    /** 滚轮停在某天某时某分:拼成时间戳,早于 [minMs] 时钳到最低时间往上的下一个档位。 */
    fun select(date: LocalDate, hour: Int, minute: Int, minMs: Long?, step: Int, zone: ZoneId): Long =
        clamp(compose(date, hour, minute, zone), minMs, step, zone)

    /** 滚轮上哪些行能选(不能选的灰掉,滚到上面会被钳回最低时间):日期不早于最低那天。 */
    fun dateEnabled(date: LocalDate, minMs: Long?, zone: ZoneId): Boolean = minMs == null || !date.isBefore(day(minMs, zone))

    /** 这一小时里至少最后一分钟不早于最低时间。 */
    fun hourEnabled(date: LocalDate, hour: Int, minMs: Long?, zone: ZoneId): Boolean =
        minMs == null || compose(date, hour, 59, zone) >= minMs

    fun minuteEnabled(date: LocalDate, hour: Int, minute: Int, minMs: Long?, zone: ZoneId): Boolean =
        minMs == null || compose(date, hour, minute, zone) >= minMs

    /** 档位列表里离 [minute] 最近的一档的下标(当前值不在档位上时滚轮停在它附近)。 */
    fun nearestIndex(options: List<Int>, minute: Int): Int =
        options.indices.minByOrNull { kotlin.math.abs(options[it] - minute) } ?: 0

    /** 从现在起的默认值:下一个整点(10:52 → 11:00;正好 11:00 → 12:00,留出准备的时间)。 */
    fun nextHour(nowMs: Long, zone: ZoneId): Long =
        Instant.ofEpochMilli(nowMs).atZone(zone).truncatedTo(ChronoUnit.HOURS).plusHours(1).toInstant().toEpochMilli()

    /** 界面文字(来自字符串资源),纯函数只管拼。 */
    data class Words(
        val today: String,
        val tomorrow: String,
        /** 月日,`%1$d` 月、`%2$d` 日(「11月21日」)。 */
        val monthDay: String,
        /** 年月日,`%1$d` 年、`%2$d` 月、`%3$d` 日(不是今年时用)。 */
        val yearMonthDay: String,
        /** 回答,`%1$s` 日期、`%2$s` 周几、`%3$s` 时:分(「11月21日（周六）11:00」)。 */
        val answer: String,
        val locale: Locale,
    )

    fun weekday(date: LocalDate, locale: Locale): String = date.dayOfWeek.getDisplayName(TextStyle.SHORT, locale)

    /** 日期:今年的写月日,不是今年的带上年。 */
    fun monthDay(date: LocalDate, today: LocalDate, w: Words): String =
        if (date.year == today.year) String.format(w.locale, w.monthDay, date.monthValue, date.dayOfMonth)
        else String.format(w.locale, w.yearMonthDay, date.year, date.monthValue, date.dayOfMonth)

    /** 日期滚轮上一行:「今天 11月20日」「明天 11月21日」「周六 11月22日」。 */
    fun dateLabel(date: LocalDate, today: LocalDate, w: Words): String {
        val head = when (date) {
            today -> w.today
            today.plusDays(1) -> w.tomorrow
            else -> weekday(date, w.locale)
        }
        return "$head ${monthDay(date, today, w)}"
    }

    fun twoDigits(n: Int): String = n.toString().padStart(2, '0')

    fun clock(ms: Long, zone: ZoneId): String = time(ms, zone).let { "${twoDigits(it.hour)}:${twoDigits(it.minute)}" }

    /** 把选好的时间写成一句回答:「11月21日（周六）11:00」。 */
    fun answer(ms: Long, nowMs: Long, zone: ZoneId, w: Words): String {
        val d = day(ms, zone)
        return String.format(w.locale, w.answer, monthDay(d, day(nowMs, zone), w), weekday(d, w.locale), clock(ms, zone))
    }

    /** 周几从 1(周一)到 7(周日),给测试和别处用。 */
    fun isoWeekday(date: LocalDate): Int = date.dayOfWeek.let(DayOfWeek::getValue)
}

/**
 * 提问是不是在问时间(「几点出发」「哪天方便」「什么时候提醒你」):是的话决策卡下面多一个「选个时间」。
 * 「多长时间」「多久」「时长」「用时」这类问的是时长,不算;只看真在问的句子,已回答过的时间(「日期收到：…」)不再让选。
 * 纯函数,单测见 DateTimePickTest。
 */
object TimeQuestion {
    private val DURATION = Regex("多长时间|多少时间|多長時間|多少時間|多久|时长|時長|用时|用時|耗时|耗時|时间线|時間線|花.{0,2}时间|省时间|how long", RegexOption.IGNORE_CASE)
    private val ASK = Regex(
        "几点|幾點|几时|幾時|什么时间|什麼時間|什么时候|什麼時候|啥时候|啥時候|哪天|哪一天|几号|幾號|何时|何時|时间|時間|日期|" +
            "what time|which day|what day|what date|\\bwhen (should|do|would|will|can|is|are)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** 一句问句:以问号收尾的一段(句号、叹号、分号、换行隔开)。 */
    private val QUESTION = Regex("[^。！!；;\\n？?]*[？?]")

    /** 确认已经收到的话(「日期收到：12月4日入住」「时间已定」):不是在问。 */
    private val ACKED = Regex("收到|已定|定好了|已确认|确认了|已记下|记下了|got it|noted", RegexOption.IGNORE_CASE)

    /**
     * 只看真在问的句子:提问里有问号时只看带问号的那几句,没有问号(「请选择出发时间」)才看整段;
     * 确认已收到的句子不算。这样「日期收到：12月4日入住。还差商圈和品牌：…还是别的地方？」不再出「选个时间」。
     */
    fun asks(prompt: String): Boolean {
        val text = DURATION.replace(prompt, " ")
        val questions = QUESTION.findAll(text).map { it.value }.toList()
        val pool = questions.ifEmpty { text.split('。', '！', '!', '；', ';', '\n') }
        return pool.any { !ACKED.containsMatchIn(it) && ASK.containsMatchIn(it) }
    }
}
