package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.agenda.AgendaItem
import ai.xianhuang.agent.core.agenda.AgendaKind
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileAgendaStoreTest {
    private fun file() = Files.createTempDirectory("agenda-test").resolve(FileAgendaStore.FILE).toFile()

    @Test fun itemsSurviveReopenAndDeduplicate() {
        val f = file()
        val store = FileAgendaStore(f)
        val item = AgendaItem("a1", "c1", "r1", "G1234 上海→北京", 1_000, 2_000, "虹桥站", AgendaKind.Ticket, "订单 9", 500)
        assertTrue(store.add(item).second)
        // 同一对话同标题同时间:不另加,返回已有的
        val (same, added) = store.add(item.copy(id = "a2"))
        assertFalse(added)
        assertEquals("a1", same.id)
        assertEquals(1, store.changes.value)
        store.update("a1") { it.copy(done = true) }
        val restored = FileAgendaStore(f).all().single()
        assertEquals(item.copy(done = true, status = ai.xianhuang.agent.core.agenda.AgendaStatus.DONE), restored)
        assertTrue(f.readText().contains("\"kind\":\"ticket\""))
        assertFalse(File(f.parentFile, f.name + ".tmp").exists())
    }

    @Test fun removeAndCorruptFile() {
        val f = file()
        FileAgendaStore(f).apply { add(AgendaItem("a1", "c1", null, "t", 1, createdAtMs = 0)); assertTrue(remove("a1")) }
        assertTrue(FileAgendaStore(f).all().isEmpty())
        f.writeText("{not json")
        assertTrue(FileAgendaStore(f).all().isEmpty())
        assertTrue(File(f.parentFile, f.name + ".corrupt").isFile)
    }

    @Test fun verifiedLegacyOwnershipPreservesExistingPlans() {
        val f = file()
        FileAgendaStore(f).add(AgendaItem("old", "thread", title = "旧安排", atMs = null, createdAtMs = 0))
        val upgraded = FileAgendaStore(f, "original-account", trustedLegacyOwner = true)
        assertEquals("old", upgraded.all().single().id)
        assertEquals("original-account", upgraded.accountId)
        assertFalse(upgraded.hasUnclaimedLegacy)
        upgraded.switchAccount("other")
        assertTrue(upgraded.all().isEmpty())
        upgraded.switchAccount("original-account")
        assertEquals("old", upgraded.all().single().id)
    }

    @Test fun oldDoneFieldMigratesToTerminalStatus() {
        val f = file()
        f.writeText("""{"version":1,"items":[{"id":"a","threadId":"c","title":"已完成","atMs":1,"createdAtMs":0,"done":true}]}""")
        assertEquals(ai.xianhuang.agent.core.agenda.AgendaStatus.DONE, FileAgendaStore(f).all().single().status)
    }

    @Test fun failedAccountSwitchFailsClosedUntilSuccessfulPersistence() {
        val f = file()
        var fail = false
        val store = FileAgendaStore(f, "A", beforeSave = { if (fail) throw java.io.IOException("injected disk failure") })
        store.add(AgendaItem("A-item", "thread", title = "A私有安排", createdAtMs = 0))
        fail = true
        assertTrue(runCatching { store.switchAccount("B") }.isFailure)
        assertTrue(store.all().isEmpty())
        assertTrue(store.pending("A").isEmpty())
        assertTrue(runCatching { store.add(AgendaItem("B-item", "thread", title = "B", createdAtMs = 0)) }.isFailure)
        assertTrue(runCatching { store.update("A-item") { it.copy(title = "泄漏") } }.isFailure)
        assertTrue(store.all().isEmpty())
        fail = false
        store.switchAccount("B")
        assertTrue(store.all().isEmpty())
        store.switchAccount("A")
        assertEquals("A-item", store.all().single().id)
    }

    @Test fun archiveRenameFailureBlocksCachedAndNewCreateAttempts() {
        var failRename = false
        var rejectedRenames = 0
        val f = object : File(file().path) {
            override fun renameTo(dest: File): Boolean {
                if (failRename) { rejectedRenames++; return false }
                return super.renameTo(dest)
            }
        }
        val store = FileAgendaStore(f, "A")
        val cached = AgendaItem("cached", "thread", title = "A原始快照", createdAtMs = 0)
        val uncached = cached.copy(id = "uncached", clientId = "uncached", title = "A未尝试创建")
        store.add(cached)
        store.add(uncached)
        assertEquals(cached, store.createAttempt("A", cached))
        val before = f.readText()
        failRename = true
        val switchFailure = runCatching { store.switchAccount("B") }.exceptionOrNull()
        assertEquals("agenda archive failed", switchFailure?.message)
        assertEquals(1, rejectedRenames)
        // The archive failed before replacing disk: owner is still A, but cache must stay closed.
        assertEquals("A", store.accountId)
        assertTrue(store.all().isEmpty())
        assertTrue(store.pending("A").isEmpty())
        for (item in listOf(cached.copy(title = "请求期间改动"), uncached)) {
            val failure = runCatching { store.createAttempt("A", item) }.exceptionOrNull()
            assertEquals("agenda account cache unavailable", failure?.message)
        }
        assertEquals(before, f.readText())
        failRename = false
        store.switchAccount("B")
        assertTrue(store.all().isEmpty())
        assertTrue(runCatching { store.createAttempt("A", cached) }.isFailure)
        store.switchAccount("A")
        assertEquals(cached, store.createAttempt("A", cached.copy(title = "不应替换原始快照")))
        assertEquals(uncached, store.createAttempt("A", uncached))
    }

    @Test fun unknownKindFromNewerVersionFallsBackToOther() {
        val f = file()
        f.writeText("""{"version":1,"items":[{"id":"a","threadId":"c","title":"t","atMs":1,"kind":"flight","createdAtMs":0,"extra":1}]}""")
        assertEquals(AgendaKind.Other, FileAgendaStore(f).all().single().kind)
    }
}
