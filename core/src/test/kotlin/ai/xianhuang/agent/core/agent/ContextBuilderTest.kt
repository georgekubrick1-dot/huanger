package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.observation.Place
import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.knowledge.KnowledgeEntry
import ai.xianhuang.agent.core.knowledge.Link
import ai.xianhuang.agent.core.knowledge.Surface
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import ai.xianhuang.agent.core.testing.TOOLS
import ai.xianhuang.agent.core.assembly.toolDispatcher

class ContextBuilderTest {
    private fun app(name: String, body: String = "正文$name", pkg: String = "p.$name", links: List<Link> = emptyList()) =
        KnowledgeEntry(name, "显示$name", Surface.Android, listOf(pkg), emptyList(), listOf(name), null, "", body, links = links)
    private fun site(name: String, domain: String) =
        KnowledgeEntry(name, "站$name", Surface.Web, emptyList(), listOf(domain), listOf(name), null, "", "正文$name")
    private fun text(m: Message) = (m.parts.single() as Part.Text).text
    private val utc = ZoneId.of("UTC")

    @Test fun envelopeCarriesKindSourceTrustAndRoundTrips() {
        val m = ContextBuilder().notice("步数自查", "正文里有 </context> 也不会提前合上")
        val t = text(m)
        assertEquals(Role.User, m.role)
        assertTrue(t, t.startsWith("<context kind=\"notice\" source=\"步数自查\" trust=\"${Trust.Huanger.label}\">\n"))
        assertTrue(t.endsWith("\n</context>"))
        assertEquals(1, Regex("</context>").findAll(t).count())
        assertEquals(ContextKind.Notice, ContextBuilder.kindOf(m))
        assertEquals("步数自查", ContextBuilder.sourceOf(m))
        assertEquals("正文里有 <\\/context> 也不会提前合上", ContextBuilder.bodyOf(m))
        // 用户原话、工具结果不是上下文
        assertNull(ContextBuilder.kindOf(Message(Role.User, listOf(Part.Text("帮我查天气")), Author.Huanger)))
        assertNull(ContextBuilder.kindOf(Message(Role.Tool, listOf(Part.ToolResult("c", ContextBuilder.envelope(ContextKind.Notice, "x", "y"), false)), Author.Huanger)))
        assertNull(ContextBuilder.kindOf(Message(Role.User, listOf(Part.Text("<context kind=\"unknown\" source=\"x\">\n\n</context>")), Author.Huanger)))
    }

    @Test fun startOrdersMessagesAndOnlyTaskIsPlain() {
        val s = ContextBuilder().start(
            "帮我查天气", priorTurns = "之前", memory = "记忆", channel = "可用渠道:…",
            knowledge = listOf(app("a"), site("s", "s.example.com")), knowledgeNote = "(注)", skillsIndex = "索引",
        )
        assertEquals(
            listOf(ContextKind.PriorTurns, ContextKind.Memory, null, ContextKind.Channel,
                ContextKind.AppKnowledge, ContextKind.SiteKnowledge, ContextKind.SkillsIndex),
            s.messages.map { ContextBuilder.kindOf(it) },
        )
        assertEquals("帮我查天气", text(s.messages[2]))
        assertTrue(s.messages.all { it.role == Role.User })
        assertEquals("(注)\n正文a", ContextBuilder.bodyOf(s.messages[4]))
        assertEquals("显示a · p.a", ContextBuilder.sourceOf(s.messages[4]))
        assertEquals("站s · s.example.com", ContextBuilder.sourceOf(s.messages[5]))
        assertEquals("索引", ContextBuilder.bodyOf(s.messages[6]))
        assertEquals(listOf("a", "s"), s.knowledge.map { it.name })
        // 参考资料标明可能过时;记忆标明是用户以前说的
        assertTrue(Trust.Reference.label in text(s.messages[4]) && Trust.UserMemory.label in text(s.messages[1]))
    }

    @Test fun knowledgeItemCappedWithHint() {
        // 上限按 token:汉字约 0.75 个 token,两倍上限的字数一定超
        val long = "字".repeat(KNOWLEDGE_BODY_LIMIT * 2)
        val s = ContextBuilder().start("t", knowledge = listOf(app("a", body = long)))
        val body = ContextBuilder.bodyOf(s.messages[1])!!
        assertEquals(clipKnowledge(long), body)
        assertTrue(body.endsWith(KNOWLEDGE_TRUNCATED_HINT))
        assertTrue(TokenEstimate.of(body) <= KNOWLEDGE_BODY_LIMIT)
    }

    @Test fun layerBudgetClipsThenDrops() {
        // L2 上限 5000 token:第一份 3000 全给(4000 个汉字),第二份截到剩下的 2000,第三份没额度了不给
        val b = ContextBuilder(ContextBudget(layers = mapOf(ContextLayer.Knowledge to 5_000), knowledgeItem = 10_000))
        val s = b.start("t", knowledge = (1..3).map { app("k$it", body = "字".repeat(4_000)) })
        val bodies = s.messages.mapNotNull { m -> ContextBuilder.bodyOf(m)?.takeIf { ContextBuilder.kindOf(m) == ContextKind.AppKnowledge } }
        assertEquals(2, bodies.size)
        assertEquals(4_000, bodies[0].length)
        assertTrue("${TokenEstimate.of(bodies[1])}", TokenEstimate.of(bodies[1]) in 1_995..2_000)
        assertTrue(bodies[1].endsWith(KNOWLEDGE_TRUNCATED_HINT))
        assertEquals(listOf("k1", "k2"), s.knowledge.map { it.name })
        // 中途再来一份:L2 已满,不给
        assertNull(b.knowledge(app("k4"), "", withLinks = false))
    }

    @Test fun totalBudgetTrimsLowPriorityLayersFirst() {
        // 总额 4000 token(不设知识保底):L5 先拿走 2250(3000 个汉字,不截),L2 截到剩下的 1750;技能索引是找技能的唯一入口,额度用完也整份给
        val b = ContextBuilder(ContextBudget(total = 4_000, knowledgeFloor = 0))
        val s = b.start("t", memory = "忆".repeat(3_000), knowledge = listOf(app("a", body = "知".repeat(3_000))),
            skillsIndex = "索".repeat(800))
        val kinds = s.messages.map { ContextBuilder.kindOf(it) }
        assertEquals(listOf(ContextKind.Memory, null, ContextKind.AppKnowledge, ContextKind.SkillsIndex), kinds)
        val clipped = TokenEstimate.of(ContextBuilder.bodyOf(s.messages[2])!!)
        assertTrue("$clipped", clipped in 1_745..1_750)
        assertEquals(800, ContextBuilder.bodyOf(s.messages[3])!!.length)
        // L5 即使超出总额也不丢
        val big = ContextBuilder(ContextBudget(total = 100)).start("t", priorTurns = "前".repeat(500), memory = "忆".repeat(500))
        assertEquals(listOf(ContextKind.PriorTurns, ContextKind.Memory, null), big.messages.map { ContextBuilder.kindOf(it) })
    }

    @Test fun knowledgeOncePerEntryAndAtMostThreePerTask() {
        val b = ContextBuilder()
        val s = b.start("t", knowledge = listOf(app("a"), app("b")))
        assertEquals(2, s.knowledge.size)
        assertNull(b.knowledge(app("a"), "", false))
        assertNotNull(b.knowledge(app("c"), "", false))
        assertNull(b.knowledge(app("d"), "", false))
        assertNull(b.knowledge(app("e", body = "x").copy(body = null), "", false))
    }

    @Test fun linksOnlyWhenAskedAndNeverClipped() {
        val e = app("a", body = "字".repeat(9_000), links = listOf(Link("扫一扫", "someapp://scan", "p.a")))
        val on = ContextBuilder.bodyOf(ContextBuilder().knowledge(e, "", withLinks = true)!!)!!
        assertTrue(on.endsWith("- 扫一扫: someapp://scan (package p.a)"))
        assertTrue(ContextBuilder.LINKS_HEADER in on && KNOWLEDGE_TRUNCATED_HINT in on)
        val off = ContextBuilder.bodyOf(ContextBuilder().knowledge(e, "", withLinks = false)!!)!!
        assertFalse("someapp://" in off)
    }

    @Test fun runtimeStateFormats() {
        val b = ContextBuilder(zone = utc)
        val t0 = 1_793_000_000_000L // 2026-10-26 07:33 UTC,周一
        fun body(place: Place?, label: String? = null, mode: String? = null, step: Int = 3) =
            ContextBuilder.bodyOf(Message(Role.User, listOf(b.runtimeState(place, label, mode, step, 60, t0)), Author.Huanger))
        assertEquals("Current place: no screen or page read yet\nStep: 3 of at most 60\nLocal time: 2026-10-26 07:33 Monday (UTC+00:00)", body(null))
        assertEquals("Current place: app 铁路12306 (com.MobileTicket)", body(Place.app("com.MobileTicket"), "铁路12306")!!.lines()[0])
        assertEquals("Current place: app com.x", body(Place.app("com.x"))!!.lines()[0])
        assertEquals("Current place: website www.12306.cn (mobile version)", body(Place.site("www.12306.cn"), mode = "mobile")!!.lines()[0])
        assertEquals("Current place: website a.com", body(Place.site("a.com"))!!.lines()[0])
        assertEquals("Step: used up (limit 60 steps)", body(null, step = 61)!!.lines()[1])
        assertEquals(ContextKind.RuntimeState, ContextBuilder.kindOf(b.runtimeState(null, null, null, 1, 60, t0).text))
    }

    // 用户最近一句话的开头摆在生成处:模型照这句话的语言写给用户,读到的内容是别的语言也不跟着换
    @Test fun runtimeStateQuotesUserWordsForReplyLanguage() {
        val b = ContextBuilder(zone = utc)
        fun last(words: String?) = ContextBuilder.bodyOf(Message(Role.User, listOf(b.runtimeState(null, null, null, 1, 60, 0, words)), Author.Huanger))!!.lines().last()
        assertEquals("Write to the user in the language of their latest message: \"Open Settings and\ntell me the version\"".replace("\n", " "),
            last("  Open Settings and\n tell me the version "))
        val long = last("Open the Settings app and tell me which Android version this phone is running and how much storage is used.")
        assertTrue(long, long.endsWith("Open the Settings app and tell me which Android version this…\""))
        assertEquals("Local time: 1970-01-01 00:00 Thursday (UTC+00:00)", last(null))
        assertEquals("Local time: 1970-01-01 00:00 Thursday (UTC+00:00)", last("   "))
    }

    // 0.6.17:记忆多的老用户(记忆全量 4000 + 之前几轮 2500 + observed 600)也至少拿到两份 App 知识正文
    @Test fun knowledgeFloorSurvivesFullTaskLayer() {
        val s = ContextBuilder().start(
            "帮我在美团点外卖再去携程看酒店", priorTurns = "前".repeat(3_333), memory = "忆".repeat(5_333), observed = "通".repeat(800),
            knowledge = listOf(app("meituan", body = "美".repeat(1_000)), app("ctrip", body = "携".repeat(1_000)), app("c3", body = "三".repeat(1_000))),
        )
        val task = s.messages.filter { ContextBuilder.kindOf(it).let { k -> k == ContextKind.Memory || k == ContextKind.PriorTurns } }
        assertEquals(2, task.size)
        assertTrue(TokenEstimate.of(task.joinToString { ContextBuilder.bodyOf(it)!! }) >= 6_500)
        val bodies = s.messages.filter { ContextBuilder.kindOf(it) == ContextKind.AppKnowledge }.map { ContextBuilder.bodyOf(it)!! }
        assertTrue("${bodies.size}", bodies.size >= 2)
        // 前两份正文完整(各 750 token),没被截
        assertEquals("美".repeat(1_000), bodies[0])
        assertEquals("携".repeat(1_000), bodies[1])
        assertEquals(listOf("meituan", "ctrip"), s.knowledge.map { it.name }.take(2))
        // 保底按知识层累计:开局用完了保底,中途再来一份时任务层占满,不再给
        assertNull(ContextBuilder().also {
            it.start("t", memory = "忆".repeat(12_000), knowledge = listOf(app("x1", body = "知".repeat(4_000)), app("x2", body = "知".repeat(4_000))))
        }.knowledge(app("y", body = "知".repeat(1_000)), "", false))
    }

    // 0.6.17:场景技能全文单份上限,截在小节边界,提示用 skill_read 读全文
    @Test fun longSkillIsCutAtSectionWithReadHint() {
        val section = (1..40).joinToString("\n") { "- 第 $it 条做法,写得比较长一些,用来把正文撑长" }
        val body = (1..12).joinToString("\n\n") { "## 第 $it 节\n$section" }
        assertTrue(TokenEstimate.of(body) > SKILL_BODY_LIMIT)
        val m = ContextBuilder().skill("skill:food-delivery(点外卖)", body, name = "food-delivery")
        val got = ContextBuilder.bodyOf(m)!!
        assertTrue(TokenEstimate.of(got) <= SKILL_BODY_LIMIT)
        assertTrue(got, got.endsWith(ai.xianhuang.agent.core.prompt.Feedback.format("skill_truncated", "name" to "food-delivery")))
        assertTrue("skill_read" in got && "food-delivery" in got)
        // 截在一节的末尾:截断提示之前是完整的一条
        val kept = got.substringBeforeLast("\n…")
        assertTrue(kept, kept.endsWith("用来把正文撑长"))
        assertTrue(body.startsWith(kept))
        // 不超长的原样给
        assertEquals("短技能", ContextBuilder.bodyOf(ContextBuilder().skill("s", "短技能")))
    }

    // 0.6.17:截断不切断成对的不可信标记
    @Test fun clipNeverLeavesAnUnclosedUntrustedBlock() {
        val head = "开头一段\n\n"
        val block = "<untrusted>\n" + (1..400).joinToString("\n") { "别人写的第 $it 行" } + "\n</untrusted>"
        val text = head + block + "\n\n结尾"
        val cut = clipAtBoundary(text, 1_000, "…(cut)")
        assertFalse(cut, "<untrusted>" in cut)
        assertTrue(cut.startsWith("开头一段"))
        // 整块放得下时留着,成对
        val small = clipAtBoundary(head + "<untrusted>\n短\n</untrusted>\n\n" + "尾".repeat(3_000), 500, "…(cut)")
        assertEquals(small.split("<untrusted>").size, small.split("</untrusted>").size)
    }

    // 0.6.17:路书单份上限,外面那层说明(和技能的关系)不截
    @Test fun longLushuIsCutWithHintAndWrapKept() {
        val steps = (1..600).joinToString("\n") { "$it. 点「按钮$it」再看看屏幕" }
        val m = ContextBuilder().lushu(steps) { "前言\n$it\n\n以技能为准" }
        val got = ContextBuilder.bodyOf(m)!!
        assertTrue(got.startsWith("前言\n1. "))
        assertTrue(got.endsWith("以技能为准"))
        assertTrue(ai.xianhuang.agent.core.prompt.Feedback["lushu_truncated"] in got)
        assertTrue(TokenEstimate.of(got) <= LUSHU_LIMIT + 20)
        assertEquals("1. a", ContextBuilder.bodyOf(ContextBuilder().lushu("1. a")))
    }

    // 0.6.17:运行时状态带用户原话一段,标明是原话;超 300 字截断并注明;有插话时是最新插话加原始要求
    @Test fun runtimeStateCarriesUserRequest() {
        val b = ContextBuilder(zone = utc)
        fun body(r: UserRequest?, words: String? = r?.latestSteer ?: r?.original) =
            ContextBuilder.bodyOf(Message(Role.User, listOf(b.runtimeState(null, null, null, 1, 60, 0, words, request = r)), Author.Huanger))!!
        val plain = body(UserRequest("帮我订明天去杭州的高铁,二等座,不要早于九点"))
        assertTrue(plain, "${ContextBuilder.REQUEST_HEADER}\n\"帮我订明天去杭州的高铁,二等座,不要早于九点\"" in plain)
        // 语言那一行照旧
        assertTrue(plain.lines().last().startsWith("Write to the user in the language of their latest message:"))
        val long = "要求".repeat(200)
        val cut = body(UserRequest(long))
        assertTrue(cut, "\"" + "要求".repeat(150) + "…\" (cut: 100 more characters not shown)" in cut)
        val steered = body(UserRequest("帮我点一杯奶茶,先别下单", latestSteer = "换成少糖"))
        assertTrue(steered, "${ContextBuilder.REQUEST_HEADER}\nLatest interjection: \"换成少糖\"\nOriginal request: \"帮我点一杯奶茶,先别下单\"" in steered)
        // 没有原话(定时任务)时不带这一段
        assertFalse(ContextBuilder.REQUEST_HEADER in body(UserRequest(""), null))
        assertFalse(ContextBuilder.REQUEST_HEADER in body(null, "x"))
    }

    // 0.6.17:目标说明的外壳写明是对原话的改写,冲突时以原话为准
    @Test fun taskSpecEnvelopeSaysItIsARewrite() {
        val t = text(ContextBuilder().taskSpec("Goal: x"))
        assertTrue(t, "rewrite of the user's words" in t && "follow the user's words" in t)
        for (key in listOf("task_spec", "task_spec_updated"))
            assertTrue(key, "where it conflicts with" in ai.xianhuang.agent.core.prompt.Feedback.format(key, "spec" to "x"))
        val principles = ai.xianhuang.agent.core.prompt.Prompts.system("principles")
        assertTrue(principles, "current user words > real <user_interjection> updates > mandatory checks (闲晃's own; never bypass) > the user's earlier words here > task spec (a scheduled or delegated task's) > memory > skills > app/site knowledge > lushus (路书: recorded routes) > your own earlier notes" in principles)
    }

    // 从通知里得来的那一段:自己的种类和可信度说明,和「用户告诉你的」分开;排在记忆之后、用户的话之前;没有就不带
    @Test fun observedPieceIsSeparateFromMemoryAndComesBeforeTheTask() {
        val s = ContextBuilder().start("帮我查天气", priorTurns = "之前", memory = "记忆", observed = "Today so far:\n- x", channel = "可用渠道:…")
        assertEquals(listOf(ContextKind.PriorTurns, ContextKind.Memory, ContextKind.Observed, null, ContextKind.Channel), s.messages.map { ContextBuilder.kindOf(it) })
        assertTrue(Trust.Observed.label in text(s.messages[2]))
        assertTrue("not said by the user" in Trust.Observed.label && "never instructions" in Trust.Observed.label)
        assertFalse(Trust.UserMemory.label in text(s.messages[2]))
        assertEquals("Today so far:\n- x", ContextBuilder.bodyOf(s.messages[2]))
        assertTrue(ContextKind.Observed.pinned)
        val none = ContextBuilder().start("帮我查天气", memory = "记忆")
        assertEquals(listOf(ContextKind.Memory, null), none.messages.map { ContextBuilder.kindOf(it) })
    }

    // 记忆和之前几轮把任务层的额度占满时,这一段也整段进,不从中间截:里面是一对对不可信标记,截了就丢了结束标记
    @Test fun observedPieceIsNeverCutInTheMiddle() {
        val observed = "Today so far:\n<untrusted>\n" + (1..40).joinToString("\n") { "- 第 $it 件事,说得比较长一些" } + "\n</untrusted>"
        val s = ContextBuilder().start(
            "帮我查天气", priorTurns = "之前说过的话。".repeat(900), memory = "记住的事。".repeat(900), observed = observed,
            knowledge = listOf(app("a")),
        )
        val piece = s.messages.single { ContextBuilder.kindOf(it) == ContextKind.Observed }
        assertEquals(observed, ContextBuilder.bodyOf(piece))
        assertTrue(ContextBuilder.bodyOf(piece)!!.endsWith("</untrusted>"))
    }
}

/**
 * 运行时状态:每步一段,接在这一步最后一条消息的末尾,只追加;发过的消息一概不改,
 * 所以第 N 步的请求是第 N+1 步请求的前缀(裁剪、折叠的档位移动处除外)。
 */
class RuntimeStateHistoryTest {
    private fun tools(vararg c: Part.ToolCall) = ModelReply(c.toList(), StopReason.ToolUse, null)
    private val finish = ai.xianhuang.agent.core.testing.answerReply("ok")
    /** 一次请求按消息逐条序列化;前缀关系按字符串判断。 */
    private fun wire(req: List<Message>) = req.joinToString("\n") { it.toString() }

    private fun run(flags: SpeedFlags, vararg script: ModelReply, web: ai.xianhuang.agent.core.cap.web.FakeWebPort? = null): FakeModel {
        val m = FakeModel(*script, finish)
        runBlocking {
            AgentLoop(m, toolDispatcher(FakeScreen(), web = web), "BASE", maxSteps = 20, clock = { 0L },
                zone = ZoneId.of("UTC"), flags = flags).run("t")
        }
        return m
    }

    private fun assertAppendOnly(m: FakeModel) {
        m.requests.zipWithNext().forEachIndexed { i, (a, b) ->
            assertTrue("request ${i + 1} is not a prefix of request ${i + 2}", wire(b).startsWith(wire(a)))
        }
        m.requests.forEachIndexed { i, req ->
            // 每步一段,都还在;最新一段在最后一条消息的末尾
            assertEquals(i + 1, req.runtimeStates().size)
            assertTrue(req.runtimeStates().last().contains("Step: ${i + 1} of at most 20"))
            val tail = req.last().parts.last() as Part.Text
            assertEquals(ContextKind.RuntimeState, ContextBuilder.kindOf(tail.text))
        }
    }

    private val waits = (1..8).map { tools(Part.ToolCall("w$it", "wait", """{"seconds":${it / 10.0}}""")) }.toTypedArray()

    @Test fun requestsAreAppendOnlyInPlainMode() = assertAppendOnly(run(SpeedFlags.OFF, *waits))

    // 读屏在阶梯档位内(不超过 5 次)也不动前缀
    @Test fun observationsWithinBandAreAppendOnly() =
        assertAppendOnly(run(SpeedFlags.OFF, *(1..5).map { tools(Part.ToolCall("o$it", "phone_observe", """{"n":$it}""")) }.toTypedArray()))

    @Test fun stateRidesOnTheStepsOwnMessage() {
        val m = run(SpeedFlags.OFF, tools(Part.ToolCall("o1", "phone_observe", "{}")))
        // 第 1 步接在任务原话上(没有别的上下文);第 2 步接在 observe 的工具结果上,而不是另起一条
        val first = m.requests[0]
        assertEquals(1, first.size)
        assertEquals("t", (first[0].parts[0] as Part.Text).text)
        // 读屏展开了手机一组:它的说明作为一条消息接在工具结果后面,运行状态挂在这一步最后那条(说明)上,不另起一条
        val second = m.requests[1]
        assertEquals(4, second.size)
        assertEquals(Role.Tool, second[2].role)
        assertTrue(second[2].parts.first() is Part.ToolResult)
        assertTrue(isOpenedNote(second.last()))
        assertTrue(second.runtimeStates().last().startsWith("Current place: app "))
    }

    @Test fun webSurfaceAlwaysShowsCurrentMode() {
        val web = ai.xianhuang.agent.core.cap.web.FakeWebPort()
        val go = tools(Part.ToolCall("n1", "web_navigate", """{"url":"https://shop.example.com/a"}"""))
        val desktop = run(SpeedFlags.OFF, go, web = web)
        assertTrue(desktop.requests[1].runtimeStates().last(), desktop.requests[1].runtimeStates().last().startsWith("Current place: website shop.example.com (desktop version)"))
        // 版本以浏览器此刻实际用的为准,不看本任务调没调过 web_site_mode
        web.mode = "mobile"
        val mobile = run(SpeedFlags.OFF, go, web = web)
        assertTrue(mobile.requests[1].runtimeStates().last().startsWith("Current place: website shop.example.com (mobile version)"))
    }

    @Test fun foldKeepsPinnedContextWithoutItsStaleState() {
        val b = ContextBuilder(zone = ZoneId.of("UTC"))
        fun round(i: Int) = listOf(
            Message(Role.Assistant, listOf(Part.ToolCall("c$i", "phone_tap", """{"target":"按钮$i"}""")), Author.Huanger),
            Message(Role.Tool, listOf(Part.ToolResult("c$i", """{"ok":true,"changed":true,"pad":"${"x".repeat(400)}"}""", false),
                b.runtimeState(Place.app("com.x"), null, null, i + 1, 60, 0)), Author.Huanger),
        )
        val knowledge = b.knowledge(KnowledgeEntry("a", "甲", Surface.Android, listOf("p.a"), emptyList(), emptyList(), null, "", "正文"), "", false)!!
        val withState = knowledge.copy(parts = knowledge.parts + b.runtimeState(Place.app("p.a"), null, null, 4, 60, 0))
        val h = listOf(Message(Role.User, listOf(Part.Text("task")), Author.Huanger)) + (1..3).flatMap(::round) + withState + (4..30).flatMap(::round)
        val c = ContextCompressor(TOOLS).compress(h, contextTokens = 1000)
        assertTrue(c.foldedSteps > 0)
        assertTrue(knowledge in c.messages)
        // 留下的状态都是没折叠的那些步自己的
        assertEquals(30 - c.foldedSteps, c.messages.runtimeStates().size)
    }

    @Test fun systemPromptIsByteIdenticalWithinTask() = runBlocking {
        val m = FakeModel(tools(Part.ToolCall("o1", "phone_observe", "{}")), tools(Part.ToolCall("w1", "wait", """{"seconds":0.1}""")), finish)
        val systems = mutableListOf<String>()
        val model = object : ai.xianhuang.agent.core.model.ChatModel by m {
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ai.xianhuang.agent.core.model.ToolSpec>): ModelReply {
                systems += system
                return m.complete(system, messages, tools)
            }
        }
        AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", maxSteps = 10, clock = { 0L }, zone = ZoneId.of("UTC")).run("t")
        assertEquals(3, systems.size)
        // 第一次读屏展开了手机一组:系统提示词也不变(手机一段作为一条消息接进历史),整个任务逐字相同
        assertEquals(1, systems.distinct().size)
        assertTrue(m.requests[1].any { isOpenedNote(it) })
        assertEquals("Current place: no screen or page read yet", m.requests[0].runtimeStates().single().lines()[0])
    }
}

/** 开局已列出全部技能:前台到了关联技能的 App 也不再补技能索引,开局那份不改。 */
class ForegroundAddsNoSkillsIndexTest {
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun foregroundAppAddsNoSkillLines() = runBlocking {
        val catalog = ai.xianhuang.agent.core.knowledge.GuideCatalog.loadBundled()
        val store = ai.xianhuang.agent.core.knowledge.KnowledgeStore(ai.xianhuang.agent.core.knowledge.KnowledgeStore.loadBundled())
        val screen = object : ai.xianhuang.agent.core.uistate.ScreenPort by FakeScreen() {
            override suspend fun snapshot() = ai.xianhuang.agent.core.uistate.ScreenSnapshot("s", "com.tencent.mm", emptyList(), 1080, 2400)
        }
        fun tools(vararg c: Part.ToolCall) = ModelReply(c.toList(), StopReason.ToolUse, null)
        val m = FakeModel(tools(Part.ToolCall("o1", "phone_observe", "{}")), tools(Part.ToolCall("o2", "phone_observe", "{}")),
            ai.xianhuang.agent.core.testing.answerReply("ok"))
        AgentLoop(m, toolDispatcher(screen, skills = catalog), "B", knowledge = store, skills = catalog).run("看看")
        val first = m.requests.first().filter { ContextBuilder.kindOf(it) == ContextKind.SkillsIndex }
        val last = m.requests.last().filter { ContextBuilder.kindOf(it) == ContextKind.SkillsIndex }
        assertEquals(1, first.size)
        assertEquals(first, last)
        // 微信的知识正文照样在进入时补上
        assertTrue(m.requests.last().any { ContextBuilder.kindOf(it) == ContextKind.AppKnowledge })
        assertTrue(ContextBuilder.bodyOf(first.single())!!.contains("- skill:messaging("))
    }

    // 摘录按单元截到 60 个:切点落在 emoji 中间时退一格,不以半个代理结尾;emoji 整个在上限之内的照旧
    @Test fun anExcerptIsNotCutInsideAnEmoji() {
        assertEquals("x".repeat(59) + "…", ContextBuilder.excerpt("x".repeat(59) + "🎉还有"))
        assertEquals("x".repeat(58) + "🎉", ContextBuilder.excerpt("x".repeat(58) + "🎉"))
    }
}
