package ai.xianhuang.agent.capsule

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.ui.QueryBubble
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 胶囊放大卡片按 17 稿「悬浮面板」的样子:空闲、对话中、干活中、等你处理四种状态,浅色、深色各一张,
 * 截到外部文件目录 capsule-chat-shots/(adb pull 出来人工看)。不登录、不联网。
 */
@RunWith(AndroidJUnit4::class)
class CapsuleChatShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val actions = object : CardActions {
        override fun collapse() {}
        override fun stop(runKey: String) {}
        override fun takeOver(runKey: String) {}
        override fun handControl(runKey: String, on: Boolean) {}
        override fun resume(runKey: String) {}
        override fun answer(runKey: String, text: String) {}
        override fun approve(runKey: String, requestKey: Int) {}
        override fun decline(runKey: String, requestKey: Int) {}
        override fun openHuanger(conversationId: String?) {}
        override fun zoom(on: Boolean) {}
        override fun openInput() {}
        override fun draft(text: String) {}
        override fun send() {}
        override fun freshChat(fresh: Boolean) {}
        override fun loadEarlier() {}
        override fun captureScreen() {}
        override fun dropScreen() {}
    }

    private val ask = "看看我在美团、大众点评和淘宝闪购里的订单，总结我爱吃的口味和价位，帮我点一份今天的午饭外卖。吃完我告诉你喜不喜欢，你记住。"

    private fun thread(answer: String? = null) = CapsuleThreads.build(
        listOf(PastTurn(ai.xianhuang.agent.core.agent.Turn(ask, answer ?: "", "succeeded", runId = "r0"))),
        CapsuleThreads.PAGE, emptyList(),
    )

    private fun shoot(name: String, dark: Boolean, card: CardView, th: ChatThread?) {
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                Box(Modifier.width(375.dp).background(if (dark) Color(0xFF0A0A0A) else Color(0xFFBDB6AE)).testTag("shot")) {
                    CapsuleCard(card, null, false, actions, { if (it == null) null else "1:23" }, thread = th, height = 560.dp)
                }
            }
        }
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "capsule-chat-shots").apply { mkdirs() }
        File(dir, "$name-${if (dark) "dark" else "light"}.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun run(state: TaskState, kind: CapsuleKind, line: String, onScreen: Boolean) =
        CardRun(CapsuleRun("a", "c1", state, goal = "基于历史订单的午餐推荐", onScreen = onScreen), kind, line, System.currentTimeMillis())

    private fun idle(dark: Boolean) = shoot("idle", dark, CardView.Chat("c1", title = "基于历史订单的午餐推荐", current = true),
        thread("看了你最近 20 单：偏爱湘菜和面食，午饭多在 25–35 元。今天给你挑了「蔡林记热干面」，到手 ¥28。"))

    private fun chatting(dark: Boolean) {
        val r = run(TaskState.WaitingInput("现在没法操作手机 App：闲晃里的「设置手机操作」（无线调试配对）没开启。好了告诉我一声；或者选择我先用网页试试看。", listOf("已开启，继续", "改用网页")),
            CapsuleKind.NeedAnswer, "等你回答", onScreen = false)
        val live = r.copy(run = r.run.copy(goal = ask))
        shoot("chatting", dark, CardView.Chat("c1", r, CapsuleCards.content(r)), CapsuleThreads.build(emptyList(), CapsuleThreads.PAGE, listOf(live)))
    }

    private fun working(dark: Boolean) {
        val r = run(TaskState.Running(4, "note", "tap"), CapsuleKind.Running, "提交订单", onScreen = true)
        val card = CardView.Detail(r, CardContent.Working(listOf("打开美团", "看了最近 20 单", "搜「蔡林记热干面」", "提交订单")))
        shoot("working", dark, card, null)
    }

    private fun waiting(dark: Boolean) {
        val r = run(TaskState.WaitingTakeover("payment", "请输入支付密码"), CapsuleKind.NeedTakeover, "需要你：付款", onScreen = true)
        shoot("waiting", dark, CardView.Detail(r, CapsuleCards.content(r)), null)
    }

    @Test fun idleLight() = idle(false)
    @Test fun idleDark() = idle(true)
    @Test fun chattingLight() { chatting(false); userBubbleFitsTheCard() }
    @Test fun chattingDark() = chatting(true)
    @Test fun workingLight() = working(false)
    @Test fun workingDark() = working(true)
    @Test fun waitingLight() = waiting(false)
    @Test fun waitingDark() = waiting(true)

    /** 用户气泡按卡片里那一行的宽限宽([QueryBubble.maxWidth]),不按屏宽。 */
    private fun userBubbleFitsTheCard() {
        val list = compose.onNodeWithTag("capsule-thread").getBoundsInRoot()
        val rowWidth = list.right - list.left
        val bubbles = compose.onAllNodesWithTag("capsule-user-bubble", useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue("没有用户气泡", bubbles.isNotEmpty())
        val b = compose.onAllNodesWithTag("capsule-user-bubble", useUnmergedTree = true)[0].getBoundsInRoot()
        val w = b.right - b.left
        assertTrue("气泡宽 $w 超过 ${QueryBubble.maxWidth(rowWidth)}", w.value <= QueryBubble.maxWidth(rowWidth).value + 1f)
    }
}
