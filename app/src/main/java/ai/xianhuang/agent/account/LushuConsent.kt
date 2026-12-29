package ai.xianhuang.agent.account

import ai.xianhuang.agent.core.lushu.LushuRules
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 路书分享授权的当前版本:授权文字变了要升版本,让用户重新同意。0.7.3.7 升到 lushu-v4(K3 办成即上传,短路线不进广场);
 * 0.7.3.9 升到 lushu-v5(路书不设步数门槛,短的也自动发到广场,见 `LushuAutoScope`)。
 * 只有在重新同意弹窗里点了同意,或在开启确认框里确认打开自动发布(任何入口,说明文字就是授权,见 `LushuReconsent.enabledAutoShare`),
 * 才记成它([LushuConsent.agreeCurrent]);上传体的 consent 按本人实际同意的那版带([LushuConsent.uploadVersion])。
 */
const val LUSHU_CONSENT_VERSION = LushuRules.CONSENT_V5

/** 一次路书授权:哪个版本、什么时候同意的。 */
data class LushuConsentRecord(val version: String, val grantedAt: Long)

/** 授权存在哪(按账号);App 里是 SharedPreferences,单测用内存实现。 */
internal interface LushuConsentStore {
    fun read(accountId: String): LushuConsentRecord?
    fun write(accountId: String, record: LushuConsentRecord?)
}

private class PrefsConsentStore(context: Context) : LushuConsentStore {
    private val prefs = context.getSharedPreferences("lushu-consent", Context.MODE_PRIVATE)
    override fun read(accountId: String): LushuConsentRecord? {
        val v = prefs.getString("version:$accountId", null) ?: return null
        return LushuConsentRecord(v, prefs.getLong("at:$accountId", 0L))
    }
    override fun write(accountId: String, record: LushuConsentRecord?) {
        prefs.edit().apply {
            if (record == null) { remove("version:$accountId"); remove("at:$accountId") }
            else { putString("version:$accountId", record.version); putLong("at:$accountId", record.grantedAt) }
        }.commit()
    }
}

/**
 * 路书分享开关(0.7.1.2 起,法务 v4):路书的处理规则写进《用户协议》第八章和《隐私政策》第六部分,注册登录时一并同意,
 * 不再单独弹授权。**默认开**:新用户、老的 lushu-v1 用户、从没选过的都算开;只有本人在设置里关掉([revoke])才算关,
 * 关了之后不生成、不上传、不自动分享,再打开([grant])恢复。按账号存,换账号跟着换;没登录时恒为 false。
 * 请求体的 consent 是本人实际同意的那版([uploadVersion]):默认开、老记录、设置里打开的都是 lushu-v3(随用户协议、隐私政策);
 * 0.7.3.7/0.7.3.8 同意过 lushu-v4 的照实带 v4;0.7.3.9 起在重新同意弹窗里同意了 [LUSHU_CONSENT_VERSION](lushu-v5)的、
 * 或确认打开自动发布的带 v5,也只有这样的账号旧授权没覆盖的短路书也自动发布([agreedCurrent],见 `LushuAutoScope`)。
 * 只打开路书分享总开关([grant])仍记 lushu-v3。
 * [legacyOptedOut]:0.7.1.2 以前在设置里关过分享的(本机 ShareAskPolicy 记着 optedOut、账号下没有记录),保持关。
 */
class LushuConsent internal constructor(
    private val store: LushuConsentStore,
    private val accountId: () -> String?,
    accountChanges: Flow<Any?>,
    private val client: () -> LushuClient,
    scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val legacyOptedOut: () -> Boolean = { false },
) {
    constructor(context: Context, account: HuangerAccount, legacyOptedOut: () -> Boolean) : this(
        PrefsConsentStore(context.applicationContext),
        { account.user.value?.accountId },
        account.user,
        { LushuClient(account) },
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
    fun current(): LushuConsentRecord? {
        val id = accountId() ?: return null
        return store.read(id)
    }

    private fun on(): Boolean {
        val id = accountId() ?: return false
        val r = store.read(id) ?: return !legacyOptedOut()
        return r.version != OFF
    }

    /**
     * 用户本人在设置里打开路书分享:记下打开的时刻。设置里的说明没变,所以记的是 lushu-v3([LushuRules.CONSENT]);
     * 已经同意过当前版本([LUSHU_CONSENT_VERSION])的保留它。没登录时抛错。
     */
    @Synchronized fun grant(): LushuConsentRecord {
        val id = requireNotNull(accountId()) { "请先登录" }
        val version = if (store.read(id)?.version == LUSHU_CONSENT_VERSION) LUSHU_CONSENT_VERSION else LushuRules.CONSENT
        val r = LushuConsentRecord(version, clock())
        store.write(id, r)
        _granted.value = true
        return r
    }

    /** 当前账号开着分享、并且同意过当前版本([LUSHU_CONSENT_VERSION]):只有这样旧授权没覆盖的短路书也自动发布。 */
    fun agreedCurrent(): Boolean = on() && current()?.version == LUSHU_CONSENT_VERSION

    /** 上传体的 consent:同意过 v5、v4 的照实带那一版,其余(默认开、lushu-v1、v3)带 lushu-v3。 */
    fun uploadVersion(): String = current()?.version?.takeIf { it in AGREED } ?: LushuRules.CONSENT

    /** 用户在重新同意弹窗里点了同意,或在设置里确认打开自动发布:记下当前版本与时刻,分享照旧开着。没登录时抛错。 */
    @Synchronized fun agreeCurrent(): LushuConsentRecord {
        val id = requireNotNull(accountId()) { "请先登录" }
        val r = LushuConsentRecord(LUSHU_CONSENT_VERSION, clock())
        store.write(id, r)
        _granted.value = true
        return r
    }

    /**
     * 关掉路书分享:先在本机记成 [OFF](之后不生成、不上传),[withdrawShared] 为 true 时再请服务端撤回这个账号分享过的全部路线
     * (DELETE /me/lushu/「*」),返回撤回了几条;不撤回时返回 0。本机撤回总会生效,服务端撤回失败时抛错由界面提示重试。
     */
    suspend fun revoke(withdrawShared: Boolean = false): Int {
        val id = accountId()
        synchronized(this) {
            if (id != null) store.write(id, LushuConsentRecord(OFF, clock()))
            _granted.value = false
        }
        if (!withdrawShared || id == null) return 0
        return client().withdraw("*")
    }

    companion object {
        /** 本人在设置里关掉路书分享时记的版本号。 */
        const val OFF = "off"

        /** 在 App 里另行同意过、上传时照实带的版本(新的在前)。 */
        private val AGREED = setOf(LushuRules.CONSENT_V5, LushuRules.CONSENT_V4)
    }
}
