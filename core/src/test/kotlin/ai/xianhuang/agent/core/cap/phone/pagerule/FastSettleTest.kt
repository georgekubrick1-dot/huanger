package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.action.ActionOutcome
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 引擎节拍(开关 SpeedFlags.fastSettle → [RuleFlowRunner] 的 fast)。假手机按虚拟时钟走:动作之后新页面过 loadMs 才出现。
 * 关着:按流的 settleMs 固定间隔重读,和 0.7.2.1 一致。开着:300ms 补查、有界面事件就提前读,等待总上限不变,结局相同。
 */
class FastSettleTest {
    private val pkg = "com.example.fast"
    private var n = 0
    private fun el(name: String, vid: String) =
        UiElement("@e${++n}", "Button", name, 500, 100, listOf(0, 60, 999, 140), "$pkg:id/$vid", true, false, false)

    private fun set(settleMs: Long? = null) = PageRuleSet.parse("""
    {"version":2,"revision":3,"cards":{"mode":"act"},"apps":[{"package":"$pkg","rules":[],
      "pages":[
        {"id":"f.a","type":"fa","name":"甲页","verified":true,"match":{"all":[{"vid":"to_b"}]},
         "controls":{"to_b":{"label":"看列表","sel":{"vid":"to_b"},"risk":"reversible"}}},
        {"id":"f.b","type":"fb","name":"乙页","verified":true,"match":{"all":[{"vid":"to_c"}]},
         "controls":{"to_c":{"label":"看详情","sel":{"vid":"to_c"},"risk":"reversible"}}},
        {"id":"f.c","type":"fc","name":"丙页","verified":true,"match":{"all":[{"vid":"result"}]},"controls":{}},
        {"id":"f.x","type":"fx","name":"过场页","verified":true,"match":{"all":[{"vid":"splash"}]},"controls":{}}
      ],
      "flows":[{"id":"f.flow","intent":"look","slots":[]${settleMs?.let { ",\"settleMs\":$it" }.orEmpty()},"steps":[
        {"on":"f.a","do":"tap","control":"to_b","expect":"f.b"},
        {"on":"f.b","do":"tap","control":"to_c","expect":"f.c"},
        {"on":"f.c","do":"stop","reason":"read"}]}]}]}
    """.trimIndent())!!

    private fun page(id: String) = when (id) {
        "a" -> ScreenSnapshot("a${++n}", pkg, listOf(el("看列表", "to_b")), 1080, 2400)
        "b" -> ScreenSnapshot("b${++n}", pkg, listOf(el("看详情", "to_c")), 1080, 2400)
        "c" -> ScreenSnapshot("c${++n}", pkg, listOf(el("结果在这里", "result")), 1080, 2400)
        "x" -> ScreenSnapshot("x${++n}", pkg, listOf(el("加载中", "splash")), 1080, 2400)
        else -> ScreenSnapshot("u${++n}", pkg, listOf(el("别的东西", "other")), 1080, 2400)
    }

    /**
     * 假手机。[loadMs] 动作后新页面多久出现;[stuck] 为真时点了也不换页;[between] 是新页面出现之前屏上显示什么(默认还是原页);
     * [eventAfterMs] 给了就在动作后这么久报一次界面变化(只报一次),否则 awaitChange 等满时限。
     */
    private inner class Phone(
        val rules: PageRuleSet, val fast: Boolean, val loadMs: Long = 0, val stuck: Boolean = false,
        val between: String? = null, val eventAfterMs: Long? = null,
    ) {
        var now = 0L
        val pauses = mutableListOf<Long>()
        val awaits = mutableListOf<Long>()
        val events = mutableListOf<Pair<String, String>>()
        val calls = mutableListOf<Part.ToolCall>()
        var reads = 0
        private val order = listOf("a", "b", "c")
        private var at = 0
        private var actedAt = 0L
        private var eventPending = false

        private fun shown(): String = when {
            at == 0 || now - actedAt >= loadMs -> order[at]
            else -> between ?: order[at - 1]
        }

        suspend fun read(): Pair<ScreenSnapshot, PageMatch?> {
            reads++
            val s = page(shown())
            return s to PageCardMatcher.match(rules.cardsFor(pkg), s)
        }

        suspend fun act(c: Part.ToolCall): ActionOutcome {
            calls += c
            actedAt = now
            eventPending = eventAfterMs != null
            if (!stuck && at < order.lastIndex) at++
            return ActionOutcome.Ran(ToolExecution(JsonObject(mapOf("ok" to JsonPrimitive(true), "changed" to JsonPrimitive(true)))), emptyList(), emptyList(), JsonObject(emptyMap()), 1)
        }

        suspend fun awaitChange(ms: Long): Boolean {
            awaits += ms
            val due = eventAfterMs?.let { actedAt + it - now }
            if (eventPending && due != null && due <= ms) { now += due.coerceAtLeast(0); eventPending = false; return true }
            now += ms
            return false
        }

        fun runner() = RuleFlowRunner(set = { rules }, read = ::read, act = ::act, routine = { null }, said = { emptyList() },
            emit = { name, detail -> events += name to detail }, clock = { now }, pause = { now += it; pauses += it },
            fast = { fast }, awaitChange = ::awaitChange)

        fun settleEvents() = events.filter { it.first == RuleFlowRunner.EVENT_SETTLE }
    }

    private suspend fun Phone.go() = runner().run("look", emptyMap())!!

    // ---- 关着:和基线一致 ----

    @Test fun offWaitsTheFixedGapExactlyAsBefore() = runTest {
        // 新页面 500ms 才出来:基线是动作后读一屏(还是原页)→ 等 1200ms → 再读(到了)。两步各等一次 1200ms。
        val p = Phone(set(), fast = false, loadMs = 500)
        val h = p.go()
        assertEquals("stop:read", h.reason)
        assertEquals(2, h.steps)
        assertEquals(listOf(1_200L, 1_200L), p.pauses)
        assertTrue("关着时不走界面事件", p.awaits.isEmpty())
        assertTrue("关着时不记节拍事件", p.settleEvents().isEmpty())
        assertEquals(2_400L, h.waitMs)
    }

    @Test fun offIsTheDefault() = runTest {
        // 不传 fast / awaitChange(老的调用方):同一条路径
        var now = 0L
        val pauses = mutableListOf<Long>()
        val rules = set()
        val phone = Phone(rules, fast = false, loadMs = 500)
        val r = RuleFlowRunner(set = { rules }, read = { phone.now = now; phone.read() }, act = { c -> phone.now = now; phone.act(c) },
            routine = { null }, said = { emptyList() }, emit = { _, _ -> }, clock = { now }, pause = { now += it; pauses += it })
        val h = r.run("look", emptyMap())!!
        assertEquals("stop:read", h.reason)
        assertEquals(listOf(1_200L, 1_200L), pauses)
    }

    @Test fun offNeverLandingKeepsTheBaselineBudgetAndOutcome() = runTest {
        val p = Phone(set(), fast = false, stuck = true)
        val h = p.go()
        // 每次点完等满 3 × 1200ms;点击被吞重做两次后按「没到预期页」交还
        assertEquals("unexpected_page:f.b/f.a", h.reason)
        assertFalse(h.ok)
        assertEquals(3, p.calls.size)
        assertEquals(List(9) { 1_200L }, p.pauses)
    }

    // ---- 开着 ----

    @Test fun onPollsEvery300msAndMovesOnAsSoonAsThePageLands() = runTest {
        val p = Phone(set(), fast = true, loadMs = 500)
        val h = p.go()
        assertEquals("stop:read", h.reason)
        assertEquals(2, h.steps)
        // 每步:读(原页)→ 等 300 → 读(原页)→ 等 300 → 读(到了)。等 600ms,基线是 1200ms
        assertEquals(listOf(300L, 300L, 300L, 300L), p.awaits)
        assertEquals(2, p.settleEvents().size)
        assertEquals("f.a waited=600ms reads=3 landed=f.b", p.settleEvents()[0].second)
        assertEquals("f.b waited=600ms reads=3 landed=f.c", p.settleEvents()[1].second)
        // 两次动作仍至少隔 actionCd(600ms):第二次点之前不再多等(已经隔了 600ms),也不会更快
        assertTrue(p.pauses.toString(), p.pauses.isEmpty())
        assertEquals(1_200L, h.waitMs)
    }

    @Test fun onReadsRightAwayWhenTheScreenReportsAChange() = runTest {
        // 界面 200ms 时报变化、新页面同时出来:醒来后合并 100ms 再读,一次就认出
        val p = Phone(set(), fast = true, loadMs = 200, eventAfterMs = 200)
        val h = p.go()
        assertEquals("stop:read", h.reason)
        assertEquals("f.a waited=300ms reads=2 landed=f.b", p.settleEvents()[0].second)
        // 合并等待各一次;第一步只等了 300ms,第二次点之前补足 actionCd(600ms)剩下的 300ms
        assertEquals(listOf(100L, 300L, 100L), p.pauses)
    }

    @Test fun onNeverMovesFasterThanTheActionCooldown() = runTest {
        // 页面立刻就到:开着也不连点,第二下仍等满 600ms
        val p = Phone(set(), fast = true, loadMs = 0)
        val h = p.go()
        assertEquals("stop:read", h.reason)
        assertEquals(listOf(600L), p.pauses)
        assertTrue(p.awaits.isEmpty())
    }

    @Test fun onNeverLandingWaitsTheSameTotalAndEndsTheSameWay() = runTest {
        val off = Phone(set(), fast = false, stuck = true)
        val on = Phone(set(), fast = true, stuck = true)
        val a = off.go()
        val b = on.go()
        assertEquals(a.reason, b.reason)
        assertEquals(a.ok, b.ok)
        assertEquals(a.steps, b.steps)
        assertEquals(off.calls.map { it.name to it.argsJson.replace(Regex("\"(ref|snapshotId)\":\"[^\"]*\""), "") },
            on.calls.map { it.name to it.argsJson.replace(Regex("\"(ref|snapshotId)\":\"[^\"]*\""), "") })
        // 每次点完:前 3 秒每 300ms 一次(10 次),剩下 600ms 一次,合计 3600ms,和基线的 3 × 1200ms 一样
        assertEquals(List(3) { List(10) { 300L } + 600L }.flatten(), on.awaits)
        assertEquals(a.waitMs, b.waitMs)
        assertEquals(10_800L, b.waitMs)
    }

    @Test fun onKeepsTheFlowsOwnGapAsTheBudget() = runTest {
        // 流自己设了 400ms 间隔:基线读 9 次、共 3600ms;开着总上限一样,3 秒之后按流的 400ms 走
        val on = Phone(set(settleMs = 400), fast = true, stuck = true)
        val off = Phone(set(settleMs = 400), fast = false, stuck = true)
        val a = off.go(); val b = on.go()
        assertEquals(a.reason, b.reason)
        assertEquals(List(3) { List(10) { 300L } + listOf(400L, 200L) }.flatten(), on.awaits)
        assertEquals(a.waitMs, b.waitMs)
    }

    @Test fun onDoesNotMistakeATransitionScreenForTheLanding() = runTest {
        // 转场中途闪过一张别的卡(过场页)再到预期页:补查读得密,闪过的页读得到,要再读一次确认,不当成落页
        val p = Phone(set(), fast = true, loadMs = 200, between = "x")
        val h = p.go()
        assertEquals("stop:read", h.reason)
        assertEquals(2, h.steps)
    }

    @Test fun onHandsBackWhenItStaysOnAnUnexpectedPage() = runTest {
        // 一直停在预期之外的卡上:连读两次都是它就不再等,按「没到预期页」交还;不在这页上做任何动作
        val p = Phone(set(), fast = true, loadMs = 60_000, between = "x")
        val h = p.go()
        assertEquals("unexpected_page:f.b/f.x", h.reason)
        assertFalse(h.ok)
        assertEquals(1, p.calls.size)
        assertEquals(listOf(300L), p.awaits)
    }

    @Test fun onHandsBackWhenThePageStaysUnrecognized() = runTest {
        // 一直认不出页:等满上限后交还,和关着时同一个结局
        val on = Phone(set(), fast = true, loadMs = 60_000, between = "?")
        val off = Phone(set(), fast = false, loadMs = 60_000, between = "?")
        val b = on.go(); val a = off.go()
        assertEquals("unexpected_page:f.b/unknown", a.reason)
        assertEquals(a.reason, b.reason)
        assertEquals(a.waitMs, b.waitMs)
        assertEquals(1, on.calls.size)
    }

    @Test fun handbackTextDoesNotMentionTheTiming() {
        // 等待时长和读屏次数只进运行记录,不进交给模型的说明:开关不改模型所见
        val plain = RuleFlowRunner.Handback("f.flow", 2, listOf("甲页 → 点「看列表」 → 乙页"), "stop:read", true, "s1")
        val timed = plain.copy(waitMs = 1_200, reads = 6)
        assertEquals(RuleFlowRunner.handbackText(plain), RuleFlowRunner.handbackText(timed))
        assertEquals(RuleFlowRunner.handbackJson(plain), RuleFlowRunner.handbackJson(timed))
    }
}
