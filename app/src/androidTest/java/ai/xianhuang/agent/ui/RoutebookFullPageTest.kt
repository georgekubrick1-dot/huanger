package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.account.*
import ai.xianhuang.agent.routebook.*
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals
import java.io.File

/** 完整生产页面的离线集成测试；仅androidTest提供数据，不增加App入口或网络请求。 */
class RoutebookFullPageTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    @Test fun fullMineLightDarkAndRecordCallback() {
        var dark by mutableStateOf(false)
        var recorded = 0
        val data = MyRoutes(
            listOf(MyShare("fixture-route", 1762400000000, "查车票（测试数据）", "example.rail", "铁路 App", 6, 186.0, status = "shared", uses = 37, role = "pioneer")),
            MyRoutesSummary(total = 1, shared = 1, helped = 37, rebate = 186.0),
            PioneerLevel(code = "ROUTE_PIONEER", name = "开路人", level = 1, points = 1.0),
        )
        val backend = object : RoutebookBackend {
            override suspend fun mine() = data
            override suspend fun plaza(packageName: String?, query: String?, sort: PlazaSort, cursor: String?, brand: String?) = PlazaPage()
            override suspend fun share(body: JsonObject): ShareResult = error("unexpected write")
            override suspend fun shareMine(shareId: String): MyShare? = error("unexpected write")
            override suspend fun withdraw(shareId: String): Int = error("unexpected write")
            override suspend fun plazaDetail(id: String): PlazaDetail = error("unexpected detail")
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
                RoutebookScreen(mine, plaza, { "铁路 App" }, {}, {}, onRecord = { recorded++ })
            }
        }
        compose.waitUntil(5000) { compose.onAllNodesWithTag("rb-overview").fetchSemanticsNodes().isNotEmpty() }
        for (mode in listOf(false, true)) {
            compose.runOnIdle { dark = mode }
            compose.waitForIdle()
            compose.onNodeWithTag("rb-record").assertIsDisplayed()
            compose.onNodeWithTag("rb-tab-mine").assertIsDisplayed().assertIsSelected()
            compose.onNodeWithTag("rb-tab-plaza").assertIsDisplayed()
            compose.onNodeWithTag("rb-overview").assertIsDisplayed()
            val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
            val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "routebook-full-fixture").apply { mkdirs() }
            File(dir, "myroutebooks-${if (mode) "dark" else "light"}-fixture.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        compose.onNodeWithTag("rb-record").performClick()
        compose.runOnIdle { assertEquals(1, recorded) }
    }
}
