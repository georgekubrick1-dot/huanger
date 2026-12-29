package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.ui.biz.CelebrationDialog
import ai.xianhuang.agent.ui.biz.LevelUpCard
import ai.xianhuang.agent.ui.biz.UpgradeItem
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 0.6.16 奖励弹窗:注册送会员到账、会员升级(总等级 L3)。
 * - 关键帧:动画停在终点的卡片,浅色深色各一张,背后垫一层页面底 + 黑 55% 遮罩(同稿 4898:21353),存外部文件目录 rewardpopup-shots/;
 * - 真弹窗:按钮只有「知道了」「去看看会员权益」,点了立刻关(没有退场动画);
 * - 升级弹窗(0.6.18.3 里程纪念卡):左「好的」描边次按钮只关弹窗,右「去看看」实底主按钮进会员中心;
 * - [playEntrances]:按真实节奏把两个弹窗各弹一遍、各停 3 秒,配合 adb screenrecord 录入场动画。
 */
@RunWith(AndroidJUnit4::class)
class RewardPopupTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    /** 北京 2026-11-13 20:00 到账,30 天后 12-13 到期。 */
    private val now = 1794571200000L
    private val grant = sampleGrant(now)
    private val upgrades = listOf(UpgradeItem(null, "总等级", 3), UpgradeItem("DINING_RADAR", "干饭雷达", 2))

    private var dark by mutableStateOf(false)
    private var which by mutableIntStateOf(0)

    private fun save(name: String) {
        compose.waitForIdle()
        Thread.sleep(300) // 勋章图异步解码
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(context.getExternalFilesDir(null), "rewardpopup-shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun stage() = compose.setContent {
        HuangerTheme(dark = dark, reduceMotion = true) {
            Box(Modifier.size(375.dp, 700.dp).background(HuangerTheme.colors.bg).testTag("shot"), contentAlignment = Alignment.Center) {
                Text("对话页", Modifier.align(Alignment.TopCenter), color = HuangerTheme.colors.ink3)
                Box(Modifier.fillMaxSize().background(Color(0x8C000000)))
                if (which == 0) SignupWelcomeCard(grant, animate = false) else LevelUpCard(upgrades, animate = false)
            }
        }
    }

    @Test fun keyframes() {
        stage()
        compose.onNodeWithText("已送你 30 天轻享会员").assertExists()
        compose.onNodeWithText("有效期至 2026 年 12 月 13 日\n会员权益和每月点数已经可以用了").assertExists()
        save("signup-welcome-light")
        compose.runOnIdle { dark = true }
        save("signup-welcome-dark")
        compose.runOnIdle { dark = false; which = 1 }
        compose.onNodeWithText("总等级 L3").assertExists()
        compose.onNodeWithText("同时升级：干饭雷达 L2").assertExists()
        compose.onNodeWithText("—  新的里程，已点亮  —").assertExists()
        save("levelup-light")
        compose.runOnIdle { dark = true }
        save("levelup-dark")
    }

    @Test fun signupDialogHasOnlyTwoButtonsAndClosesAtOnce() {
        var open by mutableStateOf(true)
        var benefits = 0
        compose.setContent {
            HuangerTheme(dark = false, reduceMotion = true) {
                if (open) SignupWelcomeDialog(grant, onDismiss = { open = false }, onOpenBenefits = { open = false; benefits++ })
            }
        }
        compose.onNodeWithText("知道了").assertExists()
        compose.onNodeWithText("去看看会员权益").assertExists()
        compose.onNodeWithText("领取").assertDoesNotExist()
        compose.onNodeWithText("去看看会员权益").performClick()
        compose.runOnIdle { assertEquals(1, benefits) }
        compose.onNodeWithTag("signup-welcome").assertDoesNotExist()
    }

    @Test fun levelUpDialogOpensMembership() {
        var open by mutableStateOf(true)
        var opened = 0
        compose.setContent {
            HuangerTheme(dark = true, reduceMotion = true) {
                if (open) CelebrationDialog(upgrades, onDismiss = { open = false }, onOpen = { opened++ })
            }
        }
        compose.onNodeWithText("升级啦").assertExists()
        compose.onNodeWithText("—  新的里程，已点亮  —").assertExists()
        // 日出标题区在卡片的合并语义里,按未合并树找
        compose.onNodeWithTag("reward-sunrise", useUnmergedTree = true).assertExists()
        // 次左主右:左边描边「好的」,右边实底「去看看」(按用户要求)
        compose.onNodeWithTag("reward-secondary").assert(hasText("好的"))
        compose.onNodeWithTag("reward-primary").assert(hasText("去看看"))
        val left = compose.onNodeWithTag("reward-secondary").getUnclippedBoundsInRoot()
        val right = compose.onNodeWithTag("reward-primary").getUnclippedBoundsInRoot()
        assertTrue("好的应在去看看左边", left.right <= right.left)
        compose.onNodeWithText("去看看").performClick()
        compose.runOnIdle { assertEquals(1, opened) }
        compose.onNodeWithTag("levelup").assertDoesNotExist()
    }

    @Test fun levelUpOkOnlyCloses() {
        var open by mutableStateOf(true)
        var opened = 0
        compose.setContent {
            HuangerTheme(dark = false, reduceMotion = true) {
                if (open) CelebrationDialog(upgrades, onDismiss = { open = false }, onOpen = { opened++ })
            }
        }
        compose.onNodeWithTag("reward-secondary").performClick()
        compose.runOnIdle { assertEquals(0, opened); assertEquals(false, open) }
        compose.onNodeWithTag("levelup").assertDoesNotExist()
    }

    /**
     * 0.7.3.10:升级浮层在整屏里上下居中(用户 0.7.3.8 真机截图卡片偏下约一个状态栏高)。浅色、深色各开一次真弹窗,
     * 卡片中心对屏幕中心差不超过 4dp,上下都不压系统栏;整屏截图存 rewardpopup-shots/levelup-window-{light,dark}.png 备查。
     */
    @androidx.test.filters.SdkSuppress(minSdkVersion = 30)
    @Test fun levelUpDialogIsCenteredOnScreen() {
        var dark by mutableStateOf(false)
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                Box(Modifier.fillMaxSize().background(HuangerTheme.colors.bg))
                CelebrationDialog(upgrades, onDismiss = {}, onOpen = {})
            }
        }
        val inst = InstrumentationRegistry.getInstrumentation()
        val wm = context.getSystemService(android.view.WindowManager::class.java)
        val screen = wm.maximumWindowMetrics.bounds
        val bars = wm.currentWindowMetrics.windowInsets.getInsets(
            android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
        val density = context.resources.displayMetrics.density
        for (mode in listOf("light", "dark")) {
            compose.runOnIdle { dark = mode == "dark" }
            compose.waitForIdle()
            Thread.sleep(300)
            compose.waitForIdle()
            val node = compose.onNodeWithTag("levelup").fetchSemanticsNode()
            val top = node.positionOnScreen.y
            val bottom = top + node.size.height
            val offsetDp = ((top + bottom) / 2f - screen.exactCenterY()) / density
            val shot = inst.uiAutomation.takeScreenshot()
            val dir = File(context.getExternalFilesDir(null), "rewardpopup-shots").apply { mkdirs() }
            File(dir, "levelup-window-$mode.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val win = compose.onNodeWithTag("reward-window").fetchSemanticsNode()
            android.util.Log.i("RewardPopupTest", "levelup $mode screen=${screen.height()} card=$top..$bottom offset=${offsetDp}dp bars=$bars " +
                "window=${win.positionOnScreen.y}+${win.size.height}")
            assertTrue("$mode:卡片中心偏离屏幕中心 ${offsetDp}dp(卡片 $top..$bottom,屏高 ${screen.height()})", kotlin.math.abs(offsetDp) <= 4f)
            assertTrue("$mode:卡片顶 $top 压到了状态栏 ${bars.top}", top >= bars.top - 1)
            assertTrue("$mode:卡片底 $bottom 压到了导航条 ${screen.height() - bars.bottom}", bottom <= screen.height() - bars.bottom + 1)
        }
    }

    /**
     * 录屏用:浅色到账 → 深色到账 → 浅色升级 → 深色升级,每个停 3 秒。测试里界面的时钟只在测试推它时走,
     * 光晕、高光又是无限循环(等不到空闲),所以关掉自动推进,按 16ms 一帧手动推、同时真实地等 16ms,录下来就是真实节奏。
     */
    @Test fun playEntrances() {
        val step = mutableIntStateOf(-1)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            HuangerTheme(dark = step.intValue % 2 == 1, reduceMotion = false) {
                Box(Modifier.fillMaxSize().background(HuangerTheme.colors.bg))
                when (step.intValue) {
                    0, 1 -> SignupWelcomeDialog(grant, onDismiss = {}, onOpenBenefits = {})
                    2, 3 -> CelebrationDialog(upgrades, onDismiss = {}, onOpen = {})
                }
            }
        }
        fun play(ms: Long) = repeat((ms / 16).toInt()) { compose.mainClock.advanceTimeBy(16); Thread.sleep(16) }
        play(1000)
        for (s in 0..3) {
            compose.runOnUiThread { step.intValue = -1 }
            play(600)
            compose.runOnUiThread { step.intValue = s }
            play(3000)
        }
    }
}
