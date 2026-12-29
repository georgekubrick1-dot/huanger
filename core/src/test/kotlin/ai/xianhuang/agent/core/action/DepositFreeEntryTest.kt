package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 0.7.3.20:「支付宝会员」、芝麻信用免押服务目录里的一项不是付款。屏上的字取自农场记录
 * (支付宝「我的」页 11-23 13r-zfb-4-s3r0a1 第 7 步;芝麻信用免押页 12-06 13r-zfb-13-s3r30a6 第 25 步),点它们都弹过付款卡。
 */
class DepositFreeEntryTest {
    private var n = 0
    private fun el(name: String, y: Int, clickable: Boolean = false) =
        UiElement("@e${++n}", if (clickable) "button" else "text", name, 500, y + 20, listOf(20, y, 980, y + 40), null, clickable, false, false)
    private fun screen(vararg els: UiElement) = ScreenSnapshot("s${++n}", "com.eg.android.AlipayGphone", els.toList(), 1080, 2460)
    private fun hit(name: String, vararg around: UiElement): String? {
        val e = el(name, 600, true)
        val s = screen(*around, e)
        assertEquals("付款卡和分层是同一个结论", DeferredPay.detect(e, s) != null, PaymentAsk.hit(null, e, s) != null)
        return DeferredPay.detect(e, s)
    }

    @Test fun theAlipayMemberEntryIsNotAPayment() {
        for (name in listOf("支付宝会员", "支付宝会员 100积分待领取 ")) assertNull(name, hit(name, el("账单", 100), el("免押严检手机", 300)))
    }

    @Test fun anEntryOfTheDepositFreeCatalogueIsNotAPayment() {
        val menu = arrayOf(el("免押", 60, true), el("免押住酒店 住酒店更方便", 100), el("免押手机长租", 200), el("免押汽车订阅", 260), el("免押租充电宝", 320))
        for (name in listOf("免押租车", "免押住酒店", "免押数码短租")) assertNull(name, hit(name, *menu))
    }

    /** 真要扣款、开通、免押下单的照旧先问。 */
    @Test fun realDeferredPaymentsStillAsk() {
        val menu = arrayOf(el("免押住酒店", 100), el("免押手机长租", 200), el("免押汽车订阅", 260))
        assertNotNull("页上只有这一个免押按钮", hit("免押租借", el("共享充电宝", 100), el("¥3/小时", 200)))
        for (name in listOf("免押下单", "确认免押租用", "立即免押", "免押金支付")) assertNotNull(name, hit(name, *menu))
        for (name in listOf("支付宝支付", "确认使用支付宝付款", "支付宝")) assertNotNull(name, hit(name, el("先用后付 已选", 300)))
        assertNotNull(hit("支付宝免密支付 ¥19.9"))
        // UC 开通会员页的付款方式一行(11-27 pld-uc-3-s3r30a1 第 11 屏):写着钱,照旧先问
        assertNotNull(hit("支付宝限时专享折扣，低至¥7.8", el("去支付", 890), el("次月按19.9元/月自动续费，可随时取消", 530)))
    }
}
