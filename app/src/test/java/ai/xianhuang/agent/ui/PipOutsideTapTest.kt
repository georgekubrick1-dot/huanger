package ai.xianhuang.agent.ui

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PipOutsideTapTest {
    @Test
    fun `单屏放大时点外面缩_接管中和拖动途中不缩_没放大不动`() {
        assertTrue(PipOutsideTap.shouldCollapse(expanded = true, handControl = false, moving = false))
        assertFalse(PipOutsideTap.shouldCollapse(expanded = true, handControl = true, moving = false))
        assertFalse(PipOutsideTap.shouldCollapse(expanded = true, handControl = false, moving = true))
        assertFalse(PipOutsideTap.shouldCollapse(expanded = false, handControl = false, moving = false))
    }

    @Test
    fun `多屏同时放大时点外面全部缩回小档_拉满也退出`() {
        val states = mapOf(1 to PipUi(expanded = true), 2 to PipUi(expanded = true, full = true), 3 to PipUi())
        val after = PipOutsideTap.collapseAll(states, emptyMap(), anyMoving = false)
        assertTrue(after.values.none { it.expanded || it.full })
    }

    @Test
    fun `多屏里接管中的那块不缩_别的照缩`() {
        val states = mapOf(1 to PipUi(expanded = true, full = true), 2 to PipUi(expanded = true))
        val after = PipOutsideTap.collapseAll(states, mapOf(1 to true), anyMoving = false)
        assertEquals(states.getValue(1), after.getValue(1))
        assertFalse(after.getValue(2).expanded)
    }

    @Test
    fun `有屏在拖动或贴边途中时都不缩`() {
        val states = mapOf(1 to PipUi(expanded = true), 2 to PipUi(expanded = true))
        assertSame(states, PipOutsideTap.collapseAll(states, emptyMap(), anyMoving = true))
    }

    @Test
    fun `滑动不算点`() {
        assertTrue(PipOutsideTap.isTap(Offset(10f, 10f), Offset(14f, 12f), slop = 8f))
        assertFalse(PipOutsideTap.isTap(Offset(10f, 10f), Offset(10f, 60f), slop = 8f))
    }
}
