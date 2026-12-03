package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.agenda.CycleCalculator
import ai.xianhuang.agent.core.agenda.CycleCareState
import ai.xianhuang.agent.core.agenda.CyclePredictionWindow
import ai.xianhuang.agent.core.agenda.CyclePrivacyMode
import ai.xianhuang.agent.core.agenda.CycleProfile
import ai.xianhuang.agent.core.agenda.CycleRecord
import ai.xianhuang.agent.core.agenda.InboxProposal
import ai.xianhuang.agent.core.agenda.ProposalState
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 超级日程扩展状态存储(生理周期记录/预测 + 群消息待确认收件箱 + 已忽略去重键 + 隐藏系统日历事件):
 * 按账号隔离存放在 `files/super-agenda-v1.json*`,并登记进 `AccountData.SEALED`。
 */
class SuperAgendaStore(
    private val file: File,
    initialAccountId: String? = null,
    trustedLegacyOwner: Boolean = false,
) {
    @Serializable
    data class Snapshot(
        val version: Int = 1,
        val accountId: String? = null,
        val cycle: CycleProfile = CycleProfile(),
        val cycleCare: CycleCareState = CycleCareState(),
        val proposals: List<InboxProposal> = emptyList(),
        val handledDedupKeys: Set<String> = emptySet(),
        val hiddenSystemEventKeys: Set<String> = emptySet(),
        /** 用户从「日程」页点晃儿引导气泡/入口去对话页的时刻(ms);为 null 表示尚未从日程页发起。 */
        val huangerBubblePendingSinceMs: Long? = null,
        /** 用户是否已跑通一次「日程 → 晃儿 → 创建一条日程/定时安排」闭环;完成后气泡不再冒出。 */
        val huangerLoopCompleted: Boolean = false,
    )

    private var accessible = true
    private var disk: Snapshot = load(file)
    private val _state = MutableStateFlow(disk)
    val state: StateFlow<Snapshot> = _state.asStateFlow()

    init {
        if (initialAccountId != null) {
            if (disk.accountId == null && trustedLegacyOwner) {
                disk = disk.copy(accountId = initialAccountId)
                save()
            } else {
                switchAccount(initialAccountId)
            }
        }
        _state.value = disk
    }

    @Synchronized
    fun switchAccount(id: String?) {
        if (disk.accountId == id && accessible) return
        accessible = false
        if (file.isFile) {
            val suffix = disk.accountId?.let(::ownerHash) ?: "legacy-${UUID.randomUUID()}"
            val archive = File(file.parentFile, "${file.name}.sealed-$suffix")
            if (archive.exists()) {
                archive.renameTo(File(file.parentFile, "${archive.name}.history-${UUID.randomUUID()}"))
            }
            file.renameTo(archive)
        }
        val archive = id?.let { File(file.parentFile, "${file.name}.sealed-${ownerHash(it)}") }
        val restored = archive?.takeIf { it.isFile }?.let(::load)?.takeIf { it.accountId == id }
        disk = restored ?: Snapshot(accountId = id)
        save()
        accessible = true
        if (restored != null) archive.delete()
        _state.value = disk
    }

    @Synchronized
    fun current(): Snapshot = if (accessible) disk else Snapshot()

    // ---------- 生理周期 ----------

    @Synchronized
    fun setCyclePrivacy(mode: CyclePrivacyMode) = mutate {
        it.copy(cycle = it.cycle.copy(privacy = mode))
    }

    @Synchronized
    fun toggleCyclePrivacy() = mutate {
        it.copy(cycle = it.cycle.copy(privacy = it.cycle.privacy.next()))
    }

    @Synchronized
    fun updateCycleConfig(enabled: Boolean, cycleDays: Int, periodDays: Int) = mutate {
        it.copy(
            cycle = it.cycle.copy(
                enabled = enabled,
                cycleDays = cycleDays.coerceIn(CycleCalculator.MIN_CYCLE_DAYS, CycleCalculator.MAX_CYCLE_DAYS),
                periodDays = periodDays.coerceIn(CycleCalculator.MIN_PERIOD_DAYS, CycleCalculator.MAX_PERIOD_DAYS),
            ),
        )
    }

    /** 记录或更新某天开始的经期(若已有相邻 3 天内的起点则更新它,否则新增)。 */
    @Synchronized
    fun logPeriodStart(date: LocalDate, endDate: LocalDate? = null, source: String = "manual", note: String? = null) = mutate { snap ->
        val startIso = date.toString()
        val endIso = endDate?.takeIf { !it.isBefore(date) }?.toString()
        val existingIdx = snap.cycle.records.indexOfFirst { r ->
            val d = CycleCalculator.parseDate(r.startDate)
            d != null && kotlin.math.abs(d.toEpochDay() - date.toEpochDay()) <= 3
        }
        val now = System.currentTimeMillis()
        val nextRecords = if (existingIdx >= 0) {
            snap.cycle.records.mapIndexed { i, r ->
                if (i == existingIdx) r.copy(startDate = startIso, endDate = endIso ?: r.endDate, source = source, note = note ?: r.note, updatedAtMs = now) else r
            }
        } else {
            snap.cycle.records + CycleRecord(
                id = UUID.randomUUID().toString(),
                startDate = startIso,
                endDate = endIso,
                source = source,
                note = note,
                updatedAtMs = now,
            )
        }
        snap.copy(
            cycle = snap.cycle.copy(
                enabled = true,
                privacy = if (snap.cycle.privacy == CyclePrivacyMode.Hidden) CyclePrivacyMode.Full else snap.cycle.privacy,
                records = nextRecords.sortedBy { it.startDate },
            ),
        )
    }

    /** 标记某次经期在 [date] 结束。 */
    @Synchronized
    fun logPeriodEnd(date: LocalDate) = mutate { snap ->
        val candidates = snap.cycle.records.mapNotNull { r ->
            CycleCalculator.parseDate(r.startDate)?.let { s -> s to r }
        }.filter { (s, _) -> !s.isAfter(date) && date.toEpochDay() - s.toEpochDay() <= 14 }
        val target = candidates.maxByOrNull { it.first }?.second ?: return@mutate snap
        val nextRecords = snap.cycle.records.map { r ->
            if (r.id == target.id) r.copy(endDate = date.toString(), updatedAtMs = System.currentTimeMillis()) else r
        }
        snap.copy(cycle = snap.cycle.copy(records = nextRecords))
    }

    @Synchronized
    fun removeCycleRecord(id: String) = mutate { snap ->
        snap.copy(cycle = snap.cycle.copy(records = snap.cycle.records.filterNot { it.id == id }))
    }

    @Synchronized
    fun saveExternalCycleSync(appLabel: String, windows: List<CyclePredictionWindow>) = mutate { snap ->
        snap.copy(
            cycle = snap.cycle.copy(
                enabled = true,
                externalWindows = windows,
                lastSyncedApp = appLabel,
                lastSyncedAtMs = System.currentTimeMillis(),
            ),
        )
    }

    @Synchronized
    fun saveCycleAndCare(profile: CycleProfile, care: CycleCareState) = mutate { snap ->
        snap.copy(cycle = profile, cycleCare = care)
    }

    // ---------- 待确认收件箱 ----------

    /** 合并新提炼的待确认候选(已处理或已存在的 dedupKey 不重复加入,上限保留最近 40 条)。 */
    @Synchronized
    fun mergeProposals(incoming: List<InboxProposal>) {
        if (incoming.isEmpty() || !accessible) return
        val known = disk.handledDedupKeys + disk.proposals.map { it.dedupKey }
        val fresh = incoming.filter { it.dedupKey !in known }
        if (fresh.isEmpty()) return
        mutate { snap ->
            snap.copy(proposals = (fresh + snap.proposals).distinctBy { it.dedupKey }.take(40))
        }
    }

    @Synchronized
    fun markProposalState(id: String, state: ProposalState): InboxProposal? {
        if (!accessible) return null
        val found = disk.proposals.firstOrNull { it.id == id } ?: return null
        mutate { snap ->
            snap.copy(
                proposals = snap.proposals.filterNot { it.id == id },
                handledDedupKeys = (snap.handledDedupKeys + found.dedupKey).toList().takeLast(300).toSet(),
            )
        }
        return found.copy(state = state)
    }

    @Synchronized
    fun hideSystemEvent(eventKey: String) = mutate { snap ->
        snap.copy(hiddenSystemEventKeys = (snap.hiddenSystemEventKeys + eventKey).toList().takeLast(500).toSet())
    }

    // ---------- 日程 → 晃儿 → 创建一条日程 新手引导气泡闭环 ----------

    /** 用户在「日程」页点击晃儿说话气泡或唤醒晃儿时记下起点时刻,等待晃儿创建出一条日程后收口闭环。 */
    @Synchronized
    fun markHuangerLoopStarted(nowMs: Long = System.currentTimeMillis()) = mutate { snap ->
        if (snap.huangerLoopCompleted) snap else snap.copy(huangerBubblePendingSinceMs = snap.huangerBubblePendingSinceMs ?: nowMs)
    }

    /**
     * 当晃儿创建了一条日程(`plan_add`)或定时任务(`schedule_task`)时调用:
     * 若此前用户已从「日程」页去过晃儿(处于待闭环态),则正式将闭环标为已完成,此后气泡不再冒出。
     */
    @Synchronized
    fun onHuangerCreatedScheduleItem(): Boolean {
        if (!accessible) return false
        val snap = disk
        if (snap.huangerLoopCompleted || snap.huangerBubblePendingSinceMs == null) return false
        mutate { it.copy(huangerLoopCompleted = true, huangerBubblePendingSinceMs = null) }
        return true
    }

    /**
     * 日程页兜底核对:若曾从日程页跳去晃儿(`huangerBubblePendingSinceMs != null`),且已有晚于该时刻由晃儿对话生成的日程条目,
     * 也自动完成闭环(覆盖进程重启或离线补写)。
     */
    @Synchronized
    fun reconcileHuangerLoopWithAgenda(items: List<ai.xianhuang.agent.core.agenda.AgendaItem>): Boolean {
        if (!accessible) return false
        val since = disk.huangerBubblePendingSinceMs ?: return false
        if (disk.huangerLoopCompleted) return false
        val createdByHuanger = items.any { item ->
            !item.deleted &&
                item.createdAtMs >= since &&
                item.threadId.isNotBlank() &&
                !item.threadId.startsWith("local-")
        }
        if (!createdByHuanger) return false
        mutate { it.copy(huangerLoopCompleted = true, huangerBubblePendingSinceMs = null) }
        return true
    }

    @Synchronized
    fun resetHuangerLoopForTest() = mutate { snap ->
        snap.copy(huangerLoopCompleted = false, huangerBubblePendingSinceMs = null)
    }

    private fun mutate(block: (Snapshot) -> Snapshot) {
        if (!accessible) return
        val next = block(disk)
        if (next == disk) return
        disk = next
        save()
        _state.value = disk
    }

    private fun save() {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(JSON.encodeToString(disk).toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        if (!tmp.renameTo(file)) {
            file.writeText(JSON.encodeToString(disk), Charsets.UTF_8)
            tmp.delete()
        }
    }

    companion object {
        const val FILE = "super-agenda-v1.json"
        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        private fun load(f: File): Snapshot = if (!f.isFile) Snapshot() else runCatching {
            JSON.decodeFromString(Snapshot.serializer(), f.readText(Charsets.UTF_8))
        }.getOrDefault(Snapshot())

        private fun ownerHash(id: String): String = java.security.MessageDigest.getInstance("SHA-256")
            .digest(id.toByteArray(Charsets.UTF_8))
            .take(8)
            .joinToString("") { "%02x".format(it) }
    }
}
