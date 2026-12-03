package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.MyRoutes
import ai.xianhuang.agent.account.MyShare
import ai.xianhuang.agent.account.PioneerLevel
import ai.xianhuang.agent.routebook.PendingShare
import ai.xianhuang.agent.routebook.Load
import ai.xianhuang.agent.routebook.MyRoutesViewModel
import ai.xianhuang.agent.ui.components.EmptyNote
import ai.xianhuang.agent.ui.components.FooterNote
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.GroupLabel
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.ButtonSize
import ai.xianhuang.agent.ui.components.HuangerCard
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.PageBackground
import ai.xianhuang.agent.ui.components.RowChevron
import ai.xianhuang.agent.ui.components.RowValue
import ai.xianhuang.agent.ui.components.StatusPill
import ai.xianhuang.agent.ui.components.PillTone
import ai.xianhuang.agent.ui.components.TopBar
import ai.xianhuang.agent.ui.components.ValueTone
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerSpace
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 「App · 几步 · 被用几次」;0.7.2 起不写返点(决定 8)。 */
internal fun itemDetailLine(s: MyShare, app: String): String =
    ai.xianhuang.agent.i18n.tr(R.string.rb_item_detail, app.ifEmpty { shareDay(s.at) }, s.steps, s.uses)

@Composable
private fun itemDetail(s: MyShare, app: String): String = stringResource(R.string.rb_item_detail, app.ifEmpty { shareDay(s.at) }, s.steps, s.uses)

/**
 * 我的路书里的一条。单击、长按都打开详情([onOpen]),撤回、分享只在详情里。
 * 0.6.14 前单击直接弹「撤回这本路书?」,容易误撤回(OPPO A3x 复测 43_rb_mine2)。
 */
@Composable
internal fun ShareRow(s: MyShare, first: Boolean, appLabel: (String) -> String, onOpen: (MyShare) -> Unit) {
    val app = AppNames.of(s.appName, s.packageName, appLabel).orEmpty()
    val detail = itemDetail(s, app)
    ListRow(
        null, ai.xianhuang.agent.routebook.RouteShareFlow.slotted(s.task).ifBlank { stringResource(R.string.rb_task_hidden) }, detail, first = first,
        // 我在这本路书里的角色(开路人 / 贡献人)· 我这条路径的步数 · 日期
        detail = listOfNotNull(
            RouteShareCopy.role(s.role) ?: if (s.isPioneer) stringResource(R.string.rb_pioneer_tag) else null,
            s.steps.takeIf { it > 0 }?.let { stringResource(R.string.rb_path_steps, it) },
            shareDay(s.at),
        ).joinToString(" · "),
        // 单击、长按、点状态标签(在这一行里)都只进详情;撤回、分享只在详情里
        onLongClick = { onOpen(s) },
        onClick = { onOpen(s) },
    ) {
        StatusPill(RouteShareCopy.status(s.status), toneOf(s))
    }
}

/**
 * 一条我的路书点按各做什么(纯逻辑,单测覆盖):单击、长按一律打开详情,不直接撤回;能撤回的才在详情里有撤回按钮;
 * 待分享的在详情里有「分享」(POST /me/routes/:id/share);已分享、有书号的能去广场看。
 */
internal data class ShareRowTaps(val tapOpensDetail: Boolean, val longPressWithdraws: Boolean, val detailWithdraws: Boolean, val detailOpensPlaza: Boolean,
    val detailShares: Boolean = false) {
    companion object {
        fun of(s: MyShare): ShareRowTaps =
            ShareRowTaps(true, false, MyRoutesViewModel.canWithdraw(s), s.shared && !s.bookId.isNullOrBlank(), detailShares = s.pending)
    }
}

/** 我的路书一条的详情:状态、App、步数、被用次数(拿到过返点才写点数)、日期;撤回放在这里(还要再确认一次),待分享的可以在这里分享。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MyShareDetailDialog(
    s: MyShare, appLabel: (String) -> String, onDismiss: () -> Unit, onWithdraw: (MyShare) -> Unit, onPlaza: ((MyShare) -> Unit)? = null,
    onShare: ((MyShare) -> Unit)? = null,
) {
    val taps = ShareRowTaps.of(s)
    val app = AppNames.of(s.appName, s.packageName, appLabel).orEmpty()
    ai.xianhuang.agent.ui.xh.XhPage {
    val t = ai.xianhuang.agent.ui.xh.XhTokens.current
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("rb-mine-detail"),
        shape = ai.xianhuang.agent.ui.xh.XhRadius.CardShape,
        containerColor = t.drawerCard,
        scrimColor = androidx.compose.ui.graphics.Color(0xFF232323).copy(alpha = 0.58f),
        titleContentColor = t.textPrimary,
        textContentColor = t.textPrimary,
        tonalElevation = 0.dp,
        title = { Text(ai.xianhuang.agent.routebook.RouteShareFlow.slotted(s.task).ifBlank { stringResource(R.string.rb_task_hidden) }, style = ai.xianhuang.agent.ui.xh.XhType.NavTitle) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusPill(RouteShareCopy.status(s.status), toneOf(s))
                Text(itemDetail(s, app), style = HuangerType.Body)
                Text(listOfNotNull(RouteShareCopy.role(s.role), shareDay(s.at)).joinToString(" · "), style = HuangerType.Hint, color = HuangerTheme.colors.ink3)
                if (taps.detailShares) Text(stringResource(R.string.rb_mine_pending_note), style = HuangerType.Hint, color = HuangerTheme.colors.ink3)
            }
        },
        confirmButton = {
            FlowRow(
                modifier = Modifier.fillMaxWidth().testTag("rb-mine-detail-actions"),
                horizontalArrangement = Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (taps.detailShares && onShare != null) HuangerButton(stringResource(R.string.rb_mine_detail_share),
                    { onDismiss(); onShare(s) }, Modifier.testTag("rb-mine-detail-share"), size = ButtonSize.Medium)
                if (taps.detailOpensPlaza && onPlaza != null) HuangerButton(stringResource(R.string.rb_mine_detail_plaza),
                    { onDismiss(); onPlaza(s) }, kind = ButtonKind.Secondary, size = ButtonSize.Medium)
                if (taps.detailWithdraws) ai.xianhuang.agent.ui.xh.XhButton(
                    stringResource(R.string.rb_mine_detail_withdraw), { onDismiss(); onWithdraw(s) },
                    Modifier.testTag("rb-mine-detail-withdraw"), kind = ai.xianhuang.agent.ui.xh.XhButtonKind.Secondary,
                    size = ai.xianhuang.agent.ui.xh.XhButtonSize.Medium, destructive = true)
                HuangerButton(
                    stringResource(R.string.rb_mine_detail_close), onDismiss,
                    Modifier.testTag("rb-mine-detail-close"),
                    kind = ButtonKind.Secondary, size = ButtonSize.Medium,
                )
            }
        },
    )
    }
}

private fun toneOf(s: MyShare) = when {
    s.shared -> PillTone.Ok
    s.pending -> PillTone.Accent
    else -> PillTone.Neutral
}

@Composable
internal fun SignInPrompt(text: String, onSignIn: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 40.dp).testTag("rb-sign-in-prompt"), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(HuangerIcons.Lock, null, Modifier.size(28.dp), tint = HuangerTheme.colors.ink3)
        Text(text, Modifier.padding(vertical = 12.dp), style = HuangerType.Body, color = HuangerTheme.colors.ink3, textAlign = TextAlign.Center)
        HuangerButton(stringResource(R.string.rb_sign_in), onSignIn, size = ButtonSize.Medium)
    }
}

internal fun shareDay(ms: Long): String = if (ms <= 0) "—" else SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(ms))
