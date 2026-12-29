package ai.xianhuang.agent.core.lushu

import ai.xianhuang.agent.core.knowledge.GuideInfo
import ai.xianhuang.agent.core.knowledge.PERSONAL_KIND
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class LushuSkillPolicyTest {
    private val book = ReferenceBook("rb1", "在美团外卖搜{1}", 1, listOf("com.sankuai.meituan.takeoutnew"),
        JsonArray(listOf(JsonPrimitive("打开美团外卖"))))
    private fun skill(kind: String, apps: List<String>) = GuideInfo(kind, "s", "外卖", "", emptyList(), emptyList(), emptyList(), apps = apps)
    private val names = mapOf("com.sankuai.meituan.takeoutnew" to "meituan")
    private fun decide(vararg skills: GuideInfo) = LushuSkillPolicy.decide(book, skills.toList(), names::get)

    @Test fun noSkillGivesLushu() {
        assertEquals(LushuSkillPolicy.Decision.Give, decide())
    }

    /** 路书(包括自己分享过的)不因个人技能被拿掉,只是让位于技能的确认点和完成标准。 */
    @Test fun lushuIsKeptButSubordinateToSkill() {
        assertEquals(LushuSkillPolicy.Decision.Subordinate, decide(skill(PERSONAL_KIND, listOf("meituan"))))
        // 技能写的是包名也认
        assertEquals(LushuSkillPolicy.Decision.Subordinate, decide(skill(PERSONAL_KIND, listOf("com.sankuai.meituan.takeoutnew"))))
        assertEquals(LushuSkillPolicy.Decision.Subordinate, decide(skill("skill", listOf("meituan", "eleme"))))
        // 通用技能(没写 App)也算相关
        assertEquals(LushuSkillPolicy.Decision.Subordinate, decide(skill("skill", emptyList())))
    }

    @Test fun skillOfAnotherAppDoesNotAffectLushu() {
        assertEquals(LushuSkillPolicy.Decision.Give, decide(skill(PERSONAL_KIND, listOf("eleme"))))
        assertEquals(LushuSkillPolicy.Decision.Give, decide(skill("skill", listOf("jd"))))
    }
}
