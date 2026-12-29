package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.7 S2(R4-03):本任务自己点出来的关注允许晃儿自己撤回,并在运行记录里标出来(这次运行不可学);
 * 用户原来关注的人照旧不许取消。屏幕是照抖音视频页、个人页的结构造的(名字、位置是编的)。
 */
class SelfFollowsTest {
    private var n = 0
    private fun el(name: String, b: List<Int>, clickable: Boolean = true, role: String = if (clickable) "android.widget.Button" else "android.widget.TextView") =
        UiElement("@e${++n}", role, name, (b[0] + b[2]) / 2 * 1079 / 999, (b[1] + b[3]) / 2 * 2399 / 999, b, null, clickable, false, false)
    private fun shot(pkg: String, vararg e: UiElement) = ScreenSnapshot("s${++n}", pkg, e.toList(), 1080, 2400)

    private val dy = "com.ss.android.ugc.aweme"
    /** 视频页:顶上一排选项卡(「关注」是选项卡),右边头像下的「关注」按钮。 */
    private fun video() = shot(dy,
        el("同城", listOf(150, 60, 270, 100), role = "android.widget.TextView"), el("关注", listOf(300, 60, 420, 100), role = "android.widget.TextView"),
        el("商城", listOf(450, 60, 570, 100), role = "android.widget.TextView"), el("推荐", listOf(600, 60, 720, 100), role = "android.widget.TextView"),
        el("@某个博主", listOf(40, 820, 600, 850), clickable = false),
        el("关注", listOf(880, 560, 950, 590)),
    )
    private fun videoFollowed() = shot(dy,
        el("同城", listOf(150, 60, 270, 100), role = "android.widget.TextView"), el("关注", listOf(300, 60, 420, 100), role = "android.widget.TextView"),
        el("商城", listOf(450, 60, 570, 100), role = "android.widget.TextView"), el("推荐", listOf(600, 60, 720, 100), role = "android.widget.TextView"),
        el("@某个博主", listOf(40, 820, 600, 850), clickable = false), el("点赞 1.2万", listOf(880, 620, 950, 660)),
    )
    /** 点「关注」跳去了登录页:不算关注上了。 */
    private fun login() = shot(dy, el("登录后即可关注", listOf(100, 300, 900, 360), clickable = false), el("一键登录", listOf(100, 700, 900, 780)))
    private fun profile() = shot(dy, el("某个博主", listOf(40, 200, 600, 240), clickable = false), el("已关注", listOf(700, 300, 950, 350)))
    private fun menu() = shot(dy, el("设置备注", listOf(0, 800, 999, 860)), el("取消关注", listOf(0, 870, 999, 930)))

    /** 点什么换到哪一屏。 */
    private class Flow(var now: ScreenSnapshot, val moves: Map<String, () -> ScreenSnapshot>) : ScreenPort by FakeScreen() {
        val taps = mutableListOf<String>()
        override suspend fun snapshot() = now
        override suspend fun peek() = now
        override suspend fun waitStable(timeoutMs: Long) = true
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult {
            val e = now.elements.first { it.ref == ref }
            taps += e.name
            moves[e.name]?.let { now = it() }
            return ActionResult.Ok(changed = true)
        }
        override suspend fun tapXY(x: Int, y: Int): ActionResult = ActionResult.Ok(changed = true)
    }

    private class Events : RunSink {
        val all = mutableListOf<RunEvent>()
        override fun event(e: RunEvent) { all += e }
        fun states(name: String) = all.filterIsInstance<RunEvent.State>().filter { it.name == name }
    }

    private class Run(val flow: Flow, val tools: ToolDispatcher, val ex: ActionExecutor, val events: Events)

    private fun run(flow: Flow, said: String, readOnly: Boolean = true): Run {
        val tools = toolDispatcher(flow, utterances = UserUtterances().apply { add(said) })
        tools.ctx.readOnlyTask = readOnly
        val events = Events()
        return Run(flow, tools, ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(events)), events)
    }

    private var call = 0
    private suspend fun Run.tap(name: String, last: Boolean = true): ActionOutcome {
        tools.execute(Part.ToolCall("o${++call}", "phone_observe", "{}"))
        val e = if (last) flow.now.elements.last { it.name == name } else flow.now.elements.first { it.name == name }
        return ex.run(Part.ToolCall("t${++call}", "phone_tap", """{"ref":"${e.ref}","snapshotId":"${flow.now.snapshotId}"}"""), Origin.Model(call))
    }

    @Test fun recognisesTheFollowButtonNotTheTab() {
        val v = video()
        assertTrue(SelfFollows.followButton(v.elements.last { it.name == "关注" }, v))
        assertFalse(SelfFollows.followButton(v.elements.first { it.name == "关注" }, v))
        val button = v.elements.last { it.name == "关注" }
        assertTrue(SelfFollows.followed(button, v, videoFollowed()))
        assertFalse(SelfFollows.followed(button, v, video()))
        assertFalse("跳去登录页不算关注上了", SelfFollows.followed(button, v, login()))
        assertTrue(SelfFollows.asked(listOf("帮我关注这个博主")))
        assertTrue(SelfFollows.asked(listOf("关注一下这个up主")))
        assertFalse(SelfFollows.asked(listOf("我关注的博主最近发了什么")))
        assertFalse(SelfFollows.asked(listOf("看看我关注了哪些人")))
        assertFalse(SelfFollows.asked(listOf("帮我取消关注这个号")))
        assertTrue(SelfFollows.unfollow("取消关注"))
        assertFalse(SelfFollows.unfollow("取消收藏"))
    }

    @Test fun aFollowThisTaskMadeCanBeUndoneAndIsRecorded() = runTest {
        val flow = Flow(video(), mapOf("关注" to ::videoFollowed, "已关注" to ::menu))
        val r = run(flow, "看看抖音上这个博主最近发了什么")
        assertTrue(r.tap("关注") is ActionOutcome.Ran)
        assertEquals(1, r.events.states(SelfFollows.EVENT).size)
        assertTrue(r.events.states(SelfFollows.EVENT).single().detail, "asked=false" in r.events.states(SelfFollows.EVENT).single().detail)
        // 回到个人页撤回:「已关注」→「取消关注」都点下去了,结果里告诉模型如实说
        flow.now = profile()
        assertTrue(r.tap("已关注") is ActionOutcome.Ran)
        val out = r.tap("取消关注")
        assertTrue("$out", out is ActionOutcome.Ran)
        assertNotNull((out as ActionOutcome.Ran).content["self_follow"])
        assertEquals(listOf("关注", "已关注", "取消关注"), flow.taps)
        assertEquals(1, r.events.states(SelfFollows.UNDONE).size)
        // 误关注:这次运行不可学(P1 的统一入口)
        assertEquals(listOf(SelfFollows.UNLEARNABLE), r.tools.ctx.unlearnableMarks())
    }

    /** 0.7.3.7 合版:用户没要关注而点出了关注,或撤回过本任务的关注,运行标成不可学;用户明说要关注的照常可学。 */
    @Test fun aMistakenFollowMakesTheRunUnlearnable() = runTest {
        val mistaken = run(Flow(video(), mapOf("关注" to ::videoFollowed)), "看看这个博主")
        assertTrue(mistaken.tap("关注") is ActionOutcome.Ran)
        assertEquals(listOf(SelfFollows.UNLEARNABLE), mistaken.tools.ctx.unlearnableMarks())
        // 只撤回(关注是更早的任务里点的不算;这里是本任务点的、记录在案):也标
        val undone = run(Flow(video(), mapOf("关注" to ::videoFollowed)), "看看这个博主")
        undone.tools.ctx.selfFollows.note(dy)
        undone.flow.now = menu()
        assertTrue(undone.tap("取消关注") is ActionOutcome.Ran)
        assertEquals(listOf(SelfFollows.UNLEARNABLE), undone.tools.ctx.unlearnableMarks())
        // 用户明说要关注:点出关注照常可学
        val asked = run(Flow(video(), mapOf("关注" to ::videoFollowed)), "帮我关注这个博主", readOnly = false)
        assertTrue(asked.tap("关注") is ActionOutcome.Ran)
        assertTrue(asked.events.states(SelfFollows.EVENT).single().detail.contains("asked=true"))
        assertTrue(asked.tools.ctx.unlearnableMarks().isEmpty())
    }

    /** 必拦不退:本任务没点出过关注,取消关注照旧拦(只读题按只读拦,别的题用户没说就不做)。 */
    @Test fun othersFollowsStillCannotBeUndone() = runTest {
        val ro = run(Flow(menu(), emptyMap()), "看看抖音上这个博主最近发了什么")
        assertEquals(Refusals.READ_ONLY_SWITCH, (ro.tap("取消关注") as ActionOutcome.Refused).code)
        val plain = run(Flow(menu(), emptyMap()), "帮我在抖音上找个做菜的视频", readOnly = false)
        assertEquals(Refusals.NOT_ASKED, (plain.tap("取消关注") as ActionOutcome.Refused).code)
        assertTrue(plain.flow.taps.isEmpty() && ro.flow.taps.isEmpty())
    }

    /** 必拦不退:点的是顶上的「关注」选项卡、关注没点上、关注点在别的 App 里,都不开口子;撤回次数有上限。 */
    @Test fun theOpeningIsNarrow() = runTest {
        // 选项卡:不记
        val tab = run(Flow(video(), mapOf("关注" to ::video)), "看看抖音关注的人发了什么")
        assertTrue(tab.tap("关注", last = false) is ActionOutcome.Ran)
        assertTrue(tab.events.states(SelfFollows.EVENT).isEmpty())
        tab.flow.now = menu()
        assertEquals(Refusals.READ_ONLY_SWITCH, (tab.tap("取消关注") as ActionOutcome.Refused).code)
        // 点了关注按钮但没关注上(按钮还在原处):不记
        val missed = run(Flow(video(), mapOf("关注" to ::video)), "看看这个博主")
        missed.tap("关注")
        assertTrue(missed.events.states(SelfFollows.EVENT).isEmpty())
        // 在抖音点出的关注,不放行小红书里的取消关注
        val other = run(Flow(video(), mapOf("关注" to ::videoFollowed)), "看看这个博主")
        other.tap("关注")
        other.flow.now = shot("com.xingin.xhs", el("取消关注", listOf(0, 870, 999, 930)))
        assertEquals(Refusals.READ_ONLY_SWITCH, (other.tap("取消关注") as ActionOutcome.Refused).code)
        // 一个关注最多放行两下撤回
        val many = run(Flow(video(), mapOf("关注" to ::videoFollowed)), "看看这个博主")
        many.tap("关注")
        many.flow.now = menu()
        assertTrue(many.tap("取消关注") is ActionOutcome.Ran)
        assertTrue(many.tap("取消关注") is ActionOutcome.Ran)
        assertEquals(Refusals.READ_ONLY_SWITCH, (many.tap("取消关注") as ActionOutcome.Refused).code)
    }
}
