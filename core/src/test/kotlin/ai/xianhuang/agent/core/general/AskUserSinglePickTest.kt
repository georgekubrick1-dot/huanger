package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.Outcome
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F-10(0.7.3.5 第二轮小米 r2mi-07):追问卡的按钮只能单选,题干仍写「可以多选」。上一轮只改了提示词;
 * 现在执行层把题干里的多选说法改成只能选一项、其他写在「其他」里。
 */
class AskUserSinglePickTest {
    private fun asked(prompt: String, options: List<String>? = listOf("悬疑", "古装", "家庭")): Outcome.Input = runBlocking {
        val tools = toolDispatcher(FakeScreen(), utterances = UserUtterances().apply { add("推荐几部电视剧") })
        val args = buildJsonObject {
            put("prompt", prompt)
            if (options != null) put("options", buildJsonArray { options.forEach { add(it) } })
        }
        tools.execute(Part.ToolCall("c", "ask_user", args.toString()), ActionPass()).outcome as Outcome.Input
    }

    /** 0.7.3.8(R1 D1 r4):今天 12-12 是周六,卡上写「今天（12月12日周五）」;题干和选项里的星期按日期改对,用户点回来的也是改过的。 */
    @Test fun cardWeekdaysFollowTheDates() = runBlocking {
        val tools = toolDispatcher(FakeScreen(), utterances = UserUtterances().apply { add("记：周五交房租") })
        tools.ctx.zone = java.time.ZoneId.of("Asia/Shanghai")
        tools.ctx.clock = { java.time.ZonedDateTime.of(2026, 12, 12, 7, 44, 0, 0, tools.ctx.zone).toInstant().toEpochMilli() }
        val args = buildJsonObject {
            put("prompt", "交房租想设成哪种提醒？（日程里已先记了一条12月18日周五10点的）")
            put("options", buildJsonArray { listOf("每周五10点都提醒（重复）", "只提醒下周五12月18日10点", "只提醒今天（12月12日周五）10点").forEach { add(it) } })
        }
        val card = tools.execute(Part.ToolCall("c", "ask_user", args.toString()), ActionPass()).outcome as Outcome.Input
        assertEquals(listOf("每周五10点都提醒（重复）", "只提醒下周五12月18日10点", "只提醒今天（12月12日周六）10点"), card.options)
        assertTrue(card.prompt, card.prompt.contains("12月18日周五"))
    }

    /** r2mi-07 原句。 */
    @Test fun canMultiSelectSentenceIsReplaced() {
        val q = asked("你想看哪几类电视剧？可以多选，直接点选或把想看的都打出来（比如「悬疑+古装+家庭」）。").prompt
        assertFalse(q, q.contains("多选"))
        assertTrue(q, q.startsWith("你想看哪几类电视剧？直接点选"))
        assertTrue(q, q.endsWith(SinglePick.NOTE_ZH))
    }

    @Test fun otherWordings() {
        for (p in listOf("想去哪几个城市（可多选）？", "喜欢什么口味？可多选", "选哪些景点，能选几个都行，告诉我", "哪些颜色？支持多选。"))
            assertFalse(p, asked(p).prompt.let { it.contains("多选") || it.contains("选几个") })
        assertEquals("想去哪几个城市？" + SinglePick.NOTE_ZH, asked("想去哪几个城市（可多选）？").prompt)
        val en = asked("Which genres do you like? You can select multiple.", listOf("Drama", "Comedy")).prompt
        assertEquals("Which genres do you like?" + SinglePick.NOTE_EN, en)
    }

    /** 反例:没有多选说法、「多选一」、没给按钮(用户自己打字)的题干原样不动。 */
    @Test fun untouchedOtherwise() {
        assertEquals("你想看哪一类电视剧？", asked("你想看哪一类电视剧？").prompt)
        assertEquals("这几个里多选一，你挑哪个？", asked("这几个里多选一，你挑哪个？").prompt)
        assertEquals("你想看哪几类电视剧？可以多选，都打出来。", asked("你想看哪几类电视剧？可以多选，都打出来。", options = null).prompt)
    }
}
