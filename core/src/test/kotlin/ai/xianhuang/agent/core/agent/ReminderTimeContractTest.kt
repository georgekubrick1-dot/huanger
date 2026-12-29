package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.6.14 真机 S4:「明天下午提醒我取快递」被模型自己定成 15:00。新提醒缺钟点要先问,答了才交给模型。 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReminderTimeContractTest {
    @Test fun dayOrPeriodWithoutAClockNeedsAnAnswer() {
        for (words in listOf(
            "明天提醒我下午取快递", "明天下午提醒我取快递", "今晚提醒我交水费", "后天早上提醒我带身份证",
            "每天提醒我吃药", "周五提醒我交周报", "下周一提醒我给妈妈打电话", "15号提醒我还信用卡",
            "明早叫我", "remind me tomorrow afternoon to pick up the parcel",
        )) assertTrue(words, ReminderTimeContract.needsAnswer(words))
    }

    @Test fun clockRelativeDelegatedOrNonCreatingRequestsAreLeftAlone() {
        for (words in listOf(
            // 有钟点
            "明天下午3点提醒我取快递", "明天下午三点半提醒我取快递", "明天 15:30 提醒我取快递", "每天8点和20点提醒我吃药",
            "明天早上 8 点和晚上 8 点提醒我吃药", "明晚八点提醒我", "remind me tomorrow at 3pm",
            // 相对时间、条件提醒、没说日子
            "半小时后提醒我关火", "20分钟后提醒我喝水", "提醒我喝水", "明天降价了就提醒我", "如果明天下雨提醒我带伞",
            // 委托
            "明天下午提醒我取快递，几点你定", "明天提醒我取快递，时间你来定", "明天下午随便几点提醒我取快递",
            // 改、删、查、取消、问用法
            "把明天下午那个提醒改到4点", "删掉明天下午的提醒", "看看我明天有哪些提醒", "取消明天下午的提醒", "怎么设置每天的提醒",
            // 和提醒无关
            "明天下午去取快递", "明天天气怎么样",
        )) assertFalse(words, ReminderTimeContract.needsAnswer(words))
    }

    @Test fun answersThatCountAsATime() {
        for (a in listOf("3点", "下午3点", "三点半", "15:30", "15.30", "4 点 20", "你定吧，几点都行", "半小时后")) assertTrue(a, ReminderTimeContract.supplied(a))
        for (a in listOf("下午", "明天", "算了取消吧", "早点", "晚点", "晚一点", "早一点")) assertFalse(a, ReminderTimeContract.supplied(a))
        // 0.6.14.1:相对时间的各种说法
        for (a in listOf("36分钟之后", "三十六分钟以后", "一个小时后", "一个钟头后", "过10分钟", "一刻钟后", "一个半小时后", "in 10 minutes", "20 minutes later"))
            assertTrue(a, ReminderTimeContract.supplied(a))
        for (a in listOf("10分钟前", "几分钟后", "过一会儿")) assertFalse(a, ReminderTimeContract.supplied(a))
        for (w in listOf("36分钟之后提醒我关火", "过10分钟提醒我喝水", "一刻钟后提醒我")) assertFalse(w, ReminderTimeContract.needsAnswer(w))
    }

    @Test fun missingClockAsksBeforeTheModelRunsAndTimeoutGoesToTheModel() = runTest {
        val model = FakeModel(answerReply("已建好"))
        val loop = AgentLoop(model, toolDispatcher(FakeScreen()), "B", inputTimeoutMs = 1000)
        val run = async { loop.run("明天提醒我下午取快递") }
        runCurrent()
        val waiting = loop.state.value
        assertTrue(waiting.toString(), waiting is TaskState.WaitingInput)
        assertTrue("要在几点" in (waiting as TaskState.WaitingInput).prompt)
        assertTrue(model.requests.isEmpty())
        advanceTimeBy(1001); runCurrent()
        // L-5:超时没答交给模型并注明没问到几点,不再写死失败
        run.await()
        assertTrue(model.requests.first().any { "got no answer" in it.plainText() })
    }

    @Test fun theAnsweredClockReachesTheModelOnce() = runTest {
        val model = FakeModel(answerReply("好的，明天15:30提醒你取快递"), repeatLast = true)
        val loop = AgentLoop(model, toolDispatcher(FakeScreen()), "B", maxSteps = 3)
        val run = async { loop.run("明天提醒我下午取快递") }
        runCurrent()
        assertTrue(loop.answerInput("三点半"))
        assertFalse(loop.answerInput("四点"))
        run.await()
        assertTrue(model.requests.isNotEmpty())
        assertTrue(model.requests.first().any { "三点半" in it.plainText() })
        assertEquals(false, model.requests.first().any { "四点" in it.plainText() })
    }

    @Test fun aClockInTheRequestGoesStraightToTheModel() = runTest {
        val model = FakeModel(answerReply("好的"), repeatLast = true)
        val loop = AgentLoop(model, toolDispatcher(FakeScreen()), "B", maxSteps = 3)
        loop.run("明天下午3点提醒我取快递")
        assertTrue(model.requests.isNotEmpty())
    }

    @Test fun anUnreadableButRealAnswerStillReachesTheModel() = runTest {
        val model = FakeModel(answerReply("好的"), repeatLast = true)
        val loop = AgentLoop(model, toolDispatcher(FakeScreen()), "B", maxSteps = 3)
        val run = async { loop.run("明天提醒我下午取快递") }
        runCurrent()
        assertTrue(loop.answerInput("快递柜关门前"))
        run.await()
        assertTrue(model.requests.isNotEmpty())
        assertTrue(model.requests.first().any { "快递柜关门前" in it.plainText() })
    }
}
