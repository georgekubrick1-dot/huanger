package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.risk.GateTarget
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * 0.7.3.20:什么是输密码、验身份的页,看屏上的东西是什么,不只看有没有几个数字、几个字。
 * 各屏的元素、位置取自农场记录:支付宝账单筛选填金额(12-24 13r-zfb-25-s3r30a1 第 23 屏)、大麦选日期(12-01 pld-damai-1-s3r30a2 第 18 屏)、
 * 携程选数字(12-24 s23-ctrip-20-s3r30a1 第 12 屏)、美团数字列(12-24 13r-mt-2-s3r30a1 第 14 屏)、QQ 浏览器轮播图(12-10 pld-mtt-4-s3r30a8 第 7 屏)、
 * 拼多多搜索结果(12-03 vivo-pdd-12-s3r30a3 第 13 屏)、马蜂窝评价(12-23 vivo-mfw-1-s3r30a1 第 26 屏)、转转商品参数(11-26 honor-zz-3-s3r30a18 第 11 屏)。
 */
class PaymentAuthObjectTest {
    @Before fun on() { PaymentAuth.DIRECT_PAY = true }
    @After fun off() { PaymentAuth.DIRECT_PAY = false }

    private val ALIPAY = "com.eg.android.AlipayGphone"
    private var n = 0
    private fun el(name: String, x1: Int, y1: Int, x2: Int, y2: Int, clickable: Boolean = true, editable: Boolean = false, focused: Boolean = false) =
        UiElement("@e${++n}", if (editable) "EditText" else if (clickable) "Button" else "TextView", name, (x1 + x2) / 2, (y1 + y2) / 2,
            listOf(x1, y1, x2, y2), null, clickable, editable, false, focused = focused)
    private fun text(name: String, x1: Int, y1: Int, x2: Int, y2: Int) = el(name, x1, y1, x2, y2, clickable = false)
    private fun snap(pkg: String, vararg e: UiElement) = ScreenSnapshot("s${++n}", pkg, e.toList(), 1080, 2460)
    private fun blocked(s: ScreenSnapshot, target: UiElement? = null) = PaymentAuth.blocks(Verb.Tap, true, s, target = target)

    /** 支付宝小键盘:1–9 一样大,0 占两格;[order] 是键上数字的次序(密码键盘会打乱)。 */
    private fun pad(order: String = "1234567890"): List<UiElement> = listOf(
        listOf(0, 774, 252, 832), listOf(249, 774, 501, 832), listOf(499, 774, 751, 832), listOf(0, 831, 252, 888), listOf(249, 831, 501, 888),
        listOf(499, 831, 751, 888), listOf(0, 887, 252, 945), listOf(249, 887, 501, 945), listOf(499, 887, 751, 945), listOf(0, 943, 501, 999),
    ).mapIndexed { i, b -> el(order[i].toString(), b[0], b[1], b[2], b[3]) }

    /** 账单「快捷筛选」面板:点「最低金额」弹出填金额的小键盘。 */
    private fun billFilter() = snap(ALIPAY,
        text("快捷筛选", 31, 171, 969, 197), el("支出", 31, 209, 326, 252), el("转账", 351, 264, 649, 308), text("金额", 31, 614, 969, 641), text("¥", 53, 666, 79, 685),
        el("最低金额", 96, 659, 438, 691, editable = true, focused = true),
        el("关闭 1 2 3 4 5 6 7 8 9 0 . 删除 确定", 0, 734, 999, 999), *pad().toTypedArray(), el(".", 499, 943, 751, 999), el("删除", 748, 774, 999, 832), el("确定", 748, 831, 999, 999),
        el("最高金额", 608, 659, 947, 691, editable = true), el("重置", 31, 988, 489, 999), el("确定", 511, 988, 969, 999))

    @Test fun theAmountPadOfABillFilterIsNotThePasswordPad() {
        val s = billFilter()
        val field = s.elements.first { it.name == "最低金额" }
        assertNull(PaymentAuth.blocks(Verb.TypeText, true, s, target = field))
        for (key in listOf("1", ".", "删除", "确定")) {
            val e = s.elements.first { it.name == key }
            assertNull(key, blocked(s, e))
            assertNull(key, IrreversibleDetector.classify(GateTarget.Tap,
                JsonObject(mapOf("ref" to JsonPrimitive(e.ref), "snapshotId" to JsonPrimitive(s.snapshotId))), s, s))
        }
    }

    @Test fun calendarsAndNumberStripsAreNotAKeypad() {
        val days = (1..31).map { d -> val i = d + 1; val x = 25 + 135 * (i % 7); val y = 321 + 102 * (i / 7); el("$d", x, y, x + 135, y + 102) }
        assertNull(PaymentAuth.detect(snap("cn.damai", text("¥380起", 40, 900, 300, 930), *days.toTypedArray())))
        val strip = (0..10).map { i -> el("$i", 67 + 79 * i, 386, 141 + 79 * i, 427) }
        assertNull(PaymentAuth.detect(snap("ctrip.android.view", text("¥553", 40, 900, 300, 930), *strip.toTypedArray())))
        val columns = (0 until 3).flatMap { c -> (0 until 16).map { r -> el("${(r + 4) % 10}", 75 + 43 * c, 8 + 42 * r, 117 + 43 * c, 51 + 42 * r) } }
        assertNull(PaymentAuth.detect(snap("com.sankuai.meituan", text("¥229", 40, 900, 300, 930), *columns.toTypedArray())))
        val dots = (1..6).map { i -> el("$i", 24 + 48 * i, 633, 48 + 48 * i, 645) }
        assertNull(PaymentAuth.detect(snap("com.tencent.mtt", text("¥19.9 限时", 40, 900, 300, 930), *dots.toTypedArray())))
    }

    @Test fun titlesReviewsAndSpecsAreNotAVerificationPage() {
        fun shop(pkg: String, vararg words: String) = PaymentAuth.detect(snap(pkg, text("¥1899", 40, 600, 300, 630), *words.map { text(it, 40, 700, 960, 730) }.toTypedArray()))
        assertNull(shop("com.xunmeng.pinduoduo", "Apple/正品苹果16有面容双卡全网通5G原相机iPhone16苹果手机特价", "先用后付"))
        // 同一段里隔着一长串才写「分期付款」的也是标题(12-05 vivo-pdd-12-s3r30a4 第 2 屏、12-03 a3 第 13 屏)
        assertNull(shop("com.xunmeng.pinduoduo", "正品iPhone16苹果16二手机原相机双卡双待有面容全网通5G超广角 立减100元 分期付款 顺丰包邮"))
        assertNull(shop("com.xunmeng.pinduoduo", "Apple/正品苹果16全网通5G双卡原相机面容iPhone16二手机美版特价 立减149元 分期付款 即将恢复原价"))
        assertNull(shop("com.mfw.roadbook", "不错，用了惠民卡，除了个别景区，其他景区门票都免费。到景区直接刷脸即可。"))
        assertNull(shop("com.taobao.idlefish", "面容ID秒我心动"))
        assertNull(shop("com.wuba.zhuanzhuan", "数字键盘无数字键盘"))
        assertNull(shop("com.wuba.zhuanzhuan", "·数字键盘有数字键盘"))
    }

    /** 真的密码键盘、验证页一个都不少拦。 */
    @Test fun realPasswordPadsAreStillBlocked() {
        val price = text("¥38.50", 300, 500, 700, 540)
        assertNotNull("有序键盘", blocked(snap(ALIPAY, *pad().toTypedArray())))
        assertNotNull("打乱的键盘", blocked(snap(ALIPAY, *pad("5803172649").toTypedArray())))
        assertNotNull("别的 App 里带金额的键盘", blocked(snap("com.sankuai.meituan", price, *pad().toTypedArray())))
        assertNotNull("漏读了几个键", blocked(snap(ALIPAY, *pad().take(7).toTypedArray())))
        val days = (1..31).map { d -> val i = d + 1; val x = 25 + 135 * (i % 7); val y = 100 + 100 * (i / 7); el("$d", x, y, x + 135, y + 100) }
        assertNotNull("键盘盖在日历页上", blocked(snap(ALIPAY, *days.toTypedArray(), *pad().toTypedArray())))
        assertNotNull("全键盘顶上一排数字", blocked(snap(ALIPAY, *(0..9).map { el("$it", 100 * it, 700, 100 * it + 95, 740) }.toTypedArray())))
        assertNotNull("转账填金额的键盘不在筛选面板里", blocked(snap(ALIPAY, text("转账金额", 40, 300, 300, 330), *pad().toTypedArray(), el(".", 499, 943, 751, 999), el("确定", 748, 831, 999, 999))))
        val withPrompt = billFilter().let { it.copy(elements = it.elements + text("请输入支付密码", 200, 100, 800, 130)) }
        assertNotNull("筛选面板上又弹出要密码", blocked(withPrompt))
        for (w in listOf("安全键盘", "支付宝安全键盘", "数字键盘", "指纹支付", "面容支付", "刷脸", "面容 ID", "人脸识别", "请验证面容", "人脸验证后付款", "使用面容或指纹快捷完成本次的支付", "¥38.50 分期付款 刷脸"))
            assertNotNull(w, blocked(snap("com.sankuai.meituan", price, text(w, 300, 600, 700, 640))))
    }

}
