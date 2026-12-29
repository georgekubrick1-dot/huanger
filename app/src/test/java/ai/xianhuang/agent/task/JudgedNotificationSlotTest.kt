package ai.xianhuang.agent.task

import ai.xianhuang.agent.ui.ChatFocus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** 0732 修法 E1 续:判定回写原地更新先发的那条「核对中」通知(同一个编号),不新发一条;别的运行各用各的。 */
class JudgedNotificationSlotTest {
    @Test fun judgedUpdatesTheSameNotification() {
        var n = 500
        val first = TaskService.resultSlot("result:slotA", { n++ })
        val judged = TaskService.resultSlot("result:slotA" + TaskService.JUDGED_SUFFIX, { n++ })
        assertEquals(first, judged)
    }

    @Test fun otherRunsGetTheirOwnNotification() {
        var n = 700
        val a = TaskService.resultSlot("result:slotB", { n++ })
        val b = TaskService.resultSlot("result:slotC", { n++ })
        assertNotEquals(a, b)
        // 反例:判定回写不能挪到别的运行那条上
        assertNotEquals(b, TaskService.resultSlot("result:slotB" + TaskService.JUDGED_SUFFIX, { n++ }).let { if (it == a) -1 else it })
    }

    @Test fun judgedDeliveryFocusesTheSameTurn() {
        assertEquals("run:k7", ChatFocus.fromDelivery("result:k7" + TaskService.JUDGED_SUFFIX))
        assertEquals("run:k7", ChatFocus.fromDelivery("result:k7"))
    }
}
