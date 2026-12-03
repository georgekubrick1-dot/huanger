package ai.xianhuang.agent.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 没有用户原话时按界面语言写:中文分简繁,认不出默认简体中文。 */
class FallbackLanguageTest {
    @Test fun namesLanguagesInEnglish() {
        assertEquals("Simplified Chinese", FallbackLanguage.nameOf(null))
        assertEquals("Simplified Chinese", FallbackLanguage.nameOf(""))
        assertEquals("Simplified Chinese", FallbackLanguage.nameOf("zh-Hans-CN"))
        assertEquals("Simplified Chinese", FallbackLanguage.nameOf("zh-CN"))
        assertEquals("Traditional Chinese", FallbackLanguage.nameOf("zh-Hant"))
        assertEquals("Traditional Chinese", FallbackLanguage.nameOf("zh-TW"))
        assertEquals("Japanese", FallbackLanguage.nameOf("ja-JP"))
        assertEquals("Portuguese", FallbackLanguage.nameOf("pt-BR"))
        assertEquals("Indonesian", FallbackLanguage.nameOf("in"))
        assertEquals("Simplified Chinese", FallbackLanguage.nameOf("xx-zz"))
    }

    @Test fun runtimeStateUsesFallbackOnlyWithoutUserWords() {
        val b = ContextBuilder(zone = java.time.ZoneId.of("UTC"), fallbackLanguage = "Simplified Chinese")
        fun last(words: String?) = ContextBuilder.bodyOf(
            ai.xianhuang.agent.core.model.Message(ai.xianhuang.agent.core.model.Role.User,
                listOf(b.runtimeState(null, null, null, 1, 60, 0, words)), ai.xianhuang.agent.core.model.Author.Huanger))!!.lines().last()
        assertEquals("There is no user message in this run: write to the user in Simplified Chinese.", last(null))
        assertEquals("Write to the user in the language of their latest message: \"Open Settings\"", last("Open Settings"))
    }

    // 用户明确点名回答语言:生成处的提示按点名的写,不按他这句话本身的语言
    @Test fun runtimeStateFollowsAskedLanguageOverMessageLanguage() {
        val b = ContextBuilder(zone = java.time.ZoneId.of("UTC"), fallbackLanguage = "Simplified Chinese")
        val last = ContextBuilder.bodyOf(
            ai.xianhuang.agent.core.model.Message(ai.xianhuang.agent.core.model.Role.User,
                listOf(b.runtimeState(null, null, null, 1, 60, 0, "请你用英文回答我:闲鱼和淘宝有什么区别?")), ai.xianhuang.agent.core.model.Author.Huanger))!!.lines().last()
        assertTrue(last, last.startsWith("The user explicitly asked for the answer in English: write to the user in English"))
    }
}
