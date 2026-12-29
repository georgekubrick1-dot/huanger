package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.action.RecentAlarms
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.tool.Verb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.2.2 荣耀回归 P1-1(run 20261122-112730-kebzap):删一个闹钟,卡上对象写成「手机时钟应用里的闹钟列表」「编辑闹钟页面」,
 * 同意后点编辑页底部的「删除闹钟」confirmation_mismatch,共弹 3 张卡。同一个闹钟一张卡走完;别的闹钟照旧先问。
 */
class ClockAlarmDeleteTest {
    private val clock = "com.hihonor.deskclock"
    private var reads = 0
    private fun el(name: String, top: Int, editable: Boolean = false, x: Int = 500) =
        UiElement("@e$top$x", if (editable) "EditText" else "TextView", name, x, top + 20, listOf(x - 100, top, x + 100, top + 40), null, true, editable, false)

    /** 闹钟列表:几个闹钟时刻一行一个。 */
    private fun list(app: String = clock) = ScreenSnapshot("s${++reads}", app, listOf(
        el("闹钟", 100), el("07:30 示例：早上好 | 周一至周五", 480), el("09:00 示例：早上好 | 周日 周六", 590),
        el("09:00 交电费 | 只响一次", 700), el("交电费 | 只响一次", 720), el("新建", 840)), 1200, 2664)

    /** 荣耀时钟的编辑页(轮盘读出「已选中，09」「已选中，00」,闹钟名在输入框里)。 */
    private fun edit(label: String = "交电费", hour: String = "09", minute: String = "00", app: String = clock) = ScreenSnapshot("s${++reads}", app, listOf(
        el("21 小时 32 分钟后响铃", 40), el("已选中，$hour", 216, x = 307), el("已选中，$minute", 216, x = 692),
        el("重复", 384), el("只响一次", 384, x = 543), el("闹钟名", 526), el(label, 525, editable = true, x = 592),
        el("删除闹钟", 948), el("编辑闹钟", 34)), 1200, 2664)

    private fun dialog(app: String = clock) = ScreenSnapshot("s${++reads}", app, listOf(el("是否删除此闹钟？", 869), el("取消", 928, x = 290), el("删除", 928, x = 709)), 1200, 2664)
    private fun del(m: String) = Irreversible(IrrevAction.delete, m)

    private fun approved(target: String, content: String, step: Int = 8) = ConfirmationGate().apply {
        assertEquals(DeclareResult.Pending, declare(ConfirmationRequest(IrrevAction.delete, target, content, null, clock), clock))
        decide(true, step)
    }

    @Test fun oneCardCarriesTheSameAlarmFromEditPageThroughTheConfirmDialog() {
        // 原题第 1 张卡的写法:对象写「闹钟列表」,内容写明是哪个闹钟
        val g = approved("手机时钟应用里的闹钟列表", "删除 09:00「交电费 | 只响一次」这个闹钟")
        assertEquals(Permit.Allowed, g.permits(del("删除闹钟"), edit(), 9))
        assertEquals(Permit.Allowed, g.permits(del("删除"), dialog(), 10))
        // 第 2 张卡的写法同样一张走完
        val g2 = approved("编辑闹钟页面（当前显示 09:00 交电费）", "删除 09:00「交电费 | 只响一次」这个闹钟")
        assertEquals(Permit.Allowed, g2.permits(del("删除闹钟"), edit(), 9))
        assertEquals(Permit.Allowed, g2.permits(del("删除"), dialog(), 10))
    }

    @Test fun approvalSurvivesTheTapFromListIntoTheEditPage() {
        val g = approved("闹钟列表", "删除 09:00「交电费」闹钟")
        g.noteWrite(Verb.Tap) // 列表里点进交电费的编辑页
        assertEquals(Permit.Allowed, g.permits(del("删除闹钟"), edit(), 10))
        // 别的 App 的删除同意照旧被点按作废
        val notes = ConfirmationGate().apply { declare(ConfirmationRequest(IrrevAction.delete, "交电费", "删除", null, "com.notes"), "com.notes"); decide(true, 1) }
        notes.noteWrite(Verb.Tap)
        assertEquals(Permit.NoGrant, notes.permits(del("删除"), edit(app = "com.notes"), 2))
    }

    @Test fun anotherAlarmStillAsks() {
        // 同意的是交电费,编辑页是「起床」:对不上,作废
        assertTrue(approved("闹钟列表", "删除 09:00「交电费」闹钟").permits(del("删除闹钟"), edit(label = "起床", hour = "07", minute = "30"), 9) is Permit.Mismatch)
        // 同名不同时刻:不是同一个
        assertTrue(approved("闹钟列表", "删除 09:00「交电费」闹钟").permits(del("删除闹钟"), edit(hour = "10"), 9) is Permit.Mismatch)
        // 列表页上的删除(一屏几个闹钟)不按这条认
        assertTrue(approved("编辑闹钟页面", "删除这个闹钟").permits(del("删除"), list(), 9) is Permit.Mismatch)
        // 别的 App、隔太久:照旧
        val other = ConfirmationGate().apply { declare(ConfirmationRequest(IrrevAction.delete, "闹钟列表", "删除交电费闹钟", null, clock), clock); decide(true, 1) }
        assertTrue(other.permits(del("删除闹钟"), edit(), 1 + ConfirmationGate.MAX_STEPS + 1) is Permit.Mismatch)
        // 删除以外的动作(发送)不认
        assertTrue(approved("闹钟列表", "删除 09:00「交电费」闹钟").permits(Irreversible(IrrevAction.send, "删除闹钟"), edit(), 9) is Permit.Mismatch)
        // 同意过之后,别的闹钟的编辑页也不沿用(followsAgreedDelete)
        val g = approved("闹钟列表", "删除 09:00「交电费」闹钟")
        assertEquals(Permit.Allowed, g.permits(del("删除闹钟"), edit(), 9))
        assertEquals(Permit.NoGrant, g.permits(del("删除闹钟"), edit(label = "起床", hour = "07", minute = "30"), 10))
    }

    @Test fun editPageReadsOnlyASingleAlarm() {
        assertEquals("交电费", ClockAlarm.editingLabel(edit()))
        assertEquals("09:00", ClockAlarm.editingTime(edit()))
        assertEquals(null, ClockAlarm.editingLabel(list()))
        assertEquals(null, ClockAlarm.editingLabel(edit(app = "com.notes")))
    }

    // ---------- 本对话刚设的闹钟(RecentAlarms) ----------

    @Test fun alarmSetEarlierInThisConversationWithinThirtyMinutesIsOwnFresh() {
        RecentAlarms.clear()
        val t0 = 1_000_000_000L
        RecentAlarms.record("conv-a", "09:00", "交电费", t0)
        val within = RecentAlarms.fresh("conv-a", t0 + 10 * 60_000L, RecentAlarms.OWN_FRESH_MS)
        assertTrue(RecentAlarms.editing(edit(), within))
        // 列表页不算,别的闹钟不算
        assertFalse(RecentAlarms.editing(list(), within))
        assertFalse(RecentAlarms.editing(edit(label = "起床", hour = "07", minute = "30"), within))
        assertFalse(RecentAlarms.editing(edit(hour = "10"), within))
        RecentAlarms.clear()
    }

    @Test fun olderThanThirtyMinutesOrAnotherConversationStillAsks() {
        RecentAlarms.clear()
        val t0 = 1_000_000_000L
        RecentAlarms.record("conv-a", "09:00", "交电费", t0)
        assertTrue(RecentAlarms.fresh("conv-a", t0 + RecentAlarms.OWN_FRESH_MS + 1, RecentAlarms.OWN_FRESH_MS).isEmpty())
        assertFalse(RecentAlarms.editing(edit(), RecentAlarms.fresh("conv-b", t0 + 60_000L, RecentAlarms.OWN_FRESH_MS)))
        assertTrue(RecentAlarms.fresh(null, t0, RecentAlarms.OWN_FRESH_MS).isEmpty())
        // 没给标签的闹钟:编辑页上认不出是哪一个,照旧先问
        RecentAlarms.record("conv-c", "09:00", null, t0)
        assertFalse(RecentAlarms.editing(edit(), RecentAlarms.fresh("conv-c", t0 + 60_000L, RecentAlarms.OWN_FRESH_MS)))
        RecentAlarms.clear()
    }
}
