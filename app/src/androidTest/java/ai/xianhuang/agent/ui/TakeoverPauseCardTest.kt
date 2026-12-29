package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ai.xianhuang.agent.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 「你在操作，晃儿已暂停」那张卡(0.6.16.2):接管 → 交回卡收成一行;接管中点「继续」= 交回;「取消任务」随时能点;
 * 和没答的决策卡并存时两张各管各的;杀进程重开后按记下的结局画。用对话页同一套 [TakeoverPause.marks]、[pausedMarkItem]、[pausedCardItems] 和 [CardLedger]。
 */
@RunWith(AndroidJUnit4::class)
class TakeoverPauseCardTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val why get() = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.gate_user_on_page)
    private val run = "r1"

    /**
     * 宿主:照真机的样子模拟执行层和小窗。[takeOver] = 小窗接管(TaskRun.handControl(true) + TaskGate.onUserOnPage);
     * 执行层显示「你在操作，晃儿已暂停」只在关卡还拦着、晃儿没在问你的时候(问你时执行层状态是「等你回答」);
     * 卡上的「继续」走 TaskRun.resume 的分支([TakeoverPause.resumeHandsBack] 时等于交回,否则只放开关卡)。
     * 卡按 TakeoverPause.sync 记进账本再画,和 ChatScreen 一样。
     */
    private class Host(val ledger: CardLedger) {
        var handControl by mutableStateOf(false)
        var gateOpen by mutableStateOf(false)
        var taskActive by mutableStateOf(true)
        var question by mutableStateOf<String?>(null)
        val calls = mutableListOf<String>()
        fun takeOver() { handControl = true; gateOpen = false }
        val execPaused get() = handControl && !gateOpen && question == null && taskActive
        fun resume() {
            calls += "resume"
            if (TakeoverPause.resumeHandsBack(handControl, recording = false)) handControl = false else gateOpen = true
        }
    }

    /**
     * 对话页里这一轮的暂停卡,照 ChatScreen 的两处:0.6.18.1(d4c200db8)起记下了交回时刻的那一行
     * 按 [TakeoverPause.marks] 排进对话流(bodyRows 的 mark 行,用 [pausedMarkItem] 画),
     * [pausedCardItems] 只画没记时刻的旧记录和此刻开着的那张。
     */
    private fun androidx.compose.foundation.lazy.LazyListScope.pausedRows(
        records: List<CardRecord>, live: Boolean, onResume: () -> Unit, onCancel: () -> Unit,
    ) {
        TakeoverPause.marks(run, records, live, why).forEach { m ->
            records.firstOrNull { it.id == m.key }?.let { pausedMarkItem(it, why) }
        }
        pausedCardItems(0, run, records, live, why, onResume = onResume, onCancel = onCancel)
    }

    private fun show(host: Host, dark: Boolean = false) = compose.setContent {
        val records by host.ledger.records.collectAsState()
        val live = host.taskActive && TakeoverPause.live(host.handControl, recording = false, pausedForUserOnPage = host.execPaused)
        androidx.compose.runtime.SideEffect {
            TakeoverPause.sync(host.ledger, "c", run, host.taskActive, if (live) run else null, why)
        }
        HuangerTheme(dark = dark, reduceMotion = true) {
            LazyColumn {
                host.question?.let { q ->
                    item("ask") {
                        DecisionCard(listOf(DecisionItem("决策 · 叫外卖打车", q, listOf("已付款成功", "还没付款"),
                            onPick = { host.calls += "answer:$it"; host.question = null }, onFree = {})))
                    }
                }
                pausedRows(records["c"].orEmpty().filter { it.kind == TakeoverPause.KIND }, live,
                    onResume = host::resume,
                    onCancel = { host.calls += "cancel"; host.taskActive = false })
            }
        }
    }

    @Test fun handingBackFromThePipFoldsTheCard() {
        val host = Host(CardLedger(null))
        host.takeOver()
        show(host, dark = true)
        compose.onNodeWithTag(TAKEOVER_PAUSED_LIVE).assertExists()
        compose.onNodeWithText("继续").assertIsEnabled()
        compose.onNodeWithText("取消任务").assertIsEnabled()
        // 小窗上点「交回」
        host.handControl = false
        compose.waitForIdle()
        compose.onNodeWithTag(TAKEOVER_PAUSED_LIVE).assertDoesNotExist()
        compose.onNodeWithTag(TAKEOVER_HANDED_BACK_LINE).assertExists()
        compose.onNodeWithText("你已交回，晃儿继续").assertExists()
    }

    @Test fun continueOnTheCardHandsBack() {
        val host = Host(CardLedger(null))
        host.takeOver()
        show(host)
        compose.onNodeWithText("继续").performClick()
        compose.waitForIdle()
        assertEquals(listOf("resume"), host.calls)
        compose.onNodeWithTag(TAKEOVER_PAUSED_LIVE).assertDoesNotExist()
        compose.onNodeWithTag(TAKEOVER_HANDED_BACK_LINE).assertExists()
    }

    @Test fun cancelIsAlwaysClickableAndLeavesNoCard() {
        val host = Host(CardLedger(null))
        host.takeOver()
        show(host)
        compose.onNodeWithText("取消任务").performClick()
        compose.waitForIdle()
        assertEquals(listOf("cancel"), host.calls)
        compose.onNodeWithTag(TAKEOVER_PAUSED_LIVE).assertDoesNotExist()
        compose.onNodeWithTag(TAKEOVER_HANDED_BACK_LINE).assertDoesNotExist()
        compose.onNodeWithTag("paused-card").assertDoesNotExist()
    }

    @Test fun coexistsWithAnUnansweredDecision() {
        // 截图里的情形:接管中晃儿问了一句(执行层从「已暂停」换成「等你回答」),决策卡没答,暂停卡在下面
        val host = Host(CardLedger(null))
        host.takeOver()
        show(host, dark = true)
        compose.onNodeWithTag(TAKEOVER_PAUSED_LIVE).assertExists()
        host.question = "外卖那单付款成功了吗？"
        compose.waitForIdle()
        compose.onNodeWithText("外卖那单付款成功了吗？").assertExists()
        compose.onNodeWithTag(TAKEOVER_PAUSED_LIVE).assertExists()
        compose.onNodeWithText("继续").assertIsEnabled()
        compose.onNodeWithText("取消任务").assertIsEnabled()
        // 小窗上点「交回」:暂停卡收成一行,决策卡照旧等你答
        host.handControl = false
        compose.waitForIdle()
        compose.onNodeWithTag(TAKEOVER_PAUSED_LIVE).assertDoesNotExist()
        compose.onNodeWithTag("paused-card").assertDoesNotExist()
        compose.onNodeWithTag(TAKEOVER_HANDED_BACK_LINE).assertExists()
        compose.onNodeWithText("外卖那单付款成功了吗？").assertExists()
        compose.onNodeWithText("已付款成功").performClick()
        compose.onNodeWithText("提交决定").assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(listOf("answer:已付款成功"), host.calls)
    }

    @Test fun survivesRecreationLikeRotationOrDarkModeSwitch() {
        // 转屏、换深色:界面整个重建,卡按账本和接管状态重画,不丢不变成死卡
        val host = Host(CardLedger(null))
        host.takeOver()
        val restore = androidx.compose.ui.test.junit4.StateRestorationTester(compose)
        restore.setContent {
            val records by host.ledger.records.collectAsState()
            val live = host.taskActive && TakeoverPause.live(host.handControl, recording = false, pausedForUserOnPage = host.execPaused)
            androidx.compose.runtime.SideEffect { TakeoverPause.sync(host.ledger, "c", run, host.taskActive, if (live) run else null, why) }
            HuangerTheme(dark = true, reduceMotion = true) {
                LazyColumn {
                    pausedRows(records["c"].orEmpty().filter { it.kind == TakeoverPause.KIND }, live,
                        onResume = host::resume, onCancel = { host.taskActive = false })
                }
            }
        }
        compose.onNodeWithText("继续").assertIsEnabled()
        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("继续").assertIsEnabled().performClick()
        compose.waitForIdle()
        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag(TAKEOVER_HANDED_BACK_LINE).assertExists()
        compose.onNodeWithTag(TAKEOVER_PAUSED_LIVE).assertDoesNotExist()
    }

    @Test fun reopeningAfterTheProcessWasKilled() {
        val dir = java.io.File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "takeover-pause-${System.nanoTime()}")
        // 接管中、交回后各记一笔,然后「杀进程」:换一个新的账本读同一个目录
        CardLedger(dir).let { l ->
            TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = run, why = why)
            TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = null, why = why)
        }
        val host = Host(CardLedger(dir))
        show(host)
        compose.onNodeWithTag(TAKEOVER_HANDED_BACK_LINE).assertExists()
        compose.onNodeWithTag(TAKEOVER_PAUSED_LIVE).assertDoesNotExist()
        compose.onNodeWithTag("paused-card").assertDoesNotExist()
        dir.deleteRecursively()
    }
}
