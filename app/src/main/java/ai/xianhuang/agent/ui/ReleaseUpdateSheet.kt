package ai.xianhuang.agent.ui

import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.ui.components.XhLinearProgress
import ai.xianhuang.agent.R
import ai.xianhuang.agent.about.ApkDownloadState
import ai.xianhuang.agent.about.DownloadPhase
import ai.xianhuang.agent.about.HuangerLinks
import ai.xianhuang.agent.about.ReleaseNotes
import ai.xianhuang.agent.about.ReleaseSheet
import ai.xianhuang.agent.about.UpdateChecker
import ai.xianhuang.agent.realtime.ReleaseNotifier
import ai.xianhuang.agent.settings.HeadsUpStep
import ai.xianhuang.agent.settings.HeadsUpSwitch
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.ButtonSize
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.theme.HuangerSize
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import android.Manifest
import android.content.Intent
import android.provider.Settings
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import ai.xianhuang.agent.ui.components.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/**
 * 版本更新浮层(0.6.17):点新版本系统通知、点晃儿通知里「闲晃有新版本」、关于页「检查更新」都拉起它。
 * 挂在界面根上([ReleaseSheetHost]),看 [ReleaseSheet.offer]。
 *
 * 外观和收银台([MemberPaySheet])、操作面板([ai.xianhuang.agent.ui.components.ActionSheet])同一套:
 * 白底(深色下卡片底)、上圆角 20、左右 20 留白;标题用 [HuangerType.Title],下面一行 Caption 小字(当前版本 · 安装包大小);
 * 「更新内容」小标签 + 普通正文列表,多了可滚;底部标准主按钮「立即更新」+ 文字按钮「稍后」;
 * 下载中主按钮的位置换成 App 标准的细进度条和百分比。不用渐变、光晕和自造的按钮。
 * 强更([ReleaseSheet.Resolved.force]):只是没有「稍后」、多一行说明;下拉、点遮罩、返回键都关不掉(返回键把 App 退到后台)。
 * 没开通知时底部一行说明 +「去开启」,点了弹和安排悬浮通知同一个说明弹窗([AgendaHeadsUpDialog])。
 */
@Composable
internal fun ReleaseSheetHost(updates: UpdateChecker, upgradeRequired: Boolean = false) {
    val offer by ReleaseSheet.offer.collectAsState()
    val o = offer ?: return
    val state by updates.state.collectAsState()
    // 打开后马上查一次,等这一轮回来([UpdateState.manualRounds] 加一)才算查过
    var startRound by remember(o) { mutableIntStateOf(-1) }
    LaunchedEffect(o) {
        startRound = updates.state.value.manualRounds
        updates.checkInBackground()
    }
    val checked = startRound >= 0 && state.manualRounds > startRound
    val resolved = ReleaseSheet.resolve(o, state, checked, BuildConfig.VERSION_NAME, upgradeRequired)
    ReleaseUpdateSheet(resolved, BuildConfig.VERSION_NAME, onDismiss = ReleaseSheet::close)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReleaseUpdateSheet(
    r: ReleaseSheet.Resolved, current: String, onDismiss: () -> Unit,
    /** 截图 / 测试替身用:固定的下载状态与通知开关;正常为空。 */
    download: ApkDownload? = null, notificationsOff: Boolean? = null,
) {
    val c = HuangerTheme.colors
    val context = LocalContext.current
    val force = r.force
    BackHandler(enabled = force) { (context as? android.app.Activity)?.moveTaskToBack(true) }
    ModalBottomSheet(
        onDismissRequest = { if (!force) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { !force }),
        containerColor = c.surface,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        // 强更拖不走,不放拖动条
        dragHandle = if (force) null else ({ BottomSheetDefaults.DragHandle() }),
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()
            .padding(start = 20.dp, end = 20.dp, top = if (force) 24.dp else 0.dp, bottom = 20.dp).testTag("release-sheet")) {
            ReleaseSheetBody(r, current, onDismiss, onOpenUrl = { openInBrowser(context, it) }, download, notificationsOff)
        }
    }
}

/**
 * 浮层内容(不含窗口),截图与界面测试直接画它。
 * 标题和更新说明在上面一块里滚,按钮一块固定在底部:横屏时屏幕矮,说明再长按钮也不会被挤出屏幕
 * (0.7.2.1 魅族 21 横屏点不到「立即更新」,见 [ReleaseSheetLayout])。
 */
@Composable
internal fun ColumnScope.ReleaseSheetBody(
    r: ReleaseSheet.Resolved,
    current: String,
    onDismiss: () -> Unit,
    onOpenUrl: (String) -> Unit,
    download: ApkDownload? = null,
    notificationsOff: Boolean? = null,
) {
    val c = HuangerTheme.colors
    val context = LocalContext.current
    val action = r.action
    val release = (action as? ReleaseSheet.Action.Update)?.release
    val screenH = LocalConfiguration.current.screenHeightDp
    Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()).testTag("release-head")) {
    Text(stringResource(R.string.release_sheet_title, r.version), Modifier.testTag("release-title"), style = HuangerType.Title, color = c.ink)
    val sub = buildList {
        add(stringResource(R.string.release_sheet_current, current))
        release?.apkSize?.takeIf { it > 0 }?.let { add(stringResource(R.string.release_sheet_size, Formatter.formatShortFileSize(context, it))) }
    }.joinToString(" · ")
    Text(sub, Modifier.padding(top = 4.dp).testTag("release-subtitle"), style = HuangerType.Caption, color = c.ink3)
    if (r.force) {
        Text(stringResource(R.string.release_notify_force), Modifier.padding(top = 10.dp).testTag("release-force-note"),
            style = HuangerType.Caption, color = c.ink2)
    }
    ReleaseNotesList(r.notes, ReleaseSheetLayout.notesMaxHeightDp(screenH).dp)
    }
    val d = download ?: release?.takeIf { it.apkUrl != null }?.let { rememberApkDownload(it) }
    Spacer(Modifier.height(18.dp))
    when (action) {
        ReleaseSheet.Action.Checking ->
            SheetPrimaryButton(stringResource(R.string.release_sheet_checking), {}, enabled = false)
        ReleaseSheet.Action.UpToDate -> {
            Text(stringResource(R.string.release_sheet_up_to_date_body, r.version), Modifier.padding(bottom = 12.dp), style = HuangerType.Body, color = c.ink2)
            SheetPrimaryButton(stringResource(R.string.release_sheet_done), onDismiss)
        }
        ReleaseSheet.Action.Unavailable ->
            SheetPrimaryButton(stringResource(R.string.release_sheet_open_site), { onOpenUrl(HuangerLinks.RELEASES) })
        is ReleaseSheet.Action.Update -> if (d == null) {
            SheetPrimaryButton(stringResource(R.string.release_sheet_update_now), { onOpenUrl(action.release.pageUrl) })
        } else ReleaseDownloadActions(d)
    }
    if (!r.force && action != ReleaseSheet.Action.UpToDate) {
        HuangerButton(stringResource(R.string.release_sheet_later), onDismiss,
            Modifier.fillMaxWidth().padding(top = 8.dp).testTag("release-later"), kind = ButtonKind.Text)
    }
    ReleaseNotifyAsk(notificationsOff)
}

/**
 * 浮层的主按钮:按 02·Components「按钮 Button」类型=主要、尺寸=大(48 高、r8、16 Medium)画,
 * 浅色 #FFDDC8 底 + 白描边 + #714020 字,深色 #4B3329 底 + #795B49 描边 + #E5E5E5 字;不可点击整体 48% 透明。
 * 颜色取 [ai.xianhuang.agent.ui.xh.XhTokens],跟随深浅色。
 */
@Composable
private fun SheetPrimaryButton(text: String, onClick: () -> Unit, enabled: Boolean = true) {
    ai.xianhuang.agent.ui.xh.XhButton(
        text, onClick, Modifier.fillMaxWidth().testTag("release-primary"),
        size = ai.xianhuang.agent.ui.xh.XhButtonSize.Large, enabled = enabled,
    )
}

/** 更新内容:「更新内容」小标签 + 分组小标题 + 普通正文列表,多了在框里滚。没有说明时一句默认话。 */
@Composable
private fun ReleaseNotesList(notes: String, maxHeight: androidx.compose.ui.unit.Dp) {
    val c = HuangerTheme.colors
    val sections = remember(notes) { ReleaseNotes.parse(notes) }
    Text(stringResource(R.string.release_sheet_whats_new), Modifier.padding(top = 18.dp, bottom = 6.dp), style = HuangerType.Label, color = c.ink3)
    Column(
        Modifier.fillMaxWidth().heightIn(max = maxHeight).verticalScroll(rememberScrollState()).testTag("release-notes"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (sections.isEmpty()) Text(stringResource(R.string.release_sheet_no_notes), style = HuangerType.Body, color = c.ink2)
        sections.forEachIndexed { si, s ->
            s.title?.let { Text(it, Modifier.padding(top = if (si == 0) 0.dp else 10.dp), style = HuangerType.Label, color = c.ink2) }
            s.items.forEach { item ->
                Row {
                    Text("•", Modifier.widthIn(min = 14.dp), style = HuangerType.Body, color = c.ink3)
                    Text(item, Modifier.testTag("release-note-item"), style = HuangerType.Body, color = c.ink)
                }
            }
        }
    }
}

/**
 * 下载 / 安装:没在下载时是标准主按钮(立即更新 / 立即安装 / 重新下载);下载中主按钮的位置换成
 * App 标准细进度条([XhLinearProgress])和百分比。
 */
@Composable
private fun ReleaseDownloadActions(d: ApkDownload) {
    val c = HuangerTheme.colors
    val s: ApkDownloadState = d.state
    val downloading = s.phase == DownloadPhase.Downloading
    val active = downloading || s.phase == DownloadPhase.Paused
    // 暂停不再显示进度条:系统下载器有时卡在暂停不自动恢复,换成「重新下载」主按钮让用户手动续上
    if (downloading) {
        Column(Modifier.fillMaxWidth().height(HuangerSize.Button).testTag("release-progress"), verticalArrangement = Arrangement.Center) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.release_sheet_downloading), Modifier.weight(1f), style = HuangerType.Caption, color = c.ink2)
                s.percent?.let { Text("${it.coerceIn(0, 100)}%", style = HuangerType.Label, color = c.ink) }
            }
            val bar = Modifier.fillMaxWidth().padding(top = 8.dp).height(6.dp).clip(CircleShape)
            val p = s.percent
            XhLinearProgress(p?.let { { it.coerceIn(0, 100) / 100f } }, bar)
        }
    } else {
        val text = when {
            d.busy -> stringResource(R.string.about_update_working)
            s.phase == DownloadPhase.Ready -> stringResource(R.string.release_sheet_install_now)
            s.phase == DownloadPhase.Paused || s.phase == DownloadPhase.Failed -> stringResource(R.string.release_sheet_retry)
            else -> stringResource(R.string.release_sheet_update_now)
        }
        SheetPrimaryButton(text, if (s.phase == DownloadPhase.Ready) d.install else d.download, enabled = !d.busy)
    }
    if (active || s.phase == DownloadPhase.Ready) {
        HuangerButton(stringResource(R.string.about_update_cancel), d.cancel,
            Modifier.fillMaxWidth().padding(top = 8.dp).testTag("release-cancel"), kind = ButtonKind.Text, enabled = !d.busy)
    }
    val err = d.error ?: if (s.phase == DownloadPhase.Failed) R.string.about_update_error else null
    err?.let { Text(stringResource(it), Modifier.padding(top = 8.dp), style = HuangerType.Caption, color = c.bad) }
}

/**
 * 没开通知(或版本频道不会弹出)时底部一行说明 +「去开启」;点了弹和安排悬浮通知同一个说明弹窗
 * ([AgendaHeadsUpDialog],同一套步骤 [ai.xianhuang.agent.settings.AgendaHeadsUpRule.step]),文案换成新版本提醒。
 * [forced] 只给截图 / 测试用:true 按「还没给通知权限」画,false 不画;为空时读系统真实状态。
 */
@Composable
private fun ReleaseNotifyAsk(forced: Boolean?) {
    val context = LocalContext.current
    val c = HuangerTheme.colors
    val notifier = remember { ReleaseNotifier(context) }
    var tick by remember { mutableIntStateOf(0) }
    var asking by remember { mutableStateOf(false) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { tick++; onPauseOrDispose {} }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val step = when (forced) {
        true -> HeadsUpStep.RequestPermission
        false -> null
        null -> remember(tick) { runCatching { notifier.headsUpStep() }.getOrNull() }
    } ?: return
    Row(Modifier.fillMaxWidth().padding(top = 12.dp).testTag("release-notify-ask"), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.release_sheet_notify_off), Modifier.weight(1f), style = HuangerType.Hint, color = c.ink3)
        HuangerButton(stringResource(R.string.agenda_headsup_go), { asking = true },
            Modifier.widthIn(min = 56.dp).testTag("release-notify-go"), kind = ButtonKind.Text, size = ButtonSize.Small)
    }
    if (asking) {
        AgendaHeadsUpDialog(
            step, HeadsUpSwitch.Other,
            onGo = {
                asking = false
                // 跳过去高亮要点的那一项(见 SettingsSpots);版本提醒频道的级别现读
                val appName = context.applicationInfo.loadLabel(context.packageManager).toString()
                val importance = runCatching {
                    context.getSystemService(android.app.NotificationManager::class.java)?.getNotificationChannel(notifier.channelId())?.importance
                }.getOrNull()
                fun open(i: Intent, s: ai.xianhuang.agent.settings.SettingsSpot?) = ai.xianhuang.agent.settings.SettingsJumper.open(context, i, s)
                val app = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                val spot = ai.xianhuang.agent.settings.SettingsSpots.headsUp(step, ai.xianhuang.agent.settings.AgendaHeadsUp.switch, importance, appName)
                when (step) {
                    HeadsUpStep.RequestPermission -> permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    HeadsUpStep.OpenChannel -> {
                        val ch = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).putExtra(Settings.EXTRA_CHANNEL_ID, notifier.channelId())
                        // 频道里的弹出开关受应用级总开关管的机型(小米)先去应用通知页(见 SettingsSpots.channelRoute)
                        val name = runCatching {
                            context.getSystemService(android.app.NotificationManager::class.java)?.getNotificationChannel(notifier.channelId())?.name?.toString()
                        }.getOrNull().orEmpty()
                        val route = ai.xianhuang.agent.settings.SettingsSpots.channelRoute(ai.xianhuang.agent.settings.AgendaHeadsUp.switch, importance, name,
                            gateSeen = ai.xianhuang.agent.settings.AgendaHeadsUp.gateSeen(context))
                        if (!(route.viaAppPage && open(app, route.spot)) && !open(ch, spot))
                            open(app, ai.xianhuang.agent.settings.SettingsSpots.appNotifications(appName))
                    }
                    HeadsUpStep.OpenAppNotifications, HeadsUpStep.OpenBrandSwitch -> open(app, spot)
                    // 版本提醒不靠闹钟,headsUpStep() 不会给这一步
                    HeadsUpStep.OpenExactAlarm -> Unit
                }
            },
            onLater = { asking = false },
            title = stringResource(R.string.release_headsup_title),
            body = stringResource(R.string.release_headsup_body),
            channel = stringResource(R.string.release_channel),
        )
    }
}

/** 版本浮层的尺寸:说明框的最大高度跟着屏幕高度走,给标题、按钮和系统栏留出位置。 */
internal object ReleaseSheetLayout {
    /** 竖屏时说明框最多这么高(原来固定的值)。 */
    const val NOTES_MAX_DP = 300
    /** 说明框最少这么高,至少看得到两三行。 */
    const val NOTES_MIN_DP = 72
    /** 标题、副标题、主按钮、「稍后」、通知一行、拖动条和上下留白合起来大约这么高。 */
    const val CHROME_DP = 300

    fun notesMaxHeightDp(screenHeightDp: Int): Int =
        (screenHeightDp - CHROME_DP).coerceIn(NOTES_MIN_DP, NOTES_MAX_DP)
}
