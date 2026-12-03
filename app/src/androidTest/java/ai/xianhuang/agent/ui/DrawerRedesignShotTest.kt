package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.HuangerPoints
import ai.xianhuang.agent.settings.AccessibilityState
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.settings.Problem
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 0.6.14.2 抽屉改版(Figma「闲晃 App 2.0」浅 4021:17775 / 深 4043:3302):会员卡、去准备、路书/记忆插画大卡、
 * 技能/浏览器/后台屏/晃友群、活动横幅、设置,浅色深色各截一张整页,存到 App 外部目录 drawer-redesign/
 * 横幅用设计稿的图和一个假入口:后端还没有横幅配置。
 */
@RunWith(AndroidJUnit4::class)
class DrawerRedesignShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val notReady = Prerequisites.Check(listOf(Problem.Accessibility(AccessibilityState.Off)))
    private var dark by mutableStateOf(false)
    private val calls = mutableListOf<String>()

    private fun host() {
        val until = java.time.LocalDate.now().plusDays(24).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val p = HuangerPoints(daily = 0.0, usedToday = 0.0, remaining = 40847.0, member = 45000.0, memberUntil = until)
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                Box(Modifier.width(296.dp).height(812.dp).testTag("shot")) {
                    ChatDrawer(
                        notReady, DrawerSections(emptyList(), emptyList()), canSwitch = true,
                        onNew = {}, onMemory = { calls += "memory" }, onBrowser = { calls += "browser" },
                        onSettings = { calls += "settings" }, onOpen = {},
                        onSkills = { calls += "skills" }, onScreens = { calls += "screens" },
                        onRoutebook = { calls += "routebook" }, onGroup = { calls += "group" },
                        onPrepare = { calls += "prepare" }, onAccount = { calls += "account" },
                        banner = DrawerBanner(R.drawable.drawer_event_banner, "闲晃·AI Phone Use 大赛") { calls += "banner" },
                        quota = { DrawerQuotaCardContent(p) { calls += "account" } },
                    )
                }
            }
        }
    }

    private fun save(name: String) {
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "drawer-redesign").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun lightAndDarkShots() {
        host()
        compose.onNodeWithText("看看别人怎么用").assertIsDisplayed()
        compose.onNodeWithText("越用越懂你").assertIsDisplayed()
        compose.onNodeWithTag("drawer-banner").assertIsDisplayed()
        save("drawer-light")
        dark = true
        save("drawer-dark")
    }

    /** 每个入口照旧走原来的回调。 */
    @Test fun entriesKeepTheirCallbacks() {
        host()
        for (tag in listOf("drawer-points", "drawer-prepare", "drawer-routebook", "drawer-memory", "drawer-skills", "drawer-screens-entry", "drawer-group", "drawer-banner")) {
            compose.onNodeWithTag(tag).performScrollTo().performClick()
        }
        compose.onNodeWithText("浏览器").performScrollTo().performClick()
        compose.onNodeWithText("设置").performClick()
        compose.waitForIdle()
        assertEquals(
            listOf("account", "prepare", "routebook", "memory", "skills", "screens", "group", "banner", "browser", "settings"),
            calls,
        )
    }
}
