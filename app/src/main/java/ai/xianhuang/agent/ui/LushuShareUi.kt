package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.PioneerLevel
import ai.xianhuang.agent.core.lushu.PreviewStep
import ai.xianhuang.agent.lushu.LushuShareFlow
import ai.xianhuang.agent.lushu.ShareEvent
import ai.xianhuang.agent.lushu.ShareSheet
import ai.xianhuang.agent.lushu.ShareState
import ai.xianhuang.agent.lushu.ShareTarget
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.ButtonSize
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import ai.xianhuang.agent.ui.components.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.launch
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

private val OfferShape = RoundedCornerShape(14.dp)

/** 一轮下面路书分享入口显示成什么。 */
sealed interface ShareRowView {
    /**
     * 还没处理:问要不要分享。0.7.2 起不写返点、贡献值(决定 8),只说计开路人积分。
     * [recorded]:这一轮录了路书(不受每天问几次的限制:是用户自己要录的)。
     */
    data class Offer(val recorded: Boolean = false) : ShareRowView
    /**
     * 上传过了。[status] 是服务器给的状态(pending 待分享 / shared 已分享)。0.6.19 以前的记录没有 [status],照旧算已分享。
     * 没生成路书、服务器只存了档(没有分享号)的不出这一行([of] 返回 null):0.7.3.4 以前写「已记录」,用户看不懂,也没有能做的事。
     */
    data class Shared(val rebate: Double?, val shareId: String, val match: String? = null, val auto: Boolean = false,
        val status: String? = null) : ShareRowView
    data object Withdrawn : ShareRowView
    /** 收尾时这一轮走了自动发布([ShareState.AUTO]),还没分享成:写「已开启自动分享 · 这本路书：待分享」,不出「去分享」。 */
    data object AutoPending : ShareRowView
    /**
     * 同意过分享的账号(自动发布开着)有一条没发出去、现在又不该主动问(当天问满了,或连着「不了」后在歇):
     * 不出那张问句卡,只留一行状态带「去分享」,点了照常看预览、本人确认才发。不占每天问几轮的名额(0.7.3.11)。
     */
    data object Quiet : ShareRowView
    /** 直达工具一步办成的:不给入口,只说「这件事晃儿一步就能办，不用路书」。 */
    data object OneStep : ShareRowView
    /** 办成了但这条路线不分享:入口的位置说一句为什么([ai.xianhuang.agent.core.lushu.ShareBlock.sentence])。 */
    data class Blocked(val text: String) : ShareRowView

    companion object {
        /**
         * [ex] 下面显示什么:没路线、没办成、在跑的不显示;用户关过的不再显示;还没处理的由 [mayAsk] 决定
         * (每天次数、连续「不了」后歇一阵、设置里关了)。[agreed]:这个账号同意过分享(自动发布开着、没在设置里关掉路书分享),
         * 不该问的时候也留一个不打扰的入口([Quiet])。
         */
        /** 这一轮录成了草稿(recorded-),而且已经结束(不在跑、不在等用户)。 */
        fun recordedDraft(ex: Exchange) = ex.share?.routeId?.let(ai.xianhuang.agent.core.lushu.RecordedLushu::isRecorded) == true &&
            (ex.status is ExchangeStatus.Failed || ex.status is ExchangeStatus.Cancelled)

        fun of(ex: Exchange, agreed: Boolean = false, mayAsk: (String) -> Boolean): ShareRowView? {
            val s = ex.share ?: return null
            val runId = ex.runId ?: return null
            // 录制的草稿不看这一轮怎么收尾:录完后晃儿多问一句、被说成「没有完成」,草稿照样在这里分享(回归第 28 条)
            if (ex.status !is ExchangeStatus.Done && !recordedDraft(ex)) return null
            // 0.6.9 记下的「只能按位置点,不分享」:0.7.0 起这类路线照常分享,不再说「不分享」(那时没留路线,也给不了入口)
            if (s.block == ai.xianhuang.agent.core.lushu.ShareBlock.BlindTaps) return null
            // 0.7.2.7–0.7.3.8 记下的「步骤太少，暂不能发布成路书」(too_short):0.7.3.9 起不设步数门槛,不再这么说;
            // 那时没在这一轮留路线,要分享去「我的路书 › 待分享」(从运行记录现记)。新记录不会在这里记它
            if (s.block == ai.xianhuang.agent.core.lushu.ShareBlock.NoUiStep) return null
            s.block?.let { return Blocked(it.sentence(s.blockApp)) }
            val routeId = s.routeId ?: return if (s.oneStep) OneStep else null
            // 本机拒绝过(记在这一轮上):0.6.19.0 起这是「已生成」,用户看不到,不给入口也不说原因
            if (s.state == null && s.reject != null) return null
            return when (s.state) {
                ShareState.SHARED -> s.shareId?.let { Shared(s.rebate, it, s.match, s.auto, s.lifecycle) }
                ShareState.WITHDRAWN -> Withdrawn
                ShareState.AUTO -> AutoPending
                ShareState.DISMISSED -> null
                // 没记成 AUTO 的(自动分享开着也一样):收尾时没走自动发布——没同意 lushu-v5、旧授权又没覆盖(LushuAutoScope),
                // 自动提交没成退回来的,或这一轮办完才开的自动分享。照常给「去分享」,本人看过预览、点了才发(0.7.3.9 回归 L1)
                else -> if (ai.xianhuang.agent.core.lushu.RecordedLushu.isRecorded(routeId)) Offer(recorded = true)
                    else if (mayAsk(runId)) Offer() else if (agreed) Quiet else null
            }
        }
    }
}

/** 结果卡片下的「分享成路书」入口(见 [ShareRowView])。 */
internal fun LazyListScope.routeShareRow(index: Int, ex: Exchange, conversationId: String?, host: LushuShareHost?) {
    host ?: return
    val runId = ex.runId ?: return
    val conv = conversationId ?: return
    val share = ex.share ?: return
    if (ex.status !is ExchangeStatus.Done && !ShareRowView.recordedDraft(ex)) return
    item("rb$index") {
        // 同一轮只在第一次显示时算一次「问过」,滚动、重组不重算
        // 自动发布开着、路书分享没被关掉:同意过分享的账号,问满了也留入口(开关一变就重算)
        val autoOn = host.autoShare?.flow?.collectAsState()?.value == true
        val view = remember(runId, share.state, autoOn) { ShareRowView.of(ex, agreed = autoOn && !host.optedOut(), mayAsk = host.mayAsk) }
        val onShare = { host.flow.open(ShareTarget(conv, runId, share.routeId, ai.xianhuang.agent.core.lushu.ShareGoal.of(ex.goal, ex.interactions))) }
        when (view) {
            null -> Unit
            is ShareRowView.Offer -> ShareOfferLine(recorded = view.recorded,
                // 原话并上追问里用户答的话:和记底稿时同一句(ShareGoal),草稿才对得上模板
                onShare = onShare,
                onDismiss = { host.flow.dismiss(conv, runId) })
                .also { if (!view.recorded) host.autoShare?.let { AutoShareAskLine(it) } }
            is ShareRowView.Shared -> {
                SharedLine(view.rebate, onWithdraw = { host.flow.withdraw(conv, runId, view.shareId) },
                    match = view.match, auto = view.auto, status = view.status)
            }
            is ShareRowView.Blocked -> Text(view.text, Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 10.dp).testTag("rb-blocked"),
                style = HuangerType.Hint, color = HuangerTheme.colors.ink3)
            ShareRowView.OneStep -> Text(stringResource(R.string.rb_offer_one_step), Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 10.dp).testTag("rb-one-step"),
                style = HuangerType.Hint, color = HuangerTheme.colors.ink3)
            ShareRowView.Withdrawn -> WithdrawnShareLine(onShare)
            ShareRowView.Quiet -> QuietShareLine(onShare)
            ShareRowView.AutoPending -> Text(stringResource(R.string.rb_offer_auto_status, stringResource(R.string.rb_offer_status_pending)),
                Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 10.dp).testTag("rb-auto-status"),
                style = HuangerType.Hint, color = HuangerTheme.colors.ink3)
        }
        // 录制的路书:用户说过停下确认的地方时,多一个默认不勾的「把确认点存成我的技能」(和分享与否无关)
        val option = host.recordedSkill
        val routeId = share.routeId
        if (option != null && routeId != null && ai.xianhuang.agent.core.lushu.RecordedLushu.isRecorded(routeId) && option.offered(routeId)) {
            RecordedSkillLine(option, routeId)
        }
    }
}

/** 自动分享没开:结果下面提示开启(同我的路书页的按钮 + 确认,以服务端为准)。开了就不显示。 */
@Composable
private fun AutoShareAskLine(setting: ai.xianhuang.agent.lushu.AutoShareSetting) {
    val ctl = rememberAutoShareControl(setting)
    if (ctl.on) return
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 10.dp).testTag("rb-auto-ask"), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.rb_offer_auto_ask), Modifier.weight(1f), style = HuangerType.Hint, color = HuangerTheme.colors.ink3)
        HuangerButton(stringResource(R.string.rb_auto_share_enable), { ctl.toggle(true) }, Modifier.testTag("rb-auto-ask-enable"),
            kind = ButtonKind.Secondary, size = ButtonSize.Small)
    }
}

/** 不主动问时留的入口([ShareRowView.Quiet]):和自动发布那行同一句状态,多一个「去分享」。 */
@Composable
internal fun QuietShareLine(onShare: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 10.dp).testTag("rb-quiet"), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.rb_offer_auto_status, stringResource(R.string.rb_offer_status_pending)), Modifier.weight(1f),
            style = HuangerType.Hint, color = HuangerTheme.colors.ink3)
        HuangerButton(stringResource(R.string.rb_offer_go), onShare, Modifier.testTag("rb-quiet-go"), kind = ButtonKind.Secondary, size = ButtonSize.Small)
    }
}

/** 撤回不复活云记录;只有本人重新点击才从本机生成新预览,仍须确认提交。 */
@Composable
internal fun WithdrawnShareLine(onShare: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.rb_offer_withdrawn), Modifier.weight(1f), style = HuangerType.Hint, color = HuangerTheme.colors.ink3)
        HuangerButton(stringResource(R.string.rb_offer_reshare), onShare, Modifier.testTag("rb-reshare"), size = ButtonSize.Small)
    }
}

/** 「把确认点存成我的技能」:默认不勾;勾上起草一份待确认的个人技能,取消勾选撤回那份草稿。 */
@Composable
private fun RecordedSkillLine(option: ai.xianhuang.agent.lushu.RecordedSkillOption, routeId: String) {
    val c = HuangerTheme.colors
    var on by remember(routeId) { mutableStateOf(option.isSaved(routeId)) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val toggle = { want: Boolean ->
        scope.launch { on = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { option.set(routeId, want) } }
        Unit
    }
    Row(
        Modifier.fillMaxWidth().padding(bottom = 10.dp).clip(RoundedCornerShape(8.dp)).testTag("rec-save-skill")
            .clickable(role = Role.Checkbox) { toggle(!on) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.Checkbox(on, onCheckedChange = { toggle(it) })
        Column {
            Text(stringResource(R.string.rec_save_skill), style = HuangerType.Label, color = c.ink)
            Text(stringResource(if (on) R.string.rec_save_skill_done else R.string.rec_save_skill_note), style = HuangerType.Hint, color = c.ink3)
        }
    }
}

/** 对话页拿到的路书分享能力;不是 [ai.xianhuang.agent.HuangerApp] 的环境(预览、测试)里为 null。 */
class LushuShareHost(
    val flow: LushuShareFlow, val mayAsk: (String) -> Boolean,
    /** 录完路书后的「把确认点存成我的技能」;没有为 null。 */
    val recordedSkill: ai.xianhuang.agent.lushu.RecordedSkillOption? = null,
    /** 「路书自动分享」(以服务端为准);没开时结果下面提示开启,开着时写这本路书的分享状态。没有为 null。 */
    val autoShare: ai.xianhuang.agent.lushu.AutoShareSetting? = null,
    /** 用户在设置里关掉了路书分享(撤销授权):这时不留任何入口。 */
    val optedOut: () -> Boolean = { false },
)

@Composable
fun ShareOfferLine(onShare: () -> Unit, onDismiss: () -> Unit, recorded: Boolean = false) {
    val c = HuangerTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(bottom = 10.dp).testTag("rb-offer").clip(OfferShape).background(c.accentSoft, OfferShape)
            .border(1.dp, c.accent.copy(alpha = 0.2f), OfferShape).padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(HuangerIcons.Route, null, Modifier.size(18.dp), tint = c.accent)
        Column(Modifier.weight(1f)) {
            Text(stringResource(if (recorded) R.string.rec_offer_title else R.string.rb_offer_title), style = HuangerType.Label.copy(fontWeight = FontWeight.SemiBold), color = c.accent)
            Text(stringResource(R.string.rb_offer_no_points), Modifier.testTag(if (recorded) "rb-offer-recorded" else "rb-offer-growth"), style = HuangerType.Hint, color = c.ink2)
        }
        Text(stringResource(R.string.rb_offer_no), Modifier.testTag("rb-offer-no").clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onDismiss).padding(horizontal = 6.dp, vertical = 5.dp),
            style = HuangerType.Label, color = c.ink3)
        HuangerButton(stringResource(R.string.rb_offer_go), onShare, Modifier.testTag("rb-offer-go"), size = ButtonSize.Small)
    }
}

/**
 * 上传过的那一行:待分享写「已存进我的路书 · 待分享」;已分享的,自动分享写「已自动分享」,
 * 知道身份(开路人)时带上。能撤回就给撤回。
 */
@Composable
fun SharedLine(rebate: Double?, onWithdraw: (() -> Unit)?, match: String? = null, auto: Boolean = false, status: String? = null) {
    val c = HuangerTheme.colors
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 10.dp).testTag("rb-shared"), verticalAlignment = Alignment.CenterVertically) {
        Icon(HuangerIcons.Check, null, Modifier.size(14.dp), tint = c.ok)
        val head = when {
            status == ai.xianhuang.agent.account.ShareResult.STATUS_PENDING -> stringResource(R.string.rb_offer_shared_pending)
            else -> stringResource(if (auto) R.string.rb_offer_auto_shared else R.string.rb_offer_shared_plain)
        }
        // 0.7.2:不写返点(rebate 恒为 0,决定 8)
        val parts = listOfNotNull(head, LushuShareCopy.roleOfMatch(match).takeIf { status != ai.xianhuang.agent.account.ShareResult.STATUS_PENDING })
        Text(
            parts.joinToString(" · "),
            Modifier.weight(1f).padding(start = 6.dp), style = HuangerType.Hint, color = c.ink3,
        )
        if (onWithdraw != null) Text(stringResource(R.string.rb_offer_withdraw), Modifier.clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onWithdraw).padding(horizontal = 6.dp, vertical = 4.dp),
            style = HuangerType.Hint.copy(fontWeight = FontWeight.Medium), color = c.accent)
    }
}

/**
 * 分享的弹层(预览、授权说明、提交中、不能分享、失败)和分享完的提示(toast、徽章庆祝)。挂在对话页上。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LushuShareSheetHost(flow: LushuShareFlow, onSignIn: () -> Unit) {
    val sheet by flow.sheet.collectAsState()
    val context = LocalContext.current
    var celebrate by remember { mutableStateOf<PioneerLevel?>(null) }
    LaunchedEffect(flow) {
        flow.events.collect { e ->
            when (e) {
                is ShareEvent.Shared -> LushuShareCopy.done(e)?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
                is ShareEvent.LevelUp -> celebrate = e.level
                is ShareEvent.Withdrawn -> Toast.makeText(context, context.getString(R.string.rb_offer_withdrawn), Toast.LENGTH_SHORT).show()
                is ShareEvent.Error -> Toast.makeText(context, context.getString(R.string.rb_failed, e.message ?: context.getString(R.string.rb_failed_generic)), Toast.LENGTH_SHORT).show()
            }
        }
    }
    if (sheet != ShareSheet.Hidden) {
        ModalBottomSheet(
            onDismissRequest = flow::close,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = HuangerTheme.colors.surface,
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        ) {
            ShareSheetContent(sheet, onShare = flow::confirm, onSkip = flow::close,
                onSignIn = { flow.close(); onSignIn() }, onAutoShare = flow::setAutoShare,
                onOpenTerms = { openInBrowser(context, LUSHU_RULES_URL) })
        }
    }
    celebrate?.let { l -> LevelCelebration(l) { celebrate = null } }
}

/** 路书怎么处理的完整说明:隐私政策第六部分(官网)。 */
val LUSHU_RULES_URL: String get() = ai.xianhuang.agent.about.HuangerLinks.LUSHU_RULES

/** 弹层里的内容;单独拿出来好在预览和截图测试里直接画。 */
@Composable
fun ShareSheetContent(
    sheet: ShareSheet,
    onShare: () -> Unit,
    onSkip: () -> Unit,
    onSignIn: () -> Unit,
    onAutoShare: (Boolean) -> Unit = {},
    onOpenTerms: () -> Unit = {},
) {
    val c = HuangerTheme.colors
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 16.dp).testTag("rb-sheet")) {
        when (sheet) {
            ShareSheet.Hidden -> Unit
            ShareSheet.Preparing -> Row(Modifier.fillMaxWidth().padding(vertical = 32.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = c.accent)
                Text(stringResource(R.string.rb_preview_loading), Modifier.padding(start = 10.dp), style = HuangerType.Caption, color = c.ink3)
            }
            ShareSheet.NeedsSignIn -> {
                Text(stringResource(R.string.rb_sign_in_title), style = HuangerType.Title, color = c.ink)
                Text(stringResource(R.string.rb_sign_in_note), Modifier.padding(top = 6.dp, bottom = 16.dp), style = HuangerType.Caption, color = c.ink3)
                HuangerButton(stringResource(R.string.rb_sign_in), onSignIn, Modifier.fillMaxWidth().testTag("rb-sign-in"))
            }
            is ShareSheet.Rejected -> {
                Text(stringResource(R.string.rb_rejected_title), style = HuangerType.Title, color = c.ink)
                Text(sheet.reason, Modifier.padding(top = 8.dp).testTag("rb-reject-reason"), style = HuangerType.Body, color = c.ink2)
                Spacer(Modifier.height(16.dp))
                HuangerButton(stringResource(R.string.ok_got_it), onSkip, Modifier.fillMaxWidth(), kind = ButtonKind.Tonal)
            }
            is ShareSheet.Preview -> PreviewBody(sheet, null, busy = false, onShare, onSkip, onAutoShare, onOpenTerms)
            is ShareSheet.Submitting -> PreviewBody(sheet.preview, null, busy = true, onShare, onSkip, onAutoShare, onOpenTerms)
            is ShareSheet.Failed -> PreviewBody(sheet.preview, sheet.message ?: stringResource(R.string.rb_failed_generic), busy = false, onShare, onSkip, onAutoShare, onOpenTerms)
        }
    }
}

@Composable
private fun PreviewBody(p: ShareSheet.Preview, error: String?, busy: Boolean, onShare: () -> Unit, onSkip: () -> Unit, onAutoShare: (Boolean) -> Unit,
    onOpenTerms: () -> Unit = {}) {
    val c = HuangerTheme.colors
    // 顶部不显示标题(把手下面直接是「任务」);原文案留给读屏,作为这块浮层的 paneTitle
    val paneTitleText = stringResource(R.string.rb_preview_title)
    // 只有外面给了有限高度(浮层)时步骤区才按 weight 让位;放进可滚动的长页(截图测试)里时高度无界,
    // weight 会把它量成 0 高,这时照旧按最高 420dp 画
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
    val bounded = constraints.hasBoundedHeight
    Column(Modifier.fillMaxWidth().semantics { paneTitle = paneTitleText }.testTag("rb-preview")) {
        // 任务和步骤这块在浮层里让位:屏不够高时先缩它(里面自己滚),下面「不会分享」、贡献说明和决策卡(含「提交决定」)始终完整露出。
        // 以前固定最高 420dp 不让位,步骤多、下面说明多时决策卡的按钮行被浮层底边裁掉(0.6.18.3)
        // 0.7.2:预览画成一张路书卡(线框 ⑦):浅底圆角卡,顶上「办成」标签,下面一句话玩法和步骤
        Column(Modifier.padding(top = 4.dp).then(if (bounded) Modifier.weight(1f, fill = false) else Modifier).heightIn(max = 420.dp)
            .background(c.fill, RoundedCornerShape(14.dp)).padding(14.dp).verticalScroll(rememberScrollState()).testTag("rb-steps")) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 6.dp).testTag("rb-preview-card")) {
                Text(stringResource(R.string.rbc_achieved), Modifier.background(c.accentSoft, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
                    style = HuangerType.Hint, color = c.accent)
                Text(stringResource(R.string.rb_preview_task), style = HuangerType.Label, color = c.ink3)
            }
            Text(ai.xianhuang.agent.lushu.LushuShareFlow.slotted(p.task), Modifier.padding(top = 2.dp).testTag("rb-task"), style = HuangerType.BodyStrong, color = c.ink)
            if (ai.xianhuang.agent.lushu.LushuShareFlow.MASK_DATA in p.task || p.steps.any { ai.xianhuang.agent.lushu.LushuShareFlow.MASK_DATA in it.label }) {
                Text(stringResource(R.string.rb_preview_slot_note), Modifier.padding(top = 2.dp), style = HuangerType.Hint, color = c.ink3)
            }
            Text(stringResource(R.string.rb_preview_steps, p.steps.size), Modifier.padding(top = 14.dp, bottom = 4.dp), style = HuangerType.Label, color = c.ink3)
            val ctx = androidx.compose.ui.platform.LocalContext.current
            p.steps.forEachIndexed { i, s -> PreviewStepRow(i + 1, s.copy(label = AppNames.replacePackages(s.label) { ai.xianhuang.agent.confirm.ConfirmationNotifier.appLabel(ctx, it) })) }
            Text(stringResource(if (p.publishable) R.string.rb_preview_publishable else R.string.rb_preview_unpublishable),
                Modifier.padding(top = 10.dp), style = HuangerType.Hint, color = if (p.publishable) c.ok else c.ink3)
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp).background(c.fill, RoundedCornerShape(12.dp)).padding(12.dp).testTag("rb-not-shared"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(HuangerIcons.Shield, null, Modifier.size(16.dp), tint = c.ok)
            Column {
                Text(stringResource(R.string.rb_preview_not_shared_title), style = HuangerType.Label.copy(fontWeight = FontWeight.SemiBold), color = c.ink)
                Text(stringResource(R.string.rb_preview_not_shared), style = HuangerType.Hint, color = c.ink2)
            }
        }
        // 0.7.2:不写返点、贡献值(决定 8),只说计开路人积分;录制的出卡但不计分(契约 §11)
        if (!p.recorded) Text(stringResource(R.string.rb_preview_growth), Modifier.padding(top = 10.dp).testTag("rb-growth-note"),
            style = HuangerType.Hint, color = c.ink3)
        // 只记了点的位置(读不到按钮):照常分享,提示别人参考时可能点不准
        if (!p.recorded && p.blindOnly) Text(stringResource(R.string.rb_preview_blind_note), Modifier.padding(top = 6.dp).testTag("rb-blind-note"),
            style = HuangerType.Hint, color = c.ink3)
        // 路书怎么处理:隐私政策第六部分(0.7.1.2 起不再单独弹授权,完整说明放在预览里)
        Text(stringResource(R.string.rb_rules_full), Modifier.padding(top = 6.dp).clip(RoundedCornerShape(6.dp)).testTag("rb-rules-full")
            .clickable(role = Role.Button, onClick = onOpenTerms).padding(vertical = 4.dp),
            style = HuangerType.Caption.copy(fontWeight = FontWeight.Medium), color = c.accent)
        // A8:分享还是不分享是一次二选一,用「09 · 决策卡」(先选再「提交决定」);「以后自动分享」的勾选放在卡里
        // 以后自动分享:默认不勾;勾上后,之后办成且能分享的任务不再问,直接分享(设置里可以关)。录制的不给。
        // 已经开着的不再给勾选框(勾一次就够),只说一句已开启、要关去设置
        val shareLabel = stringResource(if (p.recorded) R.string.rb_recorded_share else R.string.rbc_preview_share_pioneer)
        val options = LushuShareChoice.options(shareLabel, stringResource(R.string.rb_preview_skip))
        val autoShare: (@Composable () -> Unit)? = when {
            p.recorded -> null
            p.autoShareOn -> ({ Text(stringResource(R.string.rb_auto_share_already), Modifier.testTag("rb-auto-share-on"), style = HuangerType.Hint, color = c.ink3) })
            else -> ({
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).testTag("rb-auto-share")
                        .clickable(enabled = !busy, role = Role.Checkbox) { onAutoShare(!p.autoShare) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.Checkbox(p.autoShare, onCheckedChange = if (busy) null else onAutoShare)
                    Column {
                        Text(stringResource(R.string.rbc_auto_publish), style = HuangerType.Label, color = c.ink)
                        Text(stringResource(R.string.rb_auto_share_note), style = HuangerType.Hint, color = c.ink3)
                    }
                }
            })
        }
        DecisionCard(listOf(DecisionItem(
            kind = DecisionCardCopy.kind(stringResource(R.string.decision_kind), stringResource(R.string.decision_choose)),
            question = stringResource(R.string.rb_share_question),
            options = options,
            onPick = { picked -> when (LushuShareChoice.share(options, picked)) { true -> onShare(); false -> onSkip(); null -> Unit } },
            onFree = {},
            freeForm = false,
            showNote = false,
            notice = error,
            extra = autoShare,
            busy = busy,
        )), Modifier.testTag("rb-decision"))
    }
    }
}

/** 路书分享那张决策卡的两个选项:「分享」在前、「不分享」在后。纯逻辑,单测见 LushuShareChoiceTest。 */
internal object LushuShareChoice {
    fun options(share: String, skip: String): List<String> = listOf(share, skip)
    /** 选的是分享为 true、不分享为 false;都不是为 null。 */
    fun share(options: List<String>, picked: String): Boolean? = when (picked.trim()) {
        options.getOrNull(0)?.trim() -> true
        options.getOrNull(1)?.trim() -> false
        else -> null
    }
}

@Composable
private fun PreviewStepRow(n: Int, s: PreviewStep) {
    val c = HuangerTheme.colors
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(20.dp).background(c.greySoft, CircleShape), contentAlignment = Alignment.Center) {
            Text("$n", style = HuangerType.Hint, color = c.ink2)
        }
        Column(Modifier.weight(1f)) {
            Text(ai.xianhuang.agent.lushu.LushuShareFlow.slotted(s.label), style = HuangerType.Body, color = c.ink)
            if (s.action.isNotBlank() && !s.label.startsWith(s.action)) Text(s.action, style = HuangerType.Hint, color = c.ink3)
        }
    }
}

/** 开路人勋章升级时的一次轻量庆祝。 */
@Composable
fun LevelCelebration(level: PioneerLevel, onDismiss: () -> Unit) {
    val c = HuangerTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Box(Modifier.size(48.dp).background(c.warnSoft, CircleShape), contentAlignment = Alignment.Center) {
            Icon(HuangerIcons.Star, null, Modifier.size(26.dp), tint = c.warn) } },
        title = { Text(stringResource(R.string.rb_level_up_title)) },
        text = {
            Column(Modifier.widthIn(max = 320.dp).testTag("rb-level-up")) {
                Text(stringResource(R.string.rb_level_up, LushuShareCopy.levelTitle(level)), style = HuangerType.Body, color = c.ink)
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.ok_got_it)) } },
    )
}
