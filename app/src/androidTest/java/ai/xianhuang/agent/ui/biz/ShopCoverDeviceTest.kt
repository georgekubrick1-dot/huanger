package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.R
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ShopCoverDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test fun missingAndFailedCoverUseBundledShopArtworkInBothThemes() {
        var dark by mutableStateOf(false)
        var url by mutableStateOf<String?>(null)
        compose.setContent {
            HuangerTheme(dark = dark) {
                NetImage(url, Modifier.size(200.dp).testTag("shop-cover"), fallbackRes = R.drawable.shop_cover_fallback)
            }
        }
        fun sample() = compose.onNodeWithTag("shop-cover").captureToImage().toPixelMap().let { p ->
            listOf(p[p.width / 2, p.height * 2 / 5], p[p.width / 2, p.height / 8])
        }
        val light = sample()
        assertTrue("画面应包含店铺细节", light[0] != light[1])
        compose.runOnIdle { dark = true }
        compose.waitForIdle()
        val night = sample()
        assertTrue("深色模式使用夜景插画", night != light)
        assertTrue("夜景应比日景暗", night[0].red + night[0].green + night[0].blue < light[0].red + light[0].green + light[0].blue)
        compose.runOnIdle { url = "bad-url" }
        compose.waitForIdle()
        val failed = sample()
        assertTrue("有图片地址时不显示默认插画", failed != night && failed[0] == failed[1])
    }
}
