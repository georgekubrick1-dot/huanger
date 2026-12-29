package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 桌面编辑复验3 honor_c4b:荣耀删小组件,长按菜单的「移除」和系统确认框的「移除」各弹了一张卡。
 * 第 8 步(同意后点菜单的「移除」)按屏上文字找到点,target 写成带引号的「移除」;落点上面积最小的可点元素是菜单底下的图标,
 * 名字判不出,带引号的 target 又对不上词表:这一下删除没被认出来,同意被当成「做了别的」作废,紧跟的确认框又问。
 * 修法:整段括着的引号去掉再判;确认框上只写「移除」的键和只写「删除」的一样,是同一个对象紧接着的确认。别的对象、隔了几步的照问。
 */
class WidgetRemoveAskedOnceTest {
    private val launcher = "com.hihonor.android.launcher"
    private val d = IrreversibleDetector
    private fun el(ref: String, name: String, b: List<Int>, clickable: Boolean, role: String = "TextView", id: String? = null) =
        UiElement(ref, role, name, (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, id, clickable, false, false)
    private fun args(json: String) = Json.parseToJsonElement(json).jsonObject

    /** 长按「时钟」小组件后的菜单(结构取自运行记录第 5 步之后那一屏):菜单盖在「闲晃」图标上,「移除」是不可点的文字。 */
    private val menu = ScreenSnapshot("p5", launcher, listOf(
        el("@e129", "", listOf(0, 0, 999, 831), true, "ViewGroup", "workspace_screen"),
        el("@e112", "时钟", listOf(40, 310, 270, 429), true),
        el("@e117", "闲晃", listOf(500, 310, 730, 429), true),
        el("@e133", "", listOf(445, 320, 960, 388), true, "ViewGroup", "actions_view"),
        el("@e134", "移除", listOf(608, 341, 917, 367), false),
    ), 1080, 2400)

    /** 紧接着的系统确认框。 */
    private fun dialog(name: String = "时钟") = ScreenSnapshot("p7", launcher, listOf(
        el("@e147", "是否移除“$name”小工具？", listOf(108, 727, 892, 760), false),
        el("@e148", "在桌面双指捏合进入编辑界面，点击“桌面卡片”>“经典小工具”>“$name”可重新添加。", listOf(43, 778, 957, 855), false),
        el("@e149", "取消", listOf(97, 875, 483, 928), true, "Button"),
        el("@e150", "移除", listOf(517, 875, 902, 928), true, "Button"),
    ), 1080, 2400)

    private fun req() = ConfirmationRequest(IrrevAction.delete, "手机主屏幕第 3 页的「时钟」小组件", "移除「时钟」桌面小组件（只从桌面移除，不卸载时钟 App）", null, launcher)

    @Test fun tapFoundByScreenTextIsStillADelete() {
        // 按屏上文字找到的点(Interfaces.byText 写的参数)
        val hit = d.classify("phone_tap", args("""{"reason":"已获授权，点移除","x":646,"y":354,"target":"「移除」"}"""), menu, menu)
        assertEquals(IrrevAction.delete, hit?.action)
        assertEquals("移除", hit?.matched)
        for (t in listOf("“移除”", "\\\"删除\\\"", "『卸载』")) {
            assertEquals(t, IrrevAction.delete, d.classify("phone_tap", args("""{"x":646,"y":354,"target":"$t"}"""), menu, menu)?.action)
        }
        // 引号只括着一部分的、不是删除的字:照旧
        assertNull(d.classify("phone_tap", args("""{"x":646,"y":354,"target":"「闲晃」"}"""), menu, menu))
        assertNull(d.classify("phone_tap", args("""{"x":646,"y":354,"target":"「时钟」旁边的「闲晃」"}"""), menu, menu))
    }

    @Test fun menuRemoveThenItsConfirmDialogAsksOnce() {
        val g = ConfirmationGate()
        assertEquals(DeclareResult.Pending, g.declare(req(), launcher, 7))
        g.decide(true, 7)
        val first = d.classify("phone_tap", args("""{"x":646,"y":354,"target":"「移除」"}"""), menu, menu)!!
        assertEquals(Permit.Allowed, g.permits(first, menu, 8))
        // 紧接着的确认框:键上只写「移除」
        val second = d.classify("phone_tap", args("""{"ref":"@e150","snapshotId":"p7"}"""), dialog(), dialog())!!
        assertEquals(IrrevAction.delete, second.action)
        assertEquals(Permit.Allowed, g.permits(second, dialog(), 9))
    }

    @Test fun otherObjectsAndLaterStepsStillAsk() {
        fun agreed() = ConfirmationGate().apply {
            declare(req(), launcher, 7); decide(true, 7)
            assertEquals(Permit.Allowed, permits(Irreversible(IrrevAction.delete, "移除"), menu, 8))
        }
        val hit = Irreversible(IrrevAction.delete, "移除")
        // 确认框问的是别的东西、又隔了一步(不是紧接着的确认):照问
        assertEquals(Permit.NoGrant, agreed().permits(hit, dialog("天气"), 10))
        // 隔得太久
        assertEquals(Permit.NoGrant, agreed().permits(hit, dialog("天气"), 8 + ConfirmationGate.DELETE_FOLLOW_STEPS + 1))
        // 没有问句的一屏上只写「移除」的键(又一个长按菜单,对象不在屏上):照问
        val another = ScreenSnapshot("p9", launcher, listOf(
            el("@e1", "天气", listOf(40, 310, 270, 429), true), el("@e2", "移除", listOf(608, 341, 917, 367), true)), 1080, 2400)
        assertEquals(Permit.NoGrant, agreed().permits(hit, another, 9))
        // 别的 App 里的确认框
        val other = ScreenSnapshot("p8", "com.other", dialog().elements, 1080, 2400)
        assertEquals(Permit.NoGrant, agreed().permits(hit, other, 9))
        // 同一次同意不管两次确认框
        val g = agreed()
        val dlg = dialog()
        assertEquals(Permit.Allowed, g.permits(hit, dlg, 9))
        assertTrue(g.permits(hit, dlg, 9) != Permit.Allowed)
    }
}
