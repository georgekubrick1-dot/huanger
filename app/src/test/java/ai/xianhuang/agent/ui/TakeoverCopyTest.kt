package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.uistate.PermissionDialogs
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.i18n.ResFileTexts
import ai.xianhuang.agent.i18n.UiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.Locale

/** 0.6.14 OPPO S7:定位授权框的接管卡片标题被写成「需要你处理:风控验证」。 */
class TakeoverCopyTest {
    @get:Rule val texts = ChineseTexts()

    @Test fun permissionDialogTitleFollowsKind() {
        assertEquals("需要授权位置权限", TakeoverCopy.title("access_blocked", "location"))
        assertEquals("需要授权相机权限", TakeoverCopy.title("other", "camera"))
        assertEquals("需要授权系统权限", TakeoverCopy.title("access_blocked", PermissionDialogs.ANY))
    }

    @Test fun otherTakeoversKeepTheReasonTitle() {
        assertEquals("需要你处理:风控验证", TakeoverCopy.title("access_blocked", null))
        assertEquals("需要你处理:登录", TakeoverCopy.title("login", null))
        assertEquals("需要你处理", TakeoverCopy.title("other", null))
        assertNull(TakeoverCopy.permissionTitle(null))
    }

    @Test fun capsuleUsesPermissionTitle() {
        assertEquals("需要授权位置权限", TakeoverCopy.capsuleNeed("access_blocked", "location") { "风控验证" })
        assertEquals("风控验证", TakeoverCopy.capsuleNeed("access_blocked", null) { "风控验证" })
    }

    /** 每一种权限都有自己的标题(不落到「系统权限」),十种界面语言都写了、互不相同。 */
    @Test fun everyKindHasItsOwnTitleInEveryLanguage() {
        val ids = PermissionDialogs.Kind.entries.map { TakeoverCopy.permissionTitle(it.key)!! }
        assertTrue(R.string.takeover_permission_any !in ids)
        assertEquals(ids.size, ids.toSet().size)
        val folders = listOf("values", "values-zh", "values-b+zh+Hant", "values-ja", "values-ko", "values-ar", "values-es", "values-pt", "values-ru", "values-in")
        for (folder in folders) {
            val t = ResFileTexts(folder, Locale.ROOT)
            val names = (PermissionDialogs.Kind.entries.map { it.key } + "any").map { "takeover_permission_$it" }
            val shown = names.map { n -> t.strings[n] ?: error("$folder 缺 $n") }
            assertEquals(folder, shown.size, shown.toSet().size)
        }
        val previous = UiText.source
        UiText.source = ResFileTexts.english
        try {
            assertEquals("Allow location access", TakeoverCopy.title("access_blocked", "location"))
            assertNotEquals("Needs you: Security check", TakeoverCopy.title("access_blocked", "location"))
        } finally { UiText.source = previous }
    }

    /** 前台模式 App 本来就在主屏:接管卡和通知都不说「已把这个 App 放到主屏」;十种语言都有、和副屏那句不同。 */
    @Test fun foregroundHandOverDoesNotClaimTheAppWasMoved() {
        assertEquals(R.string.takeover_card_handed_over_in_place, TakeoverCopy.cardHandedOverHint(inPlace = true))
        assertEquals(R.string.takeover_card_handed_over_hint, TakeoverCopy.cardHandedOverHint(inPlace = false))
        assertEquals(R.string.takeover_handed_over_in_place, TakeoverCopy.noticeHandedOverHint(inPlace = true))
        assertEquals(R.string.takeover_handed_over_hint, TakeoverCopy.noticeHandedOverHint(inPlace = false))
        val folders = listOf("values", "values-zh", "values-b+zh+Hant", "values-ja", "values-ko", "values-ar", "values-es", "values-pt", "values-ru", "values-in")
        for (folder in folders) {
            val t = ResFileTexts(folder, Locale.ROOT).strings
            for ((inPlace, moved) in listOf("takeover_card_handed_over_in_place" to "takeover_card_handed_over_hint", "takeover_handed_over_in_place" to "takeover_handed_over_hint")) {
                val a = t[inPlace] ?: error("$folder 缺 $inPlace")
                val b = t[moved] ?: error("$folder 缺 $moved")
                assertNotEquals("$folder $inPlace", b, a)
            }
        }
        val zh = ResFileTexts("values-zh", Locale.ROOT).strings
        assertEquals("你来操作吧，好了点「已完成，交回」。", zh["takeover_card_handed_over_in_place"])
        assertTrue(zh["takeover_card_handed_over_in_place"]!!.contains("主屏").not())
        assertTrue(zh["takeover_handed_over_in_place"]!!.startsWith("你来操作吧"))
    }

    /** 网页接管:卡片和通知说「网页已放到主屏」,不说「这个 App」;十种语言都有,和挪 App 那句不同。 */
    @Test fun webHandOverSaysItIsAWebPage() {
        assertEquals(R.string.takeover_card_handed_over_web, TakeoverCopy.cardHandedOverHint(inPlace = false, web = true))
        assertEquals(R.string.takeover_card_handed_over_web, TakeoverCopy.cardHandedOverHint(inPlace = true, web = true))
        assertEquals(R.string.takeover_handed_over_web, TakeoverCopy.noticeHandedOverHint(inPlace = false, web = true))
        val folders = listOf("values", "values-zh", "values-b+zh+Hant", "values-ja", "values-ko", "values-ar", "values-es", "values-pt", "values-ru", "values-in")
        for (folder in folders) {
            val t = ResFileTexts(folder, Locale.ROOT).strings
            for ((web, moved) in listOf("takeover_card_handed_over_web" to "takeover_card_handed_over_hint", "takeover_handed_over_web" to "takeover_handed_over_hint")) {
                val a = t[web] ?: error("$folder 缺 $web")
                assertNotEquals("$folder $web", t[moved], a)
            }
        }
        val zh = ResFileTexts("values-zh", Locale.ROOT).strings
        assertEquals("网页已放到主屏，你来操作吧，好了点「已完成，交回」。", zh["takeover_card_handed_over_web"])
        assertTrue(zh["takeover_handed_over_web"]!!.contains("App").not())
    }

    /** 0.7.1 待修清单第 4 节(r5 t4-pay-card):付款接管按钮是「已付款」,卡片和通知的提示语也说「已付款」;十种语言都和按钮同名。 */
    @Test fun paymentHandOverHintNamesThePaidButton() {
        assertEquals(R.string.takeover_card_handed_over_hint_paid, TakeoverCopy.cardHandedOverHint(inPlace = false, paid = true))
        assertEquals(R.string.takeover_card_handed_over_in_place_paid, TakeoverCopy.cardHandedOverHint(inPlace = true, paid = true))
        assertEquals(R.string.takeover_card_handed_over_web_paid, TakeoverCopy.cardHandedOverHint(inPlace = true, web = true, paid = true))
        assertEquals(R.string.takeover_handed_over_hint_paid, TakeoverCopy.noticeHandedOverHint(inPlace = false, paid = true))
        assertEquals(R.string.takeover_handed_over_in_place_paid, TakeoverCopy.noticeHandedOverHint(inPlace = true, paid = true))
        assertEquals(R.string.takeover_handed_over_web_paid, TakeoverCopy.noticeHandedOverHint(inPlace = false, web = true, paid = true))
        val folders = listOf("values", "values-zh", "values-b+zh+Hant", "values-ja", "values-ko", "values-ar", "values-es", "values-pt", "values-ru", "values-in")
        for (folder in folders) {
            val t = ResFileTexts(folder, Locale.ROOT).strings
            val paid = t["takeover_card_paid"] ?: error("$folder 缺 takeover_card_paid")
            for ((key, back) in listOf("takeover_card_handed_over_hint" to "takeover_card_hand_back", "takeover_card_handed_over_in_place" to "takeover_card_hand_back",
                "takeover_card_handed_over_web" to "takeover_card_hand_back", "takeover_handed_over_hint" to "action_hand_back",
                "takeover_handed_over_in_place" to "action_hand_back", "takeover_handed_over_web" to "action_hand_back")) {
                val s = t[key + "_paid"] ?: error("$folder 缺 ${key}_paid")
                assertTrue("$folder ${key}_paid: $s", s.contains(paid))
                assertTrue("$folder ${key}_paid: $s", !s.contains(t[back]!!.let { "「$it」" }) && !s.contains("“${t[back]}”") && !s.contains("«${t[back]}»"))
            }
        }
        val zh = ResFileTexts("values-zh", Locale.ROOT).strings
        assertEquals("已把这个 App 放到主屏。处理完点「已付款」。", zh["takeover_card_handed_over_hint_paid"])
        assertEquals("很多付款页面本身禁止截屏,付完点「已付款」即可。", zh["takeover_payment_secure_note"])
    }
}
