package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.takeover.Takeover
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * 从侧栏进记忆等页面再退回对话页,侧栏不闪(0.6.14「退出之后侧边栏闪一下」):
 * 点入口那一刻侧栏不先关上(否则新页面出来前露出一帧关着侧栏的对话页),
 * 退回来第一帧侧栏就停在打开的位置,之后也不动。页面结构照 MainActivity:对话页放在 SaveableStateProvider 里。
 */
@RunWith(AndroidJUnit4::class)
class DrawerReturnUiTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = ConversationStore(File(context.cacheDir, "drawer-return-test-" + UUID.randomUUID()))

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
        val dir = File(context.getExternalFilesDir(null), "0614-drawer-return").apply { mkdirs() }
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot().let { b ->
            File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            b.recycle()
        }
    }

    /** 当前帧里侧栏的左边;对话页不在(记忆页盖着)时为 null。 */
    private fun drawerLeft(): Dp? =
        compose.onAllNodesWithTag("drawer").fetchSemanticsNodes().takeIf { it.isNotEmpty() }
            ?.let { compose.onNodeWithTag("drawer").getUnclippedBoundsInRoot().left }

    @Test fun drawerDoesNotFlashWhenLeavingOrReturning() {
        val vm = ChatViewModel(
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            MutableStateFlow(TaskState.Idle), MutableStateFlow(Takeover.Stage.None), actions, store,
        )
        val nav = NavStack()
        compose.setContent {
            val states = rememberSaveableStateHolder()
            when (nav.current) {
                Route.Chat -> states.SaveableStateProvider(Route.Chat.name) {
                    ChatWithDrawer(
                        vm, Prerequisites.Check(emptyList()), reduceMotion = false,
                        conversations = { store.list() },
                        onMemory = { nav.enterFromDrawer { nav.push(Route.Memory) } },
                        onBrowser = {}, onSettings = {},
                        reopen = nav.reopenDrawer, onReopened = nav::drawerReopened,
                    ) { open, history ->
                        ChatScreen(vm, Prerequisites.Check(emptyList()), MutableStateFlow(null), MutableStateFlow(false), reduceMotion = false,
                            onOpenDrawer = open, onOpenHistory = history, openSettings = {})
                    }
                }
                else -> Box(Modifier.fillMaxSize().background(Color.White).testTag("memory-page")) { Text("记忆") }
            }
        }
        compose.waitForIdle()
        // 跟手抽屉(0.6.18,FollowDrawerHost):关着的侧栏透明且清空语义,无障碍读不到、按 tag 也找不到
        assertNull("关着的侧栏不该留在语义树里", drawerLeft())
        compose.onNode(hasContentDescription("菜单")).performClick()
        compose.waitForIdle()
        val openLeft = drawerLeft()
        assertNotNull("点菜单后侧栏打开、能被无障碍读到", openLeft)
        openLeft!!
        // 打开后侧栏在屏幕左边(原来的「比关着时更靠右」:关着时现在没有节点可比,改成比绝对位置)
        assertEquals("侧栏打开后贴着左边", 0f, openLeft.value, 1f)

        // 进记忆:逐帧看,对话页还在的每一帧侧栏都开着,不先关上
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("drawer-memory").performClick()
        repeat(10) {
            compose.mainClock.advanceTimeByFrame()
            drawerLeft()?.let { left -> assertEquals("进页面第 ${it + 1} 帧侧栏挪了", openLeft, left) }
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNodeWithTag("memory-page").assertExists()

        // 返回:第一帧侧栏就在打开的位置,之后不重放动画
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { nav.back() }
        repeat(20) {
            compose.mainClock.advanceTimeByFrame()
            assertEquals("返回第 ${it + 1} 帧侧栏不在打开的位置", openLeft, drawerLeft())
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertFalse(nav.reopenDrawer)
        assertEquals(openLeft, drawerLeft())
        shot("01-returned-drawer-open")
    }
}
