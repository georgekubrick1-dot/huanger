package ai.xianhuang.agent.core.skills

import ai.xianhuang.agent.core.knowledge.PERSONAL_KIND
import ai.xianhuang.agent.core.knowledge.RECOMMEND_MIN_SCORE
import ai.xianhuang.agent.core.knowledge.GuideCatalog
import ai.xianhuang.agent.core.knowledge.GuideView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideCatalogMergeTest {
    private val bundled = GuideCatalog.loadBundled()
    private fun merged(vararg s: PersonalSkill) = GuideCatalog.withPersonal(bundled, InMemoryPersonalSkills(*s))

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun personalOverridesBundled() {
        val c = merged(personalSkill("xianyu", body = "## 入口\n我的闲鱼做法", display = "我的闲鱼"))
        val xianyus = c.items.filter { it.name == "xianyu" }
        assertEquals(listOf(PERSONAL_KIND), xianyus.map { it.kind })
        val v = c.view("xianyu") as GuideView.Found
        assertEquals(PERSONAL_KIND, v.info.kind)
        assertEquals("## 入口\n我的闲鱼做法", v.content)
        assertTrue(c.view("personal:xianyu") is GuideView.Found)
        assertEquals("skill_not_found", (c.view("app:xianyu") as GuideView.Failed).error)
        // 不影响别的内置技能
        assertTrue(c.view("app:wechat") is GuideView.Found)
        assertEquals(bundled.items.size, c.items.size)
    }

    @Test fun invalidPersonalFailsLoudly() {
        val broken = PersonalSkill("xianyu", "没有头部的乱码", SkillStatus.active, null, null, 0L, emptyList())
        val c = merged(broken)
        assertEquals("personal_skill_invalid", (c.view("xianyu") as GuideView.Failed).error)
        assertNull(c.fullText(c.items.first { it.name == "xianyu" }))
        // 名字对不上、正文为空也算坏
        assertEquals("personal_skill_invalid", (merged(personalSkill("xianyu").copy(name = "xianyu2")).view("xianyu2") as GuideView.Failed).error)
        assertEquals("personal_skill_invalid", (merged(personalSkill("my-x", body = "  ")).view("my-x") as GuideView.Failed).error)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun pendingAndSuspendedHidden() {
        val store = InMemoryPersonalSkills(personalSkill("xianyu", status = SkillStatus.suspended), personalSkill("my-trip"))
        store.putPending("d1", personalSkill("my-draft"))
        val c = GuideCatalog.withPersonal(bundled, store)
        assertTrue(c.find("my-draft").isEmpty())
        assertEquals("skill_not_found", (c.view("my-draft") as GuideView.Failed).error)
        // 停用的个人技能不顶替内置
        assertEquals(listOf("app"), c.items.filter { it.name == "xianyu" }.map { it.kind })
        assertEquals("my-trip", c.find("my-trip").map { it.name }.first())
        // 收下后立即可见
        store.approve("d1")
        assertEquals(listOf("my-draft"), c.find("my-draft").map { it.name })
    }

    // 个人技能多了只列上限那么多(和任务相关的优先),其余提示用 skill_search 找;内置技能全列
    @Test fun skillsIndexCapsPersonalSkills() {
        val many = (1..30).map { personalSkill("p%02d".format(it), description = "日常小事 $it") } + personalSkill("zz-coffee", description = "点咖啡外卖")
        val c = GuideCatalog.withPersonal(bundled, InMemoryPersonalSkills(*many.toTypedArray()))
        val idx = ai.xianhuang.agent.core.agent.GuideRecommender.index(c, "咖啡")!!
        assertTrue(idx, "zz-coffee" in idx)
        assertTrue(idx, "11 more personal skills" in idx)
        assertTrue(idx, ":task-rules" in idx && ":answer-rules" in idx)
        assertEquals(idx, ai.xianhuang.agent.core.agent.GuideRecommender.MAX_PERSONAL, idx.lines().count { Regex(":(p\\d\\d|zz-coffee)\\(").containsMatchIn(it) })
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun minScoreFilters() {
        val c = merged(personalSkill("family-msg", description = "给家人发消息"))
        assertEquals(listOf("family-msg"), c.find("家人", kind = PERSONAL_KIND).map { it.name })
        assertTrue(c.find("家人", kind = PERSONAL_KIND, minScore = RECOMMEND_MIN_SCORE).isEmpty())
        // 整句目标里出现显示名/别名:算部分对上
        assertTrue("xianyu" in c.find("帮我用闲鱼查去公司的路线", minScore = RECOMMEND_MIN_SCORE).map { it.name })
        assertFalse(bundled.find("帮我查一下明天的天气怎么样啊", minScore = RECOMMEND_MIN_SCORE).any { it.name == "xianyu" })
    }
}
