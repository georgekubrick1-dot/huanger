package ai.xianhuang.agent.cap.phone.setup

import ai.xianhuang.agent.cap.phone.setup.AccessibilityPage.Target
import ai.xianhuang.agent.ui.firstThatStarts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 小米 HyperOS 反馈:引导页跳到无障碍后找不到闲晃。先直达闲晃的开关页,打不开再退回无障碍设置。 */
class AccessibilityPageTest {
    private val me = "xianhuang.mobile.dev/ai.xianhuang.agent.a11y.HuangerAccessibilityService"
    private val details = "android.settings.ACCESSIBILITY_DETAILS_SETTINGS"
    private val list = "android.settings.ACCESSIBILITY_SETTINGS"

    @Test fun android11AndUpTriesOurOwnSwitchFirst() {
        assertEquals(
            listOf(Target(details, component = me), Target(list, highlight = "user_installed_services_category"), Target(list)),
            AccessibilityPage.targets(30, me),
        )
    }

    @Test fun android10HasNoDetailsPage() {
        assertEquals(
            listOf(Target(list, highlight = "user_installed_services_category"), Target(list)),
            AccessibilityPage.targets(29, me),
        )
    }

    @Test fun detailsPageRefusedFallsBackToHighlightedList() {
        // 原版设置的详情页要系统权限,普通 App 打开会抛 SecurityException(openFirst 记为没打开)
        val tried = mutableListOf<Target>()
        val opened = firstThatStarts(AccessibilityPage.targets(35, me)) { t -> tried += t; t.action != details }
        assertTrue(opened)
        assertEquals(listOf(details, list), tried.map { it.action })
        assertEquals("user_installed_services_category", tried.last().highlight)
    }

    @Test fun detailsPageOpensStopsThere() {
        val tried = mutableListOf<Target>()
        firstThatStarts(AccessibilityPage.targets(35, me)) { t -> tried += t; true }
        assertEquals(listOf(Target(details, component = me)), tried)
    }

    @Test fun nothingOpensReportsFalse() {
        assertFalse(firstThatStarts(AccessibilityPage.targets(35, me)) { false })
    }

    @Test fun xiaomiOpensPermissionEditorFirstThenAppInfo() {
        val t = AppPermissionPage.targets(xiaomi = true, ourPackage = "xianhuang.mobile.dev")
        assertEquals(listOf("miui.intent.action.APP_PERM_EDITOR", "android.settings.APPLICATION_DETAILS_SETTINGS"), t.map { it.action })
        assertEquals("com.miui.securitycenter", t[0].pkg)
        assertEquals("xianhuang.mobile.dev", t[0].extraPackage)
        assertEquals("package:xianhuang.mobile.dev", t[1].data)
    }

    @Test fun otherPhonesOnlyOpenAppInfo() {
        assertEquals(listOf("android.settings.APPLICATION_DETAILS_SETTINGS"),
            AppPermissionPage.targets(xiaomi = false, ourPackage = "xianhuang.mobile").map { it.action })
    }
}
