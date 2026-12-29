package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.agenda.*
import ai.xianhuang.agent.core.biz.BizApiError
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AgendaCloudSyncTest {
    private fun file() = Files.createTempDirectory("agenda-sync").resolve("agenda.json").toFile()
    private fun item(id: String = "local") = AgendaItem(id, "thread", title = "券", createdAtMs = 1,
        status = AgendaStatus.READY_TO_USE, sourceOrderNo = "order")
    private class Remote : AgendaRemote {
        var creates = 0
        var updates = 0
        var deletes = 0
        var fail = false
        var conflict = false
        var rows = listOf<AgendaItem>()
        var beforeReply: (() -> Unit)? = null
        override suspend fun create(owner: String, item: AgendaItem): AgendaItem {
            creates++
            if (fail) throw BizApiError(0, "NETWORK", "offline")
            beforeReply?.invoke()
            return item.copy(serverId = "server", serverVersion = 1, syncState = AgendaSyncState.SYNCED, deleted = false)
        }
        override suspend fun update(owner: String, item: AgendaItem): AgendaItem {
            updates++
            if (conflict) throw BizApiError(409, "CONFLICT", "conflict")
            return item.copy(serverVersion = item.serverVersion!! + 1, syncState = AgendaSyncState.SYNCED)
        }
        override suspend fun delete(owner: String, item: AgendaItem) { deletes++ }
        override suspend fun page(owner: String, cursor: String?) = rows to null
    }
    @Test fun offlineOutboxSurvivesRestartAndRetriesSameClientId() = runBlocking {
        val f = file()
        val store = FileAgendaStore(f, "a")
        store.add(item())
        val remote = Remote().apply { fail = true }
        AgendaCloudSync(store, remote) { "a" }.sync()
        val reopened = FileAgendaStore(f, "a")
        assertEquals("local", reopened.pending("a").single().clientId)
        remote.fail = false
        AgendaCloudSync(reopened, remote) { "a" }.sync()
        assertTrue(reopened.pending("a").isEmpty())
        assertEquals(AgendaSyncState.SYNCED, reopened.all().single().syncState)
        assertEquals(2, remote.creates)
    }
    @Test fun missingAuthDoesNotConnectAndLegacyIsNotClaimed() = runBlocking {
        val f = file()
        FileAgendaStore(f).add(item())
        val store = FileAgendaStore(f, "a")
        assertTrue(store.all().isEmpty())
        assertTrue(f.parentFile.listFiles()!!.any { it.name.startsWith("agenda.json.sealed-") })
        store.add(item("a-row"))
        val remote = Remote()
        AgendaCloudSync(store, remote) { null }.sync()
        assertEquals(0, remote.creates)
        store.switchAccount("b")
        assertTrue(store.all().isEmpty())
        assertTrue(store.pending("a").isEmpty())
        store.switchAccount("a")
        assertEquals("a-row", store.pending("a").single().id)
    }
    @Test fun concurrentLocalEditIsNotLostAndCasConflictIsVisible() = runBlocking {
        val store = FileAgendaStore(file(), "a")
        store.add(item())
        val remote = Remote().apply { beforeReply = { store.update("local") { it.copy(title = "新标题") } } }
        val sync = AgendaCloudSync(store, remote) { "a" }
        sync.sync()
        assertEquals("新标题", store.all().single().title)
        assertEquals(AgendaSyncState.PENDING, store.all().single().syncState)
        remote.beforeReply = null
        remote.conflict = true
        sync.sync()
        assertEquals(AgendaSyncState.CONFLICT, store.all().single().syncState)
        sync.sync()
        assertEquals(1, remote.updates)
    }
    @Test fun tombstonesDoNotResurrectAndDeleteSurvivesRestart() = runBlocking {
        val f = file()
        val store = FileAgendaStore(f, "a")
        store.add(item())
        store.remove("local")
        val reopened = FileAgendaStore(f, "a")
        assertTrue(reopened.all().isEmpty())
        assertTrue(reopened.pending("a").single().deleted)
        val remote = Remote()
        AgendaCloudSync(reopened, remote) { "a" }.sync()
        assertEquals(1, remote.creates)
        assertEquals(1, remote.deletes)
        assertTrue(reopened.pending("a").isEmpty())
        reopened.mergeRemote("a", item().copy(serverId = "server", serverVersion = 1, syncState = AgendaSyncState.SYNCED))
        assertTrue(reopened.all().isEmpty())
    }
    @Test fun disabledApiRetainsPendingAndPaginationMergesVersions() = runBlocking {
        for (code in listOf(403, 404, 503)) {
            val f = file()
            val store = FileAgendaStore(f, "a")
            store.add(item())
            val remote = object : AgendaRemote {
                override suspend fun create(owner: String, item: AgendaItem): AgendaItem = throw BizApiError(code, "DISABLED", "disabled")
                override suspend fun update(owner: String, item: AgendaItem): AgendaItem = error("unexpected")
                override suspend fun delete(owner: String, item: AgendaItem) = error("unexpected")
                override suspend fun page(owner: String, cursor: String?): Pair<List<AgendaItem>, String?> = throw BizApiError(code, "DISABLED", "disabled")
            }
            AgendaCloudSync(store, remote) { "a" }.sync()
            assertEquals(AgendaSyncState.PENDING, store.all().single().syncState)
            assertEquals(1, FileAgendaStore(f, "a").pending("a").size)
        }
    }

    @Test fun disabled404NeverAcknowledgesExistingUpdateOrDelete() = runBlocking {
        for (delete in listOf(false, true)) {
            val store = FileAgendaStore(file(), "a")
            store.mergeRemote("a", item().copy(serverId = "server", serverVersion = 1, syncState = AgendaSyncState.SYNCED))
            if (delete) store.remove("local") else store.update("local") { it.copy(title = "新标题") }
            val remote = object : AgendaRemote {
                private fun disabled(): Nothing = throw BizApiError(404, "NOT_FOUND", "disabled")
                override suspend fun create(owner: String, item: AgendaItem): AgendaItem = disabled()
                override suspend fun update(owner: String, item: AgendaItem): AgendaItem = disabled()
                override suspend fun delete(owner: String, item: AgendaItem): Unit = disabled()
                override suspend fun page(owner: String, cursor: String?): Pair<List<AgendaItem>, String?> = disabled()
            }
            AgendaCloudSync(store, remote) { "a" }.sync()
            assertEquals(1, store.pending("a").size)
            assertEquals(delete, store.pending("a").single().deleted)
        }
    }

    @Test fun repeatedPagesAndTombstonesUseVersionNotArrivalOrder() = runBlocking {
        val store = FileAgendaStore(file(), "a")
        val cursors = mutableListOf<String?>()
        val v1 = item().copy(serverId = "server", serverVersion = 1, syncState = AgendaSyncState.SYNCED)
        val v2 = v1.copy(title = "新版", serverVersion = 2)
        var round = 0
        val remote = object : AgendaRemote {
            override suspend fun create(owner: String, item: AgendaItem): AgendaItem = error("unexpected")
            override suspend fun update(owner: String, item: AgendaItem): AgendaItem = error("unexpected")
            override suspend fun delete(owner: String, item: AgendaItem) = error("unexpected")
            override suspend fun page(owner: String, cursor: String?): Pair<List<AgendaItem>, String?> {
                cursors += cursor
                return when {
                    round > 0 -> listOf(v2.copy(deleted = true, serverVersion = 3), v1) to null
                    cursor == null -> listOf(v1) to "opaque"
                    else -> listOf(v2, v1) to null
                }
            }
        }
        val sync = AgendaCloudSync(store, remote) { "a" }
        sync.sync()
        assertEquals(listOf(null, "opaque"), cursors)
        assertEquals("新版", store.all().single().title)
        round++
        sync.sync()
        assertTrue(store.all().isEmpty())
        assertNull(cursors.last())
    }

    @Test fun lostCreateAckThenOfflineEditOrDeleteRecoversOriginalCreate() = runBlocking {
        for (delete in listOf(false, true)) {
            val f = file()
            val store = FileAgendaStore(f, "a")
            store.add(item())
            var saved: AgendaItem? = null
            var first = true
            val remote = object : AgendaRemote {
                override suspend fun create(owner: String, item: AgendaItem): AgendaItem {
                    saved = saved ?: item.copy(serverId = "server", serverVersion = 1, syncState = AgendaSyncState.SYNCED)
                    if (first) { first = false; throw BizApiError(0, "NETWORK", "ack lost") }
                    return saved!!
                }
                override suspend fun update(owner: String, item: AgendaItem): AgendaItem = item.copy(serverVersion = 2, syncState = AgendaSyncState.SYNCED).also { saved = it }
                override suspend fun delete(owner: String, item: AgendaItem) { saved = item.copy(deleted = true, serverVersion = 2) }
                override suspend fun page(owner: String, cursor: String?) = listOfNotNull(saved) to null
            }
            AgendaCloudSync(store, remote) { "a" }.sync()
            if (delete) store.remove("local") else store.update("local") { it.copy(title = "离线修改") }
            val reopened = FileAgendaStore(f, "a")
            val sync = AgendaCloudSync(reopened, remote) { "a" }
            sync.sync()
            if (delete) assertTrue(reopened.all().isEmpty()) else {
                assertEquals("离线修改", reopened.all().single().title)
                assertEquals(AgendaSyncState.PENDING, reopened.all().single().syncState)
                sync.sync()
                assertEquals(AgendaSyncState.SYNCED, reopened.all().single().syncState)
                assertEquals("离线修改", saved!!.title)
            }
        }
    }

    @Test fun remoteTombstoneWinsConcurrentLocalEdit() {
        val f = file()
        val store = FileAgendaStore(f, "a")
        val sent = item()
        store.add(sent)
        store.update(sent.id) { it.copy(title = "请求期间的新编辑") }
        store.acknowledge("a", sent, sent.copy(deleted = true, serverVersion = 3, serverId = "server"))
        assertTrue(store.all().isEmpty())
        assertTrue(FileAgendaStore(f, "a").all().isEmpty())
        assertTrue(store.pending("a").isEmpty())
    }

    @Test fun lostPatchAckReconcilesIdenticalRemoteButNotDifferentBusiness() = runBlocking {
        for (different in listOf(false, true)) {
            val store = FileAgendaStore(file(), "a")
            var saved = item().copy(serverId = "server", serverVersion = 1, syncState = AgendaSyncState.SYNCED)
            store.mergeRemote("a", saved)
            store.update("local") { it.copy(title = "编辑") }
            var first = true
            val remote = object : AgendaRemote {
                override suspend fun create(owner: String, item: AgendaItem): AgendaItem = error("unexpected")
                override suspend fun update(owner: String, item: AgendaItem): AgendaItem {
                    if (first) { first = false; saved = item.copy(serverVersion = 2, title = if (different) "另一设备编辑" else item.title); throw BizApiError(0, "NETWORK", "lost ack") }
                    throw BizApiError(409, "CONFLICT", "version")
                }
                override suspend fun delete(owner: String, item: AgendaItem) = Unit
                override suspend fun page(owner: String, cursor: String?) = listOf(saved) to null
            }
            val sync = AgendaCloudSync(store, remote) { "a" }
            sync.sync()
            sync.sync()
            assertEquals(if (different) AgendaSyncState.CONFLICT else AgendaSyncState.SYNCED, store.all().single().syncState)
            assertEquals("编辑", store.all().single().title)
        }
    }

    @Test fun disabled404PausesQueueAfterFirstRequest() = runBlocking {
        val store = FileAgendaStore(file(), "a")
        repeat(4) { store.add(item("item-$it")) }
        var calls = 0
        val remote = object : AgendaRemote {
            override suspend fun create(owner: String, item: AgendaItem): AgendaItem { calls++; throw BizApiError(404, "NOT_FOUND", "disabled") }
            override suspend fun update(owner: String, item: AgendaItem): AgendaItem = error("unexpected")
            override suspend fun delete(owner: String, item: AgendaItem) = Unit
            override suspend fun page(owner: String, cursor: String?): Pair<List<AgendaItem>, String?> { calls++; throw BizApiError(404, "NOT_FOUND", "disabled") }
        }
        AgendaCloudSync(store, remote) { "a" }.sync()
        assertEquals(2, calls)
        assertEquals(4, store.pending("a").size)
    }

    @Test fun oldAccountResponseCannotEnterNewAccountCache() = runBlocking {
        val store = FileAgendaStore(file(), "a")
        store.add(item())
        var account = "a"
        val remote = Remote().apply { beforeReply = { account = "b"; store.switchAccount("b") } }
        AgendaCloudSync(store, remote) { account }.sync()
        assertTrue(store.all().isEmpty())
        assertEquals("b", store.accountId)
    }
}
