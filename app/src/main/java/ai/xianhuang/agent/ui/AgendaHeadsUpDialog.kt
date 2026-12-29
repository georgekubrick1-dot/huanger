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

/** 安排提醒说明卡的文字(按实际缺的那一步说;品牌开关说它在这台手机上叫什么)。 */
object AgendaHeadsUpCopy {
    val TITLE: String get() = tr(R.string.agenda_headsup_title)
    val BODY: String get() = tr(R.string.agenda_headsup_body)
    val GO: String get() = tr(R.string.agenda_headsup_go)
    val LATER: String get() = tr(R.string.agenda_headsup_later)
    val CHANNEL: String get() = tr(R.string.channel_agenda)

    fun switchName(s: HeadsUpSwitch): String = tr(s.nameRes)

    /**
     * 标题和正文:缺「闹钟和提醒」时说准时;只剩读不到的品牌开关时不下结论(读得到的都开好了,
     * 说「如果没在屏幕顶部看到提醒」再去看),其余说弹出来。
     */
    fun title(step: HeadsUpStep): String = when (step) {
        HeadsUpStep.OpenExactAlarm -> tr(R.string.agenda_headsup_alarm_title)
        HeadsUpStep.OpenBrandSwitch -> tr(R.string.agenda_headsup_brand_title)
        else -> TITLE
    }

    fun body(step: HeadsUpStep, s: HeadsUpSwitch): String = when (step) {
        HeadsUpStep.OpenExactAlarm -> tr(R.string.agenda_headsup_alarm_body)
        HeadsUpStep.OpenBrandSwitch -> tr(R.string.agenda_headsup_brand_body, switchName(s))
        else -> BODY
    }

    /** 品牌开关这一步只是请用户去看一眼:按钮是「去看看 / 知道了」。 */
    fun go(step: HeadsUpStep): String = if (step == HeadsUpStep.OpenBrandSwitch) tr(R.string.agenda_headsup_look) else GO
    fun later(step: HeadsUpStep): String = if (step == HeadsUpStep.OpenBrandSwitch) tr(R.string.agenda_headsup_ok) else LATER

    /**
     * 说明下面那一句:点「去开启」之后要在系统里做什么。[channel] 是要打开的那个通知频道的名字
     * (默认「安排提醒」;版本更新浮层传「新版本提醒」,见 ReleaseUpdateSheet 的 ReleaseNotifyAsk)。
     */
    fun hint(step: HeadsUpStep, s: HeadsUpSwitch, channel: String = CHANNEL): String = when (step) {
        HeadsUpStep.RequestPermission -> tr(R.string.agenda_headsup_hint_permission)
        HeadsUpStep.OpenAppNotifications -> tr(R.string.agenda_headsup_hint_app)
        HeadsUpStep.OpenExactAlarm -> tr(R.string.agenda_headsup_hint_alarm, switchName(s))
        HeadsUpStep.OpenChannel -> tr(R.string.agenda_headsup_hint_channel, switchName(s), channel)
        HeadsUpStep.OpenBrandSwitch -> tr(R.string.agenda_headsup_hint_brand, switchName(s))
    }
}

/**
 * 生成安排时的说明弹窗:「去开启」/「以后再说」(只剩品牌开关时「去看看」/「知道了」),样式和 App 其他确认弹窗一致。
 * 版本更新浮层没开通知时也用它(传自己的 [title] / [body] / [channel],0.6.17)。
 */
@Composable
fun AgendaHeadsUpDialog(
    step: HeadsUpStep,
    switch: HeadsUpSwitch,
    onGo: () -> Unit,
    onLater: () -> Unit,
    title: String = AgendaHeadsUpCopy.title(step),
    body: String = AgendaHeadsUpCopy.body(step, switch),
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
        confirmButton = { TextButton(onGo, modifier = Modifier.testTag("agenda-headsup-go")) { Text(AgendaHeadsUpCopy.go(step)) } },
        dismissButton = { TextButton(onLater, modifier = Modifier.testTag("agenda-headsup-later")) { Text(AgendaHeadsUpCopy.later(step)) } },
    )
}
