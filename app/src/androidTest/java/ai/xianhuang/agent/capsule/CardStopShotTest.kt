package ai.xianhuang.agent.capsule

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.core.agent.GateReason
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.gate.ConfirmationRequest
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.ui.Exchange
import ai.xianhuang.agent.ui.ExchangeStatus
import ai.xianhuang.agent.ui.StepRow
import ai.xianhuang.agent.ui.StepState
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 0.7.1 悬浮大窗停止键:进行中各子状态(运行中、等同意、等解锁/暂停、问你、等接管、对话卡片里显示中间结果)
 * 浅色、深色各一张,截到外部文件目录 card-stop-shots/(adb pull 出来人工看)。不登录、不联网。
 */
@RunWith(AndroidJUnit4::class)
class CardStopShotTest {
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

    /** 假的一块虚拟屏画面:浅灰底上几条色块,像个购物页。 */
    private val frame: Bitmap = Bitmap.createBitmap(270, 585, Bitmap.Config.ARGB_8888).apply {
        val c = Canvas(this)
        c.drawColor(0xFFF2F2F2.toInt())
        val p = Paint()
        p.color = 0xFFFF6A00.toInt(); c.drawRect(0f, 0f, 270f, 60f, p)
        p.color = 0xFFDDDDDD.toInt()
        for (i in 0 until 6) c.drawRect(14f, 80f + i * 82f, 256f, 150f + i * 82f, p)
    }

    private val steps = Exchange(
        "买两支牙膏", listOf("打开淘宝", "点搜索框", "输入「牙膏」", "看搜索结果").map { StepRow(1, it, "", StepState.Ok) }, ExchangeStatus.Working, live = true,
    )

    private fun run(state: TaskState, kind: CapsuleKind, line: String, onScreen: Boolean = true) =
        CardRun(CapsuleRun("a", "c-a", state, goal = "买两支牙膏", exchange = steps, onScreen = onScreen), kind, line, startedAt = 0L)

    private val cases: List<Pair<String, CardRun>> = listOf(
        "1-running" to run(TaskState.Running(4, "在挑", "tap"), CapsuleKind.Running, "挑销量高的"),
        "2-confirm" to run(TaskState.WaitingConfirmation(ConfirmationRequest(IrrevAction.order, "某某旗舰店", "两支牙膏", "¥19.9", "com.taobao.taobao")), CapsuleKind.NeedConfirm, "要你同意：下单"),
        "3-held-unlock" to run(TaskState.Held(GateReason("locked", "等你解锁手机", resumable = false)), CapsuleKind.Held, "等你解锁手机"),
        "4-paused" to run(TaskState.Held(GateReason("paused", "你在主屏上用这个 App，先停一下", resumable = true)), CapsuleKind.Held, "暂停中"),
        "5-question" to run(TaskState.WaitingInput("要黑人还是云南白药？", listOf("黑人", "云南白药")), CapsuleKind.NeedAnswer, "问你"),
        "6-takeover" to run(TaskState.WaitingTakeover("login", "请登录淘宝"), CapsuleKind.NeedTakeover, "需要你：登录"),
        "7-chat-running" to run(TaskState.Running(4, "在整理", "think"), CapsuleKind.Running, "在整理结果", onScreen = false),
    )

    private fun shoot(dark: Boolean) {
        var name = ""
        var card: CardView? = null
        val state = androidx.compose.runtime.mutableStateOf<CardView?>(null)
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                Box(Modifier.background(if (dark) Color(0xFF101010) else Color(0xFFE9E6E1)).padding(8.dp).testTag("shot")) {
                    state.value?.let { CapsuleCard(it, frame, false, actions, { "0:42" }, height = 560.dp) }
                }
            }
        }
        for ((n, r) in cases) {
            name = n
            card = CapsuleCards.of(listOf(r), null)
            compose.runOnIdle { state.value = card }
            compose.waitForIdle()
            val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
            val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "card-stop-shots").apply { mkdirs() }
            File(dir, "$name-${if (dark) "dark" else "light"}.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test fun light() = shoot(false)
    @Test fun dark() = shoot(true)
}
