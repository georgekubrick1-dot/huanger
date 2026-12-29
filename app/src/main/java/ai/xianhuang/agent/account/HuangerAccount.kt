package ai.xianhuang.agent.account

import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.R
import android.content.Context
import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.core.biz.BizAuthInterceptor
import ai.xianhuang.agent.core.biz.BizEndpoints
import ai.xianhuang.agent.core.biz.BizJson
import ai.xianhuang.agent.core.biz.BizSession
import ai.xianhuang.agent.core.biz.BizTokenStore
import ai.xianhuang.agent.core.biz.BizTokens
import ai.xianhuang.agent.core.biz.TokenPairWire
import ai.xianhuang.agent.core.model.Capabilities
import ai.xianhuang.agent.core.model.ModelRole
import ai.xianhuang.agent.core.model.PromptCaching
import ai.xianhuang.agent.settings.KeystoreKeyCipher
import ai.xianhuang.agent.core.model.ListedModel
import ai.xianhuang.agent.settings.ProviderConfig
import ai.xianhuang.agent.settings.ProviderStore
import ai.xianhuang.agent.settings.ModelReadiness
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * 点数:每日额度、今天用掉的、还剩多少(各有效桶之和)。0.5.6 起后端 /me 还给分桶明细与会员:
 * [today] 今天送的还剩、[signup] 开户送的还剩(到 [signupExpiresAt] 作废)、[member] 会员当期还剩;
 * [memberUntil] 高级会员到期时刻,不是会员为 null。后端没给这些时都是 null。
 */
data class HuangerPoints(
    val daily: Double, val usedToday: Double, val remaining: Double,
    val today: Double? = null, val signup: Double? = null, val signupExpiresAt: Long? = null, val member: Double? = null,
    val memberUntil: Long? = null,
    /** 两档权益对照(后端 0.6.7 起 /me 的 benefits,运营可配);老后端没给为 null,界面按内置文案显示。 */
    val benefits: HuangerBenefits? = null,
    /**
     * 每周点数(后端 ADR 0037):[weekly] 每周送多少(0 = 没开每周点数)、[weeklyRemaining] 本周还剩、
     * [weeklyExpiresAt] 本周点数作废时刻(周日 24 点)。老后端没给为 null。
     */
    val weekly: Double? = null, val weeklyRemaining: Double? = null, val weeklyExpiresAt: Long? = null,
    /** 当前会员档位 lite / plus / premium;不是会员或老后端为 null。 */
    val memberTier: String? = null,
    /**
     * 当前有效的各桶一共发了多少(含已用完、还没过期的桶;后端 0.6.11 起 /me 的 points.granted):
     * 侧栏进度条的分母。老后端没给为 null。
     */
    val granted: Double? = null,
    /** 开了扣点没有(/me 的 points.enforced);老后端没给为 null。 */
    val enforced: Boolean? = null,
    /** 现在开着的送点活动(/me 的 pointsPromos,后端只读字段);老后端没给为 null,账号页从别的字段推断,见 PointsPromoCopy。 */
    val promos: PointsPromos? = null,
    /**
     * 排在当前会员后面、还没开始的各段(/me 的 membership.upcoming,按时间先后):如畅享期内买的轻享排在畅享结束后。
     * 没有或老后端为空。
     */
    val memberUpcoming: List<MemberPeriod> = emptyList(),
) {
    /** 后端开了每周点数(送的不是 0)。 */
    val weeklyMode: Boolean get() = (weekly ?: 0.0) > 0.0
    val isMember: Boolean get() = memberUntil != null && memberUntil > System.currentTimeMillis()
}

/** 一段会员期:[startsAt] 到 [endsAt](毫秒)生效的是 [tier] 这一档。 */
data class MemberPeriod(val tier: String, val startsAt: Long, val endsAt: Long)

/**
 * 后端运行开关里的送点活动:[enforced] = credits.enabled;[daily] / [weekly] = 每天 / 每周首次使用送多少(0 = 没开);
 * [signup] = 注册送点数活动(开着且在起止日内才有)。
 */
data class PointsPromos(val enforced: Boolean, val daily: Double, val weekly: Double, val signup: SignupCreditsPromo? = null)

/** 注册送点数活动:送 [amount] 点、注册后 [validDays] 天有效;活动起止日为北京日期 YYYY-MM-DD,空 = 不限。 */
data class SignupCreditsPromo(val amount: Double, val validDays: Int, val startDay: String, val endDay: String)

/** 一档的权益(后端运行开关「权益」组)。 */
data class TierBenefits(
    val parallelTasks: Int, val cloudBackup: Boolean, val conversationSync: Boolean,
    val earlyAccess: Boolean, val memberGroup: Boolean,
    val monthlyPoints: Int, val dailyPoints: Int, val onlineDevices: Int, val lushuCapTimes: Double,
    val weeklyPoints: Int = 0,
)

/** 一档会员(后端 ADR 0037 的 plans,由低到高):档位、名字、月价(元)与这一档的权益。 */
data class MemberPlan(val tier: String, val name: String, val priceYuan: Double, val rank: Int, val benefits: TierBenefits)

/**
 * 一个点数包(后端 0.6.16 起 benefits.pointsPacks):下单带的 [id]、价格 [priceYuan](元)、到账 [points] 点、
 * 有效期 [validDays](null = 不过期)。
 */
data class PointsPack(val id: String, val name: String, val priceYuan: Double, val points: Int, val validDays: Int? = null)

/**
 * [member] 最高档(畅享)与 [free] 普通用户的权益;[plans] 三档(老后端为空);[purchasable] App 里能不能买(运营开关);
 * [payChannels] 收银台能用的支付方式(后端 payChannels;老后端没有这个字段时为空,按「支付通道接入中」);
 * [pointsPacks] / [pointsPurchasable] 点数包与能不能买(老后端没有为空 / false)。
 */
data class HuangerBenefits(
    val member: TierBenefits, val free: TierBenefits,
    val plans: List<MemberPlan> = emptyList(), val purchasable: Boolean = false,
    val payChannels: List<PayChannel> = emptyList(),
    val pointsPacks: List<PointsPack> = emptyList(), val pointsPurchasable: Boolean = false,
) {
    fun plan(tier: String?): MemberPlan? = plans.firstOrNull { it.tier == tier }
}

/**
 * 自己的一个邀请码。普通用户每个码能邀请一位新用户;达人(KOL)码可多人复用,0.6.17 起后端给 [usedCount] 已成功邀请人数
 * 与 [quota] 这个码的额度(普通码没有,为 null)。
 */
data class HuangerInvite(val code: String, val used: Boolean, val usedCount: Int? = null, val quota: Int? = null)

/**
 * 自己的邀请码:[shareText] 是后端给的分享文案(带第一个没用掉的码);[kol] 是不是达人(0.6.17,老后端没给为 false);
 * [downloadUrl] 后端给的 App 下载地址(老后端没给为空,App 用 [ai.xianhuang.agent.about.HuangerLinks.RELEASES])。
 */
data class HuangerInvites(
    val items: List<HuangerInvite>, val shareText: String,
    val kol: Boolean = false, val downloadUrl: String = "",
    /** 普通用户每天的邀请码额度(后端 promo.dailyInvites,北京时间 0 点重置);达人、老后端、没开每日额度为 null。 */
    val daily: InviteDaily? = null,
)

/** 每天的邀请码额度:[limit] 每天几个,[usedToday] 今天已用几个,[resetsAt] 下次恢复时刻(毫秒)。 */
data class InviteDaily(val limit: Int, val usedToday: Int, val resetsAt: Long)

/** 已登录的闲晃账号:账号 id、手机号(界面显示时打码)。令牌在 [HuangerAccount.session](业务访问令牌 + 刷新令牌)。 */
data class HuangerUser(val accountId: String, val phone: String?)

/**
 * 闲晃账号与晃儿接口:手机号验证码登录,登录后把官方模型作为唯一的模型服务商接上(主模型、看图、轻量三个用途都指好),
 * 用户不用选模型、不用填 Key。
 *
 * 身份是业务令牌(App联调方案决定 1):登录响应里的 accessToken / refreshToken 加密存在 App 私有目录([session]);
 * 所有请求(晃儿接口、业务接口、官方模型、语音、同步)都经 [http] 带访问令牌,401 时串行刷新一次,刷新被拒就清登录态回登录页。
 * 老版本只存了 hgr_ 令牌、没有业务令牌的,启动时清掉,要求重新登录。
 */
class HuangerAccount(private val context: Context, private val providers: () -> ProviderStore) {
    private val file = File(context.filesDir, "huanger/account.bin")
    private val cipher = KeystoreKeyCipher("huanger-account")
    private val json = Json { ignoreUnknownKeys = true }

    /** 登录接上与本机退出互斥([finishLogin]、[signOutLocal]、[ensureModels])。 */
    private val stateLock = Any()

    /** 业务令牌与串行刷新;刷新被拒时 [signOutLocal]。 */
    val session: BizSession = BizSession(endpoints, EncryptedTokenStore(File(context.filesDir, "huanger/biz-tokens.bin"), cipher),
        plainHttp, userAgent = USER_AGENT, onSignedOut = {
            noteSignOutDiag(session.lastSignOut)
            noteSignedOut(signedOutCopy(session.signedOutReason, onlineDevices(), session.signedOutBy)); signOutLocal()
        })

    /**
     * 服务端拒绝续期而退出时留一条诊断(0.7.3.8,13r 被登出只能靠服务器日志反推):写进日志,存下来给「复制诊断信息」用。
     * 不带令牌;用 commit 同步写,退出后可能马上重启进程封存数据。
     */
    private fun noteSignOutDiag(d: BizSession.SignOutDiag?) {
        d ?: return
        android.util.Log.w("HuangerAccount", "signed out by server: ${d.line()}")
        runCatching {
            context.getSharedPreferences("huanger_signed_out", Context.MODE_PRIVATE).edit()
                .putString(SIGN_OUT_DIAG, BizJson.encodeToString(BizSession.SignOutDiag.serializer(), d)).commit()
        }
    }

    /** 最近一次服务端拒绝续期而退出的诊断(诊断信息用);没有为 null。 */
    fun lastServerSignOut(): BizSession.SignOutDiag? = runCatching {
        context.getSharedPreferences("huanger_signed_out", Context.MODE_PRIVATE).getString(SIGN_OUT_DIAG, null)
            ?.let { BizJson.decodeFromString(BizSession.SignOutDiag.serializer(), it) }
    }.getOrNull()

    /**
     * 被挤下线的说明存下来(0.6.16.1 B5):这次请求时就在登录页显示;App 被杀了、下次打开时也还在,显示过才清。
     */
    private fun noteSignedOut(text: String) {
        signedOutNote.value = text
        context.getSharedPreferences("huanger_signed_out", Context.MODE_PRIVATE).edit().putString("note", text).apply()
    }

    /** 登录页显示过说明后调:清掉内存和存下的那句。 */
    fun signedOutNoteShown() {
        signedOutNote.value = null
        context.getSharedPreferences("huanger_signed_out", Context.MODE_PRIVATE).edit().remove("note").apply()
    }

    /**
     * 不是用户自己退出、而是服务端拒了续期(多半是别的手机登录把这台挤下线,也可能登录过期)时给登录页的一句说明;
     * 登录页显示后清掉。
     */
    val signedOutNote = MutableStateFlow<String?>(
        context.getSharedPreferences("huanger_signed_out", Context.MODE_PRIVATE).getString("note", null))

    init {
        active = BizAuthInterceptor(endpoints, session)
        val app = context.applicationContext
        deviceHeader = { DeviceContext.header(app) }
        attestHeader = { if (PrivacyGate.granted(app)) AppAttest.header() else null }
    }

    private val _user = MutableStateFlow(load())
    val user: StateFlow<HuangerUser?> = _user.asStateFlow()

    val signedIn: Boolean get() = _user.value != null

    /** 当前账号的昵称、头像缓存(抽屉头部先显示它,后台刷新;见 [ProfileCache])。 */
    val profile = ProfileCache()

    /**
     * 模型来源:都要先登录闲晃。默认用闲晃官方云端模型;在模型页连上自己的服务商、选好主模型后才算用自己的
     * (只打开页面不改)。换回官方时重新接上闲晃的模型,自己的那套选择留着,见 [modelSource]。
     */
    private val prefs = context.getSharedPreferences("huanger_account", Context.MODE_PRIVATE)
    private val _ownModels = MutableStateFlow(prefs.getBoolean("own_models", false))
    val ownModels: StateFlow<Boolean> = _ownModels.asStateFlow()
    private fun setOwnModels(on: Boolean) {
        prefs.edit().putBoolean("own_models", on).apply()
        _ownModels.value = on
    }

    val modelSource: ai.xianhuang.agent.settings.ModelSource = object : ai.xianhuang.agent.settings.ModelSource {
        override val own: StateFlow<Boolean> get() = ownModels

        override fun useOfficial(): Boolean {
            synchronized(stateLock) {
                providers().parkOwnRoles()
                setOwnModels(false)
            }
            // 令牌已经没了(续期被拒)就不接,按登录失效处理,免得重启时才突然退回登录页
            if (ensureModels() != Ensure.Failed) return true
            // 没接上:主模型还是自己的,开关跟着它
            synchronized(stateLock) { if (!providers().mainIsOfficial() && providers().roles.value.main != null) setOwnModels(true) }
            return false
        }

        // 和 [ensureModels] 互斥:选好主模型到改开关之间不能被它换回官方
        override fun useOwn(apply: () -> Unit): Boolean = synchronized(stateLock) {
            val store = providers()
            if (store.mainIsOfficial()) store.restoreOwnRoles()
            apply()
            (store.roles.value.main != null && !store.mainIsOfficial()).also { if (it) setOwnModels(true) }
        }
    }

    /** 能开始用了:登录了闲晃(模型默认由闲晃提供)。 */
    fun ready(): Boolean = signedIn

    /** 网关失效(401)时调:清掉本机会话,界面回到登录页。 */
    fun expire() { signedOutNote.value = KICKED_NOTE; signOutLocal() }

    suspend fun sendCode(phone: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching { post("/auth/send-code", buildJsonObject { put("phone", phone) }); Unit }
    }

    suspend fun login(phone: String, code: String): Result<HuangerUser> = withContext(Dispatchers.IO) {
        runCatching { finishLogin(post("/auth/login", buildJsonObject { put("phone", phone); put("code", code); put("kickCheck", true) }), phone) }
    }

    /**
     * 登录前预检确认(0.6.17):登录回 [HuangerError.kick] 时,用户看过会下线的手机、点了确认,凭票据完成登录(那台手机下线)。
     * 票据 10 分钟、一次性;过期回 ticket_expired,回登录页重来。[phone] 是这次登录的手机号(验证码登录时已知)。
     */
    suspend fun confirmLogin(ticket: String, phone: String?): Result<HuangerUser> = withContext(Dispatchers.IO) {
        runCatching { finishLogin(post("/auth/confirm-login", buildJsonObject { put("ticket", ticket) }), phone) }
    }

    /** 邀请制下新账号带邀请码完成登录([ticket] 来自上一次 [HuangerError.ticket])。 */
    suspend fun redeemInvite(ticket: String, invite: String, phone: String?): Result<HuangerUser> = withContext(Dispatchers.IO) {
        runCatching { finishLogin(post("/auth/invite", buildJsonObject { put("ticket", ticket); put("invite", invite.trim().uppercase()) }), phone) }
    }

    /**
     * 抢一个内测邀请码(登录后的邀请码页,凭这次登录的票据,一键登录也能抢)。
     * 抢到返回 [GrabResult.Got];这一批抢完返回 [GrabResult.SoldOut](带下一次发放时间);失败抛错。
     */
    suspend fun grabInvite(ticket: String): Result<GrabResult> = withContext(Dispatchers.IO) {
        runCatching { GrabResult.parse(post("/invites/grab", buildJsonObject { put("ticket", ticket) })) }
    }

    /**
     * 本机号码一键登录:运营商 token 换闲晃账号(后端 /auth/onekey,返回与 /auth/login 相同;
     * 邀请制下新账号同样回 invite_required 和票,[invite] 是用户已填的邀请码,可空)。
     */
    suspend fun loginOneKey(token: String, invite: String? = null): Result<HuangerUser> = withContext(Dispatchers.IO) {
        runCatching {
            val body = buildJsonObject { put("token", token); put("kickCheck", true); invite?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }?.let { put("invite", it) } }
            finishLogin(post("/auth/onekey", body), null)
        }
    }

    /** 微信授权回来的 code 换闲晃账号(网关 /auth/wechat)。 */
    suspend fun loginWechat(code: String): Result<HuangerUser> = withContext(Dispatchers.IO) {
        runCatching { finishLogin(post("/auth/wechat", buildJsonObject { put("code", code); put("kickCheck", true) }), null) }
    }

    private fun finishLogin(o: JsonObject, phone: String?): HuangerUser {
        val u = o["user"]!!.jsonObject
        // 业务令牌在顶层(和 /auth/refresh 同形);老后端只给 hgr_ 时登录不算成功
        val tokens = runCatching { BizJson.decodeFromJsonElement(TokenPairWire.serializer(), o["session"] as? JsonObject ?: o).toTokens(System.currentTimeMillis()) }.getOrNull()
            ?: throw HuangerError(500, "登录服务正在升级，请稍后再试", "no_business_token")
        val user = HuangerUser(u["id"]!!.jsonPrimitive.content, u["phone"]?.jsonPrimitive?.contentOrNull ?: phone.orEmpty())
        submissionTransition = true
        try {
            session.start(tokens.copy(accountId = user.accountId))
            // 和 [signOutLocal] 互斥(#24):退出不能接回半截账号与模型状态。
            synchronized(stateLock) {
                if (!session.signedIn) throw HuangerError(401, "登录没完成，请再试一次", "session_lost")
                save(user)
                _user.value = user
                // 选过自己的 Key 却没有主模型时,登录后退回官方模型。
                if (ModelReadiness.fallBackToOfficial(_ownModels.value, providers().roles.value.main != null)) {
                    setOwnModels(false)
                }
                if (!_ownModels.value) connectModels(user)
            }
        } finally { submissionTransition = false }
        afterSignIn(user)
        // 正版校验(后端 ADR 0062):换了账号,凭证作废,后台重新取
        AppAttest.clear(); AppAttest.refreshAsync()
        // 冷静期内重新登录:服务端已取消注销,告诉用户一声
        if (o["deletionCancelled"]?.jsonPrimitive?.contentOrNull == "true") {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                android.widget.Toast.makeText(context, "已取消注销，账号恢复正常", android.widget.Toast.LENGTH_LONG).show()
            }
        }
        return user
    }

    /** 退出登录:先在服务端吊销这次会话(`POST /auth/logout`,确认不了也照样清本机),再清本机。 */
    suspend fun signOut() = withContext(Dispatchers.IO) {
        if (session.signedIn) runCatching {
            http.newCall(Request.Builder().url(endpoints.api("/auth/logout")).header("User-Agent", USER_AGENT)
                .post("{}".toRequestBody(JSON_TYPE)).build()).execute().close()
        }
        signOutLocal()
    }

    /**
     * 注销账号(/me/deletion):账号进入 7 天冷静期,所有设备立即下线,本机随之退出;冷静期内用同一手机号
     * 重新登录即取消注销,到期后服务端清除账号数据(含云端备份)。成功返回冷静期结束时间(ISO 字符串)。
     * 失败原样带回服务端的提示(如还有未结束的路线不能注销)。
     */
    suspend fun requestDeletion(): Result<String> = withContext(Dispatchers.IO) {
        _user.value ?: return@withContext Result.failure(HuangerError(401, "未登录"))
        runCatching {
            val o = authedPost("/me/deletion", JsonObject(emptyMap()))
            signOutLocal()
            o["coolingEndsAt"]?.jsonPrimitive?.contentOrNull.orEmpty()
        }
    }

    /** 注销预览(`GET /me/deletion/preview`,后端 0.6.17):注销完成时将作废的会员、点数、新人礼。老后端没有时失败。 */
    suspend fun deletionPreview(): Result<DeletionPreview> = withContext(Dispatchers.IO) {
        _user.value ?: return@withContext Result.failure(HuangerError(401, "未登录"))
        runCatching { parseDeletionPreview(get("/me/deletion/preview")) }
    }

    @Volatile private var submissionTransition = false

    /** Explicit one-shot submissions pin credentials; never borrow a later account's token. */
    internal fun submissionToken(expectedAccount: String?): String? {
        check(!submissionTransition && _user.value?.accountId == expectedAccount) { "账号已切换" }
        val token = if (expectedAccount == null) null else session.accessToken()
        return synchronized(stateLock) {
            check(!submissionTransition && _user.value?.accountId == expectedAccount && session.peekAccessToken() == token) { "账号已切换" }
            token.also { if (expectedAccount != null) checkNotNull(it) { "请先登录" } }
        }
    }

    private fun signOutLocal() {
        val was = _user.value?.accountId
        meSignupNotice = MeSignupNotice.Unknown
        session.clear()
        AppAttest.clear()
        synchronized(stateLock) {
            file.delete()
            _user.value = null
            profile.clear()
            providers().providers.value.filter { it.name == PROVIDER_NAME }.forEach { providers().removeProvider(it.id) }
        }
        if (was != null) onSignedOut?.invoke(was, AccountData.afterSignOut(context, was))
    }

    /**
     * 退出登录之后(账号文件已删):App 停任务、撤闹钟、清网页登录态;第二个参数为 true 时随后重启进程完成封存。
     * 由 App 设置。
     */
    @Volatile var onSignedOut: ((accountId: String, seal: Boolean) -> Unit)? = null

    /** 登录后需要重启进程(解开这个账号的封存数据)或问用户怎么处理本机旧记录时,App 处理。 */
    @Volatile var onVaultAction: ((accountId: String, action: ai.xianhuang.agent.core.account.AccountVault.AfterLogin) -> Unit)? = null

    /** 登录后取回这个账号的数据密钥,交给 [AccountData];取不到(断网、老后端)不影响登录。 */
    private fun afterSignIn(user: HuangerUser) {
        val dek = runCatching {
            val k = get("/me/data-key")["key"]?.jsonPrimitive?.contentOrNull ?: return@runCatching null
            java.util.Base64.getDecoder().decode(k).takeIf { it.size == 32 }
        }.onFailure { android.util.Log.w("HuangerAccount", "data key unavailable", it) }.getOrNull()
        val action = AccountData.afterSignIn(context, user.accountId, dek)
        dek?.fill(0)
        if (action != ai.xianhuang.agent.core.account.AccountVault.AfterLogin.Nothing) onVaultAction?.invoke(user.accountId, action)
    }

    /**
     * 已登录、但上次登录时没取到数据密钥(断网):启动时补取一次,取到后封存功能才生效。
     */
    fun ensureDataKey() {
        val u = _user.value ?: return
        if (runCatching { AccountData.vault(context).hasKey(ai.xianhuang.agent.core.account.AccountVault.hash(u.accountId)) }.getOrDefault(true)) return
        afterSignIn(u)
    }

    /** 本机明文是不是当前账号的(定时任务、云同步执行前查)。 */
    fun plainIsOurs(): Boolean = AccountData.plainIsOurs(context, _user.value?.accountId)

    /** 官方模型模式下补模型的结果。 */
    enum class Ensure { NotNeeded, Repaired, SignedOut, Failed }

    /**
     * 已登录、用官方模型时确认主模型 / 看图 / 轻量都指向闲晃官方模型,没接好(老版本、被删、升级途中被清掉)就补上。
     * 启动时、对话页发现缺主模型时都调。令牌已经没了(续期被拒后账号却还留着)时按「登录已失效」退出本机,
     * 界面回到登录页,而不是留在「已登录却没有模型」的样子(#24)。
     */
    fun ensureModels(): Ensure {
        val action = synchronized(stateLock) {
            val u = _user.value
            val store = providers()
            if (ModelReadiness.leftoverOwn(_ownModels.value, store.mainIsOfficial())) setOwnModels(false)
            val p = store.providers.value.firstOrNull { it.name == PROVIDER_NAME && it.baseUrl == llmBase() }
            val main = store.configFor(ModelRole.Main)
            val needs = ModelReadiness.officialNeedsRepair(p, p?.let { store.hasKey(it.id) } == true, main?.providerId, main?.capabilities,
                SESSION_HEADER, MAIN_WINDOW, MAIN_CAPS.undeclaredToolCalls)
            when (ModelReadiness.ensure(_ownModels.value, u != null, session.signedIn, needs)) {
                ModelReadiness.Action.Nothing -> return Ensure.NotNeeded
                ModelReadiness.Action.Connect -> return runCatching { connectModels(u!!) }
                    .fold({ if (store.roles.value.main != null) Ensure.Repaired else Ensure.Failed }, { Ensure.Failed })
                ModelReadiness.Action.SignOut -> ModelReadiness.Action.SignOut
            }
        }
        // 退出放到锁外:signOutLocal 先取会话锁再取 stateLock(和续期被拒时的顺序一致)
        check(action == ModelReadiness.Action.SignOut)
        signedOutNote.value = KICKED_NOTE
        signOutLocal()
        return Ensure.SignedOut
    }

    @Suppress("UNUSED_PARAMETER")
    private fun connectModels(u: HuangerUser) {
        val store = providers()
        // 地址变了(测试服 / 正式服)的旧连接先删掉
        store.providers.value.filter { it.name == PROVIDER_NAME && it.baseUrl != llmBase() }.forEach { store.removeProvider(it.id) }
        val models = listOf(MAIN, VISION, LIGHT).map { ListedModel(it) }
        // 会话号放 X-Huanger-Session:网关按对话记下每次调用的点数,App 据此显示每个对话、每一轮花了多少点。
        // 不存 Key:请求经 [http] 的拦截器带最新的访问令牌(过期时串行刷新后重发),见 ProviderStore.officialHttp
        val p = store.connect(PROVIDER_NAME, ProviderConfig.Kind.OpenAiCompat, llmBase(), "", models,
            sessionHeader = SESSION_HEADER, verified = models.map { it.id }.toSet())
        // 官方模型的能力由这一版定:升级上来的旧配置(不带新加的能力位)跟着换
        store.use(ModelRole.Main, p.id, MAIN, MAIN_CAPS, refreshCaps = true)
        store.use(ModelRole.Vision, p.id, VISION, VISION_CAPS, refreshCaps = true)
        store.use(ModelRole.Light, p.id, LIGHT, LIGHT_CAPS, refreshCaps = true)
    }

    // ---------- 点数 ----------
    private val _points = MutableStateFlow<HuangerPoints?>(null)
    /** 今日点数(每天 1000 点);没登录、还没取到时为 null。 */
    val points: StateFlow<HuangerPoints?> = _points.asStateFlow()

    /** 从网关取今日点数;失败就留着上次的。 */
    suspend fun refreshPoints() = withContext(Dispatchers.IO) {
        _user.value ?: run { _points.value = null; return@withContext }
        runCatching {
            val me = get("/me")
            (me["perks"] as? JsonObject)?.get("cloudBackup")?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull()
                ?.let { prefs.edit().putBoolean(PERK_BACKUP, it).apply() }
            // 没给 conversationSync(老后端)时按 cloudBackup 算
            val perks = me["perks"] as? JsonObject
            (perks?.get("conversationSync") ?: perks?.get("cloudBackup"))?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull()
                ?.let { prefs.edit().putBoolean(PERK_SYNC, it).apply(); _syncPerk.value = it }
            meSignupNotice = parseMeSignupNotice(me)
            _points.value = parsePoints(me) ?: return@runCatching
        }
    }

    /** 上次刷 /me 时的 `signupNotice`(后端 ADR 0052);没刷到、老后端为 Unknown。换号时清掉。 */
    @Volatile private var meSignupNotice: MeSignupNotice = MeSignupNotice.Unknown

    /** 某个对话每次调模型花的点数(时刻, 点数),按时刻排好;取不到为 null。 */
    suspend fun conversationPoints(session: String): List<Pair<Long, Double>>? = withContext(Dispatchers.IO) {
        _user.value ?: return@withContext null
        runCatching {
            (get("/me/points?session=" + java.net.URLEncoder.encode(session, "UTF-8"))["items"] as? kotlinx.serialization.json.JsonArray)
                ?.mapNotNull { e ->
                    val a = e as? kotlinx.serialization.json.JsonArray ?: return@mapNotNull null
                    val at = a.getOrNull(0)?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: return@mapNotNull null
                    at to (a.getOrNull(1)?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: 0.0)
                }
        }.getOrNull()
    }

    /** 自己的邀请码(`GET /v1/huanger/me/invites`,后端第一次查时生成);后端没有这个接口时失败。令牌由拦截器带。 */
    suspend fun invites(): Result<HuangerInvites> = withContext(Dispatchers.IO) {
        _user.value ?: return@withContext Result.failure(HuangerError(401, "未登录"))
        runCatching { parseInvites(get("/me/invites")) }
    }

    // ---------- 注册送会员(后端 ADR 0029) ----------
    private val promoApi: HuangerApi by lazy { api { base() } }

    /** 资格与弹窗内容(`GET /v1/huanger/me/signup-promo`);没登录、后端没有这个接口时失败。 */
    suspend fun signupOffer(): Result<SignupOffer> {
        _user.value ?: return Result.failure(HuangerError(401, "未登录"))
        return runCatching { parseSignupOffer(promoApi.get("/me/signup-promo")) }
    }

    /**
     * 领取注册送的会员(`POST /v1/huanger/me/signup-promo/claim`):每个账号只送一次,之前领过回 already=true,也当成功。
     * 成功后本机记下(再也不弹),并刷新点数与会员状态。
     */
    suspend fun claimSignupPromo(): Result<SignupClaim> {
        val u = _user.value ?: return Result.failure(HuangerError(401, "未登录"))
        return runCatching { parseSignupClaim(promoApi.post("/me/signup-promo/claim", JsonObject(emptyMap()))) }
            .onSuccess { prefs.edit().putBoolean(promoClaimedKey(u.accountId), true).apply(); refreshPoints() }
    }



    /**
     * 注册送会员到账(0.6.16 起后端自动发放):数据源与「只弹一次」的本机记录,见 SignupWelcome.kt。
     * 后端字段换了只换 [signupGrants] 这一层。
     */
    val signupGrants: SignupGrantSource by lazy {
        SignupPromoGrantSource(::signupOffer, ::claimSignupPromo, memberUntil = { _points.value?.memberUntil },
            meNotice = { meSignupNotice }, noticeShown = ::signupNoticeShown)
    }

    /** 确认「已到账」弹过(`POST /v1/huanger/me/signup-promo/notice-shown`,幂等);弹过后清掉本机缓存的 signupNotice。 */
    suspend fun signupNoticeShown(): Result<Unit> {
        _user.value ?: return Result.failure(HuangerError(401, "未登录"))
        meSignupNotice = MeSignupNotice.None
        return runCatching { promoApi.post("/me/signup-promo/notice-shown", JsonObject(emptyMap())); Unit }
    }

    /** 同一次启动里每个账号只问一次;老后端再加 [signupWelcomeStore] 本机记录。 */
    val signupWelcome: SignupWelcomeFlow by lazy { SignupWelcomeFlow(signupWelcomeStore) }
    /**
     * 老后端(没有 showNotice / signupNotice)下「已到账」提醒弹过没有:单独一个 signup_welcome.xml,按账号 id 记。不放 huanger_account.xml——那份退出登录时清掉,
     * 换号再登回来会再弹一次;也不进封存清单,同一台手机上一个账号永远只弹一次。
     */
    val signupWelcomeStore: SignupWelcomeStore by lazy { PrefsSignupWelcomeStore(context.getSharedPreferences("signup_welcome", Context.MODE_PRIVATE)) }

    private fun promoClaimedKey(account: String) = "signup_promo_claimed_$account"

    // ---------- 会员购买(后端 ADR 0037) ----------
    /**
     * 下单买 [tier] 一个月(`POST /me/membership/orders {tier, channel}`,[channel] wechat_app / alipay_app),
     * 返回订单与拉起对应支付的参数(微信 wechat{…}、支付宝 alipay{orderStr})。
     */
    suspend fun createMemberOrder(tier: String, channel: String = PayChannel.Wechat.orderChannel): Result<MemberOrder> {
        _user.value ?: return Result.failure(HuangerError(401, "未登录"))
        return runCatching {
            MemberOrder.parse(promoApi.post("/me/membership/orders", buildJsonObject { put("tier", tier); put("channel", channel) }))
        }
    }

    /** 买会员某一档的预览(`GET /me/membership/quote?tier=`,0.6.17):开通/续期/升级/降级,升级时的抵扣与应付。老后端没有为失败。 */
    suspend fun memberQuote(tier: String): Result<MemberQuote> {
        _user.value ?: return Result.failure(HuangerError(401, "未登录"))
        return runCatching { MemberQuote.parse(promoApi.get("/me/membership/quote?tier=${java.net.URLEncoder.encode(tier, "UTF-8")}")) }
    }

    /** 下单买点数包(`POST /me/points/orders {packId, channel}`),返回订单与拉起支付的参数(同会员订单)。 */
    suspend fun createPointsOrder(packId: String, channel: PayChannel): Result<MemberOrder> {
        _user.value ?: return Result.failure(HuangerError(401, "未登录"))
        return runCatching { MemberOrder.parse(promoApi.post("/me/points/orders", pointsOrderBody(packId, channel))) }
    }

    /** 点数包查单(`GET /me/points/orders/:id`):还没付时服务端会顺便向渠道查一次,付了点数就已经到账。 */
    suspend fun pointsOrder(id: String): Result<MemberOrder> {
        _user.value ?: return Result.failure(HuangerError(401, "未登录"))
        return runCatching { MemberOrder.parse(promoApi.get("/me/points/orders/${java.net.URLEncoder.encode(id, "UTF-8")}")) }
    }

    /** 查单(`GET /me/membership/orders/:id`):还没付时服务端会顺便向支付渠道查一次,付了就已经发好会员。 */
    suspend fun memberOrder(id: String): Result<MemberOrder> {
        _user.value ?: return Result.failure(HuangerError(401, "未登录"))
        return runCatching { MemberOrder.parse(promoApi.get("/me/membership/orders/${java.net.URLEncoder.encode(id, "UTF-8")}")) }
    }

    // ---------- 开发票(会员服务期结束后,运营人工开电子普通发票) ----------
    /** 能开票的已付会员订单(`GET /me/invoices/eligible`)。 */
    suspend fun invoiceOrders(): Result<List<InvoiceOrder>> {
        _user.value ?: return Result.failure(HuangerError(401, "未登录"))
        return runCatching { InvoiceOrder.parseList(promoApi.get("/me/invoices/eligible")) }
    }

    /** 提交开票申请(`POST /me/invoices`);服务期没结束回 409 invoice_not_yet,message 由服务端写好。 */
    suspend fun applyInvoice(form: InvoiceForm): Result<Invoice?> {
        _user.value ?: return Result.failure(HuangerError(401, "未登录"))
        return runCatching { Invoice.parse(promoApi.post("/me/invoices", form.body())) }
    }

    // ---------- 防刷:限额、动作上报、设备与申请 ----------
    /** 后端下发的限额;取不到用上次存的,再没有用默认。 */
    fun limits(): GuardLimits = GuardLimits.parse(prefs.getString("guard_limits", null))

    /** 同时在线几台(后端 /me/limits 的 onlineDevices);没取到过按 3。 */
    fun onlineDevices(): Int = runCatching {
        (json.parseToJsonElement(prefs.getString("guard_limits", null) ?: "{}") as JsonObject)["onlineDevices"]
            ?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.toInt()?.takeIf { it > 0 }
    }.getOrNull() ?: 3

    private val _syncPerk = MutableStateFlow(prefs.getBoolean(PERK_SYNC, false))
    /** 对话云端同步(高级会员权益);上次从后端取到的,没取过为 false。 */
    val syncPerk: StateFlow<Boolean> = _syncPerk.asStateFlow()
    /** 后端说不是会员(上传回 403 member_required)时由同步那边调。 */
    fun markSyncPerk(on: Boolean) { prefs.edit().putBoolean(PERK_SYNC, on).apply(); _syncPerk.value = on }

    /** 会员权益里同时跑几个任务(高级会员 3、其余 1);没登录、用自己的模型或后端没给时为 null(不限)。 */
    /** 登录了、但这台手机还没存下过 /me/limits(新装、刚登录):这时 [webSearchOn] 只能按默认 false。 */
    fun limitsUnknown(): Boolean = signedIn && prefs.getString("guard_limits", null) == null

    /** 联网搜索能不能用:登录了、后端开了(按上次取到的 /me/limits)。 */
    fun webSearchOn(): Boolean = signedIn && limits().webSearch

    fun parallelPerk(): Int? = if (!signedIn || ownModels.value) null else limits().parallelTasks

    /** 会员权益里的云端备份记忆和技能;后端没给权益时为 true(照旧备份)。 */
    fun cloudBackupPerk(): Boolean = prefs.getBoolean(PERK_BACKUP, true)

    /** 从后端取一次限额并存下(登录后、开任务前调;失败留着上次的)。 */
    suspend fun refreshLimits() = withContext(Dispatchers.IO) {
        _user.value ?: return@withContext
        runCatching { get("/me/limits") }.onSuccess { prefs.edit().putString("guard_limits", it.toString()).apply() }
    }

    /** 后端决策模型的状态(上次取到的);没取到过为 null。见 [DecisionAccess]。 */
    fun decisionStatus(): ai.xianhuang.agent.core.decision.DecisionStatus? =
        prefs.getString(DECISION_STATUS, null)?.let { ai.xianhuang.agent.core.decision.HttpDecisionModel.parseStatus(it) }

    /**
     * [decisionStatus] 里这个版本、现在登录的这个账号自己取到的那份;升级前存下的、别的账号留下的不算,为 null。
     * 跟着后端定档时只认这份(见 [DecisionAccess.forRun]):后端的档按账号灰度、会改,旧版本或别的账号留下的缓存
     * 不能替这个版本、这个账号开场景。
     */
    fun decisionStatusFetchedHere(): ai.xianhuang.agent.core.decision.DecisionStatus? =
        DecisionAccess.fetchedHere(decisionStatus(), prefs.getString(DECISION_STATUS_BY, null), BuildConfig.VERSION_CODE, _user.value?.accountId)

    /**
     * 取一次后端决策模型的状态(`GET /v1/huanger/decision/status`)并存下,连同是哪个版本、哪个账号取的、什么时候取的;
     * 启动、登录后调,之后到期重取见 [refreshDecisionStatusIfStale]。
     * 没登录、用自己的模型时不取;失败(老后端没有这个接口、断网、回的认不出)留着上次的。
     */
    suspend fun refreshDecisionStatus() = withContext(Dispatchers.IO) {
        val accountId = _user.value?.accountId ?: return@withContext
        if (_ownModels.value) return@withContext
        runCatching { get(ai.xianhuang.agent.core.decision.HttpDecisionModel.STATUS_PATH) }
            .onSuccess { o ->
                if (ai.xianhuang.agent.core.decision.HttpDecisionModel.parseStatus(o.toString()) != null) prefs.edit()
                    .putString(DECISION_STATUS, o.toString())
                    .putString(DECISION_STATUS_BY, DecisionAccess.stamp(BuildConfig.VERSION_CODE, accountId))
                    .putLong(DECISION_STATUS_AT, System.currentTimeMillis()).apply()
            }
    }

    /** [decisionStatusFetchedHere] 那份是什么时候取到的;没有那份、0.7.3.6 之前存下的(没记时间)为 null。 */
    fun decisionStatusFetchedAt(): Long? =
        prefs.getLong(DECISION_STATUS_AT, 0L).takeIf { it > 0L && decisionStatusFetchedHere() != null }

    @Volatile private var loopTiersCache: Pair<String, Map<String, ai.xianhuang.agent.core.rules.Tier>>? = null

    /**
     * 测试包按账号降档(0.7.3.6):这个版本、这个账号取到的状态里的 `loopTiers`,只留试用规则键(见 [DecisionAccess.accountLoopTiers])。
     * 正式包(`BuildConfig.EVAL_BUILD` 假)直接为空、不读不解析。主循环每次判规则都会问,按存着的原文缓存。
     */
    fun evalLoopTiers(): Map<String, ai.xianhuang.agent.core.rules.Tier> {
        if (!BuildConfig.EVAL_BUILD) return emptyMap()
        val key = listOf(prefs.getString(DECISION_STATUS, null), prefs.getString(DECISION_STATUS_BY, null), _user.value?.accountId).joinToString("\u0000")
        loopTiersCache?.takeIf { it.first == key }?.let { return it.second }
        val tiers = DecisionAccess.accountLoopTiers(true, decisionStatusFetchedHere())
        loopTiersCache = key to tiers
        return tiers
    }

    /** 决策档位的到期重取(APP-3):距上次取到满 30 分钟、离上次去取满 1 分钟才真的取。 */
    private val decisionRefresh by lazy {
        DecisionStatusRefresh(System::currentTimeMillis, ::decisionStatusFetchedAt) { refreshDecisionStatus() }
    }
    private val decisionScope by lazy { kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO) }

    /** 回前台时调:档位到期就重取一次(没登录、用自己的模型时不取;失败留旧值)。 */
    suspend fun refreshDecisionStatusIfStale() {
        if (_user.value == null || _ownModels.value) return
        decisionRefresh.refreshIfStale()
    }

    /** 开任务时调([DecisionAccess.forRun]):到期就在后台重取,不阻塞调用方。 */
    fun refreshDecisionStatusSoon() {
        if (_user.value == null || _ownModels.value || !decisionRefresh.due()) return
        decisionScope.launch { runCatching { decisionRefresh.refreshIfStale() } }
    }

    /** 报一次动作(只有包名和类型),返回后端的结论;失败为 null。 */
    fun reportAction(app: String, action: String): ActionVerdict? {
        _user.value ?: return null
        return runCatching {
            val o = authedPost("/me/actions", buildJsonObject { put("app", app); put("action", action) })
            fun b(k: String) = o[k]?.jsonPrimitive?.contentOrNull == "true"
            ActionVerdict(o["count"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0, o["limit"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0, b("confirm"), b("pause"))
        }.getOrNull()
    }

    /** 同类动作的每日上限,所有任务共用一份(当天的计数跨任务累计)。 */
    val actionQuota: GatewayActionQuota by lazy {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
        GatewayActionQuota(::reportAction, { limits().actionDaily }, { block -> scope.launch { block() } })
    }

    /**
     * 现在有没有进行中的大赛活动(`GET /campaigns/current`,后端 docs/huanger-campaign.md):有返回 true,
     * `{current: null}` 返回 false;没登录或请求失败为 null(调用方沿用上一次的结果,见 [CampaignEntryStore])。
     */
    suspend fun campaignLive(): Boolean? = withContext(Dispatchers.IO) {
        _user.value ?: return@withContext null
        runCatching { CampaignEntryStore.parse(get("/campaigns/current")) }.getOrNull()
    }

    /** AI 电话能选的音色(后端当前合成模型放出来的);没登录、取不到为 null。每种语言的第一个是后端的默认。 */
    suspend fun ttsVoices(): List<TtsVoice>? = withContext(Dispatchers.IO) {
        _user.value ?: return@withContext null
        runCatching {
            (get("/tts/voices")["voices"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { v ->
                val o = v as? JsonObject ?: return@mapNotNull null
                fun s(k: String) = o[k]?.jsonPrimitive?.contentOrNull.orEmpty()
                TtsVoice(s("id"), s("lang"), s("gender"), s("name")).takeIf { it.id.isNotBlank() }
            }
        }.getOrNull()
    }

    /** 这个账号绑过的设备和提交过的申请。 */
    suspend fun devices(): Result<AccountDevices> = withContext(Dispatchers.IO) {
        _user.value ?: return@withContext Result.failure(HuangerError(401, "未登录"))
        runCatching { AccountDevices.parse(get("/me/devices")) }
    }

    /** 提交申请:换机解绑(unbind,带要解绑的设备)、放宽限额(limits)、申诉(appeal)。运营在后台审批。 */
    suspend fun submitRequest(kind: String, content: String, did: String? = null): Result<Unit> = withContext(Dispatchers.IO) {
        _user.value ?: return@withContext Result.failure(HuangerError(401, "未登录"))
        runCatching {
            authedPost("/me/requests", buildJsonObject { put("kind", kind); put("content", content); did?.let { put("did", it) } })
            Unit
        }
    }

    /**
     * 按指定基址调晃儿接口的封装:业务令牌(经 [http] 拦截器,401 串行刷新)、设备头、User-Agent 与错误格式和本类 get/post 一致,
     * 只是基址由调用方定。路书([lushuApi])和其余接口同走 [base]。没登录时调用抛 401。
     */
    internal fun api(base: () -> String): HuangerApi =
        HuangerApi(base, { if (session.signedIn) "" else null }, { mapOf("User-Agent" to USER_AGENT) })

    /**
     * 拉四步法材料(`GET /assist`,按账号灰度)带的访问令牌;没登录为 null。快到期时先刷新,阻塞,不要在主线程调。
     * 和账号对不对得上由 [ai.xianhuang.agent.settings.AssistStore] 取令牌前后各看一次账号来核。
     */
    internal fun assistToken(): String? = if (_user.value == null) null else session.accessToken()

    internal fun telemetryToken(expected: HuangerUser): String? {
        if (submissionTransition || _user.value != expected) return null
        val token = session.peekAccessToken()
        return synchronized(stateLock) {
            token.takeIf { !submissionTransition && _user.value == expected && session.peekAccessToken() == token }
        }
    }

    /** 路书接口用的封装(基址 [lushuBase])。 */
    internal val lushuApi: HuangerApi by lazy { api(::lushuBase) }

    // ---------- HTTP ----------
    /** 登录后的晃儿接口:经 [http] 自动带业务令牌(401 时串行刷新);设备头由 [deviceInterceptor] 加。 */
    private fun get(path: String): JsonObject =
        call(http, Request.Builder().url(base() + path).header("User-Agent", USER_AGENT).get().build())

    private fun authedPost(path: String, body: JsonObject): JsonObject =
        call(http, Request.Builder().url(base() + path).header("User-Agent", USER_AGENT).post(body.toString().toRequestBody(JSON_TYPE)).build())

    private fun call(client: OkHttpClient, req: Request): JsonObject {
        client.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            val o = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
            if (!r.isSuccessful) {
                val err = o?.get("error") as? JsonObject
                throw HuangerError(r.code, err?.get("message")?.jsonPrimitive?.contentOrNull ?: httpFailed(r.code),
                    err?.get("code")?.jsonPrimitive?.contentOrNull)
            }
            return o ?: JsonObject(emptyMap())
        }
    }

    /** 登录前的接口(发码、登录、抢邀请码):不带令牌。 */
    private fun post(path: String, body: JsonObject): JsonObject {
        val req = Request.Builder().url(base() + path)
            .header("User-Agent", USER_AGENT)
            .post(body.toString().toRequestBody(JSON_TYPE)).build()
        plainHttp.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            val o = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
            if (!r.isSuccessful) {
                val err = o?.get("error") as? JsonObject
                val msg = err?.get("message")?.jsonPrimitive?.contentOrNull
                throw HuangerError(r.code, msg ?: httpFailed(r.code),
                    err?.get("code")?.jsonPrimitive?.contentOrNull, o?.get("ticket")?.jsonPrimitive?.contentOrNull,
                    kick = KickPreview.parse(err?.get("details") as? JsonObject))
            }
            return o ?: JsonObject(emptyMap())
        }
    }

    // ---------- 本机存储 ----------
    /** 读本机账号;没有业务令牌(老版本只存了 hgr_)的清掉,当作没登录(要重新登录)。 */
    private fun load(): HuangerUser? {
        val u = runCatching {
            val o = json.parseToJsonElement(cipher.decrypt(file.readBytes()).toString(Charsets.UTF_8)).jsonObject
            HuangerUser(o["accountId"]!!.jsonPrimitive.content, o["phone"]?.jsonPrimitive?.contentOrNull)
        }.getOrNull()
        if (u != null && !session.signedIn) {
            file.delete()
            providers().providers.value.filter { it.name == PROVIDER_NAME }.forEach { providers().removeProvider(it.id) }
            return null
        }
        return u
    }

    private fun save(u: HuangerUser) {
        file.parentFile?.mkdirs()
        val text = buildJsonObject { put("accountId", u.accountId); u.phone?.let { put("phone", it) } }.toString()
        val tmp = File(file.path + ".tmp")
        tmp.writeBytes(cipher.encrypt(text.toByteArray()))
        if (!tmp.renameTo(file)) { file.writeBytes(tmp.readBytes()); tmp.delete() }
    }

    companion object {
        const val PROVIDER_NAME = "闲晃"
        /** 服务端拒绝续期而退出时的诊断(huanger_signed_out 里,和登录页那句说明分开存,显示说明后不清)。 */
        private const val SIGN_OUT_DIAG = "sign_out_diag"
        private const val PERK_BACKUP = "perk_cloud_backup"
        private const val PERK_SYNC = "perk_conversation_sync"
        private const val DECISION_STATUS = "decision_status"
        /** [DECISION_STATUS] 是哪个版本、哪个账号取到的(见 [DecisionAccess.stamp]);0.7.3.5 之前存下的没有这一项。 */
        private const val DECISION_STATUS_BY = "decision_status_by"
        /** [DECISION_STATUS] 取到的时间(毫秒);0.7.3.6 起才记,到期重取按它算(见 [DecisionStatusRefresh])。 */
        private const val DECISION_STATUS_AT = "decision_status_at"
        /**
         * 官方模型的压缩:整份请求过 12.8 万才压,一次压到约 2.8 万(固定前缀约 2.2 万)。
         * 主模型实际支持 1M 上下文,窗口按 25.6 万记,触发点才不会被「可用窗口」截低。
         */
        const val MAIN_WINDOW = 256_000
        const val COMPACT_TRIGGER = 128_000
        const val COMPACT_TARGET = 28_000
        /** 触发点按每步增长自动调的下限:步子小的用法 6.4 万就压,读屏大的最多到 [COMPACT_TRIGGER]。 */
        const val COMPACT_MIN_TRIGGER = 64_000
        const val SESSION_HEADER = "X-Huanger-Session"
        const val MAIN = "huanger-main"
        const val VISION = "huanger-vision"
        const val LIGHT = "huanger-light"
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
        /**
         * 主模型接受未声明的工具调用(0.7.3.8 C1):官方通道上已有实据——模型不加载就直接调少用工具(农场里一千多次)照常返回、执行;
         * 收尾一轮只给放弃用的工具、历史里却有别的工具的调用,请求照常成功(0.7.3.7 回归 vivo_p1-hbk07_r2)。
         * 开着时开局以后工具表不变,新加的工具全文进历史(见 AgentLoopOffer);轻量模型没核实,不开。
         */
        val MAIN_CAPS = Capabilities(toolCalls = true, vision = true, contextTokens = MAIN_WINDOW, reasoning = false, promptCaching = PromptCaching.Implicit,
            compactionTriggerTokens = COMPACT_TRIGGER, compactionTargetTokens = COMPACT_TARGET, compactionMinTriggerTokens = COMPACT_MIN_TRIGGER,
            undeclaredToolCalls = true)
        val VISION_CAPS = Capabilities(toolCalls = true, vision = true, contextTokens = 32_000, reasoning = false, groundingVerified = true)
        val LIGHT_CAPS = Capabilities(toolCalls = true, vision = false, contextTokens = 30_000, reasoning = false)

        val USER_AGENT = "Huanger/${BuildConfig.VERSION_NAME}"

        /** 后端根地址(构建时用 `-PhuangerApi=…` 定),所有接口用完整路径拼在后面。 */
        val endpoints: BizEndpoints by lazy { BizEndpoints(BuildConfig.HUANGER_API) }

        /** 晃儿接口的前缀:`根地址/v1/huanger`。 */
        fun base(): String = endpoints.huanger("")
        /** 官方模型(OpenAI 兼容):`根地址/v1/huanger/llm`。 */
        fun llmBase(): String = endpoints.llm

        /** 闲晃官方那家服务商(名字和地址都对得上)。 */
        fun isOfficial(p: ai.xianhuang.agent.settings.Provider): Boolean = p.name == PROVIDER_NAME && p.baseUrl == llmBase()

        /** 路书接口的基址:和其余晃儿接口同在业务后端,就是 [base]。 */
        fun lushuBase(): String = base()

        /** 进程里那份账号的令牌拦截器;账号对象建好时装上。 */
        /** 被同时在线上限挤下线时登录页那句(0.6.16.1 B5);[max] 是同时在线台数。 */
        fun deviceLimitNote(max: Int, by: String? = null) =
            "你的账号已在${by?.takeIf { it.isNotBlank() } ?: "其他"}设备登录，本机已退出（最多同时 $max 台）"

        /** 续期被拒后登录页的说明:后端说了是同时在线上限([BizSession.REASON_DEVICE_LIMIT])就明说(带挤它的机型),否则照旧。 */
        fun signedOutCopy(reason: String?, max: Int, by: String? = null): String =
            if (reason == ai.xianhuang.agent.core.biz.BizSession.REASON_DEVICE_LIMIT) deviceLimitNote(max, by) else KICKED_NOTE

        const val KICKED_NOTE = "这台手机已下线：可能是这个账号在别的手机上登录了，也可能登录过期。重新登录会让最久没用的那台手机下线"
        @Volatile private var active: BizAuthInterceptor? = null

        /** 给别的客户端(模型、语音流)加上同一套令牌与串行刷新。 */
        val authInterceptor: okhttp3.Interceptor = okhttp3.Interceptor { chain -> active?.intercept(chain) ?: chain.proceed(chain.request()) }

        private val rootHost: String? by lazy { endpoints.root.toHttpUrlOrNull()?.host }

        /** 这台手机此刻的状态([DeviceContext.header]);账号对象建好时装上。 */
        @Volatile private var deviceHeader: (() -> String)? = null
        /** 正版凭证([AppAttest]):同意《隐私政策》之后才带,和设备头同一道门(0.7.3.10)。 */
        @Volatile private var attestHeader: (() -> String?)? = null

        /**
         * 发往后端根地址的请求都带 `X-Huanger-Device`(含 did、a11y_fix):后端据此做设备绑定、防刷与诊断。
         * 只给自己的后端发;请求里已经带了(如官方模型)就不重复加。
         */
        val deviceInterceptor: okhttp3.Interceptor =
            DeviceHeaderInterceptor({ rootHost }, { deviceHeader?.invoke() }, { attestHeader?.invoke() })

        /**
         * 断网、找不到主机、超时时,把系统原话(如「Unable to resolve host …」)换成按界面语言写的一句话;
         * 发往闲晃后端的客户端都在最外层装上它。
         */
        val friendlyNetworkErrors: okhttp3.Interceptor = ai.xianhuang.agent.core.net.FriendlyNetworkErrors { t ->
            when (t) {
                ai.xianhuang.agent.core.net.NetworkTrouble.Offline -> tr(R.string.net_offline)
                ai.xianhuang.agent.core.net.NetworkTrouble.Slow -> tr(R.string.net_slow)
            }
        }

        /** 服务端出错、又没给原话时的那句(带状态码,方便反馈)。 */
        fun httpFailed(status: Int): String = runCatching { tr(R.string.net_http_failed, status) }.getOrElse { "HTTP $status" }

        /** 不带令牌的客户端(登录前的接口、刷新令牌本身);同样带设备头。 */
        val plainHttp: OkHttpClient by lazy {
            OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).callTimeout(40, TimeUnit.SECONDS)
                .addInterceptor(friendlyNetworkErrors).addInterceptor(upgradeWatch).addInterceptor(deviceInterceptor).build()
        }

        /** 看后端有没有要求强制升级(403 upgrade_required),见 [UpgradeGate];发往自己后端的客户端都装上。 */
        val upgradeWatch: okhttp3.Interceptor by lazy { UpgradeGate.interceptor { rootHost } }

        /** 回到前台时问一次后端还拦不拦(不用登录的接口);后台线程调。 */
        fun probeUpgrade() = UpgradeGate.probe(plainHttp, base() + "/auth/options")

        val telemetryHttp: OkHttpClient by lazy {
            plainHttp.newBuilder().retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false)
                .callTimeout(5, java.util.concurrent.TimeUnit.SECONDS).build()
        }

        /** 发往后端的请求都用它:自动带访问令牌,401 时串行刷新后重发一次(见 [BizAuthInterceptor])。 */
        val http: OkHttpClient by lazy { plainHttp.newBuilder().addInterceptor(authInterceptor).build() }

        fun maskPhone(p: String?): String = if (p != null && p.length == 11) p.take(3) + "****" + p.takeLast(4) else p.orEmpty()

        fun get(context: Context): HuangerAccount = (context.applicationContext as Owner).account
    }

    interface Owner { val account: HuangerAccount }
}

/**
 * [reason]:服务器在 error.details.reason 里给的细分原因(如路书拒收的 `blind_taps`);没给为 null。
 * [field]:400 格式错误时 error.details.field 带的第一处出错字段路径(如 `route.steps.0.target`),只用来打日志,不给用户看。
 */
class HuangerError(
    val status: Int, message: String, val code: String? = null, val ticket: String? = null, val reason: String? = null,
    val field: String? = null,
    /** 登录前预检(0.6.17,code = kick_confirm):这次登录会让哪些手机下线。 */
    val kick: KickPreview? = null,
) : Exception(message) {
    /** 邀请制下的新账号:要补邀请码,[ticket] 带着这次登录(不用再收一次短信)。 */
    val needsInvite: Boolean get() = code == "invite_required" && ticket != null
    /** 账号同时在线已满:先给用户看 [kick],确认后带 [ticket] 调 [HuangerAccount.confirmLogin]。 */
    val needsKickConfirm: Boolean get() = code == "kick_confirm" && ticket != null && kick != null
}

/** 登录后会下线的手机([devices] 旧的在前)与账号的在线台数 [limit](含后台按账号单独设的)。 */
data class KickPreview(val limit: Int, val devices: List<Device>) {
    /** [name] 机型,没记下时为 null;[lastActiveAt] 最近活跃时间(毫秒)。 */
    data class Device(val name: String?, val lastActiveAt: Long)

    companion object {
        fun parse(details: JsonObject?): KickPreview? {
            val list = details?.get("devices") as? kotlinx.serialization.json.JsonArray ?: return null
            val devices = list.mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                Device(
                    o["device"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
                    o["lastActiveAt"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L,
                )
            }
            if (devices.isEmpty()) return null
            return KickPreview(details["limit"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0, devices)
        }
    }
}

/** 业务令牌加密存在 App 私有目录(和账号同一把密钥库密钥)。 */
private class EncryptedTokenStore(private val file: File, private val cipher: ai.xianhuang.agent.settings.KeyCipher) : BizTokenStore {
    override fun load(): BizTokens? = runCatching {
        BizJson.decodeFromString(BizTokens.serializer(), cipher.decrypt(file.readBytes()).toString(Charsets.UTF_8))
    }.getOrNull()

    override fun save(tokens: BizTokens) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeBytes(cipher.encrypt(BizJson.encodeToString(BizTokens.serializer(), tokens).toByteArray()))
        if (!tmp.renameTo(file)) { file.writeBytes(tmp.readBytes()); tmp.delete() }
    }

    override fun clear() { file.delete() }
}

/** 给发往 [host] 的请求加 `X-Huanger-Device`;别家主机、取不到头、请求已带的都不动。 */
internal class DeviceHeaderInterceptor(
    private val host: () -> String?,
    private val header: () -> String?,
    /** 正版凭证([AppAttest]);没有时不加。 */
    private val attest: () -> String? = { null },
) : okhttp3.Interceptor {
    override fun intercept(chain: okhttp3.Interceptor.Chain): okhttp3.Response {
        val req = chain.request()
        if (host() == null || req.url.host != host()) return chain.proceed(req)
        val b = req.newBuilder()
        if (req.header(DeviceContext.HEADER) == null) runCatching { header() }.getOrNull()?.let { b.header(DeviceContext.HEADER, it) }
        if (req.header(AppAttest.HEADER) == null) runCatching { attest() }.getOrNull()?.let { b.header(AppAttest.HEADER, it) }
        return chain.proceed(b.build())
    }
}

/** 解析 GET /me;没有 points 时为 null。 */
internal fun parsePoints(me: JsonObject): HuangerPoints? {
    val o = me["points"] as? JsonObject ?: return null
    fun num(x: JsonObject?, k: String) = (x?.get(k) as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
    val b = o["buckets"] as? JsonObject
    val m = me["membership"] as? JsonObject
    return HuangerPoints(num(o, "daily") ?: 0.0, num(o, "usedToday") ?: 0.0, num(o, "remaining") ?: 0.0,
        num(b, "daily"), num(b, "signup"), num(b, "signupExpiresAt")?.toLong(), num(b, "member"), num(m, "endsAt")?.toLong(),
        parseBenefits(me["benefits"] as? JsonObject),
        weekly = num(o, "weekly"), weeklyRemaining = num(o, "weeklyRemaining") ?: num(b, "weekly"),
        weeklyExpiresAt = num(o, "weeklyExpiresAt")?.toLong(),
        memberTier = (m?.get("tier") as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull,
        granted = num(o, "granted"),
        enforced = (o["enforced"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull(),
        promos = parsePromos(me["pointsPromos"] as? JsonObject),
        memberUpcoming = parseMemberPeriods(m?.get("upcoming") as? kotlinx.serialization.json.JsonArray))
}

/** 解析 /me 的 membership.upcoming;缺字段、起止不对的段跳过。 */
internal fun parseMemberPeriods(a: kotlinx.serialization.json.JsonArray?): List<MemberPeriod> = a.orEmpty().mapNotNull { e ->
    val o = e as? JsonObject ?: return@mapNotNull null
    fun str(k: String) = (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
    val tier = str("tier")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
    val start = str("startsAt")?.toDoubleOrNull()?.toLong() ?: return@mapNotNull null
    val end = str("endsAt")?.toDoubleOrNull()?.toLong()?.takeIf { it > start } ?: return@mapNotNull null
    MemberPeriod(tier, start, end)
}

/** 解析 /me 的 pointsPromos;缺字段或老后端为 null。 */
internal fun parsePromos(o: JsonObject?): PointsPromos? {
    o ?: return null
    fun str(x: JsonObject?, k: String) = (x?.get(k) as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
    val enforced = str(o, "enforced")?.toBooleanStrictOrNull() ?: return null
    val s = o["signupCredits"] as? JsonObject
    val signup = s?.let {
        val amount = str(it, "amount")?.toDoubleOrNull() ?: return@let null
        SignupCreditsPromo(amount, str(it, "validDays")?.toIntOrNull() ?: 0, str(it, "startDay").orEmpty(), str(it, "endDay").orEmpty())
    }?.takeIf { it.amount > 0 }
    return PointsPromos(enforced, str(o, "daily")?.toDoubleOrNull() ?: 0.0, str(o, "weekly")?.toDoubleOrNull() ?: 0.0, signup)
}

/** 解析 /me 或 GET /benefits 的 benefits {member, free};缺档或缺必需项为 null(按老后端处理)。 */
internal fun parseBenefits(o: JsonObject?): HuangerBenefits? {
    o ?: return null
    fun tier(t: JsonObject?): TierBenefits? {
        t ?: return null
        fun n(k: String) = (t[k] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
        fun f(k: String) = (t[k] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: false
        return TierBenefits(
            parallelTasks = n("parallelTasks")?.toInt() ?: return null,
            cloudBackup = f("cloudBackup"), conversationSync = f("conversationSync"),
            earlyAccess = f("earlyAccess"), memberGroup = f("memberGroup"),
            monthlyPoints = n("monthlyPoints")?.toInt() ?: 0, dailyPoints = n("dailyPoints")?.toInt() ?: 0,
            onlineDevices = n("onlineDevices")?.toInt() ?: 1, lushuCapTimes = n("lushuCapTimes") ?: 1.0,
            weeklyPoints = n("weeklyPoints")?.toInt() ?: 0,
        )
    }
    fun str(x: JsonObject, k: String) = (x[k] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
    val plans = (o["plans"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { e ->
        val x = e as? JsonObject ?: return@mapNotNull null
        MemberPlan(
            tier = str(x, "tier") ?: return@mapNotNull null,
            name = str(x, "name").orEmpty(),
            priceYuan = str(x, "priceYuan")?.toDoubleOrNull() ?: 0.0,
            rank = str(x, "rank")?.toIntOrNull() ?: 0,
            benefits = tier(x) ?: return@mapNotNull null,
        )
    }.sortedBy { it.rank }
    val channels = (o["payChannels"] as? kotlinx.serialization.json.JsonArray)
        ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull }
    return HuangerBenefits(tier(o["member"] as? JsonObject) ?: return null, tier(o["free"] as? JsonObject) ?: return null,
        plans, str(o, "purchasable") == "true", PayChannel.parse(channels),
        parsePointsPacks(o["pointsPacks"] as? kotlinx.serialization.json.JsonArray), str(o, "pointsPurchasable") == "true")
}

/** benefits.pointsPacks;缺 id、价格或点数的跳过,价格或点数不为正的不卖。 */
internal fun parsePointsPacks(a: kotlinx.serialization.json.JsonArray?): List<PointsPack> = a.orEmpty().mapNotNull { e ->
    val x = e as? JsonObject ?: return@mapNotNull null
    fun str(k: String) = (x[k] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
    val price = str("priceYuan")?.toDoubleOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
    val points = str("points")?.toDoubleOrNull()?.toInt()?.takeIf { it > 0 } ?: return@mapNotNull null
    PointsPack(str("id") ?: return@mapNotNull null, str("name").orEmpty(), price, points, str("validDays")?.toDoubleOrNull()?.toInt())
}

/** 点数包下单的请求体 {packId, channel}(单测见 PointsPackTest)。 */
internal fun pointsOrderBody(packId: String, channel: PayChannel): JsonObject =
    buildJsonObject { put("packId", packId); put("channel", channel.orderChannel) }

/** 解析 GET /me/invites。 */
internal fun parseInvites(o: JsonObject): HuangerInvites {
    val items = (o["items"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { e ->
        val x = e as? JsonObject ?: return@mapNotNull null
        val code = x["code"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
        HuangerInvite(
            code, x["used"]?.jsonPrimitive?.contentOrNull == "true",
            usedCount = x["usedCount"]?.jsonPrimitive?.contentOrNull?.toIntOrNull(),
            quota = x["quota"]?.jsonPrimitive?.contentOrNull?.toIntOrNull(),
        )
    }
    return HuangerInvites(
        items, o["shareText"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        kol = o["kol"]?.jsonPrimitive?.contentOrNull == "true",
        downloadUrl = o["downloadUrl"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        daily = (o["daily"] as? JsonObject)?.let { d ->
            fun n(k: String) = d[k]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
            val limit = n("limit")?.toInt()?.takeIf { it > 0 } ?: return@let null
            InviteDaily(limit, (n("usedToday") ?: 0L).toInt().coerceIn(0, limit), n("resetsAt") ?: 0L)
        },
    )
}

/** POST /invites/grab 的结果。 */
sealed interface GrabResult {
    data class Got(val code: String) : GrabResult
    /** 这一批抢完了:[nextReleaseAt] 下一次发放时刻(毫秒,服务端没给为 0),[message] 服务端写好的提示。 */
    data class SoldOut(val nextReleaseAt: Long, val message: String) : GrabResult

    companion object {
        fun parse(o: JsonObject): GrabResult {
            val code = o["code"]?.jsonPrimitive?.contentOrNull
            if (!code.isNullOrBlank()) return Got(code)
            val next = o["nextReleaseAt"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L
            return SoldOut(next, o["message"]?.jsonPrimitive?.contentOrNull ?: "这一批邀请码已经抢完了")
        }
    }
}

/** 后端语音合成的一个音色:[lang] 是 zh 或 en,[gender] 是 female 或 male,[name] 是给人看的名字。 */
data class TtsVoice(val id: String, val lang: String, val gender: String, val name: String)
