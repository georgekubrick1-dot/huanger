package ai.xianhuang.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.task.QueuedFollowUp
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerShapes
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType

/**
 * 输入栏上方的排队条:任务进行中判断为另一件事的话排在这里(插话默认自动判断:接着说的引导当前任务,另一件事排队)。
 * 每行可以改成引导当前任务(拉回 steer)、取回编辑、取消;当前任务已结束(或能并行)时还能「现在开始」。
 */
@Composable
fun FollowUpTray(
    items: List<QueuedFollowUp>,
    /** 这个对话还有任务在跑:排着的会在它结束后自动开始,也能改成引导它。 */
    active: Boolean,
    /** 能「现在开始」:对话空着,或并行开着时新开对话去做。 */
    canStartNow: Boolean,
    onSteer: (String) -> Unit,
    onEdit: (String) -> Unit,
    onCancel: (String) -> Unit,
    onStartNow: (String) -> Unit,
) {
    if (items.isEmpty()) return
    val c = HuangerTheme.colors
    Column(
        Modifier.fillMaxWidth().testTag("follow-up-tray").heightIn(max = 180.dp)
            .verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            stringResource(if (active) R.string.follow_up_count_active else R.string.follow_up_count_idle, items.size),
            Modifier.padding(start = 4.dp), style = HuangerType.Hint, color = c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        items.forEach { item ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.fill)
                    .padding(start = 10.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(HuangerIcons.Clock, null, Modifier.size(15.dp), tint = c.ink3)
                Text(
                    ChatCopy.plainTitle(item.text).ifEmpty { item.text }, Modifier.weight(1f).padding(start = 4.dp),
                    style = HuangerType.Caption, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (active) TrayAction(stringResource(R.string.follow_up_steer), true, "follow-up-steer") { onSteer(item.id) }
                if (canStartNow) TrayAction(stringResource(R.string.follow_up_start_now), true, "follow-up-start", accent = true) { onStartNow(item.id) }
                TrayAction(stringResource(R.string.follow_up_edit), editableQueued(item.text), "follow-up-edit") { onEdit(item.id) }
                TrayAction(stringResource(R.string.follow_up_cancel), true, "follow-up-cancel") { onCancel(item.id) }
            }
        }
    }
}

@Composable
private fun TrayAction(text: String, enabled: Boolean, tag: String, accent: Boolean = false, onClick: () -> Unit) {
    val c = HuangerTheme.colors
    Text(
        text, Modifier.testTag(tag).clip(HuangerShapes.Pill)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        style = HuangerType.Hint, color = when { !enabled -> c.ink3.copy(alpha = 0.5f); accent -> c.accent; else -> c.ink2 }, maxLines = 1,
    )
}
