package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.core.safety.SafetyMoments
import ai.xianhuang.agent.safety.SafetyCenter
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 0.7.0.1「更放心」:安全中心(含侧栏入口)、安全时刻、安全小结、无障碍首次说明,360dp 宽浅深色各一张,
 * 存到外部文件目录 safety-feel/。顺带检查:
 * 侧栏「安全中心」点得到;关着的项目有「去开启」;没数据不出证据;安全时刻最多两条;没发生过什么不出小结。
 */
@RunWith(AndroidJUnit4::class)
class SafetyFeelShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val width = 360.dp
    private var dark by mutableStateOf(false)
    private var body by mutableStateOf<(@Composable () -> Unit)?>(null)
    private var hosted = false

    private fun show(h: androidx.compose.ui.unit.Dp?, content: @Composable () -> Unit) {
        body = content
        if (!hosted) {
            hosted = true
            compose.setContent {
                HuangerTheme(dark = dark, reduceMotion = true) {
                    val m = Modifier.width(width).let { if (shotHeight != null) it.height(shotHeight!!) else it }
                    Box(m.background(HuangerTheme.colors.bg).testTag("shot")) { body?.invoke() }
                }
            }
        }
        shotHeight = h
        compose.waitForIdle()
    }
    private var shotHeight by mutableStateOf<androidx.compose.ui.unit.Dp?>(null)

    private fun save(name: String) {
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "safety-feel").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun bothThemes(name: String, check: () -> Unit = {}) {
        for (d in listOf(false, true)) {
            compose.runOnIdle { dark = d }
            compose.waitForIdle()
            check()
            save("$name-${if (d) "dark" else "light"}")
        }
    }

    @Test fun drawerEntry() {
        var opened = 0
        show(740.dp) {
            ChatDrawer(Prerequisites.Check(emptyList()), DrawerSections(emptyList(), emptyList()), canSwitch = true,
                onNew = {}, onMemory = {}, onBrowser = {}, onSettings = {}, onOpen = {}, onSafety = { opened++ }, eventBanner = null)
        }
        bothThemes("01-drawer-entry") { compose.onNodeWithTag("drawer-safety").assertIsDisplayed() }
        compose.onNodeWithTag("drawer-safety").performClick()
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test fun centerAllOnWithEvidence() {
        val facts = SafetyCenter.Facts(e2eReady = true, vaultCount = 2, runCount = 37, payments30d = 3, irreversible30d = 1)
        show(740.dp) { SafetyCenterScreen(facts, onBack = {}, onFix = {}) }
        bothThemes("02-center-all-on") { assertEquals(true, compose.onAllNodesWithTag("safety-evidence").fetchSemanticsNodes().isNotEmpty()) }
    }

    @Test fun centerSomeOffNoData() {
        val facts = SafetyCenter.Facts(placeOrder = false, advanceToPay = false, foregroundPhone = true, e2eReady = false)
        show(740.dp) { SafetyCenterScreen(facts, onBack = {}, onFix = {}) }
        bothThemes("03-center-some-off") {
            compose.onNodeWithTag("safety-switch-PlaceOrder").assertIsDisplayed()
            compose.onNodeWithTag("safety-switch-Isolation").assertIsDisplayed()
            compose.onNodeWithTag("safety-fix-E2e").assertIsDisplayed()
            assertEquals(0, compose.onAllNodesWithTag("safety-evidence").fetchSemanticsNodes().size)
        }
    }

    @Test fun momentsAndSummary() {
        val notes = listOf(SafetyMoments.Kind.Payment, SafetyMoments.Kind.Irreversible, SafetyMoments.Kind.Claim).map { it.wire }
        show(null) {
            Column(Modifier.padding(16.dp)) {
                UserBubble("帮我点一杯生椰拿铁，再领一下今天的券", null)
                // 和对话页一样最多两条
                notes.take(SafetyMoments.MAX_NOTES).mapNotNull(SafetyCopy::note).forEach { SafetyLine(it, Modifier.testTag("safety-moment")) }
            }
        }
        bothThemes("04-moments") { assertEquals(SafetyMoments.MAX_NOTES, compose.onAllNodesWithTag("safety-moment").fetchSemanticsNodes().size) }

        val summary = SafetyCopy.summary(mapOf("payment" to 1, "claim" to 2))!!
        show(null) {
            Column(Modifier.padding(16.dp)) {
                UserBubble("帮我点一杯生椰拿铁，再领一下今天的券", null)
                FinishedReply("拿铁已经下单到付款这一步，付款请你自己确认。领券页的副屏加速按钮我没点。", "r1")
                SafetyLine(summary, Modifier.testTag("safety-summary"))
            }
        }
        bothThemes("05-summary") { compose.onNodeWithTag("safety-summary").assertIsDisplayed() }
        assertEquals(null, SafetyCopy.summary(emptyMap()))
    }

    @Test fun accessibilityGuide() {
        show(null) { Column(Modifier.padding(16.dp)) { A11ySafetyGuide() } }
        bothThemes("06-a11y-guide") { compose.onNodeWithTag("a11y-safety-guide").assertIsDisplayed() }
    }
}
