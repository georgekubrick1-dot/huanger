package ai.xianhuang.agent.core.routebook

import ai.xianhuang.agent.core.knowledge.GuideInfo
import ai.xianhuang.agent.core.knowledge.PERSONAL_KIND
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class RoutebookSkillPolicyTest {
    private val book = ReferenceBook("rb1", "在美团外卖搜{1}", 1, listOf("com.sankuai.meituan.takeoutnew"),
        JsonArray(listOf(JsonPrimitive("打开美团外卖"))))
    private fun skill(kind: String, apps: List<String>) = GuideInfo(kind, "s", "外卖", "", emptyList(), emptyList(), emptyList(), apps = apps)
    private val names = mapOf("com.sankuai.meituan.takeoutnew" to "meituan")
    private fun decide(vararg skills: GuideInfo) = RoutebookSkillPolicy.decide(book, skills.toList(), names::get)

    @Test fun noSkillGivesRoutebook() {
        assertEquals(RoutebookSkillPolicy.Decision.Give, decide())
    }

    /** 路书(包括自己分享过的)不因个人技能被拿掉,只是让位于技能的确认点和完成标准。 */
    @Test fun routebookIsKeptButSubordinateToSkill() {
        assertEquals(RoutebookSkillPolicy.Decision.Subordinate, decide(skill(PERSONAL_KIND, listOf("meituan"))))
        // 技能写的是包名也认
        assertEquals(RoutebookSkillPolicy.Decision.Subordinate, decide(skill(PERSONAL_KIND, listOf("com.sankuai.meituan.takeoutnew"))))
        assertEquals(RoutebookSkillPolicy.Decision.Subordinate, decide(skill("skill", listOf("meituan", "eleme"))))
        // 通用技能(没写 App)也算相关
        assertEquals(RoutebookSkillPolicy.Decision.Subordinate, decide(skill("skill", emptyList())))
    }

    @Test fun skillOfAnotherAppDoesNotAffectRoutebook() {
        assertEquals(RoutebookSkillPolicy.Decision.Give, decide(skill(PERSONAL_KIND, listOf("eleme"))))
        assertEquals(RoutebookSkillPolicy.Decision.Give, decide(skill("skill", listOf("jd"))))
    }
}
