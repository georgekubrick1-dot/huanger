package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.account.MyRoutes
import ai.xianhuang.agent.account.MyRoutesSummary
import ai.xianhuang.agent.account.MyShare
import ai.xianhuang.agent.account.PioneerLevel
import ai.xianhuang.agent.rn.BadgeFixtureHost
import ai.xianhuang.agent.rn.RnPage
import ai.xianhuang.agent.ui.biz.MedalArt
import ai.xianhuang.agent.ui.components.PageBackground
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 0.6.16 路书页两枚徽章能点进这一枚的勋章详情:
 * 1. 路书页(`LevelBadges`)开路人点了给 `ROUTE_PIONEER`、修路人给 `ROUTE_FIXER`;是按钮、有读屏说法、点按区域不小于 44dp;
 *    我的路书还没取到时两枚都不可点。浅色深色各截一张。
 * 2. 用 APK 里的 RN bundle 真画勋章详情(`XhBadge`,属性 code 就是上面点出来的那个),数据走测试桥(不连网、不登录),
 *    浅色深色各截一张。截图存到 App 外部目录 routebook-badge/。
 * 每个方法要一个新进程(RN 测试桥只能装一次):`-e class ...#方法名` 分开跑。
 */
@RunWith(AndroidJUnit4::class)
class RoutebookBadgeLinkShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var fixture: AutoCloseable? = null

    private var dark by mutableStateOf(false)
    private var data by mutableStateOf<MyRoutes?>(null)
    private val opened = mutableListOf<String>()

    private val routes = MyRoutes(
        listOf(
            MyShare("rs_1", 1_762_400_000_000, "在铁路 App 查车票", "com.example.rail", "铁路 App", 6, 186.0, status = "shared", uses = 37, role = "pioneer"),
            MyShare("rs_2", 1_762_300_000_000, "查快递到哪了", "com.example.express", "快递查询", 4, 40.0, status = "pending", uses = 0, role = "contributor"),
            MyShare("rs_3", 1_762_200_000_000, "打开省电模式", "com.android.settings", "系统设置", 5, 12.0, status = "shared", uses = 9, role = "contributor"),
        ),
        MyRoutesSummary(total = 3, pending = 1, shared = 2, helped = 46, rebate = 3317.0, pioneer = 31),
        PioneerLevel("ROUTE_PIONEER", "开路人", 4, 31.0, JsonPrimitive(43)),
    )

    @After fun cleanup() {
        compose.runOnUiThread { compose.activity.setContentView(android.widget.FrameLayout(compose.activity)) }
        compose.waitForIdle()
        fixture?.close()
    }

    @Test fun routebookBadgesOpenTheirOwnDetail() {
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                PageBackground(Modifier.width(360.dp).height(330.dp).testTag("shot")) {
                    Column(Modifier.padding(16.dp)) { LevelBadges(data, onBadge = { opened += it }) }
                }
            }
        }
        // 还没取到我的路书:两枚都不可点,也不崩
        compose.onNodeWithTag("rb-level").assertHasNoClickAction()
        compose.onNodeWithTag("rb-fixer").assertHasNoClickAction()
        compose.onNodeWithTag("rb-badge-open-ROUTE_PIONEER").assertDoesNotExistCompat()
        data = routes
        compose.waitForIdle()
        for ((code, label) in listOf(MedalArt.ROUTE_PIONEER to "开路人 L4 · 开路 31 本，查看勋章详情", MedalArt.ROUTE_FIXER to "修路人 · 修过 1 本，查看勋章详情")) {
            val node = compose.onNodeWithTag("rb-badge-open-$code")
            node.assertHasClickAction()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(label)))
                .assert(SemanticsMatcher("点击说法") { (if (SemanticsActions.OnClick in it.config) it.config[SemanticsActions.OnClick].label else null) == "查看勋章详情" })
            val b = node.getUnclippedBoundsInRoot()
            assertTrue("点按区域至少 44dp:$b", (b.right - b.left).value >= 44f && (b.bottom - b.top).value >= 44f)
            node.performClick()
        }
        assertEquals(listOf(MedalArt.ROUTE_PIONEER, MedalArt.ROUTE_FIXER), opened)
        save("routebook-badges-light")
        dark = true
        save("routebook-badges-dark")
    }

    @Test fun pioneerDetailLightAndDark() = detail(MedalArt.ROUTE_PIONEER, "累计 31 / 43 本路书")

    @Test fun fixerDetailLightAndDark() = detail(MedalArt.ROUTE_FIXER, "累计 2 / 5 本路书")

    private fun detail(code: String, expect: String) {
        fixture = BadgeFixtureHost.install(compose.activity.application)
        compose.setContent {
            HuangerTheme(dark = dark) {
                Box(Modifier.fillMaxSize().testTag("shot")) { RnPage("XhBadge", mapOf("code" to code), onBack = {}) }
            }
        }
        waitText(expect)
        assertTrue(BadgeFixtureHost.calls.toString(), "http:GET:/v1/membership/me" in BadgeFixtureHost.calls)
        save("badge-${code.lowercase()}-light", 1500)
        compose.runOnIdle { dark = true }
        save("badge-${code.lowercase()}-dark", 1500)
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertDoesNotExistCompat() = assertDoesNotExist()

    private fun waitText(text: String) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        compose.waitUntil(30_000) {
            fun has(node: android.view.accessibility.AccessibilityNodeInfo?): Boolean {
                if (node == null) return false
                if (node.text?.contains(text) == true || node.contentDescription?.contains(text) == true) return true
                return (0 until node.childCount).any { has(node.getChild(it)) }
            }
            has(automation.rootInActiveWindow)
        }
    }

    private fun save(name: String, settleMs: Long = 600) {
        compose.waitForIdle()
        // 勋章图从 assets 异步读、RN 在自己的线程上画:等它画上
        Thread.sleep(settleMs)
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "routebook-badge").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
