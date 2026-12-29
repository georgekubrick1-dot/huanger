package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.action.PayCard
import ai.xianhuang.agent.core.privacy.Pii
import ai.xianhuang.agent.i18n.tr
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 付款卡上的字(纯逻辑,单测见 PayCardCopyTest):App 名、店、商品摘要、金额、支付方式各一行;读不到的不出那一行(支付方式写「页面上没写」)。
 */
object PayCardCopy {
    data class Line(val label: String, val value: String)

    /** [label] 把包名换成 App 名;[names] 依次是 App、商户、商品、支付方式、读不到支付方式时的说法。金额单独醒目显示,不在这里。 */
    fun lines(card: PayCard, app: String?, label: (String) -> String, names: List<String>): List<Line> {
        val (appN, merchantN, itemsN, methodN, methodUnknown) = names
        return listOfNotNull(
            app?.let { Line(appN, if ('.' in it && ' ' !in it) label(it) else it) },
            card.merchant?.let { Line(merchantN, it) },
            card.items.takeIf { it.isNotEmpty() }?.let { Line(itemsN, Pii.maskPhones(it.joinToString("、"))) },
            Line(methodN, card.method ?: methodUnknown),
        )
    }

    /**
     * 胶囊卡、通知上的付款卡正文(界面语言):标题一行、金额一行,再是 App、商户、商品、支付方式;这次已付过一笔的写在最后。
     * 和对话页付款卡同一套字。
     */
    fun text(card: PayCard, app: String?, label: (String) -> String = { it }): String {
        val appName = app?.let { if ('.' in it && ' ' !in it) label(it) else it }
        val title = tr(R.string.pay_card_title, appName ?: tr(R.string.askfirst_app_unknown))
        val rows = listOf(Line(tr(R.string.pay_card_amount), card.amount ?: "—")) + lines(card, app, label, listOf(
            tr(R.string.pay_card_app), tr(R.string.pay_card_merchant), tr(R.string.pay_card_items),
            tr(R.string.pay_card_method), tr(R.string.pay_card_method_unknown),
        ))
        val paid = card.paidBefore?.let { tr(R.string.pay_card_paid_before, it) }
        return (listOf(title) + rows.map { "${it.label}：${it.value}" } + listOfNotNull(paid)).joinToString("\n")
    }
}

/**
 * 付款卡(0.7.2.0 用户 11-21):外观沿用「09 · 决策卡」(同一块面板、类型行、选项小卡和按钮),单独成型。
 * 类型行是付款图标 +「付款卡·<任务名>」(没有任务名时只写「付款卡」),不是「决策卡·」。
 * 卡上写 App、商户、商品摘要、金额(醒目)和支付方式;两颗按钮一点即生效:「确认付款」主按钮(最右)、「不付了」次按钮,
 * 「暂停」是最左的文字按钮。
 * 没有「以后都允许」、没有「其他」和备注。超时按「确认卡等待时长」(执行层只算没回答,不点)。
 */
@Composable
internal fun PayCardDecision(
    card: PayCard, app: String?, options: List<String>, taskName: String?, onPick: (String) -> Unit, onPause: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val p = decisionPalette
    val appName = app?.let { if ('.' in it && ' ' !in it) ai.xianhuang.agent.confirm.ConfirmationNotifier.appLabel(context, it) else it }
    val lines = PayCardCopy.lines(card, app, { ai.xianhuang.agent.confirm.ConfirmationNotifier.appLabel(context, it) }, listOf(
        stringResource(R.string.pay_card_app), stringResource(R.string.pay_card_merchant), stringResource(R.string.pay_card_items),
        stringResource(R.string.pay_card_method), stringResource(R.string.pay_card_method_unknown),
    ))
    val paidBefore = card.paidBefore?.let { stringResource(R.string.pay_card_paid_before, it) }
    DecisionCard(listOf(DecisionItem(
        kind = DecisionCardCopy.kind(stringResource(R.string.pay_card_kind), taskName),
        question = stringResource(R.string.pay_card_title, appName ?: stringResource(R.string.askfirst_app_unknown)),
        detail = null,
        options = options,
        onPick = { picked -> onPick(picked) },
        onFree = {},
        onPause = onPause,
        freeForm = false,
        oneTap = true,
        icon = ai.xianhuang.agent.ui.theme.HuangerIcons.Payment,
        note = stringResource(R.string.pay_card_note),
        stateKey = "paycard-${card.hashCode()}",
        notice = paidBefore,
        header = {
        // 金额醒目:问题下面单独一块
        Column(Modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(stringResource(R.string.pay_card_amount), Modifier.width(72.dp), style = DecisionType.Body, color = p.body)
                Text(card.amount ?: "—", Modifier.testTag("pay-card-amount"), style = PayAmount, color = p.title)
            }
            lines.forEach { l ->
                Row {
                    Text(l.label, Modifier.width(72.dp), style = DecisionType.Body, color = p.body)
                    Text(l.value, style = DecisionType.Body, color = p.title)
                }
            }
        }
        },
    )), Modifier.testTag("pay-card"))
}

/** 付款卡上的金额:24/30 粗体(其余字是决策卡的 12/18)。 */
private val PayAmount = TextStyle(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold)
