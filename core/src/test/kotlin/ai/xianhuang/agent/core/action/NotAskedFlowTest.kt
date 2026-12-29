package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val PDD = "com.xunmeng.pinduoduo"

/** 拼多多商品页:标题、价格、可点的「收藏」(第 2 行)。 */
private class FavShop : ScreenPort {
    val taps = mutableListOf<String>()
    private var reads = 0
    private val rows = listOf("清风抽纸 4层80抽", "¥20.78", "收藏")
    private fun read(id: String) = ScreenSnapshot(id, PDD, rows.mapIndexed { i, r ->
        UiElement("@e${i + 1}", if (i == 2) "button" else "text", r, 500, 100 * i + 50, listOf(0, 100 * i, 999, 100 * i + 90), null,
            clickable = i == 2, editable = false, scrollable = false)
    }, 1080, 2400)
    override suspend fun snapshot(): ScreenSnapshot = read("s${++reads}")
    override suspend fun peek(): ScreenSnapshot = read("p$reads")
    override suspend fun screenshotPng(): ByteArray? = null
    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult = ActionResult.Failed("unsupported")
    override suspend fun tapXY(x: Int, y: Int): ActionResult {
        taps += rows.getOrNull(y * 1000 / 2400 / 100) ?: "?"
        return ActionResult.Ok(changed = true)
    }
    override suspend fun typeText(ref: String?, snapshotId: String?, text: String) = ActionResult.Ok()
    override suspend fun clearText(ref: String?, snapshotId: String?) = ActionResult.Ok()
    override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean) = ActionResult.Ok()
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = ActionResult.Ok()
    override suspend fun back() = ActionResult.Ok()
    override suspend fun pressKey(keyCode: Int) = ActionResult.Ok()
    override suspend fun openApp(packageName: String, cold: Boolean) = ActionResult.Ok()
    override suspend fun waitStable(timeoutMs: Long) = true
    override suspend fun listApps() = listOf(PDD to "拼多多")
}

private var naSeq = 0
private fun naTools(name: String, args: String = "{}") = ModelReply(listOf(Part.ToolCall("n${++naSeq}", name, args)), StopReason.ToolUse, null)
private val TAP_FAV get() = naTools("phone_tap", """{"x":500,"y":250}""")
private val FINISH get() = ai.xianhuang.agent.core.testing.answerReply("好了")

/** 「用户说了才做」:没说时拒绝是给模型的普通结果,任务接着跑;用户在追问里点了「改成收藏」就算说了。 */
@OptIn(ExperimentalCoroutinesApi::class)
class NotAskedFlowTest {
    private fun loop(m: FakeModel, s: FavShop, said: UserUtterances = UserUtterances()) =
        AgentLoop(m, toolDispatcher(s, utterances = said), "BASE", confirmations = ConfirmationGate())

    // 真机 b1:收藏被拒后任务以「任务异常中断」结束
    @Test fun refusalDoesNotEndTheTask() = runTest {
        val s = FavShop()
        val end = loop(FakeModel(naTools("phone_observe"), TAP_FAV, FINISH), s).run("比一下拼多多抽纸的价格")
        assertTrue("got $end", end is TaskState.Succeeded)
        assertEquals(emptyList<String>(), s.taps)
    }

    @Test fun pickedOptionCountsAsAsked() = kotlinx.coroutines.runBlocking {
        val s = FavShop()
        val said = UserUtterances()
        val ask = naTools("ask_user", """{"prompt":"拼多多没有加购物车,怎么处理?","options":["改成在拼多多收藏几件","只记价格"]}""")
        val l = loop(FakeModel(naTools("phone_observe"), ask, TAP_FAV, FINISH), s, said)
        val run = async { l.run("比一下拼多多抽纸,挑几件加购物车") }
        kotlinx.coroutines.withTimeout(5_000) { l.state.first { it is TaskState.WaitingInput } }
        assertTrue(l.answerInput("改成在拼多多收藏几件"))
        val end = run.await()
        assertTrue("got $end", end is TaskState.Succeeded)
        assertEquals(listOf("收藏"), s.taps)
        // 点的选项不当成用户原话(不能拿去记成记忆)
        assertEquals(listOf("比一下拼多多抽纸,挑几件加购物车"), said.all)
    }
}
