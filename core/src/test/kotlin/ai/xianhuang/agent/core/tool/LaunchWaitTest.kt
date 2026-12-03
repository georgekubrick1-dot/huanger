package ai.xianhuang.agent.core.tool

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.uistate.LAUNCH_POLL_MS
import ai.xianhuang.agent.core.uistate.LAUNCH_WAIT_MAX_MS
import ai.xianhuang.agent.core.uistate.LAUNCH_WAIT_RECORD
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 刚打开 App 读不出按钮时先等一等再读(B5:多屏比价开头按位置点偏)。 */
class LaunchWaitTest {
    private fun call(name: String, args: String = "{}") = Part.ToolCall("c1", name, args)

    /** 前 [blankReads] 次读屏都是开屏页那样的空屏,之后读得出按钮。 */
    private class SlowApp(private val scope: TestScope, var blankReads: Int) : ScreenPort by FakeScreen() {
        var reads = 0
        val readAt = mutableListOf<Long>()
        private fun blank() = ScreenSnapshot("b$reads", "com.taobao.taobao", emptyList(), 1080, 2400)
        private fun page() = ScreenSnapshot("p$reads", "com.taobao.taobao",
            listOf("搜索", "淘宝闪购", "天猫超市", "百亿补贴", "充值中心", "我的淘宝").mapIndexed { i, n ->
                UiElement("@e${i + 1}", "button", n, 100 + i * 100, 200, listOf(i * 100, 150, i * 100 + 90, 250), null, true, false, false)
            }, 1080, 2400)
        override suspend fun snapshot(): ScreenSnapshot { reads++; readAt += scope.currentTime; return if (reads <= blankReads) blank() else page() }
        override suspend fun peek() = if (reads <= blankReads) blank() else page()
        override suspend fun openApp(packageName: String, cold: Boolean) = ai.xianhuang.agent.core.uistate.ActionResult.Ok(changed = true)
    }

    private fun quality(r: ToolExecution) = r.content["treeQuality"]?.jsonPrimitive?.content
    private fun waitRecord(vararg r: ToolExecution) = r.firstNotNullOfOrNull { it.record[LAUNCH_WAIT_RECORD]?.jsonObject }

    /** 打开 App 后读屏:前 [blank] 次读出来是空屏。返回 打开的结果、读屏结果、从打开后到读完过了多久。 */
    private suspend fun TestScope.launchThenObserve(blank: Int): Triple<ToolExecution, ToolExecution, Long> {
        val s = SlowApp(this, blankReads = blank)
        val d = toolDispatcher(s)
        val start = currentTime
        val launch = d.execute(call("phone_launch_app", """{"package":"com.taobao.taobao"}"""))
        val r = d.execute(call("phone_observe"))
        return Triple(launch, r, currentTime - start)
    }

    @Test fun readyAtHalfSecond() = runTest {
        val (launch, r, took) = launchThenObserve(blank = 1)
        assertTrue(r.content.toString().contains("充值中心"))
        assertEquals(LAUNCH_POLL_MS, took)
        val w = waitRecord(launch, r)!!
        assertEquals(true, w["ready"]!!.jsonPrimitive.boolean)
        assertEquals(LAUNCH_POLL_MS, w["waitedMs"]!!.jsonPrimitive.long)
        assertEquals(null, r.content["pageLoading"])
    }

    @Test fun readyAtFiveSeconds() = runTest {
        val (launch, r, took) = launchThenObserve(blank = 10)
        assertTrue(r.content.toString().contains("充值中心"))
        // 一读出按钮就继续,不多等
        assertEquals(5_000L, took)
        assertEquals(10, waitRecord(launch, r)!!["polls"]!!.jsonPrimitive.int)
    }

    @Test fun readyAtSevenSeconds() = runTest {
        val (launch, r, took) = launchThenObserve(blank = 14)
        assertTrue(r.content.toString().contains("充值中心"))
        assertEquals(7_000L, took)
        val w = waitRecord(launch, r)!!
        assertEquals(true, w["ready"]!!.jsonPrimitive.boolean)
        assertEquals(7_000L, w["waitedMs"]!!.jsonPrimitive.long)
    }

    @Test fun neverReadyStopsAtEightSecondsAndTellsModel() = runTest {
        val s = SlowApp(this, blankReads = 1000)
        val d = toolDispatcher(s)
        val launch = d.execute(call("phone_launch_app", """{"package":"com.taobao.taobao"}"""))
        val r = d.execute(call("phone_observe"))
        assertEquals("unusable", quality(r))
        // 最多等 8 秒
        assertEquals(LAUNCH_WAIT_MAX_MS, currentTime)
        val w = waitRecord(launch, r)!!
        assertEquals(false, w["ready"]!!.jsonPrimitive.boolean)
        assertEquals(LAUNCH_WAIT_MAX_MS, w["waitedMs"]!!.jsonPrimitive.long)
        // 不替模型乱点:读屏结果里说页面还在加载,让模型自己决定
        val shown = listOf(launch, r).first { it.content.toString().contains("pageLoading") }
        assertTrue(shown.content.toString().contains("still loading"))
        // 等过一轮就不再等,也不再重复说
        val t = currentTime
        val again = d.execute(call("phone_observe"))
        // 只剩读屏本身的一次空树重读(Mika #810),不再按打开 App 那样轮询
        assertEquals(t + 300L, currentTime)
        assertEquals(null, again.content["pageLoading"])
        assertEquals(null, waitRecord(again))
    }

    @Test fun readableAtOnceDoesNotWait() = runTest {
        val (launch, r, took) = launchThenObserve(blank = 0)
        assertEquals(0L, took)
        assertEquals(null, waitRecord(launch, r))
    }

    @Test fun noWaitWithoutLaunch() = runTest {
        val s = SlowApp(this, blankReads = 100)
        val d = toolDispatcher(s)
        val r = d.execute(call("phone_observe"))
        assertEquals("unusable", quality(r))
        // 不是刚打开 App:不轮询,只有读屏本身的一次空树重读(Mika #810)
        assertEquals(300L, currentTime)
        assertEquals(2, s.reads)
        assertEquals(null, waitRecord(r))
    }
}
