package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.knowledge.GuideCatalog
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.testing.FakeBiz
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.ResultHandoff
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.6.16:结果核对(check_results)只管业务推荐。打车回复结尾冒出「（说明：这次校验未完全通过……没有附卡片。）」,
 * 是因为有 GoalTracker 就要求核对,连打车也要提交候选结果。
 */
class ResultsCheckScopeTest {
    private var seq = 0
    private fun tools(name: String, args: String = "{}") = ModelReply(listOf(Part.ToolCall("s${++seq}", name, args)), StopReason.ToolUse, null)
    private fun spec(skill: String, goal: String) = answerReply(
        """{"intent":"act","goal":"$goal","done_criteria":[],"tier":"quick","skills":["$skill"]}""")
    private val resultsRequired = Feedback["results_required"]

    private fun FakeModel.sawResultsNotice() = requests.any { req -> req.flatMap { it.parts }.any { p ->
        (p is Part.Text && resultsRequired in p.text) || (p is Part.ToolResult && resultsRequired in p.content)
    } }

    @Test fun rideHailingDoesNotRequireResultCheck() = runTest {
        val answer = "车已经叫到：在天源公馆门口上车，一口价 11.3 元。"
        val main = FakeModel(tools("phone_list_apps"), answerReply(answer))
        val judge = FakeModel(answerReply("""{"status":"achieved"}"""))
        val dispatcher = toolDispatcher(FakeScreen())
        val end = AgentLoop(main, dispatcher, "BASE", goalJudge = judge, reviewFinalAnswer = false,
            specJudge = FakeModel(spec("ride-hailing", "叫车去虹桥站")), skills = GuideCatalog.loadBundled()).run("帮我打个车去虹桥站")
        assertTrue("$end", end is TaskState.Succeeded && (end as TaskState.Succeeded).answer == answer)
        assertFalse(dispatcher.ctx.resultHandoff.required)
        assertTrue(main.offeredTools.isNotEmpty())
        assertTrue(main.offeredTools.toString(), main.offeredTools.none { ResultHandoff.NAME in it })
        assertFalse(main.sawResultsNotice())
        // 没有候选结果要核对:不走 check_results。0.7.3.11(ADR 0076)起,要动手办事的任务交出文字前按目标核对一次办成没有
        // (看的是回答,不是候选结果;办成了不给模型任何提醒,回答原样交出)
        assertEquals(1, judge.requests.size)
        val checked = judge.requests.single().flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString { it.text }
        assertTrue(checked, "<answer>" in checked && "<results>" !in checked)
        assertEquals(2, main.requests.size)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun routePlanningStillRequiresResultCheck() = runTest {
        val task = "帮我排条武汉的半日游路线"
        val criteria = GuideRecommender.pick(GuideCatalog.loadBundled(), listOf("local-route"), task).filter { it.scenario }.flatMap { it.doneCriteria }
        assertTrue(criteria.isNotEmpty())
        val allMet = criteria.indices.joinToString(",") { """{"id":${it + 1},"status":"met"}""" }
        val selection = tools(ResultHandoff.NAME, """{"results":[{"facts":"东湖 9:00-11:00"}],"status":"ready"}""")
        val main = FakeModel(tools("phone_list_apps"), answerReply("草稿"), selection, answerReply("路线排好了"))
        // 0.7.3.7 D3:这句开局的信号都不像要动手机,不等目标说明就开工,第一步没有路线技能;目标说明写好后第二步补上、开启核对
        val slowMain = object : ai.xianhuang.agent.core.model.ChatModel by main {
            override suspend fun complete(system: String, messages: List<ai.xianhuang.agent.core.model.Message>, tools: List<ai.xianhuang.agent.core.model.ToolSpec>): ModelReply {
                kotlinx.coroutines.delay(500L); return main.complete(system, messages, tools)
            }
        }
        val judge = FakeModel(answerReply("""{"criteria":[$allMet]}"""))
        val dispatcher = toolDispatcher(FakeScreen())
        val end = AgentLoop(slowMain, dispatcher, "BASE", goalJudge = judge, reviewFinalAnswer = false,
            specJudge = FakeModel(spec("local-route", "排武汉半日游路线")), skills = GuideCatalog.loadBundled()).run(task)
        assertTrue("$end", end is TaskState.Succeeded && "路线排好了" in (end as TaskState.Succeeded).answer)
        assertTrue(dispatcher.ctx.resultHandoff.required)
        assertTrue(main.offeredTools.drop(1).all { ResultHandoff.NAME in it })
        assertTrue(main.sawResultsNotice())
        // 不先核对就交的「草稿」被退回;核对通过后才收下
        assertEquals(1, judge.requests.size)
    }

    /** 没选中路线技能、但查了闲晃店铺要推荐:从搜店那一步起要求核对,没核对就交的回答被退回。 */
    @Test fun shopRecommendationTurnsOnResultCheckAtTheBizSearch() = runTest {
        val selection = tools(ResultHandoff.NAME, """{"results":[{"entityType":"shop","entityId":"S1","facts":"楼外楼人均99"}],"status":"ready"}""")
        val main = FakeModel(tools(FakeBiz.SHOPS_SEARCH, """{"query":"杭帮菜"}"""), answerReply("草稿"), selection, answerReply("推荐楼外楼"))
        val judge = FakeModel(answerReply("""{"status":"achieved"}"""))
        val dispatcher = FakeBiz.dispatcher()
        val end = AgentLoop(main, dispatcher, "BASE", goalJudge = judge, reviewFinalAnswer = false).run("推荐一家人均100以内的杭帮菜")
        assertTrue("$end", end is TaskState.Succeeded && "推荐楼外楼" in (end as TaskState.Succeeded).answer)
        assertTrue(dispatcher.ctx.resultHandoff.required)
        // 第一次请求还没给核对工具,搜过店之后才给
        assertFalse(ResultHandoff.NAME in main.offeredTools.first())
        assertTrue(ResultHandoff.NAME in main.offeredTools[1])
        assertTrue(main.sawResultsNotice())
        assertEquals(1, judge.requests.size)
    }

    @Test fun recommendationIsDecidedBySkillOrTool() {
        for (s in listOf("local-route", "trip-plan", "blogger-food")) assertTrue(s, ResultHandoff.recommendsBySkills(listOf(s)))
        for (s in listOf("ride-hailing", "food-delivery", "price-compare", "phone-settings", "info-research", "route-order"))
            assertFalse(s, ResultHandoff.recommendsBySkills(listOf(s)))
        assertFalse(ResultHandoff.recommendsBySkills(emptyList()))
        for (t in listOf("biz_shops_search", "biz_scenic_search", "biz_hotels_search", "biz_routes_search", "biz_route_save", "biz_route_brief"))
            assertTrue(t, ResultHandoff.recommends(t, "{}"))
        // 买团购、看详情、发布、算路程、查天气、手机操作:不是挑推荐
        for (t in listOf("biz_union_search", "biz_shop_detail", "biz_route_publish", "biz_transit", "biz_weather", "phone_tap", "web_search"))
            assertFalse(t, ResultHandoff.recommends(t, "{}"))
        assertTrue(ResultHandoff.recommends("biz_batch", """{"calls":[{"tool":"biz_weather","args":{}},{"tool":"biz_shops_search","args":{"query":"面"}}]}"""))
        assertFalse(ResultHandoff.recommends("biz_batch", """{"calls":[{"tool":"biz_weather","args":{}}]}"""))
        assertFalse(ResultHandoff.recommends("biz_batch", "not json"))
    }

    /**
     * 用户看得到的回答里不该出现「校验」「卡片」这类内部过程话:提示词明令不提。
     * F5 B7:这句原先在 4 个 results_* 键里各写一遍,合成一处放进技能 answer-rules;反馈正文只留事实。
     */
    @Test fun resultPromptsForbidInternalNotesInTheAnswer() {
        val rules = java.io.File("src/main/resources/skills/answer-rules/SKILL.md").readText()
        assertTrue("never tell the user about them, check_results" in rules.lowercase() && "（说明：" in rules)
        for (key in listOf("results_closeout", "results_unverified", "results_partial_accepted", "results_partial")) {
            val text = Feedback.format(key, "missing" to "x")
            // 反例:反馈正文里不再重复这条协议句
            assertFalse(key, "never tell the user" in text.lowercase())
        }
        // 原句里要求说清「找到了什么、还缺什么」,事实版仍说缺什么
        assertTrue("what is still missing" in Feedback["results_unverified"])
        assertFalse(Feedback["results_unverified"].contains("report the verification gap"))
        assertTrue("never mention it" in Prompts.tool(ResultHandoff.NAME))
    }
}
