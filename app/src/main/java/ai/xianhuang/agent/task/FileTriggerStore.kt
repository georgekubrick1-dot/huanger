package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.trigger.ConditionNotify
import ai.xianhuang.agent.core.trigger.MemoryTriggerStore
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import ai.xianhuang.agent.core.trigger.TriggerSnapshot
import ai.xianhuang.agent.core.trigger.TriggerStore
import ai.xianhuang.agent.core.trigger.TriggerWindow
import ai.xianhuang.agent.core.trigger.TriggerWindowState
import ai.xianhuang.agent.core.trigger.normalizedCalendarTimes
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

/** 条件计划的扩展状态和多钟点列表单独落盘；旧版只读主文件，不会因为它不认识这些字段而把全部计划当成坏文件(多钟点降级为首个钟点)。 */
@Serializable
private data class ConditionPlanState(
    val notifyWhen: ConditionNotify = ConditionNotify.BecomesMet,
    val cooldownMs: Long? = null,
    val lastValue: String? = null,
    val baselineValue: String? = null,
    val baselineAtMs: Long? = null,
    val lastFiredAtMs: Long? = null,
    val calendarTimes: List<String> = emptyList(),
    /** 建这条计划的那一轮(见 [TriggerDefinition.originRun]);旧版主文件不认这个键,只放这里。 */
    val originRun: String? = null,
    /** 建这条计划的那一轮,只给定位用(见 [TriggerDefinition.sourceRun])。 */
    val sourceRun: String? = null,
)

/**
 * 扩展状态按主文件内容配对(#501):[primaryHash] 是同一次提交写下的主文件 SHA-256,[previous] 是上一次提交的版本。
 * 先写 sidecar 再换主文件:两次写之间进程被杀,读到的旧主文件仍能配上 [previous],不会把多钟点、条件基准和冷却丢掉或配错。
 * 主文件内容哪个版本都对不上(旧版降级后重写过主文件)或没有哈希(旧格式):照旧用 [states],由 [withConditionState] 自己核对。
 */
@Serializable
private data class ConditionPlanSnapshot(
    val states: Map<String, ConditionPlanState> = emptyMap(),
    val primaryHash: String? = null,
    val previous: ConditionPlanVersion? = null,
) {
    fun forPrimary(hash: String): Map<String, ConditionPlanState> =
        if (primaryHash != hash && previous?.primaryHash == hash) previous.states else states
}

@Serializable
private data class ConditionPlanVersion(val primaryHash: String, val states: Map<String, ConditionPlanState>)

private val CONDITION_JSON = Json { ignoreUnknownKeys = true }

/** 带组名的计划(外卖跟进等,见 [TriggerDefinition.group])整条存在这里,连同条件状态;主文件里没有它们。 */
@Serializable
private data class GroupedPlanSnapshot(val plans: List<TriggerDefinition> = emptyList())

private fun ByteArray.sha256(): String =
    MessageDigest.getInstance("SHA-256").digest(this).joinToString("") { "%02x".format(it) }

private fun TriggerDefinition.hasConditionState() = conditionGoal != null || calendarTimes.isNotEmpty() || originRun != null || sourceRun != null

private fun TriggerSnapshot.conditionStates(): Map<String, ConditionPlanState> =
    triggers.filter { it.group.isNullOrBlank() && it.hasConditionState() }.associate { it.id to it.conditionState() }

private fun TriggerDefinition.conditionState() = ConditionPlanState(
    notifyWhen, cooldownMs, lastValue, baselineValue, baselineAtMs, lastFiredAtMs, calendarTimes, originRun, sourceRun,
)

/** 主文件保持旧版 schema；新增字段只能进 sidecar。 */
private fun TriggerDefinition.legacy() = copy(
    notifyWhen = ConditionNotify.BecomesMet,
    cooldownMs = null,
    lastValue = null,
    baselineValue = null,
    baselineAtMs = null,
    lastFiredAtMs = null,
    calendarTimes = emptyList(),
    originRun = null,
    sourceRun = null,
)

private fun TriggerDefinition.withConditionState(state: ConditionPlanState?): TriggerDefinition {
    if (state == null) return this
    // 旧版改过首个钟点、或列表坏了:按主文件的单个钟点走,不让扩展状态弄坏整份计划
    val times = state.calendarTimes.takeIf { it.size > 1 && it.first() == calendarTime &&
        runCatching { normalizedCalendarTimes(it) == it }.getOrDefault(false) }.orEmpty()
    val plan = copy(calendarTimes = times, originRun = state.originRun, sourceRun = state.sourceRun)
    if (conditionGoal == null) return plan
    return plan.copy(
        notifyWhen = state.notifyWhen,
        cooldownMs = state.cooldownMs?.takeIf { it > 0 },
        lastValue = state.lastValue,
        baselineValue = state.baselineValue,
        baselineAtMs = state.baselineAtMs,
        lastFiredAtMs = state.lastFiredAtMs,
    )
}

/**
 * 触发器和时段账本同文件原子替换；认领时段落盘成功后才返回给派发器。
 * 条件观测值、基准与冷却在独立 sidecar 中：升级再降级不会清空主计划文件，sidecar 损坏也只影响扩展状态。
 * 带组名([TriggerDefinition.group])的计划整条只存在 `.groups` sidecar,主文件里没有:0.6.10 及更早的版本用严格 Json
 * 读主文件,出现 group 键会把全部计划当坏文件;而且旧版没有「只看不办」(RunSpec.lookOnly),不该替它跑外卖跟进。
 * 降级后这几条在旧版里看不见也不触发(跟进本来就是几小时内的事),其余计划照常;再升级回来从 sidecar 读回。
 * 它们的时段账本仍在主文件(旧版对认不出计划的账本条目只做标记,不会出错)。
 */
class FileTriggerStore(
    private val file: File,
    private val conditionFile: File = File(file.parentFile, file.name + ".conditions"),
    private val groupFile: File = File(file.parentFile, file.name + ".groups"),
) : TriggerStore {
    /** 上一次完整落盘(sidecar 和主文件都写成)的内容;保存失败时内存回滚到这里(#501)。 */
    private data class Committed(val primaryHash: String?, val snapshot: TriggerSnapshot)

    private var committed = load()
    private var memory = MemoryTriggerStore(committed.snapshot)

    @Synchronized override fun upsert(trigger: TriggerDefinition) { memory.upsert(trigger); save() }
    @Synchronized fun edit(trigger: TriggerDefinition): Boolean = memory.edit(trigger).also { if (it) save() }
    @Synchronized override fun remove(id: String) { memory.remove(id); save() }
    @Synchronized override fun removeGroup(group: String): Int = memory.removeGroup(group).also { if (it > 0) save() }
    @Synchronized override fun removeGroupPrefix(prefix: String): Int = memory.removeGroupPrefix(prefix).also { if (it > 0) save() }
    @Synchronized override fun get(id: String) = memory.get(id)
    @Synchronized override fun all() = memory.all()
    @Synchronized override fun windows() = memory.windows()
    @Synchronized override fun claimDue(nowMs: Long, eligible: (TriggerDefinition) -> Boolean): List<TriggerWindow> =
        memory.claimDue(nowMs, eligible).also { if (it.isNotEmpty()) save() }
    @Synchronized override fun claimNow(id: String, nowMs: Long): TriggerWindow? =
        memory.claimNow(id, nowMs)?.also { save() }
    @Synchronized override fun mark(key: String, state: TriggerWindowState, reason: String?): Boolean =
        memory.mark(key, state, reason).also { if (it) save() }
    @Synchronized override fun retireDeliveredOneShots() { memory.retireDeliveredOneShots(); save() }

    private fun load(): Committed {
        var hash: String? = null
        val main = if (file.isFile) try {
            val bytes = file.readBytes()
            val snapshot = Json.decodeFromString<TriggerSnapshot>(bytes.toString(Charsets.UTF_8))
            hash = bytes.sha256()
            val states = readConditionSnapshot().forPrimary(hash)
            snapshot.copy(triggers = snapshot.triggers.map { it.withConditionState(states[it.id]) })
        } catch (_: Exception) {
            file.copyTo(File(file.parentFile, file.name + ".corrupt"), overwrite = true)
            TriggerSnapshot(emptyList(), emptyList())
        } else TriggerSnapshot(emptyList(), emptyList())
        // 主文件里带组名的(0.6.11 开发包曾写进主文件)照读;同 id 以 sidecar 为准
        val grouped = readGrouped()
        val ids = grouped.map { it.id }.toSet()
        return Committed(hash, main.copy(triggers = main.triggers.filter { it.id !in ids } + grouped))
    }

    private fun readConditionSnapshot(): ConditionPlanSnapshot {
        if (!conditionFile.isFile) return ConditionPlanSnapshot()
        return runCatching {
            CONDITION_JSON.decodeFromString<ConditionPlanSnapshot>(conditionFile.readText())
        }.getOrElse {
            conditionFile.copyTo(File(conditionFile.parentFile, conditionFile.name + ".corrupt"), overwrite = true)
            ConditionPlanSnapshot()
        }
    }

    private fun readGrouped(): List<TriggerDefinition> {
        if (!groupFile.isFile) return emptyList()
        return runCatching {
            CONDITION_JSON.decodeFromString<GroupedPlanSnapshot>(groupFile.readText()).plans.filter { !it.group.isNullOrBlank() }
        }.getOrElse {
            groupFile.copyTo(File(groupFile.parentFile, groupFile.name + ".corrupt"), overwrite = true)
            emptyList()
        }
    }

    /**
     * 一次提交:先写组计划 sidecar(整条计划只在这里,读时以它为准)和条件 sidecar(带本次和上一次主文件的哈希),最后才换主文件;主文件内容没变时 sidecar 的替换本身就是提交。
     * 任何一步失败:内存回滚到上次已提交的状态再抛出,调用方不会以为改成了,下一次保存也不会把半截的改动带出去。
     */
    private fun save() {
        val snapshot = memory.snapshot()
        try {
            val plain = snapshot.triggers.filter { it.group.isNullOrBlank() }
            val bytes = Json.encodeToString(snapshot.copy(triggers = plain.map { it.legacy() })).toByteArray(Charsets.UTF_8)
            val hash = bytes.sha256()
            val before = committed.primaryHash?.takeIf { it != hash }
            val grouped = snapshot.triggers.filter { !it.group.isNullOrBlank() }
            if (grouped.isNotEmpty() || groupFile.exists())
                writeAtomic(groupFile, CONDITION_JSON.encodeToString(GroupedPlanSnapshot(grouped)).toByteArray(Charsets.UTF_8))
            writeAtomic(conditionFile, CONDITION_JSON.encodeToString(ConditionPlanSnapshot(
                snapshot.conditionStates(), hash, before?.let { ConditionPlanVersion(it, committed.snapshot.conditionStates()) },
            )).toByteArray(Charsets.UTF_8))
            if (committed.primaryHash != hash || !file.isFile) writeAtomic(file, bytes)
            committed = Committed(hash, snapshot)
        } catch (e: Exception) {
            memory = MemoryTriggerStore(committed.snapshot)
            throw e
        }
    }

    private fun writeAtomic(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, target.name + ".tmp")
        FileOutputStream(temp).use { out -> out.write(bytes); out.fd.sync() }
        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
}
