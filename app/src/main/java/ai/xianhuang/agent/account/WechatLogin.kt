package ai.xianhuang.agent.account

import android.content.Context
import com.tencent.mm.opensdk.modelbase.BaseResp
import com.tencent.mm.opensdk.modelmsg.SendAuth
import com.tencent.mm.opensdk.openapi.IWXAPI
import com.tencent.mm.opensdk.openapi.WXAPIFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import java.util.UUID

/**
 * 微信授权登录:用闲晃开放平台的移动应用拉起微信,拿到 code 交给网关(/auth/wechat)换闲晃账号。
 * AppID 不写死在包里,由网关 /auth/options 下发:服务端没配好时 [appId] 为 null,登录页不显示微信按钮。
 */
object WechatLogin {
    private val json = Json { ignoreUnknownKeys = true }
    @Volatile private var appId: String? = null
    @Volatile private var api: IWXAPI? = null
    @Volatile private var pending: Pair<String, CompletableDeferred<SendAuth.Resp>>? = null

    /**
     * 问网关开没开微信登录;开了就记下 AppID,再看手机上装没装微信。返回能不能用(装了微信、服务端开了)。
     * 登录页一打开就调,这时还没勾协议(没同意隐私政策):只查包名,不碰微信 SDK;SDK 到点「微信登录」时才在 [authorize] 注册。
     */
    suspend fun available(context: Context): Boolean = withContext(Dispatchers.IO) {
        val id = runCatching {
            HuangerAccount.http.newCall(Request.Builder().url(HuangerAccount.base() + "/auth/options").build()).execute().use { r ->
                val o = json.parseToJsonElement(r.body?.string().orEmpty()).jsonObject
                (o["wechat"] as? kotlinx.serialization.json.JsonObject)?.get("appId")?.jsonPrimitive?.contentOrNull
            }
        }.getOrNull()
        if (id.isNullOrBlank()) return@withContext false
        appId = id
        // 查包名(清单 queries 里有微信),不经微信 SDK
        WechatPay.installed(context)
    }

    /** 用户勾了协议、点了「微信登录」(或微信回调、微信支付要用):这时才创建并注册微信 SDK(只注册一次)。 */
    private fun registered(context: Context): IWXAPI? {
        api?.let { return it }
        val id = appId ?: return null
        return WXAPIFactory.createWXAPI(context.applicationContext, id, true).also { it.registerApp(id); api = it }
    }

    fun api(context: Context): IWXAPI? = registered(context)

    /** 拉起微信授权,等用户在微信里同意后回来的 code;取消、拒绝或 3 分钟没回来为 null。 */
    suspend fun authorize(context: Context): String? {
        val a = registered(context) ?: return null
        val state = UUID.randomUUID().toString().replace("-", "")
        val wait = CompletableDeferred<SendAuth.Resp>()
        pending = state to wait
        val ok = a.sendReq(SendAuth.Req().apply { scope = "snsapi_userinfo"; this.state = state })
        if (!ok) { pending = null; return null }
        val resp = withTimeoutOrNull(180_000) { wait.await() }
        pending = null
        return resp?.takeIf { it.errCode == BaseResp.ErrCode.ERR_OK && it.state == state }?.code
    }

    internal fun deliver(resp: SendAuth.Resp) {
        val p = pending ?: return
        if (resp.state == p.first) p.second.complete(resp)
    }
}
