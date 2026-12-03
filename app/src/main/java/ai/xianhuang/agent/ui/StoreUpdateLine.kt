package ai.xianhuang.agent.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.about.ReleaseInfo
import ai.xianhuang.agent.about.StoreUpdate
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.ui.components.cardSurface
import ai.xianhuang.agent.ui.theme.HuangerShapes
import ai.xianhuang.agent.ui.theme.HuangerTheme

/** 应用商店精简包对话页标题下的一行:「x.y 可更新」+「更新」(跳应用商店 / 官网,见 [StoreUpdate])。 */
@Composable
internal fun StoreUpdateLine(release: ReleaseInfo) {
    val context = LocalContext.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).cardSurface(HuangerTheme.colors, HuangerShapes.Card)
            .padding(horizontal = 16.dp, vertical = 8.dp).testTag("store-update-line"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(AboutCopy.available(release.version), Modifier.weight(1f), fontSize = 13.sp, lineHeight = 18.sp, color = HuangerTheme.colors.ink2)
        Text(
            tr(R.string.about_store_update), Modifier.clickable { StoreUpdate.open(context, release) }.padding(4.dp).testTag("store-update-open"),
            fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = HuangerTheme.colors.accent,
        )
    }
}
