package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.memory.MemoryItem
import ai.xianhuang.agent.core.memory.MemoryKind
import ai.xianhuang.agent.core.memory.MemorySource
import ai.xianhuang.agent.core.memory.MemoryStatus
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
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * 0.7.2 线上 c0a46013:「40分钟后提醒我拿衣服」→「要定个闹钟提醒」被 [AlarmTimeContract] 追问几点(只看本轮原话)。
 * 前几轮用户原话里的时间接着用([TimeCarry]),按那一轮说话的时刻换成绝对时间;即时提醒默认定闹钟([InstantReminder])。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReminderRoutingTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val t1418 = ZonedDateTime.of(2026, 11, 21, 14, 18, 54, 0, zone).toInstant().toEpochMilli()
    private val t1419 = t1418 + 38_000
    private fun turn(words: String, at: Long = t1418, outcome: String = "已经帮你记到日程，今天 14:58 提醒你拿衣服。", answers: List<String> = emptyList()) =
        Turn(words, outcome, "succeeded", runId = "r", at = at,
            interactions = answers.map { Interaction("ask", "几点？", answer = it, at = at) })

    @Test fun relativeMinutesAreCountedFromTheTurnThatSaidThem() {
        val c = TimeCarry.find("要定个闹钟提醒，记住这个提醒我拿衣服、烘衣服的时候都要定闹钟，一次性的闹钟。", listOf(turn("40分钟后提醒我拿衣服。")), t1419)
        assertNotNull(c)
        assertEquals("14:58", TimeCarry.hm(c!!.atMs!!, zone))
        assertEquals("40分钟后提醒我拿衣服。", c.quote)
        // 只说「定个闹钟」、前一轮是同一件事的提醒:也接
        assertNotNull(TimeCarry.find("那定个闹钟吧", listOf(turn("40分钟后提醒我拿衣服。")), t1419))
        assertNotNull(TimeCarry.find("改成闹钟", listOf(turn("半小时后叫我关火")), t1419))
    }

    @Test fun noEarlierTimeExpiredOrAnotherThingStillAsks() {
        // 前面没给时间
        assertNull(TimeCarry.find("定个闹钟", emptyList(), t1419))
        assertNull(TimeCarry.find("定个闹钟", listOf(turn("今天天气怎么样", outcome = "晴")), t1419))
        // 上一轮的时间已经过了
        assertNull(TimeCarry.find("要定个闹钟提醒", listOf(turn("40分钟后提醒我拿衣服。")), t1418 + 41 * 60_000L))
        // 说的是别的事 / 自己点了另一个时段
        assertNull(TimeCarry.find("定个闹钟提醒我开会", listOf(turn("40分钟后提醒我拿衣服。")), t1419))
        assertNull(TimeCarry.find("定个明早的闹钟", listOf(turn("40分钟后提醒我拿衣服。")), t1419))
        // 太多轮以前的不接
        val old = listOf(turn("40分钟后提醒我拿衣服。")) + List(TimeCarry.MAX_TURNS) { turn("查一下天气", outcome = "晴") }
        assertNull(TimeCarry.find("定个闹钟", old, t1419))
        // 不是提醒的一轮里出现的时间不算
        assertNull(TimeCarry.find("定个闹钟", listOf(turn("40分钟后我要出门，路上堵吗", outcome = "不堵")), t1419))
    }

    @Test fun anAnswerToAnEarlierQuestionCounts() {
        val c = TimeCarry.find("定个闹钟", listOf(turn("提醒我拿衣服", answers = listOf("半小时后"))), t1419)
        assertEquals("14:48", TimeCarry.hm(c!!.atMs!!, zone))
    }

    @Test fun clockTimesCarryOnlyWhileFresh() {
        val prior = listOf(turn("下午3点提醒我拿快递"))
        val c = TimeCarry.find("定个闹钟", prior, t1419)
        assertNotNull(c); assertNull(c!!.atMs)
        assertNull(TimeCarry.find("定个闹钟", prior, t1418 + TimeCarry.CLOCK_FRESH_MS + 60_000))
    }

    @Test fun relativeMinutes() {
        val cases = mapOf("40分钟后" to 40L, "四十分钟之后" to 40L, "半小时后" to 30L, "一个半小时后" to 90L, "两小时后" to 120L,
            "一刻钟后" to 15L, "过10分钟" to 10L, "1.5小时后" to 90L, "in 10 minutes" to 10L, "in an hour" to 60L,
            "in half an hour" to 30L, "二十分钟过后" to 20L, "一百二十分钟后" to 120L)
        for ((w, m) in cases) assertEquals(w, m, RelativeTime.minutes(w))
        assertNull(RelativeTime.minutes("定个闹钟"))
    }

    /** r2 B1 M1-01/02 原句(0.7.2.12 c-money):复合时长整段算;区间、以别的事为锚的不给时间。 */
    @Test fun r2CompoundDurations() {
        val exact = mapOf("一个小时零五分钟后提醒我下楼拿快递" to 65L, "3小时20分钟后提醒我关火" to 200L, "一小时又十分钟后提醒我" to 70L,
            "1天2小时后提醒我" to 1560L, "一天零三个小时二十分钟后叫我" to 1640L, "1小时40分后" to 100L, "两个小时零五分后" to 125L)
        for ((w, m) in exact) assertEquals(w, m, RelativeTime.minutes(w))
        for (w in listOf("半小时到一小时后提醒我收衣服", "吃完饭半小时后提醒我吃药", "会议开始前10分钟提醒我,会议是1小时后", "十来分钟后叫我"))
            assertNull(w, RelativeTime.minutes(w))
        // 反例:单一单位照旧
        assertEquals(40L, RelativeTime.minutes("40分钟后提醒我"))
        assertEquals(30L, RelativeTime.minutes("半小时后提醒我"))
        assertNull(RelativeTime.minutes("两天后提醒我"))
    }

    @Test fun relativeQuoteIsTheUsersOwnWords() {
        // 8b93 P0:reminder_route.instant 的时间带上原话片段,模型和判定器能核对
        assertEquals("1小时40分后", RelativeTime.quote("1小时40分后提醒我拿衣服。"))
        assertEquals("过1小时20分钟", RelativeTime.quote("过1小时20分钟叫我"))
        assertEquals(null, RelativeTime.quote("明天提醒我"))
    }

    @Test fun compoundRelativeMinutes() {
        // 8b93 第 6 轮原话:「1小时40分后」只算了 40 分
        val cases = mapOf("1小时40分后" to 100L, "一小时四十分钟后" to 100L, "两个半小时后" to 150L, "2个半小时后" to 150L,
            "过1小时20分钟" to 80L, "两个小时零五分之后" to 125L, "再定一个1小时40分后的闹钟" to 100L)
        for ((w, m) in cases) assertEquals(w, m, RelativeTime.minutes(w))
        assertTrue(RelativeTime.matches("1小时40分后提醒我"))
        assertEquals(" 提醒我", RelativeTime.strip("1小时40分后提醒我"))
    }

    @Test fun instantRemindersGoToTheAlarm() {
        for (w in listOf("40分钟后提醒我拿衣服", "半小时后提醒我关火", "过20分钟叫我一下", "一个小时后提醒我出门", "明早7点叫醒我", "remind me in 10 minutes to take out the laundry"))
            assertTrue(w, InstantReminder.wanted(w))
        for (w in listOf("明天下午三点开会提醒我", "13小时后提醒我", "40分钟后提醒我，记到日程里", "半小时后提醒我，别定闹钟",
            "每隔30分钟提醒我喝水", "定个40分钟后的闹钟", "把那个提醒改到5点", "如果降价了提醒我", "40分钟后我要出门"))
            assertFalse(w, InstantReminder.wanted(w))
    }

    @Test fun alarmPreferenceComesOnlyFromWhatTheUserSaid() {
        fun m(kind: MemoryKind, content: String, status: MemoryStatus = MemoryStatus.active) =
            MemoryItem(content.hashCode().toString(), kind, content, emptyList(), MemorySource("user_said", content, null, 0), status, createdAt = 0, updatedAt = 0)
        val items = listOf(
            m(MemoryKind.procedure, "提醒我拿衣服、烘衣服的时候都要定一次性闹钟"),
            m(MemoryKind.preference, "用户以后提醒都用闹钟"),
            m(MemoryKind.fact, "用户习惯使用闹钟功能进行起床唤醒及任务定时提醒"),
            m(MemoryKind.procedure, "提醒吃药都要定闹钟", MemoryStatus.pending),
            m(MemoryKind.preference, "用户偏好深色模式"),
        )
        assertEquals(listOf("提醒我拿衣服、烘衣服的时候都要定一次性闹钟", "用户以后提醒都用闹钟"), InstantReminder.alarmPreferences(items).map { it.content })
    }

    @Test fun rememberToAlwaysUseAlarmsIsAStandingRequest() {
        val words = "要定个闹钟提醒，记住这个提醒我拿衣服、烘衣服的时候都要定闹钟，一次性的闹钟。"
        // 开局给 memory_save、回答前没存会被提醒一次;引文算「以后都这样」,存成做法后直接生效
        assertTrue(ai.xianhuang.agent.core.memory.RememberRequest.asked(words))
        assertTrue(ai.xianhuang.agent.core.memory.MemoryExtractor.isStanding(words))
    }

    // —— 主循环:不追问、带上换算好的时间、开局给闹钟工具 ——

    private class Screen : ScreenPort by FakeScreen() {
        val writes = mutableListOf<SystemAction>()
        override suspend fun systemAction(action: SystemAction): SystemActionResult {
            writes += action
            return SystemActionResult(ActionResult.Ok(), "com.clock")
        }
    }
    private fun alarm(h: Int, m: Int) = ModelReply(listOf(Part.ToolCall("alarm", "phone_set_alarm", """{"hour":$h,"minute":$m,"label":"拿衣服"}""")), StopReason.ToolUse, null)

    @Test fun anEarlierRelativeTimeMeansNoQuestion() = runTest {
        val screen = Screen()
        val model = FakeModel(alarm(14, 58), answerReply("闹钟已设好：14:58 拿衣服。"), repeatLast = true)
        val loop = AgentLoop(model, toolDispatcher(screen), "B", maxSteps = 5, clock = { t1419 }, zone = zone)
        val run = async { loop.run("要定个闹钟提醒，记住这个提醒我拿衣服、烘衣服的时候都要定闹钟，一次性的闹钟。", listOf(turn("40分钟后提醒我拿衣服。"))) }
        runCurrent()
        assertFalse(loop.state.value is TaskState.WaitingInput)
        run.await()
        assertTrue(model.requests.isNotEmpty())
        assertTrue(model.requests.first().any { "14:58" in it.plainText() && "not from now" in it.plainText() })
        assertEquals(listOf<SystemAction>(SystemAction.SetAlarm(14, 58, "拿衣服")), screen.writes)
    }

    @Test fun noEarlierTimeStillAsks() = runTest {
        val model = FakeModel(alarm(7, 0))
        val loop = AgentLoop(model, toolDispatcher(Screen()), "B", inputTimeoutMs = 1000, clock = { t1419 }, zone = zone)
        val run = async { loop.run("定个闹钟", listOf(turn("今天天气怎么样", outcome = "晴"))) }
        runCurrent()
        assertTrue(loop.state.value is TaskState.WaitingInput)
        assertTrue(model.requests.isEmpty())
        loop.cancel(); run.await()
    }

    @Test fun anExpiredEarlierTimeStillAsks() = runTest {
        val model = FakeModel(alarm(7, 0))
        val loop = AgentLoop(model, toolDispatcher(Screen()), "B", inputTimeoutMs = 1000, clock = { t1418 + 45 * 60_000L }, zone = zone)
        val run = async { loop.run("要定个闹钟提醒", listOf(turn("40分钟后提醒我拿衣服。"))) }
        runCurrent()
        assertTrue(loop.state.value is TaskState.WaitingInput)
        loop.cancel(); run.await()
    }

    // L-5 原句:「几点」卡超时没答就按写死的 reminder/alarm_time_missing 失败收尾;现在交给模型
    @Test fun unansweredTimeQuestionGoesToTheModel() = runTest {
        val model = FakeModel(answerReply("你没说几点，闹钟先没建。"), repeatLast = true)
        val loop = AgentLoop(model, toolDispatcher(Screen()), "B", maxSteps = 3, inputTimeoutMs = 1000, clock = { t1419 }, zone = zone)
        val end = async { loop.run("定个闹钟", listOf(turn("今天天气怎么样", outcome = "晴"))) }.await()
        assertFalse("$end", end is TaskState.Failed)
        assertTrue(model.requests.first().any { "got no answer" in it.plainText() })
    }
}
