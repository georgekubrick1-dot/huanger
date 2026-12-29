package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.takeover.Takeover
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * 0.6.16 吊顶展开抖动:对话页顶部「运行过程」展开、收起的动画全程,正文里看得见的消息在屏幕上不动。
 * 用真的对话页和对话存储(假任务、不联网),停住测试时钟逐帧推进,每帧记下正文各条消息的屏幕位置;
 * 任一条相邻两帧挪了超过 1px 就算抖。已结束 / 在跑、贴底跟随 / 往上翻看各测一遍。
 */
@RunWith(AndroidJUnit4::class)
class CeilingExpandJitterTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private class Actions(val store: ConversationStore, val state: MutableStateFlow<TaskState>) : TaskActions {
        override fun start(goal: String, conversationId: String) {
            store.startTurn(conversationId, Turn(goal, "", "running", runKey = "run-live", at = System.currentTimeMillis()))
            state.value = TaskState.Running(1, "先看京东", tool = "phone_list_apps", narration = "先看京东的价格")
        }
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

    private val answerMark = "回答第"
    private val screenHeight = context.resources.displayMetrics.heightPixels.toFloat()

    /** 正文里(不算吊顶)每条回答的屏幕上下沿,按文字记。 */
    private fun bodyTops(): Map<String, Float> =
        compose.onAllNodes(hasText(answerMark, substring = true) and !hasAnyAncestor(hasTestTag(WORK_PANEL_TAG)), useUnmergedTree = true)
            .fetchSemanticsNodes()
            // 只算真摆在屏幕上的(列表预取、留着备用的项不算)
            .filter { n -> n.layoutInfo.isPlaced && n.boundsInRoot.bottom > 0f && n.boundsInRoot.top < screenHeight }
            .associate { n ->
                val text = n.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }.orEmpty()
                text to n.boundsInRoot.top
            }

    /** 逐帧推进 [frames] 帧,返回每帧正文各条的位置;给了 [shotName] 就在动画中途和结束各截一张(App 外部文件目录 ceiling-jitter/)。 */
    private fun recordFrames(frames: Int = 40, shotName: String? = null): List<Map<String, Float>> = buildList {
        add(bodyTops())
        repeat(frames) { i ->
            compose.mainClock.advanceTimeByFrame()
            add(bodyTops())
            if (shotName != null && (i == 4 || i == frames - 1)) shot("$shotName-f${i + 1}")
        }
    }

    private fun shot(name: String) {
        val dir = File(context.getExternalFilesDir(null), "ceiling-jitter").apply { mkdirs() }
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.let { b ->
            File(dir, "$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            b.recycle()
        }
    }

    /** 相邻两帧同一条消息挪了多少,最大的那一下。 */
    private fun maxJump(frames: List<Map<String, Float>>): Float = frames.zipWithNext().maxOf { (a, b) ->
        a.keys.intersect(b.keys).maxOfOrNull { k -> kotlin.math.abs(a.getValue(k) - b.getValue(k)) } ?: 0f
    }

    private fun headState(): String? = compose.onNodeWithTag(WORK_PANEL_HEAD_TAG).fetchSemanticsNode().config
        .getOrNull(SemanticsProperties.StateDescription)

    /** 点吊顶,逐帧记录;动画走完后放开时钟。返回这一下最大的跳动。 */
    private fun toggleAndMeasure(label: String): Float {
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag(WORK_PANEL_HEAD_TAG).performClick()
        val frames = recordFrames(shotName = label.replace(' ', '-'))
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val jump = maxJump(frames)
        android.util.Log.i("CeilingJitter", "$label: maxJump=${jump}px visible=${frames.first().size} " +
            frames.joinToString(" ") { f -> f.values.minOrNull()?.let { "%.0f".format(it) } ?: "-" })
        return jump
    }

    /** 停住时钟推一条运行进展(新步骤 + 新说明,只进吊顶、不进正文),逐帧记录。返回最大的跳动。 */
    private fun updateAndMeasure(label: String, state: MutableStateFlow<TaskState>, step: Int): Float {
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { state.value = TaskState.Running(step, "第 $step 步", tool = "phone_tap", narration = "第 $step 步:看一下第 $step 家的价格") }
        val frames = recordFrames()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val jump = maxJump(frames)
        android.util.Log.i("CeilingJitter", "$label: maxJump=${jump}px visible=${frames.first().size} " +
            frames.joinToString(" ") { f -> f.values.minOrNull()?.let { "%.0f".format(it) } ?: "-" })
        return jump
    }

    /** 准备一个 14 轮的对话;[running] 时再开一轮在跑的,吊顶留在收起态。返回假任务状态和收尾。 */
    private fun prepare(running: Boolean, scrolledUp: Boolean): Pair<MutableStateFlow<TaskState>, () -> Unit> {
        val dir = File(context.cacheDir, "ceiling-jitter-" + UUID.randomUUID())
        val store = ConversationStore(dir)
        val t0 = System.currentTimeMillis() - 3_600_000
        repeat(14) {
            store.append("c", Turn("问第${it + 1}件事", "${answerMark}${it + 1}件事:写长一点,免得一屏装下所有消息", "succeeded",
                runId = "r$it", at = t0 + it * 10_000L, endedAt = t0 + it * 10_000L + 1))
        }
        val state = MutableStateFlow<TaskState>(TaskState.Idle)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val vm = ChatViewModel(scope, state, MutableStateFlow(Takeover.Stage.None), Actions(store, state), store)
        compose.runOnIdle { vm.openConversation("c") }
        compose.setContent {
            HuangerTheme(reduceMotion = false) {
                ChatScreen(vm, Prerequisites.Check(emptyList()), MutableStateFlow(null), MutableStateFlow(false), reduceMotion = false,
                    onOpenDrawer = {}, openSettings = {})
            }
        }
        compose.waitForIdle()
        if (running) {
            compose.runOnIdle { assertTrue(vm.send("帮我比一下价", Prerequisites.Check(emptyList()))) }
            compose.waitForIdle()
            listOf("再看淘宝的价格", "正在比价").forEachIndexed { i, n ->
                compose.runOnIdle { state.value = TaskState.Running(i + 2, n, tool = "phone_list_apps", narration = n) }
                compose.waitForIdle()
            }
            // 在跑时默认展开:先收起,下面量的是从收起态展开
            compose.waitUntil(5_000) { headState() == "已展开" }
            compose.onNodeWithTag(WORK_PANEL_HEAD_TAG).performClick()
            compose.waitForIdle()
        }
        compose.waitUntil(5_000) { headState() == "已收起" }
        if (scrolledUp) {
            compose.onRoot().performTouchInput { swipeDown(startY = centerY - 200f, endY = centerY + 200f) }
            compose.waitForIdle()
        }
        return state to { scope.cancel(); dir.deleteRecursively() }
    }

    private fun run(running: Boolean, scrolledUp: Boolean) {
        val label = (if (running) "running" else "ended") + "-" + (if (scrolledUp) "scrolled" else "tail")
        val (_, done) = prepare(running, scrolledUp)
        val expand = toggleAndMeasure("$label expand")
        assertTrue("没展开", headState() == "已展开")
        val collapse = toggleAndMeasure("$label collapse")
        assertTrue("没收起", headState() == "已收起")
        done()
        assertTrue("$label 展开时正文跳了 ${expand}px", expand <= 1f)
        assertTrue("$label 收起时正文跳了 ${collapse}px", collapse <= 1f)
    }

    /** 在跑时吊顶 [open] 与否,来了几条进展:正文不动。 */
    private fun updates(open: Boolean, scrolledUp: Boolean) {
        val label = "update-" + (if (open) "open" else "closed") + "-" + (if (scrolledUp) "scrolled" else "tail")
        val (state, done) = prepare(running = true, scrolledUp = scrolledUp)
        if (open) {
            compose.onNodeWithTag(WORK_PANEL_HEAD_TAG).performClick()
            compose.waitUntil(5_000) { headState() == "已展开" }
            compose.waitForIdle()
        }
        // 从第 4 步推到第 11 步:展开时前几条会让吊顶变高,之后到了上限在里面滚
        val jumps = (4..11).map { updateAndMeasure("$label step$it", state, it) }
        done()
        assertTrue("$label 有更新时正文跳了 ${jumps}px", jumps.all { it <= 1f })
    }

    @Test fun updateWhileClosedAtTail() = updates(open = false, scrolledUp = false)
    @Test fun updateWhileClosedScrolledUp() = updates(open = false, scrolledUp = true)
    @Test fun updateWhileOpenAtTail() = updates(open = true, scrolledUp = false)
    @Test fun updateWhileOpenScrolledUp() = updates(open = true, scrolledUp = true)

    @Test fun endedAtTail() = run(running = false, scrolledUp = false)
    @Test fun endedScrolledUp() = run(running = false, scrolledUp = true)
    @Test fun runningAtTail() = run(running = true, scrolledUp = false)
    @Test fun runningScrolledUp() = run(running = true, scrolledUp = true)
}
