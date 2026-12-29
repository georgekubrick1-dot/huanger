package ai.xianhuang.agent.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.11 杂项线,目标说明这一层的两条(现场都用自编的句子,不抄用户运行记录):
 *
 * - 「大概 / 推荐」仍先问(0.7.3.9 回归第一轮 3/10):迟到的目标说明里,快模型照旧把预算、形态、兴趣这些偏好写进 missing
 *   (约束里却写着「无特定预算限制」),准时到时渲染成「Missing information (ask …)」,主模型就先出卡问。
 *   讨论类(intent=discuss)的缺项改成「没说的:按假设答并说明,答不出来才先问」;动手、读取类照旧。
 * - 回答里夹一句内部说明(0.7.3.8 回归第 19 行):场景技能的完成标准和目标说明自己的标准并在同一张「逐条核对」的单子里,
 *   请求只要其中一小块时,主模型把「为什么没做那一块」写进了回答。技能并进来的标准单列,写明只管请求要的部分。
 */
class Misc07311SpecTest {
    private fun res(path: String): String =
        javaClass.classLoader.getResource(path).also { assertNotNull(path, it) }!!.readText()
    private fun String.line(prefix: String) = lineSequence().first { it.startsWith(prefix) }

    private val taste = listOf("预算范围", "入耳式还是头戴式")

    @Test fun discussSpecRendersUnstatedTastesAsAssumptionsNotAsAQuestionToAsk() {
        val pick = TaskSpec(IntentGate.Intent.Discuss, "推荐一款降噪耳机", missing = taste, tier = Tier.Quick).render()
        assertFalse(pick, "Missing information (ask" in pick)
        val line = pick.line("Not stated by the user")
        assertTrue(line, "the answer assumes a sensible value for each and says so" in line)
        // 真答不出来的选择仍可以先问
        assertTrue(line, "a question comes first only for a choice without which no answer can be worked out" in line)
        assertTrue(line, line.endsWith("预算范围; 入耳式还是头戴式"))
    }

    /** 反例:动手、读取的任务缺参数(闹钟几点、发给谁)照旧是「缺的信息,会改变结果就问」。 */
    @Test fun actAndReadSpecsStillRenderMissingAsSomethingToAsk() {
        for (intent in listOf(IntentGate.Intent.Act, IntentGate.Intent.Read)) {
            val r = TaskSpec(intent, "明早叫我起床", missing = listOf("具体几点几分")).render()
            assertTrue(r, "Missing information (ask with options if it changes the result; do the parts that do not depend on it first): 具体几点几分" in r)
            assertFalse(r, "Not stated by the user" in r)
        }
        // 没缺项的讨论:两句都不出
        val none = TaskSpec(IntentGate.Intent.Discuss, "讲讲降噪原理").render()
        assertFalse(none, "Not stated by the user" in none || "Missing information" in none)
    }

    @Test fun skillCriteriaAreListedApartAndScopedToTheRequest() {
        val spec = TaskSpec(IntentGate.Intent.Read, "看明天最高气温", doneCriteria = listOf("写明明天的最高气温"))
        // 先复现:技能的标准(整个场景的)以前和自己的标准编在同一张逐条核对的单子里
        val merged = spec.merge(emptyList(), listOf("给出气温、降水和穿衣建议"))
        assertEquals(listOf("写明明天的最高气温", "给出气温、降水和穿衣建议"), merged.doneCriteria)
        assertEquals(listOf("给出气温、降水和穿衣建议"), merged.skillCriteria)
        val r = merged.render()
        val own = r.substringAfter("Done when (checked one by one before you stop):\n").substringBefore("The loaded skill's usual standard")
        assertTrue(r, "1. 写明明天的最高气温" in own)
        assertFalse(r, "穿衣建议" in own)
        val scoped = r.line("The loaded skill's usual standard")
        assertTrue(scoped, "it applies only as far as this request goes" in scoped)
        assertTrue(scoped, "a part the request does not ask for is left out of the work and of the answer" in scoped)
        assertTrue(r, "  - 给出气温、降水和穿衣建议" in r.substringAfter(scoped))
    }

    /** 停下前的核对照旧拿到全部标准(含技能的);目标说明自己就写了的那条不算技能的;再并一次不丢标记。 */
    @Test fun mergedCriteriaStayCompleteForTheStopCheck() {
        val spec = TaskSpec(IntentGate.Intent.Act, "订明天的票", doneCriteria = listOf("订单页显示已出票"))
        val merged = spec.merge(listOf("选哪一趟"), listOf("订单页显示已出票", "列出时间窗内全部有票车次"))
        assertEquals(listOf("订单页显示已出票", "列出时间窗内全部有票车次"), merged.doneCriteria)
        assertEquals(listOf("列出时间窗内全部有票车次"), merged.skillCriteria)
        assertEquals(merged.skillCriteria, merged.merge(listOf("要不要保险"), emptyList()).skillCriteria)
        // 没有技能标准时渲染和以前一样,只有一张单子
        val plain = spec.render()
        assertTrue(plain, "Done when (checked one by one before you stop):\n  1. 订单页显示已出票" in plain)
        assertFalse(plain, "usual standard" in plain)
        // 只有技能标准、自己没写标准:不出空的「Done when」
        val only = TaskSpec(IntentGate.Intent.Read, "看天气").merge(emptyList(), listOf("给出所问的项")).render()
        assertFalse(only, "Done when" in only)
        assertTrue(only, "  - 给出所问的项" in only)
    }

    /** 提示词这一层:总原则把「该问的缺项」限在动手的参数上,偏好按假设;目标说明的 missing 定义里就排除偏好。 */
    @Test fun promptsTreatUnstatedTastesAsAssumptions() {
        val principle = res("prompts/system/principles.md").line("- Ask only when")
        // 原句「missing person/place/qty/amount changes outcome」把人数、预算也读成该问的缺项(回归里先问的正是人数、预算)
        assertFalse(principle, "Ask only when missing person/place/qty/amount changes outcome;" in principle)
        assertTrue(principle, "Ask only when a missing person/place/qty/amount changes what an action does; else assume sensibly and state it." in principle)
        assertTrue(principle, "unstated tastes (budget, style, party size) assumed and stated" in principle)
        val spec = res("prompts/roles/task_spec.md")
        val missing = spec.line(" \"missing\":")
        assertTrue(missing, "for advice, a plan or a pick, not an unstated taste (budget, style, use, party size): the value assumed goes into constraints" in missing)
        val rule = spec.line("- For discuss,")
        assertTrue(rule, "missing stays empty, and the plan answers first and offers to refine afterwards" in rule)
        // 反例:算之前用户必须先做的选择仍进 missing;闹钟没说几点仍进 missing
        assertTrue(spec.contains("A choice the user must make before calculation belongs in missing, and the plan asks first."))
        assertTrue(spec.contains("\"tomorrow morning\" without a specific time leaves the exact time in missing"))
        val chat = res("prompts/system/chat-principles.md")
        assertTrue(chat, "Advice, plans and picks answer first on stated assumptions; ask one short question only when no answer works without the detail." in chat)
    }

    /** 业务路线那句:跨城多天的大概行程不等人数(回归里问人数的那次是杭州两天);要存、要现查的路线没说人数照旧只问人数。 */
    @Test fun routeLineKeepsPartySizeQuestionForRoutesToSaveOnly() {
        val line = res("prompts/capabilities/biz.md").line("- Planning a 闲晃 route")
        assertTrue(line, "A rough plan (大概) or a multi-day trip outline never waits for party size: assume one and say so." in line)
        assertTrue(line, "Party size unsaid for a route to save or check live: ask only it with ask_user (「1人」「2人」「3-4人」「5人以上」)." in line)
        assertTrue(line, "no trip brief card" in line)
    }
}
