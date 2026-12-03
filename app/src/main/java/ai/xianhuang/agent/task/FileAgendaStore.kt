package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.agenda.*
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** One atomic account-owned cache + durable outbox. Files remain under AccountData's agenda.json* seal. */
class FileAgendaStore(private val file: File, initialAccountId: String? = null, trustedLegacyOwner: Boolean = false,
    private val beforeSave: () -> Unit = {}) : AgendaStore {
    private var accessible = true
    @Serializable private data class Disk(val version: Int = 2, val accountId: String? = null, val items: List<AgendaItem> = emptyList(), val creates: Map<String, AgendaItem> = emptyMap())
    private var disk = load(file)
    private var memory = MemoryAgendaStore(disk.items)
    private val _changes = MutableStateFlow(0)
    val changes: StateFlow<Int> get() = _changes
    val accountId: String? @Synchronized get() = disk.accountId
    val hasUnclaimedLegacy: Boolean get() = file.parentFile?.listFiles()?.any {
        it.name.startsWith(file.name + ".sealed-legacy-")
    } == true

    init {
        if (initialAccountId != null) {
            if (disk.accountId == null && trustedLegacyOwner) { disk = disk.copy(accountId = initialAccountId); save() }
            else switchAccount(initialAccountId)
        }
    }

    /** Never claim unowned legacy rows or move them to a newly logged in account. */
    @Synchronized fun switchAccount(id: String?) {
        if (disk.accountId == id && accessible) return
        accessible = false
        _changes.value++
        if (file.isFile) {
            val suffix = disk.accountId?.let(::ownerHash) ?: "legacy-" + java.util.UUID.randomUUID()
            val archive = File(file.parentFile, file.name + ".sealed-" + suffix)
            if (archive.exists()) check(archive.renameTo(File(file.parentFile, archive.name + ".history-" + java.util.UUID.randomUUID()))) {
                "agenda previous archive preservation failed"
            }
            check(file.renameTo(archive)) { "agenda archive failed" }
        }
        val archive = id?.let { File(file.parentFile, file.name + ".sealed-" + ownerHash(it)) }
        val restored = archive?.takeIf { it.isFile }?.let(::load)?.takeIf { it.accountId == id }
        disk = restored ?: Disk(accountId = id)
        memory = MemoryAgendaStore(disk.items)
        save()
        accessible = true
        if (restored != null) archive?.delete()
    }

    @Synchronized override fun all(): List<AgendaItem> = if (accessible) memory.all() else emptyList()
    @Synchronized override fun add(item: AgendaItem): Pair<AgendaItem, Boolean> = mutate {
        memory.add(item.copy(syncState = AgendaSyncState.PENDING)).also { if (it.second) save() }
    }
    @Synchronized override fun update(id: String, change: (AgendaItem) -> AgendaItem): AgendaItem? = mutate {
        memory.update(id) { change(it).copy(syncState = AgendaSyncState.PENDING) }?.also { save() }
    }
    @Synchronized override fun remove(id: String): Boolean = mutate { memory.remove(id).also { if (it) save() } }

    @Synchronized fun pending(owner: String): List<AgendaItem> = if (accessible && disk.accountId == owner)
        memory.snapshot().items.filter { it.syncState == AgendaSyncState.PENDING } else emptyList()

    @Synchronized fun createAttempt(owner: String, item: AgendaItem): AgendaItem {
        check(accessible) { "agenda account cache unavailable" }
        check(disk.accountId == owner)
        disk.creates[item.clientId]?.let { return it }
        val before = disk
        disk = disk.copy(creates = disk.creates + (item.clientId to item))
        try { save() } catch (e: Exception) { disk = before; throw e }
        return item
    }

    /** Compare entire sent revision: concurrent local edits must never be acknowledged by an old response. */
    @Synchronized fun acknowledge(owner: String, sent: AgendaItem, remote: AgendaItem) = mutate {
        if (disk.accountId != owner) return@mutate
        val rows = memory.snapshot().items
        val current = rows.firstOrNull { it.clientId == sent.clientId } ?: return@mutate
        val merged = if (remote.deleted) remote.copy(id = current.id, clientId = current.clientId, syncState = AgendaSyncState.SYNCED)
        else if (current == sent) remote.copy(id = current.id, kind = current.kind, runId = current.runId, explicitClientId = current.explicitClientId,
            reminderTriggerId = current.reminderTriggerId, syncState = AgendaSyncState.SYNCED)
        else current.copy(serverId = remote.serverId, serverVersion = remote.serverVersion)
        replace(rows.map { if (it.id == current.id) merged else it })
    }

    @Synchronized fun bindConflict(owner: String, sent: AgendaItem, remote: AgendaItem) = mutate {
        if (disk.accountId != owner) return@mutate
        replace(memory.snapshot().items.map { if (it.clientId == sent.clientId) it.copy(
            serverId = remote.serverId, serverVersion = remote.serverVersion, syncState = AgendaSyncState.CONFLICT) else it })
    }

    @Synchronized fun conflict(owner: String, sent: AgendaItem) = mutate {
        if (disk.accountId != owner) return@mutate
        replace(memory.snapshot().items.map { if (it.clientId == sent.clientId && !it.deleted)
            it.copy(syncState = AgendaSyncState.CONFLICT) else it })
    }

    /** Pull includes all history and tombstones; pending edits are retained visibly as conflicts. */
    @Synchronized fun mergeRemote(owner: String, remote: AgendaItem) = mutate {
        if (disk.accountId != owner) return@mutate
        val rows = memory.snapshot().items
        val local = rows.firstOrNull { it.clientId == remote.clientId }
        if (local == null) replace(rows + remote.copy(syncState = AgendaSyncState.SYNCED))
        else if ((remote.serverVersion ?: 0) > (local.serverVersion ?: 0)) {
            val next = when {
                remote.deleted -> remote.copy(id = local.id, syncState = AgendaSyncState.SYNCED)
                local.deleted -> local.copy(serverId = remote.serverId, serverVersion = remote.serverVersion)
                local.sameBusiness(remote) -> remote.copy(id = local.id, kind = local.kind, runId = local.runId,
                    explicitClientId = local.explicitClientId, reminderTriggerId = local.reminderTriggerId, syncState = AgendaSyncState.SYNCED)
                local.syncState != AgendaSyncState.SYNCED -> local.copy(serverId = remote.serverId,
                    serverVersion = remote.serverVersion, syncState = AgendaSyncState.CONFLICT)
                // 本机的提醒计划不上云:拉下来的那份没有这个字段,留着本机的
                else -> remote.copy(id = local.id, kind = local.kind, runId = local.runId, reminderTriggerId = local.reminderTriggerId, syncState = AgendaSyncState.SYNCED)
            }
            replace(rows.map { if (it.id == local.id) next else it })
        }
    }

    private fun replace(rows: List<AgendaItem>) { memory = MemoryAgendaStore(rows); save() }
    private inline fun <T> mutate(block: () -> T): T {
        check(accessible) { "agenda account cache unavailable" }
        val before = memory.snapshot()
        return try { block() } catch (e: Exception) { memory = MemoryAgendaStore(before.items); throw e }
    }
    private fun save() {
        beforeSave()
        val rows = memory.snapshot().items
        val unbound = rows.filter { it.serverId == null }.map { it.clientId }.toSet()
        val next = disk.copy(items = rows, creates = disk.creates.filterKeys { it in unbound })
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(temp).use { out -> out.write(JSON.encodeToString(next).toByteArray(Charsets.UTF_8)); out.fd.sync() }
        check(temp.renameTo(file)) { "agenda store rename failed" }
        disk = next
        _changes.value++
    }
    companion object {
        const val FILE = "agenda.json"
        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }
        private fun ownerHash(id: String): String = java.security.MessageDigest.getInstance("SHA-256")
            .digest(id.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        private fun load(file: File): Disk = if (!file.isFile) Disk() else try {
            JSON.decodeFromString<Disk>(file.readText())
        } catch (e: Exception) {
            file.copyTo(File(file.parentFile, file.name + ".corrupt"), overwrite = true)
            Disk()
        }
    }
}
