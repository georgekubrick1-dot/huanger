package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.usage.TokenBudgetLimits
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.i18n.trPlural
import ai.xianhuang.agent.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import ai.xianhuang.agent.settings.FeatureFlags
import ai.xianhuang.agent.settings.ThemeMode
import ai.xianhuang.agent.ui.components.HuangerSwitch
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import ai.xianhuang.agent.i18n.AppLanguage
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.xianhuang.agent.capsule.CapsuleMode
import ai.xianhuang.agent.core.shell.BuiltinShellStatus
import ai.xianhuang.agent.settings.ChannelRow
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.settings.Problem
import ai.xianhuang.agent.settings.SystemStatus
import ai.xianhuang.agent.settings.notificationOverview
import ai.xianhuang.agent.task.ParallelLimit
import ai.xianhuang.agent.ui.components.FooterNote
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.GroupLabel
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.PageScaffold
import ai.xianhuang.agent.ui.components.RadioRow
import ai.xianhuang.agent.ui.components.RowChevron
import ai.xianhuang.agent.ui.components.RowValue
import ai.xianhuang.agent.ui.components.TileTone
import ai.xianhuang.agent.ui.components.ValueTone
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import ai.xianhuang.agent.core.cap.phone.OperatingPace

// ---------- 手机操作 ----------

/** 设置 › 手机操作:权限与配对的状态,以及重新配对、解除配对。点哪一项的处理方式和从前一样,交给 [onProblem]。 */
@Composable
fun PhoneOpsScreen(
    status: SystemStatus,
    androidRelease: String,
    onProblem: (Problem) -> Unit,
    onRepair: () -> Unit,
    onUnpair: () -> Unit,
    onBack: () -> Unit,
    onAllowCalendar: () -> Unit = {},
    /** 和对话页发送前同一份检查(#24);这页只看手机操作那几项。 */
    check: Prerequisites.Check = Prerequisites.check(status, hasMainModel = true),
) {
    var confirmUnpair by remember { mutableStateOf(false) }
    val localTcp = status.sdkInt < 31 || status.helperRestart == ai.xianhuang.agent.core.shell.HelperRestart.LocalTcp
    PageScaffold(stringResource(R.string.settings_phone_ops), onBack) {
        GroupLabel(stringResource(R.string.settings_status))
        GroupCard {
            val (a11yText, a11yTone) = StatusCopy.accessibilityValue(status.accessibility)
            ListRow(
                HuangerIcons.Hand, stringResource(R.string.settings_a11y), stringResource(R.string.settings_a11y_sub), first = true,
                onClick = check.problems.firstOrNull { it is Problem.Accessibility }?.let { { onProblem(it) } },
            ) { RowValue(a11yText, a11yTone) }
            // TCP 助手可单独连接;完整副屏自动化是否可用由系统版本一行说明。
            if (status.sdkInt >= 29) {
                val helper = status.builtinShell
                val (hText, hTone) = PhoneSetupCopy.statusValue(helper)
                val reconnect = PhoneSetupCopy.canReconnect(helper)
                ListRow(
                    HuangerIcons.Link, PhoneSetupCopy.ROW_TITLE,
                    if (reconnect && helper is BuiltinShellStatus.Failed) PhoneSetupCopy.failure(helper.reason).title
                    else PhoneSetupCopy.statusLine(helper, status.usbDebugging),
                    onClick = { onProblem(Problem.PhoneHelper(helper)) },
                ) { if (reconnect) RowValue(PhoneSetupCopy.RECONNECT, ValueTone.Link) else RowValue(hText, hTone) }
            }
            val tooOld = status.sdkInt < Prerequisites.MIN_SDK
            val focusWarning = Problem.FocusMayLeak in check.problems
            ListRow(
                HuangerIcons.Phone, stringResource(R.string.settings_system_version),
                if (focusWarning) stringResource(R.string.settings_android_focus, androidRelease) else stringResource(R.string.settings_android, androidRelease),
                onClick = when {
                    tooOld -> ({ onProblem(Problem.SystemTooOld) })
                    focusWarning -> ({ onProblem(Problem.FocusMayLeak) })
                    else -> null
                },
            ) {
                when {
                    tooOld -> RowValue(stringResource(R.string.pill_unsupported), ValueTone.Bad)
                    focusWarning -> RowValue(stringResource(R.string.pill_available), ValueTone.Plain)
                    else -> RowValue(stringResource(R.string.settings_meets), ValueTone.Ok)
                }
            }
            ListRow(
                HuangerIcons.Clock, stringResource(R.string.settings_calendar), stringResource(R.string.settings_calendar_sub),
                onClick = if (status.calendarAllowed) null else onAllowCalendar,
            ) {
                if (status.calendarAllowed) RowValue(stringResource(R.string.settings_allowed), ValueTone.Ok)
                else RowValue(stringResource(R.string.allow), ValueTone.Link)
            }
        }
        if (status.sdkInt >= 29) {
            GroupLabel(stringResource(R.string.phone_channel))
            GroupCard {
                ListRow(HuangerIcons.Link,
                    if (localTcp) stringResource(R.string.phone_local_tcp_title) else PhoneSetupCopy.REPAIR,
                    if (localTcp) stringResource(R.string.phone_local_tcp_port) else PhoneSetupCopy.REPAIR_SUBTITLE,
                    first = true, onClick = onRepair) {
                    RowChevron()
                }
                val paired = status.builtinShell != BuiltinShellStatus.NotPaired
                ListRow(
                    HuangerIcons.Close,
                    if (localTcp) stringResource(R.string.phone_local_tcp_disconnect) else PhoneSetupCopy.UNPAIR,
                    if (localTcp) stringResource(R.string.phone_local_tcp_disconnect_body) else PhoneSetupCopy.UNPAIR_SUBTITLE,
                    titleColor = if (paired) HuangerTheme.colors.bad else HuangerTheme.colors.ink3,
                    tone = if (paired) TileTone.Bad else TileTone.Neutral,
                    onClick = if (paired) ({ confirmUnpair = true }) else null,
                )
            }
            FooterNote(PhoneSetupCopy.usageNote(status.helperRestart))
        }
    }
    if (confirmUnpair) {
        AlertDialog(
            onDismissRequest = { confirmUnpair = false },
            title = { Text(if (localTcp) stringResource(R.string.phone_local_tcp_disconnect) else PhoneSetupCopy.UNPAIR_TITLE) },
            text = { Text(if (localTcp) stringResource(R.string.phone_local_tcp_disconnect_body) else PhoneSetupCopy.UNPAIR_BODY) },
            confirmButton = {
                TextButton({ confirmUnpair = false; onUnpair() }) { Text(if (localTcp) stringResource(R.string.phone_local_tcp_disconnect) else PhoneSetupCopy.UNPAIR_CONFIRM, color = HuangerTheme.colors.bad) }
            },
            dismissButton = { TextButton({ confirmUnpair = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

// ---------- 通知 ----------

/**
 * 设置 › 通知:只看状态、去系统里改。顶上是 App 通知总开关,下面三个任务通知频道和「安排提醒」各一行(什么时候发 + 现在会不会弹出),
 * 点哪一行都由 [onFix] 打开对应的系统设置页(总开关没开时先请求权限或打开应用通知页)。
 */
@Composable
fun NotificationsScreen(status: SystemStatus, onFix: (Fix) -> Unit, onBack: () -> Unit) {
    val o = status.notificationOverview()
    PageScaffold(StatusCopy.NOTIFICATIONS, onBack) {
        GroupCard {
            ListRow(
                HuangerIcons.Bell, stringResource(R.string.settings_notif_master),
                if (o.appAllowed) StatusCopy.NOTIF_APP_SUBTITLE_ON else StatusCopy.NOTIF_APP_SUBTITLE_OFF,
                first = true, tone = if (o.appAllowed) TileTone.Neutral else TileTone.Bad,
                onClick = if (o.appAllowed) null else ({ onFix(Fix.AllowNotifications) }),
            ) {
                if (o.appAllowed) RowValue(stringResource(R.string.settings_allowed), ValueTone.Ok) else RowValue(StatusCopy.HEADS_UP_ACTION, ValueTone.Link)
            }
        }
        GroupLabel(stringResource(R.string.settings_task_notifs))
        GroupCard {
            ChannelRowItem(StatusCopy.ATTENTION_CHANNEL, StatusCopy.NOTIF_ATTENTION_WHEN, o.attention, Fix.OpenAttentionChannel, onFix, first = true)
            ChannelRowItem(StatusCopy.RESULT_CHANNEL, StatusCopy.NOTIF_RESULT_WHEN, o.result, Fix.OpenResultChannel, onFix)
            ChannelRowItem(StatusCopy.PROGRESS_CHANNEL, StatusCopy.NOTIF_PROGRESS_WHEN, o.progress, Fix.OpenProgressChannel, onFix)
            ChannelRowItem(StatusCopy.AGENDA_CHANNEL, StatusCopy.NOTIF_AGENDA_WHEN, o.agenda, Fix.OpenAgendaChannel, onFix)
        }
        FooterNote(StatusCopy.NOTIF_FOOTER)
    }
}

@Composable
private fun ChannelRowItem(title: String, whenText: String, row: ChannelRow, fix: Fix, onFix: (Fix) -> Unit, first: Boolean = false) {
    val (text, tone) = StatusCopy.channelLevelValue(row)
    ListRow(
        HuangerIcons.Bell, title, whenText, first = first,
        tone = if (row.warn) TileTone.Warn else TileTone.Neutral,
        onClick = { onFix(fix) },
    ) {
        RowValue(text, tone)
        RowChevron()
    }
}

// ---------- 任务运行 ----------

/** 并行任务的设置:用户设的上限 [max](1–3),和设备此刻允许的 [limit]。 */
data class ParallelSetting(val max: Int, val limit: ParallelLimit)

/**
 * 设置 › 任务运行(0.7.2.1 重排):两组,顺序固定。
 * - 使用习惯:锁屏后继续、屏幕常亮、被操作的 App 静音、允许闲晃改自己的设置(长按确认、任务中开不了)、确认卡等待时长、
 *   超时后(一行,点开弹单选框,副标题写当前选项)、同时启动的后台屏([parallel] 不为空时)、外卖/团购送达跟进(最后一行)。
 * - 操作节奏:快 / 标准(默认) / 像人,按应用设快慢,底部说明。
 * 原「确认与安全」组去掉:允许更改系统设置 → 安全中心 › 应用权限 › 以后都允许 顶部的全部允许;删除前也先问我 → 安全中心 › 操作安全;
 * 常规外卖直接推到付款不在页面上(存储和逻辑不动)。步数上限等任务上限在专业设置([TaskLimitRows])。
 */
@Composable
fun DuringWorkScreen(
    keepScreenOn: Boolean, onKeepScreenOn: (Boolean) -> Unit,
    muteTarget: Boolean, onMuteTarget: (Boolean) -> Unit,
    parallel: ParallelSetting?, onParallelMax: (Int) -> Unit, onBack: () -> Unit,
    /** 干活时关掉系统动画(移植 Mika #961 + 5cce08adb):默认关。 */
    animationsOff: Boolean = false, onAnimationsOff: (Boolean) -> Unit = {},
    operatingPace: OperatingPace = OperatingPace.DEFAULT, onOperatingPace: (OperatingPace) -> Unit = {},
    onOpenAppPace: () -> Unit = {},
    selfConfig: Boolean = false, onSelfConfig: (Boolean) -> Unit = {},
    deliveryFollowup: Boolean = true, onDeliveryFollowup: (Boolean) -> Unit = {},
    confirm: WorkConfirmSettings? = null,
    /** 有任务在跑时开不了「允许闲晃改自己的设置」(关可以)。 */
    taskRunning: Boolean = false,
) {
    // 允许闲晃改自己的设置(0.7.1.2 并入原解除限制「晃儿自身」):默认关;开要看风险说明并长按,任务进行中开不了;关一点就关
    var askingSelf by remember { mutableStateOf(false) }
    var pickingWait by remember { mutableStateOf(false) }
    var pickingTimeout by remember { mutableStateOf(false) }
    val turnSelf: (Boolean) -> Unit = { on -> if (!on) onSelfConfig(false) else if (SafetyUnlockRules.canTurnOn(taskRunning)) askingSelf = true }
    PageScaffold(stringResource(R.string.settings_during_work), onBack) {
        GroupLabel(stringResource(R.string.work_group_habits))
        GroupCard(Modifier.testTag("work-habits")) {
            confirm?.let { w ->
                LabSwitchRow(HuangerIcons.Lock, stringResource(R.string.settings_continue_locked),
                    stringResource(R.string.settings_continue_locked_sub), w.continueWhenLocked, w.onContinueWhenLocked, "settings-continue-locked-switch", first = true)
            }
            ListRow(HuangerIcons.Sun, stringResource(R.string.settings_keep_on), stringResource(R.string.settings_keep_on_sub), first = confirm == null, onClick = { onKeepScreenOn(!keepScreenOn) }) {
                HuangerSwitch(keepScreenOn, onKeepScreenOn, Modifier.testTag("work-keep-screen-on"))
            }
            ListRow(HuangerIcons.Mute, stringResource(R.string.settings_mute), stringResource(R.string.settings_mute_sub), onClick = { onMuteTarget(!muteTarget) }) {
                HuangerSwitch(muteTarget, onMuteTarget, Modifier.testTag("work-mute-target"))
            }
            ListRow(HuangerIcons.Ripple, stringResource(R.string.settings_animations_off), stringResource(R.string.settings_animations_off_summary),
                onClick = { onAnimationsOff(!animationsOff) }) {
                HuangerSwitch(animationsOff, onAnimationsOff, Modifier.testTag("work-animations-off"))
            }
            ListRow(HuangerIcons.Spark, stringResource(R.string.settings_self_config), stringResource(R.string.settings_self_config_sub),
                onClick = { turnSelf(!selfConfig) }) {
                HuangerSwitch(selfConfig, turnSelf, Modifier.testTag("work-self-config"), enabled = selfConfig || !taskRunning)
            }
            confirm?.let { w ->
                ListRow(HuangerIcons.Clock, stringResource(R.string.work_card_wait), stringResource(R.string.work_card_wait_sub),
                    onClick = { pickingWait = true }) { RowValue(cardWaitLabel(w.cardWaitSeconds)); RowChevron() }
                // 超时后:一行,副标题写当前选项,点开弹单选框(和确认卡等待时长同一种写法)
                ListRow(HuangerIcons.Decision, stringResource(R.string.work_card_timeout),
                    stringResource(if (w.cardWaitCancelsTask) R.string.work_card_timeout_cancel else R.string.work_card_timeout_unanswered),
                    onClick = { pickingTimeout = true }) { androidx.compose.foundation.layout.Box(Modifier.testTag("work-card-timeout")) { RowChevron() } }
            }
            parallel?.let { ParallelRow(it, onParallelMax) }
            // 外卖/团购送达跟进(组里最后一行,用户 11-21 定):默认开;关掉时撤掉已建的全部跟进(DeliveryFollowupHost.setEnabled)
            ListRow(
                HuangerIcons.Bell, stringResource(R.string.settings_delivery_followup),
                stringResource(R.string.settings_delivery_followup_sub),
                onClick = { onDeliveryFollowup(!deliveryFollowup) },
            ) {
                HuangerSwitch(deliveryFollowup, onDeliveryFollowup, Modifier.testTag("work-delivery-followup"))
            }
        }
        GroupLabel(stringResource(R.string.settings_pace))
        GroupCard {
            OperatingPace.entries.forEachIndexed { i, p ->
                RadioRow(paceLabel(p), selected = p == operatingPace, onClick = { onOperatingPace(p) }, subtitle = paceDetail(p), first = i == 0)
            }
            // 按应用覆盖:单个 App 单独设快慢,没设的跟着上面选的全局档
            ListRow(
                null, stringResource(R.string.settings_pace_per_app), stringResource(R.string.settings_pace_per_app_sub),
                onClick = onOpenAppPace,
            ) { RowChevron() }
        }
        FooterNote(stringResource(R.string.settings_pace_foot))
    }
    if (askingSelf) {
        val name = stringResource(R.string.settings_self_config)
        AlertDialog(
            onDismissRequest = { askingSelf = false },
            title = { Text(stringResource(R.string.unlock_risk_title, name)) },
            text = {
                androidx.compose.foundation.layout.Column {
                    Text(stringResource(R.string.unlock_risk_body))
                    HoldButton(Modifier.padding(top = 16.dp), enabled = !taskRunning) { held ->
                        if (held >= SafetyUnlockRules.HOLD_MS && SafetyUnlockRules.canTurnOn(taskRunning)) onSelfConfig(true)
                        askingSelf = false
                    }
                }
            },
            confirmButton = { TextButton({ askingSelf = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    confirm?.let { w ->
        if (pickingWait) AlertDialog(
            onDismissRequest = { pickingWait = false },
            title = { Text(stringResource(R.string.work_card_wait)) },
            text = {
                androidx.compose.foundation.layout.Column {
                    ai.xianhuang.agent.settings.FeatureFlags.CARD_WAIT_CHOICES.forEachIndexed { i, sec ->
                        RadioRow(cardWaitLabel(sec), selected = sec == w.cardWaitSeconds, onClick = { w.onCardWaitSeconds(sec); pickingWait = false }, first = i == 0)
                    }
                }
            },
            confirmButton = { TextButton({ pickingWait = false }) { Text(stringResource(R.string.cancel)) } },
        )
        if (pickingTimeout) AlertDialog(
            onDismissRequest = { pickingTimeout = false },
            title = { Text(stringResource(R.string.work_card_timeout)) },
            text = {
                androidx.compose.foundation.layout.Column(Modifier.testTag("work-card-timeout-picker")) {
                    RadioRow(stringResource(R.string.work_card_timeout_unanswered), selected = !w.cardWaitCancelsTask,
                        onClick = { w.onCardWaitCancelsTask(false); pickingTimeout = false }, subtitle = stringResource(R.string.work_card_timeout_unanswered_sub), first = true)
                    RadioRow(stringResource(R.string.work_card_timeout_cancel), selected = w.cardWaitCancelsTask,
                        onClick = { w.onCardWaitCancelsTask(true); pickingTimeout = false }, subtitle = stringResource(R.string.work_card_timeout_cancel_sub))
                }
            },
            confirmButton = { TextButton({ pickingTimeout = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** 专业设置里的任务上限:每个任务的步数上限、定时任务最长运行时间、沙箱时间上限、每个任务的 Token 上限。 */
@Composable
internal fun TaskLimitRows(
    stepLimit: Int?, onStepLimit: (Int?) -> Unit,
    triggerRunMinutes: Int?, onTriggerRunMinutes: (Int?) -> Unit,
    tokenBudget: Long?, onTokenBudget: (Long?) -> Unit,
    sandboxBudgetMinutes: Int = FeatureFlags.DEFAULT_SANDBOX_BUDGET_MINUTES, onSandboxBudgetMinutes: (Int) -> Unit = {},
) {
    var editingLimit by remember { mutableStateOf(false) }
    var editingTriggerLimit by remember { mutableStateOf(false) }
    var editingSandboxBudget by remember { mutableStateOf(false) }
    var customLimit by remember { mutableStateOf("") }
    var editingTokenBudget by remember { mutableStateOf(false) }
    var customTokenBudget by remember { mutableStateOf("") }
    GroupCard {
        ListRow(
            HuangerIcons.Clock, stringResource(R.string.settings_step_limit),
            stepLimit?.let { trPlural(R.plurals.chat_steps_n, it) }
                ?: stringResource(R.string.settings_step_limit_off),
            first = true,
            // 当前是自己填的数时,输入框里带着它
            onClick = { customLimit = stepLimit?.takeIf { it !in STEP_LIMIT_PRESETS }?.toString().orEmpty(); editingLimit = true },
        )
        ListRow(
            HuangerIcons.Clock, stringResource(R.string.settings_trigger_run_limit),
            triggerRunMinutes?.let { trPlural(R.plurals.settings_trigger_run_minutes_n, it) }
                ?: stringResource(R.string.settings_step_limit_off),
            onClick = { editingTriggerLimit = true },
        )
        ListRow(
            HuangerIcons.Clock, stringResource(R.string.settings_sandbox_budget),
            trPlural(R.plurals.settings_sandbox_budget_minutes_n, sandboxBudgetMinutes),
            onClick = { editingSandboxBudget = true },
        )
        ListRow(
            HuangerIcons.Clock, stringResource(R.string.settings_task_token_budget),
            tokenBudget?.let(::tokenBudgetNumber) ?: stringResource(R.string.settings_token_budget_unlimited),
            onClick = {
                customTokenBudget = tokenBudget?.takeIf { it !in TokenBudgetLimits.PRESETS }?.toString().orEmpty()
                editingTokenBudget = true
            },
        )
    }
    if (editingTriggerLimit) TriggerRunLimitDialog(
        current = triggerRunMinutes,
        onPick = { onTriggerRunMinutes(it); editingTriggerLimit = false },
        onDismiss = { editingTriggerLimit = false },
    )
    if (editingSandboxBudget) SandboxBudgetDialog(
        current = sandboxBudgetMinutes,
        onPick = { onSandboxBudgetMinutes(it); editingSandboxBudget = false },
        onDismiss = { editingSandboxBudget = false },
    )
    if (editingTokenBudget) TokenBudgetDialog(
        title = stringResource(R.string.settings_task_token_budget),
        description = stringResource(R.string.settings_task_token_budget_sub),
        current = tokenBudget,
        custom = customTokenBudget,
        onCustom = { customTokenBudget = it },
        onPick = { onTokenBudget(it); editingTokenBudget = false },
        onDismiss = { editingTokenBudget = false },
    )
    if (editingLimit) StepLimitDialog(
        current = stepLimit,
        custom = customLimit,
        onCustom = { customLimit = it.filter(Char::isDigit).take(3) },
        onPick = { onStepLimit(it); editingLimit = false },
        onDismiss = { editingLimit = false },
    )
}

/** 步数上限的几个现成选项;别的数在输入框里填。 */
private val STEP_LIMIT_PRESETS = listOf(30, 60, 120, 240)

/** 定时任务最长运行时间:不限制或几档分钟数,选了就生效。 */
@Composable
private fun TriggerRunLimitDialog(current: Int?, onPick: (Int?) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_trigger_run_limit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.settings_trigger_run_limit_sub), Modifier.padding(bottom = 8.dp))
                RadioRow(stringResource(R.string.settings_step_limit_off), selected = current == null, onClick = { onPick(null) }, first = true)
                FeatureFlags.TRIGGER_RUN_MINUTES.forEach { m ->
                    RadioRow(trPlural(R.plurals.settings_trigger_run_minutes_n, m), selected = current == m, onClick = { onPick(m) })
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** 每任务沙箱命令累计时长:只认几档,默认 30 分钟,没有「不限制」(Mika #780)。 */
@Composable
private fun SandboxBudgetDialog(current: Int, onPick: (Int) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_sandbox_budget)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.settings_sandbox_budget_sub), Modifier.padding(bottom = 8.dp))
                FeatureFlags.SANDBOX_BUDGET_MINUTES.forEachIndexed { i, m ->
                    RadioRow(trPlural(R.plurals.settings_sandbox_budget_minutes_n, m), selected = current == m, onClick = { onPick(m) }, first = i == 0)
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun StepLimitDialog(
    current: Int?,
    custom: String,
    onCustom: (String) -> Unit,
    onPick: (Int?) -> Unit,
    onDismiss: () -> Unit,
) {
    val customValue = custom.toIntOrNull()?.takeIf { it in 1..FeatureFlags.MAX_TASK_STEP_LIMIT }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_step_limit)) },
        text = {
            Column {
                Text(stringResource(R.string.settings_step_limit_sub), Modifier.padding(bottom = 8.dp))
                RadioRow(stringResource(R.string.settings_step_limit_off), selected = current == null, onClick = { onPick(null) }, first = true)
                STEP_LIMIT_PRESETS.forEach { n ->
                    RadioRow(trPlural(R.plurals.chat_steps_n, n), selected = current == n, onClick = { onPick(n) })
                }
                OutlinedTextField(
                    value = custom, onValueChange = onCustom, singleLine = true,
                    label = { Text(stringResource(R.string.settings_step_limit_custom)) },
                    isError = custom.isNotEmpty() && customValue == null,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                if (custom.isNotEmpty() && customValue == null) {
                    Text(stringResource(R.string.settings_step_limit_invalid), Modifier.padding(top = 4.dp))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { customValue?.let(onPick) }, enabled = customValue != null) {
                Text(stringResource(R.string.settings_step_limit_custom_apply))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun paceLabel(p: OperatingPace): String = stringResource(
    when (p) {
        OperatingPace.FAST -> R.string.settings_pace_fast
        OperatingPace.STANDARD -> R.string.settings_pace_standard
        OperatingPace.HUMAN -> R.string.settings_pace_human
    },
)

@Composable
private fun paceDetail(p: OperatingPace): String = stringResource(
    when (p) {
        OperatingPace.FAST -> R.string.settings_pace_fast_detail
        OperatingPace.STANDARD -> R.string.settings_pace_standard_detail
        OperatingPace.HUMAN -> R.string.settings_pace_human_detail
    },
)

/** 同时启动几块后台屏(每块跑一个任务):设备不支持时灰掉、写明原因,上限固定为 1。 */
@Composable
private fun ParallelRow(p: ParallelSetting, onMax: (Int) -> Unit) {
    val supported = p.limit.reason == null
    ListRow(
        HuangerIcons.Phone, stringResource(R.string.settings_parallel),
        subtitle = p.limit.reason ?: stringResource(R.string.settings_parallel_sub),
        titleColor = if (supported) HuangerTheme.colors.ink else HuangerTheme.colors.ink3,
    ) {
        if (!supported) {
            RowValue(trPlural(R.plurals.settings_count_tasks, 1))
            return@ListRow
        }
        Text(
            "−", Modifier.clickable(enabled = p.max > 1) { onMax(p.max - 1) }.padding(horizontal = 10.dp, vertical = 4.dp),
            fontSize = 18.sp, color = if (p.max > 1) HuangerTheme.colors.accent else HuangerTheme.colors.ink3,
        )
        RowValue(trPlural(R.plurals.settings_count_tasks, p.max))
        Text(
            "+", Modifier.clickable(enabled = p.max < 3) { onMax(p.max + 1) }.padding(horizontal = 10.dp, vertical = 4.dp),
            fontSize = 18.sp, color = if (p.max < 3) HuangerTheme.colors.accent else HuangerTheme.colors.ink3,
        )
    }
}

// ---------- 悬浮胶囊 ----------

/** 设置 › 悬浮胶囊的文字。 */
object CapsuleSettingsCopy {
    val TITLE: String get() = tr(R.string.capsule_settings_title)
    val SUBTITLE: String get() = tr(R.string.capsule_settings_sub)
    val FOOTNOTE: String get() = tr(R.string.capsule_settings_foot)
    /** 系统可能关掉后台的 App,胶囊跟着不见:请用户在系统设置里放行。 */
    val BACKGROUND: String get() = tr(R.string.capsule_settings_background)

    fun label(mode: CapsuleMode): String = when (mode) {
        CapsuleMode.Off -> tr(R.string.capsule_mode_off)
        CapsuleMode.DuringTasks -> tr(R.string.capsule_mode_tasks)
        CapsuleMode.Always -> tr(R.string.capsule_mode_always)
    }

    fun detail(mode: CapsuleMode): String = when (mode) {
        CapsuleMode.Off -> tr(R.string.capsule_mode_off_detail)
        CapsuleMode.DuringTasks -> tr(R.string.capsule_mode_tasks_detail)
        CapsuleMode.Always -> tr(R.string.capsule_mode_always_detail)
    }
}

/** 设置 › 悬浮胶囊:关闭 / 有任务时显示(默认) / 一直显示,选了当场生效。 */
@Composable
fun CapsuleScreen(mode: CapsuleMode, onMode: (CapsuleMode) -> Unit, onBack: () -> Unit) {
    PageScaffold(CapsuleSettingsCopy.TITLE, onBack) {
        GroupCard {
            CapsuleMode.entries.forEachIndexed { i, m ->
                RadioRow(
                    CapsuleSettingsCopy.label(m), selected = m == mode, onClick = { onMode(m) },
                    subtitle = CapsuleSettingsCopy.detail(m), first = i == 0,
                )
            }
        }
        FooterNote(CapsuleSettingsCopy.FOOTNOTE)
        FooterNote(CapsuleSettingsCopy.BACKGROUND)
    }
}

/** 设置 › 语言:跟随系统、简体中文、繁體中文、English;选了马上换,界面跟着重建。 */
@Composable
fun LanguageScreen(language: AppLanguage, onLanguage: (AppLanguage) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val flags = remember { FeatureFlags.get(context) }
    // 跟着设置走:任务里改了外观,这页也对得上
    val themeMode by remember(flags) { flags.themeModeChanges() }.collectAsState(flags.themeMode())
    PageScaffold(stringResource(R.string.appearance_title), onBack) {
        // 语言和外观放在同一页:都是「界面长什么样」
        GroupLabel(stringResource(R.string.appearance_group))
        GroupCard {
            ThemeMode.entries.forEachIndexed { idx, m ->
                RadioRow(
                    appearanceLabel(m), selected = m == themeMode, first = idx == 0,
                    subtitle = if (m == ThemeMode.System) stringResource(R.string.appearance_system_detail) else null,
                    onClick = {
                        // 界面跟着设置当场换颜色,不重建,页面和滚动位置都不丢
                        if (m != themeMode) flags.setThemeMode(m)
                    },
                )
            }
        }
        GroupLabel(stringResource(R.string.language_title))
        GroupCard {
            AppLanguage.entries.forEachIndexed { i, l ->
                RadioRow(
                    languageLabel(l), selected = l == language, onClick = { if (l != language) onLanguage(l) },
                    subtitle = if (l == AppLanguage.System) stringResource(R.string.language_system_detail) else null, first = i == 0,
                )
            }
        }
    }
}

/** 语言的名字:每种语言总用它自己的写法(日本語、Español…),「跟随系统」按当前语言写。 */
@Composable
fun languageLabel(l: AppLanguage): String = stringResource(
    when (l) {
        AppLanguage.System -> R.string.language_system
        AppLanguage.SimplifiedChinese -> R.string.language_simplified_chinese
        AppLanguage.TraditionalChinese -> R.string.language_traditional_chinese
        AppLanguage.Arabic -> R.string.language_arabic
        AppLanguage.English -> R.string.language_english
        AppLanguage.Japanese -> R.string.language_japanese
        AppLanguage.Korean -> R.string.language_korean
        AppLanguage.Spanish -> R.string.language_spanish
        AppLanguage.Portuguese -> R.string.language_portuguese
        AppLanguage.Russian -> R.string.language_russian
        AppLanguage.Indonesian -> R.string.language_indonesian
    },
)

// ---------- 隐私与数据 ----------

/** 设置 › 网站登录。 */
@Composable
fun WebSitesScreen(state: WebSitesState, onBack: () -> Unit) {
    PageScaffold(stringResource(R.string.settings_web_logins), onBack) { WebSitesSection(state, labeled = false) }
}

// ---------- 高级 ----------

/** 设置 › 文件与计算环境:允许脚本联网、网络代理、已用空间(按对话清理工作区)、重置运行环境。 */
@Composable
fun SandboxScreen(onBack: () -> Unit) {
    PageScaffold(stringResource(R.string.settings_sandbox), onBack) { AdvancedSettings() }
}

/** 设置 › 恢复与修复:手机操作的几个授权开关,下面是兼容性自检的入口。 */
@Composable
fun RecoveryScreen(onBack: () -> Unit, onOpenSelfCheck: () -> Unit = {}) {
    PageScaffold(stringResource(R.string.settings_recovery), onBack) {
        RecoverySwitches()
        GroupCard {
            ListRow(
                HuangerIcons.Bug, stringResource(R.string.selfcheck_title), stringResource(R.string.selfcheck_row_sub), first = true,
                onClick = onOpenSelfCheck,
            ) { RowChevron() }
        }
    }
}

/**
 * 「语言与外观」一行右边的值:两项都跟随系统时只写一次「跟随系统」,否则写「语言 · 外观」(如「跟随系统 · 一直深色」)。
 */
fun languageAppearanceValue(language: String, appearance: String, bothSystem: Boolean = language == appearance): String =
    if (bothSystem) language else "$language · $appearance"

/** 外观的当前说法(设置页和这一行都用)。 */
fun appearanceLabel(mode: ThemeMode): String = tr(
    when (mode) {
        ThemeMode.System -> R.string.appearance_system
        ThemeMode.Light -> R.string.appearance_light
        ThemeMode.Dark -> R.string.appearance_dark
    },
)


/** 任务运行 › 确认与安全(0.7.1.2 从解除限制、专业设置挪来):状态和回调由调用方给,便于测试。 */
class WorkConfirmSettings(
    val continueWhenLocked: Boolean, val onContinueWhenLocked: (Boolean) -> Unit,
    val cardWaitSeconds: Int, val onCardWaitSeconds: (Int) -> Unit,
    val cardWaitCancelsTask: Boolean, val onCardWaitCancelsTask: (Boolean) -> Unit,
)

@Composable
internal fun cardWaitLabel(seconds: Int): String =
    if (seconds % 60 == 0) stringResource(R.string.work_card_wait_minutes, seconds / 60) else stringResource(R.string.work_card_wait_seconds, seconds)

