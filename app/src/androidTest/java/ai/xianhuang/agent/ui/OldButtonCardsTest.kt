package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 对话页里原来用老按钮的卡片改成 02·Components 卡片后的样子和去向(0.6.14.1):换任务(决策卡)、花钱确认(决策卡的确认变体)、暂停(接管卡母版)。
 * 截图写到外部文件目录 old-button-shots/(adb pull 出来人工看),浅色、深色各一张。不跑真机任务。
 */
@RunWith(AndroidJUnit4::class)
class OldButtonCardsTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private fun show(dark: Boolean = false, content: @Composable () -> Unit) = compose.setContent {
        HuangerTheme(dark = dark, reduceMotion = true) {
            Column(Modifier.width(400.dp).background(HuangerTheme.colors.bg).padding(16.dp).testTag("shot")) { content() }
        }
    }

    private fun save(name: String) {
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "old-button-shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** A5 换任务:先选再提交;推荐的「做完当前再做」= resolveSwitch(false),「停掉当前去做这个」= true;没有「其他」和备注。 */
    @Test fun switchCardPicksThenSubmits() {
        val picks = mutableListOf<Boolean>()
        show { SwitchCard(RelationAsk("q1", "顺便查下明天天气"), { picks += it }) }
        save("switch-light")
        compose.onNodeWithText("其他：写下你自己的决定").assertDoesNotExist()
        compose.onNodeWithText("提交决定").assertIsNotEnabled()
        compose.onNodeWithText("做完当前再做（推荐）").performClick()
        assertEquals(emptyList<Boolean>(), picks)
        compose.onNodeWithText("提交决定").performClick()
        compose.onNodeWithText("停掉当前去做这个").performClick()
        compose.onNodeWithText("提交决定").performClick()
        assertEquals(listOf(false, true), picks)
    }

    @Test fun switchCardDark() {
        show(dark = true) { SwitchCard(RelationAsk("q1", "顺便查下明天天气"), {}) }
        compose.onNodeWithText("做完当前再做（推荐）").performClick()
        save("switch-dark")
    }

    /** A1 花钱确认:只有「允许这一次」「拒绝」,没有「稍后」「其他」「备注」;先选再提交,提交带这次申报的 key。 */
    @Test fun confirmCardOnlyAllowOnceOrRefuse() {
        val calls = mutableListOf<String>()
        show { ConfirmDecision("要你同意：下单", "金额：¥19.9", 9, "买牙膏", approve = { calls += "approve $it" }, decline = { calls += "decline $it" }) }
        compose.onNodeWithText("要你同意：下单").assertExists()
        compose.onNodeWithText("稍后").assertDoesNotExist()
        compose.onNodeWithText("其他：写下你自己的决定").assertDoesNotExist()
        compose.onNodeWithText("提交决定").assertIsNotEnabled()
        compose.onNodeWithText("允许这一次").performClick()
        assertEquals(emptyList<String>(), calls)
        save("confirm-light")
        compose.onNodeWithText("提交决定").performClick()
        compose.onNodeWithText("拒绝").performClick()
        compose.onNodeWithText("提交决定").performClick()
        assertEquals(listOf("approve 9", "decline 9"), calls)
    }

    @Test fun confirmCardDark() {
        show(dark = true) { ConfirmDecision("要你同意：下单", "金额：¥19.9", 9, "买牙膏", approve = {}, decline = {}) }
        save("confirm-dark")
    }

    /** A2 暂停卡:接管卡母版;「继续」走 resume、「取消任务」走 cancel;挪到主屏的写「做好了，交回」;不能继续时只有取消。 */
    @Test fun pausedCardKeepsButtons() {
        val calls = mutableListOf<String>()
        show {
            Column {
                PausedCard("已暂停", "等你打开定位", PausedCardModel.Primary.Resume, { calls += "resume" }, { calls += "cancel" })
                PausedCard("已暂停", "App 已挪到主屏，打完字点交回", PausedCardModel.Primary.HandBack, { calls += "handBack" }, { calls += "cancel" })
                PausedCard("等你处理", "等你在手机上确认登录", null, {}, { calls += "cancel2" })
            }
        }
        save("paused-light")
        compose.onNodeWithText("继续").performClick()
        compose.onNodeWithText("做好了，交回").performClick()
        compose.onAllNodesWithText("取消任务")[2].performClick()
        assertEquals(listOf("resume", "handBack", "cancel2"), calls)
    }

    @Test fun pausedCardDark() {
        show(dark = true) {
            Column {
                PausedCard("已暂停", "等你打开定位", PausedCardModel.Primary.Resume, {}, {})
                PausedCard("等你处理", "等你在手机上确认登录", null, {}, {})
            }
        }
        save("paused-dark")
    }
}
