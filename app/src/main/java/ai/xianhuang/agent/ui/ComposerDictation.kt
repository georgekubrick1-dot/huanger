package ai.xianhuang.agent.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.text.input.TextFieldValue
import ai.xianhuang.agent.voice.VoiceSource

/** 单点听写只更新草稿，不接触长按的发送、滑动落点或动效。 */
@Composable
internal fun rememberComposerDictation(
    source: VoiceSource?,
    value: TextFieldValue,
    onValue: (TextFieldValue) -> Unit,
    onStart: () -> Unit,
): CardVoiceController? {
    if (source == null) return null
    val controller = rememberCardVoice({}, source) ?: return null
    val currentValue = rememberUpdatedState(value)
    val deliver = rememberUpdatedState(onValue)
    val start = rememberUpdatedState(onStart)
    val base = remember(controller) { arrayOf(value) }
    val line = remember(controller) {
        CardVoiceInline(
            onStart = { base[0] = currentValue.value; start.value() },
            onText = { spoken ->
                if (spoken.isNotBlank()) deliver.value(CardVoiceText.insert(base[0], spoken))
            },
        )
    }
    val d = controller.dictation
    controller.inline = line
    line.stop = { d.dispose() }
    line.pause = { line.quiet = true; d.pause() }
    line.listening = d.listening
    DisposableEffect(controller) {
        onDispose { d.dispose(); CardVoiceSolo.release(line) }
    }
    LaunchedEffect(d) { snapshotFlow { d.text }.collect { line.onText(it) } }
    // 单点空结果静默结束；权限、设备、网络等真实失败仍按原路径提示。
    LaunchedEffect(d.failure) {
        if (!line.quiet) {
            controller.notice = d.failure?.let(VoiceCopy::failure)
        }
    }
    return controller
}
