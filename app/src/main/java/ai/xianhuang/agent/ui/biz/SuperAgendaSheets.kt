package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.agenda.AgendaItem
import ai.xianhuang.agent.core.agenda.AgendaKind
import ai.xianhuang.agent.core.agenda.AgendaStatus
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.ui.ChatFocus
import ai.xianhuang.agent.ui.components.ModalBottomSheet
import ai.xianhuang.agent.ui.theme.HuangerIcons
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId

/**
 * 超级日程单事项详情与对话联动抽屉(全面遵循 Figma `闲晃 App 2.0` `199:313` 标准):
 * - 采用 `ai.xianhuang.agent.ui.components.ModalBottomSheet` 共享单层蒙层,24dp 顶部圆角,纯底 `theme/bg/card` (`#FFFFFF` / `#404040`);
 * - 零手填表单:所有新增/调整统一经由晃儿对话完成;本抽屉仅展示结构化时间/地点/规格详情、场景化交晃儿跟进按钮(`AgendaActionButton` r8)、跳回原始对话、写入系统日历与完成/删除。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun EventDetailSheet(
    node: SuperTimelineNode,
    zone: ZoneId,
    onDismiss: () -> Unit,
    onOpenConversationAt: (String, String?) -> Unit,
    onAskHuanger: (String) -> Unit,
    onSendToHuanger: (String) -> Unit,
    onMarkAgendaDone: (AgendaItem) -> Unit,
    onDeleteAgenda: (AgendaItem) -> Unit,
    onWriteToSystemCalendar: (AgendaItem) -> Unit,
    onHideSystemEvent: (SystemCalendarEvent) -> Unit,
) {
    val p = SuperAgendaPalette.current
    val accent = accentColorForNode(node, p)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = p.card,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val badge = sourceBadgeForNode(node)
            if (badge != null) {
                MicroSourcePill(badge, accent)
            }

            when (node) {
                is SuperTimelineNode.Agenda -> {
                    val item = node.item
                    Text(
                        text = item.title,
                        style = SuperAgendaType.NavTitle18,
                        color = p.ink,
                    )
                    DetailMetaBlock(
                        timeText = PlanTimeline.agendaTimeOnly(item, zone),
                        placeText = item.place,
                        noteText = listOfNotNull(
                            item.merchant?.let { "商户：$it" },
                            item.spec?.let { "规格：$it" },
                            item.queueNo?.let { "排队号：$it" },
                            item.note,
                        ).joinToString("\n").takeIf { it.isNotBlank() },
                    )

                    Text(
                        text = "交给晃儿跟进",
                        style = SuperAgendaType.Title12,
                        color = p.ink2,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val quickPrompts = buildSmartPromptsForAgenda(item, zone)
                        quickPrompts.forEachIndexed { idx, (label, prompt) ->
                            AgendaActionButton(
                                text = label,
                                onClick = {
                                    onDismiss()
                                    onAskHuanger(prompt)
                                },
                                kind = if (idx == quickPrompts.lastIndex) AgendaButtonKind.Primary else AgendaButtonKind.Secondary,
                                size = AgendaButtonSize.Small,
                            )
                        }
                    }

                    HorizontalDivider(thickness = 0.6.dp, color = p.divider)

                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (item.threadId.isNotBlank() && !item.threadId.startsWith("local-")) {
                            SheetActionRow(
                                icon = HuangerIcons.Chats,
                                label = tr(R.string.plans_open_chat),
                                sub = "回到创建这项安排的原始对话位置",
                                tint = p.ink,
                            ) {
                                // 记它的那一轮;旧条目没记就按记下的时刻找最近的晃儿回复(0.7.2.1)
                                val focus = ChatFocus.agenda(item.runId, item.createdAtMs)
                                onDismiss()
                                onOpenConversationAt(item.threadId, focus)
                            }
                        }
                        if (item.atMs != null) {
                            SheetActionRow(
                                icon = HuangerIcons.Share,
                                label = "写入手机系统日历",
                                sub = "同步到系统日历与手表提醒",
                                tint = p.ink,
                            ) {
                                onWriteToSystemCalendar(item)
                                onDismiss()
                            }
                        }
                        if (!item.done && item.status.canChangeTo(AgendaStatus.DONE)) {
                            SheetActionRow(
                                icon = HuangerIcons.Check,
                                label = "标记为已完成",
                                tint = p.successText,
                            ) {
                                onMarkAgendaDone(item)
                                onDismiss()
                            }
                        }
                        SheetActionRow(
                            icon = HuangerIcons.Trash,
                            label = tr(R.string.confirm_delete),
                            tint = p.badgeRed,
                        ) {
                            onDismiss()
                            onDeleteAgenda(item)
                        }
                    }
                }

                is SuperTimelineNode.SystemEvent -> {
                    val ev = node.event
                    Text(
                        text = ev.title,
                        style = SuperAgendaType.NavTitle18,
                        color = p.ink,
                    )
                    val timeStr = if (ev.allDay) {
                        "全天日程"
                    } else {
                        val s = Instant.ofEpochMilli(ev.beginMs).atZone(zone)
                        val e = Instant.ofEpochMilli(ev.endMs).atZone(zone)
                        "${s.monthValue}月${s.dayOfMonth}日 %02d:%02d–%02d:%02d".format(s.hour, s.minute, e.hour, e.minute)
                    }
                    DetailMetaBlock(
                        timeText = timeStr,
                        placeText = ev.location,
                        noteText = listOfNotNull(
                            ev.calendarDisplayName?.let { "日历：$it" },
                            ev.description?.take(200),
                        ).joinToString("\n").takeIf { it.isNotBlank() },
                    )

                    Text(
                        text = "交给晃儿准备",
                        style = SuperAgendaType.Title12,
                        color = p.ink2,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (!ev.location.isNullOrBlank()) {
                            AgendaActionButton(
                                text = "查去${ev.location.take(8)}的路况",
                                onClick = {
                                    onDismiss()
                                    onAskHuanger(SuperAgendaPrompts.eventRoute(ev, zone))
                                },
                                kind = AgendaButtonKind.Secondary,
                                size = AgendaButtonSize.Small,
                            )
                        }
                        AgendaActionButton(
                            text = "帮我准备议程要点",
                            onClick = {
                                onDismiss()
                                onAskHuanger(SuperAgendaPrompts.eventPrep(ev, zone))
                            },
                            kind = AgendaButtonKind.Secondary,
                            size = AgendaButtonSize.Small,
                        )
                        AgendaActionButton(
                            text = "会前 15 分钟提醒我",
                            onClick = {
                                onDismiss()
                                onSendToHuanger(SuperAgendaPrompts.eventReminder(ev, zone))
                            },
                            kind = AgendaButtonKind.Primary,
                            size = AgendaButtonSize.Small,
                        )
                    }

                    HorizontalDivider(thickness = 0.6.dp, color = p.divider)
                    SheetActionRow(
                        icon = HuangerIcons.EyeOff,
                        label = "在闲晃视图中隐藏此条",
                        sub = "仅从本页隐藏，不会修改或删除手机系统日历里的数据",
                        tint = p.ink2,
                    ) {
                        onHideSystemEvent(ev)
                        onDismiss()
                    }
                }

                else -> Unit
            }
        }
    }
}

internal fun buildSmartPromptsForAgenda(item: AgendaItem, zone: ZoneId): List<Pair<String, String>> {
    val list = ArrayList<Pair<String, String>>()
    when (item.kind) {
        AgendaKind.Ticket -> {
            list += "看目的地天气与穿搭" to "根据我的行程「${item.title}」，帮我查一下目的地这两天的天气和穿衣建议"
            list += "查出发路况并设提醒" to "我有行程「${item.title}」，帮我算一下提前多久出门去车站/机场，并设个出发提醒"
        }
        AgendaKind.Booking -> {
            list += "改期或联系商家" to "我想调整「${item.title}」的时间，帮我看看怎么改约"
            list += "提前叫车过去" to "帮我看一下去「${item.place ?: item.title}」的路程和打车大概多少钱"
        }
        else -> {
            if (!item.place.isNullOrBlank()) {
                list += "查路线与打车预估" to "帮我看看去「${item.place}」办「${item.title}」怎么走最顺"
            }
            list += "让晃儿跟进准备" to "关于我的日程「${item.title}」，帮我做一下行前提醒或相关准备"
        }
    }
    // 带上日程 id、时间和地点:晃儿能找到同一条日程,不用再反问几点
    return list.map { (label, prompt) -> label to SuperAgendaPrompts.withAgendaRef(prompt, item, zone) }
}

@Composable
private fun DetailMetaBlock(
    timeText: String,
    placeText: String?,
    noteText: String?,
) {
    val p = SuperAgendaPalette.current
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(p.cardSubtle, shape)
            .border(1.dp, p.divider.copy(alpha = 0.7f), shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ScheduleCategoryIcon(glyph = ScheduleCategoryGlyph.Clock, tint = p.brand, size = 14.dp)
            Text(timeText, style = SuperAgendaType.Title14, color = p.ink)
        }
        if (!placeText.isNullOrBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ScheduleCategoryIcon(glyph = ScheduleCategoryGlyph.Route, tint = p.ink2, size = 14.dp)
                Text(placeText, style = SuperAgendaType.Body13, color = p.ink2)
            }
        }
        if (!noteText.isNullOrBlank()) {
            Text(
                text = noteText,
                style = SuperAgendaType.Body12,
                color = p.ink2,
            )
        }
    }
}

@Composable
private fun SheetActionRow(
    icon: ImageVector,
    label: String,
    sub: String? = null,
    tint: Color,
    onClick: () -> Unit,
) {
    val p = SuperAgendaPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = tint)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = SuperAgendaType.Body14, color = tint)
            if (sub != null) {
                Text(sub, style = SuperAgendaType.Body12, color = p.ink3)
            }
        }
        Icon(HuangerIcons.Chevron, null, Modifier.size(14.dp), tint = p.inkMuted)
    }
}
