package ai.xianhuang.agent.account

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 收银台的支付方式(会员与点数包共用)。[key] 是后端 benefits.payChannels 里的值,[orderChannel] 是下单时带的 channel。
 * 0.6.16 起后端没给 payChannels(老后端)按「支付通道接入中」处理,不再假定微信可用。
 */
enum class PayChannel(val key: String, val orderChannel: String, val label: String) {
    Wechat("wechat", "wechat_app", "微信支付"),
    Alipay("alipay", "alipay_app", "支付宝");

    companion object {
        fun of(key: String?): PayChannel? = entries.firstOrNull { it.key == key }

        /** benefits.payChannels → 能用的支付方式(认不得的值跳过、去重,按后端给的顺序);没给这个字段(老后端)为空 = 都没通。 */
        fun parse(keys: List<String>?): List<PayChannel> =
            keys?.mapNotNull { of(it) }?.distinct().orEmpty()
    }
}

/** 支付渠道 SDK 回来的结果:[Ok] 渠道说付了(只当「可以去查了」)、[Cancelled] 用户取消、[Unknown] 其余一律以查单为准。 */
enum class ChannelOutcome { Ok, Cancelled, Unknown }

/** 买会员的结果:到账、没付(取消或失败,带一句说明)、付了但还在确认(稍后在账号页看)。 */
sealed interface PurchaseResult {
    data class Done(val order: MemberOrder) : PurchaseResult
    data class NotPaid(val message: String) : PurchaseResult
    data class Pending(val order: MemberOrder) : PurchaseResult
}

/**
 * 买会员:下单(带支付方式)→ 拉起微信或支付宝 → 回来后查单。到账以服务端为准,渠道回调只当「可以去查了」;
 * 两种支付方式共用这一个查单确认流程。
 */
object MemberCheckout {
    /** 用 [channel] 买 [tier] 一个月。下单失败、没装微信、拉不起支付抛 [HuangerError]。 */
    suspend fun buy(context: Context, account: HuangerAccount, tier: String, channel: PayChannel): PurchaseResult =
        pay(context, channel, { account.createMemberOrder(tier, channel.orderChannel).getOrThrow() }) { account.memberOrder(it).getOrNull() }

    /** 用 [channel] 买点数包 [packId](`POST /me/points/orders`);到账以服务端查单为准,同会员。 */
    suspend fun buyPoints(context: Context, account: HuangerAccount, packId: String, channel: PayChannel): PurchaseResult =
        pay(context, channel, { account.createPointsOrder(packId, channel).getOrThrow() }) { account.pointsOrder(it).getOrNull() }

    /** 下单([create])→ 拉起渠道 → 用 [query] 查单确认;会员与点数包共用。 */
    private suspend fun pay(
        context: Context, channel: PayChannel,
        create: suspend () -> MemberOrder, query: suspend (String) -> MemberOrder?,
    ): PurchaseResult {
        // 支付宝要 Activity;先找好,免得白下一单
        val activity = if (channel == PayChannel.Alipay) context.findActivity() ?: throw HuangerError(500, "拉起支付宝失败") else null
        if (channel == PayChannel.Wechat && !WechatPay.installed(context)) throw HuangerError(400, "没有安装微信，暂时无法支付")
        val order = create()
        val outcome = when (channel) {
            PayChannel.Wechat -> WechatPay.pay(context, order)
            PayChannel.Alipay -> AlipayPay.pay(activity!!, order)
        }
        if (outcome == ChannelOutcome.Cancelled) return PurchaseResult.NotPaid("已取消支付")
        // 渠道说成功、失败或没回来,都以服务端查单为准;付款通知可能比 App 回来晚几秒,多查几次
        return confirm(outcome == ChannelOutcome.Ok) { query(order.id) }
    }

    /** 查单确认:[query] 取一次订单(取不到为 null)。纯流程,单测见 MemberPurchaseTest。 */
    internal suspend fun confirm(channelOk: Boolean, query: suspend () -> MemberOrder?): PurchaseResult {
        var last: MemberOrder? = null
        for (wait in PurchasePolling.waits(channelOk)) {
            delay(wait)
            val o = query() ?: continue
            last = o
            if (o.paid) return PurchaseResult.Done(o)
            if (o.finished) return PurchaseResult.NotPaid(if (o.status == "failed") "支付没有成功，如已扣款请联系客服" else "订单已关闭")
        }
        val o = last ?: return PurchaseResult.NotPaid("暂时查不到支付结果，稍后在账号页查看")
        return if (channelOk) PurchaseResult.Pending(o) else PurchaseResult.NotPaid("支付没有完成")
    }
}

/**
 * 支付宝 App 支付(官方 SDK `com.alipay.sdk:alipaysdk-android`):在后台线程调 `PayTask(activity).payV2(orderStr, true)`,
 * 它会拉起支付宝 App,没装支付宝时走 SDK 自带的 H5 收银台,所以不必置灰。
 */
object AlipayPay {
    const val PACKAGE = "com.eg.android.AlipayGphone"

    internal suspend fun pay(activity: Activity, order: MemberOrder): ChannelOutcome {
        val p = order.alipay ?: throw HuangerError(503, "支付参数缺失，请稍后再试")
        val result = withContext(Dispatchers.IO) {
            runCatching { com.alipay.sdk.app.PayTask(activity).payV2(p.orderStr, true) }.getOrNull()
        }
        return outcome(result?.get("resultStatus"))
    }

    /**
     * resultStatus → 渠道结果:9000 只当「可以去查了」,6001 用户取消;8000 处理中、4000 失败、6002 网络出错、
     * 6004 结果未知等其余一律以查单为准(到账以服务端为准)。
     */
    fun outcome(resultStatus: String?): ChannelOutcome = when (resultStatus?.trim()) {
        "9000" -> ChannelOutcome.Ok
        "6001" -> ChannelOutcome.Cancelled
        else -> ChannelOutcome.Unknown
    }
}

/** 查单的节奏:渠道说付了就多等一会儿(通知可能晚到);否则只查两次。纯函数,单测见 MemberPurchaseTest。 */
object PurchasePolling {
    fun waits(channelOk: Boolean): List<Long> =
        if (channelOk) listOf(0L, 1_500L, 2_000L, 3_000L, 5_000L, 8_000L) else listOf(0L, 2_000L)
}

/** Compose 的 LocalContext 往上找宿主 Activity(支付宝 SDK 要用它)。 */
private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
