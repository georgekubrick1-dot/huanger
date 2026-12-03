package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.takeover.Takeover
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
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
 * 0.6.16.2 新对话首条消息:新对话里发出第一条,它出现在对话流最底下(输入栏上面),不停在顶部被展开着的「运行过程」挡住;
 * 后面的内容(晃儿正在写的回复)变多时,它跟着一点点往上顶。浅色、深色各一遍,截图在 App 外部文件目录 newchat-rise/。
 */
@RunWith(AndroidJUnit4::class)
class NewChatRiseTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val goal = "帮我比一下三家超市的鸡蛋价格"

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

    private fun shot(name: String) {
        compose.waitForIdle()
        val dir = File(context.getExternalFilesDir(null), "newchat-rise").apply { mkdirs() }
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.let { b ->
            File(dir, "$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            b.recycle()
        }
    }

    /** 正文里(不算顶部运行过程)用户那条消息在屏幕上的位置。 */
    private fun userBubble(): Rect = compose.onAllNodes(hasText(goal) and !hasAnyAncestor(hasTestTag(WORK_PANEL_TAG)), useUnmergedTree = true)
        .fetchSemanticsNodes().first { it.layoutInfo.isPlaced }.boundsInRoot

    private fun panel(): Rect = compose.onNodeWithTag(WORK_PANEL_TAG).fetchSemanticsNode().boundsInRoot
    private fun composerTop(): Float = compose.onNodeWithTag("composer-field", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
    private fun headState(): String? = compose.onNodeWithTag(WORK_PANEL_HEAD_TAG).fetchSemanticsNode().config
        .getOrNull(SemanticsProperties.StateDescription)

    private fun run(dark: Boolean) {
        val tag = if (dark) "dark" else "light"
        val dir = File(context.cacheDir, "newchat-rise-" + UUID.randomUUID())
        val store = ConversationStore(dir)
        val state = MutableStateFlow<TaskState>(TaskState.Idle)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val vm = ChatViewModel(scope, state, MutableStateFlow(Takeover.Stage.None), Actions(store, state), store)
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                ChatScreen(vm, Prerequisites.Check(emptyList()), MutableStateFlow(null), MutableStateFlow(false), reduceMotion = true,
                    onOpenDrawer = {}, openSettings = {})
            }
        }
        compose.waitForIdle()
        try {
            compose.runOnIdle { assertTrue(vm.send(goal, Prerequisites.Check(emptyList()))) }
            compose.waitForIdle()
            listOf("再看淘宝的价格", "再看美团的价格").forEachIndexed { i, n ->
                compose.runOnIdle { state.value = TaskState.Running(i + 2, n, tool = "phone_list_apps", narration = n) }
                compose.waitForIdle()
            }
            // 在跑时运行过程默认展开:这时它盖住的那一块最大
            compose.waitUntil(5_000) { headState() == "已展开" }
            compose.waitForIdle()
            shot("newchat-first-$tag")
            val first = userBubble()
            val p = panel()
            val bottom = composerTop()
            android.util.Log.i("NewChatRise", "$tag first=$first panel=$p composerTop=$bottom")
            assertTrue("$tag 第一条被顶部运行过程挡住了:消息 $first,运行过程 $p", first.top >= p.bottom)
            // 贴底:消息在运行过程下沿和输入栏之间的下半段(修复前它紧贴在顶部那一行下面)
            assertTrue("$tag 第一条没有贴底:消息 $first,运行过程下沿 ${p.bottom},输入栏 $bottom",
                first.center.y > (p.bottom + bottom) / 2 && first.bottom <= bottom)

            // 晃儿的回复一点点写出来:第一条往上顶,不往下掉
            var prev = first.top
            var text = ""
            repeat(8) { i ->
                text += "第${i + 1}家超市的鸡蛋价格我看过了,这一段话写长一点,让回复占好几行。"
                compose.runOnIdle { state.value = TaskState.Running(4, "整理价格", narration = "整理价格", preview = text) }
                compose.waitForIdle()
                val now = runCatching { userBubble().top }.getOrNull() ?: return@repeat // 顶出屏幕了:后面被挡是可以的
                assertTrue("$tag 回复变长时第一条往下掉了:$prev → $now", now <= prev + 1f)
                prev = now
                if (i == 2) shot("newchat-grow-$tag")
            }
            assertTrue("$tag 回复变长了第一条却没往上顶:${first.top} → $prev", prev < first.top - 50f)
            shot("newchat-grown-$tag")
        } finally {
            scope.cancel(); dir.deleteRecursively()
        }
    }

    @Test fun light() = run(dark = false)
    @Test fun dark() = run(dark = true)
}
