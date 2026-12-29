package ai.xianhuang.agent.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

class DateTimePickTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int = 0) =
        ZonedDateTime.of(y, mo, d, h, mi, s, 0, zone).toInstant().toEpochMilli()
    private val zh = DateTimePick.Words("今天", "明天", "%1\$d月%2\$d日", "%1\$d年%2\$d月%3\$d日", "%1\$s（%2\$s）%3\$s", Locale.SIMPLIFIED_CHINESE)
    private val en = DateTimePick.Words("Today", "Tomorrow", "%1\$d/%2\$d", "%1\$d/%2\$d/%3\$d", "%1\$s (%2\$s) %3\$s", Locale.ENGLISH)

    @Test
    fun minuteGridKeepsOffGridInitial() {
        assertEquals((0 until 60 step 5).toList(), DateTimePick.minutes(5))
        assertEquals(listOf(0, 15, 30, 45), DateTimePick.minutes(15))
        assertEquals(listOf(0, 5, 7, 10), DateTimePick.minutes(5, 7).take(4))
        assertEquals(12, DateTimePick.minutes(5, 10).size)
        // 步长越界按 1..60 算
        assertEquals(60, DateTimePick.minutes(0).size)
        assertEquals(listOf(0), DateTimePick.minutes(90))
    }

    @Test
    fun ceilToStep() {
        assertEquals(at(2026, 11, 20, 10, 55), DateTimePick.ceilToStep(at(2026, 11, 20, 10, 52, 46), 5, zone))
        assertEquals(at(2026, 11, 20, 10, 55), DateTimePick.ceilToStep(at(2026, 11, 20, 10, 55), 5, zone))
        // 秒不为零也进一档
        assertEquals(at(2026, 11, 20, 11, 0), DateTimePick.ceilToStep(at(2026, 11, 20, 10, 55, 1), 5, zone))
        // 跨天进位
        assertEquals(at(2026, 11, 21, 0, 0), DateTimePick.ceilToStep(at(2026, 11, 20, 23, 58), 5, zone))
        assertEquals(at(2026, 11, 20, 11, 0), DateTimePick.ceilToStep(at(2026, 11, 20, 10, 31), 30, zone))
    }

    @Test
    fun clampToMinimum() {
        val min = at(2026, 11, 20, 10, 52, 46)
        assertEquals(at(2026, 11, 20, 10, 55), DateTimePick.clamp(at(2026, 11, 20, 9, 0), min, 5, zone))
        assertEquals(at(2026, 11, 21, 9, 0), DateTimePick.clamp(at(2026, 11, 21, 9, 0), min, 5, zone))
        assertEquals(at(2020, 1, 1, 0, 0), DateTimePick.clamp(at(2020, 1, 1, 0, 0), null, 5, zone))
        // 滚轮停在今天 8 点(早于现在):钳到现在往上的下一档
        assertEquals(at(2026, 11, 20, 10, 55), DateTimePick.select(LocalDate.of(2026, 11, 20), 8, 0, min, 5, zone))
        assertEquals(at(2026, 11, 22, 8, 0), DateTimePick.select(LocalDate.of(2026, 11, 22), 8, 0, min, 5, zone))
    }

    @Test
    fun datesStartAtMinimumAndIncludeValue() {
        val now = at(2026, 11, 20, 10, 52)
        val list = DateTimePick.dates(now, now, now, zone, days = 7)
        assertEquals(LocalDate.of(2026, 11, 20), list.first())
        assertEquals(7, list.size)
        // 值在范围外(很久以后):延到那天
        val far = DateTimePick.dates(now, now, at(2027, 1, 10, 9, 0), zone, days = 7)
        assertEquals(LocalDate.of(2027, 1, 10), far.last())
        // 没有下限、值在过去:从值那天起
        val past = DateTimePick.dates(now, null, at(2026, 11, 18, 9, 0), zone, days = 3)
        assertEquals(LocalDate.of(2026, 11, 18), past.first())
        assertEquals(LocalDate.of(2026, 11, 22), past.last())
    }

    @Test
    fun enabledRows() {
        val min = at(2026, 11, 20, 10, 52)
        val today = LocalDate.of(2026, 11, 20)
        assertFalse(DateTimePick.dateEnabled(today.minusDays(1), min, zone))
        assertTrue(DateTimePick.dateEnabled(today, min, zone))
        assertFalse(DateTimePick.hourEnabled(today, 9, min, zone))
        assertTrue(DateTimePick.hourEnabled(today, 10, min, zone))
        assertFalse(DateTimePick.minuteEnabled(today, 10, 50, min, zone))
        assertTrue(DateTimePick.minuteEnabled(today, 10, 55, min, zone))
        assertTrue(DateTimePick.hourEnabled(today, 0, null, zone))
    }

    @Test
    fun labels() {
        val today = LocalDate.of(2026, 11, 20) // 周五
        assertEquals("今天 11月20日", DateTimePick.dateLabel(today, today, zh))
        assertEquals("明天 11月21日", DateTimePick.dateLabel(today.plusDays(1), today, zh))
        assertEquals("周日 11月22日", DateTimePick.dateLabel(today.plusDays(2), today, zh))
        assertEquals("周五 2027年1月1日", DateTimePick.dateLabel(LocalDate.of(2027, 1, 1), today, zh))
        assertEquals("Sun 11/22", DateTimePick.dateLabel(today.plusDays(2), today, en))
        assertEquals("09", DateTimePick.twoDigits(9))
    }

    @Test
    fun answerText() {
        val now = at(2026, 11, 20, 10, 52)
        assertEquals("11月21日（周六）11:00", DateTimePick.answer(at(2026, 11, 21, 11, 0), now, zone, zh))
        assertEquals("11/21 (Sat) 09:05", DateTimePick.answer(at(2026, 11, 21, 9, 5), now, zone, en))
        assertEquals("2027年1月2日（周六）08:30", DateTimePick.answer(at(2027, 1, 2, 8, 30), now, zone, zh))
    }

    @Test
    fun nextHourAndNearest() {
        assertEquals(at(2026, 11, 20, 11, 0), DateTimePick.nextHour(at(2026, 11, 20, 10, 52, 46), zone))
        assertEquals(at(2026, 11, 20, 12, 0), DateTimePick.nextHour(at(2026, 11, 20, 11, 0), zone))
        assertEquals(2, DateTimePick.nearestIndex(listOf(0, 5, 10, 15), 9))
        assertEquals(0, DateTimePick.nearestIndex(emptyList(), 9))
    }

    @Test
    fun timeQuestions() {
        listOf(
            "你想几点出发？", "明天什么时候提醒你？", "哪天方便去看房？", "预约什么时间？", "幾點出發？",
            "订几号的票？", "时间定在几点比较好？", "What time should I set the reminder?", "Which day works for you?",
        ).forEach { assertTrue(it, TimeQuestion.asks(it)) }
        listOf(
            "要订哪家店？", "这次大概要多长时间？", "你想玩多久？", "预计用时多少可以接受？", "要不要加辣？",
            "How long do you want to stay?", "选哪个套餐？",
        ).forEach { assertFalse(it, TimeQuestion.asks(it)) }
    }

    @Test
    fun timeAlreadyAnsweredIsNotAskedAgain() {
        // 酒店比价:第一张卡问入住日期、商圈、品牌,出「选个时间」
        val first = "日程里没有已定的入住安排，所以这三项只能问你（一条回复即可，例如「12月6日住一晚，光谷广场，全季」）：\n\n" +
            "1）入住日期——今晚12月3日还是哪天？\n2）目标商圈——武汉哪个商圈附近？\n3）偏好品牌——全季／汉庭／桔子／丽枫等，哪个？"
        assertTrue(TimeQuestion.asks(first))
        // 选了时间之后第二张卡只问商圈和品牌,不再出「选个时间」
        val second = "日期收到：12月4日（周五）入住。还差商圈和品牌：\n\n" +
            "2）目标商圈：光谷广场、江汉路、楚河汉街、王家湾，还是别的地方？\n" +
            "3）偏好品牌：全季、汉庭、桔子、丽枫，或者「华住旗下都看」？"
        assertFalse(TimeQuestion.asks(second))
        assertFalse(TimeQuestion.asks("时间已定：明天10:00。去哪家店？"))
        // 没有问号的提问照旧看整段;真在问时间仍出
        assertTrue(TimeQuestion.asks("请选择出发时间"))
        assertTrue(TimeQuestion.asks("商圈收到：光谷广场。入住日期定哪天？"))
    }
}
