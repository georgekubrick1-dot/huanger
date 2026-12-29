package ai.xianhuang.agent.account

import android.content.Context
import com.tencent.mm.opensdk.modelbase.BaseResp
import com.tencent.mm.opensdk.modelpay.PayReq
import com.tencent.mm.opensdk.modelpay.PayResp
import com.tencent.mm.opensdk.openapi.IWXAPI
import com.tencent.mm.opensdk.openapi.WXAPIFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** 拉起微信 App 支付的参数(后端下单时给,对应 OpenSDK [PayReq] 的字段)。 */
data class WechatPayParams(
    val appId: String, val partnerId: String, val prepayId: String,
    val packageValue: String, val nonceStr: String, val timeStamp: String, val sign: String,
)

/** 拉起支付宝 App 支付的参数:后端签好名的订单串,原样交给 `PayTask.payV2`。 */
data class AlipayParams(val orderStr: String)

/**
 * 会员订单(后端 ADR 0037,`/v1/huanger/me/membership/orders`)。[status] pending / paid / closed / failed;
 * [fulfilled] = 会员已经发了。下单时按 [channel](wechat_app / alipay_app)带 [wechat] 或 [alipay],
 * 查单时带 [memberTier]、[memberUntil](当前会员)。
 */
data class MemberOrder(
    val id: String, val tier: String, val tierName: String, val amountYuan: Double,
    val status: String, val fulfilled: Boolean,
    val wechat: WechatPayParams? = null,
    val channel: String? = null,
    val alipay: AlipayParams? = null,
    val memberTier: String? = null, val memberUntil: Long? = null,
    /** 点数包订单(`/me/points/orders`):到账多少点、查单时的当前余额;会员订单为 null。 */
    val points: Int? = null, val balance: Double? = null,
) {
    val paid: Boolean get() = status == "paid"
    val finished: Boolean get() = status != "pending"

    companion object {
        fun parse(o: JsonObject): MemberOrder {
            fun s(x: JsonObject?, k: String) = (x?.get(k) as? JsonPrimitive)?.contentOrNull
            val w = o["wechat"] as? JsonObject
            val m = o["membership"] as? JsonObject
            val ali = o["alipay"] as? JsonObject
            return MemberOrder(
                id = s(o, "id") ?: throw HuangerError(500, "订单信息不完整"),
                tier = s(o, "tier").orEmpty(),
                tierName = s(o, "tierName").orEmpty(),
                amountYuan = s(o, "amountYuan")?.toDoubleOrNull() ?: 0.0,
                status = s(o, "status") ?: "pending",
                fulfilled = s(o, "fulfilled") == "true",
                wechat = w?.let {
                    WechatPayParams(
                        appId = s(it, "appId") ?: return@let null,
                        partnerId = s(it, "partnerId").orEmpty(),
                        prepayId = s(it, "prepayId") ?: return@let null,
                        packageValue = s(it, "packageValue") ?: "Sign=WXPay",
                        nonceStr = s(it, "nonceStr").orEmpty(),
                        timeStamp = s(it, "timeStamp").orEmpty(),
                        sign = s(it, "sign").orEmpty(),
                    )
                },
                channel = s(o, "channel"),
                alipay = s(ali, "orderStr")?.takeIf { it.isNotBlank() }?.let { AlipayParams(it) },
                memberTier = s(m, "tier"),
                memberUntil = s(m, "endsAt")?.toLongOrNull(),
                points = s(o, "points")?.toDoubleOrNull()?.toInt(),
                balance = s(o, "balance")?.toDoubleOrNull(),
            )
        }
    }
}

/**
 * 微信 App 支付:用后端下单时给的参数拉起微信,等微信回调(只当「可以去查了」,到账以查单为准,见 [MemberCheckout])。
 * 支付回调由 [ai.xianhuang.agent.wxapi.WXPayEntryActivity] 交给 [deliver]。
 */
object WechatPay {
    const val PACKAGE = "com.tencent.mm"

    @Volatile private var api: IWXAPI? = null
    @Volatile private var pending: Pair<String, CompletableDeferred<PayResp>>? = null

    /** 支付回调要用同一个 AppID 的 IWXAPI 处理 intent。 */
    fun api(context: Context): IWXAPI? = api ?: WechatLogin.api(context)

    /** 装没装微信(清单 queries 里声明了微信包名)。 */
    fun installed(context: Context): Boolean =
        runCatching { context.packageManager.getPackageInfo(PACKAGE, 0); true }.getOrDefault(false)

    internal fun deliver(resp: PayResp) {
        val p = pending ?: return
        if (resp.prepayId == null || resp.prepayId == p.first) p.second.complete(resp)
    }

    /** 拉起微信付 [order];没装微信、拉不起抛 [HuangerError]。微信没回来(超时)为 [ChannelOutcome.Unknown]。 */
    internal suspend fun pay(context: Context, order: MemberOrder): ChannelOutcome {
        val w = order.wechat ?: throw HuangerError(503, "支付参数缺失，请稍后再试")
        val a = WXAPIFactory.createWXAPI(context.applicationContext, w.appId, true).also { it.registerApp(w.appId) }
        if (!a.isWXAppInstalled) throw HuangerError(400, "没有安装微信，暂时无法支付")
        api = a
        val wait = CompletableDeferred<PayResp>()
        pending = w.prepayId to wait
        val sent = a.sendReq(PayReq().apply {
            appId = w.appId; partnerId = w.partnerId; prepayId = w.prepayId
            packageValue = w.packageValue; nonceStr = w.nonceStr; timeStamp = w.timeStamp; sign = w.sign
        })
        if (!sent) { pending = null; throw HuangerError(500, "拉起微信支付失败") }
        val resp = withTimeoutOrNull(10 * 60_000L) { wait.await() }
        pending = null
        return outcome(resp?.errCode)
    }

    /** 微信回调的 errCode → 渠道结果:0 付了(去查)、-2 取消,其余(含没回来)以查单为准。 */
    fun outcome(errCode: Int?): ChannelOutcome = when (errCode) {
        BaseResp.ErrCode.ERR_OK -> ChannelOutcome.Ok
        BaseResp.ErrCode.ERR_USER_CANCEL -> ChannelOutcome.Cancelled
        else -> ChannelOutcome.Unknown
    }
}
