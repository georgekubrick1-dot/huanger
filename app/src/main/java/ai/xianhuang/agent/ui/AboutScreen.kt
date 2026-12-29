package ai.xianhuang.agent.ui

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import ai.xianhuang.agent.ui.components.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.about.CheckStatus
import ai.xianhuang.agent.about.HuangerLinks
import ai.xianhuang.agent.about.ReleaseInfo
import ai.xianhuang.agent.about.UpdateState
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.components.PageScaffold
import ai.xianhuang.agent.ui.components.RowChevron
import ai.xianhuang.agent.ui.components.RowValue
import ai.xianhuang.agent.ui.components.ValueTone
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType

/** 关于页上点开的底部面板。 */
private enum class AboutSheet { Update, Feedback, Diagnostics }

/**
 * 关于 Huanger:顶上图标、版本(Beta 标记、构建编号);下面是检查更新(0.6.18 起不再显示更新记录)、
 * 反馈问题、官网与帮助、隐私政策与用户协议、开源许可;一段数据说明;最底下是运营主体。
 * 外部链接都交给 [onOpenUrl](系统浏览器);手动检查的结果到了([UpdateState.manualRounds] 变了)才提示。
 * [diagnostics] 写出诊断信息(反馈面板里「复制诊断信息」点开预览时在后台线程调)。
 */
@Composable
fun AboutScreen(
    versionName: String,
    build: String,
    beta: Boolean,
    update: UpdateState,
    issueUrl: String,
    onCheck: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onBack: () -> Unit,
    diagnostics: () -> String = { "" },
    /** 打开「帮助与支持」页(0.6.18);不给时仍开官网的帮助页。 */
    onOpenHelp: (() -> Unit)? = null,
    /** 打开「开源许可」页(LicensesScreen);0.7.0.3 恢复入口。 */
    onOpenLicense: () -> Unit = {},
) {
    val c = HuangerTheme.colors
    val context = LocalContext.current
    var sheet by rememberSaveable { mutableStateOf<AboutSheet?>(null) }
    // 点了「检查更新」后等这一轮结果:有新版直接弹出说明,没有就提示一句
    var waitingRound by remember { mutableIntStateOf(-1) }
    LaunchedEffect(update.manualRounds) {
        if (waitingRound >= 0 && update.manualRounds > waitingRound) {
            waitingRound = -1
            when {
                update.update != null && ai.xianhuang.agent.BuildConfig.STORE ->
                    Toast.makeText(context, AboutCopy.availableFor(update), Toast.LENGTH_SHORT).show()
                update.update != null -> sheet = AboutSheet.Update
                update.status == CheckStatus.Failed ->
                    Toast.makeText(context, AboutCopy.OFFLINE_TOAST, Toast.LENGTH_SHORT).show()
                else -> Toast.makeText(context, AboutCopy.UP_TO_DATE_TOAST, Toast.LENGTH_SHORT).show()
            }
        }
    }
    PageScaffold(AboutCopy.TITLE, onBack) {
        Hero(versionName, build, beta)

        // 应用商店精简包:检查更新问 ?channel=store 的清单,有新版点「更新」只跳应用商店 / 官网(StoreUpdate),不在 App 里下载安装;
        // 没有源码仓库;加隐私政策、用户协议(见 docs/dev/store-build.md)
        if (ai.xianhuang.agent.BuildConfig.STORE) GroupCard {
            val v = AboutCopy.checkValue(update)
            ListRow(
                HuangerIcons.Refresh, AboutCopy.CHECK, if (update.hasUpdate) AboutCopy.CHECK_SUB_NEW else AboutCopy.CHECK_SUB, first = true,
                onClick = {
                    val r = update.update
                    if (r != null) ai.xianhuang.agent.about.StoreUpdate.open(context, r)
                    else if (update.status != CheckStatus.Checking) {
                        waitingRound = update.manualRounds
                        onCheck()
                    }
                },
            ) {
                TrailingValue(v)
                RowChevron()
            }
        } else GroupCard {
            val v = AboutCopy.checkValue(update)
            ListRow(
                HuangerIcons.Refresh, AboutCopy.CHECK, if (update.hasUpdate) AboutCopy.CHECK_SUB_NEW else AboutCopy.CHECK_SUB, first = true,
                onClick = {
                    if (update.hasUpdate) sheet = AboutSheet.Update
                    else if (update.status != CheckStatus.Checking) {
                        waitingRound = update.manualRounds
                        onCheck()
                    }
                },
            ) {
                TrailingValue(v)
                RowChevron()
            }
        }
        GroupCard {
            ListRow(HuangerIcons.Bug, AboutCopy.FEEDBACK, AboutCopy.FEEDBACK_SUB, first = true, onClick = { sheet = AboutSheet.Feedback }) { RowChevron() }
        }
        // 官网(xianhuang.fun):只在完整包;商店包不放(官网首页有 APK 直链,审核会判引导站外下载)
        if (!ai.xianhuang.agent.BuildConfig.STORE) GroupCard {
            ListRow(HuangerIcons.Code, AboutCopy.REPO, AboutCopy.REPO_SUB, first = true, onClick = { onOpenUrl(HuangerLinks.WEBSITE) }) { ExternalMark() }
        }
        // 帮助与支持:只在完整包(商店包没有帮助页)
        if (!ai.xianhuang.agent.BuildConfig.STORE) GroupCard {
            ListRow(HuangerIcons.Book, AboutCopy.GUIDE, AboutCopy.GUIDE_SUB, first = true, onClick = { onOpenHelp?.invoke() ?: onOpenUrl(HuangerLinks.README) }) { if (onOpenHelp != null) RowChevron() else ExternalMark() }
        }
        // 隐私政策、用户协议:两种包都有(0.7.3.5 起完整包也放:登录后在 App 里要能随时查阅,不能只在登录页出现);
        // 地址各用各的一套(HuangerLinks.APP_PRIVACY / APP_TERMS 按包区分)
        GroupCard(Modifier.testTag("about-legal")) {
            ListRow(HuangerIcons.Shield, AboutCopy.PRIVACY, first = true, onClick = { onOpenUrl(HuangerLinks.APP_PRIVACY) }) { ExternalMark() }
            ListRow(HuangerIcons.Book, AboutCopy.TERMS, onClick = { onOpenUrl(HuangerLinks.APP_TERMS) }) { ExternalMark() }
        }
        GroupCard(Modifier.testTag("about-license")) {
            ListRow(HuangerIcons.Doc, AboutCopy.LICENSES, AboutCopy.LICENSES_SUB, first = true, onClick = onOpenLicense) { RowChevron() }
        }

        Row(
            Modifier.fillMaxWidth().padding(top = 2.dp).background(c.okSoft, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(HuangerIcons.Shield, null, Modifier.padding(top = 1.dp).size(18.dp), tint = c.ok)
            Text(AboutCopy.DATA_NOTE, style = HuangerType.Caption, color = c.ink2)
        }

        Text(
            AboutCopy.AUTHOR, Modifier.fillMaxWidth().padding(top = 20.dp),
            style = HuangerType.Hint, color = HuangerTheme.colors.ink3, textAlign = TextAlign.Center,
        )
        // App 备案号(应用商店要求 App 内可见);没配就不显示
        HuangerLinks.APP_ICP.takeIf { it.isNotBlank() }?.let { icp ->
            Text(
                "APP备案号：$icp", Modifier.fillMaxWidth().padding(top = 4.dp).testTag("about-icp"),
                style = HuangerType.Hint, color = HuangerTheme.colors.ink3, textAlign = TextAlign.Center,
            )
        }
    }

    var writeFeedback by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val close = { sheet = null }
    when (sheet) {
        AboutSheet.Update -> update.update?.let { r ->
            // 0.6.17:正常包换成统一的版本更新浮层;旧包名过渡版仍用原来的迁移面板(装另一个 App)
            if (ai.xianhuang.agent.about.PackageMigration.isLegacy(context.packageName)) {
                UpdateSheet(r, versionName, beta, onOpenUrl = { close(); onOpenUrl(it) }, onDismiss = close)
            } else LaunchedEffect(r.version) {
                ai.xianhuang.agent.about.ReleaseSheet.open(ai.xianhuang.agent.about.ReleaseSheet.Offer(r.version, notes = r.notes))
                close()
            }
        }
        AboutSheet.Feedback -> FeedbackSheet(
            onGitHub = { close(); writeFeedback = true },
            onDiagnostics = { sheet = AboutSheet.Diagnostics },
            onDismiss = close,
        )
        AboutSheet.Diagnostics -> DiagnosticsSheet(diagnostics, onDismiss = close)
        null -> Unit
    }
    if (writeFeedback) HuangerFeedbackDialog(versionName, onDismiss = { writeFeedback = false })
}

@Composable
private fun Hero(versionName: String, build: String, beta: Boolean) {
    val c = HuangerTheme.colors
    Column(
        Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(
            painterResource(R.drawable.huanger_launcher_art), contentDescription = null,
            Modifier.size(72.dp).clip(RoundedCornerShape(20.dp)),
        )
        Row(Modifier.padding(top = 10.dp).testTag("about-version"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(AboutCopy.version(versionName), style = HuangerType.Hint, color = c.ink3)
            if (beta) {
                Text(
                    AboutCopy.BETA, Modifier.background(c.accentSoft, RoundedCornerShape(7.dp)).padding(horizontal = 7.dp, vertical = 1.dp),
                    style = HuangerType.Hint, fontWeight = FontWeight.SemiBold, color = c.accent,
                )
            }
            Text("· ${AboutCopy.buildLabel(build)}", style = HuangerType.Hint, color = c.ink3)
        }
    }
}

/** 行尾的值:转圈、红点加文字,或一段普通的值。 */
@Composable
internal fun TrailingValue(v: AboutCopy.CheckValue) {
    if (v.spinner) {
        CircularProgressIndicator(Modifier.size(16.dp).testTag("update-spinner"), color = HuangerTheme.colors.accent, strokeWidth = 2.dp)
        return
    }
    if (v.dot) UpdateDot()
    v.text?.let { RowValue(it, if (v.highlight) ValueTone.Link else ValueTone.Plain) }
}

/** 有新版本时的品牌橙色提示点；深浅主题统一使用设计稿 brand。 */
@Composable
internal fun UpdateDot(modifier: Modifier = Modifier) {
    Box(modifier.size(8.dp).background(androidx.compose.ui.graphics.Color(0xFFFD6715), CircleShape).testTag("update-dot"))
}

@Composable
private fun ExternalMark() {
    Icon(HuangerIcons.External, null, Modifier.size(15.dp), tint = HuangerTheme.colors.ink3)
}

// ---------- 底部面板 ----------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AboutSheetFrame(title: String, sub: String?, tag: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val c = HuangerTheme.colors
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surface,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
    ) {
        // 面板内容太高(矮屏、大字号)时整体能滚,底下的按钮总够得着
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding()
                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp).testTag(tag),
        ) {
            Text(title, style = HuangerType.Title, color = c.ink)
            sub?.let { Text(it, Modifier.padding(top = 2.dp), style = HuangerType.Caption, color = c.ink3) }
            content()
        }
    }
}

/** 更新说明(Markdown),浅底、太长时在框里滚。 */
@Composable
private fun NotesBox(notes: String) {
    val c = HuangerTheme.colors
    Box(
        Modifier.padding(top = 12.dp).fillMaxWidth().heightIn(max = 280.dp)
            .background(c.fill, RoundedCornerShape(12.dp)).verticalScroll(rememberScrollState()).padding(12.dp),
    ) {
        MarkdownText(notes, HuangerType.Caption.copy(color = c.ink2))
    }
}

@Composable
private fun UpdateSheet(r: ReleaseInfo, current: String, beta: Boolean, onOpenUrl: (String) -> Unit, onDismiss: () -> Unit) {
    val migrating = ai.xianhuang.agent.about.PackageMigration.isLegacy(LocalContext.current.packageName)
    val title = if (migrating) androidx.compose.ui.res.stringResource(R.string.migrate_update_title) else AboutCopy.updateTitle(r.version)
    AboutSheetFrame(title, AboutCopy.updateSub(current, beta, r.date), "update-sheet", onDismiss) {
        if (r.notes.isNotBlank()) NotesBox(r.notes)
        if (legacyNewInstalled()) MigrationDoneActions()
        else if (r.apkUrl != null) UpdateDownloadControls(r)
        else HuangerButton(AboutCopy.UPDATE_DOWNLOAD, { onOpenUrl(r.pageUrl) }, Modifier.fillMaxWidth().padding(top = 14.dp))
        Text(
            AboutCopy.UPDATE_LATER,
            Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(10.dp)).clickable(onClick = onDismiss).padding(vertical = 10.dp),
            style = HuangerType.Caption, color = HuangerTheme.colors.ink3, textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun FeedbackSheet(onGitHub: () -> Unit, onDiagnostics: () -> Unit, onDismiss: () -> Unit) {
    AboutSheetFrame(AboutCopy.FEEDBACK, AboutCopy.FEEDBACK_SHEET_SUB, "feedback-sheet", onDismiss) {
        Column(Modifier.padding(top = 6.dp)) {
            FeedbackOption(HuangerIcons.Code, AboutCopy.FEEDBACK_GITHUB, AboutCopy.FEEDBACK_GITHUB_SUB, first = true, onGitHub)
            FeedbackOption(HuangerIcons.Copy, AboutCopy.DIAGNOSTICS, AboutCopy.DIAGNOSTICS_SUB, first = false, onDiagnostics)
        }
    }
}

@Composable
private fun FeedbackOption(icon: ImageVector, title: String, sub: String, first: Boolean, onClick: () -> Unit) {
    Box(Modifier.testTag("feedback-option")) {
        ListRow(icon, title, sub, first = first, onClick = onClick)
    }
}
