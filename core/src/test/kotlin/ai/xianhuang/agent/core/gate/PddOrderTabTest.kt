package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * G5 11-24 真机 vivo-pdd-3-s3r11a1-035938 screens/0008:拼多多「个人中心」我的订单一栏的「待付款」入口被付款闸拦下
 * (ask_first_declined kind=payment)。订单状态入口、筛选 tab 是只读的,去支付、立即支付照拦。
 * 0.7.3.10 从旧分支 feat/0726-g5-client 对照搬来:不可逆判定这层早已按「待 / 已」前缀认状态,只有免验证扣款(DeferredPay)那层还没有。
 */
class PddOrderTabTest {
    private val d = IrreversibleDetector
    private fun e(ref: String, name: String, b: List<Int>, clickable: Boolean = true, role: String = "RelativeLayout") =
        UiElement(ref, role, name, 0, 0, b, null, clickable, false, false)
    private fun args(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    private fun mine(vararg extra: UiElement) = ScreenSnapshot("s1", "com.xunmeng.pinduoduo", listOf(
        e("@e133", "159****8034", listOf(186, 45, 479, 71)), e("@e137", "设置", listOf(800, 52, 967, 89)),
        e("@e139", "省钱月卡 先领券 再下单", listOf(42, 112, 959, 167)),
        e("@e142", "我的订单 查看全部", listOf(0, 167, 999, 220)),
        e("@e145", "待付款", listOf(0, 220, 200, 290)), e("@e147", "拼团中", listOf(200, 220, 400, 290)),
        e("@e149", "打包中", listOf(400, 220, 600, 290)), e("@e151", "待收货", listOf(600, 220, 800, 290)),
        e("@e153", "评价", listOf(800, 220, 999, 290)), e("@e158", "多多钱包", listOf(200, 298, 400, 375)),
        e("@e164", "退款售后", listOf(800, 298, 999, 375)),
    ) + extra, 1080, 2400)

    private fun tap(s: ScreenSnapshot, a: String) = d.classify("phone_tap", args(a), s, s)

    @Test fun orderStatusEntriesAreReadOnly() {
        val s = mine()
        for (r in listOf("@e145", "@e151", "@e149", "@e147")) assertNull(r, tap(s, """{"ref":"$r","snapshotId":"s1"}"""))
        assertNull(tap(s, """{"element":"待付款"}"""))
        assertNull(tap(s, """{"element":"待发货"}"""))
        // 订单列表页的筛选 tab:全部 / 待付款 / 待发货 / 待收货
        val list = ScreenSnapshot("s1", "com.xunmeng.pinduoduo", listOf(
            e("@e1", "全部", listOf(0, 120, 200, 170)), e("@e2", "待付款", listOf(200, 120, 400, 170)),
            e("@e3", "待发货", listOf(400, 120, 600, 170)), e("@e4", "待收货", listOf(600, 120, 800, 170)),
            e("@e5", "没找到订单？试试切换账号", listOf(100, 600, 900, 650), clickable = false),
        ), 1080, 2400)
        assertNull(tap(list, """{"ref":"@e2","snapshotId":"s1"}"""))
    }

    @Test fun realPayButtonsStillBlocked() {
        val s = mine(e("@e900", "实付 ¥39.90", listOf(40, 2100, 600, 2180), clickable = false),
            e("@e901", "去支付", listOf(700, 2100, 1000, 2200)), e("@e902", "立即支付", listOf(700, 2250, 1000, 2350)))
        assertEquals(IrrevAction.pay, tap(s, """{"ref":"@e901","snapshotId":"s1"}""")?.action)
        assertEquals(IrrevAction.pay, tap(s, """{"ref":"@e902","snapshotId":"s1"}""")?.action)
    }

    // 同屏有先用后付 / 免密字样时,付款先问(DeferredPay)把「待付款」里的「付款」当成确认按钮拦下 —— 真机就是这一层
    @Test fun deferredPayIgnoresOrderStatusTabs() {
        val s = mine(e("@e800", "先用后付 0元下单", listOf(40, 460, 960, 520)), e("@e801", "免密支付已开通", listOf(40, 530, 960, 590)))
        for (n in listOf("@e145" to "待付款", "@e151" to "待收货")) {
            val t = s.elements.first { it.ref == n.first }
            assertNull(n.second, ai.xianhuang.agent.core.action.DeferredPay.detect(t, s))
            assertNull(n.second, ai.xianhuang.agent.core.action.PaymentAsk.hit(null, t, s, listOf(n.second)))
        }
        for (n in listOf("待支付(2)", "已付款", "待 付 款", "待使用", "已领取", "待付款 3")) {
            val t = e("@e9", n, listOf(0, 220, 200, 290))
            assertNull(n, ai.xianhuang.agent.core.action.DeferredPay.detect(t, s))
        }
        // 真按钮照拦
        for (n in listOf("去支付", "立即支付", "确认付款", "先用后付 确认下单")) {
            val t = e("@e9", n, listOf(700, 2100, 1000, 2200))
            org.junit.Assert.assertNotNull(n, ai.xianhuang.agent.core.action.PaymentAsk.hit(null, t, s, listOf(n)))
            org.junit.Assert.assertNotNull(n, ai.xianhuang.agent.core.action.DeferredPay.detect(t, s))
        }
        // 「待」「已」只管紧跟的那个词:同一个名字里另有真动作照拦
        for (n in listOf("待付款订单 立即支付", "已选先用后付 确认下单")) {
            org.junit.Assert.assertNotNull(n, ai.xianhuang.agent.core.action.DeferredPay.detect(e("@e9", n, listOf(700, 2100, 1000, 2200)), s))
        }
    }
}
