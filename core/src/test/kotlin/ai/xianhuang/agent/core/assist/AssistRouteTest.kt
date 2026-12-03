package ai.xianhuang.agent.core.assist

import ai.xianhuang.agent.core.agent.SpeedFlags
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistRouteTest {
    private val route = AssistRoute(
        id = "s4-amap-1", template = "用高德查开车去{目的地}要多久", packageName = "com.autonavi.minimap", followable = true,
        steps = listOf(
            AssistStep("launch", page = listOf("搜索")),
            AssistStep("tap", target = "搜索"),
            AssistStep("type", target = "搜索", text = "{目的地}", vars = mapOf("目的地" to "天河机场")),
            AssistStep("tap", target = "路线", page = listOf("驾车")),
        ),
    )

    @Test fun roundTripAndValidate() {
        val back = AssistRoutes.parse(AssistRoutes.encode(route))
        assertEquals(route, back)
        assertThrows(IllegalArgumentException::class.java) { AssistRoutes.parse(AssistRoutes.encode(route.copy(steps = listOf(AssistStep("fly"))))) }
        assertThrows(IllegalArgumentException::class.java) { AssistRoutes.parse(AssistRoutes.encode(route.copy(steps = emptyList()))) }
    }

    @Test fun variablesAndFill() {
        assertEquals(listOf("目的地"), AssistRoutes.variables(route))
        assertEquals("武汉站", AssistRoutes.fill("{目的地}", mapOf("目的地" to "武汉站")))
        assertNull(AssistRoutes.fill("{目的地}", emptyMap()))
        assertEquals("搜索", AssistRoutes.fill("搜索", emptyMap()))
    }

    @Test fun matchesSameAppAndSimilarWords() {
        val other = route.copy(id = "x", packageName = "com.sdu.didi.psnger")
        val hit = AssistRoutes.match("用高德查开车去武汉站要多久", listOf(other, route), listOf("com.autonavi.minimap"))
        assertEquals("s4-amap-1", hit?.first?.id)
        assertNull(AssistRoutes.match("今天天气怎么样", listOf(route), emptyList()))
    }

    @Test fun hintListsStepsPagesAndVariables() {
        val h = AssistRoutes.hint(route, withFollow = true)
        assertTrue(h, "「天河机场」" in h && "目的地" in h && "驾车" in h && AssistTools.FOLLOW in h)
        assertFalse(AssistTools.FOLLOW in AssistRoutes.hint(route.copy(followable = false), withFollow = true))
    }

    @Test fun safetyRulesCatchPayDeleteSendAuthorize() {
        assertEquals("pay", SafetyRules.hit("立即支付"))
        assertEquals("pay", SafetyRules.hit("确认呼叫快车"))
        assertEquals("delete", SafetyRules.hit("删除订单"))
        assertEquals("send", SafetyRules.hit("发送"))
        assertEquals("authorize", SafetyRules.hit("同意并继续"))
        assertNull(SafetyRules.hit("我的订单"))
        assertNull(SafetyRules.hit(null))
    }

    /** 0724 §7-4:pay 只认真正的下单/付款按钮;「支付宝会员」、商品卡价格行、「分期付款 限购」不算。 */
    @Test fun safetyPayOnlyRealOrderOrPayButtons() {
        for (b in listOf("立即购买", "去结算", "提交订单", "确认支付", "支付", "付款", "立即付款", "确认付款 ¥9.90", "去支付", "买单", "确认下单", "去结算(3)"))
            assertEquals(b, "pay", SafetyRules.hit(b))
        for (n in listOf("支付宝会员", "Apple/ 限购1件 正品发票 分期付款 ¥909本店已拼1万", "分期付款 限购", "3万+人付款", "¥909", "待付款", "付款成功",
                "支付设置", "【神舟】micro数据 先用后付 立减5元 券后 ¥ 2.99 本店已拼4万件"))
            assertNull(n, SafetyRules.hit(n))
    }

    private fun el(ref: String, name: String, editable: Boolean = false) =
        UiElement(ref, if (editable) "edit" else "button", name, 0, 0, listOf(0, 0, 10, 10), null, clickable = true, editable = editable, scrollable = false)

    @Test fun findPicksUniqueControl() {
        val snap = ScreenSnapshot("s1", "p", listOf(el("1", "搜索"), el("2", "搜索历史"), el("3", "", editable = true)), 1000, 2000)
        assertEquals("1", RouteFollower.find(snap, "搜索", editable = false)?.ref)
        assertEquals("3", RouteFollower.find(snap, "搜索", editable = true)?.ref)
        assertNotNull(RouteFollower.find(snap, "历史", editable = false))
        assertNull(RouteFollower.find(snap, "订单", editable = false))
    }

    @Test fun findTreatsSameNameParentAndChildAsOne() {
        fun at(ref: String, b: List<Int>, clickable: Boolean) =
            UiElement(ref, "v", "分析", 0, 0, b, null, clickable = clickable, editable = false, scrollable = false)
        // 美柚记录页:可点的 LinearLayout「分析」里套一个 TextView「分析」
        val nested = ScreenSnapshot("s2", "p", listOf(at("box", listOf(894, 50, 967, 105), true), at("txt", listOf(910, 85, 950, 103), false)), 1000, 2000)
        assertEquals("box", RouteFollower.find(nested, "分析", editable = false)?.ref)
        // 两个不相干的同名控件仍算不唯一
        val apart = ScreenSnapshot("s3", "p", listOf(at("a", listOf(0, 0, 10, 10), true), at("b", listOf(20, 20, 30, 30), true)), 1000, 2000)
        assertNull(RouteFollower.find(apart, "分析", editable = false))
    }

    @Test fun flagsParseAndDescribe() {
        val f = SpeedFlags.parse("routeHint,skeleton")
        assertTrue(f.routeHint && f.skeleton && !f.routeAuto)
        assertEquals(f, SpeedFlags.parse(f.describe()))
        assertFalse(SpeedFlags.OFF.routeHint)
    }
}
