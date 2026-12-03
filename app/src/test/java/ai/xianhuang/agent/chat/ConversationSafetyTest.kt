package ai.xianhuang.agent.chat

import ai.xianhuang.agent.core.agent.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 0.7.0.1 安全时刻与安全小结跟着那一轮存下;什么都没发生的轮次不写这两个字段。 */
class ConversationSafetyTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun persistsSafetyNotesAndCounts() {
        val dir = tmp.newFolder("c")
        val a = ConversationStore(dir)
        val id = a.newConversation()
        a.append(id, Turn("买咖啡", "到付款了", "succeeded", runId = "r1",
            safetyNotes = listOf("payment", "irreversible"), safetyCounts = mapOf("payment" to 1, "irreversible" to 2)))
        a.append(id, Turn("谢谢", "不客气", "succeeded", runId = "r2"))
        val turns = ConversationStore(dir).turns(id)
        assertEquals(listOf("payment", "irreversible"), turns[0].safetyNotes)
        assertEquals(mapOf("payment" to 1, "irreversible" to 2), turns[0].safetyCounts)
        assertEquals(emptyMap<String, Int>(), turns[1].safetyCounts)
        assertFalse("safety" in File(dir, "$id.json").readText().substringAfter("谢谢"))
    }
}
