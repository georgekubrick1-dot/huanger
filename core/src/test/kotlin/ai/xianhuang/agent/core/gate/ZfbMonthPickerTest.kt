package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * G5 11-24 真机(13r-zfb-11-s3r8a1-012008 screens/0009):支付宝收支分析页底部「选择时间」年月滚轮的「确定」
 * 被当成付款拦下(页面上有「494.16元」「先用后付 0」「分期付款 0」),切不到上个月。
 */
class ZfbMonthPickerTest {
    private val d = IrreversibleDetector

    private fun e(ref: String, name: String, b: List<Int>, clickable: Boolean = true, role: String = "View") =
        UiElement(ref, role, name, 0, 0, b, null, clickable, false, false)

    private fun args(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    private fun analysis(vararg extra: UiElement) = ScreenSnapshot(
        "s1", "com.eg.android.AlipayGphone",
        listOf(
            e("@e156", "周度", listOf(290, 65, 379, 90)), e("@e157", "月度", listOf(456, 65, 544, 90)),
            e("@e166", "支出", listOf(73, 189, 501, 206)), e("@e167", "494.16元", listOf(73, 230, 282, 267)),
            e("@e169", "共1笔", listOf(73, 270, 157, 289), clickable = false),
            e("@e180", "大额消费 0", listOf(63, 561, 272, 640)), e("@e183", "自动扣款 0", listOf(285, 561, 493, 640)),
            e("@e186", "先用后付 0", listOf(506, 561, 718, 640)), e("@e189", "分期付款 0", listOf(728, 561, 937, 640)),
            e("@e192", "2026-070.00元; 2026-080.00元; 2026-090.00元; 2026-100.00元; 2026-11494.16元", listOf(73, 686, 937, 831)),
            e("@e220", "21 494.16", listOf(827, 943, 952, 997)),
            e("@e240", "取消 选择时间 确定 当前选择的是：2026 没有上一项 没有下一项 当前选择的是：10 选择上一项：9 选择下一项：11", listOf(0, 700, 999, 999)),
            e("@e241", "取消", listOf(31, 720, 134, 750), role = "Button"),
            e("@e242", "选择时间", listOf(132, 720, 868, 750), clickable = false, role = "TextView"),
            e("@e243", "确定", listOf(866, 720, 969, 750), role = "Button"),
            e("@e314", "当前选择的是：10", listOf(700, 870, 800, 900), role = "Button"),
            e("@e315", "选择上一项：9", listOf(700, 810, 800, 840), role = "Button"),
            e("@e316", "选择下一项：11", listOf(700, 930, 800, 960), role = "Button"),
        ) + extra, 1080, 2400,
    )

    @Test fun monthPickerConfirmIsNotPayment() {
        val s = analysis()
        assertTrue(d.datePickerSheet(s))
        assertNull(d.classify("phone_tap", args("""{"ref":"@e243","snapshotId":"s1"}"""), s, s))
        assertNull(d.classify("phone_tap", args("""{"element":"确定"}"""), s, s))
        assertNull(ai.xianhuang.agent.core.action.PurchaseDispatchBoundary.blocks(d.classify("phone_tap", args("""{"ref":"@e243","snapshotId":"s1"}"""), s, s), null, s))
    }

    @Test fun pickerWordsDoNotExemptRealCheckout() {
        // 选择器弹层自己里面有收银台、确认支付、实付、付款方式、立即支付:「确定」照拦
        for (w in listOf("确认支付 ¥39.90", "实付 ¥39.90", "付款方式 余额宝", "立即支付", "收银台", "输入支付密码", "提交订单 ¥39.9")) {
            val s = analysis(e("@e900", w, listOf(40, 800, 960, 860), clickable = false))
            assertFalse(w, d.datePickerSheet(s))
            assertNotNull(w, d.classify("phone_tap", args("""{"ref":"@e243","snapshotId":"s1"}"""), s, s))
        }
        // 0.7.3.7 G1:这些字在弹层背后的页面上(弹层容器之外)时不算,只看点的确认键所在的那块弹层
        for (w in listOf("确认支付 ¥39.90", "实付 ¥39.90", "提交订单 ¥39.9")) {
            val s = analysis(e("@e900", w, listOf(40, 400, 960, 460), clickable = false))
            assertNull(w, d.classify("phone_tap", args("""{"ref":"@e243","snapshotId":"s1"}"""), s, s))
        }
        // 「确定」不在选择器那一栏(选择器之外的另一个「确定」)不放行
        val other = analysis(e("@e901", "确定", listOf(40, 400, 400, 460), role = "Button"))
        assertNotNull(d.classify("phone_tap", args("""{"ref":"@e901","snapshotId":"s1"}"""), other, other))
        // 没有滚轮项(只写着「选择时间」的普通弹窗)不算选择器
        val bare = ScreenSnapshot("s1", "com.x", listOf(
            e("@e1", "合计 ¥39.9", listOf(10, 400, 590, 460), clickable = false),
            e("@e2", "选择时间", listOf(132, 720, 868, 750), clickable = false), e("@e3", "确定", listOf(866, 720, 969, 750)),
        ), 1080, 2400)
        assertFalse(d.datePickerSheet(bare))
        assertEquals(IrrevAction.order, d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), bare, bare)?.action)
    }
}
