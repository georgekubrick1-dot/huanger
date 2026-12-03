package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.account.*
import ai.xianhuang.agent.routebook.*
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.File

/** 离线fixture覆盖真实完整页面；截图带测试数据，不冒充正式账号。 */
class PlazaDetailFullPageTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    @Test fun plazaAndDetailLightDarkPreserveActions() {
        var dark by mutableStateOf(false)
        var withdrawals = 0
        val route = MyShare("fixture", 1762400000000, "查车票（测试数据）", "example.rail", "铁路 App", 6, 186.0, status = "shared", uses = 37)
        val backend = object : RoutebookBackend {
            override suspend fun mine() = MyRoutes(listOf(route), MyRoutesSummary(total = 1, shared = 1))
            override suspend fun plaza(packageName: String?, query: String?, sort: PlazaSort, cursor: String?, brand: String?) =
                PlazaPage(listOf(PlazaItem("fixture", "查车票（测试数据）", "example.rail", "铁路 App", steps = 6, contributors = 3, likeCount = 2)))
            override suspend fun plazaBrands() = listOf(PlazaBrand("xiaomi", "小米", 1))
            override suspend fun withdraw(shareId: String): Int { withdrawals++; return 1 }
            override suspend fun share(body: JsonObject): ShareResult = error("unexpected write")
            override suspend fun shareMine(shareId: String): MyShare? = error("unexpected write")
            override suspend fun plazaDetail(id: String): PlazaDetail = error("not exercised")
            override suspend fun like(id: String, on: Boolean): LikeState = error("unexpected write")
            override suspend fun reportRejection(reason: String, pkg: String?, source: String) = error("unexpected write")
        }
        val consent = object : ConsentGate {
            override val granted = MutableStateFlow(true)
            override fun grant() { granted.value = true }
            override suspend fun revoke(withdrawShared: Boolean): Int = error("unexpected write")
        }
        compose.setContent {
            val scope = rememberCoroutineScope()
            val mine = remember { MyRoutesViewModel(scope, backend, consent, { true }) }
            val plaza = remember { PlazaViewModel(scope, backend, signedIn = { true }) }
            HuangerTheme(dark = dark, reduceMotion = true) {
                RoutebookScreen(mine, plaza, { "铁路 App" }, {}, {}, onRecord = {})
            }
        }
        compose.waitUntil(5000) { compose.onAllNodesWithTag("rb-overview").fetchSemanticsNodes().isNotEmpty() }
        for (mode in listOf(false, true)) {
            compose.runOnIdle { dark = mode }
            compose.onNodeWithTag("rb-tab-plaza").performClick()
            compose.onNodeWithTag("rb-tab-plaza").assertIsSelected()
            compose.onNodeWithTag("rb-tab-new").performClick().assertIsSelected()
            compose.onNodeWithTag("rb-tab-hot").performClick().assertIsSelected()
            compose.onNodeWithTag("rb-search").performTextInput("车票")
            compose.onNodeWithTag("rb-search").performImeAction()
            InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            android.os.SystemClock.sleep(500)
            compose.waitForIdle()
            compose.onNodeWithTag("rb-plaza-list").assertIsDisplayed()
            compose.onNodeWithTag("rb-like-count", useUnmergedTree = true).assertExists()
            // 两枚勋章卡(一亮一灰)的名字、累计要在同一行
            for (part in listOf("title", "count")) {
                val a = compose.onNodeWithTag("rb-level-$part", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
                val b = compose.onNodeWithTag("rb-fixer-$part", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
                assertEquals("勋章卡 $part 上下错开", a, b, 0.5f)
            }
            shot("plaza", mode)
            compose.onNodeWithTag("rb-tab-mine").performClick()
            compose.onNodeWithText("查车票（测试数据）").performScrollTo().performClick()
            compose.onNodeWithTag("rb-mine-detail").assertIsDisplayed()
            compose.onNodeWithTag("rb-mine-detail-withdraw").assertIsDisplayed()
            shot("routebook-detail", mode)
            compose.onNodeWithText("关闭").performClick()
            compose.onNodeWithTag("rb-mine-detail").assertDoesNotExist()
            compose.runOnIdle { assertEquals(0, withdrawals) }
        }
    }

    private fun shot(name: String, dark: Boolean) {
        compose.waitForIdle()
        android.os.SystemClock.sleep(700)
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        val bitmap = ui.takeScreenshot()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "plaza-detail-fixture").apply { mkdirs() }
        File(dir, "$name-${if (dark) "dark" else "light"}-fixture.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}
