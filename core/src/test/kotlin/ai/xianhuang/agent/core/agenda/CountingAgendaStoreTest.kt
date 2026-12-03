package ai.xianhuang.agent.core.agenda

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

class CountingAgendaStoreTest {
    private fun item(id: String, title: String = "取快递") = AgendaItem(id, "t1", title = title, atMs = 1_000L, createdAtMs = 1L)

    @Test fun countsOnlyNewItems() {
        val added = mutableListOf<String>()
        val store = CountingAgendaStore(MemoryAgendaStore()) { added += it.id }
        assertTrue(store.add(item("a")).second)
        // 同一对话同名同时间:重复,不算
        assertEquals(false, store.add(item("b")).second)
        store.add(item("c", "看电影"))
        store.update("a") { it.copy(title = "取两个快递") }
        store.remove("c")
        assertEquals(listOf("a", "c"), added)
        assertEquals(1, store.all().size)
    }

    @Test fun callbackFailureDoesNotBreakAdd() {
        val store = CountingAgendaStore(MemoryAgendaStore()) { error("boom") }
        assertTrue(store.add(item("a")).second)
        assertEquals(1, store.all().size)
    }
}
