package ai.xianhuang.agent.core.action

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneFillGuardTest {
    @Test fun wholeTextPhoneIsRecognisedWithCountryCodeAndSeparators() {
        assertEquals("18512345678", PhoneFillGuard.typedPhone("18512345678"))
        assertEquals("18512345678", PhoneFillGuard.typedPhone(" +86 185-1234-5678 "))
        assertEquals("18512345678", PhoneFillGuard.typedPhone("8618512345678"))
        assertNull(PhoneFillGuard.typedPhone("打 18512345678 找我"))
        assertNull(PhoneFillGuard.typedPhone("12345678901"))
        assertNull(PhoneFillGuard.typedPhone("185123456789"))
        assertNull(PhoneFillGuard.typedPhone("周末去哪玩"))
    }

    /** B1:号码只在应用名里见过,用户没说过,不能填。 */
    @Test fun phoneTheUserNeverGaveIsUnvouched() {
        assertEquals("18512345678", PhoneFillGuard.unvouched("18512345678", listOf("帮我在淘宝上看看这件衣服多少钱")))
        assertEquals("18512345678", PhoneFillGuard.unvouched("185 1234 5678", emptyList()))
        assertEquals("18512345678", PhoneFillGuard.unvouched("18512345678", listOf("用 18512345679 登录")))
    }

    @Test fun phoneFromUserWordsOrPickedOptionIsAllowed() {
        assertNull(PhoneFillGuard.unvouched("18512345678", listOf("用 185 1234 5678 登录淘宝")))
        assertNull(PhoneFillGuard.unvouched("+8618512345678", listOf("别的话", "用 185-1234-5678 登录")))
        assertNull(PhoneFillGuard.unvouched("搜一下连衣裙", emptyList()))
    }

    @Test fun longDigitRunsInAppLabelsAreMasked() {
        assertEquals("185******78短信转发", PhoneFillGuard.maskLabel("18512345678短信转发"))
        assertEquals("12306", PhoneFillGuard.maskLabel("12306"))
        assertEquals("淘宝", PhoneFillGuard.maskLabel("淘宝"))
    }
}
