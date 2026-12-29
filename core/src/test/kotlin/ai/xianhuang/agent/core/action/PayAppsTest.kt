package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.TypingFallback
import ai.xianhuang.agent.core.uistate.UiElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.7.3.7 G1:支付 App 名单收成一处([PayApps]),各处口径和收之前一样。 */
class PayAppsTest {
    @Test fun listsKeepTheirOldMeaning() {
        // 收银台:支付宝、微信、云闪付、银行、钱包
        for (p in listOf("com.eg.android.AlipayGphone", "com.tencent.mm", "com.unionpay", "cmb.pb", "com.icbc", "com.huawei.wallet")) assertTrue(p, PayApps.cashier(p))
        assertFalse(PayApps.cashier("com.taobao.taobao"))
        assertFalse(PayApps.cashier(null))
        // 包名带 bank 的只在「收银台或银行」那一口径里算
        assertFalse(PayApps.cashier("com.example.mybank"))
        assertTrue(PayApps.cashierOrBank("com.example.mybank"))
        // 密码键盘页读不到字的那几家:没有微信
        assertTrue(PayApps.keypad("com.eg.android.AlipayGphone"))
        assertFalse(PayApps.keypad("com.tencent.mm"))
        assertTrue(PayApps.KEYPAD.all { it in PayApps.CASHIER })
    }

    private fun shot(pkg: String, protected: Boolean = false, vararg names: String) = ScreenSnapshot("s", pkg,
        names.mapIndexed { i, n -> UiElement("@e$i", "text", n, 500, 300 + i * 100, listOf(20, 100 + i * 40, 980, 130 + i * 40), null, false, false, false) },
        1080, 2400, protected = protected)

    @Test fun keypadAppsStillCountAsPaymentContextWithoutWords() {
        // 支付宝里读不到字的受保护页:交本人;微信聊天页受保护也不按付款验证页认(和收之前一样)
        assertNotNull(PaymentAuth.detect(shot("com.eg.android.AlipayGphone", true, "")))
        assertNull(PaymentAuth.detect(shot("com.tencent.mm", true, "")))
        // 剪贴板:招行受保护页不贴;微信受保护页(没有付款字样)照旧可以贴
        assertEquals("payment_page", TypingFallback.clipboardBlockedReason(screen = shot("cmb.pb", true, ""), packageName = "cmb.pb"))
        assertNull(TypingFallback.clipboardBlockedReason(screen = shot("com.tencent.mm", true, "张三"), packageName = "com.tencent.mm"))
    }
}
