package ai.xianhuang.agent.core.knowledge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.20:只问「有哪些、多少钱、挑几个」的题,被查票、团购、演出、二手、买菜技能的整场景标准带着多做
 * (zz-1 的完成标准里混进「已发布或已拿到回收估价」,ele-3 混进「清单里每样都已加入」),或选错技能(mfw-6、dp-5 的必吃榜选了「跟着博主吃」)。
 */
class SkillScope07320Test {
    private val catalog = GuideCatalog.loadBundled()
    private fun skill(name: String) = catalog.items.single { it.name == name && it.kind == KnowledgeIndex.SKILL }
    private fun body(name: String) = catalog.fullText(skill(name))!!

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun listQuestionsAreAnsweredFromTheList() {
        for (name in listOf("train-ticket", "group-deal", "show-ticket", "secondhand", "grocery")) {
            val lead = body(name).lines().single { it.startsWith("先看用户要的是什么:") }
            assertTrue("$name: $lead", "多少钱" in lead && "就是答案" in lead && "才往下做" in lead)
        }
    }

    /** 整场景的标准写明前提,只问价的题不会拿它们当自己的标准;头部和正文两处一致。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun wholeSceneCriteriaSayWhenTheyApply() {
        for (name in listOf("train-ticket", "group-deal", "show-ticket", "secondhand", "grocery")) {
            val s = skill(name)
            val text = body(name)
            assertTrue(name, s.doneCriteria.isNotEmpty())
            s.doneCriteria.forEach { c ->
                assertTrue("$name: $c", c.startsWith("要") || c.startsWith("用户要买时") || c.startsWith("用户提到"))
                assertTrue("$name body lacks: $c", "- $c" in text)
            }
        }
    }

    /** 写目标说明的模型只看得到名字和触发词:触发词都带着博主、达人,榜单题不再像它。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun bloggerSkillIsOnlyForBloggers() {
        val s = skill("blogger-food")
        assertTrue(s.description, "用户提到" in s.description)
        s.terms.forEach { assertTrue(it, "博主" in it || "达人" in it) }
        val role = ai.xianhuang.agent.core.prompt.Prompts.role("task_spec")
        assertTrue("必吃榜" in role && "跟着博主吃" in role)
    }

    /** xianyu-4:「在卖」是空的,下面的转卖推荐被当成在卖列表连翻 13 次。 */
    @Test fun listEndsAtAnEmptyPageOrARecommendationSection() {
        val text = body("list-complete")
        val end = text.lines().single { "到底的标志" in it }
        assertTrue(end, listOf("空态", "0 条", "猜你喜欢", "建议转卖").all { it in end })
        assertTrue(text, "phone_collect" in text && "一次采多页" in text)
        assertFalse(text, "phone_collect_" in text)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun skillsStillParse() {
        assertEquals(6, listOf("train-ticket", "group-deal", "show-ticket", "secondhand", "grocery", "blogger-food").count { skill(it).tier != null })
    }
}
