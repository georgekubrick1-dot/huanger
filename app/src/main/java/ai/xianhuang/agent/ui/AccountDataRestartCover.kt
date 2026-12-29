package ai.xianhuang.agent.ui

import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.R
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * App 正要重启进程解开或封存这个账号的个人数据([HuangerApp.restartForAccountData]):整屏盖住,写明在恢复记录,
 * 挡住点按和返回。重启前后界面会黑一下,有了这一层用户知道是怎么回事,不会以为闪退。
 */
@Composable
internal fun AccountDataRestartCover(app: HuangerApp) {
    val restarting by app.restartingForAccountData.collectAsState()
    if (!restarting) return
    val look = OnboardColors
    BackHandler(enabled = true) {}
    OnboardBackground(look, Modifier.clickable(remember { MutableInteractionSource() }, indication = null) {}.testTag("account-data-restarting")) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            OnboardLogo(76.dp)
            Spacer(Modifier.height(24.dp))
            CircularProgressIndicator(color = look.onPage)
            Spacer(Modifier.height(20.dp))
            Text(stringResource(R.string.account_data_restarting), style = OnboardType.Note, color = look.onPage, textAlign = TextAlign.Center)
        }
    }
}
