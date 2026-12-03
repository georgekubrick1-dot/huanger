package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.settings.HeadsUpStep
import ai.xianhuang.agent.settings.HeadsUpSwitch
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 安排悬浮通知说明卡的文字(按品牌说该开的那个开关叫什么)。 */
object AgendaHeadsUpCopy {
    val TITLE: String get() = tr(R.string.agenda_headsup_title)
    val BODY: String get() = tr(R.string.agenda_headsup_body)
    val GO: String get() = tr(R.string.agenda_headsup_go)
    val LATER: String get() = tr(R.string.agenda_headsup_later)
    val CHANNEL: String get() = tr(R.string.channel_agenda)

    fun switchName(s: HeadsUpSwitch): String = tr(when (s) {
        HeadsUpSwitch.Xiaomi -> R.string.headsup_switch_xiaomi
        HeadsUpSwitch.HuaweiHonor -> R.string.headsup_switch_huawei
        HeadsUpSwitch.Oppo -> R.string.headsup_switch_oppo
        HeadsUpSwitch.Vivo -> R.string.headsup_switch_vivo
        HeadsUpSwitch.Samsung -> R.string.headsup_switch_samsung
        HeadsUpSwitch.Other -> R.string.headsup_switch_other
    })

    /**
     * 说明下面那一句:点「去开启」之后要在系统里做什么。[channel] 是要打开的那个通知频道的名字
     * (默认「安排提醒」;版本更新浮层传「新版本提醒」,见 ReleaseUpdateSheet 的 ReleaseNotifyAsk)。
     */
    fun hint(step: HeadsUpStep, s: HeadsUpSwitch, channel: String = CHANNEL): String = when (step) {
        HeadsUpStep.RequestPermission -> tr(R.string.agenda_headsup_hint_permission)
        HeadsUpStep.OpenAppNotifications -> tr(R.string.agenda_headsup_hint_app)
        HeadsUpStep.OpenChannel -> tr(R.string.agenda_headsup_hint_channel, switchName(s), channel)
        HeadsUpStep.OpenBrandSwitch -> tr(R.string.agenda_headsup_hint_brand, switchName(s))
    }
}

/**
 * 生成安排时的说明弹窗:「去开启」/「以后再说」,样式和 App 其他确认弹窗一致。
 * 版本更新浮层没开通知时也用它(传自己的 [title] / [body] / [channel],0.6.17)。
 */
@Composable
fun AgendaHeadsUpDialog(
    step: HeadsUpStep,
    switch: HeadsUpSwitch,
    onGo: () -> Unit,
    onLater: () -> Unit,
    title: String = AgendaHeadsUpCopy.TITLE,
    body: String = AgendaHeadsUpCopy.BODY,
    channel: String = AgendaHeadsUpCopy.CHANNEL,
) {
    AlertDialog(
        onDismissRequest = onLater,
        title = { Text(title) },
        text = {
            Column(Modifier.testTag("agenda-headsup")) {
                Text(body)
                Text(AgendaHeadsUpCopy.hint(step, switch, channel), Modifier.padding(top = 8.dp), fontSize = 13.sp, lineHeight = 18.sp)
            }
        },
        confirmButton = { TextButton(onGo, modifier = Modifier.testTag("agenda-headsup-go")) { Text(AgendaHeadsUpCopy.GO) } },
        dismissButton = { TextButton(onLater, modifier = Modifier.testTag("agenda-headsup-later")) { Text(AgendaHeadsUpCopy.LATER) } },
    )
}
