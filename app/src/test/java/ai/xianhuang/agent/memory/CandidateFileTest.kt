package ai.xianhuang.agent.memory

import ai.xianhuang.agent.core.memory.MemoryCandidate
import ai.xianhuang.agent.core.memory.MemoryKind
import ai.xianhuang.agent.settings.KeyCipher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 只说过一次的要求(0.7.3.7 T2):加密存在 memory/ 下,明文里看不到内容;解不开就删掉从空开始。 */
class CandidateFileTest {
    @get:Rule val tmp = TemporaryFolder()

    private val cipher = object : KeyCipher {
        override fun encrypt(plain: ByteArray) = plain.reversedArray()
        override fun decrypt(data: ByteArray) = data.reversedArray()
    }

    @Test fun encryptedRoundTrip() {
        val file = File(tmp.root, "memory/candidates.bin")
        val rows = listOf(MemoryCandidate("c1", MemoryKind.preference, "用户希望回复语气活泼一点", listOf("语气"), "语气再活泼一点", "conv", 5L))
        CandidateFile(file, cipher).save(rows)
        assertFalse(file.readText().contains("活泼"))
        assertEquals(rows, CandidateFile(file, cipher).load())
    }

    @Test fun brokenFileStartsEmptyAndIsRemoved() {
        val file = File(tmp.root, "memory/candidates.bin")
        file.parentFile.mkdirs()
        file.writeText("not json")
        assertTrue(CandidateFile(file, cipher).load().isEmpty())
        assertFalse(file.exists())
    }
}
