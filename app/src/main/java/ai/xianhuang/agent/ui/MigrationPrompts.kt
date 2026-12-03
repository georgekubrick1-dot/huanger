package ai.xianhuang.agent.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import ai.xianhuang.agent.R
import ai.xianhuang.agent.about.PackageMigration
import ai.xianhuang.agent.about.UpdateState
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType

/** 每回到前台重新看一下另一个包装没装(装好新版、卸掉旧版都发生在别的界面里)。 */
@Composable
private fun rememberInstalled(pkg: String): Boolean {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        tick++
        onPauseOrDispose {}
    }
    return remember(tick) { PackageMigration.installed(context, pkg) }
}

/**
 * 包名迁移的提示,挂在对话页上:
 * - 旧包(过渡版):新版没装时提示下载安装新版(另装一个 App);装好后提示打开新版、卸载旧版。
 * - 新包:手机上还有旧包时提示卸载它。
 * 用户点「以后再说」后这次打开不再弹;下次打开 App 再提醒。
 */
@Composable
internal fun PackageMigrationPrompt(update: UpdateState) {
    val context = LocalContext.current
    val legacy = PackageMigration.isLegacy(context.packageName)
    var dismissed by rememberSaveable { mutableStateOf(false) }
    if (dismissed) return
    val later: () -> Unit = { dismissed = true }
    if (legacy) {
        val newInstalled = rememberInstalled(PackageMigration.NEW_PACKAGE)
        if (newInstalled) {
            MigrationDialog(stringResource(R.string.migrate_ready_title), stringResource(R.string.migrate_ready_body), "migrate-ready", later) {
                MigrationDoneActions()
            }
        } else {
            val release = update.update ?: return
            MigrationDialog(stringResource(R.string.migrate_offer_title), stringResource(R.string.migrate_offer_body), "migrate-offer", later) {
                if (release.apkUrl != null) UpdateDownloadControls(release)
            }
        }
    } else {
        val oldInstalled = rememberInstalled(PackageMigration.LEGACY_PACKAGE)
        if (!oldInstalled) return
        MigrationDialog(stringResource(R.string.legacy_left_title), stringResource(R.string.legacy_left_body), "legacy-left", later) {
            HuangerButton(stringResource(R.string.migrate_uninstall_old),
                { context.startActivity(PackageMigration.uninstallIntent(PackageMigration.LEGACY_PACKAGE)) },
                Modifier.fillMaxWidth().padding(top = 14.dp))
        }
    }
}

/** 新版已装好(过渡版里):打开新版、卸载旧版(就是自己)。 */
@Composable
internal fun MigrationDoneActions() {
    val context = LocalContext.current
    PackageMigration.launchIntent(context, PackageMigration.NEW_PACKAGE)?.let { open ->
        HuangerButton(stringResource(R.string.migrate_open_new), { context.startActivity(open) },
            Modifier.fillMaxWidth().padding(top = 14.dp))
    }
    HuangerButton(stringResource(R.string.migrate_uninstall_old),
        { context.startActivity(PackageMigration.uninstallIntent(context.packageName)) },
        Modifier.fillMaxWidth().padding(top = 10.dp), kind = ButtonKind.Tonal)
}

/** 过渡版的更新面板里:新版装好了就换成打开 / 卸载两个按钮。 */
@Composable
internal fun legacyNewInstalled(): Boolean {
    val context = LocalContext.current
    if (!PackageMigration.isLegacy(context.packageName)) return false
    return rememberInstalled(PackageMigration.NEW_PACKAGE)
}

@Composable
private fun MigrationDialog(title: String, body: String, tag: String, onLater: () -> Unit, actions: @Composable () -> Unit) {
    AlertDialog(
        onDismissRequest = onLater,
        modifier = Modifier.testTag(tag),
        title = { Text(title) },
        text = {
            Column {
                Text(body, style = HuangerType.Body, color = HuangerTheme.colors.ink2)
                actions()
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onLater) { Text(stringResource(R.string.about_update_later)) } },
    )
}
