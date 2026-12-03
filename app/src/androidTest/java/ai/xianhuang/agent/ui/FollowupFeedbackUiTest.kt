package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.agent.Interaction
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 0.6.13「帮我点个外卖」实测的对话(提问卡 + 用户的选择、外卖跟进到点那一轮)按真实的排序和画法画出来:
 * 用户的选择在「晃儿问你」卡之后;跟进那一轮开头是弱化的「晃儿帮你主动跟进」一行,不是英文的用户气泡。
 * 临时会话目录,不登录、不联网、不下单。
 */
@RunWith(AndroidJUnit4::class)
class FollowupFeedbackUiTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    @Test fun choiceAfterCardAndFollowupIsMarked() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = ConversationStore(File(context.cacheDir, "followup-fixture-${System.nanoTime()}"))
        val c = "fixture"
        val ask = Interaction("ask", "想吃点什么？告诉我大概方向我就去选。", listOf("牛肉类", "随便，你帮我挑个新口味", "面食/米饭快餐"),
            answer = "随便，你帮我挑个新口味", at = 2_000, answeredAt = 3_000)
        store.startTurn(c, Turn("帮我点个外卖。", "", "running", runKey = "order", at = 1_000))
        store.publishBody(RunEvent.BodyMessage(3_000, "choice", 1, c, "order", "received", "收到，选「随便，你帮我挑个新口味」。"))
        store.finishTurn(c, "order", Turn("帮我点个外卖。", "外卖点好了 ✅", "succeeded", runKey = "order", at = 1_000, endedAt = 9_000,
            interactions = listOf(ask)))
        store.publishBody(RunEvent.BodyMessage(9_000, "result", 2, c, "order", "result", "外卖点好了 ✅ 预计 16:05-16:20 送达。"))
        val goal = "Look-only follow-up of the 黄焖鸡米饭(中城时代店) order in 淘宝闪购 (me.ele, order -, expected 16:20)."
        store.startTurn(c, Turn(goal, "", "running", runKey = "check", at = 20_000, systemNote = "查看「黄焖鸡米饭(中城时代店)」的外卖进度"))
        store.finishTurn(c, "check", Turn(goal, "骑手正在为你送货，距你 196 米，大约 5 分钟。", "succeeded", runKey = "check", at = 20_000, endedAt = 25_000,
            systemNote = "查看「黄焖鸡米饭(中城时代店)」的外卖进度"))
        store.publishBody(RunEvent.BodyMessage(25_000, "check-result", 1, c, "check", "result", "黄焖鸡米饭的骑手正在为你送货，距你 196 米，大约 5 分钟，记得去前台快递架取。"))
        val exchanges = store.turns(c).map(ChatViewModel::fromTurn)
        val rows = bodyRows(store.bodyMessages(c), exchanges)
        compose.setContent {
            HuangerTheme {
                Column(Modifier.padding(16.dp)) {
                    rows.forEach { row ->
                        row.message?.let { BodyMessageBubble(it, c) }
                        row.interaction?.let { DecidedCard(exchanges[row.exchangeIndex!!].interactions[it], null) }
                    }
                }
            }
        }
        val card = compose.onNodeWithTag("interaction-ask").getUnclippedBoundsInRoot()
        compose.onNodeWithTag("followup-line").assertIsDisplayed()
        compose.onNodeWithText("Look-only", substring = true).assertDoesNotExist()
        val received = compose.onNodeWithText("收到，选「随便，你帮我挑个新口味」。").getUnclippedBoundsInRoot()
        assertTrue("回声应在卡片之后", received.top >= card.bottom)
        // 用户的选择气泡(正文账本里按回答时刻)在卡片之后
        val bubbles = compose.onAllNodesWithText("随便，你帮我挑个新口味").fetchSemanticsNodes().map { it.boundsInRoot.top }
        assertTrue("$bubbles", bubbles.any { it >= card.bottom.value * 0 + compose.onNodeWithTag("interaction-ask").fetchSemanticsNode().boundsInRoot.bottom })
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot().let { bitmap ->
            File(context.getExternalFilesDir(null), "followup-feedback.png").outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            bitmap.recycle()
        }
    }

    /** 0.6.14 之前开始的跟进轮(没有 systemNote,内部指令记成了用户原话):同样只显示弱化的跟进行,不画成用户气泡。 */
    @Test fun legacyFollowupWithoutNoteIsNotAUserBubble() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = ConversationStore(File(context.cacheDir, "followup-legacy-${System.nanoTime()}"))
        val c = "fixture"
        val goal = "Feedback follow-up of 黄焖鸡米饭(中城时代店) order in 淘宝闪购 (me.ele, order -, items 黄焖鸡小份 ×1, expected 16:20). First open the order and read its status."
        store.startTurn(c, Turn(goal, "", "running", runKey = "fb", at = 20_000))
        store.finishTurn(c, "fb", Turn(goal, "骑手正在路上。", "succeeded", runKey = "fb", at = 20_000, endedAt = 25_000))
        val messages = store.bodyMessages(c)
        compose.setContent { HuangerTheme { Column(Modifier.padding(16.dp)) { messages.forEach { BodyMessageBubble(it, c) } } } }
        compose.onNodeWithTag("followup-line").assertIsDisplayed()
        compose.onNodeWithText("问问「黄焖鸡米饭(中城时代店)」吃得怎么样", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Feedback follow-up", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("user-bubble", useUnmergedTree = true).assertDoesNotExist()
    }
}
