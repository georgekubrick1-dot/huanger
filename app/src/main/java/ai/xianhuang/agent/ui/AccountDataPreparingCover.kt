package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * 冷启动时这个账号的记录还在后台解开/封存([ai.xianhuang.agent.account.AccountData.ready] 为 false,0.7.2.8):
 * 整屏写「正在准备」,不读任何存储;做完后 MainActivity 重建成正常界面。返回键照常退到桌面不拦。
 */
@Composable
internal fun AccountDataPreparingCover() {
    val look = OnboardColors
    BackHandler(enabled = false) {}
    OnboardBackground(look, Modifier.testTag("account-data-preparing")) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            OnboardLogo(76.dp)
            Spacer(Modifier.height(24.dp))
            CircularProgressIndicator(color = look.onPage)
            Spacer(Modifier.height(20.dp))
            Text(stringResource(R.string.account_data_preparing), style = OnboardType.Note, color = look.onPage, textAlign = TextAlign.Center)
        }
    }
}
