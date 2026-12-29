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

    /** 0.7.3.7 C6:动作后附的屏发了全量时,运行记录上写原因(只进记录,不给模型)。点一下整页都换了:差异太多,发全量。 */
    @Test fun fullScreenReasonGoesToTheRecordOnly() = runTest {
        val flip = object : ScreenPort by FakeScreen() {
            var reads = 0
            private fun page(names: List<String>) = ScreenSnapshot("f$reads", "com.taobao.taobao", names.mapIndexed { i, n ->
                UiElement("@e${i + 1}", "button", n, 100 + i * 100, 200, listOf(i * 100, 150, i * 100 + 90, 250), null, true, false, false)
            }, 1080, 2400)
            var tapped = false
            private fun now() = if (!tapped) page((1..8).map { "首页$it" }) else page((1..8).map { "详情$it" })
            override suspend fun snapshot(): ScreenSnapshot { reads++; return now() }
            override suspend fun peek() = now()
            override suspend fun tapXY(x: Int, y: Int): ai.xianhuang.agent.core.uistate.ActionResult { tapped = true; return ai.xianhuang.agent.core.uistate.ActionResult.Ok(changed = true) }
        }
        val d = toolDispatcher(flip, inlineScreen = true)
        d.execute(call("phone_observe"))
        val tap = d.execute(call("phone_tap", """{"x":100,"y":200}"""))
        assertEquals(ai.xianhuang.agent.core.uistate.InterfaceUpdate.FULL_TOO_MANY_CHANGES, tap.record[ai.xianhuang.agent.core.uistate.SCREEN_FULL_RECORD]?.jsonPrimitive?.content)
        assertTrue(ai.xianhuang.agent.core.uistate.SCREEN_FULL_RECORD !in tap.content.toString())
    }

    // C5:读出按钮之后再看一眼,页面样子没变才继续(多等一眼 LAUNCH_POLL_MS)
    @Test fun readyAtHalfSecond() = runTest {
        val (launch, r, took) = launchThenObserve(blank = 1)
        assertTrue(r.content.toString().contains("充值中心"))
        assertEquals(2 * LAUNCH_POLL_MS, took)
        val w = waitRecord(launch, r)!!
        assertEquals(true, w["ready"]!!.jsonPrimitive.boolean)
        assertEquals(true, w["steady"]!!.jsonPrimitive.boolean)
        assertEquals(2 * LAUNCH_POLL_MS, w["waitedMs"]!!.jsonPrimitive.long)
        assertEquals(null, r.content["pageLoading"])
    }

    @Test fun readyAtFiveSeconds() = runTest {
        val (launch, r, took) = launchThenObserve(blank = 10)
        assertTrue(r.content.toString().contains("充值中心"))
        // 读出按钮、再看一眼没变就继续,不多等
        assertEquals(5_000L + LAUNCH_POLL_MS, took)
        assertEquals(11, waitRecord(launch, r)!!["polls"]!!.jsonPrimitive.int)
    }

    @Test fun readyAtSevenSeconds() = runTest {
        val (launch, r, took) = launchThenObserve(blank = 14)
        assertTrue(r.content.toString().contains("充值中心"))
        assertEquals(7_000L + LAUNCH_POLL_MS, took)
        val w = waitRecord(launch, r)!!
        assertEquals(true, w["ready"]!!.jsonPrimitive.boolean)
        assertEquals(7_000L + LAUNCH_POLL_MS, w["waitedMs"]!!.jsonPrimitive.long)
    }

    /** 到上限前最后一眼才读出按钮:算好了(不说还在加载),只是没等到不变。 */
    @Test fun readyOnTheLastLookIsReadyButNotSteady() = runTest {
        val (launch, r, took) = launchThenObserve(blank = 16)
        assertTrue(r.content.toString().contains("充值中心"))
        assertEquals(LAUNCH_WAIT_MAX_MS, took)
        val w = waitRecord(launch, r)!!
        assertEquals(true, w["ready"]!!.jsonPrimitive.boolean)
        assertEquals(false, w["steady"]!!.jsonPrimitive.boolean)
        assertEquals(null, listOf(launch, r).firstNotNullOfOrNull { it.content["pageLoading"] })
    }

    /** 首页读得出了、东西还在一个个加出来(控件变多):等它不再变再交给模型(C5,复盘 R3-3)。 */
    @Test fun aPageStillFillingInIsWaitedFor() = runTest {
        val growing = object : ScreenPort by FakeScreen() {
            var reads = 0
            // 第 1 眼空屏;第 2 眼 6 个按钮;第 3 眼起 9 个(列表加载出来),之后不变
            private fun now() = ScreenSnapshot("g$reads", "com.taobao.taobao", when (reads) {
                1 -> emptyList()
                2 -> (1..6).map { b("入口$it", it) }
                else -> (1..6).map { b("入口$it", it) } + (7..9).map { b("商品$it", it) }
            }, 1080, 2400)
            private fun b(n: String, i: Int) = UiElement("@e$i", "button", n, 100, 100 + i * 80, listOf(0, i * 80, 999, i * 80 + 70), null, true, false, false)
            override suspend fun snapshot(): ScreenSnapshot { reads++; return now() }
            override suspend fun peek() = now()
            override suspend fun openApp(packageName: String, cold: Boolean) = ai.xianhuang.agent.core.uistate.ActionResult.Ok(changed = true)
        }
        val d = toolDispatcher(growing)
        val start = currentTime
        val launch = d.execute(call("phone_launch_app", """{"package":"com.taobao.taobao"}"""))
        val r = d.execute(call("phone_observe"))
        assertTrue(r.content.toString(), r.content.toString().contains("商品9"))
        // 第 2 眼(0.5 秒)读得出但还在变,第 4 眼(1.5 秒)和第 3 眼一样才继续
        assertEquals(3 * LAUNCH_POLL_MS, currentTime - start)
        assertEquals(true, waitRecord(launch, r)!!["steady"]!!.jsonPrimitive.boolean)
    }

    /** 轮播换字、倒计时变数不算没好:页面样子(控件)没变就继续。 */
    @Test fun aRotatingBannerDoesNotKeepItWaiting() = runTest {
        val banner = object : ScreenPort by FakeScreen() {
            var reads = 0
            private fun now() = ScreenSnapshot("r$reads", "com.taobao.taobao", if (reads == 1) emptyList() else
                listOf(UiElement("@e1", "button", "活动第${reads}张", 500, 100, listOf(0, 0, 999, 200), null, true, false, false)) +
                    listOf("搜索", "淘宝闪购", "天猫超市", "百亿补贴", "充值中心").mapIndexed { i, n ->
                        UiElement("@e${i + 2}", "button", n, 100 + i * 100, 300, listOf(i * 100, 250, i * 100 + 90, 350), null, true, false, false)
                    }, 1080, 2400)
            override suspend fun snapshot(): ScreenSnapshot { reads++; return now() }
            override suspend fun peek() = now()
            override suspend fun openApp(packageName: String, cold: Boolean) = ai.xianhuang.agent.core.uistate.ActionResult.Ok(changed = true)
        }
        val d = toolDispatcher(banner)
        val start = currentTime
        d.execute(call("phone_launch_app", """{"package":"com.taobao.taobao"}"""))
        d.execute(call("phone_observe"))
        assertEquals(2 * LAUNCH_POLL_MS, currentTime - start)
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
