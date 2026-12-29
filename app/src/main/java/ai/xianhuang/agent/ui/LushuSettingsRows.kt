package ai.xianhuang.agent.ui

import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.ui.components.FooterNote
import ai.xianhuang.agent.ui.components.HuangerSwitch
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.PageScaffold
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.style.TextDecoration
import kotlinx.coroutines.launch

/**
 * 设置 › 常用 › 路书分享里的三行,各是各的开关,和「云端同步对话」也互不依赖:
 * - 「路书分享」:默认开(0.7.1.2 起路书规则随用户协议、隐私政策同意,不再单独授权);关 = 不生成、不上传、
 *   不自动分享,结果下面也不再问;已分享的不动,到「我的路书」里撤回。
 * - 「自动发布路书」(0.7.2 由「路书自动分享」改名):按账号存在服务端(0.6.19.0),这里直接可开可关;开前确认,关时如果有大赛报名要确认作废本届报名和积分。
 * - 「发布时显示我的昵称」(0.7.2,`/lushu/settings` 的 showNick,打码显示)。
 * 付款保护不在这里(决定 13):花钱的步骤统一按安全中心的设置执行。
 * - 「参考晃友的路书」:默认开;关掉后做任务时不取共享路书,本机自己办成过的路线照旧参考。
 * 下面的说明(`rb_settings_note`,末尾「了解更多」开隐私政策第六部分)写当前授权版本(0.7.3.9 起 lushu-v5)那几句,和开启确认框一致:
 * 确认打开「自动发布路书」即记当前版本、不再弹重新同意窗(`LushuReconsent.enabledAutoShare`,在 AutoShareControl 里)。
 */
@Composable
internal fun LushuSettingsRows() {
    val app = LocalContext.current.applicationContext as HuangerApp
    val rb = app.lushuUi
    val user by app.account.user.collectAsState()
    val granted by rb.consent.granted.collectAsState()
    var confirmOff by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // 开着 = 已登录且本人没关过(默认开)
    val on = user != null && granted
    ListRow(HuangerIcons.Route, stringResource(R.string.rb_settings_title),
        stringResource(if (on) R.string.rb_settings_on else R.string.rb_settings_off), first = true,
        onClick = if (user == null) null else ({ if (on) confirmOff = true else rb.consent.grant() })) {
        HuangerSwitch(on, if (user == null) null else ({ v -> if (!v) confirmOff = true else rb.consent.grant() }))
    }
    // 以服务端为准(0.6.19.0):打开这一页就和服务端对一次;直接可开可关,开要确认,关时有大赛报名要确认作废
    LaunchedEffect(user?.accountId) { if (user != null) runCatching { rb.prefs.autoShare.reconcile() } }
    // 打开自动发布时确认框和下面的说明写着当前授权版本(lushu-v5)那几句,点「开启」即记它(见 AutoShareControl)
    val auto = rememberAutoShareControl(rb.prefs.autoShare)
    val autoOn = user != null && auto.on
    ListRow(null, stringResource(R.string.rbc_auto_publish),
        stringResource(if (autoOn) R.string.rb_auto_share_on else R.string.rb_auto_share_off),
        onClick = if (user == null) null else ({ auto.toggle(!autoOn) })) {
        HuangerSwitch(autoOn, if (user == null || auto.busy) null else ({ v -> auto.toggle(v) }))
    }
    // 发布时显示昵称:以服务端为准,取不到时按默认开、不可点
    var showNick by remember { mutableStateOf<Boolean?>(null) }
    val cards = remember { ai.xianhuang.agent.account.cardui.LushuCardClient(app.account) }
    LaunchedEffect(user?.accountId) { showNick = if (user == null) null else runCatching { cards.showNick() }.getOrNull() }
    val nick = showNick
    ListRow(null, stringResource(R.string.rbc_show_nick), stringResource(R.string.rbc_show_nick_note),
        onClick = if (user == null || nick == null) null else ({ scope.launch { showNick = runCatching { cards.putShowNick(!nick) }.getOrDefault(nick) } })) {
        HuangerSwitch(nick ?: true, if (user == null || nick == null) null else ({ v -> scope.launch { showNick = runCatching { cards.putShowNick(v) }.getOrDefault(nick) } }))
    }
    val reference by rb.prefs.referenceShared.collectAsState()
    ListRow(null, stringResource(R.string.rb_reference_title),
        stringResource(if (reference) R.string.rb_reference_on else R.string.rb_reference_off),
        onClick = { rb.prefs.setReferenceShared(!reference) }) {
        HuangerSwitch(reference, { v -> rb.prefs.setReferenceShared(v) })
    }
    val links = TextLinkStyles(SpanStyle(color = HuangerTheme.colors.accent, textDecoration = TextDecoration.Underline))
    val context = LocalContext.current
    FooterNote(reconsentBody(stringResource(R.string.rb_settings_note), stringResource(R.string.rb_reconsent_more), links) {
        openInBrowser(context, ai.xianhuang.agent.about.HuangerLinks.LUSHU_RULES)
    }, Modifier.testTag("rb-settings-note"))
    if (confirmOff) AlertDialog(
        onDismissRequest = { confirmOff = false },
        title = { Text(stringResource(R.string.rb_settings_off_title)) },
        text = { Text(stringResource(R.string.rb_settings_off_text)) },
        confirmButton = { TextButton({
            confirmOff = false
            // 关掉路书分享后自动分享也一并关掉(有大赛报名时服务端会要确认作废)
            if (autoOn) auto.toggle(false)
            scope.launch { runCatching { rb.consent.revoke(withdrawShared = false) } }
        }) { Text(stringResource(R.string.rb_settings_off_confirm)) } },
        dismissButton = { TextButton({ confirmOff = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * 设置 › 常用 › 路书分享:各开关独立;「全部撤回」仅撤回当前账号云端贡献。
 * 不删除本机路书,不改变分享授权或开关。
 */
@Composable
internal fun LushuSharingScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as HuangerApp
    val rb = app.lushuUi
    val user by app.account.user.collectAsState()
    val scope = rememberCoroutineScope()
    var confirmAll by remember { mutableStateOf(false) }
    PageScaffold(stringResource(R.string.rb_settings_title), onBack) {
        GroupCard { LushuSettingsRows() }
        if (user != null) GroupCard(Modifier.testTag("rb-withdraw-all")) {
            ListRow(null, stringResource(R.string.rb_withdraw_all), first = true, titleColor = HuangerTheme.colors.bad, onClick = { confirmAll = true })
        }
    }
    if (confirmAll) AlertDialog(
        onDismissRequest = { confirmAll = false },
        title = { Text(stringResource(R.string.rb_withdraw_all_title)) },
        text = { Text(stringResource(R.string.rb_withdraw_all_text)) },
        confirmButton = { TextButton({
            confirmAll = false
            scope.launch {
                try {
                    val n = rb.backend.withdraw("*")
                    android.widget.Toast.makeText(context, context.getString(R.string.rb_withdrawn_n, n), android.widget.Toast.LENGTH_SHORT).show()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Keep the action available for retry; do not report partial failure as success.
                    android.widget.Toast.makeText(context, context.getString(R.string.rb_withdraw_failed), android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }) { Text(stringResource(R.string.rb_withdraw_all_confirm), color = HuangerTheme.colors.bad) } },
        dismissButton = { TextButton({ confirmAll = false }) { Text(stringResource(R.string.cancel)) } },
    )
}
