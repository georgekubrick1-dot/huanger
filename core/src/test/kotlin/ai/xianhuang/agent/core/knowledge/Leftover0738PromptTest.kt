package ai.xianhuang.agent.core.knowledge

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.8 遗留(0.7.3.9 线 Q)里能从提示词、技能文字上找到源头的三条,每条按回归记录里的触发原因复现:
 *
 * - N10「大概 / 推荐」仍约一半先问:s23 杭州两天 ×3 里 2 次读完 trip-plan 先出卡问「几个人一起？」,
 *   选项正是「1人」「2人」「3-4人」「5人以上」,出自 capabilities/biz.md「Planning a 闲晃 route: first ask only the party size」;
 *   这两次的目标说明都是迟到的(问完才到),所以不是技能确认点、也不是目标说明让问的。降噪耳机 ×2 里 1 次第一步就问形态
 *   (技能都没读),只有 ask_user 的说明和总原则在场。
 * - 第 19 行回答第二段带一句「用户只要最高气温,所以我不给建议。」:目标说明给这题挑了 weather-wear,
 *   它的完成标准是「给出所问日期的气温、降水和建议」,用户只要一个数,模型照实没给建议、又把为什么没给写进了回答。
 * - s23 画对勾那次拿系统设置「电池信息」页当画布:空屏时模型自己挑了 com.android.settings 来画,phone_gesture 的说明没说画要在哪画。
 */
class Leftover0738PromptTest {
    private fun res(path: String): String =
        javaClass.classLoader.getResource(path).also { assertNotNull(path, it) }!!.readText()
    private fun String.line(prefix: String) = lineSequence().first { it.startsWith(prefix) }

    /** N10:排闲晃路线时只在要真去现查、存路线时才问人数;「大概」的方案先假设人数、说出来。 */
    @Test fun routePlanningDoesNotAskPartySizeBeforeARoughPlan() {
        val line = res("prompts/capabilities/biz.md").line("- Planning a 闲晃 route")
        assertFalse(line, "first ask only the party size" in line)
        // 0.7.3.11 改了写法(跨城多天的大概行程也不等人数,见 Misc07311SpecTest),意思没变
        assertTrue(line, "A rough plan (大概) or a multi-day trip outline never waits for party size: assume one and say so." in line)
        // 该问的照问:不是大概的方案(要现查、存成路线)人数没说仍只问人数这一项,选项不变
        assertTrue(line, "ask only it with ask_user (「1人」「2人」「3-4人」「5人以上」)" in line)
        assertTrue(line, "no trip brief card" in line)
    }

    /** N10:ask_user 的说明自己就说「大概 / 推荐」先给答案;总原则那句还在。 */
    @Test fun askUserSaysRoughPlansAndPicksComeFirst() {
        val ask = res("prompts/tools/ask_user.md")
        assertTrue(ask, "not before a rough plan/pick (大概/推荐) with stated assumptions" in ask)
        assertTrue(res("prompts/system/principles.md").contains("rough plans/picks (大概/推荐) from knowledge first, unstated tastes (budget, style, party size) assumed and stated, then offer a live check"))
    }

    /** N10:目标说明准时到时,「大概 / 推荐」没说的偏好写成假设放进约束,不写成缺的信息(缺的信息会让主模型去问)。 */
    @Test fun taskSpecTurnsUnstatedPreferencesIntoAssumptions() {
        val spec = res("prompts/roles/task_spec.md")
        val rule = spec.line("- For discuss,")
        assertTrue(rule, "each unstated taste goes into constraints as the value assumed" in rule && "missing stays empty" in rule)
        // 反例:按数据算之前用户得先做的选择仍进 missing(那一条没动)
        assertTrue(spec.contains("A choice the user must make before calculation belongs in missing, and the plan asks first."))
    }

    /** 第 19 行:只问一个数的天气题,完成标准不要求给建议;问穿衣、带伞时照给。 */
    @Test fun weatherSkillDoesNotDemandAdviceForAPlainLookup() {
        val skill = res("skills/weather-wear/SKILL.md")
        val done = skill.line("done_criteria:")
        assertFalse(done, "给出所问日期的气温、降水和建议" in done)
        assertTrue(done, "所问的项" in done)
        assertTrue(done, "问穿衣带伞才给建议" in done)
        // 正文的完成标准和头部一致(两处都并给模型)
        val section = skill.substringAfter("## 完成标准(停下前逐条核对)\n").trim().lines().map { it.removePrefix("- ") }
        assertTrue(section.toString(), section == Regex("\"([^\"]+)\"").findAll(done).map { it.groupValues[1] }.toList())
        assertFalse(skill.line("2. "), "和建议" in skill.line("2. "))
    }

    /** s23 画对勾:画图要在画布类 App 里,不在设置页上画。 */
    @Test fun gestureDrawingNeedsACanvasApp() {
        val gesture = res("prompts/tools/phone_gesture.md")
        assertTrue(gesture, "Draw shapes only in a canvas app, not Settings." in gesture)
        // 手势形状那句(N11)没动
        assertTrue(gesture.startsWith("Draw 1-2 finger paths [[[x,y],…]], 0-999 (pinch/spread: 2)."))
    }
}
