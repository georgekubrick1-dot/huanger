package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.knowledge.GuideCatalog
import ai.xianhuang.agent.core.memory.MemoryExtractor
import ai.xianhuang.agent.core.memory.MemoryKind
import ai.xianhuang.agent.core.memory.MemorySource
import ai.xianhuang.agent.settings.MemorySwitches
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ai.xianhuang.agent.core.assembly.knownTools

class RunLearningMemoryTest {
    private val catalog = GuideCatalog.loadBundled()
    private val extractJson = """{"ops":[{"op":"add","kind":"preference","content":"用户点外卖不要香菜","quote":"以后都不要香菜"}]}"""

    private fun aftermath(utterances: List<String>, saved: List<ai.xianhuang.agent.core.memory.Change> = emptyList()) = RunAftermath(
        "conv-1", "run-1", "点外卖", TaskState.Succeeded("ok"), utterances, saved, listOf("x"), emptySet(), knownTools(), events = { emptyList() },
    )

    @Test fun extractsFromUserWordsWithConversationSource() {
        val store = memoryStore()
        val model = TextModel(extractJson)
        val notes = runBlocking {
            RunLearning(MemorySwitches(), store, MapSkills(), catalog, MemoryExtractor(model), null, { "d" }).learn(aftermath(listOf("点外卖,以后都不要香菜")))
        }
        assertEquals(listOf("记住了:用户点外卖不要香菜"), notes.memoryNotes.map { n -> n.text(store.items.value.find { it.id == n.memoryId }) })
        assertEquals(listOf("x"), notes.usedMemory)
        assertEquals("conv-1", store.items.value.single().source.conversationId)
        assertEquals("Ui", store.items.value.single().source.channel)
        assertEquals("run-1", notes.runId)
    }

    @Test fun autoRememberOffSkipsExtractionButKeepsSavedNotes() {
        val store = memoryStore()
        val saved = store.add(MemoryKind.fact, "用户住在张江", emptyList(), MemorySource("user_said", "我住在张江", atMs = 1)).getOrThrow()
        val model = TextModel(extractJson)
        val notes = runBlocking {
            RunLearning(MemorySwitches(autoRemember = false), store, MapSkills(), catalog, MemoryExtractor(model), null, { "d" })
                .learn(aftermath(listOf("以后都不要香菜"), listOf(saved)))
        }
        assertTrue(model.requests.isEmpty())
        assertEquals(listOf("记住了:用户住在张江"), notes.memoryNotes.map { n -> n.text(store.items.value.find { it.id == n.memoryId }) })
    }

    @Test fun noUtterancesNoCall() {
        val model = TextModel(extractJson)
        runBlocking { RunLearning(MemorySwitches(), memoryStore(), MapSkills(), catalog, MemoryExtractor(model), null, { "d" }).learn(aftermath(emptyList())) }
        assertTrue(model.requests.isEmpty())
    }

    @Test fun noRunIdNoExtraction() {
        val model = TextModel(extractJson)
        runBlocking {
            RunLearning(MemorySwitches(), memoryStore(), MapSkills(), catalog, MemoryExtractor(model), null, { "d" })
                .learn(aftermath(listOf("以后都不要香菜")).copy(runId = null))
        }
        assertTrue(model.requests.isEmpty())
    }

    /** 没办成的任务里用户说过的偏好照样记(以前只从办成的里提取,长对话常常一条都没记)。 */
    @Test fun extractsFromFailedRuns() {
        val store = memoryStore()
        runBlocking {
            RunLearning(MemorySwitches(), store, MapSkills(), catalog, MemoryExtractor(TextModel(extractJson)), null, { "d" })
                .learn(aftermath(listOf("点外卖,以后都不要香菜")).copy(end = TaskState.Failed("额度用完", ai.xianhuang.agent.core.agent.FailKind.Environment)))
        }
        assertEquals("用户点外卖不要香菜", store.items.value.single().content)
    }

    /**
     * 用户停下的任务收尾时不做记忆抽取(#32:S19-b「触摸振动关掉」第 1 步被停,还记成了「用户偏好关闭触摸振动」)。
     * 模型不被调用、不写记忆;任务途中 memory_save 明确存下的照样列出提示。
     */
    @Test fun cancelledRunsDoNotCallMemoryExtract() {
        val store = memoryStore()
        val model = TextModel(extractJson)
        val notes = runBlocking {
            RunLearning(MemorySwitches(), store, MapSkills(), catalog, MemoryExtractor(model), null, { "d" })
                .learn(aftermath(listOf("触摸振动关掉")).copy(end = TaskState.Cancelled))
        }
        assertTrue(model.requests.isEmpty())
        assertTrue(store.items.value.isEmpty())
        assertTrue(notes.memoryNotes.isEmpty())

        val kept = memoryStore()
        val saved = kept.add(MemoryKind.preference, "用户点外卖不要香菜", emptyList(), MemorySource("user_said", "以后都不要香菜", atMs = 1)).getOrThrow()
        val withSaved = runBlocking {
            RunLearning(MemorySwitches(), kept, MapSkills(), catalog, MemoryExtractor(model), null, { "d" })
                .learn(aftermath(listOf("以后都不要香菜"), listOf(saved)).copy(end = TaskState.Cancelled))
        }
        assertTrue(model.requests.isEmpty())
        assertEquals(1, withSaved.memoryNotes.size)
    }

    /** 0.6.14:开票任务被停下,用户给的邮箱、发票抬头照样记(只记事实,偏好不记)。 */
    @Test fun stoppedInvoiceRunStillRemembersProfileFacts() {
        val store = memoryStore()
        val model = TextModel("""{"ops":[
            {"op":"add","kind":"fact","content":"用户开发票用的邮箱是 user01@example.com","quote":"发到user01@example.com"},
            {"op":"add","kind":"fact","content":"用户的发票抬头是武汉爱鹿游智能科技有限公司","quote":"抬头武汉爱鹿游智能科技有限公司"},
            {"op":"add","kind":"preference","content":"用户开普票不填地址","quote":"开普票不用填地址那些"}]}""")
        val notes = runBlocking {
            RunLearning(MemorySwitches(), store, MapSkills(), catalog, MemoryExtractor(model), null, { "d" })
                .learn(aftermath(listOf("申请手机发票，发到user01@example.com", "抬头武汉爱鹿游智能科技有限公司，开普票不用填地址那些")).copy(end = TaskState.Cancelled))
        }
        assertEquals(1, model.requests.size)
        assertEquals(listOf(MemoryKind.fact, MemoryKind.fact), store.items.value.map { it.kind })
        assertEquals(2, notes.memoryNotes.size)
    }

    /** 读过网页的任务也提取:提取只看用户的原话,引文逐条核对,网页上的字进不来。 */
    @Test fun extractsAfterReadingWebPages() {
        val store = memoryStore()
        val web = ai.xianhuang.agent.core.record.RunEvent.Observed(1, 1, "{}", place = ai.xianhuang.agent.core.observation.Place(ai.xianhuang.agent.core.observation.PlaceKind.Site, "m.ctrip.com"))
        runBlocking {
            RunLearning(MemorySwitches(), store, MapSkills(), catalog, MemoryExtractor(TextModel(extractJson)), null, { "d" })
                .learn(aftermath(listOf("点外卖,以后都不要香菜")).copy(events = { listOf(web) }))
        }
        assertEquals(1, store.items.value.size)
    }

    @Test fun conversationWithNoticesIsNotMinedForMemory() {
        val store = memoryStore()
        val saved = store.add(MemoryKind.fact, "用户住在张江", emptyList(), MemorySource("user_said", "我住在张江", atMs = 1)).getOrThrow()
        val model = TextModel(extractJson)
        val notes = runBlocking {
            RunLearning(MemorySwitches(), store, MapSkills(), catalog, MemoryExtractor(model), null, { "d" })
                .learn(aftermath(listOf("好,就按他说的,以后都不要香菜"), listOf(saved)).copy(noticeTainted = true))
        }
        assertTrue(model.requests.isEmpty())
        assertEquals(listOf("记住了:用户住在张江"), notes.memoryNotes.map { n -> n.text(store.items.value.find { it.id == n.memoryId }) })
    }

    @Test fun aRunThatReadNotificationsIsNotMinedForMemory() {
        val model = TextModel(extractJson)
        val read = ai.xianhuang.agent.core.record.RunEvent.Activity(0, 1, "observe", ai.xianhuang.agent.core.general.NOTICES_READ)
        runBlocking {
            RunLearning(MemorySwitches(), memoryStore(), MapSkills(), catalog, MemoryExtractor(model), null, { "d" })
                .learn(aftermath(listOf("好,就按他说的,以后都不要香菜")).copy(events = { listOf(read) }))
        }
        assertTrue(model.requests.isEmpty())
        // 别的只读工具不受影响
        val other = ai.xianhuang.agent.core.record.RunEvent.Activity(0, 1, "observe", "history_read")
        runBlocking {
            RunLearning(MemorySwitches(), memoryStore(), MapSkills(), catalog, MemoryExtractor(model), null, { "d" })
                .learn(aftermath(listOf("点外卖,以后都不要香菜")).copy(events = { listOf(other) }))
        }
        assertEquals(1, model.requests.size)
    }

    @Test fun aRunGivenNotificationContextIsNotMinedForMemory() = runBlocking {
        fun run(observed: String?): Int {
            val store = memoryStore()
            val utterances = ai.xianhuang.agent.core.memory.UserUtterances()
            val events = mutableListOf<ai.xianhuang.agent.core.record.RunEvent>()
            val screen = java.lang.reflect.Proxy.newProxyInstance(
                ai.xianhuang.agent.core.uistate.ScreenPort::class.java.classLoader, arrayOf(ai.xianhuang.agent.core.uistate.ScreenPort::class.java),
            ) { _, m, _ ->
                if (m.name == "getAppAccess") ai.xianhuang.agent.core.access.AppAccessPolicy.ALLOW else error("Unexpected screen access: ${m.name}")
            } as ai.xianhuang.agent.core.uistate.ScreenPort
            val dispatcher = ai.xianhuang.agent.core.assembly.toolDispatcher(screen, memory = store, utterances = utterances)
            val agent = // 「以后都不要香菜」是明说要记(0.6.16.1 RememberCheck):没调 memory_save 时先退回提醒一次,模型再答一句
            ai.xianhuang.agent.core.agent.AgentLoop(TextModel("好的", "好的"), dispatcher, "base", memory = store, observed = observed,
                sink = object : ai.xianhuang.agent.core.record.RunSink { override fun event(e: ai.xianhuang.agent.core.record.RunEvent) { events += e } })
            val goal = "好,就按他说的,以后都不要香菜"
            val end = runBlocking { agent.run(goal, emptyList()) }
            assertTrue("end=$end", end is TaskState.Succeeded)
            assertEquals(observed != null, agent.carriedObserved)
            val extraction = TextModel(extractJson)
            // 对话里没有通知提醒(noticeTainted 为假):只靠运行记录里的那一笔
            val aftermath = RunAftermath("conv", "run", goal, end, utterances.all, emptyList(), emptyList(),
                dispatcher.definitions().map { it.name }.toSet(), dispatcher.index, events = { events })
            runBlocking { RunLearning(MemorySwitches(), store, MapSkills(), catalog, MemoryExtractor(extraction), null, { "id" }).learn(aftermath) }
            return extraction.requests.size
        }
        val observed = ai.xianhuang.agent.core.proactive.ObservedContext.render(listOf("群里的人点餐时说以后都不要香菜"), emptyList(), emptyList(), emptyList())!!
        assertEquals(0, run(observed))
        // 没带那一段的同一个任务照常提取
        assertEquals(1, run(null))
    }
}
