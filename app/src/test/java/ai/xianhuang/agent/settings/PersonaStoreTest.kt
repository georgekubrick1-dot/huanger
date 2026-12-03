package ai.xianhuang.agent.settings

import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.agent.SystemPrompt
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.prompt.PersonaPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PersonaStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    /** 没设过:新对话就是平时的晃儿,不拼任何人格层(现有用户体验不变)。 */
    @Test fun defaultIsTodaysHuanger() {
        val s = PersonaStore(tmp.newFolder())
        assertEquals(PersonaPrompt.DEFAULT, s.defaultId.value)
        assertNull(s.layer(null))
        assertNull(s.layer(PersonaPrompt.DEFAULT))
        assertEquals(listOf(PersonaPrompt.DEFAULT) + PersonaPrompt.PRESETS, s.all().map { it.id })
    }

    @Test fun customPersistsAndDeletingFallsBackToDefault() {
        val dir = tmp.newFolder()
        val a = PersonaStore(dir)
        val p = a.add("老板", "叫我老板,回复短一点").getOrThrow()
        a.setDefault(p.id)
        val b = PersonaStore(dir)
        assertEquals(p.id, b.defaultId.value)
        assertEquals("custom", b.layer(p.id)!!.second)
        assertTrue("叫我老板" in b.layer(p.id)!!.first)
        assertTrue(b.update(p.id, "老板2", "叫我老板").isSuccess)
        assertTrue(b.delete(p.id))
        assertEquals(PersonaPrompt.DEFAULT, b.defaultId.value)
        // 绑着它的对话:找不到就按默认跑
        assertNull(b.layer(p.id))
    }

    @Test fun rejectsBlankOrTooLong() {
        val s = PersonaStore(tmp.newFolder())
        assertTrue(s.add(" ", "x").isFailure)
        assertTrue(s.add("x", " ").isFailure)
        assertTrue(s.add("x".repeat(PersonaPrompt.MAX_NAME + 1), "x").isFailure)
        assertTrue(s.add("x", "x".repeat(PersonaPrompt.MAX_PROMPT_CHARS + 1)).isFailure)
        assertTrue(runCatching { s.setDefault("nope") }.isFailure)
    }

    @Test fun corruptFileIsSetAsideNotOverwritten() {
        val dir = tmp.newFolder()
        File(dir, "personas.json").writeText("{坏")
        val s = PersonaStore(dir, clock = { 7L })
        assertEquals(PersonaPrompt.DEFAULT, s.defaultId.value)
        assertTrue(File(dir, "personas.json.bad-7").isFile)
    }

    /** 人格层只接在规则之后:有人格时系统提示词以完整的身份 + 准则 + 通用规则开头,一字不改。 */
    @Test fun presetLayerKeepsRulesIntact() {
        val s = PersonaStore(tmp.newFolder())
        for (id in PersonaPrompt.PRESETS) {
            val full = SystemPrompt.withPersona(SystemPrompt.identity(), s.layer(id)!!.first)
            assertTrue(full.startsWith(SystemPrompt.identity() + "\n\n"))
        }
    }

    /** 对话绑定:旁文件存 id,分支复制,删对话一起删;旧对话没有旁文件为 null。 */
    @Test fun conversationBinding() {
        val dir = tmp.newFolder()
        val c = ConversationStore(dir)
        val id = c.newConversation()
        c.append(id, Turn("你好", "你好呀", "succeeded"))
        assertNull(c.persona(id))
        assertFalse(c.setPersona(id, "../evil"))
        assertTrue(c.setPersona(id, "warm"))
        assertEquals("warm", ConversationStore(dir).persona(id))
        assertTrue(c.branch(id, "b1", 0))
        assertEquals("warm", c.persona("b1"))
        c.delete(id)
        assertFalse(File(dir, "$id.persona").exists())
        assertFalse(c.setPersona(id, "brief"))
    }
}
