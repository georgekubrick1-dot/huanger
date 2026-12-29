package ai.xianhuang.agent.ui

import android.app.UiAutomation
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.cap.phone.a11y.DeviceSupport.pollUntil
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.settings.FeatureFlags
import ai.xianhuang.agent.task.ScriptedModel
import ai.xianhuang.agent.task.SteerState
import ai.xianhuang.agent.task.TaskEnvironment
import ai.xianhuang.agent.task.TaskService
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 真实对话页与任务服务;脚本模型延迟取消收尾,让消息稳定停在尚未交给模型的阶段。 */
@RunWith(AndroidJUnit4::class)
class SteerMenuDeviceTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val app get() = context.applicationContext as HuangerApp
    private val vm get() = app.chat
    private val script = ScriptedModel()
    private val release = CompletableDeferred<Unit>()
    private val first = AtomicBoolean(true)
    private var priorParallel = false
    private lateinit var conversation: String

    @Before fun setUp() {
        check(pollUntil(10_000) { true.takeIf { !vm.busy() && !app.taskState.busy.value } } != null)
        val flags = FeatureFlags.get(context)
        priorParallel = flags.speedFlags().parallelTasks
        flags.setSpeed(flags.speedFlags().copy(parallelTasks = false))
        val model = object : ChatModel {
            override val capabilities = script.capabilities
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                val hold = first.compareAndSet(true, false)
                try {
                    return script.complete(system, messages, tools)
                } finally {
                    if (hold) withContext(NonCancellable) { release.await() }
                }
            }
        }
        app.tasks.modelFactory = { _, _ -> model }
        app.tasks.lightModelFactory = { _, _ -> null }
        app.tasks.visionModelFactory = { _, _ -> null }
        app.tasks.evalHooks.rememberMemory = false
        app.tasks.evalHooks.learnSkills = false
        conversation = app.conversations.newConversation()
        app.conversations.setTitle(conversation, "插话长按菜单验证")
        compose.runOnUiThread { vm.switchTo(conversation) }
        compose.waitForIdle()
        compose.runOnUiThread {
            val intent = Intent(compose.activity.intent).putExtra(MainActivity.EXTRA_OPEN_CONVERSATION, conversation)
            InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(compose.activity, intent)
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("composer-field").fetchSemanticsNodes().isNotEmpty() }
    }

    @After fun tearDown() {
        release.complete(Unit)
        if (::conversation.isInitialized) app.taskState.run(conversation)?.let { TaskService.cancel(context, it.key) }
        pollUntil(15_000) { true.takeIf { !app.taskState.busy.value && app.taskState.summarizing.value.isEmpty() } }
        FeatureFlags.get(context).let { it.setSpeed(it.speedFlags().copy(parallelTasks = priorParallel)) }
        app.tasks.evalHooks.reset()
        app.tasks.modelFactory = TaskEnvironment.defaultModelFactory
        app.tasks.lightModelFactory = TaskEnvironment.defaultLightModelFactory
        app.tasks.visionModelFactory = TaskEnvironment.defaultVisionModelFactory
    }

    // 0.6.14 起去掉插话的编辑、撤回:还没交给模型时长按也只有和普通消息一样的项,这句话照常交给模型
    @Test fun pendingSteerMenuHasNoEditOrWithdrawAndStillReachesTheModel() {
        send("请核对今天的资料")
        script.awaitCall()
        val runId = app.taskState.run(conversation)!!.key
        send("顺便整理总结")
        compose.waitUntil(5_000) { vm.ui.value.exchanges.single().steers.singleOrNull()?.state == SteerState.Received }
        val steer = vm.ui.value.exchanges.single().steers.single()
        openSteer(steer.id)
        compose.onNodeWithTag("message-menu-copy").assertExists()
        compose.onNodeWithTag("message-menu-quote").assertExists()
        compose.onNodeWithTag("message-menu-edit").assertDoesNotExist()
        compose.onNodeWithTag("message-menu-withdraw").assertDoesNotExist()
        shot("pending-menu")
        compose.onNodeWithTag("message-menu-copy").performClick()
        waitMenuClosed()
        release.complete(Unit)
        assertTrue(script.awaitCall().messages.toString().contains(steer.text))
        compose.waitUntil(5_000) { vm.ui.value.exchanges.single().steers.last().state == SteerState.Joined }
        assertEquals(runId, app.taskState.run(conversation)!!.key)
        openSteer(steer.id)
        compose.onNodeWithTag("message-menu-edit").assertDoesNotExist()
        compose.onNodeWithTag("message-menu-withdraw").assertDoesNotExist()
        shot("processed-menu")
    }

    // 电脑追加的插话只归当前任务:手机上长按只有复制、引用、选择文字,照常交给模型
    @Test fun remoteSteersOfferNoWithdrawOrEdit() {
        val started = app.remoteTasks.start("请核对今天的资料", conversation)
        val task = (started as ai.xianhuang.agent.core.remote.StartOutcome.Started).task
        script.awaitCall()
        val id = checkNotNull(app.remoteTasks.steer(task.id, "电脑追加的要求"))
        compose.waitUntil(5_000) { vm.ui.value.exchanges.lastOrNull()?.steers?.any { it.id == id && it.state == SteerState.Received } == true }
        openSteer(id)
        compose.onNodeWithTag("message-menu-copy").assertExists()
        compose.onNodeWithTag("message-menu-edit").assertDoesNotExist()
        compose.onNodeWithTag("message-menu-withdraw").assertDoesNotExist()
        shot("remote-menu")
        release.complete(Unit)
        assertTrue(script.awaitCall().messages.toString().contains("电脑追加的要求"))
    }

    private fun send(text: String) {
        compose.onNodeWithTag("composer-field").performTextInput(text)
        compose.onNodeWithContentDescription("发送").assertIsEnabled().performClick()
    }

    private fun openSteer(id: String) {
        compose.onNodeWithTag("message-m0-$id").performTouchInput { longClick() }
        compose.onNodeWithTag("message-menu").assertExists()
    }

    private fun waitMenuClosed() {
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("message-menu").fetchSemanticsNodes().isEmpty() }
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        val ui = InstrumentationRegistry.getInstrumentation().getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        ui.waitForIdle(250, 5_000)
        android.os.SystemClock.sleep(500)
        val file = File(context.getExternalFilesDir(null), "steer-menu-shots/$name.png")
        file.parentFile!!.mkdirs()
        file.outputStream().use { ui.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
