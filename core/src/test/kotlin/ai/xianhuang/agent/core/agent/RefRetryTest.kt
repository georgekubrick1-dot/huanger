package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.replay.Notes
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.RefRebind
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.20:单步编号过期、目标还在此刻的屏上而且认得准,照它重做一次。屏的样子取自 12-24、12-25 的原始记录:
 * 13r-xianyu-1-s3r30a1-131918 第 2 步(闲鱼搜索框的预置词自己轮换,页面一动没动)、pld-chrome-1-s3r30a2-155529 第 2 步(地址栏)、
 * honor-hhealth-20-s3r30a1-123402 第 5 步(「我的」页签拿了新编号)、pld-damai-6-s3r30a2-172951 第 3 步(大麦轮播图换了一张)。
 */
class RefRetryTest {
    private data class E(
        val name: String, val b: List<Int>, val id: String? = null, val role: String = "TextView",
        val editable: Boolean = false, val scrollable: Boolean = false, val clickable: Boolean = true,
    )

    private fun shot(id: String, els: List<E>, pkg: String = "com.taobao.idlefish") = ScreenSnapshot(id, pkg, els.mapIndexed { i, e ->
        UiElement("@e${i + 1}", e.role, e.name, (e.b[0] + e.b[2]) * 1080 / 1998, (e.b[1] + e.b[3]) * 2400 / 1998, e.b, e.id, e.clickable, e.editable, e.scrollable)
    }, 1080, 2400)

    private fun searchBar(word: String) = E("$word,搜索,点击跳转到搜索激活页", listOf(122, 100, 760, 145), "com.taobao.idlefish:id/search_bar_layout", "RelativeLayout")
    private val tabs = listOf(
        E("关注", listOf(30, 40, 130, 80)), E("推荐", listOf(160, 40, 260, 80)), E("武汉", listOf(290, 40, 390, 80)),
        E("我的，未选中状态", listOf(800, 940, 999, 999), role = "FrameLayout"),
    )

    /** 每读一次换一屏;只认刚读到的那一屏的编号,页面重读后旧编号一律过期(端口的做法)。 */
    private class Rotating(private val frames: List<ScreenSnapshot>) : ScreenPort by Notes.screen() {
        var reads = 0
        val taps = mutableListOf<String>()
        private val now get() = frames[minOf(reads, frames.size) - 1]
        /** 点之前屏上已经又换了的次数:头几次照旧报过期。 */
        var staleTaps = 1
        override suspend fun waitStable(timeoutMs: Long) = true
        override suspend fun snapshot(): ScreenSnapshot { reads++; return now }
        override suspend fun peek(): ScreenSnapshot = now
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult {
            if (staleTaps-- > 0) return ActionResult.Failed("ref_expired")
            taps += now.elements.first { it.ref == ref }.name
            return ActionResult.Ok(changed = true)
        }
    }

    private val events = mutableListOf<RunEvent>()
    private val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
    private fun call(id: String, tool: String, args: String = "{}") = ModelReply(listOf(Part.ToolCall(id, tool, args)), StopReason.ToolUse, null)
    private fun results(m: FakeModel): List<JsonObject> = m.requests.last().flatMap { it.parts }.filterIsInstance<Part.ToolResult>().map { Json.parseToJsonElement(it.content).jsonObject }
    private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.contentOrNull

    @Test fun aRotatingSearchBoxIsTappedInTheSameStep() = runTest {
        val port = Rotating(listOf("富士相机x100v", "富士x100v", "x100v").mapIndexed { i, w -> shot("k${i + 1}", tabs + searchBar(w)) })
        val m = FakeModel(call("o", "phone_observe"), call("t", "phone_tap", """{"ref":"@e5","snapshotId":"p1","reason":"点搜索框"}"""), text("点到了"))
        AgentLoop(m, toolDispatcher(port, inlineScreen = true), "BASE", sink = sink).run("闲鱼上搜一下 iPad mini 6")
        assertEquals(listOf("富士x100v,搜索,点击跳转到搜索激活页"), port.taps)
        // 模型只收到一条结果:做成了,落在哪个控件上说清楚
        val r = results(m)
        assertEquals(2, r.size)
        assertEquals("true", r[1].s("ok"))
        assertEquals("富士x100v,搜索,点击跳转到搜索激活页", r[1].s("relocatedTo"))
        assertTrue(events.filterIsInstance<RunEvent.State>().single { it.name == RefRetry.EVENT }.detail.orEmpty().contains("renamed"))
        // 模型只被请了三次:观察、点、收尾
        assertEquals(3, m.requests.size)
    }

    @Test fun theSameTabWithANewRefIsTappedInTheSameStep() = runTest {
        val port = Rotating(listOf(shot("k1", tabs + E("头条", listOf(0, 200, 999, 300))), shot("k2", listOf(E("公告", listOf(0, 0, 999, 30))) + tabs)))
        val m = FakeModel(call("o", "phone_observe"), call("t", "phone_tap", """{"ref":"@e4","snapshotId":"p1"}"""), text("点到了"))
        AgentLoop(m, toolDispatcher(port, inlineScreen = true), "BASE", sink = sink).run("看看我的")
        assertEquals(listOf("我的，未选中状态"), port.taps)
        val r = results(m)[1]
        assertEquals("true", r.s("ok")); assertEquals("true", r.s("relocated")); assertNull(r.s("relocatedTo"))
    }

    /** 没有资源 ID 也没名字的搜索框(转转)、没有资源 ID 只换了词的(闲鱼):位置大小没变、页面没动才算同一个。 */
    @Test fun aControlWithoutAnIdIsFoundByItsFrameOnAStillPage() = runTest {
        val frame = listOf(122, 100, 760, 145)
        fun page(id: String, box: E, others: List<E> = tabs) = shot(id, others + box)
        fun find(before: ScreenSnapshot, now: ScreenSnapshot, seen: Boolean = true) = RefRebind.find(before.elements.last(), before, now, seen)
        val blank = page("a", E("", frame, role = "ViewGroup"))
        assertEquals("@e5", find(blank, page("b", E("", frame, role = "ViewGroup")))!!.element.ref)
        assertTrue(find(page("a", E("相机", frame)), page("b", E("手机", listOf(124, 100, 760, 146))))!!.renamed)
        // 中间做过别的动作、位置或大小变了、那里有两个、类型不同:照旧过期
        assertNull(find(blank, page("b", E("", frame, role = "ViewGroup")), seen = false))
        assertNull(find(blank, page("b", E("", listOf(122, 160, 760, 205), role = "ViewGroup"))))
        assertNull(find(blank, page("b", E("", frame, role = "ViewGroup"), tabs + E("", frame, role = "ViewGroup"))))
        assertNull(find(blank, page("b", E("", frame, role = "ImageView"))))
        // 页面换了:同一个位置上是别的东西
        assertNull(find(blank, page("b", E("", frame, role = "ViewGroup"), tabs.map { it.copy(b = listOf(it.b[0], it.b[1] + 300, it.b[2], it.b[3] + 300).map { v -> minOf(v, 999) }) })))
        // 横滑的一小条里换了一张
        val strip = E("", listOf(0, 80, 999, 200), scrollable = true, role = "RecyclerView")
        assertNull(find(page("a", E("相机", frame), tabs + strip), page("b", E("手机", frame), tabs + strip)))
    }

    @Test fun anUncertainTargetStillExpires() = runTest {
        // 两个同名的:不猜
        val port = Rotating(listOf(shot("k1", tabs + E("使用", listOf(700, 300, 900, 340))),
            shot("k2", tabs + E("使用", listOf(700, 400, 900, 440)) + E("使用", listOf(700, 500, 900, 540)))))
        val m = FakeModel(call("o", "phone_observe"), call("t", "phone_tap", """{"ref":"@e5","snapshotId":"p1"}"""), text("过期了"))
        AgentLoop(m, toolDispatcher(port, inlineScreen = true), "BASE", sink = sink).run("看看优惠券")
        assertTrue(port.taps.isEmpty())
        assertEquals("ref_expired", results(m)[1].s("error"))
        assertTrue(events.none { it is RunEvent.State && it.name == RefRetry.EVENT })
    }

    @Test fun aRenamedButtonThatNowPaysIsNotPressed() = runTest {
        fun button(name: String) = E(name, listOf(600, 900, 980, 970), "com.x:id/submit", "Button")
        val port = Rotating(listOf(shot("k1", tabs + button("下一步")), shot("k2", tabs + button("立即支付 ¥19.90"))))
        val m = FakeModel(call("o", "phone_observe"), call("t", "phone_tap", """{"ref":"@e5","snapshotId":"p1"}"""), text("过期了"))
        AgentLoop(m, toolDispatcher(port, inlineScreen = true), "BASE", sink = sink).run("看看这个订单")
        assertTrue(port.taps.isEmpty())
        assertEquals("ref_expired", results(m)[1].s("error"))
    }

    @Test fun matchingLooksAtIdentityNotJustTheName() {
        fun el(s: ScreenSnapshot, name: String) = s.elements.first { it.name == name }
        fun find(before: ScreenSnapshot, name: String, now: ScreenSnapshot, seen: Boolean = true) = RefRebind.find(el(before, name), before, now, seen)
        // 地址栏:框里的字变了、左边沿挪了、页面内容也换了,还是那个框
        fun bar(text: String, left: Int) = E(text, listOf(left, 0, 589, 70), "com.android.chrome:id/url_bar", "EditText", editable = true)
        val before = shot("p1", listOf(bar("www.gov.cn. 连接不安全", 346), E("要闻", listOf(0, 100, 300, 140))), "com.android.chrome")
        val now = shot("p2", listOf(bar("www.gov.cn", 156), E("政策", listOf(0, 100, 300, 140))), "com.android.chrome")
        assertEquals("www.gov.cn", find(before, "www.gov.cn. 连接不安全", now)!!.element.name)
        // 搜索框换了词:只有它就是模型刚看过的那一屏上的控件才算,之后做过动作就不算
        val a = shot("p1", tabs + searchBar("富士相机x100v")); val b = shot("p2", tabs + searchBar("x100v"))
        assertTrue(find(a, a.elements.last().name, b)!!.renamed)
        assertNull(find(a, a.elements.last().name, b, seen = false))
        // 页面整体滚了、换了 App:不算
        val moved = shot("p2", tabs.map { it.copy(b = listOf(it.b[0], (it.b[1] + 200) % 900, it.b[2], (it.b[3] + 200) % 900)) } + searchBar("x100v"))
        assertNull(find(a, a.elements.last().name, moved))
        assertNull(find(a, "推荐", shot("p2", tabs, "com.eg.android.AlipayGphone")))
        // 轮播图换了一张:横条里的内容换了就是另一样东西
        fun banner(name: String) = listOf(E("", listOf(0, 0, 999, 999), role = "RecyclerView", scrollable = true, clickable = false),
            E("", listOf(0, 109, 999, 272), role = "ViewPager", scrollable = true, clickable = false), E(name, listOf(0, 190, 200, 272), "cn.damai:id/banner", "RelativeLayout"))
        val c = shot("p1", tabs + banner("梁博 音乐节")); val d = shot("p2", tabs + banner("痛仰乐队 音乐节"))
        assertNull(find(c, "梁博 音乐节", d))
        // 整页都在一个大的翻页容器里(TapTap 首页)不算横条
        fun page(name: String) = listOf(E("", listOf(0, 0, 999, 930), role = "ViewPagerExt", scrollable = true, clickable = false),
            E(name, listOf(44, 45, 734, 84), "com.taptap.app.game:id/viewSearchContent", "ViewGroup"))
        assertEquals("崩坏 星穹铁道", find(shot("p1", tabs + page("Phigros")), "Phigros", shot("p2", tabs + page("崩坏 星穹铁道")))!!.element.name)
    }
}
