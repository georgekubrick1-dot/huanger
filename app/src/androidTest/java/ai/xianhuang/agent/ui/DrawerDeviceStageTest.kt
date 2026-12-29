package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.agent.Turn
import androidx.compose.ui.test.junit4.createComposeRule
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.takeover.Takeover
import ai.xianhuang.agent.ui.biz.BizTab
import ai.xianhuang.agent.ui.biz.HomeTabBar
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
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
 * 真机/模拟器上人工验收用的「摆台」(0.6.18):把真的对话页 + 左右跟手抽屉、或首页底 Tab 摆满屏,
 * 停 `hold` 毫秒,期间用 adb input 拖、甩、点、按返回,screencap / screenrecord 取证。
 * 参数:`-e dark true|false`、`-e hold <ms>`(默认 120000)。不做断言,也不在 CI 跑(只用 -e class 单点)。
 */
@RunWith(AndroidJUnit4::class)
class DrawerDeviceStageTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val args = InstrumentationRegistry.getArguments()
    private val dark = args.getString("dark") == "true"
    private val hold = args.getString("hold")?.toLongOrNull() ?: 120_000L
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = ConversationStore(File(context.cacheDir, "drawer-stage-" + UUID.randomUUID()))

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

    /**
     * 测试里的动画跟着测试时钟走,单纯 sleep 时钟不动(松手后的开/关动画会停在半路)。
     * 这里按真实时间一帧一帧推时钟,和用户手里的 App 一样流畅地动。
     */
    private fun runInRealTime() {
        compose.mainClock.autoAdvance = false
        val end = System.currentTimeMillis() + hold
        var last = System.nanoTime()
        while (System.currentTimeMillis() < end) {
            Thread.sleep(8)
            val now = System.nanoTime()
            compose.mainClock.advanceTimeBy((now - last) / 1_000_000L)
            last = now
        }
    }

    @Test fun chatWithDrawers() {
        listOf("周末去哪儿吃早茶", "帮我订明早七点的闹钟", "查一下杭州到上海的高铁", "整理本周待办", "给妈妈挑生日礼物", "附近评分高的咖啡馆")
            .forEachIndexed { i, goal -> store.append("stage-$i", Turn(goal, "好的,已经办好了", "succeeded")) }
        val vm = ChatViewModel(
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            MutableStateFlow(TaskState.Idle), MutableStateFlow(Takeover.Stage.None), actions, store,
        )
        compose.setContent {
            HuangerTheme(dark = dark) {
                ChatWithDrawer(
                    vm, Prerequisites.Check(emptyList()), reduceMotion = false,
                    conversations = { store.list() },
                    onMemory = {}, onBrowser = {}, onSettings = {},
                ) { open, history ->
                    ChatScreen(vm, Prerequisites.Check(emptyList()), MutableStateFlow(null), MutableStateFlow(false), reduceMotion = false,
                        onOpenDrawer = open, onOpenHistory = history, openSettings = {})
                }
            }
        }
        compose.waitForIdle()
        runInRealTime()
    }

    @Test fun homeTabBar() {
        compose.setContent {
            HuangerTheme(dark = dark) {
                val bg = if (dark) Color(0xFF151515) else Color(0xFFF5F2EE)
                Box(Modifier.fillMaxSize().background(bg)) {
                    Text("首页内容", Modifier.align(Alignment.Center))
                    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding()) {
                        HomeTabBar(BizTab.Discover, unread = 2, gather = { 0f }, onMeasured = {}, onSelect = {}, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
        compose.waitForIdle()
        runInRealTime()
    }
}
