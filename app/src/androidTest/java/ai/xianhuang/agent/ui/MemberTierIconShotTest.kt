package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.account.HuangerBenefits
import ai.xianhuang.agent.account.HuangerPoints
import ai.xianhuang.agent.account.MemberPlan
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
 * 0.7.0.0 会员图标 v2:账号与会员页「会员」卡(44dp 完整版勋章)、侧栏会员卡标签(20dp 简化版),三档 × 浅 / 深各一张,
 * 另截普通用户(保持原样:星 / 「普通用户」橙色标签)。存到外部文件目录 member-icon-shots/(adb pull 出来对照 preview-v2.png)。
 * 数据是写死的样例,不连后端。
 */
@RunWith(AndroidJUnit4::class)
class MemberTierIconShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private fun tb(par: Int, pts: Int) = TierBenefits(par, true, true, par >= 3, par >= 3, pts, 0, 3, 2.0, 500)
    private val plans = listOf(
        MemberPlan("lite", "轻享会员", 9.9, 0, tb(2, 2000)),
        MemberPlan("plus", "进阶会员", 49.9, 1, tb(2, 10000)),
        MemberPlan("premium", "畅享会员", 99.9, 2, tb(3, 20000)),
    )
    private val benefits = HuangerBenefits(tb(3, 20000), tb(1, 0), plans, true)
    private val until = System.currentTimeMillis() + 27L * 86_400_000

    private fun member(tier: String?) = if (tier == null) HuangerPoints(0.0, 0.0, 500.0, benefits = benefits)
    else HuangerPoints(0.0, 0.0, 40847.0, member = 45000.0, memberUntil = until, benefits = benefits, memberTier = tier)

    private fun shot(name: String, dark: Boolean, drawer: Boolean, content: @Composable () -> Unit) {
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                val bg = if (drawer) drawerPalette().page else HuangerTheme.colors.bg
                Box(Modifier.width(if (drawer) 296.dp else 400.dp).background(bg).padding(16.dp).testTag("shot")) { Column { content() } }
            }
        }
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "member-icon-shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun account(tier: String?, dark: Boolean) {
        shot("account-${tier ?: "free"}-${if (dark) "dark" else "light"}", dark, drawer = false) { MemberStatusCard(member(tier)) }
        if (tier != null) compose.onNodeWithTag("member-tier-icon-$tier-full", useUnmergedTree = true).assertExists()
        else for (w in listOf("lite", "plus", "premium")) compose.onNodeWithTag("member-tier-icon-$w-full", useUnmergedTree = true).assertDoesNotExist()
    }

    private fun drawer(tier: String?, dark: Boolean) {
        shot("drawer-${tier ?: "free"}-${if (dark) "dark" else "light"}", dark, drawer = true) { DrawerQuotaCardContent(member(tier)) {} }
        if (tier != null) {
            compose.onNodeWithTag("member-tier-icon-$tier-small", useUnmergedTree = true).assertExists()
            compose.onNodeWithTag("drawer-member-tag-$tier", useUnmergedTree = true).assertExists()
        } else {
            compose.onNodeWithText("普通用户", useUnmergedTree = true).assertExists()
        }
    }

    @Test fun accountLiteLight() = account("lite", false)
    @Test fun accountLiteDark() = account("lite", true)
    @Test fun accountPlusLight() = account("plus", false)
    @Test fun accountPlusDark() = account("plus", true)
    @Test fun accountPremiumLight() = account("premium", false)
    @Test fun accountPremiumDark() = account("premium", true)
    @Test fun accountFreeLight() = account(null, false)

    @Test fun drawerLiteLight() = drawer("lite", false)
    @Test fun drawerLiteDark() = drawer("lite", true)
    @Test fun drawerPlusLight() = drawer("plus", false)
    @Test fun drawerPlusDark() = drawer("plus", true)
    @Test fun drawerPremiumLight() = drawer("premium", false)
    @Test fun drawerPremiumDark() = drawer("premium", true)
    @Test fun drawerFreeLight() = drawer(null, false)

    @Test fun subscribePremiumDark() =
        shot("subscribe-premium-dark", true, drawer = false) { SubscribeSection(member("premium"), benefits, false, {}, {}) }
    @Test fun subscribePlusLight() =
        shot("subscribe-plus-light", false, drawer = false) { SubscribeSection(member("plus"), benefits, false, {}, {}) }

    /** 六个矢量图各画成 400×400 透明底 PNG(vd-*.png),在电脑上和设计稿 SVG 的渲染逐像素比(tools/icons/compare.py)。 */
    @Test fun renderVectors() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(ctx.getExternalFilesDir(null), "member-icon-shots").apply { mkdirs() }
        for (t in ai.xianhuang.agent.ui.components.MemberTier.entries) for ((suffix, res) in listOf("" to t.full, "-small" to t.small)) {
            val d = androidx.core.content.ContextCompat.getDrawable(ctx, res)!!
            val bmp = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
            d.setBounds(0, 0, 400, 400)
            d.draw(android.graphics.Canvas(bmp))
            File(dir, "vd-tier${t.ordinal + 1}$suffix.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
