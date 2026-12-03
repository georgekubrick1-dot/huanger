package ai.xianhuang.agent.account

import ai.xianhuang.agent.core.routebook.RoutebookRules
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 路书分享授权的版本;分享请求体的 consent 字段就是它。授权文字变了要升版本,让用户重新同意。 */
const val ROUTE_CONSENT_VERSION = RoutebookRules.CONSENT

/** 一次路书授权:哪个版本、什么时候同意的。 */
data class RouteConsentRecord(val version: String, val grantedAt: Long)

/** 授权存在哪(按账号);App 里是 SharedPreferences,单测用内存实现。 */
internal interface RouteConsentStore {
    fun read(accountId: String): RouteConsentRecord?
    fun write(accountId: String, record: RouteConsentRecord?)
}

private class PrefsConsentStore(context: Context) : RouteConsentStore {
    private val prefs = context.getSharedPreferences("routebook-consent", Context.MODE_PRIVATE)
    override fun read(accountId: String): RouteConsentRecord? {
        val v = prefs.getString("version:$accountId", null) ?: return null
        return RouteConsentRecord(v, prefs.getLong("at:$accountId", 0L))
    }
    override fun write(accountId: String, record: RouteConsentRecord?) {
        prefs.edit().apply {
            if (record == null) { remove("version:$accountId"); remove("at:$accountId") }
            else { putString("version:$accountId", record.version); putLong("at:$accountId", record.grantedAt) }
        }.commit()
    }
}

/**
 * 路书分享开关(0.7.1.2 起,法务 v4):路书的处理规则写进《用户协议》第八章和《隐私政策》第六部分,注册登录时一并同意,
 * 不再单独弹授权。**默认开**:新用户、老的 route-v1 用户、从没选过的都算开;只有本人在设置里关掉([revoke])才算关,
 * 关了之后不生成、不上传、不自动分享,再打开([grant])恢复。按账号存,换账号跟着换;没登录时恒为 false。
 * 请求体照旧带 consent = [ROUTE_CONSENT_VERSION]("route-v3"),服务端契约不变。
 * [legacyOptedOut]:0.7.1.2 以前在设置里关过分享的(本机 ShareAskPolicy 记着 optedOut、账号下没有记录),保持关。
 */
class RouteConsent internal constructor(
    private val store: RouteConsentStore,
    private val accountId: () -> String?,
    accountChanges: Flow<Any?>,
    private val client: () -> RoutebookClient,
    scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val legacyOptedOut: () -> Boolean = { false },
) {
    constructor(context: Context, account: HuangerAccount, legacyOptedOut: () -> Boolean) : this(
        PrefsConsentStore(context.applicationContext),
        { account.user.value?.accountId },
        account.user,
        { RoutebookClient(account) },
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
        legacyOptedOut = legacyOptedOut,
    )

    private val _granted = MutableStateFlow(on())
    /** 当前账号的路书分享是否开着(已登录且本人没关)。 */
    val granted: StateFlow<Boolean> = _granted.asStateFlow()

    init {
        scope.launch { accountChanges.collect { _granted.value = on() } }
    }

    /** 当前账号的开关记录;没登录或从没动过时为 null(默认开)。关了的版本号是 [OFF]。 */
    fun current(): RouteConsentRecord? {
        val id = accountId() ?: return null
        return store.read(id)
    }

    private fun on(): Boolean {
        val id = accountId() ?: return false
        val r = store.read(id) ?: return !legacyOptedOut()
        return r.version != OFF
    }

    /** 用户本人在设置里打开路书分享:记下当前版本与时刻。没登录时抛错。 */
    @Synchronized fun grant(): RouteConsentRecord {
        val id = requireNotNull(accountId()) { "请先登录" }
        val r = RouteConsentRecord(ROUTE_CONSENT_VERSION, clock())
        store.write(id, r)
        _granted.value = true
        return r
    }

    /**
     * 关掉路书分享:先在本机记成 [OFF](之后不生成、不上传),[withdrawShared] 为 true 时再请服务端撤回这个账号分享过的全部路线
     * (DELETE /me/routes/「*」),返回撤回了几条;不撤回时返回 0。本机撤回总会生效,服务端撤回失败时抛错由界面提示重试。
     */
    suspend fun revoke(withdrawShared: Boolean = false): Int {
        val id = accountId()
        synchronized(this) {
            if (id != null) store.write(id, RouteConsentRecord(OFF, clock()))
            _granted.value = false
        }
        if (!withdrawShared || id == null) return 0
        return client().withdraw("*")
    }

    companion object {
        /** 本人在设置里关掉路书分享时记的版本号。 */
        const val OFF = "off"
    }
}
