package ai.xianhuang.agent.memory

import ai.xianhuang.agent.account.AccountData
import ai.xianhuang.agent.core.memory.TaskMemory
import ai.xianhuang.agent.core.memory.TaskMemoryStep
import ai.xianhuang.agent.core.memory.TaskMemoryStore
import ai.xianhuang.agent.settings.AesGcmKeyCipher
import ai.xianhuang.agent.settings.MemorySettings
import ai.xianhuang.agent.settings.MemorySwitches
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.KeyGenerator

class TaskMemoryFileTest {
    @get:Rule val tmp = TemporaryFolder()

    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private fun file(k: javax.crypto.SecretKey = key) = TaskMemoryFile(tmp.root, AesGcmKeyCipher { k }) { 1_761_200_000_000L }
    private val bin get() = File(tmp.root, "task_memory/task_memory.bin")
    private val sample = TaskMemory("r1", "在美团点拿铁", "办成", listOf("com.sankuai.meituan"), listOf("example.com"), 5L,
        listOf(TaskMemoryStep(5L, "打开 App · 美团")), conversationId = "c1")

    @Test fun roundTripsEncrypted() {
        file().save(listOf(sample))
        assertTrue(bin.isFile)
        assertFalse(String(bin.readBytes(), Charsets.ISO_8859_1).contains("美团"))
        assertFalse(String(bin.readBytes(), Charsets.ISO_8859_1).contains("example.com"))
        assertEquals(listOf(sample), file().load())
    }

    @Test fun wrongKeyMovesFileAsideAndStartsEmpty() {
        file().save(listOf(sample))
        val other = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        assertEquals(emptyList<TaskMemory>(), file(other).load())
        assertFalse(bin.exists())
        assertTrue(File(tmp.root, "task_memory").list()!!.any { it.startsWith("task_memory.bin.broken-") })
    }

    @Test fun wipeRemovesEverything() {
        val store = TaskMemoryStore(file())
        store.add(sample)
        file().wipe()
        assertTrue(File(tmp.root, "task_memory").list().orEmpty().isEmpty())
    }

    /** 目录在按账号封存的清单里:换账号就随账号封存,别的账号看不到。 */
    @Test fun directoryIsSealedPerAccount() {
        assertTrue("files/${TaskMemoryFile.DIR}" in AccountData.SEALED)
    }

    @Test fun gateNeedsCloudSyncAndBothSwitches() {
        val on = MemorySwitches()
        assertTrue(TaskMemoryGate.allowed(signedIn = true, cloudSync = true, plainIsOurs = true, switches = on))
        // 默认仅存本机:没开云端同步,一条都不记
        assertFalse(TaskMemoryGate.allowed(true, cloudSync = false, plainIsOurs = true, switches = on))
        assertFalse(TaskMemoryGate.allowed(signedIn = false, cloudSync = true, plainIsOurs = true, switches = on))
        assertFalse(TaskMemoryGate.allowed(true, true, plainIsOurs = false, switches = on))
        assertFalse(TaskMemoryGate.allowed(true, true, true, on.copy(useMemory = false)))
        assertFalse(TaskMemoryGate.allowed(true, true, true, on.copy(rememberTasks = false)))
    }

    @Test fun rememberTasksSwitchPersistsAndDefaultsOn() {
        val f = File(tmp.root, "memory_settings.json")
        assertTrue(MemorySettings(f).switches.value.rememberTasks)
        MemorySettings(f).update { it.copy(rememberTasks = false) }
        assertFalse(MemorySettings(f).switches.value.rememberTasks)
        // 老版本的文件没有这一项:按默认开(仍要账号开着云端同步才生效)
        f.writeText("""{"useMemory":true,"autoRemember":true,"learnSkills":true,"learnDefaultApplied":true}""")
        assertTrue(MemorySettings(f).switches.value.rememberTasks)
    }
}
