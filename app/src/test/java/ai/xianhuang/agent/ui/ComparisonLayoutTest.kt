package ai.xianhuang.agent.ui

import ai.xianhuang.agent.task.ComparisonStatus
import ai.xianhuang.agent.ui.theme.DarkColors
import ai.xianhuang.agent.ui.theme.LightColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComparisonLayoutTest {
    /** 真机 c1:小红书+大众点评找热干面(phone_parallel_run)时小窗也写「没比完」;办别的事要写「没办完」。 */
    @Test
    fun `办别的事没做完写没办完_比价写没比完`() {
        val t = ComparisonStatus.Unfinished
        assertEquals(ai.xianhuang.agent.R.string.comparison_status_unfinished, ComparisonLayout.statusRes(t))
        assertEquals(ai.xianhuang.agent.R.string.comparison_status_unfinished_task, ComparisonLayout.statusRes(t, general = true))
        assertEquals(ai.xianhuang.agent.R.string.comparison_status_done, ComparisonLayout.statusRes(ComparisonStatus.Done, general = true))
    }

    @Test
    fun `每块屏的接管状态和单屏拉满时左上角同一套`() {
        assertEquals(PipControl.Huanger, ComparisonLayout.control(false))
        val you = ComparisonLayout.control(true)
        assertEquals(PipControl.Operator.You, you.operator)
        assertEquals(PipControl.Action.HandBackFromPip, you.action)
    }

    @Test
    fun `同一时刻只放大一块_放大另一块时原来那块收起并退出拉满`() {
        val before = mapOf(1 to PipUi(expanded = true, full = true), 2 to PipUi(), 3 to PipUi())
        val after = ComparisonLayout.expand(before, 2)
        assertTrue(after.getValue(2).expanded)
        assertFalse(after.getValue(1).expanded)
        assertFalse(after.getValue(1).full)
        assertFalse(after.getValue(3).expanded)
    }
}

class PipToneTest {
    @Test
    fun `单屏三种状态和多屏对应状态的颜色辉光一致`() {
        // 进行中:细绿边;要你处理:橙色呼吸 + 光晕;完成:没有边框光、略淡
        assertEquals(PipTone.of(PipMode.Running).glow, PipTone.of(ComparisonStatus.Running).glow)
        assertEquals(PipTone.of(PipMode.Done).glow, PipTone.of(ComparisonStatus.Done).glow)
        assertEquals(PipTone.of(PipMode.NeedsYou), PipTone.of(ComparisonStatus.Running, handControl = true))
        val needs = PipTone.NeedsYou.glow
        assertTrue(needs.breathing && needs.halo)
        assertNull(PipTone.Done.glow.kind)
        assertEquals(0.85f, PipTone.Done.glow.windowAlpha)
    }

    @Test
    fun `重试是静止的橙边不呼吸_没做完是红边`() {
        val w = PipTone.of(ComparisonStatus.Retrying)
        assertEquals(PipTone.Waiting, w)
        assertEquals(PipTone.Kind.Warn, w.glow.kind)
        assertFalse(w.glow.breathing || w.glow.halo)
        assertEquals(PipTone.Kind.Bad, PipTone.of(ComparisonStatus.Unfinished).glow.kind)
        // 用户正在接管时,哪怕这块屏在重试或已完成,也按要你处理
        assertEquals(PipTone.NeedsYou, PipTone.of(ComparisonStatus.Retrying, handControl = true))
    }

    @Test
    fun `颜色取自主题_浅色深色各用自己那套`() {
        for (c in listOf(LightColors, DarkColors)) {
            assertEquals(c.ok, PipTone.Running.color(c))
            assertEquals(c.warnSolid, PipTone.NeedsYou.color(c))
            assertEquals(c.warnSolid, PipTone.Waiting.color(c))
            assertEquals(c.bad, PipTone.Failed.color(c))
            assertNull(PipTone.Done.color(c))
            assertEquals(c.warn, PipTone.Waiting.textColor(c))
            assertEquals(c.ink2, PipTone.Done.textColor(c))
        }
        assertNotNull(PipTone.Running.color(DarkColors))
        assertTrue(LightColors.ok != DarkColors.ok)
    }
}
