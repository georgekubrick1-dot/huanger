package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.account.MyLushu
import ai.xianhuang.agent.account.MyLushuSummary
import ai.xianhuang.agent.account.MyShare
import ai.xianhuang.agent.account.PioneerLevel
import ai.xianhuang.agent.ui.biz.TrackInfo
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
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 路书页视觉:顶上只有开路人一枚勋章(0.7.2.12 起去掉修路人),用设计稿勋章母版的等级图(L1–L7,0 级灰图);
 * 下面是我的路书总览和列表。
 * 浅色深色各截一张,存到 App 外部目录 lushu-visual/。
 */
@RunWith(AndroidJUnit4::class)
class LushuVisualShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private fun routes(level: Int, points: Double, next: Int?, pioneer: Int) = MyLushu(
        listOf(
            MyShare("rs_1", 1_762_400_000_000, "在铁路 App 查车票", "com.example.rail", "铁路 App", 6, 186.0, status = "shared", uses = 37, role = "pioneer"),
            MyShare("rs_2", 1_762_300_000_000, "查快递到哪了", "com.example.express", "快递查询", 4, 40.0, status = "pending", uses = 0, role = "contributor"),
            MyShare("rs_3", 1_762_200_000_000, "打开省电模式", "com.android.settings", "系统设置", 5, 12.0, status = "shared", uses = 9, role = "contributor"),
        ),
        MyLushuSummary(total = 3, pending = 1, shared = 2, helped = 46, rebate = 3317.0, pioneer = pioneer),
        PioneerLevel("LUSHU_PIONEER", "开路人", level, points, next?.let { JsonPrimitive(it) }),
    )

    private var dark by mutableStateOf(false)
    private var data by mutableStateOf<MyLushu?>(null)
    /** 0.7.2 起勋章卡的等级来自会员成长线(tracks),不再读 MyLushu.pioneerLevel。 */
    private var tracks by mutableStateOf<List<TrackInfo>?>(null)
    private fun track(level: Int, points: Int) =
        listOf(TrackInfo("LUSHU_PIONEER", "开路人", points, level, "L$level", thresholds = listOf(1, 5, 15, 30, 43, 80, 120)))

    private fun host() = compose.setContent {
        HuangerTheme(dark = dark, reduceMotion = true) {
            PageBackground(Modifier.width(360.dp).height(760.dp).testTag("shot")) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                    LevelBadges(data, tracks)
                    data?.let { MineSection(it, { p -> p }, emptyList(), {}, {}) }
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
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "lushu-visual").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun pioneerBadgeLightAndDark() {
        data = routes(level = 4, points = 31.0, next = 43, pioneer = 31)
        tracks = track(4, 31)
        host()
        compose.onNodeWithText("开路人 L4").assertIsDisplayed()
        compose.onNodeWithTag("rb-level-medal").assertIsDisplayed()
        compose.onNodeWithText("距 L5 还差 12 分").assertIsDisplayed()
        compose.onNodeWithTag("rb-fixer").assertDoesNotExist()
        compose.onNodeWithText("修过 1 本").assertDoesNotExist()
        compose.onNodeWithText("旧等级已清零", substring = true).assertDoesNotExist()
        save("lushu-lv4-light")
        dark = true
        save("lushu-lv4-dark")
        // 顶级(L7)和还没开路(0 级灰图、没修过路)
        data = routes(level = 7, points = 120.0, next = null, pioneer = 120)
        tracks = track(7, 120)
        save("lushu-lv7-dark")
        dark = false
        save("lushu-lv7-light")
        data = MyLushu(pioneerLevel = PioneerLevel("LUSHU_PIONEER", "开路人", 0, 0.0, JsonPrimitive(1)))
        tracks = track(0, 0)
        compose.onNodeWithText("开路人 · 未解锁").assertIsDisplayed()
        save("lushu-lv0-light")
        dark = true
        save("lushu-lv0-dark")
    }
}
