package ai.xianhuang.agent.rn

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.account.HuangerAccount
import ai.xianhuang.agent.account.HuangerPoints
import ai.xianhuang.agent.account.HuangerUser
import ai.xianhuang.agent.core.general.LocationResult
import ai.xianhuang.agent.location.AndroidLocationSource
import ai.xianhuang.agent.rn.spec.NativeXhHostSpec
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.WritableMap
import com.facebook.react.module.annotations.ReactModule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/**
 * 晃儿宿主桥(TurboModule `XhHost`):RN 业务页从这里拿登录态、令牌、API 基址、点数与会员、深浅色,
 * 调后端,做导航和打开外链。合同在 `rn/src/native/NativeXhHost.ts`,基类 [NativeXhHostSpec] 由 codegen 生成。
 *
 * - 同步方法(getConfig、getColorScheme、getSession)在 JS 线程上直接返回,只读内存里的值;
 * - 网络与令牌刷新在 IO 线程,结果经 Promise 回去;
 * - 导航、外链、toast 切到主线程交给 [RnBridge.navigator](Compose 宿主登记的);
 * - 深浅色、登录态、点数变化时推事件(onColorSchemeChange / onSessionChange / onPointsChange)。
 */
@ReactModule(name = NativeXhHostSpec.NAME)
class XhHostModule(context: ReactApplicationContext) : NativeXhHostSpec(context) {
    private val app = context.applicationContext
    private val account: HuangerAccount get() = HuangerAccount.get(app)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val main = Handler(Looper.getMainLooper())
    // 页面自己要位置(发现页定城市、按远近排,店铺页算距离):授权前说的是这个用途
    private val location by lazy { AndroidLocationSource(app, purpose = ai.xianhuang.agent.location.LocationPurpose.Places) }
    private val discoverRequests = java.util.concurrent.atomic.AtomicLong()
    private val schemeListener: () -> Unit = { emitSafely { emitOnColorSchemeChange(RnBridge.scheme()) } }

    override fun initialize() {
        super.initialize()
        RnBridge.addSchemeListener(schemeListener)
        // 当前值 JS 用同步方法取,这里只推之后的变化
        scope.launch { account.user.drop(1).collect { u -> emitSafely { emitOnSessionChange(sessionMap(u)) } } }
        scope.launch { account.points.drop(1).filterNotNull().collect { p -> emitSafely { emitOnPointsChange(pointsMap(p)) } } }
        // 私聊会话有变化(新消息、已读、重连补齐):晃友页重拉会话列表,同 Compose FriendsState
        scope.launch { ai.xianhuang.agent.im.ChatRepository.of(app).conversationChanges.collect { id -> emitSafely { emitOnConversationsChange(id) } } }
    }

    override fun invalidate() {
        RnBridge.removeSchemeListener(schemeListener)
        scope.cancel()
        super.invalidate()
    }

    override fun getConfig(): WritableMap = Arguments.createMap().apply {
        val endpoints = HuangerAccount.endpoints
        putString("apiRoot", endpoints.root)
        putString("huangerApi", endpoints.huanger(""))
        putString("appVersion", BuildConfig.VERSION_NAME)
        putString("buildType", BuildConfig.BUILD_TYPE)
        putString("packageName", app.packageName)
        // 读屏念总等级徽章用(「总等级 L10」),跟 App 语言
        putString("overallLevelLabel", ai.xianhuang.agent.i18n.tr(ai.xianhuang.agent.R.string.levelup_total))
    }

    override fun getColorScheme(): String = RnBridge.scheme()

    override fun getSession(): WritableMap = sessionMap(account.user.value)

    override fun recordUiAction(event: String) {
        ai.xianhuang.agent.account.ClientTelemetry.rnAction(app, event)
    }

    override fun getAccessToken(forceRefresh: Boolean, promise: Promise) {
        io(promise) {
            val session = account.session
            if (forceRefresh) session.peekAccessToken()?.let(session::refreshAfter) ?: session.accessToken()
            else session.accessToken()
        }
    }

    override fun getPoints(refresh: Boolean, promise: Promise) {
        scope.launch(Dispatchers.IO) {
            try {
                if (refresh) account.refreshPoints()
                promise.resolve(account.points.value?.let(::pointsMap))
            } catch (e: Exception) {
                promise.reject("points_failed", e.message, e)
            }
        }
    }

    override fun request(method: String, path: String, body: String?, promise: Promise) =
        send(method, path, body, emptyMap(), promise)

    override fun requestWithHeaders(method: String, path: String, body: String?, headersJson: String, promise: Promise) {
        val headers = RnPaths.headers(headersJson)
        if (headers == null) {
            promise.reject("bad_request", "不支持的请求头:$headersJson")
            return
        }
        send(method, path, body, headers, promise)
    }

    private fun send(method: String, path: String, body: String?, headers: Map<String, String>, promise: Promise) {
        val m = RnPaths.method(method)
        if (m == null || !RnPaths.safe(path)) {
            promise.reject("bad_request", "不支持的请求:$method $path")
            return
        }
        if (BuildConfig.DEBUG && m == "GET") {
            val listPath = path.substringBefore('?')
            if (listPath in setOf("/v1/places/shops", "/v1/routes", "/v1/social/users")) {
                Log.d("DiscoverRequests", "${discoverRequests.incrementAndGet()} $listPath")
            }
        }
        scope.launch(Dispatchers.IO) {
            val result = Arguments.createMap()
            try {
                val rb = when {
                    body != null -> body.toRequestBody(JSON)
                    m == "GET" || m == "DELETE" -> null
                    else -> "{}".toRequestBody(JSON)
                }
                val req = Request.Builder().url(HuangerAccount.endpoints.api(path))
                    .header("User-Agent", HuangerAccount.USER_AGENT).header("Accept", "application/json")
                    .apply { headers.forEach { (k, v) -> header(k, v) } }
                    .method(m, rb).build()
                HuangerAccount.http.newCall(req).execute().use { r ->
                    result.putInt("status", r.code)
                    result.putString("body", r.body?.string().orEmpty())
                }
            } catch (e: IOException) {
                result.putInt("status", 0)
                result.putString("body", "")
            }
            promise.resolve(result)
        }
    }

    override fun requestImage(path: String, promise: Promise) {
        if (!RnPaths.safe(path)) {
            promise.reject("bad_request", "不支持的请求:GET $path")
            return
        }
        scope.launch(Dispatchers.IO) {
            val result = Arguments.createMap()
            try {
                val req = Request.Builder().url(HuangerAccount.endpoints.api(path))
                    .header("User-Agent", HuangerAccount.USER_AGENT).header("Accept", "image/png").get().build()
                HuangerAccount.http.newCall(req).execute().use { r ->
                    result.putInt("status", r.code)
                    val type = r.body?.contentType()?.let { "${it.type}/${it.subtype}" }
                    val body = if (r.isSuccessful) {
                        r.body?.bytes()?.let { RnPaths.imageDataUri(type, it) }.orEmpty()
                    } else r.body?.string().orEmpty()
                    result.putString("body", body)
                }
            } catch (e: IOException) {
                result.putInt("status", 0)
                result.putString("body", "")
            }
            promise.resolve(result)
        }
    }

    override fun getLocation(promise: Promise) {
        // 同 BizApiPages.location():系统定位,没权限时由 LocationPermissionGate 弹授权框;定不到为 null
        scope.launch {
            val fix = try {
                (location.current() as? LocationResult.Ok)?.location
            } catch (e: Exception) {
                Log.w(TAG, "getLocation failed: ${e.message}")
                null
            }
            promise.resolve(fix?.let {
                val (lat, lng) = ai.xianhuang.agent.core.geo.Gcj02.fromWgs84(it.latitude, it.longitude)
                Arguments.createMap().apply {
                    putDouble("lat", it.latitude); putDouble("lng", it.longitude)
                    putDouble("gcjLat", lat); putDouble("gcjLng", lng)
                }
            })
        }
    }

    // ---------- 我的、会员、情报站:选图、上传、投稿位置、推荐行动(实现在 RnMember.kt) ----------
    private val member by lazy { RnMemberBridge(reactApplicationContext, scope) }
    override fun pickImage(promise: Promise) = member.pickImage(promise)
    override fun takePhoto(promise: Promise) = member.takePhoto(promise)
    override fun uploadImage(uri: String, purpose: String, promise: Promise) = member.uploadImage(uri, purpose, promise)
    override fun getTipSpot(promise: Promise) = member.tipSpot(promise)
    override fun pickVideo(promise: Promise) = member.pickVideo(promise)
    override fun uploadVideoPart(handle: String, partNumber: Double, partSize: Double, url: String, promise: Promise) =
        member.uploadVideoPart(handle, partNumber, partSize, url, promise)
    override fun memberAction(action: String) = onMain { it?.memberAction(action) }

    override fun chatCardEvent(token: String, event: String, value: Double) {
        main.post { RnChatCards.dispatch(token, event, value) }
    }

    override fun openPage(page: String) = onMain { nav ->
        if (nav?.openPage(page) != true) Log.w(TAG, "openPage: 认不出 $page")
    }

    override fun openRnPage(component: String, propsJson: String) = onMain { it?.openRnPage(component, propsJson) }
    override fun goBack() = onMain { it?.back() }
    override fun openHuanger() = onMain { it?.huanger() }
    override fun askHuanger(text: String) = onMain { it?.askHuanger(text) }
    override fun sendToHuanger(text: String) = onMain { it?.sendToHuanger(text) }
    override fun openConversation(conversationId: String) = onMain { it?.conversation(conversationId) }
    override fun openConversationAt(conversationId: String, focus: String) = onMain { it?.conversationAt(conversationId, focus) }
    override fun openSettings() = onMain { it?.settings() }

    override fun openExternal(url: String) {
        val uri = Uri.parse(url.trim())
        if (!RnLinks.allowed(uri.scheme)) { Log.w(TAG, "openExternal: 不打开 ${uri.scheme} 链接"); return }
        main.post {
            try {
                app.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: ActivityNotFoundException) {
                Toast.makeText(app, "没有可以打开链接的应用", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun toast(message: String) {
        main.post { Toast.makeText(app, message, Toast.LENGTH_SHORT).show() }
    }

    /** 晃儿通知标已读、进出晃友页:重拉私聊 + 晃儿通知未读,底栏晃友 Tab 的点跟着变。 */
    override fun refreshUnread() = ai.xianhuang.agent.im.ChatRepository.of(app).refreshAllUnread()

    override fun getDeliveredReminders(promise: Promise) {
        io(promise) {
            val conversations = ai.xianhuang.agent.chat.ConversationStore.shared(app)
            val history = conversations.list().associate { it.id to conversations.turns(it.id) }
            RnReminders.json(ai.xianhuang.agent.task.TriggerRuntime.snapshot(app), history,
                ai.xianhuang.agent.task.TriggerRuntime.ledger(app).notices().map { it.row() })
        }
    }

    // ---------- 本机列表缓存(RnCache):按当前登录账号分,没登录时读为 null、不写 ----------

    override fun readCache(key: String, promise: Promise) {
        val accountId = account.user.value?.accountId
        io(promise) { RnCache.read(RnCache.root(app), accountId, key) }
    }

    override fun cacheProfileCover(url: String, promise: Promise) {
        val accountId = account.user.value?.accountId
        io(promise) {
            val local = RnProfileCoverCache.resolve(RnCache.root(app), accountId, url) {
                account.user.value?.accountId == accountId
            }
            local.takeIf { account.user.value?.accountId == accountId }
        }
    }

    override fun writeCache(key: String, json: String, promise: Promise) {
        val accountId = account.user.value?.accountId
        io(promise) { RnCache.write(RnCache.root(app), accountId, key, json) }
    }

    // ---------- 安排:本机的定时任务与晃儿记下的事(ai.xianhuang.agent.ui.biz.RnPlans),结果是整份安排的 JSON 文本 ----------

    private val plans by lazy { ai.xianhuang.agent.ui.biz.RnPlans(app, (app as ai.xianhuang.agent.HuangerApp).agenda) }
    private val plansWatch = java.util.concurrent.atomic.AtomicBoolean(false)

    override fun getPlans(promise: Promise) {
        // 安排页第一次来读时才订阅:对话里晃儿记下、改了一件事(agenda.json 变了)就推 onPlansChange,页面重读
        if (plansWatch.compareAndSet(false, true)) {
            scope.launch { (app as ai.xianhuang.agent.HuangerApp).agenda.changes.drop(1).collect { emitSafely { emitOnPlansChange("") } } }
        }
        planCall(promise) { plans.snapshot() }
    }
    override fun setScheduleEnabled(id: String, enabled: Boolean, promise: Promise) = planCall(promise) { plans.setEnabled(id, enabled) }
    override fun runScheduleNow(id: String, promise: Promise) = planCall(promise) { plans.runNow(id) }
    override fun removeSchedule(id: String, promise: Promise) = planCall(promise) { plans.remove(id) }
    override fun removeScheduleGroup(group: String, promise: Promise) = planCall(promise) { plans.removeGroup(group) }
    override fun previewScheduleTime(id: String, value: String, promise: Promise) = planCall(promise) { plans.preview(id, value) }
    override fun rescheduleSchedule(id: String, value: String, promise: Promise) = planCall(promise) { plans.reschedule(id, value) }
    override fun markAgendaDone(id: String, promise: Promise) = planCall(promise) { plans.markAgendaDone(id) }
    override fun removeAgenda(id: String, promise: Promise) = planCall(promise) { plans.removeAgenda(id) }
    override fun openExactAlarmSettings() {
        main.post { runCatching { ai.xianhuang.agent.settings.SettingsJumpActivity.openExactAlarm(app) }.onFailure { Log.w(TAG, "exact alarm settings: ${it.message}") } }
    }
    override fun setPlanView(view: String) = onMain { it?.planView(view) }

    /** 账本是文件、立即执行会起前台服务:都在 IO 线程;失败时 reject 的 message 就是 Compose 安排页显示的那句。 */
    private fun planCall(promise: Promise, block: () -> kotlinx.serialization.json.JsonObject) {
        scope.launch(Dispatchers.IO) {
            val r = ai.xianhuang.agent.ui.biz.RnPlans.call(block)
            if (r.code == null) promise.resolve(r.json) else promise.reject(r.code, r.message)
        }
    }

    private fun onMain(block: (RnNavigator?) -> Unit) {
        main.post { block(RnBridge.navigator) }
    }

    private fun io(promise: Promise, block: () -> Any?) {
        scope.launch(Dispatchers.IO) {
            try { promise.resolve(block()) } catch (e: Exception) { promise.reject("host_failed", e.message, e) }
        }
    }

    /** JS 那边还没订阅(模块刚建好)或实例已销毁时,推事件会失败:丢掉即可,JS 下次同步取到的是新值。 */
    private inline fun emitSafely(block: () -> Unit) {
        try { block() } catch (e: Exception) { Log.w(TAG, "emit failed: ${e.message}") }
    }

    private fun sessionMap(u: HuangerUser?): WritableMap = Arguments.createMap().apply {
        putBoolean("signedIn", u != null)
        if (u != null) putString("accountId", u.accountId) else putNull("accountId")
        val masked = u?.phone?.let(HuangerAccount::maskPhone)?.takeIf { it.isNotEmpty() }
        if (masked != null) putString("phoneMasked", masked) else putNull("phoneMasked")
    }

    private fun pointsMap(p: HuangerPoints): WritableMap = Arguments.createMap().apply {
        putDouble("remaining", p.remaining)
        putDouble("daily", p.daily)
        putDouble("usedToday", p.usedToday)
        putBoolean("isMember", p.isMember)
        p.weekly?.let { putDouble("weekly", it) } ?: putNull("weekly")
        p.weeklyRemaining?.let { putDouble("weeklyRemaining", it) } ?: putNull("weeklyRemaining")
        p.memberTier?.let { putString("memberTier", it) } ?: putNull("memberTier")
        p.memberUntil?.let { putDouble("memberUntil", it.toDouble()) } ?: putNull("memberUntil")
    }

    companion object {
        private const val TAG = "XhHost"
        private val JSON = "application/json; charset=utf-8".toMediaType()
    }
}

/** 外链能开哪些(纯逻辑):网页和 App 链接可以,本机文件、内容提供者、intent 与脚本链接不行。 */
object RnLinks {
    private val blocked = setOf("file", "content", "intent", "javascript", "data", "android-app")

    fun allowed(scheme: String?): Boolean = !scheme.isNullOrBlank() && scheme.lowercase() !in blocked
}
