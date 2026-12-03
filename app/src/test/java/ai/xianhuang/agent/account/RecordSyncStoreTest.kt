package ai.xianhuang.agent.account

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecordSyncStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun cacheAndSyncedRoundTripPerAccount() {
        val store = RecordSyncStore(tmp.root)
        val cache = mapOf("runs/r/screens/1.jpg" to CachedHash(3, 9, listOf("h")))
        store.saveCache("acc", "c", cache)
        store.saveSynced("acc", "c", SyncedState(2, listOf(RecordFile("a", 1, listOf("h")))))
        assertEquals(cache, store.cache("acc", "c"))
        assertEquals(2L, store.synced("acc", "c")!!.revision)
        assertNull("账号隔离", store.synced("other", "c"))
        store.forgetSynced("acc")
        assertNull(store.synced("acc", "c"))
        assertEquals("重开同步只忘提交记录,哈希缓存留着", cache, store.cache("acc", "c"))
        store.forget("acc", "c")
        assertTrue(store.cache("acc", "c").isEmpty())
    }

    @Test fun corruptFilesReadAsEmpty() {
        val store = RecordSyncStore(tmp.root)
        store.saveSynced("acc", "c", SyncedState(1, emptyList()))
        tmp.root.walkTopDown().filter { it.isFile }.forEach { it.writeText("{broken") }
        assertNull(store.synced("acc", "c"))
    }
}
