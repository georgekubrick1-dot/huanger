package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionRecorder
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.testing.BATCHABLE
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.Until
import ai.xianhuang.agent.core.uistate.PageDialog
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiWindowTree
import ai.xianhuang.agent.core.uistate.WebInfo
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 一屏的样子:包名、元素名字、窗口(编号, 类型, 包名)、页面。 */
private data class Look(
    val pkg: String = "com.x",
    val names: List<String> = listOf("搜索框"),
    val windows: List<Triple<Int, String, String>> = listOf(Triple(1, "application", "com.x")),
    val web: WebInfo? = null,
)

/** 屏幕按虚拟时间换:[frames] 是 (从第几毫秒起, 样子),读屏几次都不影响看到什么。 */
private class TimedScreen(private val now: () -> Long, vararg val frames: Pair<Long, Look>) : ScreenPort by FakeScreen() {
    val calls = mutableListOf<String>()
    var stableCalls = 0
    var changeCalls = 0
    private var reads = 0
    private fun current(): Look = frames.last { it.first <= now() }.second
    private fun build(id: String): ScreenSnapshot {
        val l = current()
        return ScreenSnapshot(id, l.pkg, l.names.mapIndexed { i, n ->
            UiElement("@e${i + 1}", "button", n, 540, 100 + i * 100, listOf(0, i * 40, 999, i * 40 + 30), null, true, false, false)
        }, 1080, 2400, web = l.web, windows = l.windows.map { (id, type, p) -> UiWindowTree(id, type, 0, null, p, true, true, emptyList()) })
    }
    override suspend fun snapshot(): ScreenSnapshot = build("p${++reads}")
    override suspend fun peek(): ScreenSnapshot = build("peek")
    override suspend fun back() = ai.xianhuang.agent.core.uistate.ActionResult.Ok(changed = true).also { calls += "back" }
    override suspend fun waitStable(timeoutMs: Long): Boolean { stableCalls++; return true }
    override suspend fun awaitChange(timeoutMs: Long): Boolean { changeCalls++; kotlinx.coroutines.delay(timeoutMs); return false }
}

class BatchWaitTest {
    private val sink = object : RunSink { override fun event(e: ai.xianhuang.agent.core.record.RunEvent) {} }
    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content
    private fun JsonObject.entries() = this["steps"]!!.jsonArray.map { it.jsonObject }
    private fun JsonObject.wait() = this["wait"]!!.jsonObject

    private fun TestScope.runner(s: ScreenPort, steer: () -> Boolean = { false }): BatchRunner {
        val d = toolDispatcher(s)
        val clock = { testScheduler.currentTime }
        return BatchRunner(d, OperationGuards(), ActionExecutor(d, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(sink, clock)), steerWaiting = steer)
    }
    private fun back(until: Until? = null) = BatchStep("phone_back", "{}", until)

    private val loading = Look(names = listOf("加载中"))
    private val results = Look(names = listOf("搜索结果", "第一条"))

    @Test fun conditionMetAfterSomePollsContinuesWithoutTheModel() = runTest {
        val s = TimedScreen({ testScheduler.currentTime }, 0L to loading, 2_600L to results)
        val r = runner(s)
        val out = r.run(listOf(back(Until(appears = "搜索结果")), back()), "c1").content
        assertEquals("true", out.s("ok"))
        assertEquals(listOf("back", "back"), s.calls)
        val w = out.entries()[0].wait()
        assertEquals("true", w.s("met"))
        assertTrue(w["waited_ms"]!!.jsonPrimitive.long in 2_600L..3_200L)
        assertTrue(s.changeCalls >= 3)
        assertEquals(w["waited_ms"]!!.jsonPrimitive.long, r.waitedMs)
    }

    @Test fun timeoutStopsWithReasonAndTheCondition() = runTest {
        val s = TimedScreen({ testScheduler.currentTime }, 0L to loading)
        val out = runner(s).run(listOf(back(Until(appears = "搜索结果", timeoutMs = 3_000)), back()), "c1").content
        assertEquals("expectation_unmet", out.s("reason"))
        val last = out.entries().last()
        assertEquals("搜索结果", last.s("expect"))
        assertEquals("timeout", last.wait().s("stopped"))
        assertTrue(last.wait()["waited_ms"]!!.jsonPrimitive.long >= 3_000)
        assertEquals(listOf("back"), s.calls)
    }

    @Test fun popupInTheSameAppStopsEarly() = runTest {
        val dialog = loading.copy(windows = listOf(Triple(1, "application", "com.x"), Triple(2, "application", "com.x")))
        val s = TimedScreen({ testScheduler.currentTime }, 0L to loading, 1_000L to dialog)
        val out = runner(s).run(listOf(back(Until(appears = "搜索结果")), back()), "c1").content
        assertEquals("popup", out.s("reason"))
        val w = out.entries().last().wait()
        assertEquals("popup", w.s("stopped"))
        assertTrue(w["waited_ms"]!!.jsonPrimitive.long < 3_000)
        assertEquals(listOf("back"), s.calls)
    }

    @Test fun anotherPackagesWindowIsASystemDialog() = runTest {
        val permission = loading.copy(windows = listOf(Triple(1, "application", "com.x"), Triple(7, "application", "android.permission.ui")))
        val s = TimedScreen({ testScheduler.currentTime }, 0L to loading, 500L to permission)
        val out = runner(s).run(listOf(back(Until(appears = "搜索结果"))), "c1").content
        assertEquals("system_dialog", out.s("reason"))
    }

    @Test fun appSwitchStopsEarlyUnlessItIsTheAppWaitedFor() = runTest {
        val other = Look(pkg = "com.other", names = listOf("别的"), windows = listOf(Triple(3, "application", "com.other")))
        val s = TimedScreen({ testScheduler.currentTime }, 0L to loading, 800L to other)
        val out = runner(s).run(listOf(back(Until(appears = "搜索结果")), back()), "c1").content
        assertEquals("app_switched", out.s("reason"))
        assertTrue(out.entries().last().wait()["waited_ms"]!!.jsonPrimitive.long < 2_000)
        val s2 = TimedScreen({ testScheduler.currentTime }, 0L to loading, 800L to other)
        val ok = runner(s2).run(listOf(back(Until(place = "com.other")), back()), "c2").content
        assertEquals("true", ok.s("ok"))
        assertEquals("true", ok.entries()[0].wait().s("met"))
    }

    @Test fun pageDialogStopsAtOnce() = runTest {
        val page = WebInfo("https://a.example/", "A", "t1", 200)
        val s = TimedScreen({ testScheduler.currentTime },
            0L to Look(pkg = "a.example", windows = emptyList(), web = page),
            700L to Look(pkg = "a.example", names = emptyList(), windows = emptyList(), web = page.copy(dialog = PageDialog(PageDialog.ALERT, "hi"))))
        val out = runner(s).run(listOf(back(Until(appears = "完成"))), "c1").content
        assertEquals("popup", out.s("reason"))
    }

    @Test fun webAddressChangeIsNotAnAppSwitch() = runTest {
        val page = WebInfo("https://a.example/", "A", "t1", 200)
        val s = TimedScreen({ testScheduler.currentTime },
            0L to Look(pkg = "a.example", windows = emptyList(), web = page),
            700L to Look(pkg = "b.example", names = listOf("完成"), windows = emptyList(), web = page.copy(url = "https://b.example/done")))
        val out = runner(s).run(listOf(back(Until(appears = "完成"))), "c1").content
        assertEquals("true", out.s("ok"))
        val s2 = TimedScreen({ testScheduler.currentTime },
            0L to Look(pkg = "a.example", windows = emptyList(), web = page),
            700L to Look(pkg = "b.example", windows = emptyList(), web = page.copy(url = "https://b.example/done")))
        assertEquals("true", runner(s2).run(listOf(back(Until(place = "/done"))), "c2").content.s("ok"))
    }

    @Test fun expectAloneStillWorksAndTextAlreadyThereMatchesAtOnce() = runTest {
        val (steps, problem) = BatchRunner.parse("""{"steps":[{"tool":"phone_back","args":{},"expect":"搜索结果"}]}""", BATCHABLE.toSet(), BATCHABLE)
        assertNull(problem)
        assertEquals(Until(appears = "搜索结果", timeoutMs = Until.DEFAULT_MS), steps!!.single().until)
        val s = TimedScreen({ testScheduler.currentTime }, 0L to results)
        val out = runner(s).run(steps, "c1").content
        assertEquals("true", out.s("ok"))
        assertEquals(0L, out.entries()[0].wait()["waited_ms"]!!.jsonPrimitive.long)
        // 不带条件的步不等,结果里也没有 wait
        val plain = runner(TimedScreen({ testScheduler.currentTime }, 0L to results)).run(listOf(back(), back()), "c2").content
        assertTrue(plain.entries().all { it["wait"] == null })
    }

    @Test fun waitsForTextToGo() = runTest {
        val s = TimedScreen({ testScheduler.currentTime }, 0L to loading, 1_500L to results)
        val out = runner(s).run(listOf(back(Until(gone = "加载中")), back()), "c1").content
        assertEquals("true", out.s("ok"))
        assertTrue(out.entries()[0].wait()["waited_ms"]!!.jsonPrimitive.long >= 1_500)
        // 什么都读不到不算「已经没了」
        val blank = TimedScreen({ testScheduler.currentTime }, 0L to Look(names = emptyList()))
        assertEquals("expectation_unmet", runner(blank).run(listOf(back(Until(gone = "加载中", timeoutMs = 2_000))), "c2").content.s("reason"))
    }

    /**
     * TL-4(0.7.3.7 回归 13r_g1-aug:最后一步「wait + wait_stable」在一直动的页面上等不到稳定,整批报 batch_stopped):
     * 最后一步只等稳定、到时限还在动时批照常做完,wait 里写 met=false;不是最后一步、或等的是字,照旧停。
     */
    @Test fun aLastStepThatOnlyWaitsForStillnessDoesNotStopTheBatch() = runTest {
        fun moving() = object : ScreenPort by TimedScreen({ testScheduler.currentTime }, 0L to results) {
            val calls = mutableListOf<String>()
            override suspend fun back() = ai.xianhuang.agent.core.uistate.ActionResult.Ok(changed = true).also { calls += "back" }
            override suspend fun waitStable(timeoutMs: Long): Boolean { kotlinx.coroutines.delay(timeoutMs); return false }
        }
        val last = runner(moving()).run(listOf(back(), back(Until(stable = true, timeoutMs = 3_000))), "c1").content
        assertEquals(last.toString(), "true", last.s("ok"))
        assertEquals("false", last.entries().last().wait().s("met"))
        // 反例:不是最后一步,后面的步骤按这一屏排的,照旧停
        val s = moving()
        val middle = runner(s).run(listOf(back(Until(stable = true, timeoutMs = 3_000)), back()), "c2").content
        assertEquals("expectation_unmet", middle.s("reason"))
        assertEquals(listOf("back"), s.calls)
        // 反例:最后一步等的是字,没等到照旧停
        val text = runner(moving()).run(listOf(back(Until(appears = "订单详情", stable = true, timeoutMs = 3_000))), "c3").content
        assertEquals("expectation_unmet", text.s("reason"))
    }

    @Test fun waitsForAStableScreenThroughThePort() = runTest {
        val s = TimedScreen({ testScheduler.currentTime }, 0L to results)
        val out = runner(s).run(listOf(back(Until(stable = true))), "c1").content
        assertEquals("true", out.s("ok"))
        assertTrue(s.stableCalls >= 1)
        assertEquals("true", out.entries()[0].wait().s("met"))
    }

    @Test fun newMessageCutsTheWaitShort() = runTest {
        var steer = false
        val s = TimedScreen({ testScheduler.currentTime }, 0L to loading)
        val r = runner(s) { steer || (testScheduler.currentTime >= 1_000).also { steer = it } }
        val out = r.run(listOf(back(Until(appears = "搜索结果")), back(), back()), "c1").content
        assertEquals(BatchRunner.NEW_MESSAGE, out.s("reason"))
        assertEquals(listOf("back"), s.calls)
        val e = out.entries()
        assertEquals("new_message", e[0].wait().s("stopped"))
        assertTrue(e[0].wait()["waited_ms"]!!.jsonPrimitive.long < 2_000)
        assertEquals(listOf(BatchRunner.NEW_MESSAGE, BatchRunner.NEW_MESSAGE), e.drop(1).map { it.s("error") })
        assertEquals(1, out["completed"]!!.jsonPrimitive.int)
        // 最后一步的等待被打断:停在这一步,说清楚是等待被打断
        var steer2 = false
        val last = runner(TimedScreen({ testScheduler.currentTime }, 0L to loading)) { steer2 || (testScheduler.currentTime >= 1_000).also { steer2 = it } }
            .run(listOf(back(Until(appears = "搜索结果"))), "c2").content
        assertEquals(BatchRunner.NEW_MESSAGE, last.s("reason"))
        assertTrue(last.s("message"), "waiting for its condition was cut short" in last.s("message"))
        assertEquals("false", last.s("counts_as_failure"))
    }

    @Test fun parseChecksTheWaitFields() {
        val avail = BATCHABLE.toSet()
        fun p(step: String) = BatchRunner.parse("""{"steps":[{"tool":"phone_back","args":{},$step}]}""", avail, BATCHABLE)
        assertEquals(Until(gone = "加载中", place = "com.x", stable = true, timeoutMs = 12_500),
            p(""""expect_gone":"加载中","expect_app":"com.x","wait_stable":true,"timeout_s":12.5""").first!!.single().until)
        // 只给了等多久、没说等什么(C8):忽略 timeout_s 照常做,记下没用的参数;超范围、写成字符串的照旧退回
        p(""""timeout_s":5""").first!!.single().let { assertNull(it.until); assertEquals(listOf("timeout_s"), it.ignored) }
        assertTrue(p(""""timeout_s":50""").second!!.contains("1-20"))
        assertTrue(p(""""expect":"x","timeout_s":30""").second!!.contains("1-20"))
        assertTrue(p(""""expect":"x","timeout_s":"5"""").second!!.contains("timeout_s"))
        assertTrue(p(""""wait_stable":"yes"""").second!!.contains("wait_stable"))
        assertTrue(p(""""expect_gone":"  """").second!!.contains("expect_gone"))
        assertNull(p(""""wait_stable":false""").first!!.single().until)
        // 不认识的字段忽略,不让整批失败;等待条件写进 args 里时挪到这一步上
        assertNull(p(""""until":{}""").second)
        val moved = BatchRunner.parse("""{"note":"x","steps":[{"tool":"phone_back","args":{"wait_stable":true}}]}""", avail, BATCHABLE).first!!.single()
        assertEquals("{}", moved.argsJson)
        assertTrue(moved.until!!.stable)
        // steps 写成了 JSON 字符串也照样解析
        assertEquals(1, BatchRunner.parse("""{"steps":"[{\"tool\":\"phone_back\"}]"}""", avail, BATCHABLE).first!!.size)
    }
}

/**
 * 0.6.14 荣耀 X60 GT S2:接管交回后 do_steps 一步做完在等条件时,用户在设置里禁用了这个 App,
 * 等待里的读屏被应用访问挡下;以前异常冒出循环,任务以「任务异常中断」结束。现在批停在这一步,把拒绝交给模型。
 */
class BatchAccessDeniedTest {
    private val sink = object : RunSink { override fun event(e: ai.xianhuang.agent.core.record.RunEvent) {} }

    /** [denyPeek]:过了半秒(动作自己的读屏已做完、正在等条件)起读屏被挡。 */
    private class DenyingScreen(private val denyPeek: Boolean, private val denyStable: Boolean, private val now: () -> Long = { 0L }) : ScreenPort by FakeScreen() {
        val calls = mutableListOf<String>()
        override suspend fun back() = ai.xianhuang.agent.core.uistate.ActionResult.Ok(changed = true).also { calls += "back" }
        override suspend fun peek(): ScreenSnapshot {
            if (denyPeek && now() >= 500) throw ai.xianhuang.agent.core.access.AppAccessDenied("app_blocked", "com.jingdong.app.mall")
            return ScreenSnapshot("peek", "com.x", emptyList(), 1080, 2400)
        }
        override suspend fun waitStable(timeoutMs: Long): Boolean {
            if (denyStable && calls.isNotEmpty()) throw ai.xianhuang.agent.core.access.AppAccessDenied("app_access_unverified", null)
            return true
        }
        override suspend fun awaitChange(timeoutMs: Long): Boolean { kotlinx.coroutines.delay(timeoutMs); return false }
    }

    private fun TestScope.runner(s: ScreenPort): BatchRunner {
        val d = toolDispatcher(s)
        val clock = { testScheduler.currentTime }
        return BatchRunner(d, OperationGuards(), ActionExecutor(d, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(sink, clock)))
    }

    @Test fun deniedWhileWaitingForTheConditionStopsTheBatchInsteadOfThrowing() = runTest {
        val s = DenyingScreen(denyPeek = true, denyStable = false) { testScheduler.currentTime }
        val out = runner(s).run(listOf(BatchStep("phone_back", "{}", Until(appears = "Apple")), BatchStep("phone_back", "{}")), "c1").content
        assertEquals("false", out["ok"]!!.jsonPrimitive.content)
        assertEquals("app_blocked", out["reason"]!!.jsonPrimitive.content)
        assertEquals("false", out["retryable"]!!.jsonPrimitive.content)
        assertTrue(out["message"]!!.jsonPrimitive.content.contains("App access"))
        val last = out["steps"]!!.jsonArray.last().jsonObject
        assertEquals("true", last["executed"]!!.jsonPrimitive.content)
        assertEquals(listOf("back"), s.calls)
    }

    @Test fun deniedWhileSettlingBeforeTheNextStepStopsBeforeIt() = runTest {
        val s = DenyingScreen(denyPeek = false, denyStable = true)
        val out = runner(s).run(listOf(BatchStep("phone_back", "{}"), BatchStep("phone_back", "{}")), "c1").content
        assertEquals("app_access_unverified", out["reason"]!!.jsonPrimitive.content)
        assertEquals(1, out["completed"]!!.jsonPrimitive.int)
        assertEquals("false", out["steps"]!!.jsonArray.last().jsonObject["executed"]!!.jsonPrimitive.content)
        assertEquals(listOf("back"), s.calls)
    }
}
