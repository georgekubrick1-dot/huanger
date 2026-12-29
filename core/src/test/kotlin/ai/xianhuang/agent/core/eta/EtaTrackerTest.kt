package ai.xianhuang.agent.core.eta

import ai.xianhuang.agent.core.agent.RunProgress
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.record.RunEvent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EtaTrackerTest {
    private var now = 1_000_000L
    private val start = now
    private val table = EtaTable.bundled!!
    private val notes = mutableListOf<RunEvent.State>()
    private val done = mutableListOf<EtaTracker.Done>()
    private val t = EtaTracker(table, EtaDevice(), start, { now }, { notes += it }, { done += it })
    private val shown get() = t.view!!.shown!!

    private fun begin(goal: String = "在豆瓣看看最近热映的电影评分最高的是哪部", spec: String = """{"intent":"read","app_hint":"豆瓣"}""", lead: Long = 1_000) {
        now += lead
        t.onEvent(RunEvent.TaskStarted(now, goal, "m"))
        now += 2_000
        t.onEvent(RunEvent.State(now, "task_spec", spec))
    }
    private fun step(k: Int, after: Long = 6_000) { if (k > 1) now += after; t.onState(TaskState.Running(k, "")) }
    private fun end(outcome: String = "succeeded") { now += 6_000; t.onEvent(RunEvent.TaskEnded(now, outcome, "")) }
    private fun json(i: Int): JsonObject = Json.parseToJsonElement(notes[i].detail).jsonObject

    @Test fun estimatesOnceTheSpecIsIn() {
        assertNull(t.view)
        now += 1_000
        t.onEvent(RunEvent.TaskStarted(now, "在豆瓣看看最近热映的电影", "m"))
        // 还在看任务:没有数,但说得出在估
        assertEquals(EtaView(null), t.view)
        t.onEvent(RunEvent.State(now, "task_spec", """{"intent":"read","app_hint":"豆瓣"}"""))
        assertTrue(shown.steps in 2..30)
        assertTrue(shown.ms in 10_000..600_000)
        assertEquals(t.totalMs, shown.ms)
    }

    @Test fun neverBehindAndRarelyChanges() {
        begin()
        var changed = 0
        var last = shown
        for (k in 1..60) {
            step(k)
            assertTrue("第 $k 步 / 约 ${shown.steps} 步", shown.steps > k)
            assertTrue("用时 ${now - start} / 约 ${shown.ms}", shown.ms > now - start)
            if (shown != last) changed++
            last = shown
        }
        // 远远超出头一次估的,也平均四步以上才换一次
        assertTrue("60 步里改了 $changed 次", changed <= 15)
    }

    @Test fun waitingForTheUserIsNotWork() {
        val other = EtaTracker(table, EtaDevice(), start, { now })
        begin()
        other.onEvent(RunEvent.TaskStarted(start + 1_000, "在豆瓣看看最近热映的电影评分最高的是哪部", "m"))
        step(1); step(2); step(3)
        val before = shown
        // 等用户确认 10 分钟:这时只写步数
        t.onState(TaskState.WaitingInput("选哪个"))
        assertTrue(t.view!!.waiting)
        now += 600_000
        step(3, 0)
        assertTrue(!t.view!!.waiting)
        assertEquals(before.steps, shown.steps)
        assertTrue("10 分钟是等掉的,总时长只多这么多:${shown.ms}", shown.ms in 600_000..(660_000 + before.ms * 2))
        step(4)
        end()
        val last = json(notes.lastIndex)
        assertEquals("end", last["phase"]!!.jsonPrimitive.content)
        assertEquals(4, last["steps"]!!.jsonPrimitive.int)
        assertEquals(2_000L + 3 * 6_000 + 6_000, last["ms"]!!.jsonPrimitive.long)
        assertEquals(601_000L, last["waitMs"]!!.jsonPrimitive.long)
        assertEquals(EtaTracker.Done("在豆瓣看看最近热映的电影评分最高的是哪部", table.appOf("", "豆瓣"), 4, 26_000), done.single())
    }

    @Test fun queueingForAnAppIsWaitingToo() {
        begin()
        step(1)
        t.onState(TaskState.Running(1, "", progress = RunProgress.WaitingForApp("微信")))
        assertTrue(t.view!!.waiting)
        now += 120_000
        t.onState(TaskState.Running(1, ""))
        assertTrue(!t.view!!.waiting)
        end()
        assertEquals(121_000L, json(notes.lastIndex)["waitMs"]!!.jsonPrimitive.long)
    }

    @Test fun chatsAreLeftAloneUntilTheyTakeASecondStep() {
        begin("讲讲明朝那些事", """{"intent":"discuss"}""")
        assertNull(t.view)
        step(1)
        assertNull(t.view)
        step(2)
        assertNotNull(t.view?.shown)
    }

    @Test fun plainAnswerRecordsAndLearnsNothing() {
        begin("你好", "deferred")
        step(1)
        end()
        assertNull(t.view)
        assertTrue(notes.isEmpty())
        assertTrue(done.isEmpty())
    }

    @Test fun lateSpecBringsTheEstimate() {
        begin("看看豆瓣上最近的电影", "deferred")
        step(1)
        assertNull(t.view)
        t.onEvent(RunEvent.State(now, "task_spec_late", """{"intent":"read","app_hint":"豆瓣"}"""))
        assertNotNull(t.view?.shown)
    }

    @Test fun specThatNeverCameStillGivesAnEstimate() {
        begin("看看豆瓣上最近的电影", "timeout")
        assertNotNull(t.view?.shown)
        t.onEvent(RunEvent.State(now, "task_spec_fallback_intent", "discuss"))
        assertNull(t.view)
        step(1)
        assertNull(t.view)
        step(2)
        assertNotNull(t.view?.shown)
    }

    @Test fun runWithoutAnySpecEstimatesFromTheFirstStep() {
        now += 500
        t.onEvent(RunEvent.TaskStarted(now, "每天早上看看天气", "m"))
        step(1)
        assertNotNull(t.view?.shown)
    }

    /** 估算表每版重建,某一个 App 的数可能正好和不知道 App 时一样:多试几个,至少有一个会改。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun openedAppCorrectsTheGuess() {
        val known = listOf("com.booking", "com.taobao.taobao", "com.autonavi.minimap", "ctrip.android.view", "com.tencent.mm", "com.xingin.xhs")
            .filter { table.appOf("", pkg = it) != null }
        assertTrue(known.size >= 2)
        val changed = known.count { pkg ->
            var at = start
            val one = EtaTracker(table, EtaDevice(), start, { at })
            fun on(k: Int) { at += 6_000; one.onState(TaskState.Running(k, "")) }
            fun open(k: Int, app: String) = one.onEvent(RunEvent.Activity(at, k, "open", "打开", target = app))
            one.onEvent(RunEvent.TaskStarted(at, "看看有什么好的", "m"))
            one.onEvent(RunEvent.State(at, "task_spec", """{"intent":"read"}"""))
            on(1)
            val before = one.view!!.shown
            open(1, pkg)
            on(2)
            val kept = one.view!!.shown
            // 之后再开别的 App 不再换
            open(2, "com.douban.frodo")
            assertEquals(pkg, kept, one.view!!.shown)
            kept != before
        }
        assertTrue("$known 里没有一个改了估算", changed > 0)
    }

    @Test fun recordsStartUpdatesAndEndWithNumbersOnly() {
        begin()
        for (k in 1..30) step(k)
        end()
        assertEquals("start", json(0)["phase"]!!.jsonPrimitive.content)
        assertEquals(table.revision, json(0)["table"]!!.jsonPrimitive.int)
        assertTrue(notes.all { it.name == EtaTracker.EVENT && "豆瓣" !in it.detail && "电影" !in it.detail })
        assertEquals(notes.size - 2, json(notes.lastIndex)["changes"]!!.jsonPrimitive.int)
    }

    @Test fun onlyWholeSuccessfulRunsTeachTheDevice() {
        begin(); step(1); step(2); end("failed")
        assertTrue(done.isEmpty())
        // 接着断点从第 7 步做起:步数不是完整的一次
        val resumed = EtaTracker(table, EtaDevice(), now, { now }, finished = { done += it })
        resumed.onEvent(RunEvent.TaskStarted(now, "看看豆瓣", "m"))
        resumed.onState(TaskState.Running(7, "")); now += 9_000
        resumed.onState(TaskState.Running(8, "")); now += 9_000
        resumed.onEvent(RunEvent.TaskEnded(now, "succeeded", ""))
        assertTrue(done.isEmpty())
    }

    @Test fun slowPhoneGetsLongerEstimates() {
        var slow = EtaDevice()
        repeat(20) { i -> slow = slow.learn(table, "没做过的事 $i", null, 5, 200_000) }
        val g = "在豆瓣看看最近热映的电影"
        assertTrue(slow.guess(table, g, null).logPace > EtaDevice().guess(table, g, null).logPace + 0.5)
        assertNull(EtaDevice.parse("{}"))
        assertEquals(EtaDevice.MAX_RUNS, (1..250).fold(EtaDevice()) { d, i -> d.learn(table, "事 $i", null, 3, 20_000) }.runs.size)
    }
}
