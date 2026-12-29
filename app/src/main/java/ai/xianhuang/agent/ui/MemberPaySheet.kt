package ai.xianhuang.agent.ui

import ai.xianhuang.agent.account.HuangerPoints
import ai.xianhuang.agent.account.MemberPlan
import ai.xianhuang.agent.account.PayChannel
import ai.xianhuang.agent.account.PointsPack
import ai.xianhuang.agent.account.PurchaseResult
import ai.xianhuang.agent.account.SignupPromoGate
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.components.RadioRow
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import ai.xianhuang.agent.ui.components.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/** 收银台弹窗的结果状态:没付前为 null;付完(或失败)后显示在弹窗里,用户点「完成」或「重新支付」。 */
internal data class PaySheetOutcome(val ok: Boolean, val title: String, val line: String)

/**
 * 收银台卖的一件商品(会员一档或一个点数包):弹窗标题、价格(元)、说明与下面的规则小字;
 * [doneTitle] / [pendingTitle] / [doneLine] 是到账、付了还在确认时的结果文案。
 */
internal data class CheckoutItem(
    val key: String, val title: String, val priceYuan: Double, val line: String, val rules: String,
    val doneTitle: String, val doneLine: String, val pendingTitle: String, val pendingLine: String,
    /** 升级预览明细(0.6.17,后端 /me/membership/quote):(名称, 金额) 几行;不是升级为空。 */
    val breakdown: List<Pair<String, String>> = emptyList(),
    /** 明细下面的说明(已开票不参与抵扣、封顶、新套餐起止)。 */
    val notes: List<String> = emptyList(),
)

/** 收银台里的一行支付方式:能不能选、置灰时的说明。 */
internal data class ChannelRow(val channel: PayChannel, val usable: Boolean, val note: String?)

/** 收银台弹窗文案(纯计算,单测见 MemberPaySheetTest / PointsPackTest)。 */
internal object PaySheetCopy {
    /** 支付通道没接好时的统一说法(微信、支付宝没通,或老后端没给 payChannels)。 */
    const val CHANNEL_PENDING = "支付通道接入中"

    /**
     * 0.6.16.1 B3(用户拍板):账号页三档会员和点数包的购买按钮一直能点,点了照常弹支付方式;
     * 弹窗里选了一个没接好的通道(后端 payChannels 里没有;运营没开卖时按都没接好)才说「支付通道接入中」并停在那里。
     * 不整页置灰、不写「暂未开放」;不开通任何收款。
     */
    fun usableChannels(sellable: Boolean, channels: List<PayChannel>): List<PayChannel> = if (sellable) channels else emptyList()

    /** 选中的通道没接好时弹窗里那句;接好了为 null。 */
    fun pickedNote(channel: PayChannel?, available: List<PayChannel>): String? =
        if (channel != null && channel !in available) CHANNEL_PENDING else null

    /** 「开通轻享会员」「续费畅享会员」「升级进阶会员」「预订轻享会员」。 */
    fun title(p: HuangerPoints?, plan: MemberPlan): String = "${MemberCopy.action(p, plan)}${plan.name}"

    fun price(plan: MemberPlan): String = price(plan.priceYuan)
    fun price(yuan: Double): String = "¥${SignupPromoGate.yuan(yuan)}"

    /**
     * 会员一档。[quote] 是后端预览:升级时价格写应付、带明细;续费、预订时说明里写明到期日 / 几号起生效(见 [MemberCopy.confirm])。
     */
    fun member(p: HuangerPoints?, plan: MemberPlan, quote: ai.xianhuang.agent.account.MemberQuote? = null): CheckoutItem {
        val base = CheckoutItem(
            key = "member-${plan.tier}", title = title(p, plan), priceYuan = plan.priceYuan,
            line = MemberCopy.confirm(p, plan, quote), rules = MemberCopy.RULES,
            doneTitle = MemberCopy.doneTitle(MemberCopy.action(p, plan), plan.name), doneLine = MemberCopy.doneLine(p, plan, quote),
            pendingTitle = "支付成功，正在开通", pendingLine = "付款通知可能晚几秒到，稍后刷新本页查看。如长时间未到账请联系客服。",
        )
        if (quote == null || !quote.upgrade) return base
        return base.copy(
            priceYuan = quote.payYuan,
            breakdown = SubscribeCopy.quoteRows(quote),
            notes = SubscribeCopy.quoteNotes(quote),
        )
    }

    fun points(pack: PointsPack) = CheckoutItem(
        key = "points-${pack.id}", title = "购买 ${PointsPackCopy.points(pack)}", priceYuan = pack.priceYuan,
        line = "${SignupPromoGate.yuan(pack.priceYuan)} 元，到账 ${PointsPackCopy.points(pack)}。${PointsPackCopy.validity(pack)}\n到账以服务器确认为准。",
        rules = PointsPackCopy.RULES,
        doneTitle = "${PointsPackCopy.points(pack)}已到账", doneLine = "点数已加到你的账户，可以在本页查看余额。",
        pendingTitle = "支付成功，正在到账", pendingLine = "付款通知可能晚几秒到，稍后刷新本页查看。如长时间未到账请联系客服。",
    )

    /**
     * 微信、支付宝两行都列出来,都能选(0.6.16.1 B3);选了没接好的,弹窗里说「支付通道接入中」;微信通了但本机没装微信置灰。
     * 通了的排在前面。
     */
    fun channelRows(available: List<PayChannel>, wechatInstalled: Boolean): List<ChannelRow> {
        val order = available + PayChannel.entries.filter { it !in available }
        return order.map { ch ->
            when {
                // 没接好的也能选:选了才说「支付通道接入中」(见 [pickedNote])
                ch !in available -> ChannelRow(ch, true, null)
                ch == PayChannel.Wechat && !wechatInstalled -> ChannelRow(ch, false, "没有安装微信，装好后再选")
                else -> ChannelRow(ch, true, null)
            }
        }
    }

    /** 付款按钮:「微信支付 9.9 元」;支付中、通道都没通、没选上时说明。 */
    fun payButton(channel: PayChannel?, priceYuan: Double, paying: Boolean, available: List<PayChannel>): String = when {
        paying -> "支付中…"
        channel == null -> "暂无可用的支付方式"
        channel !in available -> CHANNEL_PENDING
        else -> "${channel.label} ${SignupPromoGate.yuan(priceYuan)} 元"
    }

    /**
     * 会员:到账标题用订单里的档位名(没有用 [plan] 的)。[p] / [quote] 是下单前的会员状态与预览:
     * 预订(低档)付完写「已预订」和几号起生效。
     */
    fun outcome(
        result: Result<PurchaseResult>, plan: MemberPlan,
        p: HuangerPoints? = null, quote: ai.xianhuang.agent.account.MemberQuote? = null,
    ): PaySheetOutcome {
        val name = (result.getOrNull() as? PurchaseResult.Done)?.order?.tierName?.ifBlank { null } ?: plan.name
        return outcome(result, member(p, plan, quote).copy(doneTitle = MemberCopy.doneTitle(MemberCopy.action(p, plan), name)))
    }

    fun outcome(result: Result<PurchaseResult>, item: CheckoutItem): PaySheetOutcome = result.fold(
        onSuccess = { r ->
            when (r) {
                is PurchaseResult.Done -> PaySheetOutcome(true, item.doneTitle, item.doneLine)
                is PurchaseResult.Pending -> PaySheetOutcome(true, item.pendingTitle, item.pendingLine)
                is PurchaseResult.NotPaid -> PaySheetOutcome(false, "没有完成支付", r.message)
            }
        },
        onFailure = { PaySheetOutcome(false, "支付失败", it.message?.takeIf { m -> m.isNotBlank() } ?: "请稍后再试") },
    )
}

/** 点数包文案(纯计算,单测见 PointsPackTest)。 */
internal object PointsPackCopy {
    const val RULES = "买的点数在会员点数、每周点数等用完后再扣。暂不支持退款。"

    /** 「20,000 点」。 */
    fun points(pack: PointsPack): String = "${PointsCopy.number(pack.points.toDouble())} 点"

    /** 有效期按后端 validDays:null = 不过期。 */
    fun validity(pack: PointsPack): String =
        pack.validDays?.takeIf { it > 0 }?.let { "付款后 $it 天内有效，到期未用完的作废。" } ?: "买的点数不过期。"

    /** 账号页点数包下面的小字:有效期、扣点顺序;没开卖时说明。 */
    fun footer(pack: PointsPack, purchasable: Boolean): String =
        if (!purchasable) "App 内购买点数即将开放。" else "${validity(pack)}付款后以服务器确认到账为准，到账后本页点数自动刷新。"

    /** 账号页一行的说明:「不过期 · 会员和每周点数用完后再扣」。 */
    fun rowLine(pack: PointsPack): String =
        (pack.validDays?.takeIf { it > 0 }?.let { "$it 天内有效" } ?: "不过期") + " · 会员和每周点数用完后再扣"
}

/**
 * 收银台底部弹窗(会员与点数包共用):商品、价格、说明,微信 / 支付宝单选(没通的置灰标「支付通道接入中」,没装微信时微信置灰),
 * 底部付款按钮;支付中不能关、不能改;付完在弹窗里显示结果(到账以服务端查单为准)。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MemberPaySheet(
    item: CheckoutItem,
    channels: List<PayChannel>,
    wechatInstalled: Boolean,
    channel: PayChannel?,
    paying: Boolean,
    outcome: PaySheetOutcome?,
    onChannel: (PayChannel) -> Unit,
    onPay: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = HuangerTheme.colors
    ModalBottomSheet(
        onDismissRequest = { if (!paying) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { !paying }),
        containerColor = c.surface,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
    ) {
        MemberPaySheetBody(item, channels, wechatInstalled, channel, paying, outcome, onChannel, onPay, onRetry, onDismiss)
    }
}

/** 弹窗里的内容(不带面板本身,便于测试和截图)。 */
@Composable
internal fun MemberPaySheetBody(
    item: CheckoutItem,
    channels: List<PayChannel>,
    wechatInstalled: Boolean,
    channel: PayChannel?,
    paying: Boolean,
    outcome: PaySheetOutcome?,
    onChannel: (PayChannel) -> Unit,
    onPay: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = HuangerTheme.colors
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 20.dp, end = 20.dp, bottom = 20.dp).testTag("member-pay-sheet")) {
        if (outcome != null) {
            Text(outcome.title, Modifier.testTag("member-pay-result"), style = HuangerType.Title, color = if (outcome.ok) c.ok else c.ink)
            Text(outcome.line, Modifier.padding(top = 8.dp), style = HuangerType.Body, color = c.ink2)
            Spacer(Modifier.height(20.dp))
            if (outcome.ok) {
                HuangerButton("完成", onDismiss, Modifier.fillMaxWidth().testTag("member-pay-done"), kind = ButtonKind.Accent)
            } else {
                HuangerButton("重新支付", onRetry, Modifier.fillMaxWidth().testTag("member-pay-retry"), kind = ButtonKind.Accent)
                HuangerButton("关闭", onDismiss, Modifier.fillMaxWidth().padding(top = 8.dp), kind = ButtonKind.Text)
            }
            return@Column
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(item.title, Modifier.weight(1f), style = HuangerType.Title, color = c.ink)
            Text(PaySheetCopy.price(item.priceYuan), Modifier.testTag("member-pay-price"), style = HuangerType.LargeTitle, color = c.ink)
        }
        Text(item.line, Modifier.padding(top = 6.dp), style = HuangerType.Caption, color = c.ink3)
        if (item.breakdown.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().padding(top = 14.dp).background(c.fill, RoundedCornerShape(14.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp).testTag("member-pay-quote")) {
                item.breakdown.forEachIndexed { i, (k, v) ->
                    val last = i == item.breakdown.lastIndex
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(k, Modifier.weight(1f), style = if (last) HuangerType.BodyStrong else HuangerType.Caption,
                            color = if (last) c.ink else c.ink2)
                        Text(v, style = if (last) HuangerType.BodyStrong else HuangerType.Caption,
                            color = if (last) c.ink else if (v.startsWith("−")) c.ok else c.ink2)
                    }
                }
            }
            item.notes.forEach { n ->
                Text(n, Modifier.padding(top = 6.dp).testTag("member-pay-note"), style = HuangerType.Hint, color = c.ink3)
            }
        }
        Text("支付方式", Modifier.padding(top = 18.dp, bottom = 6.dp), style = HuangerType.Label, color = c.ink3)
        Box(Modifier.fillMaxWidth().background(c.fill, RoundedCornerShape(14.dp))) {
            Column {
                PaySheetCopy.channelRows(channels, wechatInstalled).forEachIndexed { i, row ->
                    val enabled = row.usable && !paying
                    Box(Modifier.testTag("member-pay-${row.channel.key}")) {
                        RadioRow(row.channel.label, selected = row.usable && channel == row.channel,
                            onClick = { if (enabled) onChannel(row.channel) }, subtitle = row.note, first = i == 0, enabled = enabled)
                    }
                }
            }
        }
        PaySheetCopy.pickedNote(channel, channels)?.let {
            Text(it, Modifier.padding(top = 10.dp).testTag("member-pay-pending"), style = HuangerType.Body, color = c.ink)
        }
        Text(item.rules, Modifier.padding(top = 10.dp), style = HuangerType.Hint, color = c.ink3)
        Spacer(Modifier.height(18.dp))
        HuangerButton(PaySheetCopy.payButton(channel, item.priceYuan, paying, channels), onPay,
            Modifier.fillMaxWidth().testTag("member-buy-confirm"), kind = ButtonKind.Accent, enabled = !paying && channel != null && channel in channels)
        if (!paying) HuangerButton("取消", onDismiss, Modifier.fillMaxWidth().padding(top = 8.dp), kind = ButtonKind.Text)
        else Text("请在微信或支付宝里完成付款，回到闲晃后会自动确认结果。", Modifier.fillMaxWidth().padding(top = 10.dp),
            style = HuangerType.Hint, color = c.ink3)
    }
}
