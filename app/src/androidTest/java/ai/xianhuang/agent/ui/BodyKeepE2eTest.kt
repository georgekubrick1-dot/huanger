package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Capabilities
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.model.StreamingChatModel
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunInbox
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.takeover.Takeover
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Collections
import java.util.UUID

/**
 * 端到端(真的执行循环 + 真的对话存储 + 真的对话页,只有模型和手机屏是假的,不登录、不联网):
 * 一个三步任务,每一步模型都随工具调用写一句话。这句话流式生成时出现在正文里;修复前回复一完整它就从正文消失,
 * 现在它出现后一直留在正文里:后面的步骤、最终回答、任务结束、重开进程都不让正文里晃儿的话变少。
 * 浅色、深色各截一张运行中和结束后的图(存到 App 的外部文件目录 bodykeep-*.png)。
 */
@RunWith(AndroidJUnit4::class)
class BodyKeepE2eTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private class Screen : ScreenPort {
        private val el = UiElement("@e1", "button", "订单", 540, 120, listOf(0, 0, 999, 100), "a:id/s", true, false, false)
        override suspend fun snapshot() = ScreenSnapshot("snap", "com.x", listOf(el), 1080, 2400)
        override suspend fun screenshotPng(): ByteArray? = null
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult = ActionResult.Ok()
        override suspend fun tapXY(x: Int, y: Int): ActionResult = ActionResult.Ok()
        override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult = ActionResult.Ok()
        override suspend fun clearText(ref: String?, snapshotId: String?): ActionResult = ActionResult.Ok()
        override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean): ActionResult = ActionResult.Ok()
        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult = ActionResult.Ok()
        override suspend fun back(): ActionResult = ActionResult.Ok()
        override suspend fun pressKey(keyCode: Int): ActionResult = ActionResult.Ok()
        override suspend fun openApp(packageName: String, cold: Boolean): ActionResult = ActionResult.Ok()
        override suspend fun waitStable(timeoutMs: Long) = true
        override suspend fun listApps() = listOf("com.x" to "X")
    }

    /** 每次请求分三拍,由用例放行:流出半句 → 流出整句 → 交回整条回复。 */
    private class Gated(private val replies: List<ModelReply>) : StreamingChatModel {
        override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 128_000, reasoning = false)
        val half = replies.map { CompletableDeferred<Unit>() }
        val full = replies.map { CompletableDeferred<Unit>() }
        val finish = replies.map { CompletableDeferred<Unit>() }
        private var next = 0
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>) = error("streaming only")
        override suspend fun completeStreaming(system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit): ModelReply {
            val i = next++
            val text = replies[i].parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
            half[i].await(); onText(text.take(text.length / 2))
            full[i].await(); onText(text)
            finish[i].await()
            return replies[i]
        }
    }

    private val goal = "帮我给 11 月 3 日那笔订单开发票"
    private val said = listOf(
        "我先打开订单页，找 11 月 3 日那笔订单。",
        "找到了：11 月 3 日的订单，金额 58 元，可以开票。",
        "发票抬头和税号已经填好，正在提交申请。",
    )
    private val answer = "发票申请已提交，预计 3 个工作日内开出，会发到你的邮箱。"

    private fun shot(name: String) {
        compose.waitForIdle()
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot().let { bitmap ->
            File(context.getExternalFilesDir(null), "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }

    /** 正文里(不算顶部工作进度区)有这段字。 */
    private fun inBody(text: String) = compose.onAllNodes(hasText(text, substring = true) and !hasAnyAncestor(hasTestTag(WORK_PANEL_TAG)))
        .fetchSemanticsNodes().isNotEmpty()

    private fun run(dark: Boolean) {
        val tag = if (dark) "dark" else "light"
        val dir = File(context.cacheDir, "bodykeep-e2e-" + UUID.randomUUID())
        val store = ConversationStore(dir)
        val state = MutableStateFlow<TaskState>(TaskState.Idle)
        val work = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val ui = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val model = Gated(said.mapIndexed { i, text ->
            ModelReply(listOf(Part.Text(text), Part.ToolCall("call$i", "phone_list_apps", "{}")), StopReason.ToolUse, null)
        } + ModelReply(listOf(Part.Text(answer)), StopReason.EndTurn, null))
        // 和 TaskRun 一样的接法:运行事件里的正文同步写进对话存储的正文账本,状态原样交给界面
        val loop = AgentLoop(model, toolDispatcher(Screen()), "BASE", streamReplies = true, sink = object : RunSink {
            override fun event(e: RunEvent) { if (e is RunEvent.BodyMessage) store.publishBody(e) }
        })
        val ended = CompletableDeferred<TaskState>()
        val actions = object : TaskActions {
            override fun start(goal: String, conversationId: String) {
                store.startTurn(conversationId, Turn(goal, "", "running", runKey = "run-1", at = System.currentTimeMillis()))
                store.beginBodyRun(conversationId, "run-1")
                work.launch { loop.state.collect { if (it != TaskState.Idle && !ended.isCompleted) state.value = it } }
                work.launch {
                    val end = loop.run(RunSpec(RunId("run-1"), goal, conversationId), RunInbox())
                    store.finishTurn(conversationId, "run-1", Turn(goal, (end as? TaskState.Succeeded)?.answer.orEmpty(), "succeeded",
                        runKey = "run-1", endedAt = System.currentTimeMillis()))
                    ended.complete(end)
                    state.value = end
                }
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
        fun newVm(s: ConversationStore, flow: MutableStateFlow<TaskState>) =
            ChatViewModel(ui, flow, MutableStateFlow(Takeover.Stage.None), actions, s)
        val vm = newVm(store, state)
        val shownVm = mutableStateOf(vm)

        // 界面每次更新都看一眼:正文里晃儿的话(已发布的 + 正在写的那段)只增不减
        val counts = Collections.synchronizedList(mutableListOf<Int>())
        ui.launch {
            vm.ui.collect { u ->
                val body = displayedBody(u)
                counts += body.count { it.author != "user" } + u.exchanges.count { liveDraft(it, body) != null }
            }
        }

        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                ChatScreen(shownVm.value, Prerequisites.Check(emptyList()), MutableStateFlow(null), MutableStateFlow(false), reduceMotion = true,
                    onOpenDrawer = {}, openSettings = {})
            }
        }
        compose.runOnIdle { assertTrue(vm.send(goal, Prerequisites.Check(emptyList()))) }

        said.forEachIndexed { i, text ->
            model.half[i].complete(Unit)
            compose.waitUntil(10_000) { inBody(text.take(text.length / 2)) }
            model.full[i].complete(Unit)
            compose.waitUntil(10_000) { inBody(text) }
            // 第三步正在写的时候截「运行中」:前两步的话已经是正文,第三步的话还在生成
            if (i == said.lastIndex) shot("bodykeep-running-$tag")
            // 回复完整了、带着工具调用:修复前这一下正文里的这段字就没了
            model.finish[i].complete(Unit)
            compose.waitUntil(10_000) { vm.ui.value.exchanges.lastOrNull()?.draft.isNullOrBlank() && (state.value as? TaskState.Running)?.step == i + 2 }
            compose.waitForIdle()
            said.take(i + 1).forEach { kept -> assertTrue("第 ${i + 1} 步之后正文里没有了:$kept", inBody(kept)) }
            assertEquals(said.take(i + 1), displayedBody(vm.ui.value).filter { it.author != "user" }.map { it.text })
        }
        model.half[3].complete(Unit); model.full[3].complete(Unit)
        compose.waitUntil(10_000) { inBody(answer) }
        said.forEach { kept -> assertTrue("最终回答生成时正文里没有了:$kept", inBody(kept)) }
        model.finish[3].complete(Unit)
        compose.waitUntil(10_000) { ended.isCompleted && vm.ui.value.exchanges.lastOrNull()?.status is ExchangeStatus.Done }
        compose.waitForIdle()
        (said + answer).forEach { kept -> assertTrue("任务结束后正文里没有了:$kept", inBody(kept)) }
        assertEquals(said + answer, displayedBody(vm.ui.value).filter { it.author != "user" }.map { it.text })
        shot("bodykeep-ended-$tag")

        // 条数从头到尾没有减少过(也没有哪一下同一段字画成两份再缩回去),最后是 3 条过程 + 1 条回答
        val seen = counts.toList()
        assertTrue("正文里晃儿的话变少过:$seen", seen.zipWithNext().all { (a, b) -> b >= a })
        assertTrue("同一段字画过两份:$seen", seen.zipWithNext().all { (a, b) -> b - a <= 1 })
        assertEquals(said.size + 1, seen.last())

        // 杀进程重开:新的存储、新的界面状态,全从磁盘来
        val reopened = newVm(ConversationStore(dir), MutableStateFlow(TaskState.Idle))
        compose.runOnIdle { reopened.openConversation(vm.ui.value.conversationId!!); shownVm.value = reopened }
        compose.waitUntil(10_000) { inBody(answer) }
        (said + answer).forEach { kept -> assertTrue("重开后正文里没有了:$kept", inBody(kept)) }
        assertEquals(said + answer, displayedBody(reopened.ui.value).filter { it.author != "user" }.map { it.text })
        shot("bodykeep-reopened-$tag")

        work.cancel(); ui.cancel()
        dir.deleteRecursively()
    }

    @Test fun processTextStaysInTheBodyThroughAMultiStepRunLight() = run(dark = false)

    @Test fun processTextStaysInTheBodyThroughAMultiStepRunDark() = run(dark = true)
}
