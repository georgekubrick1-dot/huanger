package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.account.HuangerBenefits
import ai.xianhuang.agent.account.HuangerInvite
import ai.xianhuang.agent.account.HuangerInvites
import ai.xianhuang.agent.account.HuangerPoints
import ai.xianhuang.agent.account.MemberPlan
import ai.xianhuang.agent.account.MemberQuote
import ai.xianhuang.agent.account.PayChannel
import ai.xianhuang.agent.account.PointsPack
import ai.xianhuang.agent.account.TierBenefits
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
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
 * 0.6.17 截图:邀请码区域(普通用户、达人)、「订阅和购买点数」浅色 / 深色、升级预览(含已开票一张)。
 * 存到外部文件目录 subscribe-shots/(adb pull 出来人工看)。数据是写死的样例,不连后端。
 */
@RunWith(AndroidJUnit4::class)
class AccountSubscribeShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private fun tb(par: Int, pts: Int) = TierBenefits(par, true, true, par >= 3, par >= 3, pts, 0, 3, 2.0, 500)
    private val plans = listOf(
        MemberPlan("lite", "轻享会员", 9.9, 0, tb(2, 2000)),
        MemberPlan("plus", "进阶会员", 49.9, 1, tb(2, 10000)),
        MemberPlan("premium", "畅享会员", 99.9, 2, tb(3, 20000)),
    )
    private val pack = PointsPack("standard", "20,000 点", 99.9, 20000, null)
    private val benefits = HuangerBenefits(tb(3, 20000), tb(1, 0), plans, true, listOf(PayChannel.Alipay), listOf(pack), true)
    private val until = System.currentTimeMillis() + 19L * 86_400_000
    private val liteMember = HuangerPoints(0.0, 0.0, 1500.0, memberUntil = until, benefits = benefits, memberTier = "lite")

    /** 每个测试只 setContent 一次:同一宿主里换内容会和布局阶段抢跑(performMeasureAndLayout called during measure layout)。 */
    private fun shot(name: String, dark: Boolean, content: @Composable () -> Unit) {
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                Box(Modifier.width(400.dp).background(HuangerTheme.colors.bg).padding(16.dp).testTag("shot")) { Column { content() } }
            }
        }
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "subscribe-shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val normal = HuangerInvites(listOf(HuangerInvite("K7Q2MX", false), HuangerInvite("P3ZD8A", true), HuangerInvite("W9TF4C", false)), "")
    private val kol = HuangerInvites(listOf(HuangerInvite("XHKOL1", false, 1, 100), HuangerInvite("XHKOL2", false, 37, 100),
        HuangerInvite("XHKOL3", true, 100, 100)), "", kol = true)

    @Test fun inviteNormal() {
        shot("invite-normal", false) { InviteSection(normal) {} }
        compose.onNodeWithText("可以邀请一位朋友").assertDoesNotExist()
        compose.onNodeWithText("分享给朋友").assertDoesNotExist()
    }

    @Test fun inviteKol() {
        shot("invite-kol", false) { InviteSection(kol) {} }
        compose.onNodeWithText("XHKOL1  1/100").assertExists()
    }

    @Test fun subscribeLight() = shot("subscribe-light", false) { SubscribeSection(liteMember, benefits, false, {}, {}) }
    @Test fun subscribeDark() = shot("subscribe-dark", true) { SubscribeSection(liteMember, benefits, false, {}, {}) }
    @Test fun subscribeFreeLight() =
        shot("subscribe-free-light", false) { SubscribeSection(HuangerPoints(0.0, 0.0, 500.0, benefits = benefits), benefits, false, {}, {}) }

    private val quote = MemberQuote("premium", "畅享会员", "upgrade", 99.9, 6.27, 93.63, 19, false,
        listOf(MemberQuote.Line("轻享会员", 19, 6.27, false)), System.currentTimeMillis(), System.currentTimeMillis() + 30L * 86_400_000, emptyList())
    private fun sheet(q: MemberQuote): @Composable () -> Unit = {
        val item = PaySheetCopy.member(liteMember, plans[2], q)
        Box(Modifier.background(HuangerTheme.colors.surface)) {
            MemberPaySheetBody(item, listOf(PayChannel.Alipay), true, PayChannel.Alipay, false, null, {}, {}, {}, {})
        }
    }

    @Test fun upgradePreviewLight() {
        shot("upgrade-preview-light", false, sheet(quote))
        compose.onNodeWithTag("member-pay-quote").assertExists()
    }

    @Test fun upgradePreviewDark() = shot("upgrade-preview-dark", true, sheet(quote))

    @Test fun upgradePreviewInvoiced() {
        val inv = quote.copy(creditYuan = 0.0, payYuan = 99.9, lines = listOf(MemberQuote.Line("轻享会员", 19, 0.0, true)),
            notes = listOf("该订单已开票，剩余天数不参与抵扣"))
        shot("upgrade-preview-invoiced", false, sheet(inv))
        compose.onNodeWithText("该订单已开票，剩余天数不参与抵扣").assertExists()
    }
}
