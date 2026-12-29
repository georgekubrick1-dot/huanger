package ai.xianhuang.agent.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0732 存储路线 bug:「没能确认」按种类 + 对象去重,不露内部工具名,超过 3 处合并成「等 N 处」。 */
class EffectListingTest {
    private val ledger = EffectLedger({ 0L })

    private fun save(step: Int, title: String, status: EffectStatus = EffectStatus.Dispatched) =
        ledger.record(step, "c$step", "biz_route_save", EffectKind.Service, "保存路线「$title」", EffectExpect.None, status, null, 0)

    @Test fun duplicatesCollapseAndLongListsAreCapped() {
        repeat(40) { save(it + 1, "武汉自驾黄山两日") }
        val one = ledger.appendix(ledger.noExpect(), emptyList())!!
        assertEquals("(这一步没能确认:保存路线「武汉自驾黄山两日」。)", one)
        assertFalse(one.contains("biz_"))
        listOf("第一天", "第二天", "第三天", "第四天").forEachIndexed { i, t -> save(50 + i, t) }
        val many = ledger.appendix(ledger.noExpect(), emptyList())!!
        assertTrue(many, many.contains("等 5 处"))
        assertEquals(3, many.split("、").size)
    }

    /** 交给界面的清单:同一动作同一对象只留最后一笔,不在这里合并(界面按自己的语言写「等 N 处」);追加在回答后的那一句才合并。 */
    @Test fun gateReturnsDistinctLabelsAndCapsOnlyTheSentence() {
        repeat(10) { save(it + 1, "A") }
        save(20, "B"); save(21, "C"); save(22, "D")
        val a = EffectGate(ledger, { ai.xianhuang.agent.core.rules.Tier.On }) { ai.xianhuang.agent.core.rules.Tier.On }
            .afterAnswer("好了", child = false)
        assertEquals(listOf("第10步 保存路线「A」", "第20步 保存路线「B」", "第21步 保存路线「C」", "第22步 保存路线「D」"), a.unconfirmed)
        assertTrue(a.answer, a.answer.endsWith("(这一步没能确认:保存路线「A」、保存路线「B」、保存路线「C」 等 4 处。)"))
    }

    @Test fun cappedKeepsShortListsAndCountsTheTotal() {
        assertEquals(listOf("a", "b", "c"), EffectLedger.capped(listOf("a", "b", "c")))
        assertEquals(listOf("a", "b", "c 等 5 处"), EffectLedger.capped(listOf("a", "b", "c", "d", "e")))
    }

    /** 动作词为空的种类(业务写操作)不多出空格;有动作词的照旧。 */
    @Test fun labelsHaveNoStraySpaces() {
        assertEquals("第3步 保存路线「A」", save(3, "A").label)
        val alarm = ledger.record(7, "c", "phone_set_alarm", EffectKind.Set, "闹钟 07:30", EffectExpect.None, EffectStatus.Dispatched, null, 0)
        assertEquals("第7步 设置 闹钟 07:30", alarm.label)
        assertEquals("设置 闹钟 07:30", alarm.what)
    }

    @Test fun storeIdSaveSupersedesEarlierOne() {
        val x = EffectExpect.StoreId("biz_route_save", "R1")
        val ev = EffectEvidence(EffectEvidence.STORE_ID, "R1")
        val a = ledger.record(1, "a", "biz_route_save", EffectKind.Service, "保存路线", x, EffectStatus.DoneVerified, ev, 0)
        val b = ledger.record(2, "b", "biz_route_save", EffectKind.Service, "保存路线", x, EffectStatus.DoneVerified, ev, 0)
        assertEquals(EffectStatus.Superseded, a.status)
        assertEquals(EffectStatus.DoneVerified, b.status)
        assertEquals(0, ledger.openCount())
        assertTrue(ledger.handback("第 3 步").startsWith("已做成并确认:保存路线\n"))
        // 种类不同的(同一条先新建、后删除)各算各的;另一个编号也不受影响
        val made = ledger.record(3, "c", "plan_add", EffectKind.Create, "日程", EffectExpect.StoreId("agenda", "P1"), EffectStatus.DoneVerified, ev, 0)
        ledger.record(4, "d", "plan_add", EffectKind.Delete, "日程", EffectExpect.StoreId("agenda", "P1"), EffectStatus.DoneVerified, ev, 0)
        ledger.record(5, "e", "biz_route_save", EffectKind.Service, "保存路线", EffectExpect.StoreId("biz_route_save", "R2"), EffectStatus.DoneVerified, ev, 0)
        assertEquals(EffectStatus.DoneVerified, made.status)
        assertEquals(EffectStatus.DoneVerified, b.status)
    }

}
