package ai.xianhuang.agent.ui

import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.R
import ai.xianhuang.agent.about.CheckStatus
import ai.xianhuang.agent.about.HuangerLinks
import ai.xianhuang.agent.about.UpdateChecker
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.components.HuangerLogo
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * 强制升级的整屏拦截(后端 ADR 0033):盖在所有页面上面,吃掉点击和返回键。
 * 显示服务端的原话([message] 为空时用自己的一句),查到新版就直接在这里下载安装;
 * 查不到(没网、清单读不了)时给「重新检查」和去官网下载。
 */
@Composable
internal fun UpgradeRequiredScreen(message: String, updates: UpdateChecker) {
    val context = LocalContext.current
    val c = HuangerTheme.colors
    val state by updates.state.collectAsState()
    // 一进来就查一次(拦住之前可能还没查到新版)
    LaunchedEffect(Unit) { if (state.update == null) updates.checkInBackground() }
    BackHandler(enabled = true) { (context as? android.app.Activity)?.moveTaskToBack(true) }
    Column(
        Modifier.fillMaxSize().background(c.bg)
            .clickable(remember { MutableInteractionSource() }, indication = null) {}
            .safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp)
            .testTag("upgrade-required"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Spacer(Modifier.height(72.dp))
        HuangerLogo(76.dp)
        Spacer(Modifier.height(22.dp))
        Text(stringResource(R.string.upgrade_required_title), style = HuangerType.Title, color = c.ink, textAlign = TextAlign.Center)
        Spacer(Modifier.height(10.dp))
        Text(
            message.ifBlank { stringResource(R.string.upgrade_required_body) },
            style = HuangerType.Body, color = c.ink2, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(stringResource(R.string.upgrade_required_current, BuildConfig.VERSION_NAME), style = HuangerType.Caption, color = c.ink3)
        Spacer(Modifier.height(18.dp))
        val release = state.update
        Column(Modifier.fillMaxWidth()) {
            when {
                release?.apkUrl != null -> {
                    Text(stringResource(R.string.upgrade_required_found, release.version), Modifier.fillMaxWidth(),
                        style = HuangerType.Caption, color = c.ink2, textAlign = TextAlign.Center)
                    UpdateDownloadControls(release)
                }
                release != null -> HuangerButton(stringResource(R.string.upgrade_required_open_site), { openInBrowser(context, release.pageUrl) },
                    Modifier.fillMaxWidth().padding(top = 14.dp))
                else -> {
                    val checking = state.status == CheckStatus.Checking
                    HuangerButton(
                        stringResource(if (checking) R.string.upgrade_required_checking else R.string.upgrade_required_check),
                        updates::checkInBackground, Modifier.fillMaxWidth().padding(top = 14.dp), enabled = !checking,
                    )
                    HuangerButton(stringResource(R.string.upgrade_required_open_site), { openInBrowser(context, HuangerLinks.RELEASES) },
                        Modifier.fillMaxWidth().padding(top = 10.dp), kind = ButtonKind.Tonal)
                }
            }
        }
        Spacer(Modifier.height(48.dp))
    }
}
