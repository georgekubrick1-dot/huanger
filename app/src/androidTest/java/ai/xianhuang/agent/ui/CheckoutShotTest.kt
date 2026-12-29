package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.account.MemberPlan
import ai.xianhuang.agent.account.PayChannel
import ai.xianhuang.agent.account.PointsPack
import ai.xianhuang.agent.account.TierBenefits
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
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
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
 * 收银台截图:会员与点数包,浅色 / 深色。0.6.17 起会员和点数包都只通支付宝(微信选了才说「支付通道接入中」);
 * 另留一张点数包「都没通」(运营没开 points.purchase 时)。
 * 存到外部文件目录 checkout-shots/(adb pull 出来人工看)。
 */
@RunWith(AndroidJUnit4::class)
class CheckoutShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val plan = MemberPlan("lite", "轻享会员", 9.9, 0, TierBenefits(2, true, true, false, false, 2000, 0, 1, 1.0, 500))
    private val pack = PointsPack("standard", "20,000 点", 99.9, 20000, null)

    private class Shot(val item: CheckoutItem, val channels: List<PayChannel>, val dark: Boolean)
    private var shot by mutableStateOf<Shot?>(null)
    private var hosted = false

    private fun show(s: Shot, name: String) {
        shot = s
        if (!hosted) {
            hosted = true
            compose.setContent {
                shot?.let { x ->
                    HuangerTheme(dark = x.dark, reduceMotion = true) {
                        Box(Modifier.width(400.dp).background(HuangerTheme.colors.surface).padding(top = 20.dp).testTag("shot")) {
                            MemberPaySheetBody(x.item, x.channels, wechatInstalled = true,
                                channel = MemberCopy.defaultChannel(x.channels, true), paying = false, outcome = null,
                                onChannel = {}, onPay = {}, onRetry = {}, onDismiss = {})
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "checkout-shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun memberOneChannelPending() {
        val item = PaySheetCopy.member(null, plan)
        show(Shot(item, listOf(PayChannel.Alipay), dark = false), "member-light")
        compose.onNodeWithText("支付通道接入中").assertExists()
        show(Shot(item, listOf(PayChannel.Alipay), dark = true), "member-dark")
    }

    @Test fun pointsAlipay() {
        val item = PaySheetCopy.points(pack)
        show(Shot(item, listOf(PayChannel.Alipay), dark = false), "points-alipay-light")
        compose.onNodeWithTag("member-buy-confirm").assertIsEnabled()
        compose.onNodeWithText("支付宝 99.9 元").assertExists()
        show(Shot(item, listOf(PayChannel.Alipay), dark = true), "points-alipay-dark")
    }

    @Test fun pointsAllChannelsPending() {
        val item = PaySheetCopy.points(pack)
        show(Shot(item, emptyList(), dark = false), "points-light")
        compose.onNodeWithTag("member-buy-confirm").assertIsNotEnabled()
        show(Shot(item, emptyList(), dark = true), "points-dark")
    }
}
