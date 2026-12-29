package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.agent.EffectGate
import ai.xianhuang.agent.core.agent.EffectStatus
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.Observation
import ai.xianhuang.agent.core.observation.Place
import ai.xianhuang.agent.core.rules.Tier
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.SystemAction
import ai.xianhuang.agent.core.uistate.SystemActionResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 荣耀计时器设上了也显示「未确认」(0.7.3.7 R1 问题 3,0.7.3.8 线 α 第 3 条):phone_set_timer 打开荣耀时钟的计时页(dispatched),
 * 模型点预设后读回「0 小时9分58秒 / 00:09:58」,账本期望的却是标签「10分钟计时」,对不上,回答末尾挂「这一步没能确认」。
 * 走分发器记账(和真机同一条路),屏上文字取自 honor_s5-new_r1、honor_s5-old_r2。
 */
class TimerReadbackTest {
    private val clock = "com.hihonor.deskclock"

    private class Honor : ScreenPort by FakeScreen() {
        override suspend fun systemAction(action: SystemAction) = SystemActionResult(ActionResult.Ok(), "com.hihonor.deskclock", showing = true)
    }

    private val base = System.currentTimeMillis()
    private fun read(id: Int, sec: Double, text: String) =
        Observation(ObsKind.Read, text, place = Place.app(clock), id = id, atMs = base + (sec * 1000).toLong())

    private suspend fun set(label: String): ToolDispatcher = toolDispatcher(Honor()).also {
        it.execute(Part.ToolCall("t", "phone_set_timer", """{"seconds":600,"label":"$label"}"""), 2)
    }

    private val idle = "当前 App:com.hihonor.deskclock\n59\n00\n01\n1 分钟\n3 分钟\n5 分钟\n10 分钟\n15 分钟\n30 分钟\n重置\n铃声\n开始\n闹钟\n世界时钟\n秒表\n计时器"

    @Test fun readBackCountdownSettlesTheTimer() = runTest {
        val d = set("10分钟计时")
        d.ctx.effects.noteRead(read(10, 6.4, "当前 App:com.hihonor.deskclock\n0 小时9分58秒\n重置\n铃声\n暂停\n00:09:58\n闹钟\n世界时钟\n秒表\n计时器"))
        val gate = EffectGate(d.ctx.effects, handback = { Tier.On }) { Tier.On }
        gate.beforeAnswer(10)
        val a = gate.afterAnswer("10 分钟计时器已经设好并正在倒计时。", child = false)
        assertTrue(a.unconfirmed.toString(), a.unconfirmed.isEmpty())
        assertEquals("10 分钟计时器已经设好并正在倒计时。", a.answer)
        assertEquals(EffectStatus.DoneVerified, d.ctx.effects.all.single().status)
    }

    @Test fun presetButtonWithTheSameWordsAsTheLabelIsNotATimer() = runTest {
        // 反例(s5-old_r2):标签「10分钟」,模型点了「重置」还没开新计时,空闲页上的预设按钮「10 分钟」以前被当成设上了
        val d = set("10分钟")
        d.ctx.effects.noteRead(read(10, 7.4, idle))
        assertEquals(EffectStatus.Dispatched, d.ctx.effects.all.single().status)
        val gate = EffectGate(d.ctx.effects, handback = { Tier.On }) { Tier.On }
        gate.beforeAnswer(10)
        assertEquals(listOf("第2步 新建 计时器 10分钟"), gate.afterAnswer("设好了。", child = false).unconfirmed)
    }
}
