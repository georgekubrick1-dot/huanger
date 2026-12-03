package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.core.action.AskFirst
import ai.xianhuang.agent.settings.AskFirstCard
import ai.xianhuang.agent.settings.AskFirstStore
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
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 先问用户关卡(ADR 0030)的卡片和设置页:按 [AskFirstCard] 写出的问话画 [AskFirstDecision](浅色、深色各截一张),
 * 点「以后都允许」再「提交决定」交回的是原来的选项字;设置页「以后都允许的事」能撤销。
 * 截图在外部文件目录 askfirst-shots/(adb pull 出来人工看)。
 */
@RunWith(AndroidJUnit4::class)
class AskFirstCardTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun save(name: String) {
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(context.getExternalFilesDir(null), "askfirst-shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val card = AskFirstCard()
    private val permission = AskFirst.Hit(AskFirst.Kind.Permission, "permission:location", "location", app = "百度地图")
    private val delete = AskFirst.Hit(AskFirst.Kind.DeleteReminder, AskFirst.DELETE_REMINDER, AskFirst.DELETE_REMINDER,
        items = listOf("明天 08:00 · 吃药", "每周五 18:00 · 交房租"))

    @Test fun permissionCardLightAndDark() {
        var dark by mutableStateOf(false)
        var picked: String? = null
        val prompt = card.title(permission) + "\n" + card.detail(permission)
        val options = listOf(card.once, card.always(permission), card.deny)
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                Box(Modifier.width(400.dp).background(HuangerTheme.colors.bg).padding(16.dp).testTag("shot")) {
                    AskFirstDecision(prompt, options, "导航去公司", onPick = { picked = it })
                }
            }
        }
        compose.onNodeWithText("允许这一次（推荐）").assertExists()
        // 0.7.0.3:卡上说清授权对象是谁、不是闲晃本身(系统框里的「闲晃」是闲晃自己要位置时另弹的)
        compose.onNodeWithText("授权对象是", substring = true).assertExists()
        compose.onNodeWithText("允许晃儿智能授权").assertExists()
        compose.onNodeWithText("不允许").assertExists()
        save("askfirst-permission-light")
        compose.runOnIdle { dark = true }
        save("askfirst-permission-dark")
        compose.onNodeWithText("允许晃儿智能授权").performClick()
        compose.onNodeWithText("提交决定").performClick()
        compose.runOnIdle { assertEquals("允许晃儿智能授权", picked) }
    }

    @Test fun deleteReminderCardListsItems() {
        var dark by mutableStateOf(false)
        val prompt = card.title(delete) + "\n" + card.detail(delete)
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                Box(Modifier.width(400.dp).background(HuangerTheme.colors.bg).padding(16.dp).testTag("shot")) {
                    AskFirstDecision(prompt, listOf(card.once, card.always(delete), card.deny), "整理提醒", onPick = {})
                }
            }
        }
        compose.onNodeWithText("以后都允许晃儿删提醒").assertExists()
        compose.onNodeWithText("明天 08:00 · 吃药", substring = true).assertExists()
        save("askfirst-delete-light")
        compose.runOnIdle { dark = true }
        save("askfirst-delete-dark")
    }

    @Test fun settingsListsAndRevokes() {
        val store = AskFirstStore(File(context.cacheDir, "askfirst-test-${System.nanoTime()}.json"))
        store.grant("permission:location")
        store.grant(AskFirst.DELETE_REMINDER)
        store.grant(AskFirst.CHECKOUT)
        var dark by mutableStateOf(false)
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                Box(Modifier.width(400.dp).testTag("shot")) { AppPermissionsMain(onBack = {}, onOpen = {}, store = store, allowAll = false, onAllowAll = {}) }
            }
        }
        compose.onNodeWithText("替我点定位权限").assertExists()
        compose.onNodeWithText("删提醒、闹钟和安排").assertExists()
        // 旧版存下的进入结算授权(ADR 0039 起不再询问)照样列出、能撤销
        compose.onNodeWithText("进入结算（旧设置，现在已不再询问）").assertExists()
        save("askfirst-settings-light")
        compose.runOnIdle { dark = true }
        save("askfirst-settings-dark")
        compose.onNodeWithTag("askfirst-revoke-permission:location").performScrollTo().performClick()
        compose.runOnIdle {
            assertFalse(store.granted("permission:location"))
            assertTrue(store.granted(AskFirst.DELETE_REMINDER))
        }
        compose.onNodeWithTag("askfirst-revoke-${AskFirst.CHECKOUT}").performScrollTo().performClick()
        compose.runOnIdle { assertFalse(store.granted(AskFirst.CHECKOUT)) }
    }
}
