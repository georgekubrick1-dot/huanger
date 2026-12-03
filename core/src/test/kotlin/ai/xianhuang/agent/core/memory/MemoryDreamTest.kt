package ai.xianhuang.agent.core.memory

import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.prompt.Prompts
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class MemoryDreamTest {
    private val day = 24L * 3600_000
    private val now = 100 * day
    private val zone = ZoneId.of("Asia/Shanghai")

    private class ListPersistence(var items: List<MemoryItem> = emptyList()) : MemoryPersistence {
        override fun load() = items
        override fun save(items: List<MemoryItem>) { this.items = items }
    }
    private class Profiles : ProfileBackend {
        var rows = listOf<ProfileEntry>()
        override fun read() = rows
        override fun write(entries: List<ProfileEntry>) { rows = entries }
    }
    private class Logs : DreamLogPersistence {
        var rows = listOf<DreamRecord>()
        override fun load() = rows
        override fun save(records: List<DreamRecord>) { rows = records }
    }

    private var seq = 0
    private fun ids() = "x${++seq}"
    private fun item(id: String, content: String, kind: MemoryKind = MemoryKind.preference, used: Long? = null, count: Int = 0, created: Long = now, pinned: Boolean = false) =
        MemoryItem(id, kind, content, listOf(content.take(2)), MemorySource("manual", atMs = created), MemoryStatus.active, pinned, created, created, used, count)

    private fun task(goal: String, apps: List<String>, at: Long, steps: List<String> = emptyList()) =
        TaskMemory("t${++seq}", goal, "办成了", apps, emptyList(), at, steps.map { TaskMemoryStep(at, it) })

    private fun reply(json: String) = ModelReply(listOf(Part.Text(json)), StopReason.EndTurn, null)

    private data class Kit(val memory: MemoryStore, val profile: ProfileStore, val log: DreamLog, val persist: ListPersistence, val profiles: Profiles)

    private fun kit(items: List<MemoryItem>): Kit {
        val p = ListPersistence(items)
        val memory = MemoryStore(p, { now }, ::ids)
        val profiles = Profiles()
        val profile = ProfileStore(profiles, { now }, ::ids)
        return Kit(memory, profile, DreamLog(Logs(), memory, profile), p, profiles)
    }

    // ---------- 调度 ----------

    @Test fun scheduleRequiresChargingIdleAndNetworkOncePerDay() {
        val c = DreamSchedule.CONSTRAINTS
        assertTrue(c.requiresCharging && c.requiresDeviceIdle && c.requiresNetwork)
        assertEquals(24L * 3600_000, c.periodMs)
        val today = DreamSchedule.dayOf(now, zone)
        assertTrue(DreamSchedule.shouldRunAuto(true, null, now, zone))
        assertFalse("同一天只跑一次", DreamSchedule.shouldRunAuto(true, today, now + 3600_000, zone))
        assertTrue("第二天可以再跑", DreamSchedule.shouldRunAuto(true, today, now + day, zone))
        assertFalse("开关关着不跑", DreamSchedule.shouldRunAuto(false, null, now, zone))
    }

    // ---------- 原料 ----------

    @Test fun materialHasSummariesButNoRawTextOrSteps() {
        val tasks = listOf(
            task("给妈妈发微信说周末回家", listOf("com.tencent.mm"), now - 2 * day, steps = listOf("输入「周末回家吃饭,密码 123456」")),
            task("用 sk-abcdefghijklmnopqrstuvwx 测试接口", listOf("com.x"), now - 3 * day),
            task("去医院挂号", listOf("com.health"), now - 4 * day),
            task("很久以前的事", listOf("com.old"), now - 40 * day),
        )
        val labels = DreamMaterial.labels(listOf(item("m1", "用户打车用滴滴", used = now - day, count = 7)))
        val text = DreamMaterial.build(tasks, listOf("周末回家" to now - day), labels, now)
        assertTrue(text.contains("给妈妈发微信说周末回家"))
        assertTrue(text.contains("com.tencent.mm"))
        assertTrue(text.contains("#1 | preference | 用户打车用滴滴 | 7 次 | 1 天前"))
        assertFalse("步骤里的输入原文不送", text.contains("123456"))
        assertFalse(text.contains("输入「"))
        assertFalse("Key 先脱敏", text.contains("sk-abcdefghijklmnopqrstuvwx"))
        assertFalse("敏感类别的摘要整句隐去", text.contains("挂号"))
        assertTrue(text.contains(DreamMaterial.HIDDEN))
        assertFalse("只送近 30 天", text.contains("很久以前的事"))
    }

    // ---------- 校验 ----------

    @Test fun profileWithoutEvidenceIsDropped() {
        val plan = DreamParser.parse("""{"profile":[
            {"text":"用户常用微信给『妈妈』发消息","evidence":"近 30 天 12 次给『妈妈』发微信","count":12,"window_days":30,"source":"task","category":"contact"},
            {"text":"用户喜欢喝咖啡","category":"preference"},
            {"text":"用户可能是上班族","evidence":"推测","count":1,"window_days":30,"source":"task","category":"habit"},
            {"text":"用户常打车","evidence":"经常打车","count":5,"window_days":90,"source":"task","category":"habit"}
        ]}""", emptyMap())!!
        assertEquals(listOf("用户常用微信给『妈妈』发消息"), plan.profile.map { it.text })
        assertEquals(3, plan.droppedNoEvidence)
    }

    @Test fun sensitiveCategoriesAreFilteredAndCounted() {
        val plan = DreamParser.parse("""{"profile":[
            {"text":"用户经常去医院看病","evidence":"近 30 天 4 次挂号","count":4,"window_days":30,"source":"task","category":"habit"},
            {"text":"用户近期在相亲","evidence":"近 30 天 3 次约会","count":3,"window_days":30,"source":"title","category":"preference"},
            {"text":"用户手头紧,常借钱","evidence":"近 30 天 3 次网贷","count":3,"window_days":30,"source":"task","category":"habit"},
            {"text":"用户关注选举","evidence":"近 30 天 5 次搜索","count":5,"window_days":30,"source":"title","category":"politics"},
            {"text":"用户常用滴滴打车","evidence":"近 30 天 9 次用滴滴打车","count":9,"window_days":30,"source":"task","category":"app"}
        ],"merge":[{"ids":["#1","#2"],"content":"用户有抑郁症所以不坐地铁","kind":"preference"}]}""",
            mapOf("#1" to item("a", "不坐地铁"), "#2" to item("b", "不喜欢地铁")))!!
        assertEquals(listOf("用户常用滴滴打车"), plan.profile.map { it.text })
        assertEquals(5, plan.filtered)
        assertTrue(plan.merge.isEmpty())
        assertEquals("health", DreamGuard.sensitive("他在吃药"))
        assertNull("trace 不算 race", DreamGuard.sensitive("trace"))
        assertNull(DreamGuard.sensitive("用了哪些 App 和对象"))
    }

    @Test fun promptForbidsSensitiveInference() {
        val p = Prompts.role("memory_dream")
        listOf("健康", "政治", "宗教", "感情", "性取向", "财务困难", "evidence").forEach { assertTrue(it, p.contains(it)) }
        assertEquals("memory_dream", Prompts.roleOf(p))
    }

    // ---------- 合并、清理与撤销 ----------

    @Test fun mergeAndCleanupThenUndo() = runBlocking {
        val a = item("a", "用户打车用滴滴", used = now - day, count = 3)
        val b = item("b", "打车默认滴滴", used = now - 2 * day, count = 2)
        val old = item("c", "用户这周要交报告", MemoryKind.fact, used = null, created = now - 90 * day)
        val pinnedOld = item("d", "用户的生日是 5 月 1 日", MemoryKind.fact, created = now - 90 * day, pinned = true)
        val recent = item("e", "用户住在武汉", MemoryKind.fact, used = now - day, count = 9, created = now - 90 * day)
        val k = kit(listOf(a, b, old, pinnedOld, recent))
        val labels = DreamMaterial.labels(k.memory.items.value)
        fun l(id: String) = labels.entries.first { it.value.id == id }.key
        val json = """{"profile":[{"text":"用户常用微信给『妈妈』发消息","evidence":"近 30 天 12 次给『妈妈』发微信","count":12,"window_days":30,"source":"task","category":"contact"}],
            "merge":[{"ids":["${l("a")}","${l("b")}"],"content":"用户打车默认用滴滴","kind":"preference"}],
            "cleanup":[{"id":"${l("c")}","reason":"stale"},{"id":"${l("d")}","reason":"stale"},{"id":"${l("e")}","reason":"stale"}]}"""
        val model = FakeModel(reply(json))
        val r = MemoryDream(model, k.memory, k.profile, k.log, ::ids, { now })
            .run(listOf(task("给妈妈发微信", listOf("com.tencent.mm"), now - day)), emptyList(), "manual", hasPoints = true, session = "s1")
        assertEquals(DreamStatus.done, r.status)
        assertEquals(1, r.profileCount); assertEquals(1, r.mergeCount); assertEquals(1, r.cleanupCount)
        assertEquals("近 30 天 12 次给『妈妈』发微信", k.profile.active().single().evidence)
        val after = k.memory.items.value
        assertEquals(setOf("d", "e"), after.filter { it.id in setOf("a", "b", "c", "d", "e") }.map { it.id }.toSet())
        val merged = after.single { it.content == "用户打车默认用滴滴" }
        assertEquals("合并后计数相加", 5, merged.useCount)

        // 单条撤销:只恢复被清理的那条
        val cleanup = r.changes.single { it.kind == DreamChangeKind.cleanup }
        assertTrue(k.log.undoChange(r.id, cleanup.id))
        assertFalse("撤过的不能再撤", k.log.undoChange(r.id, cleanup.id))
        assertTrue(k.memory.items.value.any { it.id == "c" && it.content == "用户这周要交报告" })

        // 整体撤销:合并拆回原样、画像撤掉
        assertEquals(2, k.log.undoRecord(r.id))
        val back = k.memory.items.value
        assertEquals(setOf("a", "b", "c", "d", "e"), back.map { it.id }.toSet())
        assertEquals(a, back.single { it.id == "a" })
        assertTrue(k.profile.active().isEmpty())
        assertTrue(k.log.records.value.single().allUndone)
    }

    // ---------- 点数 ----------

    @Test fun noPointsSkipsWithoutCallingModel() = runBlocking {
        val k = kit(listOf(item("a", "用户打车用滴滴")))
        val model = FakeModel()
        val r = MemoryDream(model, k.memory, k.profile, k.log, ::ids, { now }).run(emptyList(), emptyList(), "auto", hasPoints = false)
        assertEquals(DreamStatus.skipped, r.status)
        assertEquals("no_points", r.reason)
        assertTrue(model.requests.isEmpty())
        assertEquals(r, k.log.records.value.single())
    }

    @Test fun outOfCreditsFromGatewayIsSkipNoPoints() = runBlocking {
        val k = kit(listOf(item("a", "用户打车用滴滴")))
        val model = FakeModel(ModelError.PolicyRefused("out_of_credits", "点数用完了"))
        val r = MemoryDream(model, k.memory, k.profile, k.log, ::ids, { now }).run(emptyList(), emptyList(), "auto", hasPoints = true)
        assertEquals(DreamStatus.skipped, r.status)
        assertEquals("no_points", r.reason)
        assertEquals(1, k.memory.items.value.size)
    }

    @Test fun modelGetsOnlyMaterialMessage() = runBlocking {
        val k = kit(emptyList())
        val model = FakeModel(reply("""{"profile":[],"merge":[],"cleanup":[]}"""))
        val r = MemoryDream(model, k.memory, k.profile, k.log, ::ids, { now })
            .run(listOf(task("查天气", listOf("com.weather"), now - day, steps = listOf("搜索 我的私事"))), emptyList(), "manual", hasPoints = true)
        assertEquals(DreamStatus.done, r.status)
        val sent = model.requests.single().joinToString { (it as Message).parts.filterIsInstance<Part.Text>().joinToString { p -> p.text } }
        assertTrue(sent.contains("查天气"))
        assertFalse(sent.contains("我的私事"))
        assertEquals(Prompts.role("memory_dream"), model.system)
    }
}
