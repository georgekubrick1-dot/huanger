package ai.xianhuang.agent.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.about.ApkDownloadState
import ai.xianhuang.agent.about.ApkRejected
import ai.xianhuang.agent.about.ApkUpdater
import ai.xianhuang.agent.about.DownloadPhase
import ai.xianhuang.agent.about.ReleaseInfo
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 一次 APK 下载安装的状态和动作(关于页、强更整屏、版本更新浮层共用)。[state] 每秒刷新一次直到不在下载;
 * [error] 是上次操作没成时的说明(字符串资源)。
 */
@androidx.compose.runtime.Stable
internal class ApkDownload(
    val state: ApkDownloadState,
    val busy: Boolean,
    val error: Int?,
    val download: () -> Unit,
    val install: () -> Unit,
    val cancel: () -> Unit,
)

@Composable
internal fun rememberApkDownload(release: ReleaseInfo): ApkDownload {
    val context = LocalContext.current
    val updater = remember { ApkUpdater(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var state by remember(release.apkUrl) { mutableStateOf(ApkDownloadState()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    var refresh by remember { mutableIntStateOf(0) }

    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApkRejected) {
                error = when (e.reason) {
                    ApkRejected.Reason.Corrupt -> R.string.about_update_bad_file
                    ApkRejected.Reason.NotNewer -> R.string.about_update_not_newer
                    ApkRejected.Reason.Signer -> R.string.about_update_bad_signer
                }
            } catch (_: Exception) {
                error = R.string.about_update_error
            } finally {
                busy = false
                refresh++
            }
        }
    }

    fun install() = run {
        val intent = withContext(Dispatchers.IO) { updater.installIntent(release) }
        try {
            context.startActivity(intent)
        } catch (_: android.content.ActivityNotFoundException) {
            context.startActivity(ai.xianhuang.agent.about.installViewFallback(intent))
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (context.packageManager.canRequestPackageInstalls()) install()
    }

    LaunchedEffect(release.apkUrl, refresh) {
        try {
            do {
                state = withContext(Dispatchers.IO) { updater.state(release) }
                if (state.phase !in listOf(DownloadPhase.Downloading, DownloadPhase.Paused)) break
                delay(1000)
            } while (true)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = R.string.about_update_error
        }
    }

    return ApkDownload(
        state, busy, error,
        download = { run { withContext(Dispatchers.IO) { updater.download(release) } } },
        install = {
            if (context.packageManager.canRequestPackageInstalls()) install()
            else run {
                val page = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                permission.launch(page)
                ai.xianhuang.agent.settings.SettingsJumper.spotlight(context, page, ai.xianhuang.agent.settings.SettingsSpots.unknownSources)
            }
        },
        cancel = { run { withContext(Dispatchers.IO) { updater.cancel() } } },
    )
}

@Composable
internal fun UpdateDownloadControls(release: ReleaseInfo) {
    val d = rememberApkDownload(release)
    UpdateDownloadActions(d.state, d.busy, d.error, onDownload = d.download, onCancel = d.cancel, onInstall = d.install)
}

@Composable
internal fun UpdateDownloadActions(
    state: ApkDownloadState,
    busy: Boolean,
    /** 上次操作没成时的说明;为空时显示安装提示。 */
    error: Int?,
    onDownload: () -> Unit,
    onInstall: () -> Unit,
    onCancel: () -> Unit,
) {
    val downloading = state.phase == DownloadPhase.Downloading
    val active = downloading || state.phase == DownloadPhase.Paused
    // 暂停时主按钮可点「重新下载」:系统下载器有时卡在暂停不自动恢复,不给按钮就只能删了重来
    val text = when {
        busy -> stringResource(R.string.about_update_working)
        downloading -> state.percent?.let { stringResource(R.string.about_update_progress, it) }
            ?: stringResource(R.string.about_update_downloading)
        state.phase == DownloadPhase.Ready -> stringResource(R.string.about_update_install)
        state.phase == DownloadPhase.Paused || state.phase == DownloadPhase.Failed -> stringResource(R.string.about_update_retry)
        else -> stringResource(R.string.about_update_download_in_app)
    }
    HuangerButton(text, if (state.phase == DownloadPhase.Ready) onInstall else onDownload,
        Modifier.fillMaxWidth().padding(top = 14.dp), enabled = !busy && !downloading)
    if (active || state.phase == DownloadPhase.Ready) {
        HuangerButton(stringResource(R.string.about_update_cancel), onCancel,
            Modifier.fillMaxWidth().padding(top = 10.dp), kind = ButtonKind.Tonal, enabled = !busy)
    }
    val migrating = ai.xianhuang.agent.about.PackageMigration.isLegacy(LocalContext.current.packageName)
    val note = error ?: if (state.phase == DownloadPhase.Failed) R.string.about_update_error
        else if (migrating) R.string.migrate_install_hint else R.string.about_update_install_hint
    Text(stringResource(note),
        Modifier.padding(top = 8.dp), style = HuangerType.Caption, color = HuangerTheme.colors.ink3)
}
