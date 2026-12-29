package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.ui.components.shapeClickable
import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.trigger.CONDITION_COOLDOWN
import ai.xianhuang.agent.core.trigger.CONDITION_NOT_MET
import ai.xianhuang.agent.core.trigger.ConditionNotify
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import ai.xianhuang.agent.core.trigger.TriggerWindow
import ai.xianhuang.agent.core.trigger.TriggerWindowState
import ai.xianhuang.agent.core.trigger.canToggle
import ai.xianhuang.agent.core.trigger.rescheduledTo
import ai.xianhuang.agent.core.trigger.upcoming
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.i18n.trPlural
import ai.xianhuang.agent.i18n.uiLocale
import ai.xianhuang.agent.task.ExactAlarmGuide
import ai.xianhuang.agent.task.TriggerRuntime
import ai.xianhuang.agent.ui.components.DateTimePick
import ai.xianhuang.agent.ui.components.XhDateTimePickerDialog
import ai.xianhuang.agent.ui.components.XhPickerColors
import ai.xianhuang.agent.ui.components.rememberNowMs
import ai.xianhuang.agent.ui.theme.HuangerIcons
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import ai.xianhuang.agent.ui.components.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle

/**
 * 定时任务里每一条的文字(纯函数):重复规则与下次时间、上次结果、能不能再打开。
 * 页面只读 `TriggerRuntime` 的账本,这里不碰存储。
 */
object ScheduleCopy {
    private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    fun time(ms: Long): String = TIME.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

    /** 改时间输入框里的本地时间;认不出为 null。 */
    fun parse(value: String): Long? = runCatching {
        LocalDateTime.parse(value.trim(), TIME).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }.getOrNull()

    /**
     * 开关能不能拨:与引擎 [ai.xianhuang.agent.core.trigger.TriggerEngine.setEnabled] 同一判据——开着的总能停;
     * 停着的看这一时段跑过没有。一次性计划手动「立即执行」只记在别的时段,不算占用,仍能重新打开(移植上游 Mika #614)。
     */
    fun canToggle(plan: TriggerDefinition, windows: List<TriggerWindow>): Boolean = plan.canToggle(windows)

    fun repeat(plan: TriggerDefinition): String = when {
        plan.calendarTime != null -> {
            val days = if (plan.calendarDays.isEmpty()) tr(R.string.plans_every_day) else plan.calendarDays.joinToString(tr(R.string.list_sep)) {
                if (it in 1..7) DayOfWeek.of(it).getDisplayName(TextStyle.SHORT, uiLocale()) else "?"
            }
            "$days ${plan.calendarClocks().joinToString(tr(R.string.list_sep))} (${plan.calendarZone})"
        }
        plan.intervalMs != null -> trPlural(R.plurals.plans_every_minutes, (plan.intervalMs!! / 60_000).toInt())
        else -> tr(R.string.plans_once)
    }

    /**
     * 时间线上循环任务卡的小标签:每天、工作日、周末、每周几(几天就列几天)、每 N 分钟 / 小时 / 天、每周;
     * 一次性的没有标签(null);认不出的间隔退回一个通用的「重复」。定时任务没有按月的规则,所以没有「每月几号」。
     */
    fun tag(plan: TriggerDefinition): String? {
        if (plan.calendarTime != null) {
            val days = plan.calendarDays.distinct().sorted()
            return when {
                days.isEmpty() || days.size == 7 -> tr(R.string.plans_every_day)
                days == listOf(1, 2, 3, 4, 5) -> tr(R.string.plans_tag_weekdays)
                days == listOf(6, 7) -> tr(R.string.plans_tag_weekends)
                else -> tr(R.string.plans_tag_weekly, days.joinToString(tr(R.string.list_sep)) {
                    DayOfWeek.of(it).getDisplayName(TextStyle.SHORT, uiLocale())
                })
            }
        }
        val ms = plan.intervalMs ?: return null
        val minutes = ms / 60_000
        return when {
            ms % 60_000 != 0L || minutes <= 0 || minutes > Int.MAX_VALUE -> tr(R.string.plans_tag_repeat)
            minutes == 7 * DAY_MINUTES -> tr(R.string.plans_tag_every_week)
            minutes == DAY_MINUTES -> tr(R.string.plans_every_day)
            minutes % DAY_MINUTES == 0L -> trPlural(R.plurals.plans_tag_every_days, (minutes / DAY_MINUTES).toInt())
            minutes % 60 == 0L -> trPlural(R.plurals.plans_tag_every_hours, (minutes / 60).toInt())
            else -> trPlural(R.plurals.plans_every_minutes, minutes.toInt())
        }
    }

    private const val DAY_MINUTES = 24 * 60L

    private fun status(plan: TriggerDefinition, last: TriggerWindow?): String = when {
        plan.enabled -> tr(R.string.drawer_running)
        last?.state == TriggerWindowState.Delivered -> tr(R.string.plans_done)
        last?.state == TriggerWindowState.Skipped -> tr(R.string.plans_checked)
        last?.state == TriggerWindowState.Failed -> tr(R.string.plans_check_failed)
        last?.state == TriggerWindowState.Unknown -> tr(R.string.plans_result_pending)
        else -> tr(R.string.chat_paused)
    }

    /** 第二行:重复规则与下次时间(停用的写状态);带条件的写明条件。 */
    fun schedule(plan: TriggerDefinition, last: TriggerWindow?): String {
        val repeat = repeat(plan)
        val whenText = if (plan.enabled) tr(R.string.plans_next, repeat, time(plan.nextAtMs)) else "$repeat · ${status(plan, last)}"
        return plan.conditionGoal?.let {
            tr(if (plan.notifyWhen == ConditionNotify.EachTimeMet) R.string.plans_condition_each else R.string.plans_condition, it, whenText)
        } ?: whenText
    }

    /** 第三行:上次时间、结果;那次检查记下了值时一起显示(检查失败、结果未知的那一次没有值,不拿更早的充数)。 */
    fun last(plan: TriggerDefinition, w: TriggerWindow?): String {
        if (w == null) return tr(R.string.plans_never_run)
        val value = plan.lastValue?.takeIf { w.state in setOf(TriggerWindowState.Skipped, TriggerWindowState.ActionDispatched, TriggerWindowState.Delivered) }
        return if (value != null) tr(R.string.plans_last_value, time(w.dueAtMs), window(w), value)
        else tr(R.string.plans_last, time(w.dueAtMs), window(w))
    }

    private fun window(w: TriggerWindow): String = when (w.state) {
        TriggerWindowState.Delivered -> tr(R.string.plans_delivered)
        TriggerWindowState.Skipped -> when (w.reason) {
            CONDITION_NOT_MET -> tr(R.string.plans_not_met)
            CONDITION_COOLDOWN -> tr(R.string.plans_cooldown)
            else -> tr(R.string.plans_unchanged)
        }
        TriggerWindowState.Failed -> tr(R.string.plans_check_failed)
        TriggerWindowState.Unknown -> tr(R.string.plans_result_pending)
        TriggerWindowState.Claimed, TriggerWindowState.Dispatched, TriggerWindowState.ActionDispatched -> tr(R.string.plans_running_now)
    }
}

/**
 * 定时任务的读与改(安排页的时间线和「重复的」共用):读 `TriggerRuntime` 的账本,改完让调度器重新布置系统闹钟并重读;
 * 点一条升起的操作面板、改时间、删除确认的状态也在这里。
 */
@Stable
internal class ScheduleController(private val context: Context) {
    var snapshot by mutableStateOf(TriggerRuntime.snapshot(context))
        private set
    var exact by mutableStateOf(TriggerRuntime.canScheduleExactly(context))
        private set
    var acting by mutableStateOf<TriggerDefinition?>(null)
    var editing by mutableStateOf<TriggerDefinition?>(null)
    var deleting by mutableStateOf<TriggerDefinition?>(null)
    /** 点了一组(外卖跟进)升起的面板、整组删除确认。 */
    var actingGroup by mutableStateOf<ScheduleGroup?>(null)
    var deletingGroup by mutableStateOf<ScheduleGroup?>(null)
    var error by mutableStateOf<String?>(null)

    /** 从系统设置回来时重读:刚开了权限,提示就该消失;别处(对话里)改过的计划也一起刷新。 */
    fun reload() {
        exact = TriggerRuntime.canScheduleExactly(context)
        snapshot = TriggerRuntime.snapshot(context)
    }

    fun act(block: () -> Unit) {
        runCatching { block(); snapshot = TriggerRuntime.snapshot(context); error = null }
            .onFailure { error = it.message ?: tr(R.string.op_failed) }
    }

    fun toggle(plan: TriggerDefinition, on: Boolean) = act { ai.xianhuang.agent.task.CycleCareUserEdits.setEnabled(context, plan.id, on) }

    /** 整组删除(同 [TriggerRuntime.remove],删完重新布置系统闹钟)。 */
    fun removeGroup(group: String) = act { ai.xianhuang.agent.task.CycleCareUserEdits.removeGroup(context, group) }

    fun openAlarmSettings() = act { ai.xianhuang.agent.settings.SettingsJumpActivity.openExactAlarm(context) }

    fun lastOf(plan: TriggerDefinition): TriggerWindow? = snapshot.windows.filter { it.triggerId == plan.id }.maxByOrNull { it.dueAtMs }
}

@Composable
internal fun rememberScheduleController(): ScheduleController {
    val context = LocalContext.current
    val c = remember { ScheduleController(context) }
    LifecycleResumeEffect(c) {
        c.reload()
        onPauseOrDispose {}
    }
    return c
}

/** 操作面板(看对话、立即执行、改时间、删除)和改时间、删除确认两个对话框。 */
@Composable
internal fun ScheduleDialogs(c: ScheduleController, onOpenConversation: (String) -> Unit,
    onOpenConversationAt: (String, String?) -> Unit = { id, _ -> onOpenConversation(id) }) {
    val context = LocalContext.current
    c.acting?.let { plan ->
        ScheduleSheet(plan.reminderText ?: plan.goal, onDismiss = { c.acting = null }, actions = listOf(
            // 定位到建这条计划的那一轮(0.7.2.1:重复的也记 sourceRun),再按原文、这个计划最近一次
            tr(R.string.plans_open_chat) to { onOpenConversationAt(plan.threadId, ai.xianhuang.agent.ui.ChatFocus.plan(plan)) },
            tr(R.string.plans_run_now) to { c.act { TriggerRuntime.runNow(context, plan.id) } },
            tr(R.string.plans_edit_time) to { c.editing = plan },
        ) + pastRuns(context, plan.id).map { chat ->
            // 周期任务每次新开的对话(最近 5 次):点开就是那一次
            "${tr(R.string.plans_past_runs)} · ${chat.title}" to { onOpenConversation(chat.conversationId) }
        }, destructive = tr(R.string.confirm_delete) to { c.deleting = plan })
    }
    c.actingGroup?.let { g ->
        ScheduleSheet(ScheduleGroups.title(g), onDismiss = { c.actingGroup = null }, actions = listOf(
            tr(R.string.plans_open_chat) to { onOpenConversationAt(g.threadId, ai.xianhuang.agent.ui.ChatFocus.plans(g.members.map { it.plan })) },
        ) + g.members.map { m -> ScheduleGroups.memberLabel(m.plan) to { c.acting = m.plan } },
            destructive = tr(R.string.plans_group_delete) to { c.deletingGroup = g })
    }
    c.deletingGroup?.let { g ->
        AlertDialog(
            onDismissRequest = { c.deletingGroup = null },
            containerColor = XhColors.Surface,
            title = { Text(tr(R.string.plans_group_delete_title), style = XhType.Title) },
            text = { Text(ScheduleGroups.title(g) + "\n" + tr(R.string.plans_group_delete_body), style = XhType.Body) },
            confirmButton = { TextButton({ c.removeGroup(g.group); c.deletingGroup = null }) { Text(tr(R.string.confirm_delete), color = XhColors.Danger) } },
            dismissButton = { TextButton({ c.deletingGroup = null }) { Text(tr(R.string.cancel), color = XhColors.Text2) } },
        )
    }
    c.editing?.let { plan ->
        EditTimeDialog(plan, onDismiss = { c.editing = null }) { at ->
            if (at == null || at <= System.currentTimeMillis()) c.error = tr(R.string.plans_need_future)
            else { c.act { ai.xianhuang.agent.task.CycleCareUserEdits.reschedule(context, plan.id, at) }; c.editing = null }
        }
    }
    c.deleting?.let { plan ->
        AlertDialog(
            onDismissRequest = { c.deleting = null },
            containerColor = XhColors.Surface,
            title = { Text(tr(R.string.plans_delete_title), style = XhType.Title) },
            text = { Text(plan.goal, style = XhType.Body) },
            confirmButton = { TextButton({ c.act { ai.xianhuang.agent.task.CycleCareUserEdits.remove(context, plan.id) }; c.deleting = null }) { Text(tr(R.string.confirm_delete), color = XhColors.Danger) } },
            dismissButton = { TextButton({ c.deleting = null }) { Text(tr(R.string.cancel), color = XhColors.Text2) } },
        )
    }
}

/**
 * 安排页「重复的」:已保存的定时任务,分「进行中」「已停用」两段,每条一张白卡三行(做什么、重复规则与下次、上次结果),
 * 右边开关即暂停与恢复;点一张升起操作面板(看对话、立即执行、改时间、删除)。控制器和对话框由 [PlanScreen] 和时间线共用。
 */
@Composable
internal fun RepeatingSchedules(c: ScheduleController) {
    var running by rememberSaveable { mutableStateOf(true) }
    val snapshot = c.snapshot
    // 同组的(外卖跟进)合成一张卡:还有开着的成员就放「进行中」;两段的数字按卡数
    val (singles, groups) = ScheduleGroups.split(PlanTimeline.schedules(snapshot.triggers, snapshot.windows))
    val (on, off) = (singles + groups.map { PlanEntry.Group(it) }).sortedBy { it.atMs }.partition {
        when (it) { is PlanEntry.Group -> it.group.enabled; is PlanEntry.Schedule -> it.plan.enabled; else -> false }
    }
    val shown = if (running) on else off
    LazyColumn(
        Modifier.fillMaxSize().testTag("plan-schedules"),
        contentPadding = PaddingValues(start = XhSpace.Page, end = XhSpace.Page, top = XhSpace.Sm, bottom = XhSpace.Xl),
        verticalArrangement = Arrangement.spacedBy(XhSpace.Md),
    ) {
        if (!c.exact) item(key = "alarm") { AlarmCard(c::openAlarmSettings) }
        item(key = "segments") {
            Row(horizontalArrangement = Arrangement.spacedBy(XhSpace.Sm)) {
                XhChip(tr(R.string.plans_running_n, on.size), running, { running = true }, Modifier.testTag("plans-segment-running"))
                XhChip(tr(R.string.plans_stopped_n, off.size), !running, { running = false }, Modifier.testTag("plans-segment-stopped"))
            }
        }
        c.error?.let { e -> item(key = "error") { Text(e, style = XhType.Hint.copy(color = XhColors.Danger)) } }
        if (shown.isEmpty()) {
            item(key = "empty") {
                EmptyState(
                    if (snapshot.triggers.isEmpty()) tr(R.string.plans_empty)
                    else if (running) tr(R.string.plans_none_running) else tr(R.string.plans_none_stopped),
                )
            }
        } else {
            items(shown, key = { it.key }) { e ->
                when (e) {
                    is PlanEntry.Group -> ScheduleGroupCard(e.group, onClick = { c.actingGroup = e.group }, onMember = { c.acting = it })
                    is PlanEntry.Schedule -> ScheduleCard(e.plan, e.last, ScheduleCopy.canToggle(e.plan, snapshot.windows), onClick = { c.acting = e.plan }) { v -> c.toggle(e.plan, v) }
                    else -> Unit
                }
            }
        }
        item(key = "footer") { Text(tr(R.string.plans_footer), Modifier.padding(horizontal = XhSpace.Xs), style = XhType.Hint) }
    }
}

/** 没开准时闹钟:16dp 纯色卡片,写明后果,右边标准按钮「去开启」。 */
@Composable
internal fun AlarmCard(onOpen: () -> Unit) {
    val p = SuperAgendaPalette.current
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier.fillMaxWidth()
            .agendaShadow(16.dp, p.shadowCard, dy = 2.dp, blur = 10.dp)
            .background(p.card, shape)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("plans-alarm"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(36.dp).background(p.brandSoft, CircleShape), contentAlignment = Alignment.Center) {
            Icon(HuangerIcons.Alarm, null, Modifier.size(18.dp), tint = p.brand)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(ExactAlarmGuide.TITLE, style = SuperAgendaType.Title14, color = p.ink)
            Text(tr(R.string.plans_alarm_body), style = SuperAgendaType.Body12, color = p.ink2)
        }
        AgendaActionButton(text = tr(R.string.turn_on_go), onClick = onOpen, kind = AgendaButtonKind.Primary, size = AgendaButtonSize.Medium)
    }
}

/** 一条定时任务:白卡,左边三行,右边开关(一次性做完的灰掉)。[tag] 不为空时标题后面挂一个小标签(时间线上写「每天」「每周三」)。 */
@Composable
internal fun ScheduleCard(plan: TriggerDefinition, last: TriggerWindow?, canToggle: Boolean, onClick: () -> Unit, tag: String? = null, onToggle: (Boolean) -> Unit) {
    val title = plan.reminderText ?: plan.goal
    Row(
        Modifier.fillMaxWidth().background(XhColors.Surface, RoundedCornerShape(XhRadius.Lg))
            .shapeClickable(RoundedCornerShape(XhRadius.Lg), role = Role.Button, onClickLabel = title, onClick = onClick)
            .padding(start = XhSpace.Lg, end = XhSpace.Md, top = XhSpace.Md, bottom = XhSpace.Md),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(XhSpace.Md),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            if (tag == null) Text(title, style = XhType.Body.copy(fontWeight = FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
            else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(XhSpace.Xs)) {
                Text(title, Modifier.weight(1f, fill = false), style = XhType.Body.copy(fontWeight = FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
                XhTag(tag, Modifier.testTag("plan-repeat-tag"))
            }
            Text(ScheduleCopy.schedule(plan, last), style = XhType.Caption, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                ScheduleCopy.last(plan, last),
                style = XhType.Hint.copy(color = if (last?.state == TriggerWindowState.Delivered) XhColors.Success else XhColors.Text3),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        // 明显的「更多」:改时间、删除都在点开的面板里,不用猜整张卡能点(XH4-005)
        androidx.compose.material3.IconButton(onClick, Modifier.size(32.dp).testTag("plan-more-${plan.id}")) {
            Icon(HuangerIcons.More, tr(R.string.plans_more_actions, title), Modifier.size(18.dp), tint = XhColors.Text3)
        }
        Switch(
            plan.enabled, onToggle, enabled = canToggle,
            colors = SwitchDefaults.colors(
                checkedTrackColor = XhColors.Brand, checkedThumbColor = XhColors.Inverse, checkedBorderColor = XhColors.Brand,
                uncheckedTrackColor = XhColors.SoftButton, uncheckedThumbColor = XhColors.Inverse, uncheckedBorderColor = XhColors.Line,
            ),
        )
    }
}

/**
 * 同组的几条定时任务(外卖跟进:查单、问反馈)合成的一张白卡:标题「外卖跟进 · 店名」,下面每条一行(叫什么、时间、上次结果)。
 * 点卡升起整组的面板(看对话、单条操作、删除整组);点某一行直接升起那一条的面板。
 */
@Composable
internal fun ScheduleGroupCard(g: ScheduleGroup, onClick: () -> Unit, onMember: (TriggerDefinition) -> Unit) {
    val title = ScheduleGroups.title(g)
    Column(
        Modifier.fillMaxWidth().background(XhColors.Surface, RoundedCornerShape(XhRadius.Lg))
            .shapeClickable(RoundedCornerShape(XhRadius.Lg), role = Role.Button, onClickLabel = title, onClick = onClick)
            .padding(start = XhSpace.Lg, end = XhSpace.Md, top = XhSpace.Md, bottom = XhSpace.Md)
            .testTag("plan-group"),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(title, style = XhType.Body.copy(fontWeight = FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
        g.members.forEach { m ->
            Text(
                ScheduleGroups.memberLine(m),
                Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = ScheduleGroups.memberLabel(m.plan)) { onMember(m.plan) }
                    .testTag("plan-group-member"),
                style = XhType.Caption.copy(color = if (m.plan.enabled) XhColors.Text2 else XhColors.Text3),
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 点一条升起的操作面板:标题一行,几行操作,最后红字删除。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ScheduleSheet(title: String, onDismiss: () -> Unit, actions: List<Pair<String, () -> Unit>>, destructive: Pair<String, () -> Unit>) {
    val p = SuperAgendaPalette.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = p.card,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = XhSpace.Sm)) {
            Text(title, Modifier.padding(horizontal = XhSpace.Page, vertical = XhSpace.Xs), style = SuperAgendaType.Body12, color = p.ink2, maxLines = 2, overflow = TextOverflow.Ellipsis)
            (actions + destructive).forEachIndexed { i, (label, run) ->
                if (i > 0) HorizontalDivider(Modifier.padding(horizontal = XhSpace.Page), thickness = 0.6.dp, color = p.divider)
                Text(
                    label,
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button) { run(); onDismiss() }
                        .padding(horizontal = XhSpace.Page, vertical = 15.dp),
                    style = SuperAgendaType.Body14,
                    color = if (i == actions.size) p.badgeRed else p.ink,
                )
            }
        }
    }
}

/**
 * 改下次时间:通用的日期时间选择器([XhDateTimePickerDialog]),不早于现在;下面列出改完后的接下来 3 次。
 * 颜色取安排页的色板([SuperAgendaPalette],跟设置里的深浅色),不写死浅色白底。
 */
@Composable
private fun EditTimeDialog(plan: TriggerDefinition, onDismiss: () -> Unit, onSave: (Long?) -> Unit) {
    val p = SuperAgendaPalette.current
    val now = rememberNowMs()
    // 原定时间已经过了(停用后再改)就从下一个整点起选
    val initial = remember(plan.id) { plan.nextAtMs.takeIf { it > now } ?: DateTimePick.nextHour(now, ZoneId.systemDefault()) }
    XhDateTimePickerDialog(
        title = tr(R.string.plans_edit_title),
        initialMs = initial,
        minMs = now,
        onDismiss = onDismiss,
        onConfirm = { at -> onSave(at) },
        colors = schedulePickerColors(p),
        confirmLabel = tr(R.string.save),
    ) { at ->
        if (at > System.currentTimeMillis()) {
            Column(Modifier.fillMaxWidth().testTag("plans-edit-preview")) {
                Text(tr(R.string.plans_preview), style = XhType.Hint.copy(color = p.ink3))
                upcoming(plan.rescheduledTo(at), at, 3).forEachIndexed { i, t ->
                    Text("${i + 1}  ${ScheduleCopy.time(t)}", style = XhType.Hint.copy(color = p.ink2))
                }
            }
        }
    }
}

/** 安排页里的选择器颜色:跟页面同一套深浅色板。 */
internal fun schedulePickerColors(p: SuperAgendaPalette): XhPickerColors = XhPickerColors(
    container = p.card, text = p.ink, textDim = p.ink2, textOff = p.inkMuted, band = p.cardSubtle, accent = p.brand,
)

/** 这条安排历次执行新开的对话(最近 5 次,新的在前;已删的不列),见 PlanChats。 */
internal fun pastRuns(context: android.content.Context, triggerId: String): List<ai.xianhuang.agent.core.trigger.PlanChat> = runCatching {
    val conversations = ai.xianhuang.agent.chat.ConversationStore.shared(context)
    ai.xianhuang.agent.core.trigger.PlanChats.forPlan(TriggerRuntime.ledger(context).chats(), triggerId) {
        conversations.turns(it, includeRunning = true).isNotEmpty()
    }.take(5)
}.getOrDefault(emptyList())
