package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.action.ActionOutcome
import ai.xianhuang.agent.core.action.RoutineOrder
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 副屏提速引擎的安全闸(DESIGN §6 / §6.1)和页面流执行器。屏和 App 都是编的(美团包名只为对上常规外卖判定的外卖 App 名单),不连设备。
 */
class EngineFlowTest {
    private val pkg = "com.sankuai.meituan"
    private var n = 0
    private fun el(name: String, y: Int, vid: String? = null, clickable: Boolean = true, role: String = "Button") =
        UiElement("@e${++n}", role, name, 500, y + 20, listOf(0, y, 999, y + 40), vid?.let { "$pkg:id/$it" }, clickable, false, false)

    private val rules = """
    {"version":2,"revision":3,"cards":{"mode":"act"},"apps":[{"package":"$pkg","rules":[],
      "pages":[
        {"id":"mt.home","type":"home","name":"美团·首页","verified":true,"match":{"all":[{"vid":"home_search"}]},
         "controls":{"search_box":{"label":"搜索框","sel":{"vid":"home_search"},"risk":"reversible","to":"search"}}},
        {"id":"mt.search","type":"search","name":"美团·搜索","verified":true,"match":{"all":[{"vid":"search_edit"}]},
         "controls":{"search_input":{"label":"搜索输入","sel":{"vid":"search_edit"},"risk":"reversible","input":"true"},
                     "search_button":{"label":"搜索","sel":{"vid":"search_go"},"risk":"reversible"}}},
        {"id":"mt.results","type":"search_results","name":"美团·结果","verified":true,"match":{"all":[{"vid":"result_list"}]},
         "controls":{"shop_item":{"label":"店","sel":{"vid":"shop_name"},"risk":"reversible"}}},
        {"id":"mt.order","type":"order_confirm","name":"美团·提交订单","verified":true,"match":{"all":[{"vid":"order_root"}]},
         "controls":{"submit":{"label":"提交订单","sel":{"vid":"submit_btn"},"risk":"commit"}}},
        {"id":"mt.cashier","type":"cashier","name":"美团·收银台","verified":true,"match":{"all":[{"vid":"cashier_root"}]},
         "controls":{"close":{"label":"关闭","sel":{"vid":"cashier_close"},"risk":"reversible"}}}
      ],
      "flows":[
        {"id":"mt.food.search","intent":"search","slots":["query"],"steps":[
          {"on":"mt.home","do":"tap","control":"search_box","expect":"mt.search"},
          {"on":"mt.search","do":"input","control":"search_input","slot":"query","submit":true,"expect":"mt.results"},
          {"on":"mt.results","do":"stop","reason":"read"}]},
        {"id":"mt.food.submit","intent":"order_again","steps":[
          {"on":"mt.order","do":"tap","control":"submit","expect":"mt.cashier"},
          {"on":"mt.cashier","do":"tap","control":"close"}]}
      ]}]}
    """.trimIndent()
    private val set = PageRuleSet.parse(rules)!!

    private fun home() = ScreenSnapshot("h${++n}", pkg, listOf(el("搜索商家或商品", 100, "home_search")), 1080, 2400)
    private fun search() = ScreenSnapshot("s${++n}", pkg, listOf(el("", 100, "search_edit", role = "EditText"), el("搜索", 100, "search_go")), 1080, 2400)
    private fun results() = ScreenSnapshot("r${++n}", pkg, listOf(el("", 50, "result_list", clickable = false), el("老乡鸡（光谷店）", 300, "shop_name")), 1080, 2400)
    private fun order() = ScreenSnapshot("o${++n}", pkg, listOf(
        el("", 0, "order_root", clickable = false), el("确认订单", 60, clickable = false),
        el("光谷软件园C3栋6楼 张三 138****0000", 120, clickable = false), el("老乡鸡（光谷店）", 180, clickable = false),
        el("农家小炒肉套餐", 240, clickable = false), el("合计 ¥32.5", 300, clickable = false), el("提交订单", 2200, "submit_btn")), 1080, 2400)
    private fun cashier() = ScreenSnapshot("c${++n}", pkg, listOf(el("", 0, "cashier_root", clickable = false), el("美团收银台", 60, clickable = false),
        el("¥32.5", 120, clickable = false), el("关闭", 40, "cashier_close"), el("确认支付", 2200)), 1080, 2400)

    /** [on] 为 false 时测试用 null(没有历史单,0.7.2.0 起判定没有开关)。 */
    private class Book(val on: Boolean = true) : RoutineOrder.Book {
        override fun past() = listOf(RoutineOrder.PastOrder(PKG, "老乡鸡（光谷店）", "农家小炒肉套餐", "光谷软件园C3栋6楼", "¥29.8"))
        override fun record(order: RoutineOrder.PastOrder) = Unit
        companion object { const val PKG = "com.sankuai.meituan" }
    }
    private val said = listOf("帮我点个外卖，老乡鸡")

    private fun card(id: String) = set.cards.first { it.id == id }
    private fun match(s: ScreenSnapshot) = PageCardMatcher.match(set.cardsFor(pkg), s)

    // ---- 安全闸 ----

    @Test fun routinePassLetsTheEngineTapSubmitOrder() {
        val s = order(); val m = match(s)!!
        val v = EngineGuard.check(m.card, m.card.controls.first(), m.controls["submit"], s, Book(true), said)
        assertTrue(v.toString(), v is EngineGuard.Verdict.Allow && v.routine?.routine == true)
    }

    @Test fun routineFailOrNoBookStopsBeforeSubmitOrder() {
        val s = order(); val m = match(s)!!
        val ctl = m.card.controls.first(); val el = m.controls["submit"]
        assertEquals(EngineGuard.Verdict.Deny("routine:off"), EngineGuard.check(m.card, ctl, el, s, null, said))
        val fail = EngineGuard.check(m.card, ctl, el, s, Book(true), listOf("看看老乡鸡有什么"))
        assertTrue(fail.toString(), fail is EngineGuard.Verdict.Deny && fail.reason.startsWith("routine:"))
    }

    @Test fun cashierPageRefusesEveryControlEvenCloseAndRoutine() {
        val s = cashier(); val m = match(s)!!
        assertTrue(m.card.isForbidden)
        for (e in s.elements) {
            val v = EngineGuard.check(m.card, null, e, s, Book(true), said)
            assertTrue(e.name, v is EngineGuard.Verdict.Deny)
        }
        assertEquals(EngineGuard.Verdict.Deny("page:cashier"), EngineGuard.check(m.card, m.card.controls.first(), m.controls["close"], s, Book(true), said))
    }

    @Test fun neverWordsStayNeverAndPeriodLoggingIsNotOnTheList() {
        for (w in listOf("一键叫车", "确认呼叫", "立即支付", "确认支付", "免密支付", "立即购买", "立即抢购", "发送", "发布", "确认收货", "领取优惠券", "开通会员", "转账"))
            assertTrue(w, EngineGuard.never(w) != null)
        for (w in listOf("记经期", "保存记录", "筛选", "搜索", "返回", "暂不开启", "不领取")) assertNull(w, EngineGuard.never(w))
        assertTrue(EngineGuard.routineWord("提交订单") && EngineGuard.routineWord("去结算(3)") && EngineGuard.routineWord("确认下单"))
        // 下单类不在永不点里:由常规外卖判定条件放行
        val s = ScreenSnapshot("x", "com.example.health", listOf(el("记经期", 100)), 1080, 2400)
        assertTrue(EngineGuard.check(null, null, s.elements[0], s, null, emptyList()) is EngineGuard.Verdict.Allow)
    }

    @Test fun wechatIsRecognizeOnlyAndNonReversibleControlsAreRefused() {
        val wx = ScreenSnapshot("w", "com.tencent.mm", listOf(el("发现", 100)), 1080, 2400)
        assertEquals(EngineGuard.Verdict.Deny("app_recognize_only"), EngineGuard.check(null, null, wx.elements[0], wx, null, emptyList()))
        val s = results()
        val ctl = CardControl("x", "查看", NodeMatcher(), Risk.Commit)
        assertEquals(EngineGuard.Verdict.Deny("risk:commit"), EngineGuard.check(match(s)!!.card, ctl, s.elements[1], s, null, emptyList()))
    }

    // ---- 页面流执行器 ----

    /** 假手机:一串屏,每次成功动作往后走一屏;记下工具调用。 */
    private inner class Phone(vararg val pages: () -> ScreenSnapshot) {
        var at = 0
        val calls = mutableListOf<Part.ToolCall>()
        val events = mutableListOf<Pair<String, String>>()
        suspend fun read(): Pair<ScreenSnapshot, PageMatch?> { val s = pages[at](); return s to match(s) }
        suspend fun act(c: Part.ToolCall): ActionOutcome {
            calls += c
            if (at < pages.lastIndex) at++
            return ActionOutcome.Ran(ToolExecution(JsonObject(mapOf("ok" to JsonPrimitive(true), "changed" to JsonPrimitive(true)))), emptyList(), emptyList(), JsonObject(emptyMap()), 1)
        }
        fun runner(book: RoutineOrder.Book? = null, words: List<String> = said) = RuleFlowRunner(
            set = { set }, read = ::read, act = ::act, routine = { book }, said = { words },
            emit = { a, b -> events += a to b }, clock = { 0L }, pause = {},
        )
    }

    @Test fun flowRunsSearchContinuouslyAndStopsToRead() = runTest {
        val p = Phone(::home, ::search, ::results)
        val h = p.runner().run("search", mapOf("query" to "老乡鸡"))!!
        assertTrue(h.toString(), h.ok)
        assertEquals("stop:read", h.reason)
        assertEquals(2, h.steps)
        assertEquals(listOf("phone_tap", "phone_type_text"), p.calls.map { it.name })
        val typed = Json.parseToJsonElement(p.calls[1].argsJson).jsonObject
        assertEquals("老乡鸡", typed["text"]!!.jsonPrimitive.content)
        assertEquals("true", typed["pressEnter"]!!.jsonPrimitive.content)
        assertTrue(RuleFlowRunner.handbackText(h), "Stopped: stop:read" in RuleFlowRunner.handbackText(h))
        // 读结果停下:交还说明要求本轮直接作答(S3)
        assertTrue(RuleFlowRunner.handbackText(h), "answer the user in this turn" in RuleFlowRunner.handbackText(h))
        assertTrue(p.events.any { it.first == RuleFlowRunner.EVENT_START } && p.events.any { it.first == RuleFlowRunner.EVENT_END })
    }

    @Test fun noIntentOrOtherIntentDoesNothing() = runTest {
        val p = Phone(::home, ::search)
        assertNull(p.runner().run(null, emptyMap()))
        assertNull(p.runner().run("ride_to", emptyMap()))
        assertTrue(p.calls.isEmpty())
    }

    @Test fun flowStopsOnUnexpectedPage() = runTest {
        val p = Phone(::home, ::results)
        val h = p.runner().run("search", mapOf("query" to "x"))!!
        assertFalse(h.ok)
        assertEquals("unexpected_page:mt.search/mt.results", h.reason)
        assertEquals(1, p.calls.size)
    }

    @Test fun routinePassClicksSubmitOrderThenStopsAtCashier() = runTest {
        val p = Phone(::order, ::cashier)
        val h = p.runner(Book(true)).run("order_again", emptyMap())!!
        assertEquals(1, p.calls.size)
        assertEquals("guard:page:cashier", h.reason)
        assertTrue(p.events.any { it.first == RuleFlowRunner.EVENT_ROUTINE })
        assertTrue(p.events.any { it.first == RuleFlowRunner.EVENT_GUARD })
    }

    @Test fun routineFailStopsBeforeSubmitOrder() = runTest {
        val p = Phone(::order, ::cashier)
        val h = p.runner(Book(true), listOf("看看老乡鸡有什么")).run("order_again", emptyMap())!!
        assertTrue(p.calls.isEmpty())
        assertTrue(h.reason, h.reason.startsWith("guard:routine:"))
        val off = Phone(::order, ::cashier)
        assertEquals("guard:routine:off", off.runner(null).run("order_again", emptyMap())!!.reason)
        assertTrue(off.calls.isEmpty())
    }

    @Test fun flowIsDisabledAfterTwoFailuresAndCappedAtThreeEntries() = runTest {
        val p = Phone(::home, ::results)
        val r = p.runner()
        r.run("search", mapOf("query" to "x")); p.at = 0
        r.run("search", mapOf("query" to "x")); p.at = 0
        assertNull(r.run("search", mapOf("query" to "x")))
    }
}
