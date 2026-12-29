package ai.xianhuang.agent.core.knowledge

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.8 回归 N4:「周末去杭州玩两天,排个大概的行程」先出卡问几个人去。系统提示词 D6 说「大概 / 推荐」先凭知识给方案、
 * 再问要不要现查,trip-plan 的确认点和第 1 步却写「天数、人数、预算都没说时问一句」,确认点并进目标说明成了「先停下来问」。
 * 同类的 product-pick(「推荐」)第 1 步也是先问预算。两份技能里问人数、预算的地方都要以现查或预订、下单为前提。
 */
class RoughPlanSkillTest {
    private fun res(path: String): String =
        javaClass.classLoader.getResource(path).also { assertNotNull(path, it) }!!.readText()
    private fun String.line(prefix: String) = lineSequence().first { it.startsWith(prefix) }

    @Test fun principleStillSaysKnowledgeFirst() {
        // 0.7.3.11 在中间加了「没说的偏好按假设答并说明」,先凭知识、再提出现查的顺序没变
        val p = res("prompts/system/principles.md")
        assertTrue(p.contains("rough plans/picks (大概/推荐) from knowledge first, unstated tastes (budget, style, party size) assumed and stated, then offer a live check"))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun tripPlanAnswersFromKnowledgeBeforeAskingPartySize() {
        val skill = res("skills/trip-plan/SKILL.md")
        val confirm = skill.line("confirm_points:")
        assertFalse("确认点不再无条件问天数人数", "\"天数、人数、预算都没说时\"" in confirm)
        assertTrue(confirm, "现查" in confirm)
        val step1 = skill.line("1. ")
        assertTrue(step1, step1.indexOf("凭知识") in 0 until step1.indexOf("再问要不要现查"))
        assertFalse(step1, step1.startsWith("1. 天数、人数、预算都没说时问一句"))
        // 只凭知识给的方案没有读取时间:完成标准里的读取时间只管现查的
        assertTrue(skill.line("done_criteria:").contains("现查的注明读取时间"))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun productPickRecommendsFromKnowledgeBeforeAskingBudget() {
        val skill = res("skills/product-pick/SKILL.md")
        val confirm = skill.line("confirm_points:")
        assertTrue(confirm, "现查" in confirm)
        val step1 = skill.line("1. ")
        assertTrue(step1, step1.indexOf("凭知识") in 0 until step1.indexOf("再问要不要现查"))
    }

    /** 正文里的「确认点」小节和头部一致(两处都并给模型)。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun confirmSectionMatchesFrontMatter() {
        for (name in listOf("trip-plan", "product-pick")) {
            val skill = res("skills/$name/SKILL.md")
            val points = Regex("\"([^\"]+)\"").findAll(skill.line("confirm_points:")).map { it.groupValues[1] }.toList()
            val section = skill.substringAfter("## 确认点(停下来问用户)\n").substringBefore("\n\n").lines().map { it.removePrefix("- ") }
            assertTrue("$name: $points vs $section", points == section)
        }
    }
}
