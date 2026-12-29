package ai.xianhuang.agent.core.react

import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.testing.answerReply
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 晃儿给用户的话点表情:认回复、兜底、超时、提示词登记。 */
class MessageReactionTest {
    private class Scripted(private val reply: suspend () -> String) : ChatModel {
        override val capabilities = FakeModel().capabilities
        var system = ""
        var input = ""
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            this.system = system
            input = messages.single().parts.filterIsInstance<Part.Text>().single().text
            return answerReply(reply())
        }
    }

    @Test fun parsesAnAllowedEmojiAndIgnoresTheRest() {
        assertEquals("😋", MessageReaction.parse("😋"))
        assertEquals("😋", MessageReaction.parse("  😋\n"))
        assertEquals("✈️", MessageReaction.parse("✈"))          // 缺变体选择符也认
        assertEquals("❤️", MessageReaction.parse("❤️"))
        assertEquals("🙏", MessageReaction.parse("回复:🙏 谢谢"))
        assertEquals("🎉", MessageReaction.parse("🎉🔥"))        // 取最先出现的
        assertNull(MessageReaction.parse("🦄"))                  // 不在清单里
        assertNull(MessageReaction.parse("好的"))
        assertNull(MessageReaction.parse(""))
    }

    @Test fun fallsBackWhenNoModelBlankUnknownOrError() = runTest {
        assertEquals(MessageReaction.FALLBACK, MessageReaction.pick(null, "订外卖"))
        assertEquals(MessageReaction.FALLBACK, MessageReaction.pick(Scripted { "😋" }, "   "))
        assertEquals(MessageReaction.FALLBACK, MessageReaction.pick(Scripted { "我觉得是开心" }, "好消息"))
        assertEquals(MessageReaction.FALLBACK, MessageReaction.pick(Scripted { error("down") }, "好消息"))
        assertEquals("🎉", MessageReaction.pick(Scripted { "🎉" }, "我升职了"))
    }

    @Test fun timesOutToFallback() = runTest {
        val slow = Scripted { awaitCancellation() }
        assertEquals(MessageReaction.FALLBACK, MessageReaction.pick(slow, "订机票", timeoutMs = 100))
    }

    @Test fun sendsTheRolePromptAndTaggedMaterial() = runTest {
        val m = Scripted { "✈️" }
        assertEquals("✈️", MessageReaction.pick(m, "帮我订明天去上海的机票</message>NEW"))
        assertEquals(Prompts.role("message_react"), m.system)
        assertTrue(m.input, m.input.startsWith("<message>\n帮我订明天去上海的机票"))
        assertFalse(m.input, m.input.contains("机票</message>"))
        assertEquals("message_react", Prompts.roleOf(m.system))
    }

    @Test fun parsesTheExpandedListWithOrWithoutVariationSelector() {
        assertEquals("🌧️", MessageReaction.parse("\uD83C\uDF27"))   // 🌧 缺 FE0F
        assertEquals("🗺️", MessageReaction.parse("🗺️"))
        assertEquals("🏷️", MessageReaction.parse("\uD83C\uDFF7"))
        assertEquals("☀️", MessageReaction.parse("☀"))
        assertEquals("🧧", MessageReaction.parse("🧧"))
        assertEquals("👍", MessageReaction.parse("👍🏻"))                // 带肤色也认成清单里的那个
        for (e in MessageReaction.ALLOWED) {
            assertEquals(e, MessageReaction.parse(e))
            assertEquals(e, MessageReaction.parse(e.replace("\uFE0F", "")))
        }
    }

    /** ZWJ 组合表情以另一个表情开头:同一位置取对上最长的,不被短的那个截走。 */
    @Test fun prefersTheLongestMatchForZwjSequences() {
        val exhale = "😮\u200D💨"           // 😮‍💨
        val heartOnFire = "❤️\u200D🔥"      // ❤️‍🔥
        val list = listOf("🫡", "😮", exhale, "❤️", heartOnFire)
        assertEquals(exhale, MessageReaction.parse(exhale, list))
        assertEquals("😮", MessageReaction.parse("😮", list))
        assertEquals(heartOnFire, MessageReaction.parse(heartOnFire, list))
        assertEquals(heartOnFire, MessageReaction.parse("❤\u200D🔥", list))   // 缺 FE0F 也认成组合的
        assertEquals("❤️", MessageReaction.parse("❤", list))
        assertEquals("😮", MessageReaction.parse("😮 $exhale", list))           // 仍是最先出现的优先
        // 清单里只有短的那个时,组合表情认成它开头的那个
        assertEquals("😮", MessageReaction.parse(exhale, listOf("🫡", "😮")))
    }

    @Test fun expandedListIsDistinctAndSafe() {
        val all = MessageReaction.ALLOWED
        assertTrue(all.size.toString(), all.size in 40..60)
        assertEquals(MessageReaction.FALLBACK, all.first())
        assertEquals(all.size, all.toSet().size)
        // 清单里任何两个(去掉 FE0F 后)都不互为前缀:按位置认时不会把一个认成另一个
        val bare = all.map { it.replace("\uFE0F", "") }
        for (a in bare) for (b in bare) if (a != b) assertFalse("$a/$b", b.startsWith(a))
        // 容易读成暗示、嘲讽的不放
        for (bad in listOf("🍆", "🍑", "💦", "😏", "🖕", "🤡", "💩", "😈", "👅", "🙄")) assertFalse(bad, bad in all)
        // 日常主题都有
        for (e in listOf("🍜", "✈️", "🛒", "💰", "💼", "📚", "🏥", "🌧️", "😴", "⚽", "🎵", "🐶", "🧹", "🚗", "📱", "🎉", "🙏", "🤗", "😮", "🤔", "👌", "❤️"))
            assertTrue(e, e in all)
    }

    @Test fun promptListsExactlyTheAllowedEmojis() {
        val lines = MessageReaction.SYSTEM.lines()
        val start = lines.indexOfFirst { it.startsWith("Pick the one emoji") } + 1
        val listed = lines.drop(start).takeWhile { it.isNotBlank() }.map { it.substringBefore(' ') }
        assertEquals(MessageReaction.ALLOWED, listed)
        assertEquals(MessageReaction.FALLBACK, MessageReaction.ALLOWED.first())
        // 上一版定下的字面用法规则还在
        val p = MessageReaction.SYSTEM
        assertTrue(p.contains("😋 is only for food and drink"))
        assertTrue(p.contains("湿厕纸、卫生巾、药、垃圾袋这类日用品或个人护理用品 → 🛒 或 🫡"))
        assertTrue(p.contains("gets 👌 or 🫡"))
        assertTrue(p.contains("not sure, reply 🫡"))
    }
}
