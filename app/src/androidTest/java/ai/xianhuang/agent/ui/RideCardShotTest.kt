package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.core.ride.RideResult
import ai.xianhuang.agent.ui.biz.RideResultCard
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 打车结果卡截图:真机上没法让打车 App 不给地图、不给尾号,这几种情况在这里直接画出来看。
 * 存到外部文件目录 ride-card-shots/(adb pull 出来人工看)。
 */
@RunWith(AndroidJUnit4::class)
class RideCardShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private class Shot(val ride: RideResult, val dark: Boolean, val map: File? = null)
    private var shot by mutableStateOf<Shot?>(null)
    private var hosted = false

    private fun show(s: Shot, name: String) {
        shot = s
        if (!hosted) {
            hosted = true
            compose.setContent {
                shot?.let { x ->
                    HuangerTheme(dark = x.dark, reduceMotion = true) {
                        Box(Modifier.width(360.dp).background(HuangerTheme.colors.surface).padding(8.dp).testTag("shot")) {
                            RideResultCard(x.ride, map = x.map, width = 344.dp, dark = x.dark)
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        if (s.map != null) compose.waitUntil(5_000) { compose.onAllNodesWithTag("ride-map").fetchSemanticsNodes().isNotEmpty() }
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "ride-card-shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** 卡宽 344 和设计稿一样(OPPO 屏宽 360dp,外边只留 8)。设计稿同款数据(滴滴、有地图、有尾号;车牌传不带点的原文「鄂AF7Q29」,卡片上应显示「鄂A·F7Q29」),用来和 Figma 逐元素并排对比;地图用一张纯色占位图。 */
    @Test fun figmaSample() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val map = File(ctx.cacheDir, "ride-shot-map.png").apply {
            outputStream().use { Bitmap.createBitmap(640, 254, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFE5DED6.toInt()) }.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val ride = RideResult(status = "司机已接单", platform = "滴滴出行", eta = "4 分钟", distance = "1.2公里", plate = "鄂AF7Q29",
            pickup = "三五酒店（奥特莱斯店）", dropoff = "新苗幼儿园", price = "约 10.7元", phoneTail = "8109")
        show(Shot(ride, dark = false, map = map), "figma-sample-light")
        show(Shot(ride, dark = true, map = map), "figma-sample-dark")
    }

    /** 高德样例:没有地图、没有尾号,价格是「一口价」原文。 */
    @Test fun amapNoMapNoTail() {
        val ride = RideResult(platform = "高德打车", eta = "约3分钟到达", distance = "800米", plate = "沪A D12345",
            pickup = "人民广场地铁站1号口", dropoff = "上海虹桥站", price = "一口价 23元")
        show(Shot(ride, dark = false), "amap-nomap-notail-light")
        compose.onNodeWithText(RideResult.PHONE_FALLBACK).assertExists()
        compose.onNodeWithText("一口价 23元").assertExists()
        show(Shot(ride, dark = true), "amap-nomap-notail-dark")
    }

    /** 距离、几分钟到都读不到:不画胶囊,副标题只剩平台。 */
    @Test fun noDistanceNoEta() {
        val ride = RideResult(platform = "美团打车", plate = "粤BD12345", pickup = "科技园", dropoff = "深圳北站")
        show(Shot(ride, dark = false), "empty-eta-distance-light")
        show(Shot(ride, dark = true), "empty-eta-distance-dark")
    }
}
