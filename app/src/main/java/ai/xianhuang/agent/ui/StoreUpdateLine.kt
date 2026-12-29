package ai.xianhuang.agent.ui

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.about.ReleaseInfo
import ai.xianhuang.agent.about.StoreUpdate
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.ButtonSize
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.components.cardSurface
import ai.xianhuang.agent.ui.theme.HuangerShapes
import ai.xianhuang.agent.ui.theme.HuangerTheme

/**
 * 应用商店包对话页标题下的更新提醒:应用内升级开关打开(web 档)时是显眼的卡片([StoreUpdateCard],点「稍后」后这个版本改成一行字);
 * 审核期(store 档)是一行字([StoreUpdateLine]),只跳应用商店。见 [StoreUpdate.prominent]。
 */
@Composable
internal fun StoreUpdateNotice(release: ReleaseInfo) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    var dismissed by remember(release.version) { mutableStateOf(prefs.getString(KEY_DISMISSED, null)) }
    if (StoreUpdate.prominent(release, dismissed)) {
        StoreUpdateCard(release, onLater = {
            prefs.edit().putString(KEY_DISMISSED, release.version).apply()
            dismissed = release.version
        })
    } else StoreUpdateLine(release)
}

private const val PREFS = "store-update"
private const val KEY_DISMISSED = "card_dismissed_version"

/** 应用商店包对话页标题下的一行:「x.y 可更新」+「更新」(跳应用商店 / 官网,见 [StoreUpdate])。 */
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

/** web 档的更新卡片:「发现新版本 x」、更新说明前几行、「立即更新」(交给浏览器 / 应用商店打开)和「稍后」。 */
@Composable
private fun StoreUpdateCard(release: ReleaseInfo, onLater: () -> Unit) {
    val context = LocalContext.current
    val c = HuangerTheme.colors
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).cardSurface(c, HuangerShapes.Card)
            .padding(horizontal = 16.dp, vertical = 12.dp).testTag("store-update-card"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(tr(R.string.release_sheet_title, release.version), fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
        Text(
            release.notes.ifBlank { tr(R.string.release_sheet_no_notes) }, fontSize = 13.sp, lineHeight = 18.sp, color = c.ink2,
            maxLines = 3, overflow = TextOverflow.Ellipsis,
        )
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            HuangerButton(tr(R.string.release_sheet_later), onLater, Modifier.weight(1f).testTag("store-update-later"), kind = ButtonKind.Tonal, size = ButtonSize.Medium)
            HuangerButton(tr(R.string.release_sheet_update_now), { StoreUpdate.open(context, release) }, Modifier.weight(1f).testTag("store-update-now"), size = ButtonSize.Medium)
        }
    }
}
