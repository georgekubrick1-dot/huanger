package ai.xianhuang.agent.proactive

import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.DialogProperties

/**
 * 主动能力页用的弹窗:上游 Mika 的 MikaDialog 在闲晃里没有统一组件,这里按闲晃其他页面的做法直接用 AlertDialog,
 * 参数和上游同名,移植过来的页面不用改调用处。
 */
@Composable
internal fun HuangerDialog(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    confirmButton: @Composable () -> Unit = {},
    dismissButton: (@Composable () -> Unit)? = null,
    properties: DialogProperties = DialogProperties(),
) = AlertDialog(
    onDismissRequest = onDismissRequest, confirmButton = confirmButton, modifier = modifier,
    dismissButton = dismissButton, title = title, text = text, properties = properties,
)
