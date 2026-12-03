package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.agent.Interaction
import ai.xianhuang.agent.task.TakeoverNotes
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 0.7.1:晃儿没发接管卡、你自己抢屏(碰副屏 / 点「接管」/ 多屏某块屏接管)时,对话里只留一行灰字「你已接管<App>，等待交回」,
 * 不再同时出「接管卡·已暂停(取消任务 / 继续)」(r5-chat 47-chat-card.png、52-card-again.png)。晃儿发了接管卡时照旧有暂停卡。
 * 照 ChatScreen 的画法:来回用 [InteractionCard](自己抢屏那条画成 [SelfTakeoverLine]),暂停卡用 [pausedCardItems] + [TakeoverPause.selfGrab]。
 */
@RunWith(AndroidJUnit4::class)
class SelfTakeoverPauseCardTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val why get() = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.gate_user_on_page)
    private val run = "r1"

    /** 照真机:小窗接管 = TaskRun.handControl(true) → TakeoverNotes.takeOver;交回 = handControl(false) → TakeoverNotes.handBack。 */
    private class Host {
        var handControl by mutableStateOf(false)
        var screenHandControl by mutableStateOf(false)
        val interactions = mutableStateListOf<Interaction>()
        val ledger = CardLedger(null)
        fun grab(multi: Boolean = false) {
            if (multi) screenHandControl = true else handControl = true
            val l = interactions.toMutableList()
            if (TakeoverNotes.takeOver(l, 100) { "高德地图" }) { interactions.clear(); interactions += l }
        }
        fun handBack() {
            handControl = false; screenHandControl = false
            val l = interactions.toMutableList()
            if (TakeoverNotes.handBack(l, 200)) { interactions.clear(); interactions += l }
        }
    }

    private fun show(host: Host) = compose.setContent {
        val records by host.ledger.records.collectAsState()
        val live = TakeoverPause.live(host.handControl, recording = false, pausedForUserOnPage = false, screenHandControl = host.screenHandControl)
        val self = live && TakeoverPause.selfGrab(host.handControl, host.screenHandControl, host.interactions)
        androidx.compose.runtime.SideEffect { TakeoverPause.sync(host.ledger, "c", run, true, if (live) run else null, why) }
        HuangerTheme(reduceMotion = true) {
            LazyColumn {
                host.interactions.forEachIndexed { i, q ->
                    item("q$i") { InteractionCard(q, waiting = q.kind == "takeover" && q.answer == null, taskName = null) {} }
                }
                val paused = records["c"].orEmpty().filter { it.kind == TakeoverPause.KIND }
                TakeoverPause.marks(run, paused, live, why).forEach { m -> paused.firstOrNull { it.id == m.key }?.let { pausedMarkItem(it, why) } }
                pausedCardItems(0, run, paused, live, why, onResume = {}, onCancel = {}, selfGrab = self)
            }
        }
    }

    @Test fun selfGrabShowsOnlyTheGrayLine() {
        val host = Host()
        show(host)
        host.grab()
        compose.waitForIdle()
        compose.onNodeWithTag(TAKEOVER_SELF_LINE).assertExists()
        compose.onNodeWithText("你已接管高德地图，等待交回").assertExists()
        compose.onNodeWithTag(TAKEOVER_PAUSED_LIVE).assertDoesNotExist()
        compose.onNodeWithText("取消任务").assertDoesNotExist()
        // 小窗里交回:灰字下面留一行「你已交回，晃儿继续」,仍没有暂停卡
        host.handBack()
        compose.waitForIdle()
        compose.onNodeWithTag(TAKEOVER_PAUSED_LIVE).assertDoesNotExist()
        compose.onNodeWithTag(TAKEOVER_HANDED_BACK_LINE).assertExists()
    }

    @Test fun multiScreenSelfGrabShowsOnlyTheGrayLine() {
        val host = Host()
        show(host)
        host.grab(multi = true)
        compose.waitForIdle()
        compose.onNodeWithTag(TAKEOVER_SELF_LINE).assertExists()
        compose.onNodeWithTag(TAKEOVER_PAUSED_LIVE).assertDoesNotExist()
    }

    @Test fun agentCardTakeoverStillShowsThePausedCard() {
        val host = Host()
        host.interactions += Interaction("takeover", "请输入验证码", listOf("我来操作", "已完成，交回", "跳过"), at = 1)
        show(host)
        host.grab()
        compose.waitForIdle()
        compose.onNodeWithTag(TAKEOVER_SELF_LINE).assertDoesNotExist()
        compose.onNodeWithTag(TAKEOVER_PAUSED_LIVE).assertExists()
        compose.onNodeWithText("取消任务").assertExists()
    }
}
