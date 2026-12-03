package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.ResFileTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** 0.6.14 OPPO A3x:登录页没勾协议点登录,页面上什么提示都没有。 */
class LoginAgreementTest {
    @Test fun notAgreedBlocksWithTip() {
        assertEquals(R.string.login_agree_first, LoginAgreement.blockTip(agreed = false))
        assertNull(LoginAgreement.blockTip(agreed = true))
    }

    /** 抖动从 0 出发、回到 0,时间递增,左右都抖到,幅度不超过 12dp。 */
    @Test fun shakeGoesBothWaysAndSettles() {
        val k = LoginAgreement.shakeKeyframes()
        assertEquals(0 to 0f, k.first())
        assertEquals(LoginAgreement.SHAKE_MS to 0f, k.last())
        assertTrue(k.zipWithNext().all { (a, b) -> a.first < b.first })
        assertTrue(k.any { it.second < 0f } && k.any { it.second > 0f })
        assertTrue(k.all { kotlin.math.abs(it.second) <= 12f })
    }

    /** 十种界面语言都有这句,互不相同(没把英文原样抄过去)。 */
    @Test fun tipInEveryLanguage() {
        val folders = listOf("values", "values-zh", "values-b+zh+Hant", "values-ja", "values-ko", "values-ar", "values-es", "values-pt", "values-ru", "values-in")
        val shown = folders.map { f -> ResFileTexts(f, Locale.ROOT).strings["login_agree_first"] ?: error("$f 缺 login_agree_first") }
        assertEquals(folders.size, shown.toSet().size)
        assertEquals("请先阅读并同意用户协议和隐私政策", ResFileTexts.chinese.string(R.string.login_agree_first, emptyArray()))
    }
}
