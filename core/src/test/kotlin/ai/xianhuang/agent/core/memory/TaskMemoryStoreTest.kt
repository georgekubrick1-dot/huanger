package ai.xianhuang.agent.core.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskMemoryStoreTest {
    private class Disk(var data: List<TaskMemory> = emptyList(), var failLoad: Boolean = false) : TaskMemoryPersistence {
        var saves = 0
        override fun load(): List<TaskMemory> { if (failLoad) error("keystore busy"); return data }
        override fun save(items: List<TaskMemory>) { data = items; saves++ }
    }

    private fun t(id: String, at: Long) = TaskMemory(id, "目标$id", "办成", listOf("com.a.b"), emptyList(), at, listOf(TaskMemoryStep(at, "打开")))

    @Test fun addForgetClear() {
        val disk = Disk()
        val s = TaskMemoryStore(disk)
        assertTrue(s.add(t("a", 2)))
        assertTrue(s.add(t("b", 1)))
        assertFalse(s.add(t("a", 3)))
        assertEquals(listOf("b", "a"), s.items.value.map { it.id })
        assertEquals(s.items.value, disk.data)
        assertTrue(s.forget("b"))
        assertFalse(s.forget("nope"))
        assertEquals(listOf("a"), disk.data.map { it.id })
        s.clearAll()
        assertTrue(disk.data.isEmpty())
    }

    @Test fun dropsOldestOverLimit() {
        val s = TaskMemoryStore(Disk(), limit = 3)
        (1..5).forEach { s.add(t("t$it", it.toLong())) }
        assertEquals(listOf("t3", "t4", "t5"), s.items.value.map { it.id })
    }

    @Test fun refusesToWriteWhileUnreadable() {
        val disk = Disk(listOf(t("old", 1)), failLoad = true)
        val s = TaskMemoryStore(disk)
        assertFalse(s.available)
        assertFalse(s.add(t("new", 2)))
        assertEquals(0, disk.saves)
        assertEquals(listOf("old"), disk.data.map { it.id })
        disk.failLoad = false
        assertTrue(s.add(t("new", 2)))
        assertEquals(listOf("old", "new"), disk.data.map { it.id })
    }
}
