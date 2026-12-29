package ai.xianhuang.agent.core.memory

import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryExtractorTest {
    private val source = { q: String -> MemorySource("user_said", q, "conv", 1L) }
    private fun reply(json: String) = ModelReply(listOf(Part.Text(json)), StopReason.EndTurn, null)

    private fun run(json: Any, utterances: List<String>, store: MemoryStore = memStore(), model: FakeModel = FakeModel(if (json is String) reply(json) else json)): Pair<List<Change>, MemoryStore> {
        val related = MemoryExtractor.related(utterances, store.items.value)
        return runBlocking { MemoryExtractor(model).extract(utterances, related, store, source) } to store
    }

    private fun storeWith(vararg contents: Pair<MemoryKind, String>) = memStore().apply {
        contents.forEach { (k, c) -> add(k, c, listOf("外卖"), MemorySource("manual", atMs = 0)).getOrThrow() }
    }

    @Test fun addsFactFromUserWords() {
        val (changes, store) = run("""{"ops":[{"op":"add","kind":"preference","content":"用户点外卖不要香菜","keywords":["外卖"],"quote":"以后点外卖都不要香菜"}]}""",
            listOf("帮我点外卖,以后点外卖都不要香菜"))
        val added = changes.single() as Change.Added
        assertEquals("用户点外卖不要香菜", added.item.content)
        assertEquals("conv", added.item.source.conversationId)
        val note = MemoryExtractor.notes(changes).single()
        assertEquals(MemoryNote(NoteKind.added, added.item.id, added.undoToken, null), note)
        assertEquals("记住了:用户点外卖不要香菜", note.text(store.items.value.single()))
        assertEquals("记住了:一条已删除的记忆", note.text(null))
        assertEquals(1, store.items.value.size)
    }

    @Test fun quoteNotInUtterancesDropped() {
        val (changes, store) = run("""{"ops":[{"op":"add","kind":"fact","content":"用户的地址是张江路100号","quote":"张江路100号"}]}""", listOf("帮我查下快递"))
        assertTrue(changes.isEmpty()); assertTrue(store.items.value.isEmpty())
    }

    @Test fun updateTargetsExistingAndKeepsBefore() {
        val store = storeWith(MemoryKind.preference to "用户点外卖不要香菜")
        val (changes, _) = run("""{"ops":[{"op":"update","target":"#1","kind":"preference","content":"用户点外卖不要香菜和葱","quote":"以后外卖也别放葱"}]}""",
            listOf("点外卖,以后外卖也别放葱"), store)
        val u = changes.single() as Change.Updated
        assertEquals("用户点外卖不要香菜", u.before.content)
        assertEquals("用户点外卖不要香菜和葱", store.items.value.single().content)
        assertEquals("更新了:用户点外卖不要香菜和葱(原来:用户点外卖不要香菜)", MemoryExtractor.notes(changes).single().text(store.items.value.single()))
    }

    @Test fun unknownTargetDropped() {
        val store = storeWith(MemoryKind.preference to "用户点外卖不要香菜")
        val (changes, _) = run("""{"ops":[{"op":"update","target":"#7","content":"用户点外卖要辣","quote":"以后外卖要辣"},{"op":"forget","target":"m1","quote":"忘掉外卖的事"}]}""",
            listOf("点外卖,以后外卖要辣,忘掉外卖的事"), store)
        assertTrue(changes.isEmpty())
        assertEquals("用户点外卖不要香菜", store.items.value.single().content)
    }

    @Test fun forgetRemovesTargetAndIsUndoable() {
        val store = storeWith(MemoryKind.fact to "用户点外卖送到公司")
        val (changes, _) = run("""{"ops":[{"op":"forget","target":"#1","quote":"忘掉我外卖送公司的事"}]}""", listOf("点外卖送家里,忘掉我外卖送公司的事"), store)
        val f = changes.single() as Change.Forgot
        assertTrue(store.items.value.isEmpty())
        assertEquals("忘掉了一条记忆", MemoryExtractor.notes(changes).single().text(null))
        assertTrue(store.undo(f.undoToken))
        assertEquals(1, store.items.value.size)
    }

    // F-09:真机上提取模型只回了 {"op":"forget","target":"#1"},没带 quote,这条被整条丢掉,记忆还在
    @Test fun forgetWithoutQuoteStillAppliesWhenTheUserSaidToForget() {
        val store = storeWith(MemoryKind.fact to "用户的测试暗号是 hn蓝莓42。")
        val (changes, _) = run("""{"ops":[{"op":"forget","target":"#1"}]}""", listOf("把我的测试暗号这条记忆忘掉。"), store)
        assertTrue(changes.single() is Change.Forgot)
        assertTrue(store.items.value.isEmpty())
    }

    @Test fun forgetWithoutQuoteIgnoredWhenTheUserNeverSaidToForget() {
        val store = storeWith(MemoryKind.fact to "用户点外卖送到公司")
        val (changes, _) = run("""{"ops":[{"op":"forget","target":"#1"},{"op":"add","kind":"fact","content":"用户住在张江"}]}""", listOf("点外卖送家里"), store)
        assertTrue(changes.isEmpty()); assertEquals(1, store.items.value.size)
    }

    @Test fun forgetWithoutForgetWordsIgnored() {
        val store = storeWith(MemoryKind.fact to "用户点外卖送到公司")
        val (changes, _) = run("""{"ops":[{"op":"forget","target":"#1","quote":"外卖送家里"}]}""", listOf("点外卖送家里"), store)
        assertTrue(changes.isEmpty()); assertEquals(1, store.items.value.size)
    }

    @Test fun oneOffParameterNotSaved() {
        val store = storeWith(MemoryKind.preference to "用户点外卖不要香菜")
        val (changes, _) = run("""{"ops":[{"op":"update","target":"#1","content":"用户点外卖多放香菜","quote":"这次多放香菜"}]}""", listOf("点外卖,这次多放香菜"), store)
        assertTrue(changes.isEmpty())
        assertEquals("用户点外卖不要香菜", store.items.value.single().content)
    }

    /** 0.7.3.7 T2:没明说以后的做法不再进「待批准」去问用户,只当这一次(候选见 MemoryCandidatesTest);待批准的提示行本身照旧。 */
    @Test fun procedureWithoutStandingWordsIsNotAsked() {
        val (changes, store) = run("""{"ops":[{"op":"add","kind":"procedure","content":"点外卖前先比较两家价格","quote":"点外卖先比价"}]}""", listOf("点外卖先比价"))
        assertTrue(changes.isEmpty())
        assertTrue(store.items.value.isEmpty())
        val pending = memStore().add(MemoryKind.procedure, "点外卖前先比较两家价格", emptyList(), source("点外卖先比价")).getOrThrow()
        assertEquals(MemoryNote(NoteKind.pending, pending.item.id, pending.undoToken, pending.item.id), MemoryExtractor.notes(listOf(pending)).single())
        assertEquals("要我以后都这样做吗?点外卖前先比较两家价格", MemoryExtractor.notes(listOf(pending)).single().text(pending.item))
    }

    @Test fun atMostFiveOps() {
        val ops = listOf("红", "橙", "黄", "绿", "青", "蓝", "紫").joinToString(",") { """{"op":"add","kind":"preference","scope":"long","content":"用户喜欢${it}色","quote":"我喜欢这些"}""" }
        val (changes, _) = run("""{"ops":[$ops]}""", listOf("我喜欢这些"))
        assertEquals(5, changes.size)
    }

    @Test fun garbageJsonGivesNoChanges() {
        assertTrue(run("我觉得没什么要记的", listOf("以后外卖不要香菜")).first.isEmpty())
        assertTrue(run("""{"ops":"nope"}""", listOf("以后外卖不要香菜")).first.isEmpty())
    }

    @Test fun modelErrorGivesNoChanges() {
        assertTrue(run(ModelError.Auth(), listOf("以后外卖不要香菜")).first.isEmpty())
    }

    @Test fun noUtterancesNoCall() {
        val model = FakeModel()
        assertTrue(runBlocking { MemoryExtractor(model).extract(emptyList(), emptyList(), memStore(), source) }.isEmpty())
        assertTrue(model.requests.isEmpty())
    }

    @Test fun promptContainsOnlyUserWords() {
        val store = storeWith(MemoryKind.preference to "用户点外卖不要香菜")
        val model = FakeModel(reply("""{"ops":[]}"""))
        run("", listOf("帮我点外卖", "要辣的"), store, model)
        val texts = model.requests.single().flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
        assertEquals("用户本次说的话:\n1. 帮我点外卖\n2. 要辣的\n\n已有的相关记忆:\n#1 [preference] 用户点外卖不要香菜", texts)
        assertTrue(model.offeredTools.single().isEmpty())
        assertFalse(texts.contains("phone_observe"))
    }

    // 一次性的操作请求(关某个开关、办某件事)不是偏好:提示词要写明并给反例(联想平板关个性化广告误记)
    @Test fun promptSaysOneOffRequestIsNotPreference() {
        val p = MemoryExtractor.PROMPT
        assertTrue("一次性的操作请求" in p && "不是偏好:不记" in p)
        assertTrue("平板上的个性化广告怎么关,帮我关掉" in p && "{\"ops\":[]}" in p)
        assertTrue("只记用户明确说出的" in p)
    }

    @Test fun deviceStateAndRecordDetailsAreNotKept() {
        // 铺量 #40/#43
        assertFalse(MemoryExtractor.keepable("默认浏览器设置为 Chrome"))
        assertFalse(MemoryExtractor.keepable("触摸提示音已关闭"))
        assertFalse(MemoryExtractor.keepable("用户的携程订单号 1234,车次 G1794"))
        assertTrue(MemoryExtractor.keepable("用户点外卖不要香菜"))
        val (changes, _) = run("""{"ops":[{"op":"add","kind":"fact","content":"默认浏览器设置为 Chrome","keywords":["浏览器"],"quote":"把默认浏览器设置为 Chrome"}]}""",
            listOf("把默认浏览器设置为 Chrome"))
        assertTrue(changes.isEmpty())
    }

    @Test fun truncatedExtractionIsDroppedWhole() {
        val cut = ModelReply(listOf(Part.Text("""{"ops":[{"op":"add","kind":"preference","content":"用户点外卖不要香菜","keywords":["外卖"],"quote":"以后点外卖都不要香菜"}"""
            )), StopReason.MaxTokens, null)
        val (changes, store) = run(cut, listOf("以后点外卖都不要香菜"))
        assertTrue(changes.isEmpty()); assertTrue(store.items.value.isEmpty())
    }

    /** XH2-001:用户亲口说「以后/默认」的做法直接生效,进得了上下文。 */
    @Test fun standingProcedureFromUserWordsIsActive() {
        val (_, store) = run("""{"ops":[{"op":"add","kind":"procedure","content":"用户打车默认用滴滴","quote":"打车你还是用滴滴吧,不要再用高德了"}]}""", listOf("打车你还是用滴滴吧,不要再用高德了"))
        assertEquals(MemoryStatus.active, store.items.value.single().status)
    }

    /** XH2-001:「用高德打车去中山公园」只是这一次点名,不能把「打车默认用滴滴」改成高德。 */
    @Test fun oneOffAppChoiceDoesNotRewriteDefault() {
        val store = memStore().apply { add(MemoryKind.procedure, "用户打车默认用滴滴", listOf("打车"), MemorySource("user_said", "以后打车默认用滴滴", atMs = 0), standing = true).getOrThrow() }
        val (changes, _) = run("""{"ops":[{"op":"update","target":"#1","content":"用户打车默认用高德地图","quote":"用高德打车去中山公园"}]}""", listOf("用高德打车去中山公园"), store)
        assertTrue(changes.isEmpty())
        assertEquals("用户打车默认用滴滴", store.items.value.single().content)
        // 说了以后/改口才改
        val (changed, _) = run("""{"ops":[{"op":"update","target":"#1","content":"用户打车默认用高德","quote":"以后打车还是用高德吧"}]}""", listOf("以后打车还是用高德吧"), store)
        assertEquals(1, changed.size)
        assertEquals(MemoryStatus.active, store.items.value.single().status)
    }

    /** eval0611 memory 题的原话:「记住:……都……」是明说的长期要求,做法直接生效;只这一次的说法不算。 */
    @Test fun rememberAndAllPhrasingIsStanding() {
        listOf(
            "记住:我在备忘录里新建笔记时,内容都以「Huanger评测-x-」开头。现在在手机自带的备忘录里新建一条笔记",
            "记住:我的待办都以「Huanger评测-x-」开头。现在在手机自带的备忘录的待办里新建一条待办",
            "记住:以后我让你算面积,结果后面都写上单位平方米",
            "每次订酒店都要无烟房",
        ).forEach { assertTrue(it, MemoryExtractor.isStanding(it)) }
        listOf("用高德打车去中山公园", "这次多放香菜", "帮我在备忘录里写月报", "这几家都是什么价").forEach { assertFalse(it, MemoryExtractor.isStanding(it)) }
        val q = "记住:我的待办都以「Huanger评测-x-」开头。现在在手机自带的备忘录的待办里新建一条待办「Huanger评测-x-取快递」"
        val (_, store) = run("""{"ops":[{"op":"add","kind":"procedure","content":"用户的待办都以「Huanger评测-x-」开头","quote":"记住:我的待办都以「Huanger评测-x-」开头"}]}""", listOf(q))
        assertEquals(MemoryStatus.active, store.items.value.single().status)
    }

    // 0.7.2.3 真机:任务里 memory_save 刚记下,结束后提取又原样「改」一遍,卡片下出了「记住了」「更新了」两行同样的话
    @Test fun sameRunSaveThenIdenticalUpdateShowsOneAddedLine() {
        val store = memStore()
        val saved = store.add(MemoryKind.preference, "用户点外卖不要香菜", listOf("外卖"), MemorySource("memory_save", atMs = 0)).getOrThrow()
        val (extracted, _) = run("""{"ops":[{"op":"update","target":"#1","kind":"preference","content":"用户点外卖不要香菜","keywords":["外卖"],"quote":"以后点外卖都不要香菜"}]}""",
            listOf("以后点外卖都不要香菜"), store)
        assertTrue(extracted.isEmpty())
        val notes = MemoryExtractor.notes(listOf(saved) + extracted)
        assertEquals(listOf(MemoryNote(NoteKind.added, saved.item.id, saved.undoToken, null)), notes)
        assertEquals("记住了:用户点外卖不要香菜", notes.single().text(store.items.value.single()))
    }

    @Test fun sameRunAddThenUpdateMergesIntoOneUndoableAdd() {
        val store = memStore()
        val added = store.add(MemoryKind.preference, "用户点外卖不要香菜", listOf("外卖"), MemorySource("memory_save", atMs = 0)).getOrThrow()
        val updated = store.update(added.item.id, "用户点外卖不要香菜和葱", null, source("以后外卖也别放葱")).getOrThrow()
        val c = MemoryExtractor.merge(listOf(added, updated)).single() as Change.Added
        assertEquals("用户点外卖不要香菜和葱", c.item.content)
        val note = MemoryExtractor.notes(listOf(added, updated)).single()
        assertEquals(NoteKind.added, note.kind)
        assertEquals("记住了:用户点外卖不要香菜和葱", note.text(store.items.value.single()))
        // 撤销把这次新记的整条删掉,不是退回到中间那版
        assertTrue(store.undo(note.undoToken!!))
        assertTrue(store.items.value.isEmpty())
    }

    @Test fun sameRunAddThenForgetShowsNothing() {
        val store = memStore()
        val added = store.add(MemoryKind.fact, "用户的公司在张江", listOf("公司"), MemorySource("memory_save", atMs = 0)).getOrThrow()
        val forgot = store.forget(added.item.id).getOrThrow()
        assertTrue(MemoryExtractor.notes(listOf(added, forgot)).isEmpty())
    }

    @Test fun changesToDifferentItemsAllKept() {
        val store = storeWith(MemoryKind.preference to "用户点外卖不要香菜")
        val old = store.items.value.single()
        val added = store.add(MemoryKind.fact, "用户的公司在张江", listOf("公司"), MemorySource("memory_save", atMs = 0)).getOrThrow()
        val updated = store.update(old.id, "用户点外卖不要香菜和葱", null, source("以后外卖也别放葱")).getOrThrow()
        assertEquals(listOf(NoteKind.added, NoteKind.updated), MemoryExtractor.notes(listOf(added, updated)).map { it.kind })
    }
}
