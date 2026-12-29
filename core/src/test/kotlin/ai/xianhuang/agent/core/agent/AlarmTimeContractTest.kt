package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.SystemAction
import ai.xianhuang.agent.core.uistate.SystemActionResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AlarmTimeContractTest {
    private class Screen : ScreenPort by FakeScreen() {
        val writes = mutableListOf<SystemAction>()
        override suspend fun systemAction(action: SystemAction): SystemActionResult {
            writes += action
            return SystemActionResult(ActionResult.Ok(), "com.clock")
        }
    }
    private fun alarm(minute: Int) = ModelReply(listOf(Part.ToolCall("alarm", "phone_set_alarm",
        """{"hour":7,"minute":$minute}""")), StopReason.ToolUse, null)

    @Test fun missingTimeOnTimeoutGoesToTheModelAsUnanswered() = runTest {
        val screen = Screen()
        val model = FakeModel(alarm(30))
        val loop = AgentLoop(model, toolDispatcher(screen), "B", inputTimeoutMs = 1000)
        val run = async { loop.run("帮我设置一个明天早上的闹钟") }
        runCurrent()
        assertTrue(loop.state.value is TaskState.WaitingInput)
        assertTrue(model.requests.isEmpty())
        assertTrue(screen.writes.isEmpty())
        advanceTimeBy(1001); runCurrent()
        // L-5:超时没答不再写死失败,交给模型并告诉它没问到几点(模型不得自选默认时间;这里模型仍按测试脚本设了 7:30,只核对交给了模型)
        run.await()
        assertTrue(model.requests.first().any { "got no answer" in it.plainText() })
    }

    @Test fun cancellationWhileAskingDoesNotCreateAnything() = runTest {
        val screen = Screen()
        val model = FakeModel(alarm(30))
        val loop = AgentLoop(model, toolDispatcher(screen), "B")
        val run = async { loop.run("设置一个明早的闹钟") }
        runCurrent()
        loop.cancel()
        runCurrent()
        assertEquals(TaskState.Cancelled, run.await())
        assertEquals(TaskState.Cancelled, loop.state.value)
        assertTrue(screen.writes.isEmpty())
        assertTrue(model.requests.isEmpty())
    }

    @Test fun oneAcceptedAnswerCreatesOneAlarmAtThatTime() = runTest {
        val screen = Screen()
        val model = FakeModel(alarm(20), answerReply("已设置07:20的闹钟"), repeatLast = true)
        val loop = AgentLoop(model, toolDispatcher(screen), "B", maxSteps = 5)
        val run = async { loop.run("帮我设置一个明天早上的闹钟") }
        runCurrent()
        assertTrue(loop.answerInput("07:20"))
        assertFalse(loop.answerInput("07:30"))
        run.await()
        assertEquals(listOf(SystemAction.SetAlarm(7, 20)), screen.writes)
        assertTrue(model.requests.first().any { "07:20" in it.plainText() })
    }

    @Test fun explicitTimeDelegationAndExistingAlarmDoNotAddAQuestion() {
        for (words in listOf("设置明早7点20分的闹钟", "设置明早07:20闹钟", "设置闹钟，时间你定", "把现有闹钟设成工作日重复", "如何设置一个闹钟"))
            assertFalse(words, AlarmTimeContract.needsAnswer(words))
        assertTrue(AlarmTimeContract.needsAnswer("设置明早的闹钟"))
        assertTrue(AlarmTimeContract.needsAnswer("帮我定个闹钟"))
        // 8b93 第 10、11 轮:删除既有闹钟不问几点
        for (words in listOf("删除无非这几种方式：长按、三个点、更多设置等，都试一下就可以找到了，去调时间能删掉闹钟吗？",
            "我要删除刚才那个闹钟", "把多余的闹钟删掉", "关掉明早的闹钟", "delete that alarm"))
            assertFalse(words, AlarmTimeContract.needsAnswer(words))
        assertFalse(AlarmTimeContract.supplied("明天早上"))
        assertFalse(AlarmTimeContract.supplied("取消，不用设置07:20了"))
    }

    @Test fun explicitlyKeepingTheCreationFormsShownTimeIsNotMissing() = runTest {
        val task = "请用手机上的“闹钟时钟”，通过界面新建一个名为“临时验收闹钟”、只响一次的测试闹钟，保留创建页默认的小时和分钟。保存后确认名称，再仅删除这一条，检查列表已无此名称，其他闹钟不要动。"
        assertFalse(AlarmTimeContract.needsAnswer(task))
        assertTrue(AlarmTimeContract.supplied("Use the default time shown on the creation page. Any hour and minute are acceptable."))
        val shown = "请在手机自带的闹钟时钟中，新增一个名为“路书验收乙”的闹钟，只响一次。允许直接使用创建页当前显示的默认时分，不要求调整时间；保存后告诉我实际时分，并停在列表核对名称和时间，不要改动其他闹钟。"
        assertFalse(AlarmTimeContract.needsAnswer(shown))
        for (denied in listOf("不允许直接使用创建页当前显示的默认时分", "是否允许直接使用创建页当前显示的默认时分？",
            "上次你说过“允许直接使用创建页当前显示的默认时分”")) {
            assertTrue(denied, AlarmTimeContract.needsAnswer("新增一个闹钟，$denied"))
        }
        val model = FakeModel(answerReply("先读取创建页显示的默认时间。"))
        val screen = Screen()
        val loop = AgentLoop(model, toolDispatcher(screen), "B")
        loop.run(task)
        assertTrue(model.requests.isNotEmpty())
        assertTrue(screen.writes.isEmpty())
        for (words in listOf("新建一个闹钟，不要用默认时间", "新建一个闹钟，是否保留创建页默认的小时和分钟？",
            "新建一个闹钟，上次你说过“保留创建页默认的小时和分钟”", "新建一个闹钟，如果保留默认时间会怎样", "新建一个闹钟，保留默认时间，但不要用默认时间")) {
            assertTrue(words, AlarmTimeContract.needsAnswer(words))
        }
    }

    // 0.6.14.1 线上:「帮我定一个36分钟之后的闹钟」被追问几点,答「我说了36分钟之后」又被正则一票否决,闹钟没建成
    @Test fun relativeTimesCountAsSupplied() {
        for (words in listOf(
            "帮我定一个36分钟之后的闹钟", "帮我定一个36分钟以后的闹钟", "定个36分钟后的闹钟", "定个 36 分钟 后 的闹钟",
            "帮我设一个三十六分钟后的闹钟", "设个半小时后的闹钟", "定一个一个小时后的闹钟", "设个一个钟头后的闹钟",
            "设个两小时后的闹钟", "设一个一个半小时之后的闹钟", "过10分钟叫我，帮我设个闹钟", "帮我定个闹钟，过半小时响",
            "设一个一刻钟后的闹钟", "定个10分后的闹钟", "设个二十分钟过后的闹钟", "设个1.5小时后的闹钟",
            "set an alarm in 10 minutes", "set an alarm in an hour", "set an alarm 20 minutes from now", "set an alarm in half an hour",
        )) {
            assertTrue(words, AlarmTimeContract.supplied(words))
            assertFalse(words, AlarmTimeContract.needsAnswer(words))
        }
        for (a in listOf("我说了36分钟之后", "36分钟之后", "三十六分钟以后", "半小时后", "一个小时后", "过10分钟", "in 10 minutes"))
            assertTrue(a, AlarmTimeContract.supplied(a))
    }

    @Test fun periodsPastTimesAndVagueAmountsAreNotATime() {
        for (words in listOf(
            "设一个每隔10分钟响的闹钟", "设个闹钟，我10分钟前刚起", "设个闹钟，超过半小时就叫我", "设个几分钟后的闹钟",
            "设个闹钟，不过两小时我也起不来", "设个过一会儿的闹钟",
        )) assertTrue(words, AlarmTimeContract.needsAnswer(words))
        for (a in listOf("每隔10分钟", "10分钟前", "几分钟后", "过一会儿", "一会儿", "半天"))
            assertFalse(a, AlarmTimeContract.supplied(a))
        for (a in listOf("算了", "不用了", "取消", "不设了吧", "never mind")) assertTrue(a, AlarmTimeContract.declined(a))
        for (a in listOf("我说了36分钟之后", "就刚才说的那个", "等会儿吧")) assertFalse(a, AlarmTimeContract.declined(a))
    }

    @Test fun anAnswerTheContractCannotReadStillReachesTheModel() = runTest {
        val screen = Screen()
        val model = FakeModel(answerReply("你说的时间我没看懂，具体几点？"), repeatLast = true)
        val loop = AgentLoop(model, toolDispatcher(screen), "B", maxSteps = 3)
        val run = async { loop.run("帮我设置一个明天早上的闹钟") }
        runCurrent()
        assertTrue(loop.state.value is TaskState.WaitingInput)
        assertTrue(loop.answerInput("就按我平时上班那个点"))
        val end = run.await()
        assertFalse(end.toString(), (end as? TaskState.Failed)?.reason?.contains("还没有确定闹钟") == true)
        assertTrue(model.requests.isNotEmpty())
        val first = model.requests.first()
        assertTrue(first.any { "就按我平时上班那个点" in it.plainText() && "闹钟具体设在几点几分" in it.plainText() })
        assertTrue(screen.writes.isEmpty())
    }

    @Test fun aDeclinedAnswerEndsButABlankOneGoesToTheModel() = runTest {
        for (a in listOf("算了", "  ")) {
            val model = FakeModel(alarm(30))
            val screen = Screen()
            val loop = AgentLoop(model, toolDispatcher(screen), "B")
            val run = async { loop.run("帮我设置一个明天早上的闹钟") }
            runCurrent()
            loop.answerInput(a)
            val end = run.await()
            // 说「算了」是用户的决定:照实说没建、就此结束(不再弹「这一轮没做完」);空白没答才算没做完(0.7.2.1 魅族回归问题 3)
            // L-5:空白没答交给模型(带「没问到几点」);反例:说「算了」仍由用户决定直接收尾,不请模型
            if (a.isBlank()) assertTrue(model.requests.first().any { "got no answer" in it.plainText() })
            else {
                assertTrue("$a -> $end", end is TaskState.Succeeded && "没有创建闹钟" in end.answer)
                assertTrue(model.requests.isEmpty())
                assertTrue(screen.writes.isEmpty())
            }
        }
    }
}
