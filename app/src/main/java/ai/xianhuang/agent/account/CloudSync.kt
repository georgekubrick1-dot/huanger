package ai.xianhuang.agent.account

import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.memory.MemoryItem
import ai.xianhuang.agent.memory.MemoryRuntime
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * 记忆与个人技能同步到闲晃服务器(晃儿网关的 /sync);对话历史只留在本机,不上传同步。模型推理请求仍会发送所需的内容。
 * - 记忆整份上传;加密同步时先拉云端那份按条目合并([ai.xianhuang.agent.core.memory.MemorySync]),再推(两台设备各记各的不互相覆盖);
 *   老的明文路径仍是本机没有记忆时才用服务器那份恢复;
 * - 个人技能(已收下的,不含草稿)整份上传;服务器上有、本机没有的写回本机;
 * - 以前版本传上去的对话和附件,登录后请服务器删掉一次。
 * 没登录、断网时什么也不做,下次再补;失败不打扰用户。
 */
class CloudSync internal constructor(
    private val account: HuangerAccount,
    @Suppress("unused") private val conversations: () -> ConversationStore,
    private val memory: () -> MemoryRuntime,
    private val stateDir: File,
    @Suppress("unused") private val inbox: (String) -> File? = { null },
    /** 先问用户关卡的「以后都允许」(ADR 0030):默认只留本机;开了云端同步的会员随同步端到端加密上云(ADR 0048 D5),撤销也同步。 */
    private val askFirst: (() -> ai.xianhuang.agent.settings.AskFirstStore)? = null,
    /** 端到端加密(ADR 0048):有了它且账号已建密钥包时,所有类都加密上传;没有(单测、老后端)走原来的明文。 */
    private val e2e: E2eSync? = null,
    /** 「云端同步」开关(按账号,`RecordCloud.enabled`)。加密同步只在开着时做。 */
    private val syncOn: () -> Boolean = { true },
    /** 密码箱本机存储;为 null 时不同步密码箱。 */
    private val vault: (() -> ai.xianhuang.agent.vault.VaultStore?)? = null,
    /** 最近 30 天的对话是否都已以 schema 3 重传完(`RecordCloud.schema3Complete`);迁移收尾前要为 true。 */
    private val schema3Done: (String) -> Boolean = { false },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }
    private val itemsSerializer = ListSerializer(MemoryItem.serializer())
    private var jobs = listOf<Job>()
    /** 已请服务器删掉旧的云端对话(每个账号一次)。 */
    private val purgedFile = File(stateDir, "conversations-purged")

    @OptIn(FlowPreview::class)
    @Synchronized
    fun start() {
        if (jobs.isNotEmpty()) return
        jobs = listOf(
            // 登录 / 换账号时整体拉一次
            scope.launch {
                account.user.filterNotNull().distinctUntilChangedBy { it.accountId }.collectLatest {
                    // 先取一次权益(是否备份),再同步
                    runCatching { account.refreshPoints(); purgeRemoteConversations() }
                    runCatching { syncAll() }.onFailure { e -> Log.w(TAG, "initial sync failed", e) }
                }
            },
            scope.launch {
                val store = askFirst?.invoke() ?: return@launch
                // 免费用户、没开云端同步、没建密钥包:只留本机(ADR 0048 D5);开了同步的会员随同步加密上云
                store.entries.drop(1).debounce(2_000).collect { runCatching { if (encrypted()) pushSealed(ASK_KIND) } }
            },
            scope.launch {
                memory().memoryMarked.add { removed, revived -> markMemory(removed, revived) }
                memory().items().drop(1).debounce(3_000).collect { runCatching { if (encrypted()) pushSealed("memory") } }
            },
            scope.launch {
                memory().taskMemoryRemoved.add { ids -> tombstone(ids); scope.launch { runCatching { if (encrypted()) pushSealed(TASK_KIND) } } }
                memory().taskMemory().items.drop(1).debounce(5_000).collect { runCatching { if (encrypted()) pushSealed(TASK_KIND) } }
            },
            // 解开同步钥以后(新设备输入了恢复码、首次开通完)马上整体同步一次
            scope.launch {
                val e = e2e ?: return@launch
                e.state.drop(1).collect { if (it is E2eSync.State.Ready) runCatching { syncAll() }.onFailure { x -> Log.w(TAG, "e2e sync failed", x) } }
            },
            // 技能没有变化流:定时看一眼指纹,变了才传
            scope.launch {
                while (true) {
                    kotlinx.coroutines.delay(SKILL_CHECK_MS)
                    runCatching { if (encrypted()) { pushSealed("skills"); pushSealed(VAULT_KIND) } }
                }
            },
        )
    }

    /** 以前版本把对话和附件也传上去了:登录后请服务器删一次(只删云端,本机不动)。 */
    private fun purgeRemoteConversations() {
        val u = account.user.value ?: return
        if (runCatching { purgedFile.readText().trim() }.getOrNull() == u.accountId) return
        call(request("/sync/conversations").delete().build())
        stateDir.mkdirs()
        purgedFile.writeText(u.accountId)
    }

    /** 拉服务器上的记忆和技能:本机没有记忆时恢复;服务器上有、本机没有的技能写回。 */
    fun pull() {
        account.user.value ?: return
        // 本机记忆/技能不是当前账号的(换账号后没封存成的兜底情况):不推也不拉,免得串号
        if (!account.plainIsOurs()) return
        val mem = get("/sync/memory")
        val items = mem["items"]?.let { runCatching { json.decodeFromJsonElement(itemsSerializer, it) }.getOrNull() }.orEmpty()
        if (items.isNotEmpty()) memory().store().restoreIfEmpty(items)
        val skills = memory().skills()
        val remote = get("/sync/skills")["items"]?.jsonArray.orEmpty()
        for (e in remote) {
            val o = e.jsonObject
            val name = o["name"]?.jsonPrimitive?.contentOrNull ?: continue
            if (!ai.xianhuang.agent.core.skills.PersonalSkills.NAME.matches(name) || skills.get(name) != null) continue
            val md = o["markdown"]?.jsonPrimitive?.contentOrNull ?: continue
            val status = runCatching { ai.xianhuang.agent.core.skills.SkillStatus.valueOf(o["status"]?.jsonPrimitive?.contentOrNull ?: "active") }
                .getOrDefault(ai.xianhuang.agent.core.skills.SkillStatus.active)
            skills.put(ai.xianhuang.agent.core.skills.PersonalSkill(name, md, status, o["learnedFrom"]?.jsonPrimitive?.contentOrNull, null,
                o["createdAt"]?.jsonPrimitive?.long ?: System.currentTimeMillis(), emptyList(), source = o["source"]?.jsonPrimitive?.contentOrNull))
        }
    }

    // ---------- 端到端加密(ADR 0048,契约第 4、6 节) ----------

    /** 当前账号能用加密同步(开关开着、本机有对得上的 K)。 */
    private fun encrypted(): Boolean {
        val u = account.user.value ?: return false
        return syncOn() && e2e?.keys(u.accountId) != null
    }

    /**
     * 一次整体同步:先和服务端对密钥包状态。
     * - 加密账号且本机有 K:先拉(明文的迁移中副本、密文都合进本机),再把五类加密推上去;全部成功且在迁移中时请服务端删明文。
     * - 加密账号而本机没有 K:什么都不拉不推(等用户输入恢复码)。
     * - 账号还没建密钥包、后端没上:什么都不上传(只拉老版本的明文副本恢复本机);开通加密后再推。
     */
    @Synchronized fun syncAll() {
        val u = account.user.value ?: return
        if (!account.plainIsOurs()) return
        val e = e2e
        val state = if (e != null && syncOn()) runCatching { e.refresh(u.accountId) }.getOrElse { e.state.value } else null
        when (state) {
            is E2eSync.State.Ready -> {
                val keys = e!!.keys(u.accountId) ?: return
                try {
                    pullSealed(u.accountId, keys)
                    var ok = true
                    for (k in E2eSync.KINDS) ok = runCatching { pushSealed(k, keys) }.onFailure { x -> Log.w(TAG, "push $k failed: ${x.message}") }.isSuccess && ok
                    // 迁移收尾:五类都推上去、且最近 30 天的对话都已以 schema 3 重传完,才请服务端删明文
                    if (ok && state.migrating && schema3Done(u.accountId)) e.finishMigration(u.accountId)
                } finally { keys.wipe() }
            }
            is E2eSync.State.NeedsUnlock -> Unit
            // 加密账号的写入服务端一律拒收;没建包的账号照旧明文
            else -> {
                // 「以后都允许」不走明文:没加密时只留本机(ADR 0048 D5)
                // 没开通端到端加密前不上传(ADR 0048):只拉老版本留下的明文副本恢复本机,开通后再加密推上去
                runCatching { pull() }.onFailure { x -> Log.w(TAG, "plain pull failed", x) }
            }
        }
    }

    private fun pullSealed(acct: String, keys: E2eCodec.Keys) {
        val e = e2e ?: return
        pullMemory(acct, keys)
        pullSkills(acct, keys)
        (e.getBlob(acct, keys, TASK_KIND) as? E2eSync.Blob.Sealed)?.let { mergeTasks(it.inner) }
        (e.getBlob(acct, keys, ASK_KIND) as? E2eSync.Blob.Sealed)?.let { b ->
            val store = askFirst?.invoke() ?: return@let
            runCatching { ai.xianhuang.agent.settings.AskFirstStore.decode(buildJsonObject { put("version", 1); put("items", b.inner["entries"] ?: JsonArray(emptyList())) }) }
                .getOrNull()?.let(store::merge)
        }
        (e.getBlob(acct, keys, VAULT_KIND) as? E2eSync.Blob.Sealed)?.let { b -> mergeVault(acct, b.inner) }
    }

    /** 记忆:云端那份(迁移中的明文副本或密文)和本机按条目合并,两台设备各记的都留下(0.7.0.0 是本机非空就不动,随后整包盖掉云端)。 */
    private fun pullMemory(acct: String, keys: E2eCodec.Keys) {
        val e = e2e ?: return
        when (val b = e.getBlob(acct, keys, "memory")) {
            is E2eSync.Blob.Plain -> mergeMemory(b.body)
            is E2eSync.Blob.Sealed -> mergeMemory(b.inner)
            else -> Unit
        }
    }

    private fun pullSkills(acct: String, keys: E2eCodec.Keys) {
        val e = e2e ?: return
        when (val b = e.getBlob(acct, keys, "skills")) {
            is E2eSync.Blob.Plain -> restoreSkills(b.body)
            is E2eSync.Blob.Sealed -> restoreSkills(b.inner)
            else -> Unit
        }
    }

    private val memMarkFile = File(stateDir, "memory-sync-marks.json")

    /** 记忆的删除标记:`id → 时间`,正数忘掉、负数放回(见 MemorySync)。 */
    private fun memMarks(): Map<String, Long> = runCatching {
        json.parseToJsonElement(memMarkFile.readText()).jsonObject.mapValues { it.value.jsonPrimitive.long }
    }.getOrDefault(emptyMap())

    private fun saveMemMarks(m: Map<String, Long>) {
        stateDir.mkdirs(); memMarkFile.writeText(JsonObject(m.mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) }).toString())
    }

    private val memMarkLock = Any()

    private fun markMemory(removed: List<String>, revived: List<String>) {
        if (removed.isEmpty() && revived.isEmpty()) return
        val now = System.currentTimeMillis()
        synchronized(memMarkLock) { saveMemMarks(memMarks() + removed.associateWith { now } + revived.associateWith { -now }) }
    }

    private fun mergeMemory(o: JsonObject) {
        val store = memory().store()
        if (!store.reloadIfNeeded()) return
        val remote = o["items"]?.let { runCatching { json.decodeFromJsonElement(itemsSerializer, it) }.getOrNull() }.orEmpty()
        val remoteMarks = (o["tombstones"] as? JsonArray).orEmpty().mapNotNull { t ->
            val x = t as? JsonObject ?: return@mapNotNull null
            (x["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null) to (x["at"]?.jsonPrimitive?.long ?: return@mapNotNull null)
        }.toMap()
        // 标记的读、合并、写和条目的落盘放在同一把锁里:期间用户忘掉一条(回调也要这把锁)不会被这次合并盖回去
        store.mergeSync { local ->
            synchronized(memMarkLock) {
                val m = ai.xianhuang.agent.core.memory.MemorySync.merge(local, memMarks(), remote, remoteMarks, System.currentTimeMillis(), store.limit)
                saveMemMarks(m.marks)
                m.items
            }
        }
    }

    private fun restoreSkills(o: JsonObject) {
        val skills = memory().skills()
        for (e in o["items"]?.jsonArray.orEmpty()) {
            val x = e.jsonObject
            val name = x["name"]?.jsonPrimitive?.contentOrNull ?: continue
            if (!ai.xianhuang.agent.core.skills.PersonalSkills.NAME.matches(name) || skills.get(name) != null) continue
            val md = x["markdown"]?.jsonPrimitive?.contentOrNull ?: continue
            val status = runCatching { ai.xianhuang.agent.core.skills.SkillStatus.valueOf(x["status"]?.jsonPrimitive?.contentOrNull ?: "active") }
                .getOrDefault(ai.xianhuang.agent.core.skills.SkillStatus.active)
            skills.put(ai.xianhuang.agent.core.skills.PersonalSkill(name, md, status, x["learnedFrom"]?.jsonPrimitive?.contentOrNull, null,
                x["createdAt"]?.jsonPrimitive?.long ?: System.currentTimeMillis(), emptyList(), source = x["source"]?.jsonPrimitive?.contentOrNull))
        }
    }

    private val taskSerializer = ListSerializer(ai.xianhuang.agent.core.memory.TaskMemory.serializer())
    /**
     * 任务摘要的墓碑文件。它有自己的锁,不用本对象的锁:[syncAll] 整个同步期间都拿着本对象的锁,
     * 而删除回调是在 [MemoryRuntime] 的锁和摘要库的锁里面调进来的;两边互相等就死锁
     * (0.7.2.1 真机:「全部清除」撞上同步,进程整个卡住)。见 [TaskTombs]。
     */
    private val taskTombs = TaskTombs(File(stateDir, "task-memory-tombs.json"))

    private fun tombs(): Map<String, Long> = taskTombs.read()

    private fun tombstone(ids: List<String>) = taskTombs.add(ids, System.currentTimeMillis())

    private fun mergeTasks(inner: JsonObject) {
        val store = memory().taskMemory()
        if (!store.reloadIfNeeded()) return
        val remote = inner["items"]?.let { runCatching { json.decodeFromJsonElement(taskSerializer, it) }.getOrNull() }.orEmpty()
        val remoteTombs = inner["tombstones"]?.jsonArray.orEmpty().mapNotNull { t ->
            val o = t as? JsonObject ?: return@mapNotNull null
            (o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null) to (o["at"]?.jsonPrimitive?.long ?: return@mapNotNull null)
        }.toMap()
        // 墓碑的读、合并、写在墓碑自己的锁里一次做完(期间用户删的一条不会被这次写盖掉);摘要库的锁不在里面拿,免得和删除回调反着等
        val items = taskTombs.update { local ->
            val m = ai.xianhuang.agent.core.memory.TaskMemorySync.merge(store.items.value, local, remote, remoteTombs, System.currentTimeMillis(), store.limit)
            m.tombstones to m.items
        }
        store.replaceAll(items)
    }

    private fun mergeVault(acct: String, inner: JsonObject) {
        val store = vault?.invoke() ?: return
        val keyVpk = runCatching { store.syncVpk() }.getOrNull()
        val p = runCatching { VaultSyncPayload.parse(inner) }.getOrNull() ?: return
        val vpk = keyVpk ?: e2eVpk() ?: return
        if (p.vkid != E2eCodec.vkid(vpk)) return
        runCatching { store.mergeSync(p.entries.map { ai.xianhuang.agent.vault.VaultStore.SyncEntry(it.name, it.purpose, if (it.deleted) null else VaultSyncPayload.fromCloud(it.type, it.category), it.updatedAt, it.sealed) }, vpk, acct, System.currentTimeMillis()) }
            .onFailure { x -> Log.w(TAG, "vault merge failed: ${x.message}") }
    }

    /** 账号密钥包里的密码箱公钥(新设备还没接上密码箱时用)。 */
    private fun e2eVpk(): ByteArray? = e2e?.vaultPublicKey("")

    /** 各类加密整包的内层。 */
    private fun inner(kind: String): JsonObject? = when (kind) {
        "memory" -> memory().store().takeIf { it.available }?.let { buildJsonObject {
            put("items", json.encodeToJsonElement(itemsSerializer, it.items.value))
            put("tombstones", JsonArray(memMarks().entries.sortedBy { m -> m.key }.map { (id, at) -> buildJsonObject { put("id", id); put("at", at) } }))
        } }
        "skills" -> buildJsonObject {
            put("items", JsonArray(memory().skills().list().sortedBy { it.name }.map { s -> buildJsonObject {
                put("name", s.name); put("markdown", s.markdown); put("status", s.status.name)
                s.learnedFrom?.let { put("learnedFrom", it) }; s.source?.let { put("source", it) }; put("createdAt", s.createdAt)
            } }))
        }
        TASK_KIND -> memory().taskMemory().takeIf { it.reloadIfNeeded() }?.let { st -> buildJsonObject {
            put("items", json.encodeToJsonElement(taskSerializer, st.items.value))
            put("tombstones", JsonArray(tombs().map { (id, at) -> buildJsonObject { put("id", id); put("at", at) } }))
        } }
        ASK_KIND -> askFirst?.invoke()?.let { st -> buildJsonObject {
            put("entries", ai.xianhuang.agent.settings.AskFirstStore.encode(st.entries.value.values)["items"] ?: JsonArray(emptyList()))
        } }
        VAULT_KIND -> vault?.invoke()?.let { st ->
            val entries = runCatching { st.syncEntries() }.getOrNull() ?: return@let null
            val vpk = st.syncVpk() ?: return@let null
            VaultSyncPayload(0, E2eCodec.vkid(vpk), entries.map { e -> val (type, category) = VaultSyncPayload.toCloud(e.kind); VaultSyncPayload.Entry(e.name, e.purpose, type, category, e.updatedAt, e.sealed) }).json()
        }
        else -> null
    }

    private val lastSealed = ConcurrentHashMap<String, String>()

    /** 加密推一类(内容没变不推)。被更新的版本挡住时拉一次、合并、再推。 */
    internal fun pushSealed(kind: String, given: E2eCodec.Keys? = null) {
        val u = account.user.value ?: return
        if (!account.plainIsOurs() || !syncOn()) return
        if (!(account.cloudBackupPerk() || account.syncPerk.value)) return
        val e = e2e ?: return
        val keys = given ?: e.keys(u.accountId) ?: return
        try {
            if (lastSealed["${u.accountId}:$kind"] == (inner(kind) ?: return).toString()) return
            // 记忆、技能是整包存的,服务端只按时间取新的那份:推之前先拉云端那份并进本机,免得盖掉另一台设备刚推上去的
            when (kind) {
                "memory" -> pullMemory(u.accountId, keys)
                "skills" -> pullSkills(u.accountId, keys)
            }
            var body = inner(kind) ?: return
            if (!e.putBlob(u.accountId, keys, kind, body)) {
                pullSealed(u.accountId, keys)
                body = inner(kind) ?: return
                e.putBlob(u.accountId, keys, kind, body)
            }
            lastSealed["${u.accountId}:$kind"] = body.toString()
        } finally { if (given == null) keys.wipe() }
    }

    /** 「删除本账号云端副本」:五类一起删(不删密钥包)。 */
    fun deleteRemoteBlobs() {
        val e = e2e ?: return
        for (k in E2eSync.KINDS) runCatching { e.deleteBlob(k) }
        lastSealed.clear()
    }

    // ---------- HTTP ----------
    // 令牌由 HuangerAccount.http 带(过期时串行刷新;刷新被拒时账号自己退出登录)
    private fun request(path: String) = Request.Builder().url(HuangerAccount.base() + path)
        .header("User-Agent", "Huanger/${BuildConfig.VERSION_NAME}")

    private fun get(path: String): JsonObject = call(request(path).get().build())

    private fun call(req: Request): JsonObject = HuangerAccount.http.newCall(req).execute().use { r ->
        if (r.code == 401) error("signed out")
        if (!r.isSuccessful) error("HTTP ${r.code}")
        json.parseToJsonElement(r.body?.string().orEmpty().ifEmpty { "{}" }).jsonObject
    }

    private companion object {
        const val SKILL_CHECK_MS = 60_000L
        const val TASK_KIND = "task_memory"
        const val ASK_KIND = "ask_first"
        const val VAULT_KIND = "vault"
        const val TAG = "HuangerSync"
        val BIN_TYPE = "application/octet-stream".toMediaType()
        const val FILE_MAX = 32L shl 20
    }
}
