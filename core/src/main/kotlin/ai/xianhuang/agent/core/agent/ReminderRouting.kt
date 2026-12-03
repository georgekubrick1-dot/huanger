package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.memory.MemoryItem
import ai.xianhuang.agent.core.memory.MemoryKind
import ai.xianhuang.agent.core.memory.MemoryStatus
import ai.xianhuang.agent.core.memory.Tokenize
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 前几轮用户原话里给过的时间,这一轮接着用(0.7.2 线上 c0a46013:「40分钟后提醒我拿衣服」→「要定个闹钟提醒」,
 * [AlarmTimeContract] 只看本轮原话,追问「闹钟具体设在几点几分？」)。
 *
 * 只认用户原话(那一轮的话和他对提问的回答),不认模型、规格、路书补的;0.6.14「不让模型自己挑 15:00」不变。
 * 接得上的条件:最近 [MAX_TURNS] 轮内、那一轮本身是提醒或闹钟请求、说的是同一件事(这一轮除了「定个闹钟」之类没别的内容,
 * 或两句有相同的词);相对时间按那一轮说话的时刻换成绝对时间点,已经过了的不算;钟点说法(「3点」)只接 [CLOCK_FRESH_MS] 内的。
 */
internal object TimeCarry {
    const val MAX_TURNS = 3
    const val CLOCK_FRESH_MS = 30 * 60_000L

    /** [quote] 是用户那一轮的原话;[atMs] 是换算出的绝对时间点(钟点说法为 null,模型按原话定);[saidAtMs] 是那一轮的时刻。 */
    data class Carried(val quote: String, val saidAtMs: Long, val atMs: Long?)

    fun find(latest: String, prior: List<Turn>, nowMs: Long): Carried? {
        val turns = prior.filterNot(TopicScope::notUserTurn).takeLast(MAX_TURNS).asReversed()
        for (t in turns) {
            val words = (listOf(t.userText) + t.interactions.mapNotNull { it.answer }).filter { it.isNotBlank() }
            val text = words.joinToString("\n")
            if (!asked(text) || t.at <= 0L) continue
            if (!sameThing(latest, text)) continue
            val quote = words.firstOrNull { RelativeTime.matches(it) } ?: words.firstOrNull { ReminderTimeContract.hasClock(it) } ?: continue
            val minutes = RelativeTime.minutes(quote)
            if (minutes != null) {
                val at = t.at + minutes * 60_000L
                // 已经过了:不接,照旧问
                if (at <= nowMs) return null
                return Carried(quote.trim(), t.at, at)
            }
            if (ReminderTimeContract.hasClock(quote) && nowMs - t.at <= CLOCK_FRESH_MS) return Carried(quote.trim(), t.at, null)
            return null
        }
        return null
    }

    private val ALARM = Regex("闹钟|(?i)\\balarm\\b")

    /** 那一轮是提醒或闹钟请求。 */
    private fun asked(text: String) = InstantReminder.isReminderTask(text)

    /** 「定个闹钟」「要提醒」「记住」「一次性的」这类词去掉后剩下的才是在说哪件事。 */
    private val GENERIC = Regex(
        "闹钟|提醒|叫醒|叫我|喊我|设置|设|定|建|加|改成|换成|改为|换为|成|用|要|要求|帮我|给我|请|麻烦|一下|记住|记得|记着|记下|" +
            "以后|今后|都|一次性|一次|只响|响|个|一个|一条|这个|那个|这件事|这事|刚才|刚刚|上面|的|了|吧|啊|呀|哦|嗯|好|我|你|晃儿|时候|还是|也|再|就|" +
            "(?i)\\b(?:set|an?|the|alarm|remind|me|please|it|instead)\\b",
    )

    private fun content(s: String): Set<String> {
        val stripped = GENERIC.replace(RelativeTime.strip(s), " ")
        return Tokenize.terms(stripped).filter { t -> t.length >= 2 || !Tokenize.isHan(t[0]) }.toSet()
    }

    internal fun sameThing(latest: String, earlier: String): Boolean {
        val now = content(latest)
        if (now.isEmpty()) return true
        // 这一轮自己点了日子、时段(明天早上),说的是另一个时间:不接
        if (ReminderTimeContract.anchors(latest).isNotEmpty() && ReminderTimeContract.anchors(earlier).isEmpty()) return false
        return now.any { it in content(earlier) }
    }

    private val HM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    fun hm(ms: Long, zone: ZoneId): String = HM.format(Instant.ofEpochMilli(ms).atZone(zone))
}

/**
 * 即时提醒:几十分钟到几小时内、要准点、人可能不在手机边的事(拿衣服、关火、出门),以及叫醒。
 * 默认定系统闹钟,不另建闲晃日程(两边都响就是重复提醒)。
 * 用户明说记到日程、只要通知、别定闹钟时不算。
 */
internal object InstantReminder {
    /** 相对时间不超过这么多分钟才算即时(再远的多半是要记下来的事,走日程)。 */
    const val MAX_MINUTES = 12 * 60L

    private val WAKE = Regex("叫醒|(?:叫|喊)我起床|起床铃|(?i)\\bwake me\\b")
    private val AGENDA_ONLY = Regex(
        "日程|日历|记一下|记下来|记个|记到|通知我就|发(?:个|条)?通知|推送|(?:不要|不用|别|不需要|不想)(?:定|设|建)?(?:个)?闹钟|" +
            "(?i)\\b(?:no alarm|notification only)\\b",
    )
    private val REPEAT = Regex("每天|每晚|每早|每周|每个?月|工作日|每隔|(?i)\\bevery\\b|\\bdaily\\b")
    private val ALARM_WORD = Regex("闹钟|(?i)\\balarm\\b")

    /** 用户这句是一次即时提醒(没点名闹钟、也没要求记日程)。 */
    fun wanted(words: String): Boolean {
        if (ALARM_WORD.containsMatchIn(words) || AGENDA_ONLY.containsMatchIn(words) || REPEAT.containsMatchIn(words)) return false
        if (ReminderTimeContract.notNew(words)) return false
        if (WAKE.containsMatchIn(words)) return true
        if (!ReminderTimeContract.isReminder(words) && !SUMMON.containsMatchIn(words)) return false
        val minutes = RelativeTime.minutes(words) ?: return false
        return minutes <= MAX_MINUTES
    }

    /** 用户的话里明确是一件提醒的事(检索记忆时带上「闹钟 提醒」的说法)。 */
    fun isReminderTask(words: String): Boolean = ReminderTimeContract.isReminder(words) || ALARM_WORD.containsMatchIn(words) ||
        (SUMMON.containsMatchIn(words) && RelativeTime.matches(words))

    /** 「半小时后叫我关火」「过10分钟喊我」:带相对时间的叫人。 */
    private val SUMMON = Regex("(?:叫|喊)(?:我|一下我)")

    private val PREFERS_ALARM = Regex("闹钟")
    private val ABOUT_REMINDING = Regex("提醒|叫|定时|到点|都要|一律|默认|以后|每次")

    /**
     * 记忆里用户说过的「提醒用闹钟」(偏好、做法,已生效的):例如「提醒我拿衣服、烘衣服的时候都要定闹钟」。
     * 只取用户自己说的(偏好和做法),自动归纳的画像不算,免得「用户习惯用闹钟起床」把所有提醒都变成闹钟。
     */
    fun alarmPreferences(items: List<MemoryItem>): List<MemoryItem> = items.filter {
        it.status == MemoryStatus.active && it.kind != MemoryKind.fact &&
            PREFERS_ALARM.containsMatchIn(it.content) && ABOUT_REMINDING.containsMatchIn(it.content)
    }
}
