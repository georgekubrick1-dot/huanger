package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.core.shell.BuiltinShellStatus
import ai.xianhuang.agent.settings.AccessibilityState
import ai.xianhuang.agent.settings.ProviderStore
import ai.xianhuang.agent.settings.SystemStatus
import ai.xianhuang.agent.ui.components.SettingsLookScope
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 0.7.1.2 设置页外观审稿:设置首页和每一个真实下级页(浅色、深色),逐屏往下翻截图到
 * 外部文件目录 settings-look/(adb pull 出来人工看)。不做断言,只出图。
 */
@RunWith(AndroidJUnit4::class)
class SettingsLookShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val ready = SystemStatus(34, BuiltinShellStatus.Running, AccessibilityState.On, notificationsAllowed = true)
    private val dir get() = File(ctx.getExternalFilesDir(null), "settings-look").apply { mkdirs() }

    private var current by androidx.compose.runtime.mutableStateOf<Pair<Boolean, @Composable () -> Unit>?>(null)
    private var gen by androidx.compose.runtime.mutableIntStateOf(0)
    private var started = false

    private fun shoot(name: String, dark: Boolean, screens: Int = 4, content: @Composable () -> Unit) {
        if (!started) {
            started = true
            compose.setContent {
                val c = current
                if (c != null) androidx.compose.runtime.key(gen) {
                    HuangerTheme(dark = c.first, reduceMotion = true) {
                        Box(Modifier.fillMaxSize().testTag("shot")) { c.second() }
                    }
                }
            }
        }
        compose.runOnIdle { current = dark to content; gen++ }
        compose.waitForIdle()
        Thread.sleep(500)
        var last: IntArray? = null
        for (i in 0 until screens) {
            compose.waitForIdle()
            val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
            val w = bmp.width / 4; val h = bmp.height / 4
            val px = IntArray(w * h).also { android.graphics.Bitmap.createScaledBitmap(bmp, w, h, false).getPixels(it, 0, w, 0, 0, w, h) }
            if (last != null && last.contentEquals(px)) break
            last = px
            File(dir, "${if (dark) "dark" else "light"}-$name-${i + 1}.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
            compose.onNodeWithTag("shot").performTouchInput { swipeUp(startY = bottom * 0.85f, endY = bottom * 0.25f, durationMillis = 500) }
            Thread.sleep(300)
        }
    }

    private fun page(p: SettingsPage, dark: Boolean) = shoot(p.name, dark) {
        SettingsScreen(
            ProviderStore.get(ctx), ready, "14", onFix = {}, onBack = {}, onOpenModels = {},
            mcpServers = (ctx.applicationContext as ai.xianhuang.agent.HuangerApp).mcpServers,
            startPage = p,
        )
    }

    // 应用权限(AskFirst)、应用访问(AppAccess)是旧入口,0.7.2.1 起转去 安全中心 › 应用权限,单独截(见 safetyPages)
    private val pages = SettingsPage.entries.filter { it != SettingsPage.ComputerAccess && it != SettingsPage.RunStats && it != SettingsPage.AskFirst && it != SettingsPage.AppAccess }

    @Test fun light() = pages.forEach { page(it, dark = false) }
    @Test fun dark() = pages.forEach { page(it, dark = true) }

    /** 0.7.1.2:安全中心(全开、关两项两种页头;应用权限一行 + 发验证码开关)、应用权限(种几条系统授权)、对话里的验证卡。 */
    @Test fun safetyPages() {
        var clock = 1_795_000_000_000L
        val store = ai.xianhuang.agent.settings.AskFirstStore(File(ctx.cacheDir, "shot-askfirst-${System.nanoTime()}.json"), now = { clock })
        store.recordSystemGrant("百度地图", "location", ai.xianhuang.agent.core.action.AskFirst.GrantScope.WhileUsing, "always")
        clock += 60_000
        store.recordSystemGrant("微信", "camera", ai.xianhuang.agent.core.action.AskFirst.GrantScope.Always, "once")
        clock += 60_000
        store.recordSystemGrant("短信", ai.xianhuang.agent.core.action.VerifyCode.SMS_PERMISSION, ai.xianhuang.agent.core.action.AskFirst.GrantScope.Always, "always")
        store.grant("permission:location")
        store.grant(ai.xianhuang.agent.core.action.VerifyCode.SMS_READ)
        val facts = ai.xianhuang.agent.safety.SafetyCenter.Facts(e2eReady = true, vaultCount = 2, runCount = 36, payments30d = 3, irreversible30d = 5)
        val hit = ai.xianhuang.agent.core.action.AskFirst.Hit(ai.xianhuang.agent.core.action.AskFirst.Kind.SendCode, "send_code", "获取验证码",
            app = "淘宝", items = listOf("号码 185****5028"))
        val card = ai.xianhuang.agent.settings.VerifyCodeCard()
        for (dark in listOf(false, true)) {
            shoot("SafetyCenter", dark) {
                SettingsLookScope {
                    SafetyCenterScreen(facts, onBack = {}, onFix = {}, onOpenAppPermissions = {}, otpAllowed = true)
                }
            }
            compose.onAllNodesWithTag("safety-head").assertCountEquals(0)
            compose.onAllNodesWithText("运行记录").assertCountEquals(0)
            // 关掉两项(副屏隔离换成前台模式、端到端加密未开通);只截第一屏
            shoot("SafetyCenterTwoOff", dark, screens = 1) {
                SettingsLookScope {
                    SafetyCenterScreen(facts.copy(e2eReady = false, foregroundPhone = true), onBack = {}, onFix = {},
                        onOpenAppPermissions = {}, otpAllowed = true)
                }
            }
            compose.onAllNodesWithText("已开启 4/6 项").assertCountEquals(0)
            shoot("AppPermissions", dark) { AppPermissionsMain(onBack = {}, onOpen = {}, store = store, allowAll = false, onAllowAll = {}) }
            shoot("AppPermList", dark) {
                AppGrantListScreen(onBack = {}, store = store, onAskHuanger = {}, loadApps = {
                    listOf(ai.xianhuang.agent.settings.AppGrantList.App("com.baidu.BaiduMap", "百度地图", setOf("location")),
                        ai.xianhuang.agent.settings.AppGrantList.App("com.tencent.mm", "微信", setOf("camera", "microphone")))
                })
            }
            shoot("AppPermAccess", dark) { SettingsLookScope { AppAccessScreen(onBack = {}, classifyApps = false) } }
            shoot("VerifyCard", dark, screens = 1) {
                androidx.compose.foundation.layout.Column(Modifier.fillMaxSize().background(HuangerTheme.colors.bg).padding(16.dp)) {
                    AskFirstDecision(card.title(hit) + "\n" + card.detail(hit), listOf(card.fill, card.readOnce, card.readAlways), "登录淘宝", onPick = {})
                }
            }
        }
    }

    /** 0.7.2.1 设置 › 任务运行:「使用习惯」(8 行,送达跟进最后)+「操作节奏」,没有「确认与安全」;滚动截全页。 */
    @Test fun duringWorkPage() {
        val confirm = WorkConfirmSettings(true, {}, 120, {}, false, {})
        val parallel = ParallelSetting(2, ai.xianhuang.agent.task.ParallelCapability.detect(34, lowRam = false, userMax = 2, secondDisplayFailed = false))
        for (dark in listOf(false, true)) {
            shoot("DuringWork", dark) {
                SettingsLookScope {
                    DuringWorkScreen(true, {}, true, {}, parallel = parallel, onParallelMax = {}, onBack = {}, confirm = confirm)
                }
            }
            compose.onAllNodesWithText("确认与安全").assertCountEquals(0)
            compose.onAllNodesWithText("常规外卖直接推到付款").assertCountEquals(0)
        }
    }

    @Test fun outsidePages() {
        for (dark in listOf(false, true)) {
            shoot("Models", dark) { SettingsLookScope { ModelsScreen(ProviderStore.get(ctx), onBack = {}) } }
            shoot("SpeechModel", dark) { SettingsLookScope { SpeechModelScreen(ProviderStore.get(ctx), onBack = {}) } }
            shoot("About", dark) {
                SettingsLookScope {
                    AboutScreen(versionName = "0.7.1.2", build = "dev", beta = false, update = ai.xianhuang.agent.about.UpdateState(),
                        issueUrl = "", onCheck = {}, onOpenUrl = {}, onBack = {})
                }
            }
        }
    }
}
