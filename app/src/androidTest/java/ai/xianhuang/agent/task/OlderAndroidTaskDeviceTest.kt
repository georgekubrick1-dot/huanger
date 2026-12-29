package ai.xianhuang.agent.task

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.DeviceTaskState
import ai.xianhuang.agent.cap.phone.a11y.DeviceSupport.pollUntil
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.ui.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** 安卓 10、11:不操作手机的任务不需要内置助手和无障碍服务。 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29, maxSdkVersion = 30)
class OlderAndroidTaskDeviceTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val model = ScriptedModel().apply { intent = "ACT" }

    @Before
    fun setUp() {
        assertNotNull(pollUntil(10_000) { true.takeIf { !DeviceTaskState.busy.value } })
        testTasks.modelFactory = { _, _ -> model }
        testTasks.lightModelFactory = { _, _ -> object : ai.xianhuang.agent.core.model.ChatModel {
            override val capabilities = model.capabilities
            override suspend fun complete(
                system: String,
                messages: List<ai.xianhuang.agent.core.model.Message>,
                tools: List<ai.xianhuang.agent.core.model.ToolSpec>,
            ): ai.xianhuang.agent.core.model.ModelReply {
                val text = when (system) {
                    ai.xianhuang.agent.core.prompt.Prompts.role("task_spec") ->
                        """{"intent":"act","goal":"compatibility fixture","tier":"quick","done_criteria":[],"skills":[]}"""
                    ai.xianhuang.agent.core.prompt.Prompts.role("conversation_title") -> "兼容性测试"
                    else -> """{"status":"achieved","stage":"completed","achieved":true,"reason":"scripted compatibility test"}"""
                }
                return ai.xianhuang.agent.core.model.ModelReply(
                    listOf(ai.xianhuang.agent.core.model.Part.Text(text)), ai.xianhuang.agent.core.model.StopReason.EndTurn, null)
            }
        } }
        testTasks.visionModelFactory = { _, _ -> null }
    }

    @After
    fun tearDown() {
        TaskService.cancel(context)
        pollUntil(10_000) { true.takeIf { !DeviceTaskState.busy.value } }
        testTasks.modelFactory = TaskEnvironment.defaultModelFactory
        testTasks.lightModelFactory = TaskEnvironment.defaultLightModelFactory
        testTasks.visionModelFactory = TaskEnvironment.defaultVisionModelFactory
    }

    private fun start(goal: String = "Reply with done") {
        TaskService.start(context, goal, "older-android-${UUID.randomUUID()}")
        assertEquals(1, model.awaitCall().number)
    }

    private fun finish() {
        model.answer("done")
        val end = pollUntil(15_000) {
            DeviceTaskState.state.value.takeIf {
                it is TaskState.Succeeded || it is TaskState.Failed || it is TaskState.Cancelled
            }
        }
        assertTrue("$end", end is TaskState.Succeeded && end.answer == "done")
        assertEquals(-1, testTasks.agentDisplayId.value)
    }

    @Test
    fun textTaskCompletesWithoutPhoneControl() {
        start()
        finish()
    }

    @Test
    fun phoneControlReportsVersionRequirementAndTaskCanContinue() {
        start("Open Android settings")
        model.feed("phone_launch_app", """{"package":"com.android.settings"}""")
        val result = model.awaitCall().messages.flatMap { it.parts }
            .filterIsInstance<ai.xianhuang.agent.core.model.Part.ToolResult>().joinToString()
        assertTrue(result, "phone_unavailable" in result)
        assertTrue(result, TaskService.TOO_OLD in result)
        assertEquals(-1, testTasks.agentDisplayId.value)
        assertFalse(testTasks.webScreenOpen.value)
        finish()
    }
}
