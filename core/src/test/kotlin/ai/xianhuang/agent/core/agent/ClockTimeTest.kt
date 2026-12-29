package ai.xianhuang.agent.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 屏上时刻的读法([ClockTime]):各种写法对得上同一个时刻;上下午不同、带秒的、读不准的不认。
 * 0.7.3.4 荣耀回归:期望「03:42」,时钟写「凌晨3:42」,闹钟建好了也标「没能确认」。
 */
class ClockTimeTest {
    private fun at(h: Int, m: Int) = h * 60 + m
    private fun shows(screen: String, h: Int, m: Int) = ClockTime.shows(screen, at(h, m))
    private fun mayShow(screen: String, h: Int, m: Int) = ClockTime.mayShow(screen, at(h, m))

    @Test fun expectedIsAWholeTwentyFourHourTime() {
        assertEquals(at(3, 42), ClockTime.expected("03:42"))
        assertEquals(at(3, 42), ClockTime.expected("3:42"))
        assertEquals(at(15, 42), ClockTime.expected("15：42"))
        assertEquals(at(7, 5), ClockTime.expected(" 07:05 "))
        assertEquals(0, ClockTime.expected("00:00"))
        assertEquals(at(23, 59), ClockTime.expected("23:59"))
        // 反例:不是整段一个时刻的照旧逐字比
        for (no in listOf("24:00", "7:60", "下午3:42", "03:42 起床", "闹钟 03:42", "", "0342", "3:4", "03:42:10", "起床"))
            assertNull(no, ClockTime.expected(no))
    }

    @Test fun earlyMorningWritingsAllMatch() {
        val same = listOf(
            "03:42", "3:42", "3：42", "０３：４２", "3∶42",
            "凌晨3:42", "凌晨 3:42", "上午3:42", "上午 03:42", "午前3:42", "오전 3:42",
            "3:42 AM", "3:42AM", "3:42 am", "3:42 a.m.", "3:42 AM", "AM 3:42", "AM3:42",
            "3:42 凌晨", "3:42 上午",
            "闹钟：03:42", "明天凌晨3:42响铃", "当前 App:com.hihonor.deskclock\n闹钟\n凌晨 3:42 hn测试，不重复",
            "3:42 凌晨 hn测试，不重复", "凌晨 3:42 晚上吃药，不重复",
            "3点42分", "凌晨3点42分", "凌晨3点42", "上午 3 点 42 分", "3时42分",
        )
        for (s in same) assertTrue(s, shows(s, 3, 42))
    }

    @Test fun otherHalfOfTheDayDoesNotMatch() {
        val other = listOf(
            "下午3:42", "下午 3:42", "下午03:42", "3:42 PM", "3:42pm", "3:42 p.m.", "PM 3:42", "午後3:42", "오후 3:42",
            "13:42", "15:42", "23:42", "下午3点42分", "3:42 下午",
        )
        for (s in other) assertFalse(s, shows(s, 3, 42))
        // 这些写的是 15:42
        for (s in listOf("15:42", "下午3:42", "下午 3:42", "下午03:42", "3:42 PM", "3:42pm", "3:42 p.m.", "PM 3:42", "午後3:42", "오후 3:42",
            "下午15:42", "下午3点42分", "3:42 下午"))
            assertTrue(s, shows(s, 15, 42))
        // 反过来:不带标记的、上午的对不上 15:42
        for (s in listOf("3:42", "03:42", "凌晨3:42", "上午 3:42", "3:42 AM", "5:42 PM", "下午3:24", "3点42分"))
            assertFalse(s, shows(s, 15, 42))
    }

    @Test fun unmarkedReadsAsTwentyFourHourOnly() {
        assertTrue(shows("3:42", 3, 42))
        assertFalse(shows("3:42", 15, 42))
        assertTrue(shows("12:30", 12, 30))
        assertFalse(shows("12:30", 0, 30))
        assertTrue(shows("7:05\n闹钟\n19:05", 19, 5))
        assertTrue(shows("7:05\n闹钟\n19:05", 7, 5))
    }

    @Test fun notATimeOfDay() {
        // 走着的钟、秒表、更长的数字、比例
        for (s in listOf("3:42:07", "凌晨3:42:07", "03:42.15", "1:03:42", "103:42", "3:421", "13:42", "3:4", "03-42", "16:9",
            "3点42分10秒", "23点42分", "3点4", "24:42", "3:60"))
            assertFalse(s, shows(s, 3, 42))
        assertTrue(ClockTime.mentions("16:9 的屏幕,共 3 项").isEmpty())
    }

    @Test fun noonAndMidnight() {
        // 中午 12 点
        for (s in listOf("12:00", "中午12:00", "中午 12:00", "中午12点", "正午12点整", "下午12:00", "12:00 PM", "12:00pm", "中午12点钟"))
            assertTrue(s, shows(s, 12, 0))
        for (s in listOf("凌晨12:00", "上午12:00", "12:00 AM", "0:00", "00:00", "晚上12:00", "午夜12:00", "凌晨12点", "12:00:00"))
            assertFalse(s, shows(s, 12, 0))
        // 半夜 0 点
        for (s in listOf("0:00", "00:00", "凌晨12:00", "凌晨12点", "凌晨0:00", "上午12:00", "12:00 AM", "12:00am", "午夜12:00", "半夜12点"))
            assertTrue(s, shows(s, 0, 0))
        for (s in listOf("12:00", "中午12:00", "中午12点", "下午12:00", "12:00 PM", "24:00", "晚上12:00", "早上12:00"))
            assertFalse(s, shows(s, 0, 0))
        // 「晚上12:00」「早上12:00」说不准是哪一个:两个都不认,但都可能是
        assertTrue(mayShow("晚上12:00", 0, 0))
        assertTrue(mayShow("晚上12:00", 12, 0))
        // 12 点多
        assertTrue(shows("凌晨12:30", 0, 30))
        assertTrue(shows("中午12:30", 12, 30))
        assertTrue(shows("下午12:30", 12, 30))
        assertFalse(shows("凌晨12:30", 12, 30))
    }

    @Test fun periodWordsMapToTheirHours() {
        assertTrue(shows("早上7:00", 7, 0))
        assertTrue(shows("上午9:00", 9, 0))
        assertTrue(shows("上午11:59", 11, 59))
        assertTrue(shows("中午1:00", 13, 0))
        assertTrue(shows("下午1:00", 13, 0))
        assertTrue(shows("傍晚6:30", 18, 30))
        assertTrue(shows("晚上8:00", 20, 0))
        assertTrue(shows("晚上11:59", 23, 59))
        assertTrue(shows("晚上 20:00", 20, 0))
        assertTrue(shows("深夜11:30", 23, 30))
        assertTrue(shows("下午3点半", 15, 30))
        assertTrue(shows("晚上8点", 20, 0))
        assertTrue(shows("早上7点整", 7, 0))
        assertFalse(shows("晚上8:00", 8, 0))
        assertFalse(shows("早上7:00", 19, 0))
        // 标记和钟点对不上:读不准,两种都不认
        for (s in listOf("晚上3:42", "早上3:42", "傍晚3:42", "中午3:42", "上午15:42")) {
            assertFalse(s, shows(s, 3, 42))
            assertFalse(s, shows(s, 15, 42))
        }
    }

    @Test fun unmarkedOnATwelveHourScreenIsNotSure() {
        // 别处有上下午标记:不带标记的「3:42」可能是标记掉了(读屏按行去重、标记在另一个节点)
        val screen = "闹钟\n下午 5:00 闹钟，不重复\n3:42"
        assertFalse(shows(screen, 3, 42))
        assertFalse(shows(screen, 15, 42))
        assertTrue(mayShow(screen, 3, 42))
        assertTrue(mayShow(screen, 15, 42))
        assertTrue(shows(screen, 17, 0))
        // 0 点、13 点以后只有一种读法,照样认
        assertTrue(shows("下午 5:00\n0:30\n13:42", 0, 30))
        assertTrue(shows("下午 5:00\n0:30\n13:42", 13, 42))
        // 标记单独占一行:哪一处都读不准
        for (s in listOf("凌晨\n3:42", "3:42\n凌晨", "下午\n3:42", "3:42\nPM", "AM\n3:42\nPM")) {
            assertFalse(s, shows(s, 3, 42))
            assertFalse(s, shows(s, 15, 42))
            assertTrue(s, mayShow(s, 3, 42))
            assertTrue(s, mayShow(s, 15, 42))
        }
        // 标记和时刻是两个节点、后面几行的标记被读屏按行去重去掉:第二个闹钟其实是下午 3:42,不能读成 03:42
        val deduped = "闹钟\n下午\n3:00\n午休，不重复\n3:42\n开会，不重复"
        assertFalse(shows(deduped, 3, 42))
        assertFalse(shows(deduped, 15, 42))
        assertTrue(mayShow(deduped, 3, 42))
        assertTrue(mayShow(deduped, 15, 42))
        // 标记不挨着时刻(中间隔着标签)也一样:这是 12 小时制的屏
        val apart = "闹钟\n3:42\n开会，不重复\n下午"
        assertFalse(shows(apart, 3, 42))
        assertFalse(shows(apart, 15, 42))
        // 荣耀时钟列表:行容器的名字带标记(读得准),子节点的「凌晨」被按行去重,第二行的「3:42」单独一行(读不准)
        val honor = "当前 App:com.hihonor.deskclock\n凌晨 3:41 hn测试，不重复\n凌晨\n3:41\nhn测试，不重复\n凌晨 3:42 hn测试，不重复\n3:42\n早上 7:00 闹钟，不重复"
        assertTrue(shows(honor, 3, 41))
        assertTrue(shows(honor, 3, 42))
        assertFalse(shows(honor, 15, 42))
        assertTrue(shows(honor, 7, 0))
    }

    @Test fun markerNextToAnotherTimeIsNotBorrowed() {
        // 中文标记在前:「下午」是 5:00 的,不是 3:42 的
        assertFalse(shows("3:42 下午 5:00", 15, 42))
        assertFalse(shows("3:42 下午 5:00", 3, 42))
        assertTrue(shows("3:42 下午 5:00", 17, 0))
        assertTrue(shows("上午 3:42 下午 5:00", 3, 42))
        assertTrue(shows("上午 3:42 下午 5:00", 17, 0))
        // AM / PM 在后:「PM」是 3:42 的,不是 5:00 的
        assertTrue(shows("3:42 PM 5:00 AM", 15, 42))
        assertTrue(shows("3:42 PM 5:00 AM", 5, 0))
        assertFalse(shows("3:42 PM 5:00 AM", 17, 0))
        assertTrue(shows("3:42 PM – 5:00 PM", 15, 42))
        assertTrue(shows("3:42 PM – 5:00 PM", 17, 0))
        // 前后各一个标记、说法不一:读不准
        assertFalse(shows("上午 3:42 PM", 3, 42))
        assertFalse(shows("上午 3:42 PM", 15, 42))
        assertTrue(mayShow("上午 3:42 PM", 3, 42))
        // 说法一样的照认
        assertTrue(shows("下午 3:42 PM", 15, 42))
        // 英文单词里的 am / pm 不是标记
        assertTrue(shows("3:42 amazing", 3, 42))
        assertTrue(shows("Spam 3:42", 3, 42))
    }

    @Test fun vagueMinutesAreNeverSure() {
        for (s in listOf("下午3点一刻", "下午3点多", "3点", "第3点")) {
            assertFalse(s, shows(s, 15, 0))
            assertFalse(s, shows(s, 3, 0))
        }
        // 核对「消失」时偏保守:可能还在
        assertTrue(mayShow("下午3点一刻", 15, 15))
        assertTrue(mayShow("3点", 3, 0))
        assertFalse(mayShow("下午3点一刻", 16, 15))
    }

    @Test fun mayShowFollowsSureReadings() {
        assertTrue(mayShow("凌晨3:42", 3, 42))
        assertFalse(mayShow("下午3:42", 3, 42))
        assertFalse(mayShow("13:42", 3, 42))
        assertFalse(mayShow("早上 7:00 闹钟\n上午 9:00", 3, 42))
        assertFalse(mayShow("凌晨3:41", 3, 42))
    }
}
