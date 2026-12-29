package ai.xianhuang.agent.core.eta

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp

class EtaTableTest {
    private val bundled = EtaTable.bundled!!

    private fun table(vararg swap: Pair<String, String>): EtaTable? {
        var text = """{"format":1,"revision":7,"until":"2026-12-24","runs":10,"params":{"spread":0.28},"global":[8,6000],
            "apps":[["com.meituan",9,6000,["美团"]]],"questions":[["q1",0,9,6000,"05nm0gs9"],["q2",null,20,9000,"1mbi"]]}"""
        for ((a, b) in swap) { assertTrue(a, a in text); text = text.replace(a, b) }
        return EtaTable.parse(text)
    }

    @Test fun bundledTableIsUsable() {
        assertTrue(bundled.revision > 2026_00_00_00)
        assertTrue(bundled.until.startsWith("20"))
        // 认识的 App、没见过的说法都估得出来,数在常理之内
        for (goal in listOf("美团上看看附近评分高的火锅", "在豆瓣看看最近热映的电影", "帮我把客厅的灯关了", "Check the weather in Paris")) {
            val g = bundled.guess(goal, bundled.appOf(goal))
            assertTrue(goal, exp(g.logSteps) in 1.0..60.0)
            assertTrue(goal, exp(g.logPace) in 1_000.0..60_000.0)
        }
    }

    @Test fun badTablesAreRefusedWhole() {
        assertNotNull(table())
        assertNull(EtaTable.parse(""))
        assertNull(EtaTable.parse("{not json"))
        assertNull(EtaTable.parse("[]"))
        assertNull(table("\"format\":1" to "\"format\":2"))
        assertNull(table("\"revision\":7" to "\"revision\":0"))
        assertNull(table("[8,6000]" to "[0,6000]"))
        assertNull(table("[8,6000]" to "[8]"))
        assertNull(table("\"q1\",0," to "\"q1\",5,"))
        assertNull(table("null,20" to "null,-20"))
        assertNull(table("\"spread\":0.28" to "\"spread\":0"))
        assertNull(table("\"spread\":0.28" to "\"spread\":\"x\""))
        assertNull(EtaTable.parse(" ".repeat(EtaTable.MAX_BYTES + 1)))
        // 多出来的项、不认识的参数不碍事(以后加的)
        assertNotNull(table("\"until\"" to "\"later\":[1],\"until\"", "\"spread\":0.28" to "\"spread\":0.28,\"later\":3"))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun openedAppBeatsHintBeatsWords() {
        val meituan = bundled.appOf("随便一句", pkg = "com.douban.frodo")
        assertEquals("com.douban.frodo", bundled.packageAt(bundled.appOf("美团上看看", "美团", "com.douban.frodo")))
        assertEquals(meituan, bundled.appOf("随便一句", "豆瓣"))
        assertEquals(meituan, bundled.appOf("在豆瓣上看看", "没听过的 App", "com.unknown"))
        assertNull(bundled.appOf("随便一句"))
    }

    @Test fun longerRunsAreExpectedToTakeMore() {
        val t = table()!!
        val g = t.guess("美团看看")
        var last = 0.0
        for (k in 1..200) {
            val s = t.totalSteps(g, k)
            assertTrue("第 $k 步估 $s", s >= k && s >= last)
            last = s
        }
    }

    @Test fun shownNumberStaysPutUntilItMatters() {
        val a = EtaShown.next(null, 7.6, 52_000.0, 1, 0)
        assertEquals(EtaShown(8, 50_000), a)
        assertEquals(a, EtaShown.next(a, 9.5, 60_000.0, 4, 30_000))
        // 追上了、差多了才换
        assertTrue(EtaShown.next(a, 8.4, 52_000.0, 8, 40_000).steps > 8)
        assertTrue(EtaShown.next(a, 8.0, 52_000.0, 5, 50_000).ms > 50_000)
        assertEquals(14, EtaShown.next(a, 14.2, 80_000.0, 5, 40_000).steps)
        assertEquals(60_000, EtaShown.keepAhead(50_000, 50_000))
        assertEquals(50_000, EtaShown.keepAhead(50_000, 49_999))
        assertTrue(EtaShown.keepAhead(36_000_000, 40_000_000) > 40_000_000)
    }

    @Test fun earlierRoundsAreAddedOn() {
        val a = EtaShown(8, 60_000)
        assertEquals(a, EtaShown.plus(a, 0, 0))
        val b = EtaShown.plus(a, 13, 157_000)
        assertEquals(EtaShown(25, 240_000), b)
        assertFalse(EtaShown.plus(EtaShown(8, 60_000), 2, 0).steps < 10)
    }
}
