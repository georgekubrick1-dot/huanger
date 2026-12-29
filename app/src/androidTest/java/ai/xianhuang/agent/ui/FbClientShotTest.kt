package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.core.agent.Interaction
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * XH2-002 / XH1-002 的界面自测(不跑真机任务):按对话页的摆法画出一轮的正文(用户气泡 + [ChatTimeline.entries] 的问答卡片 +
 * 底部 [NeedCard])和顶部 [WorkPanelView],截图到外部文件目录 fb-client-shots/(adb pull 出来人工看)。
 */
@RunWith(AndroidJUnit4::class)
class FbClientShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val answered = Interaction("ask", "从哪里出发?", listOf("家", "公司"), answer = "家", at = 1)
    private val pending = Interaction("ask", "豆豆几点放学?", listOf("16:00", "16:30", "17:00", "其他"), at = 2)

    private fun save(name: String) {
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "fb-client-shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private class Round(val ex: Exchange, val bottom: (@androidx.compose.runtime.Composable () -> Unit)?)
    private var shown by androidx.compose.runtime.mutableStateOf<Round?>(null)
    private var hosted = false

    /** 画一轮:用户的话、正文问答卡片、底部要你做的卡(和 ChatScreen 的 StatusCard 同一张 NeedCard)。 */
    private fun round(ex: Exchange, bottom: (@androidx.compose.runtime.Composable () -> Unit)?) {
        shown = Round(ex, bottom)
        if (hosted) return
        hosted = true
        compose.setContent {
            HuangerTheme(reduceMotion = true) {
                shown?.let { r ->
                    Column(Modifier.width(400.dp).testTag("shot")) {
                        WorkPanelView(r.ex, WorkPanel.mode(r.ex), reduceMotion = true, title = WorkPanel.headTitle(WorkPanel.mode(r.ex), null, 0, r.ex.goal))
                        Column(Modifier.padding(horizontal = 16.dp)) {
                            UserBubble(r.ex.goal, null)
                            ChatTimeline.entries(r.ex).filterIsInstance<TimelineEntry.Ask>().forEach { DecidedCard(it.q, null) }
                            r.bottom?.invoke()
                        }
                    }
                }
            }
        }
    }

    @Test fun pendingAskShowsOnlyTheBottomCard() {
        val ex = Exchange("帮我叫车去接孩子放学", List(4) { StepRow(it + 1, "点击", "", StepState.Ok) },
            ExchangeStatus.NeedsInput(pending.question, pending.options), live = true, startedAt = System.currentTimeMillis(),
            line = "等你回答", interactions = listOf(answered, pending))
        round(ex) {
            NeedCard("需要你回答", pending.question, options = {
                pending.options.forEach { o -> Text(o, Modifier.fillMaxWidth().padding(vertical = 6.dp)) }
            })
        }
        // 正文里只有答过的那一问
        assertEquals(1, compose.onAllNodesWithTag("interaction-ask").fetchSemanticsNodes().size)
        save("xh2-002-pending-ask")
        // 回答以后:问答对出现在正文,底部卡没了
        round(ex.copy(status = ExchangeStatus.Working, line = "去叫车", interactions = listOf(answered, pending.copy(answer = "16:30"))), null)
        assertEquals(2, compose.onAllNodesWithTag("interaction-ask").fetchSemanticsNodes().size)
        save("xh2-002-answered")
    }

    @Test fun pendingConfirmAndTakeover() {
        val confirm = Interaction("confirm", "付款 · 瑞幸咖啡 · ¥19.9", listOf("同意这一次", "不同意"), at = 1)
        round(Exchange("点一杯生椰拿铁", emptyList(), ExchangeStatus.NeedsConfirmation("要你同意:付款", "瑞幸咖啡 ¥19.9", 1), live = true,
            startedAt = System.currentTimeMillis(), interactions = listOf(confirm))) { NeedCard("要你同意:付款", "瑞幸咖啡 ¥19.9") }
        assertEquals(0, compose.onAllNodesWithTag("interaction-confirm").fetchSemanticsNodes().size)
        save("xh2-002-pending-confirm")
        val takeover = Interaction("takeover", "请输入支付密码", listOf("我来操作", "已完成，交回", "跳过"), at = 1)
        round(Exchange("叫车", emptyList(), ExchangeStatus.NeedsTakeover("payment", "请输入支付密码"), live = true,
            startedAt = System.currentTimeMillis(), interactions = listOf(takeover))) { NeedCard("需要你处理:付款", "请输入支付密码") }
        assertEquals(0, compose.onAllNodesWithTag("interaction-takeover").fetchSemanticsNodes().size)
        save("xh2-002-pending-takeover")
    }

    @Test fun livePanelLeadsWithTaskName() {
        val steps = List(5) { StepRow(it + 1, "点击", "", StepState.Ok) }
        val ex = Exchange("帮我叫一辆车去中山公园，比一下滴滴和高德", steps, ExchangeStatus.Working, live = true,
            startedAt = System.currentTimeMillis() - 59_000, line = "点终点输入框", runId = "r1")
        compose.setContent {
            HuangerTheme(reduceMotion = true) {
                Box(Modifier.width(400.dp).height(220.dp).testTag("shot")) {
                    Column {
                        WorkPanelView(ex, WorkPanel.Mode.Live, reduceMotion = true, title = "叫车比价")
                        WorkPanelView(ex, WorkPanel.Mode.Live, reduceMotion = true, title = WorkPanel.headTitle(WorkPanel.Mode.Live, null, 0, ex.goal),
                            stateKey = "b")
                    }
                }
            }
        }
        save("xh1-002-live-panel")
    }
}
