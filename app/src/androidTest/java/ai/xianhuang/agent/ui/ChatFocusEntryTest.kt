package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.takeover.Takeover
import ai.xianhuang.agent.ui.biz.ReminderRow
import android.graphics.Bitmap
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * 0.7.2.1 chat-focus(0721 线上「交物业费」):从晃儿通知的一条提醒点进对话,滚到建这条提醒的那条回复并闪烁,
 * 不停在末尾。长对话、提醒那一条在很前面;入口走的是和晃儿通知页同一个定位串(ReminderRow.Local.focus)和统一入口 openAt。
 * 独立临时对话目录,不登录、不联网、不发任务。
 */
@RunWith(AndroidJUnit4::class)
class ChatFocusEntryTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = ConversationStore(File(context.cacheDir, "chat-focus-test-" + UUID.randomUUID()))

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

    private fun shot(name: String) {
        val dir = File(context.getExternalFilesDir(null), "0721-chat-focus").apply { mkdirs() }
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot().let { b ->
            File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            b.recycle()
        }
    }

    @Test fun reminderNoticeScrollsToTheCreatingReplyAndFlashes() {
        val t0 = System.currentTimeMillis() - 86_400_000
        val created = "已经帮你建好了：明天 11:00 提醒你交物业费。到点时你会收到这句：「该交物业费了，记得去缴费哦。」"
        store.append("c", Turn("明天11点提醒我交物业费", created, "succeeded", runKey = "k-create", at = t0, endedAt = t0 + 1))
        repeat(12) {
            val at = t0 + (it + 1) * 60_000L
            store.append("c", Turn("经期第${it + 1}个问题", "经期第${it + 1}个回答,随便写长一点免得一屏装下", "succeeded", runKey = "k-$it", at = at, endedAt = at + 1))
        }
        store.append("other", Turn("别的", "别的回答", "succeeded"))
        val vm = ChatViewModel(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            MutableStateFlow(TaskState.Idle), MutableStateFlow(Takeover.Stage.None), actions, store)
        compose.setContent {
            ChatScreen(vm, Prerequisites.Check(emptyList()), MutableStateFlow(null), MutableStateFlow(false), reduceMotion = false,
                onOpenDrawer = {}, onOpenHistory = {}, openSettings = {})
        }
        compose.runOnIdle { vm.openConversation("other") }
        compose.waitForIdle()
        // 晃儿通知页那一条(0.6.17 起提醒送达只记在晃儿通知里,对话里没有送达那一轮)
        val row = ReminderRow.Local("t1", "c", "该交物业费了，记得去缴费哦。", t0 + 86_400_000, originRun = "k-create")
        compose.runOnIdle { assertTrue(vm.openAt("c", row.focus())) }
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("jump-flash"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasTestTag("jump-flash"), useUnmergedTree = true).assert(hasAnyDescendant(hasText("该交物业费了", substring = true)))
        shot("01-notice-flash")
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("jump-flash"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
    }
}
