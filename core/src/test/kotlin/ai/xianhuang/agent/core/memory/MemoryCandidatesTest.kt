package ai.xianhuang.agent.core.memory

import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.7 T2(R2-01,用户定):记忆拿不准时默认只当这一次,不问;同样的要求第二次出现再记成长期,并告诉用户一句。
 * 只说过一次的放在本机候选里([MemoryCandidates]):不进记忆、不进提示词、不出提示行;30 天没再说就过期。
 */
class MemoryCandidatesTest {
    private class Disk : CandidatePersistence {
        var saved: List<MemoryCandidate> = emptyList()
        var saves = 0
        override fun load() = saved
        override fun save(items: List<MemoryCandidate>) { saved = items; saves++ }
    }

    private var now = 1_000_000L
    private var seq = 0
    private fun candidates(disk: Disk = Disk()) = MemoryCandidates(disk, clock = { now }, ids = { "c${++seq}" })
    private fun reply(json: String) = ModelReply(listOf(Part.Text(json)), StopReason.EndTurn, null)
    private fun source(conv: String) = { q: String -> MemorySource("user_said", q, conv, now) }

    private fun extract(json: String, said: List<String>, store: MemoryStore, cands: MemoryCandidates?, conv: String = "convA", model: FakeModel = FakeModel(reply(json))): List<Change> =
        runBlocking { MemoryExtractor(model, cands).extract(said, MemoryExtractor.related(said, store.items.value), store, source(conv)) }

    private fun op(kind: String, content: String, quote: String, scope: String? = null, repeatOf: String? = null) =
        """{"op":"add","kind":"$kind",""" + (scope?.let { "\"scope\":\"$it\"," } ?: "") + (repeatOf?.let { "\"repeat_of\":\"$it\"," } ?: "") +
            """"content":"$content","keywords":[],"quote":"$quote"}"""

    /**
     * R2-01 的五句反例和 B12:就算提取模型把它们写成了偏好(没给 scope,或判成这一次),也不进长期记忆、不出提示行、不问用户。
     * 「她平时喜欢看小说」的「平时」说的是妈妈:没给 scope 时不按「平时」当成用户的习惯。
     */
    @Test fun r201CounterExamplesNeverBecomeLongTermMemory() {
        val cases = listOf(
            "她平时喜欢看小说，上面说的那几本有适合她的吗" to op("preference", "用户平时喜欢看小说", "她平时喜欢看小说"),
            "语气再活泼一点" to op("preference", "用户希望助手的回复语气活泼一点", "语气再活泼一点", scope = "once"),
            "每天晚上十点提醒我睡觉" to op("preference", "用户希望每天晚上十点收到睡觉提醒", "每天晚上十点提醒我睡觉"),
            "降噪好一点的呢" to op("preference", "用户偏好降噪效果较好的耳机", "降噪好一点的呢"),
            "天气和日历都别给我推通知了" to op("preference", "用户不希望收到天气和日历应用的通知推送", "天气和日历都别给我推通知了"),
            "用系统自带的日历，别用别的" to op("procedure", "用户添加日程时使用系统自带的日历应用", "用系统自带的日历，别用别的", scope = "once"),
        )
        for ((said, o) in cases) {
            val store = memStore()
            val cands = candidates()
            val changes = extract("""{"ops":[$o]}""", listOf(said), store, cands)
            assertTrue(said, changes.isEmpty())
            assertTrue(said, store.items.value.isEmpty())
            assertTrue(said, MemoryExtractor.notes(changes).isEmpty())
            // 只在本机候选里留个底(不进提示词:MemoryContext 只读 MemoryStore)
            assertEquals(said, 1, cands.live().size)
            assertNull(said, MemoryContext.build(store.items.value, goal = said, lastUserTurn = said, mode = MemoryContext.Mode.Auto).message)
        }
    }

    /** 明说长期的照记(R2-01 正例回归):「以后都活泼点」、讲自己一贯的喜好,卡片下照旧「记住了」。 */
    @Test fun explicitLongTermPreferencesAreStillRemembered() {
        val cases = listOf(
            "以后回复都活泼点" to op("preference", "用户希望回复语气活泼", "以后回复都活泼点", scope = "long"),
            "以后回复都活泼点 " to op("preference", "用户希望回复语气活泼", "以后回复都活泼点"),
            "我平时爱看小说" to op("preference", "用户平时爱看小说", "我平时爱看小说", scope = "long"),
            "我不吃辣" to op("preference", "用户不吃辣", "我不吃辣", scope = "long"),
            "每次订酒店都要无烟房" to op("preference", "用户订酒店要无烟房", "每次订酒店都要无烟房", scope = "long"),
            "打车默认用滴滴" to op("procedure", "用户打车默认用滴滴", "打车默认用滴滴", scope = "long"),
        )
        for ((said, o) in cases) {
            val store = memStore()
            val cands = candidates()
            val changes = extract("""{"ops":[$o]}""", listOf(said), store, cands)
            assertEquals(said, 1, store.items.value.size)
            assertEquals(said, MemoryStatus.active, store.items.value.single().status)
            assertEquals(said, NoteKind.added, MemoryExtractor.notes(changes).single().kind)
            assertTrue(said, cands.live().isEmpty())
        }
    }

    /** 第二次说(另一个对话,模型标了 repeat_of):记成长期,卡片下说一句「你又说了一次」,可撤销;候选删掉。 */
    @Test fun secondTimeBecomesLongTermWithOneLine() {
        val store = memStore()
        val cands = candidates()
        extract("""{"ops":[${op("preference", "用户希望回复语气活泼一点", "语气再活泼一点", scope = "once")}]}""", listOf("语气再活泼一点"), store, cands, conv = "convA")
        assertTrue(store.items.value.isEmpty())
        now += 3L * 24 * 60 * 60 * 1000
        // 第二次:提取请求里带着候选,模型认出是同一个要求
        val model = FakeModel(reply("""{"ops":[${op("preference", "用户喜欢活泼一点的回复语气", "说话活泼点", scope = "once", repeatOf = "C1")}]}"""))
        val changes = extract("", listOf("说话活泼点"), store, cands, conv = "convB", model = model)
        val req = model.requests.single().flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
        assertTrue(req, req.contains("之前只说过一次的要求(还没记成长期):\nC1 [preference] 用户希望回复语气活泼一点"))
        assertFalse(req, req.contains("本对话里说的"))
        val item = store.items.value.single()
        assertEquals("用户喜欢活泼一点的回复语气", item.content)
        assertEquals(MemoryStatus.active, item.status)
        val note = MemoryExtractor.notes(changes).single()
        assertEquals(NoteKind.repeated, note.kind)
        assertEquals("你又说了一次,以后都按这个来:用户喜欢活泼一点的回复语气", note.text(item))
        assertTrue(cands.live().isEmpty())
        assertTrue(store.undo(note.undoToken!!))
        assertTrue(store.items.value.isEmpty())
    }

    /** 模型没标 repeat_of:别的对话里一字不差的同一条也算第二次;同一个对话里再说一遍(还在改同一段话)不算。 */
    @Test fun identicalContentCountsOnlyAcrossConversations() {
        val store = memStore()
        val cands = candidates()
        val first = """{"ops":[${op("preference", "用户添加日程时使用系统自带的日历应用", "用系统自带的日历，别用别的", scope = "once")}]}"""
        extract(first, listOf("用系统自带的日历，别用别的"), store, cands, conv = "convA")
        // 同一对话里又说:仍是这一次的事
        val model = FakeModel(reply(first))
        extract("", listOf("用系统自带的日历，别用别的"), store, cands, conv = "convA", model = model)
        assertTrue(store.items.value.isEmpty())
        val req = model.requests.single().flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
        assertTrue(req, req.contains("C1 [preference] 用户添加日程时使用系统自带的日历应用(本对话里说的)"))
        assertEquals(1, cands.live().size)
        // 换个对话再说:记成长期
        val changes = extract(first, listOf("用系统自带的日历，别用别的"), store, cands, conv = "convB")
        assertEquals(NoteKind.repeated, MemoryExtractor.notes(changes).single().kind)
        assertEquals(1, store.items.value.size)
        assertTrue(cands.live().isEmpty())
    }

    /** 30 天没再说就过期:第二次在过期之后,只算又一个「第一次」。 */
    @Test fun candidatesExpireAfterThirtyDays() {
        val store = memStore()
        val cands = candidates()
        val o = """{"ops":[${op("preference", "用户希望回复语气活泼一点", "语气再活泼一点", scope = "once")}]}"""
        extract(o, listOf("语气再活泼一点"), store, cands, conv = "convA")
        now += MemoryCandidates.KEEP_MS + 1
        assertTrue(cands.live().isEmpty())
        val changes = extract(o, listOf("语气再活泼一点"), store, cands, conv = "convB")
        assertTrue(changes.isEmpty())
        assertTrue(store.items.value.isEmpty())
        assertEquals(1, cands.live().size)
    }

    /** 没明说以后的做法:以前进「待批准」、卡片下问「要我以后都这样做吗?」;现在不问,进候选。 */
    @Test fun nonStandingProcedureIsNotAskedAnymore() {
        val store = memStore()
        val cands = candidates()
        val changes = extract("""{"ops":[${op("procedure", "点外卖前先比较两家价格", "点外卖先比价", scope = "long")}]}""", listOf("点外卖先比价"), store, cands)
        assertTrue(changes.isEmpty())
        assertTrue(store.items.value.isEmpty())
        assertEquals("点外卖前先比较两家价格", cands.live().single().content)
    }

    /** 带「这次」、没说以后的格式要求,模型判成长期也只算这一次(原有的两道判断照旧)。 */
    @Test fun thisTimeAndFormatWishesStayOnce() {
        assertFalse(MemoryExtractor.longTerm(MemoryKind.preference, "long", "这次用高德"))
        assertFalse(MemoryExtractor.longTerm(MemoryKind.preference, "long", "温度用摄氏度"))
        assertTrue(MemoryExtractor.longTerm(MemoryKind.preference, "long", "以后温度都用摄氏度"))
        assertTrue(MemoryExtractor.longTerm(MemoryKind.preference, null, "以后外卖都不要香菜"))
        assertFalse(MemoryExtractor.longTerm(MemoryKind.preference, null, "她平时喜欢看小说"))
        assertFalse(MemoryExtractor.longTerm(MemoryKind.preference, "once", "以后都活泼点 这次先这样"))
    }

    /** 没给候选存储(记忆运行时不在):这一次的直接不记,行为和不记一样。停下的任务只记事实,也不碰候选。 */
    @Test fun withoutCandidateStoreOnceIsDroppedAndFactsOnlySkipsCandidates() {
        val store = memStore()
        assertTrue(extract("""{"ops":[${op("preference", "用户希望回复语气活泼一点", "语气再活泼一点", scope = "once")}]}""", listOf("语气再活泼一点"), store, null).isEmpty())
        assertTrue(store.items.value.isEmpty())
        val cands = candidates()
        runBlocking {
            MemoryExtractor(FakeModel(reply("""{"ops":[${op("preference", "用户希望回复语气活泼一点", "语气再活泼一点", scope = "once")}]}""")), cands)
                .extract(listOf("语气再活泼一点"), emptyList(), store, source("convA"), factsOnly = true)
        }
        assertTrue(cands.live().isEmpty())
    }

    @Test fun storeDropsSensitiveDedupesAndClears() {
        val disk = Disk()
        val cands = candidates(disk)
        assertNull(cands.add(MemoryKind.preference, "用户的支付密码是 123456", emptyList(), "支付密码是 123456", "c"))
        val a = cands.add(MemoryKind.preference, "用户希望回复语气活泼一点", listOf("语气"), "语气再活泼一点", "c")!!
        now += 10
        val b = cands.add(MemoryKind.preference, "用户希望回复语气活泼一点", listOf("语气"), "语气再活泼一点", "d")!!
        assertEquals(listOf(b), cands.live())
        assertFalse(cands.remove(a.id))
        // 重新读盘还在
        assertEquals(listOf(b), candidates(disk).live())
        cands.clear()
        assertTrue(cands.live().isEmpty())
        assertTrue(disk.saved.isEmpty())
    }

    @Test fun promptExplainsScopeRepeatAndOtherPeople() {
        val p = MemoryExtractor.PROMPT
        assertTrue(p.contains("scope"))
        assertTrue(p.contains("repeat_of"))
        assertTrue(p.contains("她平时喜欢看小说"))
        assertTrue(p.contains("每天晚上十点提醒我睡觉"))
        assertTrue(p.contains("降噪好一点的呢"))
    }
}
