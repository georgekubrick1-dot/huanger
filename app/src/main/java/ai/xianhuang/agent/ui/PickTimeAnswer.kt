package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.ui.components.DateTimePick
import ai.xianhuang.agent.ui.components.TimeQuestion
import ai.xianhuang.agent.ui.components.XhDateTimePickerDialog
import ai.xianhuang.agent.ui.components.dateTimeWords
import ai.xianhuang.agent.ui.components.rememberNowMs
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import java.time.ZoneId

/**
 * 决策卡里问时间时(「几点出发」「哪天方便」,见 [TimeQuestion.asks])选项下面多一个「选个时间」:
 * 点开通用的日期时间选择器,确定后把选的时间写成「11月21日（周六）11:00」交给 [onAnswer]
 * ——和点选项作答走同一条路,不改 ask_user 的工具签名。不问时间时返回 null,决策卡不多占位。
 */
internal fun pickTimeExtra(prompt: String, onAnswer: (String) -> Unit): (@Composable () -> Unit)? =
    if (!TimeQuestion.asks(prompt)) null else ({ PickTimeAnswer(prompt, onAnswer) })

@Composable
private fun PickTimeAnswer(prompt: String, onAnswer: (String) -> Unit) {
    var open by rememberSaveable(prompt) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().height(DecisionButtonRowHeight).testTag("decision-pick-time"), verticalAlignment = Alignment.CenterVertically) {
        DecisionButton(stringResource(R.string.picker_pick_time)) { open = true }
    }
    if (open) {
        val zone = ZoneId.systemDefault()
        val now = rememberNowMs()
        val words = dateTimeWords()
        XhDateTimePickerDialog(
            title = stringResource(R.string.picker_title),
            initialMs = DateTimePick.nextHour(now, zone),
            minMs = now,
            zone = zone,
            onDismiss = { open = false },
            onConfirm = { at ->
                open = false
                onAnswer(DateTimePick.answer(at, System.currentTimeMillis(), zone, words))
            },
        )
    }
}
