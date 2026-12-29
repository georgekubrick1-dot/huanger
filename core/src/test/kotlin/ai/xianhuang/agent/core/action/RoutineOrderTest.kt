package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import org.junit.Assert.*
import org.junit.Test

/** 常规外卖一路推到付款的判定(用户 11-19):常用地址 + 常点店/菜 + 金额平常 + 无异常才放行,任一不满足照旧先问。 */
class RoutineOrderTest {
    private var n = 0
    private fun el(name: String, clickable: Boolean = false) =
        UiElement("@e${++n}", if (clickable) "button" else "text", name, 500, 100, listOf(0, 80, 1000, 120), null, clickable, false, false)
    private fun page(pkg: String = "com.sankuai.meituan", vararg lines: String) = ScreenSnapshot("s${++n}", pkg, lines.map { el(it) } + el("提交订单", true), 1080, 2400)
    private fun checkout(vararg extra: String, total: String = "合计 ¥32.5", address: String = "光谷软件园C3栋6楼 张三 138****0000", shop: String = "老乡鸡（光谷店）") =
        page(lines = arrayOf("确认订单", address, shop, "农家小炒肉套餐", "x1", "配送费 ¥3", "备注 果条少一点", total, *extra))

    private val past = listOf(
        RoutineOrder.PastOrder("com.sankuai.meituan", "老乡鸡（光谷店）", "农家小炒肉套餐 + 鸡汤", "光谷软件园C3栋6楼", "¥29.8"),
        RoutineOrder.PastOrder("me.ele", "喜茶", "多肉葡萄", "光谷软件园C3栋6楼", "¥31.0"),
    )
    private val said = listOf("帮我点个外卖，老乡鸡")

    @Test fun usualAddressShopAndAmountGoesStraightToPayment() {
        val v = RoutineOrder.judge(checkout(), past, said)
        assertTrue(v.reasons.toString(), v.routine)
        assertEquals("老乡鸡（光谷店）", v.merchant)
        assertEquals("光谷软件园C3栋6楼", v.address)
        assertEquals("¥32.5", v.amount)
    }

    @Test fun usualDishCountsWhenCheckoutHidesShopName() {
        val v = RoutineOrder.judge(checkout(shop = "店铺"), past, said)
        assertTrue(v.reasons.toString(), v.routine)
        assertTrue(v.dishes.toString(), v.dishes.any { "小炒肉" in it })
    }

    @Test fun newAddressAsks() = assertReason("address_not_usual", RoutineOrder.judge(checkout(address = "武汉大学樱园 李四"), past, said))
    @Test fun newShopAsks() = assertReason("merchant_not_usual", RoutineOrder.judge(page(lines = arrayOf("光谷软件园C3栋6楼", "肯德基", "全家桶", "合计 ¥32.5")), past, said))
    @Test fun amountWellAboveUsualAsks() = assertReason("amount_unusual", RoutineOrder.judge(checkout(total = "合计 ¥88"), past, said))
    @Test fun amountOverHardCapAsks() {
        val rich = past + RoutineOrder.PastOrder(null, "老乡鸡（光谷店）", null, "光谷软件园C3栋6楼", "¥400")
        assertReason("amount_unusual", RoutineOrder.judge(checkout(total = "合计 ¥260"), rich, said))
    }
    @Test fun unreadableAmountAsks() = assertReason("amount_unreadable", RoutineOrder.judge(checkout(total = "到手价待计算"), past, said))
    @Test fun surchargeAsks() = assertTrue(RoutineOrder.judge(checkout("恶劣天气加价 ¥2"), past, said).reasons.any { it.startsWith("anomaly") })
    @Test fun passwordFreePayAsks() = assertFalse(RoutineOrder.judge(checkout("免密支付"), past, said).routine)
    @Test fun newRecipientAsks() = assertReason("new_recipient", RoutineOrder.judge(checkout("新增收货地址"), past, said))
    @Test fun noHistoryAsks() = assertReason("no_past_orders", RoutineOrder.judge(checkout(), emptyList(), said))
    @Test fun notFoodAppAsks() = assertReason("not_food_app", RoutineOrder.judge(page("com.taobao.taobao", "光谷软件园C3栋6楼", "老乡鸡（光谷店）", "合计 ¥32.5"), past, said))
    @Test fun userDidNotAskToBuyAsks() = assertReason("purchase_not_requested", RoutineOrder.judge(checkout(), past, listOf("看看老乡鸡有什么")))
    @Test fun userWantsToCheckFirstAsks() = assertReason("user_wants_to_check", RoutineOrder.judge(checkout(), past, listOf("点个老乡鸡外卖，下单前先给我看")))
    @Test fun authPageIsNeverRoutine() = assertFalse(RoutineOrder.judge(page(lines = arrayOf("请输入支付密码", "实付 ¥32.5")), past, said).routine)

    private fun assertReason(r: String, v: RoutineOrder.Verdict) {
        assertFalse(v.routine)
        assertTrue(v.reasons.toString(), r in v.reasons)
    }
}
