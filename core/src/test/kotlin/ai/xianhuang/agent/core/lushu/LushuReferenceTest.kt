package ai.xianhuang.agent.core.lushu

import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.ContextBuilder
import ai.xianhuang.agent.core.agent.ContextKind
import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.agent.SpeedFlags
import ai.xianhuang.agent.core.agent.plainText
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.knowledge.KnowledgeEntry
import ai.xianhuang.agent.core.knowledge.KnowledgeStore
import ai.xianhuang.agent.core.knowledge.Surface
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.replay.MemRoutes
import ai.xianhuang.agent.core.replay.Notes
import ai.xianhuang.agent.core.replay.RouteMatcher
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LushuReferenceTest {
    @Test fun mainLoopPassesOnlyItsActiveMemoryToTheReferencePicker() = runTest {
        val memory = ai.xianhuang.agent.core.memory.memStore().apply {
            add(ai.xianhuang.agent.core.memory.MemoryKind.fact, "我从北京出发，家在上海", emptyList(),
                ai.xianhuang.agent.core.memory.MemorySource("manual", atMs = 1)).getOrThrow()
        }
        val picker = FakeModel(text("""{"book":1,"slots":["北京","上海"]}"""))
        val route = LushuReference(picker, knowledge, books = { listOf(train.copy(task = "在携程订回家的火车票")) })
        AgentLoop(FakeModel(ai.xianhuang.agent.core.testing.answerReply("收到")), toolDispatcher(FakeScreen()), "B",
            memory = memory, knowledge = knowledge, lushu = route).run("在携程订回家的火车票")
        assertEquals(listOf("北京", "上海"), route.used!!.slots)
        assertTrue(picker.requests.single().single().plainText().contains("我从北京出发，家在上海"))
    }
    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
    private fun steps(vararg s: String) = JsonArray(s.map(::JsonPrimitive))

    private val train = ReferenceBook("b1", "在携程订{1}到{2}的火车票", 2, listOf("ctrip.android.view"),
        steps("打开携程", "点「火车票」", "在出发地输入 {1}", "在到达地输入 {2}", "点「查询」"), successRate = 0.9, contributors = 12)
    private val hotel = ReferenceBook("b2", "在携程订{1}的酒店", 1, listOf("ctrip.android.view"), steps("打开携程", "点「酒店」"), contributors = 3)
    private val memo = ReferenceBook("b3", "在备忘录里写{1}", 1, listOf("com.notes"), steps("打开备忘录", "点「新建」", "输入 {1}"), contributors = 2)
    private val goal = "在携程订北京到上海的火车票"

    private val ctrip = KnowledgeEntry("ctrip", "携程", Surface.Android, listOf("ctrip.android.view"), emptyList(), listOf("携程"), null, "", "正文")
    private val knowledge = KnowledgeStore(listOf(ctrip))

    @Test fun packagesComeFromKnowledge() {
        val r = LushuReference(FakeModel(), knowledge)
        assertEquals(listOf("ctrip.android.view"), r.packagesFor(goal))
        assertTrue(r.packagesFor("打开计算器").isEmpty())
    }

    @Test fun candidatesFilterByPackageAndSimilarity() {
        val r = LushuReference(FakeModel(), knowledge)
        val got = r.candidates(goal, listOf(memo, hotel, train), listOf("ctrip.android.view"))
        // 备忘录:App 不对、字面也不像,不进候选;火车票最像排第一
        assertEquals(listOf("b1", "b2"), got.map { it.id })
        // 没有推出 App 时只按字面相似度
        assertEquals(listOf("b1"), r.candidates(goal, listOf(memo, hotel, train), emptyList()).map { it.id })
    }

    @Test fun noCandidatesNoModelCall() = runTest {
        val m = FakeModel()
        val r = LushuReference(m, knowledge, books = { listOf(memo) })
        assertNull(r.prepare(goal))
        assertTrue(m.requests.isEmpty())
        assertNull(r.used)
    }

    @Test fun picksBookWithSlotsFromGoal() = runTest {
        val m = FakeModel(text("""好的 {"book": 1, "slots": ["北京", "上海"]}"""))
        var asked: List<String>? = null
        val r = LushuReference(m, knowledge, books = { asked = it; listOf(train, hotel) })
        val pick = r.prepare(goal)!!
        assertEquals(listOf("ctrip.android.view"), asked)
        assertEquals("b1", pick.book.id)
        assertEquals(listOf("北京", "上海"), pick.slots)
        assertEquals("在出发地输入 北京", pick.steps[2])
        assertEquals(1, m.requests.size)
        // 参数含义来自已脱敏的步骤,不从分享者旧值恢复。
        val sent = m.requests.single().flatMap { it.parts }.filterIsInstance<Part.Text>().single().text
        assertTrue(sent.contains(goal) && sent.contains("在携程订{1}到{2}的火车票"))
        assertEquals(pick, r.used)
    }

    @Test fun bindsOnlyAuthorizedMemoryAndCurrentRequestWins() = runTest {
        val home = train.copy(task = "在携程订回家的火车票", slots = 2)
        val request = "在携程订回家的火车票"
        val answer = """{"book":1,"slots":["北京","上海"]}"""
        val memory = listOf("我从北京出发,家在上海")
        assertNull(LushuReference.parse(answer, listOf(home), request))
        assertEquals(listOf("北京", "上海"), LushuReference.parse(answer, listOf(home), request, memory)!!.second)
        assertNull(LushuReference.parse(answer, listOf(home), request, listOf("家在广州")))
        assertNull(LushuReference.parse("""{"book":1,"slots":["北京","广州"]}""", listOf(train), goal,
            listOf("以前住广州")))
        val model = FakeModel(text(answer))
        val pick = LushuReference(model, knowledge, books = { listOf(home) }).prepare(request, authorizedMemory = memory)!!
        assertTrue(pick.missingSlots.isEmpty())
        assertTrue(pick.steps[3].contains("上海"))
        val sent = model.requests.single().flatMap { it.parts }.filterIsInstance<Part.Text>().single().text
        assertTrue(sent.contains(memory.single()))
        assertTrue(sent.contains("2 parameters"))
        assertTrue(sent.contains("在到达地输入 {2}"))
    }

    @Test fun missingParametersKeepTheMethodAndRequireAUserAnswer() = runTest {
        val home = train.copy(task = "在携程订回家的火车票", slots = 2)
        val pick = LushuReference(FakeModel(text("""{"book":1,"slots":["",""]}""")), knowledge,
            books = { listOf(home) }).prepare(home.task)!!
        assertEquals(listOf(1, 2), pick.missingSlots)
        assertEquals("在出发地输入 {1}", pick.steps[2])
        assertTrue(pick.text.contains("ask the user before the step that needs it"))
        assertTrue(pick.text.contains("A placeholder, a guessed value or the share author's old private values are never valid input"))
        assertFalse(pick.text.contains("北京"))
        val answered = LushuReference.parse("""{"book":1,"slots":["北京","上海"]}""", listOf(home),
            "在携程订回家的火车票,从北京到上海")!!
        assertEquals(listOf("北京", "上海"), answered.second)
    }

    @Test fun inventedSlotsAreRejected() = runTest {
        for (bad in listOf(
            """{"book": 1, "slots": ["北京", "广州"]}""", // 原话里没有
            """{"book": 1, "slots": ["北京市", "上海"]}""", // 改写了
            """{"book": 1, "slots": ["北京"]}""", // 个数不对
            """{"book": 1, "slots": ["北京", "北京"]}""", // 重复
            """{"book": 1, "slots": ["", "上海"]}""",
            """{"book": 9, "slots": []}""",
            """{"book": null}""",
            "不知道",
        )) {
            val r = LushuReference(FakeModel(text(bad)), knowledge, books = { listOf(train) })
            assertNull(bad, r.prepare(goal))
            assertNull(bad, r.used)
        }
        assertNull(LushuReference(FakeModel(RuntimeException("down")), knowledge, books = { listOf(train) }).prepare(goal))
        // 取路书出错:当没有
        assertNull(LushuReference(FakeModel(), knowledge, books = { error("offline") }).prepare(goal))
    }

    /** 自己分享过的路书和别人的一样经服务器下发,按路书参考;App 写成界面上的名字。 */
    @Test fun ownSharedBookIsReferencedLikeAnyOther() = runTest {
        val notes = KnowledgeEntry("notes", "备忘录", Surface.Android, listOf("com.notes"), emptyList(), listOf("备忘录"), null, "", "正文")
        val own = ReferenceBook("rb_mine", "在备忘录里写{1}", 1, listOf("com.notes"),
            JsonArray(Notes.route().steps.map { Json { encodeDefaults = true }.encodeToJsonElement(ai.xianhuang.agent.core.replay.RouteStep.serializer(), it) }), contributors = 1)
        val m = FakeModel(text("""{"book": 1, "slots": ["今天天气不错"]}"""))
        val r = LushuReference(m, KnowledgeStore(listOf(notes)), books = { listOf(own) }, appLabel = { if (it == "com.notes") "备忘录" else null })
        val pick = r.prepare("在备忘录里写今天天气不错")!!
        assertEquals("rb_mine", pick.book.id)
        assertEquals(listOf("Open 备忘录", "Tap 「新建」", "Type 「今天天气不错」"), pick.steps)
    }

    @Test fun referenceTextTellsModelToDecideFromScreen() {
        val pick = ReferencePick(train, listOf("北京", "上海"), LushuReference.describe(train, listOf("北京", "上海")))
        val t = pick.text
        assertTrue(t, t.contains("12 晃友"))
        assertTrue(t, t.contains("「在携程订北京到上海的火车票」"))
        assertTrue(t, t.contains("1. 打开携程\n2. 点「火车票」\n3. 在出发地输入 北京\n4. 在到达地输入 上海\n5. 点「查询」"))
        assertTrue(t, t.contains("decide every step from what you read on the current screen"))
        assertTrue(t, t.contains("do not tap blindly"))
        assertFalse(t, t.contains("{1}") || t.contains("{2}"))
        assertFalse(t, t.contains("earlier time you did this"))
    }

    @Test fun longBooksAreClipped() {
        val many = train.copy(steps = JsonArray((1..40).map { JsonPrimitive("第${it}步") }))
        val t = ReferencePick(many, listOf("北京", "上海"), LushuReference.describe(many, listOf("北京", "上海"))).text
        assertTrue(t.contains("30. 第30步"))
        assertFalse(t.contains("31. 第31步"))
        assertTrue(t.contains("10 more steps"))
    }

    @Test fun parsesServerBooks() {
        val body = Json.parseToJsonElement("""{"books":[
            {"id":"a","task":"在携程订{1}的酒店","slots":["city"],"packages":["ctrip.android.view"],"appVersions":{},"steps":["打开携程"],"contributors":4,"successRate":0.8,"status":"active"},
            {"id":"b","task":"t","slots":0,"packages":[],"steps":[],"status":"active"},
            {"id":"c","task":"t","slots":0,"packages":[],"steps":["x"],"status":"disabled"},
            {"task":"no id","steps":["x"]}
        ]}""") as JsonObject
        val got = ReferenceBook.parseAll(body)
        assertEquals(listOf("a"), got.map { it.id })
        assertEquals(1, got[0].slots)
        assertEquals(4, got[0].contributors)
        assertEquals(got[0], ReferenceBook.parse(ReferenceBook.toJson(got[0])))
    }

    @Test fun outcomeReportedOnceWithBookId() = runTest {
        val reports = mutableListOf<Triple<String, Boolean, Int>>()
        val r = LushuReference(FakeModel(text("""{"book": 1, "slots": ["北京", "上海"]}""")), knowledge, books = { listOf(train) },
            onReferenceOutcome = { id, _, ok, n -> reports += Triple(id, ok, n) })
        r.finish(true, 3)
        assertTrue("没用路书不报", reports.isEmpty())
        r.prepare(goal)
        r.finish(true, 5)
        r.finish(false, 6)
        assertEquals(listOf(Triple("b1", true, 5)), reports)
        // 回调出错不影响
        val failing = LushuReference(FakeModel(text("""{"book": 1, "slots": ["北京", "上海"]}""")), knowledge, books = { listOf(train) },
            onReferenceOutcome = { _, _, _, _ -> error("network") })
        failing.prepare(goal)
        failing.finish(true, 1)
    }

    /** 接进 AgentLoop:路书作为参考上下文给主模型,不调任何工具;界面上那一行写参考了几位晃友。 */
    @Test fun loopGivesReferenceInsteadOfExecuting() {
        val main = FakeModel(ai.xianhuang.agent.core.testing.answerReply("好了"))
        val picker = FakeModel(text("""{"book": 1, "slots": ["北京", "上海"]}"""))
        val reports = mutableListOf<Triple<String, Boolean, Int>>()
        val ref = LushuReference(picker, knowledge, books = { listOf(train) }, onReferenceOutcome = { id, _, ok, n -> reports += Triple(id, ok, n) })
        val screen = FakeScreen()
        val loop = AgentLoop(main, toolDispatcher(screen), "BASE", knowledge = knowledge, lushu = ref, recordRoutes = true)
        runBlocking {
            loop.run(goal)
            assertEquals("b1", loop.lushuUsed)
            loop.finishReference(true)
        }
        val first = main.requests.first()
        val books = first.filter { ContextBuilder.kindOf(it) == ContextKind.Lushu }.mapNotNull { ContextBuilder.bodyOf(it) }
        assertEquals(1, books.size)
        assertTrue(books.single().contains("在出发地输入 北京"))
        assertTrue("参考不是执行:屏幕上没有动作", screen.calls.isEmpty())
        assertEquals(listOf(Triple("b1", true, 1)), reports)
    }

    /** 回放(机械执行)默认关:给了路线匹配也不照着做,模型第一次就被问到。 */
    @Test fun replayIsOffByDefault() {
        assertFalse(SpeedFlags.OFF.replay)
        val main = FakeModel(ai.xianhuang.agent.core.testing.answerReply("好了"))
        val matcher = FakeModel(text("""{"route": 1, "slots": ["今天天气不错"]}"""))
        val screen = Notes.screen()
        runBlocking {
            AgentLoop(main, toolDispatcher(screen), "BASE", routes = RouteMatcher(matcher, MemRoutes(Notes.route()), null)).run("在备忘录里写今天天气不错")
        }
        assertTrue("回放关着不选路线", matcher.requests.isEmpty())
        assertEquals(1, main.requests.size)
    }

    /** 没推出 App 时不取路书;本机记下的路线不再单独参考(构造里已没有这一层)。 */
    @Test fun noPackagesNoFetch() = runTest {
        var fetched = 0
        val m = FakeModel()
        assertNull(LushuReference(m, null, books = { fetched++; listOf(memo) }).prepare("在备忘录里写今天天气不错"))
        assertEquals(0, fetched)
        assertTrue(m.requests.isEmpty())
    }

    /** 一本书多条路径:用步数最少的那条,回报带它的 pathId。 */
    @Test fun shortestPathIsUsedAndReported() = runTest {
        val body = Json.parseToJsonElement("""{"books":[{"id":"rb_1","task":"在携程订{1}到{2}的火车票","slots":2,"packages":["ctrip.android.view"],
            "contributors":4,"pioneer":"晃**",
            "paths":[{"id":"long","steps":[{"tool":"phone_tap","argsJson":"{}","target":{"role":"button","name":"火车票"}},"a","b","c"],"uses":9,"successRate":0.95},
                     {"id":"short","route":{"steps":[{"tool":"phone_tap","argsJson":"{}","target":{"role":"button","name":"火车票"},"before":{"packageName":"ctrip.android.view","texts":[]},"after":{"packageName":null,"texts":[]}},
                        {"tool":"phone_type_text","argsJson":"{\"text\":\"{1}\"}","target":null}]},"uses":1},
                     {"id":"count-only","steps":3}]}]}""") as JsonObject
        val b = ReferenceBook.parseAll(body).single()
        assertEquals("short", b.pathId)
        assertEquals(2, b.steps.size)
        assertEquals(listOf("long", "short"), b.paths.map { it.id })
        assertEquals("晃**", b.pioneer)
        assertEquals(b, ReferenceBook.parse(ReferenceBook.toJson(b)))
        assertEquals(listOf("Tap 「火车票」", "Type 「北京」"), LushuReference.describe(b, listOf("北京", "上海")))
        val reports = mutableListOf<Pair<String, String?>>()
        val r = LushuReference(FakeModel(text("""{"book": 1, "slots": ["北京", "上海"]}""")), knowledge, books = { listOf(b) },
            onReferenceOutcome = { id, path, _, _ -> reports += id to path })
        r.prepare(goal); r.finish(true, 3)
        assertEquals(listOf("rb_1" to "short"), reports)
        // 老路书:没有路径,步骤在书上,pathId 为 null
        assertNull(ReferenceBook.parseAll(Json.parseToJsonElement("""{"books":[{"id":"o","task":"t","steps":["x"]}]}""") as JsonObject).single().pathId)
    }

    /** 下发里待审核、候选、暂停、下线的不用。 */
    @Test fun nonLiveStatusesAreSkipped() {
        for (st in listOf("review", "candidate", "paused", "offline")) {
            assertNull(st, ReferenceBook.parse(Json.parseToJsonElement("""{"id":"x","task":"t","steps":["a"],"status":"$st"}""") as JsonObject))
        }
    }
}
