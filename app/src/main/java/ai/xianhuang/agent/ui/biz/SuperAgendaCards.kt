package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.agenda.AgendaItem
import ai.xianhuang.agent.core.agenda.AgendaKind
import ai.xianhuang.agent.core.agenda.AgendaStatus
import ai.xianhuang.agent.core.agenda.CycleCalculator
import ai.xianhuang.agent.core.agenda.CycleCareCode
import ai.xianhuang.agent.core.agenda.CyclePhaseKind
import ai.xianhuang.agent.core.agenda.CyclePrivacyMode
import ai.xianhuang.agent.core.agenda.DayCycleState
import ai.xianhuang.agent.core.agenda.InboxProposal
import ai.xianhuang.agent.core.agenda.NoticeScheduleExtractor
import ai.xianhuang.agent.core.agenda.ProposalChannel
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import ai.xianhuang.agent.core.trigger.TriggerWindow
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.ui.theme.HuangerIcons
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId

/**
 * 超级日程卡片组件库 —— 100% 遵循 Figma `闲晃 App 2.0` (`199:313` / `4545:8215` `ScheduleCard` 母版与 `4448:2302` `Button` 规范):
 * - 统一纯色卡底 (`#FFFFFF` / `#404040`)、16dp 圆角、16×12 内边距、左 54dp 时间列 + 1dp×30dp 分隔线 + 14dp 类别图标 + 4dp 橙点 + 999 状态胶囊;
 * - 所有主/次操作按钮一律使用 8dp 圆角 [AgendaActionButton] (`#FFDDC8`/`#4B3329` 底 + `#714020`/`#E5E5E5` 字)。
 */

/**
 * 顶部「待确认收件箱」卡片:展示从钉钉/飞书/企微/微信通知中提炼出的候选事项,
 * 采用闲晃 2.0 卡片结构(类别提示点 + `待确认` 橙色状态 Tag + 标准主次 `Button`)。
 */
@Composable
internal fun InboxProposalsBanner(
    proposals: List<InboxProposal>,
    zone: ZoneId,
    onAccept: (InboxProposal) -> Unit,
    onDismiss: (InboxProposal) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (proposals.isEmpty()) return
    val p = SuperAgendaPalette.current
    val lead = proposals.first()
    val extraCount = (proposals.size - 1).coerceAtLeast(0)
    val channelName = NoticeScheduleExtractor.sourceAppName(lead.channel)
    val shape = RoundedCornerShape(16.dp)

    Column(modifier = modifier.fillMaxWidth().testTag("super-agenda-inbox")) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .agendaShadow(16.dp, p.shadowCard, dy = 2.dp, blur = 10.dp)
                .clip(shape)
                .background(p.card, shape)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ScheduleCategoryIcon(glyph = ScheduleCategoryGlyph.AgentTask, tint = p.ink2)
                    Box(Modifier.size(4.dp).clip(CircleShape).background(p.brand))
                    Text(
                        text = "$channelName · 待确认收件箱",
                        style = SuperAgendaType.Title12,
                        color = p.ink2,
                    )
                }
                AgendaStatusTag(
                    text = if (extraCount > 0) "待确认 ${proposals.size} 条" else "待确认",
                    tone = AgendaStatusTagTone.Attention,
                )
            }

            Text(
                text = lead.title,
                style = SuperAgendaType.Title14,
                color = p.ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            val whenLine = buildString {
                lead.startAtMs?.let { s ->
                    val z = Instant.ofEpochMilli(s).atZone(zone)
                    append("${z.monthValue}月${z.dayOfMonth}日 %02d:%02d".format(z.hour, z.minute))
                    lead.endAtMs?.let { e ->
                        val ez = Instant.ofEpochMilli(e).atZone(zone)
                        append("–%02d:%02d".format(ez.hour, ez.minute))
                    }
                } ?: append("时间待确认")
                lead.place?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
                lead.groupOrSender?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
            }
            Text(
                text = whenLine,
                style = SuperAgendaType.Body12,
                color = p.ink2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            lead.quote?.takeIf { it.isNotBlank() }?.let { q ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(p.cardSubtle)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = "“$q”",
                        style = SuperAgendaType.Body12,
                        color = p.ink3,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AgendaActionButton(
                    text = "忽略",
                    onClick = { onDismiss(lead) },
                    kind = AgendaButtonKind.Secondary,
                    size = AgendaButtonSize.Medium,
                    modifier = Modifier.weight(1f),
                    onClickLabel = "忽略候选",
                )
                AgendaActionButton(
                    text = "加入日程",
                    onClick = { onAccept(lead) },
                    kind = AgendaButtonKind.Primary,
                    size = AgendaButtonSize.Medium,
                    modifier = Modifier.weight(1f),
                    onClickLabel = "加入日程",
                )
            }
        }

        if (extraCount > 0) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(bottomStart = 12.dp, bottomEnd = 12.dp))
                    .background(p.card.copy(alpha = 0.65f)),
            )
        }
    }
}

/** 系统日历未授权时的温和引导卡:遵循闲晃 2.0 16dp 纯色卡片 + 标准 Medium 主按钮。 */
@Composable
internal fun CalendarPermissionCard(
    onGrantClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = SuperAgendaPalette.current
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .agendaShadow(16.dp, p.shadowCard, dy = 2.dp, blur = 10.dp)
            .clip(shape)
            .background(p.card, shape)
            .clickable(role = Role.Button, onClick = onGrantClick)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("super-agenda-cal-perm"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ScheduleCategoryIcon(glyph = ScheduleCategoryGlyph.Clock, tint = p.ink2)
                Box(Modifier.size(4.dp).clip(CircleShape).background(p.brand))
                Text("系统与办公日历", style = SuperAgendaType.Title12, color = p.ink2)
            }
            Text(
                text = "接入手机、钉钉与飞书日历",
                style = SuperAgendaType.Title14,
                color = p.ink,
            )
            Text(
                text = "授权后本机自动合并展示已有会议与提醒",
                style = SuperAgendaType.Body12,
                color = p.ink2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        AgendaActionButton(
            text = "开启",
            onClick = onGrantClick,
            kind = AgendaButtonKind.Primary,
            size = AgendaButtonSize.Medium,
        )
    }
}

/**
 * 当日生理节律与晃儿贴心关怀卡片:
 * 采用闲晃 2.0 16dp 纯色卡片(`#FFFFFF` / `#404040`)承载，杜绝大块刺眼粉底，用精致节律点 + 标准 `Tag` 与 `Button` 表达温度(支持三态防社死隐私)。
 */
@Composable
internal fun DayCycleBannerCard(
    state: DayCycleState,
    privacy: CyclePrivacyMode,
    onAskHuangerCare: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (privacy == CyclePrivacyMode.Hidden) return
    val p = SuperAgendaPalette.current
    val discreet = privacy == CyclePrivacyMode.Discreet

    val (dotColor, tagLabel, tagTone, phaseTitle, phaseSub) = when (state.kind) {
        CyclePhaseKind.RecordedPeriod -> Quint(
            p.cycleReal,
            if (discreet) "慢节奏" else (if (state.sourceLabel == "meiyou") "美柚同步" else "晃儿关怀"),
            AgendaStatusTagTone.Attention,
            if (discreet) "红茶日 · D${state.dayOfPeriod ?: 1}" else "经期第 ${state.dayOfPeriod ?: 1} 天",
            if (discreet) "宜温和慢节奏，注意保暖" else "身体需要更多休息与温热饮品，日程宜留白",
        )
        CyclePhaseKind.PredictedPeriod -> Quint(
            p.cyclePred,
            if (discreet) "留意窗口" else "周期推算",
            AgendaStatusTagTone.Attention,
            if (discreet) "预计红茶窗口 · D${state.dayOfPeriod ?: 1}" else "预计经期第 ${state.dayOfPeriod ?: 1} 天",
            if (discreet) "建议随身备好贴身物品" else "提前备好贴身用品，避免高强度熬夜",
        )
        CyclePhaseKind.OvulationDay -> Quint(
            p.cycleOvulation,
            if (discreet) "状态佳" else "排卵日",
            AgendaStatusTagTone.Normal,
            if (discreet) "晴朗峰值日" else "预计排卵日",
            if (discreet) "精力充沛，适合核心安排" else "周期第 ${state.dayOfCycle ?: "-"} 天 · 状态清朗，留意身体细微信号",
        )
        CyclePhaseKind.OvulationWindow -> Quint(
            p.cycleOvulation,
            if (discreet) "活力窗" else "排卵窗口",
            AgendaStatusTagTone.Normal,
            if (discreet) "晴朗活力窗" else "排卵窗口期",
            if (discreet) "状态平稳向上" else "周期第 ${state.dayOfCycle ?: "-"} 天 · 精力与专注度较好",
        )
        CyclePhaseKind.PmsCare -> Quint(
            p.cyclePms,
            if (discreet) "关怀窗" else "经前关怀",
            AgendaStatusTagTone.Attention,
            if (discreet) "暖姜关怀窗" else "经前关怀期 · 距下次约 ${state.daysUntilNextPeriod ?: 2} 天",
            if (discreet) "少冰饮，给自己留一点松弛" else "易疲倦或情绪波动，日程宜留白、少喝冰饮",
        )
        CyclePhaseKind.SafeWindow -> return
    }

    val adjustPrompt = "跟晃儿说一下我最近的生理周期情况（例如提前来了、结束了或调整提醒时间）："
    val care = CycleCalculator.carePrompt(state, privacy)
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .agendaShadow(16.dp, p.shadowCard, dy = 2.dp, blur = 10.dp)
            .clip(shape)
            .background(p.card, shape)
            .clickable(role = Role.Button, onClick = { onAskHuangerCare(adjustPrompt) })
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("super-agenda-cycle-card"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().testTag("super-agenda-cycle-header"),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ScheduleCategoryIcon(glyph = ScheduleCategoryGlyph.Bell, tint = p.ink2)
                    Box(Modifier.size(5.dp).clip(CircleShape).background(dotColor))
                    Text(
                        text = if (discreet) "日常关怀" else "生理节律",
                        style = SuperAgendaType.Title12,
                        color = p.ink2,
                    )
                }
                AgendaStatusTag(text = tagLabel, tone = tagTone)
            }

            Text(
                text = phaseTitle,
                style = SuperAgendaType.Title14,
                color = p.ink,
            )
            Text(
                text = phaseSub,
                style = SuperAgendaType.Body12,
                color = p.ink2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (care != null) {
            val (ctaLabel, promptText) = when (care.code) {
                CycleCareCode.PeriodWarmth ->
                    "点杯热红糖姜茶" to "今天身体在生理期，帮我在美团看看附近评分高的热红糖姜茶或热饮，挑一家靠谱的发我确认"
                CycleCareCode.PredictedArrival ->
                    "备好贴身护理品" to "预计这两天生理期快到了，帮我看看附近即时送达的卫生巾和暖宝宝，选好后发我确认"
                CycleCareCode.PrePeriodPrep ->
                    "把今晚安排调轻松些" to "这两天在经前休息期，帮我看一眼今晚和明早的安排，给个轻松点的调整建议"
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AgendaActionButton(
                    text = "跟晃儿更新状态",
                    onClick = { onAskHuangerCare(adjustPrompt) },
                    kind = AgendaButtonKind.Secondary,
                    size = AgendaButtonSize.Medium,
                    modifier = Modifier.weight(1f),
                )
                AgendaActionButton(
                    text = ctaLabel,
                    onClick = { onAskHuangerCare(promptText) },
                    kind = AgendaButtonKind.Primary,
                    size = AgendaButtonSize.Medium,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

private data class Quint<A, B, C, D, E>(val first: A, val second: B, val third: C, val fourth: D, val fifth: E)

/** 全天事项卡片组:同样使用 `ScheduleCard` 母版(左时间列显示 `全天`)。 */
@Composable
internal fun AllDayCapsulesRow(
    items: List<SuperTimelineNode>,
    onNodeClick: (SuperTimelineNode) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    val p = SuperAgendaPalette.current
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items.forEach { node ->
            val title = when (node) {
                is SuperTimelineNode.SystemEvent -> node.event.title
                is SuperTimelineNode.Agenda -> node.item.title
                is SuperTimelineNode.Schedule -> node.plan.reminderText ?: node.plan.goal
                is SuperTimelineNode.Group -> ScheduleGroups.title(node.group)
                is SuperTimelineNode.Trip -> node.trip.route.title
            }
            val cat = sourceBadgeForNode(node) ?: "日程"
            FigmaScheduleCardLayout(
                timeText = "全天",
                categoryGlyph = ScheduleCategoryGlyph.Clock,
                categoryName = cat,
                statusText = "全天事项",
                statusTone = AgendaStatusTagTone.Normal,
                isDimmed = node.isPast,
                onClick = { onNodeClick(node) },
                onClickLabel = title,
            ) {
                Text(
                    text = title,
                    style = SuperAgendaType.Title14,
                    color = p.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** 两件日程之间 ≥90 分钟空档时的极简克制留白提示(左对齐卡片时间分隔轴线,不破坏 DateGroup 干净流式布局)。 */
@Composable
internal fun FreeGapBreathingRow(
    gap: SuperDaySlot.FreeGap,
    onSuggestClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = SuperAgendaPalette.current
    val hours = gap.minutes / 60
    val mins = gap.minutes % 60
    val durationLabel = when {
        hours > 0 && mins > 0 -> "${hours}小时${mins}分空闲"
        hours > 0 -> "${hours}小时空闲"
        else -> "${mins}分钟空闲"
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(p.glassFillTop)
                .border(1.dp, p.glassBorder, CircleShape)
                .clickable(role = Role.Button, onClickLabel = "规划空闲时段", onClick = onSuggestClick)
                .padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(Modifier.size(4.dp).clip(CircleShape).background(p.brand))
                Text(
                    text = "${gap.fromHm}–${gap.toHm} · $durationLabel · 点此交晃儿安排",
                    style = SuperAgendaType.Body11,
                    color = p.ink2,
                )
            }
        }
    }
}

/**
 * 事项列表单卡渲染:完全对齐 Figma `ScheduleCard` (`4545:8215`),无外置纵轨与左侧彩色竖条。
 */
@Composable
internal fun SuperTimelineItemRow(
    node: SuperTimelineNode,
    zone: ZoneId,
    scheduleController: ScheduleController,
    onNodeClick: (SuperTimelineNode) -> Unit,
    onToggleAgendaDone: (AgendaItem) -> Unit,
    onOpenRoute: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val startHm = node.startMs?.let { SuperAgendaModel.formatHm(it, zone) } ?: "待定"

    Box(modifier = modifier.fillMaxWidth()) {
        when (node) {
            is SuperTimelineNode.SystemEvent -> SystemEventCard(
                timeText = startHm,
                event = node.event,
                isPast = node.isPast,
                onClick = { onNodeClick(node) },
            )
            is SuperTimelineNode.Agenda -> {
                val transit = SuperAgendaModel.parseTransit(node.item)
                if (transit != null) {
                    TransitTicketCard(
                        timeText = startHm,
                        item = node.item,
                        transit = transit,
                        zone = zone,
                        isPast = node.isPast,
                        onClick = { onNodeClick(node) },
                    )
                } else {
                    AgendaEventCard(
                        timeText = startHm,
                        item = node.item,
                        remindAtMs = node.remindAtMs,
                        zone = zone,
                        isPast = node.isPast,
                        onClick = { onNodeClick(node) },
                        onToggleDone = { onToggleAgendaDone(node.item) },
                    )
                }
            }
            is SuperTimelineNode.Schedule -> HuangerScheduleCard(
                timeText = startHm,
                plan = node.plan,
                last = node.last,
                isPast = node.isPast,
                canToggle = ScheduleCopy.canToggle(node.plan, scheduleController.snapshot.windows),
                tag = ScheduleCopy.tag(node.plan),
                onClick = { onNodeClick(node) },
                onToggle = { on -> scheduleController.toggle(node.plan, on) },
            )
            is SuperTimelineNode.Group -> HuangerGroupCard(
                timeText = startHm,
                group = node.group,
                isPast = node.isPast,
                onClick = { onNodeClick(node) },
                onMemberClick = { plan -> scheduleController.acting = plan },
            )
            is SuperTimelineNode.Trip -> TripCompactCard(
                timeText = startHm,
                trip = node.trip,
                isPast = node.isPast,
                onClick = { onOpenRoute(node.trip.route.id) },
            )
        }
    }
}

@Composable
private fun SystemEventCard(
    timeText: String,
    event: SystemCalendarEvent,
    isPast: Boolean,
    onClick: () -> Unit,
) {
    val p = SuperAgendaPalette.current
    val sourceText = when (event.source) {
        SystemCalendarSource.DingTalk -> "钉钉日程"
        SystemCalendarSource.Feishu -> "飞书日历"
        SystemCalendarSource.WeWork -> "企微会议"
        SystemCalendarSource.Exchange -> "办公邮箱"
        SystemCalendarSource.Google -> "Google 日历"
        SystemCalendarSource.SystemLocal -> event.calendarDisplayName?.take(8) ?: "手机日历"
    }
    val categoryLabel = if (event.isWorkLayer) "会议" else "日程"
    val endStr = Instant.ofEpochMilli(event.endMs).atZone(ZoneId.systemDefault()).let { "%02d:%02d 结束".format(it.hour, it.minute) }
    val subLine = listOfNotNull(
        event.location?.takeIf { it.isNotBlank() },
        endStr,
        event.description?.lineSequence()?.firstOrNull()?.trim()?.takeIf { it.isNotBlank() }?.take(28),
    ).joinToString(" · ")

    FigmaScheduleCardLayout(
        timeText = timeText,
        categoryGlyph = ScheduleCategoryGlyph.Clock,
        categoryName = categoryLabel,
        statusText = sourceText,
        statusTone = if (isPast) AgendaStatusTagTone.Muted else AgendaStatusTagTone.Normal,
        isDimmed = isPast,
        onClick = onClick,
        onClickLabel = event.title,
    ) {
        Text(
            text = event.title,
            style = SuperAgendaType.Title14,
            color = p.ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (subLine.isNotEmpty()) {
            Text(
                text = subLine,
                style = SuperAgendaType.Body12,
                color = p.ink2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AgendaEventCard(
    timeText: String,
    item: AgendaItem,
    remindAtMs: Long?,
    zone: ZoneId,
    isPast: Boolean,
    onClick: () -> Unit,
    onToggleDone: () -> Unit,
) {
    val p = SuperAgendaPalette.current
    val canCheck = item.status.canChangeTo(AgendaStatus.DONE) && !item.done
    val checkColor by animateColorAsState(if (item.done) p.successText else p.inkMuted, label = "todo-check")

    val isQueue = !item.queueNo.isNullOrBlank() || item.status == AgendaStatus.QUEUED
    val needsPay = item.status == AgendaStatus.AWAITING_PAYMENT

    // 一件事一条:带提醒的日程就是一条「提醒」(铃铛 + 提醒时刻),不再另有一张提醒卡
    val reminding = remindAtMs != null && !item.done && !item.status.terminal
    val glyph = when {
        reminding && !isQueue && !needsPay -> ScheduleCategoryGlyph.Bell
        isQueue || item.kind == AgendaKind.Appointment || item.kind == AgendaKind.Booking -> ScheduleCategoryGlyph.Clock
        item.kind == AgendaKind.Ride || item.kind == AgendaKind.Ticket -> ScheduleCategoryGlyph.Route
        item.kind == AgendaKind.Todo -> ScheduleCategoryGlyph.AgentTask
        else -> ScheduleCategoryGlyph.AgentTask
    }
    val categoryName = when {
        reminding && !isQueue && !needsPay -> "提醒"
        isQueue -> "排队"
        item.kind == AgendaKind.Booking -> "预订"
        item.kind == AgendaKind.Appointment -> "预约"
        item.kind == AgendaKind.Todo -> "任务"
        item.kind == AgendaKind.Ride -> "用车"
        else -> PlanTimeline.kindLabel(item.kind)
    }

    val (statusLabel, statusTone) = when {
        item.done || item.status == AgendaStatus.DONE -> "已完成" to AgendaStatusTagTone.Muted
        item.status == AgendaStatus.CANCELLED -> "已取消" to AgendaStatusTagTone.Muted
        needsPay -> "待付款" to AgendaStatusTagTone.Attention
        item.status == AgendaStatus.READY_TO_USE -> "待使用" to AgendaStatusTagTone.Attention
        isQueue -> (if (!item.queueNo.isNullOrBlank()) "已取号 ${item.queueNo}" else "排队中") to AgendaStatusTagTone.Normal
        item.status == AgendaStatus.PAID -> "已付款" to AgendaStatusTagTone.Normal
        !item.sourceApp.isNullOrBlank() -> "${item.sourceApp!!.take(6)}已约" to AgendaStatusTagTone.Normal
        item.kind == AgendaKind.Todo -> "待办" to AgendaStatusTagTone.Attention
        else -> "待执行" to AgendaStatusTagTone.Normal
    }

    val secondLine = listOfNotNull(
        item.merchant?.takeIf { it.isNotBlank() },
        item.place?.takeIf { it.isNotBlank() },
        item.spec?.takeIf { it.isNotBlank() },
        item.amountCents?.takeIf { it > 0 }?.let { "¥${it / 100}" },
    ).joinToString(" · ").ifEmpty { PlanTimeline.agendaWhen(item, zone) }.let { line ->
        if (!reminding) line else {
            val remind = ai.xianhuang.agent.core.agenda.AgendaReminder.label(item.atMs, remindAtMs!!)
            val at = if (item.atMs == remindAtMs) remind else "$remind ${SuperAgendaModel.formatHm(remindAtMs, zone)}"
            "$at · $line"
        }
    }

    FigmaScheduleCardLayout(
        timeText = timeText,
        categoryGlyph = glyph,
        categoryName = categoryName,
        statusText = statusLabel,
        statusTone = statusTone,
        needsAttentionDot = needsPay,
        isDimmed = isPast || item.done,
        onClick = onClick,
        onClickLabel = item.title,
        modifier = Modifier.testTag("plan-agenda"),
        trailingControl = if (item.kind == AgendaKind.Todo || item.done) {
            {
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(if (item.done) p.successText else Color.Transparent)
                        .border(1.5.dp, checkColor, CircleShape)
                        .then(if (canCheck) Modifier.clickable(role = Role.Checkbox) { onToggleDone() } else Modifier),
                    contentAlignment = Alignment.Center,
                ) {
                    if (item.done) Icon(HuangerIcons.Check, null, Modifier.size(12.dp), tint = Color.White)
                }
            }
        } else null,
    ) {
        Text(
            text = item.title,
            style = SuperAgendaType.Title14.copy(
                textDecoration = if (item.done) TextDecoration.LineThrough else TextDecoration.None,
            ),
            color = if (item.done) p.ink3 else p.ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = secondLine,
            style = SuperAgendaType.Body12,
            color = p.ink2,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 高铁/航班行程票务卡:基于 `ScheduleCard` 母版骨架,保留车次号与双站点结构化展示。 */
@Composable
private fun TransitTicketCard(
    timeText: String,
    item: AgendaItem,
    transit: TransitBadgeInfo,
    zone: ZoneId,
    isPast: Boolean,
    onClick: () -> Unit,
) {
    val p = SuperAgendaPalette.current
    val needsPay = item.status == AgendaStatus.AWAITING_PAYMENT
    val statusText = when {
        needsPay -> "待付款"
        !transit.code.isNullOrBlank() -> transit.code
        else -> "已出票"
    }
    val statusTone = if (needsPay) AgendaStatusTagTone.Attention else AgendaStatusTagTone.Normal

    val foot = listOfNotNull(
        transit.seatOrGate?.takeIf { it.isNotBlank() },
        item.place?.takeIf { it.isNotBlank() },
        item.note?.takeIf { it.isNotBlank() },
    ).joinToString(" · ").ifEmpty { PlanTimeline.agendaWhen(item, zone) }

    FigmaScheduleCardLayout(
        timeText = timeText,
        categoryGlyph = ScheduleCategoryGlyph.Route,
        categoryName = item.sourceApp?.take(4) ?: "行程",
        statusText = statusText,
        statusTone = statusTone,
        needsAttentionDot = needsPay,
        isDimmed = isPast,
        onClick = onClick,
        onClickLabel = item.title,
        modifier = Modifier.testTag("plan-ticket"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = transit.fromStation,
                style = SuperAgendaType.Title14,
                color = p.ink,
                maxLines = 1,
            )
            Text(
                text = "→",
                style = SuperAgendaType.Title14,
                color = p.brand,
            )
            Text(
                text = transit.toStation,
                style = SuperAgendaType.Title14,
                color = p.ink,
                maxLines = 1,
            )
            if (!transit.code.isNullOrBlank() && needsPay) {
                Text(
                    text = transit.code,
                    style = SuperAgendaType.Body12.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold),
                    color = p.ink2,
                )
            }
        }
        Text(
            text = foot,
            style = SuperAgendaType.Body12,
            color = p.ink2,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 晃儿定时提醒 / 自动代办卡片:
 * 完全对标 `07 · 安排` 原型里的「15:30 提醒 · 起来走走，喝杯水 (每天提醒)」与「08:30 代下单 · 点一杯热拿铁 (待执行)」。
 */
@Composable
private fun HuangerScheduleCard(
    timeText: String,
    plan: TriggerDefinition,
    last: TriggerWindow?,
    isPast: Boolean,
    canToggle: Boolean,
    tag: String?,
    onClick: () -> Unit,
    onToggle: (Boolean) -> Unit,
) {
    val p = SuperAgendaPalette.current
    val isReminder = plan.reminderText != null
    val title = plan.reminderText ?: plan.goal
    val categoryGlyph = if (isReminder) ScheduleCategoryGlyph.Bell else ScheduleCategoryGlyph.Spark
    val categoryName = if (isReminder) "提醒" else "晃儿自动"

    val (statusLabel, statusTone) = when {
        !plan.enabled -> "已暂停" to AgendaStatusTagTone.Muted
        tag != null -> (if (isReminder && tag == "每天") "每天提醒" else tag) to AgendaStatusTagTone.Normal
        else -> "待执行" to AgendaStatusTagTone.Normal
    }

    val rawSchedule = ScheduleCopy.schedule(plan, last)
        .replace(" (${ZoneId.systemDefault().id})", "")
        .replace(" (Asia/Shanghai)", "")
    val descLine = buildString {
        append(rawSchedule)
        val lastText = ScheduleCopy.last(plan, last)
        if (lastText.isNotBlank() && last != null) {
            append(" · ").append(lastText)
        }
    }

    FigmaScheduleCardLayout(
        timeText = timeText,
        categoryGlyph = categoryGlyph,
        categoryName = categoryName,
        statusText = statusLabel,
        statusTone = statusTone,
        statusTagModifier = if (tag != null) Modifier.testTag("plan-repeat-tag") else Modifier,
        isDimmed = isPast && !plan.enabled,
        onClick = onClick,
        onClickLabel = title,
        trailingControl = if (!canToggle) null else {
            {
                Switch(
                    checked = plan.enabled,
                    onCheckedChange = onToggle,
                    enabled = canToggle,
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = p.brand,
                        checkedThumbColor = Color.White,
                        checkedBorderColor = p.brand,
                        uncheckedTrackColor = p.cardSubtle,
                        uncheckedThumbColor = p.ink3,
                        uncheckedBorderColor = p.divider,
                    ),
                )
            }
        },
    ) {
        Text(
            text = title,
            style = SuperAgendaType.Title14,
            color = p.ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = descLine,
            style = SuperAgendaType.Body12,
            color = p.ink2,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun HuangerGroupCard(
    timeText: String,
    group: ScheduleGroup,
    isPast: Boolean,
    onClick: () -> Unit,
    onMemberClick: (TriggerDefinition) -> Unit,
) {
    val p = SuperAgendaPalette.current
    val title = ScheduleGroups.title(group)
    val isCycle = ScheduleGroups.isCycleCare(group.group)
    FigmaScheduleCardLayout(
        timeText = timeText,
        categoryGlyph = if (isCycle) ScheduleCategoryGlyph.Bell else ScheduleCategoryGlyph.Spark,
        categoryName = if (isCycle) "节律关怀" else "自动跟进",
        statusText = if (group.enabled) "跟进中" else "已结束",
        statusTone = if (group.enabled) AgendaStatusTagTone.Normal else AgendaStatusTagTone.Muted,
        isDimmed = isPast,
        onClick = onClick,
        onClickLabel = title,
        modifier = Modifier.testTag("plan-group"),
    ) {
        Text(
            text = title,
            style = SuperAgendaType.Title14,
            color = p.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        group.members.forEach { m ->
            Text(
                text = ScheduleGroups.memberLine(m),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button, onClickLabel = ScheduleGroups.memberLabel(m.plan)) { onMemberClick(m.plan) }
                    .padding(vertical = 1.dp)
                    .testTag("plan-group-member"),
                style = SuperAgendaType.Body12,
                color = if (m.plan.enabled) p.ink2 else p.ink3,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 同行路线卡:对标 `07 · 安排` 原型「14:00 路线 · 街区小展 → 树下咖啡 → 巷口家常菜」。 */
@Composable
private fun TripCompactCard(
    timeText: String,
    trip: TripItem,
    isPast: Boolean,
    onClick: () -> Unit,
) {
    val p = SuperAgendaPalette.current
    val r = trip.route
    val badgeText = if (trip.draft) "草稿" else (BizCopy.tripBadge(trip) ?: "同行路线")
    val badgeTone = if (trip.draft) AgendaStatusTagTone.Attention else AgendaStatusTagTone.Normal
    val sub = listOfNotNull(
        r.nodes.size.takeIf { it > 0 }?.let { "${it}站" },
        r.cityName?.takeIf { it.isNotBlank() },
        r.meetingName?.takeIf { it.isNotBlank() },
    ).joinToString(" · ")

    FigmaScheduleCardLayout(
        timeText = timeText,
        categoryGlyph = ScheduleCategoryGlyph.Route,
        categoryName = "路线",
        statusText = badgeText,
        statusTone = badgeTone,
        isDimmed = isPast,
        onClick = onClick,
        onClickLabel = r.title,
    ) {
        Text(
            text = r.title,
            style = SuperAgendaType.Title14,
            color = p.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (sub.isNotEmpty()) {
            Text(
                text = sub,
                style = SuperAgendaType.Body12,
                color = p.ink2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun MicroSourcePill(text: String, accent: Color) {
    val p = SuperAgendaPalette.current
    val tone = if (accent == p.brand) AgendaStatusTagTone.Attention else AgendaStatusTagTone.Normal
    AgendaStatusTag(text = text, tone = tone)
}

internal fun accentColorForNode(node: SuperTimelineNode, p: SuperAgendaPalette): Color = when (node) {
    is SuperTimelineNode.Schedule, is SuperTimelineNode.Group -> p.brand
    is SuperTimelineNode.SystemEvent -> if (node.event.isWorkLayer) p.work else p.personal
    is SuperTimelineNode.Agenda -> when {
        SuperTimelineNode.isWorkApp(node.item.sourceApp) -> p.work
        node.item.kind == AgendaKind.Ticket || node.item.kind == AgendaKind.Ride -> p.personal
        else -> p.brand
    }
    is SuperTimelineNode.Trip -> p.personal
}

internal fun sourceBadgeForNode(node: SuperTimelineNode): String? = when (node) {
    is SuperTimelineNode.SystemEvent -> when (node.event.source) {
        SystemCalendarSource.DingTalk -> "钉钉"
        SystemCalendarSource.Feishu -> "飞书"
        SystemCalendarSource.WeWork -> "企业微信"
        SystemCalendarSource.Exchange -> "邮箱日历"
        SystemCalendarSource.Google -> "Google"
        SystemCalendarSource.SystemLocal -> node.event.calendarDisplayName ?: "手机日历"
    }
    is SuperTimelineNode.Agenda -> node.item.sourceApp ?: PlanTimeline.kindLabel(node.item.kind)
    is SuperTimelineNode.Schedule -> tr(R.string.plans_view_repeating)
    is SuperTimelineNode.Group -> "自动跟进"
    is SuperTimelineNode.Trip -> "路线"
}
