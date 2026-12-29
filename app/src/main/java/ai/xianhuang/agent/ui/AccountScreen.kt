package ai.xianhuang.agent.ui

import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import ai.xianhuang.agent.account.AccountDevices
import ai.xianhuang.agent.account.AccountRequest
import ai.xianhuang.agent.account.BoundDevice
import ai.xianhuang.agent.account.HuangerAccount
import ai.xianhuang.agent.account.HuangerBenefits
import ai.xianhuang.agent.account.HuangerInvites
import ai.xianhuang.agent.account.HuangerPoints
import ai.xianhuang.agent.account.MemberCheckout
import ai.xianhuang.agent.account.MemberPlan
import ai.xianhuang.agent.account.MemberQuote
import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.account.PayChannel
import ai.xianhuang.agent.account.PointsPack
import ai.xianhuang.agent.account.SignupPromoGate
import ai.xianhuang.agent.account.WechatPay
import ai.xianhuang.agent.ui.components.EmptyNote
import ai.xianhuang.agent.ui.components.FooterNote
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.GroupLabel
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.MemberIconSize
import ai.xianhuang.agent.ui.components.MemberTier
import ai.xianhuang.agent.ui.components.MemberTierIcon
import ai.xianhuang.agent.ui.components.PageScaffold
import ai.xianhuang.agent.ui.components.RowChevron
import ai.xianhuang.agent.ui.components.RowValue
import ai.xianhuang.agent.ui.components.ValueTone
import ai.xianhuang.agent.ui.theme.HuangerIcons
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 收银台里正在买的东西:会员一档或一个点数包。 */
private sealed interface Buying {
    data class Member(val plan: MemberPlan) : Buying
    data class Points(val pack: PointsPack) : Buying
}

/** 要提交的一条申请:换机解绑(带设备)、放宽限额、申诉。 */
private data class Draft(val kind: String, val did: String? = null, val device: String? = null)

/**
 * 闲晃账号页(侧栏顶上 Agent 状态卡点进来):登录的手机号、最新活动(0.6.16,见 AccountLatestPromo.kt)、高级会员权益、
 * 邀请码、我的设备(换机解绑)与提交过的申请,页尾退出登录和注销账号(7 天冷静期,冷静期内重新登录即取消)。
 * 0.6.5 起不再放「放宽限额」「申诉」入口。
 */
@Composable
fun AccountScreen(onBack: () -> Unit, onInvoices: () -> Unit = {}) =
    ai.xianhuang.agent.ui.xh.XhPage { AccountScreenBody(onBack, onInvoices) }

@Composable
private fun AccountScreenBody(onBack: () -> Unit, onInvoices: () -> Unit) {
    val context = LocalContext.current
    val account = remember { HuangerAccount.get(context) }
    val user by account.user.collectAsState()
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf<AccountDevices?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var draft by remember { mutableStateOf<Draft?>(null) }
    var confirmOut by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableIntStateOf(0) }
    var invites by remember { mutableStateOf<HuangerInvites?>(null) }
    var buying by remember { mutableStateOf<Buying?>(null) }
    var paying by remember { mutableStateOf(false) }
    val points by account.points.collectAsState()
    LaunchedEffect(reload, user) {
        // 应用商店精简包:账号页只有手机号、退出登录、注销账号
        if (user == null || ai.xianhuang.agent.BuildConfig.STORE) return@LaunchedEffect
        account.refreshPoints()
        account.invites().onSuccess { invites = it }
        account.devices().onSuccess { data = it; error = null }.onFailure { error = it.message }
        account.refreshLimits()
    }
    if (ai.xianhuang.agent.BuildConfig.STORE) PageScaffold("账号", onBack) {
        GroupCard(Modifier.testTag("account-phone")) {
            ListRow(HuangerIcons.Phone, "登录的手机号", first = true) { RowValue(HuangerAccount.maskPhone(user?.phone).ifEmpty { "未登录" }) }
        }
        AccountExitRows(onSignOut = { confirmOut = true }, onDelete = { confirmDelete = 1 })
    } else PageScaffold("账号与会员", onBack) {
        // 0.6.16:手机号 → 最新活动 → 原有内容 → 退出登录 → 注销账号(一行次要色文字)
        AccountPageBody(
            phoneRow = {
                ListRow(HuangerIcons.Phone, "登录的手机号", first = true) {
                    RowValue(HuangerAccount.maskPhone(user?.phone).ifEmpty { "未登录" })
                }
            },
            points = points,
            onSignOut = { confirmOut = true },
            onDelete = { confirmDelete = 1 },
        ) {
            // 会员:三档(ADR 0037);运营开通、新用户送的、App 里买的都在这里显示
            val p = points
            val benefits = p?.benefits
            GroupLabel("会员")
            MemberStatusCard(p)
            // 云端同步(会员权益)、删除云端副本(0.6.5 从设置页挪来)
            GroupCard { RecordCloudRows() }
            if (user != null) GroupCard {
                ListRow(HuangerIcons.Doc, InvoiceCopy.ENTRY, InvoiceCopy.ENTRY_SUB, first = true, onClick = onInvoices) { RowChevron() }
            }
            FooterNote(MemberCopy.footer(p))

            // 0.6.16.1:中间的「送点活动」模块去掉(用户:顶部「最新活动」已经有了)

            // 0.6.17:续费 / 升级 / 购买点数合成「订阅和购买点数」一个模块(AccountSubscribe.kt)
            if (benefits != null) SubscribeSection(p, benefits, paying,
                onPlan = { plan -> buying = Buying.Member(plan) },
                onPack = { pack -> buying = Buying.Points(pack) })

            // 0.6.17:「去使用」复制邀请码 + 下载链接;去掉「分享给朋友」和「可以邀请一位朋友」;达人码后面「已邀/额度」
            invites?.let { inv ->
                InviteSection(inv) { item ->
                    copy(context, InviteCopy.shareText(item.code, InviteCopy.downloadUrl(inv)))
                    Toast.makeText(context, tr(R.string.invite_copied), Toast.LENGTH_SHORT).show()
                }
            }

            val d = data
            GroupLabel("我的设备" + (d?.let { "（${it.items.size}/${it.limit}）" } ?: ""))
            GroupCard {
                when {
                    d == null && error != null -> EmptyNote(error!!)
                    d == null -> EmptyNote("正在读取…")
                    d.items.isEmpty() -> EmptyNote("还没有绑定的设备")
                    else -> d.items.forEachIndexed { i, dev -> DeviceRow(dev, i == 0, pending(d.requests, dev)) {
                        draft = Draft("unbind", dev.did, dev.device)
                    } }
                }
            }
            FooterNote("一个账号最多在 ${d?.limit ?: 3} 台手机上使用。换了手机，点旧设备申请解绑，审核通过后就能在新手机上登录。")

            val requests = d?.requests.orEmpty()
            if (requests.isNotEmpty()) {
                GroupLabel("我提交的申请")
                GroupCard { requests.forEachIndexed { i, r -> RequestRow(r, i == 0) } }
            }
            FooterNote("闲晃禁止刷单、刷评、批量营销、套现等行为，违者封号且不退积分。详见用户协议。")
        }
    }

    draft?.let { dr ->
        var text by remember(dr) { mutableStateOf("") }
        var sending by remember(dr) { mutableStateOf(false) }
        val title = when (dr.kind) { "unbind" -> "申请解绑「${dr.device ?: "这台设备"}」"; "limits" -> "申请放宽限额"; else -> "账号申诉" }
        val hint = when (dr.kind) {
            "unbind" -> "比如：换了新手机，旧手机不再使用"
            "limits" -> "说说你用闲晃做什么、需要放宽哪一项（每小时步数、定时任务个数、同类操作次数）"
            else -> "说明被暂停时你在做什么，以及为什么认为是误判"
        }
        AlertDialog(
            onDismissRequest = { if (!sending) draft = null },
            title = { Text(title) },
            text = {
                Column {
                    OutlinedTextField(text, { text = it.take(1000) }, Modifier.fillMaxWidth().testTag("account-request-text"),
                        placeholder = { Text(hint) }, minLines = 3)
                    Text("提交后由闲晃运营审核，结果会显示在本页。", Modifier.padding(top = 8.dp))
                }
            },
            confirmButton = {
                TextButton(enabled = !sending && (dr.kind == "unbind" || text.isNotBlank()), onClick = {
                    sending = true
                    scope.launch {
                        account.submitRequest(dr.kind, text.trim(), dr.did)
                            .onSuccess { Toast.makeText(context, "已提交，请等待审核", Toast.LENGTH_SHORT).show(); draft = null; reload++ }
                            .onFailure { Toast.makeText(context, it.message ?: "提交失败", Toast.LENGTH_SHORT).show(); sending = false }
                    }
                }) { Text("提交") }
            },
            dismissButton = { TextButton({ draft = null }, enabled = !sending) { Text("取消") } },
        )
    }
    buying?.let { b ->
        // 老后端没有 payChannels 时为空、运营没开卖时也按空:选了哪个都说「支付通道接入中」(0.6.16.1 B3)
        val channels = PaySheetCopy.usableChannels(when (b) {
            is Buying.Member -> points?.benefits?.purchasable == true
            is Buying.Points -> points?.benefits?.pointsPurchasable == true
        }, points?.benefits?.payChannels.orEmpty())
        val wechatOk = remember { WechatPay.installed(context) }
        // 0.6.17:升级时先取后端预览(抵扣与应付),取不到(老后端)按原价展示,下单金额以后端为准
        var quote by remember(b) { mutableStateOf<MemberQuote?>(null) }
        LaunchedEffect(b) {
            // 续费、预订也取:收银台写明续费后到期日、低档几号起生效
            if (b is Buying.Member && MemberCopy.action(points, b.plan) != "开通") account.memberQuote(b.plan.tier).onSuccess { quote = it }
        }
        val item = when (b) {
            is Buying.Member -> PaySheetCopy.member(points, b.plan, quote)
            is Buying.Points -> PaySheetCopy.points(b.pack)
        }
        var channel by remember(b) { mutableStateOf(MemberCopy.defaultChannel(channels, wechatOk)) }
        var outcome by remember(b) { mutableStateOf<PaySheetOutcome?>(null) }
        MemberPaySheet(
            item = item, channels = channels, wechatInstalled = wechatOk,
            channel = channel, paying = paying, outcome = outcome,
            onChannel = { channel = it },
            onPay = pay@{
                val ch = channel ?: return@pay
                paying = true
                scope.launch {
                    outcome = when (b) {
                        is Buying.Member -> PaySheetCopy.outcome(runCatching { MemberCheckout.buy(context, account, b.plan.tier, ch) }, b.plan, points, quote)
                        is Buying.Points -> PaySheetCopy.outcome(runCatching { MemberCheckout.buyPoints(context, account, b.pack.id, ch) }, item)
                    }
                    // 到账以服务端为准:付完都重新取一次点数
                    account.refreshPoints()
                    account.refreshLimits()
                    paying = false
                }
            },
            onRetry = { outcome = null },
            onDismiss = { if (!paying) buying = null },
        )
    }
    if (confirmOut) AlertDialog(
        onDismissRequest = { confirmOut = false },
        title = { Text("退出闲晃账号？") },
        text = { Text("退出后要重新登录才能使用。云端的记忆和技能会保留；对话记录只在这台手机上。") },
        confirmButton = { TextButton({ confirmOut = false; scope.launch { account.signOut(); onBack() } }) { Text("退出登录") } },
        dismissButton = { TextButton({ confirmOut = false }) { Text("取消") } },
    )
    // 注销两步确认:第一步说清后果,第二步再确认一次;提交中不能关
    if (confirmDelete > 0) {
        var deleting by remember { mutableStateOf(false) }
        // 第二步(最终确认)前取注销预览:写明这次会作废的会员、点数、新人礼;取不到用通用提醒
        var preview by remember { mutableStateOf<DeletePreviewState>(DeletePreviewState.Loading) }
        LaunchedEffect(Unit) {
            preview = account.deletionPreview().fold({ DeletePreviewState.Loaded(it) }, { DeletePreviewState.Failed })
        }
        AccountDeleteDialog(confirmDelete, deleting, preview = preview, onDismiss = { confirmDelete = 0 }, onConfirm = {
            if (confirmDelete == 1) { confirmDelete = 2; return@AccountDeleteDialog }
            deleting = true
            scope.launch {
                account.requestDeletion()
                    .onSuccess { until ->
                        val end = runCatching { java.time.Instant.parse(until).toEpochMilli() }.getOrDefault(0L)
                        Toast.makeText(context, if (end > 0) "已申请注销，${accountDay(end)} 前重新登录可取消" else "已申请注销",
                            Toast.LENGTH_LONG).show()
                        confirmDelete = 0
                        onBack()
                    }
                    .onFailure { Toast.makeText(context, it.message ?: "注销失败，请稍后再试", Toast.LENGTH_LONG).show(); deleting = false }
            }
        })
    }
}

/** 高级会员权益:(权益, 非会员时的说明)。后端没给 benefits(老后端)时用。 */
private val MEMBER_PERKS = listOf(
    "最多同时启动 3 块「后台屏」跑任务" to "普通用户 1 块",
    "同时 3 台手机登录在线" to "普通用户 1 台，新手机登录会让旧的下线",
    "记忆和技能自动云端备份" to "普通用户只存在本机",
    "30 天内对话云端同步，换手机也能接着看" to "普通用户只存在本机",
    "抢先体验内测功能" to null,
    "会员群" to null,
)

/**
 * 账号与会员页的「会员」卡:首行当前档位与到期日,下面各项权益。
 * 0.7.0.0:是会员时首行图标换成这一档的勋章(完整版 44dp,[MemberTierIcon]);不是会员、老后端没给档位时仍是星。
 */
@Composable
internal fun MemberStatusCard(p: HuangerPoints?) {
    val benefits = p?.benefits
    val until = p?.memberUntil?.takeIf { p.isMember }
    val current = benefits?.plan(p?.memberTier)
    GroupCard(Modifier.testTag("account-member")) {
        val tier = MemberTier.of(p)
        // 排在后面的会员期(如畅享期内买的轻享)接在到期日下面一行
        val line = (listOf(MemberCopy.statusLine(p)) + SubscribeCopy.upcoming(p)).filter { it.isNotBlank() }.joinToString("\n")
        ListRow(HuangerIcons.Star, MemberCopy.status(p), line, first = true,
            leading = tier?.let { t -> { MemberTierIcon(t, MemberIconSize.Row) } }, leadingWidth = MemberIconSize.Row) {
            if (until != null) ai.xianhuang.agent.ui.xh.XhTag("已开通", ai.xianhuang.agent.ui.xh.XhTagKind.Success) else RowValue("未开通")
        }
        perkRows(benefits, current).forEach { (title, free) ->
            ListRow(null, title, if (until == null) free else null) {
                if (until != null) XhIcon16Image(XhIcon16.Check, Modifier.semantics { contentDescription = "已包含" }, color = ai.xianhuang.agent.ui.xh.XhTokens.current.successText) else RowValue("会员专享")
            }
        }
    }
}

/** 账号页会员部分的文案(纯计算,单测见 MemberCopyTest)。 */
internal object MemberCopy {
    const val RULES = "每档 30 天，会员点数到期作废。同档再买顺延；买更高档立即升级，原套餐剩余天数（从次日起算，北京时间）折算抵扣，原套餐剩余部分作废；买低档在当前会员结束后生效。暂不支持退款。"

    private fun day(ms: Long) = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(ms))

    /** 「轻享会员」「高级会员」(老后端没给档位)或「普通用户」。 */
    fun status(p: HuangerPoints?): String {
        if (p?.isMember != true) return "普通用户"
        return p.benefits?.plan(p.memberTier)?.name?.takeIf { it.isNotBlank() } ?: "高级会员"
    }

    fun statusLine(p: HuangerPoints?): String {
        val until = p?.memberUntil
        if (p?.isMember == true && until != null) return "有效期至 ${day(until)}"
        return freeGift(p)
    }

    /**
     * 普通用户也有的赠送,数额取后端(/me 的 pointsPromos,老后端看 points.weekly / benefits.free / points.daily):
     * 每周送(新后端)或每天送;没开扣点或两样都没开时为空串。
     */
    fun freeGift(p: HuangerPoints?): String {
        val promo = PointsPromoCopy.promos(p)
        if (promo != null) {
            if (!promo.enforced) return ""
            if (promo.weekly > 0) return "每周送 ${PointsCopy.number(promo.weekly)} 点，周日 24 点清零"
            if (promo.daily > 0) return "每天送 ${PointsCopy.number(promo.daily)} 点，当天有效"
            return ""
        }
        val weekly = p?.weekly?.takeIf { it > 0 } ?: p?.benefits?.free?.weeklyPoints?.takeIf { it > 0 }?.toDouble()
        if (weekly != null) return "每周送 ${PointsCopy.number(weekly)} 点，周日 24 点清零"
        val daily = p?.benefits?.free?.dailyPoints?.takeIf { it > 0 }?.toDouble() ?: p?.daily?.takeIf { it > 0 } ?: return ""
        return "每天送 ${PointsCopy.number(daily)} 点，当天有效"
    }

    fun footer(p: HuangerPoints?): String {
        val b = p?.benefits
        val plan = b?.plan(p.memberTier)
        val monthly = plan?.benefits?.monthlyPoints ?: b?.member?.monthlyPoints ?: 20000
        val gift = if (p?.weeklyMode == true) "每周赠送" else "每日赠送"
        if (p?.isMember == true) return "会员每月 $monthly 点，当期用完再用${gift}和其他点数。抢先内测和会员群由运营联系你。"
        if (b?.plans.isNullOrEmpty()) return "高级会员 99.9 元/月，每月 $monthly 点。目前由闲晃运营开通，请联系客服。"
        return "开通会员后每月有会员点数，并享有上面的权益。"
    }

    /** 一档的说明:「每月 2,000 点 · 同时跑 2 个任务」。 */
    fun planLine(plan: MemberPlan): String =
        "每月 ${PointsCopy.number(plan.benefits.monthlyPoints.toDouble())} 点 · 同时跑 ${plan.benefits.parallelTasks} 个任务"

    /** 按当前档位:开通 / 续费 / 升级 / 预订(低档,当前结束后生效)。 */
    fun action(p: HuangerPoints?, plan: MemberPlan): String {
        if (p?.isMember != true) return "开通"
        val cur = p.benefits?.plan(p.memberTier) ?: return "开通"
        return when {
            plan.rank == cur.rank -> "续费"
            plan.rank > cur.rank -> "升级"
            else -> "预订"
        }
    }

    /**
     * 收银台说明。[quote] 是后端预览(/me/membership/quote):续费、预订时用它的起止写明「有效期至」「几号起生效」;
     * 没取到(老后端、网络)或后端判的操作和这里不一样时不写日期。
     */
    fun confirm(p: HuangerPoints?, plan: MemberPlan, quote: MemberQuote? = null): String {
        val head = "${SignupPromoGate.yuan(plan.priceYuan)} 元，30 天，每月 ${PointsCopy.number(plan.benefits.monthlyPoints.toDouble())} 点。"
        val action = action(p, plan)
        val q = periodOf(quote, plan, action)
        val tail = when (action) {
            "续费" -> if (q != null) "接在当前会员之后顺延 30 天，续费后有效期至 ${q.second}。" else "接在当前会员之后顺延 30 天。"
            "升级" -> "付款后立即升级，原套餐剩余天数折算抵扣，剩余部分作废。"
            "预订" -> if (q != null) "比当前档位低，${q.first} 起生效，至 ${q.second}；会员点数到时候再到账。"
                else "比当前档位低，会在当前会员结束后生效。"
            else -> "付款后立即生效。"
        }
        return "$head$tail\n到账以服务器确认为准。"
    }

    /** 付款成功后的标题:预订(低档排在后面)写「已预订」,其余「已开通」。 */
    fun doneTitle(action: String, name: String): String = if (action == "预订") "${name}已预订" else "${name}已开通"

    /** 付款成功后的说明:预订写几号起生效(点数那时才到账),其余照旧。 */
    fun doneLine(p: HuangerPoints?, plan: MemberPlan, quote: MemberQuote? = null): String {
        val action = action(p, plan)
        if (action != "预订") return "会员权益和点数已到账，可以在本页查看有效期。"
        val q = periodOf(quote, plan, action)
        return if (q != null) "${q.first} 起生效，至 ${q.second}；会员点数到时候到账，可以在本页查看。"
        else "会在当前会员结束后生效，会员点数到时候到账，可以在本页查看。"
    }

    /** 预览里新一期的起止(北京日期,止日是最后能用的那天);和 [action] 对不上或没给起止为 null。 */
    private fun periodOf(quote: MemberQuote?, plan: MemberPlan, action: String): Pair<String, String>? {
        val q = quote ?: return null
        val same = when (action) { "续费" -> q.action == "renew"; "预订" -> q.action == "downgrade"; else -> false }
        if (!same || q.tier != plan.tier || q.startsAt <= 0 || q.endsAt <= q.startsAt) return null
        return bjDay(q.startsAt) to bjDay(q.endsAt - 1)
    }

    /** 北京日期「2027-12-03」(与后端 memberEndDay 同口径)。 */
    fun bjDay(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply { timeZone = java.util.TimeZone.getTimeZone("Asia/Shanghai") }.format(Date(ms))

    /** 收银台默认选中的支付方式:后端说通了的里面第一个能用的(没装微信时跳过微信);都不能用为 null。 */
    fun defaultChannel(channels: List<PayChannel>, wechatInstalled: Boolean): PayChannel? =
        channels.firstOrNull { it != PayChannel.Wechat || wechatInstalled }

    /** 付款按钮(会员):见 [PaySheetCopy.payButton]。 */
    fun payButton(channel: PayChannel?, plan: MemberPlan, paying: Boolean, available: List<PayChannel> = PayChannel.entries): String =
        PaySheetCopy.payButton(channel, plan.priceYuan, paying, available)
}

/**
 * 按后端「权益」配置列出会员与普通用户不同的项:(会员这一项, 普通用户的说明);两档一样的项不列。
 * 普通用户也有的开关项说明写「普通用户也有」。没有 benefits 时用内置 [MEMBER_PERKS]。
 */
internal fun perkRows(b: HuangerBenefits?, current: MemberPlan? = null): List<Pair<String, String?>> {
    b ?: return MEMBER_PERKS
    // 是会员时列自己这一档的;不是会员时列最高档(畅享)的,让人知道会员能有什么
    val m = current?.benefits ?: b.member
    val f = b.free
    fun flag(on: Boolean, freeOn: Boolean, title: String, freeOff: String?) =
        if (!on) null else title to (if (freeOn) "普通用户也有" else freeOff)
    return listOfNotNull(
        ("最多同时启动 ${m.parallelTasks} 块「后台屏」跑任务" to "普通用户 ${f.parallelTasks} 块")
            .takeIf { m.parallelTasks != f.parallelTasks },
        ("同时 ${m.onlineDevices} 台手机登录在线" to
            "普通用户 ${f.onlineDevices} 台，新手机登录会让${if (f.onlineDevices == 1) "旧的" else "最久没用的"}下线")
            .takeIf { m.onlineDevices != f.onlineDevices },
        flag(m.cloudBackup, f.cloudBackup, "记忆和技能自动云端备份", "普通用户只存在本机"),
        flag(m.conversationSync, f.conversationSync, "30 天内对话云端同步，换手机也能接着看", "普通用户只存在本机"),
        flag(m.earlyAccess, f.earlyAccess, "抢先体验内测功能", null),
        flag(m.memberGroup, f.memberGroup, "会员群", null),
    )
}

private fun copy(context: android.content.Context, text: String) {
    val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
    cm.setPrimaryClip(android.content.ClipData.newPlainText("闲晃邀请码", text))
}

/** 这台设备有没有在审核中的解绑申请。 */
private fun pending(requests: List<AccountRequest>, dev: BoundDevice) =
    requests.any { it.kind == "unbind" && it.status == "pending" && it.did == dev.did }

@Composable
private fun DeviceRow(dev: BoundDevice, first: Boolean, pending: Boolean, onUnbind: () -> Unit) {
    val sub = "最近使用 " + accountDay(dev.lastAt)
    ListRow(HuangerIcons.Phone, dev.device.ifEmpty { "未知设备" }, sub, first = first,
        onClick = if (dev.current || pending) null else onUnbind) {
        when {
            dev.current -> RowValue("本机", ValueTone.Ok)
            pending -> RowValue("解绑审核中", ValueTone.Warn)
            else -> RowValue("申请解绑", ValueTone.Link)
        }
    }
}

@Composable
private fun RequestRow(r: AccountRequest, first: Boolean) {
    val kind = when (r.kind) { "unbind" -> "解绑设备"; "limits" -> "放宽限额"; "appeal" -> "账号申诉"; else -> r.kind }
    val (label, tone) = when (r.status) {
        "approved" -> "已通过" to ValueTone.Ok
        "rejected" -> "未通过" to ValueTone.Bad
        else -> "审核中" to ValueTone.Warn
    }
    ListRow(null, kind, accountDay(r.createdAt) + (r.content.takeIf { it.isNotBlank() }?.let { " · " + it.take(40) } ?: ""), first = first,
        detail = r.note?.takeIf { it.isNotBlank() }?.let { "运营回复：$it" }) { RowValue(label, tone) }
}

private fun accountDay(ms: Long): String = if (ms <= 0) "—" else SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(ms))
