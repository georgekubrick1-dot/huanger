package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.takeover.Takeover
import android.graphics.Bitmap
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * 历史记录搜索(移植自上游 Mika #459/#494/#566):标题、正文命中;没有结果的说明;清空回到列表;
 * 点正文命中打开那个对话并滚到、高亮那条消息。独立临时对话目录,不登录、不联网、不发任务。
 */
@RunWith(AndroidJUnit4::class)
class HistorySearchUiTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = ConversationStore(File(context.cacheDir, "history-search-test-" + UUID.randomUUID()))

    private val actions = object : TaskActions {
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

    private fun vm() = ChatViewModel(
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        MutableStateFlow(TaskState.Idle), MutableStateFlow(Takeover.Stage.None), actions, store,
    )

    private fun shot(name: String) {
        val dir = File(context.getExternalFilesDir(null), "0614-search").apply { mkdirs() }
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot().let { b ->
            File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            b.recycle()
        }
    }

    private fun awaitTag(tag: String, text: String? = null) {
        compose.waitUntil(5_000) {
            val m = if (text == null) hasTestTag(tag) else hasTestTag(tag) and hasText(text, substring = true)
            compose.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() || compose.onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun searchesTitleAndBodyAndJumpsToTheMessage() {
        // 长对话:命中的那条在很前面,打开后默认停在末尾看不到它
        val t0 = System.currentTimeMillis() - 3_600_000
        store.append("a", Turn("帮我订去杭州的票", "高铁票已经买好,G7311 二等座", "succeeded", at = t0, endedAt = t0 + 1))
        repeat(12) { store.append("a", Turn("再问第${it + 1}件事", "第${it + 1}件事的回答,随便写长一点免得一屏装下", "succeeded", at = t0 + (it + 1) * 10_000L, endedAt = t0 + (it + 1) * 10_000L + 1)) }
        store.setTitle("a", "杭州出行")
        store.append("b", Turn("查天气", "明天晴", "succeeded"))
        val vm = vm()
        compose.setContent {
            ChatWithDrawer(
                vm, Prerequisites.Check(emptyList()), reduceMotion = true,
                conversations = { store.list() }, conversationChanges = store.changes, conversationTitle = store::title,
                onMemory = {}, onBrowser = {}, onSettings = {}, search = store.search,
            ) { open, history ->
                ChatScreen(vm, Prerequisites.Check(emptyList()), MutableStateFlow(null), MutableStateFlow(false), reduceMotion = true,
                    onOpenDrawer = open, onOpenHistory = history, openSettings = {})
            }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("历史记录").performClick()
        awaitTag("history-search")

        // 标题命中
        compose.onNodeWithTag("history-search").performClick().performTextInput("杭州")
        compose.onNodeWithTag("history-search").performImeAction()
        awaitTag("search-row", "杭州出行")
        compose.onNodeWithText("搜索结果").assertExists()

        // 正文命中:片段里是那条回答,不是原始 JSON
        compose.onNodeWithTag("history-search").performTextReplacement("G7311")
        compose.onNodeWithTag("history-search").performImeAction()
        awaitTag("search-snippet", "G7311")
        compose.onNode(hasTestTag("search-row") and hasText("杭州出行", substring = true)).assert(hasText("二等座", substring = true))
        compose.waitForIdle()
        shot("01-body-hit")

        // 原始字段、状态码搜不到
        compose.onNodeWithTag("history-search").performTextReplacement("succeeded")
        compose.onNodeWithTag("history-search").performImeAction()
        awaitTag("history-search-empty")
        shot("02-empty")

        // 清空回到话题列表
        compose.onNodeWithTag("history-search-clear").performClick()
        compose.onNodeWithTag("history-search-clear").assertDoesNotExist()
        awaitTag("topic-row")

        // 点正文命中:打开对话,滚到那条并高亮
        compose.onNodeWithTag("history-search").performTextReplacement("G7311")
        compose.onNodeWithTag("history-search").performImeAction()
        awaitTag("search-snippet", "G7311")
        compose.onNode(hasTestTag("search-row") and hasText("杭州出行", substring = true)).performClick()
        compose.waitUntil(5_000) { vm.ui.value.conversationId == "a" }
        awaitTag("jump-highlight")
        compose.onNode(hasTestTag("jump-highlight"), useUnmergedTree = true).assert(hasAnyDescendant(hasText("G7311", substring = true)))
        compose.onNodeWithText("高铁票已经买好,G7311 二等座", substring = true).assertExists()
        shot("03-jumped-highlight")
        // 高亮约 1.8 秒后消失
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("jump-highlight"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
    }
}
