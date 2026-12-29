package ai.xianhuang.agent.core.agenda

import ai.xianhuang.agent.core.general.PlanAdd
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.tool.EvidenceLog
import ai.xianhuang.agent.core.tool.ToolExecution
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 页面改名「日程」后,晃儿对用户说的话里不再出现「安排」页的说法(真机:回复里一会儿「安排」一会儿「日程」);
 * 同步状态写进记下的那条事实,同一轮只按这一次说(真机:先说「还没同步」又改口「已同步」)。
 */
class AgendaWordingTest {
    /** 把「安排」当页面名用的说法;「安排时间」这类动词用法不算。 */
    private val pageWord = Regex("""「安排」|安排页|记到安排|加入安排|添加到安排|按安排里|安排里|(?i)\bPlans page\b|Plans ›""")

    private fun resource(path: String) = javaClass.classLoader.getResource(path)!!.readText()

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun promptsCallThePageRiChengNotAnPai() {
        val texts = mapOf(
            "plan_add.md" to resource("prompts/tools/plan_add.md"),
            "order_followup.md" to resource("prompts/tools/order_followup.md"),
            "trip-plan" to resource("skills/trip-plan/SKILL.md"),
            "local-route" to resource("skills/local-route/SKILL.md"),
            "todo-reminder" to resource("skills/todo-reminder/SKILL.md"),
        ) + Feedback.section("agenda.").mapKeys { "feedback agenda.${it.key}" } +
            Feedback.section("lookup.source.agenda").mapKeys { "feedback lookup.source.agenda" } +
            Feedback.section("whereabouts.option.agenda").mapKeys { "feedback whereabouts.option.agenda" }
        for ((name, text) in texts) assertFalse("$name: ${pageWord.find(text)?.value}", pageWord.containsMatchIn(text))
        assertTrue(resource("prompts/tools/plan_add.md").contains("「日程」"))
    }

    @Test fun toolLabelSaysRiCheng() {
        assertEquals("记到日程", PlanAdd.label)
    }

    @Test fun recordedFactCarriesSyncStateOnce() {
        fun fact(state: String): String {
            val content = buildJsonObject {
                put("ok", true); put("syncState", state); put("atLocal", "2026-11-21 15:00 周六")
                put("item", buildJsonObject { put("title", "和王总开会") })
            }
            val obs = PlanAdd.observations(JsonObject(emptyMap()), ToolExecution(content), EvidenceLog())
            return obs.single().text
        }
        val pending = fact("PENDING")
        // 写的那一刻还没传不等于没联网(0.7.2.1 魅族回归问题 4:WIFI VALIDATED 却说「联网后会自动同步」)
        assertEquals("日程页里记下了「和王总开会」 2026-11-21 15:00 周六,已记进日程", pending)
        assertFalse(pending, "联网" in pending || "只存" in pending)
        assertTrue(resource("prompts/tools/plan_add.md").contains("never mention networks or syncing"))
        assertFalse(pending, pageWord.containsMatchIn(pending))
        assertTrue(fact("SYNCED").endsWith("已同步到云端"))
        // 没给同步状态的旧结果:不说成已同步
        assertFalse(PlanAdd.syncText(null).contains("已同步"))
        // F5 B10:「只说一次」是回答的做法,从工具说明挪进 answer-rules 技能
        assertTrue(resource("skills/answer-rules/SKILL.md").contains("bring it up again only when a later result shows a different syncState"))
    }
}
