package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.chat.DeleteImpact
import ai.xianhuang.agent.i18n.trPlural
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/**
 * 删对话前的确认(一个或批量的 [count] 个,[title] 是单个时的对话标题):写明删的是什么;有任务在跑、排队时写明会停掉。
 * 挂着未来的安排([DeleteImpact.futurePlans] > 0)时同一个框里接着问「还有 N 条未来的安排,要一起删除吗?」,
 * 按钮「只删对话」(默认焦点,安排保留,和以前一样)、「一起删除」、「取消」;没有未来安排时只有红字「删除」和「取消」,不叠第二层。
 * [onConfirm] 的参数是用户要不要连安排一起删。
 */
@Composable
internal fun DeleteConversationDialog(title: String?, impact: DeleteImpact, onConfirm: (withPlans: Boolean) -> Unit, onDismiss: () -> Unit, count: Int = 1) {
    val c = HuangerTheme.colors
    val single = title != null
    val plans = impact.futurePlans
    val body = listOfNotNull(
        if (single) stringResource(R.string.drawer_delete_body, title.orEmpty()) else trPlural(R.plurals.drawer_delete_many_body, count),
        if (impact.runningTask) stringResource(R.string.drawer_delete_running) else null,
        if (plans > 0) trPlural(if (single) R.plurals.drawer_delete_plans else R.plurals.drawer_delete_plans_many, plans) else null,
    ).joinToString("\n")
    val danger = ButtonDefaults.textButtonColors(containerColor = c.bad, contentColor = c.onAccent)
    // 取消用灰底灰字，和红色的「删除」一眼分开
    val grey = ButtonDefaults.textButtonColors(containerColor = c.greySoft, contentColor = c.ink2)
    val cancel: @Composable () -> Unit = {
        TextButton(onClick = onDismiss, Modifier.testTag("cancel-delete-conversation"), colors = grey) { Text(stringResource(R.string.cancel)) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (single) stringResource(R.string.drawer_delete_title) else trPlural(R.plurals.drawer_delete_many_title, count)) },
        text = { Text(body, Modifier.testTag("delete-conversation-body")) },
        confirmButton = {
            if (plans == 0) {
                TextButton(onClick = { onConfirm(false) }, Modifier.testTag("confirm-delete-conversation"), colors = danger) {
                    Text(stringResource(R.string.confirm_delete))
                }
            } else {
                // 三个按钮竖着排满宽度,窄屏和长文案也放得下;「只删对话」在最上面、拿着默认焦点
                val focus = remember { FocusRequester() }
                LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = { onConfirm(false) },
                        Modifier.fillMaxWidth().focusRequester(focus).testTag("confirm-delete-conversation"), colors = danger,
                    ) { Text(stringResource(R.string.drawer_delete_only_chat)) }
                    TextButton(
                        onClick = { onConfirm(true) }, Modifier.fillMaxWidth().testTag("confirm-delete-with-plans"),
                        colors = ButtonDefaults.textButtonColors(containerColor = c.greySoft, contentColor = c.bad),
                    ) { Text(stringResource(R.string.drawer_delete_with_plans)) }
                    TextButton(onClick = onDismiss, Modifier.fillMaxWidth().testTag("cancel-delete-conversation"), colors = grey) { Text(stringResource(R.string.cancel)) }
                }
            }
        },
        dismissButton = if (plans == 0) cancel else null,
    )
}
