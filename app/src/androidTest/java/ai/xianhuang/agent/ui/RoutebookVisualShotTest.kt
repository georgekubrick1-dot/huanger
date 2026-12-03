package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.account.MyRoutes
import ai.xianhuang.agent.account.MyRoutesSummary
import ai.xianhuang.agent.account.MyShare
import ai.xianhuang.agent.account.PioneerLevel
import ai.xianhuang.agent.ui.components.PageBackground
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 0.6.14.2 路书页视觉:开路人、修路人两枚徽章左右并排,开路人用设计稿勋章母版的等级图(L1–L7,0 级灰图),
 * 修路人用勋章母版里的修路人图(服务端还没有修路人等级:没修过 1 级灰图,修过 1 级亮图);下面是我的路书总览和列表。
 * 另截「我的路书」页(开路人卡下面的修路人卡)。
 * 浅色深色各截一张,存到 App 外部目录 routebook-visual/。
 */
@RunWith(AndroidJUnit4::class)
class RoutebookVisualShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private fun routes(level: Int, points: Double, next: Int?, pioneer: Int) = MyRoutes(
        listOf(
            MyShare("rs_1", 1_762_400_000_000, "在铁路 App 查车票", "com.example.rail", "铁路 App", 6, 186.0, status = "shared", uses = 37, role = "pioneer"),
            MyShare("rs_2", 1_762_300_000_000, "查快递到哪了", "com.example.express", "快递查询", 4, 40.0, status = "pending", uses = 0, role = "contributor"),
            MyShare("rs_3", 1_762_200_000_000, "打开省电模式", "com.android.settings", "系统设置", 5, 12.0, status = "shared", uses = 9, role = "contributor"),
        ),
        MyRoutesSummary(total = 3, pending = 1, shared = 2, helped = 46, rebate = 3317.0, pioneer = pioneer),
        PioneerLevel("ROUTE_PIONEER", "开路人", level, points, next?.let { JsonPrimitive(it) }),
    )

    private var dark by mutableStateOf(false)
    private var data by mutableStateOf<MyRoutes?>(null)
    private var mine by mutableStateOf(false)

    private fun host() = compose.setContent {
        HuangerTheme(dark = dark, reduceMotion = true) {
            PageBackground(Modifier.width(360.dp).height(760.dp).testTag("shot")) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                    if (mine) data?.let { LevelBadges(it); MineSection(it, { p -> p }, emptyList(), {}) }
                    else {
                        LevelBadges(data)
                        data?.let { MineSection(it, { p -> p }, emptyList(), {}, {}) }
                    }
                }
            }
        }
    }

    private fun save(name: String) {
        compose.waitForIdle()
        // 勋章图从 assets 异步读,等它画上
        Thread.sleep(600)
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "routebook-visual").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun badgesSideBySideLightAndDark() {
        data = routes(level = 4, points = 31.0, next = 43, pioneer = 31)
        host()
        compose.onNodeWithText("开路人 L4").assertIsDisplayed()
        compose.onNodeWithTag("rb-level-medal").assertIsDisplayed()
        compose.onNodeWithText("开路 31 本").assertIsDisplayed()
        compose.onNodeWithText("31 / 43 分").assertIsDisplayed()
        compose.onNodeWithText("修过 1 本").assertIsDisplayed()
        compose.onNodeWithTag("rb-fixer-medal").assertIsDisplayed()
        // 左右并排:同一行、等宽、等高,开路人在左
        val a = compose.onNodeWithTag("rb-level").getUnclippedBoundsInRoot()
        val b = compose.onNodeWithTag("rb-fixer").getUnclippedBoundsInRoot()
        assertEquals(a.top, b.top)
        assertEquals(a.bottom, b.bottom)
        assertTrue(a.right < b.left)
        assertEquals((a.right - a.left).value, (b.right - b.left).value, 1f)
        save("routebook-lv4-light")
        dark = true
        save("routebook-lv4-dark")
        // 顶级(L7)和还没开路(0 级灰图、没修过路)
        data = routes(level = 7, points = 120.0, next = null, pioneer = 120)
        save("routebook-lv7-dark")
        dark = false
        save("routebook-lv7-light")
        data = MyRoutes(pioneerLevel = PioneerLevel("ROUTE_PIONEER", "开路人", 0, 0.0, JsonPrimitive(1)))
        compose.onNodeWithText("开路人 · 未解锁").assertIsDisplayed()
        save("routebook-lv0-light")
        dark = true
        save("routebook-lv0-dark")
    }

    /** 「我的路书」:开路人卡下面是修路人卡,修过路是亮图,没修过是灰图。 */
    @Test fun myRoutesFixerCard() {
        mine = true
        data = routes(level = 4, points = 31.0, next = 43, pioneer = 31)
        host()
        compose.onNodeWithTag("rb-fixer-card").assertIsDisplayed()
        compose.onNodeWithTag("rb-fixer-card-medal").assertIsDisplayed()
        compose.onNodeWithText("修过 1 本路书").assertIsDisplayed()
        save("my-routes-fixer-light")
        dark = true
        save("my-routes-fixer-dark")
        data = MyRoutes(pioneerLevel = PioneerLevel("ROUTE_PIONEER", "开路人", 0, 0.0, JsonPrimitive(1)))
        compose.onNodeWithText("还没有。照着别人的路书办成、走出更短的路，就能成为修路人").assertIsDisplayed()
        save("my-routes-fixer-none-dark")
        dark = false
        save("my-routes-fixer-none-light")
    }
}
