package ai.xianhuang.agent.core.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryEchoTest {
    private fun fact(content: String, vararg kw: String, kind: MemoryKind = MemoryKind.fact) =
        MemoryItem(content, kind, content, kw.toList(), MemorySource("user_said", content, atMs = 0), MemoryStatus.active, createdAt = 0, updatedAt = 0)

    private val items = listOf(fact("对花生过敏", "花生", "过敏"), fact("住在望京 SOHO", "望京"), fact("常用顺丰", "顺丰", kind = MemoryKind.preference))

    @Test fun typedMemoryNotMentionedThisTaskIsFlagged() {
        val hit = MemoryEcho.leaked("你好,我对花生过敏,周末一起吃饭吗", items, "帮我约小王周末吃饭")
        assertEquals(listOf("对花生过敏"), hit.map { it.content })
    }

    @Test fun mentionedByUserOrPreferenceIsNotFlagged() {
        assertTrue(MemoryEcho.leaked("送到望京 SOHO", items, "外卖送到望京").isEmpty())
        assertTrue(MemoryEcho.leaked("用顺丰寄", items, "寄个快递").isEmpty())
        assertTrue(MemoryEcho.leaked("", items, "").isEmpty())
    }
}
