package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.2.9 r2 A6(4 台机都复现,a2/a4-events.jsonl):小米时钟长按多选后点底部「删除」,卡上对象写「时钟 App 闹钟列表」,
 * 要删的写在内容里「删除 08:49「拿衣服」（只响一次）这条闹钟」。同意后判 confirmation_mismatch、又弹第二张卡。
 * 同一任务里同一 App + 删除 + 同一对象只确认一次。
 */
class DeleteConfirmOnceTest {
    private val clock = "com.android.deskclock"
    private var reads = 0
    private fun el(name: String, y: Int) = UiElement("@e$y", "TextView", name, 500, y, listOf(0, y - 20, 1000, y + 20), null, true, false, false)

    /** a4 第 2 步的多选页(原样取自 events.jsonl)。 */
    private fun multiSelect() = ScreenSnapshot("p${++reads}", clock, listOf(
        el("1小时22分钟后响铃", 271), el("06:00 每天", 418), el("06:00", 405), el("07:00 周一至周五", 520),
        el("08:00 周六 周日", 640), el("08:49 只响一次 | 拿衣服", 757), el("08:49", 745), el("只响一次", 760), el("拿衣服", 770),
        el("09:41 只响一次 | 关火", 860), el("退出", 80), el("全选", 81), el("已选择1项", 140), el("删除", 955)), 1080, 2460)

    private fun del() = Irreversible(IrrevAction.delete, "删除")
    private fun req(target: String, content: String) = ConfirmationRequest(IrrevAction.delete, target, content, null, clock)

    @Test fun listTargetWithTheAlarmNamedInContentPassesFirstTime() {
        val g = ConfirmationGate()
        assertEquals(DeclareResult.Pending, g.declare(req("时钟 App 闹钟列表", "删除 08:49「拿衣服」（只响一次）这条闹钟"), clock, 4))
        g.decide(true, 4)
        assertEquals(Permit.Allowed, g.permits(del(), multiSelect(), 5))
    }

    @Test fun contentNamingAnotherAlarmStillMismatches() {
        val g = ConfirmationGate()
        g.declare(req("时钟 App 闹钟列表", "删除 07:30「起床」这条闹钟"), clock, 4); g.decide(true, 4)
        assertTrue(g.permits(del(), multiSelect(), 5) is Permit.Mismatch)
        // 泛泛一句、没点名哪个:不按内容放行
        val g2 = ConfirmationGate()
        g2.declare(req("时钟 App 闹钟列表", "删除这条闹钟"), clock, 4); g2.decide(true, 4)
        assertTrue(g2.permits(del(), multiSelect(), 5) is Permit.Mismatch)
    }

    @Test fun redeclaringTheSameObjectAfterAVoidedApprovalIsNotAskedAgain() {
        val g = ConfirmationGate()
        // 同意的对象和内容都对不上屏幕(内容点名 07:30):作废
        g.declare(req("闹钟列表", "删除 07:30「起床」这条闹钟"), clock, 4); g.decide(true, 4)
        assertTrue(g.permits(del(), multiSelect(), 5) is Permit.Mismatch)
        // 模型如实重报同一个闹钟(对象改了写法):沿用那次同意,不再问
        assertEquals(DeclareResult.Reused, g.declare(req("删除（时钟已选择1项：07:30 起床）", "07:30「起床」这条闹钟"), clock, 6))
        // 沿用只一次:用掉后再报同一个照常问
        g.permits(del(), multiSelect(), 7)
        assertEquals(DeclareResult.Pending, g.declare(req("闹钟列表", "07:30「起床」这条闹钟"), clock, 8))
    }

    @Test fun anotherObjectOrAppOrLateRedeclareStillAsks() {
        fun voided() = ConfirmationGate().apply {
            declare(req("闹钟列表", "删除 07:30「起床」这条闹钟"), clock, 4); decide(true, 4)
            assertTrue(permits(del(), multiSelect(), 5) is Permit.Mismatch)
        }
        assertEquals(DeclareResult.Pending, voided().declare(req("闹钟列表", "删除 09:41「关火」这条闹钟"), clock, 6))
        assertEquals(DeclareResult.Pending, voided().declare(req("闹钟列表", "删除 07:30「起床」这条闹钟"), clock, 5 + ConfirmationGate.MAX_STEPS + 1))
        assertEquals(DeclareResult.Pending, voided().declare(req("闹钟列表", "删除 07:30「起床」这条闹钟"), clock, null))
        // 被拒过的不沿用(拒绝不进作废记录)
        val denied = ConfirmationGate()
        denied.declare(req("闹钟列表", "删除 07:30「起床」这条闹钟"), clock, 4); denied.decide(false, 4)
        assertEquals(DeclareResult.Declined, denied.declare(req("闹钟列表", "删除 07:30「起床」这条闹钟"), clock, 5))
    }
}
