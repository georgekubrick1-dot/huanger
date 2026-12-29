package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.risk.GateTarget
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 0.7.3.20:华住会筛选面板底栏的「确定 (52家)」盖在首页「新年卡 … 去购买」横幅上,点「确定」被当成去买卡、四次都退回
 * (农场 12-25 vivo-huazhu-4-s3r30a2 第 6.3、7、8、11 步)。元素、位置和先后取自那次的第 17 屏。
 */
class PanelOverBannerTest {
    private var n = 0
    private fun el(name: String, b: List<Int>, clickable: Boolean = true) =
        UiElement("@e${++n}", if (clickable) "ViewGroup" else "TextView", name, (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, null, clickable, false, false)

    private fun home(banner: String, vararg over: UiElement) = ScreenSnapshot("s1", "com.htinns", listOf(
        el("", listOf(0, 0, 999, 999)),
        el("月月领券, 每月1号见, 去领券", listOf(72, 860, 338, 940)), el("积分乐园, 抽10000积分, 试手气", listOf(367, 860, 634, 940)), el(banner, listOf(663, 860, 928, 940)),
        el("商城", listOf(200, 940, 400, 999)), el("会员", listOf(600, 940, 800, 999)), el("我的", listOf(800, 940, 999, 999)),
    ) + over, 720, 1612)
    private fun panel() = arrayOf(
        el("品牌筛选", listOf(44, 453, 956, 474), false), el("城际", listOf(43, 812, 333, 855)), el("美居", listOf(354, 812, 643, 855)),
        el("清空全部", listOf(33, 902, 490, 965)), el("确定 (52家)", listOf(513, 902, 967, 965)),
    )
    private fun byRef(s: ScreenSnapshot, name: String) = s.elements.first { it.name == name }.let { e ->
        IrreversibleDetector.classify(GateTarget.Tap, JsonObject(mapOf("ref" to JsonPrimitive(e.ref), "snapshotId" to JsonPrimitive("s1"))), s, s) }
    private fun byPoint(s: ScreenSnapshot, x: Int, y: Int) =
        IrreversibleDetector.classify(GateTarget.Tap, JsonObject(mapOf("x" to JsonPrimitive(x), "y" to JsonPrimitive(y))), s, s)

    private val CARD = "新年卡, 2027积分相见, 去购买"

    @Test fun theFooterOfAFilterPanelIsWhatGetsTapped() {
        val s = home(CARD, *panel())
        assertNull(byRef(s, "确定 (52家)"))
        assertNull(byPoint(s, 741, 933))
    }

    /** 没有筛选面板、点在横幅自己的地方、压在下面的本身就是付款按钮:照旧按下单拦。 */
    @Test fun theBannerItselfAndPayButtonsStillAsk() {
        assertEquals(IrrevAction.order, byPoint(home(CARD), 741, 933)?.action)
        assertEquals(IrrevAction.order, byPoint(home(CARD, *panel()), 741, 880)?.action)
        assertEquals(IrrevAction.order, byPoint(home(CARD, el("取消", listOf(33, 902, 490, 965)), el("确定 (52家)", listOf(513, 902, 967, 965))), 741, 933)?.action)
        for (pay in listOf("立即支付 ¥598", "提交订单", "确认付款")) assertNotNull(pay, byPoint(home(pay, *panel()), 741, 933))
    }
}
