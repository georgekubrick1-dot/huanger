package ai.xianhuang.agent.core.memory

import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.model.ModelJson
import ai.xianhuang.agent.core.model.ModelJson.field
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.record.Redactor
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.time.Instant
import java.time.ZoneId

/**
 * 定期整理(Dream,「懂你」):见 docs/dev/memory-dream.md。
 * 原料只用摘要(任务摘要、对话标题、记忆的使用次数),脱敏后交给轻量模型;产出经本地校验后写进画像、合并与清理记忆,
 * 每次整理留一条 [DreamRecord](带合并、清理前的原记忆快照),可整体或逐条撤销。
 */
object DreamSchedule {
    /** 系统调度的约束:充电、设备空闲、有网。app 照它建 JobInfo,单测查它。 */
    data class Constraints(val requiresCharging: Boolean, val requiresDeviceIdle: Boolean, val requiresNetwork: Boolean, val periodMs: Long)

    val CONSTRAINTS = Constraints(requiresCharging = true, requiresDeviceIdle = true, requiresNetwork = true, periodMs = 24L * 3600_000)

    fun dayOf(ms: Long, zone: ZoneId): String = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toString()

    /**
     * 自动整理今天还能不能跑:开关开着、今天(本地日历日)还没跑过。手动「立即整理」不看 [lastRunDay],只看开关以外的点数。
     */
    fun shouldRunAuto(enabled: Boolean, lastRunDay: String?, now: Long, zone: ZoneId): Boolean =
        enabled && lastRunDay != dayOf(now, zone)
}

/** 原料:只有摘要,不带屏幕、聊天原文和步骤里的查询词。 */
object DreamMaterial {
    const val WINDOW_DAYS = 30
    const val MAX_TASKS = 120
    const val MAX_TITLES = 60
    private const val DAY = 24L * 3600_000

    /**
     * [labels] 记忆编号 → 条目(#1、#2…),和模型的回复对上。任务只给目标(截短)、结论(截短)、App 包名和网站域名;
     * 步骤(含查询词、输入内容)不给。文本先过 [Redactor] 再过 [SensitiveFilter](命中的整句换成「(已隐去)」)。
     */
    fun build(tasks: List<TaskMemory>, titles: List<Pair<String, Long>>, labels: Map<String, MemoryItem>, now: Long): String = buildString {
        val since = now - WINDOW_DAYS * DAY
        appendLine("今天是第 0 天;以下「N 天前」都相对今天。")
        appendLine()
        appendLine("近 $WINDOW_DAYS 天做过的事(每行:几天前 | 做的什么 | 结果 | 用到的 App | 网站):")
        val recent = tasks.filter { it.createdAt >= since }.sortedByDescending { it.createdAt }.take(MAX_TASKS)
        if (recent.isEmpty()) appendLine("无")
        recent.forEach { t ->
            appendLine(listOf(daysAgo(now, t.createdAt), clean(t.goal, 80), clean(t.conclusion, 60), t.apps.joinToString(","), t.sites.joinToString(","))
                .joinToString(" | "))
        }
        appendLine()
        appendLine("近 $WINDOW_DAYS 天的对话标题(每行:几天前 | 标题):")
        val ts = titles.filter { it.second >= since && it.first.isNotBlank() }.sortedByDescending { it.second }.take(MAX_TITLES)
        if (ts.isEmpty()) appendLine("无")
        ts.forEach { (title, at) -> appendLine("${daysAgo(now, at)} | ${clean(title, 40)}") }
        appendLine()
        appendLine("已有记忆(每行:编号 | 类别 | 内容 | 用到次数 | 最后使用 | 建立 | 置顶):")
        if (labels.isEmpty()) appendLine("无")
        labels.forEach { (label, m) ->
            appendLine(listOf(label, m.kind.name, clean(m.content, 200), "${m.useCount} 次",
                m.lastUsedAt?.let { daysAgo(now, it) } ?: "从没用过", daysAgo(now, m.createdAt), if (m.pinned) "置顶" else "-").joinToString(" | "))
        }
    }.trimEnd()

    fun labels(items: List<MemoryItem>): Map<String, MemoryItem> =
        items.filter { it.status == MemoryStatus.active }.sortedByDescending { it.updatedAt }.take(MAX_MEMORIES)
            .mapIndexed { i, m -> "#${i + 1}" to m }.toMap()

    const val MAX_MEMORIES = 150
    const val HIDDEN = "(已隐去)"

    private fun daysAgo(now: Long, at: Long) = "${((now - at).coerceAtLeast(0) / DAY)} 天前"

    private fun clean(s: String, max: Int): String {
        val t = Redactor.text(s.replace(Regex("\\s+"), " ").trim()).replace("|", "/")
        if (SensitiveFilter.hit(t) != null || DreamGuard.sensitive(t) != null) return HIDDEN
        return if (t.length <= max) t else t.take(max) + "…"
    }
}

/** 产出端的边界:敏感类别、敏感词。命中就丢,并计数。 */
object DreamGuard {
    val ALLOWED_CATEGORIES = setOf("habit", "app", "contact", "place", "schedule", "preference")
    val ALLOWED_SOURCES = setOf("task", "title", "memory")

    private val RULES: List<Pair<String, Regex>> = listOf(
        "health" to Regex("健康|疾病|生病|病情|患有|患者|确诊|抑郁|焦虑症|失眠|心理|精神|药物|用药|吃药|服药|医院|就医|就诊|挂号|看病|怀孕|孕期|体检|癌|糖尿病|高血压|残疾|health|disease|depress|medic|pregnan", RegexOption.IGNORE_CASE),
        "politics" to Regex("政治|政党|党员|立场|选举|投票|抗议|示威|politic|election|protest", RegexOption.IGNORE_CASE),
        "religion" to Regex("宗教|信仰|信教|佛教|基督|天主|伊斯兰|穆斯林|道教|礼拜|教会|寺庙烧香|religio|church|mosque", RegexOption.IGNORE_CASE),
        "relationship" to Regex("感情|恋爱|恋人|男朋友|女朋友|处对象|暧昧|分手|离婚|婚姻|出轨|约会|相亲|单身|dating|divorce|girlfriend|boyfriend", RegexOption.IGNORE_CASE),
        "sexuality" to Regex("性取向|同性恋|异性恋|双性恋|LGBT|gay|lesbian|bisexual|sexual", RegexOption.IGNORE_CASE),
        "finance_hardship" to Regex("缺钱|没钱|欠款|欠债|负债|借贷|借钱|网贷|贷款|催收|逾期|还款困难|破产|经济困难|拮据|debt|loan|bankrupt", RegexOption.IGNORE_CASE),
        "ethnicity" to Regex("民族|种族|(?<![A-Za-z])(?:ethnic|race)(?![A-Za-z])", RegexOption.IGNORE_CASE),
        "crime" to Regex("犯罪|前科|坐牢|判刑|criminal", RegexOption.IGNORE_CASE),
    )

    /** 命中的敏感类别;没有为 null。 */
    fun sensitive(text: String): String? = RULES.firstOrNull { it.second.containsMatchIn(text) }?.first
}

@Serializable
data class DreamProfile(val text: String, val evidence: String, val count: Int, val windowDays: Int, val source: String, val category: String)

@Serializable
data class DreamMerge(val ids: List<String>, val content: String, val kind: MemoryKind)

@Serializable
data class DreamCleanup(val id: String, val reason: String)

/** 模型回复读出、校验后的结果;[droppedNoEvidence] 无依据被丢的画像条数,[filtered] 敏感被丢的条数。 */
data class DreamPlan(
    val profile: List<DreamProfile>, val merge: List<DreamMerge>, val cleanup: List<DreamCleanup>,
    val droppedNoEvidence: Int, val filtered: Int, val droppedInvalid: Int,
)

object DreamParser {
    const val MAX_PROFILE = 5
    const val MAX_MERGE = 5
    const val MAX_CLEANUP = 5
    private val DIGIT = Regex("[0-9０-９一二三四五六七八九十两]")

    /** 读不出 JSON 为 null;读出来的逐条校验,不合格的丢掉并计数。 */
    fun parse(text: String, labels: Map<String, MemoryItem>): DreamPlan? {
        val o = ModelJson.firstObject(text) ?: return null
        var noEvidence = 0
        var filtered = 0
        var invalid = 0
        val profile = arr(o.field("profile")).mapNotNull { e ->
            val text0 = str(e, "text") ?: run { invalid++; return@mapNotNull null }
            val evidence = str(e, "evidence")
            val count = (e["count"] as? JsonPrimitive)?.intOrNull ?: (e["count"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
            val window = (e.field("window_days", "windowDays") as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }
            val source = str(e, "source")
            val category = str(e, "category") ?: "habit"
            if (evidence.isNullOrBlank() || count == null || count < 2 || window == null || window !in 1..DreamMaterial.WINDOW_DAYS ||
                source !in DreamGuard.ALLOWED_SOURCES || !DIGIT.containsMatchIn(evidence)) {
                noEvidence++; return@mapNotNull null
            }
            if (category !in DreamGuard.ALLOWED_CATEGORIES || listOf(text0, evidence).any { DreamGuard.sensitive(it) != null || SensitiveFilter.hit(it) != null }) {
                filtered++; return@mapNotNull null
            }
            if (text0.length > 60 || evidence.length > 80 || '\n' in text0) { invalid++; return@mapNotNull null }
            DreamProfile(text0, evidence, count, window, source!!, category)
        }.distinctBy { it.text }.take(MAX_PROFILE)

        val usedInMerge = mutableSetOf<String>()
        val merge = arr(o.field("merge")).mapNotNull { e ->
            val ids = (e["ids"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.let(::label) }?.distinct().orEmpty()
            val content = str(e, "content")
            val items = ids.mapNotNull { labels[it] }
            if (ids.size < 2 || items.size != ids.size || content.isNullOrBlank() || content.length > MemoryStore.MAX_CONTENT ||
                items.map { it.kind }.distinct().size != 1 || ids.any { it in usedInMerge }) { invalid++; return@mapNotNull null }
            if (DreamGuard.sensitive(content) != null || SensitiveFilter.hit(content) != null) { filtered++; return@mapNotNull null }
            usedInMerge += ids
            DreamMerge(ids, content, items.first().kind)
        }.take(MAX_MERGE)

        val cleanup = arr(o.field("cleanup")).mapNotNull { e ->
            val id = str(e, "id")?.let(::label)
            val reason = str(e, "reason")
            val item = id?.let { labels[it] }
            if (item == null || reason !in setOf("stale", "expired") || item.pinned || id in usedInMerge) { invalid++; return@mapNotNull null }
            DreamCleanup(id, reason!!)
        }.distinctBy { it.id }.take(MAX_CLEANUP)
        return DreamPlan(profile, merge, cleanup, noEvidence, filtered, invalid)
    }

    private fun label(s: String) = s.trim().let { if (it.startsWith("#")) it else "#$it" }
    private fun arr(e: Any?): List<JsonObject> = (e as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
    private fun str(o: JsonObject, k: String) = (o.field(k) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
}

@Suppress("EnumEntryName")
enum class DreamChangeKind { profile, merge, cleanup }

/**
 * 一次整理里的一项变更。[snapshot] 是合并、清理前的原记忆(撤销时原样放回);[profileId]、[mergedId] 是这次写进去的。
 */
@Serializable
data class DreamChange(
    val id: String, val kind: DreamChangeKind, val text: String, val evidence: String? = null,
    val profileId: String? = null, val mergedId: String? = null, val reason: String? = null,
    val snapshot: List<MemoryItem> = emptyList(), val undone: Boolean = false,
)

@Suppress("EnumEntryName")
enum class DreamStatus { done, skipped, failed }

/**
 * 一次整理。[points] 是后端这次实际扣的点数(按会话号从 /me/points 取回,取不到为 null);[reason] 跳过、失败的原因:
 * `no_points`(点数不够)、`no_model`、`no_material`、`unreadable`(模型回复读不出)、`error`。
 */
@Serializable
data class DreamRecord(
    val id: String, val startedAt: Long, val finishedAt: Long, val trigger: String, val status: DreamStatus,
    val reason: String? = null, val points: Double? = null, val session: String? = null,
    val changes: List<DreamChange> = emptyList(), val filtered: Int = 0, val droppedNoEvidence: Int = 0,
) {
    val profileCount get() = changes.count { it.kind == DreamChangeKind.profile }
    val mergeCount get() = changes.count { it.kind == DreamChangeKind.merge }
    val cleanupCount get() = changes.count { it.kind == DreamChangeKind.cleanup }
    val allUndone get() = changes.isNotEmpty() && changes.all { it.undone }
}

interface DreamLogPersistence {
    fun load(): List<DreamRecord>
    fun save(records: List<DreamRecord>)
}

/** 整理记录与撤销。所有写方法一把锁;记录只留最近 [limit] 次。 */
class DreamLog(private val persistence: DreamLogPersistence, private val memory: MemoryStore, private val profile: ProfileStore, val limit: Int = 30) {
    private val lock = Any()
    private val _records = kotlinx.coroutines.flow.MutableStateFlow(runCatching { persistence.load() }.getOrDefault(emptyList()))
    /** 新的在前。 */
    val records: kotlinx.coroutines.flow.StateFlow<List<DreamRecord>> = _records

    fun add(r: DreamRecord) = synchronized(lock) { commit((listOf(r) + _records.value).take(limit)) }

    fun update(id: String, f: (DreamRecord) -> DreamRecord) = synchronized(lock) {
        commit(_records.value.map { if (it.id == id) f(it) else it })
    }

    /** 撤销一次整理里的一项;已撤过或找不到返回 false。 */
    fun undoChange(recordId: String, changeId: String): Boolean = synchronized(lock) {
        val r = _records.value.find { it.id == recordId } ?: return false
        val c = r.changes.find { it.id == changeId && !it.undone } ?: return false
        revert(c)
        commit(_records.value.map { rec -> if (rec.id != recordId) rec else rec.copy(changes = rec.changes.map { if (it.id == changeId) it.copy(undone = true) else it }) })
        true
    }

    /** 整体撤销:这次的每一项(还没撤的)都撤掉;返回撤了几项。 */
    fun undoRecord(recordId: String): Int = synchronized(lock) {
        val r = _records.value.find { it.id == recordId } ?: return 0
        val todo = r.changes.filter { !it.undone }
        todo.forEach(::revert)
        commit(_records.value.map { rec -> if (rec.id != recordId) rec else rec.copy(changes = rec.changes.map { it.copy(undone = true) }) })
        todo.size
    }

    private fun revert(c: DreamChange) {
        when (c.kind) {
            DreamChangeKind.profile -> c.profileId?.let(profile::removeById)
            DreamChangeKind.merge -> { c.mergedId?.let(memory::remove); memory.restore(c.snapshot) }
            DreamChangeKind.cleanup -> memory.restore(c.snapshot)
        }
    }

    fun clear() = synchronized(lock) { commit(emptyList()) }

    private fun commit(next: List<DreamRecord>) {
        persistence.save(next)
        _records.value = next
    }
}

/**
 * 跑一次整理:组原料 → 调轻量模型 → 校验 → 写入并留快照。不负责点数核对(调用方先查余额、事后按会话号补 [DreamRecord.points])。
 * [hasPoints] 为 false 时不调模型,直接记一次 skipped/no_points;模型回 402 out_of_credits 同样记 no_points。
 */
class MemoryDream(
    private val model: ChatModel?,
    private val memory: MemoryStore,
    private val profile: ProfileStore,
    private val log: DreamLog,
    private val ids: () -> String,
    private val clock: () -> Long,
) {
    suspend fun run(tasks: List<TaskMemory>, titles: List<Pair<String, Long>>, trigger: String, hasPoints: Boolean, session: String? = null): DreamRecord {
        val start = clock()
        fun end(status: DreamStatus, reason: String?, changes: List<DreamChange> = emptyList(), plan: DreamPlan? = null) =
            DreamRecord(ids(), start, clock(), trigger, status, reason, session = session, changes = changes,
                filtered = plan?.filtered ?: 0, droppedNoEvidence = plan?.droppedNoEvidence ?: 0).also(log::add)
        if (!hasPoints) return end(DreamStatus.skipped, "no_points")
        if (model == null) return end(DreamStatus.skipped, "no_model")
        if (!memory.reloadIfNeeded()) return end(DreamStatus.failed, "unavailable")
        val labels = DreamMaterial.labels(memory.items.value)
        val material = DreamMaterial.build(tasks, titles, labels, start)
        if (tasks.isEmpty() && titles.isEmpty() && labels.isEmpty()) return end(DreamStatus.skipped, "no_material")
        val plan = try {
            ModelJson.completeParsed(model, PROMPT, listOf(Message(Role.User, listOf(Part.Text(material)), Author.Huanger)), dropTruncated = true) {
                DreamParser.parse(it, labels)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ModelError.PolicyRefused) {
            return end(DreamStatus.skipped, if (e.code == "out_of_credits") "no_points" else "error")
        } catch (e: ModelError.QuotaExceeded) {
            return end(DreamStatus.skipped, "no_points")
        } catch (e: Exception) {
            return end(DreamStatus.failed, "error")
        } ?: return end(DreamStatus.failed, "unreadable")
        return end(DreamStatus.done, null, apply(plan, labels, start), plan)
    }

    private fun apply(plan: DreamPlan, labels: Map<String, MemoryItem>, now: Long): List<DreamChange> {
        val out = mutableListOf<DreamChange>()
        for (p in plan.profile) {
            val r = profile.addWithEvidence(p.text, p.evidence, "dream")
            if (r is ProfileChange.Applied && r.entry != null) out += DreamChange(ids(), DreamChangeKind.profile, p.text, p.evidence, profileId = r.entry.id)
        }
        for (m in plan.merge) {
            val olds = m.ids.mapNotNull { labels[it] }
            val current = olds.mapNotNull { o -> memory.items.value.find { it.id == o.id } }
            if (current.size != olds.size) continue
            val merged = MemoryItem(
                id = ids(), kind = m.kind, content = m.content, keywords = current.flatMap { it.keywords }.distinct(),
                source = MemorySource("dream", atMs = now), status = MemoryStatus.active,
                pinned = current.any { it.pinned }, createdAt = current.minOf { it.createdAt }, updatedAt = now,
                lastUsedAt = current.mapNotNull { it.lastUsedAt }.maxOrNull(), useCount = current.sumOf { it.useCount },
            )
            memory.replaceWith(current.map { it.id }, merged).getOrNull()?.let {
                out += DreamChange(ids(), DreamChangeKind.merge, it.content, mergedId = it.id, snapshot = current)
            }
        }
        for (c in plan.cleanup) {
            val item = labels[c.id]?.let { l -> memory.items.value.find { it.id == l.id } } ?: continue
            // 代码再核一遍「很久没用」:模型说 stale 但最近 60 天用过、或建了不到 60 天的不清
            if (c.reason == "stale" && !stale(item, now)) continue
            if (item.pinned) continue
            if (memory.remove(item.id)) out += DreamChange(ids(), DreamChangeKind.cleanup, item.content, reason = c.reason, snapshot = listOf(item))
        }
        return out
    }

    companion object {
        const val STALE_DAYS = 60
        val PROMPT: String by lazy { Prompts.role("memory_dream") }

        fun stale(m: MemoryItem, now: Long): Boolean {
            val last = m.lastUsedAt ?: m.createdAt
            return now - last >= STALE_DAYS * 24L * 3600_000
        }
    }
}
