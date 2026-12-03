package ai.xianhuang.agent.routebook

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File

/**
 * 路书的两个开关:
 * - 「参考晃友的路书」([referenceShared]):本机,默认开;关掉后做任务时不取共享路书,本机自己办成过的路线照旧参考。不按账号分。
 * - 「路书自动分享」([autoShare]):按账号,默认关,以服务端为准(0.6.19.0,`/routebook/settings`,后写赢,同 RecordCloud 的
 *   `/records/settings`);这里是本机缓存。开着也要已登录、已授权 route-v1 才会自动提交。
 * 这两个和「路书分享」授权(route-v1)、云端同步都是各自独立的开关。
 */
class RoutebookPrefs internal constructor(
    private val store: Store,
    private val accountId: () -> String?,
    /** 服务端开关;没给(单测、预览)时只存本机。 */
    private val remote: AutoShareRemote? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    constructor(context: Context, accountId: () -> String?, remote: AutoShareRemote? = null) :
        this(PrefsStore(context.applicationContext), accountId, remote)

    internal interface Store {
        fun getBoolean(key: String, default: Boolean): Boolean
        fun putBoolean(key: String, value: Boolean)
        fun getLong(key: String, default: Long): Long
        fun putLong(key: String, value: Long)
    }

    private class PrefsStore(context: Context) : Store {
        private val p = context.getSharedPreferences("routebook-prefs", Context.MODE_PRIVATE)
        override fun getBoolean(key: String, default: Boolean) = p.getBoolean(key, default)
        override fun putBoolean(key: String, value: Boolean) { p.edit().putBoolean(key, value).apply() }
        override fun getLong(key: String, default: Long) = p.getLong(key, default)
        override fun putLong(key: String, value: Long) { p.edit().putLong(key, value).apply() }
    }

    private val _referenceShared = MutableStateFlow(store.getBoolean(K_REFERENCE, true))
    val referenceShared: StateFlow<Boolean> = _referenceShared.asStateFlow()

    fun setReferenceShared(on: Boolean) {
        store.putBoolean(K_REFERENCE, on)
        _referenceShared.value = on
    }

    /** 当前账号的「路书自动分享」;没登录恒为关。 */
    val autoShare: AutoShareSetting = Setting()

    private inner class Setting : AutoShareSetting {
        private val _flow = MutableStateFlow(enabled)
        override val flow: StateFlow<Boolean> = _flow.asStateFlow()
        private val lock = Mutex()

        override val enabled: Boolean get() = accountId()?.let { store.getBoolean(K_AUTO + it, false) } ?: false

        /** 本机先记(带改动时刻、记 dirty),马上报给服务端;报不上下一次对账再报。 */
        override fun set(on: Boolean) {
            val a = accountId() ?: return
            synchronized(this) {
                store.putBoolean(K_AUTO + a, on); store.putLong(K_AT + a, clock()); store.putBoolean(K_DIRTY + a, true)
            }
            _flow.value = on
            if (remote != null) scope.launch { runCatching { reconcile() } }
        }

        override suspend fun change(on: Boolean, confirmVoid: Boolean): AutoShareChange {
            val a = accountId() ?: return AutoShareChange.Failed(null)
            if (remote == null) { set(on); return AutoShareChange.Done }
            return lock.withLock {
                val at = clock()
                try {
                    val (v, serverAt) = remote.put(on, at, confirmVoid)
                    if (accountId() == a) apply(a, v ?: on, serverAt)
                    AutoShareChange.Done
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    if (AutoShareRemote.enrollmentActive(e)) AutoShareChange.NeedsVoidConfirm
                    // 打开报不上:本机先开、记 dirty,下次对账再报(关闭要服务端确认,不先关)
                    else if (on) { set(true); AutoShareChange.Done }
                    else AutoShareChange.Failed(e.message)
                }
            }
        }

        override suspend fun reconcile() {
            val r = remote ?: return
            val a = accountId() ?: run { _flow.value = false; return }
            lock.withLock {
                val dirty = store.getBoolean(K_DIRTY + a, false)
                val (remoteOn, remoteAt) = r.get()
                val (on, at) = if (dirty || remoteOn == null) {
                    try {
                        r.put(store.getBoolean(K_AUTO + a, false), store.getLong(K_AT + a, 0L).takeIf { it > 0 } ?: clock(), false)
                    } catch (e: Exception) {
                        // 本机拨成关、服务端因报名在身拒绝:服务端为准,本机回到开(关要在设置里确认作废)
                        if (!AutoShareRemote.enrollmentActive(e)) throw e
                        true to remoteAt
                    }
                } else remoteOn to remoteAt
                if (accountId() != a) return
                synchronized(this) {
                    // 报的途中本机又拨过:不清 dirty,下一轮接着报
                    if (!dirty || store.getLong(K_AT + a, 0L) <= at || on == null) apply(a, on ?: false, at)
                }
            }
        }

        private fun apply(a: String, on: Boolean, at: Long) {
            store.putBoolean(K_AUTO + a, on); store.putLong(K_AT + a, at); store.putBoolean(K_DIRTY + a, false)
            if (accountId() == a) _flow.value = on
        }

        override fun accountChanged() { _flow.value = enabled }
    }

    companion object {
        private const val K_REFERENCE = "referenceShared"
        private const val K_AUTO = "autoShare:"
        private const val K_AT = "autoShareAt:"
        private const val K_DIRTY = "autoShareDirty:"
    }
}

/** 改「路书自动分享」的结果。 */
sealed interface AutoShareChange {
    data object Done : AutoShareChange
    /** 关闭被服务端拒绝(409 enrollment_active):要用户确认作废本届大赛报名和积分后带 confirmVoid 重发。 */
    data object NeedsVoidConfirm : AutoShareChange
    data class Failed(val message: String?) : AutoShareChange
}

/** 服务端开关接口(`/routebook/settings`);返回 (autoShare, updatedAt),没设过 autoShare 为 null。 */
interface AutoShareRemote {
    suspend fun get(): Pair<Boolean?, Long>
    suspend fun put(on: Boolean, updatedAt: Long, confirmVoid: Boolean): Pair<Boolean?, Long>

    companion object {
        const val ENROLLMENT_ACTIVE = "enrollment_active"
        fun enrollmentActive(e: Throwable) = e is ai.xianhuang.agent.account.HuangerError && e.status == 409 && e.code == ENROLLMENT_ACTIVE
    }
}

/** 「路书自动分享」:[AutoShareSwitch] 之外,能和服务端对账、能拿到关闭被拒的结果。 */
interface AutoShareSetting : AutoShareSwitch {
    val flow: StateFlow<Boolean>
    /** 用户在设置、我的路书、结果卡片上拨开关:等服务端回话(关闭可能要确认作废报名)。 */
    suspend fun change(on: Boolean, confirmVoid: Boolean = false): AutoShareChange
    /** 和服务端对一次(换账号、回前台、打开设置时)。网络失败抛出。 */
    suspend fun reconcile()
    fun accountChanged()
}

/**
 * 任务结束时最后一屏的文字(GoalEvidence.screenTexts 的结果),按运行编号存在 [dir];分享(含补分享)时交给 GoalJudge 判达成。
 * 只留 [KEEP_DAYS] 天(补分享只列最近 7 天的任务),在本机,不上传。
 */
class RunScreens(private val dir: File, private val clock: () -> Long = System::currentTimeMillis) {
    fun put(runId: String, texts: List<String>) {
        if (texts.isEmpty() || !SAFE.matches(runId)) return
        runCatching {
            dir.mkdirs()
            File(dir, "$runId.json").writeText(JsonArray(texts.map(::JsonPrimitive)).toString())
            prune()
        }
    }

    fun get(runId: String): List<String>? {
        if (!SAFE.matches(runId)) return null
        val f = File(dir, "$runId.json")
        return runCatching { (Json.parseToJsonElement(f.readText()) as JsonArray).mapNotNull { (it as? JsonPrimitive)?.contentOrNull } }.getOrNull()
    }

    private fun prune() {
        val before = clock() - KEEP_DAYS * 24L * 60 * 60 * 1000
        dir.listFiles()?.filter { it.lastModified() < before }?.forEach { it.delete() }
    }

    companion object {
        const val DIR = "routebook/screens"
        const val KEEP_DAYS = 8L
        private val SAFE = Regex("[A-Za-z0-9_-]{1,80}")
    }
}
