package ai.xianhuang.agent.ui

import ai.xianhuang.agent.account.HuangerAccount
import ai.xianhuang.agent.account.HuangerError
import ai.xianhuang.agent.account.InvoiceForm
import ai.xianhuang.agent.account.InvoiceOrder
import ai.xianhuang.agent.account.SignupPromoGate
import ai.xianhuang.agent.ui.components.EmptyNote
import ai.xianhuang.agent.ui.components.FooterNote
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.GroupLabel
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.components.InputRow
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.PageScaffold
import ai.xianhuang.agent.ui.components.RowValue
import ai.xianhuang.agent.ui.xh.XhPage
import ai.xianhuang.agent.ui.xh.XhTabs as SegmentedControl
import ai.xianhuang.agent.ui.components.ValueTone
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import ai.xianhuang.agent.ui.components.AlertDialog
import ai.xianhuang.agent.ui.xh.XhButton
import ai.xianhuang.agent.ui.xh.XhButtonKind
import ai.xianhuang.agent.ui.xh.XhButtonSize
import ai.xianhuang.agent.ui.xh.XhField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 开发票(账号页会员区进来):列出已付的会员订单与点数包订单(0.6.17)(`GET /me/invoices/eligible`)和每单的开票状态;
 * 会员服务期结束或点数包点数用完后可以点进去填抬头、邮箱申请电子普通发票,由运营人工开具并发到邮箱。
 * 还没到的(0.6.17):点了先弹确认框说明「现在开票后,这笔订单不能退款」,确认后进表单,提交带 earlyConsent。
 */
@Composable
fun InvoiceScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val account = remember { HuangerAccount.get(context) }
    var orders by remember { mutableStateOf<List<InvoiceOrder>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var applying by remember { mutableStateOf<InvoiceOrder?>(null) }
    /** 提前开票:同意了「不能退款」的订单(表单提交带 earlyConsent)。 */
    var early by remember { mutableStateOf(false) }
    /** 等用户确认提前开票的订单。 */
    var confirming by remember { mutableStateOf<InvoiceOrder?>(null) }
    LaunchedEffect(reload) {
        account.invoiceOrders().onSuccess { orders = it; error = null }.onFailure { error = it.message ?: "读取失败" }
    }

    applying?.let { order ->
        InvoiceFormPage(order, account, early, onBack = { applying = null }, onDone = { applying = null; reload++ })
        return
    }

    XhPage {
    PageScaffold(InvoiceCopy.TITLE, onBack) {
        val list = orders
        GroupLabel("已付款订单")
        GroupCard {
            when {
                list == null && error != null -> EmptyNote(error!!)
                list == null -> EmptyNote("正在读取…")
                list.isEmpty() -> EmptyNote("还没有已付款的订单")
                else -> list.forEachIndexed { i, o ->
                    val st = InvoiceCopy.state(o)
                    ListRow(null, InvoiceCopy.orderTitle(o), InvoiceCopy.orderLine(o), first = i == 0,
                        detail = st.detail, detailColor = if (st.tone == ValueTone.Bad) HuangerTheme.colors.bad else androidx.compose.ui.graphics.Color.Unspecified,
                        onClick = when (InvoiceCopy.tap(o)) {
                            InvoiceCopy.Tap.Apply -> ({ early = false; applying = o })
                            InvoiceCopy.Tap.ConfirmEarly -> ({ confirming = o })
                            InvoiceCopy.Tap.None -> null
                        }) {
                        RowValue(st.label, st.tone)
                    }
                }
            }
        }
        FooterNote(InvoiceCopy.NOTE)
    }
    confirming?.let { o ->
        AlertDialog(
            onDismissRequest = { confirming = null },
            title = { Text(InvoiceCopy.EARLY_TITLE) },
            text = { Text(InvoiceCopy.EARLY_BODY) },
            confirmButton = {
                XhButton(InvoiceCopy.EARLY_CONFIRM, { confirming = null; early = true; applying = o }, Modifier.testTag("invoice-early-confirm"), size = XhButtonSize.Medium)
            },
            dismissButton = { XhButton("取消", { confirming = null }, kind = XhButtonKind.Secondary, size = XhButtonSize.Medium) },
        )
    }
    }
}

@Composable
internal fun InvoiceFormPage(order: InvoiceOrder, account: HuangerAccount, early: Boolean, onBack: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    BackHandler(onBack = onBack)
    var type by remember { mutableIntStateOf(0) }
    var title by remember { mutableStateOf("") }
    var taxNo by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var more by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var bankName by remember { mutableStateOf("") }
    var bankAccount by remember { mutableStateOf("") }
    var remark by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val company = type == 1
    fun form() = InvoiceForm(order.orderId, company, title, taxNo, email,
        if (company) address else "", if (company) phone else "", if (company) bankName else "", if (company) bankAccount else "", remark,
        earlyConsent = early)

    XhPage {
    PageScaffold("申请开票", onBack) {
        GroupCard {
            ListRow(null, InvoiceCopy.orderTitle(order), InvoiceCopy.orderLine(order), first = true)
        }
        if (early) FooterNote(InvoiceCopy.EARLY_FORM_NOTE, color = HuangerTheme.colors.bad)
        GroupLabel("发票抬头")
        SegmentedControl(listOf("个人", "企业"), type, { if (!sending) type = it }, Modifier.padding(bottom = 10.dp),
            tags = listOf("invoice-type-personal", "invoice-type-company"))
        GroupCard {
            InputRow(if (company) "公司名称" else "抬头", title, { title = it.take(100) },
                if (company) "与营业执照一致" else "个人姓名", first = true, modifier = Modifier.testTag("invoice-title"))
            if (company) InputRow("税号", taxNo, { taxNo = it.take(24) }, "纳税人识别号", keyboard = KeyboardType.Ascii,
                modifier = Modifier.testTag("invoice-tax"))
            InputRow("接收邮箱", email, { email = it.take(254) }, "发票发到这个邮箱", keyboard = KeyboardType.Email,
                modifier = Modifier.testTag("invoice-email"))
        }
        if (company) {
            GroupCard(Modifier.padding(top = 12.dp)) {
                ListRow(null, "更多信息（选填）", "地址电话、开户行及账号", first = true, onClick = { more = !more }) {
                    RowValue(if (more) "收起" else "展开", ValueTone.Link)
                }
                if (more) {
                    InputRow("地址", address, { address = it.take(200) }, "注册地址")
                    InputRow("电话", phone, { phone = it.take(40) }, "注册电话", keyboard = KeyboardType.Phone)
                    InputRow("开户行", bankName, { bankName = it.take(100) }, "开户银行")
                    InputRow("账号", bankAccount, { bankAccount = it.take(40) }, "银行账号", keyboard = KeyboardType.Number)
                }
            }
        }
        XhField(remark, { remark = it.take(200) }, Modifier.padding(top = 12.dp).testTag("invoice-remark"),
            placeholder = "备注（选填）", minLines = 2, container = HuangerTheme.colors.surface)
        problem?.let { FooterNote(it, color = HuangerTheme.colors.bad) }
        HuangerButton(if (sending) "提交中…" else "提交申请", enabled = !sending, modifier = Modifier.fillMaxWidth().padding(top = 16.dp).testTag("invoice-submit"),
            onClick = {
                val f = form()
                problem = f.problem()
                if (problem != null) return@HuangerButton
                sending = true
                scope.launch {
                    account.applyInvoice(f)
                        .onSuccess { Toast.makeText(context, "已提交，开好后发到 ${f.email.trim()}", Toast.LENGTH_LONG).show(); onDone() }
                        .onFailure { e ->
                            // invoice_not_yet(409) 等:显示服务端写好的说明
                            problem = (e as? HuangerError)?.message ?: e.message ?: "提交失败，请稍后再试"
                            sending = false
                        }
                }
            })
        // 说明紧跟提交按钮:隔开 12,左右与按钮、输入框同宽对齐
        FooterNote(InvoiceCopy.NOTE, Modifier.padding(top = 12.dp), inset = 0.dp)
    }
    }
}

/** 开发票页面的文案(纯计算,单测见 InvoiceTest)。 */
internal object InvoiceCopy {
    const val TITLE = "开发票"
    const val ENTRY = "开发票"
    const val ENTRY_SUB = "服务期结束或点数用完后可开票；提前开票后不能退款"
    const val NOTE = "服务期结束或点数用完后可开票；提前开票后不能退款。开的是电子普通发票，提交后由运营人工开具并发送到邮箱。"
    const val EARLY_TITLE = "现在开票？"
    const val EARLY_BODY = "现在开票后，这笔订单不能退款。确定现在开票吗？"
    const val EARLY_CONFIRM = "确定现在开票"
    const val EARLY_FORM_NOTE = "提前开票：提交后这笔订单不能退款。"

    data class State(val label: String, val tone: ValueTone, val detail: String? = null)

    /** 点一单做什么:直接填表 / 先确认「不能退款」再填表(提前开票) / 不能点。 */
    enum class Tap { Apply, ConfirmEarly, None }

    fun tap(o: InvoiceOrder): Tap = when {
        o.canApply -> Tap.Apply
        o.canEarly && o.invoice?.status != "pending" && o.invoice?.status != "issued" -> Tap.ConfirmEarly
        else -> Tap.None
    }

    private fun day(ms: Long) = if (ms <= 0) "—" else SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(ms))

    fun orderTitle(o: InvoiceOrder): String = "${o.tierName.ifBlank { o.tier }} · ${SignupPromoGate.yuan(o.amountYuan)} 元"

    fun orderLine(o: InvoiceOrder): String =
        if (o.points) "${day(o.paidAt)} 付款 · 点数包" else "${day(o.paidAt)} 付款 · 服务期至 ${day(o.serviceEndsAt)}"

    /** 一单的开票状态:已开票 / 待开票 / 已驳回(可重新申请) / 申请开票 / 提前开票(服务期没结束或点数没用完) / 服务端给的原因。 */
    fun state(o: InvoiceOrder, now: Long = System.currentTimeMillis()): State {
        val inv = o.invoice
        return when {
            inv?.status == "issued" -> State("已开票", ValueTone.Ok, inv.title.takeIf { it.isNotBlank() }?.let { "抬头：$it" })
            inv?.status == "pending" -> State("待开票", ValueTone.Warn, inv.title.takeIf { it.isNotBlank() }?.let { "抬头：$it" })
            inv?.rejected == true && (o.canApply || o.canEarly) -> State("重新申请", ValueTone.Link, "已驳回" + (inv.adminNote?.let { "：$it" } ?: ""))
            inv?.rejected == true -> State("已驳回", ValueTone.Bad, inv.adminNote?.let { "原因：$it" })
            o.canApply -> State("申请开票", ValueTone.Link)
            o.canEarly && o.points -> State("提前开票", ValueTone.Link, "点数用完后可开；现在开票后不能退款")
            o.canEarly -> State("提前开票", ValueTone.Link, "服务期结束（${day(o.serviceEndsAt)}）后可开；现在开票后不能退款")
            else -> State("不可申请", ValueTone.Plain, o.reason)
        }
    }
}
