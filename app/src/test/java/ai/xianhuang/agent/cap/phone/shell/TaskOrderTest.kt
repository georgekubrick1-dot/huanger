package ai.xianhuang.agent.cap.phone.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class TaskOrderTest {
    /** OPPO 真机(2026-12-25):UC 18144 在下、「打开方式」18145 在上,两个都看得见,getTasks 却把 UC 排第一。 */
    @Test fun chooserOverTheFocusedAppIsOnTop() {
        assertEquals(listOf(18145, 18144), TaskOrder.topFirst(listOf(18144, 18145), setOf(18144, 18145)) { listOf(18145, 18144) })
    }

    @Test fun singleVisibleTaskNeverAsksForLayers() {
        val order = TaskOrder.topFirst(listOf(5, 3, 9), setOf(5)) { fail("not needed"); null }
        assertEquals(listOf(5, 3, 9), order)
    }

    @Test fun unknownLayersKeepTheReportedOrder() {
        assertEquals(listOf(1, 2), TaskOrder.topFirst(listOf(1, 2), setOf(1, 2)) { null })
        assertEquals(listOf(1, 2), TaskOrder.topFirst(listOf(1, 2), setOf(1, 2)) { emptyList() })
    }

    /** 看不见的、画中画(不在层次表里)的不会被挪到最上面。 */
    @Test fun hiddenAndPinnedTasksAreNotPromoted() {
        assertEquals(listOf(1, 2, 3), TaskOrder.topFirst(listOf(1, 2, 3), setOf(1, 2)) { listOf(3, 1, 2) })
        assertEquals(listOf(2, 1, 3), TaskOrder.topFirst(listOf(1, 2, 3), setOf(1, 2, 3)) { listOf(2, 1) })
    }
}
