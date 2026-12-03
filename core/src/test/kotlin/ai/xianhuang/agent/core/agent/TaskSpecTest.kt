package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.knowledge.GuideCatalog
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.async
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private var specSeq = 0
private fun call(name: String) = ModelReply(listOf(Part.ToolCall("s${++specSeq}", name, "{}")), StopReason.ToolUse, null)

class TaskSpecTest {
    @Test fun latestAgendaScopeOverridesEarlierReminderAndSurvivesThanks() = runTest {
        val reminder = TaskSpec(IntentGate.Intent.Act, "把带伞记到安排里，下午3点提醒我", skills = listOf("todo-reminder"))
        val judge = FakeModel(answerReply(reminder.toJson().toString()), answerReply(reminder.toJson().toString()), answerReply(reminder.toJson().toString()))
        val writer = TaskSpecWriter(judge)
        val latest = "只把带伞记到安排里，不要提醒我"
        val record = writer.update(reminder, latest, "now")!!
        assertEquals(latest, record.goal)
        assertTrue(record.skills.isEmpty())
        val thanks = writer.update(record, "谢谢", "now")!!
        assertTrue(thanks.skills.isEmpty())
        assertTrue(thanks.constraints.any { "do not create a scheduled task" in it })
        val enabled = writer.update(thanks, "下午3点提醒我", "now")!!
        assertEquals(listOf("todo-reminder"), enabled.skills)
    }

    @Test fun recordingAgendaDoesNotAcquireReminderGoalOrSkill() = runTest {
        val words = "把明天下午3点带雨伞这件事记到安排里"
        val wrong = TaskSpec(IntentGate.Intent.Act, "在闲晃的安排中记录一条明天下午3点带雨伞的待办提醒。",
            doneCriteria = listOf("安排中存在带雨伞", "到点提醒"), skills = listOf("todo-reminder"),
            plan = listOf("记录安排", "设置提醒"))
        val actual = TaskSpecWriter(FakeModel(answerReply(wrong.toJson().toString())))
            .write(words, emptyList(), null, "now")!!
        assertEquals(words, actual.goal)
        assertEquals(listOf("安排中存在带雨伞"), actual.doneCriteria)
        assertEquals(listOf("记录安排"), actual.plan)
        assertTrue(actual.skills.isEmpty())
        assertTrue(actual.constraints.any { "do not create a scheduled task" in it })
        assertTrue(GuideRecommender.pick(GuideCatalog.loadBundled(), wrong.skills, words).isEmpty())
        val edit = "Move the existing umbrella agenda item to tomorrow at 16:00."
        assertEquals(edit, TaskSpecWriter.agendaOnly(wrong, edit).goal)
        for (explicit in listOf("把带伞记到安排里，并在下午3点提醒我", "添加待办，明天下午3点自动发消息",
            "在系统日历新建待办", "Add an agenda item and remind me at 15:00.")) {
            assertEquals(explicit, wrong, TaskSpecWriter.agendaOnly(wrong, explicit))
        }
    }

    @Test fun budgetSourceMustBeAnExactUserOrMemoryQuote() {
        val spec = TaskSpec(IntentGate.Intent.Act, "买咖啡", budgetSource = "预算20元")
        assertEquals("", TaskSpecWriter.checkedBudgetSource(spec, listOf("预算15元")).budgetSource)
        assertEquals("预算20元", TaskSpecWriter.checkedBudgetSource(spec, listOf("这次预算20元")).budgetSource)
        assertEquals(spec.budgetSource, TaskSpec.parse(spec.toJson().toString())!!.budgetSource)
    }
    private val rebook = """
        {"intent":"act","goal":"把 11/8 G1794 改成杭州西出发、时间相近的车","deliverable":"改签成功的新车次和差额",
         "done_criteria":["列出 14:28–18:28 全部有票车次"],"constraints":["出发站=杭州西"],"anchor":"原订单",
         "missing":[],"confirm_first":["候选车次"],"tier":"mid","skills":["train-rebook"],"app_hint":"ctrip",
         "plan":["在携程找到原订单","查杭州西出发的车","你选好后办改签"],"eta_minutes":3}
    """.trimIndent()

    @Test fun parsesSpec() {
        val s = TaskSpec.parse("好的\n$rebook")!!
        assertEquals(IntentGate.Intent.Act, s.intent)
        assertEquals(Tier.Mid, s.tier)
        assertEquals(listOf("train-rebook"), s.skills)
        assertEquals(3, s.etaMinutes)
        assertTrue(s.planCard().startsWith("我打算这样做:\n1. 在携程找到原订单"))
        assertTrue(s.planCard().contains("大概 3 分钟。方向不对随时说。"))
        assertNull(TaskSpec.parse("""{"intent":"maybe","goal":"x"}"""))
        assertNull(TaskSpec.parse("""{"intent":"act"}"""))
        // 档位写错按 mid
        assertEquals(Tier.Mid, TaskSpec.parse("""{"intent":"read","goal":"x","tier":"huge"}""")!!.tier)
    }

    @Test fun mergeAddsSkillConfirmPointsAndCriteria() {
        val s = TaskSpec.parse(rebook)!!.merge(listOf("候选车次", "确认页出现手续费"), listOf("新单已出票"))
        assertEquals(listOf("候选车次", "确认页出现手续费"), s.confirmFirst)
        assertEquals(listOf("列出 14:28–18:28 全部有票车次", "新单已出票"), s.doneCriteria)
    }

    @Test fun budgetWarnsAt80PercentThenAsksAtFull() {
        val b = TierBudget(Tier.Quick, 0)
        assertNull(b.check(5, 1_000))
        assertEquals(TierBudget.Signal.Warn, b.check(7, 2_000))
        assertNull(b.check(7, 2_500))
        assertEquals(TierBudget.Signal.Exceeded, b.check(8, 3_000))
        assertEquals(1, b.extensions)
        assertNull(b.check(9, 4_000))
    }

    @Test fun eachExtensionDoublesStepsAndTime() {
        // 美团外卖口味:续给的和原来一样大,10 分钟被问了 18 次;现在每次续上翻倍
        val b = TierBudget(Tier.Mid, 0)
        assertEquals(40, b.steps); assertEquals(6, b.minutes)
        assertEquals(TierBudget.Signal.Exceeded, b.check(40, 1_000))
        assertEquals(80, b.steps); assertEquals(12, b.minutes)
        // 新一份里用到 79 步还不算用完(只在 80% 提醒一次)
        assertEquals(TierBudget.Signal.Warn, b.check(40 + 64, 2_000))
        assertNull(b.check(40 + 79, 3_000))
        assertEquals(TierBudget.Signal.Exceeded, b.check(40 + 80, 4_000))
        assertEquals(160, b.steps); assertEquals(24, b.minutes)
        // 时间也翻倍:24 分钟内不再用完
        assertTrue(b.check(121, 4_000 + 23 * 60_000L) != TierBudget.Signal.Exceeded)
        // 至多 8 倍
        assertEquals(8, TierBudget.multiplier(3)); assertEquals(8, TierBudget.multiplier(10))
    }

    @Test fun waitingForTheUserDoesNotUseTheBudget() {
        val b = TierBudget(Tier.Quick, 0)
        // 等用户回答了 5 分钟:不算这一份的用时
        b.exclude(5 * 60_000L)
        assertNull(b.check(2, 5 * 60_000L + 60_000))
        assertTrue(b.line(2, 5 * 60_000L + 60_000).contains("1m0s of about 3 min"))
    }

    @Test fun readOnlyTasksExtendOnceAskOnceThenWrapUp() {
        val read = IntentGate.Intent.Read
        val w = TierBudget.Signal.Warn
        val x = TierBudget.Signal.Exceeded
        assertEquals("budget_warn", TierBudget.noticeKey(w, read, 0))
        // 第一次用完自动续上,第二次问一次
        assertEquals("budget_extended", TierBudget.noticeKey(x, read, 1))
        assertEquals("budget_warn", TierBudget.noticeKey(w, read, 1))
        assertEquals("budget_exceeded", TierBudget.noticeKey(x, read, 2))
        // 问过之后:80% 时准备收尾,再用完直接收尾,不再问
        assertEquals("budget_wrap_up", TierBudget.noticeKey(w, read, 2))
        assertEquals(TierBudget.CLOSEOUT_KEY, TierBudget.noticeKey(x, read, 3))
        assertEquals(TierBudget.CLOSEOUT_KEY, TierBudget.noticeKey(x, read, 5))
        // 要动手(写、下单、发送)的:第一次用完自动续上(多半停在表单中途),之后每次都问,不收尾
        assertEquals("budget_extended_write", TierBudget.noticeKey(x, IntentGate.Intent.Act, 1))
        assertEquals("budget_extended_write", TierBudget.noticeKey(x, null, 1))
        for (n in 2..5) {
            assertEquals("budget_exceeded", TierBudget.noticeKey(x, IntentGate.Intent.Act, n))
            assertEquals("budget_exceeded", TierBudget.noticeKey(x, null, n))
        }
        for (n in 0..5) assertEquals("budget_warn", TierBudget.noticeKey(w, IntentGate.Intent.Act, n))
    }

    @Test fun writeQuickBudgetStartsLargerAndExtendsOnceWithoutAsking() {
        // 0.6.8 评测:设闹钟、加日程 quick 8 步,第 7 步就提醒、第 8 步要问,正好停在表单中途
        val w = TierBudget(Tier.Quick, 0, writes = true)
        assertEquals(TierBudget.WRITE_QUICK_STEPS, w.steps); assertEquals(TierBudget.WRITE_QUICK_MINUTES, w.minutes)
        assertNull(w.check(8, 60_000))
        assertEquals(TierBudget.Signal.Warn, w.check(13, 70_000))
        assertEquals(TierBudget.Signal.Exceeded, w.check(16, 80_000))
        assertEquals("budget_extended_write", TierBudget.noticeKey(TierBudget.Signal.Exceeded, IntentGate.Intent.Act, w.extensions))
        // 只读的 quick 和别的档位不变
        assertEquals(Tier.Quick.steps, TierBudget(Tier.Quick, 0).steps)
        assertEquals(Tier.Mid.steps, TierBudget(Tier.Mid, 0, writes = true).steps)
        // 提醒文案不叫它停下
        val warn = ai.xianhuang.agent.core.prompt.Feedback.format("budget_warn", "tier" to "quick", "used" to "x")
        assertTrue(warn, "not a reason to stop" in warn && "ask whether to continue" !in warn)
        assertTrue("Do not stop or ask" in ai.xianhuang.agent.core.prompt.Feedback.format("budget_extended_write", "tier" to "quick", "used" to "x"))
    }

    @Test fun collectingReadTasksAreLongTier() {
        val spec = TaskSpec(IntentGate.Intent.Read, "看最近外卖订单里最常点的店和口味", tier = Tier.Mid)
        val task = "打开美团，看看我最近的外卖订单，告诉我最常点的是哪几家店、什么口味，不要下单"
        assertEquals(Tier.Long, TaskSpecWriter.atLeastLongForCollecting(spec, task).tier)
        assertEquals(Tier.Long, TaskSpecWriter.atLeastLongForCollecting(spec.copy(tier = Tier.Quick), task).tier)
        // 不降档
        assertEquals(Tier.Ultra, TaskSpecWriter.atLeastLongForCollecting(spec.copy(tier = Tier.Ultra), task).tier)
        // 要动手的、不是收集统计的不抬
        assertEquals(Tier.Mid, TaskSpecWriter.atLeastLongForCollecting(spec.copy(intent = IntentGate.Intent.Act), task).tier)
        val weather = TaskSpec(IntentGate.Intent.Read, "查今天天气", tier = Tier.Quick)
        assertEquals(Tier.Quick, TaskSpecWriter.atLeastLongForCollecting(weather, "今天天气怎么样").tier)
    }

    @Test fun specWriterRaisesCollectingTier() = runTest {
        val judge = FakeModel(answerReply("""{"intent":"read","goal":"统计最近外卖订单最常点的店","tier":"mid"}"""))
        val s = TaskSpecWriter(judge).write("看看我最近的外卖订单，最常点哪几家", emptyList(), null, "now")!!
        assertEquals(Tier.Long, s.tier)
        // 定档提示词里写着默认样本范围和要说明看了多少
        val role = ai.xianhuang.agent.core.prompt.Prompts.role("task_spec")
        assertTrue("latest 30 items or the last month" in role)
        assertTrue("how many items" in role)
    }

    /** GLD 11-09:「创建一个米游社签到原神和崩铁的路书」被快模型写成「在闲鱼 App 里创建路书」,开局计划就是打开闲鱼。 */
    @Test fun routebookIsNotXianyu() = runTest {
        val reply = """{"intent":"act","goal":"在闲鱼App中创建一个名为“米游社原神崩铁签到”的路书","app_hint":"闲鱼",
            "constraints":["使用闲鱼App的路书功能"],"plan":["打开闲鱼App，找到“路书”或“录制”功能入口","确认并发布/保存该路书"],"tier":"mid"}"""
        val s = TaskSpecWriter(FakeModel(answerReply(reply))).write("创建一个用于米游社签到原神和崩铁的路书，不操作，你直接网上查怎么做，直接创建", emptyList(), null, "now")!!
        assertEquals("", s.appHint)
        val all = listOf(s.goal) + s.constraints + s.plan
        assertTrue(all.toString(), all.none { "闲鱼" in it })
        // 用户自己说了闲鱼:照旧
        val sold = TaskSpecWriter(FakeModel(answerReply("""{"intent":"act","goal":"在闲鱼上架旧手机","app_hint":"闲鱼"}""")))
            .write("在闲鱼上架我的旧手机", emptyList(), null, "now")!!
        assertEquals("闲鱼", sold.appHint)
        // 写目标说明的提示词说明了路书是闲晃自己的、app_hint 填任务所在的 App
        assertTrue("never the app the routebook would be kept in" in ai.xianhuang.agent.core.prompt.Prompts.role("task_spec"))
    }

    @Test fun quickTimeBudgetIsThreeMinutes() {
        // 真机:大众点评看收藏 7 步、约 2 分钟就被问「要不要继续」(Quick 原来只有 1 分钟)
        val b = TierBudget(Tier.Quick, 0)
        assertNull(b.check(3, 2 * 60_000L))
        assertEquals(TierBudget.Signal.Warn, b.check(4, 145_000L))
        assertEquals(TierBudget.Signal.Exceeded, b.check(5, 3 * 60_000L))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun pickLoadsScenarioAndItsAbilities() {
        val catalog = GuideCatalog.loadBundled()
        val picked = GuideRecommender.pick(catalog, listOf("train-rebook"), "改签")
        assertEquals("train-rebook", picked.first().name)
        assertTrue(picked.map { it.name }.containsAll(listOf("list-complete", "confirm-before-pay", "verify-order")))
        // 场景技能不逐条列在索引里,已加载的不再出现
        val index = GuideRecommender.index(catalog, "改签", setOf("train-rebook"))!!
        assertTrue(index.contains(GuideRecommender.SCENARIO_INDEX_HEADER))
        assertTrue(!index.contains("skill:train-rebook("))
        assertTrue(index.contains("skill:food-delivery("))
        // 14 个领域都有场景技能
        val areas = catalog.items.filter { it.scenario }.mapNotNull { it.area }.toSet()
        assertEquals(ai.xianhuang.agent.core.knowledge.KnowledgeIndex.AREAS.toSet(), areas)
    }

    // 真机原题:规格 skills=[] 后,英文 a / in / at 模糊命中 checkin-seat,登机牌混入完成标准。
    private val agendaTask = "Record a Huanger agenda item titled V0612CloudCheck for 2026-11-13 at 10:00 Asia/Shanghai, note cloud sync acceptance. Only create this single agenda item. Reply in Chinese."

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun emptyScenarioSelectionDoesNotBecomeAFuzzySearchChoice() {
        val catalog = GuideCatalog.loadBundled()
        for (named in listOf(emptyList(), listOf("unknown-skill"))) {
            assertTrue(GuideRecommender.pick(catalog, named, agendaTask).isEmpty())
        }
        assertEquals(listOf("checkin-seat", "preferences", "verify-order"),
            GuideRecommender.pick(catalog, listOf("checkin-seat"), "帮我值机选座").map { it.name })
    }

    @Test fun agendaRunDoesNotLoadBoardingPassCriteriaWhenSpecPickedNoSkill() = runTest {
        val main = FakeModel(answerReply("已记录该安排。"))
        val judge = FakeModel(answerReply("""{"intent":"act","goal":"记录V0612CloudCheck安排","done_criteria":["标题为V0612CloudCheck"],"tier":"quick","skills":[]}"""))
        val events = mutableListOf<RunEvent>()
        AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", specJudge = judge,
            skills = GuideCatalog.loadBundled(),
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } }).run(agendaTask)
        assertTrue(main.requests.isNotEmpty())
        assertTrue(events.filterIsInstance<RunEvent.SkillUsed>().isEmpty())
        val spec = main.requests.first().flatMap { it.parts }.filterIsInstance<Part.Text>()
            .single { "kind=\"task_spec\"" in it.text }.text
        assertTrue("标题为V0612CloudCheck" in spec)
        assertTrue(spec, "登机牌" !in spec)
    }

    @Test fun explicitSystemCalendarDestinationIsPreserved() = runTest {
        val goal = "在手机自带日历创建明天10点的会议"
        val source = TaskSpec(IntentGate.Intent.Act, goal, appHint = "日历",
            doneCriteria = listOf("手机自带日历中存在明天10点的会议"),
            plan = listOf("打开系统预填的会议页，核对并保存"))
        val actual = TaskSpecWriter(FakeModel(answerReply(source.toJson().toString())))
            .write(goal, emptyList(), null, "now")!!
        assertEquals(source.goal, actual.goal)
        assertEquals(source.appHint, actual.appHint)
        assertEquals(source.doneCriteria, actual.doneCriteria)
        assertEquals(source.plan, actual.plan)
    }

    @Test fun remindRequestsRouteToScheduledReminderNotAlarm() {
        val catalog = GuideCatalog.loadBundled()
        fun picked(named: List<String>, task: String) = GuideRecommender.pick(catalog, named, task).filter { it.scenario }.map { it.name }
        // 「提醒我」「X 点叫我」走闲晃的定时提醒;快模型误选了闹钟技能也改回来
        for (task in listOf("明天早上8点提醒我开会", "7点叫我起床", "下午三点提醒我取快递")) {
            assertEquals(task, ReminderRoute.Kind.Reminder, ReminderRoute.kind(task))
            for (named in listOf(emptyList(), listOf("alarm-clock"), listOf("todo-reminder"))) {
                val p = picked(named, task)
                assertEquals("$task $named", "todo-reminder", p.first())
                assertTrue("$task $named", "alarm-clock" !in p)
            }
        }
        // 明确说闹钟的仍走闹钟
        for (task in listOf("设个闹钟明早7点", "帮我定一个6点半的闹钟", "7点的闹钟提醒我起床")) {
            assertEquals(task, ReminderRoute.Kind.Alarm, ReminderRoute.kind(task))
            for (named in listOf(emptyList(), listOf("todo-reminder"))) {
                val p = picked(named, task)
                assertEquals("$task $named", "alarm-clock", p.first())
                assertTrue("$task $named", "todo-reminder" !in p)
            }
        }
        // 别的请求不动
        assertEquals(listOf("train-rebook"), picked(listOf("train-rebook"), "改签"))
        // 提示词与技能写着同样的规则
        val reminder = catalog.view("skill:todo-reminder") as ai.xianhuang.agent.core.knowledge.GuideView.Found
        assertTrue("schedule_task" in reminder.content)
        assertTrue("todo-reminder" in ai.xianhuang.agent.core.prompt.Prompts.role("task_spec"))
        assertTrue("schedule_task" in ai.xianhuang.agent.core.prompt.Prompts.read("tools/phone_set_alarm.md"))
        assertTrue("schedule_task" in ai.xianhuang.agent.core.prompt.Prompts.read("capabilities/general.md"))
    }

    @Test fun specLoadsSkillAnnouncesPlanAndSkipsIntentGate() = runTest {
        val main = FakeModel(call("phone_list_apps"), answerReply("改好了"))
        val judge = FakeModel(answerReply(rebook))
        val events = mutableListOf<RunEvent>()
        val loop = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", specJudge = judge, intentJudge = judge,
            skills = GuideCatalog.loadBundled(),
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
        val end = loop.run("把明天那趟改成杭州西出发")
        assertTrue("$end", end is TaskState.Succeeded)
        // 只问了快模型一次(写目标说明),没有再走三分类
        assertEquals(1, judge.requests.size)
        assertTrue(events.filterIsInstance<RunEvent.State>().none { it.name == "intent_gate" })
        assertTrue(events.any { it is RunEvent.Plan && it.text.contains("在携程找到原订单") })
        val first = main.requests.first().flatMap { it.parts }.filterIsInstance<Part.Text>().map { it.text }
        assertTrue(first.any { "kind=\"task_spec\"" in it && "Done when" in it })
        assertTrue(first.any { "kind=\"skill\"" in it && "skill:train-rebook" in it })
        assertTrue(first.any { "kind=\"skill\"" in it && "skill:list-complete" in it })
        // 运行时状态里带着完成标准、确认点和预算
        assertTrue(first.any { "Done criteria: 1)" in it && "Confirm points" in it && "Step limit (mid)" in it })
    }

    @Test fun discussSpecAnswersWithoutTools() = runTest {
        val main = FakeModel(call("phone_list_apps"), answerReply("可以的,以后说一声就行。"))
        val judge = FakeModel(answerReply("""{"intent":"discuss","goal":"确认以后能不能同步发布","tier":"quick"}"""))
        val events = mutableListOf<RunEvent>()
        val end = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", specJudge = judge,
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
            .run("以后可以帮我同步发布，对吧？")
        assertTrue(end is TaskState.Succeeded)
        assertTrue(events.none { it is RunEvent.ToolResult })
        assertTrue(events.none { it is RunEvent.Plan })
    }

    @Test fun discussionCanClarifyAndUseNumericChildButCannotReadThePhone() = runTest {
        fun tool(name: String, args: String) = ModelReply(listOf(Part.ToolCall(name, name, args)), StopReason.ToolUse, null)
        val main = FakeModel(
            tool("ask_user", """{"prompt":"按什么比较？","options":["单价","总价"]}"""),
            tool("check_numbers", """{"question":"核对总价是否超过15元","data":{"item":"12","delivery":"4","budget":"15"}}"""),
            call("phone_list_apps"), answerReply("总价16元，超过15元预算。"))
        val numeric = FakeModel(tool("calculate_numbers", """{"operation":"sum","values":["12","4"]}"""), answerReply("总价16元，超预算"))
        val children = ai.xianhuang.agent.core.child.MemoryChildRunStore()
        val events = mutableListOf<RunEvent>()
        val loop = AgentLoop(main, toolDispatcher(FakeScreen(),
            numericAgent = ai.xianhuang.agent.core.child.NumericAgent(numeric, children)), "BASE",
            specJudge = FakeModel(answerReply("""{"intent":"discuss","goal":"核对给定报价","tier":"quick"}""")),
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
        val running = async { loop.run("商品12元、配送4元、预算15元。先问我比较方式，再用数字子任务核对报价，不操作手机") }
        runCurrent()
        assertTrue(loop.answerInput("总价"))
        val end = running.await()
        assertTrue("$end; tools=${events.filterIsInstance<RunEvent.ToolResult>().map { it.tool }}; mainRequests=${main.requests.size}", end is TaskState.Succeeded)
        assertTrue("check_numbers" in main.offeredTools.first())
        assertEquals(ai.xianhuang.agent.core.child.ChildPhase.Completed, children.all().single().phase)
        assertTrue(children.all().single().result!!.contains("\"result\":\"16\""))
        val executed = events.filterIsInstance<RunEvent.ToolResult>().map { it.tool }
        assertTrue("check_numbers" in executed)
        assertTrue("phone_list_apps" !in executed)
        assertTrue(main.offeredTools.last().isEmpty())
    }

    @Test fun unavailableSpecFallsBackToIntentGate() = runTest {
        val main = FakeModel(call("phone_list_apps"), answerReply("装了这些"))
        val spec = FakeModel(answerReply("看不懂"), answerReply("看不懂"))
        val gate = FakeModel(answerReply("READ"))
        val events = mutableListOf<RunEvent>()
        val end = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", specJudge = spec, intentJudge = gate,
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
            .run("现在看看装了哪些 App")
        assertTrue(end is TaskState.Succeeded)
        assertTrue(events.filterIsInstance<RunEvent.State>().any { it.name == "task_spec" && it.detail == "unavailable" })
        assertTrue(events.filterIsInstance<RunEvent.State>().any { it.name == "intent_gate" && it.detail == "Read" })
    }

    @Test fun readOnlyLoopAsksAtMostOnceThenWrapsUp() = runTest {
        // 每次问模型过 4 分钟(quick 一份 3 分钟):第一次用完自动续上,第二次问一次,第三次直接收尾
        var clock = 0L
        val fake = FakeModel(*Array(6) { call("phone_list_apps") }, answerReply("最常点的是 A 店"))
        val main = object : ai.xianhuang.agent.core.model.ChatModel by fake {
            override suspend fun complete(system: String, messages: List<ai.xianhuang.agent.core.model.Message>,
                tools: List<ai.xianhuang.agent.core.model.ToolSpec>): ModelReply = fake.complete(system, messages, tools).also { clock += 4 * 60_000L }
        }
        val judge = FakeModel(answerReply("""{"intent":"read","goal":"查装了哪些 App","tier":"quick"}"""))
        val events = mutableListOf<RunEvent>()
        val end = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", specJudge = judge, clock = { clock },
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } }).run("现在看看装了哪些 App")
        assertTrue("$end", end is TaskState.Succeeded)
        val names = events.filterIsInstance<RunEvent.State>().map { it.name }
        assertEquals(1, names.count { it == "budget_extended" })
        assertEquals(1, names.count { it == "budget_exceeded" })
        assertEquals(1, names.count { it == TierBudget.CLOSEOUT_KEY })
        assertTrue(names.contains("closeout"))
        // 收尾那一轮只剩 end_not_done,提醒里说清看了多少
        assertTrue(fake.offeredTools.last().all { it == "end_not_done" })
        val last = ContextBuilder.bodyOf(fake.requests.last().last()).orEmpty()
        assertTrue(last, "Do not ask again" in last && "how much you covered" in last)
    }

    @Test fun hardLimitStopsALongRunBetweenSteps() = runTest {
        // 服务端 ffbd338a:一小时还在调主模型。每步过 25 分钟,到 60 分钟就停在两步之间收尾
        var clock = 0L
        val fake = FakeModel(*Array(3) { call("phone_list_apps") }, answerReply("做到这里"))
        val main = object : ai.xianhuang.agent.core.model.ChatModel by fake {
            override suspend fun complete(system: String, messages: List<ai.xianhuang.agent.core.model.Message>,
                tools: List<ai.xianhuang.agent.core.model.ToolSpec>): ModelReply = fake.complete(system, messages, tools).also { clock += 25 * 60_000L }
        }
        val events = mutableListOf<RunEvent>()
        val end = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", clock = { clock },
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } }).run("把设置里的广告都关了")
        assertTrue("$end", end is TaskState.Succeeded)
        assertTrue(events.any { it is RunEvent.State && it.name == "hard_limit" })
        // 三步(75 分钟)后收尾,只剩 end_not_done
        assertEquals(4, fake.requests.size)
        assertTrue(fake.offeredTools.last().all { it == "end_not_done" })
        assertEquals(60 * 60_000L, AgentLoop.hardLimitMs(null))
        assertEquals(60 * 60_000L, AgentLoop.hardLimitMs(Tier.Long))
        assertEquals(120 * 60_000L, AgentLoop.hardLimitMs(Tier.Ultra))
    }

    @Test fun readTasksHaveNoStopsAndSkipSkillConfirmPoints() {
        // 铺量 #26:查存储读全后去问要不要清理
        val read = TaskSpec(IntentGate.Intent.Read, "看手机存储", confirmFirst = listOf("卸载哪些 App"))
        assertTrue(TaskSpecWriter.noStopsForReading(read).confirmFirst.isEmpty())
        assertTrue(read.copy(confirmFirst = emptyList()).merge(listOf("清理哪些"), listOf("读到总量")).confirmFirst.isEmpty())
        val act = TaskSpec(IntentGate.Intent.Act, "清理存储", confirmFirst = listOf("卸载哪些 App"))
        assertEquals(act, TaskSpecWriter.noStopsForReading(act))
        assertEquals(listOf("卸载哪些 App", "清理哪些"), act.merge(listOf("清理哪些"), emptyList()).confirmFirst)
    }

    @Test fun alarmAndEventSpecsDoNotPlanTappingThroughTheApp() {
        // eval069 w8d alarm-once-test / slim S3:快模型写「必须使用手机自带的时钟 App」「打开时钟 → 点添加」,主模型一格格拨 31 步
        val task = "在手机自带的时钟里新建一个 8:05 的闹钟,只响一次,闹钟名称写「乙」"
        val spec = TaskSpec(
            IntentGate.Intent.Act, "设 8:05 闹钟",
            doneCriteria = listOf("打开时钟应用查看闹钟列表", "存在一个时间为 08:05 的闹钟", "该闹钟的名称显示为「乙」"),
            constraints = listOf("使用手机自带的时钟 App", "时间：08:05"),
            plan = listOf("打开手机自带的时钟应用", "进入闹钟页面，点击添加新闹钟", "将时间调整为 08:05", "输入名称并保存"),
        )
        val d = TaskSpecWriter.directForAlarmsAndEvents(spec, task)
        assertEquals(listOf("时间：08:05"), d.constraints)
        assertEquals(listOf("存在一个时间为 08:05 的闹钟", "该闹钟的名称显示为「乙」"), d.doneCriteria)
        assertTrue(d.plan.joinToString(), d.plan.first().contains("设闹钟功能") && d.plan.none { "点击添加" in it })
        // 已经是直达规划的不动;只读、不是新建的不动
        val clean = spec.copy(doneCriteria = listOf("存在 08:05 的闹钟"), constraints = listOf("时间：08:05"), plan = listOf("一步设好"))
        assertEquals(clean, TaskSpecWriter.directForAlarmsAndEvents(clean, task))
        val read = spec.copy(intent = IntentGate.Intent.Read)
        assertEquals(read, TaskSpecWriter.directForAlarmsAndEvents(read, "在日历里看看下周三有什么"))
        assertEquals(spec, TaskSpecWriter.directForAlarmsAndEvents(spec, "打开时钟看看几点"))
    }

    @Test fun newAgendaItemIsPlannedWithPlanAddNotThePhoneCalendar() {
        // 问题清单第 6 条:单说「日程」是闲晃自己的日程页,规划不改写成「打开日历预填好的新日程页」
        val task = "帮我新建一个日程:后天上午11点去银行办卡"
        val spec = TaskSpec(
            IntentGate.Intent.Act, "新建日程",
            doneCriteria = listOf("日历里存在后天 11:00 去银行办卡的日程"),
            constraints = listOf("使用手机自带的日历 App", "时间：后天 11:00"),
            plan = listOf("打开手机日历应用", "点击新建日程", "填写标题和时间并保存"),
        )
        val d = TaskSpecWriter.directForAlarmsAndEvents(spec, task)
        assertEquals(listOf("用 plan_add 记到闲晃的日程页", "按返回结果告诉你记好了什么"), d.plan)
        assertEquals(listOf("时间：后天 11:00"), d.constraints)
        assertEquals(listOf("闲晃的日程页里记下了这一条,时间无误"), d.doneCriteria)
        assertTrue(d.plan.none { "日历" in it })
        // 「记一下」也算新建;规划里写 phone_add_calendar_event 的也换掉
        val note = spec.copy(plan = listOf("用 phone_add_calendar_event 写进手机日历", "核对后保存"), constraints = emptyList(), doneCriteria = listOf("时间无误"))
        val n = TaskSpecWriter.directForAlarmsAndEvents(note, "帮我记一下明天的日程：3 点开会")
        assertEquals(listOf("用 plan_add 记到闲晃的日程页", "按返回结果告诉你记好了什么"), n.plan)
        assertEquals(listOf("时间无误"), n.doneCriteria)
        // 已经是 plan_add 规划的不动
        val clean = TaskSpec(IntentGate.Intent.Act, "记日程", doneCriteria = listOf("记下了"), plan = listOf("用 plan_add 记到日程页"))
        assertEquals(clean, TaskSpecWriter.directForAlarmsAndEvents(clean, task))
        // 明说手机日历的:行为不变,仍是预填的新日程页
        val phone = TaskSpecWriter.directForAlarmsAndEvents(spec, "在手机日历里新建一个明天3点的会")
        assertEquals("打开日历预填好的新日程页,核对后保存", phone.plan.first())
        assertEquals("打开日历预填好的新日程页,核对后保存", TaskSpecWriter.directForAlarmsAndEvents(spec, "帮我新建一个系统日程:周五开会").plan.first())
    }

    @Test fun namedPhoneAppIsNotDiscussion() {
        // eval068 calc-sub-train:「用手机自带的计算器算」被判成 discuss,主模型心算
        val discuss = TaskSpec(IntentGate.Intent.Discuss, "算 10000 减 3847")
        assertEquals(IntentGate.Intent.Read, TaskSpecWriter.namedToolIsRead(discuss, "用手机自带的计算器算一下 10000 减 3847").intent)
        assertEquals(IntentGate.Intent.Read, TaskSpecWriter.namedToolIsRead(discuss, "在日历里看看下周三有什么").intent)
        assertEquals(IntentGate.Intent.Discuss, TaskSpecWriter.namedToolIsRead(discuss, "10000 减 3847 等于多少").intent)
        val act = discuss.copy(intent = IntentGate.Intent.Act)
        assertEquals(act, TaskSpecWriter.namedToolIsRead(act, "用计算器算"))
    }

    @Test fun quickWriteTaskShowsTheWriteBudget() {
        // 铺量 #25:改设置的 quick 任务卡片写着 8 步,实际按 16 步算
        val act = TaskSpec(IntentGate.Intent.Act, "把字体调大", tier = Tier.Quick)
        assertTrue(act.render(), "about ${TierBudget.WRITE_QUICK_STEPS} planned steps / ${TierBudget.WRITE_QUICK_MINUTES} min" in act.render())
        assertEquals(16, TierBudget.WRITE_QUICK_STEPS)
        val read = act.copy(intent = IntentGate.Intent.Read)
        assertTrue(read.render(), "about ${Tier.Quick.steps} planned steps" in read.render())
    }

    @Test fun slowSpecWriterTimesOutWithoutAskingTheFallback() = runTest {
        // 铺量 #35/#41:上游卡住时开头辅助调用各等 8 秒、再串行换模型
        val slow = object : ai.xianhuang.agent.core.model.ChatModel by FakeModel() {
            override suspend fun complete(system: String, messages: List<ai.xianhuang.agent.core.model.Message>, tools: List<ai.xianhuang.agent.core.model.ToolSpec>): ModelReply {
                kotlinx.coroutines.delay(60_000); error("unreachable")
            }
        }
        val fallback = FakeModel(answerReply("""{"intent":"read","goal":"x"}"""))
        val w = TaskSpecWriter(slow, fallback)
        assertNull(w.write("查一下电量", emptyList(), null, "now"))
        assertTrue(w.lastTimedOut)
        assertTrue(fallback.requests.isEmpty())
        assertEquals(4_000L, TaskSpecWriter.OPENING_TIMEOUT_MS)
        // 出错(不是超时)照旧换下一个模型
        val w2 = TaskSpecWriter(FakeModel(IllegalStateException("down")), FakeModel(answerReply("""{"intent":"read","goal":"x"}""")))
        assertEquals(IntentGate.Intent.Read, w2.write("查一下电量", emptyList(), null, "now")!!.intent)
        assertTrue(!w2.lastTimedOut)
    }

    /** XH2-001:定任务时带上记忆块,打车默认 App 由用户说过的偏好定;「去接孩子」没说怎么去不是导航。 */
    @Test fun specWriterSeesMemory() = runTest {
        val judge = FakeModel(answerReply("""{"intent":"act","goal":"打车去学校接豆豆","app_hint":"滴滴"}"""))
        TaskSpecWriter(judge).write("我现在要去接豆豆放学", emptyList(), null, "now", memory = "Standing requests the user approved:\n1. 用户打车默认用滴滴")
        val sent = judge.requests.single().joinToString("\n") { m -> m.parts.filterIsInstance<ai.xianhuang.agent.core.model.Part.Text>().joinToString { it.text } }
        assertTrue(sent, "<memory>" in sent && "打车默认用滴滴" in sent)
        val role = ai.xianhuang.agent.core.prompt.Prompts.role("task_spec")
        assertTrue("is not driving navigation" in role)
        assertTrue("Never list several apps in app_hint" in role)
    }
}
