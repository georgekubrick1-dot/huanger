package ai.xianhuang.agent.ui

import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.settings.AccessibilityState
import ai.xianhuang.agent.core.shell.BuiltinShellStatus
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.settings.SystemStatus
import ai.xianhuang.agent.takeover.Takeover
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

/**
 * 只在 debug 包里有:整页对照 Figma「09 · 决策卡」「08 · 首页对话」,渲染的是真实的 [ChatScreen] 和真实的 [ChatViewModel]
 * (同一套顶栏、对话流、StatusCard、输入栏、HomeBackground)。只把任务状态、接管进度换成假的流,任务动作全是空操作,
 * 对话存在 cacheDir 下的临时目录:不发网络、不起任务、不碰别的 App。
 *
 *   adb shell am start -n xianhuang.mobile/ai.xianhuang.agent.ui.ChatPageFixtureActivity --es scene decision-empty
 *   scene:decision-empty | decision-picked | decision-free | takeover-waiting | takeover-handed
 *         | thinking(等模型回答的占位气泡;再 --ez reply true 时 3 秒后开始出字,原位替换)
 *   顶栏晃儿形象:mood-thinking | mood-speaking | mood-operating | mood-done | mood-failed | mood-stopping | mood-stopped
 *   | mood-sequence(一轮走一遍:思考→输出→操作→等你→思考→完成,每 2.5 秒换一个);mood- 场景按系统动画设置放动画
 *   handback-order(0.6.18.1):接管 → 交回(「你已交回，晃儿继续」)→ 晃儿接着说两段话、再问你一句;
 *   交回那一行应排在交回之后的话和卡片上面(修复前一直停在最底下)。再 --ez again true 时同一轮再接管、交回一次。
 *   深浅色跟系统(cmd uimode night yes|no),和真实对话页一样。
 */
class ChatPageFixtureActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val scene = intent.getStringExtra("scene") ?: "decision-empty"
        val state = MutableStateFlow<TaskState>(TaskState.Idle)
        val stage = MutableStateFlow(Takeover.Stage.None)
        val store = ConversationStore(File(cacheDir, "fx-conv").also { it.deleteRecursively(); it.mkdirs() })
        val handControl = MutableStateFlow(false)
        val vm = if (scene == "handback-order") ChatViewModel(scope, state, stage, NoopActions, store, liveRunId = { HANDBACK_RUN })
            else ChatViewModel(scope, state, stage, NoopActions, store)
        val check = Prerequisites.check(SystemStatus(34, BuiltinShellStatus.Running, AccessibilityState.On, notificationsAllowed = true), hasMainModel = true)
        // 和真实流程一样:输入栏发出一句 → 任务在跑 → 停下来问你 / 要你接管
        vm.send(if (scene.startsWith("takeover") || scene == "handback-order") TAKEOVER_GOAL else DECISION_GOAL, check)
        state.value = TaskState.Running(34, "phone_observe", "phone_observe")
        when {
            scene == "thinking" -> {
                state.value = TaskState.Running(0, "")
                if (intent.getBooleanExtra("reply", false)) scope.launch {
                    kotlinx.coroutines.delay(3000)
                    val text = "中午可以试试楼下那家牛肉面，步行五分钟，人均二十五。"
                    for (n in 2..text.length step 2) { state.value = TaskState.Running(0, "", preview = text.take(n)); kotlinx.coroutines.delay(120) }
                }
            }
            // 顶栏晃儿形象(0.6.18):真实的执行层状态流过 ChatViewModel,顶栏按 HuangerMoods 换样子
            scene == "mood-thinking" -> state.value = TaskState.Running(35, "")
            scene == "mood-speaking" -> state.value = TaskState.Running(35, "", preview = "中午可以吃点清淡的，我先看看附近")
            scene == "mood-operating" -> state.value = TaskState.Running(35, "打开美团", "phone_launch_app")
            scene == "mood-done" -> state.value = TaskState.Succeeded("推荐附近的「老街面馆」，步行 5 分钟。")
            scene == "mood-failed" -> state.value = TaskState.Failed("美团打不开", ai.xianhuang.agent.core.agent.FailKind.Environment)
            scene == "mood-stopping" -> state.value = TaskState.Running(0, ai.xianhuang.agent.i18n.tr(ai.xianhuang.agent.R.string.task_stopping))
            scene == "mood-stopped" -> state.value = TaskState.Cancelled
            // 一轮完整走一遍(录屏用):思考 → 输出 → 操作 → 等你 → 思考 → 完成
            scene == "mood-sequence" -> scope.launch {
                val seq = listOf<TaskState>(
                    TaskState.Running(35, ""), TaskState.Running(35, "", preview = "中午可以吃点清淡的"),
                    TaskState.Running(36, "打开美团", "phone_launch_app"),
                    TaskState.WaitingInput(DecisionCardFixtureActivity.QUESTION, DecisionCardFixtureActivity.OPTIONS),
                    TaskState.Running(37, ""), TaskState.Succeeded("推荐附近的「老街面馆」，步行 5 分钟。"),
                )
                kotlinx.coroutines.delay(1500)
                for (s in seq) { state.value = s; kotlinx.coroutines.delay(2500) }
            }
            scene == "handback-order" -> scope.launch { handbackOrder(store, vm, state, handControl, intent.getBooleanExtra("again", false)) }
            scene.startsWith("takeover") -> {
                state.value = TaskState.WaitingTakeover("", DecisionCardFixtureActivity.TAKEOVER_TEXT)
                if (scene == "takeover-handed") stage.value = Takeover.Stage.HandedOver
            }
            else -> state.value = TaskState.WaitingInput(DecisionCardFixtureActivity.QUESTION, DecisionCardFixtureActivity.OPTIONS)
        }
        // 「自由回答」那张:把稿子那句放进剪贴板,adb 点「其他」输入框后发 KEYCODE_PASTE 填进去(真实输入框、真实粘贴)
        if (scene == "decision-free") (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
            .setPrimaryClip(android.content.ClipData.newPlainText("fx", DecisionCardFixtureActivity.FREE))
        setContent {
            // 晃儿形象的场景要看动画:按系统动画设置;其余场景照旧关动画好截图
            val reduce = if (scene.startsWith("mood-")) ai.xianhuang.agent.ui.theme.animationsOff(this) else true
            HuangerTheme(reduceMotion = reduce) {
                ChatScreen(
                    vm = vm, check = check,
                    frames = MutableStateFlow<Bitmap?>(null), webOpen = MutableStateFlow(false),
                    reduceMotion = reduce, onOpenDrawer = {}, openSettings = {},
                    handControlFlow = handControl,
                )
            }
        }
    }

    /**
     * 照真机的先后走一遍:晃儿说一句 → 你接管(小窗「我来操作」,开着「你在操作，晃儿已暂停」)→ 交回 →
     * 晃儿接着报进度、回话,再问你一句。正文按发生的时刻写进对话的正文账本(和执行层发布的一样)。
     */
    private suspend fun handbackOrder(
        store: ConversationStore, vm: ChatViewModel, state: MutableStateFlow<TaskState>, handControl: MutableStateFlow<Boolean>, again: Boolean,
    ) {
        val cid = vm.ui.value.conversationId ?: return
        var seq = 100L
        fun say(id: String, text: String) {
            store.appendBody(cid, listOf(ai.xianhuang.agent.chat.BodyMessage("fx-$id", System.currentTimeMillis(), seq++, cid, HANDBACK_RUN, "progress", text)))
        }
        kotlinx.coroutines.delay(600)
        say("opening", "好的，我先打开茶百道小程序，找到杨枝甘露。")
        kotlinx.coroutines.delay(800)
        handControl.value = true
        kotlinx.coroutines.delay(2500)
        handControl.value = false
        kotlinx.coroutines.delay(2000)
        say("progress", "收到，我接着来：已经选好「杨枝甘露 · 大杯 · 少冰」，正在核对优惠券。")
        kotlinx.coroutines.delay(1200)
        say("reply", "优惠后 7.9 元，和你说的一致。下单前还要你确认一下。")
        if (again) {
            kotlinx.coroutines.delay(1200)
            handControl.value = true
            kotlinx.coroutines.delay(2500)
            handControl.value = false
            kotlinx.coroutines.delay(2000)
            say("reply2", "地址我也帮你确认了：公司前台。")
        }
        kotlinx.coroutines.delay(1200)
        state.value = TaskState.WaitingInput("确认下单这杯 7.9 元的杨枝甘露吗？", listOf("下单", "先不要"))
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private object NoopActions : TaskActions {
        override fun start(goal: String, conversationId: String) {}
        override fun cancel() {}
        override fun resume() {}
        override fun takeOver() {}
        override fun handBack() {}
        override fun finishedMyself() {}
        override fun skip() {}
        override fun answer(text: String) {}
        override fun approve(key: Int) {}
        override fun decline(key: Int) {}
    }

    private companion object {
        const val DECISION_GOAL = "今天中午吃什么？"
        const val TAKEOVER_GOAL = "帮我点一杯7块9的，茶百道杨枝甘露。"
        const val HANDBACK_RUN = "fx-run-handback"
    }
}
