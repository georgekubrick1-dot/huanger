package ai.xianhuang.agent.ui

import ai.xianhuang.agent.i18n.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.ui.theme.HuangerIcons

/**
 * 上手第一步:说清 Huanger 是什么、能做哪几类事,开始前要做的两件事和大概时间。
 * 定稿没有单独画这一页;按「16 · 登录与首次使用」同一套视觉做:橙底格纹、App 图标、白字标题、便签纸里列能力、深色胶囊按钮。
 * (目前上手流程不经过这一页,入口在 [OnboardingStep] 之外,保留不删。)
 */
@Composable
fun WelcomeScreen(onStart: () -> Unit) {
    val look = OnboardColors
    OnboardBackground(look) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars).windowInsetsPadding(WindowInsets.navigationBars)) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Column(Modifier.fillMaxWidth().padding(start = 26.dp, end = 26.dp, top = 14.dp)) {
                    OnboardLogo(67.dp)
                    Text(WelcomeCopy.TITLE, Modifier.padding(top = 17.dp), style = OnboardType.Title, color = look.onPage)
                    OnboardUnderline(look.onPage, Modifier.padding(start = 16.dp, top = 1.dp))
                    Text(WelcomeCopy.LEAD, Modifier.padding(top = 10.dp), style = OnboardType.Lead, color = look.onPage)
                }
                OnboardNote(look, Modifier.padding(start = 13.dp, end = 10.dp, top = 16.dp)) {
                    WelcomeCopy.FEATURES.forEachIndexed { i, f -> Feature(f.icon, f.title, f.body, look, first = i == 0) }
                }
            }
            Column(Modifier.fillMaxWidth().padding(start = OnboardMargin, end = OnboardMargin, top = 8.dp, bottom = 12.dp)) {
                OnboardDots(Onboarding.DOTS, Onboarding.dot(OnboardingStep.Login), look, Modifier.padding(top = 4.dp))
                Text(
                    WelcomeCopy.NOTE, Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 12.dp, start = 16.dp, end = 16.dp),
                    style = OnboardType.Agreement, color = look.onPage, textAlign = TextAlign.Center,
                )
                OnboardPill(WelcomeCopy.START, look, onStart, Modifier.fillMaxWidth().testTag("welcome-start"))
            }
        }
    }
}

@Composable
private fun Feature(icon: ImageVector, title: String, body: String, look: OnboardLook, first: Boolean) {
    Column {
        if (!first) Box(Modifier.padding(vertical = 14.dp).fillMaxWidth().height(1.dp).background(look.noteRule))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, null, Modifier.padding(top = 2.dp).size(22.dp), tint = look.accent)
            Column(Modifier.weight(1f)) {
                Text(title, style = OnboardType.Note, fontWeight = FontWeight.SemiBold, color = look.cardInk)
                Text(body, Modifier.padding(top = 2.dp), fontSize = 14.sp, lineHeight = 21.sp, color = look.cardInk.copy(alpha = 0.72f))
            }
        }
    }
}


/** 欢迎页的文字。 */
object WelcomeCopy {
    val TITLE: String get() = tr(R.string.welcome_title)
    val LEAD: String get() = tr(R.string.welcome_lead)
    val NOTE: String get() = tr(R.string.welcome_note)
    val START: String get() = tr(R.string.welcome_start)

    data class Item(val icon: ImageVector, val title: String, val body: String)

    val FEATURES get() = listOf(
        Item(HuangerIcons.Apps, tr(R.string.welcome_apps), tr(R.string.welcome_apps_body)),
        Item(HuangerIcons.Globe, tr(R.string.welcome_web), tr(R.string.welcome_web_body)),
        Item(HuangerIcons.Doc, tr(R.string.welcome_files), tr(R.string.welcome_files_body)),
        Item(HuangerIcons.Clock, tr(R.string.welcome_schedule), tr(R.string.welcome_schedule_body)),
    )
}
