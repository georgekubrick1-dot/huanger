package ai.xianhuang.agent.core.model

import ai.xianhuang.agent.core.agent.SystemPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 自定义模型时系统提示词里写明各用途的模型名、服务商;官方模型时不写;Key、私有地址不进提示词。 */
class ModelsInUseTest {
    private fun custom(role: ModelRole, provider: String, model: String) = RoleModel(role, provider, model, official = false)
    private fun official(role: ModelRole) = RoleModel(role, "闲晃", "huanger-pro-internal", official = true)

    @Test fun customMainModelIsNamedWithItsProvider() {
        val note = ModelsInUse.note(listOf(custom(ModelRole.Main, "DeepSeek", "deepseek-chat"), custom(ModelRole.Light, "DeepSeek", "deepseek-chat")))!!
        assertTrue(note, note.contains("main model (thinking and tasks): deepseek-chat, provider DeepSeek"))
        assertTrue(note, note.contains("light model (small checks and memory): deepseek-chat, provider DeepSeek"))
        assertFalse(note, note.contains("image model"))
        assertFalse(note, note.contains("{{"))
        // 拼在身份之后,原文不动
        val base = SystemPrompt.identity()
        assertEquals("$base\n\n$note", SystemPrompt.withModels(base, note))
    }

    @Test fun officialModelsGiveNoNoteAndLeaveThePromptUnchanged() {
        assertNull(ModelsInUse.note(listOf(official(ModelRole.Main), official(ModelRole.Light))))
        assertNull(ModelsInUse.note(emptyList()))
        val base = SystemPrompt.chatOnly()
        assertEquals(base, SystemPrompt.withModels(base, ModelsInUse.note(listOf(official(ModelRole.Main)))))
    }

    @Test fun officialRoleNextToACustomOneStaysUnnamed() {
        val note = ModelsInUse.note(listOf(official(ModelRole.Main), custom(ModelRole.Vision, "硅基流动", "Qwen/Qwen2.5-VL-72B-Instruct")))!!
        assertTrue(note, note.contains("main model (thinking and tasks): 闲晃's own default model"))
        assertTrue(note, note.contains("image model (looking at screenshots): Qwen/Qwen2.5-VL-72B-Instruct, provider 硅基流动"))
        assertFalse(note, note.contains("huanger-pro-internal"))
    }

    @Test fun keysAndPrivateAddressesNeverReachThePrompt() {
        val key = "sk-9f8e7d6c5b4a39281706f5e4d3c2b1a0"
        val note = ModelsInUse.note(listOf(
            custom(ModelRole.Main, "http://192.168.1.20:8000/v1", "qwen2.5-32b"),
            custom(ModelRole.Vision, "my-box.lan", "llava $key"),
            custom(ModelRole.Light, "https://api.example.com/v1/secret-path", "gpt-4o-mini"),
        ))!!
        assertFalse(note, note.contains("sk-"))
        assertFalse(note, note.contains(key))
        assertFalse(note, note.contains("192.168"))
        assertFalse(note, note.contains("8000"))
        assertFalse(note, note.contains("my-box"))
        assertFalse(note, note.contains("secret-path"))
        assertFalse(note, note.contains("://"))
        assertTrue(note, note.contains("qwen2.5-32b, provider self-hosted"))
        assertTrue(note, note.contains("gpt-4o-mini, provider api.example.com"))
    }

    @Test fun providerNamesAreKeptOrReducedToPublicHosts() {
        assertEquals("OpenRouter", ModelsInUse.safeProvider("OpenRouter"))
        assertEquals("My Provider 2.0", ModelsInUse.safeProvider("My Provider 2.0"))
        assertEquals("api.deepseek.com", ModelsInUse.safeProvider("api.deepseek.com"))
        assertEquals("self-hosted", ModelsInUse.safeProvider("localhost:11434"))
        assertEquals("self-hosted", ModelsInUse.safeProvider("10.0.0.5"))
        assertEquals("self-hosted", ModelsInUse.safeProvider("http://[::1]:8080"))
        assertEquals("self-hosted", ModelsInUse.safeProvider(""))
    }

    /** 这段只在自定义模型时进系统提示词,三个用途写满也要短。 */
    @Test fun noteStaysShort() {
        val note = ModelsInUse.note(ModelRole.entries.map { custom(it, "OpenRouter", "anthropic/claude-sonnet-4.5") })!!
        assertTrue("models note is ${note.length} chars (limit 700)", note.length <= 700)
    }
}
