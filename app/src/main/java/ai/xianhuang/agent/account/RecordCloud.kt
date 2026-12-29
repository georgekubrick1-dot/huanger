package ai.xianhuang.agent.account

import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.record.ConversationArchive
import ai.xianhuang.agent.record.RecordArchiveReader
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * 同步开关按账号(各设备共用,存在服务端);开发者副本逐次授权。私人备份从不提交开发者副本。
 *
 * 对话备份按 v2 增量同步(时机与协议见 docs/dev/record-backup.md):
 * 对话停止后立即、或最后一次变化后 30 秒没有新变化时同步一次,一次一个对话,只上传服务端没有的 8 MiB 块。
 * 没有待同步的对话时不发任何同步请求。后端还没上 v2 时退回 v1 整份上传。
 */
class RecordCloud(private val app: HuangerApp, private val clock: () -> Long = System::currentTimeMillis) {
    private val prefs = app.getSharedPreferences("record-cloud-v1", 0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _status = MutableStateFlow("默认仅存本机")
    val status = _status.asStateFlow()
    private var job: Job? = null
    /** 同一时刻只同步一个对话(后台到期、立即同步、上报前补同步、删除云端副本共用)。 */
    private val backupLock = kotlinx.coroutines.sync.Mutex()
    private val installation = prefs.getString("installation", null) ?: UUID.randomUUID().toString().also {
        prefs.edit().putString("installation", it).commit()
    }
    private fun key() = app.account.user.value?.accountId?.let { "enabled:$it" }
    /**
     * 同步开关按账号存在云端(`/records/settings`,后写赢),同一账号的各台设备看到同一个值;这里是本机缓存。
     * 本机改了还没报上去时记 dirty:下一次对账先把本机的选择(带改动时刻)报上去,再采用服务端的结果。
     */
    val enabled: Boolean get() = key()?.let { prefs.getBoolean(it, false) } ?: false
    private val _enabledFlow = MutableStateFlow(false)
    /** [enabled] 的可观察版本(换账号、别的设备改了开关时跟着变)。 */
    val enabledFlow = _enabledFlow.asStateFlow()
    private fun atKey(account: String) = "enabledAt:$account"
    private fun dirtyKey(account: String) = "enabledDirty:$account"
    /** 这个进程里已经为哪个账号认领过无主对话。 */
    @Volatile private var claimedFor: String? = null

    /** 0.6.1 的「帮助改进晃儿」(experience)已删除:老版本存下的开关在这里清掉,App 不再有任何经验上传。 */
    init {
        val stale = prefs.all.keys.filter { it.startsWith("experience:") }
        if (stale.isNotEmpty()) prefs.edit().apply { stale.forEach(::remove) }.apply()
        // 旧版按整份指纹判断变化,增量同步不再用
        app.deleteSharedPreferences("record-cloud-fingerprints-v1")
    }

    /** 用户在这台设备上拨开关:先存本机并记 dirty,马上报给服务端(失败下一轮对账再报)。 */
    @Synchronized fun setEnabled(on: Boolean) {
        val account = requireNotNull(app.account.user.value?.accountId) { "请先登录" }
        prefs.edit().putLong(atKey(account), clock()).putBoolean(dirtyKey(account), true).commit()
        applyLocal(account, on)
        scope.launch { runCatching { reconcileSetting() } }
    }

    /** 把开关落到本机(缓存 + 副作用);[on] 与现值相同时不动。 */
    @Synchronized private fun applyLocal(account: String, on: Boolean) {
        val was = prefs.getBoolean("enabled:$account", false)
        val known = prefs.contains("enabled:$account")
        prefs.edit().putBoolean("enabled:$account", on).commit()
        if (app.account.user.value?.accountId == account) { _enabledFlow.value = on }
        // 没变,或这台设备第一次知道「关着」:不做副作用、不改状态文字
        if ((was == on && known) || (!known && !on)) return
        // 开启同步时,本机没有归属任何账号的旧对话一并归入当前账号(已归属别的账号的不动)
        if (on) app.conversations.claimUnowned(account)
        // 重开同步:不信本机的提交记录(云端副本可能已被删),每个对话和服务端对一次;哈希缓存留着
        syncStore.forgetSynced(account)
        schedule.clear()
        clearQuotaFull(account)
        // 刚开启:最近 30 天动过的对话逐个补一次(一次一个,之后只传变化)
        if (on && app.account.user.value?.accountId == account) seed(account)
        _status.value = if (on) "已开启，等待同步" else "已关闭，后续记录不再上传；云端副本未删除"
        wake.trySend(Unit)
    }

    /**
     * 和服务端对一次开关:本机有没报上去的改动就先报(带改动时刻,后写赢);服务端没设过就把本机的值(老版本存的)补报上去;
     * 其余采用服务端的值。网络失败抛出,调用方下一轮再试。
     */
    suspend fun reconcileSetting() = withContext(Dispatchers.IO) {
        settingLock.lock()
        try {
            val user = app.account.user.value ?: return@withContext
            val account = user.accountId
            val dirty = prefs.getBoolean(dirtyKey(account), false)
            val remote = call(request("/records/settings", user).get().build())
            val remoteOn = remote["syncEnabled"]?.jsonPrimitive?.booleanOrNull
            val result = if (dirty || remoteOn == null) {
                val body = buildJsonObject {
                    put("syncEnabled", prefs.getBoolean("enabled:$account", false))
                    prefs.getLong(atKey(account), 0L).takeIf { it > 0 }?.let { put("updatedAt", it) }
                }
                call(request("/records/settings", user).put(body.toString().toRequestBody("application/json".toMediaType())).build())
            } else remote
            if (app.account.user.value?.accountId != account) return@withContext
            noteServerMax(account, result["recordMaxBytes"]?.jsonPrimitive?.longOrNull)
            val on = result["syncEnabled"]?.jsonPrimitive?.booleanOrNull ?: return@withContext
            val at = result["updatedAt"]?.jsonPrimitive?.longOrNull ?: 0L
            synchronized(this@RecordCloud) {
                // 报的途中本机又拨过:不清 dirty,下一轮接着报
                if (prefs.getLong(atKey(account), 0L) <= at || !dirty) {
                    prefs.edit().putLong(atKey(account), at).putBoolean(dirtyKey(account), false).commit()
                    applyLocal(account, on)
                }
            }
        } finally { settingLock.unlock() }
    }
    private val settingLock = kotlinx.coroutines.sync.Mutex()

    /**
     * 服务端报的单条上限(`/records/settings` 的 `recordMaxBytes`,0.7.3.10 起的后端才有;老后端没有,[reported] 为 null)。
     * 记在本机,备份与上报按它和 App 自己的 200 MiB 取小的。上限变大时,之前因为超限跳过的对话重新排一次队。
     */
    @Synchronized private fun noteServerMax(account: String, reported: Long?) {
        val before = maxTotal(account)
        val key = "recordMax:$account"
        if (reported != null && reported > 0) prefs.edit().putLong(key, reported).commit() else prefs.edit().remove(key).commit()
        if (maxTotal(account) > before && enabled && app.account.user.value?.accountId == account) { seed(account); wake.trySend(Unit) }
    }
    private fun serverMax(account: String): Long? = prefs.getLong("recordMax:$account", 0L).takeIf { it > 0 }
    /** 这个账号现在一个对话最多能备份多大。 */
    private fun maxTotal(account: String): Long = RecordChunks.effectiveMaxTotal(serverMax(account))

    /**
     * 事件驱动,不轮询:对话变化与任务状态记进 [schedule],到期才同步;回前台补同步、按需拉取。
     * 没有待同步的对话时主循环停在 [wake] 上,不发请求。
     */
    @Synchronized fun start() {
        if (job != null) return
        // 本机删掉的对话记下来(按账号,持久):以后不再从别的设备拉回来,本机那份云端副本也删掉
        scope.launch {
            app.conversations.deletions.collect { id ->
                val user = app.account.user.value ?: return@collect
                val key = "tomb:${user.accountId}"
                prefs.edit().putStringSet(key, (prefs.getStringSet(key, emptySet()).orEmpty() + id).toSet()).apply()
                schedule.forget(id); syncStore.forget(user.accountId, id)
                if (enabled) runCatching { call(request("/records/backups/${snapshotId(id)}", user).delete().build()) }
            }
        }
        // 换账号(含登录、退出)时先按本机缓存显示,随后和服务端对一次;待同步的对话换成这个账号记下的
        scope.launch {
            app.account.user.collect { u ->
                _enabledFlow.value = u?.let { prefs.getBoolean("enabled:${it.accountId}", false) } ?: false
                synchronized(this@RecordCloud) {
                    // 先断开旧账号再清:清的是内存里的,旧账号存下的待同步集合留着,换回来还能补
                    pendingAccount = null
                    schedule.clear()
                    pendingAccount = u?.accountId
                    if (u != null) {
                        schedule.restore(prefs.getStringSet(pendingKey(u.accountId), emptySet()).orEmpty())
                        // 升级到增量同步后第一次启动:开着同步的账号把最近的对话补一次 v2 清单(只传服务端没有的块)
                        if (enabled && !prefs.getBoolean("v2Seeded:${u.accountId}", false)) {
                            seed(u.accountId); prefs.edit().putBoolean("v2Seeded:${u.accountId}", true).apply()
                        }
                    }
                }
                wake.trySend(Unit)
                if (u != null) { lastSetting = clock(); runCatching { reconcileSetting() } }
            }
        }
        // 对话有变化(新消息、正文、元数据):记成待同步,30 秒没有新变化才同步
        scope.launch {
            app.conversations.changes.collect { id -> if (enabled) { schedule.touched(id); wake.trySend(Unit) } }
        }
        // 任务每走一步(截图、运行事件、轨迹随步骤写入)都算变化;收尾(完成、失败、取消、中断)后立即同步
        scope.launch {
            val watching = HashMap<String, Job>()
            app.taskState.runs.collect { runs ->
                val live = runs.associateBy { it.key }
                for ((key, watcher) in watching.entries.toList()) if (key !in live) {
                    watcher.cancel(); watching.remove(key)
                    ended.remove(key)?.let { conv -> if (enabled) { schedule.stopped(conv); wake.trySend(Unit) } }
                }
                for (run in runs) if (run.key !in watching) {
                    ended[run.key] = run.conversationId
                    if (enabled) schedule.started(run.conversationId)
                    watching[run.key] = launch {
                        run.state.collect { state ->
                            if (!enabled) return@collect
                            if (state is ai.xianhuang.agent.core.agent.TaskState.Terminal) schedule.stopped(run.conversationId)
                            else schedule.touched(run.conversationId)
                            wake.trySend(Unit)
                        }
                    }
                }
            }
        }
        // 解开同步钥以后(新设备、重装后输入了恢复码)马上拉一次:解开前加密账号什么都不拉,不等 PULL_EVERY_MS 节流
        scope.launch {
            app.e2eSync.state.collect { st ->
                if (st is E2eSync.State.Ready && !e2eReady) {
                    e2eReady = true; lastPull = 0L
                    onSyncKeyReady()
                    maybePull()
                }
                else if (st !is E2eSync.State.Ready) e2eReady = false
            }
        }
        // 回到前台:补同步重启前没传完的、和服务端对一次开关(至少隔 30 秒)、按需拉取别的设备的对话
        scope.launch {
            app.foreground.visible.collect { visible ->
                if (!visible || app.account.user.value == null) return@collect
                if (clock() - lastSetting > SETTING_EVERY_MS) { lastSetting = clock(); runCatching { reconcileSetting() } }
                wake.trySend(Unit)
                maybePull()
            }
        }
        job = scope.launch {
            while (isActive) {
                val next = schedule.nextAt()?.let { maxOf(it, holdUntil) }
                if (next == null) { wake.receive(); continue }
                val wait = next - clock()
                if (wait > 0) { withTimeoutOrNull(wait) { wake.receive() }; continue }
                try { runDue() } catch (e: CancellationException) { throw e } catch (_: Exception) { delay(1_000) }
            }
        }
    }

    private fun pendingKey(account: String) = "pending:$account"
    @Volatile private var pendingAccount: String? = null
    @Volatile private var lastSetting = 0L
    /** 任务的 key → 对话编号:任务从列表里消失(收尾或被系统停掉)时按它触发「对话停止」。 */
    private val ended = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** 什么时候同步哪个对话,见 [RecordSyncSchedule];待同步集合按账号存在 prefs 里(重启后回前台补)。 */
    private val schedule = RecordSyncSchedule(clock) { ids ->
        pendingAccount?.let { prefs.edit().putStringSet(pendingKey(it), ids).apply() }
    }
    private val syncStore = RecordSyncStore(File(app.filesDir, "record-sync"))
    /** schema 3 的块缓存(含块钥):放 no_backup,整份用 `huanger-sync` 密钥库钥匙包着(契约 5.1)。 */
    private val e2eCacheCipher by lazy { ai.xianhuang.agent.settings.KeystoreKeyCipher(SyncKeyCache.ALIAS) }
    private fun e2eCacheFile(account: String, id: String): File {
        fun h(s: String) = E2eCodec.hex(E2eCodec.sha256(s.toByteArray()).copyOf(16))
        return File(app.noBackupFilesDir, "record-sync-e2e/${h(account)}/${h(id)}.bin")
    }
    private fun e2eCache(account: String, id: String): Map<String, E2eCachedFile> = runCatching {
        val f = e2eCacheFile(account, id)
        if (!f.isFile) emptyMap() else Json.decodeFromString(RecordE2e.cacheSerializer, String(e2eCacheCipher.decrypt(f.readBytes()), Charsets.UTF_8))
    }.getOrDefault(emptyMap())
    private fun saveE2eCache(account: String, id: String, cache: Map<String, E2eCachedFile>) {
        runCatching {
            val f = e2eCacheFile(account, id); f.parentFile!!.mkdirs()
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeBytes(e2eCacheCipher.encrypt(Json.encodeToString(RecordE2e.cacheSerializer, cache).toByteArray(Charsets.UTF_8)))
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }
    /** 块上传的本机节流(后端按账号每分钟 600 次)。 */
    private val pacer = BlobPacer(clock)
    /**
     * 被限流(429)后到这个时刻前所有对话都不同步:限流按账号算,换下一个对话也只会再撞一次 429。
     * 只在内存里;重启后先试一次,还限流就按新的 Retry-After 再等。
     */
    @Volatile private var holdUntil = 0L
    private fun hold(ms: Long) { holdUntil = maxOf(holdUntil, clock() + ms) }
    private val busy = AtomicInteger(0)
    private val _syncing = MutableStateFlow(false)
    /** 正在同步(后台到期或「立即同步」);界面据此显示进行中并禁用按钮。 */
    val syncing = _syncing.asStateFlow()
    private inline fun <T> markBusy(block: () -> T): T {
        _syncing.value = busy.incrementAndGet() > 0
        try { return block() } finally { _syncing.value = busy.decrementAndGet() > 0 }
    }

    /** 最近 [KEEP_DAYS] 天动过的、属于本账号的对话都记成待同步(立即到期,一次一个)。 */
    private fun seed(account: String) {
        pendingAccount = account
        schedule.restore(candidates(account))
    }

    private fun candidates(account: String): List<String> {
        val since = clock() - KEEP_DAYS * 86_400_000L
        return (app.conversations.list().map { it.id } + app.taskState.activeConversations.value).distinct().filter { id ->
            app.conversations.belongsTo(id, account) &&
                (app.taskState.run(id) != null || (app.conversations.rawJson(id)?.second ?: Long.MAX_VALUE) >= since)
        }
    }

    private fun memberStatus() { _status.value = MEMBER_STATUS }
    private fun syncedStatus() {
        _status.value = "最近同步：${java.text.SimpleDateFormat("M月d日 HH:mm", java.util.Locale.CHINA).format(java.util.Date(clock()))}"
    }

    /** 处理此刻到期的一个对话;失败的只让它自己退避,不阻塞其他对话。 */
    private suspend fun runDue() {
        val user = app.account.user.value
        if (user == null || !enabled) { schedule.clear(); return }
        if (!app.account.syncPerk.value) { memberStatus(); schedule.clear(); return }
        // 0.6.16.1 起云端空间满了由后端自动替换最早的备份,不再整个账号停 24 小时(旧版本留下的标记顺手清掉)
        clearQuotaFull(user.accountId)
        if (clock() < holdUntil) return
        if (claimedFor != user.accountId) { app.conversations.claimUnowned(user.accountId); claimedFor = user.accountId }
        val id = schedule.due().firstOrNull() ?: return
        when (val outcome = syncScheduled(id, user)) {
            // 没变(云端已是这份)时也要清掉上一次留下的「将重试」:开通前、或开 App 时同步钥状态还没对过时排队的对话,
            // 解开后核对一样就不再传,状态却一直停在「开通端到端加密后才会同步」(0.7.0.0 回归 g1-D3)
            is Outcome.Done -> if (!outcome.changed && staleRetry(_status.value)) syncedStatus() else if (outcome.changed) {
                syncedStatus()
                // 迁移中:最后一个对话以 schema 3 传完时,整体同步一次(推五类、请服务端删明文)
                val st = app.e2eSync.state.value
                if (st is E2eSync.State.Ready && st.migrating && schema3Complete(user.accountId)) runCatching { app.cloudSync.syncAll() }
            }
            Outcome.Skipped -> _status.value = "1 个对话超过大小上限未备份，可改用导出"
            Outcome.QuotaFull -> _status.value = QUOTA_FULL_STATUS
            is Outcome.Failed -> _status.value = "$RETRY_PREFIX${outcome.message}"
            Outcome.Stop -> Unit
        }
        evictedNotice()
    }

    private sealed interface Outcome {
        data class Done(val changed: Boolean) : Outcome
        data object Skipped : Outcome
        data class Failed(val message: String?) : Outcome
        /** 云端空间满了、后端也腾不出地方(单条太大、能替换的都受保护,或后端关了自动替换):只这个对话 24 小时后再试。 */
        data object QuotaFull : Outcome
        /** 会员失效、换账号:本轮不再继续。 */
        data object Stop : Outcome
    }

    /** 同步一个对话并按结果更新 [schedule]。经 [backupLock],同一时刻只有一个。 */
    private suspend fun syncScheduled(id: String, user: HuangerUser): Outcome = markBusy {
        val token = schedule.begin(id)
        try {
            if (!app.conversations.belongsTo(id, user.accountId)) { schedule.forget(id); return@markBusy Outcome.Done(false) }
            // 只同步最近 30 天动过的(正在跑的一定同步)
            val modified = app.conversations.rawJson(id)?.second ?: Long.MAX_VALUE
            if (app.taskState.run(id) == null && modified < clock() - KEEP_DAYS * 86_400_000L) { schedule.forget(id); return@markBusy Outcome.Done(false) }
            val changed = backupLock.withLock {
                if (!enabled || app.account.user.value?.accountId != user.accountId) return@markBusy Outcome.Stop
                syncConversation(id, user, force = false, token = null)
            }
            schedule.succeeded(id, token)
            Outcome.Done(changed)
        } catch (e: CancellationException) { throw e
        } catch (e: MemberRequired) { app.account.markSyncPerk(false); memberStatus(); schedule.clear(); Outcome.Stop
        } catch (e: QuotaExceeded) { schedule.failed(id, QUOTA_FULL_HOLD_MS); Outcome.QuotaFull
        } catch (e: E2ePending) { schedule.failed(id, E2E_PENDING_HOLD_MS); Outcome.Failed(e.message)
        } catch (e: RecordTooLarge) { lastFiles[id]?.let { rejected[id] = it }; skip(id, user); schedule.succeeded(id, token); Outcome.Skipped
        } catch (e: RecordTooLargeLocal) { skip(id, user); schedule.succeeded(id, token); Outcome.Skipped
        } catch (e: RateLimited) {
            val wait = e.retryAfterMs ?: RecordSyncSchedule.backoffMs(schedule.failures(id) + 1)
            schedule.failed(id, wait); hold(wait); Outcome.Failed(RATE_LIMITED)
        } catch (e: RecordHttpError) {
            // 清单被拒(bad chunks、size mismatch 等):多半是本机哈希缓存与文件对不上,丢掉缓存下次重算
            if (e.status == 400 && e.code == "invalid_record") syncStore.saveCache(user.accountId, id, emptyMap())
            schedule.failed(id); Outcome.Failed(e.message)
        } catch (e: RecordChangedDuringSync) {
            // 内容在算哈希和上传之间又变了(或大小、修改时间没变而内容变了):丢掉这个对话的哈希缓存,按新变化重新等 30 秒
            syncStore.saveCache(user.accountId, id, emptyMap())
            schedule.touched(id); Outcome.Failed(null)
        } catch (e: Exception) {
            schedule.failed(id)
            Outcome.Failed(e.message)
        }
    }

    /** 账号已加密、本机有 K,而这个对话上次不是以 schema 3 传的(超限跳过的除外)。 */
    private fun needsSchema3(last: SyncedState?): Boolean =
        app.e2eSync.state.value is E2eSync.State.Ready && last != null && !last.skipped && last.format != 3

    /**
     * 迁移收尾的前提(ADR 0048,`POST /sync/migration/finish` 之前):最近 [KEEP_DAYS] 天动过的本账号对话都已经以 schema 3 传上去
     * (或超限跳过)。没传完的顺手记成待同步,返回 false。
     */
    fun schema3Complete(account: String): Boolean {
        val left = candidates(account).filter { id ->
            val st = syncStore.synced(account, id)
            st == null || (!st.skipped && st.format != 3)
        }
        if (left.isEmpty()) return true
        if (enabled) { pendingAccount = account; schedule.restore(left); wake.trySend(Unit) }
        return false
    }

    /** 超过上限的对话:记下这份内容,不变就不再传。 */
    private fun skip(id: String, user: HuangerUser) {
        lastFiles[id]?.let { syncStore.saveSynced(user.accountId, id, SyncedState(null, it, format = 0, skipped = true)) }
    }
    private val lastFiles = java.util.concurrent.ConcurrentHashMap<String, List<RecordFile>>()
    /** 服务端回「record too large」拒掉的那份清单(只在内存里):本机以为放得下也不再拿同一份去试。 */
    private val rejected = java.util.concurrent.ConcurrentHashMap<String, List<RecordFile>>()

    /** 「立即同步」的结果(界面据此提示)。 */
    sealed interface SyncNowResult {
        data object UpToDate : SyncNowResult
        data class Synced(val count: Int) : SyncNowResult
        data class Partial(val synced: Int, val failed: Int, val message: String?) : SyncNowResult
        data class Unavailable(val message: String) : SyncNowResult
    }

    /**
     * 设置里的「立即同步」:对所有待同步、或内容有变化的对话立刻做一次增量同步(仍一次一个,不等 30 秒静默,不管退避)。
     * 内容没变的对话只在本机比对清单,不发请求;全都没变时返回 [SyncNowResult.UpToDate]。
     */
    suspend fun syncNow(): SyncNowResult = withContext(Dispatchers.IO) {
        val user = app.account.user.value ?: return@withContext SyncNowResult.Unavailable("请先登录")
        if (!enabled) return@withContext SyncNowResult.Unavailable("请先开启云端同步")
        if (!app.account.syncPerk.value) { memberStatus(); return@withContext SyncNowResult.Unavailable("云端同步是高级会员功能") }
        clearQuotaFull(user.accountId)
        if (clock() < holdUntil) return@withContext SyncNowResult.Unavailable("$RATE_LIMITED，请稍后再试")
        if (claimedFor != user.accountId) { app.conversations.claimUnowned(user.accountId); claimedFor = user.accountId }
        markBusy {
            val ids = (schedule.pendingIds() + candidates(user.accountId)).distinct()
            var synced = 0; var failed = 0; var skipped = 0; var full = 0; var message: String? = null
            for (id in ids) {
                if (!enabled || app.account.user.value?.accountId != user.accountId) break
                schedule.syncNow(id)
                when (val o = syncScheduled(id, user)) {
                    is Outcome.Done -> if (o.changed) synced++
                    Outcome.Skipped -> skipped++
                    Outcome.QuotaFull -> { failed++; full++ }
                    is Outcome.Failed -> { failed++; message = o.message ?: message; if (o.message == RATE_LIMITED) break }
                    Outcome.Stop -> return@withContext SyncNowResult.Unavailable(_status.value)
                }
            }
            // 「立即同步」顺带拉一次别的设备的对话更新(不等 PULL_EVERY_MS 节流,g1-D4)
            if (enabled && app.account.user.value?.accountId == user.accountId && pullLock.tryLock()) {
                try { lastPull = clock(); runCatching { pull() } } finally { pullLock.unlock() }
            }
            when {
                full > 0 && full == failed -> _status.value = QUOTA_FULL_STATUS
                failed > 0 -> _status.value = "$RETRY_PREFIX${message ?: "$failed 个对话"}"
                skipped > 0 -> _status.value = "$skipped 个对话超过大小上限未备份，可改用导出"
                else -> syncedStatus()
            }
            evictedNotice()
            when {
                failed > 0 -> SyncNowResult.Partial(synced, failed, message ?: QUOTA_FULL_STATUS.takeIf { full > 0 })
                synced == 0 -> SyncNowResult.UpToDate
                else -> SyncNowResult.Synced(synced)
            }
        }
    }

    /**
     * 把一个对话增量同步到云端,返回这次有没有上传(false = 与上次提交一样,一个请求都没发)。
     * [token] 非空时(上报流程)所有请求带这个令牌;[force] 为真时不信本机提交记录,先和服务端清单对一次。
     * 只在端到端加密开通后(同步钥已解开)以 schema 3 上传;没开通抛 [E2ePending],一个请求都不发。
     * 调用方持有 [backupLock]。
     */
    private suspend fun syncConversation(
        id: String, user: HuangerUser, force: Boolean, token: String?,
        onUpload: (Long, Long) -> Unit = { _, _ -> },
    ): Boolean {
        check(AccountData.plainIsOurs(app, user.accountId)) { "本机数据不属于当前账号" }
        // 没开通端到端加密前什么都不读、不发(连点数也不取),只排队。
        // 开 App 后还没和服务端对过同步钥状态(Unknown)时先对一次,不把已开通的账号当成没开通排队(g1-D3)
        if (app.e2eSync.state.value == E2eSync.State.Unknown) runCatching { app.e2eSync.refresh(user.accountId) }
        uploadGate(app.e2eSync.state.value)
        val account = user.accountId
        val maxTotal = maxTotal(account)
        // 上次因为超限跳过、而现在的上限放得下(上限调大了):当作没传过,重新传。服务端这一轮刚拒过的同一份内容不再试
        val last = syncStore.synced(account, id)?.takeUnless {
            it.skipped && rejected[id] != it.files && RecordChunks.problem(it.files, maxTotal) == null
        }
        val archive = ConversationArchive(app)
        // 先不带点数比对(取点数要发请求):其余文件都没变就到此为止
        val base = archive.sources(id, includePoints = false)
        val (plain, nextCache) = RecordChunks.manifest(base, syncStore.cache(account, id), clock())
        syncStore.saveCache(account, id, nextCache)
        val encoded = { files: List<RecordFile> -> files.map { it.copy(path = RecordChunks.encodePath(it.path)) } }
        // 迁移(ADR 0048):账号已加密而这份上次是明文(format 1/2)传的,内容没变也要以 schema 3 重传一次
        val reupload = needsSchema3(last)
        if (!force && !reupload && last != null && RecordChunks.same(last.files.filter { it.path != POINTS }, encoded(plain))) return false
        val points = app.account.conversationPoints(id)
        val pointsSource = archive.sources(id, points, includePoints = true).first { it.path == POINTS }
        val sources = base + pointsSource
        val files = encoded(RecordChunks.manifest(listOf(pointsSource), emptyMap(), clock()).first + plain).sortedBy { it.path }
        lastFiles[id] = files
        if (!force && !reupload && last != null && RecordChunks.same(last.files, files)) return false
        currentCoroutineContext().ensureActive()
        check(app.account.user.value?.accountId == account) { "账号已切换" }
        val ctx = currentCoroutineContext()
        // 端到端加密(ADR 0048):账号已建密钥包时只走 schema 3;本机没有 K 时不传(服务端会拒收明文)
        when (val st = app.e2eSync.state.value) {
            is E2eSync.State.Ready -> {
                val keys = app.e2eSync.keys(account) ?: throw IllegalStateException("同步钥未解开")
                try {
                    val (e2eFiles, nextE2e) = RecordE2e.files(keys, account, sources, e2eCache(account, id), clock())
                    saveE2eCache(account, id, nextE2e)
                    val manifest = E2eManifest(conversation = id, device = android.os.Build.MODEL, files = e2eFiles)
                    val bySource = sources.associateBy { it.path }
                    val result = try {
                        RecordV3Sync(v2Api(token), keys, account, clock, maxTotal) { ctx.ensureActive(); pacer.acquire() }
                            .sync(snapshotId(id), manifest, bySource, last.takeIf { it?.format == 3 }, app.conversations.pinnedAt(id) != null, force) { sent, total ->
                                ctx.ensureActive(); onUpload(sent, total)
                            }
                    } catch (e: E2eKeyMismatch) { app.e2eSync.keyChanged(account); throw e }
                    return when (result) {
                        RecordV2Sync.Result.Unchanged -> false
                        is RecordV2Sync.Result.Committed -> {
                            evictedSince.addAndGet(result.evicted)
                            check(app.account.user.value?.accountId == account) { "账号已切换" }
                            syncStore.saveSynced(account, id, SyncedState(result.revision, result.files, format = 3))
                            true
                        }
                    }
                } finally { keys.wipe() }
            }
            // 没开通端到端加密(还没建密钥包、同步钥没解开、后端没上新接口)时一律不上传,只排队;开通后以 schema 3 加密上传
            else -> throw E2ePending()
        }
    }

    private fun v2Api(token: String?) = OkHttpRecordV2Api(HuangerAccount.http, ossHttp, HuangerAccount.endpoints::huanger, HuangerAccount.USER_AGENT, token)

    /** 下载块时跳去 OSS 用的客户端:不带令牌拦截器(签名地址自带授权),不会把 Authorization 带到 OSS。 */
    private val ossHttp by lazy {
        HuangerAccount.plainHttp.newBuilder().callTimeout(0, java.util.concurrent.TimeUnit.MILLISECONDS)
            .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS).build()
    }

    /** 后端空间满了为放下新内容替换掉的最早的云端备份条数,攒到下一次更新状态时提示一次。 */
    private val evictedSince = AtomicInteger(0)

    /** 有云端备份被替换掉时,在同步状态里提示一次「已替换 N 条最早的云端备份」(之后的状态照常覆盖它)。 */
    private fun evictedNotice() {
        val n = evictedSince.getAndSet(0)
        if (n > 0) _status.value = evictedStatus(n, _status.value)
    }

    /** 还没开通端到端加密(ADR 0048):对话不上传,留在队列里,开通后再传。 */
    class E2ePending : IllegalStateException("开通端到端加密后才会同步")

    /** 后端说这个账号不是高级会员(对话同步是会员权益;写入回 403 member_required)。 */
    class MemberRequired : IllegalStateException("需要高级会员")
    /** 后端 400 invalid_record「quota exceeded」:这个账号的云端备份总量已满,且后端腾不出地方给这一条。 */
    class QuotaExceeded : IllegalStateException("云端备份空间已满")
    /** 后端 400 invalid_record「record too large」:单条超过服务端上限,内容不变就不再传。 */
    class RecordTooLarge : IllegalStateException("超过云端单条上限")

    /** 0.6.16 及以前配额满时整个账号停 24 小时的标记;0.6.16.1 起不再写,遇到就清掉。 */
    private fun clearQuotaFull(account: String) {
        if (prefs.contains("quotaFullAt:$account")) prefs.edit().remove("quotaFullAt:$account").apply()
    }

    private fun snapshotId(conversation: String) = UUID.nameUUIDFromBytes("$installation:$conversation".toByteArray()).toString()

    /** 晃儿接口 `根地址/v1/huanger/records/…`;业务令牌与设备头由 [HuangerAccount.http] 带。[user] 只用来核对没换账号。 */
    @Suppress("UNUSED_PARAMETER")
    private fun request(path: String, user: HuangerUser) = Request.Builder()
        .url(HuangerAccount.endpoints.huanger(path)).header("User-Agent", HuangerAccount.USER_AGENT)
    private fun call(req: Request): JsonObject = HuangerAccount.http.newCall(req).execute().use {
        if (it.code == 403 && req.method == "PUT" && it.peekBody(4096).string().contains("member_required")) throw MemberRequired()
        if (it.code == 400) invalidRecord(it.peekBody(4096).string())?.let { e -> throw e }
        if (it.code == 429) throw RateLimited(retryAfterMs(it.header("Retry-After")) ?: retryAfterSecMs(it.peekBody(4096).string()))
        check(it.isSuccessful) { "HTTP ${it.code}" }
        Json.parseToJsonElement(it.body!!.string()).jsonObject
    }
    /**
     * 给开发者的副本(只有 [uploadDeveloper] 用):代打电话的号码遮住中间几位,别的原样。
     * 在 `cacheDir` 下用临时 `.zip` 流式生成归档(调用方负责 `finally` 删除):
     * 避免把几十上百 MiB 对话整份放进 `ByteArrayOutputStream`,同时解压超 512 MiB / 条目超 10,000 时抛出可区分的本地超限异常。
     */
    private suspend fun archiveToTempFile(id: String): File {
        val points = app.account.conversationPoints(id)
        return createArchiveTempFile(app.cacheDir) { out ->
            ConversationArchive(app).save(id, out, points, maskCalled = true)
        }
    }

    /**
     * 整包上传(后端没有分块接口时的退路):先在磁盘上校验压缩后 zip `<= 40 MiB`([LEGACY_DEVELOPER_ZIP_MAX_BYTES]),
     * 再按流式 Base64 JSON 发出,绝不整块读进堆内存。
     */
    private suspend fun put(kind: String, id: String, zipFile: File, user: HuangerUser, consent: String, conversation: String? = null, reporting: Boolean = false, token: String? = null, onProgress: (DeveloperReportProgress) -> Unit = {}): Int {
        checkCompressedZipSize(zipFile, LEGACY_DEVELOPER_ZIP_MAX_BYTES)
        // 只备份当前账号自己的数据(本机明文不是它的就不传,免得串号)
        check(AccountData.plainIsOurs(app, user.accountId)) { "本机数据不属于当前账号" }
        val body = streamingArchiveJsonBody(zipFile, consent, conversation)
        val builder = request("/records/$kind/$id", user)
        if (token != null) builder.header("Authorization", "Bearer $token")
        val req = builder.put(body).build()
        if (reporting) {
            currentCoroutineContext().ensureActive()
            check(app.account.user.value?.accountId == user.accountId) { "账号已切换" }
            try {
                onProgress(DeveloperReportProgress(DeveloperReportProgress.Stage.Uploading, totalBytes = requireNotNull(req.body).contentLength()))
                val response = ReportRequest.execute(HuangerAccount.http, req, "upload_$kind") { sent, total ->
                    onProgress(DeveloperReportProgress(DeveloperReportProgress.Stage.Uploading, sent, total))
                    if (total >= 0 && sent == total) onProgress(DeveloperReportProgress(DeveloperReportProgress.Stage.Confirming))
                }
                check(response["ok"] == JsonPrimitive(true) && response["stored"] == JsonPrimitive(true) &&
                    (response["id"] as? JsonPrimitive)?.contentOrNull == id) { "Invalid upload confirmation" }
                return OkHttpRecordV2Api.evicted(response)
            }
            catch (e: ReportRequestException) {
                if (kind == "backups" && e.status == 403 && e.code == "member_required") throw MemberRequired()
                throw e
            }
        } else return OkHttpRecordV2Api.evicted(call(req))
    }

    /** Called only by an explicit confirmation for this one conversation. No retry or background submission. */
    private suspend fun uploadDeveloper(id: String, expectedAccount: String, auth: ReportAuth, onProgress: (DeveloperReportProgress) -> Unit): String = withContext(Dispatchers.IO) {
        val user = requireNotNull(app.account.user.value) { "请先登录" }
        check(user.accountId == expectedAccount) { "账号已切换，请重新授权" }
        auth.check()
        onProgress(DeveloperReportProgress(DeveloperReportProgress.Stage.Preparing))
        val zipFile = archiveToTempFile(id)
        try {
            check(app.account.user.value?.accountId == user.accountId) { "账号已切换" }
            check(AccountData.plainIsOurs(app, user.accountId)) { "本机数据不属于当前账号" }
            // 0.7.3.10:先走分块上传(8 MiB 一块,上限 200 MiB 与服务端单条上限取小的);没传完的回执记在本机,下次接着传
            val pending = "devUpload:${user.accountId}:$id"
            // 令牌按 ReportAuth 的规矩取:每个请求前确认还是这个账号、快过期先刷新;回 401 换新令牌重发一次
            val chunked = DeveloperChunkedUpload(
                HuangerAccount.http, HuangerAccount.endpoints::huanger, HuangerAccount.USER_AGENT,
                token = { auth.fresh(REPORT_REQUEST_MARGIN_MS) },
                renew = { used -> app.account.session.refreshAfter(used)?.also { auth.check() } },
            ).upload(
                zipFile, id, developerZipMax(serverMax(user.accountId)), resume = prefs.getString(pending, null),
                onReceipt = { prefs.edit().putString(pending, it).commit() },
                checkActive = { auth.check() },
                onProgress = onProgress,
            )
            if (chunked != null) { prefs.edit().remove(pending).apply(); return@withContext chunked }
            // 后端没有分块接口(老后端,或运行开关关着):退回整包上传,超过 40 MiB 的在 put 里直接提示超限
            prefs.edit().remove(pending).apply()
            val receipt = UUID.randomUUID().toString()
            // 打包可能花了不少时间、上传本身也可能要几分钟:发出前按上传要用的时长换新令牌,被拒(401)就换新令牌、用同一份归档重传一次
            auth.call(REPORT_UPLOAD_MARGIN_MS) { token ->
                put("developer", receipt, zipFile, user, "developer-once-v1", conversation = id, reporting = true, token = token, onProgress = onProgress)
            }
            receipt
        } finally {
            zipFile.delete()
        }
    }

    /**
     * 「上报问题」(0.6.9,后端 docs/huanger-dev-reports.md)。开着云端同步([enabled])时不再传整份记录:先把这一个对话
     * 增量同步到最新(没变就不传),再只发上报请求;服务端从云端副本复制,云端还没有时回 409 not_synced,补传一次后重报。
     * 没开同步、会员失效或个人备份配额满时走单次授权上传([uploadDeveloper]),再带回执上报。只在用户确认后调用。
     */
    suspend fun reportDeveloper(id: String, description: String, expectedAccount: String, appVersion: String, onProgress: (DeveloperReportProgress) -> Unit = {}, again: Boolean = false): DevReport = withContext(Dispatchers.IO) {
        val user = requireNotNull(app.account.user.value) { "请先登录" }
        check(user.accountId == expectedAccount) { "账号已切换，请重新授权" }
        val auth = ReportAuth(expectedAccount)
        check(app.account.user.value?.accountId == expectedAccount) { "账号已切换" }
        onProgress(DeveloperReportProgress(DeveloperReportProgress.Stage.Waiting))
        reportJournal.singleFlight {
            fun checkAccount() = auth.check()
            checkAccount()
            check(app.conversations.belongsTo(id, expectedAccount)) { "此对话不属于当前账号" }
            // 上报过且之后没有新进展:原样返回旧结果;有新轮次/新运行记录,或用户确认了「再报一次」([again])时
            // 换新 clientKey,作为新的一条再报
            reportJournal.begin(expectedAccount, id, reportProgress(id), force = again)?.let { return@singleFlight it }
            val clientKey = reportJournal.clientKey(expectedAccount, id)
            // 0.6.19 起(ADR 0048)云端副本端到端加密、服务端解不开:不再复用云副本,一律单条明文开发者副本上传后再登记
            val report = DeveloperReportSubmission().submit(id, false,
                reportJournal.receipt(expectedAccount, id), ::checkAccount,
                sync = { syncOne(id, user, it, auth, onProgress) },
                upload = { uploadDeveloper(id, expectedAccount, auth, onProgress) },
                saveReceipt = { reportJournal.saveReceipt(expectedAccount, id, it) },
                send = { receipt ->
                    onProgress(DeveloperReportProgress(DeveloperReportProgress.Stage.Confirming))
                    val body = DevReports.body(id, description, appVersion, clientKey, receipt)
                    val parsed = auth.call(REPORT_REQUEST_MARGIN_MS) { token ->
                        val req = request("/dev-reports", user).header("Authorization", "Bearer $token").post(body.toString().toRequestBody("application/json".toMediaType())).build()
                        ReportRequest.execute(HuangerAccount.http, req, "submit_report")
                    }
                    DevReports.parse(parsed, receipt == null, receipt)
                })
            currentCoroutineContext().ensureActive(); checkAccount()
            reportJournal.confirm(expectedAccount, id, report)
            report
        }
    }

    /**
     * 上报流程用的登录令牌。原来发起时取一次、整个流程(打包、上传、登记)都写死用它,请求又自己带了 Authorization,
     * [ai.xianhuang.agent.core.biz.BizAuthInterceptor] 不替它刷新:访问令牌只有 15 分钟,开始时快到期、或大记录打包加上传拖久了,
     * 服务端收完再验就回 401 unauthorized,界面报「当前登录或授权未通过」,其实登录态好好的。
     * 现在仍只认发起时那个账号([account],换了账号或退出登录照旧中止),但每个请求发出前按它要用的时长换新令牌([fresh]),
     * 被拒(401)时换新令牌重发一次([call])。
     */
    internal inner class ReportAuth(private val account: String) {
        @Volatile var token: String = requireNotNull(app.account.submissionToken(account)) { "请先登录" }
            private set

        /** 还是发起时那个账号、还登录着。 */
        fun check() {
            check(app.account.user.value?.accountId == account && app.account.session.peekAccessToken() != null) { "账号或登录状态已切换" }
        }

        /** 这次请求要用 [marginMs] 这么久:手里的令牌撑不到就先刷新,再按账号取一次(账号变了抛错)。 */
        fun fresh(marginMs: Long): String {
            check()
            val session = app.account.session
            val left = session.accessTokenValidForMs()
            val current = session.peekAccessToken()
            if (left != null && current != null && left < marginMs) session.refreshAfter(current)
            token = requireNotNull(app.account.submissionToken(account)) { "请先登录" }
            check()
            return token
        }

        /** 用新鲜令牌发一次;回 401 时换新令牌再发一次(只一次)。刷新失败或拿到的还是同一个,原样抛出这次的 401。 */
        suspend fun <T> call(marginMs: Long, block: suspend (String) -> T): T {
            val first = fresh(marginMs)
            try {
                return block(first)
            } catch (e: ReportRequestException) {
                if (e.status != 401) throw e
                currentCoroutineContext().ensureActive()
                val again = app.account.session.refreshAfter(first)
                if (again == null || again == first) throw e
                check()
                token = again
                return block(again)
            }
        }
    }

    private val reportJournal = DeveloperReportJournal(
        read = { prefs.getString("report-v3:$it", null) },
        write = { key, value -> check(prefs.edit().putString("report-v3:$key", value).commit()) },
    )
    fun confirmedReport(account: String, conversation: String): DevReport? = reportJournal.confirmed(account, conversation)
    /** 最近一条确认过的上报(界面「已上报问题」显示它的会话 ID)。 */
    fun latestReport(account: String, conversation: String): DevReport? = reportJournal.latest(account, conversation)
    /** 这段对话相对上次上报有没有新进展,读本机对话文件,需在 IO 线程调。 */
    internal fun reportAgain(account: String, conversation: String): ReportAgain =
        reportJournal.again(account, conversation, reportProgress(conversation))
    private fun reportProgress(conversation: String): String {
        val turns = app.conversations.turns(conversation, includeRunning = true)
        val live = app.taskState.run(conversation)
        val records = ai.xianhuang.agent.record.RunRecordLink.recordIds(
            turns.flatMap { listOfNotNull(it.runId) + it.stageRuns } + listOfNotNull(live?.runId?.value), app.runStore)
        return ReportProgress.of(turns, live?.key, ReportProgress.recordBytes(File(app.filesDir, "runs"), records))
    }
    fun hasPartialReport(account: String, conversation: String): Boolean =
        reportJournal.receipt(account, conversation) != null && confirmedReport(account, conversation) == null

    /**
     * 「上报问题」前把这一个对话的云端副本增量补到最新:没变就不传;[force](服务端回 409 not_synced 后)先和服务端清单对一次。
     * 会员资格失效抛 [MemberRequired]、配额满抛 [QuotaExceeded](由 [DeveloperReportSubmission] 改走单次上传);
     * 其余接口错误换成阶段 upload_backups 的 [ReportRequestException],界面只显示安全诊断。
     */
    private suspend fun syncOne(id: String, user: HuangerUser, force: Boolean, auth: ReportAuth, onProgress: (DeveloperReportProgress) -> Unit) {
        check(app.conversations.belongsTo(id, user.accountId)) { "此对话不属于当前账号" }
        onProgress(DeveloperReportProgress(DeveloperReportProgress.Stage.Preparing))
        onProgress(DeveloperReportProgress(DeveloperReportProgress.Stage.Waiting))
        markBusy {
            backupLock.withLock {
                check(app.account.user.value?.accountId == user.accountId) { "账号已切换" }
                val pending = schedule.begin(id)
                try {
                    // 执行中的对话可能在算哈希和上传之间又写了一步:丢掉缓存重算,最多再试两次
                    var attempt = 0
                    var changed: Boolean? = null
                    while (changed == null) {
                        try {
                            changed = syncConversation(id, user, force, auth.fresh(REPORT_UPLOAD_MARGIN_MS)) { sent, total ->
                                onProgress(DeveloperReportProgress(DeveloperReportProgress.Stage.Uploading, sent, total))
                            }
                        } catch (e: RecordChangedDuringSync) {
                            if (++attempt > 2) throw e
                            syncStore.saveCache(user.accountId, id, emptyMap())
                        }
                    }
                    if (changed == true) onProgress(DeveloperReportProgress(DeveloperReportProgress.Stage.Confirming))
                } catch (e: MemberRequired) {
                    if (runCatching { auth.check() }.isSuccess) app.account.markSyncPerk(false)
                    throw e
                } catch (e: QuotaExceeded) { schedule.failed(id, QUOTA_FULL_HOLD_MS); throw e
                } catch (e: E2ePending) { throw e
                } catch (e: RecordHttpError) { throw ReportRequestException("upload_backups", e.status, e.code, e.requestId)
                } catch (e: RateLimited) { e.retryAfterMs?.let(::hold); throw ReportRequestException("upload_backups", 429, "rate_limited", null)
                } catch (e: ReportRequestException) { throw e
                } catch (e: java.io.IOException) { throw ReportRequestException("upload_backups", null, "network", null) }
                currentCoroutineContext().ensureActive()
                auth.check()
                schedule.succeeded(id, pending)
            }
        }
    }

    /** 被限流(429):[retryAfterMs] 是服务端 Retry-After 给的等待时间,没给为 null。 */
    class RateLimited(val retryAfterMs: Long?) : IllegalStateException("HTTP 429")

    /**
     * 删掉这个账号在 [kind] 下的全部云端记录,逐条 DELETE。被限流(429)时按 Retry-After(没给就指数退避)等一会儿重试同一条,
     * 不中断整批;同一条连续限流 [DELETE_MAX_RETRIES] 次才放弃。[onProgress] 每删完一条报一次(已删, 总数)。
     */
    suspend fun deleteRemote(kind: String, onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): Int = withContext(Dispatchers.IO) {
        require(kind == "backups" || kind == "developer")
        if (kind == "backups" && enabled) setEnabled(false)
        val user = requireNotNull(app.account.user.value) { "请先登录" }
        if (kind == "backups") clearQuotaFull(user.accountId)
        backupLock.lock()
        try {
            val items = call(request("/records/$kind", user).get().build())["items"]!!.jsonArray
            var count = 0
            onProgress(0, items.size)
            for (item in items) {
                check(app.account.user.value?.accountId == user.accountId) { "账号已切换" }
                val id = item.jsonObject["id"]!!.jsonPrimitive.content
                require(Regex("[A-Za-z0-9_-]{1,80}").matches(id))
                var attempt = 0
                while (true) {
                    try { call(request("/records/$kind/$id", user).delete().build()); break }
                    catch (e: RateLimited) {
                        attempt++
                        if (attempt > DELETE_MAX_RETRIES) throw e
                        kotlinx.coroutines.delay(deleteBackoffMs(e.retryAfterMs, attempt))
                    }
                }
                count++
                onProgress(count, items.size)
            }
            if (kind == "backups") {
                syncStore.forgetSynced(user.accountId)
                // 记忆、技能、任务摘要、以后都允许、密码箱的加密包一起删(不删密钥包,ADR 0048)
                runCatching { app.cloudSync.deleteRemoteBlobs() }
            }
            count
        } finally { backupLock.unlock() }
    }

    /** 同步钥刚开通、解开或重新生成恢复码后调:排着队的对话立即核对上传,队列为空且还停在旧的「将重试」时当场清掉(g1-D3)。 */
    fun onSyncKeyReady() {
        val pending = schedule.pendingIds()
        if (pending.isEmpty() && enabled && staleRetry(_status.value)) syncedStatus()
        pending.forEach(schedule::syncNow)
        wake.trySend(Unit)
    }

    /** 打开对话列表时调:距上次拉取够 [PULL_EVERY_MS] 才拉别的设备的对话。 */
    fun onConversationListOpened() { scope.launch { maybePull() } }

    @Volatile private var lastPull = 0L
    @Volatile private var e2eReady = false
    private val pullLock = kotlinx.coroutines.sync.Mutex()

    /** 只在回前台、打开对话列表时拉取,且距上次至少 [PULL_EVERY_MS];开着同步、是会员才拉。 */
    private suspend fun maybePull() {
        if (!enabled || !app.account.syncPerk.value || app.account.user.value == null) return
        if (!pullLock.tryLock()) return
        try {
            if (clock() - lastPull < PULL_EVERY_MS) return
            lastPull = clock()
            runCatching { pull() }
        } finally { pullLock.unlock() }
    }

    /**
     * 拉取的失败处理(g1-D4):429 不记失败、不退避,按 Retry-After [hold] 整个账号,本轮剩下的不拉,到期再拉;
     * 已下好的块留给同一版本的下一次。见 [RecordPullRunner]。
     */
    private val pullRunner by lazy {
        RecordPullRunner(clock, ::pullFailure, ::savePullFailure, ::hold, { holdUntil })
    }
    @Volatile private var pullRetry: Job? = null

    /** 拉取被限流:hold 到期后再拉一次(不等 [PULL_EVERY_MS],也不用等回前台、开对话列表)。 */
    private fun pullAfterHold(waitMs: Long) {
        if (pullRetry?.isActive == true) return
        pullRetry = scope.launch {
            delay(waitMs + PULL_HOLD_SLACK_MS)
            lastPull = 0L
            maybePull()
        }
    }

    /**
     * 从云端拉别的设备同步上来的对话(最近 [KEEP_DAYS] 天更新过的):本机没有的补上;本机有、远端是它的延续的换成远端。
     * 本机已分叉的保留本机;本机删掉过的不拉;不重放任何操作。别的设备上还没结局的轮落成「在另一台设备上」
     * ([RecordArchiveReader.localize]),本机不当进行中、不执行;拉来的运行记录只作副本([ai.xianhuang.agent.record.RemoteRuns])。
     * `format: 2` 按清单只下本机缺的文件的块(`GET /blobs/:sha256` 跟随 302 直连 OSS),`format: 1` 走旧的整份接口。
     * 下载失败也记下这个版本,按退避(10 秒起翻倍,最长 30 分钟)等下一次拉取,不再每次都重下。
     * 被限流(429)不算失败:按 Retry-After 暂停整个账号、本轮剩下的不拉,到期自己再拉一次([RecordPullRunner])。
     */
    private fun pull() {
        val user = app.account.user.value ?: return
        // 上次拉取中途被杀留下的临时文件(调用方持有拉取锁,这会儿没有别的拉取在用)
        pullSpillRoot().deleteRecursively()
        val tomb = prefs.getStringSet("tomb:${user.accountId}", emptySet()).orEmpty()
        val since = clock() - KEEP_DAYS * 86_400_000L
        // 加密账号:本机没解开同步钥时什么都不拉(契约 6.3);解开了带上 formats 才列出 schema 3
        val e2eState = app.e2eSync.state.value
        if (e2eState is E2eSync.State.NeedsUnlock) return
        val listPath = if (e2eState is E2eSync.State.Ready) "/records/backups?formats=1,2,3" else "/records/backups"
        // 还在限流 hold 里:这会儿不拉,到期由 pullAfterHold 再拉
        if (pullRunner.held()) { pullAfterHold(holdUntil - clock()); return }
        val items = try { call(request(listPath, user).get().build())["items"]!!.jsonArray.map { it.jsonObject } }
            catch (e: RateLimited) { pullAfterHold(pullRunner.limited(e)); return }
        // 每个对话只看最新那份;自己这台写的不拉
        val newest = items.filter { it["id"]?.jsonPrimitive?.contentOrNull != null && it["conversation"]?.jsonPrimitive?.contentOrNull != null }
            .filter { (it["updatedAt"]?.jsonPrimitive?.doubleOrNull ?: 0.0) >= since }
            .groupBy { it["conversation"]!!.jsonPrimitive.content }
            .mapValues { (_, v) -> v.maxBy { it["updatedAt"]?.jsonPrimitive?.doubleOrNull ?: 0.0 } }
        for ((conv, item) in newest) {
            if (!enabled || app.account.user.value?.accountId != user.accountId) return
            val sid = item["id"]!!.jsonPrimitive.content
            if (sid == snapshotId(conv) || conv in tomb) continue
            val stamp = "${user.accountId}:$sid"
            val at = item["updatedAt"]?.jsonPrimitive?.doubleOrNull?.toLong() ?: 0L
            if (pulledPrefs.getLong(stamp, 0L) >= at) continue
            val format = item["format"]?.jsonPrimitive?.intOrNull ?: 1
            val version = if (format >= 2) "$format:${item["revision"]?.jsonPrimitive?.contentOrNull}" else "1:$at"
            val localRaw = app.conversations.rawJson(conv)
            if (localRaw != null && !app.conversations.belongsTo(conv, user.accountId)) { pulledPrefs.edit().putLong(stamp, at).apply(); continue }
            val step = pullRunner.pullOne(stamp, version) { blobs ->
                val restored = when (format) { 3 -> downloadV3(sid, user, blobs); 2 -> downloadV2(sid, user, blobs); else -> download(sid, user) }
                try { if (restored != null && restored.id == conv) {
                    val local = localRaw?.first?.let { Json.parseToJsonElement(it).jsonArray }.orEmpty()
                    // 别的设备上还没结局的轮先改成「在另一台设备上」(不带本机认得的运行编号),再比、再落盘
                    val text = ai.xianhuang.agent.record.RecordArchiveReader.localize(restored.conversation, restored.device)
                    val remote = Json.parseToJsonElement(text).jsonArray
                    if (app.taskState.run(conv) == null && shouldReplaceLocal(local, remote) &&
                        apply(restored.copy(conversation = text), user, replace = localRaw != null, remoteAt = at)) {
                        // 拉下来的就是云端那份:清掉 importRaw 触发的待同步标记并记入已同步清单,本机没再改就不回写
                        schedule.forget(conv)
                        recordPulledSynced(user.accountId, conv)
                    }
                } } finally { dropSpilled(restored) }
                pulledPrefs.edit().putLong(stamp, at).remove("fail:$stamp").apply()
            }
            // 被限流:本轮剩下的对话不再拉(限流按账号算,换下一个也只会再撞 429),hold 到期再拉
            if (step is RecordPullRunner.Step.RateLimited) { pullAfterHold(step.waitMs); return }
        }
    }

    /** 把刚从云端落盘的对话当前清单记成已同步(先记不带点数的清单;即使之后 seed/立即同步检查到它,正文与附件未变也不会重传)。 */
    private fun recordPulledSynced(account: String, id: String) {
        runCatching {
            val base = ConversationArchive(app).sources(id, includePoints = false)
            val (plain, nextCache) = RecordChunks.manifest(base, syncStore.cache(account, id), clock())
            syncStore.saveCache(account, id, nextCache)
            val encoded = plain.map { it.copy(path = RecordChunks.encodePath(it.path)) }.sortedBy { it.path }
            syncStore.saveSynced(account, id, SyncedState(null, encoded, format = 2))
        }
    }

    private fun pullFailure(stamp: String): PullFailure? = pulledPrefs.getString("fail:$stamp", null)?.let {
        runCatching { Json.decodeFromString(PullFailure.serializer(), it) }.getOrNull()
    }
    private fun savePullFailure(stamp: String, f: PullFailure) {
        pulledPrefs.edit().putString("fail:$stamp", Json.encodeToString(PullFailure.serializer(), f)).apply()
    }

    private val pulledPrefs = app.getSharedPreferences("record-cloud-pulled-v1", 0)

    private fun download(id: String, user: HuangerUser): ai.xianhuang.agent.record.RestoredArchive {
        require(Regex("[A-Za-z0-9_-]{1,80}").matches(id))
        val body = call(request("/records/backups/$id", user).get().build())
        val bytes = Base64.getDecoder().decode(body["archive"]!!.jsonPrimitive.content)
        return RecordArchiveReader.read(bytes.inputStream())
    }

    /**
     * v2:取清单,只下恢复要读的(正文、清单、元数据)和本机还没有的文件的块;本机已有的截图、轨迹、附件不下载
     * ([apply] 本来也只写缺的文件)。同一块在一次拉取里只下一次。
     */
    private fun downloadV2(id: String, user: HuangerUser, blobs: MutableMap<String, ByteArray>): ai.xianhuang.agent.record.RestoredArchive? {
        require(Regex("[A-Za-z0-9_-]{1,80}").matches(id))
        val api = v2Api(null)
        val manifest = api.getManifest(id) ?: return null
        val wanted = manifest.files.mapNotNull { f ->
            val name = runCatching { RecordChunks.decodePath(f.path) }.getOrNull() ?: return@mapNotNull null
            if (RecordArchiveReader.essential(name) || (RecordArchiveReader.restorable(name) && !localExists(name, manifest.conversation))) name to f else null
        }
        // 明文清单(旧版 App 传的,本来就不超过 64 MiB)整份放内存里恢复,仍按旧上限
        require(wanted.sumOf { it.second.size } <= RecordChunks.LEGACY_MAX_TOTAL) { "解压记录过大" }
        val files = LinkedHashMap<String, ByteArray>()
        for ((name, f) in wanted) {
            check(app.account.user.value?.accountId == user.accountId) { "账号已切换" }
            val out = ByteArrayOutputStream()
            for (h in f.chunks) out.write(blobs.getOrPut(h) { api.getBlob(h) })
            check(out.size().toLong() == f.size) { "文件大小与清单不符" }
            files[name] = out.toByteArray()
        }
        return RecordArchiveReader.fromFiles(files)
    }

    /** schema 3:取加密清单、用同步钥解开,只下要恢复且本机没有的文件的块,逐块核对(契约 5.5)。 */
    private fun downloadV3(id: String, user: HuangerUser, blobs: MutableMap<String, ByteArray>): ai.xianhuang.agent.record.RestoredArchive? {
        require(Regex("[A-Za-z0-9_-]{1,80}").matches(id))
        val keys = app.e2eSync.keys(user.accountId) ?: return null
        try {
            val api = v2Api(null)
            val remote = try { api.getManifest3(id) } catch (e: E2eKeyMismatch) { app.e2eSync.keyChanged(user.accountId); throw e } ?: return null
            val manifest = RecordV3Sync.openManifest(keys, user.accountId, id, remote)
            val wanted = manifest.files.filter { f -> RecordArchiveReader.essential(f.path) || (RecordArchiveReader.restorable(f.path) && !localExists(f.path, manifest.conversation)) }
            require(wanted.sumOf { it.size } <= RecordChunks.MAX_TOTAL) { "解压记录过大" }
            // 上限 200 MiB 后不能整份放内存:正文、清单、元数据留在内存,其余文件累计超过 PULL_MEMORY_BYTES 后直接下到临时文件
            val files = LinkedHashMap<String, ByteArray>()
            val spilled = LinkedHashMap<String, File>()
            val dir = File(pullSpillRoot(), UUID.randomUUID().toString())
            var held = 0L
            var done = false
            try {
                for (f in wanted) {
                    check(app.account.user.value?.accountId == user.accountId) { "账号已切换" }
                    if (RecordArchiveReader.essential(f.path) || held + f.size <= PULL_MEMORY_BYTES) {
                        files[f.path] = RecordV3Sync.download(api, keys, user.accountId, f, blobs)
                        held += f.size
                    } else {
                        dir.mkdirs()
                        val tmp = File(dir, spilled.size.toString())
                        tmp.outputStream().buffered(ConversationArchive.STREAM_BUFFER_BYTES).use { RecordV3Sync.downloadTo(api, keys, user.accountId, f, blobs, it) }
                        spilled[f.path] = tmp
                    }
                }
                return RecordArchiveReader.fromFiles(files, spilled = spilled).also { done = true }
            } finally { if (!done) dir.deleteRecursively() }
        } finally { keys.wipe() }
    }

    /** 拉取大对话时放临时文件的目录(`cacheDir/record-pull`):每次拉取开始时清空,落盘完一个对话删它自己的。 */
    private fun pullSpillRoot() = File(app.cacheDir, "record-pull")
    private fun dropSpilled(restored: ai.xianhuang.agent.record.RestoredArchive?) {
        restored?.spilled?.values?.firstOrNull()?.parentFile?.deleteRecursively()
    }

    /** 本机是否已有恢复时会写的这个文件(附件看 [conversation] 的工作区;没有编号时当作没有)。 */
    private fun localExists(name: String, conversation: String?): Boolean = when {
        name.startsWith("attachments/") -> conversation != null &&
            File(ai.xianhuang.agent.cap.sandbox.SandboxDirs(app).workspace(conversation), "inbox/${name.removePrefix("attachments/")}").exists()
        name.startsWith("native-traces/") -> File(app.detailedTraces.directory, name.removePrefix("native-traces/")).exists()
        else -> File(app.filesDir, name).exists()
    }

    /** 先写缺的文件(已有的不动),再写对话。 */
    private fun apply(restored: ai.xianhuang.agent.record.RestoredArchive, user: HuangerUser, replace: Boolean, remoteAt: Long): Boolean {
        val target = restored.id
        restored.files.forEach { (name, data) ->
            if (name.startsWith("attachments/")) {
                val dirs = ai.xianhuang.agent.cap.sandbox.SandboxDirs(app)
                try {
                    dirs.gate.createNew(dirs.workspace(target), "inbox/${name.removePrefix("attachments/")}", under = "inbox").use { it.output().write(data) }
                } catch (e: ai.xianhuang.agent.core.workspace.SandboxError) {
                    if (e.code != ai.xianhuang.agent.core.workspace.WorkspaceFileGate.FILE_EXISTS) throw e
                }
            } else if (name.startsWith("runs/")) {
                // 别的设备的运行记录:只作「查看过程」的副本,打上来源标记;它同步上来更新的(有了结局)就换掉。本机自己的不动
                ai.xianhuang.agent.record.RemoteRuns.write(app.filesDir, name, data, restored.device)
            } else {
                val dest = if (name.startsWith("native-traces/")) File(app.detailedTraces.directory, name.removePrefix("native-traces/")) else File(app.filesDir, name)
                if (!dest.exists()) { dest.parentFile!!.mkdirs(); dest.writeBytes(data) }
            }
        }
        // 大对话里没进内存的文件:规则同上,从临时文件按流写
        restored.spilled.forEach { (name, source) ->
            if (name.startsWith("attachments/")) {
                val dirs = ai.xianhuang.agent.cap.sandbox.SandboxDirs(app)
                try {
                    dirs.gate.createNew(dirs.workspace(target), "inbox/${name.removePrefix("attachments/")}", under = "inbox").use { created ->
                        source.inputStream().use { it.copyTo(created.output(), ConversationArchive.STREAM_BUFFER_BYTES) }
                    }
                } catch (e: ai.xianhuang.agent.core.workspace.SandboxError) {
                    if (e.code != ai.xianhuang.agent.core.workspace.WorkspaceFileGate.FILE_EXISTS) throw e
                }
            } else if (name.startsWith("runs/")) {
                ai.xianhuang.agent.record.RemoteRuns.write(app.filesDir, name, source, restored.device)
            } else {
                val dest = if (name.startsWith("native-traces/")) File(app.detailedTraces.directory, name.removePrefix("native-traces/")) else File(app.filesDir, name)
                if (!dest.exists()) { dest.parentFile!!.mkdirs(); source.copyTo(dest) }
            }
        }
        check(app.account.user.value?.accountId == user.accountId) { "账号已切换" }
        app.conversations.markRestoredOwner(target, user.accountId)
        // 时间取原对话最后一条消息的时刻(没有时用云端这份的时间),不用拉取的时刻
        val ok = app.conversations.importRaw(target, restored.conversation, restored.title, remoteAt)
        if (ok) app.conversations.importSidecars(target, restored.meta, replace)
        return ok
    }

    companion object {
        /** 同步最近多少天的对话(后端也只留这么久)。 */
        const val KEEP_DAYS = 30
        /** 两次拉取别的设备的对话至少隔多久(只在回前台、打开对话列表时拉)。 */
        internal const val PULL_EVERY_MS = 5 * 60_000L
        /** 拉取一个对话时,除正文、清单、元数据外最多把多少文件内容放在内存里;超过的直接下到临时文件。 */
        internal const val PULL_MEMORY_BYTES = 32L * 1024 * 1024
        /** 限流 hold 到期后多等这么久再拉(窗口边界上留点余量)。 */
        private const val PULL_HOLD_SLACK_MS = 1_000L

        /**
         * 对话能不能上传(ADR 0048):只有同步钥已解开([E2eSync.State.Ready])才以 schema 3 加密上传;
         * 同意开启后还没建密钥包、后端没上、状态未知时抛 [E2ePending] 排队,本机没解开同步钥时要先输入恢复码。不上传任何明文。
         */
        internal fun uploadGate(state: E2eSync.State) {
            when (state) {
                is E2eSync.State.Ready -> Unit
                is E2eSync.State.NeedsUnlock -> throw IllegalStateException("请先输入恢复码")
                E2eSync.State.NeedsSetup, E2eSync.State.Unavailable, E2eSync.State.Unknown -> throw E2ePending()
            }
        }
        /** 同步状态还是上一次失败留下的「同步未完成，将重试：…」。 */
        internal fun staleRetry(status: String): Boolean = status.startsWith(RETRY_PREFIX)
        internal const val RETRY_PREFIX = "同步未完成，将重试："

        /** 没开通端到端加密时对话多久再看一次(开通那一刻会直接唤醒,不等它)。 */
        internal const val E2E_PENDING_HOLD_MS = 10 * 60_000L
        private const val SETTING_EVERY_MS = 30_000L
        internal const val QUOTA_FULL_HOLD_MS = 24 * 3_600_000L
        internal const val DELETE_MAX_RETRIES = 8
        private const val POINTS = "points.json"
        private const val RATE_LIMITED = "请求太频繁"

        /** 429 错误体里的 `details.retryAfterSec`(Retry-After 头缺失时用)换成毫秒。 */
        internal fun retryAfterSecMs(body: String): Long? = runCatching {
            ((Json.parseToJsonElement(body).jsonObject["error"] as? JsonObject)?.get("details") as? JsonObject)
                ?.get("retryAfterSec")?.jsonPrimitive?.longOrNull?.takeIf { it >= 0 }?.let { it * 1000 }
        }.getOrNull()
        private const val MEMBER_STATUS = "高级会员功能：开通后自动同步最近 30 天的对话"

        /** Retry-After 头(秒数)换成毫秒;不是秒数(HTTP 日期等)或缺失时 null。 */
        internal fun retryAfterMs(header: String?): Long? = header?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.let { it * 1000 }

        /** 第 [attempt] 次被限流后等多久:服务端给了就按它(最多 60 秒),否则 1、2、4…秒,最多 30 秒。 */
        internal fun deleteBackoffMs(retryAfterMs: Long?, attempt: Int): Long =
            retryAfterMs?.coerceIn(0L, 60_000L) ?: minOf(30_000L, 1_000L shl (attempt - 1).coerceIn(0, 5))

        /** 后端腾不出地方时(这个对话本身太大、能替换的都受保护,或后端关了自动替换)的状态。 */
        const val QUOTA_FULL_STATUS = "云端空间已满时会自动替换最早的对话备份；这个对话暂时放不下，稍后重试"

        /** 有云端备份被替换掉时的状态:提示一次,后面接着原来的状态。 */
        internal fun evictedStatus(n: Int, current: String): String =
            "已替换 $n 条最早的云端备份" + current.takeIf { it.isNotBlank() }?.let { "；$it" }.orEmpty()

        /**
         * 单次开发者上报 ZIP 压缩包上限(0.7.3.10 起 200 MiB):走分块上传([DeveloperChunkedUpload],8 MiB 一块),
         * 实际还要和服务端报的单条上限取小的([developerZipMax])。
         */
        const val DEVELOPER_ZIP_MAX_BYTES = 200L * 1024 * 1024
        /**
         * 后端没有分块接口时退回整包上传的上限(40 MiB):服务端 `PUT /v1/huanger/records/developer/:id` 将 zip 做 base64 放入 JSON,
         * 受请求体 64 MB 与整包 64 MiB 硬边界限制(40 MiB base64 后约 53.3 MiB)。
         */
        const val LEGACY_DEVELOPER_ZIP_MAX_BYTES = 40L * 1024 * 1024

        /** 分块上传这次最多能传多大:[serverMax] 是服务端报的单条上限(没报过为 null,这时只按 App 自己的上限,由接口来拒)。 */
        internal fun developerZipMax(serverMax: Long?): Long = minOf(DEVELOPER_ZIP_MAX_BYTES, serverMax?.takeIf { it > 0 } ?: DEVELOPER_ZIP_MAX_BYTES)

        /**
         * 在 [cacheDir] 下创建临时 `.zip` 并流式写入归档;中途抛错(如超过 512 MiB 解压上限)时必删临时文件,
         * 并将归档超限转成 [DeveloperArchiveUncompressedTooLarge] 以便界面给出明确提示。
         */
        internal fun createArchiveTempFile(cacheDir: File, writeZip: (OutputStream) -> Unit): File {
            cacheDir.mkdirs()
            val tmp = File.createTempFile("devreport-", ".zip", cacheDir)
            var ok = false
            try {
                tmp.outputStream().buffered(ConversationArchive.STREAM_BUFFER_BYTES).use(writeZip)
                ok = true
                return tmp
            } catch (e: IllegalStateException) {
                val msg = e.message.orEmpty()
                if ("解压上限" in msg || "归档上限" in msg || "归档文件数超过" in msg) {
                    throw DeveloperArchiveUncompressedTooLarge(msg)
                }
                throw e
            } finally {
                if (!ok) tmp.delete()
            }
        }

        /** 检查磁盘上压缩后 `.zip` 的体积是否超过这次上传通道的上限(默认是分块上传的 200 MiB)。 */
        internal fun checkCompressedZipSize(zipFile: File, maxZipBytes: Long = DEVELOPER_ZIP_MAX_BYTES) {
            val len = zipFile.length()
            if (len > maxZipBytes) throw DeveloperZipTooLarge(len, maxZipBytes)
        }

        /**
         * 从磁盘上的 [zipFile] 流式构造 `{"schema":1,"consent":...,"conversation":...,"archive":"<base64>"}` 请求体:
         * 按 12 KiB(3 的倍数,中间块无 `=` 填充)分块读取并编码写入网络 Sink,contentLength 精确可算,不在堆上分配整包字节或字符串。
         */
        internal fun streamingArchiveJsonBody(zipFile: File, consent: String, conversation: String?): RequestBody {
            val prefixObj = buildJsonObject {
                put("schema", 1)
                put("consent", consent)
                if (conversation != null) put("conversation", conversation)
            }.toString()
            val prefix = (prefixObj.dropLast(1) + ",\"archive\":\"").toByteArray(Charsets.UTF_8)
            val suffix = "\"}".toByteArray(Charsets.UTF_8)
            val rawLen = zipFile.length()
            val b64Len = ((rawLen + 2) / 3) * 4
            val totalLen = prefix.size + b64Len + suffix.size
            val mediaType = "application/json".toMediaType()
            return object : RequestBody() {
                override fun contentType() = mediaType
                override fun contentLength() = totalLen
                override fun writeTo(sink: BufferedSink) {
                    check(zipFile.length() == rawLen) { "归档临时文件长度在上传途中改变" }
                    sink.write(prefix)
                    val encoder = Base64.getEncoder()
                    // 12 KiB 是 3 的倍数:除最后一块外每块恰好编码成 16 KiB 无 '=' 填充的规范 base64
                    val inBuf = ByteArray(12 * 1024)
                    zipFile.inputStream().use { input ->
                        var remaining = rawLen
                        while (remaining > 0) {
                            val want = minOf(inBuf.size.toLong(), remaining).toInt()
                            var got = 0
                            while (got < want) {
                                val n = input.read(inBuf, got, want - got)
                                if (n < 0) throw java.io.IOException("Unexpected EOF reading archive temp file")
                                got += n
                            }
                            val chunk = if (got == inBuf.size) inBuf else inBuf.copyOf(got)
                            sink.write(encoder.encode(chunk))
                            remaining -= got
                        }
                    }
                    sink.write(suffix)
                }
            }
        }

        /** 400 的响应体 `{"error":{"code":"invalid_record","message":…}}`:认得的转成对应异常,其余返回 null。 */
        internal fun invalidRecord(body: String): IllegalStateException? {
            val msg = runCatching {
                (Json.parseToJsonElement(body).jsonObject["error"] as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull
            }.getOrNull() ?: return null
            return when {
                msg.contains("quota exceeded", ignoreCase = true) -> QuotaExceeded()
                msg.contains("record too large", ignoreCase = true) -> RecordTooLarge()
                else -> null
            }
        }

        /**
         * 远端完整包含本机各轮(按顺序、用户原话一样)且不同才换成远端。
         * 原设备进行中的占位轮可能已结束,所以结局/状态可以不同。
         */
        internal fun shouldReplaceLocal(local: List<JsonElement>, remote: List<JsonElement>): Boolean {
            if (remote.isEmpty()) return false
            if (local.isEmpty()) return true
            fun text(e: JsonElement) = (e as? JsonObject)?.get("userText")?.jsonPrimitive?.contentOrNull
            fun status(e: JsonElement) = (e as? JsonObject)?.get("status")?.jsonPrimitive?.contentOrNull
            // 本机已有结局的一轮不被远端「还在另一台设备上跑」的旧样子盖掉(别的设备转存的旧副本拉回来时)
            fun regress(i: Int) = status(remote[i]) == ai.xianhuang.agent.core.agent.Conversation.ELSEWHERE &&
                status(local[i]) != ai.xianhuang.agent.core.agent.Conversation.ELSEWHERE
            return remote.size >= local.size && local.indices.all { text(local[it]) == text(remote[it]) && !regress(it) } && remote != local
        }
    }
}

/**
 * 每个对话上次和云端一致时的指纹(按 `账号:对话` 存):传上去以后记一次,从云端拉下来、落盘以后也记一次。
 * 指纹没变就不传——拉下来的对话本机没再改动时不回写云端,不刷新服务器上的时间。
 */
internal class SyncedFingerprints(private val read: (String) -> String?, private val write: (String, String) -> Unit) {
    fun needsUpload(key: String, hash: String): Boolean = read(key) != hash
    fun recordUploaded(key: String, hash: String) = write(key, hash)
    fun recordPulled(key: String, hash: String) = write(key, hash)
}

/** 上报上传(打包好的整份记录,最大 40 MiB,慢网可能要几分钟)发出前,令牌至少还要能用这么久,不够就先换新的。 */
private const val REPORT_UPLOAD_MARGIN_MS = 10 * 60_000L
/** 上报里的小请求(登记上报)发出前令牌至少还要能用这么久。 */
private const val REPORT_REQUEST_MARGIN_MS = 60_000L
