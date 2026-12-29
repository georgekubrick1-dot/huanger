package ai.xianhuang.agent.core.uistate

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 树够用的屏本来不认字。动作之后回到读过的同一屏时树和之前一个样,应用对这一下的回答只在画面上
 * (一闪而过的气泡、比树里新的角标数字):这时认一次,把树里没有的字带进结果。
 */
class OffTreeTextAfterActionTest {
    private fun el(i: Int, name: String, top: Int) = UiElement("@e$i", "TextView", name, 0, 0, listOf(50, top, 950, top + 50), null, true, false, false)
    private fun page(prefix: String) = (0 until 8).map { i -> el(i + 1, "$prefix${i + 1}", 100 + i * 60) }

    private class Pages(var elements: List<UiElement>) : ScreenPort by FakeScreen() {
        var lines: List<VisibleTextLine> = emptyList()
        var ocrReads = 0
        private var n = 0
        /** 点一下之后换成的那一屏。 */
        var next: List<UiElement>? = null
        override suspend fun snapshot() = ScreenSnapshot("p${++n}", "com.shop", elements, 1080, 2400)
        override suspend fun peek() = ScreenSnapshot("peek", "com.shop", elements, 1080, 2400)
        override suspend fun readVisibleText(): List<VisibleTextLine> { ocrReads++; return lines }
        override suspend fun tapXY(x: Int, y: Int): ActionResult { next?.let { elements = it }; return ActionResult.Ok(changed = true) }
        override suspend fun waitStable(timeoutMs: Long) = true
    }

    private fun JsonObject.screen() = this["screen"]!!.jsonObject
    private val tap = Part.ToolCall("t", "phone_tap", """{"x":500,"y":900,"target":"底部「加入购物车」按钮"}""")

    @Test fun comingBackToAReadScreenBringsTheTextTheTreeDoesNotHave() = runTest {
        val goods = page("商品信息")
        val panel = page("规格")
        val s = Pages(goods)
        val d = toolDispatcher(s, inlineScreen = true)
        d.executeRead(Part.ToolCall("o", "phone_observe", "{}"))
        // 点「加入购物车」弹出规格层:没读过的一屏,树够用,不认字
        s.next = panel
        val opened = d.execute(tap).content
        assertEquals(0, s.ocrReads)
        assertFalse("visibleText" in opened.screen())
        // 在规格层上点确认,回到商品页:树和之前一样,气泡和新的角标数字只在画面上
        s.next = goods
        s.lines = listOf(
            VisibleTextLine("商品信息1", listOf(50, 100, 950, 150)),
            VisibleTextLine("加购成功", listOf(660, 120, 930, 150)),
            VisibleTextLine("79", listOf(860, 60, 900, 80)),
        )
        val back = d.execute(tap).content.screen()
        assertEquals(1, s.ocrReads)
        assertEquals(listOf("79", "加购成功"), back["visibleText"]!!.jsonArray.map { it.jsonObject["text"]!!.jsonPrimitive.content })
        assertTrue("brief notice" in back["visibleTextIs"]!!.jsonPrimitive.content)
        assertFalse("treeQuality" in back)
    }

    @Test fun nothingOffTheTreeAddsNothing() = runTest {
        val goods = page("商品信息")
        val s = Pages(goods)
        val d = toolDispatcher(s, inlineScreen = true)
        d.executeRead(Part.ToolCall("o", "phone_observe", "{}"))
        s.lines = listOf(VisibleTextLine("商品信息1", listOf(50, 100, 950, 150)))
        val same = d.execute(tap).content.screen()
        assertEquals(1, s.ocrReads)
        assertFalse("visibleText" in same)
        assertFalse("visibleTextIs" in same)
    }

    @Test fun seenScreensToleratesAFewChangingLabelsButNotAnotherPage() {
        fun shot(names: List<String>, app: String = "com.shop") =
            ScreenSnapshot("p", app, names.mapIndexed { i, n -> el(i + 1, n, 100 + i * 60) }, 1080, 2400)
        val base = (1..20).map { "行$it" }
        val seen = SeenScreens()
        assertFalse(seen.seen(shot(base)))
        seen.record(shot(base))
        assertTrue(seen.seen(shot(base)))
        // 轮播页码变了一处:还是这一屏
        assertTrue(seen.seen(shot(base.dropLast(1) + "2/5")))
        // 角标数字、页码、选中的款式各变了一处,还多出一两个:仍是这一屏
        assertTrue(seen.seen(shot(base.dropLast(2) + listOf("2/5", "11", "已选款式", "3"))))
        // 另一个 App 上同样的字、换了一半内容的页:不是
        assertFalse(seen.seen(shot(base, app = "com.other")))
        assertFalse(seen.seen(shot(base.take(10) + (1..10).map { "别的$it" })))
        // 三两个按钮的弹层不比
        seen.record(shot(listOf("确定", "取消")))
        assertFalse(seen.seen(shot(listOf("确定", "取消"))))
    }
}
