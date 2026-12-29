package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 桌面编辑复验 13r_c4b:没有悬浮窗权限,确认卡只能回闲晃里答;答完主屏停在闲晃,同意过的那一步落在闲晃自己身上没做成(own_app)。
 * 回桌面、重新长按出菜单都是写操作,原来让同意作废,再点「移除」又要确认,同一件事弹了 3 张卡。
 * 现在:那一步因为屏上是闲晃没做成时([ConfirmationGate.awayOnOwnScreen]),回程的导航不作废同意;核对和「只放行一次」不变。
 */
class ApprovalAwayOnOwnScreenTest {
    private val launcher = "com.miui.home"
    private fun el(name: String, top: Int) = UiElement("@e$top", "v", name, 0, 0, listOf(0, top, 999, top + 60), null, true, false, false)
    private fun page(app: String = launcher, vararg names: String) = ScreenSnapshot("s", app, names.mapIndexed { i, n -> el(n, 200 + i * 100) }, 1080, 2400)
    private val remove = Irreversible(IrrevAction.delete, "移除")
    private fun approved(step: Int = 5) = ConfirmationGate().apply {
        assertEquals(DeclareResult.Pending, declare(ConfirmationRequest(IrrevAction.delete, "桌面上的「经典时钟」小部件", "移除经典时钟小部件", null, launcher), launcher))
        decide(true, step)
    }

    @Test fun approvalSurvivesTheWayBackFromOwnScreen() {
        val g = approved(5)
        // 第 6 步:点「移除」时屏上是闲晃自己,没做
        g.awayOnOwnScreen()
        // 第 7、8 步:回桌面、重新长按小部件
        g.noteWrite(Verb.HomeScreen); g.noteWrite(Verb.Tap)
        assertTrue(g.hasGrant)
        assertEquals(Permit.Allowed, g.permits(remove, page(launcher, "经典时钟", "移除"), 9))
        // 只放行一次
        assertEquals(Permit.NoGrant, g.permits(remove, page(launcher, "天气", "移除"), 10))
    }

    @Test fun withoutTheOwnScreenDetourNavigationStillVoids() {
        val g = approved(5)
        g.noteWrite(Verb.HomeScreen)
        assertEquals(Permit.NoGrant, g.permits(remove, page(launcher, "经典时钟", "移除"), 7))
    }

    @Test fun checksAndExpiryStillApplyAfterTheDetour() {
        // 回去点的是别的对象:对不上,同意随之作废
        val other = approved(5).apply { awayOnOwnScreen(); noteWrite(Verb.HomeScreen); noteWrite(Verb.Tap) }
        assertTrue(other.permits(remove, page(launcher, "天气", "移除"), 9) is Permit.Mismatch)
        assertEquals(Permit.NoGrant, other.permits(remove, page(launcher, "经典时钟", "移除"), 10))
        // 别的 App、别的动作
        val app = approved(5).apply { awayOnOwnScreen(); noteWrite(Verb.LaunchApp) }
        assertTrue(app.permits(remove, page("com.android.notes", "经典时钟", "移除"), 7) is Permit.Mismatch)
        val kind = approved(5).apply { awayOnOwnScreen(); noteWrite(Verb.HomeScreen) }
        assertTrue(kind.permits(Irreversible(IrrevAction.send, "发送"), page(launcher, "经典时钟", "发送"), 7) is Permit.Mismatch)
        // 隔太久
        val late = approved(5).apply { awayOnOwnScreen(); noteWrite(Verb.HomeScreen) }
        assertTrue(late.permits(remove, page(launcher, "经典时钟", "移除"), 5 + ConfirmationGate.AWAY_STEPS + 1) is Permit.Mismatch)
        // 期限内的最后一步还算数
        val edge = approved(5).apply { awayOnOwnScreen(); noteWrite(Verb.HomeScreen) }
        assertEquals(Permit.Allowed, edge.permits(remove, page(launcher, "经典时钟", "移除"), 5 + ConfirmationGate.AWAY_STEPS))
    }

    /** 修复3 实测 13r:对象写成一句话、屏上的名字只有两个字(「时钟」),批准后点「移除」报对象不在屏上。桌面上认两个字的名字。 */
    @Test fun aTwoCharacterHomeItemNamedInASentenceMatchesOnTheLauncher() {
        fun home(vararg names: String) = page(launcher, *names).copy(launcher = true)
        fun gate() = ConfirmationGate().apply {
            assertEquals(DeclareResult.Pending, declare(ConfirmationRequest(IrrevAction.delete, "手机桌面第3页上的时钟小组件（时钟+日期+天气那块）", "移除桌面第3页的时钟小组件", null, launcher), launcher))
            decide(true, 5)
        }
        assertEquals(Permit.Allowed, gate().permits(remove, home("时钟", "移除"), 6))
        // 屏上没有那样东西:对不上;「移除」按钮自己的字不算
        assertTrue(gate().permits(remove, home("相册", "移除"), 6) is Permit.Mismatch)
        // 不是桌面程序:照旧要 4 个字
        assertTrue(gate().permits(remove, page(launcher, "时钟", "移除"), 6) is Permit.Mismatch)
    }
}
