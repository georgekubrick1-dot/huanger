package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.knowledge.GuideCatalog
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.11 真机回归的阻塞候选(ADR 0076 补记):交出前的核对把场景技能并进来的完成标准和这次请求自己的标准不加区分地逐条判,
 * 技能的标准是给整个场景写的(「建好后回读」),删除请求于是被按「建」的标准判成没办成,结尾标「未确认」或多退回一轮。
 *
 * 改法:标准带着来源交给核对器(`<criteria>` 是请求自己的,`<skill_criteria>` 是技能的),技能的那几条先看请求要不要那一部分,
 * 不要的判 na,不算没办成、也不进「几分之几」。例子都是虚构的(删一条「浇花」提醒),不抄运行记录。
 */
class SkillCriteriaScopeTest {
    private val own = listOf("提醒列表里不再有「浇花」这一条")
    private val skill = listOf("建好后回读,时间和内容与用户说的一致")
    private fun tracker(judge: FakeModel, request: String = "把明早浇花的提醒删掉", ownCriteria: List<String> = own) = GoalTracker(judge).also {
        it.start(emptyList(), request)
        it.scope(TaskSpec(IntentGate.Intent.Act, request, doneCriteria = ownCriteria).merge(emptyList(), skill))
    }
    private fun input(m: FakeModel, i: Int = 0) = m.requests[i].flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString { it.text }
    private fun states(events: List<RunEvent>, name: String) = events.filterIsInstance<RunEvent.State>().filter { it.name == name }.map { it.detail }

    // ── 核对器拿到的东西 ──

    @Test fun checkerSeesWhichCriteriaComeFromTheSkill() = runTest {
        val judge = FakeModel(answerReply("""{"criteria":[{"id":1,"status":"met"},{"id":2,"status":"na","note":"用户只要求删除"}]}"""))
        val t = tracker(judge)
        assertEquals(own + skill, t.criteria)
        assertEquals(skill, t.skillCriteria)
        assertEquals(GoalTracker.Verdict.Achieved, t.check("删掉了。", listOf("phone_tap 删除"), "提醒列表:(空)"))
        val asked = input(judge)
        // 自己的标准和技能的标准各在各的段里,编号连着
        assertEquals("1. ${own[0]}", asked.substringAfter("<criteria>\n").substringBefore("\n</criteria>"))
        assertEquals("2. ${skill[0]}", asked.substringAfter("<skill_criteria>\n").substringBefore("\n</skill_criteria>"))
        // 提示词写明技能的标准只管请求要的部分,不要的判 na
        assertTrue(judge.system!!, GoalTracker.SKILL_SCOPE_RULE in judge.system!!)
        assertTrue(GoalTracker.SKILL_SCOPE_RULE, "applies only as far as <goal> goes" in GoalTracker.SKILL_SCOPE_RULE)
        assertTrue(GoalTracker.CRITERIA_PROMPT, "\"impossible\"|\"na\"" in GoalTracker.CRITERIA_PROMPT)
        // 没要的那条不进「几分之几」:以前这里是 1/2(真机上是 4/6)
        assertEquals("1/1", t.summary())
        assertEquals(listOf(GoalTracker.Status.Met, GoalTracker.Status.NotAsked), t.lastReport!!.map { it.status })
        assertEquals(0, t.pushbacks)
    }

    /** 没有技能标准时,交给核对器的和以前一样:不出空的 skill_criteria 段。 */
    @Test fun withoutSkillCriteriaTheInputIsUnchanged() = runTest {
        val judge = FakeModel(answerReply("""{"criteria":[{"id":1,"status":"met"}]}"""))
        val t = GoalTracker(judge).also { it.start(emptyList(), "把明早浇花的提醒删掉"); it.criteria = own }
        assertEquals(GoalTracker.Verdict.Achieved, t.check("删掉了。", emptyList()))
        assertFalse(input(judge), "skill_criteria" in input(judge))
        assertEquals("1/1", t.summary())
    }

    // ── 真没办成的照旧退回 ──

    @Test fun ownCriterionUnmetStillCountsAsNotDone() = runTest {
        val judge = FakeModel(answerReply("""{"criteria":[{"id":1,"status":"unmet","note":"「浇花」提醒还在列表里"},{"id":2,"status":"na"}]}"""))
        val t = tracker(judge)
        assertEquals(GoalTracker.Verdict.Missing("「浇花」提醒还在列表里"), t.check("删掉了。", emptyList(), "提醒列表:浇花 07:00"))
        assertEquals("0/1", t.summary())
        assertEquals(1, t.pushbacks)
    }

    /** 请求要的正是技能标准说的那一部分(新建):没做到照旧算没办成。 */
    @Test fun skillCriterionTheRequestDoesAskForStillCounts() = runTest {
        val judge = FakeModel(answerReply("""{"criteria":[{"id":1,"status":"met"},{"id":2,"status":"unmet","note":"建好后没有回读时间"}]}"""))
        val t = tracker(judge, request = "明早 7 点提醒我浇花", ownCriteria = listOf("日程里有明早 7 点的「浇花」提醒"))
        assertEquals(GoalTracker.Verdict.Missing("建好后没有回读时间"), t.check("建好了。", emptyList()))
        assertEquals("1/2", t.summary())
    }

    /** na 只给技能的标准:请求自己的标准被判成 na 时不当成「不适用」(按判不出放行,照旧计入)。 */
    @Test fun naIsOnlyForSkillCriteria() {
        val r = GoalTracker.parseCriteria("""{"criteria":[{"id":1,"status":"na"},{"id":2,"status":"n/a"}]}""", own + skill, firstScoped = 1)!!
        assertEquals(listOf(GoalTracker.Status.Met, GoalTracker.Status.NotAsked), r.map { it.status })
        assertEquals(GoalTracker.Verdict.Achieved, GoalTracker.aggregate(r, progressed = true))
        // 不说哪条起是技能的:一条也不算 na
        val plain = GoalTracker.parseCriteria("""{"criteria":[{"id":1,"status":"na"},{"id":2,"status":"na"}]}""", own + skill)!!
        assertTrue(plain.all { it.status == GoalTracker.Status.Met })
    }

    /** 只有技能的标准、这次请求一条也没要:等于什么都没核对,按目标整体再核对一次,不因为「都不适用」就当办成。 */
    @Test fun whenNoCriterionAppliesTheGoalItselfIsChecked() = runTest {
        val judge = FakeModel(
            answerReply("""{"criteria":[{"id":1,"status":"na"}]}"""),
            answerReply("""{"status":"missing","missing":"「浇花」提醒还没删"}"""),
        )
        val t = tracker(judge, ownCriteria = emptyList())
        assertEquals(GoalTracker.Verdict.Missing("「浇花」提醒还没删"), t.check("好的。", emptyList()))
        assertEquals(2, judge.requests.size)
        assertFalse(input(judge, 1), "criteria>" in input(judge, 1))
        assertEquals(GoalTracker.PROMPT, judge.system)
        assertNull(t.summary())
        assertEquals(1, t.pushbacks)
    }

    /** 结果核对(check_results)用的是同一个入口:同样分开给、同样认 na。 */
    @Test fun resultsCheckScopesSkillCriteriaTheSameWay() = runTest {
        val judge = FakeModel(
            answerReply("""{"criteria":[{"id":1,"status":"met"},{"id":2,"status":"na"}]}"""),
            answerReply("""{"criteria":[{"id":1,"status":"unmet","note":"选的那条不是「浇花」"},{"id":2,"status":"na"}]}"""),
        )
        val t = tracker(judge)
        assertEquals(GoalTracker.Verdict.Achieved, t.checkResults("""{"results":[{"facts":"浇花 已删除"}]}""", emptyList(), "", progressed = true))
        assertTrue(input(judge), "<skill_criteria>\n2. ${skill[0]}" in input(judge) && "<results>" in input(judge))
        assertTrue(judge.system!!, GoalTracker.SKILL_SCOPE_RULE in judge.system!!)
        assertTrue("\"impossible\"|\"na\"" in Prompts.read("checks/results.md"))
        assertTrue(t.checkResults("""{"results":[{"facts":"喂猫 已删除"}]}""", emptyList(), "", progressed = true) is GoalTracker.Verdict.Missing)
    }

    // ── 目标说明这一层:来源不在半路丢 ──

    /** 用户插话后目标说明重写:原样留下来的技能标准照旧记成技能的(以前这里丢了,技能的标准又变回请求自己的)。 */
    @Test fun skillOriginSurvivesASpecUpdate() = runTest {
        val current = TaskSpec(IntentGate.Intent.Act, "把明早浇花的提醒删掉", doneCriteria = own).merge(emptyList(), skill)
        val rewritten = """{"intent":"act","goal":"把明早浇花和喂猫的提醒都删掉","done_criteria":["提醒列表里不再有「浇花」和「喂猫」","${skill[0]}"],"tier":"quick"}"""
        val next = TaskSpecWriter(FakeModel(answerReply(rewritten))).update(current, "喂猫那条也删了", "now")!!
        assertEquals(skill, next.skillCriteria)
        // 主循环接着并一次确认点(不带新标准):标记还在,给主模型看的那段照旧单列
        val merged = next.merge(current.confirmFirst, emptyList())
        assertEquals(skill, merged.skillCriteria)
        assertTrue(merged.render(), "The loaded skill's usual standard" in merged.render())
        // 改写时把那条去掉了:不留悬空的标记
        val dropped = """{"intent":"act","goal":"把明早浇花和喂猫的提醒都删掉","done_criteria":["提醒列表里不再有「浇花」和「喂猫」"],"tier":"quick"}"""
        assertEquals(emptyList<String>(), TaskSpecWriter(FakeModel(answerReply(dropped))).update(current, "喂猫那条也删了", "now")!!.skillCriteria)
    }

    // ── 关卡 ──

    private fun guard(judge: FakeModel, events: MutableList<RunEvent>) = UnfinishedGuard(tracker(judge), emptyList(), { events += it }, { 0L })

    /** 复现现场:删除请求 + 技能里有「建好后回读」。不退回、不标没办完,记录里是 1/1 不是 1/2。 */
    @Test fun deleteRequestIsNotHeldToTheSkillsCreateStandard() = runTest {
        val events = mutableListOf<RunEvent>()
        val g = guard(FakeModel(answerReply("""{"criteria":[{"id":1,"status":"met"},{"id":2,"status":"na","note":"用户仅要求删除,未要求新建"}]}""")), events)
        assertEquals(UnfinishedGuard.Gate.Pass, g.check("「浇花」提醒删掉了。", "提醒列表:(空)"))
        assertEquals(0, g.bounces)
        assertNull(g.closing)
        assertEquals(listOf("1/1"), states(events, "goal_report"))
        assertEquals(listOf("achieved 1/1"), states(events, "goal_checked"))
        assertTrue(states(events, "goal_not_met").isEmpty() && states(events, UnfinishedGuard.UNFINISHED_STATE).isEmpty())
        val end = TaskState.Succeeded("「浇花」提醒删掉了。")
        assertEquals(end, g.settle(end))
    }

    /** 反例:真没删掉的照旧退回,提醒里写的是请求自己的那条差什么,不提技能的标准。 */
    @Test fun deleteThatDidNotHappenIsStillSentBack() = runTest {
        val events = mutableListOf<RunEvent>()
        val g = guard(FakeModel(answerReply("""{"criteria":[{"id":1,"status":"unmet","note":"「浇花」提醒还在列表里"},{"id":2,"status":"na"}]}""")), events)
        val gate = g.check("「浇花」提醒删掉了。", "提醒列表:浇花 07:00") as UnfinishedGuard.Gate.Bounce
        assertTrue(gate.notice.text, "「浇花」提醒还在列表里" in gate.notice.text && "回读" !in gate.notice.text)
        assertEquals(listOf("「浇花」提醒还在列表里"), states(events, "goal_not_met"))
    }

    /**
     * 办成的任务被别的关卡退回(写操作对账让它再读一次屏):只读过屏、没再动手,沿用办成的结论,不再问一次核对器
     * (真机回归非阻塞项:核对跑了两遍)。之后又动手改了东西、或目标变了,重新核对。
     */
    @Test fun achievedVerdictIsKeptWhileOnlyReadsFollow() = runTest {
        val events = mutableListOf<RunEvent>()
        val done = """{"criteria":[{"id":1,"status":"met"},{"id":2,"status":"na"}]}"""
        val judge = FakeModel(answerReply(done), answerReply(done), answerReply(done))
        val t = tracker(judge)
        val g = UnfinishedGuard(t, emptyList(), { events += it }, { 0L })
        assertEquals(UnfinishedGuard.Gate.Pass, g.check("删掉了。", ""))
        g.onAction(read = true)
        assertEquals(UnfinishedGuard.Gate.Pass, g.check("删掉了,刚又看了一眼列表,确实没有了。", ""))
        assertEquals(1, judge.requests.size)
        assertEquals(listOf("achieved 1/1", "achieved kept"), states(events, "goal_checked"))
        // 又动手了:重新核对
        g.onAction()
        assertEquals(UnfinishedGuard.Gate.Pass, g.check("删掉了。", ""))
        assertEquals(2, judge.requests.size)
        // 用户补了一句、目标变了:重新核对
        t.add("喂猫那条也删了")
        g.onAction(read = true)
        assertEquals(UnfinishedGuard.Gate.Pass, g.check("删掉了。", ""))
        assertEquals(3, judge.requests.size)
    }

    // ── 整条链路:技能的标准经目标说明到核对器 ──

    /** 用自带的打车技能(场景技能,带完成标准)走一遍主循环:请求只是取消,核对器拿到的技能标准在单列的那一段里;判 na 后一遍过。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun loopHandsTheSkillsCriteriaToTheCheckerApart() = runTest {
        val task = "把刚才叫的车取消掉"
        val fromSkill = GuideRecommender.pick(GuideCatalog.loadBundled(), listOf("ride-hailing"), task).filter { it.scenario }.flatMap { it.doneCriteria }
        assertTrue(fromSkill.isNotEmpty())
        val kept = (listOf("订单显示已取消") + fromSkill).distinct().take(TaskSpec.MAX_CRITERIA)
        val verdict = kept.indices.joinToString(",") { """{"id":${it + 1},"status":"${if (it == 0) "met" else "na"}"}""" }
        val events = mutableListOf<RunEvent>()
        var seq = 0
        val main = FakeModel(ModelReply(listOf(Part.ToolCall("k${++seq}", "phone_list_apps", "{}")), StopReason.ToolUse, null), answerReply("车已经取消了。"))
        val judge = FakeModel(answerReply("""{"criteria":[$verdict]}"""))
        val spec = FakeModel(answerReply("""{"intent":"act","goal":"取消刚才叫的车","done_criteria":["订单显示已取消"],"tier":"quick","skills":["ride-hailing"]}"""))
        // 这句开局的信号不像要动手机,主循环不等目标说明就开工(0.7.3.7 D3);主模型慢一点,目标说明在第二步前到
        val slowMain = object : ai.xianhuang.agent.core.model.ChatModel by main {
            override suspend fun complete(system: String, messages: List<ai.xianhuang.agent.core.model.Message>, tools: List<ai.xianhuang.agent.core.model.ToolSpec>): ModelReply {
                kotlinx.coroutines.delay(500L); return main.complete(system, messages, tools)
            }
        }
        val end = AgentLoop(slowMain, toolDispatcher(FakeScreen()), "BASE", goalJudge = judge, reviewFinalAnswer = false, specJudge = spec,
            skills = GuideCatalog.loadBundled(), sink = object : RunSink { override fun event(e: RunEvent) { events += e } }).run(task)
        assertEquals("车已经取消了。", (end as TaskState.Succeeded).answer)
        assertNull(end.note)
        assertEquals(2, main.requests.size)
        assertEquals(1, judge.requests.size)
        val asked = input(judge)
        assertEquals("1. 订单显示已取消", asked.substringAfter("<criteria>\n").substringBefore("\n</criteria>"))
        val scoped = asked.substringAfter("<skill_criteria>\n").substringBefore("\n</skill_criteria>")
        kept.drop(1).forEachIndexed { i, c -> assertTrue(scoped, "${i + 2}. $c" in scoped) }
        assertEquals(listOf("1/1"), states(events, "goal_report"))
        assertTrue(states(events, "goal_not_met").isEmpty())
    }
}
